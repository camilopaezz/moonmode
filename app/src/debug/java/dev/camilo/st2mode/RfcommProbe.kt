package dev.camilo.st2mode

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import dev.camilo.st2mode.ble.Gaia
import dev.camilo.st2mode.ble.GaiaClassic
import dev.camilo.st2mode.widget.St2ModeWidget
import java.io.IOException

/**
 * Debug-only RFCOMM session probe. It reads mode, battery and EQ, and can register
 * GAIA notifications. It sends a SET only for `preset:<id>`, `writeback` and
 * `bandgain`, on request.
 *
 * adb shell am start -n dev.camilo.st2mode.dev/dev.camilo.st2mode.RfcommProbeActivity \
 *   --es plan "poll:600:2000" [--es address AA:BB:..]
 *
 * Plan steps, comma separated:
 * - poll:<seconds>:<intervalMs>  GET mode every interval, battery every 30 s
 * - idle:<seconds>               no traffic, socket left open
 * - get                          one GET mode and one battery read
 * - sub                          register audio-curation (08) and battery (0D) events
 * - listen:<seconds>             no requests; log unsolicited packets
 * - eq                           supported features, then MUSIC_PROCESSING (05) reads:
 *                                EQ state, presets, selected set, band count, every user band
 * - subeq                        register MUSIC_PROCESSING (05) events
 * - preset:<id>                  SET the selected EQ set (0 off, 63 user), then read it back
 * - writeback                    read the user bands, write the identical bytes back with
 *                                command 06, then read again; the sound does not change
 * - bandgain:<band>:<dB>         change one user band's gain, read back, wait 2 s, then
 *                                write the original block back and read again
 *
 * Every TX/RX frame and the socket's end are logged under the `st2-probe` tag.
 */
class RfcommProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startForegroundService(Intent(this, RfcommProbeService::class.java).putExtras(intent))
        finish()
    }
}

/**
 * Starts the widget's command service the way a widget tap does, for adb testing:
 * adb shell am start -n dev.camilo.st2mode.dev/dev.camilo.st2mode.WidgetCommandProbeActivity --es mode Anc
 */
class WidgetCommandProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = decodeWidgetMode(intent.getStringExtra("mode"))
        if (mode != null) startForegroundService(St2ModeWidget.commandIntent(this, mode))
        finish()
    }
}

class RfcommProbeService : Service() {
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var stopped = false
    private var worker: Thread? = null
    private var openedAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("probe", "Probe", NotificationManager.IMPORTANCE_LOW))
        startForeground(
            2,
            Notification.Builder(this, "probe").setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("RFCOMM probe").setOngoing(true).build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        if (worker?.isAlive == true) {
            log("already running")
            return START_NOT_STICKY
        }
        val plan = intent?.getStringExtra("plan") ?: "get"
        val address = intent?.getStringExtra("address") ?: St2SelectionStore(this).loadSelectedAddress()
            ?: bondedSpaceTravel()
        worker = Thread({ run(address, plan) }, "st2-probe").apply { start() }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun run(address: String?, plan: String) {
        try {
            if (address == null) { log("no address"); return }
            val adapter = getSystemService(BluetoothManager::class.java).adapter
            val device = adapter.getRemoteDevice(address)
            log("plan=$plan")
            val start = SystemClock.elapsedRealtime()
            val s = device.createRfcommSocketToServiceRecord(GaiaClassic.SPP_UUID)
            socket = s
            s.connect()
            openedAt = SystemClock.elapsedRealtime()
            log("connected connectMs=${openedAt - start}")
            startReader(s)
            for (step in plan.split(',')) {
                if (stopped) break
                val parts = step.trim().split(':')
                log("step ${parts.joinToString(":")}")
                when (parts[0]) {
                    "poll" -> {
                        val until = SystemClock.elapsedRealtime() + parts[1].toLong() * 1000
                        val interval = parts.getOrNull(2)?.toLong() ?: 2000L
                        var lastBattery = 0L
                        while (!stopped && SystemClock.elapsedRealtime() < until) {
                            send(Gaia.getCurrentMode())
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastBattery >= 30_000) {
                                Thread.sleep(150)
                                send(Gaia.getBatteryLevels())
                                lastBattery = now
                            }
                            Thread.sleep(interval)
                        }
                    }
                    "idle", "listen" -> sleepUnlessStopped(parts[1].toLong() * 1000)
                    "get" -> {
                        send(Gaia.getCurrentMode()); Thread.sleep(500)
                        send(Gaia.getBatteryLevels()); Thread.sleep(500)
                    }
                    "sub" -> {
                        send(Gaia.frame(Gaia.commandValue(0, 0, 7), byteArrayOf(8))); Thread.sleep(800)
                        send(Gaia.frame(Gaia.commandValue(0, 0, 7), byteArrayOf(13))); Thread.sleep(800)
                    }
                    "eq" -> readEq()
                    "subeq" -> {
                        send(Gaia.frame(Gaia.commandValue(0, 0, 7), byteArrayOf(EQ_FEATURE.toByte()))); Thread.sleep(800)
                    }
                    "preset" -> {
                        send(eqCommand(3, byteArrayOf(parts[1].toInt().toByte()))); Thread.sleep(800)
                        send(eqCommand(2)); Thread.sleep(500)
                    }
                    "writeback" -> writeBack()
                    "bandgain" -> changeAndRestore(parts[1].toInt(), parts[2].toDouble())
                    else -> log("unknown step")
                }
            }
            log("plan done aliveMs=${SystemClock.elapsedRealtime() - openedAt}")
        } catch (e: Exception) {
            log("worker ended ${e.javaClass.simpleName}: ${e.message} aliveMs=${aliveMs()}")
        } finally {
            runCatching { socket?.close() }
            stopSelf()
        }
    }

    @Volatile private var userBandCount = -1

    /** Read-only EQ survey. Band reads are chunked by 7, as the official app does. */
    private fun readEq() {
        send(Gaia.getSupportedFeatures()); Thread.sleep(500)
        for (command in intArrayOf(0, 1, 2, 4)) { send(eqCommand(command)); Thread.sleep(500) }
        val count = userBandCount
        if (count <= 0) { log("EQ no user band count; skipping band reads"); return }
        var start = 0
        while (start < count) {
            val end = minOf(start + 6, count - 1)
            send(eqCommand(5, byteArrayOf(start.toByte(), end.toByte()))); Thread.sleep(600)
            start = end + 1
        }
    }

    @Volatile private var lastBandData: ByteArray? = null

    /** Writes back exactly what the earbuds reported, so a failed write cannot change the curve. */
    private fun writeBack() {
        lastBandData = null
        send(eqCommand(4)); Thread.sleep(500)
        val count = userBandCount
        if (count !in 1..7) { log("writeback skipped: band count $count"); return }
        send(eqCommand(5, byteArrayOf(0, (count - 1).toByte()))); Thread.sleep(800)
        val data = lastBandData
        if (data == null || data.size != count * 7 + 4) {
            log("writeback skipped: unexpected read ${data?.size} bytes"); return
        }
        send(eqCommand(6, data)); Thread.sleep(1000)
        send(eqCommand(5, byteArrayOf(0, (count - 1).toByte()))); Thread.sleep(800)
        log("writeback readback ${if (lastBandData?.contentEquals(data) == true) "IDENTICAL" else "DIFFERENT"}")
    }

    /** Reads the whole user block, or null if it is not the expected size. */
    private fun readUserBlock(): ByteArray? {
        lastBandData = null
        send(eqCommand(4)); Thread.sleep(500)
        val count = userBandCount
        if (count !in 1..7) { log("block read: band count $count"); return null }
        send(eqCommand(5, byteArrayOf(0, (count - 1).toByte()))); Thread.sleep(800)
        return lastBandData?.takeIf { it.size == count * 7 + 4 }
    }

    /** Changes one band's gain, verifies it, and always writes the original block back. */
    private fun changeAndRestore(band: Int, gainDb: Double) {
        val original = readUserBlock() ?: run { log("bandgain skipped: unexpected read"); return }
        val count = original[1] + 1
        if (band !in 0 until count) { log("bandgain skipped: band $band of $count"); return }
        val changed = original.copyOf()
        val at = 4 + band * 7 + 5
        val raw = Math.round(gainDb * 60).toInt()
        changed[at] = (raw shr 8).toByte()
        changed[at + 1] = raw.toByte()
        try {
            send(eqCommand(6, changed)); Thread.sleep(1000)
            send(eqCommand(5, byteArrayOf(0, (count - 1).toByte()))); Thread.sleep(800)
            log("bandgain readback ${if (lastBandData?.contentEquals(changed) == true) "MATCHES CHANGE" else "DOES NOT MATCH CHANGE"}")
            Thread.sleep(2000)
        } finally {
            send(eqCommand(6, original)); Thread.sleep(1000)
            send(eqCommand(5, byteArrayOf(0, (count - 1).toByte()))); Thread.sleep(800)
            log("bandgain restore ${if (lastBandData?.contentEquals(original) == true) "RESTORED" else "NOT RESTORED"}")
        }
    }

    private fun eqCommand(command: Int, payload: ByteArray = byteArrayOf()) =
        Gaia.frame(Gaia.commandValue(EQ_FEATURE, Gaia.TYPE_COMMAND, command), payload)

    /** Logs a readable line for MUSIC_PROCESSING responses and notifications. */
    private fun describeEq(frame: ByteArray) {
        if (frame.size < 4) return
        val value = ((frame[2].toInt() and 0xFF) shl 8) or (frame[3].toInt() and 0xFF)
        if (value shr 9 != EQ_FEATURE) return
        val type = (value shr 7) and 3
        val command = value and 0x7F
        val data = frame.copyOfRange(4, frame.size).map { it.toInt() and 0xFF }
        val kind = when (type) { 1 -> "notification"; 2 -> "response"; 3 -> "error"; else -> "command" }
        val text = when {
            type == 3 -> "status=${data.firstOrNull()}"
            type == 2 && command == 0 -> "eqState=${data.firstOrNull()} (1 present)"
            type == 2 && command == 1 -> "presets=${data.drop(1)}"
            type == 2 && command == 2 -> "selectedSet=${data.firstOrNull()} (0 off, 63 user)"
            type == 2 && command == 4 -> "userBands=${data.firstOrNull()}".also {
                userBandCount = data.firstOrNull() ?: -1
            }
            type == 2 && command == 5 -> describeBands(data).also {
                lastBandData = frame.copyOfRange(4, frame.size)
            }
            type == 1 && command == 1 -> "selectedSet=${data.firstOrNull()}"
            else -> "data=$data"
        }
        log("EQ $kind cmd=$command $text")
    }

    /**
     * `[start][end][preGain: 2]` then 7 bytes per band, all big-endian: frequency in Hz,
     * Q × 4096, filter type, gain in dB × 60 (signed). Pre-gain is dB × 60 (signed).
     * Older firmware omits the pre-gain; the band count decides which layout arrived.
     */
    private fun describeBands(data: List<Int>): String {
        if (data.size < 2) return "short=$data"
        val count = data[1] - data[0] + 1
        fun u16(i: Int) = (data[i] shl 8) or data[i + 1]
        fun s16(i: Int) = u16(i).let { if (it >= 0x8000) it - 0x10000 else it }
        val hasPreGain = data.size >= count * 7 + 4
        val sb = StringBuilder("bands ${data[0]}..${data[1]}")
        if (hasPreGain) sb.append(" preGain=%.2fdB".format(java.util.Locale.ROOT, s16(2) / 60.0))
        var offset = if (hasPreGain) 4 else 2
        for (band in data[0]..data[1]) {
            if (offset + 7 > data.size) { sb.append(" | truncated"); break }
            sb.append(" | #$band f=${u16(offset)}Hz q=%.3f type=${data[offset + 4]} g=%.2fdB"
                .format(java.util.Locale.ROOT, u16(offset + 2) / 4096.0, s16(offset + 5) / 60.0))
            offset += 7
        }
        return sb.toString()
    }

    @SuppressLint("MissingPermission")
    private fun bondedSpaceTravel(): String? =
        getSystemService(BluetoothManager::class.java).adapter.bondedDevices
            .firstOrNull { it.name?.contains("SPACE TRAVEL", ignoreCase = true) == true }?.address

    private fun startReader(s: BluetoothSocket) {
        Thread({
            val parser = GaiaClassic.Reader()
            val buf = ByteArray(1024)
            try {
                val input = s.inputStream
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) { log("rx EOF aliveMs=${aliveMs()}"); break }
                    parser.feed(buf.copyOf(n)).forEach { log("RX ${hex(it)}"); describeEq(it) }
                }
            } catch (e: IOException) {
                log("rx closed ${e.message} aliveMs=${aliveMs()}")
            }
        }, "st2-probe-rx").apply { isDaemon = true; start() }
    }

    private fun send(ble: ByteArray) {
        log("TX ${hex(ble)}")
        socket!!.outputStream.write(GaiaClassic.frame(ble))
    }

    private fun sleepUnlessStopped(ms: Long) {
        val until = SystemClock.elapsedRealtime() + ms
        while (!stopped && SystemClock.elapsedRealtime() < until) Thread.sleep(500)
    }

    private fun aliveMs() = if (openedAt == 0L) -1 else SystemClock.elapsedRealtime() - openedAt

    private fun hex(b: ByteArray) = b.joinToString(" ") { "%02X".format(it) }

    private fun log(message: String) { Log.i("st2-probe", message) }

    private companion object {
        const val EQ_FEATURE = 5
    }

    override fun onDestroy() {
        stopped = true
        runCatching { socket?.close() }
        log("service destroyed aliveMs=${aliveMs()}")
        super.onDestroy()
    }
}
