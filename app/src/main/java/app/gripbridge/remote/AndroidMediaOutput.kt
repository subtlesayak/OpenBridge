package app.gripbridge.remote

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.MediaMetadata
import android.view.KeyEvent
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.os.Build
import android.service.notification.NotificationListenerService
import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.TargetDelivery

/** The system uses this component to authorize access to active media sessions. */
class MediaSessionAccessService : NotificationListenerService()

internal const val SPOTIFY_PACKAGE = "com.spotify.music"

internal class AndroidMediaOutput(context: Context) {
    private val app = context.applicationContext
    private val listener = ComponentName(app, MediaSessionAccessService::class.java)
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val sessions = app.getSystemService(MediaSessionManager::class.java)
    private val audio = app.getSystemService(AudioManager::class.java)
    private val pendingSpotifyLikes = LinkedHashSet<String>()

    val hasAccess: Boolean get() = notifications.isNotificationListenerAccessGranted(listener)

    fun label(packageName: String): String {
        return try {
            val manager = app.packageManager
            val label = manager.getApplicationLabel(manager.getApplicationInfo(packageName, 0))
            label.toString().replace(Regex("\\p{Cntrl}"), " ").trim().take(80).ifEmpty { packageName }
        } catch (_: PackageManager.NameNotFoundException) {
            packageName
        }
    }

    fun targets(): List<String> = try {
        eligibleControllers().keys.sortedBy(::label)
    } catch (_: SecurityException) {
        emptyList()
    }

    fun routeSummaries(players: Set<String>): Map<String, String> {
        if (players.isEmpty()) return emptyMap()
        if (!hasAccess) return players.associateWith { "Allow Android media access" }
        val controllers = try {
            eligibleControllers()
        } catch (_: SecurityException) {
            return players.associateWith { "Allow Android media access" }
        }
        return players.associateWith { player ->
            val info = controllers[player]?.playbackInfo
            when (info?.playbackType) {
                MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL ->
                    defaultOutputLabel(info.audioAttributes)
                MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE ->
                    "Remote playback · check the player for its speaker"
                else -> "Player session unavailable"
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun loadPhoneAudioDevices(update: (List<String>) -> Unit) {
        update(phoneAudioDevices())
        if (app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter ?: return
        try {
            if (!adapter.isEnabled) return
            // Samsung can expose only the primary A2DP port through AudioManager during Dual audio.
            adapter.getProfileProxy(app, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    val speakers = try {
                        proxy.connectedDevices.mapNotNull { device ->
                            val name = (device.alias ?: device.name)?.let(::sanitizeOutputName)
                            name?.takeIf(String::isNotBlank)?.let { device.address to it }
                        }.toMap()
                    } catch (_: SecurityException) {
                        emptyMap()
                    } finally {
                        adapter.closeProfileProxy(profile, proxy)
                    }
                    update(phoneAudioDevices(speakers))
                }

                override fun onServiceDisconnected(profile: Int) = Unit
            }, BluetoothProfile.A2DP)
        } catch (_: SecurityException) {
            // The wired and built-in audio device list remains available after permission loss.
        }
    }

    private fun phoneAudioDevices(bluetoothNames: Map<String, String> = emptyMap()): List<String> {
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        val defaults = defaultOutputs(attributes).map { it.id }.toSet()
        val ports = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { it.id in defaults || outputTypeLabel(it.type) != null }
            .sortedWith(compareByDescending<AudioDeviceInfo> { it.id in defaults }.thenBy(::outputName))
        val names = ports.map { bluetoothNames[it.address] ?: outputName(it) }
        val rows = ports.zip(names).map { (device, name) ->
            if (device.id in defaults) "$name · Android default" else name
        }
        val otherSpeakers = bluetoothNames.values.filter { name -> names.none { it.equals(name, ignoreCase = true) } }
        return (rows + otherSpeakers.sorted()).distinct()
    }

    private fun defaultOutputLabel(attributes: AudioAttributes): String {
        val names = defaultOutputs(attributes).map(::outputName).distinct()
        return if (names.isEmpty()) "Check Media output on the phone"
            else "Android default · ${names.joinToString(", ")}"
    }

    private fun defaultOutputs(attributes: AudioAttributes): List<AudioDeviceInfo> {
        if (Build.VERSION.SDK_INT < 33) return emptyList()
        return try {
            audio.getAudioDevicesForAttributes(attributes)
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    private fun outputName(device: AudioDeviceInfo): String {
        if (device.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) return "Phone speaker"
        return sanitizeOutputName(device.productName.toString()).ifBlank {
            outputTypeLabel(device.type) ?: "Audio device"
        }
    }

    private fun sanitizeOutputName(name: String) =
        name.replace(Regex("\\p{Cntrl}"), " ").trim().take(60)

    private fun outputTypeLabel(type: Int): String? = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone speaker"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_BROADCAST -> "Bluetooth audio"
        AudioDeviceInfo.TYPE_HEARING_AID -> "Hearing aid"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headphones"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB audio"
        AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC -> "HDMI audio"
        AudioDeviceInfo.TYPE_DOCK, AudioDeviceInfo.TYPE_DOCK_ANALOG, AudioDeviceInfo.TYPE_LINE_ANALOG,
        AudioDeviceInfo.TYPE_LINE_DIGITAL, AudioDeviceInfo.TYPE_AUX_LINE -> "External audio"
        else -> null
    }

    private fun eligibleControllers(): Map<String, MediaController> {
        if (!hasAccess) return emptyMap()
        return sessions.getActiveSessions(listener).groupBy { it.packageName }.mapNotNull { (name, players) ->
            val player = players.singleOrNull() ?: return@mapNotNull null
            val actions = player.playbackState?.actions ?: return@mapNotNull null
            if (actions and SUPPORTED_ACTIONS == 0L) null else name to player
        }.toMap()
    }

    fun prepareRoutineAction(
        target: String?,
        action: MediaMappingAction,
        session: MediaSession.Token? = if (action == MediaMappingAction.RESUME_LAST) null else routineTargetSession(target),
    ): () -> TargetDelivery {
        if (action == MediaMappingAction.RESUME_LAST) return { sendSystemMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY) }
        if (target == null) return { TargetDelivery.failed("Choose an Android media app in Remote.") }
        if (session == null) {
            return { TargetDelivery.failed("Selected media app had no unique active session when the routine started.") }
        }
        val track = if (action == MediaMappingAction.LIKE_TRACK) {
            val player = try {
                eligibleControllers()[target]?.takeIf { it.sessionToken == session }
            } catch (_: SecurityException) {
                null
            }
            spotifyTrack(player?.metadata)
                ?: return { TargetDelivery.failed("Play the song in Spotify before starting the routine.") }
        } else null
        return { dispatch(target, action, session, track) }
    }

    fun routineTargetSession(target: String?): MediaSession.Token? = try {
        eligibleControllers()[target]?.sessionToken
    } catch (_: SecurityException) {
        null
    }

    fun dispatch(target: String?, action: MediaMappingAction): TargetDelivery =
        dispatch(if (action == MediaMappingAction.LIKE_TRACK) SPOTIFY_PACKAGE else target, action, null)

    /** The Casio announces the press before its BLE connection reveals which button was used. */
    fun prepareWatchAction(target: String?, action: MediaMappingAction): () -> TargetDelivery {
        val playerPackage = if (action == MediaMappingAction.LIKE_TRACK) SPOTIFY_PACKAGE else target
        if (playerPackage == null || action == MediaMappingAction.RESUME_LAST) return { dispatch(target, action) }
        val player = try {
            eligibleControllers()[playerPackage]
        } catch (_: SecurityException) {
            null
        }
        val session = player?.sessionToken
        val track = if (action == MediaMappingAction.LIKE_TRACK) {
            spotifyTrack(player?.metadata)
                ?: return { TargetDelivery.failed("Play the song in Spotify and press the watch again.") }
        } else null
        return { dispatch(playerPackage, action, session, track, watchPress = true) }
    }

    private fun dispatch(
        target: String?, action: MediaMappingAction, expectedSession: MediaSession.Token?,
        expectedTrack: String? = null, watchPress: Boolean = false,
    ): TargetDelivery {
        if (action == MediaMappingAction.RESUME_LAST) return sendSystemMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        val canStart = expectedSession == null &&
            action in setOf(MediaMappingAction.PLAY, MediaMappingAction.PLAY_PAUSE)
        if (target == null) {
            if (!canStart) return TargetDelivery.failed("Choose an Android media app in Remote.")
            val key = if (action == MediaMappingAction.PLAY) KeyEvent.KEYCODE_MEDIA_PLAY
                else KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            return sendSystemMediaKey(key)
        }
        if (!hasAccess) return TargetDelivery.failed("Android media access is off.")
        return try {
            val player = eligibleControllers()[target]
            if (watchPress && player?.sessionToken != expectedSession) {
                return TargetDelivery.failed("Selected media session changed. Press the watch again.")
            }
            if (player == null) {
                if (canStart && Build.VERSION.SDK_INT >= 33 && sessions.mediaKeyEventSessionPackageName == target) {
                    return sendSystemMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
                }
                return TargetDelivery.failed("Selected media app has no unique active session.")
            }
            if (expectedSession != null && player.sessionToken != expectedSession) {
                return TargetDelivery.failed("Selected media session changed. Start the routine again.")
            }
            val adjustment = when (action) {
                MediaMappingAction.VOLUME_UP -> AudioManager.ADJUST_RAISE
                MediaMappingAction.VOLUME_DOWN -> AudioManager.ADJUST_LOWER
                MediaMappingAction.MUTE -> AudioManager.ADJUST_TOGGLE_MUTE
                else -> null
            }
            if (adjustment != null) {
                val info = player.playbackInfo ?: return TargetDelivery.failed("The player does not report a volume output.")
                if (info.volumeControl == android.media.VolumeProvider.VOLUME_CONTROL_FIXED)
                    return TargetDelivery.failed("The selected playback output has fixed volume.")
                if (action == MediaMappingAction.MUTE && info.playbackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE)
                    return TargetDelivery.failed("This remote playback session does not expose mute.")
                player.adjustVolume(adjustment, 0)
                return TargetDelivery.sent(if (info.playbackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL)
                    "Phone media volume requested." else "Selected player volume requested.")
            }
            val state = player.playbackState ?: return TargetDelivery.failed("The media app has no current playback state.")
            if (action == MediaMappingAction.LIKE_TRACK) return likeSpotifyTrack(player, state, expectedTrack, watchPress)
            val command = MediaPlaybackCommand.resolve(action, state.state, state.actions)
                ?: return TargetDelivery.failed("The media app cannot perform this action in its current state.")
            val destination = if (command.seekDeltaMs != 0L) {
                command.seekDestination(
                    state.state, state.position, state.playbackSpeed, state.lastPositionUpdateTime,
                    SystemClock.elapsedRealtime(), player.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
                ) ?: return TargetDelivery.failed("The media app has no seekable position or duration.")
            } else null
            if (!hasAccess) return TargetDelivery.failed("Android media access is off.")
            when (command) {
                MediaPlaybackCommand.PLAY -> player.transportControls.play()
                MediaPlaybackCommand.PAUSE -> player.transportControls.pause()
                MediaPlaybackCommand.NEXT -> player.transportControls.skipToNext()
                MediaPlaybackCommand.PREVIOUS -> player.transportControls.skipToPrevious()
                MediaPlaybackCommand.SEEK_BACK, MediaPlaybackCommand.SEEK_FORWARD ->
                    player.transportControls.seekTo(checkNotNull(destination))
            }
            TargetDelivery.sent(command.feedback)
        } catch (_: SecurityException) {
            TargetDelivery.failed("Android media access is off.")
        } catch (_: IllegalStateException) {
            TargetDelivery.failed("The media session ended before the request.")
        }
    }

    private fun spotifyTrack(metadata: MediaMetadata?): String? =
        metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)?.takeIf(String::isNotBlank)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_URI)?.takeIf(String::isNotBlank)
            ?: metadata?.description?.let { item ->
                item.title?.takeIf { it.isNotBlank() }?.let { title ->
                    listOf(title, item.subtitle ?: "", item.description ?: "").joinToString("\u0000")
                }
            }

    private fun likeSpotifyTrack(
        player: MediaController, state: PlaybackState, expectedTrack: String?, watchPress: Boolean,
    ): TargetDelivery {
        if (player.packageName != SPOTIFY_PACKAGE) {
            return TargetDelivery.failed("Choose Spotify as the phone media app for this action.")
        }
        if (state.state != PlaybackState.STATE_PLAYING) {
            return TargetDelivery.failed("Play a song in Spotify first.")
        }
        val track = spotifyTrack(player.metadata) ?: return TargetDelivery.failed("Spotify has no identifiable current song.")
        if (expectedTrack != null && track != expectedTrack) {
            return TargetDelivery.failed(if (watchPress) "The Spotify song changed. Press the watch again."
                else "The Spotify song changed. Start the routine again.")
        }
        val actions = state.customActions
        if (actions.any { it.name.toString().equals("Remove from collection", ignoreCase = true) }) {
            pendingSpotifyLikes.remove(track)
            return TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, "Song is already saved in Spotify.")
        }
        val add = actions.singleOrNull { it.name.toString().equals("Add to collection", ignoreCase = true) }
            ?: return TargetDelivery.failed("Spotify has no compatible Add to collection action for this song.")
        if (track in pendingSpotifyLikes) {
            return TargetDelivery(TargetDelivery.State.UNKNOWN, "A save already went to Spotify for this song.")
        }
        player.transportControls.sendCustomAction(add, add.extras)
        if (pendingSpotifyLikes.size >= 32) pendingSpotifyLikes.remove(pendingSpotifyLikes.first())
        pendingSpotifyLikes.add(track)
        return TargetDelivery.sent("Spotify like requested.")
    }

    private fun sendSystemMediaKey(key: Int): TargetDelivery = try {
        val down = SystemClock.uptimeMillis()
        audio.dispatchMediaKeyEvent(KeyEvent(down, down, KeyEvent.ACTION_DOWN, key, 0))
        audio.dispatchMediaKeyEvent(KeyEvent(down, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, key, 0))
        val action = if (key == KeyEvent.KEYCODE_MEDIA_PLAY) "Play" else "Play or pause"
        TargetDelivery.sent("$action requested through Android. Playback is unconfirmed.")
    } catch (_: SecurityException) {
        TargetDelivery.failed("Android blocked the system media command.")
    }

    private companion object {
        const val SUPPORTED_ACTIONS = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO
    }
}

internal enum class MediaPlaybackCommand(val feedback: String, private val requiredAction: Long, val seekDeltaMs: Long = 0L) {
    PLAY("Play requested", PlaybackState.ACTION_PLAY),
    PAUSE("Pause requested", PlaybackState.ACTION_PAUSE),
    NEXT("Next track requested", PlaybackState.ACTION_SKIP_TO_NEXT),
    PREVIOUS("Previous track requested", PlaybackState.ACTION_SKIP_TO_PREVIOUS),
    SEEK_BACK("Seek back requested", PlaybackState.ACTION_SEEK_TO, -10_000L),
    SEEK_FORWARD("Seek ahead requested", PlaybackState.ACTION_SEEK_TO, 10_000L);

    fun seekDestination(
        state: Int, positionMs: Long, speed: Float, updatedAtMs: Long, nowMs: Long, durationMs: Long
    ): Long? {
        if (seekDeltaMs == 0L || positionMs < 0L || durationMs <= 0L) return null
        val position = when (state) {
            PlaybackState.STATE_PAUSED -> positionMs.coerceAtMost(durationMs)
            PlaybackState.STATE_PLAYING -> {
                if (!speed.isFinite() || speed < 0f || updatedAtMs !in 1L..nowMs) return null
                (positionMs.toDouble() + (nowMs - updatedAtMs).toDouble() * speed)
                    .coerceIn(0.0, durationMs.toDouble()).toLong()
            }
            else -> return null
        }
        return if (seekDeltaMs < 0) (position + seekDeltaMs).coerceAtLeast(0)
            else position + minOf(seekDeltaMs, durationMs - position)
    }

    companion object {
        fun resolve(action: MediaMappingAction, state: Int, supported: Long): MediaPlaybackCommand? {
            val command = when (action) {
                MediaMappingAction.UNASSIGNED, MediaMappingAction.RESUME_LAST, MediaMappingAction.VOLUME_UP,
                MediaMappingAction.VOLUME_DOWN, MediaMappingAction.MUTE, MediaMappingAction.LIKE_TRACK -> return null
                MediaMappingAction.NEXT_TRACK -> NEXT
                MediaMappingAction.PREVIOUS_TRACK -> PREVIOUS
                MediaMappingAction.PLAY -> PLAY
                MediaMappingAction.PAUSE -> PAUSE
                MediaMappingAction.SEEK_BACK -> SEEK_BACK
                MediaMappingAction.SEEK_FORWARD -> SEEK_FORWARD
                MediaMappingAction.PLAY_PAUSE -> when (state) {
                    PlaybackState.STATE_PLAYING -> PAUSE
                    PlaybackState.STATE_PAUSED, PlaybackState.STATE_STOPPED -> PLAY
                    else -> return null
                }
            }
            return command.takeIf { supported and command.requiredAction != 0L }
        }
    }
}
