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
import app.gripbridge.core.PhoneShortcut
import app.gripbridge.core.TargetDelivery

internal class PhoneShortcutOutput(private val context: Context) {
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

    fun label(command: PhoneShortcut, value: String): String = when (command) {
        PhoneShortcut.APP -> "Open ${appLabel(value)}"
        PhoneShortcut.TIMER -> "Start timer · ${value.toIntOrNull()?.let { "${it / 60}m ${it % 60}s" } ?: "Choose duration"}"
        PhoneShortcut.ALARM -> "Set alarm · ${value.toIntOrNull()?.let { "%02d:%02d".format(it / 60, it % 60) } ?: "Choose time"}"
        PhoneShortcut.WEBSITE -> "Open ${Uri.parse(value).host ?: "website"}"
        PhoneShortcut.DIAL -> "Dial saved number"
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

    fun send(command: PhoneShortcut, value: String, visible: Boolean): TargetDelivery {
        val configured = command.normalize(value) ?: return TargetDelivery.failed(command.missingValue)
        val intent = when (command) {
            PhoneShortcut.APP -> packages.getLaunchIntentForPackage(configured)
            PhoneShortcut.TIMER -> Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, configured.toInt())
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                .putExtra(AlarmClock.EXTRA_MESSAGE, "OpenBridge")
            PhoneShortcut.ALARM -> Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, configured.toInt() / 60)
                .putExtra(AlarmClock.EXTRA_MINUTES, configured.toInt() % 60)
                .putExtra(AlarmClock.EXTRA_MESSAGE, "OpenBridge")
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            PhoneShortcut.DIAL -> Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", configured, null))
            PhoneShortcut.WEBSITE -> Intent(Intent.ACTION_VIEW, Uri.parse(configured))
                .addCategory(Intent.CATEGORY_BROWSABLE)
        }
        val opened = when (command) {
            PhoneShortcut.APP -> "App launch requested."
            PhoneShortcut.TIMER -> "Timer requested from Android."
            PhoneShortcut.ALARM -> "Alarm requested from Android."
            PhoneShortcut.WEBSITE -> "Website launch requested."
            PhoneShortcut.DIAL -> "Dialer launch requested."
        }
        val app = command == PhoneShortcut.APP
        return launch(intent, visible, label(command, configured), opened,
            missing = if (app) "Choose an installed app for this action." else "No installed app can run this phone shortcut.",
            tapLabel = if (app) "Tap to open the app." else "Tap to run the phone shortcut.")
    }

    fun launchShazam(visible: Boolean): TargetDelivery = launch(
        packages.getLaunchIntentForPackage("com.shazam.android"), visible,
        "Identify with Shazam", "Shazam launch requested. Listening depends on its startup setting.",
        missing = "Install Shazam to use this action.", tapLabel = "Tap to open Shazam.",
    )

    private fun launch(
        intent: Intent?, visible: Boolean, title: String, opened: String, missing: String, tapLabel: String,
    ): TargetDelivery {
        if (intent == null || intent.resolveActivity(packages) == null) return TargetDelivery.failed(missing)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        cancel()
        return try {
            if (visible && !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
                context.startActivity(intent)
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
                    .setContentText(tapLabel)
                    .setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setContentIntent(action)
                    .setAutoCancel(true)
                    .setTimeoutAfter(60_000L)
                    .build())
                TargetDelivery.sent("Tap the OpenBridge notification to run the shortcut.")
            }
        } catch (_: ActivityNotFoundException) {
            TargetDelivery.failed(missing)
        } catch (_: SecurityException) {
            TargetDelivery.failed("Android blocked the phone shortcut.")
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
