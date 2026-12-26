package dev.camilo.st2mode

import android.content.Context
import dev.camilo.st2mode.ble.St2GattClient
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Process-scoped owner of the single [St2GattClient].
 *
 * Activity, widget command service, and refresh worker share this so they never open
 * competing control connections. This matters most for RFCOMM: the earbuds serve one
 * SPP connection at a time, so a second socket would drop the first. [acquire] creates the client on first use;
 * [release] closes the worker only when the last owner drops its ref.
 *
 * Polling goes through [setPolling], never [St2GattClient.setPollingEnabled]
 * directly: a resumed [MainActivity] and the live status service while the screen is
 * on each ask for it, and the client polls while either does. A widget service and
 * the refresh worker leave polling off.
 *
 * The widget validates permissions and the bonded selection before starting its
 * foreground service. Missing setup opens [MainActivity] directly
 * through an activity PendingIntent, not a background activity-launch trampoline.
 *
 * The service acquires this client, connects without scan fallback (RFCOMM, then a
 * confirmed BLE endpoint) and waits for the individual SET write to finish. Its attempt has a timeout and it releases its ref
 * when destroyed. It never changes polling or the activity's selected device.
 * The periodic widget worker uses explicit bounded mode/battery reads without
 * enabling polling and releases its reference when the refresh ends.
 *
 * If Activity is still resumed it may have polling on; that is fine. If Activity
 * [release]s while the service still holds a ref, the GATT client stays alive.
 */
object St2Session {
    private val clients = MutableStateFlow<St2GattClient?>(null)
    private var client: St2GattClient?
        get() = clients.value
        set(value) { clients.value = value }
    private val ownership = SessionOwnership()

    @Synchronized
    fun acquire(context: Context, owner: SessionOwner = SessionOwner.Activity): St2GattClient {
        val shared = client ?: St2GattClient(context.applicationContext).also { client = it }
        ownership.acquire(owner)
        return shared
    }

    /** Resumed activities and user commands take priority; a paused activity may share its client. */
    @Synchronized
    fun acquireRefreshOrNull(context: Context): St2GattClient? =
        if (ownership.canRefresh()) acquire(context, SessionOwner.WidgetRefresh) else null

    @Synchronized
    fun canContinueRefresh(): Boolean = ownership.canContinueRefresh()

    /** Runs on the GATT worker; ownership cannot change between the check and close. */
    @Synchronized
    fun runRefreshCleanupIfIdle(shared: St2GattClient, close: () -> Unit) {
        if (client === shared) ownership.runRefreshCleanupIfIdle(close)
    }

    @Synchronized
    fun setPolling(owner: SessionOwner, enabled: Boolean) {
        val wanted = ownership.setPolling(owner, enabled)
        client?.setPollingEnabled(wanted)
    }

    @Synchronized
    fun activityResumed() { ownership.activityResumed() }

    @Synchronized
    fun activityPaused() { ownership.activityPaused() }

    /** The earbuds an open control session can reach, or null. Collecting it never creates a client. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val readyAddress: Flow<String?> = clients
        .flatMapLatest { shared -> shared?.state?.map { state -> state.selectedAddress.takeIf { state.ready } } ?: flowOf(null) }
        .distinctUntilChanged()

    /** The launch attempt belongs to this client, including any owners keeping it alive. */
    @Synchronized
    fun connectOnOpenIfNeeded(enabled: Boolean) {
        val shared = client ?: return
        if (ownership.claimAutoConnect(enabled, shared.hasPermissions(), shared.state.value.selectedAddress != null)) {
            shared.connect()
        }
    }

    @Synchronized
    fun release(owner: SessionOwner = SessionOwner.Activity) {
        val polled = ownership.wantsPolling
        ownership.release(owner)
        if (ownership.references == 0) {
            client?.release()
            client = null
        } else if (polled && !ownership.wantsPolling) {
            client?.setPollingEnabled(false)
        }
    }
}
