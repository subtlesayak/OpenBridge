package app.gripbridge.net

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import app.gripbridge.ui.openAppPermissionSettings
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal object LocalNetworkAccess {
    const val CAMERA_CONTROL_REQUIRED = "Allow Local network access in Android app settings to control the camera."

    fun required(sdk: Int, targetSdk: Int): List<String> =
        if (sdk >= 37 && targetSdk >= 37) listOf(Manifest.permission.ACCESS_LOCAL_NETWORK) else emptyList()

    fun required(context: Context): List<String> = required(Build.VERSION.SDK_INT, context.applicationInfo.targetSdkVersion)

    fun isMissing(context: Context): Boolean = required(context).any {
        context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
    }

    fun showDenied(activity: Activity) {
        MaterialAlertDialogBuilder(activity)
            .setTitle("Local network access is off")
            .setMessage("Allow Local network access in Android app settings, then try the connection again.")
            .setNegativeButton("Close", null)
            .setPositiveButton("Open app settings") { _, _ -> openAppPermissionSettings(activity) }
            .show()
    }
}
