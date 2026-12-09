package app.gripbridge

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import app.gripbridge.ble.DjiCameraClient
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Test

/** Uses Android's permission prompt with synthetic camera observations on a disposable emulator. */
@SuppressLint("MissingPermission")
class DjiDiscoveryPermissionProbe {
    private val runner = NativeChecks.instance
    private val app get() = runner.targetContext

    @Test fun cameraSelectionSurvivesPermissionAndWaitsForAnotherExplicitTap() {
        check(Build.HARDWARE.startsWith("ranchu"))
        check(allowed(Manifest.permission.BLUETOOTH_SCAN) && allowed(Manifest.permission.BLUETOOTH_CONNECT))
        check(!allowed(Manifest.permission.BLUETOOTH_ADVERTISE))
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter
        check(adapter.isEnabled)
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val bound = CountDownLatch(1)
        lateinit var bridge: BridgeService
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bridge = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val intent = Intent(app, BridgeService::class.java)
        check(app.bindService(intent, connection, Context.BIND_AUTO_CREATE))
        try {
            check(bound.await(10, TimeUnit.SECONDS))
            click("Add devices")
            click("Output device")
            click("Find DJI cameras")
            val resultField = DjiCameraClient::class.java.getDeclaredField("discovered").apply { isAccessible = true }
            val addressField = DjiCameraClient::class.java.getDeclaredField("selectedAddress").apply { isAccessible = true }
            runner.runOnMainSync {
                check(!bridge.active && bridge.dji.scanning)
                @Suppress("UNCHECKED_CAST")
                val results = resultField.get(bridge.dji) as MutableMap<String, DjiCameraClient.Found>
                results[CAMERA_A] = DjiCameraClient.Found(adapter.getRemoteDevice(CAMERA_A), "Fixture Action 6 A", -50)
                results[CAMERA_B] = DjiCameraClient.Found(adapter.getRemoteDevice(CAMERA_B), "Fixture Action 6 B", -55)
            }
            click("Fixture Action 6 A · Bluetooth")
            click("Start bridge and connect")
            await("the selected camera confirmation after granting access") {
                if (allowed(Manifest.permission.BLUETOOTH_ADVERTISE)) {
                    find("Connect to Fixture Action 6 A?") != null
                } else {
                    find("Allow")?.takeIf { it.packageName?.toString()?.endsWith("permissioncontroller") == true }?.press()
                    false
                }
            }
            runner.runOnMainSync {
                check(!bridge.active && !bridge.dji.hasOpenGatt) { "The permission result started a camera connection." }
            }
            click("Start bridge and connect")
            await("the explicit start for Fixture Action 6 A") {
                var started = false
                runner.runOnMainSync { started = bridge.active && addressField.get(bridge.dji) == CAMERA_A }
                started
            }
        } finally {
            runner.runOnMainSync {
                if (bound.count == 0L && bridge.active) bridge.stopBridge()
                app.unbindService(connection)
                activity.finish()
            }
        }
    }

    private fun allowed(permission: String) = app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun find(label: String) = runner.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)
        ?.firstOrNull { it.isVisibleToUser && (it.text?.toString() == label || it.contentDescription?.toString() == label) }

    private fun click(label: String) = await(label) { find(label)?.press() == true }

    private fun AccessibilityNodeInfo.press(): Boolean = if (isClickable) performAction(AccessibilityNodeInfo.ACTION_CLICK)
        else parent?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true

    private fun await(expected: String, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000L
        while (SystemClock.uptimeMillis() < deadline) {
            if (check()) return
            SystemClock.sleep(50)
        }
        error("OpenBridge did not show $expected.")
    }

    private companion object {
        const val CAMERA_A = "02:00:00:00:01:A1"
        const val CAMERA_B = "02:00:00:00:01:A2"
    }
}
