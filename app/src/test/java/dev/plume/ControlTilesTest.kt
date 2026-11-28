package dev.plume

import org.junit.Assert.assertEquals
import org.junit.Test

class ControlTilesTest {
    private val known = listOf("wifi", "sources", "apps", "system", "plume")

    @Test fun nothingSavedShowsEveryTile() {
        assertEquals(known, ControlTiles.parse(null, known, "plume"))
    }

    @Test fun savedOrderDropsUnknownAndRepeatsAndKeepsRequired() {
        assertEquals(listOf("apps", "wifi", "plume"), ControlTiles.parse("apps,wifi,gone,apps", known, "plume"))
    }

    @Test fun requiredTileCannotBeHidden() {
        assertEquals(known, ControlTiles.hide(known, "plume", "plume"))
        assertEquals(known - "apps", ControlTiles.hide(known, "apps", "plume"))
    }

    @Test fun shownTileGoesToTheEnd() {
        assertEquals(listOf("wifi", "plume", "apps"), ControlTiles.show(listOf("wifi", "plume"), "apps"))
        assertEquals(known, ControlTiles.show(known, "apps"))
    }

    @Test fun leftAndRightStayInTheRow() {
        // wifi sources / apps system / plume
        assertEquals(listOf("sources", "wifi", "apps", "system", "plume"), ControlTiles.step(known, known, "wifi", 1, 0))
        assertEquals(known, ControlTiles.step(known, known, "sources", 1, 0)) // end of the row
        assertEquals(known, ControlTiles.step(known, known, "apps", -1, 0)) // start of the row
    }

    @Test fun upAndDownMoveARow() {
        assertEquals(listOf("sources", "apps", "wifi", "system", "plume"), ControlTiles.step(known, known, "wifi", 0, 1))
        assertEquals(listOf("plume", "wifi", "sources", "apps", "system"), ControlTiles.step(known, known, "plume", 0, -2))
        assertEquals(known, ControlTiles.step(known, known, "plume", 0, 1)) // past the end
    }

    @Test fun tilesNotOnScreenKeepComingAfter() {
        val shown = known - "sources" // no inputs on this TV
        assertEquals(listOf("apps", "wifi", "system", "plume", "sources"), ControlTiles.step(known, shown, "wifi", 1, 0))
    }
}
