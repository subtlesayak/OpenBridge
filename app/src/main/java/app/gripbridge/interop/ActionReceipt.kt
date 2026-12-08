package app.gripbridge.interop

import app.gripbridge.core.TargetDelivery
import app.gripbridge.core.TargetDelivery.State

internal enum class ActionStatus(val label: String) {
    WAITING("Waiting"),
    SENT("Sent"),
    ACKNOWLEDGED("Acknowledged"),
    CONFIRMED("Confirmed"),
    FAILED("Failed"),
    UNCONFIRMED("Unconfirmed"),
}

/** Completion requires readback or a target report that the operation finished. */
internal data class ActionReceipt(val delivery: TargetDelivery, val observedCompletion: Boolean = false) {
    val accepted get() = delivery.accepted
    val status: ActionStatus get() = when (delivery.state) {
        State.WAITING -> ActionStatus.WAITING
        State.SENT -> ActionStatus.SENT
        State.ACKNOWLEDGED -> if (observedCompletion) ActionStatus.CONFIRMED else ActionStatus.ACKNOWLEDGED
        State.FAILED -> ActionStatus.FAILED
        State.UNKNOWN -> ActionStatus.UNCONFIRMED
    }
}
