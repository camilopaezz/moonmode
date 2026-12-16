package dev.camilo.st2mode

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.os.SystemClock
import android.util.Log
import dev.camilo.st2mode.ble.AncMode
import dev.camilo.st2mode.ble.Gaia
import dev.camilo.st2mode.ble.GaiaClassic
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.MILLISECONDS

internal enum class RfcommDiscoveryPlan(val argument: String) {
    Discover("discover"),
    Events("events"),
    EventsTouch("events-touch"),
    Wind("wind"),
    Restore("restore"),
}

/** Only SDK reads, BASIC notification registration/cancellation, and known ANC SETs. */
internal class RfcommDiscoveryProbe(private val device: BluetoothDevice) {
    fun run(plan: RfcommDiscoveryPlan, requestedMode: String?) {
        log("BEGIN ${plan.argument}")
        var restore: AncMode? = null
        try {
            openSocket().use { link ->
                link.connect()
                if (plan == RfcommDiscoveryPlan.Discover) {
                    discover(link)
                    return
                }
                val original = getMode(link, "starting mode")
                val originalMode = original?.let(AncMode::fromGetPayload)
                if (plan == RfcommDiscoveryPlan.Restore) {
                    val target = AncMode.entries.firstOrNull { it.name == requestedMode && it != AncMode.Wind }
                    if (target == null) {
                        log("Restore requires a previously captured Off, Anc, or Transparency mode")
                    } else if (target == originalMode) {
                        log("RESTORED ${target.label} (already active)")
                    } else {
                        restore = target
                        if (restoreMode(link, target)) restore = null
                    }
                    return
                }
                if (original == null || originalMode == null) {
                    log("Starting mode cannot be restored safely")
                    return
                }
                restore = originalMode
                try {
                    when (plan) {
                        RfcommDiscoveryPlan.Events -> observeEvents(link, originalMode, touch = false)
                        RfcommDiscoveryPlan.EventsTouch -> observeEvents(link, originalMode, touch = true)
                        RfcommDiscoveryPlan.Wind -> tryWind(link, originalMode, original)
                        RfcommDiscoveryPlan.Discover, RfcommDiscoveryPlan.Restore -> error("Already handled")
                    }
                } finally {
                    if (restoreMode(link, originalMode)) restore = null
                }
            }
        } catch (e: IOException) {
            log("I/O ended ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            restore?.let { mode ->
                log("Retrying restoration on a fresh socket")
                try {
                    openSocket().use { link ->
                        link.connect()
                        restoreMode(link, mode)
                    }
                } catch (e: IOException) {
                    log("RESTORE UNCONFIRMED ${mode.label}: ${e.message}")
                }
            }
            log("END ${plan.argument}")
        }
    }

    private fun discover(link: ProbeSocket) {
        discoverFeatures(link)
        link.request("GAIA version", Gaia.FEATURE_BASIC, 0)
        link.request("application version", Gaia.FEATURE_BASIC, 5)
        link.request("variant name", Gaia.FEATURE_BASIC, 4)
        link.request("serial number", Gaia.FEATURE_BASIC, 3)
        link.request("left earbud serial", Gaia.FEATURE_BASIC, 0x14)
        link.request("right earbud serial", Gaia.FEATURE_BASIC, 0x15)
        link.request("protocol version selector", Gaia.FEATURE_BASIC, 0x0C, byteArrayOf(7))
        link.request("audio-curation feature state", Gaia.FEATURE_AUDIO_CURATION, 0)
        link.request("mode count", Gaia.FEATURE_AUDIO_CURATION, 2)
        getMode(link, "current mode")
        link.request("toggle count", Gaia.FEATURE_AUDIO_CURATION, 7)
        link.request("toggle configuration", Gaia.FEATURE_AUDIO_CURATION, 8)
        link.request("scenario configuration", Gaia.FEATURE_AUDIO_CURATION, 0x0A)
        link.request("current ANC switch configuration", Gaia.FEATURE_AUDIO_CURATION, 0x29)
        val ids = link.request("supported batteries", Gaia.FEATURE_BATTERY, 0)
        if (ids == null || ids.isEmpty()) {
            link.request("left/right battery levels", Gaia.FEATURE_BATTERY, 1, byteArrayOf(1, 2))
        } else {
            link.request("advertised battery levels", Gaia.FEATURE_BATTERY, 1, ids)
        }
    }

    private fun discoverFeatures(link: ProbeSocket) {
        var featureCommand = Gaia.CMD_GET_SUPPORTED_FEATURES
        repeat(4) {
            val chunk = link.request("supported features", Gaia.FEATURE_BASIC, featureCommand)
            if (chunk?.firstOrNull() != 1.toByte()) return
            featureCommand = 2 // SDK requests the next chunk while the continuation flag is 1.
        }
        log("Supported feature list exceeded the four-page limit")
    }

    private fun observeEvents(link: ProbeSocket, original: AncMode, touch: Boolean) {
        val attempted = mutableListOf<Int>()
        try {
            link.request("baseline battery levels", Gaia.FEATURE_BATTERY, 1, byteArrayOf(1, 2))
            for (feature in listOf(Gaia.FEATURE_AUDIO_CURATION, Gaia.FEATURE_BATTERY)) {
                attempted += feature
                link.request("register feature %02X".format(feature), Gaia.FEATURE_BASIC, 7, byteArrayOf(feature.toByte()))
            }
            log("SET OBSERVATION BEGIN")
            link.setMode(alternateMode(original))
            link.listen(5_000)
            log("SET OBSERVATION END")
            getMode(link, "mode after known SET")
            if (touch) {
                log("TOUCH OBSERVATION BEGIN durationMs=60000")
                link.listen(60_000)
                log("TOUCH OBSERVATION END")
                Thread.sleep(2_500)
                getMode(link, "mode after touch window")
            }
            link.request("final battery levels", Gaia.FEATURE_BATTERY, 1, byteArrayOf(1, 2))
        } finally {
            for (feature in attempted) {
                try {
                    link.request("cancel feature %02X".format(feature), Gaia.FEATURE_BASIC, 8, byteArrayOf(feature.toByte()))
                } catch (e: IOException) {
                    log("CANCEL feature %02X failed: ${e.message}".format(feature))
                }
            }
        }
    }

    private fun tryWind(link: ProbeSocket, original: AncMode, originalByte: Int) {
        link.setMode(AncMode.Wind)
        link.listen(3_000)
        val first = getMode(link, "mode after Wind SET")
        if (first == originalByte) {
            val reference = alternateMode(original)
            link.setMode(reference)
            link.listen(3_000)
            val referenceByte = getMode(link, "second reference mode")
            if (referenceByte?.let(AncMode::fromGetPayload) == reference) {
                link.setMode(AncMode.Wind)
                link.listen(3_000)
                getMode(link, "mode after Wind SET from second reference")
            }
        }
    }

    private fun restoreMode(link: ProbeSocket, mode: AncMode): Boolean {
        val verified = try {
            link.setMode(mode)
            link.listen(3_000)
            val actual = getMode(link, "restoration check")
            actual?.let(AncMode::fromGetPayload) == mode
        } catch (e: IOException) {
            log("Restore I/O failed: ${e.message}")
            false
        }
        log(if (verified) "RESTORED ${mode.label}" else "RESTORE UNCONFIRMED ${mode.label}")
        return verified
    }

    private fun getMode(link: ProbeSocket, label: String): Int? =
        link.request(label, Gaia.FEATURE_AUDIO_CURATION, Gaia.CMD_GET_CURRENT_MODE)
            ?.firstOrNull()?.toInt()?.and(0xFF)

    private fun alternateMode(original: AncMode): AncMode =
        if (original == AncMode.Off) AncMode.Anc else AncMode.Off

    @SuppressLint("MissingPermission")
    private fun openSocket() = ProbeSocket(device.createRfcommSocketToServiceRecord(GaiaClassic.SPP_UUID))

    private class ProbeSocket(private val socket: BluetoothSocket) : Closeable {
        private val watchdog = Executors.newSingleThreadScheduledExecutor()
        private val ended = CountDownLatch(1)
        private val replies = ArrayBlockingQueue<Gaia.Packet>(32)

        @SuppressLint("MissingPermission")
        fun connect() {
            val start = SystemClock.elapsedRealtime()
            boundedIo("connect", 6_000) { socket.connect() }
            log("CONNECTED in ${SystemClock.elapsedRealtime() - start} ms")
            Thread(::read, "st2-discovery-rx").apply { isDaemon = true; start() }
        }

        private fun read() {
            try {
                val reader = GaiaClassic.Reader()
                val input = socket.inputStream
                val buffer = ByteArray(1024)
                while (true) {
                    val size = input.read(buffer)
                    if (size < 0) return
                    val bytes = buffer.copyOf(size)
                    log("RX wire ${hex(bytes)}")
                    for (body in reader.feed(bytes)) {
                        val packet = Gaia.parse(body) ?: continue
                        when ((packet.commandValue shr 7) and 3) {
                            Gaia.TYPE_NOTIFICATION -> log("NOTIFY ${hex(body)}")
                            Gaia.TYPE_RESPONSE, 3 -> replies.offer(packet)
                        }
                    }
                }
            } catch (e: IOException) {
                log("Reader ended: ${e.message}")
            } finally {
                ended.countDown()
            }
        }

        fun request(label: String, feature: Int, command: Int, payload: ByteArray = byteArrayOf()): ByteArray? {
            val request = Gaia.commandValue(feature, Gaia.TYPE_COMMAND, command)
            val response = Gaia.commandValue(feature, Gaia.TYPE_RESPONSE, command)
            val error = Gaia.commandValue(feature, 3, command)
            replies.clear()
            write(label, Gaia.frame(request, payload))
            val deadline = SystemClock.elapsedRealtime() + 2_000
            while (true) {
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0) break
                val reply = replies.poll(remaining, MILLISECONDS) ?: break
                if (reply.commandValue == response) return reply.payload
                if (reply.commandValue == error) {
                    log("ERROR $label ${hex(reply.payload)}")
                    return null
                }
            }
            log("TIMEOUT $label")
            return null
        }

        fun setMode(mode: AncMode) = write("SET ${mode.label}", Gaia.setMode(mode.setCode))

        private fun write(label: String, body: ByteArray) {
            if (ended.count == 0L) throw IOException("socket reader exited")
            val bytes = GaiaClassic.frame(body)
            log("TX wire ${hex(bytes)} [$label]")
            boundedIo("write", 2_000) { socket.outputStream.write(bytes) }
        }

        fun listen(ms: Long) {
            if (ended.await(ms, MILLISECONDS)) throw IOException("socket reader exited")
        }

        private fun boundedIo(operation: String, timeoutMs: Long, action: () -> Unit) {
            val timeout = watchdog.schedule({
                log("I/O TIMEOUT $operation")
                runCatching { socket.close() }
            }, timeoutMs, MILLISECONDS)
            try {
                action()
            } finally {
                timeout.cancel(false)
            }
        }

        override fun close() {
            watchdog.shutdownNow()
            runCatching { socket.close() }
            log("SOCKET CLOSED")
        }
    }

    private companion object {
        fun hex(bytes: ByteArray) = bytes.joinToString(" ") { "%02X".format(it) }
        fun log(message: String) { Log.i("st2-discovery", message) }
    }
}
