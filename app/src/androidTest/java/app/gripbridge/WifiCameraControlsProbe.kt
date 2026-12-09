package app.gripbridge

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import app.gripbridge.core.PadButton
import app.gripbridge.core.RoutineCondition
import app.gripbridge.core.TakeMacro
import app.gripbridge.insta360.Insta360Camera
import app.gripbridge.interop.Action
import app.gripbridge.interop.ActionStatus
import app.gripbridge.interop.AndroidPhoneDevice
import app.gripbridge.interop.CameraOperation
import app.gripbridge.interop.ControlId
import app.gripbridge.interop.Device
import app.gripbridge.interop.DeviceId
import app.gripbridge.interop.Gesture
import app.gripbridge.interop.Trigger
import app.gripbridge.interop.WifiCameraBookmarks
import app.gripbridge.interop.WifiCameraKind
import app.gripbridge.net.LocalNetworkAccess
import app.gripbridge.sony.SONY_CAMERA_PREFIX
import app.gripbridge.sony.SonyCapture
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Opt-in on a disposable Android 12 or 17 emulator. Camera requests are answered in process. */
class WifiCameraControlsProbe {
    private val runner = NativeChecks.instance

    @Test fun outputPagesAndPhoneAssignmentControlVerifiedWifiCamerasWithBluetoothOff() {
        require(Build.HARDWARE.startsWith("ranchu") && Build.VERSION.SDK_INT in setOf(31, 37))
        val app = runner.targetContext
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val bound = CountDownLatch(1)
        lateinit var bridge: BridgeService
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bridge = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        check(app.bindService(Intent(app, BridgeService::class.java), connection, Context.BIND_AUTO_CREATE))
        val sonyRequests = LinkedBlockingQueue<String>()
        val x4Requests = LinkedBlockingQueue<String>()
        val stallSony = AtomicBoolean(false)
        val releaseSony = CountDownLatch(1)
        val sony = OkHttpClient.Builder().addInterceptor { chain ->
            val method = requestBody(chain.request()).getString("method")
            sonyRequests.add(method)
            if (stallSony.get()) check(releaseSony.await(8, TimeUnit.SECONDS))
            reply(chain.request(), """{"id":1,"result":[0]}""")
        }.build()
        val x4 = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath.removePrefix("/osc/")
            val command = if (path == "commands/execute") requestBody(request).getString("name") else path
            x4Requests.add(command)
            val response = when (command) {
                "info" -> """{"model":"Insta360 X4","serialNumber":"fixture-x4"}"""
                "state" -> """{"state":{"_cardState":"pass"}}"""
                "camera.getOptions" -> """{"results":{"options":{"captureMode":"image"}}}"""
                "camera.takePicture" -> """{"name":"camera.takePicture","state":"done"}"""
                else -> error("Unexpected X4 request $command")
            }
            reply(request, response)
        }.build()
        try {
            check(bound.await(10, TimeUnit.SECONDS))
            val sonyKey = SONY_CAMERA_PREFIX + "DIRECT-fixture"
            val x4Key = Insta360Camera.PREFIX + "5241161c8eb1593cb45e55853a3ac7a412cb9d6b2173361320ea91bd9440a200"
            val otherX4Key = Insta360Camera.PREFIX + "different-fixture"
            val sonyRef = WifiCameraKind.SONY.ref(sonyKey)
            val x4Ref = WifiCameraKind.INSTA360.ref(x4Key)
            val bookmarks = WifiCameraBookmarks(app.getSharedPreferences("wifi_camera_bookmarks_v1", Context.MODE_PRIVATE))
            lateinit var sonyDevice: Device
            lateinit var x4Device: Device
            lateinit var phoneTrigger: Trigger
            runner.runOnMainSync {
                check(!bridge.active && !bridge.bluetoothEnabled && !bridge.hasPermissions())
                check(bridge.shortcutActivityVisible)
                // A previously reported Sony recording capability remains in the bookmark.
                bookmarks.remember(WifiCameraKind.SONY, sonyKey, "Sony fixture", setOf(CameraOperation.PHOTO, CameraOperation.START))
                bookmarks.remember(WifiCameraKind.INSTA360, x4Key, "X4 fixture", CameraOperation.entries.toSet())
                bookmarks.remember(WifiCameraKind.INSTA360, otherX4Key, "Second X4 fixture", CameraOperation.entries.toSet())
                bridge.sonyWifi.setField("client", sony)
                bridge.sonyWifi.setField("cameraKey", sonyKey)
                bridge.sonyWifi.setField("cameraName", "Sony fixture")
                bridge.sonyWifi.setField("methods", setOf(SonyCapture.PHOTO.method))
                bridge.sonyWifi.setField("controlsReadyAtNanos", SystemClock.elapsedRealtimeNanos())
                linkX4Fixture(bridge.insta360, x4, x4Key)
                val devices = bridge.registeredDevices()
                sonyDevice = checkNotNull(devices[sonyRef])
                x4Device = checkNotNull(devices[x4Ref])
                val phone = checkNotNull(devices[AndroidPhoneDevice.ref])
                phoneTrigger = Trigger(phone.id, ControlId(PadButton.PHONE_1.name), Gesture.ACTIVATE)
                check(bridge.setDeviceAssignment(phoneTrigger, listOf(Action(sonyDevice.id, CameraOperation.PHOTO.action))))
            }
            val sonyId = sonyDevice.id
            val x4Id = x4Device.id
            val priorReceipts = if (Build.VERSION.SDK_INT == 37) {
                verifyLocalNetworkAccess(bridge, phoneTrigger, sonyId, x4Id, sonyKey)
                check(sonyRequests.isEmpty() && x4Requests.isEmpty())
                2
            } else 0

            click("Outputs")
            click("Sony fixture\nConnected")
            await("the Sony photo control") { node("Take photo")?.isEnabled == true }
            check(node("Start recording") == null)
            click("Take photo")
            check(sonyRequests.poll(4, TimeUnit.SECONDS) == "actTakePicture")
            awaitReceipt(bridge, priorReceipts + 1, sonyId, ActionStatus.ACKNOWLEDGED)
            check(sonyRequests.isEmpty() && x4Requests.isEmpty())

            click("Back to devices")
            click("X4 fixture\nConnected")
            await("the X4 photo and video controls") {
                node("Take photo")?.isEnabled == true && node("Select Video mode")?.isEnabled == true
            }
            check(node("Apply shooting preset") == null)
            click("Take photo")
            for (expected in listOf("info", "state", "camera.getOptions", "camera.takePicture")) {
                check(x4Requests.poll(4, TimeUnit.SECONDS) == expected)
            }
            awaitReceipt(bridge, priorReceipts + 2, x4Id, ActionStatus.CONFIRMED)
            check(sonyRequests.isEmpty() && x4Requests.isEmpty())

            runner.runOnMainSync {
                val oldButton = checkNotNull(findButton(activity.window.decorView, "Take photo"))
                linkX4Fixture(bridge.insta360, x4, otherX4Key)
                check(oldButton.performClick())
                check(bridge.recentAssignments().size == priorReceipts + 2)
            }
            check(x4Requests.poll(250, TimeUnit.MILLISECONDS) == null)

            click("Back to devices")
            click("Phone controls\nThis phone")
            click("${PadButton.PHONE_1.label}, Take photo · Sony fixture")
            check(sonyRequests.poll(4, TimeUnit.SECONDS) == "actTakePicture")
            awaitReceipt(bridge, priorReceipts + 3, sonyId, ActionStatus.ACKNOWLEDGED)
            check(onMain { bridge.latestAssignment?.input?.trigger == phoneTrigger })
            check(x4Requests.isEmpty())

            runner.runOnMainSync {
                val controls = checkNotNull(bridge.outputControls(sonyId))
                val lease = bridge.cameraOwnership.reserveStandaloneGallery()
                bridge.pressOutputControl(controls, CameraOperation.PHOTO.action) {
                    check(it.detail == "Close the current camera test or Gallery session.")
                }
                bridge.cameraOwnership.exit(lease)
                check(bridge.recentAssignments().size == priorReceipts + 3)
            }
            check(sonyRequests.isEmpty())

            click("Back to devices")
            click("Sony fixture\nConnected")
            stallSony.set(true)
            click("Take photo")
            check(sonyRequests.poll(4, TimeUnit.SECONDS) == "actTakePicture")
            runner.runOnMainSync {
                check(bridge.latestAssignment?.outputs?.single()?.receipt == null)
                check(activity.moveTaskToBack(true))
            }
            awaitReceipt(bridge, priorReceipts + 4, sonyId, ActionStatus.UNCONFIRMED)
            releaseSony.countDown()
            check(sonyRequests.poll(300, TimeUnit.MILLISECONDS) == null)
            runner.runOnMainSync {
                check(!bridge.active && !bridge.shortcutActivityVisible && !bridge.sonyWifi.busy)
                check(bridge.latestAssignment?.outputs?.single()?.receipt?.detail ==
                    "OpenBridge left the foreground. Outcome unknown.")
            }
        } finally {
            releaseSony.countDown()
            runner.runOnMainSync {
                app.unbindService(connection)
                activity.finish()
            }
        }
    }

    private fun verifyLocalNetworkAccess(
        bridge: BridgeService, trigger: Trigger, sony: DeviceId, x4: DeviceId, sonyKey: String,
    ) {
        val actions = listOf(sony, x4).map { Action(it, CameraOperation.PHOTO.action) }
        runner.runOnMainSync {
            check(bridge.localNetworkPermissionRequired)
            check(bridge.setDeviceAssignment(trigger, actions))
            bridge.pressPhoneButton(PadButton.PHONE_1)
        }
        await("permission-required results for both mapped camera actions") { onMain {
            val result = bridge.latestAssignment
            result?.input?.trigger == trigger && result.outputs.map { it.action } == actions &&
                result.outputs.all {
                    val receipt = it.receipt
                    receipt?.status == ActionStatus.FAILED &&
                        receipt.detail == LocalNetworkAccess.CAMERA_CONTROL_REQUIRED
                }
        } }
        runner.runOnMainSync {
            check(bridge.setDeviceAssignment(trigger, actions.take(1)))
            val routine = TakeMacro.START.routine
            val previous = bridge.takeMacroSettings(routine)
            check(bridge.saveTakeMacroSettings(routine, previous.copy(
                cameraTarget = sonyKey, condition = RoutineCondition.CAMERA_READY, cameraEnabled = true,
            )))
            bridge.runTakeMacroFromUi(routine)
            check(bridge.remoteFeedback == LocalNetworkAccess.CAMERA_CONTROL_REQUIRED)
            check(bridge.recentAssignments().size == 2)
            check(bridge.saveTakeMacroSettings(routine, previous))
        }
        click("Add devices")
        click("Output device")
        click("Check joined Wi-Fi for X4")
        clickPermission("Don't allow")
        await("local access recovery after denial") { node("Local network access is off") != null }
        click("Close")
        check(onMain { bridge.localNetworkPermissionRequired && !bridge.insta360.busy })
        click("Check joined Wi-Fi for X4")
        clickPermission("Allow")
        await("the retry of the X4 search after granting Local network access") {
            !onMain { bridge.localNetworkPermissionRequired } &&
                node("Join the X4’s Wi-Fi in Android Settings and try again.") != null
        }
        click("Close")
    }

    private fun clickPermission(label: String) = await("Android’s '$label' permission choice") {
        runner.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText("allow")?.any { node ->
            node.isVisibleToUser && node.packageName?.endsWith("permissioncontroller") == true &&
                node.text?.toString()?.replace("’", "'").equals(label, ignoreCase = true) &&
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } == true
    }

    private fun awaitReceipt(bridge: BridgeService, count: Int, device: DeviceId, status: ActionStatus) =
        await("the ${status.label} camera result") { onMain {
            val output = bridge.latestAssignment?.outputs?.singleOrNull()
            bridge.recentAssignments().size == count && output?.action?.device == device &&
                output.action.id == CameraOperation.PHOTO.action && output.receipt?.status == status
        } }

    private fun requestBody(request: Request) =
        JSONObject(Buffer().apply { checkNotNull(request.body).writeTo(this) }.readUtf8())

    private fun reply(request: Request, body: String) =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body.toResponseBody("application/json".toMediaType())).build()

    private fun findButton(view: View, label: String): Button? {
        if (!view.isShown) return null
        if (view is Button && view.text.toString() == label) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) findButton(view.getChildAt(index), label)?.let { return it }
        }
        return null
    }

    private fun node(label: String) =
        runner.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)?.firstOrNull {
            it.isVisibleToUser && (it.text?.toString() == label || it.contentDescription?.toString() == label)
        }

    private fun click(label: String) = await("the action '$label'") {
        node(label)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private fun onMain(check: () -> Boolean): Boolean {
        var result = false
        runner.runOnMainSync { result = check() }
        return result
    }

    private fun await(expected: String, check: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 8_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (check()) return
            SystemClock.sleep(40)
        }
        error("OpenBridge did not report $expected.")
    }
}

internal fun linkX4Fixture(camera: Insta360Camera, client: OkHttpClient, key: String) {
    val link = Insta360Camera::class.java.declaredClasses.single { it.simpleName == "Link" }
    val available: () -> Boolean = { true }
    val fixture = link.declaredConstructors.single().apply { isAccessible = true }.newInstance(client, key, available)
    camera.setField("link", fixture)
    camera.setField("readyAtNanos", SystemClock.elapsedRealtimeNanos())
}

internal fun Any.setField(name: String, value: Any) {
    javaClass.getDeclaredField(name).apply { isAccessible = true }.set(this, value)
}
