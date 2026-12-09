package app.gripbridge.ui

import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import app.gripbridge.BridgeService
import app.gripbridge.R
import app.gripbridge.interop.Action
import app.gripbridge.interop.ActionCapability
import app.gripbridge.interop.Control
import app.gripbridge.interop.Device
import app.gripbridge.interop.DeviceDirectory
import app.gripbridge.interop.DeviceAssignments
import app.gripbridge.interop.DeviceRole
import app.gripbridge.interop.Gesture
import app.gripbridge.interop.HandsFreePhone
import app.gripbridge.interop.InputDelivery
import app.gripbridge.interop.PortableDeviceAssignments
import app.gripbridge.interop.Trigger
import com.google.android.material.button.MaterialButton

/** Renders registered controls and target capabilities without knowing the adapters. */
internal class DeviceAssignmentPanel(
    private val activity: AppCompatActivity,
    private val ui: UiKit,
    private val bridge: () -> BridgeService?,
    private val legacySummary: (BridgeService, Device, Trigger) -> String?,
    private val legacyEdit: (BridgeService, Device, Trigger) -> Unit,
    private val deviceOptions: (BridgeService, Device, LinearLayout) -> Unit,
    private val testControls: (Device, () -> Unit) -> Unit,
    private val handsFreeControls: HandsFreeControls,
) {
    private lateinit var rows: LinearLayout
    private lateinit var restore: android.widget.Button
    private var previous = emptyList<Device>()

    fun build(parent: LinearLayout) {
        restore = ui.action("Restore imported assignments") { bridge()?.let(::showImported) }
            .apply { visibility = View.GONE }
        ui.add(parent, restore, 8)
        rows = ui.column()
        ui.add(parent, rows, 8)
    }

    fun render(service: BridgeService): Boolean {
        val pending = service.importedDeviceAssignments.size
        val restoreLabel = "Restore imported assignments ($pending)"
        if (restore.text.toString() != restoreLabel) restore.text = restoreLabel
        restore.visibility = if (pending > 0) View.VISIBLE else View.GONE
        val inputs = service.registeredDevices().listed(DeviceRole.INPUT)
        if (inputs != previous) {
            previous = inputs
            rows.removeAllViews()
            for (device in inputs) {
                val title = if (device.enabled) device.label else "${device.label}\nOff"
                ui.add(rows, ui.action(title) { showDevice(device) }, 4)
            }
        }
        return inputs.isNotEmpty()
    }

    fun showDevice(device: Device) = showDevice(device, emptySet())

    private fun showDevice(device: Device, openGroups: Set<String>) {
        val service = bridge() ?: return
        val current = service.registeredDevices().find(device.id) ?: return
        val expandedGroups = openGroups.toMutableSet()
        val body = form()
        ui.add(body, ui.text(current.label, UiKit.Type.section, bold = true).apply { isAccessibilityHeading = true })
        lateinit var dialog: ScrollableDialog
        if (current.enabled) ui.add(body, ui.action("Test controls", primary = true) {
            dialog.dismiss()
            testControls(current) { showDevice(current, expandedGroups) }
        }, 12)
        current.inputDeliveryHint()?.let { ui.add(body, ui.text(it, secondary = true), 6) }
        deviceOptions(service, current, body)
        val controls = DeviceAssignments.triggers(current).groupBy({ it.first }, { it.second })
        if (controls.values.any { it.size > 1 }) {
            ui.add(body, ui.text("Choose a control to see its press types and assignments.", secondary = true), 8)
        }
        val refreshLabels = mutableListOf<() -> Unit>()
        fun addControl(parent: LinearLayout, control: Control, triggers: List<Trigger>) {
            val ordered = triggers.sortedBy { it.gesture }
            val primary = ordered.first()
            val row = ui.action("") {
                if (ordered.size == 1) chooseAction(current, primary, control.label)
                else {
                    val profile = service.activeRemoteProfile
                    showChoiceDialog(activity, ui, "${control.label} press types", ordered, { trigger ->
                        "${trigger.gesture.label}\n${summary(service, current, trigger)}"
                    }) { trigger ->
                        if (bridge() === service && service.activeRemoteProfile == profile) {
                            chooseAction(current, trigger, controlLabel(control, trigger))
                        } else {
                            Toast.makeText(activity, "The profile changed. Choose the control again.", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            fun refreshLabel() {
                val primarySummary = summary(service, current, primary)
                val additional = ordered.drop(1).mapNotNull { trigger ->
                    val assignment = summary(service, current, trigger)
                    if (assignment == "Unassigned") null else "${trigger.gesture.label} · $assignment"
                }
                val label = if (additional.isEmpty()) "${control.label}\n$primarySummary"
                    else (listOf(control.label, "${primary.gesture.label} · $primarySummary") + additional).joinToString("\n")
                if (row.text.toString() != label) row.text = label
            }
            refreshLabel()
            refreshLabels += ::refreshLabel
            ui.add(parent, row, 4)
        }
        for ((group, entries) in controls.entries.groupBy { it.key.group }) {
            if (group == null) {
                for ((control, triggers) in entries) addControl(body, control, triggers)
                continue
            }
            fun groupLabel(): String {
                val assigned = entries.count { (_, triggers) -> triggers.any { service.deviceAssignment(it).isNotEmpty() } }
                return if (assigned == 0) group else "$group · $assigned assigned"
            }
            val expanded = group in expandedGroups
            val children = ui.column().apply {
                visibility = if (expanded) View.VISIBLE else View.GONE
                setPaddingRelative(ui.dp(12), 0, 0, 0)
            }
            fun populateGroup() {
                for ((control, triggers) in entries) addControl(children, control, triggers)
            }
            if (expanded) populateGroup()
            val toggle = ui.disclosure(groupLabel(), expanded) { }
            toggle.setOnClickListener {
                val open = children.visibility != View.VISIBLE
                if (open && children.childCount == 0) populateGroup()
                if (open) expandedGroups.add(group) else expandedGroups.remove(group)
                children.visibility = if (open) View.VISIBLE else View.GONE
                ui.setDisclosureExpanded(toggle, open)
            }
            refreshLabels += {
                val label = groupLabel()
                if (toggle.text.toString() != label) toggle.text = label
            }
            ui.add(body, toggle, 8)
            ui.add(body, children)
        }
        dialog = ScrollableDialog(activity, ui, body, closeLabel = "Done")
        dialog.show()
        body.viewTreeObserver.addOnWindowFocusChangeListener { focused ->
            if (focused && bridge() === service) refreshLabels.forEach { it() }
        }
    }

    fun chooseAction(device: Device, trigger: Trigger, label: String) {
        val service = bridge() ?: return
        val directory = service.registeredDevices()
        val input = directory.find(device.id) ?: return
        if (DeviceAssignments.control(input, trigger) == null) {
            Toast.makeText(activity, R.string.input_test_reconnect, Toast.LENGTH_LONG).show()
            return
        }
        if (!service.supportsDeviceAssignments(input)) {
            legacyEdit(service, input, trigger)
            return
        }
        val profile = service.activeRemoteProfile
        val draft = service.deviceAssignment(trigger).toMutableList()
        val body = form()
        val outputs = ui.column()
        ui.add(body, outputs)
        val add = ui.action("Add output") { }
        ui.add(body, add, 8)
        val availability = ui.text("", secondary = true).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        ui.add(body, availability, 4)
        if (!service.shareRoutinesAcrossRemotes) {
            ui.add(body, ui.text("Actions in use are hidden. Change Action sharing under Assignments → Assignment options.",
                secondary = true), 4)
        }
        val handsFree = ui.column()
        ui.add(body, handsFree)
        val dialog = ScrollableDialog(activity, ui, body, title = label, saveLabel = "Save")
        val default = legacySummary(service, input, trigger)
        if (default != null) ui.add(body, ui.action("Edit profile default") {
            if (bridge() === service && service.activeRemoteProfile == profile) {
                dialog.dismiss()
                legacyEdit(service, input, trigger)
            }
        }, 8)

        fun available() = service.availableDeviceActions(trigger)
        fun refresh() {
            outputs.removeAllViews()
            handsFree.removeAllViews()
            if (draft.isEmpty()) ui.add(outputs, ui.text(default ?: "Unassigned", secondary = true))
            val targets = service.registeredDevices()
            val capabilities = available()
            for ((index, action) in draft.withIndex()) {
                val device = targets.find(action.device)
                val choices = capabilities.entries.firstOrNull { it.key.id == action.device }?.value.orEmpty()
                ui.add(outputs, ui.action(DeviceAssignments.actionLabel(targets, action)) {
                    showChoiceDialog(activity, ui, device?.label ?: "Saved output", listOf(null) + choices,
                        { it?.label ?: "Remove output" }) { choice ->
                        if (choice == null) draft.removeAt(index)
                        else draft[index] = Action(action.device, choice.id)
                        refresh()
                    }
                }, 4)
            }
            if (draft == service.deviceAssignment(trigger)) handsFreeControls.addTo(handsFree, service, trigger)
            else if (draft.any { targets.ref(it.device) == HandsFreePhone.ref }) {
                ui.add(handsFree, ui.text("Save this assignment, then reopen the control to arm it.", secondary = true), 8)
            }
            add.isEnabled = draft.size < DeviceAssignments.MAX_OUTPUTS &&
                capabilities.keys.any { candidate -> draft.none { it.device == candidate.id } }
            availability.text = when {
                add.isEnabled -> ""
                draft.size == DeviceAssignments.MAX_OUTPUTS -> "Remove an output to add another."
                capabilities.isNotEmpty() -> "Each output can run one action for this control. Tap an added action to change or remove it."
                else -> "No more actions are available. You can add an output in Devices."
            }
            availability.visibility = if (add.isEnabled) View.GONE else View.VISIBLE
        }

        add.setOnClickListener {
            chooseDeviceAction(activity, ui, available().filterKeys { candidate -> draft.none { it.device == candidate.id } }) {
                draft += it
                refresh()
            }
        }
        refresh()
        dialog.show()
        dialog.saveButton.setOnClickListener {
            if (bridge() !== service || service.activeRemoteProfile != profile) {
                Toast.makeText(activity, "The profile changed. Open the assignment again.", Toast.LENGTH_LONG).show()
            } else if (service.setDeviceAssignment(trigger, draft.toList())) {
                dialog.dismiss()
                if (service.inputIdentificationTarget == trigger.device && service.inputIdentificationActive) {
                    Toast.makeText(activity, R.string.input_test_assignment_saved, Toast.LENGTH_LONG).show()
                }
            } else {
                Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun summary(service: BridgeService, device: Device, trigger: Trigger): String {
        val assignments = service.deviceAssignment(trigger)
        if (assignments.isEmpty()) return legacySummary(service, device, trigger) ?: "Unassigned"
        return summary(service.registeredDevices(), assignments)
    }

    fun summary(targets: DeviceDirectory, assignments: List<Action>): String =
        assignments.joinToString("\n") { DeviceAssignments.actionLabel(targets, it) }

    private fun showImported(service: BridgeService) {
        val profile = service.activeRemoteProfile
        val imports = service.importedDeviceAssignments
        val body = form()
        ui.add(body, ui.text("Choose a control and outputs on this phone.", UiKit.Type.small, secondary = true))
        lateinit var dialog: ScrollableDialog
        for (binding in imports) {
            val outputs = binding.actions.joinToString { it.label }
            ui.add(body, ui.action("${binding.input} · ${binding.controlLabel}\n$outputs") {
                if (bridge() === service && service.activeRemoteProfile == profile) {
                    val inputs = service.registeredDevices().listed(DeviceRole.INPUT)
                    if (inputs.none { it.enabled }) {
                        Toast.makeText(activity, "Add or turn on an input in Devices first.", Toast.LENGTH_LONG).show()
                    } else {
                        dialog.dismiss()
                        chooseImportedInput(service, binding, inputs.filter { it.enabled })
                    }
                }
            }, 8)
        }
        dialog = ScrollableDialog(activity, ui, body, title = "Imported assignments", closeLabel = "Done")
        dialog.show()
    }

    private fun chooseImportedInput(
        service: BridgeService,
        binding: PortableDeviceAssignments.Binding,
        inputs: List<Device>,
    ) {
        val profile = service.activeRemoteProfile
        val ordered = inputs.sortedBy { it.label != binding.input }
        showChoiceDialog(activity, ui, "Choose an input", ordered, Device::label) { input ->
            if (bridge() !== service || service.activeRemoteProfile != profile) return@showChoiceDialog
            val triggers = DeviceAssignments.triggers(input).sortedBy { (_, trigger) ->
                trigger.control != binding.control || trigger.gesture != binding.gesture
            }
            showChoiceDialog(activity, ui, "Choose a control", triggers, { (control, trigger) ->
                controlLabel(control, trigger)
            }) { (control, trigger) ->
                if (bridge() === service && service.activeRemoteProfile == profile) {
                    rebindOutputs(service, binding, trigger, controlLabel(control, trigger))
                }
            }
        }
    }

    private fun rebindOutputs(service: BridgeService, binding: PortableDeviceAssignments.Binding, trigger: Trigger, label: String) {
        val profile = service.activeRemoteProfile
        val previous = service.deviceAssignment(trigger)
        val draft = MutableList<Action?>(binding.actions.size) { null }
        val body = form()
        val message = ui.text(if (previous.isEmpty()) "Choose an output for each imported action."
            else "Saving replaces the action currently assigned to this control.", secondary = true)
        ui.add(body, message)
        val dialog = ScrollableDialog(activity, ui, body, title = label,
            saveLabel = if (previous.isEmpty()) "Save" else "Replace assignment")
        for ((index, output) in binding.actions.withIndex()) {
            val button = ui.action("${output.label} · ${output.device}\nChoose output") { }
            button.setOnClickListener {
                if (bridge() !== service || service.activeRemoteProfile != profile) return@setOnClickListener
                val used = draft.filterIndexed { other, _ -> other != index }.mapNotNull { it?.device }.toSet()
                val available = service.availableDeviceActions(trigger).filterKeys { it.id !in used }
                val matches = available.mapValues { (_, choices) -> choices.filter { it.id == output.action } }
                    .filterValues { it.isNotEmpty() }
                val ordered = (matches.ifEmpty { available }).entries.sortedBy { it.key.label != output.device }
                    .associate { it.toPair() }
                chooseDeviceAction(activity, ui, ordered, title = if (matches.isEmpty()) "Choose a replacement action"
                    else "Choose an output for ${output.label}") { action ->
                    draft[index] = action
                    button.text = DeviceAssignments.actionLabel(service.registeredDevices(), action)
                    dialog.saveButton.isEnabled = draft.all { it != null }
                }
            }
            ui.add(body, button, 8)
        }
        dialog.show()
        dialog.saveButton.apply {
            isEnabled = false
            setOnClickListener {
                if (bridge() !== service || service.activeRemoteProfile != profile || service.deviceAssignment(trigger) != previous) {
                    Toast.makeText(activity, "The assignment changed. Open the imported assignment again.", Toast.LENGTH_LONG).show()
                } else if (service.setDeviceAssignment(trigger, draft.filterNotNull(), restored = binding)) {
                    dialog.dismiss()
                    render(service)
                } else {
                    Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun form() = ui.column().apply { setPaddingRelative(ui.dp(24), ui.dp(16), ui.dp(24), ui.dp(16)) }
}

private fun controlLabel(control: Control, trigger: Trigger): String =
    if (control.gestures.size == 1) control.label else "${control.label} · ${trigger.gesture.label}"

internal fun confirmDeviceRemoval(activity: AppCompatActivity, label: String, impact: String = "", forget: () -> Unit) {
    val ui = UiKit(activity)
    val body = ui.column().apply { setPaddingRelative(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(16)) }
    ui.add(body, ui.text("OpenBridge will remove the saved connection. Add the same device again to recover its assignments and routine steps."))
    if (impact.isNotBlank()) ui.add(body, ui.text(impact, secondary = true), 12)
    val dialog = ScrollableDialog(activity, ui, body, title = "Forget $label?", saveLabel = "Forget")
    dialog.show()
    dialog.saveButton.setOnClickListener {
        dialog.dismiss()
        forget()
    }
}

internal fun Device.inputDeliveryHint(): String? {
    if (!enabled) return "Turn on this input to use its controls."
    return when (capabilities.inputDelivery) {
        InputDelivery.APP_IN_FOCUS -> "Keep OpenBridge in front to use these controls."
        InputDelivery.PHONE_BUTTONS -> "Use the phone buttons in Devices → Outputs."
        InputDelivery.BRIDGE_RUNNING -> "Keep the bridge on to receive presses in the background or while the phone is locked."
        InputDelivery.COMPANION_FORWARDING -> "Keep the bridge on and enable gesture forwarding in the companion app."
        null -> null
    }
}

internal fun chooseDeviceAction(
    activity: AppCompatActivity,
    ui: UiKit,
    available: Map<Device, List<ActionCapability>>,
    title: String = "Choose an action",
    more: Pair<String, () -> Unit>? = null,
    select: (Action) -> Unit,
) {
    val choices = available.entries.toList()
    if (choices.isEmpty() && more == null) {
        Toast.makeText(activity, "No device actions available. Add an output in Devices.", Toast.LENGTH_LONG).show()
        return
    }
    val duplicates = choices.groupingBy { it.key.label }.eachCount()
    val body = ui.column().apply { setPaddingRelative(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(16)) }
    lateinit var dialog: ScrollableDialog
    val groups = mutableListOf<Pair<MaterialButton, LinearLayout>>()
    for ((device, actions) in choices) {
        val name = if (duplicates.getValue(device.label) == 1) device.label else "${device.label} · ${device.id.value.takeLast(4)}"
        val list = ui.column().apply { visibility = if (choices.size == 1) View.VISIBLE else View.GONE }
        val header = ui.disclosure(name, expanded = choices.size == 1) {
            val expand = list.visibility != View.VISIBLE
            for ((group, content) in groups) {
                val show = content == list && expand
                content.visibility = if (show) View.VISIBLE else View.GONE
                ui.setDisclosureExpanded(group, show)
            }
        }
        groups += header to list
        ui.add(body, header, 8)
        ui.add(body, list)
        for (capability in actions) ui.add(list, ui.action(capability.label) {
            dialog.dismiss()
            select(Action(device.id, capability.id))
        }.apply { contentDescription = "${capability.label} on $name" }, 4)
    }
    if (more != null) ui.add(body, ui.action(more.first) {
        dialog.dismiss()
        more.second()
    }, 12)
    dialog = ScrollableDialog(activity, ui, body, title = title)
    dialog.show()
}
