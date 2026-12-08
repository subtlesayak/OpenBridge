package app.gripbridge.ui

import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import app.gripbridge.BridgeService
import app.gripbridge.interop.Action
import app.gripbridge.interop.Device
import app.gripbridge.interop.DeviceDirectory
import app.gripbridge.interop.DeviceAssignments
import app.gripbridge.interop.Gesture
import app.gripbridge.interop.Trigger
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Renders registered controls and target capabilities without knowing the adapters. */
internal class DeviceAssignmentPanel(
    private val activity: AppCompatActivity,
    private val ui: UiKit,
    private val bridge: () -> BridgeService?,
    private val legacySummary: (BridgeService, Device, Trigger) -> String,
    private val legacyEdit: (BridgeService, Device, Trigger) -> Unit,
    private val deviceOptions: (BridgeService, Device, LinearLayout) -> Unit,
    private val testControls: () -> Unit,
) {
    private lateinit var rows: LinearLayout
    private var previous = emptyList<Device>()

    fun build(parent: LinearLayout) {
        rows = ui.column()
        ui.add(parent, rows, 8)
    }

    fun render(service: BridgeService): Boolean {
        val inputs = service.registeredDevices().devices.filter { it.capabilities.controls.isNotEmpty() }.sortedBy { it.label }
        if (inputs != previous) {
            previous = inputs
            rows.removeAllViews()
            for (device in inputs) {
                ui.add(rows, ui.action(device.label) { showDevice(device) }, 4)
            }
        }
        return inputs.isNotEmpty()
    }

    fun showDevice(device: Device, forget: (() -> Unit)? = null) {
        val service = bridge() ?: return
        val current = service.registeredDevices().find(device.id) ?: return
        val body = ui.column().apply { setPaddingRelative(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(16)) }
        deviceOptions(service, current, body)
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(current.label)
            .setView(ScrollView(activity).apply { addView(body) })
            .setPositiveButton("Test controls") { _, _ -> testControls() }
            .setNegativeButton("Done", null)
            .apply { if (forget != null) setNeutralButton("Forget") { _, _ -> forget() } }
            .create()
        for ((control, trigger) in DeviceAssignments.triggers(current)) {
            val name = if (control.gestures.size == 1) control.label else "${control.label} · ${gestureLabel(trigger.gesture)}"
            val summary = summary(service, current, trigger)
            ui.add(body, ui.action("$name\n$summary") {
                dialog.dismiss()
                chooseAction(current, trigger, name)
            }, 4)
        }
        dialog.show()
    }

    fun chooseAction(device: Device, trigger: Trigger, label: String) {
        val service = bridge() ?: return
        val directory = service.registeredDevices()
        val input = directory.find(device.id) ?: return
        if (!service.supportsDeviceAssignments(input)) {
            legacyEdit(service, input, trigger)
            return
        }
        val profile = service.activeRemoteProfile
        val draft = service.deviceAssignment(trigger).toMutableList()
        val body = ui.column().apply { setPaddingRelative(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(16)) }
        val outputs = ui.column()
        ui.add(body, outputs)
        val add = ui.action("Add output") { }
        ui.add(body, add, 8)
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(label)
            .setView(ScrollView(activity).apply { addView(body) })
            .setPositiveButton("Save", null)
            .setNeutralButton("Edit profile mapping") { _, _ ->
                if (bridge() === service && service.activeRemoteProfile == profile) legacyEdit(service, input, trigger)
            }
            .setNegativeButton("Cancel", null)
            .create()

        fun available() = service.availableDeviceActions(trigger)
        fun refresh() {
            outputs.removeAllViews()
            if (draft.isEmpty()) ui.add(outputs, ui.text("Using the profile mapping.", secondary = true))
            val targets = service.registeredDevices()
            val capabilities = available()
            for ((index, action) in draft.withIndex()) {
                val device = targets.find(action.device)
                val choices = capabilities.entries.firstOrNull { it.key.id == action.device }?.value.orEmpty()
                ui.add(outputs, ui.action(actionSummary(targets, action)) {
                    val labels = listOf("Remove output") + choices.map { it.label }
                    MaterialAlertDialogBuilder(activity).setTitle(device?.label ?: "Saved output")
                        .setItems(labels.toTypedArray()) { _, selection ->
                            if (selection == 0) draft.removeAt(index)
                            else draft[index] = Action(action.device, choices[selection - 1].id)
                            refresh()
                        }.setNegativeButton("Cancel", null).show()
                }, 4)
            }
            add.isEnabled = draft.size < DeviceAssignments.MAX_OUTPUTS &&
                capabilities.keys.any { candidate -> draft.none { it.device == candidate.id } }
        }

        add.setOnClickListener {
            val choices = available().filterKeys { candidate -> draft.none { it.device == candidate.id } }.entries.toList()
            val duplicateNames = choices.groupingBy { it.key.label }.eachCount()
            val names = choices.map { (device, _) ->
                if (duplicateNames.getValue(device.label) == 1) device.label else "${device.label} · ${device.id.value.takeLast(4)}"
            }
            MaterialAlertDialogBuilder(activity).setTitle("Choose output").setItems(names.toTypedArray()) { _, index ->
                val (device, actions) = choices[index]
                MaterialAlertDialogBuilder(activity).setTitle(device.label)
                    .setItems(actions.map { it.label }.toTypedArray()) { _, selected ->
                        draft += Action(device.id, actions[selected].id)
                        refresh()
                    }.setNegativeButton("Cancel", null).show()
            }.setNegativeButton("Cancel", null).show()
        }
        refresh()
        dialog.show()
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (bridge() !== service || service.activeRemoteProfile != profile) {
                Toast.makeText(activity, "The profile changed. Open the assignment again.", Toast.LENGTH_LONG).show()
            } else if (service.setDeviceAssignment(trigger, draft.toList())) {
                dialog.dismiss()
            } else {
                Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun summary(service: BridgeService, device: Device, trigger: Trigger): String {
        val assignments = service.deviceAssignment(trigger)
        if (assignments.isEmpty()) return legacySummary(service, device, trigger)
        return summary(service.registeredDevices(), assignments)
    }

    fun summary(targets: DeviceDirectory, assignments: List<Action>): String =
        assignments.joinToString("\n") { actionSummary(targets, it) }

    private fun actionSummary(targets: DeviceDirectory, assignment: Action): String {
        val output = targets.find(assignment.device) ?: return "Assigned device unavailable"
        val action = output.capabilities.actions.firstOrNull { it.id == assignment.id }
        return "${action?.label ?: "Action unavailable"} · ${output.label}"
    }

    private fun gestureLabel(gesture: Gesture) = when (gesture) {
        Gesture.ACTIVATE -> "Single press"
        Gesture.DOUBLE_PRESS -> "Double press"
        Gesture.TRIPLE_PRESS -> "Triple press"
        Gesture.LONG_PRESS -> "Long press"
    }
}
