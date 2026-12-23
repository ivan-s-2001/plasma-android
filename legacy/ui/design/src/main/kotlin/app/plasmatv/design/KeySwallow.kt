package app.plasmatv.design

/**
 * Swallows the rest of one key press after it already did something: the repeats and the KeyUp
 * of a long OK that opened a menu, or every event of the press that woke the screensaver.
 *
 * Why it exists: tv-material `Surface`/`Button`/`Card` click on **any** OK KeyUp when that node
 * itself saw no long press — they do not check that the KeyDown reached them. A long OK opens a
 * menu, focus moves to its first item, the user releases OK and the KeyUp clicks that item. The
 * press is therefore finished above every element, before focus-based dispatch.
 *
 * Pure: the caller passes the Android action, key code and repeat count.
 */
class KeySwallow {
    private var code: Int? = null

    val armed: Boolean get() = code != null

    /** The press of [keyCode] has been used: drop its repeats and its KeyUp. */
    fun arm(keyCode: Int) { code = keyCode }

    /** True when the event must not reach any element. */
    fun filter(down: Boolean, keyCode: Int, repeatCount: Int): Boolean {
        val held = code ?: return false
        if (keyCode != held) return false
        // A new press of the same key: the KeyUp of the armed one never came (another window took it).
        if (down && repeatCount == 0) { code = null; return false }
        if (!down) code = null
        return true
    }
}
