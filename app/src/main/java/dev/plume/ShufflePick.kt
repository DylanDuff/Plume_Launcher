package dev.plume

/**
 * The order a shuffling wallpaper (Shuffle Your Photos) goes through its items: every item once per round, in a random
 * order, and never the one showing twice in a row when a new round starts. Pure, so it can be tested without Android.
 */
internal object ShufflePick {
    /**
     * The item after [now], and what is left of the round. [round] is the rest of the current round (from the last
     * call); items no longer in [all] drop out of it, and an empty round starts a new one.
     */
    fun next(all: List<String>, round: List<String>, now: String?, shuffle: (List<String>) -> List<String> = { it.shuffled() }): Pair<String?, List<String>> {
        val left = round.filter { it in all && it != now }
        val order = left.ifEmpty {
            // A new round: the one showing goes last, so it never shows twice in a row.
            val fresh = shuffle(all.filter { it != now })
            if (now != null && now in all) fresh + now else fresh
        }
        return order.firstOrNull() to order.drop(1)
    }
}
