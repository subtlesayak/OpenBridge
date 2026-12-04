package app.gripbridge.remote

import android.app.KeyguardManager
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
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.TextView
import app.gripbridge.BridgeService
import app.gripbridge.MainActivity
import app.gripbridge.NativeChecks
import app.gripbridge.R
import app.gripbridge.core.PadAction
import app.gripbridge.core.PadButton
import app.gripbridge.core.RemoteProfile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Test

/** Opt-in test driven by a controller registered with Android on the emulator. */
class GamepadMediaProbe {
    private val runner = NativeChecks.instance

    @Test fun heldCrossAndFreshPressControlTheSelectedSession() {
        val app = runner.targetContext
        require(app.packageName == "app.gripbridge.gamepadprobe")
        check(AndroidMediaOutput(app).hasAccess) { "Grant notification access to the isolated gamepad probe." }
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val bound = CountDownLatch(1)
        lateinit var bridge: BridgeService
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bridge = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val intent = Intent(app, BridgeService::class.java)
        val session = MediaSession(app, "OpenGrip gamepad fixture")
        val keyguard = app.getSystemService(KeyguardManager::class.java)
        val received = LinkedBlockingQueue<String>()
        fun publishState(state: Int) {
            session.setPlaybackState(PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE)
                .setState(state, 0L, if (state == PlaybackState.STATE_PLAYING) 1f else 0f).build())
        }
        try {
            check(app.bindService(intent, connection, Context.BIND_AUTO_CREATE))
            check(bound.await(10, TimeUnit.SECONDS))
            session.setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    publishState(PlaybackState.STATE_PLAYING)
                    received.add("play")
                }
                override fun onPause() {
                    publishState(PlaybackState.STATE_PAUSED)
                    received.add("pause")
                }
            }, Handler(Looper.getMainLooper()))
            publishState(PlaybackState.STATE_PAUSED)
            session.isActive = true
            waitFor { app.packageName in bridge.mediaTargets() && activity.hasWindowFocus() }
            var configuredRevision = 0
            runner.runOnMainSync {
                check(bridge.createNamedRemoteProfile("Gamepad fixture") == null)
                bridge.selectRemoteProfile(RemoteProfile.ANDROID_MEDIA)
                bridge.selectMediaTarget(app.packageName)
                bridge.setGamepadAction(PadButton.SOUTH, PadAction.PLAY_PAUSE)
                activity.startService(Intent(intent).setAction("START").putExtra("sonyName", false))
                check(activity.findViewById<View>(R.id.nav_remote).performClick())
                check(activity.window.decorView.findText("Gamepads and keyboards")?.performClick() == true)
                val dryRun = activity.window.decorView.findText("Controller dry run") as CompoundButton
                check(dryRun.isChecked)
                dryRun.performClick()
                check(!dryRun.isChecked)
                configuredRevision = bridge.gamepadRevision
            }
            // The running bridge observes notification access on its first tick.
            waitFor { bridge.active && activity.hasWindowFocus() && bridge.gamepadRevision != configuredRevision }
            Log.i(TAG, "Ready for held Cross")
            check(received.poll(20, TimeUnit.SECONDS) == "play") { "Expected one Play callback." }
            check(received.poll(1_400, TimeUnit.MILLISECONDS) == null) { "Held Cross triggered another callback." }
            waitFor { bridge.gamepadFeedback.contains("Sent · Play requested") }
            Log.i(TAG, "Ready for a fresh Cross press")
            check(received.poll(20, TimeUnit.SECONDS) == "pause") { "Expected one Pause callback." }
            check(received.poll(350, TimeUnit.MILLISECONDS) == null) { "Fresh Cross triggered another callback." }
            waitFor { bridge.gamepadFeedback.contains("Sent · Pause requested") }
            Log.i(TAG, "Move OpenGrip to the background")
            waitFor { bridge.active && !activity.hasWindowFocus() && !keyguard.isKeyguardLocked }
            Log.i(TAG, "Press Cross in the background")
            check(received.poll(1_600, TimeUnit.MILLISECONDS) == null) { "Background Cross reached the session." }

            Log.i(TAG, "Lock the screen")
            waitFor { bridge.active && !activity.hasWindowFocus() && keyguard.isKeyguardLocked }
            Log.i(TAG, "Press Cross while locked")
            check(received.poll(1_600, TimeUnit.MILLISECONDS) == null) { "Locked-screen Cross reached the session." }

            Log.i(TAG, "Return to OpenGrip")
            waitFor { bridge.active && activity.hasWindowFocus() && !keyguard.isKeyguardLocked }
            Log.i(TAG, "Press Cross after returning")
            check(received.poll(20, TimeUnit.SECONDS) == "play") { "Expected Play after returning to OpenGrip." }
            check(received.poll(350, TimeUnit.MILLISECONDS) == null) { "A prior press replayed after returning." }
            waitFor { bridge.gamepadFeedback.contains("Sent · Play requested") }
            Log.i(TAG, "Verified media callbacks and foreground-only gamepad delivery")
        } finally {
            session.release()
            runner.runOnMainSync {
                if (bound.count == 0L) {
                    bridge.stopBridge()
                    app.unbindService(connection)
                }
                activity.finish()
            }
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
        error("Gamepad probe did not reach the expected app state.")
    }

    private fun View.findText(text: String): TextView? {
        if (this is TextView && this.text.toString() == text && isShown) return this
        if (this is ViewGroup) {
            for (index in 0 until childCount) getChildAt(index).findText(text)?.let { return it }
        }
        return null
    }

    private companion object { const val TAG = "GamepadMediaProbe" }
}
