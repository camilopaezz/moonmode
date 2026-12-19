package dev.camilo.st2mode.ble

/**
 * The EQ sets MoonMode offers: the Moondrop app's presets plus the user's Dusk DSP
 * profile in the custom slot. [setId] is the earbuds' MUSIC_PROCESSING set ID.
 * See docs/eq-protocol.md.
 */
enum class EqPreset(val setId: Int) {
    Reference(0),
    BassPlus(1),
    BassMinus(2),
    DuskDsp(CUSTOM_SET_ID);

    companion object {
        /** IDs 3 and 4 exist on the earbuds but the Moondrop app does not offer them. */
        fun fromSetId(id: Int): EqPreset? = entries.firstOrNull { it.setId == id }
    }
}

/** The earbuds' custom (user) set, which holds the bands written with [Gaia.writeUserBands]. */
const val CUSTOM_SET_ID = 63

/**
 * "ST2 Dusk DSP" by 13jaysan, from Moondrop's community profiles
 * (moondrop://bd1f4108-5041-4b66-84e1-3a5020bc1ec9), as the Moondrop app writes it:
 * bands 0..4, pre-gain −5.18 dB, then per band frequency, Q × 4096, type, gain × 60.
 * Read back byte for byte from the user's earbuds.
 */
/** The Dusk DSP profile's author on Moondrop's community profiles; shown as its credit. */
internal const val DuskDspAuthor = "13jaysan"

internal val DuskDspBands: ByteArray = intArrayOf(
    0x00, 0x04, 0xFE, 0xC9,
    0x00, 0x1F, 0x03, 0x33, 0x00, 0x00, 0xB4, // 31 Hz, Q 0.2, +3.0 dB
    0x00, 0x36, 0x04, 0xCC, 0x00, 0x00, 0x5A, // 54 Hz, Q 0.3, +1.5 dB
    0x0A, 0x8D, 0x0C, 0xCC, 0x00, 0xFE, 0x68, // 2701 Hz, Q 0.8, −6.8 dB
    0x1F, 0x23, 0x06, 0x66, 0x00, 0x00, 0xB4, // 7971 Hz, Q 0.4, +3.0 dB
    0x2F, 0x3C, 0x0E, 0x66, 0x00, 0x00, 0xB4, // 12092 Hz, Q 0.9, +3.0 dB
).map { it.toByte() }.toByteArray()

/** The selected set from a GET response or a set-changed notification; null for anything else. */
internal fun decodeSelectedSet(value: ByteArray): Int? {
    val packet = Gaia.parse(value) ?: return null
    if (packet.commandValue != Gaia.GET_SELECTED_SET_RESPONSE &&
        packet.commandValue != Gaia.SELECTED_SET_NOTIFICATION) return null
    return packet.payload.firstOrNull()?.toInt()?.and(0xFF)
}
