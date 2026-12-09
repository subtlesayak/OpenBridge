package app.gripbridge.ui

import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Observer
import app.gripbridge.BridgeService
import app.gripbridge.interop.HandsFreeAction
import app.gripbridge.interop.Trigger
import app.gripbridge.remote.HandsFreePhoneService
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Explicit consent belongs to the saved input control, independently of its transport. */
internal class HandsFreeControls(
    private val activity: AppCompatActivity,
    private val ui: UiKit,
    private val bridge: () -> BridgeService?,
) {
    private class Confirmation(val service: BridgeService, val context: Any, val setup: BridgeService.HandsFreeSetup,
                               val value: String)

    private var pending: Confirmation? = null
    private val permissions = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val confirmed = pending
        pending = null
        if (confirmed != null) arm(confirmed)
    }

    fun addTo(body: LinearLayout, service: BridgeService, trigger: Trigger) {
        val setup = service.handsFreeSetup(trigger) ?: return
        val profile = service.activeRemoteProfile
        val status = ui.text("", secondary = true).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val button = ui.action("Arm hands-free") {
            if (service.activeRemoteProfile == profile) toggle(service, trigger)
            else message("The profile changed. Open the assignment again.")
        }
        var wasArmedHere = false
        val observer = Observer<HandsFreePhoneService.ArmStatus> { state ->
            val armedHere = state.binding == setup.binding
            val showStatus = armedHere || (wasArmedHere && state.binding == null)
            status.visibility = if (showStatus) View.VISIBLE else View.GONE
            if (showStatus) status.text = state.detail
            button.text = if (armedHere) "Disarm hands-free" else "Arm hands-free"
            wasArmedHere = armedHere
        }
        val armStatus = HandsFreePhoneService.armStatus
        button.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = armStatus.observeForever(observer)
            override fun onViewDetachedFromWindow(view: View) = armStatus.removeObserver(observer)
        })
        ui.add(body, status, 4)
        ui.add(body, button, 4)
    }

    private fun toggle(service: BridgeService, trigger: Trigger) {
        if (bridge() !== service) return
        val setup = service.handsFreeSetup(trigger) ?: return
        val armed = HandsFreePhoneService.armedBinding
        if (armed != null) {
            if (armed == setup.binding) HandsFreePhoneService.disarm(activity)
            else message("Disarm the current hands-free control first.")
            return
        }
        if (!service.canArmHandsFree) {
            message("Start the bridge and finish any control test before arming.")
            return
        }

        val action = setup.binding.action
        val scope = service.handsFreeArmContext
        val explanation = when (action) {
            HandsFreeAction.VOICE_NOTE ->
                "Use this control to start a voice note. Use it again to save in Music/OpenBridge. The microphone starts after the control is used."
            HandsFreeAction.CALL_CONTACT ->
                "Using this control will ask Android to call the personal number you enter directly, including when the screen is off if the input works there."
            HandsFreeAction.SOS_TEXT ->
                "Using this control sends a text to the personal number you enter. It includes a recent location when available."
        }
        val body = ui.column().apply { setPaddingRelative(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(8)) }
        ui.add(body, ui.text(setup.controlLabel, bold = true))
        ui.add(body, ui.text(explanation), 8)
        val number = if (action.needsRecipient) recipientField(body, setup.savedValue) else null
        ui.add(body, ui.text("The arm expires after four hours. Disarm from the notification or stop the bridge.", secondary = true), 8)
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(action.capability.label)
            .setView(android.widget.ScrollView(activity).apply { addView(body) })
            .setPositiveButton("Arm", null).setNegativeButton("Cancel", null).show()
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val raw = number?.text?.toString().orEmpty()
            val value = if (raw.isBlank() && setup.savedValue != null) setup.savedValue else action.normalize(raw)
            if (value == null) {
                number?.error = "Enter a personal phone number with 7 to 15 digits."
                return@setOnClickListener
            }
            val confirmed = Confirmation(service, scope, setup, value)
            dialog.dismiss()
            if (!current(confirmed)) return@setOnClickListener
            val needed = HandsFreePhoneService.missingPermissions(activity, action)
            if (needed.isEmpty()) arm(confirmed)
            else {
                pending = confirmed
                permissions.launch(needed)
            }
        }
    }

    private fun recipientField(body: LinearLayout, saved: String?): EditText {
        val field = EditText(activity).apply {
            id = View.generateViewId()
            inputType = InputType.TYPE_CLASS_PHONE
            setSingleLine()
        }
        val label = if (saved == null) "Personal phone number"
            else "Personal phone number · leave blank to use the saved number ending in ${saved.takeLast(4)}"
        ui.add(body, ui.text(label).apply { labelFor = field.id }, 8)
        ui.add(body, field)
        return field
    }

    private fun current(confirmed: Confirmation): Boolean = bridge() === confirmed.service &&
        confirmed.context === confirmed.service.handsFreeArmContext && confirmed.service.canArmHandsFree &&
        confirmed.service.handsFreeSetup(confirmed.setup.binding.trigger) == confirmed.setup

    private fun arm(confirmed: Confirmation) {
        if (!current(confirmed)) return
        val setup = confirmed.setup
        val action = setup.binding.action
        if (HandsFreePhoneService.missingPermissions(activity, action).isNotEmpty()) {
            message(if (action == HandsFreeAction.SOS_TEXT)
                "Allow SMS and location access to arm SOS. The app installer also needs to allow SMS access."
                else "Allow the requested permissions to arm this action.")
            return
        }
        HandsFreePhoneService.arm(activity, setup.binding, setup.controlLabel, confirmed.value)?.let(::message)
    }

    private fun message(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
}
