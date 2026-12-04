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
import app.gripbridge.core.DjiProtocol
import app.gripbridge.core.DjiSession
import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.PadAction
import app.gripbridge.core.PadButton
import app.gripbridge.core.PadMediaTarget
import app.gripbridge.core.Recording
import app.gripbridge.core.RemoteProfile
import app.gripbridge.core.TakeMacro
import app.gripbridge.core.TakeMacroSettings
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Test

/** Uses a synthetic media session and audio file only on a disposable emulator. */
class MappingSoundProbe {
    private val runner = NativeChecks.instance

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

            val routine = TakeMacro.START.routine
            runner.runOnMainSync {
                check(bridge.saveTakeMacroSettings(routine, TakeMacroSettings(cameraEnabled = false,
                    phoneAction = MediaMappingAction.PREVIOUS_TRACK, phonePlayer = app.packageName)))
                bridge.runTakeMacroFromUi(routine, delayMs = 2_000, description = "Test countdown")
                check(bridge.takeMacroFeedback.contains("Armed")) { bridge.takeMacroFeedback }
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
                check(media.isEmpty())
                val output = AndroidMediaOutput(app)
                val stale = output.prepareRoutineAction(app.packageName, MediaMappingAction.PREVIOUS_TRACK, session.sessionToken)
                check(stale().detail.contains("session changed") && media.isEmpty())
                runner.runOnMainSync { bridge.runTakeMacroFromUi(routine) }
                check(media.poll(4, TimeUnit.SECONDS) != null) { bridge.takeMacroFeedback }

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
                    check(bridge.routineArmed)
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
                } finally {
                    runner.runOnMainSync {
                        bridge.cancelArmedRoutine()
                        cameraSession.set(bridge.dji, originalCamera)
                    }
                    runner.uiAutomation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close()
                }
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
