package gg.neighbor.musedive.link

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import gg.neighbor.musedive.R
import gg.neighbor.musedive.core.link.AvatarApi
import gg.neighbor.musedive.core.link.GadgetSession
import gg.neighbor.musedive.core.muse.MuseServiceType
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.security.MessageDigest

internal class PortraitStore(context: Context) {
    private val cache = AtomicFile(File(context.noBackupFilesDir, "muse-face"))
    val face = MutableStateFlow<Bitmap?>(null)
    val status = MutableStateFlow(R.string.face_pending)
    val refresh = Channel<Unit>(Channel.CONFLATED)
    private var generation = 0L
    private var owner = ""
    private var revision: String? = null

    @Synchronized fun bind(node: String, vm: String): Long {
        val key = MessageDigest.getInstance("SHA-256").digest((node + "\u0000" + vm).toByteArray())
            .joinToString("") { "%02x".format(it) }
        if (key != owner) {
            owner = key
            face.value = null
            revision = null
        }
        status.value = R.string.face_pending
        return ++generation
    }

    @Synchronized fun clear() {
        generation++
        owner = ""
        face.value = null
        revision = null
        cache.delete()
        status.value = R.string.face_pending
    }

    private fun decode(bytes: ByteArray): Bitmap {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        require(opts.outWidth in 1..4096 && opts.outHeight in 1..4096)
        opts.inJustDecodeBounds = false
        while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize.coerceAtLeast(1) > 512)
            opts.inSampleSize = opts.inSampleSize.coerceAtLeast(1) * 2
        return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts))
    }

    @Synchronized private fun restore(id: Long) {
        if (generation != id || face.value != null) return
        runCatching {
            cache.openRead().use { stream ->
                val input = java.io.DataInputStream(stream)
                if (input.readUTF() != owner) return
                val bytes = ByteArray(input.readInt().also { require(it in 1..8388608) })
                input.readFully(bytes)
                face.value = decode(bytes)
            }
        }
    }

    @Synchronized private fun publish(id: Long, data: Pair<String, ByteArray>, bitmap: Bitmap) {
        if (id != generation) return
        face.value = bitmap
        revision = data.first
        runCatching {
            val file = cache.startWrite()
            try {
                val out = java.io.DataOutputStream(file)
                out.writeUTF(owner)
                out.writeInt(data.second.size)
                out.write(data.second)
                cache.finishWrite(file)
            } catch (e: Exception) {
                cache.failWrite(file)
            }
        }
    }

    suspend fun watch(id: Long, session: GadgetSession, allowed: () -> Boolean) {
        restore(id)
        val api = AvatarApi { path, headers, limit ->
            if (!allowed()) null else session.request("GET", path, service = MuseServiceType.GADGET,
                headers = headers, maxReplyBytes = limit)
        }
        var retry = 60_000L
        while (currentCoroutineContext().isActive && session.isRegistered) {
            if (!allowed()) { delay(5000); continue }
            val last = synchronized(this) {
                if (id != generation) return
                status.value = R.string.face_pending
                revision
            }
            val state = try {
                withTimeoutOrNull(120_000) {
                    api.fetch(last)?.let {
                        api.stage = "decode bytes=" + it.second.size
                        val bitmap = decode(it.second)
                        ensureActive()
                        publish(id, it, bitmap)
                    }
                    R.string.face_ok
                } ?: R.string.face_failed
            } catch (e: CancellationException) {
                throw e
            } catch (_: AvatarApi.Denied) {
                R.string.face_denied
            } catch (e: Exception) {
                android.util.Log.i("MuseFaceCheck", "stage=" + api.stage + " line=" +
                    e.stackTrace.firstOrNull { it.className.endsWith("AvatarApi") }?.lineNumber)
                R.string.face_failed
            }
            android.util.Log.i("MuseFaceCheck", "sync=" + when (state) {
                R.string.face_ok -> "ok"
                R.string.face_denied -> "denied"
                else -> "failed"
            })
            synchronized(this) {
                if (id != generation) return
                status.value = state
            }
            val wait = if (state == R.string.face_failed) retry else 900_000L
            retry = if (state == R.string.face_failed) minOf(3600000L, retry * 2) else 60000L
            withTimeoutOrNull(wait) { refresh.receive() }
        }
    }
}
