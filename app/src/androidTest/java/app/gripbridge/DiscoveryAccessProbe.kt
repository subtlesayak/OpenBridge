package app.gripbridge

import android.Manifest.permission
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.google.android.material.bottomnavigation.BottomNavigationView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import org.junit.Test

/** Exercises the real permission prompt on a disposable emulator with no camera network. */
class DiscoveryAccessProbe {
    private val runner get() = NativeChecks.instance
    private val app get() = runner.targetContext

    @Test
    fun discoveryRecoversFromDenialAndIgnoresAccessForAClosedPicker() {
        check(Build.HARDWARE == "ranchu" && Build.VERSION.SDK_INT == 31)
        check(!allowed(permission.ACCESS_FINE_LOCATION) && !allowed(permission.ACCESS_COARSE_LOCATION))
        check(!allowed(permission.BLUETOOTH_SCAN) && !allowed(permission.BLUETOOTH_CONNECT))
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val bound = CountDownLatch(1)
        lateinit var bridge: BridgeService
        val binding = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bridge = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        check(app.bindService(Intent(app, BridgeService::class.java), binding, Context.BIND_AUTO_CREATE))
        try {
            check(bound.await(10, SECONDS))
            openOutputDiscovery()
            click("Find DJI cameras")
            click("Don't allow", permissionPrompt = true)
            await("the picker after permission denial") { find("Find output devices") != null }
            check(!allowed(permission.BLUETOOTH_SCAN))

            click("Check joined Wi-Fi for X4")
            val noCamera = "Join the X4’s Wi-Fi in Android Settings and try again."
            await("the joined Wi-Fi search result") { find(noCamera) != null }
            click("Insta360 X4", scrollToLabel = true)
            click("Check X4 connection")
            await("the X4 connection result") { find(noCamera) != null }
            check(!allowed(permission.ACCESS_FINE_LOCATION) && !allowed(permission.ACCESS_COARSE_LOCATION))
            click("Back to devices")

            openOutputDiscovery()
            click("Find DJI cameras")
            await("the Nearby devices prompt") { find("Allow", permissionPrompt = true) != null }
            val navigation = activity.findViewById<BottomNavigationView>(R.id.main_navigation)
            runner.runOnMainSync { navigation.selectedItemId = R.id.nav_settings }
            click("Allow", permissionPrompt = true)
            val pending = MainActivity::class.java.getDeclaredField("afterDiscoveryPermissions").apply { isAccessible = true }
            await("the delivered Nearby devices result") {
                allowed(permission.BLUETOOTH_SCAN) && allowed(permission.BLUETOOTH_CONNECT) &&
                    onMain { pending.get(activity) == null }
            }
            check(onMain { navigation.selectedItemId == R.id.nav_settings && !bridge.dji.scanning && !bridge.active })
            check(find("Find output devices") == null)

            runner.runOnMainSync { navigation.selectedItemId = R.id.nav_control }
            openOutputDiscovery()
            click("Find DJI cameras")
            await("an explicit search after reopening Devices") { onMain { bridge.dji.scanning } }
            click("Stop search")
            await("the stopped search") { find("Search stopped.") != null && onMain { !bridge.dji.scanning && !bridge.active } }
        } finally {
            runner.runOnMainSync {
                app.unbindService(binding)
                activity.finish()
            }
        }
    }

    private fun openOutputDiscovery() {
        click("Add devices")
        click("Output device")
    }

    private fun allowed(name: String) = app.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED

    private fun find(label: String, permissionPrompt: Boolean = false): AccessibilityNodeInfo? =
        runner.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(if (permissionPrompt) "allow" else label)
            ?.firstOrNull { node ->
                val text = node.text?.toString()
                val matches = if (permissionPrompt) {
                    node.packageName?.toString()?.endsWith("permissioncontroller") == true &&
                        text?.replace("’", "'").equals(label, ignoreCase = true)
                } else text == label || node.contentDescription?.toString() == label
                node.isVisibleToUser && matches
            }

    private fun click(label: String, permissionPrompt: Boolean = false, scrollToLabel: Boolean = false) = await(label) {
        val node = find(label, permissionPrompt)
        if (node == null) {
            if (scrollToLabel) runner.uiAutomation.rootInActiveWindow?.scrollForward()
            return@await false
        }
        if (node.isClickable) node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        else node.parent?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private fun AccessibilityNodeInfo.scrollForward(): Boolean {
        if (isScrollable && performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true
        return (0 until childCount).any { getChild(it)?.scrollForward() == true }
    }

    private fun onMain(check: () -> Boolean): Boolean {
        var result = false
        runner.runOnMainSync { result = check() }
        return result
    }

    private fun await(stage: String, ready: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 12_000L
        do {
            if (ready()) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Timed out waiting for $stage")
    }
}
