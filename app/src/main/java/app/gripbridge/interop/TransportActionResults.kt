package app.gripbridge.interop

import app.gripbridge.core.TargetDelivery
import app.gripbridge.core.TargetDelivery.State

internal fun TargetDelivery.toActionReceipt(observedCompletion: Boolean = false): ActionReceipt {
    val status = when (state) {
        State.WAITING -> ActionStatus.WAITING
        State.SENT -> ActionStatus.SENT
        State.ACKNOWLEDGED -> if (observedCompletion) ActionStatus.CONFIRMED else ActionStatus.ACKNOWLEDGED
        State.FAILED -> ActionStatus.FAILED
        State.UNKNOWN -> ActionStatus.UNCONFIRMED
    }
    return ActionReceipt(status, detail)
}

internal fun ActionReceipt.toTargetDelivery(): TargetDelivery {
    val state = when (status) {
        ActionStatus.WAITING -> State.WAITING
        ActionStatus.SENT -> State.SENT
        ActionStatus.ACKNOWLEDGED, ActionStatus.CONFIRMED -> State.ACKNOWLEDGED
        ActionStatus.FAILED -> State.FAILED
        ActionStatus.UNCONFIRMED -> State.UNKNOWN
    }
    return TargetDelivery(state, detail)
}
