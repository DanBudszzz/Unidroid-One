package dev.unidroid.player

/**
 * One finger as the mouse of a PC. A finger is suddenly there and pressing; a mouse is over a button before it is pressed,
 * and still there afterwards. Games that only take a click on what was already highlighted never react to a finger.
 * So the pointer moves first, is pressed a moment later, for as long as a game needs to notice it, and stays.
 * Knows nothing of Android: [later] runs something after so many milliseconds, [send] moves, presses or releases.
 */
class FingerMouse(private val later: (Long, () -> Unit) -> Unit, private val send: (Action, Float, Float) -> Unit) {
    enum class Action { HOVER, PRESS, DRAG, RELEASE }
    private var number = 0; private var x = 0f; private var y = 0f
    private var down = false; private var pressed = false; private var since = 0L

    fun down(px: Float, py: Float, now: Long) {
        if (pressed) release()                            // the last tap isn't over yet
        val mine = ++number; x = px; y = py; down = true; since = now
        send(Action.HOVER, x, y)
        later(BEFORE) { if (mine == number) press() }
    }
    fun move(px: Float, py: Float) {
        x = px; y = py; if (!down) return
        send(if (pressed) Action.DRAG else Action.HOVER, x, y)
    }
    fun up(px: Float, py: Float, now: Long) {
        if (!down) return
        x = px; y = py; down = false; val mine = number; val rest = BEFORE + HELD - (now - since)
        if (rest <= 0) release() else later(rest) { if (mine == number) release() }
    }
    /** The gesture is taken away, as when a call comes in. */
    fun cancel() { down = false; number++; if (pressed) release() }

    private fun press() { if (!pressed) { pressed = true; send(Action.PRESS, x, y) } }
    private fun release() { if (!pressed) return; pressed = false; send(Action.RELEASE, x, y); send(Action.HOVER, x, y) }

    companion object {
        const val BEFORE = 45L     // two pictures at 45 a second
        const val HELD = 60L
    }
}
