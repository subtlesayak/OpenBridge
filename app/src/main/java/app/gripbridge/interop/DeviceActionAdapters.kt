package app.gripbridge.interop

internal fun interface DeviceActionAdapter<Origin, Receipt> {
    fun execute(
        device: Device,
        ref: DeviceRef,
        action: ActionId,
        input: InputEvent,
        origin: Origin,
        request: ActionRequest,
        complete: (Receipt) -> Unit,
    )
}

/** Binds registered capabilities to an adapter without using transport or brand types. */
internal class DeviceActionAdapters<Origin, Receipt>(
    private val adapters: Map<AdapterId, DeviceActionAdapter<Origin, Receipt>>,
) {
    fun endpoint(
        directory: DeviceDirectory,
        id: DeviceId,
        origin: Origin,
        request: (Action) -> ActionRequest?,
    ): ActionEndpoint<Receipt>? {
        val device = directory.find(id) ?: return null
        val ref = directory.ref(id) ?: return null
        val adapter = adapters[device.adapter] ?: return null
        return object : ActionEndpoint<Receipt> {
            override val actions = device.capabilities.actions.asSequence()
                .filterNot(ActionCapability::requiresConfiguration)
                .map(ActionCapability::id).toSet()

            override fun execute(action: ActionId, input: InputEvent, onReceipt: (Receipt) -> Unit) {
                val execution = request(Action(id, action)) ?: return
                adapter.execute(device, ref, action, input, origin, execution, onReceipt)
            }
        }
    }
}
