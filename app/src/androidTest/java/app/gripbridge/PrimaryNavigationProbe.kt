package app.gripbridge

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import app.gripbridge.core.PadButton
import app.gripbridge.core.PhoneControl
import app.gripbridge.core.RoutineRef
import app.gripbridge.core.TakeMacro
import app.gripbridge.core.TakeMacroSettings
import app.gripbridge.interop.Action
import app.gripbridge.interop.ActionId
import app.gripbridge.interop.AndroidPhoneDevice
import app.gripbridge.interop.CameraOperation
import app.gripbridge.interop.CasioWatchRegistrations
import app.gripbridge.interop.ControlId
import app.gripbridge.interop.GadgetbridgeRegistration
import app.gripbridge.interop.Gesture
import app.gripbridge.interop.LegacyDeviceRegistrations
import app.gripbridge.interop.Profile
import app.gripbridge.interop.RoutineStep
import app.gripbridge.interop.RoutineStepPolicy
import app.gripbridge.interop.SavedOutputDevices
import app.gripbridge.interop.Trigger
import app.gripbridge.interop.WifiCameraBookmarks
import app.gripbridge.interop.WifiCameraKind
import app.gripbridge.interop.WifiCameraSetupRequest
import app.gripbridge.remote.PortableRemoteProfile
import app.gripbridge.sessions.RideSessionService
import app.gripbridge.ui.DeviceGuideIds
import app.gripbridge.ui.OnboardingActivity
import com.google.android.material.bottomnavigation.BottomNavigationView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.UUID
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Runs on a phone-sized test screen without pairing devices or starting playback or logging. */
class PrimaryNavigationProbe {
    private val runner = NativeChecks.instance

    private fun launch(action: String? = null): MainActivity = runner.startActivitySync(
        Intent(runner.targetContext, MainActivity::class.java).setAction(action)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS),
    ) as MainActivity

    private fun visibleText(root: View, text: String): Boolean = findText(root, text) != null

    private fun findText(root: View, text: String): TextView? {
        if (!root.isShown) return null
        if (root is TextView && root.text.toString() == text) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                findText(root.getChildAt(index), text)?.let { return it }
            }
        }
        return null
    }

    @Test
    fun ridesOpenFromSettingsAndFromTheNotificationWithoutReplacingTheRoutinesTab() {
        val activity = launch()
        try {
            runner.runOnMainSync {
                val navigation = activity.findViewById<BottomNavigationView>(R.id.main_navigation)
                val titles = (0 until navigation.menu.size()).map { navigation.menu.getItem(it).title.toString() }
                check(titles == listOf("Devices", "Assignments", "Routines", "Settings")) { titles }
                navigation.selectedItemId = R.id.nav_routines
                check(visibleText(activity.window.decorView, "New routine"))
                navigation.selectedItemId = R.id.nav_settings
                check(activity.findViewById<View>(R.id.open_ride_sessions).performClick())
                check(visibleText(activity.window.decorView, "Saved rides"))
                check(navigation.selectedItemId == R.id.nav_settings)
                activity.onBackPressedDispatcher.onBackPressed()
                check(activity.findViewById<View>(R.id.open_ride_sessions).isShown)
            }
        } finally {
            runner.runOnMainSync(activity::finish)
        }

        val notification = launch(RideSessionService.OPEN)
        try {
            runner.runOnMainSync {
                check(visibleText(notification.window.decorView, "Ride sessions"))
                check(notification.findViewById<BottomNavigationView>(R.id.main_navigation).selectedItemId == R.id.nav_settings)
            }
        } finally {
            runner.runOnMainSync(notification::finish)
        }
    }

    @Test
    fun savedInputOpensTheScopedTestAndSavesAnAssignmentWithActionsPaused() {
        val app = runner.targetContext
        assumeTrue(app.packageName == "app.gripbridge.setupprobe" || Build.HARDWARE == "ranchu")
        val activity = launch()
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
        val gadgetbridgePrefs = app.getSharedPreferences("gadgetbridge_input", Context.MODE_PRIVATE)
        val previousGadgetbridge = gadgetbridgePrefs.all
        try {
            check(bound.await(10, TimeUnit.SECONDS))
            val root = activity.window.decorView
            val deviceRow = "Phone controls\nThis phone"
            val companionStatus = "Gadgetbridge watch · Start the bridge"
            val onScreenTest = activity.getString(R.string.input_test_screen_control)
            await("the built-in phone input in Devices") { onActivity { visibleText(root, deviceRow) } }
            runner.runOnMainSync {
                check(!bridge.active)
                bridge.setGadgetbridgeEnabled(true)
                check(checkNotNull(findText(root, "Inputs")).performClick())
            }
            await("the saved companion input") {
                onActivity { findText(root, "Gadgetbridge watch\nBridge off")?.performClick() == true }
            }
            runner.runOnMainSync {
                val watch = checkNotNull(bridge.registeredDevices()[GadgetbridgeRegistration.ref])
                check(checkNotNull(findText(root, "Test controls")).performClick())
                check(bridge.inputIdentificationTarget == watch.id)
                check(visibleText(root, companionStatus) && !visibleText(root, onScreenTest))
                bridge.pressPhoneButton(PadButton.PHONE_1)
                check(bridge.identifiedTrigger == null && bridge.inputIdentificationFeedback.isEmpty())
                check(checkNotNull(findText(root, "Done testing")).performClick())
                check(checkNotNull(findText(root, "Back to devices")).performClick())
            }
            lateinit var trigger: Trigger
            lateinit var original: Profile
            runner.runOnMainSync {
                val phone = checkNotNull(bridge.registeredDevices()[AndroidPhoneDevice.ref])
                trigger = Trigger(phone.id, ControlId(PadButton.PHONE_1.name), Gesture.ACTIVATE)
                check(checkNotNull(findText(root, deviceRow)).performClick())
                check(checkNotNull(findText(root, "Test controls")).performClick())
                check(visibleText(root, "Test Phone controls"))
                check(bridge.inputIdentificationTarget == phone.id && bridge.inputIdentificationActive)
                bridge.acceptGamepad("Other controller", PadButton.SOUTH, false, SystemClock.uptimeMillis())
                check(bridge.identifiedTrigger == null && bridge.inputIdentificationFeedback.isEmpty())
                check(!visibleText(root, companionStatus))
                check(checkNotNull(findText(root, onScreenTest)).performClick())
            }
            val bounds = Rect()
            await("all four phone controls in the test picker") {
                val window = runner.uiAutomation.rootInActiveWindow ?: return@await false
                val controls = PadButton.phoneButtons.map { button ->
                    window.findAccessibilityNodeInfosByText(button.label)
                        .firstOrNull { it.isVisibleToUser && it.text == button.label } ?: return@await false
                }
                controls.first().getBoundsInScreen(bounds)
                !bounds.isEmpty
            }
            runner.uiAutomation.executeShellCommand("input tap ${bounds.centerX()} ${bounds.centerY()}").close()
            await("the selected phone trigger") { onActivity { bridge.identifiedTrigger == trigger } }
            runner.runOnMainSync {
                check(bridge.identifiedControl == BridgeService.IdentifiedControl.Controller(PadButton.PHONE_1))
            }

            val assign = "Assign ${PadButton.PHONE_1.label}"
            await("$assign after the phone press") { onActivity { visibleText(root, assign) } }
            runner.runOnMainSync { check(checkNotNull(findText(root, assign)).performClick()) }
            clickDialogText("Add output")
            clickDialogText("Phone controls")
            clickDialogText(PhoneControl.DND_OFF.label)
            clickDialogText("Save")
            val action = Action(trigger.device, ActionId("phone.dnd_off"))
            await("the saved phone assignment") { onActivity { bridge.deviceAssignment(trigger) == listOf(action) } }

            runner.runOnMainSync {
                check(bridge.inputIdentificationActive)
                bridge.pressPhoneButton(PadButton.PHONE_1)
                check(bridge.latestAssignment == null)
                check(checkNotNull(findText(root, "Done testing")).performClick())
                check(!bridge.inputIdentificationActive && bridge.inputIdentificationTarget == null)
                check(visibleText(root, "Test controls"))
                check(bridge.deviceAssignment(trigger) == listOf(action))
                check(!visibleText(root, "Stop listening"))
            }

            runner.runOnMainSync {
                activity.findViewById<BottomNavigationView>(R.id.main_navigation).selectedItemId = R.id.nav_remote
            }
            await("the phone input in Assignments") { onActivity { findText(root, "Phone controls")?.performClick() == true } }
            clickDialogText("Test controls")
            runner.runOnMainSync {
                check(bridge.inputIdentificationActive)
                check(!visibleText(root, "Stop listening"))
                check(checkNotNull(findText(root, "Done testing")).performClick())
                check(activity.findViewById<BottomNavigationView>(R.id.main_navigation).selectedItemId == R.id.nav_remote)
                check(!bridge.inputIdentificationActive)
            }
            clickDialogText("Done")
            runner.runOnMainSync {
                original = bridge.activeRemoteProfile
                val document = PortableRemoteProfile.decode(bridge.exportRemoteProfile().inputStream())
                val imported = checkNotNull(bridge.importRemoteProfile(document))
                check(bridge.activeRemoteProfile == original)
                bridge.selectNamedRemoteProfile(imported)
                check(bridge.importedDeviceAssignments.size == 1)
                check(bridge.deviceAssignment(trigger).isEmpty())
            }
            val restore = "Restore imported assignments (1)"
            await(restore) { onActivity { findText(root, restore)?.performClick() == true } }
            clickDialogText("Phone controls · ${PadButton.PHONE_1.label}\n${PhoneControl.DND_OFF.label}")
            clickDialogText("Phone controls")
            clickDialogText(PadButton.PHONE_1.label)
            clickDialogText("${PhoneControl.DND_OFF.label} · Phone controls\nChoose output")
            clickDialogText(PhoneControl.DND_OFF.label)
            clickDialogText("Save")
            runner.runOnMainSync {
                check(bridge.deviceAssignment(trigger) == listOf(action))
                check(bridge.importedDeviceAssignments.isEmpty())
                check(bridge.latestAssignment == null)
                val restored = bridge.activeRemoteProfile
                check(bridge.renameNamedRemoteProfile("Restored controls") == null)
                bridge.selectNamedRemoteProfile(original)
                check(bridge.activeRemoteProfile == original && bridge.deviceAssignment(trigger) == listOf(action))
                bridge.selectNamedRemoteProfile(restored)
                check(bridge.activeRemoteProfile.id == restored.id && bridge.activeRemoteProfile.name == "Restored controls")
                check(bridge.deviceAssignment(trigger) == listOf(action))
                check(bridge.latestAssignment == null)
            }
            await("the renamed profile header") { onActivity { visibleText(root, "Profile · Restored controls") } }
        } finally {
            runner.runOnMainSync {
                if (bound.count == 0L) {
                    bridge.stopInputIdentification(clearResults = true)
                    bridge.setGadgetbridgeEnabled(previousGadgetbridge["enabled"] == true)
                }
                gadgetbridgePrefs.edit().apply {
                    val enabled = previousGadgetbridge["enabled"] as? Boolean
                    if (enabled == null) remove("enabled") else putBoolean("enabled", enabled)
                    putString("action", previousGadgetbridge["action"] as? String)
                }.commit()
                app.unbindService(connection)
                activity.finish()
            }
        }
    }

    @Test
    fun aPortableRoutineShowsTheOriginalActionAndWaitsForAnExplicitOutput() {
        assumeTrue(Build.HARDWARE == "ranchu")
        val app = runner.targetContext
        val activity = launch()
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
        var startingProfile: Profile? = null
        try {
            check(bound.await(10, TimeUnit.SECONDS))
            val routine = TakeMacro.START.routine
            val name = "Portable phone routine"
            val actionLabel = PhoneControl.DND_OFF.label
            val originalLabel = "$actionLabel · Phone controls\nChoose output"
            lateinit var step: RoutineStep.DeviceAction
            runner.runOnMainSync {
                startingProfile = bridge.activeRemoteProfile
                val fixtureProfile = "Routine transfer ${UUID.randomUUID().toString().take(8)}"
                check(bridge.createNamedRemoteProfile(fixtureProfile) == null)
                val phone = checkNotNull(bridge.registeredDevices()[AndroidPhoneDevice.ref])
                val action = Action(phone.id, checkNotNull(AndroidPhoneDevice.actionId(PhoneControl.DND_OFF)))
                step = RoutineStep.DeviceAction(action, RoutineStepPolicy(11, continueOnFailure = true))
                check(bridge.saveTakeMacroSettings(routine, TakeMacroSettings(name = name, cameraEnabled = false)
                    .withSteps(listOf(step))))
                val file = PortableRemoteProfile.decode(bridge.exportRemoteProfile().inputStream())
                val imported = checkNotNull(bridge.importRemoteProfile(file))
                bridge.selectNamedRemoteProfile(imported)
                check(bridge.takeMacroSettings(routine).deviceSteps.single().action == null)
                activity.findViewById<BottomNavigationView>(R.id.main_navigation).selectedItemId = R.id.nav_routines
            }

            clickDialogText("Run $name")
            clickDialogText("Edit routine")
            clickDialogText(originalLabel)
            await("the device step editor") {
                runner.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText("Step settings")
                    ?.any { it.isVisibleToUser } == true
            }
            clickDialogText(originalLabel)
            clickDialogText("Phone controls")
            clickDialogText("$actionLabel on Phone controls")
            clickDialogText("Apply")
            clickDialogText("Save")
            await("the rebound routine step") { onActivity { bridge.takeMacroSettings(routine).deviceSteps == listOf(step) } }
            runner.runOnMainSync { check(bridge.latestAssignment == null && !bridge.routineArmed) }
        } finally {
            runner.runOnMainSync {
                startingProfile?.let { bridge.selectNamedRemoteProfile(it) }
                app.unbindService(connection)
                activity.finish()
            }
        }
    }

    @Test
    fun savedCasioWatchesKeepSeparateAssignmentsWhenSwitchedAndForgotten() {
        assumeTrue(Build.HARDWARE.startsWith("ranchu"))
        val app = runner.targetContext
        val preferences = app.getSharedPreferences("mappings", Context.MODE_PRIVATE)
        val watches = CasioWatchRegistrations(preferences)
        check(watches.snapshot().isEmpty()) { "Use fresh app data for the saved-watch fixture." }
        val first = checkNotNull(LegacyDeviceRegistrations.watchRef("02:00:00:00:0A:01"))
        val second = checkNotNull(LegacyDeviceRegistrations.watchRef("02:00:00:00:0A:02"))
        check(preferences.edit().putString("casio_watch", first.localId).commit())
        val activity = launch()
        val root = activity.window.decorView
        val bound = CountDownLatch(1)
        lateinit var bridge: BridgeService
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bridge = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val bindings = mutableMapOf<Trigger, List<Action>>()
        var startingProfile: Profile? = null
        check(app.bindService(Intent(app, BridgeService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            check(bound.await(10, TimeUnit.SECONDS))
            lateinit var activeWatchRow: String
            lateinit var firstTrigger: Trigger
            lateinit var secondTrigger: Trigger
            runner.runOnMainSync {
                startingProfile = bridge.activeRemoteProfile
                check(bridge.createNamedRemoteProfile("Saved watches ${UUID.randomUUID().toString().take(8)}") == null)
                val legacy = bridge.registeredDevices()
                val legacyWatch = checkNotNull(legacy[first])
                check(legacyWatch.enabled && legacy[second] == null)
                val output = checkNotNull(legacy[AndroidPhoneDevice.ref]).id
                val control = ControlId("LOWER_RIGHT")
                firstTrigger = Trigger(legacyWatch.id, control, Gesture.ACTIVATE)
                bindings[firstTrigger] = listOf(Action(output, ActionId("phone.dnd_off")))
                check(bridge.setDeviceAssignment(firstTrigger, bindings.getValue(firstTrigger))) { bridge.remoteFeedback }
                watches.remember(second, "Fixture Casio B")
                val added = bridge.registeredDevices()
                val savedSecond = checkNotNull(added[second])
                check(added[first]?.id == firstTrigger.device && !savedSecond.enabled)
                check(bridge.casioWatchAddress == first.localId)
                secondTrigger = Trigger(savedSecond.id, control, Gesture.ACTIVATE)
                bindings[secondTrigger] = listOf(Action(output, ActionId("phone.dnd_on")))
                check(bridge.setDeviceAssignment(secondTrigger, bindings.getValue(secondTrigger))) { bridge.remoteFeedback }
                activeWatchRow = "Casio watch\n${bridge.casioListenerState}"
            }
            await("both Casio watches and the inactive watch detail") { onActivity {
                visibleText(root, activeWatchRow) && findText(root, "Fixture Casio B\nOff")?.performClick() == true
            } }
            runner.runOnMainSync {
                check(visibleText(root, "Switch to this watch") && !visibleText(root, "Test controls"))
                check(checkNotNull(findText(root, "Switch to this watch")).performClick())
                check(bridge.casioWatchAddress == first.localId)
                val requirement = when {
                    app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED ->
                        "Allow Nearby devices access"
                    !bridge.bluetoothEnabled -> "Turn on Bluetooth"
                    else -> "Pair this watch"
                }
                check(bridge.remoteFeedback.startsWith(requirement)) { bridge.remoteFeedback }
                check(checkNotNull(findText(root, "Controls and assignments")).performClick())
            }
            await("the inactive watch's own assignment") {
                runner.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(PhoneControl.DND_ON.label)
                    ?.any { it.text?.toString() == "Lower-right short press\n${PhoneControl.DND_ON.label} · Phone controls" } == true
            }
            clickDialogText("Done")
            await("the original watch settings") { onActivity {
                findText(root, "Back to devices")?.performClick() == true &&
                    findText(root, activeWatchRow)?.performClick() == true
            } }
            runner.runOnMainSync {
                check(checkNotNull(findText(root, "Turn off watch")).performClick())
                check(bridge.casioWatchAddress == null && bridge.registeredDevices()[first]?.id == firstTrigger.device)
                check(checkNotNull(findText(root, "Back to devices")).performClick())
                // Model Android selecting the second paired watch without a physical Bluetooth bond.
                watches.remember(second, "Fixture Casio B", activate = true)
                check(bridge.registeredDevices()[second]?.enabled == true)
            }
            await("the first saved watch after switching") { onActivity {
                findText(root, "Casio watch\nOff")?.performClick() == true
            } }
            runner.runOnMainSync { check(checkNotNull(findText(root, "Forget saved device")).performClick()) }
            await("the saved binding count in the removal confirmation") {
                runner.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText("1 saved assignment uses this device.")
                    ?.isNotEmpty() == true
            }
            clickDialogText("Cancel")
            runner.runOnMainSync {
                check(bridge.registeredDevices()[first]?.id == firstTrigger.device)
                check(checkNotNull(findText(root, "Forget saved device")).performClick())
            }
            clickDialogText("Forget")
            await("the first watch to leave Devices") { onActivity { bridge.registeredDevices()[first] == null } }
            runner.runOnMainSync {
                check(bridge.casioWatchAddress == second.localId)
                check(bridge.registeredDevices()[second]?.id == secondTrigger.device)
                watches.remember(first, "Fixture Casio A")
                check(bridge.registeredDevices()[first]?.id == firstTrigger.device)
                check(bindings.all { (trigger, expected) -> bridge.deviceAssignment(trigger) == expected })
                check(bridge.forgetCasioWatch(second))
                check(bridge.casioWatchAddress == null && bridge.registeredDevices()[first]?.enabled == false)
                watches.remember(second, "Fixture Casio B")
                check(bridge.registeredDevices()[second]?.id == secondTrigger.device)
                check(bridge.deviceAssignment(secondTrigger) == bindings.getValue(secondTrigger))
                check(bridge.latestAssignment == null)
            }
        } finally {
            runner.runOnMainSync {
                if (bound.count == 0L) {
                    watches.remember(first, null)
                    watches.remember(second, null)
                    bindings.keys.forEach { bridge.setDeviceAssignment(it, emptyList()) }
                    startingProfile?.let { bridge.selectNamedRemoteProfile(it) }
                }
                watches.forget(first)
                watches.forget(second)
                app.unbindService(connection)
                activity.finish()
            }
        }
    }

    @Test
    fun forgettingOneSavedWifiCameraKeepsOtherCamerasAndItsBindings() {
        assumeTrue(Build.HARDWARE.startsWith("ranchu"))
        val app = runner.targetContext
        val appearance = app.getSharedPreferences("interface", Context.MODE_PRIVATE)
        val oldTour = appearance.all[OnboardingActivity.COMPLETE] as? Boolean
        check(appearance.edit().putBoolean(OnboardingActivity.COMPLETE, true).commit())
        val legacy = app.getSharedPreferences("output_devices", Context.MODE_PRIVATE)
        val oldLegacyX4 = legacy.all["verified_x4"] as? Boolean
        val bookmarks = WifiCameraBookmarks(app.getSharedPreferences("wifi_camera_bookmarks_v1", Context.MODE_PRIVATE))
        val sony = WifiCameraKind.SONY
        val x4 = WifiCameraKind.INSTA360
        val names = mapOf("Fixture Sony A" to sony, "Fixture Sony B" to sony, "Fixture X4 A" to x4, "Fixture X4 B" to x4)
        val capabilities = setOf(CameraOperation.PHOTO, CameraOperation.START)
        val activity = launch()
        val bound = CountDownLatch(1)
        lateinit var bridge: BridgeService
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bridge = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val routine = RoutineRef(UUID.randomUUID().toString())
        val otherRoutine = RoutineRef(UUID.randomUUID().toString())
        val otherProfileName = "Offline setup ${UUID.randomUUID().toString().take(8)}"
        var otherProfile: Profile? = null
        var originalProfile: Profile? = null
        var restoreAssignment: (() -> Unit)? = null
        check(app.bindService(Intent(app, BridgeService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            check(bound.await(10, TimeUnit.SECONDS))
            val root = activity.window.decorView
            val sonyA = sony.ref("Fixture Sony A")
            val x4A = x4.ref("Fixture X4 A")
            val x4B = x4.ref("Fixture X4 B")
            lateinit var trigger: Trigger
            lateinit var assigned: List<Action>
            lateinit var step: RoutineStep.DeviceAction
            runner.runOnMainSync {
                names.forEach { (name, kind) -> bookmarks.remember(kind, name, name, capabilities) }
                check(legacy.edit().putBoolean("verified_x4", true).commit())
                val devices = bridge.registeredDevices()
                val phone = checkNotNull(devices[AndroidPhoneDevice.ref])
                trigger = Trigger(phone.id, ControlId(PadButton.PHONE_1.name), Gesture.ACTIVATE)
                val original = bridge.deviceAssignment(trigger)
                restoreAssignment = { check(bridge.setDeviceAssignment(trigger, original)) }
                val first = checkNotNull(devices[sonyA]).id
                assigned = listOf(Action(first, CameraOperation.PHOTO.action),
                    Action(checkNotNull(devices[x4A]).id, CameraOperation.PHOTO.action))
                check(bridge.setDeviceAssignment(trigger, assigned))
                step = RoutineStep.DeviceAction(Action(first, CameraOperation.START.action), RoutineStepPolicy(7))
                check(bridge.saveTakeMacroSettings(routine, TakeMacroSettings(name = "Fixture camera routine",
                    cameraEnabled = false).withSteps(listOf(step))))
                originalProfile = bridge.activeRemoteProfile
                check(bridge.createNamedRemoteProfile(otherProfileName) == null)
                otherProfile = bridge.activeRemoteProfile
                check(bridge.saveTakeMacroSettings(otherRoutine, TakeMacroSettings(
                    name = "Inactive profile camera routine",
                    cameraEnabled = false,
                ).withSteps(listOf(step))))
                bridge.selectNamedRemoteProfile(checkNotNull(originalProfile))
                check(checkNotNull(findText(root, "Outputs")).performClick())
            }
            verifyWifiSetupSelection(activity, sony, DeviceGuideIds.SONY, "Fixture Sony A", "Fixture Sony B")
            verifyWifiSetupSelection(activity, x4, DeviceGuideIds.X4, "Fixture X4 A", "Fixture X4 B")
            await("Fixture Sony A in Outputs") { onActivity { findText(root, "Fixture Sony A\nSaved")?.performClick() == true } }
            runner.runOnMainSync { check(checkNotNull(findText(root, "Forget saved device")).performClick()) }
            await("the impact of forgetting Fixture Sony A") {
                val dialog = runner.uiAutomation.rootInActiveWindow ?: return@await false
                dialog.findAccessibilityNodeInfosByText("1 saved assignment uses this device.").isNotEmpty() &&
                    dialog.findAccessibilityNodeInfosByText("Fixture camera routine").isNotEmpty() &&
                    dialog.findAccessibilityNodeInfosByText(otherProfileName).isNotEmpty() &&
                    dialog.findAccessibilityNodeInfosByText("Inactive profile camera routine").isNotEmpty()
            }
            clickDialogText("Cancel")
            runner.runOnMainSync {
                check(bridge.registeredDevices()[sonyA]?.id == assigned[0].device)
                check(checkNotNull(findText(root, "Forget saved device")).performClick())
            }
            clickDialogText("Forget")
            await("Fixture Sony B after removal") { onActivity { visibleText(root, "Fixture Sony B\nSaved") } }
            runner.runOnMainSync {
                check(bridge.registeredDevices()[sonyA] == null)
                check(bridge.deviceAssignment(trigger) == assigned)
                check(bridge.takeMacroSettings(routine).deviceSteps == listOf(step))
                check(bridge.forgetWifiCamera(x4, x4A) == null)
                check(bridge.registeredDevices()[x4A] == null && bridge.registeredDevices()[x4B] != null)
                check(bridge.forgetWifiCamera(x4, x4B) == null)
                check(bridge.registeredDevices()[SavedOutputDevices.legacyX4] == null)
                names.forEach { (name, kind) -> bookmarks.remember(kind, name, name, capabilities) }
                val restored = bridge.registeredDevices()
                check(restored[sonyA]?.id == assigned[0].device && restored[x4A]?.id == assigned[1].device)
                check(bridge.deviceAssignment(trigger) == assigned)
                check(bridge.latestAssignment == null)
            }
        } finally {
            runner.runOnMainSync {
                originalProfile?.let { bridge.selectNamedRemoteProfile(it) }
                if (bound.count == 0L && routine in bridge.routines) check(bridge.deleteRoutine(routine))
                restoreAssignment?.invoke()
                otherProfile?.let {
                    bridge.selectNamedRemoteProfile(it)
                    if (otherRoutine in bridge.routines) check(bridge.deleteRoutine(otherRoutine))
                    bridge.selectNamedRemoteProfile(checkNotNull(originalProfile))
                }
                names.forEach { (name, kind) -> bookmarks.forget(kind, kind.ref(name)) }
                legacy.edit().apply {
                    if (oldLegacyX4 == null) remove("verified_x4") else putBoolean("verified_x4", oldLegacyX4)
                }.commit()
                appearance.edit().apply {
                    if (oldTour == null) remove(OnboardingActivity.COMPLETE) else putBoolean(OnboardingActivity.COMPLETE, oldTour)
                }.commit()
                app.unbindService(connection)
                activity.finish()
            }
        }
    }

    private fun verifyWifiSetupSelection(activity: MainActivity, kind: WifiCameraKind, guide: String,
                                         selected: String, other: String) {
        val factory = MainActivity::class.java.getDeclaredMethod("wifiCameraSetupRequest", WifiCameraKind::class.java,
            String::class.java).apply { isAccessible = true }
        fun request() = checkNotNull(factory.invoke(activity, kind, guide) as? WifiCameraSetupRequest)
        val root = activity.window.decorView
        await("$selected in Outputs") { onActivity { findText(root, "$selected\nSaved")?.performClick() == true } }
        runner.runOnMainSync {
            val original = request()
            check(original.isCurrent && original.accepts(selected) && !original.accepts(other))
            val navigation = activity.findViewById<BottomNavigationView>(R.id.main_navigation)
            navigation.selectedItemId = R.id.nav_settings
            check(!original.isCurrent)
            navigation.selectedItemId = R.id.nav_control
            check(!original.isCurrent && request().accepts(selected))
            check(checkNotNull(findText(root, "Back to devices")).performClick())
            check(checkNotNull(findText(root, "$other\nSaved")).performClick())
            val replacement = request()
            check(replacement.isCurrent && replacement.accepts(other) && !replacement.accepts(selected))
            check(!original.isCurrent && original.accepts(selected) && !original.accepts(other))
            check(checkNotNull(findText(root, "Back to devices")).performClick())
        }
    }

    private fun onActivity(check: () -> Boolean): Boolean {
        var result = false
        runner.runOnMainSync { result = check() }
        return result
    }

    private fun clickDialogText(text: String) = await("the dialog action '$text'") {
        val node = runner.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(text)
            ?.firstOrNull { it.isVisibleToUser && (it.text?.toString() == text || it.contentDescription?.toString() == text) }
        node?.let { it.click() } == true
    }

    private fun AccessibilityNodeInfo.click(): Boolean =
        if (isClickable) performAction(AccessibilityNodeInfo.ACTION_CLICK) else parent?.click() == true

    private fun await(expected: String, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + TimeUnit.SECONDS.toMillis(8)
        while (SystemClock.uptimeMillis() < deadline) {
            if (check()) return
            SystemClock.sleep(50)
        }
        error("OpenBridge did not show $expected.")
    }
}
