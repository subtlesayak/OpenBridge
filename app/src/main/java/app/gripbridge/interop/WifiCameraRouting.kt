package app.gripbridge.interop

import app.gripbridge.core.ShootingMode

internal enum class CameraOperation(val action: ActionId, val label: String) {
    PHOTO(ActionId("camera.capture_photo"), "Take photo"),
    START(ActionId("camera.start_recording"), "Start recording"),
    STOP(ActionId("camera.stop_recording"), "Stop recording"),
    PHOTO_MODE(ActionId("camera.photo_mode"), "Select Photo mode"),
    VIDEO_MODE(ActionId("camera.video_mode"), "Select Video mode"),
    PRESET(ActionId("camera.apply_shooting_preset"), "Apply shooting preset");

    companion object {
        fun from(mode: ShootingMode) = when (mode) {
            ShootingMode.PHOTO -> PHOTO_MODE
            ShootingMode.VIDEO -> VIDEO_MODE
        }
    }
}

internal enum class WifiCameraKind(val adapter: AdapterId, val fallbackLabel: String) {
    SONY(AdapterId("sony-wifi"), "Sony camera"),
    INSTA360(AdapterId("insta360-wifi"), "Insta360 X4");

    fun ref(key: String): DeviceRef = DeviceRef(adapter, DeviceRef(adapter, key).storageKey())

    fun matchesSaved(key: String, expected: DeviceRef): Boolean = ref(key) == expected ||
        (this == INSTA360 && expected == SavedOutputDevices.legacyX4)
}

/** The selected identity is fixed before showing an Android permission prompt or QR scanner. */
internal class WifiCameraSetupRequest(
    private val kind: WifiCameraKind,
    private val expected: DeviceRef?,
    private val selectionIsCurrent: () -> Boolean,
) {
    val isCurrent get() = selectionIsCurrent()

    fun accepts(key: String): Boolean = expected == null || kind.matchesSaved(key, expected)
}
