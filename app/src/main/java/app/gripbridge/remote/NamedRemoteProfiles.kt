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
import app.gripbridge.interop.ControllerAssignmentSlot
import app.gripbridge.interop.DeviceAssignments
import java.util.UUID

internal class NamedRemoteProfiles(
    private val registry: SharedPreferences,
    private val defaults: SharedPreferences,
    private val openSettings: (String) -> SharedPreferences,
) {
    data class Profile(val id: String, val name: String)
    enum class Template(val title: String, val description: String) {
        MOTOVLOG("MotoVlog", "Camera recording and ride highlights"),
        MEDIA("Media", "Phone playback and volume"),
        STUDIO("Studio", "Camera and OBS take routines"),
    }

    private val defaultProfile get() = Profile("", registry.getString(DEFAULT_NAME, "Default") ?: "Default")
    val profiles: List<Profile>
        get() = listOf(defaultProfile) + registry.all.mapNotNull { (key, value) ->
            if (key.startsWith(NAME_PREFIX) && value is String) Profile(key.removePrefix(NAME_PREFIX), value)
            else null
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

    var active: Profile = profiles.firstOrNull { it.id == registry.getString(ACTIVE, "") } ?: defaultProfile
        private set

    val next: Profile?
        get() {
            val choices = profiles
            if (choices.size < 2) return null
            return choices[(choices.indexOfFirst { it.id == active.id } + 1) % choices.size]
        }

    private var currentSettings = settingsFor(active)
    val settings get() = currentSettings

    fun computerSelections(): Map<String, String> = buildMap {
        for (profile in profiles.filterNot { it == active } + active) {
            val settings = settingsFor(profile)
            val address = settings.getString("desktop_target", null) ?: continue
            val name = settings.getString("desktop_target_name", null) ?: "Saved computer"
            put(address, name)
        }
    }

    private fun settingsFor(profile: Profile) = if (profile.id.isEmpty()) defaults else openSettings(profile.id)

    fun nameError(name: String, exceptId: String? = null): String? = when {
        !PortableRemoteProfile.validName(name) -> "Enter a name of 1 to 40 characters."
        profiles.any { it.id != exceptId && it.name.equals(name, ignoreCase = true) } -> "A profile already uses this name."
        else -> null
    }

    fun createCopy(name: String): Boolean {
        val values = settings.all
        val keys = PortableRemoteProfile.settingKeys(values) + setOf("desktop_target", "desktop_target_name") +
            ControllerAssignmentSlot.overrides(values).flatMap { it.keys } + DeviceAssignments.localKeys(values)
        return create(name, values.filterKeys(keys::contains))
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
        if (nameError(name) != null) return false
        val profile = save(name, values, makeActive = true) ?: return false
        active = profile
        currentSettings = settingsFor(profile)
        return true
    }

    fun renameActive(name: String): Boolean {
        if (nameError(name, active.id) != null) return false
        if (name == active.name) return true
        val key = if (active.id.isEmpty()) DEFAULT_NAME else NAME_PREFIX + active.id
        val previous = registry.getString(key, null)
        if (!registry.edit().putString(key, name).commit()) {
            registry.edit().apply {
                if (previous == null) remove(key) else putString(key, previous)
            }.apply()
            return false
        }
        active = active.copy(name = name)
        return true
    }

    fun exportActive(): ByteArray = PortableRemoteProfile.encode(active.name, settings.all)

    fun importProfile(document: PortableRemoteProfile.Document): Profile? {
        val names = profiles.map { it.name }
        var name = document.name
        var copyNumber = 2
        while (names.any { it.equals(name, ignoreCase = true) }) {
            val suffix = " (${copyNumber++})"
            name = document.name.take(40 - suffix.length).trimEnd() + suffix
        }
        return save(name, document.settings, makeActive = false)
    }

    private fun save(name: String, values: Map<String, *>, makeActive: Boolean): Profile? {
        val profile = Profile(UUID.randomUUID().toString(), name)
        val storage = settingsFor(profile)
        val draft = storage.edit()
        for ((key, value) in values) {
            when (value) {
                is String -> draft.putString(key, value)
                is Boolean -> draft.putBoolean(key, value)
                is Int -> draft.putInt(key, value)
            }
        }
        if (!draft.commit()) return null
        val index = registry.edit().putString(NAME_PREFIX + profile.id, name)
        if (makeActive) index.putString(ACTIVE, profile.id)
        if (!index.commit()) {
            // A failed commit can still update the in-memory SharedPreferences.
            val cleanup = registry.edit().remove(NAME_PREFIX + profile.id)
            if (makeActive) cleanup.putString(ACTIVE, active.id)
            cleanup.apply()
            storage.edit().clear().apply()
            return null
        }
        return profile
    }

    fun select(profile: Profile): Boolean {
        if (profile !in profiles) return false
        if (!registry.edit().putString(ACTIVE, profile.id).commit()) return false
        active = profile
        currentSettings = settingsFor(profile)
        return true
    }

    companion object {
        private const val NAME_PREFIX = "profile_name_"
        private const val ACTIVE = "active_profile"
        private const val DEFAULT_NAME = "default_profile_name"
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
