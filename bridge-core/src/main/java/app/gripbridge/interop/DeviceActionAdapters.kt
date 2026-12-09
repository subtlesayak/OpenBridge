package app.gripbridge.interop

fun interface DeviceActionAdapter<Origin, Receipt> {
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

/** Readiness of an adapter's connection for the lifetime of one routine start. */
data class ActionReadiness(
    val connection: RoutineConnectionId?,
    val unavailable: () -> String?,
)

/** Actions available on this device's current connection. */
data class OutputControls(
    val target: DeviceId,
    val openedAtNanos: Long,
    val actions: List<ActionCapability>,
    val mainAction: ActionId? = null,
    val mode: String? = null,
    val unavailable: String? = null,
)

data class DeviceAdapter<Origin, Receipt>(
    val id: AdapterId,
    val registrations: () -> List<DeviceRegistration>,
    val hasConfiguration: ((Device, ActionId, Origin) -> Boolean)? = null,
    val readiness: ((Device, DeviceRef, ActionId, Long?) -> ActionReadiness)? = null,
    val outputControls: ((Device, DeviceRef) -> OutputControls?)? = null,
    val actions: DeviceActionAdapter<Origin, Receipt>? = null,
)

/** A registration and its callable capabilities belong to the same adapter. */
class DeviceAdapters<Origin, Receipt>(adapters: List<DeviceAdapter<Origin, Receipt>>) {
    private val byId = adapters.associateBy(DeviceAdapter<Origin, Receipt>::id)

    init {
        require(byId.size == adapters.size) { "Device adapter IDs must be unique." }
    }

    fun registrations(): List<DeviceRegistration> = byId.values.flatMap { adapter ->
        adapter.registrations().filter { it.ref.adapter == adapter.id }
    }

    fun outputControls(directory: DeviceDirectory, id: DeviceId): OutputControls? {
        val device = directory.find(id)?.takeIf(Device::enabled) ?: return null
        val ref = directory.ref(id) ?: return null
        val adapter = byId[ref.adapter]?.takeIf { it.actions != null } ?: return null
        return adapter.outputControls?.invoke(device, ref)?.takeIf { it.target == id }
    }

    fun readiness(directory: DeviceDirectory, action: Action, receivedAtNanos: Long?): ActionReadiness? {
        val device = directory.find(action.device) ?: return null
        val ref = directory.ref(action.device) ?: return null
        val check = byId[device.adapter]?.readiness ?: return null
        if (!device.enabled) return ActionReadiness(null) { "Turn on ${device.label} in Devices." }
        if (device.capabilities.actions.none { it.id == action.id && !it.requiresConfiguration }) {
            return ActionReadiness(null) { "${device.label} doesn’t offer this action." }
        }
        return check(device, ref, action.id, receivedAtNanos)
    }

    fun endpoint(
        directory: DeviceDirectory,
        id: DeviceId,
        origin: Origin,
        request: (Action) -> ActionRequest?,
    ): ActionEndpoint<Receipt>? {
        val device = directory.find(id)?.takeIf(Device::enabled) ?: return null
        val ref = directory.ref(id) ?: return null
        val adapter = byId[device.adapter] ?: return null
        val executor = adapter.actions ?: return null
        return object : ActionEndpoint<Receipt> {
            override val actions = device.capabilities.actions.asSequence()
                .filter { !it.requiresConfiguration || adapter.hasConfiguration?.invoke(device, it.id, origin) == true }
                .map(ActionCapability::id).toSet()

            override fun execute(action: ActionId, input: InputEvent, onReceipt: (Receipt) -> Unit) {
                val execution = request(Action(id, action)) ?: return
                executor.execute(device, ref, action, input, origin, execution, onReceipt)
            }
        }
    }
}
