package app.gripbridge.core

import app.gripbridge.insta360.X4Preset
import app.gripbridge.interop.RoutinePlan
import app.gripbridge.interop.RoutineStep
import app.gripbridge.interop.RoutineStepPolicy
import app.gripbridge.remote.WakeOnLanTarget

internal enum class TakeMacro(val label: String, val recording: Boolean) {
    START("Start take", true), STOP("Stop take", false);

    val routine get() = RoutineRef(name, label, recording)
}

internal data class RoutineRef(val id: String, val label: String = "New routine", val recording: Boolean = true) {
    val isCustom get() = customId.matches(id)

    companion object {
        const val LIST_KEY = "take_custom_ids"
        const val MAX_CUSTOM = 12
        private val customId = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        fun customIds(value: String?): List<String> =
            value.orEmpty().split(',').filter(customId::matches).distinct().take(MAX_CUSTOM)
    }
}

internal fun sonyRoutineKey(profile: RemoteProfile, key: SonyKey): String =
    if (profile == RemoteProfile.COMBINED) "take_sony_${key.name}" else "take_sony_${profile.name}_${key.name}"

internal val bankRoutineButtons = listOf(SonyKey.MOVIE, SonyKey.C1, SonyKey.AF_ON, SonyKey.SHUTTER_HALF, SonyKey.SHUTTER_FULL)

internal fun bankRoutineKey(mode: RockerMode, key: SonyKey): String = "grip_bank_${mode.name}_routine_${key.name}"

internal enum class RoutineCondition(val label: String) {
    ALWAYS("Always"), CAMERA_READY("Camera ready"), PLAYER_ACTIVE("Selected player active"),
    RIDE_ACTIVE("Ride active")
}

internal enum class ShootingMode(val label: String) {
    PHOTO("Photo"), VIDEO("Video")
}

internal enum class RoutineStepKind(val label: String) {
    CAMERA("Camera"), PHONE("Android media"), OBS("OBS"), RIDE("Ride highlight"), MIC("USB microphone"),
    TASKER("Tasker"), WAKE("Wake computer"), DESKTOP("Computer media"), PHONE_CONTROL("Phone action");

    companion object {
        val slots = entries.mapTo(mutableSetOf()) { it.name }.toSet()

        fun parseOrder(value: String?): List<RoutineStepKind>? {
            val tokens = value?.split(',') ?: return null
            val order = tokens.map { token -> entries.firstOrNull { it.name == token } ?: return null }
            if (order.toSet().size != order.size) return null
            val hasPhoneControl = PHONE_CONTROL in order
            val missing = entries - order.toSet() - PHONE_CONTROL
            if (missing.isEmpty()) return if (hasPhoneControl) order else order + PHONE_CONTROL
            if (missing !in listOf(listOf(DESKTOP), listOf(WAKE, DESKTOP), listOf(TASKER, WAKE, DESKTOP),
                    listOf(MIC, TASKER, WAKE, DESKTOP))) return null
            val restored = if (WAKE in missing) withWakeBeforeObs(order + missing.takeWhile { it != WAKE }) else order
            return withDesktopAfterPhone(restored).let { if (hasPhoneControl) it else it + PHONE_CONTROL }
        }

        fun withWakeBeforeObs(order: List<RoutineStepKind>): List<RoutineStepKind> =
            order.toMutableList().apply { add(indexOf(OBS), WAKE) }

        fun withDesktopAfterPhone(order: List<RoutineStepKind>): List<RoutineStepKind> =
            order.toMutableList().apply { add(indexOf(PHONE) + 1, DESKTOP) }
    }
}

/** Preset names used in older preferences and exported profile files. */
internal enum class RoutineOrder(vararg steps: RoutineStepKind) {
    CAMERA_FIRST(RoutineStepKind.CAMERA, RoutineStepKind.PHONE, RoutineStepKind.OBS, RoutineStepKind.RIDE),
    PHONE_FIRST(RoutineStepKind.PHONE, RoutineStepKind.CAMERA, RoutineStepKind.OBS, RoutineStepKind.RIDE),
    OBS_FIRST(RoutineStepKind.OBS, RoutineStepKind.CAMERA, RoutineStepKind.PHONE, RoutineStepKind.RIDE),
    RIDE_FIRST(RoutineStepKind.RIDE, RoutineStepKind.CAMERA, RoutineStepKind.PHONE, RoutineStepKind.OBS);

    val steps = RoutineStepKind.withDesktopAfterPhone(
        RoutineStepKind.withWakeBeforeObs(steps.toList() + listOf(RoutineStepKind.MIC, RoutineStepKind.TASKER)),
    ) + RoutineStepKind.PHONE_CONTROL

    companion object {
        fun restore(custom: String?, preset: String?): List<RoutineStepKind> =
            RoutineStepKind.parseOrder(custom) ?: (entries.firstOrNull { it.name == preset } ?: CAMERA_FIRST).steps
    }
}

internal enum class RoutineMicPreset(val label: String, val clippingEnabled: Boolean? = null) {
    NONE("Unassigned"), CLIPPING_ON("Clipping control on", true), CLIPPING_OFF("Clipping control off", false)
}

internal enum class PhoneControl(
    val label: String, val shortcut: PhoneShortcut? = null, val volume: MediaMappingAction? = null,
) {
    FLASHLIGHT_ON("Turn flashlight on"), FLASHLIGHT_OFF("Turn flashlight off"),
    DND_ON("Turn OpenBridge Do Not Disturb on"), DND_OFF("Turn OpenBridge Do Not Disturb off"),
    OPEN_APP("Open app", PhoneShortcut.APP),
    START_TIMER("Start timer", PhoneShortcut.TIMER),
    SET_ALARM("Set alarm", PhoneShortcut.ALARM),
    OPEN_WEBSITE("Open website", PhoneShortcut.WEBSITE),
    OPEN_DIALER("Open dialer", PhoneShortcut.DIAL),
    SHAZAM("Identify with Shazam"),
    VOLUME_UP("Phone media volume up", volume = MediaMappingAction.VOLUME_UP),
    VOLUME_DOWN("Phone media volume down", volume = MediaMappingAction.VOLUME_DOWN),
    VOLUME_MUTE("Mute or unmute phone media", volume = MediaMappingAction.MUTE);
}

internal data class TakeMacroSettings(
    val camera: RoutineStepPolicy = RoutineStepPolicy(7),
    val phoneAction: MediaMappingAction = MediaMappingAction.UNASSIGNED,
    val phone: RoutineStepPolicy = RoutineStepPolicy(2),
    val obsRecording: Boolean = false,
    val obs: RoutineStepPolicy = RoutineStepPolicy(8),
    val name: String? = null,
    val condition: RoutineCondition = RoutineCondition.ALWAYS,
    val order: List<RoutineStepKind> = RoutineOrder.CAMERA_FIRST.steps,
    val cameraEnabled: Boolean = true,
    val rideHighlight: Boolean = false,
    val ride: RoutineStepPolicy = RoutineStepPolicy(3),
    val recording: Boolean = true,
    val micPreset: RoutineMicPreset = RoutineMicPreset.NONE,
    val mic: RoutineStepPolicy = RoutineStepPolicy(8),
    val taskerEnabled: Boolean = false,
    val taskerTask: String? = null,
    val tasker: RoutineStepPolicy = RoutineStepPolicy(3),
    val wakeEnabled: Boolean = false,
    val wakeTarget: WakeOnLanTarget? = null,
    val waitForObs: Boolean = false,
    val wake: RoutineStepPolicy = RoutineStepPolicy(20),
    val cameraTarget: String? = null,
    val desktopAction: MediaMappingAction = MediaMappingAction.UNASSIGNED,
    val desktop: RoutineStepPolicy = RoutineStepPolicy(2),
    val phonePlayer: String? = null,
    val cameraPhoto: Boolean = false,
    val obsNeedsAssignment: Boolean = false,
    val micNeedsAssignment: Boolean = false,
    val micReceiverSerial: String? = null,
    val phoneControl: PhoneControl? = null,
    val phoneShortcutValue: String? = null,
    val phoneControlPolicy: RoutineStepPolicy = RoutineStepPolicy(3),
    val shootingMode: ShootingMode? = null,
    val x4Preset: X4Preset? = null,
    val devicePlan: List<RoutineStep> = emptyList(),
) {
    val usesObs get() = obsRecording || (wakeEnabled && waitForObs)
    init { require(order.size == RoutineStepKind.entries.size && order.toSet().size == order.size) }

    val hasActions get() = devicePlan.any { it is RoutineStep.DeviceAction } || order.any(::includes)
    val usesSelectedPhonePlayer get() = phoneAction.usesSelectedPhonePlayer
    val deviceSteps get() = devicePlan.filterIsInstance<RoutineStep.DeviceAction>()

    fun steps(): List<RoutineStep> = RoutinePlan.merge(devicePlan,
        order.filter(::includes).map { RoutineStep.BuiltIn(it.name) })

    fun withSteps(steps: List<RoutineStep>): TakeMacroSettings {
        val ordered = steps.filterIsInstance<RoutineStep.BuiltIn>().map { RoutineStepKind.valueOf(it.slot) }
        val iterator = ordered.iterator()
        return copy(order = order.map { if (it in ordered) iterator.next() else it },
            devicePlan = steps.takeIf { it.any { step -> step is RoutineStep.DeviceAction } }.orEmpty())
    }

    fun includes(step: RoutineStepKind) = when (step) {
        RoutineStepKind.CAMERA -> cameraEnabled
        RoutineStepKind.PHONE -> phoneAction != MediaMappingAction.UNASSIGNED
        RoutineStepKind.DESKTOP -> desktopAction != MediaMappingAction.UNASSIGNED
        RoutineStepKind.OBS -> obsRecording
        RoutineStepKind.RIDE -> rideHighlight
        RoutineStepKind.MIC -> micPreset != RoutineMicPreset.NONE
        RoutineStepKind.TASKER -> taskerEnabled
        RoutineStepKind.WAKE -> wakeEnabled
        RoutineStepKind.PHONE_CONTROL -> phoneControl != null
    }
}

internal val MediaMappingAction.usesSelectedPhonePlayer
    get() = this != MediaMappingAction.UNASSIGNED && this != MediaMappingAction.RESUME_LAST

internal fun taskerTaskName(value: String): String? =
    value.trim().takeIf { it.length in 1..200 && it.none(Char::isISOControl) }
