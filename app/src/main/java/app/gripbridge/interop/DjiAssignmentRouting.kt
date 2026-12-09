package app.gripbridge.interop

import app.gripbridge.core.MappingAction
import app.gripbridge.core.label

/** Keeps action IDs stable for DJI mappings, profiles and routines. */
internal object DjiAssignmentRouting {
    private val shutterByMode = ActionId("camera.shutter_by_mode")
    private val actionIds = mapOf(
        MappingAction.TOGGLE_RECORDING to ActionId("camera.toggle_recording"),
        MappingAction.START_RECORDING to ActionId("camera.start_recording"),
        MappingAction.STOP_RECORDING to ActionId("camera.stop_recording"),
        MappingAction.NEXT_MODE to ActionId("camera.next_mode"),
        MappingAction.CAPTURE_PHOTO to ActionId("camera.capture_photo"),
        MappingAction.PHOTO_MODE to ActionId("camera.photo_mode"),
        MappingAction.VIDEO_MODE to ActionId("camera.video_mode"),
    )
    private val mappings = actionIds.entries.associate { (mapping, id) -> id to mapping }
    val capabilities = DeviceCapabilities(actions = actionIds.map { (mapping, id) ->
        ActionCapability(id, mapping.label())
    } + ActionCapability(shutterByMode, "Shutter in current mode"))

    fun actionId(mapping: MappingAction, modeAware: Boolean = false): ActionId? =
        if (modeAware && mapping == MappingAction.CAPTURE_PHOTO) shutterByMode else actionIds[mapping]

    fun mapping(action: ActionId): MappingAction? =
        if (action == shutterByMode) MappingAction.CAPTURE_PHOTO else mappings[action]

    fun isModeAware(action: ActionId) = action == shutterByMode

    fun observesCompletion(action: ActionId, inVideoMode: Boolean): Boolean {
        if (isModeAware(action)) return inVideoMode
        return when (mappings[action]) {
            MappingAction.TOGGLE_RECORDING, MappingAction.START_RECORDING, MappingAction.STOP_RECORDING,
            MappingAction.PHOTO_MODE, MappingAction.VIDEO_MODE -> true
            else -> false
        }
    }
}
