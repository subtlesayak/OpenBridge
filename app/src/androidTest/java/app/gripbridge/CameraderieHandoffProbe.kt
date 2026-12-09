package app.gripbridge

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.net.ConnectivityManager
import android.os.Build
import android.os.IBinder
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import app.gripbridge.ble.DjiCameraClient
import app.gripbridge.core.DjiFramer
import app.gripbridge.core.DjiProtocol
import app.gripbridge.core.DjiSession
import app.gripbridge.core.PadButton
import app.gripbridge.insta360.Insta360Camera
import app.gripbridge.interop.Action
import app.gripbridge.interop.AndroidPhoneDevice
import app.gripbridge.interop.CameraOperation
import app.gripbridge.interop.ControlId
import app.gripbridge.interop.Gesture
import app.gripbridge.interop.LegacyDeviceRegistrations
import app.gripbridge.interop.Trigger
import app.gripbridge.interop.WifiCameraBookmarks
import app.gripbridge.interop.WifiCameraKind
import app.gripbridge.sony.SONY_CAMERA_PREFIX
import app.gripbridge.ui.OnboardingActivity
import com.google.android.material.bottomnavigation.BottomNavigationView
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS
import org.junit.Test

/** OpenBridge and a synthetic camera share an isolated Android emulator Bluetooth network. */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class CameraderieHandoffProbe {
    private val runner get() = NativeChecks.instance
    private val context get() = runner.targetContext
    private val bluetooth get() = context.getSystemService(BluetoothManager::class.java)

    @Test
    fun verifyHandoffOnVirtualRadios() {
        check(Build.HARDWARE == "ranchu" && Build.VERSION.SDK_INT == 31)
        when (runner.cameraderieHandoffProbe) {
            "camera" -> runCamera()
            "bridge-release" -> runBridge(BluetoothHandoff.OPEN)
            "bridge-timeout" -> runBridge(BluetoothHandoff.TIMEOUT)
            "bridge-leave" -> runBridge(BluetoothHandoff.LEAVE_SETTINGS)
            "wifi" -> runWifi()
            else -> error("Choose a virtual handoff role")
        }
    }

    private fun withBridge(openSettings: Boolean = false, test: (MainActivity, BridgeService) -> Unit) {
        check(context.packageManager.getLaunchIntentForPackage(companionPackage) != null) { "Install Cameraderie on the bridge emulator" }
        check(context.getSharedPreferences("interface", Context.MODE_PRIVATE).edit()
            .putBoolean(OnboardingActivity.COMPLETE, true).commit())
        val intent = if (openSettings) BridgeControls.setupActivityIntent(context) else Intent(context, MainActivity::class.java)
        val activity = runner.startActivitySync(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val bound = CountDownLatch(1)
        lateinit var service: BridgeService
        val binding = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                service = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        check(context.bindService(Intent(context, BridgeService::class.java), binding, Context.BIND_AUTO_CREATE))
        try {
            check(bound.await(10, SECONDS))
            test(activity, service)
        } finally {
            main {
                if (bound.count == 0L && service.active) service.stopBridge()
                context.unbindService(binding)
                activity.finish()
            }
        }
    }

    private enum class BluetoothHandoff { OPEN, TIMEOUT, LEAVE_SETTINGS }

    private fun runBridge(outcome: BluetoothHandoff) = withBridge { activity, service ->
        click("Add devices")
        click("Output device")
        click("Find DJI cameras")
        click("$cameraName · Bluetooth")
        click("Start bridge and connect")
        awaitCamera(service)

        val bookmark = main { checkNotNull(service.dji.savedCamera) }
        val device = bluetooth.adapter.getRemoteDevice(bookmark.address)
        val cameraRef = checkNotNull(LegacyDeviceRegistrations.djiRef(bookmark.address))
        val (profile, trigger, action) = main {
            check(service.createNamedRemoteProfile("Camera handoff fixture") == null)
            val directory = service.registeredDevices()
            val phone = checkNotNull(directory[AndroidPhoneDevice.ref])
            val input = Trigger(phone.id, ControlId(PadButton.PHONE_1.name), Gesture.ACTIVATE)
            val target = Action(checkNotNull(directory[cameraRef]).id, CameraOperation.PHOTO.action)
            check(service.setDeviceAssignment(input, listOf(target)))
            Triple(service.activeRemoteProfile, input, target)
        }

        val x4Link = main {
            linkX4Fixture(service.insta360, noCameraWrites(), x4Key)
            checkNotNull(service.insta360.connectionToken)
        }
        var holder: BluetoothGatt? = openOtherClient(device)
        fun releaseHolder() {
            val open = holder ?: return
            holder = null
            main { try { open.disconnect() } finally { open.close() } }
        }
        try {
            openCameraderie(activity)
            click("Release and open")
            await("OpenBridge to close its camera client") { main { !service.dji.hasOpenGatt } }
            check(foreground() == context.packageName) { "Cameraderie opened while another GATT client held the link" }
            main { check(service.insta360.connectionToken === x4Link) }
            if (outcome == BluetoothHandoff.TIMEOUT) {
                await("a Bluetooth release timeout", 10_000) {
                    main { service.logs.contains("Cameraderie BLE handoff=RELEASE_TIMEOUT") }
                }
                check(foreground() == context.packageName)
                main { check(service.cameraderieHandoffBlock()?.contains("Reconnect the camera") == true) }
                awaitAclRelease(device, ::releaseHolder)
                check(foreground() == context.packageName)
            } else {
                if (outcome == BluetoothHandoff.LEAVE_SETTINGS) {
                    main { activity.findViewById<BottomNavigationView>(R.id.main_navigation).selectedItemId = R.id.nav_control }
                }
                releaseHolder()
                await("Android to confirm the Bluetooth disconnect") {
                    main { service.logs.contains("Cameraderie BLE handoff=OPEN_AFTER_RELEASE") }
                }
                if (outcome == BluetoothHandoff.OPEN) {
                    await("Cameraderie to open after the Bluetooth disconnect") { foreground() == companionPackage }
                } else check(foreground() == context.packageName)
                main {
                    val release = service.logs.substringAfterLast("Cameraderie BLE handoff=WAITING_FOR_RELEASE")
                    check(release.indexOf("Cameraderie BLE handoff=RELEASE_OBSERVED") in
                        0 until release.indexOf("Cameraderie BLE handoff=OPEN_AFTER_RELEASE"))
                }
            }
            main {
                check(!service.dji.hasOpenGatt && service.dji.savedCamera == bookmark)
                val expectedX4 = x4Link.takeUnless { outcome == BluetoothHandoff.OPEN }
                check(service.insta360.connectionToken === expectedX4)
                check(service.active && service.activeRemoteProfile == profile)
                check(service.registeredDevices()[cameraRef]?.id == action.device)
                check(service.deviceAssignment(trigger) == listOf(action) && service.latestAssignment == null)
            }
        } finally {
            releaseHolder()
        }
    }

    private fun runWifi() = withBridge(openSettings = true) { activity, service ->
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val originalNetwork = connectivity.activeNetwork
        val observer = ConnectivityManager.NetworkCallback()
        val sonyKey = SONY_CAMERA_PREFIX + "DIRECT-handoff-fixture"
        val sonyRef = WifiCameraKind.SONY.ref(sonyKey)
        val x4Ref = WifiCameraKind.INSTA360.ref(x4Key)
        val bookmarks = WifiCameraBookmarks(context.getSharedPreferences("wifi_camera_bookmarks_v1", Context.MODE_PRIVATE))
        val reading = CountDownLatch(1)
        val readAllowed = CountDownLatch(1)
        val readFinished = CountDownLatch(1)
        val x4Client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.encodedPath) {
                "/osc/info" -> {
                    reading.countDown()
                    check(readAllowed.await(5, SECONDS))
                    """{"model":"Insta360 X4","serialNumber":"$x4Serial"}"""
                }
                "/osc/commands/execute" -> """{"state":"done","results":{"options":{"captureMode":"image"}}}"""
                else -> error("Unexpected X4 request in handoff fixture")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        try {
            val (profile, trigger, targets) = main {
                check(!service.active)
                connectivity.registerDefaultNetworkCallback(observer)
                service.sonyWifi.setField("observer", observer)
                service.sonyWifi.setField("cameraKey", sonyKey)
                bookmarks.remember(WifiCameraKind.SONY, sonyKey, "Sony handoff fixture", setOf(CameraOperation.PHOTO))
                bookmarks.remember(WifiCameraKind.INSTA360, x4Key, "X4 handoff fixture", setOf(CameraOperation.PHOTO))
                linkX4Fixture(service.insta360, x4Client, x4Key)
                check(service.createNamedRemoteProfile("Wi-Fi handoff fixture") == null)
                val directory = service.registeredDevices()
                val phone = checkNotNull(directory[AndroidPhoneDevice.ref])
                val input = Trigger(phone.id, ControlId(PadButton.PHONE_1.name), Gesture.ACTIVATE)
                val actions = listOf(sonyRef, x4Ref).map { ref ->
                    Action(checkNotNull(directory[ref]).id, CameraOperation.PHOTO.action)
                }
                check(service.setDeviceAssignment(input, actions))
                Triple(service.activeRemoteProfile, input, actions)
            }
            val originalLinks = main { service.cameraderieLinks() }
            openCameraderie(activity)
            click("Cancel")
            await("the confirmation to close") { !visible("Release and open") }
            check(main { service.cameraderieLinks() == originalLinks } && foreground() == context.packageName)

            openCameraderie(activity)
            val replacement = main {
                linkX4Fixture(service.insta360, x4Client, x4Key)
                service.cameraderieLinks()
            }
            check(replacement != originalLinks)
            click("Release and open")
            await("the stale confirmation to close") { !visible("Release and open") }
            check(main { service.cameraderieLinks() == replacement } && foreground() == context.packageName)

            main {
                service.insta360.readPresetChoices(x4Key) { result ->
                    if (result.isSuccess) readFinished.countDown()
                }
            }
            check(reading.await(4, SECONDS))
            openCameraderie(activity)
            check(!visible("Release and open") && foreground() == context.packageName)
            main {
                check(service.cameraderieHandoffBlock()?.contains("current camera command") == true)
                check(service.cameraderieLinks() == replacement)
            }
            readAllowed.countDown()
            check(readFinished.await(5, SECONDS))

            openCameraderie(activity)
            click("Release and open")
            await("Cameraderie to open after releasing both Wi-Fi controls") { foreground() == companionPackage }
            main {
                check(!service.cameraderieLinks().hasConnections)
                check(service.activeRemoteProfile == profile && service.deviceAssignment(trigger) == targets)
                val directory = service.registeredDevices()
                check(directory[sonyRef]?.id == targets[0].device && directory[x4Ref]?.id == targets[1].device)
                check(service.latestAssignment == null)
            }
            check(connectivity.activeNetwork == originalNetwork)
        } finally {
            readAllowed.countDown()
            main { service.sonyWifi.close(); service.insta360.disconnect() }
        }
    }

    private fun openCameraderie(activity: MainActivity) {
        main {
            activity.findViewById<BottomNavigationView>(R.id.main_navigation)?.selectedItemId = R.id.nav_settings
        }
        await("Open Cameraderie in Settings") {
            main { findText(activity.window.decorView, "Open Cameraderie")?.performClick() == true }
        }
    }

    private fun visible(label: String) = runner.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)
        ?.any { it.isVisibleToUser && it.text?.toString() == label } == true

    private fun noCameraWrites() = OkHttpClient.Builder().addInterceptor { error("Unexpected camera request") }.build()

    private fun awaitCamera(service: BridgeService) = await("an authorized idle camera", 25_000) {
        main {
            service.dji.session.auth == DjiSession.Auth.AUTHORIZED && service.dji.session.hasFreshStatus &&
                service.dji.hasAuthorizedBookmark && service.cameraderieHandoffBlock() == null
        }
    }

    private fun openOtherClient(device: BluetoothDevice): BluetoothGatt {
        val connected = CountDownLatch(1)
        val client = checkNotNull(device.connectGatt(context, false, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, state: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS && state == BluetoothProfile.STATE_CONNECTED) connected.countDown()
            }
        }, BluetoothDevice.TRANSPORT_LE))
        if (connected.await(10, SECONDS)) return client
        client.close()
        error("The independent GATT client did not connect")
    }

    private fun awaitAclRelease(device: BluetoothDevice, release: () -> Unit) {
        val closed = CountDownLatch(1)
        val observer = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) == device) closed.countDown()
            }
        }
        context.registerReceiver(observer, IntentFilter(BluetoothDevice.ACTION_ACL_DISCONNECTED))
        try {
            release()
            check(closed.await(10, SECONDS)) { "Android did not report release of the remaining client" }
        } finally {
            context.unregisterReceiver(observer)
        }
    }

    private sealed interface CameraEvent {
        data class Write(val device: BluetoothDevice, val bytes: ByteArray) : CameraEvent
        data class Disconnected(val device: BluetoothDevice) : CameraEvent
    }

    private fun runCamera() {
        val adapter = bluetooth.adapter
        val originalName = adapter.name
        val advertiser = checkNotNull(adapter.bluetoothLeAdvertiser)
        val notifications = BluetoothGattCharacteristic(DjiCameraClient.NOTIFY, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0)
        val descriptor = BluetoothGattDescriptor(clientConfiguration, BluetoothGattDescriptor.PERMISSION_WRITE)
        check(notifications.addDescriptor(descriptor))
        val writer = BluetoothGattCharacteristic(DjiCameraClient.WRITE,
            BluetoothGattCharacteristic.PROPERTY_WRITE, BluetoothGattCharacteristic.PERMISSION_WRITE)
        val gattService = BluetoothGattService(DjiCameraClient.SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        check(gattService.addCharacteristic(notifications) && gattService.addCharacteristic(writer))
        val events = LinkedBlockingQueue<CameraEvent>()
        val serviceStatus = LinkedBlockingQueue<Int>()
        val notificationStatus = LinkedBlockingQueue<Int>()
        val callback = object : BluetoothGattServerCallback() {
            override fun onServiceAdded(status: Int, service: BluetoothGattService) {
                if (service.uuid == DjiCameraClient.SERVICE) serviceStatus.add(status)
            }

            override fun onDescriptorWriteRequest(device: BluetoothDevice, requestId: Int,
                descriptor: BluetoothGattDescriptor, preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray) {
                val accepted = descriptor.uuid == clientConfiguration && !preparedWrite && offset == 0 &&
                    value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                if (responseNeeded) respond(device, requestId, accepted)
            }

            override fun onCharacteristicWriteRequest(device: BluetoothDevice, requestId: Int,
                characteristic: BluetoothGattCharacteristic, preparedWrite: Boolean, responseNeeded: Boolean,
                offset: Int, value: ByteArray) {
                val accepted = characteristic.uuid == DjiCameraClient.WRITE && !preparedWrite && offset == 0
                if (responseNeeded) respond(device, requestId, accepted)
                if (accepted) events.add(CameraEvent.Write(device, value.copyOf()))
            }

            private fun respond(device: BluetoothDevice, requestId: Int, accepted: Boolean) {
                server?.sendResponse(device, requestId,
                    if (accepted) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null)
            }

            override fun onNotificationSent(device: BluetoothDevice, status: Int) { notificationStatus.add(status) }

            override fun onConnectionStateChange(device: BluetoothDevice, status: Int, state: Int) {
                if (state == BluetoothProfile.STATE_DISCONNECTED) events.add(CameraEvent.Disconnected(device))
            }
        }
        val gatt = checkNotNull(bluetooth.openGattServer(context, callback)).also { server = it }
        fun send(device: BluetoothDevice, frame: DjiProtocol.Frame): Boolean {
            for (bytes in DjiProtocol.encode(frame).asList().chunked(20)) {
                notifications.value = bytes.toByteArray()
                if (!gatt.notifyCharacteristicChanged(device, notifications, false) ||
                    notificationStatus.poll(2, SECONDS) != BluetoothGatt.GATT_SUCCESS) return false
            }
            return true
        }
        try {
            check(adapter.setName(cameraName))
            await("the emulator Bluetooth name") { adapter.name == cameraName }
            check(gatt.addService(gattService) && serviceStatus.poll(10, SECONDS) == BluetoothGatt.GATT_SUCCESS)
            val settings = AdvertiseSettings.Builder().setConnectable(true)
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY).build()
            val data = AdvertiseData.Builder().setIncludeDeviceName(true)
                .addServiceUuid(ParcelUuid(DjiCameraClient.SERVICE)).build()
            val status = ByteArray(38).apply { this[0] = 1; this[1] = 1; this[29] = 1 }
            val ready = LinkedBlockingQueue<Int>()
            val advertising = object : AdvertiseCallback() {
                override fun onStartSuccess(settingsInEffect: AdvertiseSettings) { ready.add(0) }
                override fun onStartFailure(errorCode: Int) { ready.add(errorCode) }
            }
            advertiser.startAdvertising(settings, data, advertising)
            try {
                check(ready.poll(10, SECONDS) == 0) { "The fixture camera could not advertise" }
                Log.i(logTag, "Virtual camera ready")
                val framer = DjiFramer()
                val deadline = SystemClock.elapsedRealtime() + 65_000
                var authorized: BluetoothDevice? = null
                var nextStatus = 0L
                var ended = false
                while (!ended && SystemClock.elapsedRealtime() < deadline) {
                    when (val event = events.poll(300, MILLISECONDS)) {
                        is CameraEvent.Write -> for (frame in framer.accept(event.bytes)) {
                            if (frame.set == 0 && frame.id == 0x19) {
                                if (frame.response) authorized = event.device
                                else {
                                    val reply = DjiProtocol.connection(0xFF55, ByteArray(6), 2, 0)
                                    check(send(event.device, DjiProtocol.Frame(2, frame.sequence, 0, 0x19, reply)))
                                }
                            } else check(frame.set == 0x1D && frame.id == 5) { "Unexpected camera command in handoff test" }
                        }
                        is CameraEvent.Disconnected -> ended = authorized == event.device
                        null -> Unit
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (!ended && now >= nextStatus) authorized?.let {
                        send(it, DjiProtocol.Frame(0, 8, 0x1D, 2, status))
                        nextStatus = now + 750
                    }
                }
                check(ended) { "The virtual camera link was not released" }
                Log.i(logTag, "Virtual camera link released")
            } finally {
                advertiser.stopAdvertising(advertising)
            }
        } finally {
            gatt.close()
            server = null
            if (originalName != null) adapter.setName(originalName)
        }
    }

    @Volatile private var server: BluetoothGattServer? = null

    private fun foreground() = runner.uiAutomation.rootInActiveWindow?.packageName?.toString()

    private fun click(label: String) = await("'$label'") {
        val candidates = runner.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(label).orEmpty()
        candidates.firstOrNull {
            it.isVisibleToUser && (it.text?.toString() == label || it.contentDescription?.toString() == label)
        }?.let { node ->
            if (node.isClickable) node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            else node.parent?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } == true
    }

    private fun findText(view: View, label: String): TextView? {
        if (!view.isShown) return null
        if (view is TextView && view.text.toString() == label) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            findText(view.getChildAt(index), label)?.let { return it }
        }
        return null
    }

    private fun await(stage: String, timeout: Long = 12_000, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        do {
            if (ready()) return
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Timed out waiting for $stage")
    }

    private fun <T> main(block: () -> T): T {
        var outcome: Result<T>? = null
        runner.runOnMainSync { outcome = runCatching(block) }
        return checkNotNull(outcome).getOrThrow()
    }

    private companion object {
        const val cameraName = "OsmoAction6 Fixture"
        const val x4Serial = "handoff-fixture-x4"
        val x4Key = Insta360Camera.PREFIX + MessageDigest.getInstance("SHA-256")
            .digest(x4Serial.toByteArray()).joinToString("") { "%02x".format(it) }
        const val companionPackage = "app.cameraderie"
        const val logTag = "OpenBridgeHandoffProbe"
        val clientConfiguration: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
