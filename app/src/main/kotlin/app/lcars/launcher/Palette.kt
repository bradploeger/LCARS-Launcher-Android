package app.lcars.launcher

/** A color scheme. Every color in it must stay readable with black text on top. */
class Palette(
    val name: String,
    val primary: Int,
    val secondary: Int,
    val highlight: Int,
    val text: Int,
    val buttons: IntArray,
) {
    /** The same app always gets the same color, so it can be found by color. */
    fun colorFor(key: String): Int = buttons[Math.floorMod(key.hashCode(), buttons.size)]

    companion object {
        private fun c(rgb: Int) = rgb or (0xFF shl 24)

        val ALL = listOf(
            Palette(
                "Galaxy Class", c(0xFF9900), c(0xCC99CC), c(0xFFCC66), c(0xFF9900),
                intArrayOf(c(0xFF9900), c(0xFFCC99), c(0xCC99CC), c(0x9999FF), c(0xDD7766), c(0xFFCC66)),
            ),
            Palette(
                "Sovereign Class", c(0x6699FF), c(0x99AADD), c(0xDDEEFF), c(0x99CCFF),
                intArrayOf(c(0x6699FF), c(0x99CCFF), c(0x99AADD), c(0xBBCCEE), c(0xE7A34A), c(0x77BBCC)),
            ),
            Palette(
                "Intrepid Class", c(0x99CCAA), c(0xCC99BB), c(0xFFDD99), c(0xFFCC88),
                intArrayOf(c(0x99CCAA), c(0xFFCC88), c(0xCC99BB), c(0x88BBCC), c(0xE59866), c(0xBBAADD)),
            ),
            // Golds and oranges, as in Lower Decks.
            Palette(
                "California Class", c(0xFFAA44), c(0xFFCC99), c(0xFFEECC), c(0xFFAA44),
                intArrayOf(c(0xFFAA44), c(0xFFEECC), c(0xFF9911), c(0xFFCC99), c(0xFF7700), c(0xDD6611)),
            ),
            // Blue-grays with red and cyan accents, as in Picard.
            Palette(
                "Constitution-III Class", c(0x9FA5BD), c(0x7A82A0), c(0xE7432A), c(0xC3C9DD),
                intArrayOf(c(0x9FA5BD), c(0x37A6D1), c(0x7A82A0), c(0x6EC6E0), c(0xE7432A), c(0xD5DAE8)),
            ),
            // The deeper blue of the Defiant's displays, with grays and warm accents.
            Palette(
                "Defiant Class", c(0x6666FF), c(0x9999CC), c(0xFF9966), c(0x9999FF),
                intArrayOf(c(0x6666FF), c(0x9999CC), c(0xA0A0A8), c(0x9999FF), c(0xCC6666), c(0xFF9966)),
            ),
            Palette(
                "Red alert", c(0xFF5544), c(0xFF9988), c(0xFFFFFF), c(0xFF7766),
                intArrayOf(c(0xFF5544), c(0xFF9988), c(0xFFCCC4), c(0xFF7755), c(0xE8E0DD), c(0xEE8877)),
            ),
        )
    }
}
