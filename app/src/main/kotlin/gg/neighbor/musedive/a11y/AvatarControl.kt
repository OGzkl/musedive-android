package gg.neighbor.musedive.a11y

internal enum class AvatarAction { TALK, SHOW, TAKE_OVER, PAUSE_MENU }

internal fun avatarAction(paused: Boolean, busy: Boolean, tucked: Boolean) = when {
    paused -> AvatarAction.PAUSE_MENU
    busy -> AvatarAction.TAKE_OVER
    tucked -> AvatarAction.SHOW
    else -> AvatarAction.TALK
}

/** Segment vs. padded avatar window. Works for a tap (zero length) and for diagonal swipes. */
internal fun crossesAvatar(x: Float, y: Float, endX: Float, endY: Float,
    left: Int, top: Int, width: Int, height: Int, margin: Int): Boolean {
    var first = 0f
    var last = 1f
    fun overlaps(start: Float, end: Float, low: Int, high: Int): Boolean {
        if (start == end) return start >= low && start <= high
        val a = (low - start) / (end - start)
        val b = (high - start) / (end - start)
        first = maxOf(first, minOf(a, b))
        last = minOf(last, maxOf(a, b))
        return first <= last
    }
    return overlaps(x, endX, left - margin, left + width + margin) &&
        overlaps(y, endY, top - margin, top + height + margin)
}

internal class VolumeShortcut {
    private var last: Long? = null
    fun down(time: Long, repeat: Int): Boolean {
        if (repeat != 0) {
            last = null
            return false
        }
        val match = last?.let { time - it in 1L..450L } == true
        last = if (match) null else time
        return match
    }
    fun reset() { last = null }
}
