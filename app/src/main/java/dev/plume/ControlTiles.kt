package dev.plume

/**
 * The control center's tiles: which show and in what order. Plain lists of keys, so the rules need no Android to be
 * tested; ControlCenter turns the keys into tiles. The tiles sit in a grid [COLUMNS] wide, filled row by row.
 */
internal object ControlTiles {
    const val COLUMNS = 2

    /** The saved list ("wifi,apps,plume") without unknown or repeated keys, or every tile. [required] is always shown. */
    fun parse(saved: String?, known: List<String>, required: String): List<String> {
        val order = saved?.split(',')?.filter { it in known }?.distinct() ?: known
        return if (required in order) order else order + required
    }

    /** [key] off the grid; [required] stays. */
    fun hide(order: List<String>, key: String, required: String) = if (key == required) order else order - key

    /** [key] back on the grid, at the end. */
    fun show(order: List<String>, key: String) = if (key in order) order else order + key

    /**
     * [key] moved one place across ([dx]) or one row down or up ([dy]) in [shown], the tiles on screen. Left and Right
     * stay in the row; a move past either end leaves the order as it is. Keys of [order] not on screen keep their place
     * after the ones that are.
     */
    fun step(order: List<String>, shown: List<String>, key: String, dx: Int, dy: Int, columns: Int = COLUMNS): List<String> {
        val at = shown.indexOf(key)
        if (at < 0) return order
        val to = at + dx + dy * columns
        if (to !in shown.indices || (dx != 0 && to / columns != at / columns)) return order
        val moved = shown.toMutableList().apply { removeAt(at); add(to, key) }
        return moved + order.filter { it !in shown }
    }
}
