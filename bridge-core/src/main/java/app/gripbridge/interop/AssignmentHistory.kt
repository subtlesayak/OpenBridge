package app.gripbridge.interop

/** Keeps a bounded, in-memory record of assigned controls and their separate results. */
class AssignmentHistory(private val capacity: Int = 12) {
    init { require(capacity > 0) }

    data class Output(val action: Action, val label: String, val receipt: ActionReceipt? = null)

    data class Entry(
        val input: InputEvent,
        val deviceLabel: String?,
        val control: Control?,
        val profile: Profile,
        val startedAtMillis: Long,
        val outputs: List<Output>,
    )

    private val entries = linkedMapOf<Long, Entry>()
    val latest get() = entries.values.lastOrNull()

    fun recent(): List<Entry> = entries.values.toList().asReversed()

    fun start(
        id: Long,
        input: InputEvent,
        actions: List<Action>,
        devices: DeviceDirectory,
        profile: Profile,
        startedAtMillis: Long,
        unavailableLabels: Map<Action, String> = emptyMap(),
    ) {
        val source = devices.find(input.trigger.device)
        val control = source?.capabilities?.controls?.firstOrNull { it.id == input.trigger.control }
        val outputs = actions.map { action -> Output(action, DeviceAssignments.actionLabel(devices, action, unavailableLabels[action])) }
        entries[id] = Entry(input, source?.label, control, profile, startedAtMillis, outputs)
        if (entries.size > capacity) entries.remove(entries.keys.first())
    }

    fun update(id: Long, results: List<Pair<Action, ActionReceipt?>>) {
        val entry = entries[id] ?: return
        val receipts = results.toMap()
        entries[id] = entry.copy(outputs = entry.outputs.map { output ->
            val receipt = receipts[output.action]
            if (output.receipt != null || receipt == null) output else output.copy(receipt = receipt)
        })
    }
}
