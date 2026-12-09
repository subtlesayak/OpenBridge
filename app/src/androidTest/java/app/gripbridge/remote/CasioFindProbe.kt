package app.gripbridge.remote

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Rect
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import app.gripbridge.BridgeControls
import app.gripbridge.BridgeService
import app.gripbridge.MainActivity
import app.gripbridge.NativeChecks
import app.gripbridge.R
import app.gripbridge.core.BridgeStartup
import app.gripbridge.core.CasioFindAction
import app.gripbridge.core.CasioCnctAction
import app.gripbridge.core.PadAction
import app.gripbridge.core.PadButton
import app.gripbridge.core.PhoneControl
import app.gripbridge.core.RemoteProfile
import app.gripbridge.core.RoutineRef
import app.gripbridge.core.TakeMacroSettings
import app.gripbridge.interop.ActionStatus
import app.gripbridge.interop.ProfileAction
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.avmedia.gshockapi.io.IO.WatchButton
import org.junit.Test

/** Injects a decoded FIND gesture after the BLE boundary on a disposable, secured emulator. */
class CasioFindProbe {
    private val runner = NativeChecks.instance

    @Test fun routesFreshFindWhileLockedAndRejectsTheReceiptFromBeforeTheSwitch() {
        check(Build.HARDWARE.startsWith("ranchu"))
        val app = runner.targetContext
        val keyguard = app.getSystemService(KeyguardManager::class.java)
        val power = app.getSystemService(PowerManager::class.java)
        val notifications = app.getSystemService(NotificationManager::class.java)
        val mappings = app.getSharedPreferences("mappings", Context.MODE_PRIVATE)
        check(keyguard.isDeviceSecure && !keyguard.isDeviceLocked)
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val serviceIntent = Intent(app, BridgeService::class.java)
        val bound = CountDownLatch(1)
        lateinit var bridge: BridgeService
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bridge = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val decodedGesture = BridgeService::class.java.getDeclaredMethod(
            "acceptCasioGesture", WatchButton::class.java, Long::class.javaPrimitiveType
        ).apply { isAccessible = true }
        fun find(receivedAt: Long = SystemClock.elapsedRealtimeNanos()) {
            decodedGesture.invoke(bridge, WatchButton.FIND_PHONE, receivedAt)
        }
        check(app.bindService(serviceIntent, connection, Context.BIND_AUTO_CREATE))
        try {
            check(bound.await(10, TimeUnit.SECONDS))
            runner.runOnMainSync {
                check(bridge.savedRemoteProfiles.size == 1) { "Use a fresh emulator app install." }
                bridge.setCasioFindAction(CasioFindAction.NEXT_PROFILE)
                check(bridge.createNamedRemoteProfile("First") == null)
                bridge.setCasioFindAction(CasioFindAction.NEXT_PROFILE)
                check(bridge.createNamedRemoteProfile("Second") == null)
                bridge.setCasioFindAction(CasioFindAction.NEXT_TARGET)
                bridge.selectRemoteProfile(RemoteProfile.COMBINED)
                activity.startService(BridgeControls.command(activity, BridgeControls.ACTION_START,
                    BridgeStartup.ClaimedOrigin.UI_USER_ACTIVATION))
            }
            waitFor { bridge.active && bridge.remoteActionsArmed }
            runner.runOnMainSync {
                bridge.setCasioFindAction(CasioFindAction.NEXT_PROFILE)
                check(mappings.edit().putString("casio_watch", "02:00:00:00:00:C1").commit())
                check(activity.findViewById<View>(R.id.nav_remote).performClick())
            }
            tapVisibleControl("Assignment options")
            tapVisibleControl("Saved mappings")
            tapVisibleControl("Casio watch")
            visibleControl("Done")
            runner.runOnMainSync {
                find()
                check(bridge.activeRemoteProfile.id.isEmpty())
            }
            waitFor { activity.hasWindowFocus() }
            visibleControl("Profile · Default")
            runner.runOnMainSync {
                bridge.selectNamedRemoteProfile(bridge.savedRemoteProfiles.last())
                bridge.setCasioFindAction(CasioFindAction.NEXT_TARGET)
                bridge.selectRemoteProfile(RemoteProfile.COMBINED)
                check(bridge.startInputIdentification())
                find()
                check(bridge.inputIdentificationFeedback.contains("FIND"))
                check(bridge.remoteProfile == RemoteProfile.COMBINED)
                bridge.stopInputIdentification()
            }

            runner.uiAutomation.executeShellCommand("input keyevent KEYCODE_SLEEP").close()
            waitFor { !power.isInteractive && keyguard.isDeviceLocked && !activity.hasWindowFocus() }
            runner.runOnMainSync {
                val firstReceipt = SystemClock.elapsedRealtimeNanos()
                find(firstReceipt)
                check(bridge.remoteProfile == RemoteProfile.CAMERA)
                val change = checkNotNull(bridge.latestAssignment)
                check(change.profile.name == "Second")
                check(change.outputs.single().action.id == ProfileAction.NEXT_CONTROL_TARGET.capability.id)
                check(change.outputs.single().receipt?.status == ActionStatus.CONFIRMED)
                find(firstReceipt)
                check(bridge.remoteProfile == RemoteProfile.CAMERA)
                check(bridge.latestAssignment === change)
                for (target in listOf(RemoteProfile.ANDROID_MEDIA, RemoteProfile.DESKTOP_MEDIA, RemoteProfile.CAMERA)) {
                    find()
                    check(bridge.remoteProfile == target)
                    check(bridge.activeRemoteProfile.name == "Second")
                }
                check(bridge.casioWatchStatus.startsWith("Switched to Camera"))
                bridge.setCasioFindAction(CasioFindAction.NEXT_PROFILE)
                val firstProfileReceipt = SystemClock.elapsedRealtimeNanos()
                find(firstProfileReceipt)
                check(bridge.activeRemoteProfile.id.isEmpty())
                check(bridge.latestAssignment?.outputs?.single()?.action?.id == ProfileAction.NEXT_PROFILE.capability.id)
                find(firstProfileReceipt)
                check(bridge.activeRemoteProfile.id.isEmpty())
                for (name in listOf("First", "Second")) {
                    find()
                    check(bridge.activeRemoteProfile.name == name)
                }
                check(bridge.casioWatchStatus.startsWith("Switched to Second"))
                check(!power.isInteractive && keyguard.isDeviceLocked)
            }

            runner.runOnMainSync {
                val on = RoutineRef(UUID.randomUUID().toString())
                val off = RoutineRef(UUID.randomUUID().toString())
                val duplicate = RoutineRef(UUID.randomUUID().toString())
                val settings = TakeMacroSettings(cameraEnabled = false, phoneControl = PhoneControl.DND_ON,
                    name = "Enable test DND")
                check(bridge.saveTakeMacroSettings(on, settings))
                check(bridge.saveTakeMacroSettings(off, settings.copy(phoneControl = PhoneControl.DND_OFF,
                    name = "Disable test DND")))
                check(bridge.saveTakeMacroSettings(duplicate, settings.copy(name = "Duplicate DND")))
                bridge.setCasioFindAction(CasioFindAction.ROUTINE, on)
                check(bridge.casioFindRoutine == on)
                check(on !in bridge.availableSharedActions("gamepad_SOUTH_routine"))
                check(duplicate !in bridge.availableSharedActions("gamepad_SOUTH_routine"))
                check(!bridge.setGamepadAction(PadButton.SOUTH, PadAction.RUN_ROUTINE, on))
                check(bridge.setShareRoutinesAcrossRemotes(true))
                check(on in bridge.availableSharedActions("gamepad_SOUTH_routine"))
                check(duplicate !in bridge.availableSharedActions("gamepad_SOUTH_routine"))
                check(bridge.setGamepadAction(PadButton.SOUTH, PadAction.RUN_ROUTINE, on))
                check(!bridge.setShareRoutinesAcrossRemotes(false))
                check(bridge.setGamepadAction(PadButton.SOUTH, PadAction.UNASSIGNED))
                check(bridge.setShareRoutinesAcrossRemotes(false))
                check(bridge.setCasioCnctAction(CasioCnctAction.RUN_ROUTINE, off.id))
                bridge.setCasioHoldsSwapped(true)
                decodedGesture.invoke(bridge, WatchButton.LOWER_LEFT, SystemClock.elapsedRealtimeNanos())
            }
            waitFor { notifications.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_PRIORITY }
            runner.runOnMainSync { find() }
            waitFor { notifications.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL }
            runner.runOnMainSync {
                val shortcut = RoutineRef(UUID.randomUUID().toString())
                check(bridge.saveTakeMacroSettings(shortcut, TakeMacroSettings(name = "Test app shortcut",
                    cameraEnabled = false, phoneControl = PhoneControl.OPEN_APP, phoneShortcutValue = app.packageName)))
                bridge.setCasioFindAction(CasioFindAction.ROUTINE, shortcut)
                decodedGesture.invoke(bridge, WatchButton.LOWER_LEFT, SystemClock.elapsedRealtimeNanos())
            }
            waitFor { notifications.activeNotifications.any {
                it.notification.extras.getCharSequence(Notification.EXTRA_TEXT) == "Tap to open the app." &&
                    it.notification.contentIntent != null
            } }
            check(!power.isInteractive && keyguard.isDeviceLocked)
        } finally {
            if (notifications.isNotificationPolicyAccessGranted) {
                notifications.automaticZenRules.entries.filter { it.value.conditionId?.path == "/remote-dnd" }
                    .forEach { notifications.removeAutomaticZenRule(it.key) }
            }
            runner.runOnMainSync {
                if (bound.count == 0L) bridge.stopBridge()
                mappings.edit().remove("casio_watch").apply()
                app.unbindService(connection)
                activity.finish()
            }
        }
    }

    private fun tapVisibleControl(label: String) {
        val control = visibleControl(label)
        runner.uiAutomation.executeShellCommand("input tap ${control.centerX()} ${control.centerY()}").close()
    }

    private fun visibleControl(label: String): Rect {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        do {
            val node = runner.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)
                ?.firstOrNull { it.text?.toString() == label && it.isVisibleToUser }
            if (node != null) return Rect().also(node::getBoundsInScreen)
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Expected visible control $label")
    }

    private fun waitFor(predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 8_000
        do {
            var matched = false
            runner.runOnMainSync { matched = predicate() }
            if (matched) return
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("The emulator did not reach the expected bridge or lock state.")
    }
}
