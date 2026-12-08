package app.gripbridge.interop

@JvmInline
internal value class DeviceId(val value: String)

@JvmInline
internal value class ControlId(val value: String)

@JvmInline
internal value class ActionId(val value: String)

internal enum class Gesture { ACTIVATE, DOUBLE_PRESS, TRIPLE_PRESS, LONG_PRESS }

internal data class Trigger(val device: DeviceId, val control: ControlId, val gesture: Gesture)

internal data class InputEvent(val trigger: Trigger, val receivedAtNanos: Long)

internal data class Action(val device: DeviceId, val id: ActionId)

internal data class Assignment(val trigger: Trigger, val actions: List<Action>)

internal interface ActionEndpoint<Receipt> {
    val actions: Set<ActionId>

    fun execute(action: ActionId, input: InputEvent, onReceipt: (Receipt) -> Unit)
}

internal class AssignmentEngine<Receipt>(private val endpoint: (DeviceId) -> ActionEndpoint<Receipt>?) {
    enum class Outcome { UNAVAILABLE, UNSUPPORTED, PREVIEW, DISPATCHED, DISPATCH_FAILED }

    data class Decision(val action: Action, val outcome: Outcome)

    /** Dispatch means the adapter was called. Delivery and completion arrive through the receipt. */
    fun route(
        input: InputEvent,
        assignments: Iterable<Assignment>,
        preview: Boolean = false,
        isolateDispatchFailures: Boolean = false,
        onReceipt: (Action, Receipt) -> Unit,
    ): List<Decision> = assignments.asSequence()
        .filter { it.trigger == input.trigger }
        .flatMap { it.actions.asSequence() }
        .distinct()
        .map { action ->
            val target = try {
                endpoint(action.device)?.also {
                    if (action.id !in it.actions) return@map Decision(action, Outcome.UNSUPPORTED)
                }
            } catch (error: RuntimeException) {
                if (!isolateDispatchFailures) throw error
                return@map Decision(action, Outcome.DISPATCH_FAILED)
            }
            val outcome = when {
                target == null -> Outcome.UNAVAILABLE
                preview -> Outcome.PREVIEW
                else -> dispatch(target, action, input, isolateDispatchFailures, onReceipt)
            }
            Decision(action, outcome)
        }
        .toList()

    private fun dispatch(
        endpoint: ActionEndpoint<Receipt>,
        action: Action,
        input: InputEvent,
        isolateFailures: Boolean,
        onReceipt: (Action, Receipt) -> Unit,
    ): Outcome {
        var receiptFailure: RuntimeException? = null
        return try {
            endpoint.execute(action.id, input) {
                try {
                    onReceipt(action, it)
                } catch (error: RuntimeException) {
                    receiptFailure = error
                    throw error
                }
            }
            Outcome.DISPATCHED
        } catch (error: RuntimeException) {
            if (!isolateFailures || error === receiptFailure) throw error
            Outcome.DISPATCH_FAILED
        }
    }
}
