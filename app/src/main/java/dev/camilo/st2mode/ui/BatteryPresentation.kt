package dev.camilo.st2mode.ui

import dev.camilo.st2mode.ble.ClientState

/** Live readings at or below this level are flagged low. */
internal const val LOW_BATTERY_LEVEL = 20

/** What the home screen's battery line shows. `null` from [batteryPresentation] hides the line. */
internal sealed interface BatteryPresentation {
    /**
     * Per-bud levels; `null` means that bud is unknown and keeps its slot as a dash.
     * A [live] reading came from the current session; otherwise it is the saved
     * reading taken at [measuredAt].
     */
    data class Levels(val left: Int?, val right: Int?, val live: Boolean, val measuredAt: Long) : BatteryPresentation {
        /** Only live readings are flagged: the buds may have charged since a saved one. */
        fun isLow(level: Int?): Boolean = live && level != null && level <= LOW_BATTERY_LEVEL
    }

    /** Connected, but the earbuds reported no level for either bud. */
    data object Unavailable : BatteryPresentation
}

/**
 * Applies the widget's rules (0 or missing is unknown, older than a day is gone)
 * and adds the app's states: live versus last known, and an explicit
 * "unavailable" once the current session has an answer with nothing to show.
 */
internal fun batteryPresentation(state: ClientState, now: Long): BatteryPresentation? {
    val levels = state.battery?.takeIf { it.isRecent(now) }
    val live = state.ready && state.batteryLive
    if (live && levels != null) {
        return if (levels.hasShownLevel) {
            BatteryPresentation.Levels(levels.shownLeft, levels.shownRight, live = true, levels.measuredAt)
        } else BatteryPresentation.Unavailable
    }
    if (levels != null && levels.hasShownLevel) {
        return BatteryPresentation.Levels(levels.shownLeft, levels.shownRight, live = false, levels.measuredAt)
    }
    // Wait for this session's answer so the placeholder never flashes while connecting.
    return if (state.ready && state.batteryMissing) BatteryPresentation.Unavailable else null
}
