package app.gripbridge.remote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.BadParcelableException
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.util.UUID

internal enum class GadgetbridgeGesture(val buttonId: Int, val label: String) {
    SINGLE(1, "Single press"), DOUBLE(2, "Double press"), TRIPLE(3, "Triple press"), LONG(0, "Long press");

    val preferenceKey get() = "gadgetbridge_routine_$name"
}

internal class GadgetbridgeInput(
    private val context: Context,
    private val receive: (GadgetbridgeGesture, Long) -> Unit,
    private val nowNanos: () -> Long = SystemClock::elapsedRealtimeNanos,
) {
    private val receivers = mutableListOf<BroadcastReceiver>()
    private val lastPress = mutableMapOf<GadgetbridgeGesture, Long>()
    private var listeningAction: String? = null

    val listening get() = receivers.isNotEmpty()

    fun listen(action: String) {
        if (listeningAction != action) lastPress.clear()
        listeningAction = action
        unregisterReceivers()
        for (sender in gadgetbridgePackages) {
            // AndroidX declares this signature permission in the Gadgetbridge APK. Android
            // checks it against the sender UID, even when the broadcast omits sender identity.
            val permission = "$sender.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
            val declaration = try {
                context.packageManager.getPermissionInfo(permission, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                continue
            }
            if (declaration.packageName != sender || declaration.protection != PermissionInfo.PROTECTION_SIGNATURE) continue
            val listener = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (this !in receivers || isInitialStickyBroadcast || intent.action != action) return
                    val id = try {
                        intent.getIntExtra("button_id", -1)
                    } catch (_: BadParcelableException) {
                        return
                    }
                    val gesture = GadgetbridgeGesture.entries.firstOrNull { it.buttonId == id } ?: return
                    val now = nowNanos()
                    val previous = lastPress[gesture]
                    if (previous != null && now - previous < 250_000_000L) return
                    lastPress[gesture] = now
                    receive(gesture, now)
                }
            }
            try {
                ContextCompat.registerReceiver(
                    context, listener, IntentFilter(action), permission, null, ContextCompat.RECEIVER_EXPORTED,
                )
            } catch (_: SecurityException) {
                continue
            }
            receivers += listener
        }
    }

    fun stop() {
        unregisterReceivers()
        listeningAction = null
        lastPress.clear()
    }

    private fun unregisterReceivers() {
        receivers.forEach(context::unregisterReceiver)
        receivers.clear()
    }

    companion object {
        val gadgetbridgePackages = listOf(
            "nodomain.freeyourgadget.gadgetbridge",
            "nodomain.freeyourgadget.gadgetbridge.nightly",
            "nodomain.freeyourgadget.gadgetbridge.nightly_nopebble",
        )

        fun newAction() = "app.gripbridge.gadgetbridge.button.${UUID.randomUUID()}"
    }
}
