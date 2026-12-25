package gg.neighbor.musedive.a11y

import org.junit.Assert.*
import org.junit.Test

class AvatarControlTest {
    @Test fun takeoverWinsOverTuckAndPauseWinsOverStaleWork() {
        assertEquals(AvatarAction.TALK, avatarAction(false, false, false))
        assertEquals(AvatarAction.SHOW, avatarAction(false, false, true))
        assertEquals(AvatarAction.TAKE_OVER, avatarAction(false, true, true))
        assertEquals(AvatarAction.PAUSE_MENU, avatarAction(true, true, false))
    }

    @Test fun tapAndMargin() {
        assertTrue(hit(50, 50, 50, 50))
        assertTrue(hit(38, 50, 38, 50))
        assertFalse(hit(37, 50, 37, 50))
    }

    @Test fun swipesInBothDirectionsAndNearMiss() {
        assertTrue(hit(0, 0, 100, 100))
        assertTrue(hit(100, 100, 0, 0))
        assertTrue(hit(45, 80, 45, 0))
        assertFalse(hit(0, 70, 70, 0))
        assertFalse(hit(50, 80, 50, 70))
    }

    private fun hit(x: Int, y: Int, u: Int, v: Int) =
        crossesAvatar(x.toFloat(), y.toFloat(), u.toFloat(), v.toFloat(), 40, 40, 20, 20, 2)

    @Test fun volumeRepeatTimeoutAndSessionBoundary() {
        val key = VolumeShortcut()
        assertFalse(key.down(10, 0))
        assertFalse(key.down(30, 1))
        assertFalse(key.down(100, 0))
        assertFalse(key.down(551, 0))
        assertTrue(key.down(1001, 0))
        assertFalse(key.down(1010, 0))
        key.reset()
        assertFalse(key.down(1020, 0))
    }
}
