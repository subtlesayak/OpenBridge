package app.gripbridge.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.net.toUri
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import app.gripbridge.R
import com.google.android.material.appbar.MaterialToolbar

private data class SourceCredit(
    val name: String,
    val detail: String,
    val url: String,
    val coordinate: String? = null
)

class AboutActivity : OpenGripActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ui = UiKit(this)
        val root = ui.column().apply { setBackgroundColor(ui.tone.background) }
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }
        ui.add(root, MaterialToolbar(this).apply {
            title = "About OpenBridge"
            setTitleTextColor(ui.tone.text)
            setNavigationIcon(R.drawable.ic_arrow_back)
            navigationContentDescription = "Back to Settings"
            setNavigationOnClickListener { finish() }
        })

        val (scroll, body) = ui.page()
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val info = packageManager.getPackageInfo(packageName, 0)
        val version = ui.card(body, prominent = true)
        ui.add(version, ui.text("Version ${info.versionName.orEmpty()} · build ${info.longVersionCode}",
            UiKit.Type.section, bold = true))
        ui.add(version, ui.text("Assign controls from watches, grips, controllers, keyboards and the phone to connected devices and routines.",
            secondary = true), 8)
        ui.add(version, ui.action("Dependencies and licenses") {
            startActivity(Intent(this, NoticesActivity::class.java))
        }, 12)

        val versions = runtimeVersions()
        for ((group, projects) in credits) {
            val card = ui.card(body, group)
            for (project in projects) {
                val resolvedVersion = project.coordinate?.let(versions::get)
                ui.add(card, creditRow(ui, project, resolvedVersion))
            }
        }
        setContentView(root)
    }

    private fun runtimeVersions(): Map<String, String> = runCatching {
        assets.open("notices/RESOLVED_LIBRARIES.csv").bufferedReader().useLines { lines ->
            lines.drop(1).map { it.substringBefore(',') }
                .filter { it.count { character -> character == ':' } == 2 }
                .associate { it.substringBeforeLast(':') to it.substringAfterLast(':') }
        }
    }.getOrDefault(emptyMap())

    private fun creditRow(ui: UiKit, project: SourceCredit, version: String?): View {
        val title = if (version == null) project.name else "${project.name} $version"
        val ripple = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ui.dp(48)
            isFocusable = true
            setPaddingRelative(ui.dp(4), ui.dp(8), ui.dp(4), ui.dp(8))
            setBackgroundResource(ripple.resourceId)
            contentDescription = "Open $title source. ${project.detail}"
            ViewCompat.setAccessibilityDelegate(this, object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.Button"
                }
            })
            addView(ui.column().apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                ui.add(this, ui.text(title, bold = true))
                ui.add(this, ui.text(project.detail, UiKit.Type.small, secondary = true), 2)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(ImageView(context).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setImageResource(R.drawable.ic_arrow_forward)
                setColorFilter(ui.tone.secondary)
            }, LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)).apply { marginStart = ui.dp(12) })
            setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, project.url.toUri()))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this@AboutActivity, "No browser is available to open the source.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private companion object {
        val credits = listOf(
            "App libraries" to listOf(
                SourceCredit("AndroidX Media3", "Playback and export in the legacy debug editor.",
                    "https://github.com/androidx/media", "androidx.media3:media3-transformer"),
                SourceCredit("Nordic Android BLE Library", "DJI control connection and GATT requests.",
                    "https://github.com/nordicsemi/Android-BLE-Library", "no.nordicsemi.android:ble"),
                SourceCredit("GShockAPI", "Identifies the button that started a paired Casio watch connection.",
                    "https://github.com/izivkov/GShockAPI", "com.github.izivkov:GShockAPI"),
                SourceCredit("Material Components for Android", "Material 3 controls and themes.",
                    "https://github.com/material-components/material-components-android", "com.google.android.material:material"),
                SourceCredit("AndroidX ExifInterface", "Reads and preserves supported photo metadata.",
                    "https://android.googlesource.com/platform/frameworks/support/+/androidx-main/exifinterface/",
                    "androidx.exifinterface:exifinterface"),
                SourceCredit("AndroidX RecyclerView", "Displays media grids and lists.",
                    "https://android.googlesource.com/platform/frameworks/support/+/androidx-main/recyclerview/",
                    "androidx.recyclerview:recyclerview"),
                SourceCredit("ZXing Android Embedded", "Opens the QR scanner for Sony camera setup.",
                    "https://github.com/journeyapps/zxing-android-embedded", "com.journeyapps:zxing-android-embedded"),
                SourceCredit("ZXing", "Decodes QR codes on the phone.",
                    "https://github.com/zxing/zxing", "com.google.zxing:core"),
                SourceCredit("Kotlin Coroutines", "Coordinates tasks such as connecting to a Casio watch.",
                    "https://github.com/Kotlin/kotlinx.coroutines", "org.jetbrains.kotlinx:kotlinx-coroutines-android"),
                SourceCredit("AndroidX", "Activity, AppCompat and other Android support libraries.",
                    "https://android.googlesource.com/platform/frameworks/support/"),
                SourceCredit("Guava", "Utilities used by Media3 and other libraries.",
                    "https://github.com/google/guava", "com.google.guava:guava"),
                SourceCredit("Timber", "Logging dependency of GShockAPI.",
                    "https://github.com/JakeWharton/timber", "com.jakewharton.timber:timber"),
                SourceCredit("Gson", "Reads and writes JSON for OBS and GShockAPI.",
                    "https://github.com/google/gson", "com.google.code.gson:gson"),
                SourceCredit("OkHttp", "Connects to OBS over WebSocket.",
                    "https://github.com/square/okhttp", "com.squareup.okhttp3:okhttp"),
                SourceCredit("Okio", "Runtime I/O library used by OkHttp.",
                    "https://github.com/square/okio", "com.squareup.okio:okio-jvm"),
                SourceCredit("ConstraintLayout", "Layout library used by Android UI dependencies.",
                    "https://github.com/androidx/constraintlayout", "androidx.constraintlayout:constraintlayout"),
                SourceCredit("Kotlin standard library", "Core support for the Kotlin language.",
                    "https://github.com/JetBrains/kotlin", "org.jetbrains.kotlin:kotlin-stdlib"),
                SourceCredit("JetBrains Java Annotations", "Nullability and other annotations used by dependencies.",
                    "https://github.com/JetBrains/java-annotations", "org.jetbrains:annotations"),
                SourceCredit("JSpecify", "Nullness annotations used by dependencies.",
                    "https://github.com/jspecify/jspecify", "org.jspecify:jspecify"),
                SourceCredit("Error Prone", "Static analysis annotations used by dependencies.",
                    "https://github.com/google/error-prone", "com.google.errorprone:error_prone_annotations"),
                SourceCredit("J2ObjC", "Compatibility annotations used by dependencies.",
                    "https://github.com/google/j2objc", "com.google.j2objc:j2objc-annotations")
            ),
            "Bundled assets" to listOf(
                SourceCredit("Roboto Medium", "Google’s number font in the legacy debug editor’s player controls.",
                    "https://github.com/googlefonts/roboto-2"),
                SourceCredit("Google Material Icons", "Back, forward and close icons.",
                    "https://github.com/google/material-design-icons"),
                SourceCredit("ZXing scanner sound", "Scan confirmation sound bundled with ZXing Android Embedded.",
                    "https://github.com/journeyapps/zxing-android-embedded")
            ),
            "Build and test" to listOf(
                SourceCredit("Android Open Source Project", "Android platform and SDK.",
                    "https://source.android.com/"),
                SourceCredit("Android Gradle Plugin", "Android build and packaging tools.",
                    "https://android.googlesource.com/platform/tools/base/"),
                SourceCredit("Gradle", "Build automation and wrapper.",
                    "https://github.com/gradle/gradle"),
                SourceCredit("JUnit 4", "Local and on-device test assertions.",
                    "https://github.com/junit-team/junit4"),
                SourceCredit("Hamcrest", "Matchers used by JUnit.",
                    "https://github.com/hamcrest/JavaHamcrest"),
                SourceCredit("OkHttp", "MockWebServer for real-socket download tests.",
                    "https://github.com/square/okhttp"),
                SourceCredit("Okio", "Byte buffers used by the socket test fixtures.",
                    "https://github.com/square/okio")
            ),
            "Research and verification" to listOf(
                SourceCredit("dji-mic-mo", "BSD-2-Clause reference for DJI microphone receiver controls over USB.",
                    "https://github.com/usokawa/dji-mic-mo"),
                SourceCredit("Gadgetbridge", "Documented Device actions broadcasts from compatible watches.",
                    "https://gadgetbridge.org/internals/automations/intents-gadget/#huami-gadgets-with-a-button"),
                SourceCredit("Osmosis", "DJI Gallery browsing, proxy playback and media import protocol reference. Also supplies test fixtures.",
                    "https://github.com/KonradIT/osmosis"),
                SourceCredit("DJI Osmo GPS Controller Demo", "DJI control protocol reference and test vectors. See its bundled source notice.",
                    "https://github.com/dji-sdk/Osmo-GPS-Controller-Demo"),
                SourceCredit("rhoenschrat/DJI-Remote", "DJI control protocol and experimental wake timing reference.",
                    "https://github.com/rhoenschrat/DJI-Remote"),
                SourceCredit("dimadesu/dji-remote", "DJI BLE framing and livestream research reference.",
                    "https://github.com/dimadesu/dji-remote"),
                SourceCredit("PANDAJSR/OSMO-Remote", "Public DJI protocol research reference. License unconfirmed.",
                    "https://github.com/PANDAJSR/OSMO-Remote"),
                SourceCredit("freemote", "Sony BLE remote protocol reference.",
                    "https://github.com/coral/freemote"),
                SourceCredit("Camera GPS Link", "Reference for Sony RMT-VP2 Bluetooth remote commands.",
                    "https://github.com/ekutner/camera-gps-link"),
                SourceCredit("Sony Camera BLE Remote", "Sony remote button macro reference.",
                    "https://github.com/arsya/sony_camera_ble_remote"),
                SourceCredit("Casio G-Shock Smart Sync", "Early interface and command-handling reference.",
                    "https://github.com/izivkov/CasioGShockSmartSync"),
                SourceCredit("ExifTool", "DJI camera metadata reference.",
                    "https://github.com/exiftool/exiftool"),
                SourceCredit("FFmpeg and FFprobe", "Verify video, audio, colour and export-resume test results.",
                    "https://github.com/FFmpeg/FFmpeg"),
                SourceCredit("libplacebo", "Floating-point LUT sampling reference.",
                    "https://github.com/haasn/libplacebo"),
                SourceCredit("telemetry-parser", "DJI motion metadata research.",
                    "https://github.com/AdrianEddy/telemetry-parser")
            )
        )
    }
}
