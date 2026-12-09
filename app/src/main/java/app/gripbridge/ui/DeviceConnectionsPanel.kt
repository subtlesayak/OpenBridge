package app.gripbridge.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import app.gripbridge.BridgeService
import app.gripbridge.core.MediaMappingAction
import app.gripbridge.mic.MicUsbPanel
import app.gripbridge.remote.ObsPanel
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal class DeviceConnectionsPanel(
    private val activity: AppCompatActivity,
    private val ui: UiKit,
    inputs: LinearLayout,
    outputs: LinearLayout,
    private val bridge: () -> BridgeService?,
    chooseComputer: () -> Unit,
    computerPairing: () -> Unit,
    choosePlayer: () -> Unit,
    startBridge: () -> Unit,
    testGadgetbridge: () -> Unit,
) {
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
            val ref = service.desktopProfileRef ?: return@let
            val ok = if (ref == service.desktopHostRef) service.disconnectDesktopOutput(ref)
                else service.connectDesktopOutput(ref)
            if (!ok) Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_LONG).show()
        }
    }
    private val obsCard = ui.card(outputs, "OBS Studio")
    private val obsStatus = ui.statusRow(obsCard, "WebSocket endpoint")
    private val obs = ObsPanel(activity, ui, obsCard, bridge)
    private val microphone = MicUsbPanel(activity, ui, outputs, bridge)
    val gadgetbridgeSetupView get() = gadgetbridgeCard.parent as View
    val computerSetupView get() = desktopCard.parent as View
    val phoneAudioSetupView get() = phoneCard.parent as View
    val obsSetupView get() = obsCard.parent as View
    val microphoneSetupView get() = microphone.setupView

    init {
        ui.add(gadgetbridgeCard, gadgetbridgeStatus)
        ui.add(gadgetbridgeCard, ui.action("Manage Gadgetbridge watch", onClick = gadgetbridge::configure), 8)

        ui.row(phoneCard, ui.action("Choose player", onClick = choosePlayer),
            ui.action("Phone audio devices", onClick = ::configurePhoneAudio))
        ui.add(phoneCard, mediaAccess, 8)
        addPhoneMediaControls()
        ui.row(desktopCard, ui.action("Choose profile computer", onClick = chooseComputer), desktopLink)
        ui.add(desktopCard, ui.action("Computer pairing", onClick = computerPairing), 8)
    }

    private fun addPhoneMediaControls() {
        val controls = listOf(
            "Play or pause" to MediaMappingAction.PLAY_PAUSE,
            "Mute" to MediaMappingAction.MUTE,
            "Previous track" to MediaMappingAction.PREVIOUS_TRACK,
            "Next track" to MediaMappingAction.NEXT_TRACK,
            "Volume down" to MediaMappingAction.VOLUME_DOWN,
            "Volume up" to MediaMappingAction.VOLUME_UP,
        ).map { (label, action) ->
            ui.action(label) {
                val service = bridge() ?: return@action
                val delivery = service.pressPhoneMediaControl(action)
                Toast.makeText(activity, delivery.detail, Toast.LENGTH_SHORT).show()
            }.apply {
                contentDescription = "Phone media, $label"
            }
        }
        controls.chunked(2).forEach { (first, second) -> ui.row(phoneCard, first, second) }
    }

    fun render(service: BridgeService, content: View?) {
        gadgetbridgeStatus.update(gadgetbridge.setupStatus(service))
        playerStatus.update(service.mediaTarget?.let(service::mediaTargetLabel) ?: "No player selected")
        mediaAccess.visibility = if (service.mediaAccessGranted) View.GONE else View.VISIBLE
        val profileComputer = service.desktopProfileRef
        computerStatus.update(when {
            service.desktopNeedsAssignment -> "Reassign computer"
            profileComputer == null -> "No profile computer selected"
            service.desktopProfileNeedsAdding -> "${service.desktopTargetLabel} · Add again in Devices"
            service.desktopProfileConnected -> "${service.desktopTargetLabel} · Connected"
            service.desktopProfileConnecting -> "${service.desktopTargetLabel} · Connecting"
            !service.active -> "${service.desktopName ?: "Selected computer"} · Bridge off"
            else -> "${service.desktopTargetLabel} · ${service.desktopStatusFor(profileComputer) ?: "Disconnected"}"
        })
        desktopLink.update(when {
            service.desktopProfileConnected -> "Disconnect"
            service.desktopProfileConnecting -> "Cancel connection"
            service.desktopHostRef != null -> "Switch connection"
            else -> "Connect"
        })
        desktopLink.isEnabled = service.active && profileComputer != null && !service.desktopProfileNeedsAdding
        desktopLink.visibility = if (desktopLink.isEnabled) View.VISIBLE else View.GONE
        obsStatus.update(when {
            service.obsAddress == null -> "No connection configured"
            service.localNetworkPermissionRequired -> "Local network access needed"
            else -> "Configured · connects on request"
        })
        obs.render(service)
        microphone.showSetup(content === microphone.setupView)
    }

    fun configureGadgetbridge() = gadgetbridge.configure()

    fun connectGamepadOrKeyboard() {
        MaterialAlertDialogBuilder(activity).setTitle("Connect a gamepad or keyboard")
            .setMessage("Plug in a USB controller or put your Bluetooth device into pairing mode and select it in Android. Then return to OpenBridge and test a button.")
            .setPositiveButton("Bluetooth settings") { _, _ -> openBluetoothSettings() }
            .setNegativeButton("Close", null).show()
    }

    fun openBluetoothSettings() = openSettings(Settings.ACTION_BLUETOOTH_SETTINGS)

    fun configurePhoneAudio() {
        val service = bridge() ?: return
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("Phone audio devices")
            .setMessage("Checking connected devices…")
            .setNeutralButton("Bluetooth settings") { _, _ -> openBluetoothSettings() }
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
