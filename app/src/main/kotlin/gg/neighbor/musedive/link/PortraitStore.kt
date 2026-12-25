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
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.security.MessageDigest

internal class PortraitStore(context: Context) {
    private val cache = AtomicFile(File(context.noBackupFilesDir, "muse-face"))
    val displayName = MutableStateFlow<String?>(null)
    val face = MutableStateFlow<Bitmap?>(null)
    val status = MutableStateFlow(R.string.face_pending)
    private val directory = File(context.noBackupFilesDir, "muse-motion")
    val videos = MutableStateFlow<Map<String, File>>(emptyMap())
    private val nameCache = AtomicFile(File(context.noBackupFilesDir, "muse-name"))
    private val bindingFile = File(directory, "binding")

    // Restore only a cache that was validated for this paired node and VM.
    @Synchronized fun restoreMotion(node: String, vm: String) {
        val key = ownerKey(node, vm)
        if (owner.isNotEmpty() && owner != key) {
            resetVideos()
            face.value = null
        }
        if (runCatching { bindingFile.readText() }.getOrNull() != key) return
        videos.value = directory.listFiles().orEmpty()
            .filter { it.extension == "mp4" && it.length() > 0 }
            .associateBy { it.name.substringBefore('-') }
    }

    private fun resetVideos() {
        videos.value = emptyMap()
        directory.listFiles()?.filter { it.isFile }?.forEach { it.delete() }
    }

    private suspend fun syncVideos(id: Long, api: AvatarApi, allowed: () -> Boolean): Boolean {
        val files = synchronized(this) {
            if (id != generation) return false
            directory.mkdirs()
            val targets = api.clips.mapValues { (kind, path) ->
                val hash = MessageDigest.getInstance("SHA-256")
                    .digest("$owner\n${api.updated}\n$path".toByteArray()).joinToString("") { "%02x".format(it) }
                File(directory, "$kind-$hash.mp4")
            }
            videos.value = targets.filterValues { it.isFile && it.length() > 0 }
            directory.listFiles()?.filter { it.isFile && it != bindingFile && it !in targets.values }?.forEach { it.delete() }
            if (runCatching { bindingFile.writeText(owner) }.isFailure) return false
            targets
        }
        for ((kind, file) in files) {
            if (!allowed()) return false
            if (videos.value[kind] == file) continue
            try {
                val bytes = withTimeoutOrNull(120000) { api.video(kind) } ?: continue
                currentCoroutineContext().ensureActive()
                if (!allowed()) return false
                val temp = File.createTempFile("clip", ".part", directory)
                try {
                    temp.writeBytes(bytes)
                    val reader = android.media.MediaMetadataRetriever()
                    try {
                        reader.setDataSource(temp.path)
                        val duration = reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                        require(duration != null && duration in 1..120000)
                        val frame = requireNotNull(if (android.os.Build.VERSION.SDK_INT >= 27)
                            reader.getScaledFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 96, 96)
                            else reader.getFrameAtTime(0))
                        frame.recycle()
                        if (gg.neighbor.musedive.BuildConfig.DEBUG)
                            android.util.Log.i("MHMotion", "$kind decoded bytes=${bytes.size} durationMs=$duration")
                    } finally { reader.release() }
                    synchronized(this) {
                        if (id != generation) return false
                        check(temp.renameTo(file))
                        videos.value = videos.value + (kind to file)
                    }
                } finally { temp.delete() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gg.neighbor.musedive.BuildConfig.DEBUG)
                    android.util.Log.i("MHMotion", "$kind unavailable " + e.javaClass.simpleName)
            }
        }
        return videos.value.size == files.size
    }

    private var generation = 0L
    private var owner = ""
    private var revision: String? = null

    private fun ownerKey(node: String, vm: String) =
        MessageDigest.getInstance("SHA-256").digest((node + "\u0000" + vm).toByteArray())
            .joinToString("") { "%02x".format(it) }

    @Synchronized fun bind(node: String, vm: String): Long {
        val key = ownerKey(node, vm)
        if (key != owner) {
            if (owner.isNotEmpty()) resetVideos()
            displayName.value = null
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
        displayName.value = null
        face.value = null
        revision = null
        resetVideos()
        nameCache.delete()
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
        if (generation != id) return
        if (displayName.value == null) runCatching {
            java.io.DataInputStream(nameCache.openRead()).use { input ->
                if (input.readUTF() == owner) displayName.value = input.readUTF()
            }
        }
        if (face.value != null) return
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

    private fun saveName(name: String) {
        if (displayName.value == name) return
        displayName.value = name
        runCatching {
            val stream = nameCache.startWrite()
            try {
                val data = java.io.DataOutputStream(stream)
                data.writeUTF(owner)
                data.writeUTF(name)
                nameCache.finishWrite(stream)
            } catch (e: Exception) {
                nameCache.failWrite(stream)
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
                if (state == R.string.face_ok) saveName(api.displayName.ifBlank { "Muse" })
                status.value = state
            }
            if (state == R.string.face_denied) synchronized(this) {
                if (id == generation) {
                    displayName.value = null
                    nameCache.delete()
                    resetVideos()
                }
            }
            val complete = state != R.string.face_ok || syncVideos(id, api, allowed)
            val wait = if (state == R.string.face_failed || !complete) retry else 900_000L
            retry = if (state == R.string.face_failed || !complete) minOf(3600000L, retry * 2) else 60000L
            delay(wait)
        }
    }
}
