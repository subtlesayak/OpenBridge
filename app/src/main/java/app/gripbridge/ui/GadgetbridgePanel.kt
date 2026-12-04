package app.gripbridge.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.PersistableBundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import app.gripbridge.BridgeService
import app.gripbridge.remote.GadgetbridgeGesture
import app.gripbridge.remote.GadgetbridgeInput
import app.gripbridge.remote.showSharedActionPicker
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal class GadgetbridgePanel(
    private val activity: AppCompatActivity,
    private val ui: UiKit,
    private val bridge: () -> BridgeService?,
    private val startBridge: () -> Unit,
    private val testGesture: () -> Unit,
) {
    private fun setupStatus(service: BridgeService): String = when {
        !service.gadgetbridgeEnabled -> "Off"
        !service.active -> "Turn on the OpenBridge bridge"
        !service.gadgetbridgeListening -> "Compatible Gadgetbridge app required"
        service.lastGadgetbridgeGesture == null -> "Waiting for the first watch gesture"
        else -> "Gesture received · ${service.lastGadgetbridgeGesture?.label}"
    }

    fun configure() {
        val service = bridge() ?: return
        val enabled = service.gadgetbridgeEnabled
        val profile = service.activeRemoteProfile
        val body = ui.column().apply { setPadding(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(16)) }
        ui.add(body, ui.text(setupStatus(service), bold = true))
        if (service.gadgetbridgeFeedback.isNotEmpty()) {
            ui.add(body, ui.text(service.gadgetbridgeFeedback, secondary = true), 8)
        }
        ui.add(body, ui.text("Pair your watch in Gadgetbridge. Open the watch’s Device actions and choose Send broadcast for a gesture.", secondary = true), 8)
        val launch = GadgetbridgeInput.gadgetbridgePackages.firstNotNullOfOrNull(activity.packageManager::getLaunchIntentForPackage)
        if (launch != null) {
            ui.add(body, ui.action("Open Gadgetbridge") { open(launch) }, 8)
        }
        ui.add(body, ui.action("Gadgetbridge pairing and compatibility") {
            open(Intent(Intent.ACTION_VIEW, Uri.parse("https://gadgetbridge.org/basics/pairing/")))
        }, 8)
        service.gadgetbridgeAction?.takeIf { enabled }?.let { action ->
            ui.add(body, ui.text("Paste the copied action into Broadcast message to send in Gadgetbridge.", secondary = true), 12)
            ui.add(body, ui.action("Copy broadcast action") {
                val clip = ClipData.newPlainText("OpenBridge broadcast action", action)
                clip.description.extras = PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
                activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                Toast.makeText(activity, "Broadcast action copied", Toast.LENGTH_SHORT).show()
            }, 8)
        }
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("Gadgetbridge watch input")
            .setView(ScrollView(activity).apply { addView(body) })
            .setNegativeButton("Done", null)
            .setPositiveButton(if (enabled) "Turn off" else "Turn on") { _, _ ->
                service.setGadgetbridgeEnabled(!enabled)
                configure()
            }.create()
        if (enabled && !service.active) {
            ui.add(body, ui.action("Start bridge") {
                dialog.dismiss()
                startBridge()
            }, 8)
        } else if (enabled && service.gadgetbridgeListening) {
            ui.add(body, ui.action("Test a watch gesture") {
                dialog.dismiss()
                testGesture()
            }, 8)
        }
        if (enabled) {
            ui.add(body, ui.text("Watch routines in ${profile.name}", bold = true), 16)
        }
        for (gesture in GadgetbridgeGesture.entries.filter { enabled }) {
            val routine = service.gadgetbridgeRoutine(gesture)?.let(service::routineName) ?: "Unassigned"
            ui.add(body, ui.action("${gesture.label} · $routine") {
                dialog.dismiss()
                if (service.activeRemoteProfile.id == profile.id) chooseRoutine(service, gesture)
                else configure()
            }, 8)
        }
        dialog.show()
    }

    private fun open(intent: Intent) {
        try {
            activity.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, "No app can open this link.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun chooseRoutine(service: BridgeService, gesture: GadgetbridgeGesture) {
        val profile = service.activeRemoteProfile.id
        showSharedActionPicker(activity, service, gesture.preferenceKey, service.gadgetbridgeRoutine(gesture),
            clearLabel = "Unassigned") { selected ->
                val message = when {
                    service.activeRemoteProfile.id != profile -> "The active profile changed. Choose the routine again."
                    !service.setGadgetbridgeRoutine(gesture, selected) -> service.remoteFeedback
                    else -> null
                }
                message?.let { Toast.makeText(activity, it, Toast.LENGTH_SHORT).show() }
                configure()
            }
    }
}
