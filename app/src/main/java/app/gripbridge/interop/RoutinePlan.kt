package app.gripbridge.interop

import app.gripbridge.core.MacroStepPolicy

internal sealed interface RoutineStep {
    data class BuiltIn(val slot: String) : RoutineStep
    data class DeviceAction(val action: Action?, val policy: MacroStepPolicy) : RoutineStep
}

/** A mixed order for configured legacy steps and opaque registered actions. */
internal object RoutinePlan {
    const val FIELD = "device_plan"
    const val MAX_DEVICE_STEPS = 16
    private const val VERSION = "v1"
    private const val MAX_CHARS = 8_192
    private val repair = RoutineStep.DeviceAction(null, MacroStepPolicy(7))

    fun merge(saved: List<RoutineStep>, enabled: List<RoutineStep.BuiltIn>): List<RoutineStep> {
        val retained = saved.filter { it is RoutineStep.DeviceAction || it in enabled }
        return retained + enabled.filterNot(retained::contains)
    }

    fun encode(steps: List<RoutineStep>): String? {
        if (steps.none { it is RoutineStep.DeviceAction }) return null
        return buildList {
            add(VERSION)
            for (step in steps) add(when (step) {
                is RoutineStep.BuiltIn -> "builtin|${step.slot}"
                is RoutineStep.DeviceAction -> {
                    val binding = step.action?.let { DeviceAssignments.encode(listOf(it)) }.orEmpty()
                    "device|${step.policy.timeoutSeconds}|${step.policy.continueOnFailure}|$binding"
                }
            })
        }.joinToString("\n")
    }

    fun read(value: String?, builtIns: Set<String>): List<RoutineStep> = when (value) {
        null -> emptyList()
        else -> decode(value, builtIns) ?: listOf(repair)
    }

    /** Preserve positions and policy in exported profiles. Device and action IDs stay local. */
    fun portable(value: String, builtIns: Set<String>): String? = encode(read(value, builtIns).map { step ->
        if (step is RoutineStep.DeviceAction) step.copy(action = null) else step
    })

    private fun decode(value: String, builtIns: Set<String>): List<RoutineStep>? {
        if (value.length > MAX_CHARS) return null
        val lines = value.split('\n')
        if (lines.firstOrNull() != VERSION || lines.size > 1 + builtIns.size + MAX_DEVICE_STEPS) return null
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
                "device" -> {
                    if (fields.size != 4 || ++deviceSteps > MAX_DEVICE_STEPS) return null
                    val timeout = fields[1].toIntOrNull()?.takeIf { it in 1..MacroStepPolicy.MAX_TIMEOUT_SECONDS }
                        ?: return null
                    val keepGoing = fields[2].toBooleanStrictOrNull() ?: return null
                    val action = if (fields[3].isEmpty()) null else DeviceAssignments.decodeAction(fields[3]) ?: return null
                    RoutineStep.DeviceAction(action, MacroStepPolicy(timeout, keepGoing))
                }
                else -> return null
            }
        }.takeIf { deviceSteps > 0 }
    }
}
