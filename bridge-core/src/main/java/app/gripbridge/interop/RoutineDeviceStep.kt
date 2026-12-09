package app.gripbridge.interop

/** Runs one registered action with the routine's deadline and adapter-owned cancellation. */
fun routineDeviceStep(
    action: Action,
    title: String,
    policy: RoutineStepPolicy,
    now: () -> Long,
    interruptOn: Map<RoutineConnectionId, String> = emptyMap(),
    unavailable: () -> String? = { null },
    onResult: (ActionReceipt) -> Unit = {},
    dispatch: (AssignmentExecution) -> Unit,
): RoutineRunner.Step {
    var execution: AssignmentExecution? = null
    return RoutineRunner.Step(title, policy, interruptOn = interruptOn, cancel = {
        check(execution?.cancel("Device action interrupted. Outcome unknown.") != false)
    }) { deadline, finish ->
        fun complete(receipt: ActionReceipt) {
            onResult(receipt)
            finish(receipt)
        }
        val problem = unavailable()
        if (problem != null) {
            complete(ActionReceipt.failed(problem))
        } else {
            val request = AssignmentExecution.until(action, deadline, now) { update ->
                complete(update.receipt)
            }
            execution = request
            dispatch(request)
        }
    }
}
