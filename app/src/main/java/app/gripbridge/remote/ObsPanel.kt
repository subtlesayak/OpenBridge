package app.gripbridge.remote

import android.Manifest
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import app.gripbridge.BridgeService
import app.gripbridge.interop.SavedOutputDevices
import app.gripbridge.ui.UiKit
import app.gripbridge.ui.confirmDeviceRemoval
import app.gripbridge.ui.openAppPermissionSettings
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal class ObsPanel(
    private val activity: AppCompatActivity,
    private val ui: UiKit,
    parent: LinearLayout,
    private val service: () -> BridgeService?,
) {
    private val requestLocalNetwork = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!activity.isFinishing && !activity.isDestroyed) {
            if (granted) {
                Toast.makeText(activity, "Local network access allowed. Choose the OBS action again.", Toast.LENGTH_SHORT).show()
            } else {
                MaterialAlertDialogBuilder(activity).setTitle("OBS local network access is off")
                    .setMessage("Allow Nearby devices access for OpenBridge in system settings, then choose the OBS action again.")
                    .setNegativeButton("Close", null)
                    .setPositiveButton("Open app settings") { _, _ -> openAppPermissionSettings(activity) }
                    .show()
            }
        }
    }
    private val open = ui.action("Configure OBS") { service()?.let(::show) }
    private val feedback = ui.text("", secondary = true).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    init {
        ui.add(parent, open, 8)
        ui.add(parent, feedback)
    }

    fun render(service: BridgeService) {
        val action = if (service.obsAddress == null) "Configure OBS" else "OBS controls"
        if (open.text.toString() != action) open.text = action
        if (feedback.text.toString() != service.obsFeedback) feedback.text = service.obsFeedback
        feedback.visibility = if (service.obsFeedback.isBlank()) View.GONE else View.VISIBLE
    }

    private fun show(service: BridgeService) {
        val saved = service.obsAddress
        if (saved == null) {
            configure(service)
            return
        }
        val actions: List<Pair<String, () -> Unit>> = listOf(
            "Check recording status" to { execute(service, ObsAction.Status) },
            "Start recording" to { execute(service, ObsAction.Recording(true)) },
            "Stop recording" to { execute(service, ObsAction.Recording(false)) },
            "Switch program scene" to {
                namedAction("Switch program scene", "Scene name") { execute(service, ObsAction.Scene(it)) }
            },
            "Mute input" to { namedAction("Mute input", "Input name") { execute(service, ObsAction.Mute(it, true)) } },
            "Unmute input" to { namedAction("Unmute input", "Input name") { execute(service, ObsAction.Mute(it, false)) } },
            "Edit connection" to { configure(service) },
            "Forget connection" to {
                val impact = service.deviceRemovalImpact(SavedOutputDevices.obsRef(saved))
                val message = listOf("You’ll need the OBS password to add this connection again.", impact)
                    .filter(String::isNotBlank).joinToString("\n\n")
                confirmDeviceRemoval(activity, "OBS connection", message) {
                    if (this.service() === service && !service.forgetObs(saved)) {
                        Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_LONG).show()
                    }
                    this.service()?.let(::render)
                }
            },
        )
        MaterialAlertDialogBuilder(activity).setTitle("OBS Studio")
            .setItems(actions.map { it.first }.toTypedArray()) { _, choice -> actions[choice].second() }
            .setNegativeButton("Close", null).show()
    }

    private fun execute(service: BridgeService, action: ObsAction) {
        if (service.localNetworkPermissionRequired) {
            MaterialAlertDialogBuilder(activity).setTitle("Allow local network access")
                .setMessage("Allow access to reach OBS on your network, then select the OBS action again.")
                .setNegativeButton("Cancel", null)
                .setNeutralButton("App settings") { _, _ -> openAppPermissionSettings(activity) }
                .setPositiveButton("Allow access") { _, _ ->
                    requestLocalNetwork.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                }.show()
            return
        }
        service.testObs(action)
        render(service)
    }

    private fun configure(service: BridgeService) {
        val body = form()
        ui.add(body, ui.text("Enable the OBS WebSocket server and password authentication in OBS. Connect only on a network you trust.", secondary = true))
        val current = service.obsAddress
        val host = field(body, "Computer’s local IPv4 address", current?.ip.orEmpty(),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        val port = field(body, "Port", (current?.port ?: 4455).toString(), InputType.TYPE_CLASS_NUMBER)
        val password = field(body, "WebSocket password", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        password.isSaveEnabled = false
        dialog("OBS connection", body, "Save") {
            val address = ObsAddress.parse(host.text.toString(), port.text.toString().toIntOrNull() ?: 0)
            if (address == null) {
                host.error = "Enter a private IPv4 address and a valid port."
                return@dialog false
            }
            val secret = password.text.toString()
            if (secret.isBlank() || secret.length > 256) {
                password.error = "Enter the OBS WebSocket password."
                return@dialog false
            }
            if (!service.configureObs(address, secret)) {
                password.error = service.remoteFeedback.ifBlank { "Couldn’t save the OBS connection." }
                return@dialog false
            }
            password.text.clear()
            true
        }
    }

    private fun namedAction(title: String, label: String, send: (String) -> Unit) {
        val body = form()
        val input = field(body, label, "", InputType.TYPE_CLASS_TEXT)
        dialog(title, body, "Send") {
            val value = input.text.toString().trim()
            if (value.isEmpty() || value.length > 256 || value.any(Char::isISOControl)) {
                input.error = "Enter the name shown in OBS."
                false
            } else {
                send(value)
                true
            }
        }
    }

    private fun form() = ui.column().apply { setPaddingRelative(ui.dp(24), 0, ui.dp(24), ui.dp(12)) }

    private fun field(parent: LinearLayout, label: String, value: String, type: Int): EditText {
        val input = EditText(activity).apply {
            id = View.generateViewId()
            inputType = type
            setSingleLine()
            setText(value)
        }
        ui.add(parent, ui.text(label).apply { labelFor = input.id }, 8)
        ui.add(parent, input)
        return input
    }

    private fun dialog(title: String, body: LinearLayout, action: String, submit: () -> Boolean) {
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(title).setView(body)
            .setNegativeButton("Cancel", null).setPositiveButton(action, null).create()
        dialog.show()
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener { if (submit()) dialog.dismiss() }
    }

    private fun error(message: String) {
        MaterialAlertDialogBuilder(activity).setMessage(message).setPositiveButton("Close", null).show()
    }
}
