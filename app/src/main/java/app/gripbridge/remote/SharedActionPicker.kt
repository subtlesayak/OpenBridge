package app.gripbridge.remote

import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import app.gripbridge.BridgeService
import app.gripbridge.core.RoutineRef
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal fun showSharedActionPicker(
    activity: AppCompatActivity,
    service: BridgeService,
    slot: String,
    current: RoutineRef?,
    clearLabel: String? = null,
    create: (() -> Unit)? = null,
    select: (RoutineRef?) -> Unit,
) {
    val profile = service.activeRemoteProfile
    val available = service.availableSharedActions(slot)
    val choices = if (clearLabel != null) listOf(null) + available else available
    val dialog = MaterialAlertDialogBuilder(activity).setTitle("Choose shared action")
        .setNegativeButton("Cancel", null)
    if (choices.isEmpty()) dialog.setMessage("Create an action or unassign one from another input first.")
    else dialog.setSingleChoiceItems(choices.map { it?.let(service::routineName) ?: clearLabel.orEmpty() }.toTypedArray(),
        choices.indexOf(current)) { picker, index ->
        picker.dismiss()
        if (service.activeRemoteProfile == profile) select(choices[index])
    }
    if (create != null) dialog.setNeutralButton("Create phone action") { _, _ ->
        if (service.activeRemoteProfile == profile) create()
        else Toast.makeText(activity, "The active profile changed. Open the picker again.", Toast.LENGTH_SHORT).show()
    }
    dialog.show()
}
