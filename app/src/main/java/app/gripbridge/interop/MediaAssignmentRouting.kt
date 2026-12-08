package app.gripbridge.interop

import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.TargetDelivery
import app.gripbridge.core.label
import java.util.Locale

internal enum class MediaEndpointKind(val adapter: AdapterId) {
    PHONE(AdapterId("android-media")),
    COMPUTER(AdapterId("desktop-hid")),
}

internal object MediaAssignmentRouting {
    private val capabilities = MediaEndpointKind.entries.associateWith(::mediaCapabilities)
    private val supported = capabilities.mapValues { (_, descriptor) -> descriptor.actions.mapTo(mutableSetOf(), ActionCapability::id) }

    val phone = DeviceRegistration(DeviceRef(MediaEndpointKind.PHONE.adapter, "local"), "Phone media",
        capabilities.getValue(MediaEndpointKind.PHONE))

    fun computerRef(address: String?) = address?.takeIf(String::isNotBlank)?.let {
        DeviceRef(MediaEndpointKind.COMPUTER.adapter, it.uppercase(Locale.ROOT))
    }

    fun computer(address: String, label: String) = computerRef(address)?.let {
        DeviceRegistration(it, label, capabilities.getValue(MediaEndpointKind.COMPUTER))
    }

    private fun actionId(action: MediaMappingAction) = ActionId("media.${action.name.lowercase(Locale.ROOT)}")

    fun mapping(action: ActionId): MediaMappingAction? =
        MediaMappingAction.entries.firstOrNull { it != MediaMappingAction.UNASSIGNED && actionId(it) == action }

    private fun mediaCapabilities(kind: MediaEndpointKind) = DeviceCapabilities(
        actions = MediaMappingAction.options(kind == MediaEndpointKind.COMPUTER)
            .filterNot { it == MediaMappingAction.UNASSIGNED }
            .map { action -> ActionCapability(actionId(action), action.label()) },
    )

    fun dispatch(
        input: InputEvent,
        kind: MediaEndpointKind,
        device: DeviceId,
        action: MediaMappingAction,
        send: () -> TargetDelivery,
    ): TargetDelivery {
        val endpoint = object : ActionEndpoint<TargetDelivery> {
            override val actions = supported.getValue(kind)
            override fun execute(action: ActionId, input: InputEvent, onReceipt: (TargetDelivery) -> Unit) {
                onReceipt(send())
            }
        }
        val assignment = Assignment(input.trigger, listOf(Action(device, actionId(action))))
        var receipt: TargetDelivery? = null
        val decision = AssignmentEngine<TargetDelivery> { target -> endpoint.takeIf { target == device } }
            .route(input, listOf(assignment)) { _, result -> receipt = result }.single()
        return receipt ?: if (decision.outcome == AssignmentEngine.Outcome.UNSUPPORTED && kind == MediaEndpointKind.COMPUTER &&
            action != MediaMappingAction.UNASSIGNED) {
            TargetDelivery.failed("This action is only available on the phone.")
        } else {
            TargetDelivery.failed("This media action is unavailable.")
        }
    }
}
