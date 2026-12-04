package app.gripbridge.remote

import android.Manifest
import android.content.DialogInterface
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import app.gripbridge.BridgeService
import app.gripbridge.core.MacroStepPolicy
import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.PhoneControl
import app.gripbridge.core.RoutineCondition
import app.gripbridge.core.RoutineMicPreset
import app.gripbridge.core.RoutineRef
import app.gripbridge.core.RoutineStepKind
import app.gripbridge.core.RoutineStepKind.*
import app.gripbridge.core.ShootingMode
import app.gripbridge.core.TakeMacroSettings
import app.gripbridge.core.label
import app.gripbridge.core.taskerTaskName
import app.gripbridge.insta360.Insta360Camera
import app.gripbridge.insta360.X4Preset
import app.gripbridge.insta360.X4PresetChoices
import app.gripbridge.ui.UiKit
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.JsonElement

internal class RoutineEditor(
    private val activity: AppCompatActivity,
    private val ui: UiKit,
    private val service: BridgeService,
    private val routine: RoutineRef,
    private val editOrder: (List<RoutineStepKind>, (List<RoutineStepKind>) -> Unit) -> Unit,
    phoneActionOnly: Boolean = false,
    private val onSaved: (() -> Unit)? = null,
    private val onChanged: () -> Unit,
) {
    private var draft = service.takeMacroSettings(routine).let {
        if (phoneActionOnly) it.copy(phoneControl = PhoneControl.FLASHLIGHT_ON) else it
    }
    private val profile = service.activeRemoteProfile

    fun show() {
        val isNew = routine !in service.routines
        val form = form()
        val name = form.field("Routine name", if (isNew) "" else service.routineName(routine))
        val result = ui.text("", secondary = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        ui.add(form.body, result)
        fun showResult(message: String) {
            result.text = message
            result.visibility = if (message.isEmpty()) View.GONE else View.VISIBLE
            if (message.isNotEmpty()) result.post {
                result.requestRectangleOnScreen(android.graphics.Rect(0, 0, result.width, result.height))
            }
        }
        val steps = ui.column()
        ui.add(form.body, steps, 8)
        fun renderSteps() {
            showResult("")
            steps.removeAllViews()
            val active = draft.order.filter(draft::includes)
            if (active.isEmpty()) ui.add(steps, ui.text("No steps yet.", secondary = true))
            for (step in active) {
                ui.add(steps, ui.action(stepSummary(step)) { editStep(step, ::renderSteps) }, 8)
            }
            val available = draft.order.filter { it != TASKER && !draft.includes(it) }
            if (available.isNotEmpty()) ui.add(steps, ui.action("Add step", primary = true) {
                MaterialAlertDialogBuilder(activity).setTitle("Add step")
                    .setItems(available.map { it.label }.toTypedArray()) { _, index ->
                        editStep(available[index], ::renderSteps)
                    }.setNegativeButton("Cancel", null).show()
            }, 8)
            if (active.size > 1) ui.add(steps, ui.action("Reorder steps") {
                editOrder(active) { reordered ->
                    val remaining = reordered.iterator()
                    draft = draft.copy(order = draft.order.map { if (draft.includes(it)) remaining.next() else it })
                    renderSteps()
                }
            }, 8)
            ui.add(steps, ui.action("Routine options") { editOptions(::renderSteps) }, 8)
        }
        renderSteps()
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(service.routineName(routine))
            .setView(form.scroll()).setNegativeButton("Cancel", null).setPositiveButton("Save", null)
            .apply { if (routine.isCustom && !isNew) setNeutralButton("Delete", null) }
            .show()
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL)?.setOnClickListener {
            MaterialAlertDialogBuilder(activity).setTitle("Delete ${service.routineName(routine)}?")
                .setMessage("Buttons assigned to this routine will lose that assignment.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete") { _, _ ->
                    if (profile != service.activeRemoteProfile) return@setPositiveButton
                    if (service.deleteRoutine(routine)) dialog.dismiss()
                    else showResult(service.remoteFeedback)
                    onChanged()
                }.show()
        }
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val title = name.text.toString().trim()
            if (!PortableRemoteProfile.validName(title)) {
                name.error = "Enter a name of 1 to 40 characters."
                name.requestFocus()
                return@setOnClickListener
            }
            if (profile != service.activeRemoteProfile) {
                dialog.dismiss()
                return@setOnClickListener
            }
            val issue = when {
                !draft.hasActions -> "Add at least one step before saving."
                draft.x4Preset != null && !isX4Target(draft.cameraTarget) -> "Choose the Insta360 X4 for this shooting preset."
                draft.phoneControl == PhoneControl.OPEN_APP && draft.shortcutApp == null -> "Choose an installed app for this step."
                draft.taskerEnabled && draft.taskerTask == null -> "Open Tasker and enter the task name."
                draft.wakeEnabled && draft.wakeTarget == null -> "Open Wake computer and enter its address."
                draft.wakeEnabled && draft.waitForObs && draft.obsRecording &&
                    draft.order.indexOf(WAKE) > draft.order.indexOf(OBS) -> "Move Wake computer before OBS."
                else -> null
            }
            if (issue != null) {
                showResult(issue)
                return@setOnClickListener
            }
            if (service.saveTakeMacroSettings(routine, draft.copy(name = title))) {
                dialog.dismiss()
                onSaved?.invoke()
            }
            else showResult(service.remoteFeedback)
            onChanged()
        }
    }

    private fun stepSummary(step: RoutineStepKind): String = when (step) {
        CAMERA -> "Camera · ${cameraAction().label} · ${service.routineCameraLabel(draft.cameraTarget)}"
        PHONE -> listOfNotNull("Android media · ${draft.phoneAction.label()}",
            draft.phonePlayer?.takeIf { draft.usesSelectedPhonePlayer }?.let(service::routinePhonePlayerLabel))
            .joinToString(" · ")
        DESKTOP -> "Computer media · ${draft.desktopAction.label()}"
        OBS -> "OBS · ${recordingLabel(draft.recording)}"
        RIDE -> "Add ride highlight"
        MIC -> "USB microphone · ${draft.micPreset.label}"
        TASKER -> draft.taskerTask?.let { "Tasker · $it" } ?: "Tasker"
        WAKE -> "Wake computer"
        PHONE_CONTROL -> service.phoneControlLabel(draft)
    }.let { summary ->
        service.routineStepReassignment(draft, step)?.let { "$summary · $it" } ?: summary
    }

    private fun recordingLabel(start: Boolean) = if (start) "Start recording" else "Stop recording"

    private enum class CameraAction(val label: String, val recording: Boolean?, val mode: ShootingMode? = null) {
        START("Start recording", true), STOP("Stop recording", false), PHOTO("Take photo", null),
        PHOTO_MODE("Select Photo mode", null, ShootingMode.PHOTO),
        VIDEO_MODE("Select Video mode", null, ShootingMode.VIDEO),
        X4_PRESET("Apply X4 shooting preset", null)
    }

    private fun cameraAction() = when {
        draft.x4Preset != null -> CameraAction.X4_PRESET
        draft.shootingMode == ShootingMode.PHOTO -> CameraAction.PHOTO_MODE
        draft.shootingMode == ShootingMode.VIDEO -> CameraAction.VIDEO_MODE
        draft.cameraPhoto -> CameraAction.PHOTO
        draft.recording -> CameraAction.START
        else -> CameraAction.STOP
    }

    private fun editOptions(onApply: () -> Unit) {
        val form = form()
        val condition = form.select("Only if", RoutineCondition.entries, draft.condition, RoutineCondition::label)
        val camera = form.cameraSource()
        MaterialAlertDialogBuilder(activity).setTitle("Routine options").setView(form.scroll())
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Apply") { _, _ ->
                draft = draft.copy(condition = condition(), cameraTarget = camera())
                onApply()
            }.show()
    }

    private fun editStep(step: RoutineStepKind, onApply: () -> Unit) {
        val existing = draft.includes(step)
        val form = form()
        val policy = when (step) {
            CAMERA -> draft.camera
            PHONE -> draft.phone
            DESKTOP -> draft.desktop
            OBS -> draft.obs
            RIDE -> draft.ride
            MIC -> draft.mic
            TASKER -> draft.tasker
            WAKE -> draft.wake
            PHONE_CONTROL -> draft.phoneControlPolicy
        }
        val configure = stepForm(step, form)
        val timeout = form.field("Timeout (seconds)", policy.timeoutSeconds.toString(), InputType.TYPE_CLASS_NUMBER)
        val keepGoing = form.toggle("Continue if this step fails or times out", policy.continueOnFailure)
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(step.label).setView(form.scroll())
            .setNegativeButton("Cancel", null).setPositiveButton("Apply", null)
            .apply {
                if (existing) setNeutralButton("Remove step") { _, _ ->
                    draft = when (step) {
                        CAMERA -> draft.copy(cameraEnabled = false, cameraPhoto = false, shootingMode = null, x4Preset = null)
                        PHONE -> draft.copy(phoneAction = MediaMappingAction.UNASSIGNED, phonePlayer = null)
                        DESKTOP -> draft.copy(desktopAction = MediaMappingAction.UNASSIGNED)
                        OBS -> draft.copy(obsRecording = false,
                            obsNeedsAssignment = draft.obsNeedsAssignment && draft.wakeEnabled && draft.waitForObs)
                        RIDE -> draft.copy(rideHighlight = false)
                        MIC -> draft.copy(micPreset = RoutineMicPreset.NONE,
                            micNeedsAssignment = false, micReceiverSerial = null)
                        TASKER -> draft.copy(taskerEnabled = false)
                        WAKE -> draft.copy(wakeEnabled = false,
                            obsNeedsAssignment = draft.obsNeedsAssignment && draft.obsRecording)
                        PHONE_CONTROL -> draft.copy(phoneControl = null, shortcutApp = null)
                    }
                    onApply()
                }
            }.show()
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val seconds = timeout.text.toString().toIntOrNull()?.takeIf { it in 1..30 }
            if (seconds == null) {
                timeout.error = "Enter 1 to 30 seconds."
                timeout.requestFocus()
                return@setOnClickListener
            }
            val updated = configure(MacroStepPolicy(seconds, keepGoing())) ?: return@setOnClickListener
            draft = if (existing) updated else updated.copy(order = updated.order - step + step)
            dialog.dismiss()
            onApply()
        }
    }

    private fun stepForm(step: RoutineStepKind, form: Form): (MacroStepPolicy) -> TakeMacroSettings? {
        when (step) {
            PHONE_CONTROL -> {
                val action = form.select("Action", PhoneControl.entries, draft.phoneControl ?: PhoneControl.FLASHLIGHT_ON,
                    PhoneControl::label)
                val apps = listOf(null) + service.cnctApps().map { it.packageName }.filter { it != activity.packageName }
                val app = form.select("App for Open app", apps, draft.shortcutApp) {
                    it?.let(service::shortcutAppLabel) ?: "Choose an installed app"
                }
                if (!service.hasDndAccess) ui.add(form.body, ui.action("Allow Do Not Disturb access") {
                    activity.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                }, 8)
                form.hint("When the phone is locked, tap the OpenBridge notification to open an app.")
                return { policy ->
                    if (action() == PhoneControl.OPEN_APP && app() == null) null
                    else draft.copy(phoneControl = action(), shortcutApp = app().takeIf { action() == PhoneControl.OPEN_APP },
                        phoneControlPolicy = policy)
                }
            }
            CAMERA -> {
                val target = form.cameraSource()
                val canEditPreset = service.insta360.key != null || draft.x4Preset != null
                val actions = CameraAction.entries.filter { it != CameraAction.X4_PRESET || canEditPreset }
                var preset = draft.x4Preset
                var presetTarget = draft.cameraTarget
                val presetControls = ui.column()
                val action = if (routine.isCustom) {
                    form.select("Camera action", actions, cameraAction(), CameraAction::label) { selected ->
                        presetControls.visibility = if (selected == CameraAction.X4_PRESET) View.VISIBLE else View.GONE
                    }
                } else ::cameraAction
                val status = ui.text(describePreset(preset), secondary = true).apply {
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                }
                if (routine.isCustom && canEditPreset) {
                    presetControls.visibility = if (cameraAction() == CameraAction.X4_PRESET) View.VISIBLE else View.GONE
                    ui.add(form.body, presetControls, 8)
                    ui.add(presetControls, status)
                    lateinit var read: View
                    read = ui.action("Read settings from X4") {
                        val connected = service.insta360.key
                        if (connected == null) {
                            status.text = "Connect the X4 from Devices, then try again."
                            return@action
                        }
                        status.text = "Reading supported settings from the current X4 mode…"
                        read.isEnabled = false
                        service.insta360.readPresetChoices(connected) { result ->
                            read.isEnabled = true
                            if (!read.isAttachedToWindow || activity.isFinishing || activity.isDestroyed) return@readPresetChoices
                            val choices = result.getOrElse {
                                status.text = it.message ?: "Couldn’t read X4 settings."
                                return@readPresetChoices
                            }
                            if (choices.values.isEmpty()) {
                                status.text = "The X4 did not report configurable choices in this mode."
                                return@readPresetChoices
                            }
                            status.text = describePreset(preset)
                            editX4Preset(choices, preset) { updated ->
                                preset = updated
                                presetTarget = connected
                                status.text = describePreset(updated)
                            }
                        }
                    }
                    ui.add(presetControls, read, 8)
                }
                return { policy ->
                    val selected = action()
                    val usingPreset = selected == CameraAction.X4_PRESET
                    val cameraTarget = if (usingPreset) target().takeIf(::isX4Target) ?: presetTarget else target()
                    if (usingPreset && (preset == null || !isX4Target(cameraTarget))) {
                        status.text = if (preset == null) "Read the X4 settings and choose at least one option."
                            else "Choose the connected X4 to reassign this preset."
                        null
                    } else {
                        draft.copy(cameraEnabled = true, camera = policy, cameraTarget = cameraTarget,
                            cameraPhoto = selected == CameraAction.PHOTO, recording = selected.recording ?: draft.recording,
                            shootingMode = selected.mode, x4Preset = preset.takeIf { usingPreset })
                    }
                }
            }
            PHONE, DESKTOP -> {
                val computer = step == DESKTOP
                if (computer) form.hint(service.desktopName ?: "${service.desktopTargetLabel} in Devices → Outputs.")
                val actions = MediaMappingAction.options(computer).filter { it != MediaMappingAction.UNASSIGNED }
                val action = form.select("Action", actions, if (computer) draft.desktopAction else draft.phoneAction, MediaMappingAction::label)
                val player = if (computer) null else form.select("Phone media app",
                    (listOf(null) + service.mediaTargets() + draft.phonePlayer).distinct(),
                    draft.phonePlayer, service::routinePhonePlayerLabel)
                return { policy -> if (computer) draft.copy(desktopAction = action(), desktop = policy)
                    else {
                        val phoneAction = action()
                        draft.copy(phoneAction = phoneAction, phone = policy,
                            phonePlayer = player?.invoke().takeUnless {
                                phoneAction == MediaMappingAction.RESUME_LAST || phoneAction == MediaMappingAction.LIKE_TRACK
                            })
                    }
                }
            }
            OBS -> {
                val recording = form.recording()
                val assign = form.assignConfiguredObs()
                return { policy -> draft.copy(obsRecording = true, obs = policy, recording = recording(),
                    obsNeedsAssignment = draft.obsNeedsAssignment && !assign()) }
            }
            RIDE -> {
                form.hint("Add a marker to the active ride.")
                return { policy -> draft.copy(rideHighlight = true, ride = policy) }
            }
            MIC -> {
                val presets = RoutineMicPreset.entries.filter { it != RoutineMicPreset.NONE }
                val preset = form.select("Microphone preset", presets, draft.micPreset, RoutineMicPreset::label)
                val receiver = service.routineMicIdentity()
                val useReceiver = when {
                    receiver == null -> {
                        form.hint("Read the USB receiver in Devices → Outputs to assign it.")
                        null
                    }
                    !draft.micNeedsAssignment && draft.micReceiverSerial == receiver.serial -> {
                        form.hint("Assigned to ${receiver.name}")
                        null
                    }
                    else -> form.toggle("Assign ${receiver.name} to this step", false)
                }
                return { policy ->
                    val assigned = receiver?.takeIf { useReceiver?.invoke() == true && service.routineMicIdentity() == it }
                    draft.copy(micPreset = preset(), mic = policy,
                        micNeedsAssignment = draft.micNeedsAssignment && assigned == null,
                        micReceiverSerial = assigned?.serial ?: draft.micReceiverSerial)
                }
            }
            TASKER -> {
                val task = form.field("Task name in Tasker", draft.taskerTask.orEmpty())
                form.hint("Enable Allow External Access in Tasker.")
                return { policy ->
                    val name = taskerTaskName(task.text.toString())
                    if (name == null) {
                        task.error = "Enter the task name exactly as it appears in Tasker."
                        task.requestFocus()
                        null
                    } else draft.copy(taskerEnabled = true, taskerTask = name, tasker = policy)
                }
            }
            WAKE -> return wakeForm(form)
        }
    }

    private fun wakeForm(form: Form): (MacroStepPolicy) -> TakeMacroSettings? {
        val target = draft.wakeTarget
        val mac = form.field("Computer network adapter MAC address", target?.mac.orEmpty())
        val ip = form.field("LAN IPv4 or broadcast address", target?.address ?: "255.255.255.255")
        val udp = form.field("Wake UDP port", (target?.port ?: 9).toString(), InputType.TYPE_CLASS_NUMBER)
        val wait = form.toggle("Wait for the configured OBS connection", draft.waitForObs)
        val assign = form.assignConfiguredObs()
        if (Build.VERSION.SDK_INT >= 37 && service.obsPermissionRequired) {
            ui.add(form.body, ui.action("Allow local network access") {
                activity.requestPermissions(arrayOf(Manifest.permission.ACCESS_LOCAL_NETWORK), 37)
            }, 8)
        }
        return { policy ->
            val address = WakeOnLanTarget.parse(mac.text.toString(), ip.text.toString(),
                udp.text.toString().toIntOrNull() ?: 0)
            if (address == null) {
                mac.error = "Check the MAC address, local IPv4 address, and UDP port."
                mac.requestFocus()
                null
            } else {
                val waitForObs = wait()
                draft.copy(wakeEnabled = true, wakeTarget = address, waitForObs = waitForObs, wake = policy,
                    obsNeedsAssignment = draft.obsNeedsAssignment && (draft.obsRecording || waitForObs) &&
                        !(waitForObs && assign()))
            }
        }
    }

    private fun isX4Target(target: String?) = target?.startsWith(Insta360Camera.PREFIX) == true

    private fun describePreset(preset: X4Preset?): String = preset?.let {
        listOf(it.mode.label + " mode") + it.values.map { (option, value) ->
            "${option.label} · ${option.describe(value)}"
        }
    }?.joinToString("\n") ?: "Set the camera to the mode you want, then read its settings."

    private fun editX4Preset(choices: X4PresetChoices, current: X4Preset?, save: (X4Preset) -> Unit) {
        val form = form()
        val options = choices.values.mapValues { (option, values) ->
            val previous = current?.takeIf { it.mode == choices.mode }?.values?.get(option)
            form.select<JsonElement?>(option.label, listOf(null) + values, previous, option::describe)
        }
        val status = ui.text("", secondary = true).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        ui.add(form.body, status, 8)
        val dialog = MaterialAlertDialogBuilder(activity).setTitle("X4 ${choices.mode.label} settings")
            .setView(form.scroll()).setNegativeButton("Cancel", null).setPositiveButton("Use settings", null).show()
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val values = options.mapNotNull { (option, selected) -> selected()?.let { option to it } }.toMap()
            val preset = X4Preset.decode(X4Preset(choices.mode, values).encode())
            if (preset == null) {
                status.text = if (values.isEmpty()) "Choose at least one setting."
                    else "Select Timelapse for timelapse options. Choose one resolution setting."
            } else {
                save(preset)
                dialog.dismiss()
            }
        }
    }

    private fun form() = Form(ui.column().apply { setPaddingRelative(ui.dp(24), 0, ui.dp(24), ui.dp(12)) })

    private inner class Form(val body: LinearLayout) {
        fun scroll() = ScrollView(activity).apply { addView(body) }

        fun hint(message: String) = ui.add(body, ui.text(message, secondary = true), 8)

        fun assignConfiguredObs(): () -> Boolean {
            if (!draft.obsNeedsAssignment) return { true }
            val address = service.obsAddress
            if (address == null) {
                hint("Configure OBS in Devices → Outputs to assign this step.")
                return { false }
            }
            val selected = toggle("Use configured OBS · ${address.ip}:${address.port}", false)
            return { selected() && service.obsAddress?.let { it.ip == address.ip && it.port == address.port } == true }
        }

        fun field(label: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT): EditText {
            val control = EditText(activity).apply {
                id = View.generateViewId()
                inputType = type
                setSingleLine()
                setText(value)
            }
            ui.add(body, ui.text(label).apply { labelFor = control.id }, 8)
            ui.add(body, control)
            return control
        }

        fun toggle(label: String, checked: Boolean): () -> Boolean {
            val control = ui.toggle(label) {}.apply { isChecked = checked }
            ui.add(body, control, 8)
            return { control.isChecked }
        }

        fun <T> select(label: String, values: List<T>, current: T, describe: (T) -> String): () -> T =
            select(label, values, current, describe, null)

        fun <T> select(label: String, values: List<T>, current: T, describe: (T) -> String,
                       onSelected: ((T) -> Unit)?): () -> T {
            val control = Spinner(activity).apply {
                id = View.generateViewId()
                adapter = ui.choices(values.map(describe))
                setSelection(values.indexOf(current).coerceAtLeast(0))
                minimumHeight = ui.dp(56)
                if (onSelected != null) onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                        onSelected(values[position])
                    }
                    override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
                }
            }
            ui.add(body, ui.text(label).apply { labelFor = control.id }, 8)
            ui.add(body, control)
            return { values[control.selectedItemPosition] }
        }

        fun cameraSource(): () -> String? {
            val sources = (listOf(null) + service.routineCameraChoices.keys + draft.cameraTarget).distinct()
            return select("Camera for steps and triggers", sources, draft.cameraTarget, service::routineCameraLabel)
        }

        fun recording(): () -> Boolean = if (routine.isCustom) {
            select(if (draft.cameraPhoto || draft.shootingMode != null || draft.x4Preset != null) "OBS recording command" else "Recording command for camera and OBS",
                listOf(true, false), draft.recording, ::recordingLabel)
        } else ({ routine.recording })
    }
}
