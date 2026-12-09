package app.gripbridge

import android.Manifest
import android.app.*
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.*
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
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
import app.gripbridge.interop.ActionId
import app.gripbridge.interop.ActionReceipt
import app.gripbridge.interop.AdapterId
import app.gripbridge.interop.OutputControls
import app.gripbridge.interop.Device
import app.gripbridge.interop.DeviceDirectory
import app.gripbridge.interop.DeviceId
import app.gripbridge.interop.InputDelivery
import app.gripbridge.interop.DeviceRef
import app.gripbridge.interop.AndroidPhoneDevice
import app.gripbridge.interop.GadgetbridgeRegistration
import app.gripbridge.interop.MediaAssignmentRouting
import app.gripbridge.interop.DeviceRole
import app.gripbridge.interop.PortableDeviceAssignments
import app.gripbridge.interop.DeviceSearch
import app.gripbridge.interop.DiscoveredDevice
import app.gripbridge.interop.LegacyDeviceRegistrations
import app.gripbridge.interop.WifiCameraKind
import app.gripbridge.interop.WifiCameraSetupRequest
import app.gripbridge.net.LocalNetworkAccess
import app.gripbridge.ui.bluetoothDiscoveryPermissions
import app.gripbridge.ui.AndroidDeviceSetup
import app.gripbridge.ui.DeviceDiscoveryPanel
import app.gripbridge.ui.DeviceGuide
import app.gripbridge.ui.DeviceGuideIds
import app.gripbridge.ui.DeviceScan
import app.gripbridge.ui.DeviceUiAdapters
import app.gripbridge.ui.ScrollableDialog
import app.gripbridge.ui.showChoiceDialog
import app.gripbridge.ui.DeviceDetailPanel
import app.gripbridge.ui.DeviceListPanel
import app.gripbridge.ui.inputDeliveryHint
import app.gripbridge.ui.BleInspectorPanel
import app.gripbridge.remote.RemoteProfilePanel
import app.gripbridge.sessions.RideSessionService
import app.gripbridge.sessions.RideSessionsPanel
import app.gripbridge.remote.PortableRemoteProfile
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.IntentCompat
import androidx.core.content.ContextCompat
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
    private lateinit var insta360WifiSettings: Button
    private lateinit var insta360Connect: Button
    private var pendingX4Setup: WifiCameraSetupRequest? = null
    private val insta360Permissions = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        val request = pendingX4Setup.also { pendingX4Setup = null } ?: return@registerForActivityResult
        if (!request.isCurrent) return@registerForActivityResult
        if (LocalNetworkAccess.isMissing(this)) LocalNetworkAccess.showDenied(this)
        else verifyX4Connection(request)
        render()
    }
    private val sonyWifiPanel = SonyWifiPanel(this, { service }) {
        wifiCameraSetupRequest(WifiCameraKind.SONY, DeviceGuideIds.SONY)
    }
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
    private enum class DeviceSection(val label: String, val role: DeviceRole) {
        INPUTS("Inputs", DeviceRole.INPUT),
        OUTPUTS("Outputs", DeviceRole.OUTPUT);
    }

    private sealed interface DeviceView {
        data class Saved(val id: DeviceId) : DeviceView
        data class Guide(val id: String) : DeviceView
    }

    private var deviceSection = DeviceSection.INPUTS
    private var deviceView: DeviceView? = null
    private var wifiSetupVisit = Any()
    private lateinit var devicesScroll: ScrollView
    private lateinit var addDeviceButton: View
    private lateinit var deviceListBody: LinearLayout
    private lateinit var deviceList: DeviceListPanel
    private lateinit var deviceDetail: DeviceDetailPanel
    private lateinit var phoneDeviceControls: LinearLayout
    private val deviceBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = showDeviceSection(deviceSection)
    }
    private val inputTestBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = finishDeviceInputTest()
    }
    private lateinit var gripSetupCard: View
    private lateinit var gripSetupStatus: TextView
    private lateinit var gripSetupNext: Button
    private var gripSetupActive = false
    private var gripSetupListening = false
    private var gripSetupVerified = false
    private var gripSetupAction: (() -> Unit)? = null
    private lateinit var djiOutput: LinearLayout
    private lateinit var sonyWifiOutput: LinearLayout
    private lateinit var insta360Output: LinearLayout
    private lateinit var secondDjiOutput: View
    private val deviceSections = linkedMapOf<DeviceSection, MaterialButton>()
    private lateinit var deviceConnections: DeviceConnectionsPanel
    private val pages = linkedMapOf<String,View>()
    private val pageBodies = linkedMapOf<String,LinearLayout>()
    private var scrollingOwnershipHint: LinearLayout? = null
    private var cameraModeDialog: AlertDialog? = null
    private var navigation: BottomNavigationView? = null
    private var syncingNavigation = false
    private val rideBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = selectPage("Activity")
    }
    private var pageSelector: MaterialButton? = null
    private data class Destination(val id: Int, val label: String, val icon: Int)
    private val destinations = linkedMapOf(
        "Bridge" to Destination(R.id.nav_control, "Devices", R.drawable.ic_control),
        "Buttons" to Destination(R.id.nav_remote, "Assignments", R.drawable.ic_remote),
        "Routines" to Destination(R.id.nav_routines, "Routines", R.drawable.ic_sessions),
        "Activity" to Destination(R.id.nav_settings, "Settings", R.drawable.ic_settings),
    )
    private lateinit var bridgeToggle: MaterialButton
    private lateinit var ownershipHint: TextView
    private lateinit var djiControls: LinearLayout
    private lateinit var cameraState: TextView
    private lateinit var cameraStateHint: TextView
    private lateinit var cameraFacts: TextView
    private lateinit var cameraDetails: TextView
    private lateinit var firmwareDetails: TextView
    private lateinit var queryVersions: Button
    private lateinit var feedback: TextView
    private lateinit var sonyInput: LinearLayout
    private lateinit var sonyStatus: TextView
    private lateinit var refreshSonyReconnect: Button
    private lateinit var sonyPairingHint: TextView
    private lateinit var sonyPairingCountdown: TextView
    private lateinit var djiStatus: TextView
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
    private lateinit var cameraAction: Button
    private lateinit var cycleMode: Button
    private lateinit var cameraMode: Button
    private lateinit var photoMode: Button
    private lateinit var videoMode: Button
    private lateinit var pairRemote: Button
    private lateinit var sonyPairingNameButton: Button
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
    private lateinit var assignmentResultsButton: Button
    private var assignmentResultsDialog: androidx.appcompat.app.AlertDialog? = null
    private var refreshAssignmentResults: (() -> Unit)? = null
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
        syncGamepadInput()?.key(event, learningGamepad, editingText = currentFocus?.onCheckIsTextEditor() == true) == true ||
            super.dispatchKeyEvent(event)

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
        syncGamepadInput()?.motion(event, learningGamepad) == true || super.dispatchGenericMotionEvent(event)

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        gamepadInput?.focus(hasFocus && activityResumed)
        if (!hasFocus) service?.stopGamepadInput()
    }
    private lateinit var cameraProfileControls: LinearLayout
    private lateinit var sonyRockerControls: View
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
                            PortableDeviceAssignments.FIELD in document.settings ->
                                "${profile.name} imported. Select it in Assignments, then tap Restore imported assignments."
                            else -> "${profile.name} imported. Select it in Assignments when ready."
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
                    showAddDevice()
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
        val links = current.cameraderieLinks()
        fun releaseAndOpen() {
            if (!activityResumed || selectedPage != "Activity") return
            if (service !== current) {
                profileFileMessage("The camera connection changed. Try opening Cameraderie again.")
                return
            }
            val request = Any()
            cameraderieLaunchRequest = request
            fun stillRequested() = activityResumed && service === current && cameraderieLaunchRequest === request
            current.releaseCameraForCameraderie(links, ::stillRequested) { failure ->
                if (stillRequested()) {
                    cameraderieLaunchRequest = null
                    if (failure != null) profileFileMessage(failure)
                    else try {
                        startActivity(launch)
                    } catch (_: ActivityNotFoundException) {
                        profileFileMessage("Cameraderie couldn’t be opened.")
                    }
                }
            }
            if (stillRequested()) profileFileMessage("Waiting for the camera’s Bluetooth connection to close.")
        }
        if (!links.hasConnections) {
            releaseAndOpen()
            return
        }
        val body = ui.column().apply { setPaddingRelative(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(16)) }
        ui.add(body, ui.text("OpenBridge will release its camera connections and cancel any armed routine. Reconnect from Devices to resume control."))
        val dialog = ScrollableDialog(this, ui, body, title = "Open Cameraderie?", saveLabel = "Release and open")
        dialog.show()
        dialog.saveButton.setOnClickListener {
            dialog.dismiss()
            releaseAndOpen()
        }
    }

    private fun profileFileMessage(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun showProfileFiles() {
        val current = service ?: return profileFileMessage("Profile unavailable. Try again.")
        val profile = current.activeRemoteProfile
        val body = ui.column().apply { setPaddingRelative(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(16)) }
        val dialog = ScrollableDialog(this, ui, body, title = "Profile files", closeLabel = "Close")
        ui.add(body, ui.text("Export saves assignments and routines from “${profile.name}”.", secondary = true))
        ui.add(body, ui.action("Export profile", primary = true) {
            if (service !== current || current.activeRemoteProfile != profile) {
                dialog.dismiss()
                showProfileFiles()
                return@action
            }
            profileExportBytes = try {
                current.exportRemoteProfile()
            } catch (error: IllegalArgumentException) {
                profileFileMessage(error.message ?: "Couldn’t prepare a profile file.")
                return@action
            }
            try {
                exportProfileFile.launch("OpenBridge-profile.txt")
                dialog.dismiss()
            } catch (_: android.content.ActivityNotFoundException) {
                profileExportBytes = null
                profileFileMessage("File picker unavailable.")
            }
        }, 12)
        ui.add(body, ui.action("Import profile") {
            dialog.dismiss()
            openProfileImport()
        }, 8)
        ui.add(body, ui.text("Pairings, credentials, and private shortcut details stay on this phone.", secondary = true), 12)
        ui.add(body, ui.text("After importing, select the profile in Assignments. Use Restore imported assignments to choose devices and open Routines to choose outputs for imported steps.", secondary = true), 8)
        dialog.show()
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
            s.shortcutActivityVisible = activityResumed
            if (activityResumed) s.resumeDesktop()
            while(pendingStartupLines.isNotEmpty()) s.log(pendingStartupLines.removeFirst())
            startupLog("Bridge Activity bound active=${s.active} startup_requested=false")
            syncSettingsFromService(s)
            s.refreshHidCapabilities()
            render()
        }
        override fun onServiceDisconnected(name: ComponentName) {
            wifiSetupVisit = Any()
            deviceDiscovery.close()
            inputTestBack.isEnabled = false
            service = null
            gamepadInput?.cutover()
            updateBridgeHeader()
            djiControls.visibility = View.GONE
            cameraHint.text = "Service disconnected. Reopen OpenBridge to reconnect."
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
        } finally { syncing = previous }
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        startupLog("Bridge Activity event=CREATE saved_state=${state != null} intent_action=${activityIntentAction(intent)} intent_flags=${intent?.flags ?: 0} startup_requested=false")
        ui = UiKit(this)
        selectedPage = state?.getString("page") ?: "Bridge"
        gripSetupActive = state?.getBoolean("grip_setup_active") ?: false
        gripSetupVerified = state?.getBoolean("grip_setup_verified") ?: false
        val savedDeviceSection = state?.getString("devices_section")
        deviceSection = when (savedDeviceSection) {
            "CAMERA", DeviceSection.OUTPUTS.name -> DeviceSection.OUTPUTS
            else -> DeviceSection.INPUTS
        }
        val setup = state?.getString("device_guide") ?: state?.getString("output_setup")
            ?: DeviceGuideIds.DJI.takeIf { savedDeviceSection == "CAMERA" }
        deviceView = state?.getString("device_detail_id")?.let { DeviceView.Saved(DeviceId(it)) }
            ?: setup?.let { DeviceView.Guide(it) }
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
            val page = if (name == "Bridge") buildDevicePage(scroll) else scroll
            pages[name] = page
            pageBodies[name] = body
            build(body)
            content.addView(page, FrameLayout.LayoutParams(-1, -1))
        }
        addPage("Bridge", build = ::buildDevices)
        addPage("Buttons", build = ::buildButtons)
        addPage("Routines", build = remoteProfiles::buildRoutines)
        addPage("Sessions") {
            ui.add(it, ui.action("Back to Settings") { selectPage("Activity") })
            rideSessions = RideSessionsPanel(this, ui, it, state) { service }
        }
        addPage("Activity", build = ::buildActivity)
        onBackPressedDispatcher.addCallback(this, rideBack)
        onBackPressedDispatcher.addCallback(this, deviceBack)
        onBackPressedDispatcher.addCallback(this, inputTestBack)
        addNavigation(root, usePageMenu)
        setContentView(root)
        gamepadInput = AndroidGamepadInput(
            getSystemService(InputManager::class.java),
            handler,
            button = { name, descriptor, button, gesture, eventUptimeMs ->
                if (learningGamepad || !remoteProfiles.controllerActionsPaused) service?.let { bridge ->
                    bridge.acceptHidGamepad(name, descriptor, button, remoteProfiles.controllerActionsPaused, eventUptimeMs, gesture)
                }
            },
            intercept = { descriptor, button ->
                learningGamepad || (!remoteProfiles.controllerActionsPaused && service?.capturesControllerButton(descriptor, button) == true)
            },
            keyboardKey = { name, descriptor, control, gesture, eventUptimeMs ->
                if ((learningGamepad || !remoteProfiles.controllerActionsPaused) && currentFocus?.onCheckIsTextEditor() != true) {
                    service?.acceptHidKey(name, descriptor, control, remoteProfiles.controllerActionsPaused, eventUptimeMs, gesture)
                }
            },
            interceptKeyboardKey = { descriptor, control ->
                learningGamepad || (!remoteProfiles.controllerActionsPaused && service?.capturesKeyboardKey(descriptor, control) == true)
            },
            keyGestures = { descriptor, control ->
                if (learningGamepad || !remoteProfiles.controllerActionsPaused) {
                    service?.configuredHidKeyGestures(descriptor, control).orEmpty()
                } else emptySet()
            },
            syncScope = { syncGamepadInput() },
            observe = { descriptor, detail -> service?.observeGamepad(detail, descriptor) },
            connectionChanged = { descriptor -> service?.onHidInputConnectionChanged(descriptor) },
            capabilitiesChanged = { service?.refreshHidCapabilities() },
        ).also { it.register() }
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
            setOnItemSelectedListener { syncingNavigation || selectDestination(it.itemId, updateNavigation = false) }
            setOnItemReselectedListener {
                if (selectedPage == "Sessions") selectDestination(it.itemId, updateNavigation = false)
            }
        }
        navigation = bar
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))
    }

    private fun showPageMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            for ((page, destination) in destinations) {
                menu.add(0, destination.id, Menu.NONE, destination.label).apply {
                    isCheckable = true
                    isChecked = page == navigationPage()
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
    private val deviceDiscovery by lazy { DeviceDiscoveryPanel(this, ui) }
    private lateinit var deviceUiAdapters: DeviceUiAdapters
    private val bleInspector by lazy { BleInspectorPanel(this, ui) }
    private fun missingPermissions(permissions: List<String>) =
        permissions.filter { ContextCompat.checkSelfPermission(this, it) != android.content.pm.PackageManager.PERMISSION_GRANTED }

    private fun missingDiscoveryPermissions() = missingPermissions(bluetoothDiscoveryPermissions)
    private val inspectorPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (missingDiscoveryPermissions().isEmpty()) bleInspector.show()
        else Toast.makeText(this, "Allow Nearby devices in Android settings to use the Bluetooth inspector.", Toast.LENGTH_LONG).show()
    }

    private var afterDiscoveryPermissions: (() -> Unit)? = null
    private var resumeAfterBluetoothEnabled: (() -> Unit)? = null

    private val discoveryPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        afterDiscoveryPermissions.also { afterDiscoveryPermissions = null }?.invoke()
        deviceDiscovery.refresh()
    }

    private fun requestDiscoveryPermissions(missing: List<String>, onResult: () -> Unit) {
        if (afterDiscoveryPermissions != null) return
        afterDiscoveryPermissions = onResult
        val permissions = if (Manifest.permission.ACCESS_FINE_LOCATION in missing)
            (listOf(Manifest.permission.ACCESS_COARSE_LOCATION) + missing).distinct() else missing
        try {
            discoveryPermissions.launch(permissions.toTypedArray())
        } catch (_: IllegalStateException) {
            afterDiscoveryPermissions = null
            profileFileMessage("Couldn’t request device access. Open Devices and try again.")
        }
    }
    private val bluetoothEnable = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        startupLog("Bridge Activity event=BLUETOOTH_RESULT startup_requested=false")
        BridgeControls.invalidateIdleNotification(this)
        val resume = resumeAfterBluetoothEnabled.also { resumeAfterBluetoothEnabled = null }
        if (result.resultCode == RESULT_OK) resume?.invoke()
        deviceDiscovery.refresh()
    }

    private fun openBleInspector() {
        val missing = missingDiscoveryPermissions()
        if (missing.isEmpty()) bleInspector.show() else inspectorPermissions.launch(missing.toTypedArray())
    }

    private fun showCasioSetup() {
        service?.let(casioSetup::show)
    }

    private fun buildDevicePage(scroll: ScrollView): View {
        devicesScroll = scroll
        val buttonSize = ui.dp(56)
        val buttonMargin = ui.dp(16)
        scroll.clipToPadding = true
        scroll.isScrollbarFadingEnabled = resources.configuration.fontScale < 1.3f
        val title = ui.text("Devices", UiKit.Type.title, bold = true).apply {
            isAccessibilityHeading = true
            val alignment = ui.dp(20) + ui.dp((resources.configuration.screenWidthDp - 720).coerceAtLeast(0) / 2)
            setPaddingRelative(alignment, ui.dp(4), alignment, ui.dp(4))
        }
        val add = ImageButton(this).apply {
            contentDescription = "Add devices"
            tooltipText = contentDescription
            scaleType = ImageView.ScaleType.CENTER
            setImageResource(R.drawable.ic_add)
            imageTintList = ColorStateList.valueOf(ui.tone.onAccent)
            background = RippleDrawable(
                ColorStateList.valueOf(ui.tone.onAccent and 0x00ffffff or 0x33000000),
                GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ui.tone.accent) },
                null,
            )
            setOnClickListener { showAddDevice() }
        }
        addDeviceButton = add
        val content = FrameLayout(this).apply {
            addView(scroll, FrameLayout.LayoutParams(-1, -1))
            addView(add, FrameLayout.LayoutParams(buttonSize, buttonSize, Gravity.BOTTOM or Gravity.END).apply {
                marginEnd = buttonMargin
                bottomMargin = buttonMargin
            })
        }
        return ui.column().apply {
            addView(title, LinearLayout.LayoutParams(-1, -2))
            addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    private fun buildDevices(body: LinearLayout) {
        casioSetup = CasioSetupPanel(this, ui, ::beginBridge,
            chooseWatch = { remoteProfiles.pickWatch() },
            assignWatchButton = { remoteProfiles.assignIdentifiedControl(it) },
            describeAssignment = { remoteProfiles.identifiedAssignment(it) })
        val setup = ui.card(body, "Sony grip and DJI camera")
        gripSetupCard = (setup.parent as View).apply { visibility = View.GONE }
        gripSetupStatus = ui.text("", secondary = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        ui.add(setup, gripSetupStatus)
        gripSetupNext = ui.action("Start bridge", primary = true) { gripSetupAction?.invoke() }
        ui.row(setup, gripSetupNext, ui.action("Exit setup") { finishGripSetup() })

        deviceListBody = ui.column()
        ui.add(body, deviceListBody, 8)
        val configuration = resources.configuration
        val stacked = configuration.screenWidthDp < 200 * configuration.fontScale
        val selector = LinearLayout(this).apply {
            orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        }
        ui.add(deviceListBody, selector)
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
            deviceSections[section] = button
        }
        deviceList = DeviceListPanel(ui, deviceListBody, ::showSavedDevice)
        deviceDetail = DeviceDetailPanel(this, ui, body, ::pressDisplayedOutputControl) { showDeviceSection(deviceSection) }

        val inputPanels = ui.column()
        val outputPanels = ui.column()
        phoneDeviceControls = ui.column()
        buildSonyInput(inputPanels)
        buildCameraOutputs(outputPanels)
        deviceConnections = DeviceConnectionsPanel(this, ui, inputPanels, outputPanels,
            bridge = { service },
            chooseComputer = { remoteProfiles.pickComputer() },
            computerPairing = { remoteProfiles.showLaptopControls() },
            choosePlayer = { remoteProfiles.pickMediaApp() },
            startBridge = ::beginBridge,
            testGadgetbridge = {
                service?.registeredDevices()?.get(GadgetbridgeRegistration.ref)?.let { startDeviceInputTest(it) }
            })
        deviceUiAdapters = AndroidDeviceSetup(
            this, deviceConnections, AndroidDeviceSetup.Panels(phoneDeviceControls, sonyInput, djiOutput, sonyWifiOutput, insta360Output),
            AndroidDeviceSetup.Navigation(::showDeviceGuide, ::showSavedDevice, ::profileFileMessage, ::render),
            openWatchSetup = ::showCasioSetup,
            openGripPairing = ::showSonyPairing,
            scanSonyQr = { sonyWifiPanel.scanCameraQr() },
            startDjiWithBridge = { address, forcePair ->
                val started = requestBridgeStart(address, forcePair)
                if (started) {
                    deviceDiscovery.close()
                    showDeviceGuide(DeviceGuideIds.DJI)
                }
                started
            },
            hidConnected = { gamepadInput?.connected(it) == true },
        ).adapters()
        if ((deviceView as? DeviceView.Guide)?.let { deviceUiAdapters.guide(it.id) == null } == true) deviceView = null
        refreshDeviceNavigation()
    }

    private fun refreshDeviceNavigation() {
        val atList = deviceView == null
        deviceListBody.visibility = if (atList) View.VISIBLE else View.GONE
        addDeviceButton.visibility = if (atList) View.VISIBLE else View.GONE
        devicesScroll.setPadding(0, 0, 0, if (atList) ui.dp(56) + ui.dp(16) else 0)
        deviceBack.isEnabled = selectedPage == "Bridge" && !atList
        for ((section, button) in deviceSections) button.isChecked = section == deviceSection
        if (atList) deviceDetail.clear()
    }

    private fun changeDeviceView(view: DeviceView?) {
        wifiSetupVisit = Any()
        deviceView = view
        refreshDeviceNavigation()
        devicesScroll.scrollTo(0, 0)
        render()
    }

    private fun showDeviceSection(section: DeviceSection) {
        deviceSection = section
        changeDeviceView(null)
    }

    private fun showSavedDevice(id: DeviceId) {
        val device = service?.registeredDevices()?.find(id) ?: return
        if (!device.supports(deviceSection.role)) {
            deviceSection = if (device.supports(DeviceRole.INPUT)) DeviceSection.INPUTS else DeviceSection.OUTPUTS
        }
        changeDeviceView(DeviceView.Saved(id))
    }

    private fun showAddDevice() {
        val body = ui.column().apply { setPaddingRelative(ui.dp(24), ui.dp(4), ui.dp(24), ui.dp(16)) }
        val dialog = ScrollableDialog(this, ui, body, title = "Add devices")
        ui.add(body, ui.action("Input device") {
            dialog.dismiss()
            showDeviceDiscovery(DeviceRole.INPUT)
        })
        ui.add(body, ui.text("Sends presses from a watch or controller.", UiKit.Type.small, secondary = true), 4)
        ui.add(body, ui.action("Output device") {
            dialog.dismiss()
            showDeviceDiscovery(DeviceRole.OUTPUT)
        }, 12)
        ui.add(body, ui.text("Runs actions on a camera or computer.", UiKit.Type.small, secondary = true), 4)
        dialog.show()
    }

    private fun showDeviceDiscovery(
        role: DeviceRole,
        openScan: AdapterId? = null,
        reconfigure: AdapterId? = null,
    ) {
        showDeviceSection(sectionFor(role))
        val guides = deviceUiAdapters.guidesFor(role).map { guide -> guide.label to { startDeviceGuide(guide) } }
        val scans = deviceUiAdapters.scansFor(role).map { (adapter, scan) ->
            DeviceDiscoveryPanel.Scan(adapter, scan.label, scan.progress) { isCurrent, resume ->
                startDiscoveryScan(scan, isCurrent, resume)
            }
        }
        deviceDiscovery.show(
            role,
            read = { service?.let { deviceUiAdapters.read(it, role) }.orEmpty() },
            registered = { service?.registeredDevices() },
            select = { openDiscoveredDevice(it, reconfigure == it.ref.adapter) },
            guides = guides,
            scans = scans,
            openScan = openScan,
            access = ::discoveryBluetoothAccess,
        )
    }

    private fun discoveryBluetoothAccess(): DeviceDiscoveryPanel.Access? {
        val missing = missingDiscoveryPermissions()
        return when {
            missing.isNotEmpty() -> DeviceDiscoveryPanel.Access(
                "Allow Nearby devices", "Show paired Bluetooth devices.",
            ) {
                requestDiscoveryPermissions(missing) {
                    if (missingDiscoveryPermissions().isNotEmpty()) {
                        profileFileMessage("Allow Nearby devices in Android settings to find paired Bluetooth devices.")
                    }
                }
            }
            service?.bluetoothEnabled == false -> DeviceDiscoveryPanel.Access(
                "Turn on Bluetooth", "Search for Bluetooth devices.",
            ) { enableBluetooth() }
            else -> null
        }
    }

    private fun startDiscoveryScan(scan: DeviceScan, isCurrent: () -> Boolean, resume: () -> Unit): DeviceSearch? {
        val current = service ?: return null
        val missing = missingPermissions(scan.permissions(this))
        if (missing.isNotEmpty()) {
            requestDiscoveryPermissions(missing) {
                if (!isCurrent()) return@requestDiscoveryPermissions
                val remaining = missingPermissions(scan.permissions(this))
                when {
                    remaining.isEmpty() -> resume()
                    Manifest.permission.ACCESS_LOCAL_NETWORK in remaining -> LocalNetworkAccess.showDenied(this)
                    else -> profileFileMessage("Allow the requested access in Android settings, then search again.")
                }
            }
            return null
        }
        return try {
            if (scan.needsBluetooth && !current.bluetoothEnabled) {
                resumeAfterBluetoothEnabled = resume
                bluetoothEnable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                null
            } else {
                scan.open(current)
            }
        } catch (error: IllegalStateException) {
            profileFileMessage(error.message ?: "Couldn’t search for devices. Try again.")
            null
        } catch (_: SecurityException) {
            profileFileMessage("Device access changed. Check Android app permissions and search again.")
            null
        } catch (_: ActivityNotFoundException) {
            resumeAfterBluetoothEnabled = null
            profileFileMessage("Turn on Bluetooth in Android settings, then search again.")
            null
        }
    }

    private fun sectionFor(role: DeviceRole) =
        if (role == DeviceRole.INPUT) DeviceSection.INPUTS else DeviceSection.OUTPUTS

    private fun showDeviceGuide(id: String) {
        val guide = deviceUiAdapters.guide(id) ?: return
        deviceSection = sectionFor(guide.role)
        changeDeviceView(DeviceView.Guide(id))
    }

    private fun startDeviceGuide(guide: DeviceGuide) {
        val launch = guide.launch
        if (launch != null) launch() else showDeviceGuide(guide.id)
    }

    private fun openDiscoveredDevice(candidate: DiscoveredDevice, reconfigure: Boolean): Boolean {
        val current = service ?: return false
        val saved = current.registeredDevices()[candidate.ref]
        if (saved != null && !reconfigure) {
            showSavedDevice(saved.id)
            return true
        }
        val adapter = deviceUiAdapters[candidate.ref.adapter] ?: return false
        val enroll = adapter.enroll
        if (enroll != null) return enroll(current, candidate, reconfigure)
        val guide = adapter.guide ?: return false
        startDeviceGuide(guide)
        return true
    }

    private fun openInputTest() {
        selectPage("Activity")
        (pages["Activity"] as? ScrollView)?.scrollTo(0, 0)
    }

    private fun startDeviceInputTest(device: Device, restoreControls: (() -> Unit)? = null) {
        val current = service ?: return
        stopGripSetupListening()
        if (!current.startInputIdentification(device.id)) {
            profileFileMessage(current.remoteFeedback)
            restoreControls?.invoke()
            return
        }
        inputTestOrigin = InputTestOrigin(selectedPage, restoreControls)
        openInputTest()
        renderInputIdentification(current)
    }

    private data class InputTestOrigin(val page: String, val restoreControls: (() -> Unit)?)
    private var inputTestOrigin: InputTestOrigin? = null

    private fun finishDeviceInputTest() {
        val id = service?.inputIdentificationTarget ?: return
        val origin = inputTestOrigin
        val destination = origin?.page ?: "Bridge"
        if (destination == "Activity") stopScopedInputTest()
        else selectPage(destination)
        if (destination == "Bridge" && deviceView == null) showSavedDevice(id)
        service?.let(::renderInputIdentification)
        origin?.restoreControls?.invoke()
    }

    private lateinit var returnToInputTest: Button
    private lateinit var inputTestHeading: TextView
    private lateinit var inputTestHint: TextView
    private lateinit var finishInputTest: Button
    private lateinit var identifyButton: Button
    private lateinit var identifyScreenControl: Button
    private lateinit var identifiedInputStatus: TextView
    private lateinit var inputTestStatus: TextView
    private lateinit var identifiedAssignmentStatus: TextView
    private lateinit var assignIdentifiedInput: Button

    private fun buildInputIdentification(settings: LinearLayout) {
        val card = ui.card(settings)
        inputTestHeading = ui.text(getString(R.string.input_test_title), UiKit.Type.section, bold = true)
            .apply { isAccessibilityHeading = true }
        ui.add(card, inputTestHeading)
        inputTestHint = ui.text(getString(R.string.input_test_general_hint), secondary = true)
        ui.add(card, inputTestHint, 8)
        finishInputTest = ui.action(getString(R.string.input_test_done), onClick = ::finishDeviceInputTest)
            .apply { visibility = View.GONE }
        ui.add(card, finishInputTest, 8)
        identifyButton = ui.action("Start listening") {
            val current = service ?: return@action
            if (current.inputIdentificationActive) current.stopInputIdentification()
            else if (!current.startInputIdentification(current.inputIdentificationTarget)) {
                profileFileMessage(current.remoteFeedback)
            }
            renderInputIdentification(current)
        }
        ui.add(card, identifyButton, 8)
        identifyScreenControl = ui.action(getString(R.string.input_test_screen_control), onClick = ::chooseOnScreenTestControl)
            .apply { visibility = View.GONE }
        ui.add(card, identifyScreenControl, 8)
        inputTestStatus = ui.text("", UiKit.Type.small, secondary = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        ui.add(card, inputTestStatus, 8)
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

    private fun controlTestInputs(devices: DeviceDirectory, target: DeviceId?): List<Device> =
        (if (target == null) devices.listed(DeviceRole.INPUT) else listOfNotNull(devices.find(target)))
            .filter { it.enabled && it.supports(DeviceRole.INPUT) }

    private fun chooseOnScreenTestControl() {
        val current = service ?: return
        if (!current.inputIdentificationActive) return
        val target = current.inputIdentificationTarget
        val inputs = controlTestInputs(current.registeredDevices(), target)
            .filter { deviceUiAdapters[it.adapter]?.pressOnScreenControl != null }
        val choices = inputs.flatMap { device -> device.capabilities.controls.map { device to it } }
        if (choices.isEmpty()) return
        showChoiceDialog(this, ui, getString(R.string.input_test_choose_control), choices, { (device, control) ->
            if (inputs.size == 1) control.label else "${device.label} · ${control.label}"
        }) { (device, control) ->
            if (service !== current || !current.inputIdentificationActive || current.inputIdentificationTarget != target) {
                return@showChoiceDialog
            }
            val liveDevices = current.registeredDevices()
            val available = controlTestInputs(liveDevices, target).any { it.id == device.id && control in it.capabilities.controls }
            if (available) {
                deviceUiAdapters[device.adapter]?.pressOnScreenControl?.invoke(current, control.id)
                renderInputIdentification(current, liveDevices)
            }
        }
    }

    private fun renderInputIdentification(current: BridgeService, devices: DeviceDirectory = current.registeredDevices()) {
        val listening = current.inputIdentificationActive
        val target = current.inputIdentificationTarget
        val device = target?.let(devices::find)
        inputTestHeading.update(device?.let { getString(R.string.input_test_device_title, it.label) }
            ?: getString(R.string.input_test_title))
        val delivery = device?.capabilities?.inputDelivery
        val bridgeRequired = delivery == InputDelivery.BRIDGE_RUNNING || delivery == InputDelivery.COMPANION_FORWARDING
        val hint = when {
            target == null -> R.string.input_test_general_hint
            device?.enabled != true -> R.string.input_test_reconnect
            bridgeRequired && !current.active -> R.string.input_test_start_bridge
            delivery == InputDelivery.APP_IN_FOCUS && device.capabilities.controls.any { it.gestures.size > 1 } ->
                R.string.input_test_key_gestures_hint
            else -> R.string.input_test_device_hint
        }
        inputTestHint.update(getString(hint))
        inputTestBack.isEnabled = target != null
        finishInputTest.visibility = if (target == null) View.GONE else View.VISIBLE
        identifyButton.update(if (listening) "Stop listening" else "Start listening")
        identifyButton.visibility = if (target == null || !listening) View.VISIBLE else View.GONE
        identifyButton.isEnabled = listening || target == null || device?.enabled == true
        val inputs = if (listening) controlTestInputs(devices, target) else emptyList()
        identifyScreenControl.visibility =
            if (inputs.any { deviceUiAdapters[it.adapter]?.pressOnScreenControl != null }) View.VISIBLE else View.GONE
        val status = inputs.mapNotNull { input ->
            deviceUiAdapters[input.adapter]?.testStatus?.invoke(current, input)?.let { "${input.label} · $it" }
        }.joinToString("\n")
        inputTestStatus.update(status)
        inputTestStatus.visibility = if (status.isEmpty()) View.GONE else View.VISIBLE
        val events = current.inputIdentificationFeedback
        val control = current.identifiedControl.takeIf { target == null || current.identifiedTrigger?.device == target }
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

    private fun renderDeviceView(current: BridgeService, devices: DeviceDirectory) {
        when (val shown = deviceView) {
            null -> deviceList.render(devices.listed(deviceSection.role)) { device ->
                deviceState(current, device, devices.ref(device.id))
            }
            is DeviceView.Guide -> {
                val guide = deviceUiAdapters.guide(shown.id) ?: return
                val content = guide.panel()
                deviceConnections.render(current, content)
                deviceDetail.render(guide.title, "", content = content,
                    outputControls = guide.outputControls?.invoke(current, devices))
            }
            is DeviceView.Saved -> {
                val device = devices.find(shown.id)
                val ref = devices.ref(shown.id)
                if (device == null || ref == null) {
                    wifiSetupVisit = Any()
                    deviceView = null
                    refreshDeviceNavigation()
                    deviceList.render(devices.listed(deviceSection.role)) { item ->
                        deviceState(current, item, devices.ref(item.id))
                    }
                } else {
                    val content = renderSavedDevice(current, devices, device, ref)
                    deviceConnections.render(current, content)
                }
            }
        }
    }

    private fun deviceState(current: BridgeService, device: Device, ref: DeviceRef?): String {
        if (!device.enabled) return "Off"
        return ref?.let { deviceUiAdapters[it.adapter]?.state?.invoke(current, it) } ?: "Saved"
    }

    private fun djiRef(address: String?) = LegacyDeviceRegistrations.djiRef(address)

    private fun wifiCameraSetupRequest(kind: WifiCameraKind, setup: String): WifiCameraSetupRequest? {
        val current = service ?: return null
        if (selectedPage != "Bridge") return null
        val expected = when (val shown = deviceView) {
            DeviceView.Guide(setup) -> null
            is DeviceView.Saved -> current.registeredDevices().ref(shown.id)
                ?.takeIf { it.adapter == kind.adapter } ?: return null
            else -> return null
        }
        val visit = wifiSetupVisit
        return WifiCameraSetupRequest(kind, expected) {
            wifiSetupVisit === visit && service === current && !isFinishing && !isDestroyed
        }
    }

    private fun verifyX4Connection(request: WifiCameraSetupRequest) {
        if (request.isCurrent) service?.insta360?.connect(request::accepts)
    }

    private fun cameraForAction(setup: String, action: (BridgeService) -> Unit) {
        val current = service ?: return
        val target = when (setup) {
            DeviceGuideIds.DJI -> djiRef(current.dji.controlCamera?.address ?: current.dji.savedCamera?.address)
            DeviceGuideIds.X4 -> current.insta360.key?.let(WifiCameraKind.INSTA360::ref)
            else -> null
        }
        val matches = when (val shown = deviceView) {
            is DeviceView.Guide -> shown.id == setup
            is DeviceView.Saved -> target != null && current.registeredDevices()[target]?.id == shown.id
            null -> false
        }
        if (matches) action(current) else profileFileMessage("Open the connected camera’s controls to send the action.")
    }

    private fun renderSavedDevice(current: BridgeService, devices: DeviceDirectory, device: Device, ref: DeviceRef): View? {
        val presentation = deviceUiAdapters[ref.adapter]?.detail?.invoke(current, device, ref, deviceSection.role)
        val buttons = buildList<Pair<String, () -> Unit>> {
            if (device.supports(DeviceRole.INPUT) && presentation?.showControls != false) {
                if (device.enabled) add("Test controls" to { startDeviceInputTest(device) })
                add("Controls and assignments" to { remoteProfiles.showDeviceAssignments(device) })
            }
            presentation?.buttons?.let(::addAll)
        }
        val status = deviceState(current, device, ref)
        val hint = device.inputDeliveryHint().takeIf { deviceSection == DeviceSection.INPUTS && device.enabled }
        val detail = listOfNotNull(status, hint, presentation?.hint).joinToString("\n")
        val supported = if (presentation?.showSupportedActions == false) emptyList() else device.capabilities.actions
        val content = presentation?.view
        val controls = if (deviceSection == DeviceSection.OUTPUTS) current.outputControls(device.id, devices) else null
        deviceDetail.render(device.label, detail, supported, buttons, content, presentation?.forget, controls)
        return content
    }

    private fun pressDisplayedOutputControl(
        controls: OutputControls, action: ActionId, complete: (ActionReceipt) -> Unit,
    ) {
        val current = service
        val showsTarget = when (val shown = deviceView) {
            is DeviceView.Guide -> current?.let {
                deviceUiAdapters.guide(shown.id)?.outputControls?.invoke(it, it.registeredDevices())?.target
            } == controls.target
            is DeviceView.Saved -> shown.id == controls.target
            null -> false
        }
        if (current != null && selectedPage == "Bridge" && deviceSection == DeviceSection.OUTPUTS && showsTarget) {
            current.pressOutputControl(controls, action, complete)
            render()
        } else complete(ActionReceipt.failed("Open this device’s controls to use the action."))
    }

    private fun buildCameraOutputs(outputs: LinearLayout) {
        djiOutput = ui.column()
        sonyWifiOutput = ui.column()
        insta360Output = ui.column()
        ui.add(outputs, djiOutput)
        ui.add(outputs, sonyWifiOutput)
        ui.add(outputs, insta360Output)
        buildCamera(djiOutput)
    }

    private fun buildCamera(body: LinearLayout) {
        val camera = ui.card(body,"DJI camera")
        savedName = ui.text("No camera selected",bold=true); ui.add(camera,savedName)
        djiStatus = ui.text("", UiKit.Type.small, secondary = true)
        ui.add(camera, djiStatus, 4)
        cameraHint = ui.text("Choose a camera once. It is saved after authorization.",UiKit.Type.small,secondary=true)
        ui.add(camera,cameraHint,8)
        reconnect = ui.action("Reconnect camera") {
            val current = service ?: return@action
            val page = deviceView
            val saved = djiRef(current.dji.savedCamera?.address)
            if (page == DeviceView.Guide(DeviceGuideIds.DJI) ||
                page is DeviceView.Saved && current.registeredDevices()[saved]?.id == page.id) current.reconnectSavedCamera()
        }
        chooseCamera = ui.action("Choose camera") { showSavedCameraPicker() }
        ui.row(camera,reconnect,chooseCamera)

        djiControls = ui.column().apply { visibility = View.GONE }
        ui.add(camera, djiControls, 12)
        cameraState = ui.text("", UiKit.Type.body, bold = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        ui.add(djiControls, cameraState)
        cameraStateHint = ui.text("", UiKit.Type.small, secondary = true)
        ui.add(djiControls, cameraStateHint, 4)
        cameraFacts = ui.text("",UiKit.Type.small,secondary=true).apply { fontFeatureSettings = "tnum" }
        ui.add(djiControls,cameraFacts,4)
        cameraAction = ui.action("Start recording", primary = true) {
            cameraForAction(DeviceGuideIds.DJI) { it.captureInCurrentMode() }
        }
        cameraAction.id = R.id.btn_camera_action
        ui.add(djiControls, cameraAction, 8)
        val modes=ui.column().apply { setPadding(ui.dp(24),0,ui.dp(24),ui.dp(16)) }
        cycleMode = ui.action("Cycle camera mode") { cameraForAction(DeviceGuideIds.DJI) { it.nextMode() } }
        photoMode = ui.action("Select Photo mode") {
            cameraModeDialog?.dismiss()
            cameraForAction(DeviceGuideIds.DJI) { it.selectPhotoMode() }
        }
        videoMode = ui.action("Select Video mode") {
            cameraModeDialog?.dismiss()
            cameraForAction(DeviceGuideIds.DJI) { it.selectVideoMode() }
        }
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
        ui.add(djiControls, cameraMode, 8)
        feedback = ui.text("",UiKit.Type.small,secondary=true).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        ui.add(djiControls, feedback, 8)
        buildDjiDeviceOptions(camera)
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
        insta360WifiSettings = ui.action("Open Wi-Fi settings") {
            try {
                startActivity(Intent(android.provider.Settings.ACTION_WIFI_SETTINGS))
            } catch (_: ActivityNotFoundException) {
                profileFileMessage("Open Wi-Fi settings from the Android Settings app.")
            }
        }
        ui.add(insta, insta360WifiSettings, 8)
        insta360Connect = ui.action("Check X4 connection") {
            val current = service ?: return@action
            if (current.insta360.key != null) {
                cameraForAction(DeviceGuideIds.X4) { it.insta360.disconnect() }
            } else {
                if (pendingX4Setup != null) return@action
                val request = wifiCameraSetupRequest(WifiCameraKind.INSTA360, DeviceGuideIds.X4) ?: return@action
                if (LocalNetworkAccess.isMissing(this)) {
                    pendingX4Setup = request
                    insta360Permissions.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                } else {
                    verifyX4Connection(request)
                }
            }
            render()
        }
        ui.add(insta, insta360Connect, 8)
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

    private fun expandableDeviceOptions(parent: LinearLayout, label: String): LinearLayout {
        val options = ui.column().apply { visibility = View.GONE }
        val toggle = ui.disclosure(label) { }
        toggle.setOnClickListener {
            val expanded = options.visibility != View.VISIBLE
            options.visibility = if (expanded) View.VISIBLE else View.GONE
            ui.setDisclosureExpanded(toggle, expanded)
        }
        ui.add(parent, toggle, 8)
        ui.add(parent, options, 8)
        return options
    }

    private fun buildDjiDeviceOptions(parent: LinearLayout) {
        val options = expandableDeviceOptions(parent, "Camera settings")
        freshPairing = ui.toggle("Confirm camera pairing again") { }
        ui.add(options,freshPairing,12)
        ui.add(options,ui.text("Use this only when choosing a camera that needs fresh authorization.",UiKit.Type.small,secondary=true),4)
        autoConnect = ui.toggle("Connect saved DJI camera when bridge starts") { enabled ->
            if (!syncing) service?.dji?.autoConnectSaved = enabled
        }
        ui.add(options, autoConnect, 12)
        ui.add(options, ui.action("Refresh camera status") { cameraForAction(DeviceGuideIds.DJI) { it.resync() } }, 8)
        ui.add(options, ui.action("Camera shutter access") { remoteProfiles.showShutterAccess() }, 8)
        val information = ui.card(options,"Camera information")
        cameraDetails = ui.text("Wait for fresh camera status", UiKit.Type.small, secondary = true).apply {
            setTextIsSelectable(true)
        }
        ui.add(information, cameraDetails)
        firmwareDetails = ui.text("Read camera versions while the camera is awake",UiKit.Type.small,secondary=true).apply { setTextIsSelectable(true) }
        ui.add(information,firmwareDetails,12)
        queryVersions = ui.action("Read camera versions") { service?.queryFirmware() }
        ui.add(information,queryVersions,12)
        ui.add(information,ui.text("Bluetooth controls are available for Action 4, Action 5 Pro, Action 6 and Osmo 360. Action 6 has been tested here.",UiKit.Type.small,secondary=true),8)
        val zoom = ui.card(options,"Experimental camera zoom")
        ui.add(zoom,ui.text("Action 6 only, in idle Video mode. This phone-only test pauses remote, record, mode and sleep controls, then reconnects them when you close it. Zoom is limited to 1.0–2.0× and requires live camera confirmation. Camera support is unverified.",UiKit.Type.small,secondary=true))
        zoomTestStatus = ui.text("Experimental zoom has not been tested on this camera",UiKit.Type.small,secondary=true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        ui.add(zoom,zoomTestStatus,8)
        zoomTestStart = ui.action("Start zoom test") { cameraForAction(DeviceGuideIds.DJI) { it.startZoomTest() } }
        zoomTestClose = ui.action("Close zoom test") { service?.closeZoomTest() }
        ui.row(zoom,zoomTestStart,zoomTestClose)
        zoomOut = ui.action("Zoom out 0.1×") { service?.stepZoom(-10) }
        zoomIn = ui.action("Zoom in 0.1×") { service?.stepZoom(10) }
        ui.row(zoom,zoomOut,zoomIn)
        zoomReset = ui.action("Reset zoom to 1.0×") { service?.resetZoom() }
        ui.add(zoom,zoomReset,8)
        val experiment = ui.card(options,"Camera power")
        sleepCamera = ui.action("Put camera to sleep") {
            MaterialAlertDialogBuilder(this).setTitle("Put camera to sleep?")
                .setMessage("Camera traffic will pause. Use the camera’s power button to wake it, then select Reconnect camera.")
                .setPositiveButton("Sleep camera") { _, _ -> cameraForAction(DeviceGuideIds.DJI) { it.sleepCamera() } }
                .setNegativeButton("Cancel", null).show()
        }
        ui.add(experiment,sleepCamera)
        ui.add(experiment,ui.text("Sleep is allowed only while the camera is idle.",UiKit.Type.small,secondary=true),8)
    }

    private fun buildSonyInput(body: LinearLayout) {
        sonyInput = ui.column()
        ui.add(body, sonyInput)
        val devices = ui.card(sonyInput,"Sony Bluetooth remote")
        sonyStatus = ui.statusRow(devices,"Bluetooth link").apply { id = R.id.tv_sony_status; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        pairRemote = ui.action("Pair remote") { showSonyPairing() }.apply { id = R.id.btn_pair_sony }
        ui.add(devices,pairRemote,16)
        sonyPairingNameButton = ui.action("Grip pairing name") { chooseSonyPairingName() }
        ui.add(devices, sonyPairingNameButton, 8)
        ui.add(devices, ui.action("Set up grip and DJI camera", onClick = ::startGripSetup), 8)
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
        buildSonyDeviceOptions(devices)
    }

    private fun buildSonyDeviceOptions(parent: LinearLayout) {
        val options = expandableDeviceOptions(parent, "Grip settings")
        ui.add(options, ui.action("Grip routing and ride highlight") { remoteProfiles.showGripOptions() }, 8)
        sonyBondRecovery = ui.toggle("Try Sony bond recovery") { enabled -> if(!syncing) service?.setSonyBondRecovery(enabled) }
        sonyBondRecovery.isEnabled = Build.VERSION.SDK_INT >= 33
        ui.add(options,sonyBondRecovery,16)
        ui.add(options,ui.text("Experimental recovery for repeated Sony pairing prompts. Only runs after you start pairing. Confirm Android's pairing prompt when shown.",UiKit.Type.small,secondary=true),4)
        cameraProfileControls = ui.column()
        ui.add(options,cameraProfileControls)
        cameraProfileControls.visibility = View.GONE
        val cameraOptions = ui.card(cameraProfileControls,"Sony grip camera controls")
        extended = ui.toggle("Use C1 and shutter controls") { enabled -> if(!syncing) service?.enableExtendedControls(enabled) }
        ui.add(cameraOptions,extended)
        shutterVideo = ui.toggle("Full shutter follows camera mode") { enabled -> if(!syncing) service?.enableModeAwareShutter(enabled) }
        ui.add(cameraOptions,shutterVideo,8)
        ui.add(cameraOptions,ui.text("Mode-aware capture applies when Full shutter is assigned to Take photo. An assigned half-shutter action runs on release. A full press skips the half-shutter action.",UiKit.Type.small,secondary=true),8)
        val rocker = ui.card(options,"Sony grip rocker")
        sonyRockerControls = rocker
        rocker.visibility = View.GONE
        firm = ui.toggle("Require a firm rocker press") { enabled -> if(!syncing) service?.requireFirmZoomPress(enabled) }
        ui.add(rocker,firm)
        ui.add(rocker,ui.text("Press the upper end (T) or lower end (W) to run its assigned action.",UiKit.Type.small,secondary=true),4)
    }

    private fun buildButtons(body: LinearLayout) {
        ui.heading(body,"Assignments")
        remoteProfiles = RemoteProfilePanel(this, ui, body, preferences, ::showProfileFiles, ::startDeviceInputTest) { service }
        remoteProfiles.buildPhoneOutputs(phoneDeviceControls)
    }

    private fun buildActivity(body: LinearLayout) {
        ui.heading(body,"Settings")
        buildInputIdentification(body)
        ui.add(body, ui.action("Controls in use") { remoteProfiles.showPairedControls() }, 8)
        ui.add(body, ui.action("Ride sessions") { selectPage("Sessions") }.apply { id = R.id.open_ride_sessions }, 8)
        ui.add(body, ui.action("Inspect nearby Bluetooth devices", onClick = ::openBleInspector), 8)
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
        setupBody = ui.column(); ui.add(settings,setupBody,12)
        ui.row(setupBody,ui.action("Allow Bluetooth access") { requestBluetoothPermissions() },
            ui.action("Enable Bluetooth") { enableBluetooth() })
        restoreName = ui.action("Restore phone Bluetooth name") { service?.restoreName() }
            .apply { visibility = View.GONE }
        ui.add(setupBody,restoreName,12)
        val recent = ui.card(body,"Latest activity")
        ui.add(recent,ui.text("Remote input",UiKit.Type.small,secondary=true))
        lastButton = ui.text("No incoming button"); ui.add(recent,lastButton,8)
        ui.add(recent, ui.text("Action status", UiKit.Type.small, secondary = true), 20)
        lastCommand = ui.text("No command"); ui.add(recent,lastCommand,8)
        assignmentResultsButton = ui.action("Recent assignment results", onClick = ::showRecentAssignmentResults)
            .apply { visibility = View.GONE }
        ui.add(recent, assignmentResultsButton, 8)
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
        ui.add(diagnostic, toggle, 12)
        ui.add(diagnostic, logView, 16)
        val about = ui.card(body)
        ui.add(about,ui.action("About OpenBridge") { startActivity(Intent(this,app.gripbridge.ui.AboutActivity::class.java)) })
    }
    private fun showRecentAssignmentResults() {
        if (service?.latestAssignment == null) return
        val dateTime = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.MEDIUM)
        val body = ui.column().apply { setPaddingRelative(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(16)) }
        var displayed = emptyList<app.gripbridge.interop.AssignmentHistory.Entry>()
        fun refresh() {
            val entries = service?.recentAssignments().orEmpty()
            if (entries == displayed) return
            displayed = entries
            body.removeAllViews()
            for ((index, entry) in entries.withIndex()) {
                val control = entry.control
                val gesture = entry.input.trigger.gesture.label.takeIf { (control?.gestures?.size ?: 0) > 1 }
                val title = listOfNotNull(entry.deviceLabel, control?.label ?: "Assigned control", gesture).joinToString(" · ")
                ui.add(body, ui.text(title, bold = true).apply { isAccessibilityHeading = true }, if (index == 0) 0 else 20)
                val startedAt = dateTime.format(java.util.Date(entry.startedAtMillis))
                ui.add(body, ui.text("$startedAt · ${entry.profile.name} profile", UiKit.Type.small, secondary = true), 4)
                for (output in entry.outputs) {
                    val state = output.receipt?.status?.label ?: "Waiting"
                    ui.add(body, ui.text("${output.label} · $state"), 8)
                    output.receipt?.detail?.takeIf(String::isNotBlank)?.let { detail ->
                        ui.add(body, ui.text(detail, UiKit.Type.small, secondary = true), 2)
                    }
                }
            }
        }
        val dialog = MaterialAlertDialogBuilder(this).setTitle("Recent assignment results")
            .setView(ScrollView(this).apply { addView(body) })
            .setPositiveButton("Done", null).create()
        assignmentResultsDialog = dialog
        refreshAssignmentResults = ::refresh
        dialog.setOnDismissListener {
            if (assignmentResultsDialog === dialog) {
                assignmentResultsDialog = null
                refreshAssignmentResults = null
            }
        }
        refresh()
        dialog.show()
    }

    private fun setSetupExpanded(expanded: Boolean) {
        setupExpanded = expanded
        setupBody.visibility = if(expanded) View.VISIBLE else View.GONE
        setupToggle.text = if(expanded) "Hide connection settings" else "Show connection settings"
        setupToggle.stateDescription = if(expanded) "Expanded" else "Collapsed"
    }
    private fun selectPage(name: String, updateNavigation: Boolean = true) {
        if (selectedPage == "Activity" && name in pages && name != "Activity") {
            cameraderieLaunchRequest = null
            stopScopedInputTest()
        }
        if (selectedPage == "Bridge" && name in pages && name != "Bridge") {
            wifiSetupVisit = Any()
            stopGripSetupListening()
            deviceDiscovery.close()
        }
        selectedPage = if(name in pages) name else "Bridge"
        updateBridgeHeader()
        pages.forEach { (key,view) -> view.visibility = if(key == selectedPage) View.VISIBLE else View.GONE }
        scrollingOwnershipHint?.let { controls ->
            val body = pageBodies.getValue(selectedPage)
            if(controls.parent !== body) {
                (controls.parent as? LinearLayout)?.removeView(controls)
                body.addView(controls,0,LinearLayout.LayoutParams(-1,-2))
            }
        }
        rideBack.isEnabled = selectedPage == "Sessions"
        deviceBack.isEnabled = selectedPage == "Bridge" && deviceView != null
        if (selectedPage == "Bridge" && ::deviceDetail.isInitialized) render()
        destinations[navigationPage()]?.let { destination ->
            pageSelector?.text = getString(R.string.main_page_selector, destination.label)
            navigation?.let { bar ->
                if (updateNavigation && bar.selectedItemId != destination.id) {
                    syncingNavigation = true
                    try { bar.selectedItemId = destination.id } finally { syncingNavigation = false }
                }
            }
        }
        pages[selectedPage]?.accessibilityPaneTitle = if (selectedPage == "Sessions") "Ride sessions" else destinations[selectedPage]?.label
    }

    private fun stopScopedInputTest() {
        inputTestOrigin = null
        service?.let { if (it.inputIdentificationTarget != null) it.stopInputIdentification(clearResults = true) }
        inputTestBack.isEnabled = false
    }

    private fun navigationPage() = if (selectedPage == "Sessions") "Activity" else selectedPage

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
            if (service?.hasPermissions() == true) bluetoothEnable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            else requestBluetoothPermissions()
        } catch (_: SecurityException) { Toast.makeText(this,"Allow Nearby devices access, then try again.",Toast.LENGTH_LONG).show() }
    }
    private fun beginBridge() { requestBridgeStart() }

    private fun requestBridgeStart(cameraAddress: String? = null, forceDjiPair: Boolean = false): Boolean {
        val s = service ?: return false
        var launched = false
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
            // This request comes directly from a visible user control. A rejected
            // bound-service start must not leave a startForegroundService deadline.
            startService = {
                startupLog("Bridge UI dispatch action=START claimed_origin=UI_USER_ACTIVATION input_method=unverified")
                val command = Intent(this, BridgeService::class.java).setAction("START")
                    .putExtra(BridgeStartup.EXTRA_ACTIVATION_ORIGIN, "UI_USER_ACTIVATION")
                if (cameraAddress != null) {
                    command.putExtra(EXTRA_DISCOVERED_CAMERA, cameraAddress)
                    command.putExtra(EXTRA_CONFIRM_CAMERA_AGAIN, forceDjiPair)
                }
                launched = startService(command) != null
            },
            failed = { error ->
                s.log("Bridge launch rejected (${error.javaClass.simpleName}); keep the app open, check Bluetooth access and retry")
                Toast.makeText(this,"Couldn't start the bridge. Check Bluetooth access, then tap Start bridge again.",Toast.LENGTH_LONG).show()
            },
        )
        return launched
    }
    private fun startGripSetup() {
        stopGripSetupListening()
        gripSetupActive = true
        gripSetupVerified = false
        selectPage("Bridge")
        showDeviceSection(DeviceSection.INPUTS)
    }

    private fun stopGripSetupListening() {
        if (!gripSetupListening) return
        gripSetupListening = false
        service?.stopInputIdentification()
    }

    private fun finishGripSetup() {
        stopGripSetupListening()
        gripSetupActive = false
        gripSetupAction = null
        gripSetupCard.visibility = View.GONE
    }

    private fun renderGripSetup(current: BridgeService, cameraReady: Boolean) {
        gripSetupCard.visibility = if (gripSetupActive) View.VISIBLE else View.GONE
        if (!gripSetupActive || selectedPage != "Bridge") return

        if (gripSetupListening) {
            if (!current.inputIdentificationActive) {
                gripSetupListening = false
            } else if (current.identifiedControl == BridgeService.IdentifiedControl.Grip(SonyKey.MOVIE)) {
                gripSetupVerified = true
                stopGripSetupListening()
            }
        }
        val paired = current.pairedSonyGrip || current.sonyBonded
        if (!paired) gripSetupVerified = false
        val camera = current.dji.session
        fun step(detail: String, action: String? = null, run: (() -> Unit)? = null) {
            gripSetupStatus.update(detail)
            gripSetupNext.visibility = if (action == null) View.GONE else View.VISIBLE
            if (action != null) gripSetupNext.update(action)
            gripSetupAction = run
        }
        when {
            !current.hasPermissions() -> step(
                "Allow Nearby devices access so OpenBridge can pair the grip and find the camera.",
                "Allow Nearby devices", ::requestBluetoothPermissions,
            )
            !current.bluetoothEnabled -> step(
                "Turn on Bluetooth to connect the grip and camera.", "Enable Bluetooth", ::enableBluetooth,
            )
            !current.active -> step(
                "Start the bridge to pair your GP-VPT3.", "Start bridge for setup", ::beginBridge,
            )
            current.sonyPairingNameChanging -> step("Applying the grip’s Bluetooth name before pairing.")
            current.sonyPairingWindowState == SonyPairingGate.WindowState.OPEN -> step(
                "Set the GP-VPT3 to ZOOM, hold MOVIE + C1 for 3 seconds, then release. Accept Android’s Pair prompt if shown.",
            )
            !paired -> step("Pair your Sony GP-VPT3 with this phone.", "Pair GP-VPT3") {
                showGripPairingInstructions(0)
            }
            !current.remoteActionsArmed -> step("Release the pairing buttons and wait for the grip to finish connecting.")
            gripSetupListening -> step(
                "Press and release MOVIE once. Assignments stay paused during this check.",
                "Stop button test", ::stopGripSetupListening,
            )
            !gripSetupVerified -> step(
                "The grip is paired. Check that OpenBridge receives its record button.",
                "Test MOVIE button",
            ) {
                if (current.inputIdentificationActive) {
                    openInputTest()
                } else if (current.startInputIdentification()) {
                    gripSetupListening = true
                } else {
                    profileFileMessage(current.remoteFeedback.ifBlank { "Couldn’t start the button test. Try again." })
                }
                render()
            }
            camera.auth in setOf(DjiSession.Auth.WAITING_CAMERA, DjiSession.Auth.REPLYING) -> step(
                "Grip button received. Confirm the connection code on your DJI camera.",
            )
            !cameraReady && current.dji.hasOpenGatt -> step(
                "Grip button received. Waiting for the camera’s shooting status.",
                "Choose camera",
            ) { showSavedCameraPicker() }
            !cameraReady -> step("Grip button received. Turn on your Action 6 and select it.", "Add camera") {
                showDeviceGuide(DeviceGuideIds.DJI)
                showSavedCameraPicker()
            }
            !camera.inVideoMode -> step(
                "Camera ready. Select Video mode to test recording.", "Select Video mode",
            ) { current.selectVideoMode() }
            current.remoteProfile != RemoteProfile.CAMERA ||
                current.mapping(SonyKey.MOVIE) != MappingAction.TOGGLE_RECORDING ||
                current.sonyTakeMacro(SonyKey.MOVIE) != null ||
                current.sonyRideMarkerKey == SonyKey.MOVIE ||
                current.gripCameraTarget(SonyKey.MOVIE)?.let { it != current.dji.controlCamera?.address } == true ->
                step("Camera ready. Your active profile uses a different MOVIE assignment.", "Review MOVIE in Remote") {
                    selectPage("Buttons")
                }
            camera.recording == Recording.RECORDING -> step("Recording. Press MOVIE again to stop.")
            camera.recording != Recording.IDLE || camera.busy || camera.firmwareBusy ->
                step("Wait for the camera to finish and report that it’s idle.")
            else -> step(
                "Ready to record. Press MOVIE once to start and again to stop.",
                "Finish setup", ::finishGripSetup,
            )
        }
    }

    private fun chooseSonyPairingName(onSelected: () -> Unit = {}) {
        val selected = if (preferences.getBoolean("sony_name", false)) 1 else 0
        val choices = arrayOf("Phone name", "Sony camera name (ILCE-6400)")
        MaterialAlertDialogBuilder(this).setTitle("Grip pairing name")
            .setSingleChoiceItems(choices, selected) { dialog, index ->
                preferences.edit().putBoolean("sony_name", index == 1).apply()
                dialog.dismiss()
                render()
                onSelected()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun showSonyPairing() {
        if (service?.active != true) {
            MaterialAlertDialogBuilder(this).setTitle("Start the bridge to pair")
                .setMessage("After the bridge starts, tap Pair remote on the Sony grip card.")
                .setPositiveButton("Start bridge") { _, _ -> beginBridge() }
                .setNeutralButton("Guided setup") { _, _ -> startGripSetup() }
                .setNegativeButton("Cancel", null).show()
            return
        }
        MaterialAlertDialogBuilder(this).setTitle("Choose your Sony remote")
            .setItems(arrayOf("GP-VPT3 / RMT-VP2", "GP-VPT2BT", "RMT-P1BT")) { _, index ->
                showGripPairingInstructions(index)
            }
            .setNeutralButton("Guided setup") { _, _ -> startGripSetup() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun showGripPairingInstructions(index: Int) {
        val models = arrayOf("GP-VPT3 / RMT-VP2", "GP-VPT2BT", "RMT-P1BT")
        val instructions = arrayOf(
            "Set the switch to ZOOM. Hold MOVIE + C1 for 3 seconds.",
            "Unlock the grip. Hold PHOTO + zoom T for 7 seconds.",
            "Unlock the remote. Hold Shutter/REC + focus/zoom (+ or −) for 7 seconds.",
        )
        MaterialAlertDialogBuilder(this).setTitle("Pair ${models[index]}")
                .setMessage("Turn off the Sony camera. Tap Start pairing, then follow these steps within 60 seconds.\n\n" +
                    instructions[index] + "\n\nRelease when the indicator flashes. Confirm Android’s pairing prompt if shown.")
                .setPositiveButton("Start pairing") { _, _ ->
                    service?.pairSony { message ->
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                        }
                    }
                    render()
                }
                .setNeutralButton("Bluetooth name") { _, _ -> chooseSonyPairingName { showGripPairingInstructions(index) } }
                .setNegativeButton("Cancel", null).show().apply {
                    getButton(AlertDialog.BUTTON_POSITIVE).apply { id = R.id.btn_start_pairing; isAllCaps = false }
                    getButton(AlertDialog.BUTTON_NEGATIVE).isAllCaps = false
                }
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
        val adapter = LegacyDeviceRegistrations.djiAdapter
        showDeviceDiscovery(DeviceRole.OUTPUT, openScan = adapter, reconfigure = adapter.takeIf { freshPairing.isChecked })
    }

    private fun modeLabel(mode: Int?) = when(mode) { 0x38 -> "Panoramic video"; 0x3F -> "Panoramic photo"; 1 -> "Video"; 5 -> "Photo"; 0 -> "Slow motion"; 2 -> "Timelapse"; 10 -> "Hyperlapse"; 40 -> "SuperNight"; else -> "Camera" }
    private fun TextView.update(value: String) { if(text.toString() != value) text = value }
    private fun render() {
        val s = service ?: return
        val devices = s.registeredDevices()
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
        renderGripSetup(s, ready)
        val movieTogglesCamera = s.sonyGripReady && s.remoteProfile == RemoteProfile.CAMERA &&
            s.mapping(SonyKey.MOVIE) == MappingAction.TOGGLE_RECORDING
        val showDjiControls = s.active && bridgeOwnsCamera &&
            (s.dji.connected || controlCameraName != null || s.dji.waking)
        djiControls.visibility = if (showDjiControls) View.VISIBLE else View.GONE
        val title = when {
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
        cameraState.update(title)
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
        cameraStateHint.update(when {
            s.dji.waking -> "Sending a short wake signal. Wait for fresh camera status before recording."
            camera.sleepPending -> "Waiting for the sleep response and camera power status."
            camera.auth in setOf(DjiSession.Auth.WAITING_CAMERA,DjiSession.Auth.REPLYING) ->
                "Confirm code %04d on %s.".format(s.dji.verificationCode, controlCameraName ?: "the camera screen")
            camera.auth != DjiSession.Auth.AUTHORIZED -> s.dji.link
            sleeping -> "Power on the camera, then select Reconnect camera."
            !fresh -> "Keep the camera awake. Refresh status in Camera settings or reconnect."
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
        cameraFacts.visibility = if (fresh) View.VISIBLE else View.GONE
        cameraFacts.update(if(fresh && status != null) "%s  ·  %02d:%02d  ·  Battery %s".format(mode,status.seconds/60,status.seconds%60,if(status.battery in 0..100) "${status.battery}%" else "unknown") + (if(preview != null) "\nPreview: ${modeLabel(preview)}" else "") else "Recording state is unknown until fresh camera status arrives.")
        cameraAction.update(when {
            !ready -> "Camera not ready"
            sleeping -> "Camera asleep"
            photo -> "Take photo"
            status?.state == 3 -> "Stop capture"
            camera.inVideoMode -> "Start recording"
            else -> "Capture in current mode"
        })
        cameraAction.visibility = if (ready) View.VISIBLE else View.GONE
        cameraMode.visibility = if (ready) View.VISIBLE else View.GONE
        cameraAction.isEnabled = ready && !s.dji.waking && !camera.busy && !camera.firmwareBusy &&
            status?.mode !in setOf(0x1A,0x23) && (idle || (!photo && status?.state == 3))
        shutterVideo.isEnabled = s.extendedControls
        sonyRockerControls.visibility = if (s.pairedSonyGrip) View.VISIBLE else View.GONE
        cameraProfileControls.visibility = if (s.pairedSonyGrip && s.remoteProfile == RemoteProfile.CAMERA) View.VISIBLE else View.GONE
        if(selectedPage == "Buttons") remoteProfiles.render(s)
        if (selectedPage == "Bridge") {
            val detail = deviceView as? DeviceView.Saved
            if (deviceSection == DeviceSection.OUTPUTS && detail != null && devices[AndroidPhoneDevice.ref]?.id == detail.id) {
                remoteProfiles.renderPhoneOutputs(s, devices)
            }
            renderDeviceView(s, devices)
        }
        remoteProfiles.refreshPairedControls()
        casioSetup.render()
        deviceDiscovery.refresh()
        if (selectedPage == "Activity") renderInputIdentification(s, devices)
        if(selectedPage == "Sessions") rideSessions.renderRoutine(s)
        if(selectedPage == "Routines") remoteProfiles.renderRoutines(s)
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
        djiStatus.update(controlCameraName?.takeIf { it != s.dji.savedCamera?.name }
            ?.let { "$bluetoothStatus · $it" } ?: bluetoothStatus)
        djiStatus.visibility = if (s.active && !showDjiControls) View.VISIBLE else View.GONE
        pairRemote.isEnabled = s.active && !s.sonyPairingNameChanging
        sonyPairingNameButton.update(when {
            s.sonyPairingNameChanging -> "Changing Bluetooth name…"
            preferences.getBoolean("sony_name", false) -> "Grip pairing name · ILCE-6400"
            else -> "Grip pairing name · Phone name"
        })
        sonyPairingNameButton.isEnabled = !s.sonyPairingNameChanging
        refreshSonyReconnect.visibility = if (s.active && sonyBonded && !s.sonyConnected && s.remoteActionsArmed) {
            View.VISIBLE
        } else View.GONE
        refreshSonyReconnect.isEnabled = !s.sonyState.startsWith("Refreshing")
        sonyPairingCountdown.update(sonyUi.countdown)
        sonyPairingCountdown.visibility = if(sonyUi.countdown.isNotEmpty()) View.VISIBLE else View.GONE
        sonyPairingHint.update(sonyUi.guidance)
        val saved = s.dji.savedCamera
        savedName.update(controlCameraName ?: saved?.name.orEmpty())
        savedName.visibility = if (savedName.text.isEmpty()) View.GONE else View.VISIBLE
        val zoom = s.zoomState
        zoomTestStatus.update(zoom.message + (zoom.zoomHundredths?.let { "\nCamera reports %.2f×".format(it/100.0) } ?: ""))
        zoomTestStart.isEnabled = ready && idle && status?.mode==1 && camera.profile?.id==0xFF55 &&
            !camera.busy && !camera.firmwareBusy && !s.dji.waking && !zoom.active
        zoomTestClose.isEnabled = zoom.active && !zoom.closing
        zoomIn.isEnabled = zoom.ready && (zoom.zoomHundredths ?: 200)<200
        zoomOut.isEnabled = zoom.ready && (zoom.zoomHundredths ?: 100)>100
        zoomReset.isEnabled = zoom.ready && zoom.zoomHundredths!=100
        cameraHint.update(when {
            !s.active -> "Start bridge in the header to connect a DJI camera."
            !bridgeOwnsCamera -> "Camera controls are paused."
            !showDjiControls && s.cameraSetupError != null -> s.cameraSetupError.orEmpty()
            !showDjiControls && s.dji.link.startsWith("Error:") -> s.dji.link
            !showDjiControls && saved == null -> "Choose a camera to pair and save it."
            !showDjiControls -> "Reconnect the saved camera when you’re ready."
            else -> ""
        })
        cameraHint.visibility = if (cameraHint.text.isEmpty()) View.GONE else View.VISIBLE
        sleepCamera.isEnabled = ready && idle && !camera.busy && !camera.firmwareBusy && !s.dji.waking
        reconnect.isEnabled = s.active && saved != null && owner in setOf(CameraSessionOwnership.Owner.BRIDGE,CameraSessionOwnership.Owner.RESTORING_BRIDGE)
        chooseCamera.isEnabled = bridgeOwnsCamera && s.active
        val detail = deviceView as? DeviceView.Saved
        val canReconnect = detail == null || devices[djiRef(saved?.address)]?.id == detail.id
        reconnect.visibility = if (s.active && saved != null && !ready && canReconnect) View.VISIBLE else View.GONE
        sonyWifiPanel.render(s.sonyWifi)
        val instaConnected = s.insta360.key != null
        insta360Status.update(s.insta360.status)
        insta360Connect.update(if (instaConnected) "Disconnect X4" else "Check X4 connection")
        insta360Connect.isEnabled = !s.insta360.busy
        insta360WifiSettings.visibility = if (instaConnected || s.insta360.busy) View.GONE else View.VISIBLE
        val second = s.secondaryCamera
        val secondOpen = second?.hasOpenGatt == true
        val secondAvailable = s.availableSecondaryCameras.isNotEmpty()
        val secondName = second?.controlCameraName
        val secondConnected = second?.connected == true
        val managingDji = deviceView == DeviceView.Guide(DeviceGuideIds.DJI)
        secondDjiOutput.visibility = if (managingDji && (secondConnected || secondAvailable || secondOpen))
            View.VISIBLE else View.GONE
        chooseCamera.visibility = if (s.active && managingDji) View.VISIBLE else View.GONE
        secondaryCameraStatus.update(when {
            secondName != null && second?.session?.auth == DjiSession.Auth.AUTHORIZED -> "$secondName · Connected"
            secondName != null -> "$secondName · ${second?.link}"
            second?.link?.startsWith("Error:") == true -> second.link
            secondAvailable -> "Choose a saved camera for pinned gamepad actions."
            else -> "Save another camera to connect it here."
        })
        secondaryCameraButton.update(if (secondOpen) "Disconnect second camera" else "Connect second camera")
        secondaryCameraButton.isEnabled = bridgeOwnsCamera && s.active && (secondOpen || secondAvailable)
        val phoneNameNeedsRestoring = s.nameRestorePending
        restoreName.visibility = if (phoneNameNeedsRestoring) View.VISIBLE else View.GONE
        restoreName.isEnabled = !s.active
        updateBridgeHeader()
        lastButton.update(s.lastButton); lastCommand.update(when(s.remoteProfile) {
            RemoteProfile.CAMERA -> camera.lastCommand
            RemoteProfile.COMBINED -> s.combinedFeedback
            else -> s.remoteFeedback
        })
        assignmentResultsButton.visibility = if (s.latestAssignment != null) View.VISIBLE else View.GONE
        refreshAssignmentResults?.invoke()
        if (selectedPage == "Activity") details.update(buildString {
            append(s.radio)
            if (s.savedSonyGrip) append("\nGrip: ${s.sonyState}")
            if (s.dji.savedCameras.isNotEmpty() || s.dji.controlCamera != null) {
                append("\nCamera: ${s.dji.link}\nAuthorization: ${camera.auth}\nRecording: ${camera.recording}")
            }
            append("\nMapped actions: ${if (s.remoteActionsArmed) "Enabled" else "Paused"}")
        })
        if(logView.visibility == View.VISIBLE) logView.update(s.logs.lines().takeLast(65).joinToString("\n"))
    }
    private val refresh = object : Runnable { override fun run() { render(); handler.postDelayed(this,500) } }
    override fun onResume() {
        super.onResume()
        appearanceButton.text = "Appearance · ${Appearance.current(this).label}"
        activityResumed = true
        gamepadInput?.focus(hasWindowFocus())
        service?.shortcutActivityVisible = true
        service?.resumeDesktop()
        BridgeControls.showIdleNotification(this)
        startupLog("Bridge Activity event=FOREGROUND startup_requested=false")
        handler.post(refresh)
    }

    override fun onPause() {
        deviceDiscovery.pause()
        bleInspector.close()
        stopGripSetupListening()
        cameraderieLaunchRequest = null
        activityResumed = false
        gamepadInput?.focus(false)
        service?.stopGamepadInput()
        service?.shortcutActivityVisible = false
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
        if (requestCode == 10) {
            BridgeControls.invalidateIdleNotification(this)
        }
        startupLog("Bridge Activity event=PERMISSION_RESULT request_code=$requestCode startup_requested=false")
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("page", selectedPage)
        outState.putString("devices_section", deviceSection.name)
        outState.putString("device_detail_id", (deviceView as? DeviceView.Saved)?.id?.value)
        outState.putString("device_guide", (deviceView as? DeviceView.Guide)?.id)
        outState.putBoolean("grip_setup_active", gripSetupActive)
        outState.putBoolean("grip_setup_verified", gripSetupVerified)
        rideSessions.save(outState)
        outState.putBoolean("setup", setupExpanded)
        outState.putBoolean("bridge_setup_hint", showBridgeSetupHint)
        outState.putString("log_export_token", exportToken)
        outState.putByteArray("profile_export_bytes", profileExportBytes)
        super.onSaveInstanceState(outState)
    }
    @Deprecated("Platform Activity result compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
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
    override fun onDestroy() { if (selectedPage == "Activity") stopScopedInputTest(); deviceDiscovery.close(); stopGripSetupListening(); if (::casioSetup.isInitialized) casioSetup.close(); sonyWifiPanel.close(); activityResumed = false; gamepadInput?.close(); startupLog("Bridge Activity event=DESTROY changing_configuration=$isChangingConfigurations startup_requested=false"); handler.removeCallbacksAndMessages(null); cameraModeDialog?.dismiss(); assignmentResultsDialog?.dismiss(); if(bound) unbindService(connection); super.onDestroy() }
}
