package dev.camilo.st2mode.live

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import dev.camilo.st2mode.AppSettings
import dev.camilo.st2mode.MainActivity
import dev.camilo.st2mode.R
import dev.camilo.st2mode.SessionOwner
import dev.camilo.st2mode.St2SelectionStore
import dev.camilo.st2mode.St2Session
import dev.camilo.st2mode.ble.ClientState
import dev.camilo.st2mode.ble.St2GattClient
import dev.camilo.st2mode.ui.modeIcon
import dev.camilo.st2mode.widget.St2ModeWidget
import dev.camilo.st2mode.widget.isAudioConnected
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Starts and stops [St2LiveStatusService]. The service runs while the setting is on
 * and the selected earbuds are connected for audio, unless the user disconnected
 * in the app; reconnecting the earbuds or tapping Connect clears that.
 */
object St2LiveStatus {
    @Volatile private var heldBack = false

    suspend fun sync(context: Context) {
        val app = context.applicationContext
        val target = St2ModeWidget.targetOrNull(app)
        if (heldBack || !AppSettings(app).state.value.liveStatus || target == null ||
            !isAudioConnected(app, target.bondedAddress)) {
            stop(app)
        } else {
            start(app)
        }
    }

    fun userDisconnected(context: Context) {
        heldBack = true
        stop(context.applicationContext)
    }

    fun userConnected() {
        heldBack = false
    }

    /** The earbuds' Classic link came up; the service waits for audio before connecting. */
    internal fun earbudsConnected(context: Context) {
        heldBack = false
        if (AppSettings(context).state.value.liveStatus && St2ModeWidget.targetOrNull(context) != null) {
            start(context.applicationContext)
        }
    }

    internal fun stop(context: Context) {
        context.stopService(Intent(context, St2LiveStatusService::class.java))
    }

    private fun start(context: Context) {
        try {
            ContextCompat.startForegroundService(context, Intent(context, St2LiveStatusService::class.java))
        } catch (_: IllegalStateException) {
            // Background start not allowed right now; the next audio connection or app open retries.
        }
    }
}

/**
 * Holds the shared control session while the earbuds play audio and shows their mode
 * and battery as an Android 16 Live Update, whose chip sits in the status bar.
 *
 * The earbuds never push changes, so this polls, but only while the screen is on,
 * since the chip cannot be seen otherwise: the mode every 2 seconds through
 * [St2Session.setPolling], and the battery every minute. With the screen off the
 * socket stays open and idle. A lost connection is retried when the screen turns
 * on, then at most once a minute while it stays on.
 */
class St2LiveStatusService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var client: St2GattClient? = null
    private val interactive = MutableStateFlow(true)
    private val wake = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private var screenReceiver: BroadcastReceiver? = null
    private var shown: LiveStatusContent? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        // A channel's importance is fixed once created, so the low-importance one has a new ID.
        // LOW is the floor: Android raises a foreground service's MIN notification to LOW.
        OLD_CHANNEL_IDS.forEach(manager::deleteNotificationChannel)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.live_status), NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val content = shown ?: liveStatusContent(ClientState(status = "connecting"), System.currentTimeMillis())
        try {
            startForeground(NOTIFICATION_ID, notification(content), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (_: SecurityException) {
            stopSelf()
            return START_NOT_STICKY
        } catch (_: IllegalStateException) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (job?.isActive == true) {
            wake.tryEmit(Unit)
        } else {
            job = scope.launch {
                try {
                    run()
                } catch (_: SecurityException) {
                    // Bluetooth permission was revoked.
                } finally {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun run() {
        val target = St2ModeWidget.targetOrNull(this) ?: return
        // The Classic link connects a moment before audio does.
        if (!awaitAudio(target.bondedAddress)) return
        val session = St2Session.acquire(this, SessionOwner.LiveStatus).also { client = it }
        session.refreshBonded()
        if (session.state.value.selectedAddress != target.bondedAddress) return

        watchScreenAndAudio(target.bondedAddress)
        scope.launch {
            interactive.collect { St2Session.setPolling(SessionOwner.LiveStatus, it) }
        }
        scope.launch {
            session.state.map { liveStatusContent(it, System.currentTimeMillis()) }
                .distinctUntilChanged()
                .collect(::show)
        }

        var lastAttempt = Long.MIN_VALUE / 2
        var lastBattery = Long.MIN_VALUE / 2
        var attempted = false
        while (true) {
            if (!interactive.value) {
                interactive.first { it }
                // Turning the screen on retries a lost connection right away.
                lastAttempt = Long.MIN_VALUE / 2
            }
            val state = session.state.value
            if (state.selectedAddress != target.bondedAddress) return
            val now = SystemClock.elapsedRealtime()
            if (!state.ready) {
                // Disconnect in the app, or another device selected.
                if (attempted && state.status == "disconnected") return
                if ((state.status == "disconnected" || state.status == "error") &&
                    now - lastAttempt >= RETRY_INTERVAL_MS) {
                    if (!isAudioConnected(this, target.bondedAddress)) return
                    lastAttempt = now
                    attempted = true
                    session.connect(allowScan = false)
                }
            } else {
                attempted = true
                if (now - lastBattery >= BATTERY_INTERVAL_MS) {
                    lastBattery = now
                    session.refreshBatteryAndAwait()
                }
            }
            withTimeoutOrNull(TICK_MS) {
                merge(
                    interactive.drop(1).map { },
                    session.state.map { it.ready to it.status }.distinctUntilChanged().drop(1).map { },
                    wake,
                ).first()
            }
        }
    }

    private suspend fun awaitAudio(address: String): Boolean {
        repeat(AUDIO_WAIT_TRIES) {
            if (isAudioConnected(this, address)) return true
            delay(1_000L)
        }
        return false
    }

    /**
     * Our control socket can keep the Classic link up after audio leaves, so ACL_DISCONNECTED
     * may never come; audio disconnecting stops the service too. The A2DP broadcast is not
     * delivered to manifest receivers, so it is watched here while the service runs.
     */
    private fun watchScreenAndAudio(address: String) {
        interactive.value = getSystemService(PowerManager::class.java).isInteractive
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_ON -> interactive.value = true
                    Intent.ACTION_SCREEN_OFF -> interactive.value = false
                    BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                        val device = IntentCompat.getParcelableExtra(
                            intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java,
                        )
                        if (device?.address.equals(address, ignoreCase = true) &&
                            intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothProfile.STATE_DISCONNECTED
                        ) {
                            job?.cancel()
                        }
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
        }
        // Exported because the A2DP broadcast comes from the Bluetooth process, not the system UID.
        // Every action here is a protected broadcast that other apps cannot send.
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        screenReceiver = receiver
    }

    private fun show(content: LiveStatusContent) {
        shown = content
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(content))
    }

    private fun notification(content: LiveStatusContent): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
        // The same icon shows whether the chip has room for its text or is squeezed to icon-only.
        val ring = LiveStatusIcon.small(this, content.mode, content.left, content.right)
        if (ring != null) builder.setSmallIcon(ring) else builder.setSmallIcon(modeIcon(content.mode))
        builder
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_STATUS)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            // Notification.EXTRA_REQUEST_PROMOTED_ONGOING; public only from SDK 37.
            .addExtras(Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true) })
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && content.chip != null) {
            builder.setShortCriticalText(content.chip)
        }
        return builder.build()
    }

    override fun onDestroy() {
        scope.cancel()
        screenReceiver?.let(::unregisterReceiver)
        screenReceiver = null
        if (client != null) {
            St2Session.setPolling(SessionOwner.LiveStatus, false)
            St2Session.release(SessionOwner.LiveStatus)
            client = null
        }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "live_status_low"
        private val OLD_CHANNEL_IDS = listOf("live_status", "live_status_min")
        private const val NOTIFICATION_ID = 2
        private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
        private const val TICK_MS = 15_000L
        private const val BATTERY_INTERVAL_MS = 60_000L
        private const val RETRY_INTERVAL_MS = 60_000L
        private const val AUDIO_WAIT_TRIES = 20
    }
}

/** Starts the service when the selected earbuds connect and stops it when they leave. */
class St2LiveStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            ?: return
        val selected = St2SelectionStore(context).loadSelectedAddress() ?: return
        if (!device.address.equals(selected, ignoreCase = true)) return
        when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> St2LiveStatus.earbudsConnected(context)
            BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED ->
                if (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothProfile.STATE_CONNECTED) {
                    St2LiveStatus.earbudsConnected(context)
                }
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> St2LiveStatus.stop(context)
        }
    }
}
