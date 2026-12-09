package app.gripbridge.interop

@JvmInline
value class RoutineConnectionId(val value: String)

interface RoutineStartSignal {
    val readyAtMs: Long?
    val missedReason: String?
    val timeoutMessage: String
    val lateMessage: String
}

data class RoutineStepPolicy(val timeoutSeconds: Int, val continueOnFailure: Boolean = false) {
    init { require(timeoutSeconds in 1..MAX_TIMEOUT_SECONDS) }

    companion object {
        const val MAX_TIMEOUT_SECONDS = 30
    }
}

data class RoutineStepResult(val title: String, val receipt: ActionReceipt, val elapsedMs: Long)

data class RoutineReport(
    val name: String,
    val status: String,
    val completed: List<RoutineStepResult>,
    val skipped: List<String>,
) {
    val summary: String = buildString {
        appendLine(name)
        for ((title, receipt, elapsedMs) in completed) {
            appendLine("$title · ${receipt.status.label} · ${receipt.detail} [$elapsedMs ms]")
        }
        for (title in skipped) appendLine("$title · Skipped")
        append(status)
    }.trimEnd()
}

/** Call from the bridge owner thread, including completions. A completion never dispatches the next step. */
class RoutineRunner(private val now: () -> Long, private val publish: (RoutineReport) -> Unit) {
    class Step(
        val title: String,
        val policy: RoutineStepPolicy,
        val cancel: () -> Unit = {},
        val interruptOn: Map<RoutineConnectionId, String> = emptyMap(),
        val request: (deadlineMs: Long, complete: (ActionReceipt) -> Unit) -> Unit,
    )

    data class Trigger(
        val deadlineMs: Long,
        val description: String,
        val signal: RoutineStartSignal? = null,
        val dependencies: Map<RoutineConnectionId, () -> String?> = emptyMap(),
        val unavailable: () -> String?,
    )

    private class Run(
        val name: String,
        val steps: List<Step>,
        var trigger: Trigger?,
        val owner: Any?,
        val onFinished: (ActionReceipt) -> Unit,
        val onSuccess: () -> Unit,
    ) {
        val results = mutableListOf<RoutineStepResult>()
        var waiting: Step? = null
        var stepStartedAt = 0L
        var deadline = 0L
    }

    private var run: Run? = null
    var report: RoutineReport? = null
        private set
    val summary get() = report?.summary.orEmpty()
    val armed get() = run?.trigger != null
    val executing get() = run != null && !armed
    val armedSignal get() = run?.trigger?.signal

    fun start(
        name: String,
        steps: List<Step>,
        trigger: Trigger? = null,
        owner: Any? = null,
        onFinished: (ActionReceipt) -> Unit = {},
        onSuccess: () -> Unit = {},
    ): Boolean {
        if (run != null || steps.isEmpty()) return false
        val current = Run(name, steps.toList(), trigger, owner, onFinished, onSuccess)
        run = current
        if (trigger == null) tick() else report(current, "Armed · ${trigger.description}")
        return true
    }

    fun tick() {
        val current = run ?: return
        current.trigger?.let { trigger ->
            val time = now()
            val signal = trigger.signal
            val readyAt = signal?.readyAtMs
            val missed = when {
                signal == null && time < trigger.deadlineMs -> return
                signal == null && time - trigger.deadlineMs >= START_GRACE_MS -> "The phone was unavailable at the scheduled time."
                signal?.missedReason != null -> signal.missedReason
                signal != null && (readyAt ?: time) >= trigger.deadlineMs -> signal.timeoutMessage
                signal != null && readyAt == null -> return
                signal != null && readyAt != null && time - readyAt >= START_GRACE_MS -> signal.lateMessage
                else -> trigger.unavailable()
            }
            if (missed != null) {
                miss(current, missed)
                return
            }
            current.trigger = null
        }
        val waiting = current.waiting
        if (waiting != null) {
            if (now() >= current.deadline) {
                finishStep(current, waiting, timeout(), cancelPending = true)
            }
            return
        }
        val step = current.steps.getOrNull(current.results.size) ?: return
        current.waiting = step
        current.stepStartedAt = now()
        current.deadline = current.stepStartedAt + step.policy.timeoutSeconds * 1000L
        report(current, "Waiting for ${step.title}")
        try {
            val index = current.results.size
            step.request(current.deadline) { delivery ->
                if (run === current && current.waiting === step && current.results.size == index) {
                    val expired = now() >= current.deadline
                    if (expired || delivery.status != ActionStatus.WAITING) {
                        finishStep(current, step, if (expired) timeout() else delivery, cancelPending = expired)
                    }
                }
            }
        } catch (_: RuntimeException) {
            if (run === current && current.waiting === step)
                finishStep(current, step, ActionReceipt(ActionStatus.UNCONFIRMED, "The target ended the request. Outcome unknown."),
                    cancelPending = true)
        }
    }

    /** Updates only the signal owned by the armed routine. Dispatch still happens on a tick. */
    fun observeSignal(signal: RoutineStartSignal, update: (Long) -> Boolean): Boolean {
        val trigger = run?.trigger?.takeIf { it.signal === signal } ?: return false
        val time = now()
        return update(time) && time < trigger.deadlineMs
    }

    private fun timeout() = ActionReceipt(ActionStatus.UNCONFIRMED, "Timed out. Outcome unknown.")

    private fun finishStep(current: Run, step: Step, delivery: ActionReceipt, cancelPending: Boolean = false) {
        // A transport can report cancellation to its completion callback synchronously.
        current.waiting = null
        val durationMs = now() - current.stepStartedAt
        val cleanedUp = !cancelPending || cancelStep(step)
        val result = if (cleanedUp) delivery else cleanupFailed(delivery)
        current.results += RoutineStepResult(step.title, result, durationMs)
        val unsuccessful = !delivery.accepted
        val hasMore = current.results.size < current.steps.size
        val stopped = hasMore && (result.cleanupFailed || (unsuccessful && !step.policy.continueOnFailure))
        if (stopped || !hasMore) run = null
        report(current, "", skipped = stopped)
        if (!hasMore && current.results.all { it.receipt.accepted }) current.onSuccess()
        if (stopped || !hasMore) current.onFinished(routineDelivery(current))
    }

    private fun routineDelivery(current: Run): ActionReceipt {
        val states = current.results.map { it.receipt.status }
        return when {
            ActionStatus.UNCONFIRMED in states ->
                ActionReceipt(ActionStatus.UNCONFIRMED, "A routine step could not be confirmed. See Routines.")
            current.results.size != current.steps.size || ActionStatus.FAILED in states ->
                ActionReceipt.failed("The routine ended with failed or skipped steps. See Routines.")
            ActionStatus.SENT in states ->
                ActionReceipt(ActionStatus.SENT, "Routine finished. Some steps report delivery only.")
            ActionStatus.ACKNOWLEDGED in states ->
                ActionReceipt(ActionStatus.ACKNOWLEDGED, "Routine finished. Some steps report acknowledgment only.")
            else -> ActionReceipt(ActionStatus.CONFIRMED, "All routine steps were confirmed.")
        }
    }

    fun connectionChanged(connection: RoutineConnectionId) {
        val current = run ?: return
        val unavailable = current.trigger?.dependencies?.get(connection)?.invoke()
        if (unavailable != null) {
            miss(current, unavailable)
            return
        }
        val step = current.waiting ?: return
        val detail = step.interruptOn[connection] ?: return
        finishStep(current, step, ActionReceipt(ActionStatus.UNCONFIRMED, detail), cancelPending = true)
    }

    private fun miss(current: Run, reason: String) {
        run = null
        report(current, "Missed · $reason", skipped = true)
        current.onFinished(ActionReceipt.failed(reason))
    }

    fun cancel(reason: String, owner: Any? = null) {
        val current = run ?: return
        if (owner != null && current.owner !== owner) return
        run = null
        current.waiting?.let { step ->
            val durationMs = now() - current.stepStartedAt
            val delivery = ActionReceipt(ActionStatus.UNCONFIRMED, "Interrupted. Outcome unknown.")
            val result = if (cancelStep(step)) delivery else cleanupFailed(delivery)
            current.results += RoutineStepResult(step.title, result, durationMs)
        }
        report(current, if (current.trigger == null) reason else "Canceled · $reason", skipped = true)
        val delivery = if (current.results.isEmpty()) ActionReceipt.failed(reason)
            else ActionReceipt(ActionStatus.UNCONFIRMED, "Routine interrupted. See Routines.")
        current.onFinished(delivery)
    }

    fun clear() {
        val current = run
        run = null
        current?.waiting?.let(::cancelStep)
        report = null
        current?.onFinished(ActionReceipt(ActionStatus.UNCONFIRMED, "Routine interrupted."))
    }

    private fun cancelStep(step: Step): Boolean = try {
        step.cancel()
        true
    } catch (_: RuntimeException) {
        false
    }

    private fun cleanupFailed(receipt: ActionReceipt) = if (receipt.cleanupFailed) receipt else
        ActionReceipt(ActionStatus.UNCONFIRMED, "${receipt.detail} Pending request cleanup failed.",
            cleanupFailed = true)

    private fun report(current: Run, status: String, skipped: Boolean = false) {
        val skippedTitles = if (skipped) current.steps.drop(current.results.size).map(Step::title) else emptyList()
        val update = RoutineReport(current.name, status, current.results.toList(), skippedTitles)
        report = update
        publish(update)
    }

    companion object { const val START_GRACE_MS = 5_000L }
}
