package app.gripbridge.remote

import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import app.gripbridge.BridgeService
import app.gripbridge.MainActivity
import app.gripbridge.NativeChecks
import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.PadAction
import app.gripbridge.core.PadButton
import app.gripbridge.core.RoutineRef
import app.gripbridge.core.TakeMacroSettings
import app.gripbridge.interop.Action
import app.gripbridge.interop.ActionId
import app.gripbridge.interop.Profile
import app.gripbridge.interop.AndroidPhoneDevice
import app.gripbridge.interop.GadgetbridgeRegistration
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.junit.Test

/** Opt-in on an isolated emulator with a configured screen lock and the signed Gadgetbridge sender fixture. */
class GadgetbridgeRefreshProbe {
    private val runner = NativeChecks.instance
    private val app = runner.targetContext
    private val relay = ComponentName("nodomain.freeyourgadget.gadgetbridge",
        "nodomain.freeyourgadget.gadgetbridge.OpenBridgeGestureFixture")

    @Test fun lockedGestureRunsOneSavedRoutineAndDuplicateDoesNotCrossReceiverRefresh() {
        check(Build.HARDWARE.startsWith("ranchu"))
        val lock = app.getSystemService(KeyguardManager::class.java)
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val serviceIntent = Intent(app, BridgeService::class.java)
        lateinit var bridge: BridgeService
        val bound = CountDownLatch(1)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bridge = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val playback = LinkedBlockingQueue<Unit>()
        val nextTrack = LinkedBlockingQueue<Unit>()
        val session = MediaSession(app, "Gadgetbridge routine fixture")
        check(app.bindService(serviceIntent, connection, Context.BIND_AUTO_CREATE))
        try {
            check(bound.await(10, TimeUnit.SECONDS))
            session.setCallback(object : MediaSession.Callback() {
                override fun onSkipToPrevious() { playback.add(Unit) }
                override fun onSkipToNext() { nextTrack.add(Unit) }
            }, Handler(Looper.getMainLooper()))
            session.setPlaybackState(PlaybackState.Builder().setActions(
                PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SKIP_TO_NEXT)
                .setState(PlaybackState.STATE_PAUSED, 0L, 0f).build())
            session.isActive = true
            waitFor { app.packageName in bridge.mediaTargets() && activity.hasWindowFocus() }
            val routine = RoutineRef(UUID.randomUUID().toString())
            val otherRoutine = RoutineRef(UUID.randomUUID().toString())
            lateinit var watchProfile: Profile
            lateinit var otherProfile: Profile
            runner.runOnMainSync {
                check(bridge.createNamedRemoteProfile("Watch fixture ${routine.id.take(8)}") == null)
                check(bridge.saveTakeMacroSettings(routine, TakeMacroSettings(name = "Previous song",
                    cameraEnabled = false, phoneAction = MediaMappingAction.PREVIOUS_TRACK,
                    phonePlayer = app.packageName)))
                bridge.setGadgetbridgeEnabled(true)
                check(bridge.setGadgetbridgeRoutine(GadgetbridgeGesture.SINGLE, routine))
                check(bridge.setGamepadAction(PadButton.PHONE_1, PadAction.RUN_ROUTINE, routine))
                watchProfile = bridge.activeRemoteProfile
                check(bridge.createNamedRemoteProfile("Next track fixture ${otherRoutine.id.take(8)}") == null)
                otherProfile = bridge.activeRemoteProfile
                check(bridge.saveTakeMacroSettings(otherRoutine, TakeMacroSettings(name = "Next song",
                    cameraEnabled = false, phoneAction = MediaMappingAction.NEXT_TRACK,
                    phonePlayer = app.packageName)))
                check(bridge.setGadgetbridgeRoutine(GadgetbridgeGesture.SINGLE, otherRoutine))
                bridge.selectNamedRemoteProfile(watchProfile)
                activity.startService(Intent(serviceIntent).setAction("START").putExtra("sonyName", false))
            }
            waitFor { bridge.active && bridge.remoteActionsArmed && bridge.gadgetbridgeListening }
            runner.runOnMainSync {
                val directory = bridge.registeredDevices()
                val watch = checkNotNull(directory[GadgetbridgeRegistration.ref])
                val phone = checkNotNull(directory[AndroidPhoneDevice.ref])
                val trigger = GadgetbridgeRegistration.input(watch.id, GadgetbridgeGesture.SINGLE, 0).trigger
                val outputs = listOf(Action(phone.id, ActionId("phone.dnd_off")))
                check(bridge.setDeviceAssignment(trigger, outputs))
                bridge.setGadgetbridgeEnabled(false)
                val paused = checkNotNull(bridge.registeredDevices()[GadgetbridgeRegistration.ref])
                check(paused.id == watch.id && !paused.enabled && !bridge.gadgetbridgeListening)
                check(bridge.deviceAssignment(trigger) == outputs)
                bridge.setGadgetbridgeEnabled(true)
                val resumed = checkNotNull(bridge.registeredDevices()[GadgetbridgeRegistration.ref])
                check(resumed.id == watch.id && resumed.enabled && bridge.gadgetbridgeListening)
                check(bridge.deviceAssignment(trigger) == outputs)
                check(bridge.setDeviceAssignment(trigger, emptyList()))
            }
            check(bridge.lastGadgetbridgeGesture == null)
            runner.runOnMainSync { check(bridge.startInputIdentification()) }
            sendFromFixture(checkNotNull(bridge.gadgetbridgeAction), 1)
            waitFor { bridge.lastGadgetbridgeGesture == GadgetbridgeGesture.SINGLE }
            waitFor { bridge.identifiedControl == BridgeService.IdentifiedControl.Gadgetbridge(GadgetbridgeGesture.SINGLE) }
            check(playback.poll(500, TimeUnit.MILLISECONDS) == null) { "The gesture test ran the mapped media step." }
            runner.runOnMainSync {
                bridge.pressPhoneButton(PadButton.PHONE_1)
                check(bridge.identifiedControl == BridgeService.IdentifiedControl.Controller(PadButton.PHONE_1))
            }
            check(playback.poll(500, TimeUnit.MILLISECONDS) == null) { "The phone button test ran the mapped media step." }
            runner.runOnMainSync {
                bridge.selectNamedRemoteProfile(bridge.savedRemoteProfiles.first())
                check(bridge.activeRemoteProfile != watchProfile)
                check(bridge.inputIdentificationActive)
                check(bridge.identifiedControl == null && bridge.inputIdentificationFeedback.isEmpty())
                check(bridge.lastGadgetbridgeGesture == null)
                bridge.selectNamedRemoteProfile(watchProfile)
                bridge.pressPhoneButton(PadButton.PHONE_1)
                check(bridge.inputIdentificationFeedback == "1. Phone · Phone button 1 · Press")
                bridge.stopInputIdentification()
                check(bridge.inputIdentificationFeedback == "1. Phone · Phone button 1 · Press")
                bridge.pressPhoneButton(PadButton.PHONE_1)
            }
            check(playback.poll(4, TimeUnit.SECONDS) != null) { "The phone button did not run the shared routine." }
            check(playback.poll(500, TimeUnit.MILLISECONDS) == null) { "The phone button ran the routine twice." }
            runner.uiAutomation.executeShellCommand("input keyevent KEYCODE_SLEEP").close()
            waitFor { lock.isKeyguardLocked && !activity.hasWindowFocus() }

            sendFromFixture(checkNotNull(bridge.gadgetbridgeAction), 1)
            check(playback.poll(4, TimeUnit.SECONDS) != null) { "Locked gesture did not run the media step." }
            check(playback.poll(500, TimeUnit.MILLISECONDS) == null)
            waitFor { bridge.takeMacroFeedback.contains("Sent") }
            runner.runOnMainSync {
                bridge.selectNamedRemoteProfile(otherProfile)
                check(bridge.activeRemoteProfile == otherProfile && bridge.lastGadgetbridgeGesture == null)
            }
            check(playback.poll(350, TimeUnit.MILLISECONDS) == null && nextTrack.isEmpty())
            sendFromFixture(checkNotNull(bridge.gadgetbridgeAction), 1)
            check(nextTrack.poll(4, TimeUnit.SECONDS) != null) { "Locked gesture did not use the new profile." }
            check(nextTrack.poll(500, TimeUnit.MILLISECONDS) == null && playback.isEmpty())

            runner.runOnMainSync {
                bridge.runTakeMacroFromUi(otherRoutine, delayMs = 5_000, description = "Fixture countdown",
                    keepAwakeForCountdown = true)
                check(bridge.routineArmed)
            }
            sendFromFixture(checkNotNull(bridge.gadgetbridgeAction), 1)
            waitFor { bridge.gadgetbridgeFeedback.contains("A routine is already running.") }
            check(nextTrack.poll(350, TimeUnit.MILLISECONDS) == null) { "The gesture started a second routine." }
            check(nextTrack.poll(6, TimeUnit.SECONDS) != null) { "The original countdown did not run." }
            check(nextTrack.poll(500, TimeUnit.MILLISECONDS) == null) { "The blocked gesture was replayed." }
            checkDuplicateAfterRefresh()
            check(lock.isKeyguardLocked)
        } finally {
            session.release()
            runner.runOnMainSync {
                if (bound.count == 0L) bridge.stopBridge()
                app.unbindService(connection)
                activity.finish()
            }
        }
    }

    private fun checkDuplicateAfterRefresh() {
        val action = GadgetbridgeInput.newAction()
        val received = LinkedBlockingQueue<GadgetbridgeGesture>()
        val clock = AtomicLong(1_000_000_000L)
        val input = GadgetbridgeInput(app, { gesture, _ -> received.add(gesture) }, clock::get)
        runner.runOnMainSync {
            input.listen(action)
            check(input.listening)
        }
        try {
            app.sendBroadcast(Intent(action).setPackage(app.packageName).putExtra("button_id", 3))
            check(received.poll(350, TimeUnit.MILLISECONDS) == null) { "An app without the sender permission was accepted." }
            sendFromFixture(action, 1)
            check(received.poll(4, TimeUnit.SECONDS) == GadgetbridgeGesture.SINGLE)
            runner.runOnMainSync { input.listen(action) }
            clock.addAndGet(80_000_000L)
            sendFromFixture(action, 1)
            // A different gesture acts as an ordering witness from the same sender.
            sendFromFixture(action, 2)
            check(received.poll(4, TimeUnit.SECONDS) == GadgetbridgeGesture.DOUBLE)

            clock.addAndGet(250_000_000L)
            sendFromFixture(action, 1)
            check(received.poll(4, TimeUnit.SECONDS) == GadgetbridgeGesture.SINGLE)
            check(received.poll(300, TimeUnit.MILLISECONDS) == null)
        } finally {
            runner.runOnMainSync { input.stop() }
        }
    }

    private fun sendFromFixture(action: String, button: Int) {
        app.sendBroadcast(Intent("app.gripbridge.fixture.RELAY_GESTURE").setComponent(relay)
            .putExtra("action", action).putExtra("button_id", button))
    }

    private fun waitFor(predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (!predicate() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
        check(predicate())
    }
}
