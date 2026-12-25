package gg.neighbor.musedive

import org.junit.Assert.*
import org.junit.Test

class ChatHistoryTest {
    @Test fun historyExpiresAndKeepsNewestSixty() {
        val now = RecentChat.TTL * 2
        val history = (0..79).map { ChatLine("$it", now - 100 + it, false, "reply") }
        assertEquals(60, RecentChat.recent(history, now).size)
        assertEquals("20", RecentChat.recent(history, now).first().id)
        assertTrue(RecentChat.recent(history, now + RecentChat.TTL).isEmpty())
        assertTrue(RecentChat.recent(listOf(ChatLine("future", now + 1, true, "x")), now).isEmpty())
    }
}
