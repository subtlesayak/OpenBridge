package app.gripbridge

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import app.gripbridge.core.PadButton
import app.gripbridge.core.PhoneControl
import app.gripbridge.interop.Action
import app.gripbridge.interop.ActionId
import app.gripbridge.interop.AndroidPhoneDevice
import app.gripbridge.interop.ControlId
import app.gripbridge.interop.Gesture
import app.gripbridge.interop.Trigger
import app.gripbridge.sessions.RideSessionService
import com.google.android.material.bottomnavigation.BottomNavigationView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Runs on a phone-sized test screen without pairing devices or starting playback or logging. */
class PrimaryNavigationProbe {
    private val runner = NativeChecks.instance

    private fun launch(action: String? = null): MainActivity = runner.startActivitySync(
        Intent(runner.targetContext, MainActivity::class.java).setAction(action)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS),
    ) as MainActivity

    private fun visibleText(root: View, text: String): Boolean = findText(root, text) != null

    private fun findText(root: View, text: String): TextView? {
        if (!root.isShown) return null
        if (root is TextView && root.text.toString() == text) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                findText(root.getChildAt(index), text)?.let { return it }
            }
        }
        return null
    }

    @Test
    fun ridesOpenFromSettingsAndFromTheNotificationWithoutReplacingTheRoutinesTab() {
        val activity = launch()
        try {
            runner.runOnMainSync {
                val navigation = activity.findViewById<BottomNavigationView>(R.id.main_navigation)
                val titles = (0 until navigation.menu.size()).map { navigation.menu.getItem(it).title.toString() }
                check(titles == listOf("Devices", "Assignments", "Routines", "Settings")) { titles }
                navigation.selectedItemId = R.id.nav_routines
                check(visibleText(activity.window.decorView, "New routine"))
                navigation.selectedItemId = R.id.nav_settings
                check(activity.findViewById<View>(R.id.open_ride_sessions).performClick())
                check(visibleText(activity.window.decorView, "Saved rides"))
                check(navigation.selectedItemId == R.id.nav_settings)
                activity.onBackPressedDispatcher.onBackPressed()
                check(activity.findViewById<View>(R.id.open_ride_sessions).isShown)
            }
        } finally {
            runner.runOnMainSync(activity::finish)
        }

        val notification = launch(RideSessionService.OPEN)
        try {
            runner.runOnMainSync {
                check(visibleText(notification.window.decorView, "Ride sessions"))
                check(notification.findViewById<BottomNavigationView>(R.id.main_navigation).selectedItemId == R.id.nav_settings)
            }
        } finally {
            runner.runOnMainSync(notification::finish)
        }
    }

    @Test
    fun savedInputOpensTheScopedTestAndSavesAnAssignmentWithActionsPaused() {
        val app = runner.targetContext
        assumeTrue(app.packageName == "app.gripbridge.setupprobe")
        val activity = launch()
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
        try {
            check(bound.await(10, TimeUnit.SECONDS))
            val root = activity.window.decorView
            val deviceRow = "Phone controls\nThis phone"
            await { onActivity { visibleText(root, deviceRow) } }
            lateinit var trigger: Trigger
            runner.runOnMainSync {
                val phone = checkNotNull(bridge.registeredDevices()[AndroidPhoneDevice.ref])
                trigger = Trigger(phone.id, ControlId(PadButton.PHONE_1.name), Gesture.ACTIVATE)
                check(checkNotNull(findText(root, deviceRow)).performClick())
                check(checkNotNull(findText(root, "Test controls")).performClick())
                check(visibleText(root, "Test Phone controls"))
                check(bridge.inputIdentificationTarget == phone.id && bridge.inputIdentificationActive)
                bridge.acceptGamepad("Other controller", PadButton.SOUTH, false, SystemClock.uptimeMillis())
                check(bridge.identifiedTrigger == null && bridge.inputIdentificationFeedback.isEmpty())
                bridge.pressPhoneButton(PadButton.PHONE_1)
                check(bridge.identifiedTrigger == trigger && bridge.identifiedControl != null)
            }

            val assign = "Assign ${PadButton.PHONE_1.label}"
            await { onActivity { visibleText(root, assign) } }
            runner.runOnMainSync { check(checkNotNull(findText(root, assign)).performClick()) }
            clickDialogText("Add output")
            clickDialogText("Phone controls")
            clickDialogText(PhoneControl.DND_OFF.label)
            clickDialogText("Save")
            val action = Action(trigger.device, ActionId("phone.dnd_off"))
            await { onActivity { bridge.deviceAssignment(trigger) == listOf(action) } }

            runner.runOnMainSync {
                check(bridge.inputIdentificationActive)
                bridge.pressPhoneButton(PadButton.PHONE_1)
                check(bridge.latestAssignment == null)
                check(checkNotNull(findText(root, "Done testing")).performClick())
                check(!bridge.inputIdentificationActive && bridge.inputIdentificationTarget == null)
                check(visibleText(root, "Test controls"))
                check(bridge.deviceAssignment(trigger) == listOf(action))
            }
        } finally {
            runner.runOnMainSync {
                if (bound.count == 0L) bridge.stopInputIdentification(clearResults = true)
                app.unbindService(connection)
                activity.finish()
            }
        }
    }

    private fun onActivity(check: () -> Boolean): Boolean {
        var result = false
        runner.runOnMainSync { result = check() }
        return result
    }

    private fun clickDialogText(text: String) = await {
        val node = runner.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(text)
            ?.firstOrNull { it.isVisibleToUser && it.text?.toString() == text }
        node?.let { it.click() } == true
    }

    private fun AccessibilityNodeInfo.click(): Boolean =
        if (isClickable) performAction(AccessibilityNodeInfo.ACTION_CLICK) else parent?.click() == true

    private fun await(check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + TimeUnit.SECONDS.toMillis(8)
        while (SystemClock.uptimeMillis() < deadline) {
            if (check()) return
            SystemClock.sleep(50)
        }
        error("The setup screen did not reach the expected state.")
    }
}
