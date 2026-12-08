package app.gripbridge.interop

/** Local profile values use registered IDs, never transport addresses or credentials. */
internal object DeviceAssignments {
    private const val PREFIX = "device_assignment_v2_"
    private const val LEGACY_PREFIX = "device_assignment_v1_"
    const val MAX_OUTPUTS = 16
    private val identifier = Regex("[A-Za-z0-9_.:-]{1,128}")

    private fun suffix(trigger: Trigger) = "${trigger.device.value}|${trigger.control.value}|${trigger.gesture.name}"
    fun key(trigger: Trigger): String = PREFIX + suffix(trigger)
    fun legacyKey(trigger: Trigger): String = LEGACY_PREFIX + suffix(trigger)

    fun source(key: String): DeviceId? = assignmentSuffix(key)?.substringBefore('|')
        ?.takeIf { identifier.matches(it) }?.let(::DeviceId)

    private fun assignmentSuffix(key: String): String? = when {
        key.startsWith(PREFIX) -> key.removePrefix(PREFIX)
        key.startsWith(LEGACY_PREFIX) -> key.removePrefix(LEGACY_PREFIX)
        else -> null
    }

    fun encode(actions: List<Action>): String = actions.joinToString("\n") { "${it.device.value}|${it.id.value}" }

    fun decodeAction(value: String): Action? {
        val fields = value.split('|')
        if (fields.size != 2 || fields.any { !identifier.matches(it) }) return null
        return Action(DeviceId(fields[0]), ActionId(fields[1]))
    }

    fun decode(value: String?): List<Action> {
        if (value.isNullOrEmpty() || value.length > 258 * MAX_OUTPUTS) return emptyList()
        val lines = value.split('\n')
        if (lines.size > MAX_OUTPUTS) return emptyList()
        val actions = lines.map { decodeAction(it) ?: return emptyList() }
        return actions.takeIf { it.map(Action::device).distinct().size == it.size }.orEmpty()
    }

    fun localKeys(values: Map<String, *>): Set<String> = values.keys.filterTo(mutableSetOf()) { key ->
        val suffix = assignmentSuffix(key)
        suffix != null && decode(values[key] as? String).isNotEmpty() &&
            (key.startsWith(PREFIX) || PREFIX + suffix !in values)
    }

    fun triggers(device: Device): List<Pair<Control, Trigger>> = device.capabilities.controls.flatMap { control ->
        control.gestures.map { gesture -> control to Trigger(device.id, control.id, gesture) }
    }

    fun control(device: Device, trigger: Trigger): Control? = device.capabilities.controls.firstOrNull {
        device.id == trigger.device && it.id == trigger.control && trigger.gesture in it.gestures
    }

    fun endpoints(devices: Collection<Device>): Map<Device, List<ActionCapability>> = devices
        .filter { it.capabilities.actions.any { action -> !action.requiresConfiguration } }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, Device::label).thenBy { it.id.value })
        .associateWith { it.capabilities.actions.filterNot(ActionCapability::requiresConfiguration) }

    fun actionLabel(directory: DeviceDirectory, action: Action?): String {
        if (action == null) return "Reassign device action"
        val output = directory.find(action.device) ?: return "Assigned device unavailable"
        val capability = output.capabilities.actions.firstOrNull { it.id == action.id }
        return "${capability?.label ?: "Action unavailable"} · ${output.label}"
    }
}
