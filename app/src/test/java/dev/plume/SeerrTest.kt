package dev.plume

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeerrTest {
    private fun movie(id: Int, title: String, year: Int?, original: String = title) = Seerr.Hit(id, "movie", title, original, year)
    private fun tv(id: Int, title: String, year: Int?) = Seerr.Hit(id, "tv", title, title, year)

    @Test fun oneClearMatchOfTheRightKind() {
        val hits = listOf(movie(1, "The Matrix", 1999), tv(2, "The Matrix", 2003), movie(3, "The Matrix Reloaded", 2003))
        assertEquals(1, Seerr.match(hits, "movie", "The Matrix", null))
        assertEquals(2, Seerr.match(hits, "tv", "the matrix", null))
    }

    @Test fun punctuationAndOriginalTitlesStillMatch() {
        assertEquals(4, Seerr.match(listOf(movie(4, "Spider-Man: No Way Home", 2021)), "movie", "Spider Man No Way Home", null))
        assertEquals(5, Seerr.match(listOf(movie(5, "Spirited Away", 2001, original = "千と千尋の神隠し")), "movie", "千と千尋の神隠し", null))
    }

    @Test fun theYearPicksAmongRemakesAndNoYearRefusesToGuess() {
        val hits = listOf(movie(6, "Dune", 1984), movie(7, "Dune", 2021))
        assertEquals(7, Seerr.match(hits, "movie", "Dune", 2021))
        assertNull("two could be it", Seerr.match(hits, "movie", "Dune", null))
        assertNull("none of that year, and two otherwise", Seerr.match(hits, "movie", "Dune", 2000))
    }

    @Test fun aYearWithNoMatchFallsBackToTheOnlyTitle() {
        // Apps often give the episode's or a re-release's year: one title of that name is still it.
        assertEquals(8, Seerr.match(listOf(movie(8, "Heat", 1995)), "movie", "Heat", 2017))
    }

    @Test fun noMatchGivesNoScore() {
        assertNull(Seerr.match(listOf(movie(9, "Heat", 1995)), "tv", "Heat", null))
        assertNull(Seerr.match(emptyList(), "movie", "Heat", null))
    }

    @Test fun onlyTitlesSeerrIsNotGettingCanBeRequested() {
        for (s in listOf(Seerr.STATUS_NONE, Seerr.STATUS_UNKNOWN, Seerr.STATUS_DELETED)) org.junit.Assert.assertTrue(Seerr.requestable(s))
        for (s in listOf(Seerr.STATUS_PENDING, Seerr.STATUS_PROCESSING, Seerr.STATUS_PARTIAL, Seerr.STATUS_AVAILABLE, Seerr.STATUS_BLACKLISTED))
            org.junit.Assert.assertFalse(Seerr.requestable(s))
    }

    @Test fun bothScoresAreSavedAndReadBack() {
        val (scores, at) = Seerr.parseCached(Seerr.saved(Seerr.Scores(94, 71), 123L))!!
        assertEquals(94, scores!!.critics)
        assertEquals(71, scores.audience)
        assertEquals(123L, at)
        assertEquals(true, scores.pick(audience = false)!!.fresh)
        assertEquals(71, scores.pick(audience = true)!!.percent)
    }

    @Test fun aMissingScoreStaysMissing() {
        val (scores, _) = Seerr.parseCached(Seerr.saved(Seerr.Scores(null, 45), 1L))!!
        assertNull(scores!!.pick(audience = false))
        assertEquals(false, scores.pick(audience = true)!!.fresh)
        assertNull(Seerr.parseCached(Seerr.saved(null, 7L))!!.first)
    }

    @Test fun anAnswerSavedBeforeAudienceScoresIsAskedAgain() {
        assertNull(Seerr.parseCached("88,1700000000000"))
        assertNull(Seerr.parseCached("garbage"))
    }
}
