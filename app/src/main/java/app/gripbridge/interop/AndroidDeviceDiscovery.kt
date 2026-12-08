package app.gripbridge.interop

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.input.InputManager
import app.gripbridge.BridgeService
import app.gripbridge.remote.AndroidGamepadInput
import app.gripbridge.remote.GadgetbridgeInput

/** Passive observations only. The chosen setup guide owns scanning, pairing and authorizing. */
internal class AndroidDeviceDiscovery(private val context: Context) {
    enum class Setup { WATCH, HID, GADGETBRIDGE, COMPUTER, DJI, SONY, X4, MICROPHONE }

    @SuppressLint("MissingPermission")
    fun read(service: BridgeService, role: DeviceRole): List<DiscoveredDevice<Setup>> = buildList {
        fun found(ref: DeviceRef, label: String, transport: Transport, setup: Setup) {
            add(DiscoveredDevice(ref, label, transport, setOf(role), setup))
        }
        if (role == DeviceRole.INPUT) {
            val manager = context.getSystemService(InputManager::class.java)
            for (device in AndroidGamepadInput.connectedControls(manager)) {
                val descriptor = device.descriptor.takeIf(String::isNotBlank) ?: continue
                found(AndroidHidRegistrations.ref(descriptor), device.name, Transport.ANDROID_HID, Setup.HID)
            }
            for (watch in service.pairedCasioWatches()) {
                val ref = LegacyDeviceRegistrations.watchRef(watch.address) ?: continue
                val name = runCatching { watch.name }.getOrNull() ?: "Paired Casio watch"
                found(ref, name, Transport.BLUETOOTH, Setup.WATCH)
            }
            if (GadgetbridgeInput.gadgetbridgePackages.any { context.packageManager.getLaunchIntentForPackage(it) != null }) {
                found(GadgetbridgeRegistration.ref, "Gadgetbridge", Transport.SOFTWARE, Setup.GADGETBRIDGE)
            }
        } else {
            for (computer in service.desktopComputers()) {
                val ref = MediaAssignmentRouting.computerRef(computer.address) ?: continue
                found(ref, computer.name, Transport.BLUETOOTH, Setup.COMPUTER)
            }
            service.dji.controlCamera?.let { camera ->
                val ref = LegacyDeviceRegistrations.djiRef(camera.address) ?: return@let
                found(ref, camera.name, Transport.BLUETOOTH, Setup.DJI)
            }
            service.sonyWifi.cameraKey?.let { key ->
                found(WifiCameraKind.SONY.ref(key), service.sonyWifi.cameraName, Transport.NETWORK, Setup.SONY)
            }
            service.insta360.key?.let { key ->
                found(WifiCameraKind.INSTA360.ref(key), "Insta360 X4", Transport.NETWORK, Setup.X4)
            }
            for (receiver in service.attachedMicReceivers()) {
                found(DeviceRef(AdapterId("dji-mic-usb"), receiver.deviceName),
                    "DJI USB receiver", Transport.USB, Setup.MICROPHONE)
            }
        }
    }
}
