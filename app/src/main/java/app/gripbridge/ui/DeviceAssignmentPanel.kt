package app.gripbridge.ui

import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import app.gripbridge.BridgeService
import app.gripbridge.R
import app.gripbridge.interop.Action
import app.gripbridge.interop.ActionCapability
import app.gripbridge.interop.Device
import app.gripbridge.interop.DeviceDirectory
import app.gripbridge.interop.DeviceAssignments
import app.gripbridge.interop.Gesture
import app.gripbridge.interop.InputDelivery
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
    private val testControls: (Device) -> Unit,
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
                val title = if (device.enabled) device.label else "${device.label}\nOff"
                ui.add(rows, ui.action(title) { showDevice(device) }, 4)
            }
        }
        return inputs.isNotEmpty()
    }

    fun showDevice(device: Device, forget: (() -> Unit)? = null) {
        val service = bridge() ?: return
        val current = service.registeredDevices().find(device.id) ?: return
        val body = ui.column().apply { setPaddingRelative(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(16)) }
        current.inputDeliveryHint()?.let { ui.add(body, ui.text(it, secondary = true), 6) }
        deviceOptions(service, current, body)
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(current.label)
            .setView(ScrollView(activity).apply { addView(body) })
            .setNegativeButton("Done", null)
            .apply {
                if (current.enabled) setPositiveButton("Test controls") { _, _ -> testControls(current) }
                if (forget != null) setNeutralButton("Forget") { _, _ -> forget() }
            }
            .create()
        for ((control, trigger) in DeviceAssignments.triggers(current)) {
            val name = if (control.gestures.size == 1) control.label else "${control.label} · ${trigger.gesture.gestureLabel()}"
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
                ui.add(outputs, ui.action(DeviceAssignments.actionLabel(targets, action)) {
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
            chooseDeviceAction(activity, available().filterKeys { candidate -> draft.none { it.device == candidate.id } }) {
                draft += it
                refresh()
            }
        }
        refresh()
        dialog.show()
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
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
        if (assignments.isEmpty()) return legacySummary(service, device, trigger)
        return summary(service.registeredDevices(), assignments)
    }

    fun summary(targets: DeviceDirectory, assignments: List<Action>): String =
        assignments.joinToString("\n") { DeviceAssignments.actionLabel(targets, it) }
}

internal fun Gesture.gestureLabel() = when (this) {
    Gesture.ACTIVATE -> "Single press"
    Gesture.DOUBLE_PRESS -> "Double press"
    Gesture.TRIPLE_PRESS -> "Triple press"
    Gesture.LONG_PRESS -> "Long press"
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
    available: Map<Device, List<ActionCapability>>,
    select: (Action) -> Unit,
) {
    val choices = available.entries.toList()
    if (choices.isEmpty()) {
        Toast.makeText(activity, "No device actions available. Add an output in Devices.", Toast.LENGTH_LONG).show()
        return
    }
    val duplicates = choices.groupingBy { it.key.label }.eachCount()
    val names = choices.map { (device, _) ->
        if (duplicates.getValue(device.label) == 1) device.label else "${device.label} · ${device.id.value.takeLast(4)}"
    }
    MaterialAlertDialogBuilder(activity).setTitle("Choose output").setItems(names.toTypedArray()) { _, index ->
        val (device, actions) = choices[index]
        MaterialAlertDialogBuilder(activity).setTitle(device.label)
            .setItems(actions.map { it.label }.toTypedArray()) { _, selected ->
                select(Action(device.id, actions[selected].id))
            }.setNegativeButton("Cancel", null).show()
    }.setNegativeButton("Cancel", null).show()
}
