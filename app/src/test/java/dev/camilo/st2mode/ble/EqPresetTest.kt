package dev.camilo.st2mode.ble

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Frames match the device captures in docs/eq-protocol.md. */
class EqPresetTest {
    private fun bytes(vararg values: Int) = values.map { it.toByte() }.toByteArray()

    @Test
    fun commandsMatchCapturedFrames() {
        assertArrayEquals(bytes(0x00, 0x1D, 0x0A, 0x02), Gaia.getSelectedSet())
        assertArrayEquals(bytes(0x00, 0x1D, 0x0A, 0x03, 0x01), Gaia.selectSet(EqPreset.BassPlus.setId))
        assertArrayEquals(bytes(0x00, 0x1D, 0x0A, 0x03, 0x3F), Gaia.selectSet(EqPreset.DuskDsp.setId))
    }

    @Test
    fun duskBandsMatchTheEarbudsReadBack() {
        val readBack = bytes(
            0x00, 0x04, 0xFE, 0xC9, 0x00, 0x1F, 0x03, 0x33, 0x00, 0x00, 0xB4, 0x00, 0x36, 0x04, 0xCC, 0x00, 0x00,
            0x5A, 0x0A, 0x8D, 0x0C, 0xCC, 0x00, 0xFE, 0x68, 0x1F, 0x23, 0x06, 0x66, 0x00, 0x00, 0xB4, 0x2F, 0x3C,
            0x0E, 0x66, 0x00, 0x00, 0xB4,
        )
        assertArrayEquals(bytes(0x00, 0x1D, 0x0A, 0x06) + readBack, Gaia.writeUserBands(DuskDspBands))
    }

    @Test
    fun selectedSetComesFromResponsesAndNotificationsOnly() {
        assertEquals(63, decodeSelectedSet(bytes(0x00, 0x1D, 0x0B, 0x02, 0x3F)))
        assertEquals(1, decodeSelectedSet(bytes(0x00, 0x1D, 0x0A, 0x81, 0x01)))
        // The select-set response carries a status, not the set.
        assertNull(decodeSelectedSet(bytes(0x00, 0x1D, 0x0B, 0x03, 0x01)))
        assertNull(decodeSelectedSet(bytes(0x00, 0x1D, 0x0B, 0x02)))
        assertNull(decodeModeReport(bytes(0x00, 0x1D, 0x0A, 0x81, 0x01)))
    }

    @Test
    fun onlyTheOfferedSetsMapToPresets() {
        assertEquals(EqPreset.Reference, EqPreset.fromSetId(0))
        assertEquals(EqPreset.DuskDsp, EqPreset.fromSetId(63))
        assertNull(EqPreset.fromSetId(3))
    }
}
