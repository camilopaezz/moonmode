package dev.camilo.st2mode.live

import dev.camilo.st2mode.ble.AncMode
import dev.camilo.st2mode.ble.BatteryLevels
import dev.camilo.st2mode.ble.ClientState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveStatusPresentationTest {
    private val now = 1_000_000L
    private val ready = ClientState(status = "connected", ready = true, currentMode = AncMode.Anc)

    @Test fun titleIsTheModeAndTextBothBuds() {
        val content = liveStatusContent(ready.copy(battery = BatteryLevels(82, 64, now), batteryLive = true), now)
        assertEquals(AncMode.Anc, content.mode)
        assertEquals("Noise cancelling", content.title)
        assertEquals("Left 82% · Right 64%", content.text)
        assertEquals("64%", content.chip)
    }

    @Test fun titleSaysWhatIsOff() {
        assertEquals("Noise control off", liveStatusContent(ready.copy(currentMode = AncMode.Off), now).title)
    }

    @Test fun aBudInTheCaseIsUnknown() {
        val content = liveStatusContent(ready.copy(battery = BatteryLevels(0, 71, now), batteryLive = true), now)
        assertEquals("Left – · Right 71%", content.text)
        assertEquals("71%", content.chip)
    }

    @Test fun aSavedReadingIsNotShown() {
        val content = liveStatusContent(ready.copy(battery = BatteryLevels(82, 64, now), batteryLive = false), now)
        assertNull(content.text)
        assertNull(content.chip)
    }

    @Test fun missingBatteryIsExplained() {
        val content = liveStatusContent(ready.copy(batteryMissing = true), now)
        assertEquals("Battery unavailable", content.text)
        assertNull(content.chip)
    }

    @Test fun aLostConnectionSaysWhenItRetries() {
        val content = liveStatusContent(
            ClientState(status = "error", lastKnownMode = AncMode.Anc, battery = BatteryLevels(82, 64, now)), now,
        )
        assertNull(content.mode)
        assertEquals("Not connected", content.title)
        assertEquals("Reconnects when you turn on the screen", content.text)
        assertNull(content.chip)
    }
}
