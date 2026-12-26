package dev.camilo.st2mode.tile

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import dev.camilo.st2mode.R
import dev.camilo.st2mode.St2SelectionStore
import dev.camilo.st2mode.St2Session
import dev.camilo.st2mode.ui.modeIcon
import dev.camilo.st2mode.widget.St2ModeWidget
import dev.camilo.st2mode.widget.isAudioConnected
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/**
 * Quick Settings tile that steps through Off, ANC and Transparency.
 *
 * A tap goes through [St2ModeWidget.requestMode], like a widget tap, so the widget and
 * the live status follow it. The tile shows the last confirmed mode, redraws only while
 * Quick Settings is open, and never opens a control connection just to be shown.
 */
class St2ModeTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listening: Job? = null

    override fun onStartListening() {
        listening?.cancel()
        listening = scope.launch {
            // The status flow emits its current value, which draws the tile the first time.
            merge(bluetoothChanges(), St2SelectionStore(this@St2ModeTileService).modeChanges(),
                St2Session.readyAddress.map { }, St2ModeWidget.status.map { })
                .conflate()
                .collect { refresh() }
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
    }

    override fun onClick() {
        val connected = qsTile?.state != Tile.STATE_UNAVAILABLE
        val mode = tileCommand(connected, St2ModeWidget.pendingMode, St2SelectionStore(this).loadLastKnownMode())
            ?: return
        St2ModeWidget.requestMode(this, mode)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun refresh() {
        val address = St2ModeWidget.targetOrNull(this)?.bondedAddress
        // A BLE session can be ready while the earbuds play audio for another device.
        val connected = address != null &&
            (address.equals(St2Session.readyAddress.first(), ignoreCase = true) || isAudioConnected(this, address))
        show(tileContent(connected, St2SelectionStore(this).loadLastKnownMode(), St2ModeWidget.status.value))
    }

    private fun show(content: TileContent) {
        val tile = qsTile ?: return
        val appName = getString(R.string.launcher_name)
        tile.state = when {
            !content.connected -> Tile.STATE_UNAVAILABLE
            content.active -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.icon = Icon.createWithResource(this, modeIcon(content.mode))
        tile.label = content.mode?.label ?: appName
        tile.subtitle = when {
            !content.connected -> getString(R.string.tile_not_connected)
            content.status != null -> content.status
            content.mode == null -> getString(R.string.no_reading)
            else -> appName
        }
        tile.updateTile()
    }

    private fun bluetoothChanges(): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(Unit)
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
        }
        // Exported because these protected broadcasts come from the Bluetooth process.
        ContextCompat.registerReceiver(
            this@St2ModeTileService, receiver, filter, ContextCompat.RECEIVER_EXPORTED,
        )
        awaitClose { unregisterReceiver(receiver) }
    }
}
