// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.link

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import gg.neighbor.musedive.core.muse.MuseJson
import gg.neighbor.musedive.core.muse.MusePairingRecord
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The pairing record (Muse tokens), encrypted with an AES-256-GCM key that never leaves the Android Keystore.
 * The file holds only the ciphertext; backups exclude it (data_extraction_rules.xml).
 */
class PairingStore(context: Context) {
    private val application = context.applicationContext
    internal val portrait = PortraitStore(context)
    private val prefs = context.getSharedPreferences("pairing", Context.MODE_PRIVATE)
    private val _paired = MutableStateFlow(prefs.contains(BLOB))
    val paired: StateFlow<Boolean> = _paired.asStateFlow()

    /**
     * The stored record, or null. A record that cannot be decrypted or read (its Keystore key was lost) never will
     * be, so it is dropped and [paired] turns false: the link then waits for a new pairing instead of retrying.
     * A transient Keystore error returns null and keeps the record.
     */
    @Synchronized
    fun load(): MusePairingRecord? {
        val blob = prefs.getString(BLOB, null) ?: return null
        val record = try {
            val bytes = Base64.decode(blob, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
            val plain = cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES)
            MuseJson.parseObject(plain)?.let(MusePairingRecord::fromJson)
        } catch (e: GeneralSecurityException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        } catch (e: RuntimeException) {
            // A Keystore hiccup (ProviderException and the like): the record may read fine on the next try.
            return null
        }
        if (record == null) clear()
        return record
    }

    @Synchronized
    fun save(record: MusePairingRecord) {
        persist(record)
        _paired.value = true
    }

    /** A late relay reply must never replace an existing registration. */
    @Synchronized
    fun saveNew(record: MusePairingRecord): Boolean {
        if (_paired.value || prefs.contains(BLOB)) return false
        if (!persist(record)) {
            // A failed disk commit can still update the in-memory preferences.
            prefs.edit().remove(BLOB).commit()
            return false
        }
        _paired.value = true
        return true
    }

    private fun persist(record: MusePairingRecord): Boolean {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val sealed = cipher.iv + cipher.doFinal(MuseJson.sorted(record.toJson()).encodeToByteArray())
        return prefs.edit().putString(BLOB, Base64.encodeToString(sealed, Base64.NO_WRAP)).commit()
    }

    @Synchronized
    fun clear() {
        _paired.value = false
        (application as? gg.neighbor.musedive.MuseDiveApp)?.let {
            it.journal.clear()
            it.chat.clear()
            it.status.draft.value = ""
        }
        portrait.clear()
        prefs.edit().remove(BLOB).commit()
    }

    internal fun chatKey(): SecretKey = key("musehand.recent-chat.v1")

    private fun key(alias: String = ALIAS): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "musedive.pairing"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val BLOB = "record"
    }
}
