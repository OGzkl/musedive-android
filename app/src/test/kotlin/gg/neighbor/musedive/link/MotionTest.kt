package gg.neighbor.musedive.link

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class MotionTest {
    @Test fun wakeOncePerConnectionAndAvatarRevision() {
        val schedule = WakeSchedule()
        val first = File("waking-first.mp4")
        assertTrue(schedule.needsWake(first))
        schedule.played = first
        assertFalse(schedule.needsWake(first))
        assertTrue(schedule.needsWake(File("waking-new.mp4")))
        schedule.reset()
        assertTrue(schedule.needsWake(first))
    }

    @Test fun lateWakeDoesNotInterruptReadyAndReconnectRearmsIt() {
        val schedule = WakeSchedule()
        val clip = File("waking-first.mp4")
        schedule.timedOut = true
        assertFalse(schedule.needsWake(clip))
        assertFalse(schedule.needsWake(clip))
        assertTrue(schedule.needsWake(File("waking-replaced.mp4")))
        schedule.reset()
        assertTrue(schedule.needsWake(clip))
    }
}
