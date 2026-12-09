package app.gripbridge.remote

import app.gripbridge.sony.withSonyPhotoMapping
import app.gripbridge.insta360.X4Preset

import app.gripbridge.core.CasioCnctAction
import app.gripbridge.core.CasioFindAction
import app.gripbridge.core.CasioHoldSlot
import app.gripbridge.core.CasioShortAction
import app.gripbridge.core.CnctCommand
import app.gripbridge.core.MappingAction
import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.PadAction
import app.gripbridge.core.PadMediaTarget
import app.gripbridge.core.PadButton
import app.gripbridge.core.PHONE_PLAYER_REASSIGN
import app.gripbridge.core.RemoteProfile
import app.gripbridge.core.RockerAction
import app.gripbridge.core.RockerMode
import app.gripbridge.core.RockerTarget
import app.gripbridge.core.ShootingMode
import app.gripbridge.core.ShutterAccess
import app.gripbridge.core.TakeMacro
import app.gripbridge.core.RoutineCondition
import app.gripbridge.core.RoutineOrder
import app.gripbridge.core.RoutineStepKind
import app.gripbridge.core.RoutineMicPreset
import app.gripbridge.core.PhoneControl
import app.gripbridge.core.PhoneShortcut
import app.gripbridge.core.RoutineRef
import app.gripbridge.core.assignableRemoteKeys
import app.gripbridge.core.cameraMapping
import app.gripbridge.core.cameraTargetKey
import app.gripbridge.core.sonyRoutineKey
import app.gripbridge.core.bankRoutineButtons
import app.gripbridge.core.bankRoutineKey
import app.gripbridge.core.rideMarkerKeys
import app.gripbridge.interop.DeviceDirectory
import app.gripbridge.interop.RoutinePlan
import app.gripbridge.interop.PortableDeviceAssignments
import app.gripbridge.interop.Profile
import java.io.InputStream
import java.io.StringWriter
import java.util.Properties

internal object PortableRemoteProfile {
    data class Document(val name: String, val settings: Map<String, Any>)

    private const val MAX_BYTES = 32 * 1024
    private const val MAX_DEVICE_PROFILE_BYTES = 256 * 1024
    private const val VERSION = "opengrip-profile-1"
    private const val PINNED_CAMERA_VERSION = "opengrip-profile-2"
    private const val ROUTINE_CAMERA_VERSION = "opengrip-profile-3"
    private const val ROUTINE_DESKTOP_VERSION = "opengrip-profile-4"
    private const val GRIP_CAMERA_VERSION = "opengrip-profile-5"
    private const val BANK_CAMERA_VERSION = "opengrip-profile-6"
    private const val CNCT_CAMERA_VERSION = "opengrip-profile-7"
    private const val CONTROLLER_PLAYER_VERSION = "opengrip-profile-8"
    private const val ROUTINE_PLAYER_VERSION = "opengrip-profile-9"
    private const val GADGETBRIDGE_ROUTINE_VERSION = "opengrip-profile-10"
    private const val ROUTINE_PHOTO_VERSION = "opengrip-profile-11"
    private const val ROUTINE_OBS_VERSION = "opengrip-profile-12"
    private const val DESKTOP_REASSIGN_VERSION = "opengrip-profile-13"
    private const val MIC_REASSIGN_VERSION = "opengrip-profile-14"
    private const val SHARED_ACTION_VERSION = "opengrip-profile-15"
    private const val CAMERA_MODE_VERSION = "opengrip-profile-16"
    private const val X4_PRESET_VERSION = "opengrip-profile-17"
    private const val PHONE_BUTTON_VERSION = "opengrip-profile-18"
    private const val ROUTINE_SHARING_VERSION = "opengrip-profile-19"
    private const val CASIO_HOLD_VERSION = "opengrip-profile-20"
    private const val LOCAL_CASIO_DESTINATION_VERSION = "opengrip-profile-21"
    private const val DEVICE_ROUTINE_VERSION = "opengrip-profile-22"
    private const val DEVICE_ASSIGNMENT_VERSION = "opengrip-profile-23"
    private const val PHONE_SHORTCUT_VERSION = "opengrip-profile-24"
    private const val ROUTINE_DESCRIPTION_VERSION = "opengrip-profile-25"
    const val DESKTOP_REASSIGN = "desktop_target_needs_assignment"

    private val legacyPhoneControls = setOf(PhoneControl.FLASHLIGHT_ON, PhoneControl.FLASHLIGHT_OFF,
        PhoneControl.DND_ON, PhoneControl.DND_OFF, PhoneControl.OPEN_APP).mapTo(mutableSetOf(), PhoneControl::name)

    private val fields = buildMap<String, (String) -> Any?> {
        fun choices(key: String, options: List<Enum<*>>) {
            val allowed = options.map { it.name }.toSet()
            put(key) { it.takeIf(allowed::contains) }
        }

        fun flag(key: String) { put(key, String::toBooleanStrictOrNull) }
        fun number(key: String, range: IntRange) {
            put(key) { it.toIntOrNull()?.takeIf(range::contains) }
        }

        choices("remote_profile", RemoteProfile.entries)
        put(PortableDeviceAssignments.FIELD) { value ->
            PortableDeviceAssignments.decode(value).takeIf { it.isNotEmpty() }?.let(PortableDeviceAssignments::encode)
        }
        choices("shutter_access", ShutterAccess.entries)
        flag(DESKTOP_REASSIGN)
        choices("sony_ride_marker", rideMarkerKeys)
        flag("share_rocker_playback")
        flag("share_routines_across_remotes")
        flag("whole_grip_routing")
        flag("casio_short_capture")
        choices("casio_find_action", CasioFindAction.entries)
        flag("casio_holds_swapped")
        choices("casio_short_action", CasioShortAction.entries)
        put("casio_short_routine") { it }
        put(CasioShortAction.CAMERA_TARGET_KEY) { "reassign" }
        put("media_target", CnctCommand.Shortcut.APP::normalize)
        for (key in listOf("extended", "mode_aware_shutter", "combined_photo", "casio_find_switch")) flag(key)
        number("zoom_threshold", 0..255)
        choices("combined_android", MediaMappingAction.entries)
        choices("combined_desktop", MediaMappingAction.options(forDesktop = true))
        for (slot in CasioHoldSlot.entries) {
            choices(slot.actionKey, CasioCnctAction.entries)
            put(slot.cameraKey) { "reassign" }
            put(slot.valueKey) { it } // Validated against the action below.
        }
        for (key in assignableRemoteKeys) {
            choices(key.name, MappingAction.entries)
            put(key.cameraTargetKey) { "reassign" }
            choices("media_${key.name}", MediaMappingAction.entries)
            choices("desktop_${key.name}", MediaMappingAction.options(forDesktop = true))
        }
        for (mode in RockerMode.entries) {
            val prefix = "combined_rocker_${mode.name}"
            put(mode.cameraTargetKey) { "reassign" }
            choices("${prefix}_target", RockerTarget.entries)
            choices("${prefix}_upper", RockerAction.entries)
            choices("${prefix}_lower", RockerAction.entries)
            put("${prefix}_player", CnctCommand.Shortcut.APP::normalize)
            for (key in assignableRemoteKeys) {
                choices("grip_bank_${mode.name}_media_${key.name}", MediaMappingAction.entries.filter { it != MediaMappingAction.RESUME_LAST })
                choices("grip_bank_${mode.name}_camera_${key.name}", MappingAction.entries)
            }
        }
        for (profile in RemoteProfile.entries) for (key in assignableRemoteKeys) {
            put(sonyRoutineKey(profile, key)) { it }
        }
        for (mode in RockerMode.entries) for (key in bankRoutineButtons) {
            put(bankRoutineKey(mode, key)) { it }
        }
        for (button in PadButton.entries) {
            choices("gamepad_${button.name}", PadAction.entries)
            choices("gamepad_${button.name}_media_target", PadMediaTarget.entries)
            put(button.cameraTargetKey) { "reassign" }
            put(button.phonePlayerKey) { PHONE_PLAYER_REASSIGN }
            put("gamepad_${button.name}_routine") { it }
        }
        put(RoutineRef.LIST_KEY) { it }
        for (gesture in GadgetbridgeGesture.entries) put(gesture.preferenceKey) { it }
        for (take in TakeMacro.entries) {
            val prefix = "take_${take.name}"
            choices("${prefix}_phone_action", MediaMappingAction.entries)
            choices("${prefix}_phone_control", PhoneControl.entries)
            put("${prefix}_${PhoneShortcut.APP_SETTING}") { null }
            put("${prefix}_${PhoneShortcut.VALUE_SETTING}") { null } // Export only timer and alarm values below.
            number("${prefix}_phone_control_timeout", 1..30)
            flag("${prefix}_phone_control_continue")
            put("${prefix}_phone_player") { PHONE_PLAYER_REASSIGN }
            choices("${prefix}_desktop_action", MediaMappingAction.options(forDesktop = true))
            flag("${prefix}_obs_recording")
            flag("${prefix}_obs_needs_assignment")
            flag("${prefix}_camera_enabled")
            flag("${prefix}_camera_photo")
            choices("${prefix}_camera_mode", ShootingMode.entries)
            put("${prefix}_x4_preset") { X4Preset.decode(it)?.encode() }
            put("${prefix}_camera_target") { "reassign" }
            flag("${prefix}_ride_highlight")
            flag("${prefix}_tasker_enabled")
            put("${prefix}_tasker_task") { null } // Copy locally, but require a fresh assignment on import.
            flag("${prefix}_wake_enabled")
            flag("${prefix}_wake_wait_obs")
            put("${prefix}_wake_target") { null } // Hardware addresses stay on this phone.
            flag("${prefix}_recording")
            choices("${prefix}_condition", RoutineCondition.entries)
            choices("${prefix}_mic_preset", RoutineMicPreset.entries)
            flag("${prefix}_mic_needs_assignment")
            put("${prefix}_mic_receiver_serial") { null }
            choices("${prefix}_order", RoutineOrder.entries)
            put("${prefix}_steps") { value -> value.takeIf { RoutineStepKind.parseOrder(it) != null } }
            put("${prefix}_${RoutinePlan.FIELD}") { value -> RoutinePlan.portable(value, RoutineStepKind.slots) }
            put("${prefix}_name") { it.trim().takeIf(::validName) }
            for (step in listOf("camera", "phone", "obs", "ride", "mic", "tasker", "wake", "desktop")) {
                number("${prefix}_${step}_timeout", 1..30)
                flag("${prefix}_${step}_continue")
            }
        }
    }

    private val routineFields = fields.filterKeys { it.startsWith("take_START_") }
        .mapKeys { it.key.removePrefix("take_START_") }

    fun settingKeys(settings: Map<String, *>): Set<String> =
        fields.keys + RoutineRef.customIds(settings[RoutineRef.LIST_KEY] as? String).flatMap { id ->
            routineFields.keys.map { suffix -> "take_${id}_$suffix" }
        }

    fun validName(name: String): Boolean = Profile.acceptsName(name)

    fun encode(name: String, settings: Map<String, *>, devices: DeviceDirectory? = null): ByteArray {
        val valuesToExport = settings.mapValues { (key, value) ->
            val text = value.toString()
            if (devices != null && key.endsWith("_${RoutinePlan.FIELD}")) {
                RoutinePlan.portable(text, RoutineStepKind.slots, devices) ?: text
            } else text
        }.toMutableMap()
        if (!(settings["desktop_target"] as? String).isNullOrBlank()) valuesToExport[DESKTOP_REASSIGN] = "true"
        val portable = sanitize(valuesToExport)
        val hasRoutineDescriptions = hasRoutineDescriptions(portable)
        val hasPin = CasioShortAction.CAMERA_TARGET_KEY in portable || PadButton.entries.any { it.cameraTargetKey in portable }
        val hasGripPin = assignableRemoteKeys.any { it.cameraTargetKey in portable }
        val hasBankPin = RockerMode.entries.any { it.cameraTargetKey in portable }
        val hasRoutinePin = portable.keys.any { it.startsWith("take_") && it.endsWith("_camera_target") }
        val hasRoutineDesktop = portable.any { (key, value) ->
            key.startsWith("take_") && (key.endsWith("_desktop_action") && value != MediaMappingAction.UNASSIGNED.name ||
                key.endsWith("_steps") && "DESKTOP" in value.toString().split(','))
        }
        val values = Properties().apply {
            setProperty("format", when {
                hasRoutineDescriptions -> ROUTINE_DESCRIPTION_VERSION
                portable.any { (key, value) -> key.startsWith("take_") && key.endsWith("_phone_control") &&
                    value.toString() !in legacyPhoneControls } -> PHONE_SHORTCUT_VERSION
                PortableDeviceAssignments.FIELD in portable -> DEVICE_ASSIGNMENT_VERSION
                portable.keys.any { it.endsWith("_${RoutinePlan.FIELD}") } -> DEVICE_ROUTINE_VERSION
                CasioHoldSlot.entries.any { slot ->
                    val command = CasioCnctAction.fromPreference(portable[slot.actionKey] as? String).command
                    (command as? CnctCommand.Shortcut)?.requiresLocalDestination == true
                } -> LOCAL_CASIO_DESTINATION_VERSION
                CasioHoldSlot.FIND.actionKey in portable ||
                    portable[CasioHoldSlot.CNCT.actionKey] in setOf(CasioCnctAction.NEXT_PROFILE.name,
                        CasioCnctAction.NEXT_TARGET.name) -> CASIO_HOLD_VERSION
                portable["share_routines_across_remotes"] == true -> ROUTINE_SHARING_VERSION
                PadButton.phoneButtons.any { button -> "gamepad_${button.name}" in portable } -> PHONE_BUTTON_VERSION
                portable.keys.any { it.endsWith("_x4_preset") } -> X4_PRESET_VERSION
                portable.keys.any { it.endsWith("_camera_mode") } ||
                    PadButton.entries.any { portable["gamepad_${it.name}"] in setOf(PadAction.PHOTO_MODE.name, PadAction.VIDEO_MODE.name) } ||
                    portable["casio_short_action"] in setOf(CasioShortAction.PHOTO_MODE.name, CasioShortAction.VIDEO_MODE.name) -> CAMERA_MODE_VERSION
                "casio_find_routine" in portable || portable["casio_holds_swapped"] == true ||
                    portable.keys.any { it.endsWith("_phone_control") } -> SHARED_ACTION_VERSION
                portable.any { (key, value) -> key.endsWith("_mic_needs_assignment") && value == true } -> MIC_REASSIGN_VERSION
                portable[DESKTOP_REASSIGN] == true -> DESKTOP_REASSIGN_VERSION
                portable.any { (key, value) -> key.endsWith("_obs_needs_assignment") && value == true } -> ROUTINE_OBS_VERSION
                portable.any { (key, value) -> key.endsWith("_camera_photo") && value == true } -> ROUTINE_PHOTO_VERSION
                GadgetbridgeGesture.entries.any { it.preferenceKey in portable } -> GADGETBRIDGE_ROUTINE_VERSION
                portable.keys.any { it.startsWith("take_") && it.endsWith("_phone_player") } -> ROUTINE_PLAYER_VERSION
                PadButton.entries.any { it.phonePlayerKey in portable } -> CONTROLLER_PLAYER_VERSION
                CasioCnctAction.CAMERA_TARGET_KEY in portable -> CNCT_CAMERA_VERSION
                hasBankPin -> BANK_CAMERA_VERSION
                hasGripPin -> GRIP_CAMERA_VERSION
                hasRoutineDesktop -> ROUTINE_DESKTOP_VERSION
                hasRoutinePin -> ROUTINE_CAMERA_VERSION
                hasPin -> PINNED_CAMERA_VERSION
                else -> VERSION
            })
            setProperty("name", name)
            for ((key, value) in portable) {
                setProperty(key, value.toString())
            }
        }
        val maximum = if (hasRoutineDescriptions || PortableDeviceAssignments.FIELD in portable) MAX_DEVICE_PROFILE_BYTES else MAX_BYTES
        return StringWriter().apply { values.store(this, "OpenBridge remote profile") }
            .toString().toByteArray(Charsets.UTF_8)
            .also { require(it.size <= maximum) { "The profile is too large to export." } }
    }

    fun decode(input: InputStream): Document {
        val bytes = ByteArray(MAX_DEVICE_PROFILE_BYTES + 1)
        var size = 0
        while (size < bytes.size) {
            val count = input.read(bytes, size, bytes.size - size)
            if (count < 0) break
            size += count
        }
        require(size <= MAX_DEVICE_PROFILE_BYTES)
        val values = Properties().apply { load(bytes.inputStream(0, size).reader(Charsets.UTF_8)) }
        val format = values.getProperty("format")
        require(format in
            setOf(VERSION, PINNED_CAMERA_VERSION, ROUTINE_CAMERA_VERSION, ROUTINE_DESKTOP_VERSION,
                GRIP_CAMERA_VERSION, BANK_CAMERA_VERSION, CNCT_CAMERA_VERSION, CONTROLLER_PLAYER_VERSION,
                ROUTINE_PLAYER_VERSION, GADGETBRIDGE_ROUTINE_VERSION, ROUTINE_PHOTO_VERSION, ROUTINE_OBS_VERSION,
                DESKTOP_REASSIGN_VERSION, MIC_REASSIGN_VERSION, SHARED_ACTION_VERSION, CAMERA_MODE_VERSION, X4_PRESET_VERSION,
                PHONE_BUTTON_VERSION, ROUTINE_SHARING_VERSION, CASIO_HOLD_VERSION, LOCAL_CASIO_DESTINATION_VERSION,
                DEVICE_ROUTINE_VERSION, DEVICE_ASSIGNMENT_VERSION, PHONE_SHORTCUT_VERSION, ROUTINE_DESCRIPTION_VERSION))
        val supportsDeviceProfiles = format in setOf(DEVICE_ASSIGNMENT_VERSION, PHONE_SHORTCUT_VERSION, ROUTINE_DESCRIPTION_VERSION)
        require(supportsDeviceProfiles || size <= MAX_BYTES)
        require(supportsDeviceProfiles || PortableDeviceAssignments.FIELD !in values)
        val name = values.getProperty("name")?.trim()
        require(name != null && validName(name))
        val settings = sanitize(values.stringPropertyNames().associateWith(values::getProperty))
        require(format == ROUTINE_DESCRIPTION_VERSION || !hasRoutineDescriptions(settings))
        return Document(name, settings)
    }

    private fun hasRoutineDescriptions(settings: Map<String, Any>): Boolean = settings.any { (key, value) ->
        key.endsWith("_${RoutinePlan.FIELD}") && RoutinePlan.hasDescriptions(value as? String)
    }

    private fun sanitize(settings: Map<String, String>): Map<String, Any> = buildMap {
        val custom = RoutineRef.customIds(settings[RoutineRef.LIST_KEY]).filter { id ->
            settings["take_${id}_name"]?.trim()?.let(::validName) == true
        }
        val ids = TakeMacro.entries.map { it.name } + custom
        for ((key, parse) in fields) {
            if (CasioHoldSlot.entries.any { it.valueKey == key } || key == RoutineRef.LIST_KEY) continue
            settings[key]?.let(parse)?.let { put(key, it) }
        }
        if (get(DESKTOP_REASSIGN) != true) remove(DESKTOP_REASSIGN)
        if (custom.isNotEmpty()) put(RoutineRef.LIST_KEY, custom.joinToString(","))
        for (id in custom) for ((suffix, parse) in routineFields) {
            val key = "take_${id}_$suffix"
            settings[key]?.let(parse)?.let { put(key, it) }
        }
        for (id in ids) {
            val shortcut = when (get("take_${id}_phone_control")) {
                PhoneControl.START_TIMER.name -> PhoneShortcut.TIMER
                PhoneControl.SET_ALARM.name -> PhoneShortcut.ALARM
                else -> null
            }
            val shortcutKey = "take_${id}_${PhoneShortcut.VALUE_SETTING}"
            settings[shortcutKey]?.let { shortcut?.normalize(it) }?.let { put(shortcutKey, it) }
            val micAssignment = "take_${id}_mic_needs_assignment"
            if (get("take_${id}_mic_preset") in setOf(RoutineMicPreset.CLIPPING_ON.name, RoutineMicPreset.CLIPPING_OFF.name))
                put(micAssignment, true)
            else remove(micAssignment)
            val obsAssignment = "take_${id}_obs_needs_assignment"
            if (get("take_${id}_obs_recording") == true ||
                (get("take_${id}_wake_enabled") == true && get("take_${id}_wake_wait_obs") == true))
                put(obsAssignment, true)
            else remove(obsAssignment)
            val photo = "take_${id}_camera_photo"
            val mode = "take_${id}_camera_mode"
            val customCamera = id in custom && get("take_${id}_camera_enabled") == true
            val preset = "take_${id}_x4_preset"
            if (!customCamera) remove(preset)
            if (customCamera && preset in settings && preset !in this) put("take_${id}_camera_enabled", false)
            if (preset in this) put("take_${id}_camera_target", "reassign")
            if (!customCamera || preset in settings) remove(mode)
            if (!customCamera || get(photo) != true || mode in this || preset in settings) remove(photo)
            if (get("take_${id}_phone_action") in setOf(null, MediaMappingAction.UNASSIGNED.name,
                    MediaMappingAction.RESUME_LAST.name, MediaMappingAction.LIKE_TRACK.name))
                remove("take_${id}_phone_player")
        }
        if (CasioHoldSlot.FIND.actionKey in settings) {
            remove("casio_find_action")
            remove("casio_find_switch")
        } else if (get("casio_find_action") == CasioFindAction.ROUTINE.name) {
            val routine = settings[CasioHoldSlot.FIND.valueKey]
            if (routine != null && routine in ids) put(CasioHoldSlot.FIND.valueKey, routine)
            else remove("casio_find_action")
        }
        for (gesture in GadgetbridgeGesture.entries) {
            if (get(gesture.preferenceKey) !in ids) remove(gesture.preferenceKey)
        }
        for (button in PadButton.entries) {
            val key = "gamepad_${button.name}"
            val routine = "${key}_routine"
            if (get(key) == PadAction.SHUTTER.name) {
                put(key, PadAction.SHUTTER.withSonyPhotoMapping(settings[button.cameraTargetKey]).name)
            }
            if (get(key) == PadAction.RUN_ROUTINE.name && get(routine) !in ids) remove(key)
            if (get(key) != PadAction.RUN_ROUTINE.name) remove(routine)
            if (PadAction.entries.none { it.usesActiveCamera && it.name == get(key) }) remove(button.cameraTargetKey)
            if (PadAction.entries.none { it.canPinPhonePlayer && it.name == get(key) } ||
                get("${key}_media_target") !in setOf(null, PadMediaTarget.PHONE.name)
            ) remove(button.phonePlayerKey)
        }
        for (profile in RemoteProfile.entries) for (button in assignableRemoteKeys) {
            val key = sonyRoutineKey(profile, button)
            if (get(key) !in ids) remove(key)
        }
        for (button in assignableRemoteKeys) {
            if (get(button.name) == null || get(button.name) == MappingAction.UNASSIGNED.name)
                remove(button.cameraTargetKey)
        }
        for (mode in RockerMode.entries) for (button in bankRoutineButtons) {
            val key = bankRoutineKey(mode, button)
            if (get(key) !in ids) remove(key)
        }
        if (get("casio_short_action") == CasioShortAction.ROUTINE.name) {
            if (get("casio_short_routine") !in ids) {
                put("casio_short_action", CasioShortAction.UNASSIGNED.name)
                put("casio_short_capture", false)
                remove("casio_short_routine")
            }
        } else remove("casio_short_routine")
        val watchAction = CasioShortAction.fromPreference(
            get("casio_short_action") as? String, get("casio_short_capture") as? Boolean ?: true,
        )
        if (watchAction.cameraAction == null) remove(CasioShortAction.CAMERA_TARGET_KEY)
        for (slot in CasioHoldSlot.entries) {
            val action = CasioCnctAction.fromPreference(get(slot.actionKey) as? String)
            val command = action.command
            if (command.cameraMapping == null) remove(slot.cameraKey)
            val raw = settings[slot.valueKey]
            val value = when (command) {
                is CnctCommand.Shortcut -> {
                    if (command.requiresLocalDestination) continue
                    raw?.let(command::normalize)
                }
                CnctCommand.SavedRoutine -> raw?.takeIf { it in ids }
                else -> continue
            }
            if (value != null) put(slot.valueKey, value)
            else if (slot == CasioHoldSlot.CNCT) remove(slot.actionKey)
            else put(slot.actionKey, CasioCnctAction.WATCH_READY.name)
        }
    }
}
