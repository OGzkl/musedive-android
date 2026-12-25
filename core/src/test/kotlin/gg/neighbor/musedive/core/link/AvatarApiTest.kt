package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.muse.MuseHeader
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class AvatarApiTest {
    @Test fun pairedVideoVariantsOnly() = runBlocking {
        val url = "/api/gadget/identity/avatar?clip=idle"
        val variants = """{"idle":{"light":"$url"},"waking":{"dark":"$url"},"working":{"light":"https://invalid.example/"},"other":{"light":"$url"}}"""
        val api = AvatarApi { path, _, _ ->
            when (path) {
                "/api/gadget/identity" -> HttpReply(200,
                    """{"result":{"name":"  Mori  ","updated_ms":2,"avatar":{"image":{"light":"$url"},"video_variants":$variants}}}""".toByteArray())
                url -> HttpReply(200, "1234ftypisom".toByteArray())
                else -> error("unexpected path")
            }
        }
        val key = requireNotNull(api.fetch(null)).first
        assertNull(api.fetch(key))
        assertEquals("Mori", api.displayName)
        assertEquals(setOf("idle", "waking"), api.clips.keys)
        assertEquals(12, api.video("idle").size)
        assertFailsWith<NoSuchElementException> { api.video("working") }
        Unit
    }

    private fun identity(path: String = "/api/gadget/identity/avatar?id=2") =
        HttpReply(200, """{"result":{"updated_ms":5,"avatar":{"image":{"light":"$path"},"still_renditions":[256,512]}}}""".toByteArray())

    private fun mock(changed: Boolean) = AvatarApi { path, headers, _ ->
        if (path == "/api/gadget/identity") identity() else {
            assertEquals("/api/gadget/identity/avatar?id=2&size=512&format=webp", path)
            val first = headers.single().value == "bytes=0-4095"
            if (!first) assertEquals("bytes=4096-4097", headers.single().value)
            val range = if (first) "0-4095" else "4096-4097"
            HttpReply(206, ByteArray(if (first) 4096 else 2),
                listOf(MuseHeader("Content-Range", "bytes $range/4098"),
                    MuseHeader("ETag", if (changed && !first) "b" else "a")))
        }
    }

    @Test fun downloadsAndSkipsUnchanged() = runBlocking {
        val api = mock(false)
        val (key, bytes) = requireNotNull(api.fetch(null))
        assertEquals(4098, bytes.size)
        assertNull(api.fetch(key))
    }

    @Test fun rejectsMixedVersions() {
        assertFailsWith<IllegalArgumentException> { runBlocking { mock(true).fetch(null) } }
    }

    @Test fun rejectsExternalPath() {
        assertFailsWith<IllegalArgumentException> {
            runBlocking { AvatarApi { _, _, _ -> identity("https://example.com") }.fetch(null) }
        }
    }

    @Test fun reportsDenied() {
        assertFailsWith<AvatarApi.Denied> {
            runBlocking { AvatarApi { _, _, _ -> HttpReply(403, byteArrayOf()) }.fetch(null) }
        }
    }
}
