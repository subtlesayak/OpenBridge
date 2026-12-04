package app.gripbridge.core

internal enum class CnctGroup(val label: String) {
    PHONE("Phone"), CAMERA("Camera"), DESKTOP("Desktop"), OPENGRIP("OpenBridge")
}

internal sealed interface CnctCommand {
    data object NextTarget : CnctCommand
    data object NextProfile : CnctCommand
    data object WatchReady : CnctCommand
    data object Shazam : CnctCommand
    data object Shutter : CnctCommand
    data object Combined : CnctCommand
    data class Macro(val take: TakeMacro) : CnctCommand
    data object SavedRoutine : CnctCommand
    data class Session(val action: SessionAction) : CnctCommand
    enum class Shortcut(val label: String, val handsFree: Boolean = false) : CnctCommand {
        APP("Open an app"), TIMER("Start a timer"), ALARM("Set an alarm"), WEBSITE("Open a website"), DIAL("Open dialer"),
        VOICE_NOTE("Start or stop a voice note", true), CALL_CONTACT("Call a contact", true), SOS_TEXT("Send SOS text", true);

        val privateNumber get() = this in setOf(DIAL, CALL_CONTACT, SOS_TEXT)
        val requiresLocalDestination get() = privateNumber || this == WEBSITE

        fun normalize(value: String): String? = when (this) {
            APP -> value.trim().takeIf { it.matches(Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")) }
            DIAL -> value.trim().replace(Regex("[ ().-]"), "")
                .takeIf { it.matches(Regex("[+]?[0-9]{3,15}")) }
            VOICE_NOTE -> ""
            CALL_CONTACT, SOS_TEXT -> DIAL.normalize(value)?.takeIf { it.count(Char::isDigit) >= 7 }
            TIMER -> value.trim().toIntOrNull()?.takeIf { it in 1..86_400 }?.toString()
            ALARM -> value.trim().toIntOrNull()?.takeIf { it in 0..1439 }?.toString()
            WEBSITE -> {
                val input = value.trim()
                val url = if ("://" in input) input else "https://$input"
                val uri = runCatching { java.net.URI(url) }.getOrNull()
                url.takeIf { it.length <= 512 && uri?.scheme in setOf("https", "http") &&
                    !uri?.host.isNullOrBlank() && uri?.userInfo == null }
            }
        }
    }
    data class Camera(val action: MappingAction) : CnctCommand
    data class PhoneMedia(val action: MediaMappingAction) : CnctCommand
    data class DesktopMedia(val action: MediaMappingAction) : CnctCommand
    enum class Volume : CnctCommand { UP, DOWN, MUTE_TOGGLE }
}

internal val CnctCommand.cameraMapping: MappingAction?
    get() = when (this) {
        CnctCommand.Shutter -> MappingAction.CAPTURE_PHOTO
        is CnctCommand.Camera -> action
        else -> null
    }

internal enum class CasioCnctAction(val group: CnctGroup?, val label: String, val command: CnctCommand) {
    WATCH_READY(null, "Watch ready", CnctCommand.WatchReady),

    OPEN_APP(CnctGroup.PHONE, CnctCommand.Shortcut.APP.label, CnctCommand.Shortcut.APP),
    SHAZAM(CnctGroup.PHONE, "Identify with Shazam", CnctCommand.Shazam),
    START_TIMER(CnctGroup.PHONE, CnctCommand.Shortcut.TIMER.label, CnctCommand.Shortcut.TIMER),
    SET_ALARM(CnctGroup.PHONE, CnctCommand.Shortcut.ALARM.label, CnctCommand.Shortcut.ALARM),
    OPEN_WEBSITE(CnctGroup.PHONE, CnctCommand.Shortcut.WEBSITE.label, CnctCommand.Shortcut.WEBSITE),
    OPEN_DIALER(CnctGroup.PHONE, CnctCommand.Shortcut.DIAL.label, CnctCommand.Shortcut.DIAL),
    VOICE_NOTE(CnctGroup.PHONE, CnctCommand.Shortcut.VOICE_NOTE.label, CnctCommand.Shortcut.VOICE_NOTE),
    CALL_CONTACT(CnctGroup.PHONE, CnctCommand.Shortcut.CALL_CONTACT.label, CnctCommand.Shortcut.CALL_CONTACT),
    SOS_TEXT(CnctGroup.PHONE, CnctCommand.Shortcut.SOS_TEXT.label, CnctCommand.Shortcut.SOS_TEXT),
    VOLUME_UP(CnctGroup.PHONE, "Media volume up", CnctCommand.Volume.UP),
    VOLUME_DOWN(CnctGroup.PHONE, "Media volume down", CnctCommand.Volume.DOWN),
    VOLUME_MUTE(CnctGroup.PHONE, "Mute or unmute media", CnctCommand.Volume.MUTE_TOGGLE),
    PHONE_PLAY_PAUSE(CnctGroup.PHONE, "Play or pause", CnctCommand.PhoneMedia(MediaMappingAction.PLAY_PAUSE)),
    PHONE_NEXT_TRACK(CnctGroup.PHONE, "Next track", CnctCommand.PhoneMedia(MediaMappingAction.NEXT_TRACK)),
    PHONE_PREVIOUS_TRACK(CnctGroup.PHONE, "Previous track", CnctCommand.PhoneMedia(MediaMappingAction.PREVIOUS_TRACK)),
    PHONE_RESUME_LAST(CnctGroup.PHONE, "Resume last player", CnctCommand.PhoneMedia(MediaMappingAction.RESUME_LAST)),
    PHONE_LIKE_TRACK(CnctGroup.PHONE, "Like current Spotify song", CnctCommand.PhoneMedia(MediaMappingAction.LIKE_TRACK)),
    PHONE_PLAY(CnctGroup.PHONE, "Play", CnctCommand.PhoneMedia(MediaMappingAction.PLAY)),
    PHONE_PAUSE(CnctGroup.PHONE, "Pause", CnctCommand.PhoneMedia(MediaMappingAction.PAUSE)),
    PHONE_SEEK_BACK(CnctGroup.PHONE, "Back 10 seconds", CnctCommand.PhoneMedia(MediaMappingAction.SEEK_BACK)),
    PHONE_SEEK_FORWARD(CnctGroup.PHONE, "Ahead 10 seconds", CnctCommand.PhoneMedia(MediaMappingAction.SEEK_FORWARD)),

    CAMERA_SHUTTER(CnctGroup.CAMERA, "Shutter in current mode", CnctCommand.Shutter),
    CAMERA_PHOTO(CnctGroup.CAMERA, "Take photo", CnctCommand.Camera(MappingAction.CAPTURE_PHOTO)),
    CAMERA_RECORD(CnctGroup.CAMERA, "Toggle recording", CnctCommand.Camera(MappingAction.TOGGLE_RECORDING)),
    CAMERA_START(CnctGroup.CAMERA, "Start recording", CnctCommand.Camera(MappingAction.START_RECORDING)),
    CAMERA_STOP(CnctGroup.CAMERA, "Stop recording", CnctCommand.Camera(MappingAction.STOP_RECORDING)),
    CAMERA_PHOTO_MODE(CnctGroup.CAMERA, "Select Photo mode", CnctCommand.Camera(MappingAction.PHOTO_MODE)),
    CAMERA_VIDEO_MODE(CnctGroup.CAMERA, "Select Video mode", CnctCommand.Camera(MappingAction.VIDEO_MODE)),
    CAMERA_NEXT_MODE(CnctGroup.CAMERA, "Cycle camera mode", CnctCommand.Camera(MappingAction.NEXT_MODE)),

    DESKTOP_PLAY_PAUSE(CnctGroup.DESKTOP, "Play or pause", CnctCommand.DesktopMedia(MediaMappingAction.PLAY_PAUSE)),
    DESKTOP_NEXT_TRACK(CnctGroup.DESKTOP, "Next track", CnctCommand.DesktopMedia(MediaMappingAction.NEXT_TRACK)),

    NEXT_TARGET(CnctGroup.OPENGRIP, "Switch control target", CnctCommand.NextTarget),
    NEXT_PROFILE(CnctGroup.OPENGRIP, "Next named profile", CnctCommand.NextProfile),
    RUN_COMBINED(CnctGroup.OPENGRIP, "Run configured Combined actions", CnctCommand.Combined),
    RIDE_HIGHLIGHT(CnctGroup.OPENGRIP, SessionAction.ADD_HIGHLIGHT.label, CnctCommand.Session(SessionAction.ADD_HIGHLIGHT)),
    START_TAKE(CnctGroup.OPENGRIP, TakeMacro.START.label, CnctCommand.Macro(TakeMacro.START)),
    RUN_ROUTINE(CnctGroup.OPENGRIP, "Run saved routine", CnctCommand.SavedRoutine),
    STOP_TAKE(CnctGroup.OPENGRIP, TakeMacro.STOP.label, CnctCommand.Macro(TakeMacro.STOP));

    val summary get() = group?.let { "${it.label} · $label" } ?: label

    companion object {
        const val CAMERA_TARGET_KEY = "casio_cnct_camera_target"

        fun fromPreference(value: String?) = entries.firstOrNull { it.name == value } ?: WATCH_READY
    }
}

internal enum class CasioShortAction(
    val label: String, val command: CnctCommand? = null, val cameraAction: PadAction? = null,
) {
    SHUTTER("Shutter in current mode", CnctCommand.Shutter, PadAction.SHUTTER),
    START_RECORDING("Start recording", CnctCommand.Camera(MappingAction.START_RECORDING), PadAction.START_RECORDING),
    STOP_RECORDING("Stop recording", CnctCommand.Camera(MappingAction.STOP_RECORDING), PadAction.STOP_RECORDING),
    TAKE_PHOTO("Take photo", CnctCommand.Camera(MappingAction.CAPTURE_PHOTO), PadAction.TAKE_PHOTO),
    PHOTO_MODE("Select Photo mode", CnctCommand.Camera(MappingAction.PHOTO_MODE), PadAction.PHOTO_MODE),
    VIDEO_MODE("Select Video mode", CnctCommand.Camera(MappingAction.VIDEO_MODE), PadAction.VIDEO_MODE),
    RIDE_HIGHLIGHT(SessionAction.ADD_HIGHLIGHT.label, CnctCommand.Session(SessionAction.ADD_HIGHLIGHT)),
    PHONE_PLAY_PAUSE("Phone · Play or pause", CnctCommand.PhoneMedia(MediaMappingAction.PLAY_PAUSE)),
    PHONE_RESUME_LAST("Phone · Resume last player", CasioCnctAction.PHONE_RESUME_LAST.command),
    PHONE_LIKE_TRACK("Phone · Like current Spotify song", CasioCnctAction.PHONE_LIKE_TRACK.command),
    PHONE_PREVIOUS_TRACK("Phone · Previous track", CasioCnctAction.PHONE_PREVIOUS_TRACK.command),
    PHONE_NEXT_TRACK("Phone · Next track", CasioCnctAction.PHONE_NEXT_TRACK.command),
    SHAZAM("Phone · Identify with Shazam", CnctCommand.Shazam),
    COMPUTER_PLAY_PAUSE("Computer · Play or pause", CnctCommand.DesktopMedia(MediaMappingAction.PLAY_PAUSE)),
    ROUTINE("Run saved routine", CnctCommand.SavedRoutine),
    UNASSIGNED("Unassigned");

    companion object {
        const val CAMERA_TARGET_KEY = "casio_short_camera_target"

        fun fromPreference(value: String?, legacyCapture: Boolean): CasioShortAction =
            entries.firstOrNull { it.name == value } ?: if (legacyCapture) SHUTTER else UNASSIGNED
    }
}

internal enum class CasioFindAction(val label: String, val description: String) {
    NEXT_TARGET("Switch control target", "Cycle Camera, Android media, and Desktop media"),
    NEXT_PROFILE("Next named profile", "Switch to the next saved profile"),
    ROUTINE("Run saved action", "Run saved action"),
    UNASSIGNED("Unassigned", "Leave FIND available to the watch");

    companion object {
        fun fromPreference(value: String?, legacySwitch: Boolean): CasioFindAction =
            entries.firstOrNull { it.name == value } ?: if (legacySwitch) NEXT_TARGET else UNASSIGNED
    }
}

// Keep the original slots for older profiles, including profiles that swapped their physical holds.
internal enum class CasioHoldSlot(val actionKey: String, val valueKey: String, val cameraKey: String) {
    CNCT("casio_cnct_action", "casio_cnct_value", CasioCnctAction.CAMERA_TARGET_KEY),
    FIND("casio_find_hold_action", "casio_find_routine", "casio_find_hold_camera_target");

    fun action(saved: String?, legacy: CasioFindAction): CasioCnctAction {
        if (this == CNCT || saved != null) return CasioCnctAction.fromPreference(saved)
        return when (legacy) {
            CasioFindAction.NEXT_TARGET -> CasioCnctAction.NEXT_TARGET
            CasioFindAction.NEXT_PROFILE -> CasioCnctAction.NEXT_PROFILE
            CasioFindAction.ROUTINE -> CasioCnctAction.RUN_ROUTINE
            CasioFindAction.UNASSIGNED -> CasioCnctAction.WATCH_READY
        }
    }

    companion object {
        fun forGesture(find: Boolean, legacySwapped: Boolean) = if (find != legacySwapped) FIND else CNCT
    }
}
