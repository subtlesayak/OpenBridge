package app.gripbridge.ui

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import app.gripbridge.BridgeControls
import app.gripbridge.R
import app.gripbridge.core.PermissionPolicy
import app.gripbridge.remote.MediaSessionAccessService
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlin.math.abs

class OnboardingActivity : OpenGripActivity() {
    private enum class Page(val title: String, val description: String, val icon: Int) {
        WELCOME("Welcome to OpenBridge",
            "Use a watch, grip, or controller to trigger an action on your phone, camera, or computer.",
            R.drawable.ic_bridge),
        OVERVIEW("Connect, map, automate",
            "Start with one input and one action. Save a routine when you want one press to do more.",
            R.drawable.ic_remote),
        PRIVACY("Your setup stays with you",
            "Pairings and credentials stay on this phone. You can export your mappings and routines as a profile file.",
            R.drawable.ic_share),
        PERMISSIONS("Choose what to allow",
            "Grant access for the features you want to use. You can change these choices later.",
            R.drawable.ic_settings),
        START("Set up your first input",
            "Choose a device to get started, or import a saved profile and reconnect its devices.",
            R.drawable.ic_play)
    }

    private lateinit var ui: UiKit
    private lateinit var body: LinearLayout
    private lateinit var scroll: View
    private lateinit var back: MaterialButton
    private lateinit var next: MaterialButton
    private lateinit var progress: LinearProgressIndicator
    private lateinit var step: TextView
    private var page = Page.WELCOME
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        BridgeControls.invalidateIdleNotification(this)
        if (page == Page.PERMISSIONS) render()
    }
    private val swipe by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onFling(start: MotionEvent?, end: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                val x = end.x - (start?.x ?: return false)
                val y = end.y - start.y
                if (abs(x) < ui.dp(72) || abs(x) < abs(y) * 2 || abs(velocityX) <= abs(velocityY)) return false
                val forward = if (body.layoutDirection == View.LAYOUT_DIRECTION_RTL) x > 0 else x < 0
                return go(if (forward) 1 else -1)
            }
        })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = UiKit(this)
        page = Page.entries.getOrNull(savedInstanceState?.getInt("step") ?: 0) ?: Page.WELCOME
        val root = ui.column().apply { setBackgroundColor(ui.tone.background) }
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }
        val (pageScroll, pageBody) = ui.page()
        body = pageBody
        scroll = pageScroll
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val footer = ui.column().apply { setPaddingRelative(ui.dp(20), ui.dp(4), ui.dp(20), ui.dp(12)) }
        step = ui.text("", UiKit.Type.small, secondary = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        ui.add(footer, step)
        progress = LinearProgressIndicator(this).apply {
            max = Page.entries.size
            setIndicatorColor(ui.tone.accent)
            trackColor = ui.tone.outline
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        ui.add(footer, progress, 8)
        back = ui.action("Back") { if (!go(-1)) finishTour() }
        next = ui.action("Next", primary = true) {
            if (page == Page.START) finishTour(EXPLORE) else go(1)
        }
        if (resources.configuration.screenWidthDp >= 260 && resources.configuration.fontScale < 1.3f) {
            val actions = LinearLayout(this)
            actions.addView(back, LinearLayout.LayoutParams(0, -2, 1f))
            actions.addView(next, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ui.dp(8) })
            ui.add(footer, actions, 12)
        } else {
            ui.row(footer, back, next)
        }
        ui.add(root, footer)
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!go(-1)) finishTour()
            }
        })
        render()
    }

    override fun onResume() {
        super.onResume()
        if (page == Page.PERMISSIONS) render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("step", page.ordinal)
        super.onSaveInstanceState(outState)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!swipe.onTouchEvent(event) || event.actionMasked != MotionEvent.ACTION_UP) {
            return super.dispatchTouchEvent(event)
        }
        MotionEvent.obtain(event).also {
            it.action = MotionEvent.ACTION_CANCEL
            super.dispatchTouchEvent(it)
            it.recycle()
        }
        return true
    }

    private fun go(offset: Int): Boolean {
        page = Page.entries.getOrNull(page.ordinal + offset) ?: return false
        scroll.scrollTo(0, 0)
        render()
        return true
    }

    private fun render() {
        body.removeAllViews()
        step.text = "Step ${page.ordinal + 1} of ${Page.entries.size}"
        step.contentDescription = "${step.text} · ${page.title}"
        progress.progress = page.ordinal + 1
        back.text = if (page == Page.WELCOME) "Skip tour" else "Back"
        next.text = if (page == Page.START) "Explore app" else "Next"
        val intro = ui.card(body, prominent = true)
        intro.addView(ImageView(this).apply {
            setImageResource(page.icon)
            imageTintList = ColorStateList.valueOf(ui.tone.onContainer)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)))
        val titleSize = if (resources.configuration.screenWidthDp < 360) UiKit.Type.title else UiKit.Type.display
        ui.add(intro, ui.text(page.title, titleSize, bold = true).apply {
            isAccessibilityHeading = true
            setTextColor(ui.tone.onContainer)
        }, 16)
        ui.add(intro, ui.text(page.description).apply { setTextColor(ui.tone.onContainer) }, 8)
        when (page) {
            Page.WELCOME -> ui.add(body, ui.action("Appearance · ${Appearance.current(this).label}") {
                Appearance.choose(this) { render() }
            }, 16)
            Page.OVERVIEW -> {
                info("Devices", "Connect inputs and set up outputs such as a camera or media player.")
                info("Remote", "Assign buttons, switch profiles, and build routines.")
                info("Sessions", "Record a ride and export its route and highlights.")
                info("Settings", "Test a button without sending its action, choose a confirmation sound, or open Cameraderie.")
            }
            Page.PRIVACY -> {
                info("Profile files", "Imported profiles stay inactive until you select them. Reassign destinations on the new phone before using them.")
                val credits = ui.card(body, "Credits and licenses")
                ui.add(credits, ui.text("See the projects and libraries OpenBridge uses.", secondary = true))
                ui.add(credits, ui.action("About OpenBridge") {
                    startActivity(Intent(this, AboutActivity::class.java))
                }, 12)
            }
            Page.PERMISSIONS -> buildPermissions()
            Page.START -> {
                ui.add(body, ui.action("Set up Sony grip and DJI camera", primary = true) { finishTour(SONY_DJI) }, 16)
                ui.add(body, ui.action("Choose a device") { finishTour(CONNECT) }, 8)
                ui.add(body, ui.action("Import a profile") { finishTour(IMPORT) }, 8)
            }
        }
    }

    private fun info(title: String, detail: String) {
        ui.add(ui.card(body, title), ui.text(detail, secondary = true))
    }

    private fun buildPermissions() {
        val bluetooth = PermissionPolicy.required(Build.VERSION.SDK_INT)
        permission("Nearby devices", "Find and connect to supported Bluetooth devices.",
            bluetooth.all(::granted)) { request(bluetooth) }
        if (Build.VERSION.SDK_INT >= 33) {
            permission("Notifications", "See when the bridge is running and use its notification controls.",
                granted(Manifest.permission.POST_NOTIFICATIONS)) { request(listOf(Manifest.permission.POST_NOTIFICATIONS)) }
        }
        val listener = ComponentName(this, MediaSessionAccessService::class.java)
        permission("Media controls",
            "Control the playback sessions Android exposes. Android calls this special permission Notification access.",
            getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(listener),
            "Open Android settings") {
            try {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, "Open Notification access in Android Settings.", Toast.LENGTH_LONG).show()
            }
        }
        info("Other permissions", "OpenBridge asks for access to the microphone, location, calls, or SMS when you set up a feature that uses it.")
        ui.add(body, ui.action("Manage app permissions") { openAppPermissionSettings(this) }, 12)
    }

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun request(requested: List<String>) {
        permissions.launch(requested.filterNot(::granted).toTypedArray())
    }

    private fun permission(title: String, detail: String, allowed: Boolean, action: String = "Allow", open: () -> Unit) {
        val card = ui.card(body, title)
        ui.add(card, ui.text(detail, secondary = true))
        if (allowed) ui.add(card, ui.text("Allowed", UiKit.Type.small, bold = true), 8)
        else ui.add(card, ui.action(action, onClick = open).apply {
            contentDescription = "$action · $title"
        }, 8)
    }

    private fun finishTour(destination: String? = null) {
        getSharedPreferences("interface", MODE_PRIVATE).edit().putBoolean(COMPLETE, true).apply()
        if (destination != null) setResult(RESULT_OK, Intent().putExtra(DESTINATION, destination))
        finish()
    }

    internal companion object {
        const val COMPLETE = "onboarding_complete"
        const val DESTINATION = "onboarding_destination"
        const val CONNECT = "connect"
        const val SONY_DJI = "sony_dji"
        const val IMPORT = "import"
        const val EXPLORE = "explore"
    }
}
