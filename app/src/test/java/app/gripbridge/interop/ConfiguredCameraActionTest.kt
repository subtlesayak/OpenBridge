package app.gripbridge.interop

import app.gripbridge.core.ShootingMode
import app.gripbridge.core.TakeMacroSettings
import app.gripbridge.insta360.X4Option
import app.gripbridge.insta360.X4Preset
import com.google.gson.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfiguredCameraActionTest {
    private val first = DeviceRef(LegacyDeviceRegistrations.djiAdapter, "fixture-first")
    private val second = DeviceRef(LegacyDeviceRegistrations.djiAdapter, "fixture-second")
    private val sony = WifiCameraKind.SONY.ref("fixture-sony")
    private val x4 = WifiCameraKind.INSTA360.ref("fixture-x4")
    private val otherX4 = WifiCameraKind.INSTA360.ref("fixture-other-x4")

    private fun camera(ref: DeviceRef, name: String, vararg actions: CameraOperation): Device {
        val capabilities = actions.map {
            ActionCapability(it.action, it.label, requiresConfiguration = it == CameraOperation.PRESET)
        }
        return Device(DeviceId(name), ref.adapter, name, DeviceCapabilities(actions = capabilities))
    }

    private val directory = DeviceDirectory(mapOf(
        first to Device(DeviceId("first"), first.adapter, "First", DjiAssignmentRouting.capabilities),
        second to Device(DeviceId("second"), second.adapter, "Second", DjiAssignmentRouting.capabilities),
        sony to camera(sony, "Sony", CameraOperation.PHOTO, CameraOperation.START, CameraOperation.STOP),
        x4 to camera(x4, "X4", CameraOperation.PHOTO, CameraOperation.PRESET, CameraOperation.PHOTO_MODE),
        otherX4 to camera(otherX4, "Other X4", CameraOperation.PRESET),
    ))

    @Test fun legacyRecordingAndModeResolveToTheSameRegisteredActionsOnTheSelectedCamera() {
        val settings = TakeMacroSettings(recording = false)
        val recording = checkNotNull(ConfiguredCameraAction.resolve(settings, directory, second, 70))
        assertEquals(Action(DeviceId("second"), CameraOperation.STOP.action), recording.action)
        assertTrue(recording.matches(DeviceId("second"), CameraOperation.STOP.action, 70))
        assertFalse(recording.matches(DeviceId("first"), CameraOperation.STOP.action, 70))
        assertFalse(recording.matches(DeviceId("second"), CameraOperation.START.action, 70))
        assertFalse(recording.matches(DeviceId("second"), CameraOperation.STOP.action, 71))

        val mode = settings.copy(shootingMode = ShootingMode.PHOTO)
        assertEquals(Action(DeviceId("first"), CameraOperation.PHOTO_MODE.action),
            ConfiguredCameraAction.resolve(mode, directory, first, 90)?.action)
        assertNull(ConfiguredCameraAction.resolve(mode, directory, sony, 90))
        assertNull(ConfiguredCameraAction.resolve(settings.copy(cameraEnabled = false), directory, first, 90))
    }

    @Test fun anX4PresetRequiresItsSavedCameraAndNeverFallsBackToACapture() {
        val settings = TakeMacroSettings(cameraPhoto = true,
            x4Preset = X4Preset(ShootingMode.VIDEO, mapOf(X4Option.VIDEO_TYPE to JsonPrimitive("timelapse"))))
        val prepared = checkNotNull(ConfiguredCameraAction.resolve(settings, directory, x4, 42))
        assertEquals(Action(DeviceId("X4"), CameraOperation.PRESET.action), prepared.action)
        assertFalse(prepared.matchesAction(DeviceId("Other X4"), CameraOperation.PRESET.action))
        assertNull(ConfiguredCameraAction.resolve(settings, directory, sony, 42))
        assertNull(ConfiguredCameraAction.resolve(settings, DeviceDirectory(emptyMap()), x4, 42))
    }
}
