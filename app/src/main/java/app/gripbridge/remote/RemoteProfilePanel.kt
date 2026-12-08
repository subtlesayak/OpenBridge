package app.gripbridge.remote

import android.app.TimePickerDialog
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.hardware.input.InputManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.result.contract.ActivityResultContracts
import app.gripbridge.BridgeService
import app.gripbridge.interop.ControllerAssignmentSlot
import app.gripbridge.interop.ControlId
import app.gripbridge.interop.DeviceId
import app.gripbridge.interop.AndroidHidRegistrations
import app.gripbridge.interop.AndroidPhoneDevice
import app.gripbridge.interop.Device
import app.gripbridge.interop.DeviceDirectory
import app.gripbridge.interop.GadgetbridgeRegistration
import app.gripbridge.interop.LegacyDeviceRegistrations
import app.gripbridge.interop.LegacyInputEvents
import app.gripbridge.interop.Trigger
import app.gripbridge.ui.DeviceAssignmentPanel
import app.gripbridge.BridgeService.IdentifiedControl
import app.gripbridge.core.CasioCnctAction
import app.gripbridge.core.CasioShortAction
import app.gripbridge.core.CnctGroup
import app.gripbridge.core.CnctCommand
import app.gripbridge.core.MappingAction
import app.gripbridge.core.PadAction
import app.gripbridge.core.PadButton
import app.gripbridge.core.PadMediaTarget
import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.RemoteProfile
import app.gripbridge.core.Recording
import app.gripbridge.core.RockerAction
import app.gripbridge.core.RockerMode
import app.gripbridge.core.RockerRoute
import app.gripbridge.core.RockerTarget
import app.gripbridge.core.ShutterAccess
import app.gripbridge.core.SessionAction
import app.gripbridge.core.SonyKey
import app.gripbridge.core.rideMarkerKeys
import app.gripbridge.core.assignableRemoteKeys
import app.gripbridge.core.cameraMapping
import app.gripbridge.core.bankRoutineButtons
import app.gripbridge.core.bankRoutineKey
import app.gripbridge.core.sonyRoutineKey
import app.gripbridge.core.TakeMacro
import app.gripbridge.core.RoutineRef
import org.avmedia.gshockapi.io.IO.WatchButton
import app.gripbridge.core.RoutineStepKind
import app.gripbridge.core.label
import app.gripbridge.ui.PairedDeviceChoice
import app.gripbridge.ui.UiKit
import app.gripbridge.ui.setPairedDeviceChoices
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.UUID

internal class RemoteProfilePanel(
    private val activity: AppCompatActivity,
    private val ui: UiKit,
    parent: LinearLayout,
    private val preferences: SharedPreferences,
    private val showProfileFiles: () -> Unit,
    testControls: () -> Unit,
    private val connectedService: () -> BridgeService?
) {
    private enum class Input(val label: String) {
        SONY("Sony GP-VPT3"), CASIO("Casio watch"), CONTROLLER("Gamepad or keyboard")
    }

    private val body = ui.card(parent, "Button mappings")
    private var refreshPairedControls: (() -> Unit)? = null
    private var dismissStaleMappings: ((BridgeService) -> Unit)? = null
    private var learningDialog: androidx.appcompat.app.AlertDialog? = null
    private var learning = false
    var gamepadDryRun = preferences.getBoolean("controller_dry_run", true)
        private set

    private val deviceAssignments = DeviceAssignmentPanel(
        activity, ui, connectedService, ::deviceProfileSummary, ::editDeviceProfileMapping, ::showDeviceOptions, testControls,
    )
    private val noInputs = ui.text("Add an input in Devices to assign its controls.", secondary = true)
    private val inputManager get() = activity.getSystemService(InputManager::class.java)

    private fun chooseControllerAssignment(title: String, buttons: List<PadButton>) {
        val service = connectedService() ?: return
        val profile = service.activeRemoteProfile
        choose(title, buttons, null, PadButton::label) { button ->
            if (connectedService() === service && service.activeRemoteProfile == profile) {
                editControllerAssignment(service, button)
            }
        }
    }

    private fun editControllerAssignment(service: BridgeService, button: PadButton, device: DeviceId? = null) {
        val profile = service.activeRemoteProfile
        val slot = ControllerAssignmentSlot(button, device).routine
        val shared = service.availableSharedActions(slot)
        val actions = PadAction.entries.filter {
            when (it) {
                PadAction.START_TAKE -> TakeMacro.START.routine in shared
                PadAction.STOP_TAKE -> TakeMacro.STOP.routine in shared
                else -> true
            }
        }
        val choices = if (device == null) actions else listOf(null) + actions
        val selected = if (device != null && !service.hasControllerOverride(button, device)) null
            else service.gamepadAction(button, device)
        choose(button.label, choices, selected, {
            when (it) {
                null -> "Use shared controller mapping"
                PadAction.RUN_ROUTINE -> "Choose shared action"
                else -> it.label
            }
        }) { action ->
            if (connectedService() !== service || service.activeRemoteProfile != profile) return@choose
            if (action == null) {
                if (device != null && !service.resetControllerOverride(button, device)) {
                    Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_SHORT).show()
                }
                render(service)
                return@choose
            }
            fun save(
                routine: RoutineRef? = null, playback: PadMediaTarget? = null, camera: String? = null,
                player: String? = null,
            ) {
                if (connectedService() !== service || service.activeRemoteProfile != profile) return
                if (!service.setGamepadAction(button, action, routine, playback, camera, player, device)) {
                    Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_SHORT).show()
                }
                render(service)
            }
            fun choosePhonePlayer() {
                val apps = service.mediaTargets()
                choose("Phone media app", listOf("") + apps, service.gamepadPhonePlayer(button, device) ?: "", {
                    if (it.isEmpty()) "Use profile player" else service.mediaTargetLabel(it)
                }) { save(playback = PadMediaTarget.PHONE, player = it.ifEmpty { null }) }
            }
            when {
                action == PadAction.RUN_ROUTINE ->
                    chooseRoutine(service, slot, service.gamepadRoutine(button, device)) { save(routine = it) }
                action.usesActiveCamera ->
                    chooseCameraOutput(service, action, service.gamepadCameraTarget(button, device)) { save(camera = it) }
                action.media?.availableOnDesktop == true ->
                    choose("Playback output", PadMediaTarget.entries, service.gamepadMediaTarget(button, device), PadMediaTarget::label) {
                        if (it == PadMediaTarget.PHONE && action.canPinPhonePlayer) choosePhonePlayer()
                        else {
                            save(playback = it)
                            if (button.onScreen && it == PadMediaTarget.COMPUTER && !service.desktopConnected &&
                                service.gamepadMediaTarget(button, device) == it && service.gamepadAction(button, device) == action) {
                                showLaptopControls()
                            }
                        }
                    }
                action.canPinPhonePlayer -> choosePhonePlayer()
                else -> save()
            }
        }
    }

    private fun chooseCameraOutput(service: BridgeService, action: PadAction, target: String?, select: (String?) -> Unit) =
        chooseCameraOutput(service.gamepadCameraChoices(action), target, select)

    private fun chooseCameraOutput(cameras: Map<String, String>, target: String?, select: (String?) -> Unit) {
        val title = if (target == null || target in cameras) "Camera output" else "Reassign camera output"
        choose(title, listOf("") + cameras.keys, target ?: "", { address ->
            if (address.isEmpty()) "Active camera" else cameras.getValue(address)
        }) { address -> select(address.ifEmpty { null }) }
    }
    private val feedback = ui.text("", secondary = true).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val savedProfile = ui.action("Profile · Default") {
        val service = connectedService() ?: return@action
        val profiles = service.savedRemoteProfiles
        MaterialAlertDialogBuilder(activity).setTitle("Named profiles")
            .setSingleChoiceItems(profiles.map { it.name }.toTypedArray(), profiles.indexOf(service.activeRemoteProfile)) { dialog, index ->
                dialog.dismiss()
                service.selectNamedRemoteProfile(profiles[index])
                render(service)
            }
            .setNeutralButton("Manage profiles") { _, _ -> manageProfiles(service) }
            .setPositiveButton("Profile files") { _, _ -> showProfileFiles() }
            .setNegativeButton("Close", null).show()
    }
    private fun showControlTarget() {
        connectedService()?.let { service ->
            choose("Profile output mode", RemoteProfile.entries, service.remoteProfile, RemoteProfile::label) {
                service.selectRemoteProfile(it)
                render(service)
            }
        }
    }

    private fun editCasioShort() {
        val service = connectedService() ?: return
        val profile = service.activeRemoteProfile
        choose("Casio lower-right short press", service.casioShortActions(), service.casioShortAction, CasioShortAction::label) { action ->
            if (connectedService() !== service || service.activeRemoteProfile != profile) return@choose
            fun save(routine: RoutineRef? = null, target: String? = null) {
                if (connectedService() !== service || service.activeRemoteProfile != profile) return
                if (!service.setCasioShortAction(action, routine, target)) {
                    Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_SHORT).show()
                }
                render(service)
            }
            val camera = action.cameraAction
            when {
                action == CasioShortAction.ROUTINE ->
                    chooseRoutine(service, "casio_short_routine", service.casioShortRoutine) { save(routine = it) }
                action == CasioShortAction.SHAZAM -> confirmShazam { save() }
                camera != null ->
                    chooseCameraOutput(service, camera, service.casioShortCameraTarget) { save(target = it) }
                else -> save()
            }
        }
    }
    private var pendingHandsFree: Pair<Any, WatchButton>? = null
    private val handsFreePermissions = activity.registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val pending = pendingHandsFree
        pendingHandsFree = null
        val service = connectedService()
        if (pending != null && service != null && pending.first === service.casioHandsFreeContext) {
            armCasioHandsFree(service, pending.second)
        }
    }

    private fun toggleCasioHandsFree(find: Boolean) {
        val service = connectedService() ?: return
        if (CasioHandsFreeService.armed) {
            CasioHandsFreeService.disarm(activity)
            render(service)
            return
        }
        val slot = service.casioHoldSlot(find)
        val gesture = if (find) "FIND" else "CNCT"
        val button = if (find) WatchButton.FIND_PHONE else WatchButton.LOWER_LEFT
        val command = service.casioHoldAction(slot).command as? CnctCommand.Shortcut ?: return
        if (!service.active || service.casioWatchAddress == null) {
            showHandsFreeMessage("Choose a paired Casio and turn on the bridge before arming.")
            return
        }
        val recipient = service.casioHoldValue(slot)?.takeLast(4)?.let { "the number ending in $it" }
        val explanation = when (command) {
            CnctCommand.Shortcut.VOICE_NOTE -> "Hold $gesture to start a voice note. Hold it again to save in Music/OpenBridge. The microphone starts after the watch gesture."
            CnctCommand.Shortcut.CALL_CONTACT -> "Holding $gesture will ask Android to call ${recipient ?: "the saved number"} directly, including when the screen is off."
            CnctCommand.Shortcut.SOS_TEXT -> "Holding $gesture will text ${recipient ?: "the saved number"} without a confirmation tap. It includes a recent location when available."
            else -> return
        }
        val armContext = service.casioHandsFreeContext
        MaterialAlertDialogBuilder(activity).setTitle(command.label)
            .setMessage("$explanation\n\nThe action stays armed for up to four hours. Disarm from the notification or stop the bridge.")
            .setPositiveButton("Arm") { _, _ ->
                if (connectedService() !== service || armContext !== service.casioHandsFreeContext) return@setPositiveButton
                val permissions = CasioHandsFreeService.missingPermissions(activity, command)
                if (permissions.isEmpty()) armCasioHandsFree(service, button)
                else {
                    pendingHandsFree = armContext to button
                    handsFreePermissions.launch(permissions)
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun armCasioHandsFree(service: BridgeService, button: WatchButton) {
        val slot = service.casioHoldSlot(button == WatchButton.FIND_PHONE)
        val command = service.casioHoldAction(slot).command as? CnctCommand.Shortcut ?: return
        val value = service.casioHoldValue(slot)?.let(command::normalize)
        if (!service.active || service.casioWatchAddress == null || value == null) {
            showHandsFreeMessage("Start the bridge, choose a Casio, and configure the shortcut first.")
            return
        }
        if (CasioHandsFreeService.missingPermissions(activity, command).isNotEmpty()) {
            showHandsFreeMessage(if (command == CnctCommand.Shortcut.SOS_TEXT)
                "Allow SMS and location access to arm SOS. The app installer also needs to allow SMS access."
                else "Allow the requested permissions to arm this action.")
            return
        }
        CasioHandsFreeService.arm(activity, button, command, value)?.let(::showHandsFreeMessage)
        render(service)
    }

    private fun showHandsFreeMessage(message: String) =
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show()

    private val routineStatus = ui.text("", secondary = true)
    private val phoneButtonStatus = ui.text("", secondary = true).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val phoneButtons = PadButton.phoneButtons.associateWith { button ->
        ui.action(button.label) {
            val service = connectedService() ?: return@action
            val control = IdentifiedControl.Controller(button)
            if (service.gamepadAction(button) == PadAction.UNASSIGNED && service.phoneButtonAssignment(button).isEmpty()) {
                assignIdentifiedControl(control)
            } else {
                service.pressPhoneButton(button)
            }
            renderPhoneOutputs(service)
        }
    }
    private val editPhoneButtons = ui.action("Set up phone buttons") {
        connectedService()?.registeredDevices()?.get(AndroidPhoneDevice.ref)?.let(deviceAssignments::showDevice)
    }
    private val requestLaptopDiscoverability =
        activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val service = connectedService() ?: return@registerForActivityResult
            if (!service.desktopPairing) return@registerForActivityResult
            if (result.resultCode <= 0) service.disconnectDesktop()
            render(service)
        }

    private fun startLaptopPairing(service: BridgeService) {
        if (!service.pairDesktop {
                if (activity.isFinishing || activity.isDestroyed) {
                    service.disconnectDesktop()
                } else {
                    try {
                        requestLaptopDiscoverability.launch(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                            .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120))
                    } catch (_: ActivityNotFoundException) {
                        service.disconnectDesktop()
                        Toast.makeText(activity, "Bluetooth discoverability is unavailable.", Toast.LENGTH_SHORT).show()
                    }
                }
            }) {
            Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_SHORT).show()
        }
        render(service)
    }

    fun showLaptopControls() {
        val service = connectedService() ?: return
        val profile = service.activeRemoteProfile
        val status = when {
            service.desktopConnected -> "${service.desktopTargetLabel} · Connected"
            service.desktopPairing -> service.desktopStatus
            service.desktopConnecting -> "${service.desktopTargetLabel} · Connecting"
            service.desktopAddress == null -> "Pair your laptop in Bluetooth settings, then choose it here."
            !service.active -> "${service.desktopTargetLabel} · Turn on the bridge in the header to connect."
            else -> "${service.desktopTargetLabel} · ${service.desktopStatus}"
        }
        val rows = buildList<Pair<String, () -> Unit>> {
            add((if (service.desktopAddress == null) "Choose laptop" else "Change laptop") to {
                pickComputer { showLaptopControls() }
            })
            if (service.active && !service.desktopConnected && !service.desktopConnecting) {
                if (service.desktopPairing) {
                    add("Cancel laptop pairing" to { service.disconnectDesktop(); render(service) })
                } else {
                    add("Pair as media remote" to { startLaptopPairing(service) })
                }
            }
            if (service.active && service.desktopAddress != null && !service.desktopConnected &&
                !service.desktopConnecting) {
                add("Connect laptop" to {
                    service.connectDesktop(manualControls = true)
                    render(service)
                })
            }
        }
        val content = ui.column().apply {
            setPadding(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(8))
        }
        ui.add(content, ui.text(status, secondary = true))
        val scroll = android.widget.ScrollView(activity).apply { addView(content) }
        val dialog = MaterialAlertDialogBuilder(activity).setTitle("Laptop controls")
            .setView(scroll).setNegativeButton("Done", null).create()
        for ((label, action) in rows) {
            ui.add(content, ui.action(label) {
                dialog.dismiss()
                if (connectedService() === service && service.activeRemoteProfile == profile) action()
            }, 4)
        }
        dialog.show()
    }

    init {
        ui.add(body, savedProfile)
        ui.add(body, noInputs, 12)
        deviceAssignments.build(body)
        ui.add(body, ui.action("Assignment options") { showRemoteOptions() }, 16)
        ui.add(body, routineStatus, 8)
        ui.add(body, feedback, 8)
        routineStatus.visibility = View.GONE
        feedback.visibility = View.GONE
    }

    fun buildPhoneOutputs(outputs: LinearLayout) {
        val touchControls = ui.card(outputs, "Phone buttons")
        val card = touchControls.parent as View
        val params = card.layoutParams
        outputs.removeView(card)
        outputs.addView(card, 0, params)
        for (row in phoneButtons.values.chunked(2)) {
            ui.row(touchControls, row[0], row[1])
        }
        ui.add(touchControls, editPhoneButtons, 4)
        ui.add(touchControls, phoneButtonStatus, 4)
    }

    private fun showRemoteOptions() {
        val service = connectedService() ?: return
        val options = listOf(
            "Profile output mode · ${service.remoteProfile.label()}" to { showControlTarget() },
            "Output settings" to { showOutputs() },
            "Saved mappings" to {
                choose("Saved mappings", Input.entries, null, Input::label) { showInputMappings(service, it, saved = true) }
            },
            "Grip and watch dry run" to { showGripLearning(service) }
        )
        MaterialAlertDialogBuilder(activity).setTitle("Assignment options")
            .setItems(options.map { it.first }.toTypedArray()) { _, index -> options[index].second() }
            .setNegativeButton("Close", null).show()
    }

    private fun showGripLearning(service: BridgeService) {
        if (!service.startRemoteLearning()) {
            Toast.makeText(activity, service.remoteFeedback.ifBlank { "Turn on the bridge to test an input." },
                Toast.LENGTH_SHORT).show()
            return
        }
        learning = true
        learningDialog = MaterialAlertDialogBuilder(activity).setTitle("Grip and watch dry run")
            .setMessage("Press a grip or watch button to see its action. Mapped actions are paused.")
            .setPositiveButton("Stop", null)
            .setOnDismissListener { stopLearning() }.show()
    }

    fun stopLearning() {
        if (!learning) return
        learning = false
        connectedService()?.stopRemoteLearning()
        val dialog = learningDialog
        learningDialog = null
        dialog?.dismiss()
    }

    fun render(service: BridgeService) {
        dismissStaleMappings?.invoke(service)
        if (learning && !service.active) stopLearning()
        if (learning && service.learningFeedback.isNotBlank()) learningDialog?.setMessage(service.learningFeedback)
        savedProfile.update("Profile · ${service.activeRemoteProfile.name}")

        noInputs.visibility = if (deviceAssignments.render(service)) View.GONE else View.VISIBLE

        routineStatus.update(service.takeMacroFeedback)
        routineStatus.visibility = if (service.takeMacroFeedback.isBlank()) View.GONE else View.VISIBLE
        val status = service.deviceAssignmentFeedback.ifBlank { service.remoteFeedback.ifBlank { service.combinedFeedback } }
        feedback.update(status)
        feedback.visibility = if (status.isBlank()) View.GONE else View.VISIBLE
    }

    fun renderPhoneOutputs(service: BridgeService, devices: DeviceDirectory = service.registeredDevices()) {
        val phone = devices[AndroidPhoneDevice.ref]
        var hasAssignedPhoneButton = false
        for ((button, view) in phoneButtons) {
            val action = service.gamepadAction(button)
            val direct = phone?.let {
                service.deviceAssignment(LegacyInputEvents.activation(it.id, ControlId(button.name), 0).trigger)
            }.orEmpty()
            val assigned = direct.isNotEmpty() || action != PadAction.UNASSIGNED
            hasAssignedPhoneButton = hasAssignedPhoneButton || assigned
            view.visibility = if (assigned) View.VISIBLE else View.GONE
            if (assigned) {
                val label = if (direct.isNotEmpty()) deviceAssignments.summary(devices, direct) else {
                    val routine = service.gamepadRoutine(button)
                    val title = if (action == PadAction.RUN_ROUTINE && routine != null) service.routineName(routine)
                        else action.label
                    val destination = service.controllerAssignmentSummary(button)?.substringAfter('\n', "").orEmpty()
                    if (destination.isBlank() || destination == title) title else "$title\n$destination"
                }
                view.update(label)
                val description = "${button.label}, ${label.replace('\n', ',')}"
                if (view.contentDescription != description) view.contentDescription = description
            }
        }
        phoneButtons.values.chunked(2).forEach { row ->
            (row.first().parent as View).visibility =
                if (row.any { it.visibility == View.VISIBLE }) View.VISIBLE else View.GONE
        }
        editPhoneButtons.update(if (hasAssignedPhoneButton) "Edit phone buttons" else "Set up phone buttons")
        phoneButtonStatus.update(service.phoneButtonFeedback)
        phoneButtonStatus.visibility = if (service.phoneButtonFeedback.isBlank()) View.GONE else View.VISIBLE
    }

    private fun gripOutputName(service: BridgeService, mode: RockerMode): String {
        val target = service.rockerRoute(mode).target
        return if (target == RockerTarget.CAMERA && service.wholeGripRouting) service.bankCameraLabel(mode)
        else rockerOutputLabel(service, target, service.rockerPlayer(mode))
    }

    private fun combinedSummary(service: BridgeService): String {
        val actions = service.combinedActions
        return listOfNotNull(
            "Take photo · Camera".takeIf { actions.photo },
            "${actions.android.label()} · Phone".takeIf { actions.android != MediaMappingAction.UNASSIGNED },
            "${actions.desktop.label()} · Computer".takeIf { actions.desktop != MediaMappingAction.UNASSIGNED },
        ).joinToString(", ").ifBlank { "Unassigned" }
    }

    private fun gripOutputSummaries(service: BridgeService): Map<RockerMode, String> {
        val phonePlayers = RockerMode.entries.mapNotNull { mode ->
            service.rockerPlayer(mode).takeIf { service.rockerRoute(mode).target == RockerTarget.ANDROID }
        }.toSet()
        val summaries = service.mediaRouteSummaries(phonePlayers)
        return RockerMode.entries.associateWith { mode ->
            val target = service.rockerRoute(mode).target
            val player = service.rockerPlayer(mode)
            val detail = when (target) {
                RockerTarget.ANDROID -> summaries[player]
                RockerTarget.DESKTOP -> when {
                    service.desktopName == null -> null
                    service.desktopConnected -> "Connected · speaker set on the computer"
                    else -> "Disconnected · speaker set on the computer"
                }
                else -> null
            }
            val output = if (target == RockerTarget.CAMERA && service.wholeGripRouting)
                service.bankCameraLabel(mode) else rockerOutputLabel(service, target, player)
            if (detail == null) output else "$output\n$detail"
        }
    }

    private fun openGripOutput(mode: RockerMode) {
        val service = connectedService() ?: return
        if (service.remoteProfile == RemoteProfile.COMBINED) {
            if (service.wholeGripRouting) editGripBank(service, mode) else editRockerRoute(mode)
            return
        }
        val profile = service.activeRemoteProfile
        MaterialAlertDialogBuilder(activity).setTitle("Use Zoom and Focus outputs?")
            .setMessage("Switch this profile’s control target to Combined actions to edit the ${mode.label()} output.")
            .setPositiveButton("Use Combined actions") { _, _ ->
                if (service.activeRemoteProfile != profile) return@setPositiveButton
                service.selectRemoteProfile(RemoteProfile.COMBINED)
                render(service)
                if (service.remoteProfile == RemoteProfile.COMBINED) openGripOutput(mode)
                else Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Cancel", null).show()
    }

    fun openControllerAssignments(keyboard: Boolean) {
        if (keyboard) chooseControllerAssignment("Keyboard key", AndroidGamepadInput.keyboardButtons)
        else chooseControllerAssignment("Gamepad button", AndroidGamepadInput.gamepadButtons)
    }

    private fun showDeviceOptions(service: BridgeService, device: Device, parent: LinearLayout) {
        if (device.adapter != AndroidHidRegistrations.adapter) return
        ui.add(parent, ui.text("Android delivers these controls while OpenBridge is in focus.", secondary = true))
        ui.add(parent, controllerPauseSwitch(service), 8)
    }

    private fun controllerPauseSwitch(service: BridgeService) =
        ui.toggle("Controller actions paused") { checked ->
            if (checked != gamepadDryRun) {
                gamepadDryRun = checked
                preferences.edit().putBoolean("controller_dry_run", checked).apply()
                service.onGamepadModeChanged()
            }
        }.apply { isChecked = gamepadDryRun }

    fun showDeviceAssignments(device: Device, forget: (() -> Unit)? = null) =
        deviceAssignments.showDevice(device, forget)

    private fun registeredControl(service: BridgeService, control: IdentifiedControl): Pair<Device, Trigger>? {
        val directory = service.registeredDevices()
        val device = when (control) {
            is IdentifiedControl.Controller ->
                if (control.button.onScreen) directory[AndroidPhoneDevice.ref] else control.device?.let(directory::find)
            is IdentifiedControl.Grip -> directory.devices.firstOrNull { it.adapter == LegacyDeviceRegistrations.gripAdapter }
            is IdentifiedControl.Gadgetbridge -> directory[GadgetbridgeRegistration.ref]
            is IdentifiedControl.Watch -> directory.devices.firstOrNull { it.adapter == LegacyDeviceRegistrations.watchAdapter }
        } ?: return null
        val event = when (control) {
            is IdentifiedControl.Controller -> LegacyInputEvents.activation(device.id, ControlId(control.button.name), 0)
            is IdentifiedControl.Grip -> LegacyInputEvents.gripInput(device.id, control.key, 0)
            is IdentifiedControl.Gadgetbridge -> GadgetbridgeRegistration.input(device.id, control.gesture, 0)
            IdentifiedControl.Watch.SHORT_PRESS -> LegacyInputEvents.watchInput(device.id, WatchButton.LOWER_RIGHT, 0)
            IdentifiedControl.Watch.CNCT -> LegacyInputEvents.watchInput(device.id, WatchButton.LOWER_LEFT, 0)
            IdentifiedControl.Watch.FIND -> LegacyInputEvents.watchInput(device.id, WatchButton.FIND_PHONE, 0)
        }
        return device to event.trigger
    }

    private fun toProfileControl(device: Device, trigger: Trigger): IdentifiedControl? = when (device.adapter) {
        AndroidPhoneDevice.ref.adapter -> PadButton.phoneButtons.firstOrNull { it.name == trigger.control.value }
            ?.let { IdentifiedControl.Controller(it) }
        AndroidHidRegistrations.adapter -> PadButton.entries.firstOrNull { it.name == trigger.control.value }
            ?.let { IdentifiedControl.Controller(it, device.id) }
        LegacyDeviceRegistrations.gripAdapter -> SonyKey.entries.firstOrNull { it.name == trigger.control.value }
            ?.let { IdentifiedControl.Grip(it) }
        LegacyDeviceRegistrations.watchAdapter -> when (trigger.control.value) {
            WatchButton.LOWER_RIGHT.name -> IdentifiedControl.Watch.SHORT_PRESS
            WatchButton.LOWER_LEFT.name -> IdentifiedControl.Watch.CNCT
            WatchButton.FIND_PHONE.name -> IdentifiedControl.Watch.FIND
            else -> null
        }
        GadgetbridgeRegistration.ref.adapter -> GadgetbridgeGesture.entries.firstOrNull {
            GadgetbridgeRegistration.input(device.id, it, 0).trigger == trigger
        }?.let { IdentifiedControl.Gadgetbridge(it) }
        else -> null
    }

    private fun deviceProfileSummary(service: BridgeService, device: Device, trigger: Trigger): String {
        val control = toProfileControl(device, trigger) ?: return "Unassigned"
        return if (control is IdentifiedControl.Grip) gripMappingSummary(service, control.key)
        else profileAssignment(service, control)
    }

    private fun editDeviceProfileMapping(service: BridgeService, device: Device, trigger: Trigger) {
        toProfileControl(device, trigger)?.let { editProfileAssignment(service, it) }
    }

    fun assignIdentifiedControl(control: IdentifiedControl) {
        val service = connectedService() ?: return
        val registered = registeredControl(service, control)
        if (registered != null && service.supportsDeviceAssignments(registered.first)) {
            deviceAssignments.chooseAction(registered.first, registered.second, control.label)
        } else {
            editProfileAssignment(service, control)
        }
    }

    private fun editProfileAssignment(service: BridgeService, control: IdentifiedControl) {
        when (control) {
            is IdentifiedControl.Controller -> editControllerAssignment(service, control.button, control.device)
            is IdentifiedControl.Grip -> editIdentifiedGrip(service, control.key, service.identifiedSonyBank)
            is IdentifiedControl.Gadgetbridge -> {
                val profile = service.activeRemoteProfile
                chooseSharedAction(service, control.gesture.preferenceKey, service.gadgetbridgeRoutine(control.gesture),
                    "Unassigned") { routine ->
                    if (connectedService() === service && service.activeRemoteProfile == profile) {
                        if (!service.setGadgetbridgeRoutine(control.gesture, routine)) {
                            Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_SHORT).show()
                        }
                        render(service)
                    }
                }
            }
            IdentifiedControl.Watch.SHORT_PRESS -> editCasioShort()
            IdentifiedControl.Watch.CNCT -> editCasioHold(false)
            IdentifiedControl.Watch.FIND -> editCasioHold(true)
        }
    }

    fun identifiedAssignment(control: IdentifiedControl): String {
        val service = connectedService() ?: return ""
        val registered = registeredControl(service, control)
        if (registered != null && service.deviceAssignment(registered.second).isNotEmpty()) {
            return deviceAssignments.summary(service, registered.first, registered.second)
        }
        return profileAssignment(service, control)
    }

    private fun profileAssignment(service: BridgeService, control: IdentifiedControl): String {
        return when (control) {
            is IdentifiedControl.Controller ->
                service.controllerAssignmentSummary(control.button, includeRoutineDestinations = true, device = control.device) ?: "Unassigned"
            is IdentifiedControl.Grip -> service.identifiedSonyAssignment ?: "Complete the gesture to see its action."
            is IdentifiedControl.Gadgetbridge -> service.gadgetbridgeRoutine(control.gesture)?.let {
                "${service.routineName(it)}\n${service.routineDestinations(it)}"
            } ?: "Unassigned"
            IdentifiedControl.Watch.SHORT_PRESS ->
                listOfNotNull(service.casioShortSummary, service.casioShortDestination).joinToString(" · ")
            IdentifiedControl.Watch.CNCT, IdentifiedControl.Watch.FIND -> {
                val slot = service.casioHoldSlot(find = control == IdentifiedControl.Watch.FIND)
                listOfNotNull(service.casioHoldSummary(slot), service.casioHoldDestination(slot)).joinToString(" · ")
            }
        }
    }

    private fun editIdentifiedGrip(service: BridgeService, key: SonyKey, testedBank: RockerMode? = null) {
        when {
            service.remoteProfile != RemoteProfile.COMBINED -> edit(key)
            key == service.sonyRideMarkerKey -> editRideMarker(service)
            service.wholeGripRouting -> {
                val mode = RockerMode.forKey(key)
                if (mode != null) editRockerRoute(mode)
                else if (testedBank != null) editBankButton(service, testedBank, key)
                else choose("Grip position for ${key.label()}", RockerMode.entries, null, RockerMode::label) {
                    editBankButton(service, it, key)
                }
            }
            service.sonyTakeMacro(key) != null -> assignTakeMacro(service, key)
            RockerMode.forKey(key) != null -> RockerMode.forKey(key)?.let(::editRockerRoute)
            key == SonyKey.MOVIE -> {
                showCombinedConfiguration(service, key)
            }
            else -> assignTakeMacro(service, key)
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun editCasioHold(find: Boolean) {
        val service = connectedService() ?: return
        val profile = service.activeRemoteProfile.id
        val slot = service.casioHoldSlot(find)
        val title = if (find) "Casio FIND hold" else "Casio CNCT hold"
        val selected = service.casioHoldAction(slot)
        fun stillEditing(): Boolean {
            if (connectedService() === service && service.activeRemoteProfile.id == profile) return true
            Toast.makeText(activity, "The profile changed. Open the watch assignment in the intended profile and try again.",
                Toast.LENGTH_LONG).show()
            return false
        }
        fun save(action: CasioCnctAction, value: String? = null, target: String? = null) {
            if (!stillEditing()) return
            if (!service.setCasioHoldAction(slot, action, value, target)) {
                Toast.makeText(activity, service.remoteFeedback.ifBlank { "This watch assignment is unavailable." },
                    Toast.LENGTH_SHORT).show()
            }
            render(service)
        }
        val available = service.casioHoldActions(slot)
        val groups = listOf(null) + CnctGroup.entries.filter { group -> available.any { it.group == group } }
        choose(title, groups, selected.group, { it?.label ?: "Unassigned" }) groupChoice@{ group ->
            if (!stillEditing()) return@groupChoice
            if (group == null) {
                save(CasioCnctAction.WATCH_READY)
            } else {
                val shared = service.availableSharedActions(slot.valueKey)
                val actions = available.filter {
                    it.group == group && ((it.command as? CnctCommand.Macro)?.let { macro -> macro.take.routine in shared } != false)
                }
                choose("${title} · ${group.label}", actions, selected,
                    { if (it == CasioCnctAction.RUN_ROUTINE) "Choose shared action" else it.label }) actionChoice@{ action ->
                    if (!stillEditing()) return@actionChoice
                    when (val command = action.command) {
                        CnctCommand.SavedRoutine -> chooseRoutine(service, slot.valueKey, service.casioHoldRoutine(slot)) {
                            save(action, it.id)
                        }
                        is CnctCommand.Shortcut -> configureShortcut(service, command, service.casioHoldValue(slot).takeIf { selected == action }) { value -> save(action, value) }
                        CnctCommand.Shazam -> confirmShazam { save(action) }
                        else -> if (command.cameraMapping != null) {
                            chooseCameraOutput(service.casioCnctCameraChoices(action), service.casioHoldTarget(slot)) {
                                save(action, target = it)
                            }
                        } else save(action)
                    }
                }
            }
        }
    }

    private fun confirmShazam(assign: () -> Unit) {
        MaterialAlertDialogBuilder(activity).setTitle("Identify with Shazam")
            .setMessage("In Shazam, turn on Shazam on app start. OpenBridge opens Shazam when OpenBridge is visible and the phone is unlocked. Otherwise, tap the OpenBridge notification.")
            .setPositiveButton("Assign") { _, _ -> assign() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun chooseRoutine(service: BridgeService, slot: String, current: RoutineRef?, select: (RoutineRef) -> Unit) {
        chooseSharedAction(service, slot, current) { if (it != null) select(it) }
    }

    private fun chooseSharedAction(service: BridgeService, slot: String, current: RoutineRef?,
        clear: String? = null, select: (RoutineRef?) -> Unit) {
        showSharedActionPicker(activity, service, slot, current, clear, create = {
            val routine = RoutineRef(UUID.randomUUID().toString())
            RoutineEditor(activity, ui, service, routine, ::editRoutineOrder, phoneActionOnly = true,
                onSaved = { select(routine) }) { render(service) }.show()
        }, select = select)
    }

    private fun configureShortcut(
        service: BridgeService, shortcut: CnctCommand.Shortcut, current: String?, save: (String) -> Unit,
    ) {
        when (shortcut) {
            CnctCommand.Shortcut.APP -> {
                val apps = service.cnctApps()
                if (apps.isEmpty()) {
                    Toast.makeText(activity, "No launchable apps are available.", Toast.LENGTH_LONG).show()
                    return
                }
                choose(shortcut.label, apps, apps.firstOrNull { it.packageName == current }, { it.label }) {
                    save(it.packageName)
                }
            }
            CnctCommand.Shortcut.ALARM -> {
                val minutes = current?.toIntOrNull() ?: 420
                TimePickerDialog(activity, { _, hour, minute -> save((hour * 60 + minute).toString()) },
                    minutes / 60, minutes % 60, android.text.format.DateFormat.is24HourFormat(activity)).show()
            }
            CnctCommand.Shortcut.VOICE_NOTE -> save("")
            CnctCommand.Shortcut.TIMER, CnctCommand.Shortcut.WEBSITE, CnctCommand.Shortcut.DIAL,
            CnctCommand.Shortcut.CALL_CONTACT, CnctCommand.Shortcut.SOS_TEXT -> {
                val timer = shortcut == CnctCommand.Shortcut.TIMER
                val dial = shortcut.privateNumber
                val field = EditText(activity).apply {
                    id = View.generateViewId()
                    hint = when {
                        timer -> "e.g. 30"
                        dial -> "Include the country code if needed"
                        else -> "https://example.com"
                    }
                    inputType = when {
                        timer -> InputType.TYPE_CLASS_NUMBER
                        dial -> InputType.TYPE_CLASS_PHONE
                        else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                    }
                    setSingleLine()
                    setText(current.orEmpty())
                }
                val body = ui.column().apply {
                    setPaddingRelative(ui.dp(24), 0, ui.dp(24), 0)
                    val label = when {
                        timer -> "Duration in seconds"
                        dial -> "Phone number"
                        else -> "Website address"
                    }
                    addView(ui.text(label).apply { labelFor = field.id })
                    addView(field)
                    if (dial) ui.add(this, ui.text(when (shortcut) {
                        CnctCommand.Shortcut.DIAL -> "The dialer opens with this number. Tap Call to place the call."
                        CnctCommand.Shortcut.SOS_TEXT -> "Enter the number of the contact who should receive the SOS and your location."
                        else -> "Enter the personal contact number that CNCT should call when armed."
                    }, secondary = true), 8)
                }
                val dialog = MaterialAlertDialogBuilder(activity).setTitle(shortcut.label)
                    .setView(body).setNegativeButton("Cancel", null).setPositiveButton("Save", null).create()
                dialog.show()
                dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                    val value = shortcut.normalize(field.text.toString())
                    if (value == null) {
                        field.error = when {
                            timer -> "Enter 1 to 86,400 seconds."
                            shortcut.handsFree -> "Enter a personal phone number with 7 to 15 digits."
                            dial -> "Enter a phone number with 3 to 15 digits."
                            else -> "Enter a valid web address."
                        }
                    } else {
                        save(value)
                        dialog.dismiss()
                    }
                }
            }
        }
    }

    fun refreshPairedControls() { refreshPairedControls?.invoke() }

    @android.annotation.SuppressLint("MissingPermission")
    fun showPairedControls() {
        val service = connectedService() ?: return
        val content = ui.column().apply { setPaddingRelative(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(16)) }
        val rowsView = ui.column()
        val scroll = ScrollView(activity).apply { addView(rowsView) }
        val dialog = MaterialAlertDialogBuilder(activity).setTitle("Controls in use").setView(content)
            .setNeutralButton("Bluetooth settings") { _, _ -> activity.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
            .setNegativeButton("Close", null).create()
        ui.add(content, scroll, 8)
        var lastRead = -1L
        var previous: List<Pair<String, String>>? = null
        val refresh = {
            val now = SystemClock.uptimeMillis()
            if (lastRead < 0 || now - lastRead >= 750) {
                lastRead = now
                val watchAddress = service.casioWatchAddress
                val watch = if (service.casioConnected) service.pairedCasioWatches()
                    .firstOrNull { it.address == watchAddress } else null
                val controllers = AndroidGamepadInput.connectedControls(activity.getSystemService(InputManager::class.java))
                val rows = buildList {
                    if (service.sonyConnected) {
                        val status = when {
                            service.sonyGripReady -> "Connected · ready"
                            service.controlInputsPaused -> "Connected · remote actions paused"
                            else -> "Connected · setting up"
                        }
                        add("Sony Bluetooth remote" to status)
                    }
                    if (service.casioConnected) {
                        add((runCatching { watch?.name }.getOrNull() ?: "Casio watch") to service.casioListenerState)
                    }
                    for (controller in controllers) {
                        val status = when {
                            !service.active -> "Connected · Bridge off"
                            service.controlInputsPaused -> "Connected · remote actions paused"
                            gamepadDryRun -> "Connected · dry run enabled"
                            else -> "Connected · works while OpenBridge is in focus"
                        }
                        add(controller.name to status)
                    }
                    if (service.desktopConnected) {
                        add((service.desktopName ?: "Computer") to "Connected · Bluetooth HID")
                    }
                    if (isEmpty()) add("" to if (service.hasPermissions())
                        "No controls in use. Choose a device to get started." else "Allow Nearby devices access to see connected controls.")
                }
                if (rows != previous) {
                    previous = rows
                    rowsView.removeAllViews()
                    for ((name, status) in rows) {
                        if (name.isNotBlank()) {
                            ui.add(rowsView, ui.text(name, bold = true), 12)
                        }
                        ui.add(rowsView, ui.text(status, UiKit.Type.small, secondary = true), 2)
                    }
                }
            }
        }
        refreshPairedControls = refresh
        dialog.setOnDismissListener { refreshPairedControls = null }
        refresh()
        dialog.show()
    }

    fun pickWatch() {
        val service = connectedService() ?: return
        val watches = service.pairedCasioWatches()
        val selected = service.casioWatchAddress
        val dialog = MaterialAlertDialogBuilder(activity).setTitle("Casio watch")
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Bluetooth settings") { _, _ -> activity.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
        if (selected != null) {
            dialog.setPositiveButton("Turn off") { _, _ -> service.selectCasioWatch(null); render(service) }
        }
        val choices = watches.map {
            val name = try {
                it.name
            } catch (_: SecurityException) {
                null
            }
            PairedDeviceChoice(it.address, name ?: "Paired Casio")
        }
        if (choices.isEmpty()) {
            dialog.setMessage(if (service.hasPermissions())
                "Pair an ABL-100WE, GW-B5600, GMW-B5000, DW-B5600 or GA-B2100 in Android Bluetooth settings, then choose it here. Available gestures vary by model."
                else "Allow Nearby devices access, then choose your paired watch.").show()
        } else dialog.setPairedDeviceChoices(activity, ui, choices, selected) { choice ->
            service.selectCasioWatch(choice.address)
            render(service)
        }
    }

    fun showOutputs() {
        val service = connectedService() ?: return
        val rows = buildList<Pair<String, () -> Unit>> {
            val player = service.mediaTarget?.let(service::mediaTargetLabel) ?: "Choose a player"
            add("Phone media · $player" to { pickMediaApp() })
            add("Desktop media · ${service.desktopTargetLabel}" to { pickComputer() })
            add("Camera shutter · ${service.shutterAccess.label}" to { showShutterAccess(service) })
            add("Sony ride highlight · ${service.sonyRideMarkerKey?.label() ?: "Unassigned"}" to { editRideMarker(service) })
            if (service.remoteProfile == RemoteProfile.COMBINED) {
                add("Route the whole grip · ${if (service.wholeGripRouting) "On" else "Off"}" to {
                    choose("Grip routing", listOf(false, true), service.wholeGripRouting,
                        { if (it) "Route every button. T and W change media volume." else "Route the rocker only" }) {
                        if (!service.setWholeGripRouting(it)) Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_SHORT).show()
                        render(service)
                        showOutputs()
                    }
                })
                add("Playback sharing · ${if (service.shareRockerPlayback) "On" else "Off"}" to { showPlaybackSharing(service) })
            }
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle("Output settings")
            .setItems(rows.map { it.first }.toTypedArray()) { _, index -> rows[index].second() }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun editRideMarker(service: BridgeService) {
        val profile = service.activeRemoteProfile
        choose("Sony ride highlight", listOf(null) + rideMarkerKeys, service.sonyRideMarkerKey,
            { it?.label() ?: "Unassigned" }) { key ->
            if (service.activeRemoteProfile != profile) return@choose
            if (!service.setSonyRideMarkerKey(key)) Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_SHORT).show()
            render(service)
        }
    }

    private fun editGripBank(service: BridgeService, mode: RockerMode) {
        val route = service.rockerRoute(mode)
        val camera = route.target == RockerTarget.CAMERA
        val rows = buildList<Pair<String, () -> Unit>> {
            add("Output · ${gripOutputSummaries(service).getValue(mode)}" to
                { pickRockerTarget(service, mode, route) })
            add("Button routines" to { chooseSonyRoutineButton(service, mode) })
            if (route.target == RockerTarget.DESKTOP) add("Choose paired computer" to { pickComputer() })
            if (camera) {
                add("Camera · ${service.bankCameraLabel(mode)}" to {
                    val selectedProfile = service.activeRemoteProfile
                    chooseCameraOutput(service.bankCameraChoices(), service.bankCameraTarget(mode)) { target ->
                        if (connectedService() !== service || service.activeRemoteProfile != selectedProfile ||
                            service.rockerRoute(mode) != route) return@chooseCameraOutput
                        if (!service.setBankCameraTarget(mode, target))
                            Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_SHORT).show()
                        render(service)
                        editGripBank(service, mode)
                    }
                })
                add("Rocker actions" to { editRockerRoute(mode) })
            }

        }
        MaterialAlertDialogBuilder(activity).setTitle("${mode.label()} device")
            .setItems(rows.map { it.first }.toTypedArray()) { _, index -> rows[index].second() }
            .setNegativeButton("Close", null).show()
    }

    private fun editBankButton(service: BridgeService, mode: RockerMode, key: SonyKey) {
        if (key == service.sonyRideMarkerKey) {
            editRideMarker(service)
            return
        }
        val route = service.rockerRoute(mode)
        if (service.bankTakeMacro(mode, key) != null || route.target == RockerTarget.UNASSIGNED) {
            assignTakeMacro(service, key, mode)
            return
        }
        val camera = route.target == RockerTarget.CAMERA
        val desktop = route.target == RockerTarget.DESKTOP
        val destination = if (desktop) RemoteProfile.DESKTOP_MEDIA else RemoteProfile.ANDROID_MEDIA
        val profile = service.activeRemoteProfile
        fun save(action: String) {
            if (connectedService() !== service || service.activeRemoteProfile != profile || service.rockerRoute(mode) != route) return
            if (!service.setBankAction(mode, key, camera, action))
                Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_SHORT).show()
            render(service)
            showInputMappings(service, Input.SONY)
        }
        if (camera) {
            choose(key.assignmentTitle(), MappingAction.entries, service.bankCameraAction(mode, key), MappingAction::label) { save(it.name) }
        } else {
            choose(key.assignmentTitle(), MediaMappingAction.options(desktop).filter { it != MediaMappingAction.RESUME_LAST },
                service.bankMediaAction(mode, key, destination), MediaMappingAction::label) { save(it.name) }
        }
    }

    private fun showShutterAccess(service: BridgeService) {
        choose("Camera shutter access", ShutterAccess.entries, service.shutterAccess, ShutterAccess::label) { access ->
            if (!service.setShutterAccess(access)) Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_SHORT).show()
            showOutputs()
        }
    }

    private fun showPlaybackSharing(service: BridgeService) {
        choose("Share playback between Zoom and Focus", listOf(false, true), service.shareRockerPlayback,
            { if (it) "Allow the same player or computer" else "Require different players or computers" }) { share ->
            if (!service.setShareRockerPlayback(share)) Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_LONG).show()
            showOutputs()
        }
    }

    private fun gripMappingSummary(service: BridgeService, key: SonyKey): String {
        if (key == service.sonyRideMarkerKey) return "${SessionAction.ADD_HIGHLIGHT.label} · Ride session"
        service.sonyTakeMacro(key)?.let { return "${service.routineName(it)} · Routine" }
        val target = service.remoteProfile
        if (target == RemoteProfile.CAMERA) {
            val action = service.mapping(key)
            if (action == MappingAction.UNASSIGNED) return action.label()
            return "${action.label()}\n${service.gripCameraLabel(key, action)}"
        }
        val action = service.mediaMapping(key)
        if (action == MediaMappingAction.UNASSIGNED) return action.label()
        return "${action.label()}\n${service.gripMediaAssignmentDestination(action)}"
    }

    private fun showInputMappings(service: BridgeService, input: Input, saved: Boolean = false) {
        val profile = service.activeRemoteProfile
        val target = service.remoteProfile
        val controllers = if (input == Input.CONTROLLER && !saved)
            AndroidGamepadInput.connectedControls(inputManager) else emptyList()
        val title = controllers.singleOrNull()?.name ?: input.label
        val content = ui.column().apply { setPaddingRelative(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(16)) }
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(title)
            .setView(ScrollView(activity).apply { addView(content) })
            .setPositiveButton("Done", null).create()
        val dismissIfStale: (BridgeService) -> Unit = { current ->
            if (current !== service || current.activeRemoteProfile != profile || current.remoteProfile != target) {
                dialog.dismiss()
            }
        }
        dismissStaleMappings = dismissIfStale
        dialog.setOnDismissListener {
            if (dismissStaleMappings === dismissIfStale) dismissStaleMappings = null
        }
        fun section(label: String) =
            ui.add(content, ui.text(label, bold = true).apply { isAccessibilityHeading = true }, 16)
        fun assignment(label: String, action: () -> Unit) {
            ui.add(content, ui.action(label) {
                dialog.dismiss()
                if (connectedService() === service && service.activeRemoteProfile == profile &&
                    service.remoteProfile == target) action()
            }.apply { gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START }, 8)
        }

        ui.add(content, ui.text("Profile · ${profile.name}", secondary = true))
        ui.add(content, ui.text("Tap a button or gesture below to change its action.", secondary = true), 4)
        when (input) {
            Input.SONY -> {
                if (target == RemoteProfile.COMBINED) {
                    if (service.wholeGripRouting) {
                        val bank = service.activeGripBank?.label()?.let { "$it active. " }.orEmpty()
                        ui.add(content, ui.text("${bank}After moving the grip switch, press either end of the rocker (T or W) to select its output.",
                            secondary = true), 8)
                    }
                    for ((mode, summary) in gripOutputSummaries(service)) {
                        section(mode.label())
                        assignment("Output · $summary") { openGripOutput(mode) }
                        val route = service.rockerRoute(mode)
                        val isMedia = route.target in setOf(RockerTarget.ANDROID, RockerTarget.DESKTOP)
                        val rockerActions = if (service.wholeGripRouting && isMedia)
                            listOf("Volume up", "Volume down")
                        else listOf(route.upper, route.lower).map { it.camera?.label() ?: it.media?.label() ?: "Unassigned" }
                        val rockerLabel = "T → ${rockerActions[0]}\nW → ${rockerActions[1]}"
                        if (service.wholeGripRouting && isMedia) ui.add(content, ui.text(rockerLabel, secondary = true), 8)
                        else assignment(rockerLabel) { editRockerRoute(mode) }
                        if (service.wholeGripRouting) {
                            for (key in bankRoutineButtons) {
                                val routine = service.bankTakeMacro(mode, key)
                                val action = when {
                                    key == service.sonyRideMarkerKey -> "${SessionAction.ADD_HIGHLIGHT.label} · Ride session"
                                    routine != null -> service.routineName(routine)
                                    route.target == RockerTarget.CAMERA -> service.bankCameraAction(mode, key).label()
                                    isMedia -> {
                                        val action = service.bankMediaAction(mode, key, if (route.target == RockerTarget.DESKTOP)
                                            RemoteProfile.DESKTOP_MEDIA else RemoteProfile.ANDROID_MEDIA)
                                        if (action == MediaMappingAction.LIKE_TRACK) "${action.label()} · ${service.spotifyPlaybackDestination()}"
                                        else action.label()
                                    }
                                    else -> "Unassigned"
                                }
                                assignment("${key.assignmentTitle()} → $action") { editBankButton(service, mode, key) }
                            }
                        }
                    }
                    if (!service.wholeGripRouting) {
                        section("Other grip buttons")
                        for (key in bankRoutineButtons) {
                            val label = when {
                                key == service.sonyRideMarkerKey -> "${SessionAction.ADD_HIGHLIGHT.label} · Ride session"
                                key == SonyKey.MOVIE -> service.sonyTakeMacro(key)?.let(service::routineName) ?: combinedSummary(service)
                                else -> service.sonyTakeMacro(key)?.let(service::routineName) ?: "Unassigned"
                            }
                            assignment("${key.assignmentTitle()} → $label") { editIdentifiedGrip(service, key) }
                        }
                    }
                } else {
                    for (key in assignableRemoteKeys) {
                        assignment("${key.assignmentTitle()} → ${gripMappingSummary(service, key)}") {
                            editIdentifiedGrip(service, key)
                        }
                    }
                    assignment("Restore default grip mappings") { confirmRestoreGripMappings(service) }
                }
            }
            Input.CASIO -> {
                if (service.casioWatchAddress == null) ui.add(content, ui.text("No watch selected", secondary = true), 8)
                else ui.add(content, ui.text(service.casioListenerState, secondary = true), 8)
                val shortPress = listOfNotNull(
                    "Lower-right press → ${service.casioShortSummary}", service.casioShortDestination,
                ).joinToString("\n")
                assignment(shortPress) { editCasioShort() }
                val holds = listOf(true to "FIND", false to "CNCT")
                for ((find, gesture) in holds) {
                    val slot = service.casioHoldSlot(find)
                    val summary = listOfNotNull(service.casioHoldSummary(slot), service.casioHoldDestination(slot))
                        .joinToString("\n")
                    assignment("$gesture hold → $summary") { editCasioHold(find) }
                }
                if (holds.any { service.casioHoldAction(service.casioHoldSlot(it.first)) == CasioCnctAction.RUN_COMBINED })
                    assignment(combinedSummary(service)) { showCombinedConfiguration(service) }
                for ((find, gesture) in holds) {
                    val slot = service.casioHoldSlot(find)
                    val shortcut = service.casioHoldAction(slot).command as? CnctCommand.Shortcut ?: continue
                    if (!shortcut.handsFree || service.casioHoldValue(slot)?.let(shortcut::normalize) == null) continue
                    ui.add(content, ui.text(CasioHandsFreeService.status, secondary = true), 8)
                    assignment(if (CasioHandsFreeService.armed) "Disarm Casio hands-free" else "Arm $gesture hands-free") {
                        toggleCasioHandsFree(find)
                    }
                }
            }
            Input.CONTROLLER -> {
                val supported = if (saved) PadButton.entries.filterNot(PadButton::onScreen) else controllers.flatMap { AndroidGamepadInput.supportedButtons(it) }.distinct()
                ui.add(content, controllerPauseSwitch(service), 8)
                for (button in supported) {
                    assignment(service.controllerAssignmentSummary(button) ?: "${button.label} → Unassigned") {
                        editControllerAssignment(service, button)
                    }
                }
                if (supported.isEmpty()) ui.add(content, ui.text("No supported buttons reported. Open Settings and choose Test a button.", secondary = true), 8)
            }
        }
        dialog.show()
    }

    private fun confirmRestoreGripMappings(service: BridgeService) {
        val profile = service.activeRemoteProfile
        val target = service.remoteProfile
        MaterialAlertDialogBuilder(activity).setTitle("Restore default grip mappings?")
            .setMessage("This resets the Sony grip mappings for ${profile.name} · ${target.label()}.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Restore") { _, _ ->
                if (service.activeRemoteProfile == profile && service.remoteProfile == target) {
                    service.restoreRemoteMappings()
                    render(service)
                }
            }.show()
    }

    private fun showCombinedConfiguration(service: BridgeService, key: SonyKey? = null) {
        val actions = service.combinedActions
        val rows = buildList<Pair<String, () -> Unit>> {
            add("Camera · ${if (actions.photo) "Take photo" else "Unassigned"}" to {
                choose("Camera action", listOf(false, true), actions.photo,
                    { if (it) "Take photo" else "Unassigned" }) { enabled ->
                    service.setCombinedActions(service.combinedActions.copy(photo = enabled))
                    render(service)
                }
            })
            add("Phone · ${actions.android.label()}" to { editCombinedMedia(false) })
            add("Computer · ${actions.desktop.label()}" to { editCombinedMedia(true) })
            if (key != null) add("Assign a saved routine" to { assignTakeMacro(service, key) })
        }
        MaterialAlertDialogBuilder(activity).setTitle("Combined actions")
            .setItems(rows.map { it.first }.toTypedArray()) { _, index -> rows[index].second() }
            .setNegativeButton("Close", null).show()
    }

    private fun rockerOutputLabel(service: BridgeService, target: RockerTarget, player: String?): String = when (target) {
        RockerTarget.ANDROID -> player?.let(service::mediaTargetLabel)?.let { "Phone · $it" } ?: "Phone · Choose a player"
        RockerTarget.DESKTOP -> "Computer · ${service.desktopTargetLabel}"
        RockerTarget.CAMERA -> if (service.wholeGripRouting) "Camera" else target.label()
        else -> target.label()
    }

    fun pickComputer(onSelected: () -> Unit = {}) {
        val service = connectedService() ?: return
        val computers = service.desktopComputers()
        val dialog = MaterialAlertDialogBuilder(activity).setTitle("Paired computer")
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Bluetooth settings") { _, _ ->
                activity.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            }
        if (computers.isEmpty()) {
            dialog.setMessage("Pair this phone and your computer in Bluetooth settings, then choose the computer here.").show()
        } else {
            val choices = computers.map { PairedDeviceChoice(it.address, it.name) }
            dialog.setPairedDeviceChoices(activity, ui, choices, service.desktopAddress) { choice ->
                service.selectDesktopComputer(choice.address)
                render(service)
                onSelected()
            }
        }
    }

    private fun editCombinedMedia(forDesktop: Boolean) {
        val service = connectedService() ?: return
        val actions = service.combinedActions
        val current = if (forDesktop) actions.desktop else actions.android
        val title = if (forDesktop) "Record button · Desktop media" else "Record button · Android media"
        choose(title, MediaMappingAction.options(forDesktop), current, MediaMappingAction::label) { action ->
            val latest = service.combinedActions
            service.setCombinedActions(if (forDesktop) latest.copy(desktop = action) else latest.copy(android = action))
            render(service)
        }
    }

    private fun editRockerRoute(mode: RockerMode) {
        val service = connectedService() ?: return
        val route = service.rockerRoute(mode)
        if (route.target == RockerTarget.UNASSIGNED) {
            pickRockerTarget(service, mode, route)
            return
        }
        val options = arrayOf(
            "Output · ${gripOutputSummaries(service).getValue(mode)}",
            "${mode.upper.label()} · ${route.upper.label()}",
            "${mode.lower.label()} · ${route.lower.label()}"
        )
        val dialog = MaterialAlertDialogBuilder(activity).setTitle("${mode.label()} rocker")
            .setItems(options) { _, index ->
                if (index == 0) {
                    pickRockerTarget(service, mode, route)
                } else {
                    val upper = index == 1
                    val key = if (upper) mode.upper else mode.lower
                    val current = if (upper) route.upper else route.lower
                    choose(key.label(), RockerAction.options(route.target), current, RockerAction::label) { action ->
                        if (service.rockerRoute(mode) == route) {
                            if (!service.setRockerRoute(mode, if (upper) route.copy(upper = action) else route.copy(lower = action))) {
                                Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_SHORT).show()
                            }
                        }
                        render(service)
                    }
                }
            }
            .setNegativeButton("Close", null)
        if (route.target == RockerTarget.DESKTOP) dialog.setNeutralButton("Choose computer") { _, _ -> pickComputer() }
        dialog.show()
    }

    private fun pickRockerTarget(service: BridgeService, mode: RockerMode, route: RockerRoute) {
        val profile = service.activeRemoteProfile
        val currentPlayer = service.rockerPlayer(mode)
        val mediaPlayers = service.mediaTargets()
        val available = buildList<Pair<RockerTarget, String?>> {
            for (target in listOf(RockerTarget.UNASSIGNED, RockerTarget.CAMERA, RockerTarget.DESKTOP)) add(target to null)
            for (player in mediaPlayers) add(RockerTarget.ANDROID to player)
            if (route.target == RockerTarget.ANDROID && currentPlayer != null && (RockerTarget.ANDROID to currentPlayer) !in this) {
                add(RockerTarget.ANDROID to currentPlayer)
            }
        }.filter { (target, player) ->
            service.rockerPlaybackOwner(mode, RockerRoute.defaults(target), player) == null
        }
        val current = route.target to currentPlayer.takeIf { route.target == RockerTarget.ANDROID }
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("${mode.label()} output")
            .setSingleChoiceItems(available.map { (target, player) ->
                rockerOutputLabel(service, target, player)
            }.toTypedArray(), available.indexOf(current)) { window, index ->
                window.dismiss()
                if (service.activeRemoteProfile != profile || service.rockerRoute(mode) != route) return@setSingleChoiceItems
                val (target, player) = available[index]
                val next = if (target == route.target) route else RockerRoute.defaults(target)
                if (!service.setRockerRoute(mode, next, player)) {
                    Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_SHORT).show()
                }
                render(service)
            }
            .setNegativeButton("Close", null)
        if (!service.mediaAccessGranted) {
            dialog.setPositiveButton("Media access") { _, _ -> requestNotificationAccess() }
        }
        dialog.show()
    }

    private fun requestNotificationAccess() {
        try {
            activity.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, "Notification access settings are unavailable.", Toast.LENGTH_LONG).show()
        }
    }

    fun pickMediaApp() {
        val service = connectedService() ?: return
        if (!service.mediaAccessGranted) {
            requestNotificationAccess()
            return
        }
        val apps = service.mediaTargets()
        if (apps.isEmpty()) {
            Toast.makeText(activity, "Start playback in a media app, then try again.", Toast.LENGTH_LONG).show()
        } else {
            choose("Media app", apps, service.mediaTarget, { service.mediaTargetLabel(it) }) {
                service.selectMediaTarget(it)
                render(service)
            }
        }
    }

    private fun edit(key: SonyKey) {
        val service = connectedService() ?: return
        if (key == service.sonyRideMarkerKey) {
            editRideMarker(service)
            return
        }
        val profile = service.remoteProfile
        if (profile == RemoteProfile.COMBINED) {
            return
        }
        if (service.sonyTakeMacro(key) != null) {
            assignTakeMacro(service, key)
            return
        }
        val title = key.assignmentTitle()
        if (profile == RemoteProfile.CAMERA) {
            val named = service.activeRemoteProfile
            choose(title, MappingAction.entries, service.mapping(key), MappingAction::label,
                shared = { assignTakeMacro(service, key) }) { action ->
                fun save(target: String?) {
                    if (connectedService() !== service || service.remoteProfile != profile ||
                        service.activeRemoteProfile != named) return
                    if (!service.setMapping(key, action, target))
                        Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_SHORT).show()
                    render(service)
                }
                if (connectedService() !== service || service.remoteProfile != profile ||
                    service.activeRemoteProfile != named) return@choose
                val choices = service.gripCameraChoices(key, action)
                val target = service.gripCameraTarget(key)
                if (action == MappingAction.UNASSIGNED || (choices.isEmpty() && target == null)) save(null)
                else chooseCameraOutput(choices, target, ::save)
            }
        } else {
            val options = MediaMappingAction.options(profile == RemoteProfile.DESKTOP_MEDIA)
            choose(title, options, service.mediaMapping(key), MediaMappingAction::label,
                shared = { assignTakeMacro(service, key) }) {
                if (service.remoteProfile != profile) return@choose
                service.setMediaMapping(key, it)
                render(service)
            }
        }
    }

    private fun assignedAction(service: BridgeService, key: SonyKey): String =
        if (key == service.sonyRideMarkerKey) {
            SessionAction.ADD_HIGHLIGHT.label
        } else if (service.remoteProfile == RemoteProfile.CAMERA) {
            service.sonyTakeMacro(key)?.let(service::routineName) ?: service.mapping(key).let { action ->
                if (service.gripCameraTarget(key) == null) action.label()
                else "${action.label()} · ${service.gripCameraLabel(key, action)}"
            }
        } else {
            service.sonyTakeMacro(key)?.let(service::routineName) ?: service.mediaMapping(key).label()
        }

    private data class RoutineRow(val ref: RoutineRef, val name: String)

    private lateinit var routineRows: LinearLayout
    private lateinit var routineProfile: TextView
    private lateinit var routinePageStatus: TextView
    private lateinit var cancelRoutine: View
    private lateinit var routineSharing: android.widget.Button
    private var routinePageSnapshot: Pair<String, List<RoutineRow>>? = null

    fun buildRoutines(parent: LinearLayout) {
        ui.heading(parent, "Routines", "Run a saved routine or set when it starts.")
        routineProfile = ui.text("", secondary = true)
        ui.add(parent, routineProfile)
        val create = ui.action("New routine", primary = true) {
            connectedService()?.let { editTakeMacro(it, RoutineRef(UUID.randomUUID().toString())) }
        }
        ui.add(parent, create, 8)
        routinePageStatus = ui.text("", secondary = true).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        ui.add(parent, routinePageStatus, 8)
        cancelRoutine = ui.action("Cancel armed routine") {
            connectedService()?.let { service ->
                service.cancelArmedRoutine()
                renderRoutines(service)
            }
        }.apply { visibility = View.GONE }
        ui.add(parent, cancelRoutine, 8)
        routineRows = ui.column()
        ui.add(parent, routineRows, 8)
        routineSharing = ui.action("Routine sharing") {
            val service = connectedService() ?: return@action
            val profile = service.activeRemoteProfile
            choose("Action and routine sharing", listOf(false, true), service.shareRoutinesAcrossRemotes,
                { if (it) "Allow inputs to reuse actions and routines" else "Use one input control per action or routine" }) {
                if (service.activeRemoteProfile == profile && !service.setShareRoutinesAcrossRemotes(it)) {
                    Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_LONG).show()
                }
                renderRoutines(service)
            }
        }
        ui.add(parent, routineSharing, 8)
    }

    fun renderRoutines(service: BridgeService) {
        val profile = service.activeRemoteProfile
        routineProfile.update("Profile · ${profile.name}")
        val feedback = service.takeMacroFeedback
        routinePageStatus.update(feedback)
        routinePageStatus.visibility = if (feedback.isBlank()) View.GONE else View.VISIBLE
        cancelRoutine.visibility = if (service.routineArmed) View.VISIBLE else View.GONE
        routineSharing.update("Action sharing · ${if (service.shareRoutinesAcrossRemotes) "On" else "Off"}")
        val entries = service.routines.map { RoutineRow(it, service.routineName(it)) }
        val snapshot = profile.id to entries
        if (routinePageSnapshot == snapshot) return
        routinePageSnapshot = snapshot
        routineRows.removeAllViews()
        for ((take, name) in entries) {
            val card = ui.card(routineRows, name)
            fun current() = connectedService()?.takeIf {
                it.activeRemoteProfile.id == profile.id && take in it.routines
            }
            ui.row(card, ui.action("Run") { current()?.let { chooseRoutineStart(it, take) } }
                .apply { contentDescription = "Run $name" },
                ui.action("Edit") { current()?.let { editTakeMacro(it, take) } }
                    .apply { contentDescription = "Edit $name" })
        }
    }

    private fun chooseRoutineStart(service: BridgeService, take: RoutineRef) {
        val profileId = service.activeRemoteProfile.id
        fun run(delayMs: Long = 0, description: String = "", recordingTarget: Recording? = null,
                countdown: Boolean = false, wakeAtScheduledTime: Boolean = false) {
            if (connectedService() !== service || service.activeRemoteProfile.id != profileId) return
            service.runTakeMacroFromUi(take, delayMs, description, recordingTarget,
                keepAwakeForCountdown = countdown, wakeAtScheduledTime = wakeAtScheduledTime)
            if (service.remoteFeedback.isNotBlank())
                Toast.makeText(activity, service.remoteFeedback, Toast.LENGTH_LONG).show()
            render(service)
        }
        val triggers = buildList {
            add("Run now")
            add("Start a countdown")
            add("Schedule a time")
            if (service.routineSupportsRecordingTrigger(take)) add("When camera recording changes")
        }
        MaterialAlertDialogBuilder(activity).setTitle(service.routineName(take))
            .setItems(triggers.toTypedArray()) { _, choice ->
                when (choice) {
                    0 -> run()
                    1 -> choose("Start in", listOf(5, 10, 30, 60), null, { "$it seconds" }) { seconds ->
                        run(seconds * 1000L, "Starting in $seconds seconds", countdown = true)
                    }
                    2 -> scheduleRoutine(take, service) { delay, description, wake ->
                        run(delay, description, wakeAtScheduledTime = wake)
                    }
                    3 -> chooseRecordingTrigger { target, description -> run(description = description, recordingTarget = target) }
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun chooseRecordingTrigger(arm: (Recording, String) -> Unit) {
        val states = listOf(Recording.RECORDING to "Camera starts recording", Recording.IDLE to "Camera stops recording")
        MaterialAlertDialogBuilder(activity).setTitle("Run on the next camera change")
            .setItems(states.map { it.second }.toTypedArray()) { _, index ->
                val (state, description) = states[index]
                MaterialAlertDialogBuilder(activity).setTitle(description)
                    .setMessage("Run once when the connected camera confirms this change. The trigger expires after 15 minutes.")
                    .setPositiveButton("Arm") { _, _ -> arm(state, description) }
                    .setNegativeButton("Cancel", null).show()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun scheduleRoutine(take: RoutineRef, service: BridgeService, arm: (Long, String, Boolean) -> Unit) {
        val initial = ZonedDateTime.now().plusMinutes(1)
        TimePickerDialog(activity, { _, hour, minute ->
            val now = ZonedDateTime.now()
            val time = nextRoutineClockTime(now, LocalTime.of(hour, minute))
            val day = if (time.toLocalDate() == now.toLocalDate()) "today" else "tomorrow"
            val clock = android.text.format.DateFormat.getTimeFormat(activity)
                .format(java.util.Date.from(time.toInstant()))
            val description = "$clock $day"
            val canWake = service.canWakeScheduledRoutine
            val details = if (canWake) "Android can wake the running bridge at $description. Keep the bridge on and the targets ready."
                else "Runs at $description if the bridge and its targets are awake. Allow Alarms & reminders to let Android wake the bridge."
            val dialog = MaterialAlertDialogBuilder(activity).setTitle("Arm ${service.routineName(take)}?")
                .setMessage(details)
                .setPositiveButton(if (canWake) "Arm" else "Arm while awake") { _, _ ->
                    val delay = Duration.between(ZonedDateTime.now(), time).toMillis()
                    if (delay > 0) arm(delay, description, canWake)
                    else Toast.makeText(activity, "That time has passed. Choose another time.", Toast.LENGTH_LONG).show()
                }
                .setNegativeButton("Cancel", null)
            if (!canWake) dialog.setNeutralButton("Alarm access") { _, _ ->
                try {
                    activity.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        Uri.fromParts("package", activity.packageName, null)))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(activity, "Open Alarms & reminders in Android settings.", Toast.LENGTH_LONG).show()
                }
            }
            dialog.show()
        }, initial.hour, initial.minute, android.text.format.DateFormat.is24HourFormat(activity)).show()
    }

    private fun chooseSonyRoutineButton(service: BridgeService, mode: RockerMode? = null) {
        val profile = service.activeRemoteProfile.id
        val target = service.remoteProfile
        val keys = (if (mode == null) assignableRemoteKeys else bankRoutineButtons)
            .filterNot { it == service.sonyRideMarkerKey }
        val title = mode?.let { "${it.label()} buttons" } ?: "Sony grip button"
        choose(title, keys, null, { key ->
            val routine = if (mode == null) service.sonyTakeMacro(key) else service.bankTakeMacro(mode, key)
            if (routine == null) key.assignmentTitle() else "${key.assignmentTitle()} · ${service.routineName(routine)}"
        }) { key ->
            if (service.activeRemoteProfile.id == profile && service.remoteProfile == target)
                assignTakeMacro(service, key, mode)
        }
    }

    private fun assignTakeMacro(service: BridgeService, key: SonyKey, mode: RockerMode? = null) {
        val profile = service.activeRemoteProfile.id
        val target = service.remoteProfile
        val current = if (mode == null) service.sonyTakeMacro(key) else service.bankTakeMacro(mode, key)
        val slot = if (mode == null) sonyRoutineKey(target, key) else bankRoutineKey(mode, key)
        chooseSharedAction(service, slot, current, "Use button assignment") {
            if (service.activeRemoteProfile.id == profile && service.remoteProfile == target) {
                if (mode == null) service.setSonyTakeMacro(key, it) else service.setBankTakeMacro(mode, key, it)
                render(service)
            }
        }
    }

    private fun editTakeMacro(service: BridgeService, take: RoutineRef) {
        RoutineEditor(activity, ui, service, take, ::editRoutineOrder) { render(service) }.show()
    }

    private fun editRoutineOrder(initial: List<RoutineStepKind>, save: (List<RoutineStepKind>) -> Unit) {
        val steps = initial.toMutableList()
        val adapter = ArrayAdapter(activity, android.R.layout.simple_list_item_single_choice,
            steps.map { it.label }.toMutableList())
        var selected = 0
        val dialog = MaterialAlertDialogBuilder(activity).setTitle("Action order")
            .setSingleChoiceItems(adapter, selected, null)
            .setNegativeButton("Move earlier", null)
            .setNeutralButton("Move later", null)
            .setPositiveButton("Done") { _, _ -> save(steps.toList()) }
            .create()
        dialog.show()
        val earlier = dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE)
        val later = dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL)
        fun updateMoves() {
            earlier.isEnabled = selected > 0
            later.isEnabled = selected < steps.lastIndex
        }
        dialog.listView?.setOnItemClickListener { _, _, index, _ ->
            selected = index
            updateMoves()
        }
        fun move(offset: Int) {
            val next = selected + offset
            if (next !in steps.indices) return
            val step = steps.removeAt(selected)
            steps.add(next, step)
            selected = next
            adapter.clear()
            adapter.addAll(steps.map { it.label })
            dialog.listView?.setItemChecked(selected, true)
            dialog.listView?.setSelection(selected)
            updateMoves()
        }
        earlier.setOnClickListener { move(-1) }
        later.setOnClickListener { move(1) }
        updateMoves()
    }

    private enum class ProfileEdit(val title: String, val confirm: String) {
        BLANK("New blank profile", "Create"),
        TEMPLATE("New profile from template", "Create"),
        DUPLICATE("Duplicate current profile", "Duplicate"),
        RENAME("Rename current profile", "Rename"),
    }

    private fun manageProfiles(service: BridgeService) {
        choose("Manage profiles", ProfileEdit.entries, null, ProfileEdit::title) { edit ->
            if (edit == ProfileEdit.TEMPLATE) {
                choose("Profile templates", NamedRemoteProfiles.Template.entries, null,
                    { "${it.title} · ${it.description}" }) { template ->
                    editProfileName(service, edit, template)
                }
            } else editProfileName(service, edit)
        }
    }

    private fun editProfileName(service: BridgeService, edit: ProfileEdit, template: NamedRemoteProfiles.Template? = null) {
        val initialProfile = service.activeRemoteProfile
        val field = EditText(activity).apply {
            id = View.generateViewId()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine()
            if (edit == ProfileEdit.RENAME) setText(initialProfile.name)
            else if (template != null) setText(template.title)
        }
        val form = ui.column().apply {
            setPaddingRelative(ui.dp(24), 0, ui.dp(24), 0)
            addView(ui.text("Profile name").apply { labelFor = field.id })
            addView(field)
        }
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(template?.title ?: edit.title).setView(form)
            .setNegativeButton("Cancel", null).setPositiveButton(edit.confirm, null).create()
        dialog.show()
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            if (initialProfile != service.activeRemoteProfile) {
                dialog.dismiss()
                return@setOnClickListener
            }
            val name = field.text.toString()
            val error = when (edit) {
                ProfileEdit.BLANK -> service.createNamedRemoteProfile(name)
                ProfileEdit.TEMPLATE -> service.createNamedRemoteProfile(name, template = checkNotNull(template))
                ProfileEdit.DUPLICATE -> service.createNamedRemoteProfile(name, copyCurrent = true)
                ProfileEdit.RENAME -> service.renameNamedRemoteProfile(name)
            }
            if (error != null) field.error = error
            else {
                dialog.dismiss()
                render(service)
            }
        }
    }

    private fun <T> choose(title: String, options: List<T>, current: T?, label: (T) -> String,
        shared: (() -> Unit)? = null, selected: (T) -> Unit) {
        MaterialAlertDialogBuilder(activity).setTitle(title)
            .setSingleChoiceItems(options.map(label).toTypedArray(), options.indexOf(current)) { dialog, index ->
                dialog.dismiss()
                selected(options[index])
            }
            .setNegativeButton("Cancel", null)
            .apply { if (shared != null) setNeutralButton("Choose shared action") { _, _ -> shared() } }.show()
    }

    private fun TextView.update(value: String) { if (text.toString() != value) text = value }
}

private fun SonyKey.assignmentTitle() = if (this == SonyKey.SHUTTER_HALF) "Half shutter (on release)" else label()

private fun RockerMode.label() = if (this == RockerMode.ZOOM) "Zoom" else "Focus"

private fun RockerTarget.label() = when (this) {
    RockerTarget.UNASSIGNED -> "Unassigned"
    RockerTarget.CAMERA -> "DJI camera"
    RockerTarget.ANDROID -> "Phone media"
    RockerTarget.DESKTOP -> "Desktop media"
}

private fun RockerAction.label() = camera?.label() ?: media?.label() ?: "Unassigned"
