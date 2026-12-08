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
    setupWatch: () -> Unit,
    chooseComputer: () -> Unit,
    computerPairing: () -> Unit,
    choosePlayer: () -> Unit,
    startBridge: () -> Unit,
    testGadgetbridge: () -> Unit,
) {
    private val watchCard = ui.card(inputs, "Casio watch")
    private val watchStatus = ui.statusRow(watchCard, "Watch listener")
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
            else service.connectDesktop(manualControls = true)
        }
    }
    private val computerMediaControls = ui.column().apply { visibility = View.GONE }
    private val obsCard = ui.card(outputs, "OBS Studio")
    private val obsStatus = ui.statusRow(obsCard, "WebSocket endpoint")
    private val obs = ObsPanel(activity, ui, obsCard, bridge)
    private val microphone = MicUsbPanel(activity, ui, outputs, bridge)
    val watchSetupView get() = watchCard.parent as View
    val gadgetbridgeSetupView get() = gadgetbridgeCard.parent as View
    val computerSetupView get() = desktopCard.parent as View
    val phoneAudioSetupView get() = phoneCard.parent as View
    val obsSetupView get() = obsCard.parent as View
    val microphoneSetupView get() = microphone.setupView

    init {
        ui.add(watchCard, ui.action("Manage Casio watch", onClick = setupWatch), 8)
        ui.add(gadgetbridgeCard, gadgetbridgeStatus)
        ui.add(gadgetbridgeCard, ui.action("Manage Gadgetbridge watch", onClick = gadgetbridge::configure), 8)

        ui.row(phoneCard, ui.action("Choose player", onClick = choosePlayer),
            ui.action("Phone audio devices", onClick = ::configurePhoneAudio))
        ui.add(phoneCard, mediaAccess, 8)
        addMediaControls(phoneCard, computer = false)
        ui.row(desktopCard, ui.action("Choose computer", onClick = chooseComputer), desktopLink)
        ui.add(desktopCard, ui.action("Computer pairing", onClick = computerPairing), 8)
        addMediaControls(computerMediaControls, computer = true)
        ui.add(desktopCard, computerMediaControls)
    }

    private fun addMediaControls(card: LinearLayout, computer: Boolean) {
        val destination = if (computer) "Computer media" else "Phone media"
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
                val delivery = service.pressMediaControl(action, computer)
                Toast.makeText(activity, delivery.detail, Toast.LENGTH_SHORT).show()
            }.apply {
                contentDescription = "$destination, $label"
            }
        }
        controls.chunked(2).forEach { (first, second) -> ui.row(card, first, second) }
    }

    fun render(service: BridgeService, showMicrophone: Boolean) {
        watchStatus.update(service.casioListenerState)
        gadgetbridgeStatus.update(gadgetbridge.setupStatus(service))
        playerStatus.update(service.mediaTarget?.let(service::mediaTargetLabel) ?: "No player selected")
        mediaAccess.visibility = if (service.mediaAccessGranted) View.GONE else View.VISIBLE
        computerStatus.update(when {
            service.desktopNeedsAssignment -> "Reassign computer"
            service.desktopAddress == null -> "No computer selected"
            !service.active -> "${service.desktopName ?: "Selected computer"} · Bridge off"
            else -> service.desktopStatus
        })
        desktopLink.update(when {
            service.desktopConnected -> "Disconnect"
            service.desktopConnecting -> "Cancel connection"
            else -> "Connect"
        })
        desktopLink.isEnabled = service.active && service.desktopAddress != null
        desktopLink.visibility = if (desktopLink.isEnabled) View.VISIBLE else View.GONE
        computerMediaControls.visibility = if (service.desktopConnected) View.VISIBLE else View.GONE
        obsStatus.update(when {
            service.obsAddress == null -> "No connection configured"
            service.obsPermissionRequired -> "Local network access needed"
            else -> "Configured · connects on request"
        })
        obs.render(service)
        microphone.showSetup(showMicrophone)
    }

    fun configureGadgetbridge() = gadgetbridge.configure()

    fun connectGamepadOrKeyboard() {
        MaterialAlertDialogBuilder(activity).setTitle("Connect a gamepad or keyboard")
            .setMessage("Plug in a USB controller or put your Bluetooth device into pairing mode and select it in Android. Then return to OpenBridge and test a button.")
            .setPositiveButton("Bluetooth settings") { _, _ -> openSettings(Settings.ACTION_BLUETOOTH_SETTINGS) }
            .setNegativeButton("Close", null).show()
    }

    fun configurePhoneAudio() {
        val service = bridge() ?: return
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
