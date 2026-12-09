package app.gripbridge.core

enum class RemoteProfile {
    CAMERA, ANDROID_MEDIA, DESKTOP_MEDIA, COMBINED;

    val usesCamera get() = this == CAMERA || this == COMBINED
    val usesAndroid get() = this == ANDROID_MEDIA || this == COMBINED
    val usesDesktop get() = this == DESKTOP_MEDIA || this == COMBINED
}

enum class MediaMappingAction(internal val availableOnDesktop: Boolean = false) {
    UNASSIGNED(true),
    PLAY_PAUSE(true),
    NEXT_TRACK(true),
    PREVIOUS_TRACK(true),
    VOLUME_UP(true),
    VOLUME_DOWN(true),
    MUTE(true),
    RESUME_LAST,
    PLAY,
    PAUSE,
    SEEK_BACK,
    SEEK_FORWARD,
    LIKE_TRACK;

    internal companion object {
        fun options(forDesktop: Boolean) = if (forDesktop) entries.filter { it.availableOnDesktop } else entries
    }
}

internal fun RemoteProfile.label() = when (this) {
    RemoteProfile.CAMERA -> "Camera"
    RemoteProfile.ANDROID_MEDIA -> "Android media"
    RemoteProfile.DESKTOP_MEDIA -> "Desktop media (pilot)"
    RemoteProfile.COMBINED -> "Combined actions"
}

internal fun RemoteProfile.nextControlTarget(): RemoteProfile = when (this) {
    RemoteProfile.CAMERA -> RemoteProfile.ANDROID_MEDIA
    RemoteProfile.ANDROID_MEDIA -> RemoteProfile.DESKTOP_MEDIA
    RemoteProfile.DESKTOP_MEDIA, RemoteProfile.COMBINED -> RemoteProfile.CAMERA
}

internal enum class RockerMode(val upper: SonyKey, val lower: SonyKey) {
    ZOOM(SonyKey.TELE, SonyKey.WIDE),
    FOCUS(SonyKey.FOCUS_FAR, SonyKey.FOCUS_NEAR);

    companion object {
        fun forKey(key: SonyKey) = entries.firstOrNull { key == it.upper || key == it.lower }
    }
}

internal enum class RockerTarget { UNASSIGNED, CAMERA, ANDROID, DESKTOP }

internal enum class RockerAction(
    val camera: MappingAction? = null,
    val media: MediaMappingAction? = null
) {
    UNASSIGNED,
    START_RECORDING(camera = MappingAction.START_RECORDING),
    STOP_RECORDING(camera = MappingAction.STOP_RECORDING),
    NEXT_TRACK(media = MediaMappingAction.NEXT_TRACK),
    PLAY_PAUSE(media = MediaMappingAction.PLAY_PAUSE),
    PREVIOUS_TRACK(media = MediaMappingAction.PREVIOUS_TRACK),
    PLAY(media = MediaMappingAction.PLAY),
    PAUSE(media = MediaMappingAction.PAUSE),
    SEEK_BACK(media = MediaMappingAction.SEEK_BACK),
    SEEK_FORWARD(media = MediaMappingAction.SEEK_FORWARD),
    VOLUME_UP(media = MediaMappingAction.VOLUME_UP),
    VOLUME_DOWN(media = MediaMappingAction.VOLUME_DOWN),
    MUTE(media = MediaMappingAction.MUTE);

    companion object {
        fun options(target: RockerTarget) = when (target) {
            RockerTarget.UNASSIGNED -> listOf(UNASSIGNED)
            RockerTarget.CAMERA -> listOf(UNASSIGNED, START_RECORDING, STOP_RECORDING)
            RockerTarget.ANDROID -> entries.filter { it == UNASSIGNED || it.media != null }
            RockerTarget.DESKTOP -> entries.filter { it == UNASSIGNED || it.media?.availableOnDesktop == true }
        }
    }
}

internal data class RockerRoute(val target: RockerTarget, val upper: RockerAction, val lower: RockerAction) {
    init {
        val allowed = RockerAction.options(target)
        require(upper in allowed && lower in allowed)
    }

    companion object {
        fun defaults(target: RockerTarget) = when (target) {
            RockerTarget.UNASSIGNED -> RockerRoute(target, RockerAction.UNASSIGNED, RockerAction.UNASSIGNED)
            RockerTarget.CAMERA -> RockerRoute(target, RockerAction.START_RECORDING, RockerAction.STOP_RECORDING)
            RockerTarget.ANDROID, RockerTarget.DESKTOP -> RockerRoute(target, RockerAction.NEXT_TRACK, RockerAction.PLAY_PAUSE)
        }
    }
}

internal enum class ShutterInput { SONY, CASIO, GAMEPAD, GADGETBRIDGE }

internal enum class ShutterAccess(val label: String, private val owner: ShutterInput? = null) {
    SHARED("Share shutter"),
    SONY("Sony grip only", ShutterInput.SONY),
    CASIO("Casio watch only", ShutterInput.CASIO);

    fun allows(input: ShutterInput): Boolean = owner == null || owner == input
}

internal sealed interface RockerPlaybackOutput {
    data class Phone(val app: String?) : RockerPlaybackOutput
    data object Computer : RockerPlaybackOutput
}

internal fun RockerRoute.playbackOutput(phoneApp: String?): RockerPlaybackOutput? = when (target) {
    RockerTarget.ANDROID -> RockerPlaybackOutput.Phone(phoneApp)
    RockerTarget.DESKTOP -> RockerPlaybackOutput.Computer
    else -> null
}

internal val assignableRemoteKeys = listOf(
    SonyKey.MOVIE, SonyKey.C1, SonyKey.AF_ON, SonyKey.SHUTTER_HALF, SonyKey.SHUTTER_FULL,
    SonyKey.TELE, SonyKey.WIDE,
    SonyKey.FOCUS_FAR, SonyKey.FOCUS_NEAR,
)

internal val SonyKey.cameraTargetKey get() = "sony_camera_target_${name}"
internal val RockerMode.cameraTargetKey get() = "grip_bank_${name}_camera_target"

internal val rideMarkerKeys = listOf(SonyKey.MOVIE, SonyKey.C1, SonyKey.AF_ON)

/** One press can cross a threshold on a hold, but can only dispatch once. */
internal class RemoteActionPress {
    private val eligible = mutableSetOf<SonyKey>()
    private val fired = mutableSetOf<SonyKey>()
    private var halfShutterPending = false

    fun clear() {
        eligible.clear()
        fired.clear()
        halfShutterPending = false
    }

    fun ready(event: SonyEvent, threshold: Int): Boolean {
        val key = event.key
        // A full shutter press passes through the half stage in both directions.
        if (key == SonyKey.SHUTTER_HALF) {
            return when (event.edge) {
                Edge.PRESS -> { halfShutterPending = true; false }
                Edge.HOLD -> false
                Edge.RELEASE -> {
                    val ready = halfShutterPending
                    halfShutterPending = false
                    ready
                }
            }
        }
        if (key == SonyKey.SHUTTER_FULL) halfShutterPending = false
        if (key != SonyKey.TELE && key != SonyKey.WIDE) return event.edge == Edge.PRESS
        when (event.edge) {
            Edge.RELEASE -> {
                eligible.remove(key)
                fired.remove(key)
                return false
            }
            Edge.PRESS -> {
                eligible.add(key)
                fired.remove(key)
            }
            Edge.HOLD -> Unit
        }
        return key in eligible && event.intensity >= threshold && fired.add(key)
    }
}

internal fun MappingAction.label() = when (this) {
    MappingAction.UNASSIGNED -> "Unassigned"
    MappingAction.TOGGLE_RECORDING -> "Toggle recording"
    MappingAction.START_RECORDING -> "Start recording"
    MappingAction.STOP_RECORDING -> "Stop recording"
    MappingAction.NEXT_MODE -> "Cycle camera mode"
    MappingAction.CAPTURE_PHOTO -> "Take photo"
    MappingAction.PHOTO_MODE -> "Select Photo mode"
    MappingAction.VIDEO_MODE -> "Select Video mode"
}

internal fun MediaMappingAction.label() = when (this) {
    MediaMappingAction.UNASSIGNED -> "Unassigned"
    MediaMappingAction.PLAY_PAUSE -> "Play or pause"
    MediaMappingAction.NEXT_TRACK -> "Next track"
    MediaMappingAction.PREVIOUS_TRACK -> "Previous track"
    MediaMappingAction.PLAY -> "Play"
    MediaMappingAction.PAUSE -> "Pause"
    MediaMappingAction.SEEK_BACK -> "Back 10 seconds"
    MediaMappingAction.SEEK_FORWARD -> "Ahead 10 seconds"
    MediaMappingAction.VOLUME_UP -> "Volume up"
    MediaMappingAction.VOLUME_DOWN -> "Volume down"
    MediaMappingAction.MUTE -> "Mute or unmute"
    MediaMappingAction.RESUME_LAST -> "Resume last player"
    MediaMappingAction.LIKE_TRACK -> "Like current Spotify song"
}

internal fun SonyKey.label() = when (this) {
    SonyKey.MOVIE -> "Record button (MOVIE)"
    SonyKey.C1 -> "C1"
    SonyKey.AF_ON -> "AF-ON"
    SonyKey.SHUTTER_HALF -> "Half shutter"
    SonyKey.SHUTTER_FULL -> "Full shutter"
    SonyKey.TELE -> "Upper rocker (T)"
    SonyKey.WIDE -> "Lower rocker (W)"
    SonyKey.FOCUS_FAR -> "Upper rocker (Focus far)"
    SonyKey.FOCUS_NEAR -> "Lower rocker (Focus near)"
}
