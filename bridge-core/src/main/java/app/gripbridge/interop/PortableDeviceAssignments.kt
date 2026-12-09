package app.gripbridge.interop

/** Describes assignments for explicit rebinding after import, without local device IDs. */
object PortableDeviceAssignments {
    const val FIELD = "portable_device_assignments"
    private val token = Regex("[A-Za-z0-9_.:-]{1,128}")

    data class Binding(
        val input: String,
        val control: ControlId,
        val controlLabel: String,
        val gesture: Gesture,
        val actions: List<Output>,
    )

    data class Output(val device: String, val action: ActionId, val label: String)

    fun capture(settings: Map<String, *>, devices: DeviceDirectory): List<Binding> {
        val missingInputs = mutableMapOf<DeviceId, String>()
        val missingOutputs = mutableMapOf<DeviceId, String>()
        return DeviceAssignments.stored(settings).sortedBy(DeviceAssignments.Stored::key).map { (_, assignment) ->
            val trigger = assignment.trigger
            val source = devices.find(trigger.device)
            val control = source?.let { DeviceAssignments.control(it, trigger) }
            Binding(
                source?.label ?: missingInputs.getOrPut(trigger.device) { "Saved input ${missingInputs.size + 1}" },
                trigger.control,
                control?.label ?: trigger.control.value,
                trigger.gesture,
                assignment.actions.map { action ->
                    val target = devices.find(action.device)
                    val capability = target?.capabilities?.actions?.firstOrNull { it.id == action.id }
                    Output(
                        target?.label ?: missingOutputs.getOrPut(action.device) { "Saved output ${missingOutputs.size + 1}" },
                        action.id,
                        capability?.label ?: action.id.value,
                    )
                },
            )
        }
    }

    fun encode(bindings: List<Binding>): String = bindings.joinToString("\n") { binding ->
        buildList {
            add(PortableLabels.encode(binding.input))
            add(binding.control.value)
            add(PortableLabels.encode(binding.controlLabel))
            add(binding.gesture.name)
            for (action in binding.actions) {
                add(PortableLabels.encode(action.device))
                add(action.action.value)
                add(PortableLabels.encode(action.label))
            }
        }.joinToString("|")
    }

    fun decode(value: String?): List<Binding> {
        if (value.isNullOrEmpty()) return emptyList()
        return value.lineSequence().map { line ->
            val fields = line.split('|')
            val outputFields = fields.size - 4
            require(outputFields in 3..(3 * DeviceAssignments.MAX_OUTPUTS) && outputFields % 3 == 0)
            require(token.matches(fields[1]))
            val outputs = fields.drop(4).chunked(3).map { parts ->
                require(token.matches(parts[1]))
                Output(PortableLabels.decode(parts[0]), ActionId(parts[1]), PortableLabels.decode(parts[2]))
            }
            Binding(PortableLabels.decode(fields[0]), ControlId(fields[1]), PortableLabels.decode(fields[2]),
                Gesture.valueOf(fields[3]), outputs)
        }.toList()
    }
}
