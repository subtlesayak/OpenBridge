package app.gripbridge.remote

import app.gripbridge.interop.RoutineStepPolicy
import android.Manifest
import android.content.Intent
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.Toast
import app.gripbridge.BridgeService
import app.gripbridge.sony.SONY_CAMERA_PREFIX
import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.PhoneControl
import app.gripbridge.core.PhoneShortcut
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
import app.gripbridge.interop.DeviceAssignments
import app.gripbridge.interop.RoutinePlan
import app.gripbridge.interop.RoutineStep
import app.gripbridge.net.LocalNetworkAccess
import app.gripbridge.ui.ScrollableDialog
import app.gripbridge.ui.UiKit
import app.gripbridge.ui.chooseDeviceAction
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.radiobutton.MaterialRadioButton
import com.google.gson.JsonElement

internal class RoutineEditor(
    private val activity: AppCompatActivity,
    private val ui: UiKit,
    private val service: BridgeService,
    private val routine: RoutineRef,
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
            val active = draft.steps()
            val directory = service.registeredDevices()
            if (active.isEmpty()) ui.add(steps, ui.text("No steps yet.", secondary = true))
            for ((index, step) in active.withIndex()) {
                val label = when (step) {
                    is RoutineStep.BuiltIn -> stepSummary(RoutineStepKind.valueOf(step.slot))
                    is RoutineStep.DeviceAction -> DeviceAssignments.actionLabel(directory, step)
                }
                ui.add(steps, ui.action(label) {
                    when (step) {
                        is RoutineStep.BuiltIn -> editStep(RoutineStepKind.valueOf(step.slot), ::renderSteps)
                        is RoutineStep.DeviceAction -> editDeviceStep(index, ::renderSteps)
                    }
                }, 8)
            }
            val configured = draft.order.filter { it != TASKER && !draft.includes(it) }
            val actions = if (draft.deviceSteps.size < RoutinePlan.MAX_DEVICE_STEPS)
                service.availableRoutineDeviceActions(routine) else emptyMap()
            if (configured.isNotEmpty() || actions.isNotEmpty()) ui.add(steps, ui.action("Add step", primary = true) {
                val advanced = configured.takeIf { it.isNotEmpty() }?.let { kinds ->
                    "Configured steps" to {
                        MaterialAlertDialogBuilder(activity).setTitle("Configured steps")
                            .setItems(kinds.map { it.label }.toTypedArray()) { _, index ->
                                editStep(kinds[index], ::renderSteps)
                            }.setNegativeButton("Cancel", null).show()
                        Unit
                    }
                }
                if (actions.isEmpty() && advanced != null) advanced.second()
                else chooseDeviceAction(activity, ui, actions, more = advanced) { selected ->
                    draft = draft.withSteps(draft.steps() + RoutineStep.DeviceAction(selected, RoutineStepPolicy(7)))
                    renderSteps()
                }
            }, 8)
            if (active.size > 1) ui.add(steps, ui.action("Reorder steps") {
                reorderSteps(active) { reordered ->
                    draft = draft.withSteps(reordered)
                    renderSteps()
                }
            }, 8)
            ui.add(steps, ui.action("Routine options") { editOptions(::renderSteps) }, 8)
        }
        renderSteps()
        val dialog = ScrollableDialog(activity, ui, form.body, title = service.routineName(routine), saveLabel = "Save")
        if (routine.isCustom && !isNew) {
            ui.add(form.body, ui.action("Delete routine") {
                MaterialAlertDialogBuilder(activity).setTitle("Delete ${service.routineName(routine)}?")
                    .setMessage("Buttons assigned to this routine will lose that assignment.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Delete") { _, _ ->
                        if (profile != service.activeRemoteProfile) return@setPositiveButton
                        if (service.deleteRoutine(routine)) dialog.dismiss()
                        else showResult(service.remoteFeedback)
                        onChanged()
                    }.show()
            }, 16)
        }
        dialog.show()
        dialog.saveButton.setOnClickListener {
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
                draft.phoneControl?.shortcut != null && draft.phoneShortcutValue == null -> draft.phoneControl?.shortcut?.missingValue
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

    private fun stepSummary(step: RoutineStepKind) = service.routineStepPreview(draft, step)

    private fun reorderSteps(initial: List<RoutineStep>, save: (List<RoutineStep>) -> Unit) {
        val steps = initial.toMutableList()
        val targets = service.registeredDevices()
        fun label(step: RoutineStep) = when (step) {
            is RoutineStep.BuiltIn -> RoutineStepKind.valueOf(step.slot).label
            is RoutineStep.DeviceAction -> DeviceAssignments.actionLabel(targets, step)
        }
        val body = form().body
        val choices = RadioGroup(activity).apply { orientation = RadioGroup.VERTICAL }
        val rows = steps.map { step ->
            MaterialRadioButton(activity).apply {
                id = View.generateViewId()
                text = label(step)
                textSize = UiKit.Type.body
                minHeight = ui.dp(56)
                setPaddingRelative(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8))
                choices.addView(this)
            }
        }
        ui.add(body, choices)
        var selected = 0
        val earlier = ui.action("Move earlier") { }
        val later = ui.action("Move later") { }
        ui.row(body, earlier, later)
        fun updateMoves() {
            earlier.isEnabled = selected > 0
            later.isEnabled = selected < steps.lastIndex
        }
        choices.check(rows.first().id)
        choices.setOnCheckedChangeListener { _, id ->
            selected = rows.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return@setOnCheckedChangeListener
            updateMoves()
        }
        fun move(offset: Int) {
            val next = selected + offset
            if (next !in steps.indices) return
            val step = steps.removeAt(selected)
            steps.add(next, step)
            for ((index, row) in rows.withIndex()) row.text = label(steps[index])
            choices.check(rows[next].id)
        }
        earlier.setOnClickListener { move(-1) }
        later.setOnClickListener { move(1) }
        updateMoves()
        val dialog = ScrollableDialog(activity, ui, body, title = "Action order", saveLabel = "Done")
        dialog.show()
        dialog.saveButton.setOnClickListener {
            dialog.dismiss()
            save(steps.toList())
        }
    }

    private fun editDeviceStep(index: Int, onApply: () -> Unit) {
        val steps = draft.steps().toMutableList()
        val existing = steps[index] as RoutineStep.DeviceAction
        var action = existing.action
        val form = form()
        val change = ui.action(DeviceAssignments.actionLabel(service.registeredDevices(), existing)) { }
        change.setOnClickListener {
            val available = service.availableRoutineDeviceActions(routine)
            val original = existing.original
            val choices = if (original == null) available else available.entries
                .sortedBy { it.key.label != original.deviceLabel }
                .associate { (output, actions) -> output to actions.sortedBy { it.label != original.actionLabel } }
            chooseDeviceAction(activity, ui, choices) { selected ->
                action = selected
                change.text = DeviceAssignments.actionLabel(service.registeredDevices(), selected)
            }
        }
        ui.add(form.body, change, 8)
        val settings = Form(ui.column().apply { visibility = View.GONE })
        val expand = ui.disclosure("Step settings") { }
        expand.setOnClickListener {
            val visible = settings.body.visibility != View.VISIBLE
            settings.body.visibility = if (visible) View.VISIBLE else View.GONE
            ui.setDisclosureExpanded(expand, visible)
        }
        ui.add(form.body, expand, 8)
        ui.add(form.body, settings.body)
        val policy = settings.policy(existing.policy)
        val dialog = ScrollableDialog(activity, ui, form.body, title = "Device action", saveLabel = "Apply")
        ui.add(form.body, ui.action("Remove step") {
            steps.removeAt(index)
            draft = draft.withSteps(steps)
            dialog.dismiss()
            onApply()
        }, 12)
        dialog.show()
        dialog.saveButton.setOnClickListener {
            val selected = action
            if (selected == null) {
                change.performClick()
                return@setOnClickListener
            }
            val selectedPolicy = policy() ?: run {
                settings.body.visibility = View.VISIBLE
                ui.setDisclosureExpanded(expand, expanded = true)
                return@setOnClickListener
            }
            val step = RoutineStep.DeviceAction(selected, selectedPolicy)
            steps[index] = step
            draft = draft.withSteps(steps)
            dialog.dismiss()
            onApply()
        }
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
        val readiness = ui.text("Checks all assigned cameras before the routine starts.", secondary = true)
        val condition = form.select("Only if", RoutineCondition.entries, draft.condition, RoutineCondition::label) {
            readiness.visibility = if (it == RoutineCondition.CAMERA_READY) View.VISIBLE else View.GONE
        }
        readiness.visibility = if (draft.condition == RoutineCondition.CAMERA_READY) View.VISIBLE else View.GONE
        ui.add(form.body, readiness, 8)
        val camera = form.cameraSource()
        val dialog = ScrollableDialog(activity, ui, form.body, title = "Routine options", saveLabel = "Apply")
        dialog.show()
        dialog.saveButton.setOnClickListener {
            draft = draft.copy(condition = condition(), cameraTarget = camera())
            dialog.dismiss()
            onApply()
        }
    }

    private fun editStep(step: RoutineStepKind, onApply: () -> Unit) {
        val steps = draft.steps()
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
        val readPolicy = form.policy(policy)
        val dialog = ScrollableDialog(activity, ui, form.body, title = step.label, saveLabel = "Apply")
        if (existing) ui.add(form.body, ui.action("Remove step") {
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
                PHONE_CONTROL -> draft.copy(phoneControl = null, phoneShortcutValue = null)
            }.withSteps(steps - RoutineStep.BuiltIn(step.name))
            dialog.dismiss()
            onApply()
        }, 12)
        dialog.show()
        dialog.saveButton.setOnClickListener {
            val updated = configure(readPolicy() ?: return@setOnClickListener) ?: return@setOnClickListener
            draft = if (existing) updated else updated.withSteps(steps + RoutineStep.BuiltIn(step.name))
            dialog.dismiss()
            onApply()
        }
    }

    private fun stepForm(step: RoutineStepKind, form: Form): (RoutineStepPolicy) -> TakeMacroSettings? {
        when (step) {
            PHONE_CONTROL -> return phoneControlForm(form)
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
                        if (service.localNetworkPermissionRequired) {
                            LocalNetworkAccess.showDenied(activity)
                            return@action
                        }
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
                    } else if (cameraTarget?.startsWith(SONY_CAMERA_PREFIX) == true && selected.mode != null) {
                        Toast.makeText(activity, "Choose photo, start recording, or stop recording for this Sony camera.",
                            Toast.LENGTH_LONG).show()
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

    private fun phoneControlForm(form: Form): (RoutineStepPolicy) -> TakeMacroSettings? {
        val initial = draft.phoneControl ?: PhoneControl.FLASHLIGHT_ON
        val fields = PhoneShortcut.entries.associateWith { ui.column() }
        val permission = ui.action("Allow Do Not Disturb access") {
            activity.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }
        val lockHint = ui.text("When the phone is locked, tap the OpenBridge notification to run the shortcut.", secondary = true)
        val error = ui.text("", secondary = true).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        fun showOptions(control: PhoneControl) {
            for ((shortcut, body) in fields) body.visibility = if (control.shortcut == shortcut) View.VISIBLE else View.GONE
            val doNotDisturb = control == PhoneControl.DND_ON || control == PhoneControl.DND_OFF
            permission.visibility = if (doNotDisturb && !service.hasDndAccess) View.VISIBLE else View.GONE
            lockHint.visibility = if (control.shortcut != null || control == PhoneControl.SHAZAM) View.VISIBLE else View.GONE
            error.visibility = View.GONE
        }
        val action = form.select("Action", PhoneControl.entries, initial, PhoneControl::label, ::showOptions)
        val values = fields.mapValues { (shortcut, body) ->
            ui.add(form.body, body)
            val input = Form(body)
            val current = draft.phoneShortcutValue.takeIf { draft.phoneControl?.shortcut == shortcut }
            fun valueField(label: String, type: Int): () -> String? {
                val field = input.field(label, current.orEmpty(), type)
                return { shortcut.normalize(field.text.toString()) }
            }
            when (shortcut) {
                PhoneShortcut.APP -> {
                    val apps = listOf(null) + service.installedShortcutApps().map { it.packageName }.filter { it != activity.packageName }
                    input.select("App", apps, current) { it?.let(service::shortcutAppLabel) ?: "Choose an installed app" }
                }
                PhoneShortcut.TIMER -> valueField("Duration in seconds", InputType.TYPE_CLASS_NUMBER)
                PhoneShortcut.ALARM -> {
                    val time = current?.toIntOrNull()?.let { "%02d:%02d".format(java.util.Locale.ROOT, it / 60, it % 60) }
                    val field = input.field("Alarm time (24-hour HH:MM)", time.orEmpty())
                    val readTime: () -> String? = { PhoneShortcut.alarmTime(field.text.toString()) }
                    readTime
                }
                PhoneShortcut.WEBSITE -> valueField("Website address", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
                PhoneShortcut.DIAL -> valueField("Phone number", InputType.TYPE_CLASS_PHONE)
            }
        }
        ui.add(form.body, permission, 8)
        ui.add(form.body, lockHint, 4)
        ui.add(form.body, error, 4)
        showOptions(initial)
        return { policy ->
            val command = action()
            val shortcut = command.shortcut
            val value = shortcut?.let { values.getValue(it)() }
            if (shortcut != null && value == null) {
                error.text = shortcut.missingValue
                error.visibility = View.VISIBLE
                null
            } else draft.copy(phoneControl = command, phoneShortcutValue = value, phoneControlPolicy = policy)
        }
    }

    private fun wakeForm(form: Form): (RoutineStepPolicy) -> TakeMacroSettings? {
        val target = draft.wakeTarget
        val mac = form.field("Computer network adapter MAC address", target?.mac.orEmpty())
        val ip = form.field("LAN IPv4 or broadcast address", target?.address ?: "255.255.255.255")
        val udp = form.field("Wake UDP port", (target?.port ?: 9).toString(), InputType.TYPE_CLASS_NUMBER)
        val wait = form.toggle("Wait for the configured OBS connection", draft.waitForObs)
        val assign = form.assignConfiguredObs()
        if (service.localNetworkPermissionRequired) {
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
        val dialog = ScrollableDialog(activity, ui, form.body, title = "X4 ${choices.mode.label} settings", saveLabel = "Use settings")
        dialog.show()
        dialog.saveButton.setOnClickListener {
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

    private fun form() = Form(ui.column().apply { setPaddingRelative(ui.dp(24), ui.dp(12), ui.dp(24), ui.dp(12)) })

    private inner class Form(val body: LinearLayout) {
        fun hint(message: String) = ui.add(body, ui.text(message, secondary = true), 8)

        fun policy(current: RoutineStepPolicy): () -> RoutineStepPolicy? {
            val timeout = field("Timeout (seconds)", current.timeoutSeconds.toString(), InputType.TYPE_CLASS_NUMBER)
            val keepGoing = toggle("Continue if this step fails or times out", current.continueOnFailure)
            return {
                val seconds = timeout.text.toString().toIntOrNull()?.takeIf { it in 1..RoutineStepPolicy.MAX_TIMEOUT_SECONDS }
                if (seconds == null) {
                    timeout.error = "Enter 1 to ${RoutineStepPolicy.MAX_TIMEOUT_SECONDS} seconds."
                    timeout.requestFocus()
                    null
                } else RoutineStepPolicy(seconds, keepGoing())
            }
        }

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
            return select("Camera source", sources, draft.cameraTarget, service::routineCameraLabel)
        }

        fun recording(): () -> Boolean = if (routine.isCustom) {
            select(if (draft.cameraPhoto || draft.shootingMode != null || draft.x4Preset != null) "OBS recording command" else "Recording command for camera and OBS",
                listOf(true, false), draft.recording, ::recordingLabel)
        } else ({ routine.recording })
    }
}
