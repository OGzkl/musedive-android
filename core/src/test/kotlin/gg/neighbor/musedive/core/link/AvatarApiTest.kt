package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.muse.MuseHeader
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class AvatarApiTest {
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
