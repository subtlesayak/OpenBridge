package app.gripbridge.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.hardware.input.InputManager
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import app.gripbridge.BridgeService
import app.gripbridge.mic.MicUsbPanel
import app.gripbridge.remote.AndroidGamepadInput
import app.gripbridge.remote.ObsPanel
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal class DeviceConnectionsPanel(
    private val activity: AppCompatActivity,
    ui: UiKit,
    inputs: LinearLayout,
    outputs: LinearLayout,
    bridge: () -> BridgeService?,
    pairedControls: () -> Unit,
    setupWatch: () -> Unit,
    buildSonyInput: (LinearLayout) -> Unit,
    configureController: (keyboard: Boolean) -> Unit,
    chooseComputer: () -> Unit,
    choosePlayer: () -> Unit,
    startBridge: () -> Unit,
    testGadgetbridge: () -> Unit,
) {
    private val watchCard = ui.card(inputs, "Casio watch")
    private val watchStatus = ui.statusRow(watchCard, "Watch listener")
    init { buildSonyInput(inputs) }
    private val gamepadCard = ui.card(inputs, "Gamepads and keyboards")
    private val gamepadStatus = ui.text("No gamepads or keyboards connected", secondary = true)
    private val gadgetbridge = GadgetbridgePanel(activity, ui, bridge, startBridge, testGadgetbridge)
    private val gadgetbridgeCard = ui.card(inputs, "Gadgetbridge watch")
    private val gadgetbridgeStatus = ui.text("", secondary = true)
    private val phoneCard = ui.card(outputs, "Phone media")
    private val playerStatus = ui.statusRow(phoneCard, "Selected player")
    private val mediaAccess = ui.action("Allow media access") { openSettings(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) }
    private val desktopCard = ui.card(outputs, "Computer media")
    private val computerStatus = ui.statusRow(desktopCard, "Bluetooth link")
    private val desktopLink = ui.action("Connect computer") {
        bridge()?.let { service ->
            if (service.desktopConnected || service.desktopConnecting) service.disconnectDesktop()
            else service.connectDesktop()
        }
    }
    private val obsCard = ui.card(outputs, "OBS Studio")
    private val obsStatus = ui.statusRow(obsCard, "WebSocket endpoint")
    private val obs = ObsPanel(activity, ui, obsCard, bridge)
    private val microphone = MicUsbPanel(activity, ui, outputs, bridge)
    val computerSetupView get() = desktopCard.parent as View
    val obsSetupView get() = obsCard.parent as View
    val microphoneSetupView get() = microphone.setupView

    init {
        (watchCard.parent as View).visibility = View.GONE
        (gamepadCard.parent as View).visibility = View.GONE
        (gadgetbridgeCard.parent as View).visibility = View.GONE
        (desktopCard.parent as View).visibility = View.GONE
        (obsCard.parent as View).visibility = View.GONE
        ui.add(watchCard, ui.action("Manage Casio watch", onClick = setupWatch), 8)
        ui.add(gamepadCard, gamepadStatus)
        ui.add(gamepadCard, ui.action("Assign gamepad buttons") { configureController(false) }, 8)
        ui.add(gamepadCard, ui.action("Assign keyboard keys") { configureController(true) }, 8)
        ui.add(gamepadCard, ui.action("Bluetooth settings") { openSettings(Settings.ACTION_BLUETOOTH_SETTINGS) }, 8)
        ui.add(gadgetbridgeCard, gadgetbridgeStatus)
        ui.add(gadgetbridgeCard, ui.action("Manage Gadgetbridge watch", onClick = gadgetbridge::configure), 8)
        ui.add(inputs, ui.action("Controls in use", onClick = pairedControls), 8)

        ui.add(phoneCard, ui.action("Choose player", onClick = choosePlayer), 8)
        ui.add(phoneCard, ui.action("Phone audio devices") {
            bridge()?.let(::showPhoneAudioDevices)
        }, 8)
        ui.add(phoneCard, mediaAccess, 8)
        ui.row(desktopCard, ui.action("Choose computer", onClick = chooseComputer), desktopLink)
    }

    fun render(
        service: BridgeService,
        refreshInputs: Boolean,
        showComputer: Boolean,
        showObs: Boolean,
        showMic: Boolean,
    ) {
        if (refreshInputs) {
            (watchCard.parent as View).visibility = if (service.casioWatchAddress != null) View.VISIBLE else View.GONE
            watchStatus.update(service.casioListenerState)
            (gadgetbridgeCard.parent as View).visibility = if (service.gadgetbridgeEnabled) View.VISIBLE else View.GONE
            gadgetbridgeStatus.update(gadgetbridge.setupStatus(service))
            val names = AndroidGamepadInput.connectedControls(activity.getSystemService(InputManager::class.java))
                .map { it.name }.distinct()
            (gamepadCard.parent as View).visibility = if (names.isEmpty()) View.GONE else View.VISIBLE
            gamepadStatus.update(names.joinToString("\n") +
                if (service.active) "\nReady while OpenBridge is in focus." else "\nBridge off")
        }
        playerStatus.update(service.mediaTarget?.let(service::mediaTargetLabel) ?: "No player selected")
        mediaAccess.visibility = if (service.mediaAccessGranted) View.GONE else View.VISIBLE
        computerSetupView.visibility =
            if (showComputer || service.desktopAddress != null || service.desktopConnected || service.desktopConnecting) View.VISIBLE else View.GONE
        computerStatus.update(when {
            service.desktopNeedsAssignment -> "Reassign computer"
            service.desktopAddress == null -> "No computer selected"
            !service.active -> "${service.desktopName ?: "Selected computer"} · Bridge off"
            !service.remoteUsesDesktop -> "The current profile has no computer media actions"
            else -> service.desktopStatus
        })
        desktopLink.update(when {
            service.desktopConnected -> "Disconnect"
            service.desktopConnecting -> "Cancel connection"
            else -> "Connect"
        })
        desktopLink.isEnabled = service.active && service.remoteUsesDesktop && service.desktopAddress != null
        obsSetupView.visibility = if (showObs || service.obsAddress != null) View.VISIBLE else View.GONE
        obsStatus.update(when {
            service.obsAddress == null -> "No connection configured"
            service.obsPermissionRequired -> "Local network access needed"
            else -> "Configured · connects on request"
        })
        obs.render(service)
        microphone.showSetup(showMic)
    }

    fun configureGadgetbridge() = gadgetbridge.configure()

    fun connectGamepadOrKeyboard() {
        MaterialAlertDialogBuilder(activity).setTitle("Connect a gamepad or keyboard")
            .setMessage("Plug in a USB controller or put your Bluetooth device into pairing mode and select it in Android. Then return to OpenBridge and test a button.")
            .setPositiveButton("Bluetooth settings") { _, _ -> openSettings(Settings.ACTION_BLUETOOTH_SETTINGS) }
            .setNegativeButton("Close", null).show()
    }

    private fun showPhoneAudioDevices(service: BridgeService) {
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("Phone audio devices")
            .setMessage("Checking connected devices…")
            .setNeutralButton("Bluetooth settings") { _, _ -> openSettings(Settings.ACTION_BLUETOOTH_SETTINGS) }
            .setPositiveButton("Done", null)
            .show()
        service.loadPhoneAudioDevices { devices ->
            if (dialog.isShowing) {
                val status = if (devices.isEmpty()) "Android reports no connected media devices."
                    else devices.joinToString("\n")
                dialog.setMessage("$status\n\nChoose a speaker in Android’s Media output panel.")
            }
        }
    }

    private fun openSettings(action: String) {
        try {
            activity.startActivity(Intent(action))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, "Android settings are unavailable.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun TextView.update(value: String) {
        if (text.toString() != value) text = value
    }
}
