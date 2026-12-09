package app.gripbridge.remote

import app.gripbridge.interop.RoutineStepPolicy
import android.content.SharedPreferences
import app.gripbridge.core.TakeMacro
import app.gripbridge.core.RoutineRef
import app.gripbridge.core.RoutineStepKind
import app.gripbridge.core.assignableRemoteKeys
import app.gripbridge.interop.Action
import app.gripbridge.interop.ActionCapability
import app.gripbridge.interop.ActionId
import app.gripbridge.interop.AdapterId
import app.gripbridge.interop.ControlId
import app.gripbridge.interop.Device
import app.gripbridge.interop.DeviceAssignments
import app.gripbridge.interop.DeviceCapabilities
import app.gripbridge.interop.Profile
import app.gripbridge.interop.DeviceDirectory
import app.gripbridge.interop.DeviceId
import app.gripbridge.interop.DeviceRef
import app.gripbridge.interop.Gesture
import app.gripbridge.interop.PortableDeviceAssignments
import app.gripbridge.interop.RoutinePlan
import app.gripbridge.interop.RoutineActionDescription
import app.gripbridge.interop.RoutineStep
import app.gripbridge.interop.Trigger
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class NamedRemoteProfilesTest {
    private val noDevices = DeviceDirectory(emptyMap())

    @Test fun routineCopyKeepsLocalBindingsAndPortableExportKeepsOnlyReassignmentSteps() {
        val key = "take_START_${RoutinePlan.FIELD}"
        val action = RoutineStep.DeviceAction(Action(DeviceId("private-local-device"), ActionId("private-local-action")),
            RoutineStepPolicy(11, continueOnFailure = true))
        val steps = listOf(action, RoutineStep.BuiltIn("CAMERA"))
        val stored = checkNotNull(RoutinePlan.encode(steps))
        val defaults = preferences()
        defaults.edit().putString(key, stored).putBoolean("take_START_camera_enabled", true).commit()
        val copies = mutableMapOf<String, SharedPreferences>()
        val profiles = NamedRemoteProfiles(preferences(), defaults) { id -> copies.getOrPut(id, ::preferences) }

        assertTrue(profiles.createCopy("Routine copy"))
        assertEquals(stored, profiles.settings.getString(key, null))
        val exported = profiles.exportActive(noDevices)
        val text = exported.decodeToString()
        assertTrue(text.contains("format=opengrip-profile-22"))
        assertFalse(text.contains("private-local-device"))
        assertFalse(text.contains("private-local-action"))
        val imported = checkNotNull(profiles.importProfile(PortableRemoteProfile.decode(exported.inputStream())))
        assertTrue(profiles.select(imported))
        assertEquals(true, profiles.settings.all["take_START_camera_enabled"])
        assertEquals(listOf(action.copy(action = null), RoutineStep.BuiltIn("CAMERA")),
            RoutinePlan.read(profiles.settings.getString(key, null), RoutineStepKind.slots))
    }

    @Test fun exportedRoutineKeepsActionDescriptionsAndPoliciesWithoutBindingImportedSteps() {
        val cameraRef = DeviceRef(AdapterId("camera-test"), "local-camera-key")
        val deviceId = DeviceId("local-camera-id")
        val photo = ActionId("local-camera-photo-action")
        val stop = ActionId("local-camera-stop-action")
        val camera = Device(deviceId, cameraRef.adapter, "Helmet camera 02:00:00:00:00:01",
            DeviceCapabilities(actions = listOf(ActionCapability(photo, "Take photo"), ActionCapability(stop, "Stop recording"))))
        val directory = DeviceDirectory(mapOf(cameraRef to camera))
        val first = RoutineStep.DeviceAction(Action(deviceId, photo), RoutineStepPolicy(11, continueOnFailure = true))
        val second = RoutineStep.DeviceAction(Action(deviceId, stop), RoutineStepPolicy(17))
        val phone = RoutineStep.BuiltIn("PHONE")
        val routineId = "1c124fa3-b178-4d74-aed3-ef338bd8454f"
        val prefix = "take_$routineId"
        val planKey = "${prefix}_${RoutinePlan.FIELD}"
        val defaults = preferences()
        defaults.edit().putString(RoutineRef.LIST_KEY, routineId).putString("${prefix}_name", "Camera take")
            .putString("${prefix}_phone_action", "PLAY_PAUSE")
            .putString(planKey, RoutinePlan.encode(listOf(first, phone, second))).commit()
        val copies = mutableMapOf<String, SharedPreferences>()
        val profiles = NamedRemoteProfiles(preferences(), defaults) { id -> copies.getOrPut(id, ::preferences) }

        val exported = profiles.exportActive(directory)
        val text = exported.decodeToString()
        assertTrue(text.contains("format=opengrip-profile-25"))
        for (secret in listOf(cameraRef.localId, deviceId.value, photo.value, stop.value, "02:00:00:00:00:01")) {
            assertFalse(text.contains(secret))
        }
        val document = PortableRemoteProfile.decode(exported.inputStream())
        val imported = checkNotNull(profiles.importProfile(document))
        assertTrue(profiles.select(imported))
        val deviceLabel = "Helmet camera Bluetooth device"
        val expected = listOf(first.copy(action = null, original = RoutineActionDescription(deviceLabel, "Take photo")),
            phone, second.copy(action = null, original = RoutineActionDescription(deviceLabel, "Stop recording")))
        val importedPlan = profiles.settings.getString(planKey, null)
        assertEquals(expected, RoutinePlan.read(importedPlan, RoutineStepKind.slots))
        val reexported = PortableRemoteProfile.decode(profiles.exportActive(noDevices).inputStream())
        assertEquals(importedPlan, reexported.settings[planKey])
    }

    @Test fun interchangeableHoldsRoundTripAndRemovePrivateShortcutValues() {
        val settings = mapOf(
            "casio_cnct_action" to "NEXT_PROFILE",
            "casio_find_hold_action" to "START_TIMER",
            "casio_find_routine" to "30",
            "casio_holds_swapped" to true,
        )
        val encoded = PortableRemoteProfile.encode("Watch", settings)
        assertTrue(encoded.decodeToString().contains("opengrip-profile-20"))
        assertEquals(settings, PortableRemoteProfile.decode(encoded.inputStream()).settings)

        val privateSettings = settings + mapOf(
            "casio_find_hold_action" to "CALL_CONTACT",
            "casio_find_routine" to "+12025550123",
            "casio_find_action" to "NEXT_TARGET",
        )
        val redacted = PortableRemoteProfile.encode("Watch", privateSettings)
        assertFalse(redacted.decodeToString().contains("12025550123"))
        assertEquals(settings - "casio_find_routine" + ("casio_find_hold_action" to "CALL_CONTACT"),
            PortableRemoteProfile.decode(redacted.inputStream()).settings)
    }

    @Test fun sharedRoutineAcrossTwoRemotesTransfersWithItsPolicy() {
        val settings = mapOf("share_routines_across_remotes" to true,
            "casio_cnct_action" to "RUN_ROUTINE", "casio_cnct_value" to "START",
            "gamepad_SOUTH" to "RUN_ROUTINE", "gamepad_SOUTH_routine" to "START")
        val encoded = PortableRemoteProfile.encode("Shared take", settings)
        assertTrue(encoded.decodeToString().contains("format=opengrip-profile-19"))
        assertEquals(settings, PortableRemoteProfile.decode(encoded.inputStream()).settings)
    }

    @Test fun phoneButtonsTransferAsSeparateFallbackMappings() {
        val encoded = PortableRemoteProfile.encode("Phone fallback", mapOf(
            "gamepad_PHONE_1" to "RUN_ROUTINE", "gamepad_PHONE_1_routine" to "START",
            "gamepad_SOUTH" to "RUN_ROUTINE", "gamepad_SOUTH_routine" to "START",
            "gamepad_PHONE_2" to "TAKE_PHOTO", "gamepad_PHONE_2_camera_target" to "insta360-x4:fixture",
        ))
        assertTrue(encoded.decodeToString().contains("format=opengrip-profile-18"))
        val decoded = PortableRemoteProfile.decode(encoded.inputStream()).settings
        assertEquals("START", decoded["gamepad_PHONE_1_routine"])
        assertEquals("START", decoded["gamepad_SOUTH_routine"])
        assertEquals("reassign", decoded["gamepad_PHONE_2_camera_target"])
    }

    @Test fun cameraModeRoutineTransfersWithoutTheLocalCameraIdentity() {
        val id = "01234567-89ab-cdef-0123-456789abcdef"
        val prefix = "take_$id"
        val settings = mapOf("take_custom_ids" to id, "${prefix}_name" to "Video mode",
            "${prefix}_camera_enabled" to true, "${prefix}_camera_mode" to "VIDEO",
            "${prefix}_camera_photo" to true, "${prefix}_camera_target" to "insta360-x4:fixture")
        val encoded = PortableRemoteProfile.encode("Camera modes", settings)
        assertTrue(encoded.decodeToString().contains("format=opengrip-profile-16"))
        assertFalse(encoded.decodeToString().contains("insta360-x4:fixture"))
        val decoded = PortableRemoteProfile.decode(encoded.inputStream()).settings
        assertEquals("VIDEO", decoded["${prefix}_camera_mode"])
        assertEquals("reassign", decoded["${prefix}_camera_target"])
        assertFalse("${prefix}_camera_photo" in decoded)
    }

    @Test fun sharedFindActionAndHoldSwapTransferWithoutTheLocalApp() {
        val settings = mapOf("casio_find_action" to "ROUTINE", "casio_find_routine" to "START",
            "casio_holds_swapped" to true, "take_START_phone_control" to "OPEN_APP",
            "take_START_shortcut_app" to "example.private.app", "take_START_phone_control_timeout" to 4)
        val encoded = PortableRemoteProfile.encode("Phone shortcuts", settings)
        assertTrue(encoded.decodeToString().contains("format=opengrip-profile-15"))
        assertFalse(encoded.decodeToString().contains("example.private.app"))
        val decoded = PortableRemoteProfile.decode(encoded.inputStream()).settings
        assertEquals(settings - "take_START_shortcut_app", decoded)

        val invalid = PortableRemoteProfile.encode("Phone shortcuts", settings + ("casio_find_routine" to "missing"))
        assertFalse("casio_find_action" in PortableRemoteProfile.decode(invalid.inputStream()).settings)
    }

    @Test fun routineShortcutExportKeepsClockValuesAndRedactsPhoneDestinations() {
        val settings = mapOf(
            "take_START_phone_control" to "SET_ALARM", "take_START_phone_shortcut_value" to "435",
            "take_STOP_phone_control" to "OPEN_WEBSITE", "take_STOP_phone_shortcut_value" to "https://private.example/path",
        )
        val encoded = PortableRemoteProfile.encode("Phone shortcuts", settings)
        assertTrue(encoded.decodeToString().contains("format=opengrip-profile-24"))
        assertFalse(encoded.decodeToString().contains("private.example"))
        assertEquals(settings - "take_STOP_phone_shortcut_value", PortableRemoteProfile.decode(encoded.inputStream()).settings)

        val invalid = settings + ("take_START_phone_shortcut_value" to "1500")
        val restored = PortableRemoteProfile.decode(PortableRemoteProfile.encode("Alarm", invalid).inputStream()).settings
        assertEquals("SET_ALARM", restored["take_START_phone_control"])
        assertFalse("take_START_phone_shortcut_value" in restored)
    }

    @Test fun gripBankCameraPinsStaySeparateAndRequireReassignmentOnImport() {
        val zoom = "grip_bank_ZOOM_camera_target"
        val focus = "grip_bank_FOCUS_camera_target"
        val defaults = preferences()
        defaults.edit().putBoolean("whole_grip_routing", true)
            .putString(zoom, "02:00:00:00:00:41").putString(focus, "sony-wifi:DIRECT-fixture").commit()
        val named = mutableMapOf<String, SharedPreferences>()
        val profiles = NamedRemoteProfiles(preferences(), defaults) { id -> named.getOrPut(id, ::preferences) }

        assertTrue(profiles.createCopy("Two cameras"))
        assertEquals("02:00:00:00:00:41", profiles.settings.all[zoom])
        assertEquals("sony-wifi:DIRECT-fixture", profiles.settings.all[focus])
        val bytes = profiles.exportActive(noDevices)
        assertFalse(bytes.decodeToString().contains("DIRECT-fixture"))
        assertFalse(bytes.decodeToString().contains("02:00:00:00:00:41"))
        assertTrue(bytes.decodeToString().contains("format=opengrip-profile-6"))
        val imported = checkNotNull(profiles.importProfile(PortableRemoteProfile.decode(bytes.inputStream())))
        assertTrue(profiles.select(imported))
        assertEquals("reassign", profiles.settings.all[zoom])
        assertEquals("reassign", profiles.settings.all[focus])
    }

    @Test fun gripCameraPinStaysLocalAndImportRequiresReassignment() {
        val target = "sony-wifi:DIRECT-fixture:ILCE-7M3"
        val key = "sony_camera_target_MOVIE"
        val defaults = preferences()
        defaults.edit().putString("MOVIE", "CAPTURE_PHOTO").putString(key, target).commit()
        val named = mutableMapOf<String, SharedPreferences>()
        val profiles = NamedRemoteProfiles(preferences(), defaults) { id -> named.getOrPut(id, ::preferences) }

        assertTrue(profiles.createCopy("Copied grip assignment"))
        assertEquals(target, profiles.settings.all[key])
        val bytes = profiles.exportActive(noDevices)
        assertFalse(bytes.decodeToString().contains("DIRECT-fixture"))
        assertTrue(bytes.decodeToString().contains("format=opengrip-profile-5"))
        val imported = checkNotNull(profiles.importProfile(PortableRemoteProfile.decode(bytes.inputStream())))
        assertTrue(profiles.select(imported))
        assertEquals("CAPTURE_PHOTO", profiles.settings.all["MOVIE"])
        assertEquals("reassign", profiles.settings.all[key])
    }

    @Test fun threeInputsCanShareOneRideActionThroughProfileTransfer() {
        val defaults = preferences()
        val mappings = mapOf(
            "sony_ride_marker" to "C1",
            "casio_short_action" to "RIDE_HIGHLIGHT",
            "gamepad_SOUTH" to "RIDE_HIGHLIGHT",
        )
        defaults.edit().apply {
            mappings.forEach { (key, value) -> putString(key, value) }
            putString("trusted", "synthetic-grip")
            putString("casio_watch", "synthetic-watch")
            putString("ride_id", "synthetic-ride")
        }.commit()
        val named = mutableMapOf<String, SharedPreferences>()
        val profiles = NamedRemoteProfiles(preferences(), defaults) { name -> named.getOrPut(name, ::preferences) }
        val exported = PortableRemoteProfile.decode(profiles.exportActive(noDevices).inputStream())
        assertEquals(mappings, exported.settings)
        assertTrue(profiles.select(checkNotNull(profiles.importProfile(exported))))
        assertEquals(mappings, profiles.settings.all)
    }

    @Test fun nextProfileWrapsInPickerOrderAndRequiresAnAlternative() {
        val named = mutableMapOf<String, SharedPreferences>()
        val profiles = NamedRemoteProfiles(preferences(), preferences()) { id -> named.getOrPut(id, ::preferences) }
        assertNull(profiles.next)
        assertTrue(profiles.createBlank("Studio"))
        assertTrue(profiles.createBlank("Media"))
        assertEquals("Studio", profiles.next?.name)
        assertTrue(profiles.select(checkNotNull(profiles.next)))
        assertEquals("Default", profiles.next?.name)
    }

    @Test fun templatesCreateIndependentEditableProfilesWithoutDeviceIdentities() {
        val defaults = preferences()
        defaults.edit().putString("MOVIE", "TAKE_PHOTO").putString("desktop_target", "private-computer")
            .putString("casio_watch", "private-watch").commit()
        val named = mutableMapOf<String, SharedPreferences>()
        val profiles = NamedRemoteProfiles(preferences(), defaults) { id -> named.getOrPut(id, ::preferences) }

        assertTrue(profiles.createTemplate("Ride", NamedRemoteProfiles.Template.MOTOVLOG))
        assertEquals("START_RECORDING", profiles.settings.all["MOVIE"])
        assertEquals("RIDE_HIGHLIGHT", profiles.settings.all["casio_cnct_action"])
        profiles.settings.edit().putString("MOVIE", "UNASSIGNED").commit()
        assertTrue(profiles.createTemplate("Another ride", NamedRemoteProfiles.Template.MOTOVLOG))
        assertEquals("START_RECORDING", profiles.settings.all["MOVIE"])

        assertTrue(profiles.createTemplate("Playback", NamedRemoteProfiles.Template.MEDIA))
        assertEquals("ANDROID_MEDIA", profiles.settings.all["remote_profile"])
        assertEquals("VOLUME_UP", profiles.settings.all["media_TELE"])
        assertFalse(profiles.settings.all.containsKey("media_target"))

        assertTrue(profiles.createTemplate("Takes", NamedRemoteProfiles.Template.STUDIO))
        val studio = PortableRemoteProfile.decode(profiles.exportActive(noDevices).inputStream()).settings
        assertEquals("COMBINED", studio["remote_profile"])
        assertEquals("START", studio["take_sony_MOVIE"])
        assertEquals("STOP", studio["take_sony_C1"])
        assertEquals(true, studio["take_START_obs_recording"])
        assertEquals("OBS_FIRST", studio["take_STOP_order"])
        assertFalse(studio.keys.any { it in setOf("desktop_target", "casio_watch", "obs_address") })
        assertEquals("TAKE_PHOTO", defaults.all["MOVIE"])
    }

    @Test fun customRoutineAndAssignmentsSurviveDuplicateAndPortableTransfer() {
        val defaults = preferences()
        val id = "1644179c-6934-4aeb-9000-930b212e1b39"
        defaults.edit()
            .putString("take_custom_ids", id)
            .putString("take_${id}_name", "Road notes")
            .putBoolean("take_${id}_ride_highlight", true)
            .putBoolean("take_${id}_recording", false)
            .putString("take_sony_MOVIE", id)
            .putString("take_sony_ANDROID_MEDIA_MOVIE", id)
            .putString("grip_bank_ZOOM_routine_MOVIE", id)
            .putString("grip_bank_FOCUS_routine_MOVIE", "STOP")
            .putString("grip_bank_FOCUS_routine_AF_ON", "missing")
            .putString("take_sony_DESKTOP_MEDIA_C1", "missing")
            .putString("gamepad_SOUTH", "RUN_ROUTINE").putString("gamepad_SOUTH_routine", id)
            .putString("gamepad_WEST", "VOLUME_UP").putString("gamepad_WEST_media_target", "FOLLOW_TARGET")
            .putString("gamepad_EAST", "RUN_ROUTINE").putString("gamepad_EAST_routine", "missing")
            .putString("casio_cnct_action", "RUN_ROUTINE").putString("casio_cnct_value", id)
            .putString("casio_short_action", "ROUTINE").putString("casio_short_routine", id)
            .putString("casio_find_action", "NEXT_PROFILE")
            .putString(GadgetbridgeGesture.SINGLE.preferenceKey, id)
            .putString(GadgetbridgeGesture.DOUBLE.preferenceKey, "missing")
            .putString("gadgetbridge_action", "PRIVATE")
            .putString("take_${id}_ride_id", "PRIVATE")
            .commit()
        val named = mutableMapOf<String, SharedPreferences>()
        val profiles = NamedRemoteProfiles(preferences(), defaults) { name -> named.getOrPut(name, ::preferences) }
        assertTrue(profiles.createCopy("Duplicated"))
        assertEquals("Road notes", profiles.settings.all["take_${id}_name"])
        assertEquals(id, profiles.settings.all[GadgetbridgeGesture.SINGLE.preferenceKey])
        val bytes = profiles.exportActive(noDevices)
        assertFalse(bytes.decodeToString().contains("PRIVATE"))
        assertTrue(bytes.decodeToString().contains("format=opengrip-profile-10"))
        val imported = checkNotNull(profiles.importProfile(PortableRemoteProfile.decode(bytes.inputStream())))
        assertTrue(profiles.select(imported))
        val settings = profiles.settings.all
        assertEquals(id, settings["take_sony_MOVIE"])
        assertEquals(id, settings["take_sony_ANDROID_MEDIA_MOVIE"])
        assertEquals(id, settings["grip_bank_ZOOM_routine_MOVIE"])
        assertEquals("STOP", settings["grip_bank_FOCUS_routine_MOVIE"])
        assertFalse(settings.containsKey("grip_bank_FOCUS_routine_AF_ON"))
        assertFalse(settings.containsKey("take_sony_DESKTOP_MEDIA_C1"))
        assertEquals(id, settings["gamepad_SOUTH_routine"])
        assertEquals(id, settings["casio_cnct_value"])
        assertEquals("ROUTINE", settings["casio_short_action"])
        assertEquals(id, settings["casio_short_routine"])
        assertEquals("NEXT_PROFILE", settings["casio_find_action"])
        assertEquals(id, settings[GadgetbridgeGesture.SINGLE.preferenceKey])
        assertFalse(GadgetbridgeGesture.DOUBLE.preferenceKey in settings)
        assertEquals("VOLUME_UP", settings["gamepad_WEST"])
        assertEquals("FOLLOW_TARGET", settings["gamepad_WEST_media_target"])
        assertEquals(false, settings["take_${id}_recording"])
        assertFalse(settings.containsKey("gamepad_EAST"))
    }

    @Test fun portablePhotoRoutineKeepsTheActionAndAllThreeInputAssignments() {
        val id = "1644179c-6934-4aeb-9000-930b212e1b39"
        val photo = "take_${id}_camera_photo"
        val settings = mapOf(
            "take_custom_ids" to id,
            "take_${id}_name" to "Take a photo",
            "take_${id}_camera_enabled" to true,
            photo to true,
            "take_${id}_camera_target" to "02:00:00:00:00:31",
            "take_sony_CAMERA_MOVIE" to id,
            "casio_short_action" to "ROUTINE",
            "casio_short_routine" to id,
            "gamepad_SOUTH" to "RUN_ROUTINE",
            "gamepad_SOUTH_routine" to id,
        )
        val bytes = PortableRemoteProfile.encode("Still photos", settings)
        assertTrue(bytes.decodeToString().contains("format=opengrip-profile-11"))
        val exported = PortableRemoteProfile.decode(bytes.inputStream()).settings
        assertEquals(true, exported[photo])
        assertEquals("reassign", exported["take_${id}_camera_target"])
        assertEquals(id, exported["take_sony_CAMERA_MOVIE"])
        assertEquals(id, exported["casio_short_routine"])
        assertEquals(id, exported["gamepad_SOUTH_routine"])
        val disabled = PortableRemoteProfile.encode("Still photos", settings + ("take_${id}_camera_enabled" to false))
        assertFalse(photo in PortableRemoteProfile.decode(disabled.inputStream()).settings)
    }

    @Test fun pinnedGamepadCameraCopiesLocallyAndRequiresReassignmentAfterImport() {
        val address = "02:00:00:00:00:31"
        val key = "gamepad_SOUTH_camera_target"
        val defaults = preferences()
        defaults.edit().putString("gamepad_SOUTH", "SHUTTER").putString(key, address).commit()
        val named = mutableMapOf<String, SharedPreferences>()
        val profiles = NamedRemoteProfiles(preferences(), defaults) { id -> named.getOrPut(id, ::preferences) }

        assertTrue(profiles.createCopy("Copied camera"))
        assertEquals(address, profiles.settings.all[key])
        val bytes = profiles.exportActive(noDevices)
        assertFalse(bytes.decodeToString().contains(address))
        assertTrue(bytes.decodeToString().contains("format=opengrip-profile-2"))

        val imported = checkNotNull(profiles.importProfile(PortableRemoteProfile.decode(bytes.inputStream())))
        assertTrue(profiles.select(imported))
        assertEquals("SHUTTER", profiles.settings.all["gamepad_SOUTH"])
        assertEquals("reassign", profiles.settings.all[key])
        assertFalse(profiles.settings.all.values.contains(address))
    }

    @Test fun legacySonyShutterExportsAsExplicitPhotoWithoutCameraIdentity() {
        val target = "sony-wifi:DIRECT-fixture:ILCE-7M3"
        val key = "gamepad_L1_camera_target"
        val bytes = PortableRemoteProfile.encode("Sony photo", mapOf("gamepad_L1" to "SHUTTER", key to target))
        assertFalse(bytes.decodeToString().contains("DIRECT-fixture"))
        val profile = PortableRemoteProfile.decode(bytes.inputStream())
        assertEquals("TAKE_PHOTO", profile.settings["gamepad_L1"])
        assertEquals("reassign", profile.settings[key])
    }

    @Test fun casioCameraPinRetainsTheActionButRequiresReassignmentOnImport() {
        val target = "sony-wifi:DIRECT-fixture:ILCE-7M3"
        val key = "casio_short_camera_target"
        val bytes = PortableRemoteProfile.encode("Watch camera", mapOf("casio_short_action" to "TAKE_PHOTO", key to target))
        assertFalse(bytes.decodeToString().contains("DIRECT-fixture"))
        assertTrue(bytes.decodeToString().contains("format=opengrip-profile-2"))
        val profile = PortableRemoteProfile.decode(bytes.inputStream())
        assertEquals("TAKE_PHOTO", profile.settings["casio_short_action"])
        assertEquals("reassign", profile.settings[key])
        val media = PortableRemoteProfile.encode("Watch media", mapOf("casio_short_action" to "PHONE_PLAY_PAUSE", key to target))
        assertFalse(key in PortableRemoteProfile.decode(media.inputStream()).settings)
    }

    @Test fun cnctCameraPinExportsAsReassignmentWhileLegacyCnctFollowsActiveCamera() {
        val target = "sony-wifi:DIRECT-fixture:ILCE-7M3"
        val key = "casio_cnct_camera_target"
        val settings = mapOf("casio_cnct_action" to "CAMERA_PHOTO", key to target)
        val bytes = PortableRemoteProfile.encode("CNCT camera", settings)
        assertFalse(bytes.decodeToString().contains("DIRECT-fixture"))
        assertTrue(bytes.decodeToString().contains("format=opengrip-profile-7"))
        val restored = PortableRemoteProfile.decode(bytes.inputStream()).settings
        assertEquals("CAMERA_PHOTO", restored["casio_cnct_action"])
        assertEquals("reassign", restored[key])

        for (other in listOf(settings - key, settings + ("casio_cnct_action" to "PHONE_PLAY_PAUSE"))) {
            val portable = PortableRemoteProfile.encode("Legacy or phone", other)
            assertFalse(key in PortableRemoteProfile.decode(portable.inputStream()).settings)
        }
    }

    @Test fun routinePlayerPinIsRedactedAndDroppedForResumeLast() {
        val key = "take_START_phone_player"
        val action = "take_START_phone_action"
        val settings = mapOf(action to "PREVIOUS_TRACK", key to "com.example.privateplayer")
        val output = PortableRemoteProfile.encode("Routine player", settings)
        assertFalse(output.decodeToString().contains("com.example.privateplayer"))
        assertTrue(output.decodeToString().contains("format=opengrip-profile-9"))
        val decoded = PortableRemoteProfile.decode(output.inputStream()).settings
        assertEquals("reassign", decoded[key])
        assertEquals("PREVIOUS_TRACK", decoded[action])
        val resume = PortableRemoteProfile.encode("Last player", settings + (action to "RESUME_LAST"))
        assertFalse(key in PortableRemoteProfile.decode(resume.inputStream()).settings)
    }

    @Test fun obsRoutineTransferRequiresExplicitLocalAssignmentEvenFromAnOlderFile() {
        val recording = "take_START_obs_recording"
        val needsAssignment = "take_START_obs_needs_assignment"
        val settings = mapOf(recording to true, needsAssignment to false, "take_START_obs_timeout" to 9,
            "obs_host" to "192.168.1.50", "obs_password" to "private-secret")
        val bytes = PortableRemoteProfile.encode("Studio", settings)
        val text = bytes.decodeToString()
        assertTrue(text.contains("format=opengrip-profile-12"))
        assertFalse(text.contains("192.168.1.50"))
        assertFalse(text.contains("private-secret"))
        val expected = mapOf(recording to true, needsAssignment to true, "take_START_obs_timeout" to 9)
        assertEquals(expected, PortableRemoteProfile.decode(bytes.inputStream()).settings)

        val legacy = "format=opengrip-profile-1\nname=Studio\n$recording=true\ntake_START_obs_timeout=9"
        assertEquals(expected, PortableRemoteProfile.decode(legacy.byteInputStream()).settings)
    }

    @Test fun aWakeOnlyRoutineRequiresObsAssignmentOnlyWhenItWaitsForObs() {
        val settings = mapOf("take_START_wake_enabled" to true, "take_START_wake_wait_obs" to true,
            "take_START_wake_target" to "private-target", "obs_password" to "private-secret")
        val export = PortableRemoteProfile.encode("Wake", settings)
        assertFalse(export.decodeToString().contains("private"))
        val restored = PortableRemoteProfile.decode(export.inputStream()).settings
        assertEquals(true, restored["take_START_obs_needs_assignment"])
        assertEquals(true, restored["take_START_wake_wait_obs"])

        val noWait = PortableRemoteProfile.encode("Wake", settings + ("take_START_wake_wait_obs" to false))
        assertFalse("take_START_obs_needs_assignment" in PortableRemoteProfile.decode(noWait.inputStream()).settings)
    }

    @Test fun exportedAndLegacyMicrophoneRoutinesNeedLocalReceiverAssignment() {
        val recording = "take_START_mic_preset"
        val serial = "take_START_mic_receiver_serial"
        val marker = "take_START_mic_needs_assignment"
        val settings = mapOf(recording to "CLIPPING_OFF", serial to "private-serial")
        val bytes = PortableRemoteProfile.encode("Microphone", settings)
        val expected = mapOf(recording to "CLIPPING_OFF", marker to true)
        assertTrue(bytes.decodeToString().contains("format=opengrip-profile-14"))
        assertFalse(bytes.decodeToString().contains("private-serial"))
        assertEquals(expected, PortableRemoteProfile.decode(bytes.inputStream()).settings)

        val legacy = "format=opengrip-profile-1\nname=Microphone\n$recording=CLIPPING_OFF\n$serial=private-serial"
        assertEquals(expected, PortableRemoteProfile.decode(legacy.byteInputStream()).settings)
    }

    @Test fun controllerPlayerPinRequiresReassignmentAndCannotChangeFollowOrResumeSemantics() {
        val key = "gamepad_SOUTH_phone_player"
        val settings = mapOf("gamepad_SOUTH" to "PREVIOUS_TRACK", key to "com.example.privateplayer")
        val bytes = PortableRemoteProfile.encode("Phone mapping", settings)
        assertFalse(bytes.decodeToString().contains("com.example.privateplayer"))
        assertTrue(bytes.decodeToString().contains("format=opengrip-profile-8"))
        val restored = PortableRemoteProfile.decode(bytes.inputStream()).settings
        assertEquals("reassign", restored[key])
        assertEquals("PREVIOUS_TRACK", restored["gamepad_SOUTH"])
        for (other in listOf(settings + ("gamepad_SOUTH_media_target" to "FOLLOW_TARGET"),
            settings + ("gamepad_SOUTH_media_target" to "COMPUTER"), settings + ("gamepad_SOUTH" to "RESUME_LAST"))) {
            assertFalse(key in PortableRemoteProfile.decode(PortableRemoteProfile.encode("Other output", other).inputStream()).settings)
        }
    }

    @Test fun keyboardMappingsRoundTripAlongsideGamepadMappings() {
        val settings = mapOf("gamepad_KEY_F1" to "PLAY_PAUSE",
            "gamepad_KEY_F1_media_target" to "COMPUTER", "gamepad_SOUTH" to "TAKE_PHOTO",
            "gamepad_BUTTON_12" to "RIDE_HIGHLIGHT", "gamepad_KEY_VOLUME_UP" to "VOLUME_UP")
        val bytes = PortableRemoteProfile.encode("Mixed inputs", settings)
        val profile = PortableRemoteProfile.decode(bytes.inputStream())
        assertEquals(settings, profile.settings)
    }

    @Test fun directPhonePlaybackCommandsTravelWithProfilesWhilePrivatePlayerPinsNeedReassignment() {
        val mappings = mapOf("gamepad_KEY_F1" to "PLAY", "gamepad_KEY_F2" to "PAUSE",
            "gamepad_LEFT" to "SEEK_BACK", "gamepad_RIGHT" to "SEEK_FORWARD")
        val playerKey = "gamepad_KEY_F1_phone_player"
        val bytes = PortableRemoteProfile.encode("Playback controls", mappings + (playerKey to "com.example.privateplayer"))
        assertFalse(bytes.decodeToString().contains("com.example.privateplayer"))
        assertEquals(mappings + (playerKey to "reassign"),
            PortableRemoteProfile.decode(bytes.inputStream()).settings)
    }

    @Test fun blankProfileStaysUnassignedAfterExportAndImport() {
        val defaults = preferences()
        defaults.edit().putString("MOVIE", "START_RECORDING").putString("casio_watch", "paired").commit()
        val named = mutableMapOf<String, SharedPreferences>()
        val store = NamedRemoteProfiles(preferences(), defaults) { id -> named.getOrPut(id, ::preferences) }
        assertTrue(store.createBlank("Blank"))
        val document = PortableRemoteProfile.decode(store.exportActive(noDevices).inputStream())
        val imported = checkNotNull(store.importProfile(document))
        assertTrue(store.select(imported))
        val settings = store.settings.all
        for (key in assignableRemoteKeys) {
            assertEquals("UNASSIGNED", settings[key.name])
            assertEquals("UNASSIGNED", settings["media_${key.name}"])
            assertEquals("UNASSIGNED", settings["desktop_${key.name}"])
        }
        assertEquals(false, settings["casio_short_capture"])
        assertFalse(settings.containsKey("casio_watch"))
        for (take in TakeMacro.entries) assertEquals(false, settings["take_${take.name}_camera_enabled"])
        assertEquals("START_RECORDING", defaults.all["MOVIE"])
    }

    @Test fun renamingPreservesTheProfileIdAndItsSettings() {
        val defaults = preferences()
        val registry = preferences()
        val named = mutableMapOf<String, SharedPreferences>()
        fun profiles() = NamedRemoteProfiles(registry, defaults) { id -> named.getOrPut(id, ::preferences) }
        val store = profiles()
        assertTrue(store.renameActive("Original"))
        assertEquals("", store.active.id)
        assertSame(defaults, store.settings)
        assertTrue(store.createCopy("Studio"))
        val id = store.active.id
        val settings = store.settings
        assertFalse(store.renameActive("original"))
        assertTrue(store.renameActive("STUDIO"))
        assertTrue(store.renameActive("Desk"))
        assertSame(settings, store.settings)
        val restarted = profiles()
        assertEquals(Profile(id, "Desk"), restarted.active)
        assertEquals(listOf("Original", "Desk"), restarted.profiles.map { it.name })
    }

    @Test fun failedSelectionRestoresTheStoredIndexAndKeepsTheActiveSettings() {
        var failNextCommit = false
        val registry = preferences { (!failNextCommit).also { failNextCommit = false } }
        val defaults = preferences()
        val named = mutableMapOf<String, SharedPreferences>()
        fun open() = NamedRemoteProfiles(registry, defaults) { id -> named.getOrPut(id, ::preferences) }
        val store = open()
        val original = store.active
        assertTrue(store.createBlank("Desk"))
        val desk = store.active
        assertTrue(store.renameActive("Studio"))
        val renamed = store.active
        assertTrue(store.select(original))
        val before = registry.all

        failNextCommit = true
        assertFalse(store.select(renamed))
        assertEquals(before, registry.all)
        assertSame(defaults, store.settings)
        assertEquals(original, open().active)

        assertTrue(store.select(desk))
        assertEquals(renamed, store.active)
        assertEquals(renamed, open().active)
    }

    @Test fun failedProfileCreationDiscardsTheNewSettingsAndIndexEntry() {
        for (failSettings in listOf(false, true)) {
            val registry = preferences { failSettings }
            val defaults = preferences()
            defaults.edit().putString("MOVIE", "START_RECORDING").commit()
            val named = mutableMapOf<String, SharedPreferences>()
            val store = NamedRemoteProfiles(registry, defaults) { id -> named.getOrPut(id) { preferences { !failSettings } } }

            assertFalse(store.createCopy("Studio"))
            assertEquals(listOf(Profile("", "Default")), store.profiles)
            assertTrue(registry.all.isEmpty())
            assertTrue(named.values.single().all.isEmpty())
            assertEquals("START_RECORDING", store.settings.getString("MOVIE", null))
        }
    }

    @Test fun anOfflineLegacyAssignmentIsCopiedAsCurrentAndSurvivesPortableExport() {
        val trigger = Trigger(DeviceId("offline-control-id"), ControlId("button"), Gesture.ACTIVATE)
        val action = Action(DeviceId("offline-output-id"), ActionId("media.pause"))
        val defaults = preferences()
        val oldKey = DeviceAssignments.legacyKey(trigger)
        val newKey = DeviceAssignments.key(trigger)
        val encoded = DeviceAssignments.encode(listOf(action))
        defaults.edit().putString(oldKey, encoded).commit()
        val named = mutableMapOf<String, SharedPreferences>()
        val store = NamedRemoteProfiles(preferences(), defaults) { id -> named.getOrPut(id, ::preferences) }

        assertEquals(listOf(action), store.assignment(trigger))
        assertTrue(store.createCopy("Offline copy"))
        assertEquals(encoded, defaults.getString(oldKey, null))
        assertEquals(encoded, store.settings.getString(newKey, null))
        assertFalse(store.settings.contains(oldKey))
        assertEquals(listOf(action), store.assignment(trigger))

        val exported = store.exportActive(noDevices)
        assertFalse(exported.decodeToString().contains("offline-"))
        val document = PortableRemoteProfile.decode(exported.inputStream())
        val imported = checkNotNull(store.importProfile(document))
        assertTrue(store.select(imported))
        assertTrue(store.assignment(trigger).isEmpty())
        val binding = store.importedAssignments.single()
        assertEquals(trigger.control, binding.control)
        assertEquals(action.id, binding.actions.single().action)
    }

    @Test fun removalImpactCountsInputsAndOutputsAcrossProfilesWithoutCountingLegacyDuplicates() {
        val defaults = preferences()
        val named = mutableMapOf<String, SharedPreferences>()
        val store = NamedRemoteProfiles(preferences(), defaults) { id -> named.getOrPut(id, ::preferences) }
        val target = DeviceId("saved-device")
        val peer = DeviceId("other-device")
        val trigger = Trigger(target, ControlId("button_one"), Gesture.ACTIVATE)
        val action = Action(peer, ActionId("output"))
        store.saveAssignment(trigger, listOf(action), pending = null)
        defaults.edit().putString(DeviceAssignments.legacyKey(trigger), DeviceAssignments.encode(listOf(action))).commit()

        assertTrue(store.createBlank("Another profile"))
        val active = store.active
        store.saveAssignment(trigger.copy(device = peer), listOf(Action(target, ActionId("output"))), pending = null)

        assertEquals(2, store.countAssignmentsUsing(target))
        assertEquals(2, store.countAssignmentsUsing(peer))
        assertEquals(0, store.countAssignmentsUsing(DeviceId("unrelated")))
        assertEquals(active, store.active)
    }

    @Test fun defaultKeepsExistingSettingsAndNamedCopiesStayIndependentAcrossRestart() {
        val default = preferences()
        val registry = preferences()
        val named = mutableMapOf<String, SharedPreferences>()
        fun profiles() = NamedRemoteProfiles(registry, default) { id -> named.getOrPut(id, ::preferences) }

        default.edit().putString("media_MOVIE", "PAUSE").putString("casio_cnct_action", "OPEN_APP")
            .putString("casio_watch", "bonded watch").putBoolean("combined_photo", true).commit()
        val store = profiles()
        val defaultProfile = store.active
        assertEquals("Default", defaultProfile.name)
        assertSame(default, store.settings)

        assertTrue(store.createCopy("Studio"))
        val studio = store.active
        assertEquals("Studio", studio.name)
        assertEquals("PAUSE", store.settings.all["media_MOVIE"])
        assertEquals("OPEN_APP", store.settings.all["casio_cnct_action"])
        assertEquals(true, store.settings.all["combined_photo"])
        assertFalse(store.settings.all.containsKey("casio_watch"))
        assertFalse(store.createCopy("studio"))
        store.settings.edit().putString("media_MOVIE", "PLAY").commit()

        assertTrue(store.select(defaultProfile))
        assertEquals("PAUSE", store.settings.all["media_MOVIE"])
        assertEquals("bonded watch", default.all["casio_watch"])
        assertTrue(store.select(studio))
        val restarted = profiles()
        assertEquals(studio, restarted.active)
        assertEquals("PLAY", restarted.settings.all["media_MOVIE"])
    }

    @Test fun portableProfilePreservesMappingsWithoutTransferringPrivateSettingsOrSelectingIt() {
        val registry = preferences()
        val defaults = preferences()
        val named = mutableMapOf<String, SharedPreferences>()
        val profiles = NamedRemoteProfiles(registry, defaults) { id -> named.getOrPut(id, ::preferences) }
        defaults.edit().putString("MOVIE", "START_RECORDING")
            .putBoolean("combined_photo", true).putInt("take_START_camera_timeout", 5)
            .putBoolean("take_START_ride_highlight", true).putInt("take_START_ride_timeout", 3)
            .putString("take_START_order", "RIDE_FIRST").putString("ride_id", "PRIVATE_RIDE")
            .putString("take_START_steps", "RIDE,OBS,PHONE,CAMERA")
            .putString("take_STOP_steps", "RIDE,RIDE,PHONE,CAMERA")
            .putString("desktop_target", "PRIVATE_ADDRESS").putString("desktop_target_name", "PRIVATE_NAME")
            .putString("obs_password", "PRIVATE_PASSWORD").putString("casio_watch", "PRIVATE_WATCH")
            .putBoolean("take_START_tasker_enabled", true).putString("take_START_tasker_task", "PRIVATE_TASK")
            .putBoolean("take_START_wake_enabled", true).putString("take_START_wake_target", "PRIVATE_WAKE_TARGET")
            .putString("take_START_camera_target", "PRIVATE_CAMERA_ADDRESS")
            .putString("casio_cnct_action", "OPEN_WEBSITE").putString("casio_cnct_value", "https://example.com/PRIVATE_TOKEN")
            .commit()
        val file = profiles.exportActive(noDevices)
        assertFalse(file.decodeToString().contains("PRIVATE"))
        assertTrue(file.decodeToString().contains("format=opengrip-profile-21"))
        val imported = checkNotNull(profiles.importProfile(PortableRemoteProfile.decode(file.inputStream())))
        assertEquals("Default (2)", imported.name)
        assertEquals("Default", profiles.active.name)
        assertTrue(profiles.select(imported))
        assertEquals(mapOf("MOVIE" to "START_RECORDING", "combined_photo" to true,
            "take_START_camera_timeout" to 5, "take_START_ride_highlight" to true,
            "take_START_ride_timeout" to 3, "take_START_order" to "RIDE_FIRST",
            "take_START_tasker_enabled" to true,
            "take_START_wake_enabled" to true,
            "take_START_camera_target" to "reassign",
            "casio_cnct_action" to "OPEN_WEBSITE",
            PortableRemoteProfile.DESKTOP_REASSIGN to true,
            "take_START_steps" to "RIDE,OBS,PHONE,CAMERA"), profiles.settings.all)
    }

    @Test fun privateCasioDestinationsAreExcludedBothWaysWhileTheActionSurvives() {
        val actions = mapOf("OPEN_DIALER" to "+12025550123", "CALL_CONTACT" to "+12025550123",
            "SOS_TEXT" to "+12025550123", "OPEN_WEBSITE" to "https://example.com/PRIVATE_TOKEN")
        for (slot in app.gripbridge.core.CasioHoldSlot.entries) {
            for ((action, privateValue) in actions) {
                val settings = mapOf("MOVIE" to "START_RECORDING", slot.actionKey to action)
                val exported = PortableRemoteProfile.encode("Studio", settings + (slot.valueKey to privateValue))
                val text = exported.decodeToString()
                assertTrue(text.contains("format=opengrip-profile-21"))
                assertFalse(text.contains("12025550123"))
                assertFalse(text.contains("PRIVATE_TOKEN"))
                assertEquals(settings, PortableRemoteProfile.decode(exported.inputStream()).settings)
                val input = """
                    format=opengrip-profile-20
                    name=Studio
                    ${slot.actionKey}=$action
                    ${slot.valueKey}=$privateValue
                    MOVIE=START_RECORDING
                """.trimIndent()
                assertEquals(settings, PortableRemoteProfile.decode(input.byteInputStream()).settings)
            }
        }
    }

    @Test fun malformedProfileValuesCannotChangeSettingTypesOrAddPrivateFields() {
        val file = """
            format=opengrip-profile-1
            name=Studio
            zoom_threshold=999
            combined_photo=invalid
            desktop_MOVIE=SEEK_BACK
            desktop_target=private address
            casio_cnct_action=START_TIMER
            casio_cnct_value= 60
            media_MOVIE=PAUSE
            take_START_desktop_action=PLAY
            take_STOP_desktop_action=VOLUME_DOWN
        """.trimIndent()
        val document = PortableRemoteProfile.decode(file.byteInputStream())
        assertEquals(mapOf("casio_cnct_action" to "START_TIMER", "casio_cnct_value" to "60",
            "media_MOVIE" to "PAUSE", "take_STOP_desktop_action" to "VOLUME_DOWN"), document.settings)
        assertThrows(IllegalArgumentException::class.java) {
            PortableRemoteProfile.decode(file.replace("profile-1", "profile-unknown").byteInputStream())
        }
        assertThrows(IllegalArgumentException::class.java) {
            PortableRemoteProfile.decode(ByteArray(32 * 1024 + 1).inputStream())
        }
    }

    private fun preferences(): SharedPreferences = preferences { true }

    private fun preferences(commitSucceeds: () -> Boolean): SharedPreferences {
        val values = mutableMapOf<String, Any>()
        return proxy(SharedPreferences::class.java) { method, arguments ->
            when (method) {
                "getAll" -> values.toMap()
                "getString" -> values[arguments[0] as String] ?: arguments[1]
                "contains" -> values.containsKey(arguments[0] as String)
                "edit" -> {
                    val pending = mutableMapOf<String, Any?>()
                    var clear = false
                    fun applyChanges() {
                        if (clear) values.clear()
                        for ((key, value) in pending) {
                            if (value == null) values.remove(key) else values[key] = value
                        }
                    }
                    proxy(SharedPreferences.Editor::class.java) { edit, args ->
                        when (edit) {
                            "putString", "putBoolean", "putInt" -> pending[args[0] as String] = args[1]
                            "remove" -> pending[args[0] as String] = null
                            "clear" -> clear = true
                            "apply" -> applyChanges()
                            "commit" -> {
                                applyChanges()
                                commitSucceeds()
                            }
                            else -> error("Unexpected editor method $edit")
                        }
                    }
                }
                else -> error("Unexpected preferences method $method")
            }
        }
    }

    private fun <T> proxy(type: Class<T>, invoke: (String, Array<out Any?>) -> Any?): T =
        type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { self, method, args ->
            val value = invoke(method.name, args ?: emptyArray())
            if (method.returnType.isInstance(self)) self else value
        })!!
}
