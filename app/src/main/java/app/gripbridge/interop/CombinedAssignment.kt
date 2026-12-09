package app.gripbridge.interop

import app.gripbridge.core.CombinedActions
import app.gripbridge.core.MediaMappingAction

/** Resolves a saved Combined preset against the current primary camera and media selections. */
internal class CombinedAssignment(
    settings: CombinedActions,
    directory: DeviceDirectory,
    primaryCamera: DeviceRef?,
    computer: DeviceRef?,
) {
    enum class Output(val label: String, val unavailable: DeviceId) {
        CAMERA("Camera", LegacyDeviceRegistrations.activeCamera),
        PHONE("Phone media", MediaEndpointKind.PHONE.unavailable),
        COMPUTER("Computer media", MediaEndpointKind.COMPUTER.unavailable),
    }

    val outputs: Map<Output, Action> = buildMap {
        if (settings.photo) {
            put(Output.CAMERA, Action(directory[primaryCamera]?.id ?: Output.CAMERA.unavailable, CameraOperation.PHOTO.action))
        }
        if (settings.android != MediaMappingAction.UNASSIGNED) {
            put(Output.PHONE, MediaAssignmentRouting.savedAction(directory, MediaEndpointKind.PHONE, settings.android))
        }
        if (settings.desktop != MediaMappingAction.UNASSIGNED) {
            put(Output.COMPUTER, MediaAssignmentRouting.savedAction(directory, MediaEndpointKind.COMPUTER, settings.desktop, computer))
        }
    }

    fun summary(results: List<Pair<Action, ActionReceipt?>>): String {
        val receipts = results.toMap()
        val completed = receipts.values.filterNotNull()
        return buildString {
            if (completed.any(ActionReceipt::accepted) && completed.any { !it.accepted }) appendLine("Partial success")
            for ((output, action) in outputs) {
                val receipt = receipts[action]
                val detail = receipt?.detail?.takeIf(String::isNotBlank)
                appendLine(listOfNotNull(output.label, receipt?.status?.label ?: "Waiting", detail).joinToString(" · "))
            }
        }.trimEnd()
    }
}
