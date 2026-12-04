package app.gripbridge.core

/** Android input event uptime converted to the ride recorder's elapsed-time clock. */
internal fun gamepadEventElapsedNanos(eventUptimeMs: Long, uptimeMs: Long, elapsedMs: Long): Long? {
    if (eventUptimeMs !in 0..uptimeMs || elapsedMs < uptimeMs) return null
    return (elapsedMs - (uptimeMs - eventUptimeMs)) * 1_000_000
}

internal enum class PadButton(val label: String) {
    SOUTH("Cross"), EAST("Circle"), WEST("Square"), NORTH("Triangle"),
    UP("D-pad up"), DOWN("D-pad down"), LEFT("D-pad left"), RIGHT("D-pad right"),
    L1("L1"), R1("R1"), L2("L2"), R2("R2"),
    L3("L3 · Left stick click"), R3("R3 · Right stick click"),
    SELECT("Create / Select"), START("Options / Start"), MODE("Mode / PS"),
    LEFT_STICK_UP("Left stick up"), LEFT_STICK_DOWN("Left stick down"),
    LEFT_STICK_LEFT("Left stick left"), LEFT_STICK_RIGHT("Left stick right"),
    RIGHT_STICK_UP("Right stick up"), RIGHT_STICK_DOWN("Right stick down"),
    RIGHT_STICK_LEFT("Right stick left"), RIGHT_STICK_RIGHT("Right stick right"),
    KEY_F1("F1"), KEY_F2("F2"), KEY_F3("F3"), KEY_F4("F4"), KEY_F5("F5"), KEY_F6("F6"),
    KEY_F7("F7"), KEY_F8("F8"), KEY_F9("F9"), KEY_F10("F10"), KEY_F11("F11"), KEY_F12("F12"),
    KEY_PAGE_UP("Page Up"), KEY_PAGE_DOWN("Page Down"), KEY_CAMERA("Camera shutter"),
    KEY_PLAY_PAUSE("Media play/pause"), KEY_PLAY("Media play"), KEY_PAUSE("Media pause"),
    KEY_NEXT("Media next"), KEY_PREVIOUS("Media previous"),
    KEY_VOLUME_UP("Volume up key"), KEY_VOLUME_DOWN("Volume down key"), KEY_VOLUME_MUTE("Volume mute key"),
    DPAD_CENTER("D-pad center"),
    BUTTON_1("Button 1"), BUTTON_2("Button 2"), BUTTON_3("Button 3"), BUTTON_4("Button 4"),
    BUTTON_5("Button 5"), BUTTON_6("Button 6"), BUTTON_7("Button 7"), BUTTON_8("Button 8"),
    BUTTON_9("Button 9"), BUTTON_10("Button 10"), BUTTON_11("Button 11"), BUTTON_12("Button 12"),
    BUTTON_13("Button 13"), BUTTON_14("Button 14"), BUTTON_15("Button 15"), BUTTON_16("Button 16"),
    PHONE_1("Phone button 1"), PHONE_2("Phone button 2"), PHONE_3("Phone button 3"), PHONE_4("Phone button 4"),
    KEY_REMOTE_ENTER("Remote Enter"), KEY_REMOTE_SPACE("Remote Space");

    val onScreen get() = this in phoneButtons

    companion object {
        val phoneButtons = listOf(PHONE_1, PHONE_2, PHONE_3, PHONE_4)
    }

    val cameraTargetKey get() = "gamepad_${name}_camera_target"
    val phonePlayerKey get() = "gamepad_${name}_phone_player"
}

internal enum class GamepadStick(
    private val up: PadButton, private val down: PadButton,
    private val left: PadButton, private val right: PadButton,
) {
    LEFT(PadButton.LEFT_STICK_UP, PadButton.LEFT_STICK_DOWN, PadButton.LEFT_STICK_LEFT, PadButton.LEFT_STICK_RIGHT),
    RIGHT(PadButton.RIGHT_STICK_UP, PadButton.RIGHT_STICK_DOWN, PadButton.RIGHT_STICK_LEFT, PadButton.RIGHT_STICK_RIGHT);

    fun direction(x: Float, y: Float, held: Set<PadButton>): PadButton? {
        val horizontal = kotlin.math.abs(x)
        val vertical = kotlin.math.abs(y)
        val distance = maxOf(horizontal, vertical)
        if (distance <= 0.35f) return null
        val previous = held.firstOrNull { it == up || it == down || it == left || it == right }
        if (previous != null) return previous
        if (distance < 0.7f) return null
        return if (horizontal >= vertical) {
            if (x < 0) left else right
        } else {
            if (y < 0) up else down
        }
    }
}

internal fun <T> gamepadCameraLink(
    pinnedAddress: String?, primary: T, secondary: T?, authorizedAddress: (T) -> String?,
): T? = when {
    pinnedAddress == null || authorizedAddress(primary) == pinnedAddress -> primary
    secondary != null && authorizedAddress(secondary) == pinnedAddress -> secondary
    else -> null
}

internal enum class PadMediaTarget(val label: String) {
    PHONE("Phone media"), COMPUTER("Computer media"), FOLLOW_TARGET("Follow control target");

    fun resolve(profile: RemoteProfile): PadMediaTarget? = when (this) {
        PHONE, COMPUTER -> this
        FOLLOW_TARGET -> when (profile) {
            RemoteProfile.ANDROID_MEDIA -> PHONE
            RemoteProfile.DESKTOP_MEDIA -> COMPUTER
            RemoteProfile.CAMERA, RemoteProfile.COMBINED -> null
        }
    }
}

internal enum class PadAction(
    val label: String,
    val target: String,
    val media: MediaMappingAction? = null,
    val usesActiveCamera: Boolean = false,
) {
    UNASSIGNED("Unassigned", ""),
    SHUTTER("Shutter in current mode", "DJI camera", usesActiveCamera = true),
    TAKE_PHOTO("Take photo", "Camera", usesActiveCamera = true),
    START_RECORDING("Start recording", "DJI camera", usesActiveCamera = true),
    STOP_RECORDING("Stop recording", "DJI camera", usesActiveCamera = true),
    START_TAKE("Start take", "Take macro"),
    STOP_TAKE("Stop take", "Take macro"),
    RUN_ROUTINE("Run saved routine", "Routine"),
    RIDE_HIGHLIGHT(SessionAction.ADD_HIGHLIGHT.label, "Ride session"),
    PLAY_PAUSE("Play or pause", "Android media", MediaMappingAction.PLAY_PAUSE),
    PLAY(MediaMappingAction.PLAY.label(), "Android media", MediaMappingAction.PLAY),
    PAUSE(MediaMappingAction.PAUSE.label(), "Android media", MediaMappingAction.PAUSE),
    RESUME_LAST("Resume last player", "Android media", MediaMappingAction.RESUME_LAST),
    LIKE_TRACK("Like current Spotify song", "Android media", MediaMappingAction.LIKE_TRACK),
    NEXT_TRACK("Next track", "Android media", MediaMappingAction.NEXT_TRACK),
    PREVIOUS_TRACK("Previous track", "Android media", MediaMappingAction.PREVIOUS_TRACK),
    SEEK_BACK(MediaMappingAction.SEEK_BACK.label(), "Android media", MediaMappingAction.SEEK_BACK),
    SEEK_FORWARD(MediaMappingAction.SEEK_FORWARD.label(), "Android media", MediaMappingAction.SEEK_FORWARD),
    VOLUME_UP("Media volume up", "Android media", MediaMappingAction.VOLUME_UP),
    VOLUME_DOWN("Media volume down", "Android media", MediaMappingAction.VOLUME_DOWN),
    MUTE("Mute or unmute media", "Android media", MediaMappingAction.MUTE),
    NEXT_TARGET("Switch target", "OpenBridge"),
    NEXT_PROFILE("Next named profile", "OpenBridge"),
    PHOTO_MODE("Select Photo mode", "Camera", usesActiveCamera = true),
    VIDEO_MODE("Select Video mode", "Camera", usesActiveCamera = true);

    val canPinPhonePlayer get() = media != null && media != MediaMappingAction.RESUME_LAST && media != MediaMappingAction.LIKE_TRACK
}

internal const val PHONE_PLAYER_REASSIGN = "reassign"

/** Merges the Android key and hat representations and fences held input at a cutover. */
internal class GamepadPressGate {
    enum class Channel { KEY, HAT }
    private data class Press(
        val held: MutableSet<Channel> = mutableSetOf(),
        var interceptKey: Boolean? = null,
        var blocked: Boolean = false,
        var lastSource: Channel? = null,
        var lastPress: Long = 0,
    )
    private val presses = mutableMapOf<Pair<String, PadButton>, Press>()

    fun loseWindowFocus() {
        // A key-up may go to another window. Android supplies a new downTime for a new press,
        // so keyboard and gamepad keys can rearm without seeing the old release.
        for (press in presses.values) {
            press.held.remove(Channel.KEY)
            press.interceptKey = null
        }
    }

    fun interceptKey(device: String, button: PadButton, down: Boolean, fresh: Boolean, intercept: () -> Boolean): Boolean {
        val press = presses.getOrPut(device to button, ::Press)
        if (down && fresh && press.interceptKey == null) press.interceptKey = intercept()
        val consumed = press.interceptKey == true
        if (!down) press.interceptKey = null
        return consumed
    }

    fun cutover(device: String? = null) {
        for ((key, press) in presses) {
            if (device == null || key.first == device) {
                press.blocked = press.held.isNotEmpty()
                press.lastSource = null
            }
        }
    }

    fun update(device: String, button: PadButton, source: Channel, down: Boolean, time: Long, fresh: Boolean): Boolean {
        val press = presses.getOrPut(device to button, ::Press)
        if (!down) {
            press.held.remove(source)
            if (press.held.isEmpty()) press.blocked = false
            return false
        }
        val alreadyHeld = press.held.isNotEmpty()
        if (!press.held.add(source)) return false
        if (!fresh) press.blocked = true
        if (alreadyHeld || press.blocked) return false
        if (press.lastSource != null && press.lastSource != source && time - press.lastPress in 0L..55L) return false
        press.lastSource = source
        press.lastPress = time
        return true
    }
}
