package app.gripbridge.remote

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import app.gripbridge.BridgeControls
import app.gripbridge.BridgeService
import app.gripbridge.DEFAULT_MAPPING_SOUND_URI
import app.gripbridge.MAPPING_SOUND_ENABLED
import app.gripbridge.MAPPING_SOUND_URI
import app.gripbridge.MainActivity
import app.gripbridge.NativeChecks
import app.gripbridge.ble.DjiCameraClient
import app.gripbridge.core.BridgeStartup
import app.gripbridge.core.CasioCnctAction
import app.gripbridge.core.CasioShortAction
import app.gripbridge.core.CombinedActions
import app.gripbridge.core.DjiProtocol
import app.gripbridge.core.DjiSession
import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.PadAction
import app.gripbridge.core.PadButton
import app.gripbridge.core.PadMediaTarget
import app.gripbridge.core.PhoneControl
import app.gripbridge.core.Recording
import app.gripbridge.core.RemoteProfile
import app.gripbridge.core.RoutineRef
import app.gripbridge.core.SonyKey
import app.gripbridge.core.TakeMacro
import app.gripbridge.core.TakeMacroSettings
import app.gripbridge.core.TargetDelivery
import app.gripbridge.interop.Action
import app.gripbridge.interop.ActionStatus
import app.gripbridge.interop.AndroidPhoneDevice
import app.gripbridge.interop.ControlId
import app.gripbridge.interop.LegacyDeviceRegistrations
import app.gripbridge.interop.InputEvent
import app.gripbridge.interop.MediaAssignmentRouting
import app.gripbridge.interop.ProfileAction
import app.gripbridge.interop.RoutineAssignmentRouting
import app.gripbridge.interop.RoutineStartControl
import app.gripbridge.interop.RoutineStep
import app.gripbridge.interop.RoutineStepPolicy
import app.gripbridge.interop.Trigger
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.avmedia.gshockapi.io.IO.WatchButton
import org.junit.Test

/** Uses a synthetic media session and audio file only on a disposable emulator. */
class MappingSoundProbe {
    private val runner = NativeChecks.instance
    private val sonyPacket = BridgeService::class.java.getDeclaredMethod("acceptRemotePacket", ByteArray::class.java, Long::class.javaPrimitiveType)
        .apply { isAccessible = true }
    private val casioAdvertisement = BridgeService::class.java.getDeclaredMethod("prepareCasioPhoneActions", Long::class.javaPrimitiveType)
        .apply { isAccessible = true }
    private val casioGesture = BridgeService::class.java.getDeclaredMethod("acceptCasioGesture", WatchButton::class.java, Long::class.javaPrimitiveType)
        .apply { isAccessible = true }

    @Test fun acceptedMappedCommandStartsNotificationAudio() {
        val app = runner.targetContext
        require(Build.HARDWARE.startsWith("ranchu"))
        check(AndroidMediaOutput(app).hasAccess)
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        lateinit var bridge: BridgeService
        val bound = CountDownLatch(1)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bridge = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val intent = Intent(app, BridgeService::class.java)
        val binding = app.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        val audio = app.getSystemService(AudioManager::class.java)
        val handler = Handler(Looper.getMainLooper())
        val playback = LinkedBlockingQueue<Unit>()
        val media = LinkedBlockingQueue<Unit>()
        val seekPositions = LinkedBlockingQueue<Long>()
        val callback = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
                if (configs.any {
                    it.audioAttributes.usage == AudioAttributes.USAGE_NOTIFICATION &&
                        it.audioAttributes.contentType == AudioAttributes.CONTENT_TYPE_SONIFICATION
                }) playback.add(Unit)
            }
        }
        val prefs = app.getSharedPreferences("interface", Context.MODE_PRIVATE)
        val sound = File(app.cacheDir, "mapping-sound-probe.wav")
        val session = MediaSession(app, "Mapping sound probe")
        fun advertise(actions: Long, position: Long = 0L) {
            session.setPlaybackState(PlaybackState.Builder().setActions(actions)
                .setState(PlaybackState.STATE_PAUSED, position, 0f).build())
        }
        fun press(dryRun: Boolean = false, button: PadButton = PadButton.SOUTH) {
            SystemClock.sleep(25)
            runner.runOnMainSync {
                bridge.acceptGamepad("Synthetic controller", button, dryRun, SystemClock.uptimeMillis())
            }
        }
        try {
            check(binding && bound.await(10, TimeUnit.SECONDS))
            check(audio.ringerMode == AudioManager.RINGER_MODE_NORMAL)
            writeFixture(sound)
            prefs.edit().putBoolean(MAPPING_SOUND_ENABLED, true)
                .putString(MAPPING_SOUND_URI, Uri.fromFile(sound).toString()).apply()
            session.setCallback(object : MediaSession.Callback() {
                override fun onSkipToPrevious() { media.add(Unit) }
                override fun onSeekTo(pos: Long) { seekPositions.add(pos) }
            }, handler)
            advertise(PlaybackState.ACTION_SKIP_TO_PREVIOUS)
            session.isActive = true
            waitFor { app.packageName in bridge.mediaTargets() && activity.hasWindowFocus() }
            runner.runOnMainSync {
                bridge.selectRemoteProfile(RemoteProfile.ANDROID_MEDIA)
                check(bridge.mediaTarget == null)
                check(bridge.setGamepadAction(PadButton.SOUTH, PadAction.PREVIOUS_TRACK,
                    mediaTarget = PadMediaTarget.PHONE, phonePlayer = app.packageName))
                activity.startService(BridgeControls.command(activity, BridgeControls.ACTION_START,
                    BridgeStartup.ClaimedOrigin.UI_USER_ACTIVATION))
            }
            waitFor { bridge.active }
            audio.registerAudioPlaybackCallback(callback, handler)

            press(dryRun = true)
            check(bridge.gamepadFeedback.endsWith("Dry run"))
            check(playback.poll(400, TimeUnit.MILLISECONDS) == null && media.isEmpty())

            session.isActive = false
            waitFor { app.packageName !in bridge.mediaTargets() }
            press()
            check(bridge.gamepadFeedback.contains("Failed")) { bridge.gamepadFeedback }
            check(playback.poll(400, TimeUnit.MILLISECONDS) == null && media.isEmpty())
            session.isActive = true
            waitFor { app.packageName in bridge.mediaTargets() }

            advertise(PlaybackState.ACTION_PLAY)
            press()
            check(bridge.gamepadFeedback.contains("Failed")) { bridge.gamepadFeedback }
            check(playback.poll(400, TimeUnit.MILLISECONDS) == null && media.isEmpty())

            advertise(PlaybackState.ACTION_SKIP_TO_PREVIOUS)
            press()
            check(media.poll(4, TimeUnit.SECONDS) != null)
            check(playback.poll(4, TimeUnit.SECONDS) != null) { "Android never started notification audio." }
            check(bridge.gamepadFeedback.contains("Sent")) { bridge.gamepadFeedback }
            runner.runOnMainSync {
                val phone = checkNotNull(bridge.registeredDevices()[MediaAssignmentRouting.phone.ref]).id
                val result = checkNotNull(bridge.latestAssignment).outputs.single()
                check(result.action.device == phone && result.receipt?.status == ActionStatus.SENT)
            }

            prefs.edit().putBoolean(MAPPING_SOUND_ENABLED, false).apply()
            SystemClock.sleep(1_250)
            playback.clear()
            press()
            check(media.poll(4, TimeUnit.SECONDS) != null)
            check(playback.poll(450, TimeUnit.MILLISECONDS) == null)

            prefs.edit().putBoolean(MAPPING_SOUND_ENABLED, true).remove(MAPPING_SOUND_URI).apply()
            press()
            check(media.poll(4, TimeUnit.SECONDS) != null)
            check(playback.poll(4, TimeUnit.SECONDS) != null) { "Android never started the built-in confirmation." }

            SystemClock.sleep(400)
            playback.clear()
            prefs.edit().putString(MAPPING_SOUND_URI, DEFAULT_MAPPING_SOUND_URI.toString()).apply()
            press()
            check(media.poll(4, TimeUnit.SECONDS) != null)
            check(playback.poll(4, TimeUnit.SECONDS) != null) { "Android never started the default notification sound." }

            runner.runOnMainSync {
                check(bridge.setGamepadAction(PadButton.LEFT, PadAction.SEEK_BACK,
                    mediaTarget = PadMediaTarget.PHONE, phonePlayer = app.packageName))
                check(bridge.setGamepadAction(PadButton.RIGHT, PadAction.SEEK_FORWARD,
                    mediaTarget = PadMediaTarget.PHONE, phonePlayer = app.packageName))
            }
            session.setMetadata(MediaMetadata.Builder()
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 60_000L).build())
            advertise(PlaybackState.ACTION_SEEK_TO, position = 15_000L)
            press(dryRun = true, button = PadButton.RIGHT)
            check(bridge.gamepadFeedback.contains("Ahead 10 seconds") && bridge.gamepadFeedback.endsWith("Dry run"))
            check(seekPositions.poll(250, TimeUnit.MILLISECONDS) == null)
            press(button = PadButton.RIGHT)
            check(seekPositions.poll(4, TimeUnit.SECONDS) == 25_000L)
            press(button = PadButton.LEFT)
            check(seekPositions.poll(4, TimeUnit.SECONDS) == 5_000L)
            check(seekPositions.poll(250, TimeUnit.MILLISECONDS) == null)

            advertise(PlaybackState.ACTION_SKIP_TO_PREVIOUS)
            verifySavedPlayback(bridge, app, session, media)
            verifyCombinedMedia(bridge, app.packageName, session, media)

            val routine = TakeMacro.START.routine
            fun checkRoutineResult(control: RoutineStartControl, status: ActionStatus?) {
                val run = checkNotNull(bridge.latestAssignment)
                val output = run.outputs.single()
                check(run.input.trigger.control == control.id && run.control?.label == control.label)
                check(output.action.id == RoutineAssignmentRouting.actionId(routine.id) && output.receipt?.status == status)
            }
            runner.runOnMainSync {
                check(bridge.saveTakeMacroSettings(routine, TakeMacroSettings(cameraEnabled = false,
                    phoneAction = MediaMappingAction.PREVIOUS_TRACK, phonePlayer = app.packageName)))
                bridge.runTakeMacroFromUi(routine, delayMs = 2_000, description = "Test countdown")
                check(bridge.takeMacroFeedback.contains("Armed")) { bridge.takeMacroFeedback }
                checkRoutineResult(RoutineStartControl.SCHEDULE, null)
            }
            session.isActive = false
            val replacement = MediaSession(app, "Replacement routine player")
            try {
                replacement.setCallback(object : MediaSession.Callback() {
                    override fun onSkipToPrevious() { media.add(Unit) }
                }, handler)
                replacement.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                    .setState(PlaybackState.STATE_PAUSED, 0L, 0f).build())
                replacement.isActive = true
                waitFor { bridge.takeMacroFeedback.contains("selected player session is unavailable") }
                runner.runOnMainSync { checkRoutineResult(RoutineStartControl.SCHEDULE, ActionStatus.FAILED) }
                check(media.isEmpty())
                val output = AndroidMediaOutput(app)
                val stale = output.prepareRoutineAction(app.packageName, MediaMappingAction.PREVIOUS_TRACK, session.sessionToken)
                check(stale().detail.contains("session changed") && media.isEmpty())
                runner.runOnMainSync { bridge.runTakeMacroFromUi(routine) }
                check(media.poll(4, TimeUnit.SECONDS) != null) { bridge.takeMacroFeedback }
                runner.runOnMainSync { checkRoutineResult(RoutineStartControl.RUN_NOW, ActionStatus.SENT) }

                fun routineWakeHeld(): Boolean {
                    val response = runner.uiAutomation.executeShellCommand("dumpsys power")
                    return ParcelFileDescriptor.AutoCloseInputStream(response).bufferedReader().useLines { lines ->
                        lines.any { line ->
                            line.contains("PARTIAL_WAKE_LOCK") &&
                                ("OpenBridge:RoutineCountdown" in line || "OpenBridge:ScheduledRoutine" in line ||
                                    "OpenBridge:CameraEventRoutine" in line)
                        }
                    }
                }
                fun scheduleRegistered(): Boolean {
                    val response = runner.uiAutomation.executeShellCommand("dumpsys alarm")
                    return ParcelFileDescriptor.AutoCloseInputStream(response).bufferedReader().useLines { lines ->
                        lines.any { it.trimStart().startsWith("tag=*walarm*:${app.packageName}.ROUTINE_ALARM") }
                    }
                }
                runner.runOnMainSync {
                    bridge.runTakeMacroFromUi(routine, delayMs = 30_000, description = "Cancel fixture",
                        keepAwakeForCountdown = true)
                    check(bridge.routineArmed)
                }
                check(routineWakeHeld())
                runner.runOnMainSync { bridge.cancelArmedRoutine() }
                check(!routineWakeHeld())
                runner.runOnMainSync { checkRoutineResult(RoutineStartControl.SCHEDULE, ActionStatus.FAILED) }

                runner.runOnMainSync {
                    bridge.runTakeMacroFromUi(routine, delayMs = 30_000, description = "Scheduled fixture")
                    check(bridge.routineArmed)
                }
                check(!routineWakeHeld() && !scheduleRegistered())
                runner.runOnMainSync { bridge.cancelArmedRoutine() }

                runner.runOnMainSync {
                    check(bridge.canWakeScheduledRoutine)
                    bridge.runTakeMacroFromUi(routine, delayMs = 30_000, description = "Cancel exact schedule",
                        wakeAtScheduledTime = true)
                    check(bridge.routineArmed)
                }
                check(scheduleRegistered() && !routineWakeHeld())
                runner.runOnMainSync { bridge.cancelArmedRoutine() }
                check(!scheduleRegistered())

                val power = app.getSystemService(PowerManager::class.java)
                runner.runOnMainSync {
                    bridge.runTakeMacroFromUi(routine, delayMs = 3_000, description = "Screen-off countdown",
                        keepAwakeForCountdown = true)
                    bridge.stopGamepadInput()
                    check(bridge.routineArmed)
                    checkRoutineResult(RoutineStartControl.SCHEDULE, null)
                }
                try {
                    runner.uiAutomation.executeShellCommand("input keyevent KEYCODE_SLEEP").close()
                    waitFor { !power.isInteractive }
                    check(routineWakeHeld())
                    check(media.poll(6, TimeUnit.SECONDS) != null) { bridge.takeMacroFeedback }
                    check(!power.isInteractive)
                    check(!routineWakeHeld())
                    check(media.poll(250, TimeUnit.MILLISECONDS) == null)
                } finally {
                    runner.uiAutomation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close()
                }

                waitFor { power.isInteractive }
                val bridgeHandler = BridgeService::class.java.getDeclaredField("handler")
                    .apply { isAccessible = true }.get(bridge) as Handler
                val periodicTick = BridgeService::class.java.getDeclaredField("tick")
                    .apply { isAccessible = true }.get(bridge) as Runnable
                runner.runOnMainSync {
                    bridge.runTakeMacroFromUi(routine, delayMs = 5_000, description = "Exact screen-off schedule",
                        wakeAtScheduledTime = true)
                    check(bridge.routineArmed)
                    // Require the Android wakeup, even if this emulator keeps its CPU awake.
                    bridgeHandler.removeCallbacks(periodicTick)
                }
                try {
                    check(scheduleRegistered() && !routineWakeHeld())
                    runner.uiAutomation.executeShellCommand("input keyevent KEYCODE_SLEEP").close()
                    waitFor { !power.isInteractive }
                    check(media.poll(9, TimeUnit.SECONDS) != null) { bridge.takeMacroFeedback }
                    check(!power.isInteractive && !routineWakeHeld())
                    check(media.poll(250, TimeUnit.MILLISECONDS) == null)
                    runner.runOnMainSync { checkRoutineResult(RoutineStartControl.SCHEDULE, ActionStatus.SENT) }
                } finally {
                    runner.uiAutomation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close()
                }
                waitFor { power.isInteractive }
                val cameraSession = DjiCameraClient::class.java.getDeclaredField("session")
                    .apply { isAccessible = true }
                val originalCamera = bridge.dji.session
                val statusCallback = DjiSession::class.java.getDeclaredField("changed")
                    .apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST")
                val onStatus = statusCallback.get(originalCamera) as () -> Unit
                val camera = DjiSession(0x12345678, ByteArray(6), SystemClock::elapsedRealtime,
                    { _, done -> done(true) }, {}, onStatus)
                fun status(recording: Boolean) {
                    val payload = ByteArray(38).apply {
                        this[0] = 1 // Normal Video mode
                        this[1] = if (recording) 3 else 1
                    }
                    camera.receive(DjiProtocol.Frame(0, 78, 0x1D, 2, payload))
                }
                val wakeLock = BridgeService::class.java.getDeclaredField("routineWakeLock")
                    .apply { isAccessible = true }
                try {
                    runner.runOnMainSync {
                        cameraSession.set(bridge.dji, camera)
                        camera.begin(true, 1234)
                        camera.receive(DjiProtocol.Frame(2, 77, 0, 0x19,
                            DjiProtocol.connection(0xFF55, ByteArray(6), 2, 0)))
                        status(recording = false)
                        bridge.runTakeMacroFromUi(routine, recordingTarget = Recording.RECORDING)
                        check(bridge.routineArmed) { bridge.takeMacroFeedback }
                        checkRoutineResult(RoutineStartControl.CAMERA_RECORDING, null)
                        bridgeHandler.removeCallbacks(periodicTick)
                    }
                    check(!routineWakeHeld())
                    runner.uiAutomation.executeShellCommand("input keyevent KEYCODE_SLEEP").close()
                    waitFor { !power.isInteractive }
                    runner.runOnMainSync {
                        status(recording = false)
                        check(wakeLock.get(bridge) == null && media.isEmpty())
                        status(recording = true)
                        val wake = wakeLock.get(bridge) as PowerManager.WakeLock
                        check(wake.isHeld && media.isEmpty())
                        status(recording = true)
                        check(wakeLock.get(bridge) === wake)
                    }
                    check(media.poll(6, TimeUnit.SECONDS) != null) { bridge.takeMacroFeedback }
                    waitFor { wakeLock.get(bridge) == null }
                    check(!power.isInteractive && !routineWakeHeld())
                    check(media.poll(250, TimeUnit.MILLISECONDS) == null)
                    runner.runOnMainSync { checkRoutineResult(RoutineStartControl.CAMERA_RECORDING, ActionStatus.SENT) }
                } finally {
                    runner.runOnMainSync {
                        bridge.cancelArmedRoutine()
                        cameraSession.set(bridge.dji, originalCamera)
                    }
                    runner.uiAutomation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close()
                }
                verifySharedPhoneVolume(bridge, audio)
                verifyProfileChangeReceipt(bridge, app, media)
            } finally {
                replacement.release()
            }
        } finally {
            audio.unregisterAudioPlaybackCallback(callback)
            session.release()
            runner.runOnMainSync {
                if (bound.count == 0L) bridge.stopBridge()
                if (binding) app.unbindService(connection)
                activity.finish()
            }
            sound.delete()
            prefs.edit().remove(MAPPING_SOUND_ENABLED).remove(MAPPING_SOUND_URI).apply()
        }
    }

    private fun verifySharedPhoneVolume(bridge: BridgeService, audio: AudioManager) {
        val stream = AudioManager.STREAM_MUSIC
        val original = audio.getStreamVolume(stream)
        val middle = audio.getStreamMaxVolume(stream) / 2
        check(middle > audio.getStreamMinVolume(stream))
        try {
            audio.setStreamVolume(stream, middle, 0)
            waitFor { audio.getStreamVolume(stream) == middle }
            runner.runOnMainSync {
                check(bridge.setCasioCnctAction(CasioCnctAction.VOLUME_UP))
                casioGesture.invoke(bridge, WatchButton.LOWER_LEFT, SystemClock.elapsedRealtimeNanos())
                val receipt = checkNotNull(bridge.latestAssignment).outputs.single()
                check(receipt.action.id == AndroidPhoneDevice.actionId(PhoneControl.VOLUME_UP))
                check(receipt.receipt?.status == ActionStatus.SENT)
            }
            waitFor { audio.getStreamVolume(stream) > middle }
            val pressed = PadButton.PHONE_2
            val lower = checkNotNull(AndroidPhoneDevice.actionId(PhoneControl.VOLUME_DOWN))
            runner.runOnMainSync {
                val phone = checkNotNull(bridge.registeredDevices()[AndroidPhoneDevice.ref])
                val trigger = InputEvent.activation(phone.id, ControlId(pressed.name), 0).trigger
                check(bridge.setDeviceAssignment(trigger, listOf(Action(phone.id, lower))))
            }
            SystemClock.sleep(40)
            runner.runOnMainSync {
                bridge.pressPhoneButton(pressed)
                check(bridge.latestAssignment?.outputs?.single()?.receipt?.status == ActionStatus.SENT)
            }
            waitFor { audio.getStreamVolume(stream) == middle }
        } finally {
            audio.setStreamVolume(stream, original, 0)
        }
    }

    private fun verifyProfileChangeReceipt(bridge: BridgeService, app: Context, playback: LinkedBlockingQueue<Unit>) {
        val original = bridge.activeRemoteProfile
        val computerRef = checkNotNull(MediaAssignmentRouting.computerRef("02:00:00:00:00:B3"))
        val computers = app.getSharedPreferences("desktop_bookmarks_v1", Context.MODE_PRIVATE)
        val pressed = PadButton.PHONE_3
        val change = ProfileAction.NEXT_PROFILE.capability.id
        try {
            runner.runOnMainSync {
                check(bridge.createNamedRemoteProfile("Switch fixture") == null)
                bridge.selectNamedRemoteProfile(original)
                check(bridge.activeRemoteProfile == original)
                check(computers.edit().putString(computerRef.localId, "Offline switch fixture").commit())
                val devices = bridge.registeredDevices()
                val phone = checkNotNull(devices[AndroidPhoneDevice.ref])
                val speaker = checkNotNull(devices[MediaAssignmentRouting.phone.ref])
                val profiles = checkNotNull(devices[ProfileAction.ref])
                val computer = checkNotNull(devices[computerRef])
                val trigger = InputEvent.activation(phone.id, ControlId(pressed.name), 0).trigger
                check(bridge.setDeviceAssignment(trigger, listOf(
                    Action(profiles.id, change),
                    Action(speaker.id, MediaAssignmentRouting.actionId(MediaMappingAction.PREVIOUS_TRACK)),
                    Action(computer.id, MediaAssignmentRouting.actionId(MediaMappingAction.NEXT_TRACK)),
                ))) { bridge.remoteFeedback }
                val history = bridge.latestAssignment
                check(bridge.startInputIdentification())
                bridge.pressPhoneButton(pressed)
                check(bridge.activeRemoteProfile == original && bridge.latestAssignment === history)
                bridge.stopInputIdentification()
            }
            check(playback.poll(250, TimeUnit.MILLISECONDS) == null)
            runner.runOnMainSync {
                bridge.pressPhoneButton(pressed)
                val entry = checkNotNull(bridge.latestAssignment)
                check(bridge.activeRemoteProfile.name == "Switch fixture") { bridge.phoneButtonFeedback }
                check(entry.profile == original)
                check(entry.outputs.first().action.id == change)
                check(entry.outputs.map { it.receipt?.status } == listOf(ActionStatus.CONFIRMED, ActionStatus.SENT, ActionStatus.FAILED)) { entry }
            }
            check(playback.poll(4, TimeUnit.SECONDS) != null)
            check(playback.poll(250, TimeUnit.MILLISECONDS) == null)
        } finally {
            runner.runOnMainSync {
                bridge.selectNamedRemoteProfile(original)
                val phone = checkNotNull(bridge.registeredDevices()[AndroidPhoneDevice.ref])
                val trigger = InputEvent.activation(phone.id, ControlId(pressed.name), 0).trigger
                check(bridge.setDeviceAssignment(trigger, emptyList()))
                computers.edit().remove(computerRef.localId).apply()
            }
        }
    }

    private fun verifySavedPlayback(
        bridge: BridgeService,
        app: Context,
        originalPlayer: MediaSession,
        received: LinkedBlockingQueue<Unit>,
    ) {
        val previous = MediaMappingAction.PREVIOUS_TRACK
        val button = WatchButton.LOWER_RIGHT
        val mappings = app.getSharedPreferences("mappings", Context.MODE_PRIVATE)
        val computers = app.getSharedPreferences("desktop_bookmarks_v1", Context.MODE_PRIVATE)
        val watchAddress = "02:00:00:00:00:B1"
        val computerRef = checkNotNull(MediaAssignmentRouting.computerRef("02:00:00:00:00:B2"))
        val replacement = MediaSession(app, "Replacement mapped player")
        fun results() = checkNotNull(bridge.latestAssignment).outputs
        fun pressWatch() {
            val now = SystemClock.elapsedRealtimeNanos()
            casioAdvertisement.invoke(bridge, now)
            casioGesture.invoke(bridge, button, now)
        }
        runner.runOnMainSync {
            bridge.selectMediaTarget(app.packageName)
            check(bridge.setGamepadAction(PadButton.PHONE_1, PadAction.PREVIOUS_TRACK,
                mediaTarget = PadMediaTarget.PHONE, phonePlayer = app.packageName))
            check(bridge.setCasioShortAction(CasioShortAction.PHONE_PREVIOUS_TRACK))
            bridge.setMediaMapping(SonyKey.MOVIE, previous)
        }
        fun expectPlayback(press: () -> Unit) {
            SystemClock.sleep(40)
            runner.runOnMainSync {
                press()
                val phone = checkNotNull(bridge.registeredDevices()[MediaAssignmentRouting.phone.ref]).id
                check(results().first().action.device == phone && results().first().receipt?.status == ActionStatus.SENT)
            }
            check(received.poll(4, TimeUnit.SECONDS) != null)
            check(received.poll(200, TimeUnit.MILLISECONDS) == null)
        }
        expectPlayback { check(bridge.pressPhoneMediaControl(previous).state == TargetDelivery.State.SENT) }
        expectPlayback { bridge.pressPhoneButton(PadButton.PHONE_1) }
        expectPlayback { sonyMovie(bridge) }
        expectPlayback(::pressWatch)
        try {
            runner.runOnMainSync {
                check(bridge.savedCasioWatchAddress == null)
                check(mappings.edit().putString("casio_watch", watchAddress).commit())
                check(computers.edit().putString(computerRef.localId, "Offline computer fixture").commit())
                val devices = bridge.registeredDevices()
                val watch = checkNotNull(devices[LegacyDeviceRegistrations.watchRef(watchAddress)])
                val phone = checkNotNull(devices[MediaAssignmentRouting.phone.ref])
                val computer = checkNotNull(devices[computerRef])
                val trigger = InputEvent.activation(watch.id, ControlId(button.name), 0).trigger
                check(bridge.setDeviceAssignment(trigger, listOf(
                    Action(phone.id, MediaAssignmentRouting.actionId(previous)),
                    Action(computer.id, MediaAssignmentRouting.actionId(MediaMappingAction.NEXT_TRACK)),
                )))
            }
            expectPlayback {
                pressWatch()
                check(results().map { it.receipt?.status } == listOf(ActionStatus.SENT, ActionStatus.FAILED))
            }

            val time = SystemClock.elapsedRealtimeNanos()
            runner.runOnMainSync { casioAdvertisement.invoke(bridge, time) }
            originalPlayer.isActive = false
            replacement.setCallback(object : MediaSession.Callback() {
                override fun onSkipToPrevious() { received.add(Unit) }
            }, Handler(Looper.getMainLooper()))
            replacement.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                .setState(PlaybackState.STATE_PAUSED, 0L, 0f).build())
            replacement.isActive = true
            waitFor { app.packageName in bridge.mediaTargets() }
            runner.runOnMainSync {
                casioGesture.invoke(bridge, button, time)
                check(results().map { it.receipt?.status } == listOf(ActionStatus.FAILED, ActionStatus.FAILED))
                check(results().first().receipt?.detail?.contains("Selected media session changed") == true)
            }
            check(received.poll(300, TimeUnit.MILLISECONDS) == null)
            expectPlayback(::pressWatch)
            verifyWatchRoutinePlayback(bridge, app, watchAddress, originalPlayer, replacement, received)
        } finally {
            replacement.release()
            originalPlayer.isActive = true
            runner.runOnMainSync {
                val watch = bridge.registeredDevices()[LegacyDeviceRegistrations.watchRef(watchAddress)]
                if (watch != null) bridge.setDeviceAssignment(InputEvent.activation(watch.id, ControlId(button.name), 0).trigger, emptyList())
                mappings.edit().remove("casio_watch").apply()
                computers.edit().remove(computerRef.localId).apply()
            }
        }
        waitFor { app.packageName in bridge.mediaTargets() }
    }

    private fun verifyWatchRoutinePlayback(
        bridge: BridgeService,
        app: Context,
        watchAddress: String,
        original: MediaSession,
        replacement: MediaSession,
        previousCommands: LinkedBlockingQueue<Unit>,
    ) {
        val routine = RoutineRef(UUID.randomUUID().toString())
        val nextCommands = LinkedBlockingQueue<Unit>()
        val media = AndroidMediaOutput(app)
        val nextTrack = MediaAssignmentRouting.actionId(MediaMappingAction.NEXT_TRACK)
        val routineAction = RoutineAssignmentRouting.actionId(routine.id)
        val button = WatchButton.LOWER_RIGHT
        val playbackState = PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SKIP_TO_NEXT)
            .setState(PlaybackState.STATE_PAUSED, 0, 0f).build()
        lateinit var trigger: Trigger
        replacement.setCallback(object : MediaSession.Callback() {
            override fun onSkipToPrevious() { previousCommands.add(Unit) }
            override fun onSkipToNext() { nextCommands.add(Unit) }
        }, Handler(Looper.getMainLooper()))
        replacement.setPlaybackState(playbackState)
        original.setPlaybackState(playbackState)
        runner.runOnMainSync {
            val devices = bridge.registeredDevices()
            val watch = checkNotNull(devices[LegacyDeviceRegistrations.watchRef(watchAddress)])
            val phone = checkNotNull(devices[MediaAssignmentRouting.phone.ref])
            trigger = InputEvent.activation(watch.id, ControlId(button.name), 0).trigger
            val settings = TakeMacroSettings(name = "Watch playback fixture", cameraEnabled = false,
                phoneAction = MediaMappingAction.PREVIOUS_TRACK, phonePlayer = app.packageName,
                phone = RoutineStepPolicy(2, continueOnFailure = true),
                devicePlan = listOf(RoutineStep.BuiltIn("PHONE"),
                    RoutineStep.DeviceAction(Action(phone.id, nextTrack), RoutineStepPolicy(2))))
            check(bridge.saveTakeMacroSettings(routine, settings)) { bridge.remoteFeedback }
            val routines = checkNotNull(bridge.registeredDevices()[RoutineAssignmentRouting.ref])
            check(bridge.setDeviceAssignment(trigger, listOf(Action(routines.id, routineAction)))) { bridge.remoteFeedback }
        }

        try {
            val captured = SystemClock.elapsedRealtimeNanos()
            runner.runOnMainSync { casioAdvertisement.invoke(bridge, captured) }
            replacement.isActive = false
            original.isActive = true
            waitFor { media.routineTargetSession(app.packageName) == original.sessionToken }
            runner.runOnMainSync { casioGesture.invoke(bridge, button, captured) }
            waitFor { bridge.latestAssignment?.outputs?.singleOrNull()?.receipt?.status == ActionStatus.FAILED }
            runner.runOnMainSync {
                val run = checkNotNull(bridge.latestAssignment)
                check(run.input.trigger == trigger && run.outputs.single().action.id == routineAction)
                check(bridge.takeMacroFeedback.lines().count { it.contains("session changed") } == 2) { bridge.takeMacroFeedback }
            }
            check(previousCommands.poll(250, TimeUnit.MILLISECONDS) == null && nextCommands.isEmpty())

            original.isActive = false
            replacement.isActive = true
            waitFor { media.routineTargetSession(app.packageName) == replacement.sessionToken }
            runner.runOnMainSync {
                val now = SystemClock.elapsedRealtimeNanos()
                casioAdvertisement.invoke(bridge, now)
                casioGesture.invoke(bridge, button, now)
            }
            check(previousCommands.poll(5, TimeUnit.SECONDS) != null)
            check(nextCommands.poll(5, TimeUnit.SECONDS) != null)
            waitFor { bridge.latestAssignment?.outputs?.singleOrNull()?.receipt?.status == ActionStatus.SENT }
            check(previousCommands.poll(250, TimeUnit.MILLISECONDS) == null && nextCommands.isEmpty())
        } finally {
            runner.runOnMainSync {
                check(bridge.setDeviceAssignment(trigger, emptyList()))
                check(bridge.deleteRoutine(routine))
            }
            original.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                .setState(PlaybackState.STATE_PAUSED, 0, 0f).build())
        }
    }

    private fun sonyMovie(bridge: BridgeService) {
        sonyPacket.invoke(bridge, byteArrayOf(1, 0x0F), SystemClock.elapsedRealtimeNanos())
        sonyPacket.invoke(bridge, byteArrayOf(1, 0x0E), SystemClock.elapsedRealtimeNanos())
    }

    private fun verifyCombinedMedia(
        bridge: BridgeService,
        player: String,
        session: MediaSession,
        received: LinkedBlockingQueue<Unit>,
    ) {
        fun watchPress(time: Long) = casioGesture.invoke(bridge, WatchButton.LOWER_LEFT, time)
        fun results() = bridge.latestAssignment?.outputs?.map { it.receipt?.status }
        val partial = listOf(ActionStatus.FAILED, ActionStatus.SENT, ActionStatus.FAILED)
        runner.runOnMainSync {
            bridge.selectRemoteProfile(RemoteProfile.COMBINED)
            bridge.selectMediaTarget(player)
            check(bridge.mediaTarget == player)
            bridge.setCombinedActions(CombinedActions(photo = true, android = MediaMappingAction.PREVIOUS_TRACK,
                desktop = MediaMappingAction.NEXT_TRACK))
            check(bridge.setCasioCnctAction(CasioCnctAction.RUN_COMBINED))
            val previous = bridge.latestAssignment
            check(bridge.startInputIdentification())
            sonyMovie(bridge)
            watchPress(SystemClock.elapsedRealtimeNanos())
            check(bridge.latestAssignment === previous)
            bridge.stopInputIdentification()
        }
        check(received.poll(300, TimeUnit.MILLISECONDS) == null)
        runner.runOnMainSync {
            sonyMovie(bridge)
            check(results() == partial) { "Sony results ${results()} · ${bridge.combinedFeedback}" }
        }
        check(received.poll(4, TimeUnit.SECONDS) != null)
        check(received.poll(300, TimeUnit.MILLISECONDS) == null)

        runner.runOnMainSync {
            val time = SystemClock.elapsedRealtimeNanos()
            casioAdvertisement.invoke(bridge, time)
            watchPress(time)
            check(results() == partial) { bridge.combinedFeedback }
            check(bridge.casioWatchStatus.contains("Partial success"))
        }
        check(received.poll(4, TimeUnit.SECONDS) != null)
        check(received.poll(300, TimeUnit.MILLISECONDS) == null)

        session.isActive = false
        waitFor { player !in bridge.mediaTargets() }
        val time = SystemClock.elapsedRealtimeNanos()
        runner.runOnMainSync { casioAdvertisement.invoke(bridge, time) }
        session.isActive = true
        waitFor { player in bridge.mediaTargets() }
        runner.runOnMainSync {
            watchPress(time)
            check(results() == List(3) { ActionStatus.FAILED }) { bridge.combinedFeedback }
            check(bridge.casioWatchStatus.contains("Selected media session changed"))
        }
        check(received.poll(300, TimeUnit.MILLISECONDS) == null)
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8_000
        do {
            var ready = false
            runner.runOnMainSync { ready = condition() }
            if (ready) return
            SystemClock.sleep(30)
        } while (SystemClock.uptimeMillis() < deadline)
        error("The bridge did not reach the expected state.")
    }

    private fun writeFixture(file: File) {
        val bytes = 16_000 * 2
        val wave = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN)
        wave.put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(16_000).putInt(32_000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(bytes)
        file.writeBytes(wave.array())
    }
}
