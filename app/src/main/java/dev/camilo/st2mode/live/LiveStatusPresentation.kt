package dev.camilo.st2mode.live

import dev.camilo.st2mode.ble.AncMode
import dev.camilo.st2mode.ble.ClientState

/**
 * What the live status notification shows. [chip] is the status-bar chip text next
 * to the mode icon; null leaves the chip with the icon alone.
 */
internal data class LiveStatusContent(
    val mode: AncMode?,
    val title: String,
    val text: String?,
    val chip: String?,
    val left: Int? = null,
    val right: Int? = null,
)

/** The notification title for a mode; "Off" alone does not say what is off. */
internal fun liveStatusTitle(mode: AncMode): String = when (mode) {
    AncMode.Off -> "Noise control off"
    AncMode.Anc -> "Noise cancelling"
    AncMode.Transparency -> "Transparency"
    AncMode.Wind -> "Wind reduction"
}

/**
 * The chip carries the lower bud's level, since that bud runs out first; the icon
 * carries the mode. Only live readings are shown: a saved one may be hours old.
 */
internal fun liveStatusContent(state: ClientState, now: Long): LiveStatusContent {
    if (!state.ready) {
        val title = when (state.status) {
            "connecting", "scanning" -> "Connecting…"
            else -> "Not connected"
        }
        val text = if (state.status == "error") "Reconnects when you turn on the screen" else null
        return LiveStatusContent(null, title, text, null)
    }
    val mode = state.currentMode
    val levels = state.battery?.takeIf { state.batteryLive && it.isRecent(now) }
    val left = levels?.shownLeft
    val right = levels?.shownRight
    val lowest = listOfNotNull(left, right).minOrNull()
    val text = if (left == null && right == null) {
        if (state.batteryMissing) "Battery unavailable" else null
    } else {
        "Left ${left?.let { "$it%" } ?: "–"} · Right ${right?.let { "$it%" } ?: "–"}"
    }
    return LiveStatusContent(
        mode = mode,
        title = mode?.let(::liveStatusTitle) ?: "Reading mode…",
        text = text,
        chip = lowest?.let { "$it%" },
        left = left,
        right = right,
    )
}
