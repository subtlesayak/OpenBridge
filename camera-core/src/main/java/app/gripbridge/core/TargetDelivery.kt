package app.gripbridge.core

data class TargetDelivery(val state: State, val detail: String) {
    enum class State { WAITING, SENT, ACKNOWLEDGED, FAILED, UNKNOWN }

    val accepted get() = state == State.SENT || state == State.ACKNOWLEDGED

    companion object {
        fun failed(detail: String) = TargetDelivery(State.FAILED, detail)
        fun sent(detail: String) = TargetDelivery(State.SENT, detail)
    }
}
