package app.gripbridge.remote

import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import app.gripbridge.NativeChecks
import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.TargetDelivery
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Test

/** Opt-in check against a synthetic session owned by the isolated test app. */
class AndroidMediaCommandProbe {
    @Test fun delayedRoutineAndWatchActionsCannotReachAReplacementSessionFromTheSameApp() {
        val app = NativeChecks.instance.targetContext
        require(app.packageName == "app.gripbridge.r8probe.seek")
        val output = AndroidMediaOutput(app)
        check(output.hasAccess)
        val received = LinkedBlockingQueue<String>()
        val handler = Handler(Looper.getMainLooper())
        fun activate(name: String) = MediaSession(app, name).apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { received.add(name) }
            }, handler)
            setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY)
                .setState(PlaybackState.STATE_PAUSED, 0L, 0f).build())
            isActive = true
        }

        val beforeSession = output.prepareWatchAction(app.packageName, MediaMappingAction.PLAY)
        val original = activate("original")
        val (pendingRoutine, pendingWatch) = try {
            check(beforeSession().state == TargetDelivery.State.FAILED)
            check(received.poll(250, TimeUnit.MILLISECONDS) == null)
            val watch = output.prepareWatchAction(app.packageName, MediaMappingAction.PLAY)
            check(watch().state == TargetDelivery.State.SENT)
            check(received.poll(3, TimeUnit.SECONDS) == "original")
            val action = output.prepareRoutineAction(app.packageName, MediaMappingAction.PLAY)
            check(action().state == TargetDelivery.State.SENT)
            check(received.poll(3, TimeUnit.SECONDS) == "original")
            action to watch
        } finally {
            original.release()
        }

        val replacement = activate("replacement")
        try {
            for (pending in listOf(pendingRoutine, pendingWatch)) {
                val result = pending()
                check(result.state == TargetDelivery.State.FAILED && result.detail.contains("session changed"))
            }
            check(received.poll(250, TimeUnit.MILLISECONDS) == null)
            val fresh = output.prepareWatchAction(app.packageName, MediaMappingAction.PLAY)
            check(fresh().state == TargetDelivery.State.SENT)
            check(received.poll(3, TimeUnit.SECONDS) == "replacement")
        } finally {
            replacement.release()
        }
    }

    @Test fun sendsOnlySupportedCommandsToTheSelectedSession() {
        val app = NativeChecks.instance.targetContext
        require(app.packageName == "app.gripbridge.r8probe.seek")
        val output = AndroidMediaOutput(app)
        check(output.hasAccess) { "Grant notification access to the isolated test app before running the probe." }
        val received = LinkedBlockingQueue<String>()
        val session = MediaSession(app, "OpenGrip synthetic media")
        try {
            session.setCallback(object : MediaSession.Callback() {
                override fun onPlay() { received.add("play") }
                override fun onPause() { received.add("pause") }
                override fun onSkipToPrevious() { received.add("previous") }
                override fun onSeekTo(pos: Long) { received.add("seek:$pos") }
            }, Handler(Looper.getMainLooper()))
            session.setMetadata(MediaMetadata.Builder().putLong(MediaMetadata.METADATA_KEY_DURATION, 20_000L).build())
            fun advertise(actions: Long) {
                session.setPlaybackState(PlaybackState.Builder().setActions(actions)
                    .setState(PlaybackState.STATE_PAUSED, 17_000L, 0f).build())
            }
            advertise(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO)
            session.isActive = true
            for ((action, expected) in listOf(
                MediaMappingAction.PLAY to "play",
                MediaMappingAction.PAUSE to "pause",
                MediaMappingAction.PREVIOUS_TRACK to "previous",
                MediaMappingAction.SEEK_BACK to "seek:7000",
                MediaMappingAction.SEEK_FORWARD to "seek:20000",
            )) {
                val result = output.dispatch(app.packageName, action)
                check(result.state == TargetDelivery.State.SENT) { result.detail }
                check(received.poll(3, TimeUnit.SECONDS) == expected) { "Expected callback $expected." }
            }
            advertise(PlaybackState.ACTION_PLAY)
            check(output.dispatch(app.packageName, MediaMappingAction.SEEK_FORWARD).state == TargetDelivery.State.FAILED)
            check(output.dispatch(null, MediaMappingAction.SEEK_FORWARD).state == TargetDelivery.State.FAILED)
            check(received.poll(250, TimeUnit.MILLISECONDS) == null)
        } finally {
            session.release()
        }
    }
}
