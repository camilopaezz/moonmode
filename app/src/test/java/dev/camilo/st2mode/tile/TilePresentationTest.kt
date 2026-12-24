package dev.camilo.st2mode.tile

import dev.camilo.st2mode.ble.AncMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TilePresentationTest {
    @Test
    fun tapsCycleOffAncTransparencyAndBackToOff() {
        assertEquals(AncMode.Anc, nextTileMode(AncMode.Off))
        assertEquals(AncMode.Transparency, nextTileMode(AncMode.Anc))
        assertEquals(AncMode.Off, nextTileMode(AncMode.Transparency))
    }

    @Test
    fun unknownOrUnsupportedModeStartsTheCycleAtOff() {
        assertEquals(AncMode.Off, nextTileMode(null))
        assertEquals(AncMode.Off, nextTileMode(AncMode.Wind))
    }

    @Test
    fun quickTapsContinueFromThePendingMode() {
        assertEquals(AncMode.Anc, tileCommand(true, null, AncMode.Off))
        assertEquals(AncMode.Transparency, tileCommand(true, AncMode.Anc, AncMode.Off))
        assertEquals(AncMode.Off, tileCommand(true, AncMode.Transparency, AncMode.Off))
    }

    @Test
    fun disconnectedTapSendsNothing() {
        assertNull(tileCommand(false, null, AncMode.Anc))
        assertNull(tileCommand(false, AncMode.Anc, AncMode.Off))
    }

    @Test
    fun disconnectedTileHidesTheSavedModeAndStatus() {
        val tile = tileContent(false, AncMode.Anc, "Changing to Off…")
        assertFalse(tile.connected)
        assertFalse(tile.active)
        assertNull(tile.mode)
        assertNull(tile.status)
    }

    @Test
    fun connectedTileShowsTheModeAndIsLitUnlessOff() {
        for (mode in listOf(AncMode.Off, AncMode.Anc, AncMode.Transparency)) {
            val tile = tileContent(true, mode, null)
            assertTrue(tile.connected)
            assertEquals(mode, tile.mode)
            assertEquals(mode != AncMode.Off, tile.active)
        }
        assertFalse(tileContent(true, null, null).active)
    }

    @Test
    fun pendingChangeKeepsTheConfirmedMode() {
        val tile = tileContent(true, AncMode.Off, "Changing to ANC…")
        assertEquals(AncMode.Off, tile.mode)
        assertEquals("Changing to ANC…", tile.status)
    }
}
