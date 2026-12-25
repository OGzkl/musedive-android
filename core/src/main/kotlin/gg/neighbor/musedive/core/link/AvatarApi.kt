package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.muse.*
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream

/** Only relative paths received over the paired Gadget session are accepted. */
class AvatarApi(private val get: suspend (String, List<MuseHeader>, Int) -> HttpReply?) {
    class Denied : Exception()
    var stage = "identity"
    private val range = Regex("""bytes (\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)

    suspend fun fetch(previous: String?): Pair<String, ByteArray>? {
        val id = read("/api/gadget/identity", emptyList(), 8192)
        require(id.status == 200 && id.body.size <= 8192)
        stage = "identity-result"
        val result = requireNotNull(MuseJson.parseObject(id.body)?.obj("result"))
        stage = "avatar"
        val avatar = requireNotNull(result.obj("avatar"))
        stage = "image"
        val image = requireNotNull(avatar.obj("image"))
        stage = "image-path"
        val path = requireNotNull(listOfNotNull(image.string("light"), image.string("dark")).firstOrNull {
            it.startsWith("/api/gadget/identity/avatar?") && it.length <= 511 &&
                it.all { ch -> ch.code in 33..126 && ch != '#' && ch != '\\' }
        })
        val sizes = (avatar["still_renditions"] as? JsonArray)?.mapNotNull {
            ((it as? JsonObject)?.get("size") ?: it) as? JsonPrimitive
        }?.mapNotNull { it.intOrNull }?.filter { it in 1..2048 }.orEmpty()
        val size = sizes.filter { it >= 384 }.minOrNull() ?: sizes.maxOrNull()
            ?: if (avatar["still_renditions"] != null) 512 else null
        val url = if (size == null) path else (path + "&size=" + size + "&format=webp").takeIf { it.length <= 511 } ?: path
        val revision = (result["updated_ms"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val key = url + "\n" + revision
        if (revision.isNotBlank() && previous == key) return null
        val out = ByteArrayOutputStream()
        var total = 8 * 1024 * 1024
        var tag: String? = null
        var retries = 0
        while (out.size() < total) {
            val start = out.size()
            val chunk = if (start == 0) 4096 else 32768
            val end = minOf(total - 1, start + chunk - 1)
            val response = read(url, listOf(MuseHeader("range", "bytes=" + start + "-" + end)), chunk)
            if (response.status == 202 && start == 0 && retries++ < 3) {
                delay((response.header("retry-after")?.toLongOrNull() ?: 5L).coerceIn(2, 60) * 1000)
                continue
            }
            require(response.body.size in 1..chunk)
            if (response.status == 200 && start == 0) return key to response.body
            require(response.status == 206)
            val fields = requireNotNull(range.matchEntire(response.header("content-range").orEmpty())).groupValues
            val length = fields[3].toInt()
            val etag = requireNotNull(response.header("etag")).also { require(it.isNotBlank()) }
            if (start == 0) {
                stage += " total=" + length
                require(length in 1..total)
                total = length
                tag = etag
            }
            require(tag == etag && total == length && fields[1].toInt() == start &&
                fields[2].toInt() == start + response.body.size - 1 && fields[2].toInt() <= minOf(end, total - 1))
            out.write(response.body)
        }
        return key to out.toByteArray()
    }

    private suspend fun read(path: String, headers: List<MuseHeader>, limit: Int): HttpReply {
        stage = if (headers.isEmpty()) "identity" else "download"
        val r = requireNotNull(get(path, headers, limit))
        stage += " HTTP " + r.status + " bytes " + r.body.size
        if (r.status == 401 || r.status == 403) throw Denied()
        return r
    }
}
