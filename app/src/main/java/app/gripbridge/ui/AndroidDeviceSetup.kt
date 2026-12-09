package app.gripbridge.ui

import android.annotation.SuppressLint
import android.hardware.input.InputManager
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import app.gripbridge.BridgeService
import app.gripbridge.core.DjiSession
import app.gripbridge.core.PadButton
import app.gripbridge.interop.AndroidHidRegistrations
import app.gripbridge.interop.AndroidPhoneDevice
import app.gripbridge.interop.Device
import app.gripbridge.interop.DeviceId
import app.gripbridge.interop.DeviceRef
import app.gripbridge.interop.DeviceRole
import app.gripbridge.interop.DeviceSearch
import app.gripbridge.interop.DiscoveredDevice
import app.gripbridge.interop.DiscoverySnapshot
import app.gripbridge.interop.GadgetbridgeRegistration
import app.gripbridge.interop.LegacyDeviceRegistrations
import app.gripbridge.interop.LegacyDeviceRegistrations.djiRef
import app.gripbridge.interop.MediaAssignmentRouting
import app.gripbridge.interop.MediaEndpointKind
import app.gripbridge.interop.SavedOutputDevices
import app.gripbridge.interop.Transport
import app.gripbridge.interop.WifiCameraKind
import app.gripbridge.net.LocalNetworkAccess
import app.gripbridge.remote.AndroidGamepadInput
import app.gripbridge.remote.GadgetbridgeInput
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Guide IDs also restore contextual screens saved by earlier versions. */
internal object DeviceGuideIds {
    const val WATCH = "WATCH"
    const val HID = "HID"
    const val GADGETBRIDGE = "GADGETBRIDGE"
    const val GRIP = "GRIP"
    const val COMPUTER = "COMPUTER"
    const val PHONE_AUDIO = "PHONE_AUDIO"
    const val DJI = "DJI"
    const val SONY = "SONY"
    const val X4 = "X4"
    const val OBS = "OBS"
    const val MICROPHONE = "MICROPHONE"
}

/** Existing Android pairing flows and device panels attach here through adapter IDs. */
internal class AndroidDeviceSetup(
    private val activity: AppCompatActivity,
    private val connections: DeviceConnectionsPanel,
    private val panels: Panels,
    private val navigation: Navigation,
    private val openWatchSetup: () -> Unit,
    private val openGripPairing: () -> Unit,
    private val scanSonyQr: () -> Unit,
    private val startDjiWithBridge: (String, Boolean) -> Boolean,
    private val hidConnected: (String) -> Boolean,
) {
    data class Panels(val phone: View, val grip: View, val dji: View, val sony: View, val x4: View)

    data class Navigation(
        val showGuide: (String) -> Unit,
        val showSaved: (DeviceId) -> Unit,
        val message: (String) -> Unit,
        val refresh: () -> Unit,
    )

    fun adapters() = DeviceUiAdapters(listOf(
        hid(), watch(), grip(), gadgetbridge(), dji(), x4(), sony(), computer(), phoneAudio(), phone(), obs(), microphone(),
    ))

    private fun hid() = DeviceUiAdapter(
        AndroidHidRegistrations.adapter, setOf(DeviceRole.INPUT),
        guide = DeviceGuide(DeviceGuideIds.HID, DeviceRole.INPUT, "Connect a gamepad or keyboard",
            launch = connections::connectGamepadOrKeyboard),
        observations = {
            val manager = activity.getSystemService(InputManager::class.java)
            AndroidGamepadInput.connectedControls(manager).mapNotNull { device ->
                val descriptor = device.descriptor.takeIf(String::isNotBlank) ?: return@mapNotNull null
                found(AndroidHidRegistrations.ref(descriptor), device.name, Transport.ANDROID_HID, DeviceRole.INPUT)
            }
        },
        enroll = { service, device, _ ->
            val id = service.addHidInput(device.ref.localId)
            if (id != null) navigation.showSaved(id)
            else navigation.message("Couldn’t add the input. Connect just one matching device and check that Android reports buttons.")
            id != null
        },
        state = { _, ref -> if (hidConnected(ref.localId)) "Connected" else "Saved" },
        detail = { service, device, ref, _ ->
            DeviceDetailContent(forget = {
                confirmDeviceRemoval(activity, device.label, service.deviceRemovalImpact(ref)) {
                    if (!service.forgetHidInput(device.id)) navigation.message(service.remoteFeedback)
                    navigation.refresh()
                }
            })
        },
    )

    @SuppressLint("MissingPermission")
    private fun watch() = DeviceUiAdapter(
        LegacyDeviceRegistrations.watchAdapter, setOf(DeviceRole.INPUT),
        guide = DeviceGuide(DeviceGuideIds.WATCH, DeviceRole.INPUT, "Pair a Casio watch",
            launch = openWatchSetup),
        observations = { service ->
            service.pairedCasioWatches().mapNotNull { watch ->
                val ref = LegacyDeviceRegistrations.watchRef(watch.address) ?: return@mapNotNull null
                val name = runCatching { watch.name }.getOrNull() ?: "Paired Casio watch"
                found(ref, name, Transport.BLUETOOTH, DeviceRole.INPUT)
            }
        },
        enroll = { service, device, _ ->
            val added = service.addCasioWatch(device.ref.localId)
            if (added) service.registeredDevices()[device.ref]?.let { navigation.showSaved(it.id) }
            else navigation.message(service.remoteFeedback)
            added
        },
        state = { service, ref -> if (service.casioWatchAddress == ref.localId) service.casioListenerState else "Off" },
        detail = { service, device, ref, _ ->
            val action = when {
                device.enabled -> "Turn off watch"
                service.casioWatchAddress != null -> "Switch to this watch"
                else -> "Turn on watch"
            }
            DeviceDetailContent(buttons = listOf(action to {
                if (!service.setCasioWatchEnabled(!device.enabled, ref.localId)) navigation.message(service.remoteFeedback)
                navigation.refresh()
            }), forget = {
                confirmDeviceRemoval(activity, device.label, service.deviceRemovalImpact(ref)) {
                    if (!service.forgetCasioWatch(ref)) navigation.message(service.remoteFeedback)
                    navigation.refresh()
                }
            })
        },
        testStatus = { service, _ -> service.casioListenerState },
    )

    private fun grip() = DeviceUiAdapter(
        LegacyDeviceRegistrations.gripAdapter,
        guide = DeviceGuide(DeviceGuideIds.GRIP, DeviceRole.INPUT, "Pair a Sony grip or remote",
            panel = { panels.grip }, launch = {
                navigation.showGuide(DeviceGuideIds.GRIP)
                openGripPairing()
            }),
        state = { service, _ ->
            when {
                !service.active -> "Bridge off"
                service.sonyGripReady -> "Connected"
                else -> "Saved"
            }
        },
        detail = { _, _, _, _ -> DeviceDetailContent(panels.grip) },
    )

    private fun gadgetbridge() = DeviceUiAdapter(
        GadgetbridgeRegistration.ref.adapter, setOf(DeviceRole.INPUT),
        guide = DeviceGuide(DeviceGuideIds.GADGETBRIDGE, DeviceRole.INPUT, "Set up a Gadgetbridge watch",
            panel = { connections.gadgetbridgeSetupView }, launch = connections::configureGadgetbridge),
        observations = {
            val available = GadgetbridgeInput.gadgetbridgePackages.any {
                activity.packageManager.getLaunchIntentForPackage(it) != null
            }
            if (available) listOf(found(GadgetbridgeRegistration.ref, "Gadgetbridge", Transport.SOFTWARE, DeviceRole.INPUT))
            else emptyList()
        },
        state = { service, _ ->
            when {
                !service.active -> "Bridge off"
                service.gadgetbridgeListening -> "Listening for gestures"
                else -> "Compatible companion app needed"
            }
        },
        detail = { _, _, _, _ -> DeviceDetailContent(connections.gadgetbridgeSetupView) },
        testStatus = { service, _ ->
            when {
                !service.active -> "Start the bridge"
                !service.gadgetbridgeListening -> "Open a compatible Gadgetbridge app"
                else -> "Try a gesture with Send broadcast enabled"
            }
        },
    )

    private fun dji() = DeviceUiAdapter(
        LegacyDeviceRegistrations.djiAdapter, setOf(DeviceRole.OUTPUT),
        guide = DeviceGuide(DeviceGuideIds.DJI, DeviceRole.OUTPUT, "DJI camera", panel = { panels.dji }),
        scans = listOf(DeviceScan("Find DJI cameras", "Looking for DJI cameras…", needsBluetooth = true,
            permissions = { bluetoothDiscoveryPermissions }, open = ::scanDji)),
        observations = { service ->
            val camera = service.dji.controlCamera
            val ref = djiRef(camera?.address)
            if (camera != null && ref != null) listOf(found(ref, camera.name, Transport.BLUETOOTH, DeviceRole.OUTPUT))
            else emptyList()
        },
        enroll = ::connectDji,
        state = { service, ref ->
            when (ref) {
                djiRef(service.dji.controlCamera?.address) ->
                    if (service.dji.session.auth == DjiSession.Auth.AUTHORIZED) "Connected" else "Connecting"
                djiRef(service.secondaryCamera?.controlCamera?.address) ->
                    if (service.secondaryCamera?.session?.auth == DjiSession.Auth.AUTHORIZED) "Connected as second camera" else "Connecting"
                else -> "Saved"
            }
        },
        detail = { service, device, ref, _ -> djiDetails(service, device, ref) },
    )

    @SuppressLint("MissingPermission")
    private fun scanDji(service: BridgeService): DeviceSearch {
        val search = service.discoverDjiCameras()
        return object : DeviceSearch {
            override fun snapshot() = DiscoverySnapshot(
                devices = search.cameras.mapNotNull { camera ->
                    val ref = djiRef(camera.device.address) ?: return@mapNotNull null
                    found(ref, camera.name, Transport.BLUETOOTH, DeviceRole.OUTPUT)
                },
                searching = search.scanning,
                message = search.message ?: if (search.scanning) null
                else if (search.cameras.isEmpty()) "No DJI cameras found. Wake your camera and search again."
                else "Camera search finished.",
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

    private fun connectDji(service: BridgeService, device: DiscoveredDevice, forcePair: Boolean): Boolean {
        if (!service.active) {
            val confirmation = MaterialAlertDialogBuilder(activity).setTitle("Connect to ${device.label}?")
                .setMessage("Start the bridge to authorize this camera. If Android asks for Bluetooth access, return here and tap Start bridge and connect again.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Start bridge and connect", null)
                .show()
            confirmation.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                if (startDjiWithBridge(device.ref.localId, forcePair)) confirmation.dismiss()
            }
            return false
        }
        val message = service.connectDiscoveredCamera(device.ref.localId, forcePair)
        if (message != null) {
            navigation.message(message)
            return false
        }
        navigation.showGuide(DeviceGuideIds.DJI)
        return true
    }

    private fun djiDetails(service: BridgeService, device: Device, ref: DeviceRef): DeviceDetailContent {
        val linked = djiRef(service.dji.controlCamera?.address) ?: djiRef(service.dji.savedCamera?.address)
        val second = service.secondaryCamera
        val buttons = buildList<Pair<String, () -> Unit>> {
            if (linked != ref) {
                if (djiRef(second?.controlCamera?.address) == ref) add("Disconnect second camera" to {
                    if (djiRef(service.secondaryCamera?.controlCamera?.address) == ref) {
                        service.disconnectSecondaryCamera()?.let(navigation.message)
                        navigation.refresh()
                    }
                })
                else if (service.active) {
                    add("Connect as primary camera" to {
                        service.switchToRememberedCamera(ref.localId)?.let(navigation.message)
                        navigation.refresh()
                    })
                    if (service.availableSecondaryCameras.any { djiRef(it.address) == ref } && second?.hasOpenGatt != true) {
                        add("Connect as second camera" to {
                            service.connectSecondaryCamera(ref.localId)?.let(navigation.message)
                            navigation.refresh()
                        })
                    }
                }
            }
            add("Manage DJI camera connections" to { navigation.showGuide(DeviceGuideIds.DJI) })
        }
        return DeviceDetailContent(panels.dji.takeIf { linked == ref }, buttons, forget = {
            confirmDeviceRemoval(activity, device.label, service.deviceRemovalImpact(ref)) {
                service.forgetDjiCamera(ref)?.let(navigation.message)
                navigation.refresh()
            }
        })
    }

    private fun x4() = DeviceUiAdapter(
        WifiCameraKind.INSTA360.adapter, setOf(DeviceRole.OUTPUT),
        guide = DeviceGuide(DeviceGuideIds.X4, DeviceRole.OUTPUT, "Insta360 X4", panel = { panels.x4 },
            outputControls = { service, devices -> service.wifiCameraControls(WifiCameraKind.INSTA360, devices) }),
        scans = listOf(DeviceScan("Check joined Wi-Fi for X4", "Checking Wi-Fi for an Insta360 X4…",
            permissions = LocalNetworkAccess::required, open = ::scanX4)),
        observations = { service ->
            service.insta360.key?.let { listOf(foundX4(it)) }.orEmpty()
        },
        enroll = { service, device, _ ->
            if (!LocalNetworkAccess.isMissing(activity)) {
                navigation.showGuide(DeviceGuideIds.X4)
                service.insta360.connect { key -> WifiCameraKind.INSTA360.matchesSaved(key, device.ref) }
                true
            } else {
                LocalNetworkAccess.showDenied(activity)
                false
            }
        },
        state = { service, ref -> if (service.insta360.key?.let(WifiCameraKind.INSTA360::ref) == ref) "Connected" else "Saved" },
        detail = { service, device, ref, _ ->
            wifiDetails(service, WifiCameraKind.INSTA360, device, ref, service.insta360.key, DeviceGuideIds.X4, panels.x4)
        },
    )

    private fun foundX4(key: String) = found(WifiCameraKind.INSTA360.ref(key), "Insta360 X4", Transport.NETWORK, DeviceRole.OUTPUT)

    private fun scanX4(service: BridgeService): DeviceSearch {
        val search = service.insta360.discover()
        return object : DeviceSearch {
            override fun snapshot() = DiscoverySnapshot(
                devices = search.cameraKey?.let { listOf(foundX4(it)) }.orEmpty(),
                searching = search.searching,
                message = search.message,
            )

            override fun close() = search.close()
        }
    }

    private fun sony() = DeviceUiAdapter(
        WifiCameraKind.SONY.adapter, setOf(DeviceRole.OUTPUT),
        guide = DeviceGuide(DeviceGuideIds.SONY, DeviceRole.OUTPUT, "Sony Wi-Fi camera", "Scan a Sony camera QR code",
            panel = { panels.sony }, launch = {
                navigation.showGuide(DeviceGuideIds.SONY)
                scanSonyQr()
            }, outputControls = { service, devices -> service.wifiCameraControls(WifiCameraKind.SONY, devices) }),
        observations = { service ->
            service.sonyWifi.cameraKey?.let {
                listOf(found(WifiCameraKind.SONY.ref(it), service.sonyWifi.cameraName, Transport.NETWORK, DeviceRole.OUTPUT))
            }.orEmpty()
        },
        state = { service, ref -> if (service.sonyWifi.cameraKey?.let(WifiCameraKind.SONY::ref) == ref) "Connected" else "Saved" },
        detail = { service, device, ref, _ ->
            wifiDetails(service, WifiCameraKind.SONY, device, ref, service.sonyWifi.requestedCameraKey, DeviceGuideIds.SONY, panels.sony)
        },
    )

    private fun wifiDetails(service: BridgeService, kind: WifiCameraKind, device: Device, ref: DeviceRef,
                            key: String?, guide: String, panel: View): DeviceDetailContent {
        val connection = if (key == null || kind.ref(key) == ref) DeviceDetailContent(panel)
            else DeviceDetailContent(buttons = listOf("Manage camera connection" to { navigation.showGuide(guide) }))
        if (!service.canForgetWifiCamera(kind, ref)) return connection
        return connection.copy(forget = {
            confirmDeviceRemoval(activity, device.label, service.deviceRemovalImpact(ref)) {
                service.forgetWifiCamera(kind, ref)?.let(navigation.message)
                navigation.refresh()
            }
        })
    }

    private fun computer() = DeviceUiAdapter(
        MediaEndpointKind.COMPUTER.adapter, setOf(DeviceRole.OUTPUT),
        guide = DeviceGuide(DeviceGuideIds.COMPUTER, DeviceRole.OUTPUT, "Computer media",
            panel = { connections.computerSetupView },
            outputControls = { service, devices ->
                devices[service.desktopProfileRef]?.id?.let { service.outputControls(it, devices) }
            }),
        observations = { service ->
            service.desktopComputers().mapNotNull { computer ->
                val ref = MediaAssignmentRouting.computerRef(computer.address) ?: return@mapNotNull null
                found(ref, computer.name, Transport.BLUETOOTH, DeviceRole.OUTPUT)
            }
        },
        enroll = { service, device, _ ->
            val saved = service.addDesktopComputer(device.ref.localId)
            if (!saved) navigation.message(service.remoteFeedback)
            else {
                val added = service.registeredDevices()[device.ref]
                if (added != null) navigation.showSaved(added.id)
                else navigation.showGuide(DeviceGuideIds.COMPUTER)
            }
            saved
        },
        state = { service, ref ->
            val connection = when {
                service.desktopHostRef != ref -> "Saved"
                service.desktopConnected -> "Connected"
                else -> "Connecting"
            }
            if (service.desktopProfileRef == ref) "$connection · Profile computer" else connection
        },
        detail = { service, device, ref, _ ->
            val host = service.desktopHostRef
            val connected = host == ref && service.desktopConnected
            val buttons = buildList<Pair<String, () -> Unit>> {
                if (host == ref) {
                    add((if (connected) "Disconnect this computer" else "Cancel connection") to {
                        if (!service.disconnectDesktopOutput(ref)) navigation.message(service.remoteFeedback)
                        navigation.refresh()
                    })
                } else {
                    add((if (host == null) "Connect this computer" else "Switch computer connection") to {
                        if (!service.connectDesktopOutput(ref)) navigation.message(service.remoteFeedback)
                        navigation.refresh()
                    })
                }
                if (service.desktopProfileRef != ref) add("Use as profile computer" to {
                    if (service.selectDesktopComputer(ref.localId)) navigation.refresh()
                    else navigation.message(service.remoteFeedback)
                })
                if (host != ref) add("Bluetooth settings" to connections::openBluetoothSettings)
            }
            val hint = when {
                connected -> "Keep OpenBridge open to control this computer."
                !service.active -> "Turn on the bridge in the header to connect."
                else -> service.desktopStatusFor(ref)
            }
            DeviceDetailContent(buttons = buttons, showSupportedActions = !connected, hint = hint, forget = {
                confirmDeviceRemoval(activity, device.label, service.deviceRemovalImpact(ref)) {
                    service.forgetDesktopComputer(ref)?.let(navigation.message)
                    navigation.refresh()
                }
            })
        },
    )

    private fun phoneAudio() = DeviceUiAdapter(
        MediaEndpointKind.PHONE.adapter,
        guide = DeviceGuide(DeviceGuideIds.PHONE_AUDIO, DeviceRole.OUTPUT, "Bluetooth speaker or headphones",
            panel = { connections.phoneAudioSetupView }, launch = {
                navigation.showGuide(DeviceGuideIds.PHONE_AUDIO)
                connections.configurePhoneAudio()
            }),
        state = { _, _ -> "This phone" },
        detail = { _, _, _, _ -> DeviceDetailContent(connections.phoneAudioSetupView) },
    )

    private fun phone() = DeviceUiAdapter(
        AndroidPhoneDevice.ref.adapter,
        state = { _, _ -> "This phone" },
        detail = { _, _, _, role ->
            if (role == DeviceRole.OUTPUT) DeviceDetailContent(panels.phone, showControls = false, showSupportedActions = false)
            else DeviceDetailContent()
        },
        pressOnScreenControl = { service, control ->
            PadButton.phoneButtons.firstOrNull { it.name == control.value }?.let(service::pressPhoneButton)
        },
    )

    private fun obs() = DeviceUiAdapter(
        SavedOutputDevices.obsAdapter,
        guide = DeviceGuide(DeviceGuideIds.OBS, DeviceRole.OUTPUT, "OBS Studio", panel = { connections.obsSetupView }),
        state = { service, _ -> if (service.localNetworkPermissionRequired) "Local network access needed" else "Connects on request" },
        detail = { _, _, _, _ -> DeviceDetailContent(connections.obsSetupView) },
    )

    private fun microphone() = DeviceUiAdapter(
        SavedOutputDevices.microphoneAdapter, setOf(DeviceRole.OUTPUT),
        guide = DeviceGuide(DeviceGuideIds.MICROPHONE, DeviceRole.OUTPUT, "DJI USB microphone",
            panel = { connections.microphoneSetupView }),
        observations = { service ->
            service.attachedMicReceivers().map { receiver ->
                found(DeviceRef(SavedOutputDevices.microphoneAdapter, receiver.deviceName),
                    "DJI USB receiver", Transport.USB, DeviceRole.OUTPUT)
            }
        },
        state = { service, ref -> if (microphoneConnected(service, ref)) "Connected" else "Saved" },
        detail = { service, device, ref, _ ->
            if (microphoneConnected(service, ref)) DeviceDetailContent(connections.microphoneSetupView)
            else DeviceDetailContent(buttons = listOf(
                "Set up USB receiver" to { navigation.showGuide(DeviceGuideIds.MICROPHONE) },
                "Forget saved receiver" to {
                    confirmDeviceRemoval(activity, device.label, service.deviceRemovalImpact(ref)) {
                        service.forgetMicrophone(ref)?.let(navigation.message)
                        navigation.refresh()
                    }
                },
            ))
        },
    )

    private fun microphoneConnected(service: BridgeService, ref: DeviceRef) =
        service.routineMicIdentity()?.let(SavedOutputDevices::receiverRef) == ref

    private fun found(ref: DeviceRef, label: String, transport: Transport, role: DeviceRole) =
        DiscoveredDevice(ref, label, transport, setOf(role))
}
