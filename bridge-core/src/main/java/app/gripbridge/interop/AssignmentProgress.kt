package app.gripbridge.interop

/** Keeps independent output results in the order the user selected them. */
class AssignmentProgress<Receipt : Any>(actions: List<Action>, private val accepted: (Receipt) -> Boolean) {
    private val statuses = actions.associateWith<Action, Receipt?> { null }.toMutableMap()
    private var deliveredSuccess = false

    data class Update<Receipt>(
        val action: Action,
        val receipt: Receipt,
        val results: List<Pair<Action, Receipt?>>,
        val firstSuccess: Boolean,
    )

    fun current(): List<Pair<Action, Receipt?>> = statuses.toList()

    fun record(action: Action, result: Receipt): Update<Receipt>? {
        if (action !in statuses || statuses[action] != null) return null
        statuses[action] = result
        val firstSuccess = !deliveredSuccess && accepted(result)
        if (firstSuccess) deliveredSuccess = true
        return Update(action, result, current(), firstSuccess)
    }
}
