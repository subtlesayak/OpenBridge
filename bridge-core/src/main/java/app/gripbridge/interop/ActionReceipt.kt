package app.gripbridge.interop

enum class ActionStatus(val label: String) {
    WAITING("Waiting"),
    SENT("Sent"),
    ACKNOWLEDGED("Acknowledged"),
    CONFIRMED("Confirmed"),
    FAILED("Failed"),
    UNCONFIRMED("Unconfirmed"),
}

/** Completion requires readback or a target report that the operation finished. */
data class ActionReceipt(
    val status: ActionStatus,
    val detail: String,
    val cleanupFailed: Boolean = false,
) {
    val accepted get() = when (status) {
        ActionStatus.SENT, ActionStatus.ACKNOWLEDGED, ActionStatus.CONFIRMED -> true
        else -> false
    }

    companion object {
        fun failed(detail: String) = ActionReceipt(ActionStatus.FAILED, detail)
    }
}
