package app.gripbridge.interop

data class InputObservation<out Label>(
    val description: String,
    val label: Label?,
    val source: DeviceId? = null,
)

/** Routes decoded input on the bridge thread. Adapters still own transport admission and decoding. */
class DeviceInputRouter<Label>(
    private val test: ControlTest<Label>,
    private val findDevice: (DeviceId) -> Device?,
    private val savedActions: (Trigger) -> List<Action>,
    private val describe: (Device, Control, Gesture) -> InputObservation<Label>,
) {
    enum class Outcome {
        NO_ASSIGNMENT, OBSERVED, SELECTED, TEST_BLOCKED, UNAVAILABLE, STALE, REPLAY, ROUTED;

        val observed get() = this == OBSERVED || this == SELECTED
    }

    private var acceptAfterNanos = 0L
    private val lastActivation = mutableMapOf<Trigger, Long>()

    fun cutOver(receivedAtNanos: Long) {
        // The fence replaces entries from the retired connection or profile.
        acceptAfterNanos = maxOf(receivedAtNanos, acceptAfterNanos)
        lastActivation.entries.removeAll { it.value <= acceptAfterNanos }
    }

    fun route(
        input: InputEvent?,
        observation: InputObservation<Label>? = null,
        dispatch: ((InputEvent, List<Action>) -> Unit)?,
    ): Outcome {
        if (test.listening) return observe(input?.trigger, observation)
        if (input == null || dispatch == null) return Outcome.NO_ASSIGNMENT
        val trigger = input.trigger
        val actions = savedActions(trigger)
        if (actions.isEmpty()) return Outcome.NO_ASSIGNMENT
        val device = findDevice(trigger.device)?.takeIf(Device::enabled)
        if (device == null || DeviceAssignments.control(device, trigger) == null) return Outcome.UNAVAILABLE
        if (input.receivedAtNanos <= acceptAfterNanos) return Outcome.STALE
        if (input.receivedAtNanos <= (lastActivation[trigger] ?: 0L)) return Outcome.REPLAY
        lastActivation[trigger] = input.receivedAtNanos
        dispatch(input, actions)
        return Outcome.ROUTED
    }

    private fun observe(trigger: Trigger?, note: InputObservation<Label>?): Outcome {
        val source = trigger?.device ?: note?.source
        if (test.target?.let { it != source } == true) return Outcome.TEST_BLOCKED
        val registeredObservation = trigger?.let {
            val device = findDevice(it.device)?.takeIf(Device::enabled) ?: return@let null
            val control = DeviceAssignments.control(device, it) ?: return@let null
            note ?: describe(device, control, it.gesture)
        }
        val observation = registeredObservation ?: note ?: return Outcome.TEST_BLOCKED
        val selection = observation.label?.takeIf { trigger == null || registeredObservation != null }
            ?.let { ControlTest.Selection<Label>(it, trigger) }
        if (!test.observe(observation.description, source, selection)) return Outcome.TEST_BLOCKED
        return if (selection != null) Outcome.SELECTED else Outcome.OBSERVED
    }
}
