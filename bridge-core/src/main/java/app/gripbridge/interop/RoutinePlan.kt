package app.gripbridge.interop

sealed interface RoutineStep {
    data class BuiltIn(val slot: String) : RoutineStep
    data class DeviceAction(
        val action: Action?,
        val policy: RoutineStepPolicy,
        val original: RoutineActionDescription? = null,
    ) : RoutineStep {
        init { require(action == null || original == null) }
    }
}

data class RoutineActionDescription(val deviceLabel: String, val actionLabel: String)

/** A mixed order for configured legacy steps and opaque registered actions. */
object RoutinePlan {
    const val FIELD = "device_plan"
    const val MAX_DEVICE_STEPS = 16
    private const val VERSION = "v1"
    private const val DESCRIPTION_VERSION = "v2"
    private const val MAX_CHARS = 16_384
    private val repair = RoutineStep.DeviceAction(null, RoutineStepPolicy(7))

    fun merge(saved: List<RoutineStep>, enabled: List<RoutineStep.BuiltIn>): List<RoutineStep> {
        val retained = saved.filter { it is RoutineStep.DeviceAction || it in enabled }
        return retained + enabled.filterNot(retained::contains)
    }

    fun encode(steps: List<RoutineStep>): String? {
        val actions = steps.filterIsInstance<RoutineStep.DeviceAction>()
        if (actions.isEmpty()) return null
        return buildList {
            add(if (actions.any { it.original != null }) DESCRIPTION_VERSION else VERSION)
            for (step in steps) add(when (step) {
                is RoutineStep.BuiltIn -> "builtin|${step.slot}"
                is RoutineStep.DeviceAction -> {
                    val policy = "${step.policy.timeoutSeconds}|${step.policy.continueOnFailure}"
                    val original = step.original
                    if (original != null) {
                        "reassign|$policy|${PortableLabels.encode(original.deviceLabel)}|${PortableLabels.encode(original.actionLabel)}"
                    } else {
                        val binding = step.action?.let { DeviceAssignments.encode(listOf(it)) }.orEmpty()
                        "device|$policy|$binding"
                    }
                }
            })
        }.joinToString("\n")
    }

    fun read(value: String?, builtIns: Set<String>): List<RoutineStep> = when (value) {
        null -> emptyList()
        else -> decode(value, builtIns) ?: listOf(repair)
    }

    fun hasDescriptions(value: String?) = value?.startsWith("$DESCRIPTION_VERSION\n") == true

    /** Preserve descriptions for reassignment. Local device and action IDs are omitted. */
    fun portable(value: String, builtIns: Set<String>, directory: DeviceDirectory? = null): String? =
        encode(read(value, builtIns).map { step ->
            if (step !is RoutineStep.DeviceAction || step.action == null) return@map step
            val device = directory?.find(step.action.device)
            val capability = device?.capabilities?.actions?.firstOrNull { it.id == step.action.id }
            step.copy(action = null, original = if (device != null && capability != null) {
                RoutineActionDescription(device.label, capability.label)
            } else null)
        })

    private fun decode(value: String, builtIns: Set<String>): List<RoutineStep>? {
        if (value.length > MAX_CHARS) return null
        val lines = value.split('\n')
        val version = lines.first()
        if (version !in setOf(VERSION, DESCRIPTION_VERSION) || lines.size > 1 + builtIns.size + MAX_DEVICE_STEPS) return null
        val usedSlots = mutableSetOf<String>()
        var deviceSteps = 0
        return lines.drop(1).map { line ->
            val fields = line.split('|', limit = 4)
            when (fields.firstOrNull()) {
                "builtin" -> {
                    val slot = fields.getOrNull(1) ?: return null
                    if (fields.size != 2 || slot !in builtIns || !usedSlots.add(slot)) return null
                    RoutineStep.BuiltIn(slot)
                }
                "device", "reassign" -> {
                    if (fields.size != 4 || ++deviceSteps > MAX_DEVICE_STEPS) return null
                    val timeout = fields[1].toIntOrNull()?.takeIf { it in 1..RoutineStepPolicy.MAX_TIMEOUT_SECONDS }
                        ?: return null
                    val keepGoing = fields[2].toBooleanStrictOrNull() ?: return null
                    val policy = RoutineStepPolicy(timeout, keepGoing)
                    if (fields[0] == "reassign") {
                        if (version != DESCRIPTION_VERSION) return null
                        val description = readDescription(fields[3]) ?: return null
                        RoutineStep.DeviceAction(null, policy, description)
                    } else {
                        val action = if (fields[3].isEmpty()) null else DeviceAssignments.decodeAction(fields[3]) ?: return null
                        RoutineStep.DeviceAction(action, policy)
                    }
                }
                else -> return null
            }
        }.takeIf { deviceSteps > 0 }
    }

    private fun readDescription(value: String): RoutineActionDescription? {
        val fields = value.split('|', limit = 2)
        if (fields.size != 2) return null
        return runCatching { RoutineActionDescription(PortableLabels.decode(fields[0]), PortableLabels.decode(fields[1])) }
            .getOrNull()
    }
}
