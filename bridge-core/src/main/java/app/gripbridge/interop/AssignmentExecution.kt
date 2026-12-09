package app.gripbridge.interop

/** A request can clean up only the work that its adapter started for this action. */
class ActionRequest(val deadlineMs: Long) {
    private var pending = true
    var cancellationReason: String? = null
        private set
    private var cleanup: (() -> Unit)? = null

    fun onCancel(close: () -> Unit) {
        if (cancellationReason != null) close()
        else if (pending) cleanup = close
    }

    internal fun finish() {
        pending = false
        cleanup = null
    }

    internal fun cancel(reason: String): Boolean {
        val close = cleanup
        finish()
        cancellationReason = reason
        return try {
            close?.invoke()
            true
        } catch (_: RuntimeException) {
            false
        }
    }
}

/** Runs on the bridge owner thread. Records one terminal result per action. */
class AssignmentExecution private constructor(
    actions: List<Action>,
    private val now: () -> Long,
    requests: MutableMap<Action, ActionRequest>,
    private val publish: (AssignmentProgress.Update<ActionReceipt>) -> Unit,
) {
    constructor(
        actions: List<Action>,
        now: () -> Long,
        timeoutMs: (Action) -> Long,
        publish: (AssignmentProgress.Update<ActionReceipt>) -> Unit,
    ) : this(actions, now, requests(actions, now(), timeoutMs), publish)

    private val pending = requests
    private val progress = AssignmentProgress(actions, ActionReceipt::accepted)
    private var cleanupFailed = false

    val running get() = pending.isNotEmpty()

    fun results() = progress.current()

    fun request(action: Action): ActionRequest? {
        val request = pending[action] ?: return null
        if (now() < request.deadlineMs) return request
        timeout(action)
        return null
    }

    fun record(action: Action, result: ActionReceipt) {
        val request = pending[action] ?: return
        if (now() >= request.deadlineMs) {
            timeout(action)
        } else if (result.status != ActionStatus.WAITING) {
            pending.remove(action)
            request.finish()
            progress.record(action, result)?.let(publish)
        }
    }

    fun expire() {
        val time = now()
        pending.filterValues { time >= it.deadlineMs }.keys.forEach(::timeout)
    }

    fun failedDispatch(action: Action) = interrupt(action, "The output ended the request. Outcome unknown.")

    fun owns(request: ActionRequest): Boolean = request in pending.values

    fun cancel(reason: String, keep: ActionRequest? = null): Boolean {
        for (action in pending.filterValues { it !== keep }.keys) interrupt(action, reason)
        return !cleanupFailed
    }

    private fun timeout(action: Action) = interrupt(action, "Timed out waiting for the output. Outcome unknown.")

    private fun interrupt(action: Action, detail: String) {
        // Detach the receipt first. A transport can report back as part of cancellation.
        val request = pending.remove(action) ?: return
        val cleanedUp = request.cancel(detail)
        if (!cleanedUp) cleanupFailed = true
        val message = if (cleanedUp) detail else "$detail Request cleanup failed."
        val interrupted = ActionReceipt(ActionStatus.UNCONFIRMED, message, cleanupFailed = !cleanedUp)
        progress.record(action, interrupted)?.let(publish)
    }

    companion object {
        private fun requests(actions: List<Action>, startedAt: Long, timeoutMs: (Action) -> Long) =
            actions.associateWith { ActionRequest(startedAt + timeoutMs(it)) }.toMutableMap()

        fun until(
            action: Action,
            deadlineMs: Long,
            now: () -> Long,
            publish: (AssignmentProgress.Update<ActionReceipt>) -> Unit,
        ): AssignmentExecution = AssignmentExecution(
            listOf(action), now, mutableMapOf(action to ActionRequest(deadlineMs)), publish,
        )
    }
}
