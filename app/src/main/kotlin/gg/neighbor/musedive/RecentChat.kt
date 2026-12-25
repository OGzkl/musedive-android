package gg.neighbor.musedive

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

internal data class ChatLine(val id: String, val at: Long, val mine: Boolean, val text: String, val notice: Boolean = false)

/** A single writer orders restore, partial transcript updates, expiry and deletion. */
internal class RecentChat(context: Context, private val key: () -> SecretKey, fileName: String = "recent-chat-v1") {
    private val file = AtomicFile(File(context.noBackupFilesDir, fileName))
    private val state = MutableStateFlow<List<ChatLine>>(emptyList())
    val lines = state.asStateFlow()
    private val events = Channel<ChatLine?>(Channel.UNLIMITED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        scope.launch {
            val saved = runCatching { load() }.getOrDefault(emptyList())
            state.value = recent(saved, System.currentTimeMillis())
            if (saved.size != state.value.size) save()
            while (isActive) {
                val oldest = state.value.minOfOrNull { it.at }
                val incoming = if (oldest == null) events.receiveCatching() else
                    withTimeoutOrNull((oldest + TTL - System.currentTimeMillis()).coerceIn(1L, 60_000L)) {
                        events.receiveCatching()
                    }
                val line = incoming?.getOrNull()
                val next = when {
                    incoming == null -> state.value
                    line == null -> emptyList()
                    else -> {
                        val old = state.value
                        val index = old.indexOfFirst { it.id == line.id }
                        if (index < 0) old + line else old.toMutableList().apply { set(index, line) }
                    }
                }
                val trimmed = recent(next, System.currentTimeMillis())
                if (trimmed != state.value || incoming != null && line == null) {
                    state.value = trimmed
                    save()
                }
            }
        }
    }

    fun add(text: String, mine: Boolean = false, id: String = UUID.randomUUID().toString(), notice: Boolean = false) {
        if (text.isNotBlank()) events.trySend(ChatLine(id, System.currentTimeMillis(), mine, text.take(8192), notice))
    }

    fun clear() { events.trySend(null) }
    internal fun close() { scope.cancel() }

    private fun load(): List<ChatLine> {
        if (!file.baseFile.exists()) return emptyList()
        val bytes = file.readFully()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        val data = JSONArray(cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString())
        return List(data.length()) { i ->
            val row = data.getJSONArray(i)
            ChatLine(row.getString(0), row.getLong(1), row.getBoolean(2), row.getString(3), row.getBoolean(4))
        }
    }

    private fun save() {
        if (state.value.isEmpty()) {
            file.delete()
            return
        }
        // A locked or unavailable Keystore must never cause a plaintext fallback.
        runCatching {
            val data = JSONArray()
            state.value.forEach { data.put(JSONArray().put(it.id).put(it.at).put(it.mine).put(it.text).put(it.notice)) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val sealed = cipher.iv + cipher.doFinal(data.toString().encodeToByteArray())
            val out = file.startWrite()
            try {
                out.write(sealed)
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
                throw e
            }
        }
    }

    companion object {
        const val TTL = 24L * 60 * 60 * 1000
        fun recent(lines: List<ChatLine>, now: Long) = lines.filter { now - it.at in 0 until TTL }.takeLast(60)
    }
}
