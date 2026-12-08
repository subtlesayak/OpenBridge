package app.gripbridge.interop

import app.gripbridge.core.ShootingMode
import app.gripbridge.core.TargetDelivery
import app.gripbridge.sony.SonyCapture

internal enum class CameraOperation(val action: ActionId, val label: String) {
    PHOTO(ActionId("camera.capture_photo"), "Take photo"),
    START(ActionId("camera.start_recording"), "Start recording"),
    STOP(ActionId("camera.stop_recording"), "Stop recording"),
    PHOTO_MODE(ActionId("camera.photo_mode"), "Select Photo mode"),
    VIDEO_MODE(ActionId("camera.video_mode"), "Select Video mode"),
    PRESET(ActionId("camera.apply_shooting_preset"), "Apply shooting preset");

    companion object {
        fun from(capture: SonyCapture) = when (capture) {
            SonyCapture.PHOTO -> PHOTO
            SonyCapture.START -> START
            SonyCapture.STOP -> STOP
        }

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

internal object WifiCameraRouting {
    val x4Operations = CameraOperation.entries.toSet()

    fun dispatch(
        input: InputEvent,
        target: DeviceId,
        connected: DeviceId?,
        operation: CameraOperation,
        supported: Set<CameraOperation>,
        send: ((TargetDelivery) -> Unit) -> Unit,
        onReceipt: (TargetDelivery) -> Unit,
    ) {
        val endpoint = object : ActionEndpoint<TargetDelivery> {
            override val actions = supported.mapTo(mutableSetOf(), CameraOperation::action)
            override fun execute(action: ActionId, input: InputEvent, onReceipt: (TargetDelivery) -> Unit) {
                send(onReceipt)
            }
        }
        val assignment = Assignment(input.trigger, listOf(Action(target, operation.action)))
        val decision = AssignmentEngine<TargetDelivery> { id -> endpoint.takeIf { connected == id } }
            .route(input, listOf(assignment)) { _, result -> onReceipt(result) }.single()
        when (decision.outcome) {
            AssignmentEngine.Outcome.UNAVAILABLE -> onReceipt(TargetDelivery.failed("Reconnect the assigned camera."))
            AssignmentEngine.Outcome.UNSUPPORTED -> onReceipt(TargetDelivery.failed("This camera control is unavailable."))
            else -> Unit
        }
    }
}
