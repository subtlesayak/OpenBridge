package app.gripbridge.interop

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.input.InputManager
import app.gripbridge.BridgeService
import app.gripbridge.remote.AndroidGamepadInput
import app.gripbridge.remote.GadgetbridgeInput

/** Combines Android's available devices with an explicitly opened transport search. */
internal class AndroidDeviceDiscovery(private val context: Context) {
    enum class Setup(val role: DeviceRole, val label: String, val guideLabel: String = label) {
        WATCH(DeviceRole.INPUT, "Pair a Casio watch"),
        HID(DeviceRole.INPUT, "Connect a gamepad or keyboard"),
        GADGETBRIDGE(DeviceRole.INPUT, "Set up a Gadgetbridge watch"),
        GRIP(DeviceRole.INPUT, "Pair a Sony grip or remote"),
        COMPUTER(DeviceRole.OUTPUT, "Laptop media (Bluetooth HID)"),
        PHONE_AUDIO(DeviceRole.OUTPUT, "Bluetooth speaker or headphones"),
        DJI(DeviceRole.OUTPUT, "DJI camera"),
        SONY(DeviceRole.OUTPUT, "Sony Wi-Fi camera", "Scan a Sony camera QR code"),
        X4(DeviceRole.OUTPUT, "Insta360 X4"),
        OBS(DeviceRole.OUTPUT, "OBS Studio"),
        MICROPHONE(DeviceRole.OUTPUT, "DJI USB microphone");
    }

    @SuppressLint("MissingPermission")
    fun scanBluetoothCameras(service: BridgeService): DeviceSearch<Setup> {
        val search = service.discoverDjiCameras()
        return object : DeviceSearch<Setup> {
            override fun snapshot() = DiscoverySnapshot(
                devices = search.cameras.mapNotNull { camera ->
                    val ref = LegacyDeviceRegistrations.djiRef(camera.device.address) ?: return@mapNotNull null
                    DiscoveredDevice(ref, camera.name, Transport.BLUETOOTH, setOf(DeviceRole.OUTPUT), Setup.DJI)
                },
                searching = search.scanning,
                message = search.message ?: "Camera scan finished.".takeUnless { search.scanning },
            )

            override fun close() {
                try {
                    search.close()
                } catch (_: SecurityException) {
                    service.log("Bluetooth access changed while closing camera discovery.")
                }
            }
        }
    }

    fun checkJoinedCameraNetwork(service: BridgeService): DeviceSearch<Setup> {
        val search = service.insta360.discover()
        return object : DeviceSearch<Setup> {
            override fun snapshot() = DiscoverySnapshot(
                devices = search.cameraKey?.let { key ->
                    listOf(DiscoveredDevice(WifiCameraKind.INSTA360.ref(key), "Insta360 X4", Transport.NETWORK,
                        setOf(DeviceRole.OUTPUT), Setup.X4))
                }.orEmpty(),
                searching = search.searching,
                message = search.message,
            )

            override fun close() = search.close()
        }
    }

    @SuppressLint("MissingPermission")
    fun read(service: BridgeService, role: DeviceRole): List<DiscoveredDevice<Setup>> = buildList {
        fun found(ref: DeviceRef, label: String, transport: Transport, setup: Setup) {
            add(DiscoveredDevice(ref, label, transport, setOf(setup.role), setup))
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
                found(DeviceRef(SavedOutputDevices.microphoneAdapter, receiver.deviceName),
                    "DJI USB receiver", Transport.USB, Setup.MICROPHONE)
            }
        }
    }
}
