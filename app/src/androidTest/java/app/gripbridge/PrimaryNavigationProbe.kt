package app.gripbridge

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import app.gripbridge.sessions.RideSessionService
import com.google.android.material.bottomnavigation.BottomNavigationView
import org.junit.Test

/** Runs on a phone-sized test screen without pairing devices or starting playback or logging. */
class PrimaryNavigationProbe {
    private val runner = NativeChecks.instance

    private fun launch(action: String? = null): MainActivity = runner.startActivitySync(
        Intent(runner.targetContext, MainActivity::class.java).setAction(action)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS),
    ) as MainActivity

    private fun visibleText(root: View, text: String): Boolean {
        if (!root.isShown) return false
        if (root is TextView && root.text.toString() == text) return true
        return root is ViewGroup && (0 until root.childCount).any { visibleText(root.getChildAt(it), text) }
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
}
