package app.gripbridge.interop

import app.gripbridge.core.TargetDelivery

/** A request can clean up only the work that its adapter started for this action. */
internal class ActionRequest(val deadlineMs: Long) {
    private var pending = true
    private var cancelled = false
    private var cleanup: (() -> Unit)? = null

    fun onCancel(close: () -> Unit) {
        if (cancelled) close()
        else if (pending) cleanup = close
    }

    internal fun finish() {
        pending = false
        cleanup = null
    }

    internal fun cancel(): Boolean {
        val close = cleanup
        finish()
        cancelled = true
        return try {
            close?.invoke()
            true
        } catch (_: RuntimeException) {
            false
        }
    }
}

/** Runs on the bridge owner thread. Records one terminal result per action. */
internal class AssignmentExecution(
    actions: List<Action>,
    private val now: () -> Long,
    timeoutMs: (Action) -> Long,
    private val publish: (AssignmentProgress.Update<ActionReceipt>) -> Unit,
) {
    private val startedAt = now()
    private val pending = actions.associateWith { ActionRequest(startedAt + timeoutMs(it)) }.toMutableMap()
    private val progress = AssignmentProgress(actions, ActionReceipt::accepted)

    val running get() = pending.isNotEmpty()

    fun results() = progress.current()

    fun request(action: Action): ActionRequest? {
        val request = pending[action] ?: return null
        if (now() < request.deadlineMs) return request
        timeout(action)
        return null
    }

    fun record(action: Action, result: TargetDelivery) = record(action, ActionReceipt(result))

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

    fun cancel(reason: String) {
        for (action in pending.keys.toList()) interrupt(action, reason)
    }

    private fun timeout(action: Action) = interrupt(action, "Timed out waiting for the output. Outcome unknown.")

    private fun interrupt(action: Action, detail: String) {
        // Detach the receipt first. A transport can report back as part of cancellation.
        val request = pending.remove(action) ?: return
        val message = if (request.cancel()) detail else "$detail Request cleanup failed."
        val interrupted = ActionReceipt(TargetDelivery(TargetDelivery.State.UNKNOWN, message))
        progress.record(action, interrupted)?.let(publish)
    }
}
