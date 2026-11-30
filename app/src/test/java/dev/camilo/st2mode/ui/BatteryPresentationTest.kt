package dev.camilo.st2mode.ui

import dev.camilo.st2mode.ble.BatteryLevels
import dev.camilo.st2mode.ble.ClientState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryPresentationTest {
    private val now = 10_000_000L
    private val connected = ClientState(status = "connected", ready = true)

    @Test
    fun liveReadingShowsBothBudsAtFullStrength() {
        val line = batteryPresentation(connected.copy(battery = BatteryLevels(82, 64, now), batteryLive = true), now)
        assertEquals(BatteryPresentation.Levels(82, 64, live = true, now), line)
    }

    @Test
    fun unknownOrZeroBudKeepsItsSlotEmpty() {
        val line = batteryPresentation(connected.copy(battery = BatteryLevels(0, 64, now), batteryLive = true), now)
        assertEquals(BatteryPresentation.Levels(null, 64, live = true, now), line)
    }

    @Test
    fun liveReadingWithNoBudsIsUnavailable() {
        val state = connected.copy(battery = BatteryLevels(null, 0, now), batteryLive = true)
        assertEquals(BatteryPresentation.Unavailable, batteryPresentation(state, now))
    }

    @Test
    fun unansweredRequestIsUnavailableOnlyOnceTheSessionGaveUp() {
        assertNull(batteryPresentation(connected, now))
        assertEquals(BatteryPresentation.Unavailable, batteryPresentation(connected.copy(batteryMissing = true), now))
    }

    @Test
    fun savedReadingIsLastKnownEvenWhileANewSessionWaits() {
        val saved = BatteryLevels(82, 64, now - 60_000)
        for (state in listOf(ClientState(battery = saved), connected.copy(battery = saved),
            connected.copy(battery = saved, batteryMissing = true), ClientState(battery = saved, batteryLive = true))) {
            assertEquals(BatteryPresentation.Levels(82, 64, live = false, now - 60_000), batteryPresentation(state, now))
        }
    }

    @Test
    fun readingsOlderThanADayDisappear() {
        val old = BatteryLevels(82, 64, now - BatteryLevels.MAX_AGE_MS - 1)
        assertNull(batteryPresentation(ClientState(battery = old), now))
        assertNull(batteryPresentation(connected.copy(battery = old, batteryLive = true), now))
        assertNull(batteryPresentation(ClientState(battery = BatteryLevels(0, null, now)), now))
        assertNull(batteryPresentation(ClientState(), now))
    }

    @Test
    fun onlyLiveReadingsAreFlaggedLow() {
        val live = BatteryPresentation.Levels(20, 21, live = true, now)
        assertTrue(live.isLow(20))
        assertFalse(live.isLow(21))
        assertFalse(live.isLow(null))
        assertFalse(live.copy(live = false).isLow(12))
    }
}
