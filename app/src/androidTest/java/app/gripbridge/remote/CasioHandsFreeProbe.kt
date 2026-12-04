package app.gripbridge.remote

import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.PowerManager
import android.os.IBinder
import android.os.SystemClock
import android.provider.MediaStore
import app.gripbridge.BridgeService
import app.gripbridge.MainActivity
import app.gripbridge.NativeChecks
import app.gripbridge.core.CnctCommand.Shortcut
import app.gripbridge.core.RemoteProfile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.avmedia.gshockapi.io.IO.WatchButton
import org.junit.Test

/** Run only on an isolated emulator with host audio input disabled. No telephone actions are armed. */
class CasioHandsFreeProbe {
    @Test fun changingOutputModeDisarmsAndInvalidatesOldConfirmation() {
        val runner = NativeChecks.instance
        val app = runner.targetContext
        require(android.os.Build.HARDWARE.startsWith("ranchu"))
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val bound = CountDownLatch(1)
        lateinit var bridge: BridgeService
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bridge = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val binding = app.bindService(Intent(app, BridgeService::class.java), connection, Context.BIND_AUTO_CREATE)
        try {
            check(binding && bound.await(10, TimeUnit.SECONDS))
            val originalMode = bridge.remoteProfile
            val originalProfile = bridge.activeRemoteProfile
            val armContext = bridge.casioHandsFreeContext
            try {
                runner.runOnMainSync {
                    check(CasioHandsFreeService.arm(activity, WatchButton.LOWER_LEFT, Shortcut.VOICE_NOTE, "") == null)
                }
                waitFor { CasioHandsFreeService.status.startsWith("Armed") }
                runner.runOnMainSync {
                    val next = if (originalMode == RemoteProfile.CAMERA) RemoteProfile.ANDROID_MEDIA else RemoteProfile.CAMERA
                    bridge.selectRemoteProfile(next)
                    check(bridge.remoteProfile == next && bridge.activeRemoteProfile == originalProfile)
                    check(!CasioHandsFreeService.armed)
                    check(CasioHandsFreeService.trigger(WatchButton.LOWER_LEFT, Shortcut.VOICE_NOTE, "", SystemClock.elapsedRealtimeNanos()) {
                        error("A disarmed mapping reported success.")
                    }.contains("Arm this"))
                    bridge.selectRemoteProfile(originalMode)
                    check(bridge.remoteProfile == originalMode && bridge.casioHandsFreeContext !== armContext)
                }
            } finally {
                runner.runOnMainSync { bridge.selectRemoteProfile(originalMode) }
            }
        } finally {
            runner.runOnMainSync {
                CasioHandsFreeService.disarm(app)
                if (binding) app.unbindService(connection)
                activity.finish()
            }
        }
    }

    @Test fun armedVoiceNotesSaveWithScreenOffOnPressAndAtTheLimit() {
        val runner = NativeChecks.instance
        val app = runner.targetContext
        require(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.HARDWARE.startsWith("ranchu"))
        val power = app.getSystemService(PowerManager::class.java)
        val before = notes(app)
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val command = Shortcut.VOICE_NOTE
        var result = ""
        var confirmations = 0
        fun press(receivedAtNanos: Long = SystemClock.elapsedRealtimeNanos(), button: WatchButton = WatchButton.FIND_PHONE) {
            runner.runOnMainSync {
                result = CasioHandsFreeService.trigger(button, command, "", receivedAtNanos) { confirmations++ }
            }
        }
        try {
            press()
            check(result.contains("Arm this")) { result }
            check(confirmations == 0)
            val beforeArm = SystemClock.elapsedRealtimeNanos()
            runner.runOnMainSync {
                check(CasioHandsFreeService.missingPermissions(app, command).isEmpty())
                check(CasioHandsFreeService.arm(activity, WatchButton.FIND_PHONE, command, "", voiceLimitMillis = 3_500) == null)
            }
            waitFor { CasioHandsFreeService.status.startsWith("Armed") }
            runner.uiAutomation.executeShellCommand("input keyevent 223").close()
            waitFor { !power.isInteractive }
            press(beforeArm)
            check(result == "Hold FIND again.") { result }
            press(button = WatchButton.LOWER_LEFT)
            check(result.contains("Arm this")) { result }
            check(confirmations == 0)
            val freshPress = SystemClock.elapsedRealtimeNanos()
            press(freshPress)
            check(result == "Recording voice note · hold FIND to save.") { result }
            press(freshPress)
            check(result == "Hold FIND again.") { result }
            check(confirmations == 1)
            SystemClock.sleep(1_500)
            check(!power.isInteractive)
            press()
            check(result.startsWith("Voice note saved")) { result }
            check(confirmations == 2)
            val manual = notes(app).filterKeys { it !in before }
            check(manual.size == 1 && manual.values.single() > 0L)
            press()
            check(result.startsWith("Recording voice note")) { result }
            waitFor { CasioHandsFreeService.status.endsWith("time limit reached.") }
            check(confirmations == 3)
            check(!power.isInteractive)
            val regular = notes(app).filterKeys { it !in before }
            check(regular.size == 2 && regular.values.all { it > 0L })
            regular.keys.forEach { verifyAudio(app, it) }

            runner.runOnMainSync {
                result = CasioHandsFreeService.trigger(WatchButton.FIND_PHONE, command, "", SystemClock.elapsedRealtimeNanos()) { confirmations++ }
                check(result.startsWith("Recording voice note")) { result }
                // Deliver the app timer after MediaRecorder reaches its 8.5-second fallback.
                SystemClock.sleep(10_500)
            }
            waitFor { CasioHandsFreeService.status.endsWith("time limit reached.") }
            check(!power.isInteractive)
            val created = notes(app).filterKeys { it !in before }
            val fallbackNote = (created.keys - regular.keys).single()
            val fallbackDuration = verifyAudio(app, fallbackNote)
            check(fallbackDuration in 7_000_000L..9_500_000L) {
                "Expected the recorder's fallback limit, got ${fallbackDuration / 1000} ms."
            }
            runner.runOnMainSync { CasioHandsFreeService.disarm(app) }
            press()
            check(result.contains("Arm this")) { result }
            check(confirmations == 4)
            check(notes(app).filterKeys { it !in before } == created)
        } finally {
            runner.runOnMainSync { CasioHandsFreeService.disarm(app); activity.finish() }
            runner.uiAutomation.executeShellCommand("input keyevent 224").close()
            val media = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            for (id in notes(app).keys - before.keys) {
                app.contentResolver.delete(android.content.ContentUris.withAppendedId(media, id), null, null)
            }
        }
    }

    private fun verifyAudio(app: Context, id: Long): Long {
        val source = android.content.ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(app, source, null)
            val track = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            extractor.selectTrack(track)
            check(extractor.sampleSize > 0)
            return extractor.getTrackFormat(track).getLong(MediaFormat.KEY_DURATION)
        } finally {
            extractor.release()
        }
    }

    private fun notes(app: Context): Map<Long, Long> = buildMap {
        app.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf("_id", "_size"), "relative_path = ? AND is_pending = 0 AND owner_package_name = ?",
            arrayOf("Music/OpenBridge/", app.packageName), null)?.use { cursor ->
            while (cursor.moveToNext()) put(cursor.getLong(0), cursor.getLong(1))
        }
    }

    private fun waitFor(predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (!predicate() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
        check(predicate()) { "Did not observe the expected arm or screen state. ${CasioHandsFreeService.status}" }
    }
}
