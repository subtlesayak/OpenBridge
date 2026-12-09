package app.gripbridge.remote

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.AlarmClock
import app.gripbridge.BridgeService
import app.gripbridge.MainActivity
import app.gripbridge.NativeChecks
import app.gripbridge.core.CasioCnctAction
import app.gripbridge.core.PadAction
import app.gripbridge.core.PadButton
import app.gripbridge.core.PhoneControl
import app.gripbridge.core.RoutineRef
import app.gripbridge.core.TakeMacroSettings
import app.gripbridge.interop.ActionStatus
import app.gripbridge.interop.AndroidPhoneDevice
import app.gripbridge.interop.RoutineAssignmentRouting
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.avmedia.gshockapi.io.IO.WatchButton
import org.junit.Test

/** Opt-in on the disposable emulator, with swipe lock enabled. */
class AppShortcutProbe {
    @Test fun lockedShortcutRequestsATapAndMappingChangesInvalidateThatTap() {
        check(Build.HARDWARE.startsWith("ranchu"))
        val runner = NativeChecks.instance
        val app = runner.targetContext
        val lock = app.getSystemService(KeyguardManager::class.java)
        val notifications = app.getSystemService(NotificationManager::class.java)
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val service = Intent(app, BridgeService::class.java)
        val bound = CountDownLatch(1)
        lateinit var bridge: BridgeService
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bridge = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        check(app.bindService(service, connection, Context.BIND_AUTO_CREATE))
        fun currentNotice() = notifications.activeNotifications.singleOrNull { it.id == 42 }
        try {
            check(bound.await(10, TimeUnit.SECONDS))
            val routine = RoutineRef(UUID.randomUUID().toString())
            val settings = TakeMacroSettings(name = "Open Settings fixture", cameraEnabled = false,
                phoneControl = PhoneControl.OPEN_APP, phoneShortcutValue = "com.android.settings")
            runner.runOnMainSync {
                check(bridge.createNamedRemoteProfile("Shortcut fixture ${routine.id.take(8)}") == null)
                check(bridge.saveTakeMacroSettings(routine, settings))
                activity.startService(Intent(service).setAction("START").putExtra("sonyName", false))
            }
            await { bridge.active && activity.hasWindowFocus() }
            runner.uiAutomation.executeShellCommand("input keyevent KEYCODE_SLEEP").close()
            await { lock.isKeyguardLocked }

            fun postShortcut(): PendingIntent {
                runner.runOnMainSync { bridge.runTakeMacroFromUi(routine) }
                await { currentNotice() != null }
                val notification = checkNotNull(currentNotice()).notification
                check(notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() == "Tap to open the app.")
                check(bridge.takeMacroFeedback.contains("Sent") && !bridge.takeMacroFeedback.contains("Confirmed"))
                check(lock.isKeyguardLocked)
                return checkNotNull(notification.contentIntent)
            }

            val beforeEdit = postShortcut()
            runner.runOnMainSync { check(bridge.saveTakeMacroSettings(routine, settings.copy(name = "Updated shortcut"))) }
            await { currentNotice() == null }
            check(runCatching { beforeEdit.send() }.exceptionOrNull() is PendingIntent.CanceledException)

            val casio = BridgeService::class.java.getDeclaredMethod("acceptCasioGesture",
                WatchButton::class.java, Long::class.javaPrimitiveType).apply { isAccessible = true }
            runner.runOnMainSync {
                check(bridge.setCasioCnctAction(CasioCnctAction.OPEN_APP, "com.android.settings"))
                casio.invoke(bridge, WatchButton.LOWER_LEFT, SystemClock.elapsedRealtimeNanos())
                val output = checkNotNull(bridge.latestAssignment).outputs.single()
                check(output.action.id == AndroidPhoneDevice.actionId(PhoneControl.OPEN_APP))
                check(output.receipt?.status == ActionStatus.SENT)
            }
            await { currentNotice() != null }
            val watchShortcut = checkNotNull(currentNotice()?.notification?.contentIntent)
            runner.runOnMainSync { check(bridge.setCasioCnctAction(CasioCnctAction.WATCH_READY)) }
            await { currentNotice() == null }
            check(runCatching { watchShortcut.send() }.exceptionOrNull() is PendingIntent.CanceledException)

            if (Intent(AlarmClock.ACTION_SET_TIMER).resolveActivity(app.packageManager) != null) {
                val timer = RoutineRef(UUID.randomUUID().toString())
                runner.runOnMainSync {
                    val timerSettings = TakeMacroSettings(name = "Timer shortcut fixture", cameraEnabled = false,
                        phoneControl = PhoneControl.START_TIMER, phoneShortcutValue = "30")
                    check(bridge.saveTakeMacroSettings(timer, timerSettings))
                    check(bridge.takeMacroSettings(timer).phoneShortcutValue == "30")
                    check(bridge.setGamepadAction(PadButton.PHONE_2, PadAction.RUN_ROUTINE, timer))
                }
                SystemClock.sleep(40)
                runner.runOnMainSync { bridge.pressPhoneButton(PadButton.PHONE_2) }
                await { currentNotice() != null }
                val notice = checkNotNull(currentNotice()).notification
                check(notice.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() == "Tap to run the phone shortcut.")
                runner.runOnMainSync {
                    val output = checkNotNull(bridge.latestAssignment).outputs.single()
                    check(output.action.id == RoutineAssignmentRouting.actionId(timer.id))
                    check(output.receipt?.status == ActionStatus.SENT)
                    check(bridge.deleteRoutine(timer))
                }
                await { currentNotice() == null }
            }

            val beforeSwitch = postShortcut()
            runner.runOnMainSync { bridge.selectNamedRemoteProfile(bridge.savedRemoteProfiles.first()) }
            await { currentNotice() == null }
            check(runCatching { beforeSwitch.send() }.exceptionOrNull() is PendingIntent.CanceledException)
            check(lock.isKeyguardLocked)
        } finally {
            runner.uiAutomation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close()
            runner.uiAutomation.executeShellCommand("wm dismiss-keyguard").close()
            runner.runOnMainSync {
                if (bound.count == 0L) bridge.stopBridge()
                app.unbindService(connection)
                activity.finish()
            }
        }
    }

    private fun await(predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (!predicate() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
        check(predicate())
    }
}
