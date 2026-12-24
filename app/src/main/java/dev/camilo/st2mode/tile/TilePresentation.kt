package dev.camilo.st2mode.tile

import dev.camilo.st2mode.ble.AncMode
import dev.camilo.st2mode.widgetModes

/** What the Quick Settings tile shows. A null [mode] is unknown; [status] is the widget's in-flight or failure text. */
internal data class TileContent(
    val connected: Boolean,
    val mode: AncMode? = null,
    val status: String? = null,
) {
    /** Lit while the earbuds process outside sound; Off and an unknown mode are not. */
    val active: Boolean get() = mode != null && mode != AncMode.Off
}

/** A saved mode says nothing about earbuds that are away, so a disconnected tile shows none. */
internal fun tileContent(connected: Boolean, lastKnownMode: AncMode?, status: String?): TileContent =
    if (connected) {
        TileContent(true, lastKnownMode?.takeIf { it in widgetModes() }, status?.takeIf { it.isNotBlank() })
    } else {
        TileContent(false)
    }

/** Off, ANC, Transparency, then Off again. An unknown mode starts the cycle at Off. */
internal fun nextTileMode(current: AncMode?): AncMode {
    val modes = widgetModes()
    return modes[(modes.indexOf(current) + 1) % modes.size]
}

/**
 * The mode a tap sends, or null when the earbuds are not connected. A tap during a
 * change continues from the [pending] mode, so quick taps step through the cycle.
 */
internal fun tileCommand(connected: Boolean, pending: AncMode?, lastKnownMode: AncMode?): AncMode? =
    if (connected) nextTileMode(pending ?: lastKnownMode) else null
