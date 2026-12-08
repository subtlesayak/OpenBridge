package app.gripbridge.interop

import app.gripbridge.core.MappingAction
import app.gripbridge.core.TargetDelivery
import app.gripbridge.core.label

/** Projects the current camera mapping into the shared assignment engine. */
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
    private val supportedActions = mappings.keys + shutterByMode
    val capabilities = DeviceCapabilities(actions = actionIds.map { (mapping, id) ->
        ActionCapability(id, mapping.label())
    } + ActionCapability(shutterByMode, "Shutter in current mode"))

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

    fun dispatch(
        input: InputEvent,
        mapping: MappingAction,
        modeAware: Boolean,
        camera: DeviceId,
        send: (MappingAction, Boolean, InputEvent, (TargetDelivery) -> Unit) -> Unit,
        onReceipt: (TargetDelivery) -> Unit,
    ): AssignmentEngine.Outcome {
        val action = if (modeAware) shutterByMode else actionIds.getValue(mapping)
        val assignment = Assignment(input.trigger, listOf(Action(camera, action)))
        val target = object : ActionEndpoint<TargetDelivery> {
            override val actions = supportedActions

            override fun execute(action: ActionId, input: InputEvent, onReceipt: (TargetDelivery) -> Unit) {
                if (action == shutterByMode) {
                    send(MappingAction.CAPTURE_PHOTO, true, input, onReceipt)
                } else {
                    send(mappings.getValue(action), false, input, onReceipt)
                }
            }
        }
        return AssignmentEngine<TargetDelivery> { id -> target.takeIf { id == camera } }
            .route(input, listOf(assignment)) { _, receipt -> onReceipt(receipt) }
            .single().outcome
    }
}
