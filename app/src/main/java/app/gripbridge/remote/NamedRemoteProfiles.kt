package app.gripbridge.remote

import android.content.SharedPreferences
import app.gripbridge.core.MappingAction
import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.CasioCnctAction
import app.gripbridge.core.PadAction
import app.gripbridge.core.RemoteProfile
import app.gripbridge.core.RoutineOrder
import app.gripbridge.core.TakeMacro
import app.gripbridge.core.assignableRemoteKeys
import app.gripbridge.interop.Action
import app.gripbridge.interop.ControllerAssignmentSlot
import app.gripbridge.interop.DeviceAssignments
import app.gripbridge.interop.DeviceDirectory
import app.gripbridge.interop.DeviceId
import app.gripbridge.interop.PortableDeviceAssignments
import app.gripbridge.interop.Profile
import app.gripbridge.interop.ProfileCatalog
import app.gripbridge.interop.Trigger

internal class NamedRemoteProfiles(
    registry: SharedPreferences,
    private val defaults: SharedPreferences,
    private val openSettings: (String) -> SharedPreferences,
) {
    enum class Template(val title: String, val description: String) {
        MOTOVLOG("MotoVlog", "Camera recording and ride highlights"),
        MEDIA("Media", "Phone playback and volume"),
        STUDIO("Studio", "Camera and OBS take routines"),
    }

    private val catalog = ProfileCatalog(ProfileCatalogPreferences(registry))
    val profiles get() = catalog.profiles
    val active get() = catalog.active
    val next get() = catalog.next

    private var currentSettings = settingsFor(active.id)
    val settings get() = currentSettings

    fun computerSelections(): Map<String, String> = buildMap {
        for (profile in profiles.filterNot { it == active } + active) {
            val settings = settingsFor(profile.id)
            val address = settings.getString("desktop_target", null) ?: continue
            val name = settings.getString("desktop_target_name", null) ?: "Saved computer"
            put(address, name)
        }
    }

    fun settingsFor(id: String) = if (id.isEmpty()) defaults else openSettings(id)

    fun nameError(name: String, exceptId: String? = null) = catalog.nameError(name, exceptId)

    fun assignment(trigger: Trigger): List<Action> {
        val current = settings
        val key = DeviceAssignments.storedKey(trigger, current::contains)
        val value = try { current.getString(key, null) } catch (_: ClassCastException) { null }
        return DeviceAssignments.decode(value)
    }

    fun storedAssignments() = DeviceAssignments.stored(settings.all)

    fun countAssignmentsUsing(device: DeviceId): Int = profiles.sumOf { profile ->
        DeviceAssignments.stored(settingsFor(profile.id).all).count { (_, assignment) ->
            assignment.trigger.device == device || assignment.actions.any { it.device == device }
        }
    }

    private var pendingValue: String? = null
    private var pendingAssignments = emptyList<PortableDeviceAssignments.Binding>()
    val importedAssignments: List<PortableDeviceAssignments.Binding>
        get() {
            val value = settings.getString(PortableDeviceAssignments.FIELD, null)
            if (value != pendingValue) {
                pendingAssignments = PortableDeviceAssignments.decode(value)
                pendingValue = value
            }
            return pendingAssignments
        }

    fun saveAssignment(trigger: Trigger, actions: List<Action>, pending: List<PortableDeviceAssignments.Binding>?) {
        settings.edit().remove(DeviceAssignments.legacyKey(trigger))
            .putString(DeviceAssignments.key(trigger), actions.takeIf { it.isNotEmpty() }?.let(DeviceAssignments::encode))
            .apply {
                if (pending != null) putString(PortableDeviceAssignments.FIELD,
                    pending.takeIf { it.isNotEmpty() }?.let(PortableDeviceAssignments::encode))
            }.apply()
    }

    fun createCopy(name: String): Boolean {
        val values = settings.all
        val keys = PortableRemoteProfile.settingKeys(values) + setOf("desktop_target", "desktop_target_name") +
            ControllerAssignmentSlot.overrides(values).flatMap { it.keys }
        val assignments = DeviceAssignments.stored(values).associate { (_, assignment) ->
            DeviceAssignments.key(assignment.trigger) to DeviceAssignments.encode(assignment.actions)
        }
        return create(name, values.filterKeys(keys::contains) + assignments)
    }

    fun createBlank(name: String): Boolean = create(name, blankSettings)

    fun createTemplate(name: String, template: Template): Boolean = create(name, blankSettings + when (template) {
        Template.MOTOVLOG -> mapOf(
            "remote_profile" to RemoteProfile.CAMERA.name,
            "MOVIE" to MappingAction.START_RECORDING.name,
            "C1" to MappingAction.STOP_RECORDING.name,
            "extended" to true,
            "casio_cnct_action" to CasioCnctAction.RIDE_HIGHLIGHT.name,
            "gamepad_SOUTH" to PadAction.START_RECORDING.name,
            "gamepad_EAST" to PadAction.STOP_RECORDING.name,
            "gamepad_WEST" to PadAction.RIDE_HIGHLIGHT.name,
        )
        Template.MEDIA -> mapOf(
            "remote_profile" to RemoteProfile.ANDROID_MEDIA.name,
            "media_MOVIE" to MediaMappingAction.PLAY_PAUSE.name,
            "media_C1" to MediaMappingAction.NEXT_TRACK.name,
            "media_AF_ON" to MediaMappingAction.PREVIOUS_TRACK.name,
            "media_TELE" to MediaMappingAction.VOLUME_UP.name,
            "media_WIDE" to MediaMappingAction.VOLUME_DOWN.name,
            "casio_cnct_action" to CasioCnctAction.PHONE_PLAY_PAUSE.name,
            "gamepad_SOUTH" to PadAction.PLAY_PAUSE.name,
            "gamepad_L1" to PadAction.VOLUME_DOWN.name,
            "gamepad_R1" to PadAction.VOLUME_UP.name,
        )
        Template.STUDIO -> buildMap<String, Any> {
            put("remote_profile", RemoteProfile.COMBINED.name)
            put("take_sony_MOVIE", TakeMacro.START.name)
            put("take_sony_C1", TakeMacro.STOP.name)
            put("casio_cnct_action", CasioCnctAction.START_TAKE.name)
            put("gamepad_SOUTH", PadAction.START_TAKE.name)
            put("gamepad_EAST", PadAction.STOP_TAKE.name)
            for (take in TakeMacro.entries) {
                val prefix = "take_${take.name}"
                put("${prefix}_camera_enabled", true)
                put("${prefix}_obs_recording", true)
                put("${prefix}_order", if (take.recording) RoutineOrder.CAMERA_FIRST.name else RoutineOrder.OBS_FIRST.name)
            }
            put("take_STOP_obs_continue", true)
        }
    })

    private fun create(name: String, values: Map<String, *>): Boolean {
        val profile = save(name, values, makeActive = true) ?: return false
        currentSettings = settingsFor(profile.id)
        return true
    }

    fun renameActive(name: String): Boolean = catalog.renameActive(name)

    fun exportActive(devices: DeviceDirectory): ByteArray {
        val values = settings.all
        val pending = PortableDeviceAssignments.decode(values[PortableDeviceAssignments.FIELD] as? String)
        val bindings = pending + PortableDeviceAssignments.capture(values, devices)
        return PortableRemoteProfile.encode(active.name,
            values + (PortableDeviceAssignments.FIELD to PortableDeviceAssignments.encode(bindings)), devices)
    }

    fun importProfile(document: PortableRemoteProfile.Document): Profile? =
        save(catalog.importedName(document.name), document.settings, makeActive = false)

    private fun save(name: String, values: Map<String, *>, makeActive: Boolean): Profile? =
        catalog.create(name, makeActive, saveSettings = { id ->
            val draft = settingsFor(id).edit()
            for ((key, value) in values) {
                when (value) {
                    is String -> draft.putString(key, value)
                    is Boolean -> draft.putBoolean(key, value)
                    is Int -> draft.putInt(key, value)
                }
            }
            draft.commit()
        }, discardSettings = { id -> settingsFor(id).edit().clear().apply() })

    fun select(profile: Profile): Boolean {
        if (!catalog.select(profile.id)) return false
        currentSettings = settingsFor(profile.id)
        return true
    }

    companion object {
        private val blankSettings = buildMap<String, Any> {
            for (key in assignableRemoteKeys) {
                put(key.name, MappingAction.UNASSIGNED.name)
                put("media_${key.name}", MediaMappingAction.UNASSIGNED.name)
                put("desktop_${key.name}", MediaMappingAction.UNASSIGNED.name)
            }
            put("casio_short_capture", false)
            for (take in TakeMacro.entries) put("take_${take.name}_camera_enabled", false)
        }
    }
}
