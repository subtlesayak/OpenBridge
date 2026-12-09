package app.gripbridge.remote

import app.gripbridge.interop.RoutineStepPolicy
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.session.MediaSession
import android.media.session.PlaybackState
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
import app.gripbridge.core.RemoteProfile
import app.gripbridge.core.RoutineOrder
import app.gripbridge.core.TakeMacro
import app.gripbridge.core.TakeMacroSettings
import app.gripbridge.interop.Action
import app.gripbridge.interop.ActionStatus
import app.gripbridge.interop.AndroidPhoneDevice
import app.gripbridge.interop.DeviceAssignments
import app.gripbridge.interop.ObsRecordingAction
import app.gripbridge.interop.SavedOutputDevices
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Test

/** Opt-in: the host fixture confirms start and closes each stop before readback. */
class ObsRoutineProbe {
    @Test fun authenticatedRecordingGatesTheNextRoutineStep() {
        val runner = NativeChecks.instance
        val app = runner.targetContext
        require(app.packageName == "app.gripbridge.obsprobe")
        val endpoint = checkNotNull(ObsAddress.parse("10.0.2.2", checkNotNull(runner.obsRoutinePort)))
        check(AndroidMediaOutput(app).hasAccess)
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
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
        val played = LinkedBlockingQueue<String>()
        val session = MediaSession(app, "OBS routine fixture")
        var binding = false
        try {
            binding = app.bindService(serviceIntent, connection, Context.BIND_AUTO_CREATE)
            check(binding && bound.await(10, TimeUnit.SECONDS))
            session.setCallback(object : MediaSession.Callback() {
                override fun onPlay() { played.add("play") }
            }, Handler(Looper.getMainLooper()))
            session.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY)
                .setState(PlaybackState.STATE_PAUSED, 0L, 0f).build())
            session.isActive = true
            var configuredRevision = 0
            runner.runOnMainSync {
                bridge.selectRemoteProfile(RemoteProfile.ANDROID_MEDIA)
                bridge.selectMediaTarget(app.packageName)
                check(bridge.mediaTarget == app.packageName)
                check(bridge.configureObs(endpoint, "local-obs-fixture"))
                configuredRevision = bridge.gamepadRevision
                activity.startService(Intent(serviceIntent).setAction("START").putExtra("sonyName", false))
            }
            await { bridge.active && bridge.gamepadRevision != configuredRevision }

            fun run(take: TakeMacro, name: String, continueOnFailure: Boolean) {
                runner.runOnMainSync {
                    val routine = take.routine
                    check(bridge.saveTakeMacroSettings(routine, TakeMacroSettings(
                        name = name,
                        order = RoutineOrder.OBS_FIRST.steps,
                        cameraEnabled = false,
                        obsRecording = true,
                        obs = RoutineStepPolicy(4, continueOnFailure),
                        phoneAction = MediaMappingAction.PLAY,
                    )))
                    if (take == TakeMacro.START) {
                        val oldPress = SystemClock.uptimeMillis()
                        check(bridge.setGamepadAction(PadButton.SOUTH, PadAction.RUN_ROUTINE, routine))
                        bridge.acceptGamepad("Controller fixture", PadButton.SOUTH, false, oldPress)
                        check(bridge.gamepadFeedback.contains("Press again"))
                        check(!bridge.takeMacroFeedback.contains("Waiting for OBS"))
                        SystemClock.sleep(2)
                        bridge.acceptGamepad("Controller fixture", PadButton.SOUTH, false, SystemClock.uptimeMillis())
                    } else bridge.runTakeMacroFromUi(routine)
                    check(bridge.takeMacroFeedback.contains("Waiting for OBS"))
                }
            }

            run(TakeMacro.START, "Confirm fixture", false)
            SystemClock.sleep(100)
            runner.runOnMainSync {
                check(bridge.takeMacroFeedback.contains("Waiting for OBS"))
                bridge.testObs(ObsAction.Status)
            }
            check(played.poll(400, TimeUnit.MILLISECONDS) == null) { "Media played before OBS readback." }
            check(played.poll(6, TimeUnit.SECONDS) == "play")
            await {
                bridge.takeMacroFeedback.contains("OBS · Confirmed · OBS is recording.") &&
                    bridge.takeMacroFeedback.contains("Android media · Sent") &&
                    bridge.obsFeedback == "OBS is recording."
            }
            check(played.poll(300, TimeUnit.MILLISECONDS) == null)

            run(TakeMacro.STOP, "Stop on uncertainty", false)
            await {
                bridge.takeMacroFeedback.contains("OBS · Unconfirmed") &&
                    bridge.takeMacroFeedback.contains("Android media · Skipped")
            }
            check(played.poll(350, TimeUnit.MILLISECONDS) == null)

            run(TakeMacro.STOP, "Continue on uncertainty", true)
            check(played.poll(6, TimeUnit.SECONDS) == "play")
            await {
                bridge.takeMacroFeedback.contains("OBS · Unconfirmed") &&
                    bridge.takeMacroFeedback.contains("Android media · Sent")
            }
            check(played.poll(350, TimeUnit.MILLISECONDS) == null)

            runner.runOnMainSync {
                val devices = bridge.registeredDevices()
                val phone = checkNotNull(devices[AndroidPhoneDevice.ref])
                val obs = checkNotNull(devices[SavedOutputDevices.obsRef(endpoint)])
                val trigger = DeviceAssignments.triggers(phone).single { it.first.id.value == PadButton.PHONE_1.name }.second
                val start = ObsRecordingAction.START.capability
                check(bridge.setShareRoutinesAcrossRemotes(false))
                check(start !in bridge.availableDeviceActions(trigger)[obs].orEmpty())
                check(bridge.setGamepadAction(PadButton.SOUTH, PadAction.UNASSIGNED))
                check(start in bridge.availableDeviceActions(trigger)[obs].orEmpty())
                check(bridge.setDeviceAssignment(trigger, listOf(Action(obs.id, start.id))))
                check(bridge.startInputIdentification())
                bridge.pressPhoneButton(PadButton.PHONE_1)
                check(bridge.inputIdentificationFeedback.contains(PadButton.PHONE_1.label))
                check(bridge.recentAssignments().isEmpty())
                bridge.stopInputIdentification()
            }
            SystemClock.sleep(25)
            runner.runOnMainSync { bridge.pressPhoneButton(PadButton.PHONE_1) }
            await {
                val result = bridge.latestAssignment?.outputs?.singleOrNull()
                result?.receipt?.status == ActionStatus.CONFIRMED && result.label == "Start recording · OBS Studio"
            }
            check(played.poll(350, TimeUnit.MILLISECONDS) == null)
        } finally {
            session.release()
            runner.runOnMainSync {
                if (bound.count == 0L) bridge.stopBridge()
                if (binding) app.unbindService(connection)
                activity.finish()
            }
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8_000L
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            NativeChecks.instance.runOnMainSync { ready = condition() }
            if (ready) return
            SystemClock.sleep(50)
        }
        error("The OBS routine did not reach the expected state.")
    }
}
