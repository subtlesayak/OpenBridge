package app.gripbridge

import android.Manifest
import android.app.*
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.*
import android.hardware.input.InputManager
import android.media.RingtoneManager
import android.net.Uri
import android.provider.OpenableColumns
import android.graphics.Typeface
import android.os.*
import android.view.*
import android.widget.*
import android.util.Log
import app.gripbridge.core.*
import app.gripbridge.ui.UiKit
import app.gripbridge.ui.DeviceConnectionsPanel
import app.gripbridge.ui.CasioSetupPanel
import app.gripbridge.remote.RemoteProfilePanel
import app.gripbridge.sessions.RideSessionService
import app.gripbridge.sessions.RideSessionsPanel
import app.gripbridge.remote.PortableRemoteProfile
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.IntentCompat
import kotlin.concurrent.thread
import app.gripbridge.remote.AndroidGamepadInput
import app.gripbridge.gallery.CameraSessionOwnership
import app.gripbridge.gallery.media.LibraryTransferExport
import app.gripbridge.ui.OpenGripActivity
import app.gripbridge.ui.Appearance
import app.gripbridge.ui.OnboardingActivity
import app.gripbridge.sony.SonyWifiPanel
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.navigation.NavigationBarView


/** Activity renders state and forwards explicit actions; Bluetooth lifetime stays in the service. */
class MainActivity : OpenGripActivity() {
    private lateinit var insta360Status: TextView
    private lateinit var insta360Connect: Button
    private lateinit var insta360Actions: LinearLayout
    private val insta360Permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val missing = app.gripbridge.gallery.net.CameraWifiAccess.missing(this)
        if (missing.isEmpty()) service?.insta360?.connect()
        else app.gripbridge.gallery.net.CameraWifiAccess.showDenied(this, missing)
        render()
    }
    private val sonyWifiPanel = SonyWifiPanel(this) { service }
    private var service: BridgeService? = null
    private var bound = false
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var ui: UiKit
    private val preferences by lazy { getSharedPreferences("interface",MODE_PRIVATE) }
    private var syncing = false
    private var activityResumed = false
    private var cameraderieLaunchRequest: Any? = null
    private val pendingStartupLines = ArrayDeque<String>()
    private var selectedPage = "Bridge"
    private enum class DeviceSection(val label: String) { INPUTS("Inputs"), OUTPUTS("Outputs") }
    private var deviceSection = DeviceSection.INPUTS
    private enum class OutputSetup(val label: String) {
        COMPUTER("Laptop media (Bluetooth HID)"),
        DJI("DJI camera"),
        SONY("Sony Wi-Fi camera"),
        X4("Insta360 X4"),
        OBS("OBS Studio"),
        MICROPHONE("DJI USB microphone"),
    }
    private var outputSetup: OutputSetup? = null
    private lateinit var djiOutput: LinearLayout
    private lateinit var sonyWifiOutput: LinearLayout
    private lateinit var insta360Output: LinearLayout
    private lateinit var secondDjiOutput: View
    private val deviceSections = linkedMapOf<DeviceSection, Pair<MaterialButton, LinearLayout>>()
    private lateinit var deviceConnections: DeviceConnectionsPanel
    private val pages = linkedMapOf<String,View>()
    private val pageBodies = linkedMapOf<String,LinearLayout>()
    private var scrollingOwnershipHint: LinearLayout? = null
    private var cameraModeDialog: AlertDialog? = null
    private var navigation: BottomNavigationView? = null
    private var pageSelector: MaterialButton? = null
    private data class Destination(val id: Int, val label: String, val icon: Int)
    private val destinations = linkedMapOf(
        "Bridge" to Destination(R.id.nav_control, "Devices", R.drawable.ic_control),
        "Buttons" to Destination(R.id.nav_remote, "Remote", R.drawable.ic_remote),
        "Sessions" to Destination(R.id.nav_sessions, "Sessions", R.drawable.ic_sessions),
        "Activity" to Destination(R.id.nav_settings, "Settings", R.drawable.ic_settings),
    )
    private lateinit var bridgeToggle: MaterialButton
    private lateinit var ownershipHint: TextView
    private lateinit var heroTitle: TextView
    private lateinit var heroHint: TextView
    private lateinit var cameraFacts: TextView
    private lateinit var cameraDetails: TextView
    private lateinit var firmwareDetails: TextView
    private lateinit var queryVersions: Button
    private lateinit var feedback: TextView
    private lateinit var sonyInput: LinearLayout
    private var sonyInputRequested = false
    private lateinit var sonyStatus: TextView
    private lateinit var refreshSonyReconnect: Button
    private lateinit var sonyPairingHint: TextView
    private lateinit var sonyPairingCountdown: TextView
    private lateinit var djiStatus: TextView
    private lateinit var authorization: TextView
    private lateinit var savedName: TextView
    private lateinit var cameraHint: TextView
    private lateinit var sleepCamera: Button
    private lateinit var zoomTestStatus: TextView
    private lateinit var zoomTestStart: Button
    private lateinit var zoomTestClose: Button
    private lateinit var zoomOut: Button
    private lateinit var zoomIn: Button
    private lateinit var zoomReset: Button
    private lateinit var reconnect: Button
    private lateinit var chooseCamera: Button
    private lateinit var forgetCamera: Button
    private lateinit var cameraAction: Button
    private lateinit var cycleMode: Button
    private lateinit var cameraMode: Button
    private lateinit var photoMode: Button
    private lateinit var videoMode: Button
    private lateinit var pairRemote: Button
    private lateinit var nameConsent: CompoundButton
    private lateinit var sonyBondRecovery: CompoundButton
    private lateinit var autoConnect: CompoundButton
    private lateinit var extended: CompoundButton
    private lateinit var shutterVideo: CompoundButton
    private lateinit var firm: CompoundButton
    private lateinit var freshPairing: CompoundButton
    private lateinit var setupBody: LinearLayout
    private lateinit var setupToggle: Button
    private var setupExpanded = false
    private var showBridgeSetupHint = false
    private lateinit var bridgeSetupHint: TextView
    private lateinit var restoreName: Button
    private lateinit var lastButton: TextView
    private lateinit var lastCommand: TextView
    private lateinit var details: TextView
    private lateinit var logView: TextView
    private lateinit var remoteProfiles: RemoteProfilePanel
    private lateinit var rideSessions: RideSessionsPanel
    private var gamepadInput: AndroidGamepadInput? = null
    private var observedGamepadRevision: Int? = null
    private val learningGamepad get() = service?.inputIdentificationActive == true

    private fun syncGamepadInput(): AndroidGamepadInput? {
        val current = service
        val revision = current?.gamepadRevision
        if (observedGamepadRevision != revision) {
            if (current == null) gamepadInput?.cutover()
            else gamepadInput?.cutover(current.gamepadCutoverAt)
            observedGamepadRevision = revision
        }
        return gamepadInput
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        syncGamepadInput()?.key(event, learningGamepad) == true || super.dispatchKeyEvent(event)

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
        syncGamepadInput()?.motion(event, learningGamepad) == true || super.dispatchGenericMotionEvent(event)

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        gamepadInput?.focus(hasFocus && activityResumed)
        if (!hasFocus) service?.stopGamepadInput()
    }
    private lateinit var cameraProfileControls: LinearLayout
    private lateinit var sonyRockerControls: View
    private var chooser: AlertDialog? = null
    private var chooserAdapter: ArrayAdapter<String>? = null
    private var chooserHint: TextView? = null
    private var chooserRows = emptyList<String>()
    private val logExport by lazy { SessionLogExport(java.io.File(cacheDir,"session-log-exports")) }
    private var exportToken:String?=null
    private var profileExportBytes: ByteArray? = null
    private val exportProfileFile = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val bytes = profileExportBytes
        profileExportBytes = null
        if (uri != null && bytes != null) {
            thread(name = "OpenGrip-profile-export") {
                val saved = runCatching {
                    requireNotNull(contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                }.isSuccess
                runOnUiThread {
                    if (!isDestroyed) profileFileMessage(if (saved) "Profile exported." else "Couldn’t write the profile file.")
                }
            }
        }
    }
    private val importProfileFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            thread(name = "OpenGrip-profile-import") {
                val document = runCatching {
                    requireNotNull(contentResolver.openInputStream(uri)).use(PortableRemoteProfile::decode)
                }.getOrNull()
                runOnUiThread {
                    if (!isDestroyed) {
                        val profile = document?.let { service?.importRemoteProfile(it) }
                        profileFileMessage(when {
                            document == null -> "Couldn’t read an OpenBridge profile from this file."
                            profile == null -> "Couldn’t save the imported profile. Try again."
                            else -> "${profile.name} imported. Select it in Named profiles when ready."
                        })
                    }
                }
            }
        }
    }
    private val onboarding = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            when (result.data?.getStringExtra(OnboardingActivity.DESTINATION)) {
                OnboardingActivity.CONNECT -> {
                    selectPage("Bridge")
                    showDeviceSection(DeviceSection.INPUTS)
                    showInputConnections()
                }
                OnboardingActivity.IMPORT -> {
                    selectPage("Buttons")
                    openProfileImport()
                }
                OnboardingActivity.EXPLORE -> selectPage("Bridge")
            }
        }
    }

    private val pickMappingNotificationSound =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                val uri = result.data?.let {
                    IntentCompat.getParcelableExtra(it, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
                }
                if (uri != null) {
                    val title = runCatching { RingtoneManager.getRingtone(this, uri)?.getTitle(this) }.getOrNull()
                    saveMappingSound(uri, title ?: "Notification sound")
                }
            }
        }

    private val pickMappingAudioFile =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                val title = runCatching {
                    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }
                }.getOrNull()
                val canKeepAccess = runCatching {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }.isSuccess
                if (canKeepAccess) saveMappingSound(uri, title ?: "Audio file", fromFile = true)
                else profileFileMessage("Couldn’t keep access to this audio file. Choose another sound.")
            }
        }

    private lateinit var mappingSoundChoice: MaterialButton
    private lateinit var appearanceButton: MaterialButton

    private fun saveMappingSound(uri: Uri?, title: String, fromFile: Boolean = false) {
        val previous = preferences.getString(MAPPING_SOUND_URI, null)
        val releasePrevious = preferences.getBoolean(MAPPING_SOUND_FROM_FILE, false) && previous != uri?.toString()
        preferences.edit().putString(MAPPING_SOUND_URI, uri?.toString())
            .putString(MAPPING_SOUND_TITLE, title).putBoolean(MAPPING_SOUND_FROM_FILE, fromFile).apply()
        if (releasePrevious && previous != null) runCatching {
            contentResolver.releasePersistableUriPermission(Uri.parse(previous), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        updateMappingSoundChoice()
    }

    private fun updateMappingSoundChoice() {
        val title = if (preferences.getString(MAPPING_SOUND_URI, null) == DEFAULT_MAPPING_SOUND_URI.toString()) {
            DEFAULT_MAPPING_SOUND_LABEL
        } else preferences.getString(MAPPING_SOUND_TITLE, null) ?: "OpenBridge beep"
        mappingSoundChoice.text = title
        mappingSoundChoice.contentDescription = "Choose mapping confirmation sound. Selected sound is $title"
    }

    private fun chooseMappingSound() {
        val choices = arrayOf("OpenBridge beep", DEFAULT_MAPPING_SOUND_LABEL, "Choose Android notification sound", "Choose audio file")
        MaterialAlertDialogBuilder(this).setTitle("Mapping confirmation sound").setItems(choices) { _, choice ->
            try {
                when (choice) {
                    0 -> saveMappingSound(null, choices[0])
                    1 -> saveMappingSound(DEFAULT_MAPPING_SOUND_URI, DEFAULT_MAPPING_SOUND_LABEL)
                    2 -> {
                        val selected = preferences.getString(MAPPING_SOUND_URI, null)
                            ?.takeUnless { preferences.getBoolean(MAPPING_SOUND_FROM_FILE, false) }
                            ?.let(Uri::parse)
                        pickMappingNotificationSound.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, selected))
                    }
                    3 -> pickMappingAudioFile.launch(arrayOf("audio/*"))
                }
            } catch (_: ActivityNotFoundException) {
                profileFileMessage("Sound picker unavailable.")
            }
        }.setNegativeButton("Cancel", null).show()
    }

    private val exportLibraryTransfer =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) thread(name = "OpenGrip-library-transfer") {
                val saved = runCatching {
                    val bytes = LibraryTransferExport.create(applicationContext)
                    checkNotNull(contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                }.isSuccess
                runOnUiThread {
                    if (!isDestroyed) profileFileMessage(
                        if (saved) "Transfer exported. Choose it in Cameraderie’s Relink OpenGrip library."
                        else "Couldn’t export the transfer. Check storage and try again."
                    )
                }
            }
        }

    private fun openCameraderie() {
        val launch = packageManager.getLaunchIntentForPackage("app.cameraderie")
        if (launch == null) {
            profileFileMessage("Install Cameraderie to open your camera library.")
            return
        }
        val current = service
        if (current == null) {
            profileFileMessage("OpenBridge is still loading. Try again in a moment.")
            return
        }
        current.cameraderieHandoffBlock()?.let {
            profileFileMessage(it)
            return
        }
        val camera = current.dji.controlCamera
        val linkOpenedAt = current.dji.controlLinkOpenedAtNanos
        fun launchCompanion() {
            if (!activityResumed) return
            if (service !== current || current.dji.controlLinkOpenedAtNanos != linkOpenedAt ||
                current.dji.hasOpenGatt || current.dji.scanning) {
                profileFileMessage("The camera connection changed. Try opening Cameraderie again.")
                return
            }
            current.cameraderieHandoffBlock()?.let {
                profileFileMessage(it)
                return
            }
            try {
                startActivity(launch)
            } catch (_: ActivityNotFoundException) {
                profileFileMessage("Cameraderie couldn’t be opened.")
            }
        }
        fun releaseAndOpen() {
            val request = Any()
            cameraderieLaunchRequest = request
            current.releaseCameraForCameraderie { failure ->
                if (cameraderieLaunchRequest === request) {
                    cameraderieLaunchRequest = null
                    if (activityResumed) {
                        if (failure == null) launchCompanion() else profileFileMessage(failure)
                    }
                }
            }
            if (cameraderieLaunchRequest === request) {
                profileFileMessage("Waiting for the camera’s Bluetooth connection to close.")
            }
        }
        if (camera == null) {
            releaseAndOpen()
            return
        }
        MaterialAlertDialogBuilder(this).setTitle("Release camera to Cameraderie?")
            .setMessage("OpenBridge will disconnect from the idle camera and cancel any armed routine. To resume camera control, reconnect from Devices.")
            .setPositiveButton("Release and open") { _, _ ->
                if (service !== current || current.dji.controlLinkOpenedAtNanos != linkOpenedAt ||
                    !current.dji.hasOpenGatt) {
                    profileFileMessage("The camera connection changed. Try opening Cameraderie again.")
                } else releaseAndOpen()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun profileFileMessage(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun showProfileFiles() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Profile files")
            .setMessage("An import creates a new, inactive profile. Open the imported routine to reassign its local destinations. Set up website shortcuts again on this phone.")
            .setNeutralButton("Cancel", null)
            .setNegativeButton("Import") { _, _ -> openProfileImport() }
            .setPositiveButton("Export current") { _, _ ->
                profileExportBytes = service?.exportRemoteProfile()
                if (profileExportBytes == null) {
                    profileFileMessage("Profile unavailable. Try again.")
                } else {
                    try {
                        exportProfileFile.launch("OpenBridge-profile.properties")
                    } catch (_: android.content.ActivityNotFoundException) {
                        profileExportBytes = null
                        profileFileMessage("File picker unavailable.")
                    }
                }
            }.show()
    }

    private fun openProfileImport() {
        try {
            importProfileFile.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            profileFileMessage("File picker unavailable.")
        }
    }
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = (binder as BridgeService.LocalBinder).service
            val s = service!!
            gamepadInput?.cutover()
            observedGamepadRevision = s.gamepadRevision
            s.cnctMainActivityVisible = activityResumed
            if (activityResumed) s.resumeDesktop()
            while(pendingStartupLines.isNotEmpty()) s.log(pendingStartupLines.removeFirst())
            startupLog("Bridge Activity bound active=${s.active} startup_requested=false")
            syncSettingsFromService(s)
            render()
        }
        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            gamepadInput?.cutover()
            updateBridgeHeader()
            heroTitle.text = "Service disconnected"
            heroHint.text = "Reopen OpenBridge to reconnect."
        }
    }
    private fun startupLog(message: String) {
        val line = "$message receipt_elapsed_ms=${SystemClock.elapsedRealtime()}"
        Log.i("GripBridgeStartup",line)
        service?.log(line) ?: run {
            if (pendingStartupLines.size >= 8) pendingStartupLines.removeFirst()
            pendingStartupLines.addLast(line)
        }
    }
    private fun activityIntentAction(value: Intent?) = when(value?.action) {
        null -> "NONE"; Intent.ACTION_MAIN -> "MAIN"; else -> "OTHER"
    }
    private fun syncSettingsFromService(s: BridgeService) {
        val previous = syncing; syncing = true
        try {
            autoConnect.isChecked = s.dji.autoConnectSaved
            sonyBondRecovery.isChecked = s.sonyBondRecovery
            extended.isChecked = s.extendedControls
            shutterVideo.isChecked = s.modeAwareShutter
            firm.isChecked = s.firmZoomPress
            if (!preferences.contains("sony_name") && getSharedPreferences("sony",MODE_PRIVATE).contains("trusted")) {
                // Existing users already explicitly opted in during successful Sony setup.
                preferences.edit().putBoolean("sony_name",true).apply()
            }
            nameConsent.isChecked = preferences.getBoolean("sony_name",false)
        } finally { syncing = previous }
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        startupLog("Bridge Activity event=CREATE saved_state=${state != null} intent_action=${activityIntentAction(intent)} intent_flags=${intent?.flags ?: 0} startup_requested=false")
        ui = UiKit(this)
        selectedPage = state?.getString("page") ?: "Bridge"
        sonyInputRequested = state?.getBoolean("sony_input_requested") ?: false
        val savedDeviceSection = state?.getString("devices_section")
        deviceSection = when (savedDeviceSection) {
            "CAMERA", DeviceSection.OUTPUTS.name -> DeviceSection.OUTPUTS
            else -> DeviceSection.INPUTS
        }
        outputSetup = OutputSetup.entries.firstOrNull { it.name == state?.getString("output_setup") }
            ?: if (savedDeviceSection == "CAMERA") OutputSetup.DJI else null
        exportToken=state?.getString("log_export_token")
        profileExportBytes = state?.getByteArray("profile_export_bytes")
        val root = ui.column().apply { setBackgroundColor(ui.tone.background) }
        root.setOnApplyWindowInsetsListener { view,insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(bars.left,bars.top,bars.right,bars.bottom); WindowInsets.CONSUMED
        }
        val configuration = resources.configuration
        val usePageMenu = configuration.screenWidthDp < 270 * configuration.fontScale
        val compact = configuration.screenHeightDp < 480 ||
            (configuration.fontScale >= 1.3f && (configuration.screenHeightDp < 650 || configuration.screenWidthDp < 360))
        val controls = if(compact) ui.column().also { scrollingOwnershipHint = it } else root
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(if(compact) 16 else 24),ui.dp(if(compact) 4 else 8),ui.dp(if(compact) 16 else 24),ui.dp(4))
        }
        val showHeaderTitle = !compact && !usePageMenu
        val leading = if (showHeaderTitle) ui.text("OpenBridge", UiKit.Type.section, bold = true).apply {
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        } else View(this)
        header.addView(leading,LinearLayout.LayoutParams(0,if(showHeaderTitle) -2 else 0,1f))
        showBridgeSetupHint = state?.getBoolean("bridge_setup_hint") ?: false
        bridgeToggle = ui.action("Start bridge") {
            if(service?.active==true) { service?.stopBridge();render() } else beginBridge()
        }.apply {
            id=R.id.btn_bridge_toggle
            isCheckable=true
            setToggleCheckedStateOnClick(false)
            setPaddingRelative(ui.dp(12),ui.dp(6),ui.dp(12),ui.dp(6))
            minHeight=ui.dp(48)
        }
        header.addView(bridgeToggle,LinearLayout.LayoutParams(-2,-2))
        root.addView(header)
        bridgeSetupHint = ui.text("", UiKit.Type.small).apply {
            setPaddingRelative(ui.dp(24), ui.dp(4), ui.dp(24), ui.dp(8))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        root.addView(bridgeSetupHint)
        returnToInputTest = ui.action("Button test active · return to test") { openInputTest() }.apply {
            visibility = View.GONE
        }
        root.addView(returnToInputTest, LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = ui.dp(16)
            marginEnd = ui.dp(16)
            bottomMargin = ui.dp(4)
        })
        ownershipHint = ui.text("",UiKit.Type.small).apply {
            setPadding(ui.dp(24),ui.dp(8),ui.dp(24),ui.dp(8))
            setBackgroundColor(ui.tone.container)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        controls.addView(ownershipHint)
        val content = FrameLayout(this)
        root.addView(content,LinearLayout.LayoutParams(-1,0,1f))
        fun addPage(name: String, build: (LinearLayout) -> Unit) {
            val (scroll, body) = ui.page()
            pages[name] = scroll
            pageBodies[name] = body
            build(body)
            content.addView(scroll,FrameLayout.LayoutParams(-1,-1))
        }
        addPage("Bridge", ::buildDevices)
        addPage("Buttons", ::buildButtons)
        addPage("Sessions") { rideSessions = RideSessionsPanel(this, ui, it, state) { service } }
        addPage("Activity", ::buildActivity)
        addNavigation(root, usePageMenu)
        setContentView(root)
        gamepadInput = AndroidGamepadInput(
            getSystemService(InputManager::class.java),
            button = { device, button, eventUptimeMs ->
                if (learningGamepad || !remoteProfiles.gamepadDryRun)
                    service?.acceptGamepad(device, button, remoteProfiles.gamepadDryRun, eventUptimeMs)
            },
            intercept = { button ->
                learningGamepad || (!remoteProfiles.gamepadDryRun && service?.active == true &&
                    service?.gamepadAction(button) != PadAction.UNASSIGNED)
            },
            observe = { service?.observeGamepad(it) },
            disconnected = { service?.stopGamepadInput() },
        ).also { it.register(handler) }
        selectPage(selectedPage)
        setSetupExpanded(state?.getBoolean("setup") ?: false)
        showBridgeSetupIfRequested(intent)
        bound = bindService(Intent(this,BridgeService::class.java),connection,BIND_AUTO_CREATE)
        if (state == null && intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER) &&
            !preferences.getBoolean(OnboardingActivity.COMPLETE, false)) {
            val installed = packageManager.getPackageInfo(packageName, 0)
            if (installed.firstInstallTime == installed.lastUpdateTime) openOnboarding()
        }
    }

    private fun openOnboarding() {
        onboarding.launch(Intent(this, OnboardingActivity::class.java))
    }

    private fun addNavigation(root: LinearLayout, usePageMenu: Boolean) {
        if (usePageMenu) {
            val selector = ui.action("") { pageSelector?.let(::showPageMenu) }.apply {
                id = R.id.main_page_selector
                minHeight = ui.dp(48)
            }
            pageSelector = selector
            root.addView(selector, LinearLayout.LayoutParams(-1, -2).apply {
                marginStart = ui.dp(16)
                marginEnd = ui.dp(16)
                topMargin = ui.dp(4)
                bottomMargin = ui.dp(4)
            })
            return
        }

        val bar = BottomNavigationView(this).apply {
            id = R.id.main_navigation
            labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED
            isItemHorizontalTranslationEnabled = false
            for (destination in destinations.values) {
                menu.add(0, destination.id, Menu.NONE, destination.label).setIcon(destination.icon)
            }
            setOnItemSelectedListener { selectDestination(it.itemId, updateNavigation = false) }
        }
        navigation = bar
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))
    }

    private fun showPageMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            for ((page, destination) in destinations) {
                menu.add(0, destination.id, Menu.NONE, destination.label).apply {
                    isCheckable = true
                    isChecked = page == selectedPage
                }
            }
            menu.setGroupCheckable(0, true, true)
            setOnMenuItemClickListener { selectDestination(it.itemId) }
            show()
        }
    }

    private fun selectDestination(id: Int, updateNavigation: Boolean = true): Boolean {
        val page = destinations.entries.firstOrNull { it.value.id == id }?.key ?: return false
        selectPage(page, updateNavigation)
        return true
    }
    private lateinit var casioSetup: CasioSetupPanel

    private fun showCasioSetup() {
        service?.let(casioSetup::show)
    }

    private fun buildDevices(body: LinearLayout) {
        casioSetup = CasioSetupPanel(this, ui, ::beginBridge,
            chooseWatch = { remoteProfiles.pickWatch() },
            assignWatchButton = { remoteProfiles.assignIdentifiedControl(it) },
            describeAssignment = { remoteProfiles.identifiedAssignment(it) })
        ui.heading(body, "Devices", "Connect and manage your inputs and outputs.")
        val configuration = resources.configuration
        val stacked = configuration.screenWidthDp < 200 * configuration.fontScale
        val selector = LinearLayout(this).apply {
            orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        }
        ui.add(body, selector, 8)
        for (section in DeviceSection.entries) {
            val button = ui.action(section.label) { showDeviceSection(section) }.apply {
                isCheckable = true
                setToggleCheckedStateOnClick(false)
                setPaddingRelative(ui.dp(4), ui.dp(8), ui.dp(4), ui.dp(8))
            }
            if (stacked) ui.add(selector, button, if (section == DeviceSection.INPUTS) 0 else 6)
            else selector.addView(button, LinearLayout.LayoutParams(0, -1, 1f).apply {
                if (section != DeviceSection.INPUTS) marginStart = ui.dp(6)
            })
            val content = ui.column()
            ui.add(body, content, 12)
            deviceSections[section] = button to content
        }
        val inputs = deviceSections.getValue(DeviceSection.INPUTS).second
        ui.add(inputs, ui.action("Choose a device", primary = true, onClick = ::showInputConnections))
        val outputs = deviceSections.getValue(DeviceSection.OUTPUTS).second
        ui.add(outputs, ui.action("Add output", primary = true, onClick = ::showOutputSetup))
        buildCameraOutputs(outputs)
        deviceConnections = DeviceConnectionsPanel(this, ui, inputs, outputs,
            bridge = { service },
            pairedControls = { remoteProfiles.showPairedControls() },
            setupWatch = ::showCasioSetup,
            buildSonyInput = ::buildSonyInput,
            configureController = { keyboard ->
                selectPage("Buttons")
                remoteProfiles.openControllerAssignments(keyboard)
            },
            chooseComputer = { remoteProfiles.pickComputer() },
            choosePlayer = { remoteProfiles.pickMediaApp() },
            startBridge = ::beginBridge,
            testGadgetbridge = ::startGadgetbridgeTest)
        outputSetup?.let(::prioritizeOutputSetup)
        showDeviceSection(deviceSection)
    }

    private fun showDeviceSection(section: DeviceSection) {
        if (section != deviceSection) {
            sonyInputRequested = false
            outputSetup = null
        }
        deviceSection = section
        for ((key, views) in deviceSections) {
            views.first.isChecked = key == section
            views.second.visibility = if (key == section) View.VISIBLE else View.GONE
        }
        (pages["Bridge"] as? ScrollView)?.scrollTo(0, 0)
    }

    private fun showInputConnections() {
        val inputs = listOf(
            "Casio watch" to ::showCasioSetup,
            "Gadgetbridge watch" to { deviceConnections.configureGadgetbridge() },
            "Gamepad or keyboard" to { deviceConnections.connectGamepadOrKeyboard() },
            "Laptop media (Bluetooth HID)" to {
                selectPage("Buttons")
                remoteProfiles.showLaptopControls()
            },
            "Sony grip or remote" to ::showSonyPairing,
            "Use phone buttons" to { selectPage("Buttons") },
        )
        MaterialAlertDialogBuilder(this).setTitle("What device do you have?")
            .setItems(inputs.map { it.first }.toTypedArray()) { _, index -> inputs[index].second() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun openInputTest() {
        selectPage("Activity")
        (pages["Activity"] as? ScrollView)?.scrollTo(0, 0)
    }

    private fun startGadgetbridgeTest() {
        val current = service ?: return
        openInputTest()
        if (!current.inputIdentificationActive && !current.startInputIdentification()) {
            Toast.makeText(this, current.remoteFeedback, Toast.LENGTH_LONG).show()
        }
        renderInputIdentification(current)
    }

    private lateinit var returnToInputTest: Button
    private lateinit var identifyButton: Button
    private lateinit var identifyPhoneButton: Button
    private lateinit var identifiedInputStatus: TextView
    private lateinit var identifiedWatchStatus: TextView
    private lateinit var identifiedGadgetbridgeStatus: TextView
    private lateinit var identifiedAssignmentStatus: TextView
    private lateinit var assignIdentifiedInput: Button

    private fun buildInputIdentification(settings: LinearLayout) {
        val card = ui.card(settings, "Test a button")
        ui.add(card, ui.text("Start listening, then press the button you want to assign. Mapped actions stay paused until you stop listening or stop the bridge. Start the bridge to listen to a grip or watch.",
            secondary = true))
        identifyButton = ui.action("Start listening") {
            val current = service ?: return@action
            if (current.inputIdentificationActive) current.stopInputIdentification()
            else if (!current.startInputIdentification()) {
                Toast.makeText(this, current.remoteFeedback, Toast.LENGTH_LONG).show()
            }
            renderInputIdentification(current)
        }
        ui.add(card, identifyButton, 8)
        identifyPhoneButton = ui.action("Test a phone button") {
            val current = service ?: return@action
            if (!current.inputIdentificationActive) return@action
            val buttons = PadButton.phoneButtons
            MaterialAlertDialogBuilder(this).setTitle("Which phone button?")
                .setItems(buttons.map { it.label }.toTypedArray()) { _, index ->
                    if (service === current && current.inputIdentificationActive) {
                        current.pressPhoneButton(buttons[index])
                        renderInputIdentification(current)
                    }
                }.setNegativeButton("Cancel", null).show()
        }.apply { visibility = View.GONE }
        ui.add(card, identifyPhoneButton, 8)
        identifiedWatchStatus = ui.text("", UiKit.Type.small, secondary = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        ui.add(card, identifiedWatchStatus, 8)
        identifiedGadgetbridgeStatus = ui.text("", UiKit.Type.small, secondary = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        ui.add(card, identifiedGadgetbridgeStatus, 8)
        identifiedInputStatus = ui.text("Waiting to listen", UiKit.Type.small, secondary = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        assignIdentifiedInput = ui.action("Assign button") {
            val control = service?.identifiedControl ?: return@action
            remoteProfiles.assignIdentifiedControl(control)
        }.apply { visibility = View.GONE }
        identifiedAssignmentStatus = ui.text("", UiKit.Type.small, secondary = true)
        ui.add(card, identifiedAssignmentStatus, 8)
        ui.add(card, assignIdentifiedInput, 8)
        ui.add(card, identifiedInputStatus, 8)
    }

    private fun renderInputIdentification(current: BridgeService) {
        val listening = current.inputIdentificationActive
        identifyButton.update(if (listening) "Stop listening" else "Start listening")
        identifyPhoneButton.visibility = if (listening) View.VISIBLE else View.GONE
        val watchStatus = if (listening && current.casioWatchAddress != null) "Casio · ${current.casioListenerState}" else ""
        identifiedWatchStatus.update(watchStatus)
        identifiedWatchStatus.visibility = if (watchStatus.isEmpty()) View.GONE else View.VISIBLE
        val gadgetbridgeStatus = if (listening && current.gadgetbridgeEnabled) {
            when {
                !current.active -> "Gadgetbridge · Start the bridge"
                !current.gadgetbridgeListening -> "Gadgetbridge · Open a compatible Gadgetbridge app"
                else -> "Gadgetbridge · Try a gesture with Send broadcast enabled"
            }
        } else ""
        identifiedGadgetbridgeStatus.update(gadgetbridgeStatus)
        identifiedGadgetbridgeStatus.visibility = if (gadgetbridgeStatus.isEmpty()) View.GONE else View.VISIBLE
        val events = current.inputIdentificationFeedback
        val control = current.identifiedControl
        assignIdentifiedInput.visibility = if (control == null) View.GONE else View.VISIBLE
        identifiedAssignmentStatus.visibility = assignIdentifiedInput.visibility
        if (control != null) {
            assignIdentifiedInput.update("Assign ${control.label}")
            identifiedAssignmentStatus.update(remoteProfiles.identifiedAssignment(control))
        }
        identifiedInputStatus.update(if (listening) {
            if (events.isEmpty()) "Listening · mapped actions paused" else events
        } else if (events.isEmpty()) "Waiting to listen" else "Stopped\n$events")
    }

    private fun showOutputSetup() {
        MaterialAlertDialogBuilder(this).setTitle("Add output")
            .setItems(OutputSetup.entries.map { it.label }.toTypedArray()) { _, index ->
                val selected = OutputSetup.entries[index]
                outputSetup = selected
                prioritizeOutputSetup(selected)
                render()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun prioritizeOutputSetup(selected: OutputSetup) {
        val panel = when (selected) {
            OutputSetup.DJI -> djiOutput
            OutputSetup.SONY -> sonyWifiOutput
            OutputSetup.X4 -> insta360Output
            OutputSetup.COMPUTER -> deviceConnections.computerSetupView
            OutputSetup.OBS -> deviceConnections.obsSetupView
            OutputSetup.MICROPHONE -> deviceConnections.microphoneSetupView
        }
        val outputs = deviceSections.getValue(DeviceSection.OUTPUTS).second
        if (outputs.indexOfChild(panel) > 1) {
            val params = panel.layoutParams
            outputs.removeView(panel)
            outputs.addView(panel, 1, params)
        }
    }

    private fun buildCameraOutputs(outputs: LinearLayout) {
        djiOutput = ui.column().apply { visibility = View.GONE }
        sonyWifiOutput = ui.column().apply { visibility = View.GONE }
        insta360Output = ui.column().apply { visibility = View.GONE }
        ui.add(outputs, djiOutput)
        ui.add(outputs, sonyWifiOutput)
        ui.add(outputs, insta360Output)
        buildCamera(djiOutput)
    }

    private fun buildCamera(body: LinearLayout) {
        val camera = ui.card(body,"DJI camera")
        savedName = ui.text("No camera selected",bold=true); ui.add(camera,savedName)
        djiStatus = ui.statusRow(camera,"Bluetooth link")
        authorization = ui.statusRow(camera,"Camera access")
        cameraHint = ui.text("Choose a camera once. It is saved after authorization.",UiKit.Type.small,secondary=true)
        ui.add(camera,cameraHint,8)
        reconnect = ui.action("Reconnect camera") { service?.reconnectSavedCamera() }
        chooseCamera = ui.action("Choose camera") { showSavedCameraPicker() }
        ui.row(camera,reconnect,chooseCamera)
        ui.add(camera, ui.action("Open Cameraderie") { openCameraderie() }, 8)

        autoConnect = ui.toggle("Connect when bridge starts") { enabled -> if(!syncing) service?.dji?.autoConnectSaved = enabled }
        ui.add(camera,autoConnect,12)

        val hero = ui.card(body,prominent=true)

        heroTitle = ui.text("Start the bridge",UiKit.Type.display,bold=true).apply {
            isAccessibilityHeading = true; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        ui.add(hero,heroTitle)
        heroHint = ui.text("Your saved camera reconnects when the bridge starts.",secondary=true)
        ui.add(hero,heroHint,8)
        cameraFacts = ui.text("",UiKit.Type.small,secondary=true).apply { fontFeatureSettings = "tnum" }
        ui.add(hero,cameraFacts,12)
        cameraAction = ui.action("Start recording",primary=true) {
            val s = service ?: return@action
            s.captureInCurrentMode()
        }
        cameraAction.id = R.id.btn_camera_action
        cameraAction.minimumHeight = ui.dp(80)
        cameraAction.textSize = 22f
        ui.add(hero,cameraAction,16)
        val modes=ui.column().apply { setPadding(ui.dp(24),0,ui.dp(24),ui.dp(16)) }
        cycleMode = ui.action("Cycle camera mode") { service?.nextMode() }
        photoMode = ui.action("Select Photo mode") { cameraModeDialog?.dismiss();service?.selectPhotoMode() }
        videoMode = ui.action("Select Video mode") { cameraModeDialog?.dismiss();service?.selectVideoMode() }
        ui.row(modes,photoMode,videoMode)
        ui.add(modes,cycleMode,8)
        cameraMode=ui.action("Camera mode") {
            cameraModeDialog=MaterialAlertDialogBuilder(this).setTitle("Camera mode")
                .setView(ScrollView(this).apply { addView(modes) }).setNegativeButton("Close",null)
                .create().apply { setOnDismissListener {
                    (modes.parent as? ViewGroup)?.removeView(modes)
                    cameraModeDialog=null
                } }
            cameraModeDialog?.show()
        }
        ui.add(hero,cameraMode,12)
        feedback = ui.text("",UiKit.Type.small,secondary=true).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        ui.add(hero,feedback,12)
        val facts = ui.card(body,"Camera details")
        cameraDetails = ui.text("Wait for fresh camera status",UiKit.Type.small,secondary=true).apply { setTextIsSelectable(true) }
        ui.add(facts,cameraDetails)
        val extra = ui.card(body, "Second camera")
        secondDjiOutput = extra.parent as View
        secondDjiOutput.visibility = View.GONE
        secondaryCameraStatus = ui.text("Save another camera to connect it here.", secondary = true)
        ui.add(extra, secondaryCameraStatus)
        secondaryCameraButton = ui.action("Connect second camera") {
            val current = service ?: return@action
            if (current.secondaryCamera?.hasOpenGatt == true) {
                current.disconnectSecondaryCamera()?.let(::profileFileMessage)
                render()
            } else showSecondaryCameraPicker(current)
        }
        ui.add(extra, secondaryCameraButton, 8)
        sonyWifiPanel.build(ui, sonyWifiOutput)
        val insta = ui.card(insta360Output, "Insta360 X4")
        insta360Status = ui.text("", secondary = true)
        ui.add(insta, insta360Status)
        insta360Connect = ui.action("Check X4 connection") {
            val current = service ?: return@action
            val missing = app.gripbridge.gallery.net.CameraWifiAccess.missing(this)
            when {
                current.insta360.key != null -> current.insta360.disconnect()
                missing.isEmpty() -> current.insta360.connect()
                else -> {
                    val request = if (android.Manifest.permission.ACCESS_FINE_LOCATION in missing)
                        listOf(android.Manifest.permission.ACCESS_COARSE_LOCATION) + missing else missing
                    insta360Permissions.launch(request.toTypedArray())
                }
            }
            render()
        }
        ui.add(insta, insta360Connect, 8)
        insta360Actions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val instaModeButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        ShootingMode.entries.forEach { mode ->
            instaModeButtons.addView(ui.action("X4 ${mode.label} mode") { service?.selectInsta360Mode(mode) },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        ui.add(insta360Actions, instaModeButtons)
        ui.add(insta360Actions, ui.action("Take X4 photo") { service?.captureInsta360(true, false) })
        ui.add(insta360Actions, ui.action("Start X4 recording") { service?.captureInsta360(false, true) })
        ui.add(insta360Actions, ui.action("Stop X4 recording") { service?.captureInsta360(false, false) })
        ui.add(insta, insta360Actions, 8)
    }

    private lateinit var secondaryCameraStatus: TextView
    private lateinit var secondaryCameraButton: Button

    private fun showSecondaryCameraPicker(current: BridgeService) {
        val choices = current.availableSecondaryCameras
        if (choices.isEmpty()) return
        val labels = choices.map { camera ->
            if (current.dji.savedCameras.count { it.name == camera.name } > 1)
                "${camera.name} · ${camera.address.takeLast(5)}" else camera.name
        }
        MaterialAlertDialogBuilder(this).setTitle("Connect second camera")
            .setItems(labels.toTypedArray()) { _, index ->
                current.connectSecondaryCamera(choices[index].address)?.let(::profileFileMessage)
                render()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun buildSonyInput(body: LinearLayout) {
        sonyInput = ui.column().apply { visibility = View.GONE }
        ui.add(body, sonyInput)
        val devices = ui.card(sonyInput,"Sony Bluetooth remote")
        sonyStatus = ui.statusRow(devices,"Bluetooth link").apply { id = R.id.tv_sony_status; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        pairRemote = ui.action("Pair remote") { showSonyPairing() }.apply { id = R.id.btn_pair_sony }
        ui.add(devices,pairRemote,16)
        refreshSonyReconnect = ui.action("Refresh grip connection") { service?.refreshSonyReconnect() }
        ui.add(devices,refreshSonyReconnect,8)
        sonyPairingHint = ui.text("",UiKit.Type.small,secondary=true).apply { id = R.id.tv_sony_guidance; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        ui.add(devices,sonyPairingHint,8)
        // Keep the ticking text outside the polite region. Only the stable
        // guidance changes at open, the 30-second milestone and completion.
        sonyPairingCountdown = ui.text("",UiKit.Type.small,secondary=true).apply {
            id = R.id.tv_sony_pairing_countdown
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
            fontFeatureSettings = "tnum"
        }
        ui.add(devices,sonyPairingCountdown,4)
    }

    private fun buildButtons(body: LinearLayout) {
        ui.heading(body,"Your remote","See what each connected input does in this profile.")
        remoteProfiles = RemoteProfilePanel(this, ui, body, preferences, ::showProfileFiles) { service }
        cameraProfileControls = ui.column()
        ui.add(body,cameraProfileControls)
        cameraProfileControls.visibility = View.GONE
        val cameraOptions = ui.card(cameraProfileControls,"Sony grip camera controls")
        extended = ui.toggle("Use C1 and shutter controls") { enabled -> if(!syncing) service?.enableExtendedControls(enabled) }
        ui.add(cameraOptions,extended)
        shutterVideo = ui.toggle("Full shutter follows camera mode") { enabled -> if(!syncing) service?.enableModeAwareShutter(enabled) }
        ui.add(cameraOptions,shutterVideo,8)
        ui.add(cameraOptions,ui.text("Mode-aware capture applies when Full shutter is assigned to Take photo. An assigned half-shutter action runs on release. A full press skips the half-shutter action.",UiKit.Type.small,secondary=true),8)
        val rocker = ui.card(body,"Sony grip rocker")
        sonyRockerControls = rocker
        rocker.visibility = View.GONE
        firm = ui.toggle("Require a firm rocker press") { enabled -> if(!syncing) service?.requireFirmZoomPress(enabled) }
        ui.add(rocker,firm)
        ui.add(rocker,ui.text("Press the upper end (T) or lower end (W) to run its assigned action.",UiKit.Type.small,secondary=true),4)
    }

    private fun buildActivity(body: LinearLayout) {
        ui.heading(body,"Settings & activity","Connection options, camera information and local diagnostics.")
        buildInputIdentification(body)
        val appearanceAndTour = ui.card(body)
        appearanceButton = ui.action("Appearance · ${Appearance.current(this).label}") {
            Appearance.choose(this) { selected -> appearanceButton.text = "Appearance · ${selected.label}" }
        }
        ui.add(appearanceAndTour, appearanceButton)
        ui.add(appearanceAndTour, ui.action("Replay setup tour", onClick = ::openOnboarding), 8)
        val mappingSound = ui.card(body)
        ui.add(mappingSound, ui.toggle("Vibrate for mapped actions") { enabled ->
            preferences.edit().putBoolean("mapping_vibration", enabled).apply()
        }.apply { isChecked = preferences.getBoolean("mapping_vibration", false) })
        ui.add(mappingSound, ui.text("One pulse for delivery, two for a failed phone action.",
            UiKit.Type.small, secondary = true), 4)
        ui.add(mappingSound, ui.toggle("Mapping confirmation sound") { enabled ->
            preferences.edit().putBoolean(MAPPING_SOUND_ENABLED, enabled).apply()
        }.apply { isChecked = preferences.getBoolean(MAPPING_SOUND_ENABLED, false) })
        ui.add(mappingSound, ui.text("Plays a brief sound when OpenBridge successfully runs or sends a mapped action.",
            UiKit.Type.small, secondary = true), 4)
        mappingSoundChoice = ui.action("Choose mapping confirmation sound", onClick = ::chooseMappingSound)
        updateMappingSoundChoice()
        ui.add(mappingSound, mappingSoundChoice, 8)
        val media = ui.card(body, "Cameraderie")
        ui.add(media, ui.action("Open Cameraderie") { openCameraderie() })
        ui.add(media, ui.action("Export transfer for Cameraderie") {
            try {
                exportLibraryTransfer.launch("OpenBridge-library-transfer.json")
            } catch (_: ActivityNotFoundException) {
                profileFileMessage("File picker unavailable.")
            }
        }, 8)
        ui.add(media, ui.text("Relink verified imports and restore pending downloads in Cameraderie.", secondary = true), 8)
        val settings = ui.card(body)
        setupToggle = ui.action("Show connection settings") { setSetupExpanded(!setupExpanded) }
        ui.add(settings,setupToggle)
        ui.add(settings,ui.action("Remote output settings") { remoteProfiles.showOutputs() },8)
        setupBody = ui.column(); ui.add(settings,setupBody,12)
        ui.row(setupBody,ui.action("Allow Bluetooth access") { requestBluetoothPermissions() },
            ui.action("Enable Bluetooth") { enableBluetooth() })
        nameConsent = ui.toggle("Use Sony-compatible name") { checked -> if(!syncing) preferences.edit().putBoolean("sony_name",checked).apply() }
        ui.add(setupBody,nameConsent,16)
        ui.add(setupBody,ui.text("Uses ILCE-6400 while the bridge runs. If the previous name is not restored after stopping, allow Bluetooth access, enable Bluetooth, then select Restore phone Bluetooth name.",UiKit.Type.small,secondary=true),4)
        restoreName = ui.action("Restore phone Bluetooth name") { service?.restoreName() }
        ui.add(setupBody,restoreName,12)
        sonyBondRecovery = ui.toggle("Try Sony bond recovery") { enabled -> if(!syncing) service?.setSonyBondRecovery(enabled) }
        sonyBondRecovery.isEnabled = Build.VERSION.SDK_INT >= 33
        ui.add(setupBody,sonyBondRecovery,16)
        ui.add(setupBody,ui.text("Experimental recovery for repeated Sony pairing prompts. Only runs after you start pairing. Confirm Android's pairing prompt when shown.",UiKit.Type.small,secondary=true),4)
        freshPairing = ui.toggle("Confirm camera pairing again") { }
        ui.add(setupBody,freshPairing,12)
        ui.add(setupBody,ui.text("Use this only when choosing a camera that needs fresh authorization.",UiKit.Type.small,secondary=true),4)
        forgetCamera = ui.action("Forget saved camera") { service?.forgetSavedCamera(); render() }
        ui.add(setupBody,forgetCamera,16)
        ui.add(setupBody,ui.text("Removes the shortcut. Camera pairing is kept.",UiKit.Type.small,secondary=true),4)
        val recent = ui.card(body,"Latest activity")
        ui.add(recent,ui.text("Remote input",UiKit.Type.small,secondary=true))
        lastButton = ui.text("No incoming button"); ui.add(recent,lastButton,8)
        ui.add(recent,ui.text("Camera response",UiKit.Type.small,secondary=true),20)
        lastCommand = ui.text("No command"); ui.add(recent,lastCommand,8)
        val information = ui.card(body,"Camera information")
        firmwareDetails = ui.text("Read camera versions while the camera is awake",UiKit.Type.small,secondary=true).apply { setTextIsSelectable(true) }
        ui.add(information,firmwareDetails)
        queryVersions = ui.action("Read camera versions") { service?.queryFirmware() }
        ui.add(information,queryVersions,12)
        ui.add(information,ui.text("Bluetooth controls are available for Action 4, Action 5 Pro, Action 6 and Osmo 360. Action 6 has been tested here.",UiKit.Type.small,secondary=true),8)
        val zoom = ui.card(body,"Experimental camera zoom")
        ui.add(zoom,ui.text("Action 6 only, in idle Video mode. This phone-only test pauses remote, record, mode and sleep controls, then reconnects them when you close it. Zoom is limited to 1.0–2.0× and requires live camera confirmation. Camera support is unverified.",UiKit.Type.small,secondary=true))
        zoomTestStatus = ui.text("Experimental zoom has not been tested on this camera",UiKit.Type.small,secondary=true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        ui.add(zoom,zoomTestStatus,8)
        zoomTestStart = ui.action("Start zoom test") { service?.startZoomTest() }
        zoomTestClose = ui.action("Close zoom test") { service?.closeZoomTest() }
        ui.row(zoom,zoomTestStart,zoomTestClose)
        zoomOut = ui.action("Zoom out 0.1×") { service?.stepZoom(-10) }
        zoomIn = ui.action("Zoom in 0.1×") { service?.stepZoom(10) }
        ui.row(zoom,zoomOut,zoomIn)
        zoomReset = ui.action("Reset zoom to 1.0×") { service?.resetZoom() }
        ui.add(zoom,zoomReset,8)
        val experiment = ui.card(body,"Camera power")
        sleepCamera = ui.action("Put camera to sleep") {
            MaterialAlertDialogBuilder(this).setTitle("Put camera to sleep?")
                .setMessage("Camera traffic will pause. Use the camera’s power button to wake it, then select Reconnect camera.")
                .setPositiveButton("Sleep camera") { _,_ -> service?.sleepCamera() }.setNegativeButton("Cancel",null).show()
        }
        ui.add(experiment,sleepCamera)
        ui.add(experiment,ui.text("Sleep is allowed only while the camera is idle.",UiKit.Type.small,secondary=true),8)
        val diagnostic = ui.card(body,"Diagnostics")
        details = ui.text("",UiKit.Type.small,secondary=true).apply { setTextIsSelectable(true) }
        ui.add(diagnostic,details)
        val export = ui.action("Save session log") {
            try {
                logExport.discard(exportToken)
                exportToken=logExport.prepare(service?.logs ?: "No session log")
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/plain").putExtra(Intent.EXTRA_TITLE,"gripbridge-session.txt"),20)
            } catch(_:Exception) {
                logExport.discard(exportToken);exportToken=null
                Toast.makeText(this,"Could not prepare the session log. Free phone storage and retry.",Toast.LENGTH_LONG).show()
            }
        }
        ui.add(diagnostic,export,16)
        ui.add(diagnostic,ui.text("Bluetooth addresses and pairing codes are redacted. Choose where to save the log.",UiKit.Type.small,secondary=true),8)
        val refreshStatus=ui.action("Refresh camera status") { service?.resync() }
        val toggle = ui.action("Show protocol log") { }
        logView = ui.text("Waiting for activity",12f).apply {
            typeface = Typeface.MONOSPACE; setTextIsSelectable(true); visibility = View.GONE
        }
        toggle.setOnClickListener {
            val show = logView.visibility != View.VISIBLE
            logView.visibility = if(show) View.VISIBLE else View.GONE
            toggle.text = if(show) "Hide protocol log" else "Show protocol log"
            toggle.stateDescription = if(show) "Expanded" else "Collapsed"
        }
        ui.row(diagnostic,refreshStatus,toggle); ui.add(diagnostic,logView,16)
        val about = ui.card(body)
        ui.add(about,ui.action("About OpenBridge") { startActivity(Intent(this,app.gripbridge.ui.AboutActivity::class.java)) })
    }
    private fun setSetupExpanded(expanded: Boolean) {
        setupExpanded = expanded
        setupBody.visibility = if(expanded) View.VISIBLE else View.GONE
        setupToggle.text = if(expanded) "Hide connection settings" else "Show connection settings"
        setupToggle.stateDescription = if(expanded) "Expanded" else "Collapsed"
    }
    private fun selectPage(name: String, updateNavigation: Boolean = true) {
        if (selectedPage == "Bridge" && name in pages && name != "Bridge") {
            sonyInputRequested = false
            outputSetup = null
        }
        selectedPage = if(name in pages) name else "Bridge"
        if (selectedPage != "Buttons" && ::remoteProfiles.isInitialized) remoteProfiles.stopLearning()
        updateBridgeHeader()
        pages.forEach { (key,view) -> view.visibility = if(key == selectedPage) View.VISIBLE else View.GONE }
        scrollingOwnershipHint?.let { controls ->
            val body = pageBodies.getValue(selectedPage)
            if(controls.parent !== body) {
                (controls.parent as? LinearLayout)?.removeView(controls)
                body.addView(controls,0,LinearLayout.LayoutParams(-1,-2))
            }
        }
        destinations[selectedPage]?.let { destination ->
            pageSelector?.text = getString(R.string.main_page_selector, destination.label)
            navigation?.let { bar ->
                if (updateNavigation && bar.selectedItemId != destination.id) bar.selectedItemId = destination.id
            }
        }
        pages[selectedPage]?.accessibilityPaneTitle = when(selectedPage) { "Bridge" -> "Devices"; "Buttons" -> "Your remote"; "Sessions" -> "Sessions"; else -> "Settings and activity" }
    }
    private fun updateBridgeHeader() {
        val current=service
        val active=current?.active==true
        val state=if(active)"Bridge on" else "Bridge off"
        val action=if(active)"Stop bridge" else "Start bridge"
        if(bridgeToggle.text.toString()!=action || bridgeToggle.icon==null) {
            bridgeToggle.text=action
            bridgeToggle.setIconResource(if(active)R.drawable.ic_stop else R.drawable.ic_play)
        }
        val enabled=current!=null && (active || !current.galleryOnly)
        if(bridgeToggle.isChecked!=active) {
            bridgeToggle.isEnabled=true
            bridgeToggle.isChecked=active
        }
        bridgeToggle.isEnabled=enabled
        if (bridgeToggle.stateDescription != state) bridgeToggle.stateDescription = state
        if (active) showBridgeSetupHint = false
        val hint = when {
            !showBridgeSetupHint || current == null || !enabled -> ""
            !current.hasPermissions() -> "Allow Nearby devices access in Android Settings, then tap Start bridge."
            !current.bluetoothEnabled -> "Turn on Bluetooth, then tap Start bridge."
            else -> "Bluetooth is ready. Tap Start bridge to continue."
        }
        bridgeSetupHint.update(hint)
        bridgeSetupHint.visibility = if (hint.isEmpty()) View.GONE else View.VISIBLE
        returnToInputTest.visibility =
            if (current?.inputIdentificationActive == true && selectedPage != "Activity") View.VISIBLE else View.GONE
    }
    private fun requestBluetoothPermissions() {
        val required = PermissionPolicy.required(Build.VERSION.SDK_INT).toMutableList()
        if(Build.VERSION.SDK_INT >= 33) required += Manifest.permission.POST_NOTIFICATIONS
        requestPermissions(required.toTypedArray(),10)
    }
    private fun enableBluetooth() {
        try {
            if(service?.hasPermissions() == true) startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE),11)
            else requestBluetoothPermissions()
        } catch (_: SecurityException) { Toast.makeText(this,"Allow Nearby devices access, then try again.",Toast.LENGTH_LONG).show() }
    }
    private fun beginBridge() {
        val s = service ?: return
        startupLog("Bridge UI activation action=START origin=UI_USER_ACTIVATION event=USER_ACTIVATION resumed=$activityResumed input_method=unverified")
        BridgeStartup.requestFromActivity(
            event = BridgeStartup.ActivityEvent.USER_ACTIVATION,
            activityResumed = activityResumed,
            hasPermissions = s::hasPermissions,
            bluetoothEnabled = { s.bluetoothEnabled },
            requestPermissions = {
                showBridgeSetupHint = true
                requestBluetoothPermissions()
            },
            requestBluetooth = {
                showBridgeSetupHint = true
                enableBluetooth()
            },
            // This request comes directly from the visible header toggle. A rejected
            // bound-service start must not leave a startForegroundService deadline.
            startService = {
                startupLog("Bridge UI dispatch action=START claimed_origin=UI_USER_ACTIVATION input_method=unverified")
                startService(Intent(this,BridgeService::class.java).setAction("START").putExtra("sonyName",nameConsent.isChecked)
                    .putExtra(BridgeStartup.EXTRA_ACTIVATION_ORIGIN,"UI_USER_ACTIVATION"))
            },
            failed = { error ->
                s.log("Bridge launch rejected (${error.javaClass.simpleName}); keep the app open, check Bluetooth access and retry")
                Toast.makeText(this,"Couldn't start the bridge. Check Bluetooth access, then tap Start bridge again.",Toast.LENGTH_LONG).show()
            },
        )
    }
    private fun showSonyPairing() {
        sonyInputRequested = true
        sonyInput.visibility = View.VISIBLE
        if (service?.active != true) {
            MaterialAlertDialogBuilder(this).setTitle("Start the bridge to pair")
                .setMessage("After the bridge starts, choose Sony grip or remote again.")
                .setPositiveButton("Start bridge") { _, _ -> beginBridge() }
                .setNegativeButton("Cancel", null).show()
            return
        }
        val models = arrayOf("GP-VPT3 / RMT-VP2", "GP-VPT2BT", "RMT-P1BT")
        val instructions = arrayOf(
            "Set the switch to ZOOM. Hold MOVIE + C1 for 3 seconds.",
            "Unlock the grip. Hold PHOTO + zoom T for 7 seconds.",
            "Unlock the remote. Hold Shutter/REC + focus/zoom (+ or −) for 7 seconds.",
        )
        MaterialAlertDialogBuilder(this).setTitle("Choose your Sony remote")
            .setItems(models) { _, index ->
                MaterialAlertDialogBuilder(this).setTitle("Pair ${models[index]}")
                    .setMessage("Turn off the Sony camera. Tap Start pairing, then follow these steps within 60 seconds.\n\n" +
                        instructions[index] + "\n\nRelease when the indicator flashes. Confirm Android’s pairing prompt if shown.")
                    .setPositiveButton("Start pairing") { _, _ -> service?.pairSony(); render() }
                    .setNegativeButton("Cancel", null).show().apply {
                        getButton(AlertDialog.BUTTON_POSITIVE).apply { id = R.id.btn_start_pairing; isAllCaps = false }
                        getButton(AlertDialog.BUTTON_NEGATIVE).isAllCaps = false
                    }
            }.setNegativeButton("Cancel", null).show()
    }
    private fun showSavedCameraPicker() {
        val s = service ?: return
        val saved = s.dji.savedCameras
        if (saved.isEmpty()) {
            showCameraChooser()
            return
        }
        val current = s.dji.savedCamera
        val labels = saved.map { camera ->
            val name = if (saved.count { it.name == camera.name } > 1)
                "${camera.name} · ${camera.address.takeLast(5)}" else camera.name
            if (camera.address == current?.address) "$name · Selected" else name
        } + "Find another camera"
        MaterialAlertDialogBuilder(this).setTitle("Choose camera")
            .setItems(labels.toTypedArray()) { _, index ->
                val camera = saved.getOrNull(index)
                if (camera == null) showCameraChooser()
                else s.switchToRememberedCamera(camera.address)?.let { message ->
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Close", null).show()
    }

    private fun showCameraChooser() {
        val s = service ?: return
        if(!s.active) { Toast.makeText(this,"Tap Start bridge in the header, then choose a camera.",Toast.LENGTH_LONG).show(); return }
        val column = ui.column().apply { setPadding(ui.dp(20),ui.dp(12),ui.dp(20),ui.dp(8)) }
        chooserHint = ui.text("Turn on your camera. Choose it once; it is saved after authorization.",UiKit.Type.small,secondary=true)
        ui.add(column,chooserHint!!)
        chooserAdapter = ArrayAdapter(this,android.R.layout.simple_list_item_1,mutableListOf())
        val list = ListView(this).apply { adapter = chooserAdapter; minimumHeight = ui.dp(160) }
        list.setOnItemClickListener { _, _, position, _ ->
            val message = s.connect(position, freshPairing.isChecked)
            if (message == null) chooser?.dismiss()
            else Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
        ui.add(column,list,12)
        chooserRows = emptyList()
        chooser = MaterialAlertDialogBuilder(this).setTitle("Choose camera").setView(column).setNeutralButton("Scan again",null).setNegativeButton("Close",null).create()
        chooser!!.setOnDismissListener { s.stopScan(); chooser = null; chooserAdapter = null; chooserHint = null }
        chooser!!.show(); chooser!!.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { s.scan(); render() }; s.scan(); render()
    }
    private fun modeLabel(mode: Int?) = when(mode) { 0x38 -> "Panoramic video"; 0x3F -> "Panoramic photo"; 1 -> "Video"; 5 -> "Photo"; 0 -> "Slow motion"; 2 -> "Timelapse"; 10 -> "Hyperlapse"; 40 -> "SuperNight"; else -> "Camera" }
    private fun TextView.update(value: String) { if(text.toString() != value) text = value }
    private fun render() {
        val s = service ?: return
        val camera = s.dji.session
        val controlCameraName = s.dji.controlCameraName
        val status = camera.camera
        val fresh = camera.hasFreshStatus
        val photo = camera.inPhotoMode
        val sleeping = status?.power == 3
        val preview = status?.let { current -> current.nextMode.takeIf { it != 0 && it != current.mode } }
        val bridgeOwnsCamera = s.cameraOwnership.bridgeActionsAllowed
        val ready = bridgeOwnsCamera && s.active && camera.auth == DjiSession.Auth.AUTHORIZED && fresh && status?.power == 0 && !camera.trafficSuspended
        val idle = status?.state in setOf(0,1)
        val movieTogglesCamera = s.sonyGripReady && s.remoteProfile == RemoteProfile.CAMERA &&
            s.mapping(SonyKey.MOVIE) == MappingAction.TOGGLE_RECORDING
        val title = when {
            !bridgeOwnsCamera -> "Remote actions paused"
            !s.active -> "Start the bridge"
            !s.hasPermissions() -> "Allow Bluetooth access"
            s.dji.waking -> "Testing camera wake"
            camera.sleepPending -> "Putting camera to sleep"
            camera.auth in setOf(DjiSession.Auth.WAITING_CAMERA,DjiSession.Auth.REPLYING) -> "Confirm on camera"
            camera.auth == DjiSession.Auth.DISCONNECTED && controlCameraName != null -> "Connecting to $controlCameraName"
            camera.auth != DjiSession.Auth.AUTHORIZED -> "Connect your camera"
            sleeping -> "Camera asleep"
            !fresh -> "Waiting for camera status"
            camera.recording == Recording.RECORDING -> "Recording"
            photo -> "Photo mode"
            camera.recording == Recording.IDLE -> "Ready to record"
            else -> "${modeLabel(status?.mode)} mode"
        }
        heroTitle.update(title)
        val owner = s.cameraOwnership.owner
        ownershipHint.update(when(owner) {
            CameraSessionOwnership.Owner.BRIDGE -> ""
            CameraSessionOwnership.Owner.GALLERY_TRANSITION -> "Opening gallery · remote actions paused"
            CameraSessionOwnership.Owner.GALLERY -> "Gallery open · remote actions paused"
            CameraSessionOwnership.Owner.ZOOM_TRANSITION -> "Opening zoom test · remote actions paused"
            CameraSessionOwnership.Owner.ZOOM -> "Zoom test open · remote actions paused"
            CameraSessionOwnership.Owner.RESTORING_BRIDGE -> s.cameraOwnership.failure ?: "Reconnecting camera · remote actions paused"
        })
        ownershipHint.visibility = if(owner == CameraSessionOwnership.Owner.BRIDGE) View.GONE else View.VISIBLE
        heroHint.update(when {
            !bridgeOwnsCamera -> s.cameraOwnership.failure ?: "Camera controls are paused. Close the test or gallery to reconnect."
            !s.active && s.dji.savedCamera != null && s.remoteProfile != RemoteProfile.CAMERA -> "Tap Start bridge in the header, then use Reconnect camera here."
            !s.active && s.dji.savedCamera != null -> "Tap Start bridge in the header to reconnect your saved camera."
            !s.active -> "Tap Start bridge in the header, then choose your camera."
            s.dji.waking -> "Sending a short wake signal. Wait for fresh camera status before recording."
            camera.sleepPending -> "Waiting for the sleep response and camera power status."
            camera.auth in setOf(DjiSession.Auth.WAITING_CAMERA,DjiSession.Auth.REPLYING) ->
                "Confirm code %04d on %s.".format(s.dji.verificationCode, controlCameraName ?: "the camera screen")
            camera.auth != DjiSession.Auth.AUTHORIZED -> s.dji.link
            sleeping -> "Power on the camera, then select Reconnect camera."
            !fresh -> "Keep the camera awake. Refresh status in Settings or reconnect."
            status != null && status.heat != 0 -> CameraDetails.temperature(status)
            !s.remoteActionsArmed -> "Release the pairing buttons. Controls resume automatically after pairing completes."
            camera.busy -> "Waiting for the camera to confirm the last action."
            preview != null -> "${modeLabel(preview)} is previewed. Press C1 or Cycle camera mode again to select."
            photo -> "Full shutter takes one photo. C1 opens or cycles camera modes."
            camera.recording == Recording.RECORDING -> if(movieTogglesCamera) "Press the Sony grip’s record button (MOVIE) or tap Stop recording." else "Use Stop recording to end the clip."
            camera.recording == Recording.IDLE -> if(movieTogglesCamera) "Press the Sony grip’s record button (MOVIE) or tap Start recording." else "Use Start recording to begin a clip."
            else -> "Full shutter follows the active shooting mode. Configure the cycle in the camera’s Quick Switch settings."
        })
        val mode = modeLabel(status?.mode)
        cameraFacts.update(if(fresh && status != null) "%s  ·  %02d:%02d  ·  Battery %s".format(mode,status.seconds/60,status.seconds%60,if(status.battery in 0..100) "${status.battery}%" else "unknown") + (if(preview != null) "\nPreview: ${modeLabel(preview)}" else "") else "Recording state is unknown until fresh camera status arrives.")
        cameraAction.update(when {
            !ready -> "Camera not ready"
            sleeping -> "Camera asleep"
            photo -> "Take photo"
            status?.state == 3 -> "Stop capture"
            camera.inVideoMode -> "Start recording"
            else -> "Capture in current mode"
        })
        cameraAction.isEnabled = ready && !s.dji.waking && !camera.busy && !camera.firmwareBusy &&
            status?.mode !in setOf(0x1A,0x23) && (idle || (!photo && status?.state == 3))
        shutterVideo.isEnabled = s.extendedControls
        sonyRockerControls.visibility = if (s.pairedSonyGrip) View.VISIBLE else View.GONE
        cameraProfileControls.visibility = if (s.pairedSonyGrip && s.remoteProfile == RemoteProfile.CAMERA) View.VISIBLE else View.GONE
        if(selectedPage == "Buttons") remoteProfiles.render(s)
        if(selectedPage == "Bridge") {
            deviceConnections.render(s, refreshInputs = deviceSection == DeviceSection.INPUTS,
                showComputer = outputSetup == OutputSetup.COMPUTER,
                showObs = outputSetup == OutputSetup.OBS,
                showMic = outputSetup == OutputSetup.MICROPHONE)
            remoteProfiles.refreshPairedControls()
        }
        casioSetup.render()
        if(selectedPage == "Activity") renderInputIdentification(s)
        if(selectedPage == "Sessions") rideSessions.renderRoutine(s)
        cameraDetails.update(CameraDetails.text(status,fresh))
        val versions = camera.firmwareInfo
        firmwareDetails.update("Model: ${if(camera.modelId != null) "${camera.profile?.name ?: "Unknown camera"} (0x%04X)".format(camera.modelId!!.toInt() and 65535) else "Not authorized"}\nProduct: ${versions?.product ?: "Unknown"}\nSDK: ${versions?.sdk ?: "Unknown"}\nFirmware (reported): ${versions?.firmware ?: "Unknown"}\n${camera.firmwareResult}" + (if(versions != null && (versions.sdk == null || versions.firmware == null)) "\nReported version data: ${versions.versionText.ifEmpty { "Unknown format" }}" else ""))
        queryVersions.isEnabled = ready && !camera.busy && !camera.firmwareBusy
        photoMode.isEnabled = ready && idle && !camera.busy && !camera.firmwareBusy && !camera.inPhotoMode
        videoMode.isEnabled = ready && idle && !camera.busy && !camera.firmwareBusy && !camera.inVideoMode
        photoMode.isSelected = ready && camera.inPhotoMode
        videoMode.isSelected = ready && camera.inVideoMode
        photoMode.stateDescription = if(photoMode.isSelected) "Active mode" else ""
        videoMode.stateDescription = if(videoMode.isSelected) "Active mode" else ""
        cycleMode.isEnabled = ready && idle && !camera.busy
        cameraMode.isEnabled = cycleMode.isEnabled || photoMode.isEnabled || videoMode.isEnabled
        cameraMode.stateDescription = if(ready)modeLabel(status?.mode) else null
        feedback.update(if(camera.lastCommand == "No command") "" else camera.lastCommand)
        feedback.visibility = if(camera.lastCommand == "No command") View.GONE else View.VISIBLE
        sonyInput.visibility = if (sonyInputRequested || s.sonyConnected || s.savedSonyGrip) View.VISIBLE else View.GONE
        val savedSonyBond = if (s.active && !s.sonyConnected) s.sonySavedBondState else null
        val sonyBonded = if (s.sonyConnected) s.sonyBonded else savedSonyBond == BluetoothDevice.BOND_BONDED
        val sonyUi = SonyPairingUi.render(s.active,s.sonyConnected,
            if(sonyBonded) BluetoothDevice.BOND_BONDED else BluetoothDevice.BOND_NONE,
            s.remoteActionsArmed,s.sonyPairingWindowState,s.sonyPairingWindowRemainingSeconds,s.sonyState,
            savedPeerMissingBond = savedSonyBond == BluetoothDevice.BOND_NONE,
            inputReceived = s.sonyInputReceivedOnConnection)
        sonyStatus.update(sonyUi.status)
        val bluetoothStatus = when {
            s.dji.connected -> "Connected"
            controlCameraName != null -> "Connecting"
            else -> "Not connected"
        }
        djiStatus.update(controlCameraName?.let { "$bluetoothStatus · $it" } ?: bluetoothStatus)
        authorization.update(when(camera.auth) { DjiSession.Auth.AUTHORIZED -> "Authorized"; DjiSession.Auth.WAITING_CAMERA,DjiSession.Auth.REPLYING -> "Confirm on camera"; DjiSession.Auth.FAILED -> "Not authorized · reconnect to try again"; else -> "Not authorized" })
        pairRemote.isEnabled = s.active
        refreshSonyReconnect.visibility = if (s.active && sonyBonded && !s.sonyConnected && s.remoteActionsArmed) {
            View.VISIBLE
        } else View.GONE
        refreshSonyReconnect.isEnabled = !s.sonyState.startsWith("Refreshing")
        sonyPairingCountdown.update(sonyUi.countdown)
        sonyPairingCountdown.visibility = if(sonyUi.countdown.isNotEmpty()) View.VISIBLE else View.GONE
        sonyPairingHint.update(sonyUi.guidance)
        val saved = s.dji.savedCamera
        savedName.update(saved?.name ?: "No camera selected")
        val zoom = s.zoomState
        zoomTestStatus.update(zoom.message + (zoom.zoomHundredths?.let { "\nCamera reports %.2f×".format(it/100.0) } ?: ""))
        zoomTestStart.isEnabled = ready && idle && status?.mode==1 && camera.profile?.id==0xFF55 &&
            !camera.busy && !camera.firmwareBusy && !s.dji.waking && !zoom.active
        zoomTestClose.isEnabled = zoom.active && !zoom.closing
        zoomIn.isEnabled = zoom.ready && (zoom.zoomHundredths ?: 200)<200
        zoomOut.isEnabled = zoom.ready && (zoom.zoomHundredths ?: 100)>100
        zoomReset.isEnabled = zoom.ready && zoom.zoomHundredths!=100
        cameraHint.update(if(saved == null) "Choose a camera once. It is saved after authorization." else if(s.dji.autoConnectSaved) "Reconnects automatically when the bridge starts." else "Select Reconnect camera when you need it.")
        sleepCamera.isEnabled = ready && idle && !camera.busy && !camera.firmwareBusy && !s.dji.waking
        reconnect.isEnabled = s.active && saved != null && owner in setOf(CameraSessionOwnership.Owner.BRIDGE,CameraSessionOwnership.Owner.RESTORING_BRIDGE)
        chooseCamera.isEnabled = bridgeOwnsCamera && s.active
        sonyWifiPanel.render(s.sonyWifi)
        val instaConnected = s.insta360.key != null
        insta360Status.update(s.insta360.status)
        insta360Connect.update(if (instaConnected) "Disconnect X4" else "Check X4 connection")
        insta360Connect.isEnabled = !s.insta360.busy
        insta360Actions.visibility = if (instaConnected) View.VISIBLE else View.GONE
        for (i in 0 until insta360Actions.childCount) {
            val view = insta360Actions.getChildAt(i)
            val enabled = s.insta360ControlsAllowed && !s.insta360.busy
            view.isEnabled = enabled
            if (view is LinearLayout) for (j in 0 until view.childCount) view.getChildAt(j).isEnabled = enabled
        }
        val second = s.secondaryCamera
        val secondOpen = second?.hasOpenGatt == true
        val secondAvailable = s.availableSecondaryCameras.isNotEmpty()
        val secondName = second?.controlCameraName
        val secondConnected = second?.connected == true
        djiOutput.visibility = if (outputSetup == OutputSetup.DJI || saved != null || s.dji.connected || secondConnected)
            View.VISIBLE else View.GONE
        secondDjiOutput.visibility = if (secondConnected || secondAvailable || outputSetup == OutputSetup.DJI && secondOpen)
            View.VISIBLE else View.GONE
        sonyWifiOutput.visibility = if (outputSetup == OutputSetup.SONY || s.sonyWifi.active) View.VISIBLE else View.GONE
        insta360Output.visibility = if (outputSetup == OutputSetup.X4 || instaConnected || s.insta360.busy)
            View.VISIBLE else View.GONE
        secondaryCameraStatus.update(when {
            secondName != null && second?.session?.auth == DjiSession.Auth.AUTHORIZED -> "$secondName · Connected"
            secondName != null -> "$secondName · ${second?.link}"
            second?.link?.startsWith("Error:") == true -> second.link
            secondAvailable -> "Choose a saved camera for pinned gamepad actions."
            else -> "Save another camera to connect it here."
        })
        secondaryCameraButton.update(if (secondOpen) "Disconnect second camera" else "Connect second camera")
        secondaryCameraButton.isEnabled = bridgeOwnsCamera && s.active && (secondOpen || secondAvailable)
        forgetCamera.isEnabled = bridgeOwnsCamera && saved != null
        restoreName.isEnabled = !s.active && s.nameRestorePending
        updateBridgeHeader()
        lastButton.update(s.lastButton); lastCommand.update(when(s.remoteProfile) {
            RemoteProfile.CAMERA -> camera.lastCommand
            RemoteProfile.COMBINED -> s.combinedFeedback
            else -> s.remoteFeedback
        })
        if (selectedPage == "Activity") details.update("${s.radio}\nSony: ${s.sonyState}\nDJI: ${s.dji.link}\nAuthorization: ${camera.auth}\nRecording: ${camera.recording}\nOrdinary camera traffic: ${if(camera.trafficSuspended) "paused for sleep" else "available"}\nRemote actions: ${if(s.remoteActionsArmed) "enabled" else "paused for pairing"}\nName restoration pending: ${s.nameRestorePending}")
        if(logView.visibility == View.VISIBLE) logView.update(s.logs.lines().takeLast(65).joinToString("\n"))
        if(chooser != null) {
            val rows = s.dji.cameras.map { "${it.name}  ·  ${it.rssi} dBm" }
            if(rows != chooserRows) { chooserRows = rows; chooserAdapter?.clear(); chooserAdapter?.addAll(rows); chooserAdapter?.notifyDataSetChanged() }
            chooserHint?.update(if(s.dji.scanning) "Searching for cameras… Select your camera." else if(rows.isEmpty()) "No cameras found. Turn on the camera and scan again." else "Choose your camera. It is saved after authorization.")
        }
    }
    private val refresh = object : Runnable { override fun run() { render(); handler.postDelayed(this,500) } }
    override fun onResume() {
        super.onResume()
        appearanceButton.text = "Appearance · ${Appearance.current(this).label}"
        activityResumed = true
        gamepadInput?.focus(hasWindowFocus())
        service?.cnctMainActivityVisible = true
        service?.resumeDesktop()
        BridgeControls.showIdleNotification(this)
        startupLog("Bridge Activity event=FOREGROUND startup_requested=false")
        handler.post(refresh)
    }

    override fun onPause() {
        cameraderieLaunchRequest = null
        activityResumed = false
        gamepadInput?.focus(false)
        service?.stopGamepadInput()
        service?.cnctMainActivityVisible = false
        service?.suspendDesktop()
        handler.removeCallbacks(refresh)
        startupLog("Bridge Activity event=PAUSE startup_requested=false")
        super.onPause()
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent)
        showBridgeSetupIfRequested(intent)
        startupLog("Bridge Activity event=NEW_INTENT intent_action=${activityIntentAction(intent)} intent_flags=${intent.flags} startup_requested=false")
    }
    private fun showBridgeSetupIfRequested(intent: Intent?) {
        if (intent?.action == RideSessionService.OPEN) {
            selectPage("Sessions")
            return
        }
        if (intent?.action != BridgeControls.ACTION_SHOW_SETUP) return
        selectPage("Activity")
        setSetupExpanded(true)
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        val previous = syncing; syncing = true
        try { super.onRestoreInstanceState(savedInstanceState) } finally { syncing = previous }
        service?.let(::syncSettingsFromService)
        startupLog("Bridge Activity event=VIEW_STATE_RESTORED startup_requested=false")
    }
    @Deprecated("Platform Activity permission compatibility")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if (requestCode == 10) BridgeControls.invalidateIdleNotification(this)
        startupLog("Bridge Activity event=PERMISSION_RESULT request_code=$requestCode startup_requested=false")
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("page", selectedPage)
        outState.putString("devices_section", deviceSection.name)
        outState.putString("output_setup", outputSetup?.name)
        rideSessions.save(outState)
        outState.putBoolean("setup", setupExpanded)
        outState.putBoolean("sony_input_requested", sonyInputRequested)
        outState.putBoolean("bridge_setup_hint", showBridgeSetupHint)
        outState.putString("log_export_token", exportToken)
        outState.putByteArray("profile_export_bytes", profileExportBytes)
        super.onSaveInstanceState(outState)
    }
    @Deprecated("Platform Activity result compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode == 11) {
            startupLog("Bridge Activity event=BLUETOOTH_RESULT startup_requested=false")
            BridgeControls.invalidateIdleNotification(this)
        }
        if(requestCode == 20) {
            try {
                if(resultCode == RESULT_OK) {
                    val uri=data?.data ?: throw java.io.IOException("No selected document")
                    logExport.write(exportToken) { contentResolver.openOutputStream(uri) }
                    service?.log("Redacted log saved to selected document")
                    Toast.makeText(this,"Session log saved.",Toast.LENGTH_SHORT).show()
                }
            } catch(_:Exception) {
                service?.log("Log export failed; the selected document was not confirmed written")
                Toast.makeText(this,"Could not save the session log. Choose a document and retry the export.",Toast.LENGTH_LONG).show()
            } finally { logExport.discard(exportToken);exportToken=null }
        }
    }
    override fun onDestroy() { if (::casioSetup.isInitialized) casioSetup.close(); sonyWifiPanel.close(); if (::remoteProfiles.isInitialized) remoteProfiles.stopLearning(); activityResumed = false; gamepadInput?.close(); startupLog("Bridge Activity event=DESTROY changing_configuration=$isChangingConfigurations startup_requested=false"); handler.removeCallbacksAndMessages(null); chooser?.dismiss(); cameraModeDialog?.dismiss(); if(bound) unbindService(connection); super.onDestroy() }
}
