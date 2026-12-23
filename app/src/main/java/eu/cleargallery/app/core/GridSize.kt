package eu.cleargallery.app.core

/** How many items an upright phone can show in a row. A wider grid shows more in the same proportion. */
val PER_ROW = 2..6

const val DEFAULT_PER_ROW = 4

/** Tiles per row: as wide as on a grid of 440 dp with [perRow] in a row, but never fewer than [perRow]. */
fun columnsFor(widthDp: Float, perRow: Int = DEFAULT_PER_ROW): Int = maxOf(perRow, (widthDp * perRow / 440).toInt())

/** How a timeline is cut. The width tells a turned phone from another size of the tiles. */
data class Cut(val columns: Int, val widthDp: Float) {
    /**
     * Whether a grid of [widthDp] can show it: always in the width it was made for, also while another
     * size is on its way, and in another width if that has as many columns with [perRow].
     */
    fun fits(widthDp: Float, perRow: Int): Boolean =
        widthDp == this.widthDp || columns == columnsFor(widthDp, perRow)
}

/** How far two fingers have to be spread or pinched for one step. */
private const val SPREAD = 1.25f
private const val PINCHED = 0.8f

/** Two fingers that change the size of the tiles, from [perRow] on. */
class Pinch(perRow: Int) {
    private var size = perRow.coerceIn(PER_ROW)
    private var zoom = 1f

    /** The fingers are [factor] times as far apart as at the last call. Returns the size now, within [PER_ROW]. */
    fun zoomBy(factor: Float): Int {
        zoom *= factor
        val step = when {
            zoom >= SPREAD -> -1
            zoom <= PINCHED -> 1
            else -> return size
        }
        // Also at a limit, so that turning back works at once.
        zoom = 1f
        size = (size + step).coerceIn(PER_ROW)
        return size
    }
}
