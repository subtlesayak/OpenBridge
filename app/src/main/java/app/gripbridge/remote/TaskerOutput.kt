package app.gripbridge.remote

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import app.gripbridge.core.TargetDelivery
import java.util.UUID

internal class TaskerOutput(private val context: Context) {
    fun send(taskName: String?): TargetDelivery {
        if (taskName == null) return TargetDelivery.failed("Choose a local Tasker task in the routine.")
        val intent = Intent("$PACKAGE.ACTION_TASK", Uri.fromParts("id", UUID.randomUUID().toString(), null))
            .putExtra("version_number", "1.1")
            .putExtra("task_name", taskName)
        if (context.checkSelfPermission("$PACKAGE.PERMISSION_RUN_TASKS") != PackageManager.PERMISSION_GRANTED)
            return TargetDelivery.failed("Install Tasker and allow external task access.")
        return try {
            val receiver = listOf(PACKAGE, "${PACKAGE}m").firstOrNull { target ->
                intent.setPackage(target)
                context.packageManager.queryBroadcastReceivers(intent, 0).any { it.activityInfo?.exported == true }
            } ?: return TargetDelivery.failed("Tasker’s task receiver is unavailable. Check Allow External Access.")
            context.sendBroadcast(intent.setPackage(receiver))
            TargetDelivery(TargetDelivery.State.SENT, "Task request sent to Tasker.")
        } catch (_: SecurityException) {
            TargetDelivery.failed("Tasker denied the task request. Check Allow External Access.")
        }
    }

    private companion object {
        const val PACKAGE = "net.dinglisch.android.tasker"
    }
}
