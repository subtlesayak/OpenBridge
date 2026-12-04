package app.gripbridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import app.gripbridge.core.BridgeStartup
import app.gripbridge.core.PermissionPolicy

/** Notification and Quick Settings controls reflect the service state in this process. */
internal object BridgeControls {
    enum class State { OFF, ON, GALLERY_ONLY }

    const val CHANNEL = "bridge"
    const val ACTION_SHOW_SETUP = "app.gripbridge.SHOW_BRIDGE_SETUP"
    const val ACTION_START = "START"
    const val ACTION_STOP = "STOP"
    private const val OFF_NOTIFICATION = 4

    var state = State.OFF
        private set
    private var idleActionReady: Boolean? = null
    private var listeningTile: BridgeTileService? = null

    fun startListening(tile: BridgeTileService) {
        listeningTile = tile
        tile.renderState()
    }

    fun stopListening(tile: BridgeTileService) {
        if (listeningTile === tile) listeningTile = null
    }

    fun update(context: Context, active: Boolean, galleryOnly: Boolean) {
        val next = when {
            active -> State.ON
            galleryOnly -> State.GALLERY_ONLY
            else -> State.OFF
        }
        if (state == next) return
        state = next
        if (state == State.OFF) {
            idleActionReady = null
            showIdleNotification(context)
        } else {
            context.getSystemService(NotificationManager::class.java).cancel(OFF_NOTIFICATION)
        }
        listeningTile?.renderState()
    }

    fun createChannel(context: Context): NotificationManager =
        context.getSystemService(NotificationManager::class.java).also {
            it.createNotificationChannel(NotificationChannel(CHANNEL, "OpenBridge connection", NotificationManager.IMPORTANCE_LOW))
        }

    fun showIdleNotification(context: Context) {
        if (state != State.OFF) return
        val ready = canStart(context)
        if (idleActionReady == ready) return
        val manager = createChannel(context)
        if (!manager.areNotificationsEnabled()) return
        if (manager.getNotificationChannel(CHANNEL).importance == NotificationManager.IMPORTANCE_NONE) return
        val action = if (ready) {
            PendingIntent.getService(
                context, OFF_NOTIFICATION, command(context, ACTION_START, BridgeStartup.ClaimedOrigin.NOTIFICATION_ACTION),
                PendingIntent.FLAG_IMMUTABLE,
            )
        } else setupIntent(context)
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_bridge)
            .setContentTitle(context.getString(R.string.bridge_off))
            .setContentText(context.getString(if (ready) R.string.bridge_off_hint else R.string.bridge_setup_hint))
            .setContentIntent(PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
            ))
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(
                null, context.getString(if (ready) R.string.bridge_start else R.string.bridge_setup), action,
            ).build())
        manager.notify(OFF_NOTIFICATION, builder.build())
        idleActionReady = ready
    }

    fun invalidateIdleNotification(context: Context) {
        idleActionReady = null
        showIdleNotification(context)
    }

    fun canStart(context: Context): Boolean {
        if (PermissionPolicy.required(Build.VERSION.SDK_INT).any {
                context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
            }) return false
        return try {
            context.getSystemService(BluetoothManager::class.java).adapter?.isEnabled == true
        } catch (_: SecurityException) {
            false
        }
    }

    fun command(context: Context, action: String, origin: BridgeStartup.ClaimedOrigin) =
        Intent(context, BridgeService::class.java)
            .setAction(action)
            .putExtra(BridgeStartup.EXTRA_ACTIVATION_ORIGIN, origin.name)

    fun setupIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context, OFF_NOTIFICATION, setupActivityIntent(context),
        PendingIntent.FLAG_IMMUTABLE,
    )

    fun setupActivityIntent(context: Context) = Intent(context, MainActivity::class.java)
        .setAction(ACTION_SHOW_SETUP)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
}
