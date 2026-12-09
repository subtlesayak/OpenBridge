package app.gripbridge

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import app.gripbridge.ble.DjiCameraClient
import app.gripbridge.core.BridgeCoordinator
import app.gripbridge.core.BridgeStartup
import app.gripbridge.core.CasioShortAction
import app.gripbridge.core.DjiGattSetup
import app.gripbridge.core.DjiProtocol
import app.gripbridge.core.DjiSession
import app.gripbridge.core.MappingAction
import app.gripbridge.core.PadAction
import app.gripbridge.core.PadButton
import app.gripbridge.core.RemoteProfile
import app.gripbridge.core.RoutineCondition
import app.gripbridge.core.RoutineRef
import app.gripbridge.core.SonyKey
import app.gripbridge.core.TakeMacroSettings
import app.gripbridge.interop.Action
import app.gripbridge.interop.ActionStatus
import app.gripbridge.interop.AndroidHidRegistrations
import app.gripbridge.interop.ControlId
import app.gripbridge.interop.DeviceId
import app.gripbridge.interop.DjiAssignmentRouting
import app.gripbridge.interop.Gesture
import app.gripbridge.interop.InputEvent
import app.gripbridge.interop.LegacyDeviceRegistrations
import app.gripbridge.interop.RoutineStep
import app.gripbridge.interop.RoutineStepPolicy
import app.gripbridge.interop.Trigger
import app.gripbridge.ui.OnboardingActivity
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.avmedia.gshockapi.io.IO.WatchButton
import org.junit.Test

/** Exercises the service and DJI session on a disposable emulator with a synthetic transport. */
class DjiControlAssignmentProbe {
    private val runner = NativeChecks.instance

    @Test fun savedControlsKeepTheirCameraAndReportAcknowledgmentAndCompletion() {
        check(Build.HARDWARE.startsWith("ranchu"))
        val app = runner.targetContext
        val preferences = app.getSharedPreferences("interface", Context.MODE_PRIVATE)
        val oldTour = preferences.all[OnboardingActivity.COMPLETE] as? Boolean
        check(preferences.edit().putBoolean(OnboardingActivity.COMPLETE, true).commit())
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var bridge: BridgeService
        val bound = CountDownLatch(1)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bridge = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val binding = app.bindService(Intent(app, BridgeService::class.java), connection, Context.BIND_AUTO_CREATE)
        val prefs = app.getSharedPreferences("dji", Context.MODE_PRIVATE)
        val watch = BridgeService::class.java.getDeclaredMethod("acceptCasioGesture", WatchButton::class.java, Long::class.javaPrimitiveType)
            .apply { isAccessible = true }
        val packet = BridgeService::class.java.getDeclaredMethod("acceptRemotePacket", ByteArray::class.java, Long::class.javaPrimitiveType)
            .apply { isAccessible = true }
        fun watchPress(time: Long = SystemClock.elapsedRealtimeNanos()) {
            watch.invoke(bridge, WatchButton.LOWER_RIGHT, time)
        }
        fun result() = bridge.latestAssignment?.outputs?.single()
        var camera: CameraFixture? = null
        try {
            check(binding && bound.await(10, TimeUnit.SECONDS))
            onMain {
                check(bridge.createNamedRemoteProfile("Saved camera fixture") == null)
                activity.startService(BridgeControls.command(activity, BridgeControls.ACTION_START,
                    BridgeStartup.ClaimedOrigin.UI_USER_ACTIVATION))
            }
            val deadline = SystemClock.elapsedRealtime() + 8_000L
            var ready = false
            while (!ready && SystemClock.elapsedRealtime() < deadline) {
                onMain { ready = bridge.active && bridge.remoteActionsArmed }
                if (!ready) SystemClock.sleep(40)
            }
            check(ready)
            onMain {
                check(prefs.edit().putString("bookmark_$PRIMARY", "Camera fixture").putBoolean("paired_$PRIMARY", true)
                    .putString("bookmark_$OTHER", "Offline camera fixture").putBoolean("paired_$OTHER", true).commit())
                val fixture = CameraFixture(bridge.dji)
                camera = fixture
                fixture.open()
                val registered = bridge.registeredDevices()
                val target = checkNotNull(registered[LegacyDeviceRegistrations.djiRef(PRIMARY)]).id
                val offline = checkNotNull(registered[LegacyDeviceRegistrations.djiRef(OTHER)]).id
                check(bridge.setCasioShortAction(CasioShortAction.SHUTTER))
                for (profile in RemoteProfile.entries) {
                    bridge.selectRemoteProfile(profile)
                    fixture.status(mode = 5)
                    val count = fixture.frames.size
                    watchPress()
                    val photo = fixture.frames.last()
                    check(fixture.frames.size == count + 1 && photo.set == 0 && photo.id == 0x11) {
                        "Expected one photo command in $profile. ${bridge.casioWatchStatus}"
                    }
                    check(result()?.action?.device == target && result()?.receipt == null)
                    fixture.session.receive(DjiProtocol.Frame(0x20, photo.sequence, 0, 0x11, byteArrayOf(0)))
                    check(result()?.receipt?.status == ActionStatus.ACKNOWLEDGED)

                    fixture.status(mode = 1)
                    watchPress()
                    val record = fixture.frames.last()
                    check(fixture.frames.size == count + 2 && record.set == 0x1D && record.id == 3) {
                        "Expected one recording command in $profile. ${bridge.casioWatchStatus}"
                    }
                    fixture.session.receive(DjiProtocol.Frame(0x20, record.sequence, 0x1D, 3, ByteArray(5)))
                    check(result()?.receipt == null)
                    fixture.status(mode = 1, recording = true)
                    check(result()?.receipt?.status == ActionStatus.CONFIRMED)
                }

                fixture.status(mode = 5)
                val count = fixture.frames.size
                val coordinator = BridgeService::class.java.getDeclaredField("coordinator")
                    .apply { isAccessible = true }.get(bridge) as BridgeCoordinator
                coordinator.beginSonyPairing()
                watchPress()
                coordinator.finishSonyPairing()
                bridge.cameraOwnership.reserveStandaloneGallery()
                watchPress()
                bridge.cameraOwnership.stop()
                check(bridge.startInputIdentification())
                watchPress()
                bridge.stopInputIdentification()
                check(fixture.frames.size == count)

                val beforeReconnect = SystemClock.elapsedRealtimeNanos()
                fixture.refreshLinkTimestamp()
                watchPress(beforeReconnect)
                check(result()?.receipt?.detail?.contains("connection changed") == true)
                check(fixture.frames.size == count)

                bridge.selectRemoteProfile(RemoteProfile.CAMERA)
                check(bridge.setMapping(SonyKey.MOVIE, MappingAction.CAPTURE_PHOTO, PRIMARY))
                packet.invoke(bridge, byteArrayOf(1, 0x0F), SystemClock.elapsedRealtimeNanos())
                packet.invoke(bridge, byteArrayOf(1, 0x0F), SystemClock.elapsedRealtimeNanos())
                packet.invoke(bridge, byteArrayOf(1, 0x0E), SystemClock.elapsedRealtimeNanos())
                check(fixture.frames.size == count + 1 && result()?.action?.device == target)
                fixture.session.disconnect()
                check(result()?.receipt?.status == ActionStatus.UNCONFIRMED)
                fixture.authorize()
                fixture.status(mode = 5)
                check(bridge.setGamepadAction(PadButton.PHONE_1, PadAction.TAKE_PHOTO, cameraAddress = OTHER))
                check(bridge.registeredDevices().find(offline) != null)
            }
            SystemClock.sleep(40)
            onMain {
                val before = checkNotNull(camera).frames.size
                bridge.pressPhoneButton(PadButton.PHONE_1)
                check(result()?.receipt?.status == ActionStatus.FAILED)
                check(result()?.label?.contains("Offline camera fixture") == true)
                check(checkNotNull(camera).frames.size == before)
            }
            verifyHidDisconnectIsolation(activity, app, prefs, bridge, checkNotNull(camera))
        } finally {
            onMain {
                camera?.close()
                prefs.edit().remove("bookmark_$PRIMARY").remove("paired_$PRIMARY")
                    .remove("bookmark_$OTHER").remove("paired_$OTHER").apply()
                if (bound.count == 0L) bridge.stopBridge()
                if (binding) app.unbindService(connection)
                activity.finish()
                preferences.edit().apply {
                    if (oldTour == null) remove(OnboardingActivity.COMPLETE)
                    else putBoolean(OnboardingActivity.COMPLETE, oldTour)
                }.commit()
            }
        }
    }

    private fun verifyHidDisconnectIsolation(
        activity: MainActivity, app: Context, prefs: SharedPreferences, bridge: BridgeService, primary: CameraFixture,
    ) {
        val secondaryClient = DjiCameraClient(app, prefs, log = {}, selectAuthorizedCamera = false)
        val secondary = CameraFixture(secondaryClient, OTHER)
        val secondarySlot = BridgeService::class.java.getDeclaredField("secondaryCamera").apply { isAccessible = true }
        val hid = app.getSharedPreferences("android_hid_inputs_v1", Context.MODE_PRIVATE)
        val firstPad = "fixture-saved-controller-a"
        val secondPad = "fixture-saved-controller-b"
        val photo = checkNotNull(DjiAssignmentRouting.actionId(MappingAction.CAPTURE_PHOTO))

        fun receipt(event: InputEvent) = bridge.recentAssignments().first { it.input == event }.outputs.single().receipt

        fun verify(firstDescriptor: String, secondDescriptor: String, firstInput: DeviceId, secondInput: DeviceId) {
            SystemClock.sleep(20)
            onMain {
                val firstCount = primary.frames.size
                val secondCount = secondary.frames.size
                bridge.acceptHidGamepad("First fixture controller", firstDescriptor, PadButton.SOUTH,
                    false, SystemClock.uptimeMillis())
                val first = checkNotNull(bridge.latestAssignment).input
                check(first.trigger.device == firstInput && receipt(first) == null)
                bridge.acceptHidGamepad("Second fixture controller", secondDescriptor, PadButton.EAST,
                    false, SystemClock.uptimeMillis())
                val second = checkNotNull(bridge.latestAssignment).input
                check(second.trigger.device == secondInput && receipt(second) == null)
                check(primary.frames.size == firstCount + 1 && secondary.frames.size == secondCount + 1)

                bridge.onHidInputConnectionChanged(firstDescriptor)
                check(receipt(first)?.status == ActionStatus.UNCONFIRMED && receipt(second) == null)
                secondary.acknowledgePhoto()
                check(receipt(second)?.status == ActionStatus.ACKNOWLEDGED)
                check(bridge.gamepadFeedback.contains("Second fixture controller") && bridge.gamepadFeedback.contains("Acknowledged"))
                primary.acknowledgePhoto()
                check(receipt(first)?.status == ActionStatus.UNCONFIRMED)
            }
            SystemClock.sleep(20)
            onMain {
                val before = primary.frames.size
                bridge.acceptHidGamepad("First fixture controller", firstDescriptor, PadButton.SOUTH,
                    false, SystemClock.uptimeMillis())
                val fresh = checkNotNull(bridge.latestAssignment).input
                check(fresh.trigger.device == firstInput && receipt(fresh) == null)
                check(primary.frames.size == before + 1)
                primary.acknowledgePhoto()
                check(receipt(fresh)?.status == ActionStatus.ACKNOWLEDGED)
            }
        }

        try {
            lateinit var savedInputs: Pair<DeviceId, DeviceId>
            onMain {
                check(bridge.secondaryCamera == null)
                secondarySlot.set(bridge, secondaryClient)
                secondary.open()
                primary.status(mode = 5)
                secondary.status(mode = 5)
                check(hid.edit().putString("$firstPad.label", "First fixture controller")
                    .putStringSet("$firstPad.buttons", setOf(PadButton.SOUTH.name))
                    .putString("$secondPad.label", "Second fixture controller")
                    .putStringSet("$secondPad.buttons", setOf(PadButton.EAST.name)).commit())
                val devices = bridge.registeredDevices()
                val firstId = checkNotNull(devices[AndroidHidRegistrations.ref(firstPad)]).id
                val secondId = checkNotNull(devices[AndroidHidRegistrations.ref(secondPad)]).id
                savedInputs = firstId to secondId
                val firstTrigger = Trigger(firstId, ControlId(PadButton.SOUTH.name), Gesture.ACTIVATE)
                val secondTrigger = Trigger(secondId, ControlId(PadButton.EAST.name), Gesture.ACTIVATE)
                check(bridge.setDeviceAssignment(firstTrigger,
                    listOf(Action(checkNotNull(devices[LegacyDeviceRegistrations.djiRef(PRIMARY)]).id, photo))))
                check(bridge.setDeviceAssignment(secondTrigger,
                    listOf(Action(checkNotNull(devices[LegacyDeviceRegistrations.djiRef(OTHER)]).id, photo))))
            }
            verifySecondCameraControls(activity, bridge, primary, secondary)
            verify(firstPad, secondPad, savedInputs.first, savedInputs.second)

            val firstLegacy = "fixture-unregistered-controller-a"
            val secondLegacy = "fixture-unregistered-controller-b"
            onMain {
                check(bridge.setGamepadAction(PadButton.SOUTH, PadAction.TAKE_PHOTO, cameraAddress = PRIMARY))
                check(bridge.setGamepadAction(PadButton.EAST, PadAction.TAKE_PHOTO, cameraAddress = OTHER))
            }
            verify(firstLegacy, secondLegacy, AndroidHidRegistrations.unregisteredId(firstLegacy),
                AndroidHidRegistrations.unregisteredId(secondLegacy))

            onMain {
                val directory = bridge.registeredDevices()
                val primaryOutput = checkNotNull(directory[LegacyDeviceRegistrations.djiRef(PRIMARY)]).id
                val secondaryOutput = checkNotNull(directory[LegacyDeviceRegistrations.djiRef(OTHER)]).id
                val outputs = listOf(Action(primaryOutput, photo), Action(secondaryOutput, photo))
                check(bridge.setShareRoutinesAcrossRemotes(true))
                check(bridge.setDeviceAssignment(Trigger(savedInputs.first, ControlId(PadButton.SOUTH.name), Gesture.ACTIVATE), outputs))
            }
            SystemClock.sleep(20)
            onMain {
                val firstCount = primary.frames.size
                val secondCount = secondary.frames.size
                bridge.acceptHidGamepad("First fixture controller", firstPad, PadButton.SOUTH, false, SystemClock.uptimeMillis())
                check(primary.frames.size == firstCount + 1 && secondary.frames.size == secondCount + 1)
                fun results() = checkNotNull(bridge.latestAssignment).outputs.map { it.receipt?.status }
                check(results() == listOf(null, null))
                primary.session.disconnect()
                check(results() == listOf(ActionStatus.UNCONFIRMED, null))
                secondary.acknowledgePhoto()
                check(results() == listOf(ActionStatus.UNCONFIRMED, ActionStatus.ACKNOWLEDGED))

                val routine = RoutineRef(UUID.randomUUID().toString())
                val secondaryCamera = checkNotNull(bridge.registeredDevices()[LegacyDeviceRegistrations.djiRef(OTHER)])
                check(bridge.saveTakeMacroSettings(routine, TakeMacroSettings(
                    name = "Second camera readiness",
                    cameraEnabled = false,
                    condition = RoutineCondition.CAMERA_READY,
                ).withSteps(listOf(RoutineStep.DeviceAction(Action(secondaryCamera.id, photo), RoutineStepPolicy(5))))))
                secondary.status(mode = 5)
                bridge.runTakeMacroFromUi(routine)
                check(primary.frames.size == firstCount + 1 && secondary.frames.size == secondCount + 2) {
                    bridge.remoteFeedback
                }
                secondary.acknowledgePhoto()
                check(results() == listOf(ActionStatus.ACKNOWLEDGED))

                val primaryRef = checkNotNull(LegacyDeviceRegistrations.djiRef(PRIMARY))
                val secondRef = checkNotNull(LegacyDeviceRegistrations.djiRef(OTHER))
                val secondTrigger = Trigger(savedInputs.second, ControlId(PadButton.EAST.name), Gesture.ACTIVATE)
                secondary.status(mode = 1, recording = true)
                check(bridge.forgetDjiCamera(secondRef)?.contains("Stop recording") == true)
                check(secondaryClient.hasOpenGatt && bridge.registeredDevices()[secondRef]?.id == secondaryCamera.id)
                secondary.close()
                check(bridge.forgetDjiCamera(secondRef) == null)
                check(bridge.registeredDevices()[primaryRef] != null)
                check(bridge.registeredDevices()[secondRef] == null && prefs.getBoolean("paired_$OTHER", false))
                check(bridge.deviceAssignment(secondTrigger) == listOf(Action(secondaryCamera.id, photo)))
                val frameCounts = primary.frames.size to secondary.frames.size
                bridge.runTakeMacroFromUi(routine)
                check(bridge.remoteFeedback == "Add the assigned camera again in Devices.") { bridge.remoteFeedback }
                check(frameCounts == (primary.frames.size to secondary.frames.size))
                check(prefs.edit().putString("bookmark_$OTHER", secondaryCamera.label).commit())
                check(bridge.registeredDevices()[secondRef]?.id == secondaryCamera.id)
            }
        } finally {
            onMain {
                secondary.close()
                secondarySlot.set(bridge, null)
                hid.edit().remove("$firstPad.label").remove("$firstPad.buttons")
                    .remove("$secondPad.label").remove("$secondPad.buttons").commit()
            }
        }
    }

    private fun verifySecondCameraControls(
        activity: MainActivity, bridge: BridgeService, primary: CameraFixture, second: CameraFixture,
    ) {
        val root = activity.window.decorView
        val (target, firstCount, initialSecondCount) = onMain {
            val id = checkNotNull(bridge.registeredDevices()[LegacyDeviceRegistrations.djiRef(OTHER)]).id
            check(bridge.shortcutActivityVisible)
            second.status(mode = 5)
            Triple(id, primary.frames.size, second.frames.size)
        }
        var secondCount = initialSecondCount
        fun status() = bridge.latestAssignment?.outputs?.single()?.receipt?.status
        fun command(set: Int, id: Int): DjiProtocol.Frame {
            secondCount++
            check(primary.frames.size == firstCount && second.frames.size == secondCount)
            val output = checkNotNull(bridge.latestAssignment).outputs.single()
            check(output.action.device == target && output.receipt == null)
            return second.frames.last().also { check(it.set == set && it.id == id) }
        }

        press(root, "Outputs")
        press(root, "Offline camera fixture\nConnected as second camera")
        onMain {
            val stale = checkNotNull(findButton(root, "Take photo"))
            val previous = bridge.latestAssignment
            second.refreshLinkTimestamp()
            check(stale.performClick())
            check(bridge.latestAssignment == previous && second.frames.size == secondCount)
        }
        press(root, "Take photo")
        onMain {
            command(0, 0x11)
            check(findButton(root, "Take photo")?.isEnabled == false)
            second.acknowledgePhoto()
            check(status() == ActionStatus.ACKNOWLEDGED)
        }
        press(root, "Select Video mode")
        onMain {
            val mode = command(0x1D, 4)
            second.session.receive(DjiProtocol.Frame(0x20, mode.sequence, mode.set, mode.id, byteArrayOf(0)))
            check(status() == null)
            second.status(mode = 1)
            check(status() == ActionStatus.CONFIRMED)
        }
        press(root, "Start recording")
        onMain {
            val record = command(0x1D, 3)
            second.session.receive(DjiProtocol.Frame(0x20, record.sequence, record.set, record.id, ByteArray(5)))
            check(status() == null)
            second.status(mode = 1, recording = true)
            check(status() == ActionStatus.CONFIRMED)
        }
        press(root, "Stop recording")
        onMain {
            val stop = command(0x1D, 3)
            second.session.receive(DjiProtocol.Frame(0x20, stop.sequence, stop.set, stop.id, ByteArray(5)))
            check(status() == null)
            second.status(mode = 1)
            check(status() == ActionStatus.CONFIRMED)
            primary.status(mode = 5)
            second.status(mode = 5)
        }
        press(root, "Back to devices")
    }

    private fun findButton(view: View, label: String): Button? {
        if (!view.isShown) return null
        if (view is Button && view.text.toString() == label) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) findButton(view.getChildAt(index), label)?.let { return it }
        }
        return null
    }

    private fun press(root: View, label: String) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            val pressed = onMain { findButton(root, label)?.takeIf { it.isEnabled }?.performClick() == true }
            if (pressed) return
            SystemClock.sleep(40)
        }
        error("OpenBridge did not show an enabled $label control.")
    }

    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        runner.runOnMainSync { result = runCatching(action) }
        return checkNotNull(result).getOrThrow()
    }

    private class CameraFixture(private val camera: DjiCameraClient, private val address: String = PRIMARY) {
        private fun field(name: String) = DjiCameraClient::class.java.getDeclaredField(name).apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        private val setup = field("setup").get(camera) as DjiGattSetup<Any>
        private val original = camera.session
        val frames = mutableListOf<DjiProtocol.Frame>()
        val session = DjiSession(1, ByteArray(6), SystemClock::elapsedRealtime, { packet, finish ->
            frames += checkNotNull(DjiProtocol.decode(packet))
            finish(true)
        }, {}, {})

        fun open() {
            setup.open(Any())
            field("session").set(camera, session)
            field("selectedAddress").set(camera, address)
            field("selectedName").set(camera, "Camera fixture")
            refreshLinkTimestamp()
            authorize()
        }

        fun authorize() {
            session.begin(true, 1234)
            session.receive(DjiProtocol.Frame(2, 7, 0, 0x19, DjiProtocol.connection(0xFF55, ByteArray(6), 2, 0)))
        }

        fun refreshLinkTimestamp() {
            field("controlLinkOpenedAtNanos").setLong(camera, SystemClock.elapsedRealtimeNanos())
        }

        fun status(mode: Int, recording: Boolean = false) {
            val payload = ByteArray(38).apply {
                this[0] = mode.toByte()
                this[1] = if (recording) 3 else 1
                this[29] = mode.toByte()
            }
            session.receive(DjiProtocol.Frame(0, 8, 0x1D, 2, payload))
        }

        fun acknowledgePhoto() {
            val frame = frames.last()
            check(frame.set == 0 && frame.id == 0x11)
            session.receive(DjiProtocol.Frame(0x20, frame.sequence, 0, 0x11, byteArrayOf(0)))
        }

        fun close() {
            setup.close()
            session.disconnect()
            field("session").set(camera, original)
        }
    }

    private companion object {
        const val PRIMARY = "02:00:00:00:00:A1"
        const val OTHER = "02:00:00:00:00:A2"
    }
}
