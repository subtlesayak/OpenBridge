package app.gripbridge.remote

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import app.gripbridge.BridgeControls
import app.gripbridge.R
import app.gripbridge.core.CnctCommand
import app.gripbridge.core.TargetDelivery
import org.avmedia.gshockapi.io.IO.WatchButton

internal class CasioPhoneShortcuts(private val context: Context) {
    data class App(val packageName: String, val label: String)

    private val packages get() = context.packageManager
    private val notifications get() = context.getSystemService(NotificationManager::class.java)
    private var notificationAction: PendingIntent? = null
    private var cachedAppLabel: App? = null

    fun apps(): List<App> = packages.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
    ).distinctBy { it.activityInfo.packageName }.map {
        App(it.activityInfo.packageName, it.loadLabel(packages).toString())
    }.sortedBy { it.label.lowercase() }

    fun label(command: CnctCommand.Shortcut, value: String): String = when (command) {
        CnctCommand.Shortcut.APP -> "Open ${appLabel(value)}"
        CnctCommand.Shortcut.TIMER -> "Start timer · ${value.toIntOrNull()?.let { "${it / 60}m ${it % 60}s" } ?: "Choose duration"}"
        CnctCommand.Shortcut.ALARM -> "Set alarm · ${value.toIntOrNull()?.let { "%02d:%02d".format(it / 60, it % 60) } ?: "Choose time"}"
        CnctCommand.Shortcut.WEBSITE -> "Open ${Uri.parse(value).host ?: "website"}"
        CnctCommand.Shortcut.DIAL -> "Dial saved number"
        CnctCommand.Shortcut.VOICE_NOTE, CnctCommand.Shortcut.CALL_CONTACT, CnctCommand.Shortcut.SOS_TEXT -> command.label
    }

    fun appLabel(packageName: String): String {
        val cached = cachedAppLabel
        if (cached?.packageName == packageName) return cached.label
        val name = try {
            packages.getApplicationLabel(packages.getApplicationInfo(packageName, 0)).toString()
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            "selected app"
        }
        cachedAppLabel = App(packageName, name)
        return name
    }

    fun run(button: WatchButton, command: CnctCommand.Shortcut, value: String, visible: Boolean,
            receivedAtNanos: Long, onSuccess: () -> Unit): String {
        if (command.handsFree) return CasioHandsFreeService.trigger(button, command, value, receivedAtNanos, onSuccess)
        val intent = when (command) {
            CnctCommand.Shortcut.VOICE_NOTE, CnctCommand.Shortcut.CALL_CONTACT, CnctCommand.Shortcut.SOS_TEXT -> null
            CnctCommand.Shortcut.APP -> packages.getLaunchIntentForPackage(value)
            CnctCommand.Shortcut.TIMER -> Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, value.toInt())
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                .putExtra(AlarmClock.EXTRA_MESSAGE, "OpenBridge")
            CnctCommand.Shortcut.ALARM -> Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, value.toInt() / 60)
                .putExtra(AlarmClock.EXTRA_MINUTES, value.toInt() % 60)
                .putExtra(AlarmClock.EXTRA_MESSAGE, "OpenBridge")
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            CnctCommand.Shortcut.DIAL -> Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", value, null))
            CnctCommand.Shortcut.WEBSITE -> Intent(Intent.ACTION_VIEW, Uri.parse(value))
                .addCategory(Intent.CATEGORY_BROWSABLE)
        }
        return launch(intent, visible, label(command, value), "Casio requested ${command.label.lowercase()}", onSuccess = onSuccess).detail
    }

    fun launchShazam(visible: Boolean, onSuccess: () -> Unit): String = launch(
        packages.getLaunchIntentForPackage("com.shazam.android"), visible,
        "Identify with Shazam", "Shazam opened. Identification depends on its startup setting.",
        missing = "Install Shazam to use this watch action.", onSuccess = onSuccess,
    ).detail

    fun openApp(packageName: String, visible: Boolean): TargetDelivery =
        launch(packages.getLaunchIntentForPackage(packageName), visible,
            "Open ${appLabel(packageName)}", "App launch requested.",
            missing = "Choose an installed app for this action.", onSuccess = {}, shared = true)

    private fun launch(
        intent: Intent?, visible: Boolean, title: String, opened: String,
        missing: String = "No installed app can run this watch shortcut.",
        onSuccess: () -> Unit,
        shared: Boolean = false,
    ): TargetDelivery {
        if (intent == null || intent.resolveActivity(packages) == null) return TargetDelivery.failed(missing)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        cancel()
        return try {
            if (visible && !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
                context.startActivity(intent)
                onSuccess()
                TargetDelivery.sent(opened)
            } else {
                val manager = notifications
                if (!manager.areNotificationsEnabled() ||
                    manager.getNotificationChannel(BridgeControls.CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE
                ) return TargetDelivery.failed("Open OpenBridge or enable its notifications to run this shortcut.")
                val action = PendingIntent.getActivity(context, NOTIFICATION_ID, intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_ONE_SHOT)
                notificationAction = action
                manager.notify(NOTIFICATION_ID, Notification.Builder(context, BridgeControls.CHANNEL)
                    .setSmallIcon(R.drawable.ic_bridge)
                    .setContentTitle(title)
                    .setContentText(if (shared) "Tap to open the app." else "Tap to run the Casio watch shortcut.")
                    .setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setContentIntent(action)
                    .setAutoCancel(true)
                    .setTimeoutAfter(60_000L)
                    .build())
                TargetDelivery.sent(if (shared) "Tap the OpenBridge notification to open the app."
                    else "Tap the watch notification to run the shortcut.")
            }
        } catch (_: ActivityNotFoundException) {
            TargetDelivery.failed(missing)
        } catch (_: SecurityException) {
            TargetDelivery.failed(if (shared) "Android blocked the app shortcut." else "Android blocked the watch shortcut.")
        }
    }

    fun cancel() {
        val action = notificationAction ?: return
        notificationAction = null
        action.cancel()
        notifications.cancel(NOTIFICATION_ID)
    }

    private companion object { const val NOTIFICATION_ID = 42 }
}
