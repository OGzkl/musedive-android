package gg.neighbor.musedive.talk

import android.content.Context
import gg.neighbor.musedive.core.command.LocalRoute
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer

/** Signed APK asset, extracted in private storage. No network or persistent transcripts. */
object OfflineChinese {
    private const val VERSION = "vosk-model-small-cn-0.22"
    private val mutex = Mutex()
    private var model: Model? = null
    private val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var reap: Job? = null
    data class Transcript(val text: String, val confident: Boolean) {
        fun command() = if (confident) LocalRoute.voice(text) else null
    }

    private suspend fun open(context: Context): Model {
        model?.let { return it }
        val dir = File(context.noBackupFilesDir, VERSION)
        val marker = File(dir, ".complete")
        if (!marker.exists()) {
            val root = dir.canonicalPath + File.separator
            ZipInputStream(context.assets.open("vosk-cn.zip").buffered()).use { zip ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    require(entry.name.startsWith("$VERSION/"))
                    val file = File(dir, entry.name.removePrefix("$VERSION/"))
                    require(file.canonicalPath.startsWith(root))
                    file.parentFile!!.mkdirs()
                    file.outputStream().buffered().use { zip.copyTo(it) }
                }
            }
            marker.writeText(VERSION)
        }
        return Model(dir.absolutePath).also { model = it }
    }

    private suspend fun <T> access(context: Context, work: suspend (Model) -> T): T? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                reap?.cancel()
                try {
                    work(open(context.applicationContext))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } catch (_: LinkageError) {
                    null
                } finally {
                    reap = cleanup.launch {
                        delay(90_000)
                        mutex.withLock { model?.close(); model = null }
                    }
                }
            }
        }

    suspend fun prepare(context: Context) = access(context) { loaded ->
        Recognizer(loaded, 16000f).use { recognizer ->
            recognizer.setWords(true)
            JSONObject(recognizer.finalResult).optString("text").isBlank()
        }
    } == true

    suspend fun decode(context: Context, samples: ShortArray): Transcript? = access(context) { loaded ->
        Recognizer(loaded, 16000f).use { recognizer ->
            recognizer.setWords(true)
            val text = StringBuilder()
            var words = 0
            var lowest = 1.0
            fun appendPart(json: String) {
                val part = JSONObject(json)
                val phrase = part.optString("text").replace(" ", "")
                if (phrase.isBlank()) return
                text.append(phrase)
                val list = part.optJSONArray("result")
                if (list == null || list.length() == 0) lowest = 0.0
                else for (i in 0 until list.length()) {
                    lowest = minOf(lowest, list.getJSONObject(i).optDouble("conf", 0.0))
                    words++
                }
            }
            var at = 0
            while (at < samples.size) {
                currentCoroutineContext().ensureActive()
                val end = minOf(samples.size, at + 4000)
                val block = samples.copyOfRange(at, end)
                if (recognizer.acceptWaveForm(block, block.size)) appendPart(recognizer.result)
                at = end
            }
            appendPart(recognizer.finalResult)
            Transcript(text.toString(), words > 0 && lowest >= .86)
        }
    }
}
