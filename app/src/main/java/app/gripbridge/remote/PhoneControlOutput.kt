package app.gripbridge.remote

import android.annotation.SuppressLint
import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import android.os.VibrationEffect
import android.os.VibratorManager
import android.service.notification.Condition
import app.gripbridge.MainActivity
import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.PhoneControl
import app.gripbridge.core.TargetDelivery

internal class PhoneControlOutput(private val context: Context) {
    private val notifications get() = context.getSystemService(NotificationManager::class.java)
    private val conditionId = Uri.parse("condition://${context.packageName}/remote-dnd")

    val hasDndAccess get() = notifications.isNotificationPolicyAccessGranted

    fun send(action: PhoneControl): TargetDelivery = try {
        when (action) {
            PhoneControl.FLASHLIGHT_ON, PhoneControl.FLASHLIGHT_OFF -> flashlight(action == PhoneControl.FLASHLIGHT_ON)
            PhoneControl.DND_ON, PhoneControl.DND_OFF -> dnd(action == PhoneControl.DND_ON)
            else -> action.volume?.let(::volume) ?: TargetDelivery.failed("Set up this phone shortcut first.")
        }
    } catch (_: SecurityException) {
        TargetDelivery.failed("Android denied access for this phone action. Check Permissions in Settings.")
    } catch (_: CameraAccessException) {
        TargetDelivery.failed("The flashlight is unavailable. Close apps using the phone camera and try again.")
    } catch (_: IllegalArgumentException) {
        TargetDelivery.failed("Android no longer reports this phone action as available.")
    }

    private fun volume(action: MediaMappingAction): TargetDelivery {
        val audio = context.getSystemService(AudioManager::class.java)
        if (audio.isVolumeFixed) return TargetDelivery.failed("Android has fixed media volume.")
        val adjustment = when (action) {
            MediaMappingAction.VOLUME_UP -> AudioManager.ADJUST_RAISE
            MediaMappingAction.VOLUME_DOWN -> AudioManager.ADJUST_LOWER
            MediaMappingAction.MUTE -> AudioManager.ADJUST_TOGGLE_MUTE
            else -> return TargetDelivery.failed("Phone volume action unavailable.")
        }
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, adjustment, 0)
        return TargetDelivery.sent("Phone media volume change requested.")
    }

    @SuppressLint("MissingPermission")
    private fun flashlight(enabled: Boolean): TargetDelivery {
        val camera = context.getSystemService(CameraManager::class.java)
        val id = camera.cameraIdList.firstOrNull {
            val characteristics = camera.getCameraCharacteristics(it)
            characteristics.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK &&
                characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return TargetDelivery.failed("No rear flashlight is available on this phone.")
        camera.setTorchMode(id, enabled)
        return TargetDelivery.sent(if (enabled) "Flashlight on requested." else "Flashlight off requested.")
    }

    @Suppress("DEPRECATION")
    private fun dnd(enabled: Boolean): TargetDelivery {
        if (!hasDndAccess) return TargetDelivery.failed("Allow Do Not Disturb access for OpenBridge first.")
        val manager = notifications
        val existing = manager.automaticZenRules.entries.firstOrNull { it.value.conditionId == conditionId }
        if (!enabled && existing == null) return TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, "OpenBridge Do Not Disturb is off.")
        if (enabled && existing?.value?.isEnabled == false)
            return TargetDelivery.failed("Enable the OpenBridge Do Not Disturb rule in Android settings.")
        val id = existing?.key ?: manager.addAutomaticZenRule(AutomaticZenRule(
            "OpenBridge", null, ComponentName(context, MainActivity::class.java), conditionId, null,
            NotificationManager.INTERRUPTION_FILTER_PRIORITY, true,
        )) ?: return TargetDelivery.failed("Android could not create the OpenBridge Do Not Disturb rule.")
        manager.setAutomaticZenRuleState(id, Condition(conditionId, "OpenBridge",
            if (enabled) Condition.STATE_TRUE else Condition.STATE_FALSE))
        return TargetDelivery.sent(if (enabled) "OpenBridge Do Not Disturb on requested." else "OpenBridge Do Not Disturb off requested.")
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun vibrate(accepted: Boolean) {
        val vibrator = context.getSystemService(VibratorManager::class.java).defaultVibrator
        if (!vibrator.hasVibrator()) return
        val effect = if (accepted) VibrationEffect.createOneShot(45, VibrationEffect.DEFAULT_AMPLITUDE)
        else VibrationEffect.createWaveform(longArrayOf(0, 55, 50, 55), -1)
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build()
        vibrator.vibrate(effect, attributes)
    }
}
