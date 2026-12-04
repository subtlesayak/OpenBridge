package app.gripbridge.core

internal data class CombinedActions(
    val photo: Boolean = false,
    val android: MediaMappingAction = MediaMappingAction.UNASSIGNED,
    val desktop: MediaMappingAction = MediaMappingAction.UNASSIGNED,
) {
    init { require(desktop.availableOnDesktop) }

    val assigned get() = photo || android != MediaMappingAction.UNASSIGNED || desktop != MediaMappingAction.UNASSIGNED
}

internal class CombinedDispatch {
    enum class Target(val title: String) { CAMERA("Camera"), ANDROID("Android media"), DESKTOP("Desktop") }
    private var current: MutableMap<Target, TargetDelivery>? = null
    val results: Map<Target, TargetDelivery> get() = current.orEmpty()

    fun clear() { current = null }

    fun send(
        actions: CombinedActions,
        photo: ((TargetDelivery) -> Unit) -> Unit,
        android: (MediaMappingAction) -> TargetDelivery,
        desktop: (MediaMappingAction) -> TargetDelivery,
        onSuccess: () -> Unit = {},
    ) {
        val run = linkedMapOf<Target, TargetDelivery>()
        current = run
        var dispatching = true
        var confirmed = false
        fun confirm() {
            if (!dispatching && !confirmed && run.isNotEmpty() && run.values.all { it.accepted }) {
                confirmed = true
                onSuccess()
            }
        }
        if (actions.photo) {
            run[Target.CAMERA] = TargetDelivery(TargetDelivery.State.WAITING, "Waiting for camera")
            photo { result ->
                if (current === run) run[Target.CAMERA] = result
                else return@photo
                confirm()
            }
        }
        if (actions.android != MediaMappingAction.UNASSIGNED) run[Target.ANDROID] = android(actions.android)
        if (actions.desktop != MediaMappingAction.UNASSIGNED) run[Target.DESKTOP] = desktop(actions.desktop)
        dispatching = false
        confirm()
    }

    fun summary(): String = if (results.isEmpty()) "" else buildString {
        val states = results.values.map { it.state }
        val submitted = states.any { it == TargetDelivery.State.SENT || it == TargetDelivery.State.ACKNOWLEDGED }
        val unsuccessful = states.any { it == TargetDelivery.State.FAILED || it == TargetDelivery.State.UNKNOWN }
        if (submitted && unsuccessful) appendLine("Partial success")
        for ((target, result) in results) appendLine("${target.title} · ${result.detail}")
    }.trimEnd()
}
