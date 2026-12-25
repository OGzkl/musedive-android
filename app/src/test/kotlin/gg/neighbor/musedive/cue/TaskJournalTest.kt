package gg.neighbor.musedive.cue

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class TaskJournalTest {
    @Test fun resultsSurviveUntilNextTurnAndDoNotOverwrite() {
        val context = RuntimeEnvironment.getApplication()
        val journal = TaskJournal(context)
        journal.clear()
        for (end in TaskEnd.values()) {
            journal.begin()
            assertNull(journal.end.value)
            assertFalse(journal.dock.value)
            journal.finish(end)
            journal.finish(TaskEnd.EXIT)
            assertTrue(journal.dock.value)
            assertEquals(end, TaskJournal(context).end.value)
            journal.newTurn()
            assertNull(journal.end.value)
        }
        journal.clear()
    }

    @Test fun processDeathDoesNotReportSuccess() {
        val context = RuntimeEnvironment.getApplication()
        TaskJournal(context).begin()
        val restarted = TaskJournal(context)
        assertEquals(TaskEnd.INTERRUPTED, restarted.end.value)
        assertFalse(restarted.dock.value)
        restarted.clear()
    }
}
