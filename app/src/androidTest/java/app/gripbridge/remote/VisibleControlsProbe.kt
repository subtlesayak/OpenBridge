package app.gripbridge.remote

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import app.gripbridge.BridgeService
import app.gripbridge.MainActivity
import app.gripbridge.NativeChecks
import app.gripbridge.R
import app.gripbridge.core.PadButton
import app.gripbridge.core.PhoneControl
import app.gripbridge.core.TakeMacro
import app.gripbridge.core.TakeMacroSettings
import app.gripbridge.interop.Action
import app.gripbridge.interop.ActionStatus
import app.gripbridge.interop.AndroidPhoneDevice
import app.gripbridge.interop.ControlId
import app.gripbridge.interop.Gesture
import app.gripbridge.interop.RoutineStepPolicy
import app.gripbridge.interop.Trigger
import com.google.android.material.bottomnavigation.BottomNavigationView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Test

/** Opt-in on Android 12 with Bluetooth off, Nearby devices denied, and a loopback OBS fixture. */
class VisibleControlsProbe {
    private val runner = NativeChecks.instance

    @Test fun phoneControlsAndImmediateRoutinesWorkWithoutAStartedBridge() {
        require(Build.HARDWARE == "ranchu" && Build.VERSION.SDK_INT == 31)
        val app = runner.targetContext
        val endpoint = checkNotNull(ObsAddress.parse("10.0.2.2", checkNotNull(runner.visibleControlsPort)))
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val bound = CountDownLatch(1)
        lateinit var bridge: BridgeService
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bridge = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        check(app.bindService(Intent(app, BridgeService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            check(bound.await(10, TimeUnit.SECONDS))
            lateinit var trigger: Trigger
            lateinit var dndOff: Action
            val phoneRoutine = TakeMacro.START.routine
            val obsRoutine = TakeMacro.STOP.routine
            val phoneRoutineName = "Visible phone routine"
            val obsRoutineName = "Visible OBS readback"
            fun lastReceipt() = bridge.latestAssignment?.outputs?.singleOrNull()?.receipt
            fun checkBridgeOff() {
                check(!bridge.active && !bridge.bluetoothEnabled && !bridge.hasPermissions())
            }
            runner.runOnMainSync {
                checkBridgeOff()
                check(bridge.shortcutActivityVisible && bridge.hasDndAccess)
                val phone = checkNotNull(bridge.registeredDevices()[AndroidPhoneDevice.ref])
                trigger = Trigger(phone.id, ControlId(PadButton.PHONE_1.name), Gesture.ACTIVATE)
                dndOff = Action(phone.id, checkNotNull(AndroidPhoneDevice.actionId(PhoneControl.DND_OFF)))
                check(bridge.setDeviceAssignment(trigger, listOf(dndOff)))
                check(bridge.saveTakeMacroSettings(phoneRoutine, TakeMacroSettings(
                    name = phoneRoutineName, cameraEnabled = false, phoneControl = PhoneControl.DND_OFF,
                )))
            }
            click("Outputs")
            click("Phone controls\nThis phone")
            click("${PadButton.PHONE_1.label}, ${PhoneControl.DND_OFF.label} · Phone controls")
            await("one confirmed phone-button action") { onMain {
                val entry = bridge.latestAssignment
                bridge.recentAssignments().size == 1 && entry?.input?.trigger == trigger &&
                    entry.outputs.singleOrNull()?.action == dndOff && lastReceipt()?.status == ActionStatus.CONFIRMED
            } }
            runner.runOnMainSync {
                checkBridgeOff()
                bridge.runTakeMacroFromUi(phoneRoutine, delayMs = 1_000L)
                check(!bridge.routineArmed && bridge.remoteFeedback == "Start the bridge to arm this routine.")
                activity.findViewById<BottomNavigationView>(R.id.main_navigation).selectedItemId = R.id.nav_routines
            }
            click("Run $phoneRoutineName")
            click("Run now")
            await("one confirmed phone routine") { onMain {
                bridge.recentAssignments().size == 2 && lastReceipt()?.status == ActionStatus.CONFIRMED &&
                    "OpenBridge Do Not Disturb is off." in bridge.takeMacroFeedback
            } }

            fun setObsTimeout(seconds: Int) = runner.runOnMainSync {
                check(bridge.saveTakeMacroSettings(obsRoutine, TakeMacroSettings(
                    name = obsRoutineName, cameraEnabled = false, obsRecording = true, obs = RoutineStepPolicy(seconds),
                ))) { bridge.remoteFeedback }
            }
            runner.runOnMainSync { check(bridge.configureObs(endpoint, "local-obs-fixture")) }
            setObsTimeout(3)
            click("Run $obsRoutineName")
            click("Run now")
            await("an unconfirmed OBS timeout while the app stays visible") { onMain {
                bridge.recentAssignments().size == 3 && bridge.shortcutActivityVisible &&
                    lastReceipt()?.status == ActionStatus.UNCONFIRMED && "Timed out." in bridge.takeMacroFeedback
            } }

            setObsTimeout(15)
            click("Run $obsRoutineName")
            click("Run now")
            // The host sends Home only after the second authenticated status request reaches the fixture.
            await("the pending OBS request to stop when the app is backgrounded") { onMain {
                bridge.recentAssignments().size == 4 && !bridge.shortcutActivityVisible &&
                    lastReceipt()?.status == ActionStatus.UNCONFIRMED &&
                    lastReceipt()?.detail == "OpenBridge left the foreground. Outcome unknown."
            } }
            runner.runOnMainSync {
                checkBridgeOff()
                bridge.pressPhoneButton(PadButton.PHONE_1)
                check(bridge.recentAssignments().size == 4 && !bridge.routineArmed)
            }
        } finally {
            runner.runOnMainSync {
                app.unbindService(connection)
                activity.finish()
            }
        }
    }

    private fun click(label: String) = await("the action '$label'") {
        runner.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)?.any {
            it.isVisibleToUser && (it.text?.toString() == label || it.contentDescription?.toString() == label) &&
                it.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } == true
    }

    private fun onMain(check: () -> Boolean): Boolean {
        var result = false
        runner.runOnMainSync { result = check() }
        return result
    }

    private fun await(expected: String, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + TimeUnit.SECONDS.toMillis(12)
        while (SystemClock.uptimeMillis() < deadline) {
            if (check()) return
            SystemClock.sleep(50)
        }
        error("OpenBridge did not report $expected.")
    }
}
