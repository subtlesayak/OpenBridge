package app.gripbridge.ui

import android.view.View
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import app.gripbridge.BridgeService
import app.gripbridge.BridgeService.IdentifiedControl.Watch
import app.gripbridge.interop.LegacyDeviceRegistrations
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal class CasioSetupPanel(
    private val activity: AppCompatActivity,
    private val ui: UiKit,
    private val startBridge: () -> Unit,
    private val chooseWatch: () -> Unit,
    private val assignWatchButton: (Watch) -> Unit,
    private val describeAssignment: (Watch) -> String,
) {
    private var dialog: AlertDialog? = null
    private var refresh: (() -> Unit)? = null

    fun show(service: BridgeService) {
        if (dialog?.isShowing == true) return
        val body = ui.column().apply { setPadding(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(12)) }
        val step = ui.text("", secondary = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val assignment = ui.text("", secondary = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        var testWatch: String? = null
        var testProfile: String? = null
        var knownWatch: String? = null
        var watchName: String? = null
        var press: Watch? = null

        fun stopTest() {
            if (testWatch != null) service.stopInputIdentification(clearResults = true)
            testWatch = null
            testProfile = null
        }

        val select = ui.action("Choose paired watch", onClick = chooseWatch)
        val next = ui.action("Start bridge", primary = true) {
            when {
                service.hasPermissions() && service.bluetoothEnabled &&
                    service.savedCasioWatchAddress != null && service.casioWatchAddress == null -> {
                    if (!service.setCasioWatchEnabled(true)) Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_LONG).show()
                }
                !service.hasPermissions() || !service.bluetoothEnabled || !service.active -> startBridge()
                testWatch == null -> {
                    val watch = service.casioWatchAddress ?: return@action
                    val device = service.registeredDevices()[LegacyDeviceRegistrations.watchRef(watch)] ?: return@action
                    if (service.startInputIdentification(device.id)) {
                        testWatch = watch
                        testProfile = service.activeRemoteProfile.id
                    } else {
                        Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_SHORT).show()
                    }
                }
                else -> press?.let(assignWatchButton)
            }
            render()
        }

        ui.add(body, step)
        ui.add(body, select, 12)
        ui.add(body, assignment, 12)
        ui.add(body, next, 12)

        refresh = {
            val address = service.casioWatchAddress
            val saved = service.savedCasioWatchAddress
            if (testWatch != null && (address != testWatch ||
                    service.activeRemoteProfile.id != testProfile || !service.inputIdentificationActive)) stopTest()
            val listening = testWatch != null
            if (saved != knownWatch && service.hasPermissions()) {
                knownWatch = saved
                watchName = try {
                    service.pairedCasioWatches().firstOrNull { it.address == saved }?.name
                } catch (_: SecurityException) {
                    null
                }
            }
            press = (service.identifiedControl as? Watch).takeIf { listening }
            val detected = press
            val instruction = when {
                !service.hasPermissions() -> "Allow Nearby devices access to find your watch."
                !service.bluetoothEnabled -> "Turn on Bluetooth to use your watch."
                saved == null -> "Choose your watch. If it’s missing, pair it in Android’s Bluetooth settings first."
                address == null -> "${watchName ?: "Casio watch"} is off. Turn it on to use its saved assignments."
                !service.active -> "${watchName ?: "Casio watch"} selected. Start the bridge to listen."
                !listening -> "Test a watch button before choosing what it does."
                detected != null -> "${detected.label} detected. Actions are paused until you finish setup."
                watchName?.contains("ABL-100", ignoreCase = true) == true ->
                    "${service.casioListenerState}. Try a short press on the lower-right button. Hold lower-right for FIND or lower-left for CNCT."
                else -> "${service.casioListenerState}. Press a watch button and wait for OpenBridge to identify the gesture."
            }
            if (step.text.toString() != instruction) step.text = instruction
            select.visibility = if (service.hasPermissions() && service.bluetoothEnabled && !listening) View.VISIBLE else View.GONE
            val selectionLabel = if (saved == null) "Choose paired watch" else "Change watch"
            if (select.text.toString() != selectionLabel) select.text = selectionLabel
            val needsWatch = saved == null && service.hasPermissions() && service.bluetoothEnabled
            next.visibility = if (needsWatch || listening && detected == null) View.GONE else View.VISIBLE
            val nextLabel = when {
                !service.hasPermissions() -> "Allow Nearby devices"
                !service.bluetoothEnabled -> "Turn on Bluetooth"
                address == null && saved != null -> "Turn on watch"
                !service.active -> "Start bridge"
                detected == null -> "Test a watch button"
                else -> "Assign ${detected.label}"
            }
            if (next.text.toString() != nextLabel) next.text = nextLabel
            assignment.visibility = if (detected == null) View.GONE else View.VISIBLE
            val current = detected?.let(describeAssignment).orEmpty()
            if (assignment.text.toString() != current) assignment.text = current
        }
        val content = ScrollView(activity).apply { addView(body) }
        dialog = MaterialAlertDialogBuilder(activity).setTitle("Set up your Casio")
            .setView(content).setPositiveButton("Done", null).create().also { window ->
                window.setOnDismissListener {
                    stopTest()
                    refresh = null
                    dialog = null
                }
                window.show()
            }
        render()
    }

    fun render() { refresh?.invoke() }

    fun close() { dialog?.dismiss() }
}
