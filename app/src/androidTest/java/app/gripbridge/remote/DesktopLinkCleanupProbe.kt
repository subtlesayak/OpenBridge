package app.gripbridge.remote

import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import app.gripbridge.BridgeService
import app.gripbridge.MainActivity
import app.gripbridge.NativeChecks
import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.PadAction
import app.gripbridge.core.PadButton
import app.gripbridge.core.PadMediaTarget
import app.gripbridge.core.RoutineRef
import app.gripbridge.core.TakeMacroSettings
import app.gripbridge.interop.ActionReceipt
import app.gripbridge.interop.ActionStatus
import app.gripbridge.core.label
import app.gripbridge.interop.Action
import app.gripbridge.interop.AndroidPhoneDevice
import app.gripbridge.interop.ControlId
import app.gripbridge.interop.Gesture
import app.gripbridge.interop.MediaAssignmentRouting
import app.gripbridge.interop.RoutineStep
import app.gripbridge.interop.RoutineStepPolicy
import app.gripbridge.interop.SavedComputers
import app.gripbridge.interop.Trigger
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Test

/** Tests routine eligibility and link cleanup on the disposable emulator. */
class DesktopLinkCleanupProbe {
    @Test fun lastAssignmentReleasesItsLinkWhileAnExplicitRoutineConnectionCanRemain() = withBridge { bridge, _ ->
        NativeChecks.instance.runOnMainSync {
            val routine = RoutineRef(UUID.randomUUID().toString())
            check(bridge.createNamedRemoteProfile("Computer link ${routine.id.take(8)}") == null)
            check(bridge.saveTakeMacroSettings(routine, TakeMacroSettings(
                name = "Computer media routine", cameraEnabled = false, desktopAction = MediaMappingAction.PLAY_PAUSE,
            )))
            check(bridge.setGamepadAction(PadButton.PHONE_1, PadAction.RUN_ROUTINE, routine))
            check(bridge.setGamepadAction(PadButton.PHONE_2, PadAction.PLAY_PAUSE, mediaTarget = PadMediaTarget.COMPUTER))

            stageConnection(bridge, manual = false)
            check(bridge.setGamepadAction(PadButton.PHONE_2, PadAction.UNASSIGNED))
            check(bridge.desktopConnecting) { "The assigned phone routine still uses the connection." }
            check(bridge.setGamepadAction(PadButton.PHONE_1, PadAction.UNASSIGNED))
            check(!bridge.desktopConnecting) { "An unassigned routine kept the HID connection open." }
            check(bridge.remoteUsesDesktop && routine in bridge.routines)

            stageConnection(bridge, manual = true)
            check(bridge.setGamepadAction(PadButton.PHONE_2, PadAction.PLAY_PAUSE, mediaTarget = PadMediaTarget.COMPUTER))
            check(bridge.setGamepadAction(PadButton.PHONE_2, PadAction.UNASSIGNED))
            check(bridge.desktopConnecting) { "The manual routine connection should remain usable." }
            check(bridge.deleteRoutine(routine))
            check(!bridge.desktopConnecting)
        }
    }

    @Test fun scheduledRoutineRequiresTheComputerNamedByItsDeviceAction() = withBridge { bridge, activity ->
        val runner = NativeChecks.instance
        val app = runner.targetContext
        val routine = RoutineRef(UUID.randomUUID().toString())
        val ref = checkNotNull(MediaAssignmentRouting.computerRef("02:00:00:00:00:3A"))
        runner.runOnMainSync {
            check(bridge.createNamedRemoteProfile("Scheduled computer ${routine.id.take(8)}") == null)
            app.getSharedPreferences("desktop_bookmarks_v1", Context.MODE_PRIVATE).edit()
                .putString(ref.localId, "Fixture computer").apply()
            val device = checkNotNull(bridge.registeredDevices()[ref])
            val action = Action(device.id, MediaAssignmentRouting.actionId(MediaMappingAction.PLAY_PAUSE))
            check(bridge.saveTakeMacroSettings(routine, TakeMacroSettings(
                name = "Registered playback", cameraEnabled = false,
                devicePlan = listOf(RoutineStep.DeviceAction(action, RoutineStepPolicy(1))),
            )))
            activity.startService(Intent(activity, BridgeService::class.java).setAction("START").putExtra("sonyName", false))
        }
        val deadline = SystemClock.uptimeMillis() + 5_000
        var active = false
        while (!active && SystemClock.uptimeMillis() < deadline) {
            runner.runOnMainSync { active = bridge.active }
            if (!active) SystemClock.sleep(50)
        }
        check(active) { "The bridge did not start in the test emulator." }

        runner.runOnMainSync {
            bridge.runTakeMacroFromUi(routine, delayMs = 5_000, description = "Fixture countdown")
            check(!bridge.routineArmed)
            check(bridge.remoteFeedback == "Connect the selected computer before arming.") { bridge.remoteFeedback }

            bridge.runTakeMacroFromUi(routine)
            check(bridge.takeMacroFeedback.contains("Fixture computer · Failed")) { bridge.takeMacroFeedback }
        }
    }

    @Test fun savedComputerControlsAndProfileMappingsKeepTheirOwnTargets() = withBridge { bridge, activity ->
        val runner = NativeChecks.instance
        val app = runner.targetContext
        val selected = checkNotNull(MediaAssignmentRouting.computerRef("02:00:00:00:00:C1"))
        val other = checkNotNull(MediaAssignmentRouting.computerRef("02:00:00:00:00:C2"))
        val adapter = checkNotNull(app.getSystemService(BluetoothManager::class.java).adapter)
        runner.runOnMainSync {
            check(bridge.createNamedRemoteProfile("Saved computer ${UUID.randomUUID().toString().take(8)}") == null)
            val profile = app.getSharedPreferences("remote_profile_${bridge.activeRemoteProfile.id}", Context.MODE_PRIVATE)
            profile.edit().putString("desktop_target", selected.localId).putString("desktop_target_name", "Chosen computer").apply()
            val bookmarks = app.getSharedPreferences("desktop_bookmarks_v1", Context.MODE_PRIVATE)
            bookmarks.edit().putString(other.localId, "Different computer").apply()
            check(bridge.setGamepadAction(PadButton.PHONE_1, PadAction.PLAY_PAUSE, mediaTarget = PadMediaTarget.COMPUTER))
            activity.startService(Intent(activity, BridgeService::class.java).setAction("START").putExtra("sonyName", false))
        }
        val deadline = SystemClock.uptimeMillis() + 5_000
        var ready = false
        while (!ready && SystemClock.uptimeMillis() < deadline) {
            runner.runOnMainSync { ready = bridge.active && bridge.remoteActionsArmed }
            if (!ready) SystemClock.sleep(50)
        }
        check(ready)

        runner.runOnMainSync {
            val devices = bridge.registeredDevices()
            val profileComputer = checkNotNull(devices[selected])
            val manualComputer = checkNotNull(devices[other])
            val profileHost = adapter.getRemoteDevice(selected.localId)
            val manualHost = adapter.getRemoteDevice(other.localId)
            val playback = MediaMappingAction.PLAY_PAUSE
            val action = MediaAssignmentRouting.actionId(playback)
            stageConnection(bridge, manual = false, host = manualHost, openedAtNanos = 1L)
            check(bridge.desktopConnected && !bridge.desktopProfileConnected)
            check(bridge.outputControls(profileComputer.id) == null)
            val openedControls = checkNotNull(bridge.outputControls(manualComputer.id))
            check(openedControls.mainAction == action)

            val root = activity.window.decorView
            click(root, "Outputs")
            click(root, "Chosen computer\nSaved · Profile computer")
            check(findText(root, "Switch computer connection") != null)
            check(findText(root, "Bluetooth settings") != null)
            check(findText(root, playback.label()) == null)
            click(root, "Back to devices")
            click(root, "Different computer\nConnected")
            check(findText(root, "Disconnect this computer") != null)
            check(findText(root, "Bluetooth settings") == null)
            click(root, playback.label())
            val manual = checkNotNull(bridge.latestAssignment).outputs.single()
            check(manual.action == Action(manualComputer.id, action))
            check(manual.receipt?.detail == "Waiting for Bluetooth HID.")

            bridge.pressPhoneButton(PadButton.PHONE_1)
            val mapped = checkNotNull(bridge.latestAssignment).outputs.single()
            check(mapped.action == Action(profileComputer.id, action))
            check(mapped.receipt?.detail?.contains("Connect the selected computer") == true)

            check(!bridge.disconnectDesktopOutput(selected) && bridge.desktopHostRef == other)
            check(!bridge.connectDesktopOutput(selected) && bridge.desktopHostRef == other)
            check(bridge.desktopProfileRef == selected)
            BridgeService::class.java.getDeclaredField("desktopManualControls")
                .apply { isAccessible = true }.setBoolean(bridge, true)
            bridge.suspendDesktop()
            check(bridge.desktopHostRef == null)
            bridge.resumeDesktop()
            check(bridge.desktopStatusFor(other) == "Pair this computer in Android Bluetooth settings.")
            check(bridge.desktopStatusFor(selected) == null)

            fun checkStalePress() {
                val history = bridge.latestAssignment
                bridge.pressOutputControl(openedControls, action) {
                    check(it == ActionReceipt.failed("Device connection changed. Press again."))
                }
                check(bridge.latestAssignment == history)
            }
            stageConnection(bridge, manual = false, host = profileHost, openedAtNanos = 2L)
            check(bridge.desktopProfileConnected)
            checkStalePress()
            stageConnection(bridge, manual = false, host = manualHost, openedAtNanos = 3L)
            checkStalePress()
            check(bridge.desktopProfileRef == selected)
        }
    }

    @Test fun forgettingAComputerPreservesItsAssignmentsAndTheOtherLink() = withBridge { bridge, activity ->
        val runner = NativeChecks.instance
        val app = runner.targetContext
        val root = activity.window.decorView
        val selected = checkNotNull(MediaAssignmentRouting.computerRef("02:00:00:00:00:D1"))
        val other = checkNotNull(MediaAssignmentRouting.computerRef("02:00:00:00:00:D2"))
        val adapter = checkNotNull(app.getSystemService(BluetoothManager::class.java).adapter)
        val profileName = "Computer profile ${UUID.randomUUID().toString().take(8)}"
        val label = "Computer to remove"
        val routineName = "Playback on the profile computer"
        val routine = RoutineRef(UUID.randomUUID().toString())
        val bookmarks = SavedComputers(app.getSharedPreferences("desktop_bookmarks_v1", Context.MODE_PRIVATE))
        lateinit var assigned: Action
        runner.runOnMainSync {
            check(bridge.createNamedRemoteProfile(profileName) == null)
            val profile = app.getSharedPreferences("remote_profile_${bridge.activeRemoteProfile.id}", Context.MODE_PRIVATE)
            profile.edit().putString("desktop_target", selected.localId).putString("desktop_target_name", label).apply()
            check(bookmarks.remember(other.localId, "Other saved computer"))
            val devices = bridge.registeredDevices()
            val target = checkNotNull(devices[selected])
            val phone = checkNotNull(devices[AndroidPhoneDevice.ref])
            val trigger = Trigger(phone.id, ControlId(PadButton.PHONE_1.name), Gesture.ACTIVATE)
            assigned = Action(target.id, MediaAssignmentRouting.actionId(MediaMappingAction.PLAY_PAUSE))
            check(bridge.setDeviceAssignment(trigger, listOf(assigned)))
            check(bridge.saveTakeMacroSettings(routine, TakeMacroSettings(
                name = routineName, cameraEnabled = false, desktopAction = MediaMappingAction.PLAY_PAUSE,
            )))
            stageConnection(bridge, manual = false, host = adapter.getRemoteDevice(other.localId), openedAtNanos = 10L)
            click(root, "Outputs")
            click(root, "$label\nSaved · Profile computer")
            click(root, "Forget saved device")
        }
        awaitDialogText("1 saved assignment uses this device.")
        awaitDialogText("Profile computer in $profileName.")
        awaitDialogText(routineName)
        clickDialogButton("Cancel")
        runner.runOnMainSync {
            check(bridge.registeredDevices()[selected]?.id == assigned.device)
            click(root, "Forget saved device")
        }
        clickDialogButton("Forget")
        runner.runOnMainSync {
            check(bridge.registeredDevices()[selected] == null)
            check(bridge.desktopProfileRef == selected && bridge.desktopProfileNeedsAdding)
            check(bridge.desktopConnected && bridge.desktopHostRef == other)
            check(bridge.phoneButtonAssignment(PadButton.PHONE_1) == listOf(assigned))
            check(bridge.takeMacroSettings(routine).desktopAction == MediaMappingAction.PLAY_PAUSE)
            check(findText(root, "$label\nSaved · Profile computer") == null)

            bridge.pressPhoneButton(PadButton.PHONE_1)
            val missing = checkNotNull(bridge.latestAssignment).outputs.single()
            check(missing.action == assigned && missing.receipt?.status == ActionStatus.FAILED)
            check(!bridge.addDesktopComputer(selected.localId) && bridge.desktopProfileNeedsAdding)

            // Model the same paired computer being added again.
            check(bookmarks.remember(selected.localId, label))
            check(bridge.registeredDevices()[selected]?.id == assigned.device)
            check(!bridge.desktopProfileNeedsAdding)
            check(bridge.phoneButtonAssignment(PadButton.PHONE_1) == listOf(assigned))
            check(bridge.forgetDesktopComputer(other) == null && bridge.desktopHostRef == null)
        }
    }

    private fun awaitDialogText(text: String) = awaitDialog(text) { true }

    private fun clickDialogButton(label: String) = awaitDialog(label) { node ->
        node.text?.toString() == label && node.isVisibleToUser &&
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun awaitDialog(text: String, matches: (AccessibilityNodeInfo) -> Boolean) {
        val runner = NativeChecks.instance
        val deadline = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (runner.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(text)?.any(matches) == true) return
            SystemClock.sleep(50)
        }
        error("The computer removal dialog did not show '$text'.")
    }

    private fun click(view: View, label: String) {
        check(checkNotNull(findText(view, label)) { "Missing $label" }.performClick())
    }

    private fun findText(view: View, label: String): TextView? {
        if (!view.isShown) return null
        if (view is TextView && view.text.toString() == label) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findText(view.getChildAt(index), label)?.let { return it }
            }
        }
        return null
    }

    private fun withBridge(checkBridge: (BridgeService, Activity) -> Unit) {
        check(Build.HARDWARE.startsWith("ranchu"))
        val runner = NativeChecks.instance
        val app = runner.targetContext
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val bound = CountDownLatch(1)
        lateinit var bridge: BridgeService
        val binding = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bridge = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        check(app.bindService(Intent(app, BridgeService::class.java), binding, Context.BIND_AUTO_CREATE))
        try {
            check(bound.await(10, TimeUnit.SECONDS))
            checkBridge(bridge, activity)
        } finally {
            runner.runOnMainSync {
                if (bound.count == 0L) {
                    bridge.disconnectDesktop()
                    if (bridge.active) bridge.stopBridge()
                }
                app.unbindService(binding)
                activity.finish()
            }
        }
    }

    private fun stageConnection(
        bridge: BridgeService, manual: Boolean, host: BluetoothDevice? = null, openedAtNanos: Long? = null,
    ) {
        val desktop = (BridgeService::class.java.getDeclaredField("desktop\$delegate")
            .apply { isAccessible = true }.get(bridge) as Lazy<*>).value as DesktopHidOutput
        val attempt = DesktopHidOutput::class.java.getDeclaredField("attempt").apply { isAccessible = true }
        val constructor = attempt.type.declaredConstructors.single { it.parameterCount == 4 }
            .apply { isAccessible = true }
        val connection = constructor.newInstance(desktop, host, null, manual)
        if (openedAtNanos != null) {
            attempt.type.getDeclaredField("openedAtNanos").apply { isAccessible = true }.setLong(connection, openedAtNanos)
            attempt.type.getDeclaredField("connected").apply { isAccessible = true }.setBoolean(connection, true)
        }
        attempt.set(desktop, connection)
        check(if (openedAtNanos == null) bridge.desktopConnecting else bridge.desktopConnected)
    }
}
