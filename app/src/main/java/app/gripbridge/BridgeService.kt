package app.gripbridge

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.bluetooth.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.hardware.input.InputManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.*
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.Observer
import app.gripbridge.ble.*
import app.gripbridge.gallery.ble.GalleryBleRelease
import app.gripbridge.core.*
import app.gripbridge.insta360.Insta360Camera
import app.gripbridge.insta360.X4Preset
import app.gripbridge.interop.AndroidHidRegistrations
import app.gripbridge.interop.AndroidPhoneDevice
import app.gripbridge.interop.DeviceActionAdapter
import app.gripbridge.interop.DeviceActionAdapters
import app.gripbridge.interop.ControlId
import app.gripbridge.interop.ControlTest
import app.gripbridge.interop.Action as DeviceAction
import app.gripbridge.interop.ActionCapability
import app.gripbridge.interop.ActionId
import app.gripbridge.interop.Assignment
import app.gripbridge.interop.AssignmentEngine
import app.gripbridge.interop.AssignmentExecution
import app.gripbridge.interop.ActionReceipt
import app.gripbridge.interop.AssignmentHistory
import app.gripbridge.interop.ActionRequest
import app.gripbridge.interop.DeviceAssignments
import app.gripbridge.interop.Device
import app.gripbridge.interop.DeviceRef
import app.gripbridge.interop.Trigger
import app.gripbridge.interop.ControllerAssignmentSlot
import app.gripbridge.interop.DeviceId
import app.gripbridge.interop.DeviceDirectory
import app.gripbridge.interop.DeviceIdentityPreferences
import app.gripbridge.interop.DeviceRegistry
import app.gripbridge.interop.DjiAssignmentRouting
import app.gripbridge.interop.LegacyInputEvents
import app.gripbridge.interop.MediaAssignmentRouting
import app.gripbridge.interop.MediaEndpointKind
import app.gripbridge.interop.ObsRecordingAction
import app.gripbridge.interop.CameraOperation
import app.gripbridge.interop.WifiCameraBookmarks
import app.gripbridge.interop.WifiCameraKind
import app.gripbridge.interop.WifiCameraRouting
import app.gripbridge.interop.GadgetbridgeRegistration
import app.gripbridge.interop.InputEvent
import app.gripbridge.interop.RoutineAssignmentRouting
import app.gripbridge.interop.RoutineLaunchResult
import app.gripbridge.interop.RoutinePlan
import app.gripbridge.interop.RoutineStep
import app.gripbridge.interop.SavedOutputDevices
import app.gripbridge.interop.SavedMicrophone
import app.gripbridge.interop.SavedComputers
import app.gripbridge.interop.MicrophoneAction
import app.gripbridge.interop.LegacyDeviceRegistrations
import app.gripbridge.gallery.CameraSessionOwnership
import app.gripbridge.mic.DjiMicUsb
import app.gripbridge.mic.DjiMicUsbProtocol
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import app.gripbridge.gallery.GalleryController
import app.gripbridge.gallery.GalleryConnectFlow
import app.gripbridge.gallery.GalleryQueueNotificationCommand
import app.gripbridge.gallery.GalleryPreflight
import app.gripbridge.zoom.DumlZoomController
import app.gripbridge.remote.AndroidGamepadInput
import app.gripbridge.remote.AndroidMediaOutput
import app.gripbridge.remote.RoutineAlarm
import app.gripbridge.remote.SPOTIFY_PACKAGE
import app.gripbridge.sony.SONY_CAMERA_PREFIX
import app.gripbridge.sony.SonyCameraIdentity
import app.gripbridge.sony.SonyCapture
import app.gripbridge.sony.SonyRemoteConnection
import app.gripbridge.sony.sonyCapture
import app.gripbridge.sony.withSonyPhotoMapping
import app.gripbridge.remote.CasioWatchInput
import app.gripbridge.remote.CasioHandsFreeService
import app.gripbridge.remote.CasioPhoneShortcuts
import app.gripbridge.remote.GadgetbridgeGesture
import app.gripbridge.remote.GadgetbridgeInput
import app.gripbridge.remote.DesktopHidOutput
import app.gripbridge.remote.NamedRemoteProfiles
import app.gripbridge.sessions.RideSessionService
import app.gripbridge.remote.PortableRemoteProfile
import app.gripbridge.remote.ObsAction
import app.gripbridge.remote.ObsAddress
import app.gripbridge.remote.ObsOutput
import app.gripbridge.remote.ObsSettings
import app.gripbridge.remote.PhoneControlOutput
import app.gripbridge.remote.TaskerOutput
import app.gripbridge.remote.WakeOnLanTarget
import java.util.concurrent.atomic.AtomicBoolean
import org.avmedia.gshockapi.io.IO.WatchButton

internal const val EXTRA_DISCOVERED_CAMERA = "app.gripbridge.extra.DISCOVERED_CAMERA"
internal const val EXTRA_CONFIRM_CAMERA_AGAIN = "app.gripbridge.extra.CONFIRM_CAMERA_AGAIN"

@SuppressLint("MissingPermission")
class BridgeService : Service() {
    internal var cameraSetupError: String? = null
        private set

    inner class LocalBinder : Binder() { val service get() = this@BridgeService }
    private val binder = LocalBinder()
    private val handler = Handler(Looper.getMainLooper())
    private val decoder = SonyCommandDecoder()
    private val galleryInput = SonyGalleryInputFence()
    private var galleryController: GalleryController? = null
    private var zoomController: DumlZoomController? = null
    val zoomState get() = zoomController?.state ?: DumlZoomController.State()
    fun startZoomTest() = safely {
        val zoom=zoomController ?: DumlZoomController(this).also { zoomController=it }
        zoom.start()
    }
    fun closeZoomTest() = safely { zoomController?.finish() }
    fun stepZoom(delta: Int) = safely { zoomController?.step(delta) }
    fun resetZoom() = safely { zoomController?.resetZoom() }
    val galleryState get() = galleryController?.state ?: GalleryConnectFlow.State()
    val galleryMediaState get() = galleryController?.mediaState
    fun loadGalleryMedia() = galleryController?.loadMedia() ?: false
    internal val renewingGalleryMedia get() = galleryController?.renewingMedia == true
    internal val resumingGalleryQueue get() = galleryController?.resumingQueueAfterRenewal == true
    internal val galleryQueueTotalPercent get() = galleryController?.queueTotalPercent
    internal fun stopGalleryScanForDownloads() = galleryController?.stopScanningForDownloads() == true
    fun cancelGalleryMedia() { galleryController?.cancelMedia() }
    fun armGalleryMediaCapture() = galleryController?.armMediaCapture() ?: false
    fun galleryMediaPreview(item:app.gripbridge.gallery.media.GalleryMediaCatalog.Located) = galleryController?.mediaPreview(item)
    internal fun galleryClip(item:app.gripbridge.gallery.media.GalleryMediaCatalog.Located) = galleryController?.recordedClip(item)
    internal fun setGalleryFavourite(item:app.gripbridge.gallery.media.GalleryMediaCatalog.Located,on:Boolean) =
        galleryController?.setFavourite(item,on) ?: false
    internal fun checkGalleryFavourites()=galleryController?.checkFavourites() ?: false
    internal fun cancelGalleryFavourites() { galleryController?.cancelFavourites() }
    internal fun canDeleteGalleryFile(item:app.gripbridge.gallery.media.GalleryMediaCatalog.Located) =
        galleryController?.canDelete(item)==true
    internal fun deleteGalleryFile(item:app.gripbridge.gallery.media.GalleryMediaCatalog.Located) =
        galleryController?.deleteFile(item)==true
    fun importGalleryOriginal(item:app.gripbridge.gallery.media.GalleryMediaCatalog.Located,folder:android.net.Uri?=null,companion:Boolean=false) = galleryController?.importOriginal(item,folder,companion) ?: false
    internal fun exportGalleryVideo(item:app.gripbridge.gallery.media.GalleryMediaCatalog.Located,edit:app.gripbridge.gallery.media.GalleryVideoEdit) =
        galleryController?.importOriginal(item,edit=edit) ?: false
    internal fun enqueueGalleryOriginals(items:List<app.gripbridge.gallery.media.GalleryMediaCatalog.Located>) = galleryController?.enqueue(items)
    internal fun galleryQueueItems() = gallery().queueItems()
    internal fun startGalleryQueue(restartId:String?=null) = galleryController?.startQueue(restartId) ?: false
    internal fun pauseGalleryQueue() { galleryController?.pauseQueue() }
    internal fun cancelGalleryQueue(ids:Set<String>) { gallery().cancelQueue(ids) }
    private fun gallery() = galleryController ?: GalleryController(this).also { galleryController = it }
    fun openCameraGallery() = gallery().connect()
    fun closeCameraGallery() { galleryController?.cancel() }
    fun retryCameraGallery() { galleryController?.retry() }
    fun reconnectGalleryFromBeginning() { galleryController?.reconnectFromBeginning() }
    private val history = ArrayDeque<String>()
    private var fileLog: java.io.BufferedWriter? = null
    private var logBytes = 0L
    var active = false; private set
    internal val galleryOnly get() = false
    internal val galleryServiceActive get() = active || galleryOnly
    var sonyState = "Stopped"; private set
    var sonyConnected = false; private set
    var sonyBonded = false; private set
    var lastButton = "No incoming button"; private set
    val radio: String get() = try {
        when {
            !hasPermissions() -> "Nearby devices permission needed"
            adapter?.isEnabled != true -> "Bluetooth off"
            else -> "Bluetooth on; peripheral=${adapter?.isMultipleAdvertisementSupported == true}"
        }
    } catch (_: SecurityException) {
        "Nearby devices permission needed"
    }
    private var useSonyName = false
    private lateinit var sony: SonyPeripheral
    lateinit var dji: DjiCameraClient; private set
    internal var secondaryCamera: DjiCameraClient? = null
        private set
    internal val availableSecondaryCameras get() = dji.savedCameras.filter {
        it.address != dji.savedCamera?.address && it.address != dji.controlCamera?.address
    }
    private lateinit var coordinator: BridgeCoordinator
    private val sonyPairingCompletion = SonyPairingCompletion()
    private val deviceRegistry by lazy {
        DeviceRegistry(DeviceIdentityPreferences(getSharedPreferences("interop_devices_v1", MODE_PRIVATE)))
    }
    private val hidRegistrations by lazy {
        AndroidHidRegistrations(getSharedPreferences("android_hid_inputs_v1", MODE_PRIVATE))
    }

    private val wifiBookmarks by lazy {
        WifiCameraBookmarks(getSharedPreferences("wifi_camera_bookmarks_v1", MODE_PRIVATE))
    }

    private val localPhone by lazy {
        AndroidPhoneDevice.registration(packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_FLASH))
    }

    private val savedMicrophone by lazy {
        SavedMicrophone(getSharedPreferences("usb_receiver_bookmark_v1", MODE_PRIVATE))
    }

    private val savedComputers by lazy {
        SavedComputers(getSharedPreferences("desktop_bookmarks_v1", MODE_PRIVATE))
    }

    internal fun registeredDevices(): DeviceDirectory {
        val wifi = wifiBookmarks.snapshot()
        val legacyX4 = hasSavedX4 && wifi.none { it.ref.adapter == WifiCameraKind.INSTA360.adapter }
        val integrations = listOfNotNull(
            GadgetbridgeRegistration.saved(gadgetbridgeEnabled, configured = gadgetbridgeAction != null),
            SavedOutputDevices.obs(obsAddress),
            savedMicrophone.registration(),
            if (legacyX4) SavedOutputDevices.legacyX4() else null,
        )
        return deviceRegistry.reconcile(
            LegacyDeviceRegistrations.snapshot(sony.savedPeerAddress, casioWatchAddress, dji.savedCameras) +
                hidRegistrations.snapshot() + wifi + integrations +
                listOf(MediaAssignmentRouting.phone, localPhone) +
                savedComputers.reconcile(namedProfiles.computerSelections()) +
                RoutineAssignmentRouting.registration(routines.map {
                    it.id to (profilePrefs.getString("take_${it.id}_name", null) ?: it.label)
                }),
        )
    }

    internal fun addHidInput(descriptor: String): DeviceId? {
        val manager = getSystemService(InputManager::class.java)
        val device = AndroidGamepadInput.connectedControls(manager).singleOrNull { it.descriptor == descriptor } ?: return null
        val ref = AndroidHidRegistrations.ref(descriptor)
        return if (hidRegistrations.save(device)) registeredDevices()[ref]?.id else null
    }

    internal fun forgetHidInput(id: DeviceId): Boolean {
        val devices = registeredDevices()
        val registration = hidRegistrations.snapshot().firstOrNull { devices[it.ref]?.id == id } ?: return true
        if (!prepareRemoteChange()) return false
        hidRegistrations.remove(registration.ref)
        registeredDevices()
        releaseDesktopIfUnused()
        return true
    }

    internal fun attachedMicReceivers(): List<UsbDevice> = micUsb?.attached().orEmpty()
    private val mediaOutput by lazy { AndroidMediaOutput(this) }
    private val outputDevicePrefs by lazy { getSharedPreferences("output_devices", MODE_PRIVATE) }
    internal val hasSavedX4 get() = outputDevicePrefs.getBoolean("verified_x4", false)

    internal val insta360: Insta360Camera by lazy {
        Insta360Camera(getSystemService(android.net.ConnectivityManager::class.java)) {
            if (!hasSavedX4) outputDevicePrefs.edit().putBoolean("verified_x4", true).apply()
            rememberLinkedCamera(WifiCameraKind.INSTA360, insta360.key)
        }
    }

    internal fun forgetX4() {
        if (insta360.key == null && !insta360.busy) {
            outputDevicePrefs.edit().putBoolean("verified_x4", false).apply()
            wifiBookmarks.forget(WifiCameraKind.INSTA360)
        }
    }

    internal fun forgetSonyWifiCameras() {
        if (!sonyWifi.active) wifiBookmarks.forget(WifiCameraKind.SONY)
    }

    internal val sonyWifi: SonyRemoteConnection by lazy {
        SonyRemoteConnection(getSystemService(android.net.ConnectivityManager::class.java)) {
            markGamepadCutover()
            rememberLinkedCamera(WifiCameraKind.SONY, sonyWifi.cameraKey)
        }
    }

    internal fun gamepadCameraChoices(action: PadAction): Map<String, String> = buildMap {
        dji.savedCameras.forEach { put(it.address, it.name) }
        val sonyKey = sonyWifi.cameraKey
        val sonyAction = action.explicitCameraCapture()
        if (sonyAction != null || action.shootingMode() != null) insta360.key?.let { put(it, "Insta360 X4") }
        if (sonyKey != null && sonyAction != null && sonyWifi.supports(sonyAction)) {
            put(sonyKey, sonyWifi.cameraName)
        }
    }

    private fun PadAction.explicitCameraCapture() = when (this) {
        PadAction.TAKE_PHOTO -> SonyCapture.PHOTO
        PadAction.START_RECORDING -> SonyCapture.START
        PadAction.STOP_RECORDING -> SonyCapture.STOP
        else -> null
    }
    private fun PadAction.shootingMode() = when (this) {
        PadAction.PHOTO_MODE -> ShootingMode.PHOTO
        PadAction.VIDEO_MODE -> ShootingMode.VIDEO
        else -> null
    }

    private fun MappingAction.shootingMode() = when (this) {
        MappingAction.PHOTO_MODE -> ShootingMode.PHOTO
        MappingAction.VIDEO_MODE -> ShootingMode.VIDEO
        else -> null
    }

    private val combined = CombinedDispatch()
    internal var gamepadRevision = 0; private set
    internal var gamepadCutoverAt = SystemClock.uptimeMillis(); private set

    private fun markGamepadCutover() {
        gamepadCutoverAt = SystemClock.uptimeMillis()
        gamepadRevision++
        gamepadFeedback = ""
        phoneButtonFeedback = ""
    }
    internal var phoneButtonFeedback = ""; private set
    private var phoneButtonReceipt = 0L
    internal var gamepadFeedback = ""; private set
    private var gamepadMacro = false
    private var gamepadReceipt = 0L

    private fun controllerSlot(button: PadButton, device: DeviceId?) =
        ControllerAssignmentSlot(button, device.takeUnless { button.onScreen }).effective(profilePrefs::contains)

    private fun controllerDevice(descriptor: String): DeviceId? =
        if (hidRegistrations.contains(descriptor)) registeredDevices()[AndroidHidRegistrations.ref(descriptor)]?.id else null

    private fun controllerOverrides() = ControllerAssignmentSlot.overrides(profilePrefs.all).let { slots ->
        if (slots.isEmpty()) emptyList() else {
            val ids = registeredDevices().devices.filter { it.adapter == AndroidHidRegistrations.adapter }.map { it.id }.toSet()
            slots.filter { it.device in ids }
        }
    }

    internal fun hasControllerOverride(button: PadButton, device: DeviceId): Boolean =
        profilePrefs.contains(ControllerAssignmentSlot(button, device).action)

    internal fun resetControllerOverride(button: PadButton, device: DeviceId): Boolean {
        if (!hasControllerOverride(button, device)) return true
        if (!prepareRemoteChange()) return false
        val edit = profilePrefs.edit()
        ControllerAssignmentSlot(button, device).keys.forEach(edit::remove)
        edit.apply()
        releaseDesktopIfUnused()
        return true
    }

    internal fun gamepadAction(button: PadButton, device: DeviceId? = null): PadAction {
        val slot = controllerSlot(button, device)
        val saved = profilePrefs.getString(slot.action, null)
        return (PadAction.entries.firstOrNull { it.name == saved } ?: PadAction.UNASSIGNED)
            .withSonyPhotoMapping(profilePrefs.getString(slot.camera, null))
    }

    internal fun gamepadRoutine(button: PadButton, device: DeviceId? = null) =
        findRoutine(profilePrefs.getString(controllerSlot(button, device).routine, null))

    internal fun gamepadMediaTarget(button: PadButton, device: DeviceId? = null): PadMediaTarget {
        val saved = profilePrefs.getString(controllerSlot(button, device).playback, null)
        return PadMediaTarget.entries.firstOrNull { it.name == saved } ?: PadMediaTarget.PHONE
    }

    internal fun gamepadPhonePlayer(button: PadButton, device: DeviceId? = null) =
        profilePrefs.getString(controllerSlot(button, device).player, null)

    internal fun gamepadCameraTarget(button: PadButton, device: DeviceId? = null) =
        profilePrefs.getString(controllerSlot(button, device).camera, null)

    private fun gamepadDjiLink(target: String?) = gamepadCameraLink(target, dji, secondaryCamera) { client ->
        client.controlCamera?.address?.takeIf { client.session.auth == DjiSession.Auth.AUTHORIZED }
    }

    private data class ControllerCameraStatus(val name: String, val problem: String? = null) {
        val label get() = listOfNotNull(name, problem).joinToString(" · ")
    }

    private fun gamepadCameraStatus(action: PadAction, target: String?, link: DjiCameraClient?): ControllerCameraStatus {
        if (target.isInsta360Target()) return insta360Status(target, action.explicitCameraCapture() != null || action.shootingMode() != null)
        if (target?.startsWith(SONY_CAMERA_PREFIX) == true) return sonyWifiStatus(target, action.explicitCameraCapture())
        return djiCameraStatus(target, link)
    }

    private fun sonyWifiStatus(target: String, capture: SonyCapture?): ControllerCameraStatus {
        val name = SonyCameraIdentity.expectedFromSsid(target.removePrefix(SONY_CAMERA_PREFIX)) ?: "Sony Wi-Fi camera"
        if (sonyWifi.cameraKey != target) return ControllerCameraStatus(name, "Reconnect camera")
        val supported = capture?.let(sonyWifi::supports) == true
        return ControllerCameraStatus(sonyWifi.cameraName, if (supported) null else "Control unavailable")
    }

    private fun insta360Status(target: String?, supported: Boolean) = ControllerCameraStatus("Insta360 X4", when {
        target == null || target != insta360.key -> "Reconnect camera"
        !supported -> "Choose a photo, recording, or shooting mode action"
        else -> null
    })

    private fun wifiOperations(kind: WifiCameraKind): Set<CameraOperation> = when (kind) {
        WifiCameraKind.SONY -> SonyCapture.entries.filter(sonyWifi::supports).mapTo(mutableSetOf(), CameraOperation::from)
        WifiCameraKind.INSTA360 -> WifiCameraRouting.x4Operations
    }

    private fun rememberLinkedCamera(kind: WifiCameraKind, key: String?, capabilities: Set<CameraOperation> = wifiOperations(kind)) {
        if (key == null || capabilities.isEmpty()) return
        val label = if (kind == WifiCameraKind.SONY) sonyWifi.cameraName else kind.fallbackLabel
        wifiBookmarks.remember(kind, key, label, capabilities)
    }

    private fun routeWifiCamera(
        input: InputEvent,
        kind: WifiCameraKind,
        key: String,
        operation: CameraOperation,
        execute: ((TargetDelivery) -> Unit) -> Unit,
        onReceipt: (TargetDelivery) -> Unit,
    ) {
        val linked = when (kind) {
            WifiCameraKind.SONY -> sonyWifi.cameraKey
            WifiCameraKind.INSTA360 -> insta360.key
        }
        val capabilities = wifiOperations(kind)
        if (linked == key) rememberLinkedCamera(kind, key, capabilities)
        val devices = registeredDevices()
        val target = devices[kind.ref(key)]?.id
        if (target == null) {
            onReceipt(TargetDelivery.failed("Reconnect the assigned camera."))
            return
        }
        val connected = linked?.let { devices[kind.ref(it)]?.id }
        WifiCameraRouting.dispatch(input, target, connected, operation, capabilities, execute, onReceipt)
    }

    private fun dispatchInsta360(
        target: String, action: SonyCapture?, mode: ShootingMode?, input: InputEvent, shutterInput: ShutterInput?,
        request: ActionRequest? = null, fromRoutine: Boolean = false, finish: (TargetDelivery) -> Unit,
    ) {
        val unavailable = when {
            input.receivedAtNanos <= insta360.readyAtNanos -> "Camera connection changed. Press again."
            takeMacros.executing && !fromRoutine -> "Wait for the running routine."
            action == SonyCapture.PHOTO -> shutterInput?.let(::shutterBlock)
            else -> null
        }
        if (unavailable != null) {
            finish(TargetDelivery.failed(unavailable))
            return
        }
        val deadline = minOf(SystemClock.elapsedRealtime() + 12_000, request?.deadlineMs ?: Long.MAX_VALUE)
        val operation = mode?.let(CameraOperation::from) ?: action?.let(CameraOperation::from)
        if (operation == null) {
            finish(TargetDelivery.failed("Choose a supported X4 action."))
            return
        }
        routeWifiCamera(input, WifiCameraKind.INSTA360, target, operation,
            execute = { receipt ->
                val cancel = if (mode != null) insta360.selectMode(target, mode, deadline, receipt)
                    else insta360.capture(target, action == SonyCapture.PHOTO, action == SonyCapture.START, deadline, receipt)
                if (cancel != null) request?.onCancel(cancel)
            },
            onReceipt = finish,
        )
    }

    internal val routineCameraChoices get() = buildMap {
        dji.savedCameras.forEach { put(it.address, it.name) }
        insta360.key?.let { put(it, "Insta360 X4") }
        sonyWifi.cameraKey?.takeIf { SonyCapture.entries.any(sonyWifi::supports) }?.let { put(it, sonyWifi.cameraName) }
    }

    internal val insta360ControlsAllowed get() = active && cameraOwnership.bridgeActionsAllowed &&
        insta360.key != null && !takeMacros.executing

    internal fun selectInsta360Mode(mode: ShootingMode) {
        val target = insta360.key ?: return
        if (!insta360ControlsAllowed) return
        val operation = CameraOperation.from(mode)
        routeWifiCamera(manualCameraInput(operation), WifiCameraKind.INSTA360, target, operation,
            execute = { receipt -> insta360.selectMode(target, mode, SystemClock.elapsedRealtime() + 12_000, receipt) },
            onReceipt = { remoteFeedback = it.detail },
        )
    }

    internal fun captureInsta360(photo: Boolean, recording: Boolean) {
        val target = insta360.key ?: return
        if (!insta360ControlsAllowed) return
        val operation = if (photo) CameraOperation.PHOTO else if (recording) CameraOperation.START else CameraOperation.STOP
        routeWifiCamera(manualCameraInput(operation), WifiCameraKind.INSTA360, target, operation,
            execute = { receipt -> insta360.capture(target, photo, recording, SystemClock.elapsedRealtime() + 12_000, receipt) },
            onReceipt = { remoteFeedback = it.detail },
        )
    }

    private fun manualCameraInput(operation: CameraOperation) = LegacyInputEvents.activation(
        DeviceId("software:manual-controls"), ControlId(operation.action.value), SystemClock.elapsedRealtimeNanos(),
    )

    private fun String?.isInsta360Target() =
        this?.startsWith(app.gripbridge.insta360.Insta360Camera.PREFIX) == true

    private fun routineDjiLink(target: String?) =
        if (target == null || dji.savedCameras.any { it.address == target }) gamepadDjiLink(target) else null

    internal fun routineCameraLabel(target: String?) =
        when {
            target == null -> "Active camera"
            target.isInsta360Target() -> if (target == insta360.key) "Insta360 X4" else "Insta360 X4 · Reconnect camera"
            target.startsWith(SONY_CAMERA_PREFIX) -> if (target == sonyWifi.cameraKey) sonyWifi.cameraName
                else "${SonyCameraIdentity.expectedFromSsid(target.removePrefix(SONY_CAMERA_PREFIX)) ?: "Sony Wi-Fi camera"} · Reconnect camera"
            else -> djiCameraStatus(target, gamepadDjiLink(target)).label
        }

    private fun djiCameraStatus(target: String?, link: DjiCameraClient?): ControllerCameraStatus {
        if (target == null) return ControllerCameraStatus(activeCameraDestination())
        val saved = dji.savedCameras.firstOrNull { it.address == target }
            ?: return ControllerCameraStatus("Saved camera", "Reassignment needed")
        return if (link == null) ControllerCameraStatus(saved.name, "Reconnect camera")
        else ControllerCameraStatus(activeCameraDestination(link))
    }

    private fun gamepadPlaybackDestination(
        button: PadButton, action: PadAction, playback: PadMediaTarget?, device: DeviceId?,
    ): String = when (playback) {
        PadMediaTarget.PHONE -> when (val pin = gamepadPhonePlayer(button, device).takeIf { action.canPinPhonePlayer }) {
            null -> phonePlaybackDestination(action.media)
            else -> namedPhonePlaybackDestination(pin)
        }
        PadMediaTarget.COMPUTER -> desktopPlaybackDestination()
        else -> "No active playback target"
    }

    private fun desktopPlaybackDestination(): String {
        val name = desktopName ?: return "Computer media · $desktopTargetLabel"
        return if (desktopConnected) name else "$name · Reconnect computer"
    }

    internal fun spotifyPlaybackDestination() = namedPhonePlaybackDestination(SPOTIFY_PACKAGE)

    private fun namedPhonePlaybackDestination(player: String): String {
        if (player == PHONE_PLAYER_REASSIGN) return "Phone media · Reassign player"
        val name = if (player == SPOTIFY_PACKAGE) "Spotify" else mediaTargetLabel(player)
        return when {
            !mediaAccessGranted -> "$name · Allow Android media access"
            player !in mediaTargets() -> "$name · Start this player"
            else -> name
        }
    }

    private fun phonePlaybackDestination(action: MediaMappingAction?, player: String? = mediaTarget): String =
        when (action) {
            MediaMappingAction.UNASSIGNED -> ""
            MediaMappingAction.RESUME_LAST -> "Last phone player"
            MediaMappingAction.LIKE_TRACK -> spotifyPlaybackDestination()
            else -> player?.let(::namedPhonePlaybackDestination)
                ?: if (action == MediaMappingAction.PLAY || action == MediaMappingAction.PLAY_PAUSE)
                    "Android media player" else "Phone media · Choose a player"
        }

    internal fun gripMediaAssignmentDestination(action: MediaMappingAction): String =
        gripPlaybackDestination(remoteProfile, null, action)

    private fun gripPlaybackDestination(profile: RemoteProfile, mode: RockerMode?, action: MediaMappingAction?): String {
        if (action == MediaMappingAction.UNASSIGNED) return ""
        return when (profile) {
            RemoteProfile.ANDROID_MEDIA -> phonePlaybackDestination(action, if (mode == null) mediaTarget else rockerPlayer(mode))
            RemoteProfile.DESKTOP_MEDIA -> desktopPlaybackDestination()
            else -> profile.label()
        }
    }

    internal fun controllerAssignmentSummary(button: PadButton, includeRoutineDestinations: Boolean = false, device: DeviceId? = null): String? {
        val action = gamepadAction(button, device)
        if (action == PadAction.UNASSIGNED) return null
        val target = gamepadCameraTarget(button, device)
        val destination = when {
            action.usesActiveCamera -> gamepadCameraStatus(action, target, gamepadDjiLink(target)).label
            action.media != null -> gamepadPlaybackDestination(button, action, gamepadMediaTarget(button, device).resolve(remoteProfile), device)
            action == PadAction.RUN_ROUTINE -> gamepadRoutine(button, device)?.let { routine ->
                if (includeRoutineDestinations) "${routineName(routine)}\n${routineDestinations(routine)}" else routineName(routine)
            } ?: "Choose a routine"
            includeRoutineDestinations && action == PadAction.START_TAKE -> routineDestinations(TakeMacro.START.routine)
            includeRoutineDestinations && action == PadAction.STOP_TAKE -> routineDestinations(TakeMacro.STOP.routine)
            else -> action.target
        }
        return "${button.label} · ${action.label}\n$destination"
    }

    internal fun setGamepadAction(
        button: PadButton, action: PadAction, routine: RoutineRef? = null,
        mediaTarget: PadMediaTarget? = null, cameraAddress: String? = null, phonePlayer: String? = null,
        device: DeviceId? = null,
    ): Boolean {
        val slot = ControllerAssignmentSlot(button, device)
        if (device != null && (button.onScreen || registeredDevices().devices.none {
                it.id == device && it.adapter == AndroidHidRegistrations.adapter
            })) {
            remoteFeedback = "This input is no longer saved."
            return false
        }
        val selectedRoutine = when (action) {
            PadAction.RUN_ROUTINE -> routine
            PadAction.START_TAKE -> TakeMacro.START.routine
            PadAction.STOP_TAKE -> TakeMacro.STOP.routine
            else -> null
        }
        if ((!button.onScreen || routineDeviceActions(selectedRoutine?.id).isNotEmpty()) &&
            !canAssignRoutine(slot.routine, selectedRoutine)) return false
        if (action == PadAction.RUN_ROUTINE && routine !in routines) {
            remoteFeedback = "Choose an available routine."
            return false
        }
        if (phonePlayer != null && (!action.canPinPhonePlayer ||
                mediaTarget !in setOf(null, PadMediaTarget.PHONE) || phonePlayer !in mediaTargets())) {
            remoteFeedback = "Start the selected media app and choose it again."
            return false
        }
        if (cameraAddress != null && (!action.usesActiveCamera || cameraAddress !in gamepadCameraChoices(action))) {
            remoteFeedback = "That camera control is unavailable. Choose another camera or reconnect it."
            return false
        }
        if (!prepareRemoteChange()) return false
        profilePrefs.edit().putString(slot.action, action.name)
            .putString(slot.routine, routine?.id)
            .putString(slot.playback, mediaTarget?.name)
            .putString(slot.camera, cameraAddress)
            .putString(slot.player, phonePlayer).apply()
        releaseDesktopIfUnused()
        return true
    }

    internal fun observeGamepad(detail: String, descriptor: String? = null) {
        if (inputIdentificationActive) {
            identifyInput(detail, source = descriptor?.let(::controllerDevice))
            return
        }
        gamepadReceipt++
        gamepadFeedback = detail
    }

    internal fun onGamepadModeChanged() {
        markGamepadCutover()
        stopGamepadInput()
    }

    internal fun stopGamepadInput() {
        gamepadReceipt++
        cancelDeviceAssignments("Controller input ended. Outcome unknown.", ShutterInput.GAMEPAD)
        if (gamepadMacro) takeMacros.cancel("Gamepad disconnected or lost focus. Press again when ready.")
        dji.discardUnsentGamepadActions()
        secondaryCamera?.discardUnsentGamepadActions()
        sonyWifi.cancelCapture(gamepadOnly = true)
    }

    internal fun pressPhoneButton(button: PadButton) {
        if (!button.onScreen) return
        val phone = registeredDevices()[AndroidPhoneDevice.ref]?.id
        dispatchButton("Phone", button, false, SystemClock.uptimeMillis(), phone)
    }

    internal fun phoneButtonAssignment(button: PadButton): List<DeviceAction> = registeredDevices()[AndroidPhoneDevice.ref]
        ?.let { deviceAssignment(triggerForController(it.id, button)) }.orEmpty()

    private fun controllerIdentityIsShared(descriptor: String): Boolean {
        val manager = getSystemService(InputManager::class.java)
        return AndroidGamepadInput.connectedControls(manager).count { it.descriptor == descriptor } > 1
    }

    internal fun supportsDeviceAssignments(device: Device) = device.capabilities.controls.isNotEmpty()

    internal fun deviceAssignment(trigger: Trigger): List<DeviceAction> =
        DeviceAssignments.decode(profilePrefs.getString(DeviceAssignments.key(trigger),
            profilePrefs.getString(DeviceAssignments.legacyKey(trigger), null)))

    private fun registeredAssignmentEntries(includeDisabledInputs: Boolean = true): Map<String, List<DeviceAction>> {
        val values = profilePrefs.all
        val keys = DeviceAssignments.localKeys(values)
        if (keys.isEmpty()) return emptyMap()
        val registered = registeredDevices().devices.filter { includeDisabledInputs || it.enabled }
            .mapTo(mutableSetOf(), Device::id)
        return keys.filter { DeviceAssignments.source(it) in registered }
            .associateWith { DeviceAssignments.decode(values[it] as? String) }
    }

    private fun registeredAssignments(): List<DeviceAction> = registeredAssignmentEntries().values.flatten()

    internal fun availableDeviceActions(trigger: Trigger): Map<Device, List<ActionCapability>> {
        val current = setOf(DeviceAssignments.key(trigger), DeviceAssignments.legacyKey(trigger))
        val used = if (shareRoutinesAcrossRemotes) emptySet() else occupiedDeviceActions(current)
        val availableRoutines = availableSharedActions(current).mapTo(mutableSetOf()) {
            RoutineAssignmentRouting.actionId(it.id)
        }
        return DeviceAssignments.endpoints(registeredDevices().devices).mapValues { (target, capabilities) ->
            if (target.adapter == RoutineAssignmentRouting.ref.adapter) {
                capabilities.filter { it.id in availableRoutines && DeviceAction(target.id, it.id) !in used }
            } else {
                capabilities.filter { DeviceAction(target.id, it.id) !in used }
            }
        }.filterValues { it.isNotEmpty() }
    }

    internal fun setDeviceAssignment(trigger: Trigger, actions: List<DeviceAction>): Boolean {
        val devices = registeredDevices()
        val source = devices.find(trigger.device)
        if (source == null || !supportsDeviceAssignments(source) || DeviceAssignments.control(source, trigger) == null) {
            remoteFeedback = "The input control is no longer available."
            return false
        }
        if (actions.size > DeviceAssignments.MAX_OUTPUTS || actions.distinctBy { it.device }.size != actions.size) {
            remoteFeedback = "Select one action per output."
            return false
        }
        val previous = deviceAssignment(trigger)
        if (previous == actions) return true
        val routineTarget = devices[RoutineAssignmentRouting.ref]?.id
        val expanded = actions.flatMap { action ->
            if (routineTarget != null && action.device == routineTarget) {
                routineDeviceActions(RoutineAssignmentRouting.routineId(action.id)).toList()
            } else listOf(action)
        }
        if (expanded.size != expanded.toSet().size) {
            remoteFeedback = "An action already runs in a routine on this input."
            return false
        }
        val added = actions - previous.toSet()
        if (added.any { action -> devices.find(action.device)?.capabilities?.actions?.none {
                it.id == action.id && !it.requiresConfiguration
            } != false }) {
            remoteFeedback = "A selected output no longer offers its action."
            return false
        }
        val available = availableDeviceActions(trigger).entries.associate { (device, capabilities) ->
            device.id to capabilities.mapTo(mutableSetOf(), ActionCapability::id)
        }
        if (added.any { available[it.device]?.contains(it.id) != true }) {
            remoteFeedback = "An action is already assigned to another input."
            return false
        }
        if (!prepareRemoteChange()) return false
        profilePrefs.edit().remove(DeviceAssignments.legacyKey(trigger))
            .putString(DeviceAssignments.key(trigger), actions.takeIf { it.isNotEmpty() }?.let(DeviceAssignments::encode))
            .apply()
        releaseDesktopIfUnused()
        return true
    }

    internal var deviceAssignmentFeedback = ""; private set
    private val assignmentHistory = AssignmentHistory()
    internal val latestAssignment get() = assignmentHistory.latest
    internal fun recentAssignments() = assignmentHistory.recent()

    private var assignmentRun = 0L
    private val assignmentRuns = mutableMapOf<ShutterInput?, Long>()
    private val activeAssignments = mutableMapOf<AssignmentExecution, ShutterInput?>()

    private fun cancelDeviceAssignments(reason: String, origin: ShutterInput? = null) {
        if (origin == null) assignmentRuns.clear() else assignmentRuns.remove(origin)
        val affected = activeAssignments.filterValues { origin == null || it == origin }.keys
        for (execution in affected) execution.cancel(reason)
        if (origin == null) deviceAssignmentFeedback = ""
    }

    private data class DeviceActionOrigin(
        val input: ShutterInput?,
        val fromRoutine: Boolean = false,
        val preparedMedia: (() -> TargetDelivery)? = null,
    )

    private val deviceActions by lazy {
        DeviceActionAdapters<DeviceActionOrigin, ActionReceipt>(mapOf(
            MediaEndpointKind.PHONE.adapter to DeviceActionAdapter { _, _, action, _, origin, _, complete ->
                val delivery = origin.preparedMedia?.invoke()
                    ?: MediaAssignmentRouting.mapping(action)?.let { mediaOutput.dispatch(mediaTarget, it) }
                    ?: TargetDelivery.failed("Media action unavailable.")
                complete(ActionReceipt(delivery))
            },
            MediaEndpointKind.COMPUTER.adapter to DeviceActionAdapter { _, ref, action, _, origin, _, complete ->
                val delivery = origin.preparedMedia?.invoke()
                    ?: MediaAssignmentRouting.mapping(action)?.let { desktop.prepareRoutineAction(ref.localId, it)() }
                    ?: TargetDelivery.failed("Computer media action unavailable.")
                complete(ActionReceipt(delivery))
            },
            LegacyDeviceRegistrations.djiAdapter to DeviceActionAdapter { _, ref, action, input, origin, request, complete ->
                registeredDjiAction(input, ref.localId, action, origin.input, request, complete)
            },
            WifiCameraKind.SONY.adapter to DeviceActionAdapter { device, _, action, input, origin, request, complete ->
                registeredWifiAction(input, device, action, origin, request, complete)
            },
            WifiCameraKind.INSTA360.adapter to DeviceActionAdapter { device, _, action, input, origin, request, complete ->
                registeredWifiAction(input, device, action, origin, request, complete)
            },
            AndroidPhoneDevice.ref.adapter to DeviceActionAdapter { _, _, action, _, _, _, complete ->
                val delivery = AndroidPhoneDevice.command(action)?.let(phoneControls::send)
                    ?: TargetDelivery.failed("Phone action unavailable.")
                complete(ActionReceipt(delivery, observedCompletion = true))
            },
            SavedOutputDevices.obsAdapter to DeviceActionAdapter { _, ref, action, _, _, request, complete ->
                val command = ObsRecordingAction.entries.firstOrNull { it.capability.id == action }
                if (command == null) {
                    complete(ActionReceipt(TargetDelivery.failed("OBS action unavailable.")))
                } else {
                    val cancel = sendObs(ObsAction.Recording(command.recording), request.deadlineMs, expected = ref) { delivery ->
                        complete(ActionReceipt(delivery, observedCompletion = true))
                    }
                    if (cancel != null) request.onCancel(cancel)
                }
            },
            SavedOutputDevices.microphoneAdapter to DeviceActionAdapter { _, ref, action, _, _, request, complete ->
                val command = MicrophoneAction.entries.firstOrNull { it.capability.id == action }
                if (command == null) {
                    complete(ActionReceipt(TargetDelivery.failed("USB microphone action unavailable.")))
                } else {
                    val target = routineMic?.takeIf { SavedOutputDevices.receiverRef(it.identity) == ref }
                    val task = sendMicrophoneClipping(target, command.clippingEnabled, request.deadlineMs) { delivery ->
                        complete(ActionReceipt(delivery, observedCompletion = true))
                    }
                    if (task != null) request.onCancel { task.cancel(true) }
                }
            },
            RoutineAssignmentRouting.ref.adapter to DeviceActionAdapter { _, _, action, input, origin, request, complete ->
                if (origin.fromRoutine) {
                    complete(ActionReceipt(TargetDelivery.failed("Choose a device action for this routine step.")))
                } else {
                    val routine = findRoutine(RoutineAssignmentRouting.routineId(action))
                    if (routine == null) complete(ActionReceipt(TargetDelivery.failed("Choose a saved routine.")))
                    else {
                        request.onCancel { takeMacros.cancel("Assignment interrupted.", owner = request) }
                        runTakeMacro(routine, receivedAtNanos = input.receivedAtNanos.takeIf { it > 0 },
                            gamepad = origin.input == ShutterInput.GAMEPAD, shutterInput = origin.input, sourceEvent = input,
                            executionOwner = request, onFinished = complete)?.let { complete(ActionReceipt(TargetDelivery.failed(it))) }
                    }
                }
            },
        ))
    }

    private fun runDeviceAssignment(
        input: InputEvent,
        assigned: List<DeviceAction>,
        shutterInput: ShutterInput?,
        isCurrent: () -> Boolean = { true },
        show: (String) -> Unit,
    ) {
        val devices = registeredDevices()
        val run = ++assignmentRun
        assignmentRuns[shutterInput] = run
        assignmentHistory.start(run, input, assigned, devices, System.currentTimeMillis())
        fun current() = assignmentRuns[shutterInput] == run && isCurrent()
        fun render(results: List<Pair<DeviceAction, ActionReceipt?>>) {
            val summary = results.joinToString("\n") { (action, receipt) ->
                val label = DeviceAssignments.actionLabel(devices, action)
                val state = receipt?.status?.label ?: "Waiting"
                listOfNotNull(label, state, receipt?.delivery?.detail?.takeIf(String::isNotBlank)).joinToString(" · ")
            }
            if (assignmentRun == run) deviceAssignmentFeedback = summary
            if (current()) show(summary)
        }
        lateinit var execution: AssignmentExecution
        execution = AssignmentExecution(assigned, SystemClock::elapsedRealtime, timeoutMs = { action ->
            if (devices.find(action.device)?.adapter == RoutineAssignmentRouting.ref.adapter) {
                // The routine runner keeps its own per-step deadlines and advances on bridge ticks.
                (RoutineStepKind.entries.size + RoutinePlan.MAX_DEVICE_STEPS) *
                    (MacroStepPolicy.MAX_TIMEOUT_SECONDS + 1) * 1_000L + 5_000L
            } else 15_000L
        }) { update ->
            assignmentHistory.update(run, update.results)
            if (!execution.running) activeAssignments.remove(execution)
            if (current()) {
                if (update.firstSuccess) confirmMappingDelivery(update.receipt.delivery)
                else if (update.results.all { it.second?.accepted == false }) vibrateMapping(false)
            }
            render(update.results)
        }
        activeAssignments[execution] = shutterInput
        render(execution.results())
        dispatchDeviceActions(devices, input, assigned, DeviceActionOrigin(shutterInput), execution)
    }

    private fun dispatchDeviceActions(
        devices: DeviceDirectory, input: InputEvent, assigned: List<DeviceAction>, origin: DeviceActionOrigin,
        execution: AssignmentExecution,
    ) {
        val decisions = AssignmentEngine<ActionReceipt> { id ->
            deviceActions.endpoint(devices, id, origin, execution::request)
        }.route(input, listOf(Assignment(input.trigger, assigned)), isolateDispatchFailures = true, onReceipt = execution::record)
        for ((action, outcome) in decisions) {
            when (outcome) {
                AssignmentEngine.Outcome.UNAVAILABLE -> execution.record(action, TargetDelivery.failed("The assigned device is unavailable."))
                AssignmentEngine.Outcome.UNSUPPORTED -> execution.record(action, TargetDelivery.failed("The assigned action is unavailable."))
                AssignmentEngine.Outcome.DISPATCH_FAILED -> execution.failedDispatch(action)
                else -> Unit
            }
        }
    }

    private fun registeredDjiAction(
        input: InputEvent, address: String, action: ActionId,
        shutterInput: ShutterInput?, request: ActionRequest, onReceipt: (ActionReceipt) -> Unit,
    ) {
        val client = gamepadDjiLink(address)
        val mapping = DjiAssignmentRouting.mapping(action)
        val problem = when {
            client == null -> "Reconnect the assigned camera."
            input.receivedAtNanos <= client.controlLinkOpenedAtNanos -> "Camera connection changed. Press again."
            mapping == null -> "The assigned camera action is unavailable."
            mapping == MappingAction.CAPTURE_PHOTO -> shutterInput?.let(::shutterBlock)
            else -> null
        }
        if (problem != null) {
            onReceipt(ActionReceipt(TargetDelivery.failed(problem)))
            return
        }
        checkNotNull(client)
        request.onCancel { client.discardUnsentAction(request) }
        client.remoteAction(gamepad = shutterInput == ShutterInput.GAMEPAD,
            limit = DjiCameraClient.WriteLimit(request, request.deadlineMs)) {
            val observedCompletion = DjiAssignmentRouting.observesCompletion(action, client.session.inVideoMode)
            fun receive(delivery: TargetDelivery) = onReceipt(ActionReceipt(delivery, observedCompletion))
            if (DjiAssignmentRouting.isModeAware(action)) client.session.shutterByMode(::receive)
            else coordinator.dispatchCameraAction(checkNotNull(mapping), "Assigned control", ::receive, client.session)
        }
    }

    private fun registeredWifiAction(
        input: InputEvent, device: Device, action: ActionId,
        origin: DeviceActionOrigin, request: ActionRequest, onReceipt: (ActionReceipt) -> Unit,
    ) {
        val kind = if (device.adapter == WifiCameraKind.SONY.adapter) WifiCameraKind.SONY else WifiCameraKind.INSTA360
        val key = if (kind == WifiCameraKind.SONY) sonyWifi.cameraKey else insta360.key
        val operation = CameraOperation.entries.firstOrNull { it.action == action }
        val actual = key?.let { registeredDevices()[kind.ref(it)]?.id }
        if (key == null || actual != device.id || operation == null) {
            onReceipt(ActionReceipt(TargetDelivery.failed("Reconnect the assigned camera.")))
            return
        }
        val capture = SonyCapture.entries.firstOrNull { CameraOperation.from(it) == operation }
        if (kind == WifiCameraKind.INSTA360) {
            val mode = ShootingMode.entries.firstOrNull { CameraOperation.from(it) == operation }
            dispatchInsta360(key, capture, mode, input, origin.input, request, origin.fromRoutine) { delivery ->
                onReceipt(ActionReceipt(delivery, observedCompletion = true))
            }
            return
        }
        val problem = when {
            input.receivedAtNanos <= sonyWifi.controlsReadyAtNanos -> "Camera connection changed. Press again."
            capture == null -> "The camera control is unavailable."
            capture == SonyCapture.PHOTO -> origin.input?.let(::shutterBlock)
            else -> null
        }
        if (problem != null) onReceipt(ActionReceipt(TargetDelivery.failed(problem)))
        else {
            request.onCancel { sonyWifi.cancelCapture(owner = request) }
            sonyWifi.captureOwned(key, checkNotNull(capture), origin.input == ShutterInput.GAMEPAD,
                request, request.deadlineMs) { delivery -> onReceipt(ActionReceipt(delivery)) }
        }
    }

    private fun triggerForController(device: DeviceId, button: PadButton) =
        LegacyInputEvents.activation(device, ControlId(button.name), 0).trigger

    internal fun capturesControllerButton(descriptor: String, button: PadButton): Boolean {
        if (!active) return false
        val device = controllerDevice(descriptor)
        return (device == null || !controllerIdentityIsShared(descriptor)) &&
            (gamepadAction(button, device) != PadAction.UNASSIGNED ||
                device?.let { deviceAssignment(triggerForController(it, button)).isNotEmpty() } == true)
    }

    internal fun acceptHidGamepad(name: String, descriptor: String, button: PadButton, dryRun: Boolean, eventUptimeMs: Long) {
        val device = controllerDevice(descriptor)
        if (device != null && controllerIdentityIsShared(descriptor)) {
            observeGamepad("$name · Disconnect the other matching input to use its saved mappings.", descriptor)
            return
        }
        acceptGamepad(name, button, dryRun, eventUptimeMs, device)
    }

    internal fun acceptGamepad(device: String, button: PadButton, dryRun: Boolean, eventUptimeMs: Long, deviceId: DeviceId? = null) {
        if (!button.onScreen) dispatchButton(device, button, dryRun, eventUptimeMs, deviceId)
    }

    private fun dispatchButton(device: String, button: PadButton, dryRun: Boolean, eventUptimeMs: Long, deviceId: DeviceId? = null) {
        val onScreen = button.onScreen
        val shutterInput = ShutterInput.GAMEPAD.takeUnless { onScreen }
        if (inputIdentificationActive) {
            val trigger = deviceId?.let { triggerForController(it, button) }
            val control = IdentifiedControl.Controller(button, deviceId.takeUnless { onScreen })
            identifyInput("$device · ${button.label} · Press", control, trigger)
            return
        }
        val assigned = deviceId?.let { deviceAssignment(triggerForController(it, button)) }.orEmpty()
        if (deviceId != null && assigned.isNotEmpty()) {
            val receipt = if (onScreen) ++phoneButtonReceipt else ++gamepadReceipt
            fun current() = receipt == (if (onScreen) phoneButtonReceipt else gamepadReceipt)
            fun show(result: String) {
                if (!current()) return
                val message = "$device · ${button.label} · $result"
                if (onScreen) phoneButtonFeedback = message else gamepadFeedback = message
            }
            val uptime = SystemClock.uptimeMillis()
            val detectedAt = gamepadEventElapsedNanos(eventUptimeMs, uptime, SystemClock.elapsedRealtime())
            when {
                dryRun -> show("Dry run")
                !active || controlInputsPaused -> show("Unavailable. Check bridge and camera session.")
                detectedAt == null || eventUptimeMs <= gamepadCutoverAt -> show("Press again after the input or output change.")
                else -> {
                    show("Waiting")
                    val input = LegacyInputEvents.activation(deviceId, ControlId(button.name), detectedAt)
                    runDeviceAssignment(input, assigned, shutterInput, isCurrent = ::current, show = ::show)
                }
            }
            return
        }
        val action = gamepadAction(button, deviceId)
        val routine = if (action == PadAction.RUN_ROUTINE) gamepadRoutine(button, deviceId) else null
        val playback = gamepadMediaTarget(button, deviceId).resolve(remoteProfile)
        val cameraTarget = if (action.usesActiveCamera) gamepadCameraTarget(button, deviceId) else null
        val sonyTarget = cameraTarget?.takeIf { it.startsWith(SONY_CAMERA_PREFIX) }
        val instaTarget = cameraTarget?.takeIf { it.isInsta360Target() }
        val sonyAction = if (sonyTarget != null) action.explicitCameraCapture() else null
        val cameraLink = gamepadDjiLink(cameraTarget)
        val cameraStatus = if (action.usesActiveCamera) gamepadCameraStatus(action, cameraTarget, cameraLink) else null
        val destination = when {
            cameraStatus != null -> cameraStatus.label
            action.media != null -> gamepadPlaybackDestination(button, action, playback, deviceId)
            else -> action.target
        }
        val match = listOf(device, button.label, routine?.let(::routineName) ?: action.label, destination)
            .filter { it.isNotBlank() }.joinToString(" · ")
        val receipt = if (onScreen) ++phoneButtonReceipt else ++gamepadReceipt
        fun show(result: String) {
            if (onScreen) {
                if (receipt == phoneButtonReceipt) phoneButtonFeedback = "$match · $result"
            } else if (receipt == gamepadReceipt) gamepadFeedback = "$match · $result"
        }
        if (action == PadAction.UNASSIGNED) { show("No action"); return }
        if (dryRun) { show("Dry run"); return }
        if (cameraStatus?.problem != null) { show("Unavailable"); return }
        if (!active || !remoteActionsArmed || !cameraOwnership.bridgeActionsAllowed) {
            show("Unavailable. Check bridge and camera session.")
            return
        }
        val uptime = SystemClock.uptimeMillis()
        val detectedAt = gamepadEventElapsedNanos(eventUptimeMs, uptime, SystemClock.elapsedRealtime())
        if (detectedAt == null || eventUptimeMs <= gamepadCutoverAt) {
            show("Press again after the input or output change.")
            return
        }
        val cameraReadyAt = if (sonyTarget != null) sonyWifi.controlsReadyAtNanos else cameraLink?.controlLinkOpenedAtNanos
        if (action.usesActiveCamera && cameraReadyAt != null && detectedAt <= cameraReadyAt) {
            show("Camera connection changed. Press again.")
            return
        }
        val revision = gamepadRevision
        fun delivered(delivery: TargetDelivery) {
            if (revision != gamepadRevision) return
            val state = when (delivery.state) {
                TargetDelivery.State.ACKNOWLEDGED -> "Acknowledged"
                TargetDelivery.State.SENT -> "Sent"
                TargetDelivery.State.FAILED -> "Failed"
                else -> "Unconfirmed"
            }
            confirmMappingDelivery(delivery)
            show("$state · ${delivery.detail}")
        }
        show("Waiting")
        val source = deviceId ?: DeviceId(if (onScreen) "legacy:phone" else "legacy:controller")
        val event = LegacyInputEvents.activation(source, ControlId(button.name), detectedAt)
        if (instaTarget != null) {
            dispatchInsta360(instaTarget, action.explicitCameraCapture(), action.shootingMode(),
                event, shutterInput, finish = ::delivered)
            return
        }
        if (sonyTarget != null && sonyAction != null) {
            val blocked = shutterInput?.takeIf { sonyAction == SonyCapture.PHOTO }?.let(::shutterBlock)
            if (blocked != null) show(blocked)
            else routeWifiCamera(event, WifiCameraKind.SONY, sonyTarget, CameraOperation.from(sonyAction),
                execute = { receipt -> sonyWifi.capture(sonyTarget, sonyAction, gamepad = !onScreen, receipt) },
                onReceipt = ::delivered,
            )
            return
        }
        val media = action.media
        if (media != null) {
            val delivery = when (playback) {
                PadMediaTarget.PHONE -> {
                    val pin = gamepadPhonePlayer(button, deviceId).takeIf { action.canPinPhonePlayer }
                    if (pin == PHONE_PLAYER_REASSIGN) TargetDelivery.failed("Reassign this button's phone media app.")
                    else routeMedia(event, MediaEndpointKind.PHONE, media) { mediaOutput.dispatch(pin ?: mediaTarget, media) }
                }
                PadMediaTarget.COMPUTER -> routeMedia(event, MediaEndpointKind.COMPUTER, media) { desktop.dispatch(media) }
                else -> TargetDelivery.failed("Switch to a media target or assign a specific output.")
            }
            if (playback == PadMediaTarget.PHONE || playback == PadMediaTarget.COMPUTER) {
                val output = if (playback == PadMediaTarget.PHONE) "phone" else "desktop"
                logMediaTiming(if (onScreen) "Phone button" else "Gamepad", output, media, delivery, eventUptimeMs,
                    SystemClock.uptimeMillis() - eventUptimeMs, "uptime")
            }
            delivered(delivery)
            return
        }
        val cameraMapping = when (action) {
            PadAction.SHUTTER, PadAction.TAKE_PHOTO -> MappingAction.CAPTURE_PHOTO
            PadAction.START_RECORDING -> MappingAction.START_RECORDING
            PadAction.STOP_RECORDING -> MappingAction.STOP_RECORDING
            PadAction.PHOTO_MODE -> MappingAction.PHOTO_MODE
            PadAction.VIDEO_MODE -> MappingAction.VIDEO_MODE
            else -> null
        }
        if (cameraMapping != null) {
            val block = if (cameraMapping == MappingAction.CAPTURE_PHOTO) shutterInput?.let(::shutterBlock) else null
            if (block != null) {
                show(block)
                return
            }
            val client = checkNotNull(cameraLink)
            val camera = registeredDevices()[LegacyDeviceRegistrations.djiRef(client.controlCamera?.address)]?.id
                ?: LegacyDeviceRegistrations.activeCamera
            DjiAssignmentRouting.dispatch(
                event, cameraMapping, action == PadAction.SHUTTER, camera,
                send = { mapping, byMode, _, receipt ->
                    client.remoteAction(gamepad = !onScreen) {
                        if (byMode) client.session.shutterByMode(receipt)
                        else coordinator.dispatchCameraAction(mapping, button.label, receipt, client.session)
                    }
                },
                onReceipt = ::delivered,
            )
            return
        }
        fun runControllerRoutine(routine: RoutineRef): String {
            return runMappedRoutine(event, routine, gamepad = !onScreen, shutterInput = shutterInput)
                ?: "Routine started. See step results below."
        }
        when (action) {
            PadAction.RIDE_HIGHLIGHT ->
                RideSessionService.dispatch(SessionAction.ADD_HIGHLIGHT, detectedAt, ::delivered)
            PadAction.START_TAKE, PadAction.STOP_TAKE -> {
                val take = if (action == PadAction.START_TAKE) TakeMacro.START else TakeMacro.STOP
                show(runControllerRoutine(take.routine))
            }
            PadAction.RUN_ROUTINE -> show(if (routine == null) "Choose a routine for this button."
                else runControllerRoutine(routine))
            PadAction.NEXT_TARGET -> {
                val target = remoteProfile.casioFindTarget()
                selectRemoteProfile(target)
                if (remoteProfile == target) playMappingSound()
                show(if (remoteProfile == target) "Confirmed · ${target.label()}" else remoteFeedback)
            }
            PadAction.NEXT_PROFILE -> {
                val target = namedProfiles.next
                if (target == null) show("Create another named profile first.")
                else {
                    selectNamedRemoteProfile(target)
                    if (activeRemoteProfile == target) playMappingSound()
                    show(if (activeRemoteProfile == target) "Confirmed · ${target.name}" else remoteFeedback)
                }
            }
            else -> Unit // Playback actions were dispatched above.
        }
    }
    private var routineWakeLock: PowerManager.WakeLock? = null
    private data class ArmedRoutineWake(val tag: String, val timeoutMs: Long)
    private var armedRoutineWake: ArmedRoutineWake? = null
    private val routineAlarm: RoutineAlarm by lazy {
        RoutineAlarm(this) {
            if (active && takeMacros.armed) {
                handler.removeCallbacks(tick)
                tick.run()
            }
        }
    }
    private val takeMacros = TakeMacroRunner(SystemClock::elapsedRealtime, ::publishRoutineStatus)

    private fun publishRoutineStatus(status: String) {
        remoteFeedback = ""
        if (!takeMacros.armed) {
            routineAlarm.cancel()
            if (takeMacros.executing) activateArmedRoutineWake()
            else {
                armedRoutineWake = null
                releaseRoutineWakeLock()
            }
        }
        log(status.replace("\n", " | "))
    }

    private fun activateArmedRoutineWake() {
        val wake = armedRoutineWake ?: return
        armedRoutineWake = null
        holdRoutineWakeLock(wake.tag, wake.timeoutMs)
    }

    private fun holdRoutineWakeLock(tag: String, timeoutMs: Long) {
        val power = getSystemService(PowerManager::class.java)
        routineWakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag).apply {
            setReferenceCounted(false)
            acquire(timeoutMs)
        }
    }

    private fun releaseRoutineWakeLock() {
        routineWakeLock?.let { if (it.isHeld) it.release() }
        routineWakeLock = null
    }
    private val routineRideObserver = Observer<RideSessionService.Status> { status ->
        takeMacros.rideSessionChanged(status.rideId)
    }
    internal val takeMacroFeedback get() = takeMacros.summary
    internal val routineArmed get() = takeMacros.armed
    internal val canWakeScheduledRoutine get() = routineAlarm.canWake

    internal fun cancelArmedRoutine() {
        if (routineArmed) takeMacros.cancel("User canceled from Remote.")
    }
    private data class MicTarget(val device: UsbDevice, val identity: DjiMicUsbProtocol.Identity)
    private val micUsb by lazy { getSystemService(UsbManager::class.java)?.let(::DjiMicUsb) }
    private val micWorker = Executors.newSingleThreadExecutor()
    @Volatile private var routineMic: MicTarget? = null
    private val microphoneDetach = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != UsbManager.ACTION_USB_DEVICE_DETACHED) return
            val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                ?: return
            if (routineMic?.device != device) return
            routineMic = null
            takeMacros.microphoneConnectionChanged()
        }
    }

    internal fun selectRoutineMic(device: UsbDevice, identity: DjiMicUsbProtocol.Identity) {
        if (identity.serial.isBlank() || micUsb?.available(device) != true) return
        savedMicrophone.remember(identity)
        val target = MicTarget(device, identity)
        if (target != routineMic) {
            routineMic = target
            takeMacros.microphoneConnectionChanged()
            rearmRemoteInput()
        }
    }

    internal fun routineMicIdentity() = routineMic?.takeIf { micUsb?.available(it.device) == true }?.identity

    internal fun forgetMicrophone(ref: DeviceRef) {
        if (routineMicIdentity()?.let(SavedOutputDevices::receiverRef) != ref) savedMicrophone.forget(ref)
    }

    private fun micNeedsReassignment(settings: TakeMacroSettings, target: MicTarget?) =
        settings.micNeedsAssignment ||
            (target != null && settings.micReceiverSerial?.let { it != target.identity.serial } == true)

    private fun microphoneStep(settings: TakeMacroSettings, target: MicTarget?): TakeMacroRunner.Step? {
        val enabled = settings.micPreset.clippingEnabled ?: return null
        var task: Future<*>? = null
        return TakeMacroRunner.Step("USB microphone", settings.mic,
            cancel = { task?.cancel(true) }, kind = RoutineStepKind.MIC, observesCompletion = true) { deadline, finish ->
            if (micNeedsReassignment(settings, target)) {
                finish(TargetDelivery.failed("Reassign the USB microphone in this routine."))
            } else {
                task = sendMicrophoneClipping(target, enabled, deadline, finish)
            }
        }
    }

    private fun sendMicrophoneClipping(
        target: MicTarget?, enabled: Boolean, deadline: Long, finish: (TargetDelivery) -> Unit,
    ): Future<*>? {
        val usb = micUsb
        if (target == null || target !== routineMic || usb?.available(target.device) != true) {
            finish(TargetDelivery.failed("Read the assigned USB receiver in Devices before sending this action."))
            return null
        }
        return micWorker.submit {
            val change = DjiMicUsb.Change(target.identity, enabled) { routineMic === target }
            val result = runCatching { usb.read(target.device, change, deadline) }.fold(
                onSuccess = {
                    when {
                        it.confirmed -> TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, it.message)
                        it.unconfirmed -> TargetDelivery(TargetDelivery.State.UNKNOWN, it.message)
                        else -> TargetDelivery.failed(it.message)
                    }
                },
                onFailure = { TargetDelivery(TargetDelivery.State.UNKNOWN, "USB request interrupted. Read receiver status.") },
            )
            handler.post {
                val current = routineMic === target && runCatching { usb.available(target.device) }.getOrDefault(false)
                finish(if (current) result else TargetDelivery(TargetDelivery.State.UNKNOWN,
                    "USB microphone connection changed. Read the receiver to verify the setting."))
            }
        }
    }

    private val obsSettings by lazy { ObsSettings(this) }
    private val taskerOutput by lazy { TaskerOutput(this) }
    private val wakeWorker = Executors.newSingleThreadExecutor()
    private val obsOutput by lazy { newObsOutput() }
    private val obsStatusOutput by lazy { newObsOutput() }
    private fun newObsOutput() = ObsOutput(
            now = SystemClock::elapsedRealtime,
            post = { task -> handler.post(task) },
            schedule = { delay, task ->
                val runnable = Runnable(task)
                handler.postDelayed(runnable, delay)
                val cancel = { handler.removeCallbacks(runnable) }
                cancel
            },
        )
    internal val obsAddress get() = obsSettings.address
    internal val obsPermissionRequired get() = Build.VERSION.SDK_INT >= 37 &&
        applicationInfo.targetSdkVersion >= 37 &&
        checkSelfPermission(android.Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
    internal var obsFeedback = ""; private set

    internal fun configureObs(address: ObsAddress, password: String): Boolean {
        if (!prepareRemoteChange()) return false
        val saved = runCatching { obsSettings.save(address, password) }.getOrDefault(false)
        if (!saved) return false
        obsOutput.cancel()
        obsStatusOutput.cancel()
        obsFeedback = ""
        return true
    }

    internal fun forgetObs(): Boolean {
        if (!prepareRemoteChange() || !obsSettings.forget()) return false
        obsOutput.cancel()
        obsStatusOutput.cancel()
        obsFeedback = ""
        return true
    }

    internal fun testObs(action: ObsAction) {
        if (action != ObsAction.Status && !prepareRemoteChange()) {
            obsFeedback = remoteFeedback
            return
        }
        obsFeedback = "Waiting for OBS…"
        val output = if (action == ObsAction.Status) obsStatusOutput else obsOutput
        sendObs(action, SystemClock.elapsedRealtime() + 8000, output) { obsFeedback = it.detail }
    }

    private fun sendObs(
        action: ObsAction, deadlineMs: Long, output: ObsOutput = obsOutput, expected: DeviceRef? = null,
        complete: (TargetDelivery) -> Unit,
    ): (() -> Unit)? {
        if (obsPermissionRequired) {
            complete(TargetDelivery.failed("Allow Local network access under Devices → Outputs → OBS Studio."))
            return null
        }
        val credentials = runCatching { obsSettings.credentials() }.getOrNull()
        if (credentials == null) {
            complete(TargetDelivery.failed("Configure OBS Studio under Devices → Outputs."))
            return null
        }
        if (expected != null && SavedOutputDevices.obsRef(credentials.address) != expected) {
            complete(TargetDelivery.failed("The assigned OBS connection is unavailable."))
            return null
        }
        val cancel = output.execute(credentials, action, deadlineMs, complete)
        if (cancel == null) complete(TargetDelivery.failed("An OBS request is already running."))
        return cancel
    }
    internal val combinedActions get() = CombinedActions(
        photo = profilePrefs.getBoolean("combined_photo", false),
        android = combinedMediaAction("combined_android"),
        desktop = combinedMediaAction("combined_desktop", forDesktop = true),
    )

    private fun combinedMediaAction(key: String, forDesktop: Boolean = false) =
        MediaMappingAction.options(forDesktop).firstOrNull { it.name == profilePrefs.getString(key, null) }
            ?: MediaMappingAction.UNASSIGNED

    internal val combinedFeedback get() = combined.summary()

    internal fun setCombinedActions(actions: CombinedActions) {
        if (actions == combinedActions || !prepareRemoteChange()) return
        profilePrefs.edit().putBoolean("combined_photo", actions.photo)
            .putString("combined_android", actions.android.name)
            .putString("combined_desktop", actions.desktop.name).apply()
        releaseDesktopIfUnused()
    }

    internal val sonyRideMarkerKey get() = rideMarkerKeys.firstOrNull {
        it.name == profilePrefs.getString("sony_ride_marker", null)
    }

    internal fun setSonyRideMarkerKey(key: SonyKey?): Boolean {
        require(key == null || key in rideMarkerKeys)
        if (sonyRideMarkerKey == key) return true
        if (!prepareRemoteChange()) return false
        profilePrefs.edit().putString("sony_ride_marker", key?.name).apply()
        releaseDesktopIfUnused()
        return true
    }

    internal val routines: List<RoutineRef>
        get() = TakeMacro.entries.map(TakeMacro::routine) +
            RoutineRef.customIds(profilePrefs.getString(RoutineRef.LIST_KEY, null)).map { RoutineRef(it) }

    private fun findRoutine(id: String?) = id?.let { saved -> routines.firstOrNull { it.id == saved } }

    private fun routineBindings(
        includePhoneButtons: Boolean = false,
        includeDisabledInputs: Boolean = true,
    ): Map<String, String> = buildMap {
        for (mode in RemoteProfile.entries) for (key in assignableRemoteKeys) {
            sonyTakeMacro(key, mode)?.let { put(sonyRoutineKey(mode, key), it.id) }
        }
        for (mode in RockerMode.entries) for (key in bankRoutineButtons) {
            bankTakeMacro(mode, key)?.let { put(bankRoutineKey(mode, key), it.id) }
        }
        val controllers = PadButton.entries.filter { includePhoneButtons || !it.onScreen }.map { ControllerAssignmentSlot(it) } +
            controllerOverrides()
        for (slot in controllers) {
            val id = when (gamepadAction(slot.button, slot.device)) {
                PadAction.RUN_ROUTINE -> gamepadRoutine(slot.button, slot.device)?.id
                PadAction.START_TAKE -> TakeMacro.START.name
                PadAction.STOP_TAKE -> TakeMacro.STOP.name
                else -> null
            }
            if (id != null) put(slot.routine, id)
        }
        if (includeDisabledInputs || gadgetbridgeEnabled) {
            for (gesture in GadgetbridgeGesture.entries) {
                gadgetbridgeRoutine(gesture)?.let { put(gesture.preferenceKey, it.id) }
            }
        }
        casioShortRoutine?.let { put("casio_short_routine", it.id) }
        for (slot in CasioHoldSlot.entries) casioHoldRoutine(slot)?.let { put(slot.valueKey, it.id) }
        val devices = registeredDevices()
        val phone = devices[AndroidPhoneDevice.ref]?.id
        val routineDevice = devices[RoutineAssignmentRouting.ref]?.id
        for ((key, actions) in registeredAssignmentEntries(includeDisabledInputs)) {
            if (!includePhoneButtons && DeviceAssignments.source(key) == phone) continue
            val action = actions.firstOrNull { it.device == routineDevice } ?: continue
            findRoutine(RoutineAssignmentRouting.routineId(action.id))?.let { put(key, it.id) }
        }
    }

    private fun routineDevicePlan(id: String) =
        RoutinePlan.read(profilePrefs.getString("take_${id}_${RoutinePlan.FIELD}", null), RoutineStepKind.slots)

    private fun routineDeviceActions(id: String?): Set<DeviceAction> {
        val routine = findRoutine(id) ?: return emptySet()
        return routineDeviceActions(routine, takeMacroSettings(routine))
    }

    private fun routineDeviceActions(take: RoutineRef, settings: TakeMacroSettings): Set<DeviceAction> = buildSet {
        addAll(settings.deviceSteps.mapNotNull { it.action })
        if (settings.obsRecording && !settings.obsNeedsAssignment) {
            val obs = obsAddress?.let { registeredDevices()[SavedOutputDevices.obsRef(it)] }
            if (obs != null) {
                val recording = if (take.isCustom) settings.recording else take.recording
                val command = if (recording) ObsRecordingAction.START else ObsRecordingAction.STOP
                add(DeviceAction(obs.id, command.capability.id))
            }
        }
        val clipping = settings.micPreset.clippingEnabled ?: return@buildSet
        if (settings.micNeedsAssignment) return@buildSet
        val saved = savedMicrophone.registration()?.ref ?: return@buildSet
        if (settings.micReceiverSerial?.let(SavedOutputDevices::receiverRef)?.let { it != saved } == true) return@buildSet
        val receiver = registeredDevices()[saved] ?: return@buildSet
        val command = MicrophoneAction.entries.first { it.clippingEnabled == clipping }
        add(DeviceAction(receiver.id, command.capability.id))
    }

    private fun occupiedDeviceActions(exceptSlots: Set<String>): Set<DeviceAction> {
        val direct = registeredAssignmentEntries().filterKeys { it !in exceptSlots }.values.flatten()
        val routineIds = routineBindings(includePhoneButtons = true).filterKeys { it !in exceptSlots }.values.toSet()
        return direct.toSet() + routineIds.flatMap(::routineDeviceActions)
    }

    internal fun availableRoutineDeviceActions(take: RoutineRef): Map<Device, List<ActionCapability>> {
        val slots = routineBindings(includePhoneButtons = true).filterValues { it == take.id }.keys
        val usedDirectlyOnSameInput = if (slots.isEmpty()) emptySet() else registeredAssignmentEntries()
            .filterKeys { it in slots }.values.flatten().toSet()
        val reserved = if (shareRoutinesAcrossRemotes || slots.isEmpty()) usedDirectlyOnSameInput
            else usedDirectlyOnSameInput + occupiedDeviceActions(slots)
        return DeviceAssignments.endpoints(registeredDevices().devices.filter(Device::listed)).mapValues { (device, actions) ->
            actions.filter { DeviceAction(device.id, it.id) !in reserved }
        }.filterValues { it.isNotEmpty() }
    }

    private fun hasSharedRoutineDeviceActions(): Boolean {
        val bindings = routineBindings(includePhoneButtons = true)
        val direct = registeredAssignmentEntries()
        val claims = (bindings.keys + direct.keys).flatMap { slot ->
            direct[slot].orEmpty().toSet() + routineDeviceActions(bindings[slot])
        }
        return claims.size != claims.toSet().size
    }

    private fun phoneActionKey(settings: TakeMacroSettings): Pair<PhoneControl, String?>? =
        settings.phoneControl?.let { it to settings.shortcutApp.takeIf { _ -> it == PhoneControl.OPEN_APP } }

    internal val shareRoutinesAcrossRemotes
        get() = profilePrefs.getBoolean("share_routines_across_remotes", false)

    internal fun setShareRoutinesAcrossRemotes(enabled: Boolean): Boolean {
        if (enabled == shareRoutinesAcrossRemotes) return true
        if (!enabled && (routineBindings().values.groupingBy { it }.eachCount().values.any { it > 1 } ||
                registeredAssignments().groupingBy { it }.eachCount().values.any { it > 1 } ||
                hasSharedRoutineDeviceActions())) {
            remoteFeedback = "Remove duplicate assignments before turning off sharing."
            return false
        }
        if (!prepareRemoteChange()) return false
        profilePrefs.edit().putBoolean("share_routines_across_remotes", enabled).apply()
        return true
    }

    internal fun availableSharedActions(slot: String): List<RoutineRef> {
        val shared = availableSharedActions(setOf(slot))
        if (PadButton.phoneButtons.none { slot == "gamepad_${it.name}_routine" }) return shared
        return routines.filter { it in shared || routineDeviceActions(it.id).isEmpty() }
    }

    private fun availableSharedActions(slots: Set<String>): List<RoutineRef> {
        val bindings = routineBindings()
        val used = bindings.filterKeys { it !in slots }.values.toSet()
        val assignedHere = slots.mapNotNull(bindings::get).toSet()
        val occupied = routines.filter { it.id in used }.mapNotNull { phoneActionKey(takeMacroSettings(it)) }.toSet()
        val deviceActions = if (shareRoutinesAcrossRemotes) emptySet() else occupiedDeviceActions(slots)
        return routines.filter { routine ->
            routine.id in assignedHere ||
                (shareRoutinesAcrossRemotes && routine.id in used) ||
                (routine.id !in used && phoneActionKey(takeMacroSettings(routine)) !in occupied &&
                    routineDeviceActions(routine.id).none(deviceActions::contains) &&
                    CasioHoldSlot.entries.none { hold ->
                        casioHoldAction(hold) == CasioCnctAction.OPEN_APP &&
                            phoneActionKey(takeMacroSettings(routine)) == (PhoneControl.OPEN_APP to casioHoldValue(hold))
                    })
        }
    }

    private fun canAssignRoutine(slot: String, routine: RoutineRef?): Boolean {
        if (routine == null || routine in availableSharedActions(slot)) return true
        remoteFeedback = "This action is already assigned to another input. Unassign it there first."
        return false
    }

    private val gadgetbridgePrefs by lazy { getSharedPreferences("gadgetbridge_input", MODE_PRIVATE) }
    private val gadgetbridgeInput = GadgetbridgeInput(this, ::acceptGadgetbridgeGesture)
    internal val gadgetbridgeEnabled get() = gadgetbridgePrefs.getBoolean("enabled", false)
    internal val gadgetbridgeAction get() = gadgetbridgePrefs.getString("action", null)
    internal val gadgetbridgeListening get() = gadgetbridgeInput.listening
    internal var gadgetbridgeFeedback = ""; private set
    internal var lastGadgetbridgeGesture: GadgetbridgeGesture? = null; private set

    internal fun setGadgetbridgeEnabled(enabled: Boolean) {
        if (enabled == gadgetbridgeEnabled) return
        val edit = gadgetbridgePrefs.edit().putBoolean("enabled", enabled)
        if (enabled && gadgetbridgeAction == null) edit.putString("action", GadgetbridgeInput.newAction())
        edit.apply()
        gadgetbridgeFeedback = ""
        lastGadgetbridgeGesture = null
        refreshGadgetbridgeInput()
        if (!enabled) cancelDeviceAssignments("Gadgetbridge input turned off. Outcome unknown.", ShutterInput.GADGETBRIDGE)
        releaseDesktopIfUnused()
    }

    internal fun gadgetbridgeRoutine(gesture: GadgetbridgeGesture) =
        findRoutine(profilePrefs.getString(gesture.preferenceKey, null))

    internal fun setGadgetbridgeRoutine(gesture: GadgetbridgeGesture, routine: RoutineRef?): Boolean {
        if (routine == gadgetbridgeRoutine(gesture)) return true
        if (!canAssignRoutine(gesture.preferenceKey, routine)) return false
        if (routine != null && routine !in routines) {
            remoteFeedback = "Choose an available routine."
            return false
        }
        if (!prepareRemoteChange()) return false
        profilePrefs.edit().putString(gesture.preferenceKey, routine?.id).apply()
        gadgetbridgeFeedback = ""
        lastGadgetbridgeGesture = null
        releaseDesktopIfUnused()
        return true
    }

    private fun refreshGadgetbridgeInput() {
        val action = if (active && gadgetbridgeEnabled) gadgetbridgeAction else null
        if (action == null) gadgetbridgeInput.stop() else gadgetbridgeInput.listen(action)
    }

    private fun acceptGadgetbridgeGesture(gesture: GadgetbridgeGesture, receivedAtNanos: Long) {
        if (!active || !gadgetbridgeEnabled || !hasPermissions() || controlInputsPaused) return
        val routine = gadgetbridgeRoutine(gesture)
        lastGadgetbridgeGesture = gesture
        val input = "Gadgetbridge · ${gesture.label}"
        val event = registeredDevices()[GadgetbridgeRegistration.ref]?.id?.let {
            GadgetbridgeRegistration.input(it, gesture, receivedAtNanos)
        } ?: return
        if (inputIdentificationActive) {
            identifyInput(input, IdentifiedControl.Gadgetbridge(gesture), event.trigger)
            return
        }
        val name = routine?.let(::routineName) ?: "No routine assigned"
        if (learningRemote) {
            showLearnedInput(input, name, "")
            return
        }
        val assigned = deviceAssignment(event.trigger)
        if (assigned.isNotEmpty()) {
            runDeviceAssignment(event, assigned, ShutterInput.GADGETBRIDGE,
                isCurrent = { lastGadgetbridgeGesture == gesture }) { results -> gadgetbridgeFeedback = "$input\n$results" }
            return
        }
        assignmentRuns.remove(ShutterInput.GADGETBRIDGE)
        gadgetbridgeFeedback = if (routine == null) {
            "$input · $name"
        } else {
            val result = runMappedRoutine(event, routine, shutterInput = ShutterInput.GADGETBRIDGE)
            "$input · $name · ${result ?: "Triggered"}"
        }
    }

    internal fun sonyTakeMacro(key: SonyKey, profile: RemoteProfile = remoteProfile): RoutineRef? =
        findRoutine(profilePrefs.getString(sonyRoutineKey(profile, key), null))

    internal fun setSonyTakeMacro(key: SonyKey, macro: RoutineRef?) {
        if (key !in assignableRemoteKeys || macro == sonyTakeMacro(key) ||
            (macro != null && macro !in routines) ||
            !canAssignRoutine(sonyRoutineKey(remoteProfile, key), macro) || !prepareRemoteChange()) return
        profilePrefs.edit().putString(sonyRoutineKey(remoteProfile, key), macro?.id).apply()
        releaseDesktopIfUnused()
    }

    internal fun bankTakeMacro(mode: RockerMode, key: SonyKey): RoutineRef? =
        findRoutine(profilePrefs.getString(bankRoutineKey(mode, key), null))

    internal fun setBankTakeMacro(mode: RockerMode, key: SonyKey, routine: RoutineRef?) {
        if (remoteProfile != RemoteProfile.COMBINED || !wholeGripRouting || key !in bankRoutineButtons ||
            routine == bankTakeMacro(mode, key) || (routine != null && routine !in routines) ||
            !canAssignRoutine(bankRoutineKey(mode, key), routine) || !prepareRemoteChange()) return
        profilePrefs.edit().putString(bankRoutineKey(mode, key), routine?.id).apply()
        releaseDesktopIfUnused()
    }

    private fun routineDesktopAction(take: RoutineRef): MediaMappingAction {
        val action = profilePrefs.getString("take_${take.id}_desktop_action", null)
        return MediaMappingAction.options(forDesktop = true).firstOrNull { it.name == action }
            ?: MediaMappingAction.UNASSIGNED
    }

    internal fun takeMacroSettings(take: RoutineRef): TakeMacroSettings {
        val prefix = "take_${take.id}"
        fun policy(step: String, timeout: Int) = MacroStepPolicy(
            profilePrefs.getInt("${prefix}_${step}_timeout", timeout).coerceIn(1, 30),
            profilePrefs.getBoolean("${prefix}_${step}_continue", false),
        )
        val action = profilePrefs.getString("${prefix}_phone_action", null)
        return TakeMacroSettings(policy("camera", 7),
            MediaMappingAction.entries.firstOrNull { it.name == action } ?: MediaMappingAction.UNASSIGNED,
            policy("phone", 2),
            profilePrefs.getBoolean("${prefix}_obs_recording", false),
            policy("obs", 8),
            profilePrefs.getString("${prefix}_name", null),
            RoutineCondition.entries.firstOrNull { it.name == profilePrefs.getString("${prefix}_condition", null) } ?: RoutineCondition.ALWAYS,
            RoutineOrder.restore(profilePrefs.getString("${prefix}_steps", null), profilePrefs.getString("${prefix}_order", null)),
            profilePrefs.getBoolean("${prefix}_camera_enabled", !take.isCustom),
            profilePrefs.getBoolean("${prefix}_ride_highlight", false),
            policy("ride", 3),
            if (take.isCustom) profilePrefs.getBoolean("${prefix}_recording", true) else take.recording,
            RoutineMicPreset.entries.firstOrNull { it.name == profilePrefs.getString("${prefix}_mic_preset", null) }
                ?: RoutineMicPreset.NONE,
            policy("mic", 8),
            profilePrefs.getBoolean("${prefix}_tasker_enabled", false),
            profilePrefs.getString("${prefix}_tasker_task", null)?.let(::taskerTaskName),
            policy("tasker", 3),
            profilePrefs.getBoolean("${prefix}_wake_enabled", false),
            profilePrefs.getString("${prefix}_wake_target", null)?.let(WakeOnLanTarget::decode),
            profilePrefs.getBoolean("${prefix}_wake_wait_obs", false),
            policy("wake", 20),
            profilePrefs.getString("${prefix}_camera_target", null),
            routineDesktopAction(take),
            policy("desktop", 2),
            profilePrefs.getString("${prefix}_phone_player", null),
            cameraPhoto = take.isCustom && profilePrefs.getBoolean("${prefix}_camera_photo", false),
            obsNeedsAssignment = profilePrefs.getBoolean("${prefix}_obs_needs_assignment", false),
            micNeedsAssignment = profilePrefs.getBoolean("${prefix}_mic_needs_assignment", false),
            micReceiverSerial = profilePrefs.getString("${prefix}_mic_receiver_serial", null),
            phoneControl = PhoneControl.entries.firstOrNull { it.name == profilePrefs.getString("${prefix}_phone_control", null) },
            shortcutApp = profilePrefs.getString("${prefix}_shortcut_app", null),
            phoneControlPolicy = policy("phone_control", 3),
            x4Preset = profilePrefs.getString("${prefix}_x4_preset", null)
                .takeIf { take.isCustom }?.let(X4Preset::decode),
            shootingMode = ShootingMode.entries.firstOrNull {
                take.isCustom && it.name == profilePrefs.getString("${prefix}_camera_mode", null)
            },
            devicePlan = routineDevicePlan(take.id),
        )
    }

    internal fun routinePhonePlayerLabel(pin: String?): String = when (pin) {
        null -> "Use profile player"
        PHONE_PLAYER_REASSIGN -> "Reassign player"
        else -> if (pin in mediaTargets()) mediaTargetLabel(pin) else "${mediaTargetLabel(pin)} · Start this player"
    }

    internal fun routineName(take: RoutineRef) = takeMacroSettings(take).name ?: take.label

    private fun routineStepReassignment(settings: TakeMacroSettings, step: RoutineStepKind): String? =
        when (step) {
            RoutineStepKind.DESKTOP -> "Reassign computer".takeIf { desktopNeedsAssignment }
            RoutineStepKind.OBS -> "Reassign connection".takeIf { settings.obsNeedsAssignment }
            RoutineStepKind.MIC -> "Reassign receiver".takeIf { micNeedsReassignment(settings, routineMic) }
            RoutineStepKind.TASKER -> "Reassign task".takeIf { settings.taskerTask == null }
            RoutineStepKind.WAKE -> when {
                settings.wakeTarget == null -> "Reassign wake target"
                settings.waitForObs && settings.obsNeedsAssignment -> "Reassign OBS connection"
                else -> null
            }
            else -> null
        }

    internal fun routineDestinations(take: RoutineRef): String {
        val settings = takeMacroSettings(take)
        val directory by lazy(::registeredDevices)
        return settings.steps().joinToString("\n") { step ->
            when (step) {
                is RoutineStep.BuiltIn -> routineStepPreview(settings, RoutineStepKind.valueOf(step.slot))
                is RoutineStep.DeviceAction -> DeviceAssignments.actionLabel(directory, step.action)
            }
        }.ifBlank { "No steps assigned" }
    }

    internal fun routineStepPreview(settings: TakeMacroSettings, step: RoutineStepKind): String {
        val reassignment = routineStepReassignment(settings, step)
        val recordingAction = if (settings.recording) "Start recording" else "Stop recording"
        val (action, destination) = when (step) {
            RoutineStepKind.CAMERA -> {
                val cameraAction = when {
                    settings.x4Preset != null -> "Apply X4 shooting preset"
                    settings.shootingMode != null -> "Select ${settings.shootingMode.label} mode"
                    settings.cameraPhoto -> "Take photo"
                    else -> recordingAction
                }
                cameraAction to (settings.cameraTarget?.let(::routineCameraLabel) ?: activeCameraDestination())
            }
            RoutineStepKind.PHONE ->
                settings.phoneAction.label() to phonePlaybackDestination(settings.phoneAction, routinePhoneTarget(settings))
            RoutineStepKind.DESKTOP -> settings.desktopAction.label() to desktopPlaybackDestination()
            RoutineStepKind.PHONE_CONTROL -> phoneControlLabel(settings) to "This phone"
            RoutineStepKind.OBS -> recordingAction to when {
                reassignment != null -> "OBS · $reassignment"
                obsAddress == null -> "OBS · Configure connection"
                obsPermissionRequired -> "OBS · Allow Local network access"
                else -> "OBS"
            }
            RoutineStepKind.RIDE -> "Add ride highlight" to
                (if (RideSessionService.state.value?.rideId != null) "Active ride" else "Start a ride")
            RoutineStepKind.MIC -> settings.micPreset.label to
                (reassignment?.let { "USB microphone · $it" }
                    ?: routineMicIdentity()?.name ?: "USB microphone · Read receiver status")
            RoutineStepKind.TASKER -> "Run task" to
                listOfNotNull("Tasker", settings.taskerTask ?: reassignment).joinToString(" · ")
            RoutineStepKind.WAKE -> "Wake computer" to
                (reassignment ?: desktopName?.takeIf { settings.wakeTarget?.mac.equals(desktopAddress, ignoreCase = true) }
                    ?: "Configured Wake-on-LAN target")
        }
        return "$action → $destination"
    }

    internal fun phoneControlLabel(settings: TakeMacroSettings): String =
        if (settings.phoneControl == PhoneControl.OPEN_APP)
            settings.shortcutApp?.let { "Open ${shortcutAppLabel(it)}" } ?: "Open app · Reassign"
        else settings.phoneControl?.label.orEmpty()

    internal fun saveTakeMacroSettings(take: RoutineRef, settings: TakeMacroSettings): Boolean {
        val action = phoneActionKey(settings)
        val bindings = routineBindings()
        val previous = takeMacroSettings(take)
        if (action != null && action != phoneActionKey(previous) && take.id in bindings.values &&
            routines.any { it.id != take.id && it.id in bindings.values && action == phoneActionKey(takeMacroSettings(it)) }) {
            remoteFeedback = "This phone action is already assigned to another input."
            return false
        }
        if (!settings.hasActions) {
            remoteFeedback = "Add at least one action."
            return false
        }
        val deviceSteps = settings.deviceSteps
        if (deviceSteps.size > RoutinePlan.MAX_DEVICE_STEPS) {
            remoteFeedback = "There are too many device actions in this routine."
            return false
        }
        val added = routineDeviceActions(take, settings) - routineDeviceActions(take, previous)
        if (added.isNotEmpty()) {
            val available = availableRoutineDeviceActions(take).flatMap { (device, actions) ->
                actions.map { DeviceAction(device.id, it.id) }
            }.toSet()
            if (!available.containsAll(added)) {
                remoteFeedback = "A device action is unavailable or already assigned to another input."
                return false
            }
        }
        val customIds = RoutineRef.customIds(profilePrefs.getString(RoutineRef.LIST_KEY, null))
        val isNew = take.isCustom && take.id !in customIds
        if (isNew && customIds.size == RoutineRef.MAX_CUSTOM) {
            remoteFeedback = "Delete a saved routine before adding another."
            return false
        }
        if (routines.any { it.id != take.id && routineName(it).equals(settings.name, ignoreCase = true) }) {
            remoteFeedback = "A routine already uses this name."
            return false
        }
        if (!prepareRemoteChange()) return false
        val prefix = "take_${take.id}"
        val edit = profilePrefs.edit().putInt("${prefix}_camera_timeout", settings.camera.timeoutSeconds)
            .putBoolean("${prefix}_camera_continue", settings.camera.continueOnFailure)
            .putString("${prefix}_phone_action", settings.phoneAction.name)
            .putString("${prefix}_phone_control", settings.phoneControl?.name)
            .putString("${prefix}_shortcut_app", settings.shortcutApp.takeIf { settings.phoneControl == PhoneControl.OPEN_APP })
            .putInt("${prefix}_phone_control_timeout", settings.phoneControlPolicy.timeoutSeconds)
            .putBoolean("${prefix}_phone_control_continue", settings.phoneControlPolicy.continueOnFailure)
            .putString("${prefix}_phone_player", settings.phonePlayer.takeIf { settings.usesSelectedPhonePlayer })
            .putString("${prefix}_desktop_action", settings.desktopAction.name)
            .putInt("${prefix}_desktop_timeout", settings.desktop.timeoutSeconds)
            .putBoolean("${prefix}_desktop_continue", settings.desktop.continueOnFailure)
            .putInt("${prefix}_phone_timeout", settings.phone.timeoutSeconds)
            .putBoolean("${prefix}_phone_continue", settings.phone.continueOnFailure)
            .putBoolean("${prefix}_obs_recording", settings.obsRecording)
            .putBoolean("${prefix}_obs_needs_assignment", settings.usesObs && settings.obsNeedsAssignment)
            .putInt("${prefix}_obs_timeout", settings.obs.timeoutSeconds)
            .putBoolean("${prefix}_obs_continue", settings.obs.continueOnFailure)
            .putString("${prefix}_name", settings.name)
            .putString("${prefix}_condition", settings.condition.name)
            .putString("${prefix}_steps", settings.order.joinToString(",") { it.name })
            .putString("${prefix}_${RoutinePlan.FIELD}", RoutinePlan.encode(settings.steps()))
            .putBoolean("${prefix}_camera_enabled", settings.cameraEnabled)
            .putString("${prefix}_camera_target", settings.cameraTarget)
            .putBoolean("${prefix}_ride_highlight", settings.rideHighlight)
            .putInt("${prefix}_ride_timeout", settings.ride.timeoutSeconds)
            .putBoolean("${prefix}_ride_continue", settings.ride.continueOnFailure)
            .putString("${prefix}_mic_preset", settings.micPreset.name)
            .putBoolean("${prefix}_mic_needs_assignment", settings.micPreset != RoutineMicPreset.NONE && settings.micNeedsAssignment)
            .putString("${prefix}_mic_receiver_serial", settings.micReceiverSerial.takeIf { settings.micPreset != RoutineMicPreset.NONE })
            .putInt("${prefix}_mic_timeout", settings.mic.timeoutSeconds)
            .putBoolean("${prefix}_mic_continue", settings.mic.continueOnFailure)
            .putBoolean("${prefix}_tasker_enabled", settings.taskerEnabled)
            .putString("${prefix}_tasker_task", settings.taskerTask)
            .putInt("${prefix}_tasker_timeout", settings.tasker.timeoutSeconds)
            .putBoolean("${prefix}_tasker_continue", settings.tasker.continueOnFailure)
            .putBoolean("${prefix}_wake_enabled", settings.wakeEnabled)
            .putString("${prefix}_wake_target", settings.wakeTarget?.encode())
            .putBoolean("${prefix}_wake_wait_obs", settings.waitForObs)
            .putInt("${prefix}_wake_timeout", settings.wake.timeoutSeconds)
            .putBoolean("${prefix}_wake_continue", settings.wake.continueOnFailure)
        if (take.isCustom) edit.putBoolean("${prefix}_recording", settings.recording)
            .putBoolean("${prefix}_camera_photo", settings.cameraEnabled && settings.cameraPhoto && settings.shootingMode == null)
            .putString("${prefix}_camera_mode", settings.shootingMode?.name?.takeIf { settings.cameraEnabled && settings.x4Preset == null })
            .putString("${prefix}_x4_preset", settings.x4Preset?.encode()?.takeIf { settings.cameraEnabled })
        if (isNew) edit.putString(RoutineRef.LIST_KEY, (customIds + take.id).joinToString(","))
        edit.apply()
        releaseDesktopIfUnused()
        return true
    }

    internal fun deleteRoutine(routine: RoutineRef): Boolean {
        if (!routine.isCustom || routine !in routines || !prepareRemoteChange()) return false
        val remaining = RoutineRef.customIds(profilePrefs.getString(RoutineRef.LIST_KEY, null)).filterNot { it == routine.id }
        val edit = profilePrefs.edit().putString(RoutineRef.LIST_KEY, remaining.joinToString(","))
        for (key in profilePrefs.all.keys) {
            if (key.startsWith("take_${routine.id}_")) edit.remove(key)
        }
        for (profile in RemoteProfile.entries) for (key in assignableRemoteKeys) {
            if (sonyTakeMacro(key, profile) == routine) edit.remove(sonyRoutineKey(profile, key))
        }
        for (mode in RockerMode.entries) for (key in bankRoutineButtons) {
            if (bankTakeMacro(mode, key) == routine) edit.remove(bankRoutineKey(mode, key))
        }
        for (button in PadButton.entries) {
            if (gamepadRoutine(button) == routine) edit.remove("gamepad_${button.name}").remove("gamepad_${button.name}_routine")
        }
        for (slot in ControllerAssignmentSlot.overrides(profilePrefs.all)) {
            if (profilePrefs.getString(slot.routine, null) == routine.id) {
                slot.keys.forEach(edit::remove)
                // Deleting a routine must not re-enable an inherited action.
                edit.putString(slot.action, PadAction.UNASSIGNED.name)
            }
        }
        for (gesture in GadgetbridgeGesture.entries) {
            if (gadgetbridgeRoutine(gesture) == routine) edit.remove(gesture.preferenceKey)
        }
        for (slot in CasioHoldSlot.entries) {
            if (casioHoldAction(slot).command == CnctCommand.SavedRoutine && casioHoldValue(slot) == routine.id) {
                edit.putString(slot.actionKey, CasioCnctAction.WATCH_READY.name).remove(slot.valueKey)
            }
        }
        if (casioShortRoutine == routine) {
            edit.putString("casio_short_action", CasioShortAction.UNASSIGNED.name)
                .putBoolean("casio_short_capture", false).remove("casio_short_routine")
        }
        edit.apply()
        releaseDesktopIfUnused()
        return true
    }

    internal val wholeGripRouting get() = profilePrefs.getBoolean("whole_grip_routing", false)
    internal val activeGripBank get() = coordinator.activeGripBank

    internal fun setWholeGripRouting(enabled: Boolean): Boolean {
        if (!prepareRemoteChange()) return false
        profilePrefs.edit().putBoolean("whole_grip_routing", enabled).apply()
        releaseDesktopIfUnused()
        return true
    }

    internal fun bankMediaAction(mode: RockerMode, key: SonyKey, target: RemoteProfile): MediaMappingAction {
        val stored = profilePrefs.getString("grip_bank_${mode.name}_media_${key.name}", null)
        return MediaMappingAction.options(target == RemoteProfile.DESKTOP_MEDIA)
            .firstOrNull { it.name == stored && it != MediaMappingAction.RESUME_LAST }
            ?: coordinator.mediaMapping(key, target).takeUnless { it == MediaMappingAction.RESUME_LAST }
            ?: BridgeCoordinator.defaultMediaMapping(key)
    }

    internal fun bankCameraAction(mode: RockerMode, key: SonyKey): MappingAction =
        MappingAction.entries.firstOrNull { it.name == profilePrefs.getString("grip_bank_${mode.name}_camera_${key.name}", null) }
            ?: coordinator.mapping(key)

    internal fun bankCameraTarget(mode: RockerMode) = profilePrefs.getString(mode.cameraTargetKey, null)

    internal fun bankCameraChoices(): Map<String, String> = buildMap {
        dji.savedCameras.forEach { put(it.address, it.name) }
        val wifiKey = sonyWifi.cameraKey
        if (wifiKey != null && SonyCapture.entries.any(sonyWifi::supports)) put(wifiKey, sonyWifi.cameraName)
        insta360.key?.let { put(it, "Insta360 X4") }
    }

    internal fun bankCameraLabel(mode: RockerMode): String {
        val target = bankCameraTarget(mode)
        if (target == null) return "Active camera"
        if (target.isInsta360Target()) return insta360Status(target, true).label
        if (!target.startsWith(SONY_CAMERA_PREFIX)) return djiCameraStatus(target, gamepadDjiLink(target)).label
        return sonyWifiStatus(target, SonyCapture.entries.firstOrNull(sonyWifi::supports)).label
    }

    internal fun setBankCameraTarget(mode: RockerMode, target: String?): Boolean {
        if (rockerRoute(mode).target != RockerTarget.CAMERA || (target != null && target !in bankCameraChoices())) {
            remoteFeedback = "That camera is unavailable. Choose another camera or reconnect it."
            return false
        }
        if (bankCameraTarget(mode) == target) return true
        if (!prepareRemoteChange()) return false
        profilePrefs.edit().putString(mode.cameraTargetKey, target).apply()
        return true
    }

    internal fun setBankAction(mode: RockerMode, key: SonyKey, camera: Boolean, action: String): Boolean {
        if (!prepareRemoteChange()) return false
        val kind = if (camera) "camera" else "media"
        profilePrefs.edit().putString("grip_bank_${mode.name}_${kind}_${key.name}", action).apply()
        return true
    }

    internal fun rockerRoute(mode: RockerMode): RockerRoute {
        val prefix = "combined_rocker_${mode.name}"
        val target = RockerTarget.entries.firstOrNull { it.name == profilePrefs.getString("${prefix}_target", null) }
            ?: RockerTarget.UNASSIGNED
        val options = RockerAction.options(target)
        fun action(suffix: String): RockerAction {
            val stored = profilePrefs.getString("${prefix}_$suffix", null)
            return options.firstOrNull { it.name == stored } ?: RockerAction.UNASSIGNED
        }
        return RockerRoute(target, action("upper"), action("lower"))
    }

    private fun savedRockerPlayer(mode: RockerMode): String? =
        profilePrefs.getString("combined_rocker_${mode.name}_player", null)

    internal fun rockerPlayer(mode: RockerMode): String? = savedRockerPlayer(mode) ?: mediaTarget

    internal val shareRockerPlayback: Boolean
        get() {
            val zoom = rockerRoute(RockerMode.ZOOM).playbackOutput(rockerPlayer(RockerMode.ZOOM))
            val focus = rockerRoute(RockerMode.FOCUS).playbackOutput(rockerPlayer(RockerMode.FOCUS))
            return profilePrefs.getBoolean("share_rocker_playback", zoom != null && zoom == focus)
        }

    internal fun setShareRockerPlayback(share: Boolean): Boolean {
        if (!share && otherRockerWithOutput(RockerMode.FOCUS, rockerRoute(RockerMode.FOCUS), rockerPlayer(RockerMode.FOCUS)) != null) {
            remoteFeedback = "Give Zoom and Focus different playback outputs before turning off sharing."
            return false
        }
        if (!prepareRemoteChange()) return false
        profilePrefs.edit().putBoolean("share_rocker_playback", share).apply()
        return true
    }

    internal val shutterAccess: ShutterAccess
        get() = ShutterAccess.entries.firstOrNull {
            it.name == profilePrefs.getString("shutter_access", null)
        } ?: ShutterAccess.SHARED

    internal fun setShutterAccess(access: ShutterAccess): Boolean {
        if (!prepareRemoteChange()) return false
        profilePrefs.edit().putString("shutter_access", access.name).apply()
        return true
    }

    private fun shutterBlock(input: ShutterInput): String? =
        if (shutterAccess.allows(input)) null else "Camera shutter reserved for the ${shutterAccess.label.removeSuffix(" only")}."

    internal fun rockerPlaybackOwner(mode: RockerMode, route: RockerRoute, player: String?): RockerMode? =
        if (shareRockerPlayback) null else otherRockerWithOutput(mode, route, player)

    private fun otherRockerWithOutput(mode: RockerMode, route: RockerRoute, player: String?): RockerMode? {
        val output = route.playbackOutput(player) ?: return null
        return RockerMode.entries.firstOrNull { other ->
            other != mode && rockerRoute(other).playbackOutput(rockerPlayer(other)) == output
        }
    }

    internal fun setRockerRoute(mode: RockerMode, route: RockerRoute, player: String? = savedRockerPlayer(mode)): Boolean {
        if (remoteProfile != RemoteProfile.COMBINED) return false
        val selectedPlayer = player.takeIf { route.target == RockerTarget.ANDROID }
        val owner = rockerPlaybackOwner(mode, route, selectedPlayer ?: mediaTarget)
        if (owner != null) {
            remoteFeedback = "This playback output is already assigned to the ${owner.name} rocker."
            return false
        }
        if (route == rockerRoute(mode) && selectedPlayer == savedRockerPlayer(mode)) return true
        if (!prepareRemoteChange()) return false
        val prefix = "combined_rocker_${mode.name}"
        profilePrefs.edit().putString("${prefix}_target", route.target.name)
            .putString("${prefix}_upper", route.upper.name)
            .putString("${prefix}_lower", route.lower.name)
            .putString("${prefix}_player", selectedPlayer)
            .putBoolean("share_rocker_playback", shareRockerPlayback).apply()
        releaseDesktopIfUnused()
        return true
    }
    private val desktop: DesktopHidOutput by lazy {
        DesktopHidOutput(this) {
            cutOverRemoteInput(SystemClock.elapsedRealtimeNanos(), keepCasioRideHighlights = true)
            takeMacros.desktopConnectionChanged()
            log(desktopStatus)
        }
    }
    internal val desktopAddress get() = profilePrefs.getString("desktop_target", null)
    internal val desktopName get() = profilePrefs.getString("desktop_target_name", null)
    internal val desktopNeedsAssignment get() = desktopAddress == null &&
        profilePrefs.getBoolean(PortableRemoteProfile.DESKTOP_REASSIGN, false)
    internal val desktopTargetLabel get() =
        desktopName ?: if (desktopNeedsAssignment) "Reassign computer" else "Choose a computer"
    internal val desktopConnected get() = desktop.connected
    internal val desktopPairing get() = desktop.pairing
    internal val desktopConnecting get() = desktop.connecting
    internal val desktopStatus get() = desktop.status
    private data class DesktopResumeTarget(
        val address: String, val profileId: String, val target: RemoteProfile, val keepForManualRoutines: Boolean,
    )
    private var desktopResumeTarget: DesktopResumeTarget? = null
    private var desktopManualControls = false
    private val casio by lazy {
        CasioWatchInput(this, ::acceptCasioGesture, ::log, onAdvertisement = ::prepareCasioPhoneActions)
    }
    internal var cnctMainActivityVisible = false
    private val cnctShortcuts by lazy { CasioPhoneShortcuts(this) }
    private val phoneControls by lazy { PhoneControlOutput(this) }
    internal val hasDndAccess get() = phoneControls.hasDndAccess
    internal fun shortcutAppLabel(packageName: String) = cnctShortcuts.appLabel(packageName)
    internal fun cnctApps() = cnctShortcuts.apps()
    internal fun casioHoldSlot(find: Boolean) = CasioHoldSlot.forGesture(find, casioHoldsSwapped)
    internal fun casioHoldAction(slot: CasioHoldSlot) =
        slot.action(profilePrefs.getString(slot.actionKey, null), casioFindAction)
    internal fun casioHoldValue(slot: CasioHoldSlot) = profilePrefs.getString(slot.valueKey, null)
    internal fun casioHoldTarget(slot: CasioHoldSlot) = profilePrefs.getString(slot.cameraKey, null)
    internal fun casioHoldRoutine(slot: CasioHoldSlot): RoutineRef? = when (val command = casioHoldAction(slot).command) {
        CnctCommand.SavedRoutine -> findRoutine(casioHoldValue(slot))
        is CnctCommand.Macro -> command.take.routine
        else -> null
    }
    internal fun casioHoldSummary(slot: CasioHoldSlot): String {
        val action = casioHoldAction(slot)
        val value = casioHoldValue(slot)
        if (action.command == CnctCommand.SavedRoutine)
            return casioHoldRoutine(slot)?.let(::routineName) ?: "Choose a routine"
        val shortcut = action.command as? CnctCommand.Shortcut ?: return action.summary
        return value?.let { cnctShortcuts.label(shortcut, it) }
            ?: if (shortcut.requiresLocalDestination) "${shortcut.label} · Reassign" else action.summary
    }

    internal fun casioHoldDestination(slot: CasioHoldSlot) =
        casioDestination(casioHoldAction(slot).command, casioHoldTarget(slot), casioHoldRoutine(slot))

    internal fun casioHoldActions(slot: CasioHoldSlot): List<CasioCnctAction> {
        val current = casioHoldAction(slot)
        val other = CasioHoldSlot.entries.first { it != slot }
        return CasioCnctAction.entries.filter { action ->
            action == current || action in setOf(CasioCnctAction.WATCH_READY, CasioCnctAction.RUN_ROUTINE) ||
                (action != casioHoldAction(other) && action.command != casioShortAction.command)
        }
    }

    private var casioAcceptAfter = 0L
    private var casioRideHighlightAcceptAfter = 0L
    private data class CasioPhoneActions(
        val receivedAtNanos: Long,
        val actions: Map<WatchButton, () -> TargetDelivery>,
    )
    private var casioPhoneActions: CasioPhoneActions? = null
    private var casioFeedback = ""
    private var casioReceipt = 0L
    internal val casioWatchStatus get() = if (casioWatchAddress != null && !active) "Start the bridge to listen"
        else listOf(casioFeedback, casio.status).filter { it.isNotEmpty() }.joinToString("\n")
    internal val casioWatchAddress get() = mappingPrefs.getString("casio_watch", null)
    internal val casioShortAction get() = CasioShortAction.fromPreference(
        profilePrefs.getString("casio_short_action", null), profilePrefs.getBoolean("casio_short_capture", true),
    )
    internal val casioShortRoutine get() = findRoutine(profilePrefs.getString("casio_short_routine", null))
    internal val casioShortCameraTarget get() = profilePrefs.getString(CasioShortAction.CAMERA_TARGET_KEY, null)
    internal val casioShortDestination get() = casioDestination(casioShortAction.command, casioShortCameraTarget, casioShortRoutine)
    private fun casioDestination(command: CnctCommand?, cameraTarget: String?, routine: RoutineRef?): String? = when (command) {
        is CnctCommand.Macro -> routineDestinations(command.take.routine)
        CnctCommand.SavedRoutine -> routine?.let(::routineDestinations)
        is CnctCommand.PhoneMedia -> phonePlaybackDestination(command.action)
        is CnctCommand.DesktopMedia -> desktopPlaybackDestination()
        CnctCommand.Combined -> combinedDestination(ShutterInput.CASIO)
        is CnctCommand.Session -> if (RideSessionService.state.value?.rideId != null)
            "Active ride" else "Ride highlight · Start a ride"
        CnctCommand.NextTarget -> remoteProfile.casioFindTarget().label()
        CnctCommand.NextProfile -> namedProfiles.next?.name ?: "No other profile"
        CnctCommand.Shazam -> "Shazam on this phone"
        is CnctCommand.Volume -> "Phone media volume"
        else -> command?.cameraMapping?.let {
            gripCameraStatus(cameraTarget, it, modeAware = command == CnctCommand.Shutter).label
        }
    }

    internal fun casioCnctCameraChoices(action: CasioCnctAction): Map<String, String> {
        val command = action.command
        val mapping = command.cameraMapping ?: return emptyMap()
        return mappedCameraChoices(mapping, modeAware = command == CnctCommand.Shutter)
    }
    internal val casioShortSummary get() = if (casioShortAction == CasioShortAction.ROUTINE)
        casioShortRoutine?.let(::routineName) ?: "Choose a routine" else casioShortAction.label
    internal val casioFindAction get() = CasioFindAction.fromPreference(
        profilePrefs.getString("casio_find_action", null), profilePrefs.getBoolean("casio_find_switch", false),
    )
    private val casioHoldsUseDesktop get() = CasioHoldSlot.entries.any { slot ->
        when (casioHoldAction(slot).command) {
            is CnctCommand.DesktopMedia -> true
            CnctCommand.Combined -> combinedActions.desktop != MediaMappingAction.UNASSIGNED
            else -> false
        }
    }
    private fun controllerMappings() = PadButton.entries.map { ControllerAssignmentSlot(it) } + controllerOverrides()

    private fun routineUsesDesktop(take: RoutineRef): Boolean {
        if (routineDesktopAction(take) != MediaMappingAction.UNASSIGNED) return true
        val actions = routineDeviceActions(take.id)
        if (actions.isEmpty()) return false
        val ref = MediaAssignmentRouting.computerRef(desktopAddress) ?: return false
        val target = registeredDevices()[ref]?.id ?: return false
        return actions.any { it.device == target }
    }

    private val hasDesktopRoutines get() = routines.any(::routineUsesDesktop)
    private val registeredRoutinesUseAndroid get(): Boolean {
        val actions = routines.flatMap { routineDeviceActions(it.id) }
        if (actions.isEmpty()) return false
        val target = registeredDevices()[MediaAssignmentRouting.phone.ref]?.id ?: return false
        return actions.any { it.device == target }
    }

    private fun registeredMediaMappingsUse(ref: DeviceRef?): Boolean {
        if (ref == null) return false
        val assignments = registeredAssignmentEntries(includeDisabledInputs = false).values.flatten()
        if (assignments.isEmpty()) return false
        val device = registeredDevices()[ref]?.id ?: return false
        return assignments.any { it.device == device }
    }

    private val directDesktopMappingsUseLink get() = coordinator.gripUsesDesktop(combinedActions.desktop) ||
        registeredMediaMappingsUse(MediaAssignmentRouting.computerRef(desktopAddress)) ||
        casioHoldsUseDesktop || casioShortAction.command is CnctCommand.DesktopMedia ||
        controllerMappings().any { (button, device) ->
            gamepadAction(button, device).media?.availableOnDesktop == true &&
                gamepadMediaTarget(button, device).resolve(remoteProfile) == PadMediaTarget.COMPUTER
        }
    private val desktopMappingsUseLink get() = directDesktopMappingsUseLink || hasDesktopRoutines &&
        routineBindings(includePhoneButtons = true, includeDisabledInputs = false).values.any { routine ->
            routineUsesDesktop(RoutineRef(routine))
        }

    internal val remoteUsesDesktop get() = hasDesktopRoutines || directDesktopMappingsUseLink
    private fun keepDesktopLink(keepForManualRoutines: Boolean) =
        desktopManualControls || desktopMappingsUseLink || keepForManualRoutines && hasDesktopRoutines

    private val sonyRoutinesUseAndroid get() = assignableRemoteKeys.any { key ->
        sonyTakeMacro(key)?.let(::takeMacroSettings)?.phoneAction
            ?.let { it != MediaMappingAction.UNASSIGNED } == true
    }
    private val casioShortUsesAndroid get() = when (casioShortAction.command) {
        is CnctCommand.PhoneMedia -> true
        CnctCommand.SavedRoutine -> casioShortRoutine?.let(::takeMacroSettings)?.phoneAction
            ?.let { it != MediaMappingAction.UNASSIGNED } == true
        else -> false
    }
    private val gadgetbridgeUsesAndroid get() = gadgetbridgeEnabled && GadgetbridgeGesture.entries.any { gesture ->
        gadgetbridgeRoutine(gesture)?.let(::takeMacroSettings)?.phoneAction
            ?.let { it != MediaMappingAction.UNASSIGNED } == true
    }
    internal val remoteUsesAndroid get() = remoteProfile.usesAndroid || sonyRoutinesUseAndroid || registeredRoutinesUseAndroid ||
        registeredMediaMappingsUse(MediaAssignmentRouting.phone.ref) || casioShortUsesAndroid || gadgetbridgeUsesAndroid || controllerMappings().any { (button, device) ->
        when (val action = gamepadAction(button, device)) {
            PadAction.START_TAKE -> takeMacroSettings(TakeMacro.START.routine).phoneAction != MediaMappingAction.UNASSIGNED
            PadAction.STOP_TAKE -> takeMacroSettings(TakeMacro.STOP.routine).phoneAction != MediaMappingAction.UNASSIGNED
            PadAction.RUN_ROUTINE -> gamepadRoutine(button, device)?.let(::takeMacroSettings)?.phoneAction
                ?.let { phone -> phone != MediaMappingAction.UNASSIGNED } == true
            else -> action.media != null && gamepadMediaTarget(button, device).resolve(remoteProfile) == PadMediaTarget.PHONE
        }
    } || CasioHoldSlot.entries.any { slot ->
        when (casioHoldAction(slot).command) {
            is CnctCommand.PhoneMedia -> true
            CnctCommand.Combined -> combinedActions.android != MediaMappingAction.UNASSIGNED
            else -> casioHoldRoutine(slot)?.let { takeMacroSettings(it).phoneAction != MediaMappingAction.UNASSIGNED } == true
        }
    }
    private var mediaAccessAtLastCheck = false
    internal val remoteProfile get() = coordinator.profile
    internal val mediaAccessGranted get() = mediaOutput.hasAccess
    internal var mediaTarget: String? = null; private set
    internal var remoteFeedback = ""; private set
    val cameraOwnership = CameraSessionOwnership()
    private var restoringGalleryLease: CameraSessionOwnership.Lease? = null
    private var restoreDeadline = 0L
    private class GalleryCheck(val lease: CameraSessionOwnership.Lease, val deadline: Long,
        val resolved: (GalleryPreflight.Outcome)->Unit)
    private var galleryCheck: GalleryCheck? = null
    private fun cameraEvidence(client: DjiCameraClient = dji) = client.session.let { session ->
        CameraSessionOwnership.Evidence(session.auth == DjiSession.Auth.AUTHORIZED, session.hasFreshStatus,
            session.camera?.power, session.camera?.state, session.busy || session.firmwareBusy)
    }
    private var unconfirmedCameraderieRelease: Long? = null
    private var cameraderieRelease: GalleryBleRelease? = null
    internal fun cameraderieHandoffBlock(): String? {
        if (cameraderieRelease != null) return "Waiting for the camera’s Bluetooth connection to close."
        if (galleryOnly) return "Close the current Gallery session first."
        if (secondaryCamera?.hasOpenGatt == true) return "Disconnect the second camera before opening Cameraderie."
        if (!dji.hasOpenGatt && unconfirmedCameraderieRelease != null && bluetoothEnabled)
            return "Reconnect the camera in Devices before trying the handoff again."
        return cameraOwnership.companionHandoffBlock(
            dji.hasOpenGatt, cameraEvidence(), dji.waking, takeMacros.executing, sonyWifi.active,
        )
    }

    internal fun releaseCameraForCameraderie(complete: (String?) -> Unit) {
        cameraderieHandoffBlock()?.let { complete(it); return }
        val linkOpenedAt = dji.controlLinkOpenedAtNanos
        val watcher = if (dji.hasOpenGatt) {
            val camera = dji.controlCamera
            if (camera == null) {
                complete("The camera connection changed. Try opening Cameraderie again.")
                return
            }
            try {
                val device = adapter.getRemoteDevice(camera.address)
                GalleryBleRelease(this, device) { log(it.replace("Gallery BLE", "Cameraderie BLE")) }
                    .also { it.watch() }
            } catch (_: RuntimeException) {
                complete("Couldn’t observe the camera’s Bluetooth connection. Check Bluetooth access.")
                return
            }
        } else null
        if (watcher != null) {
            cameraderieRelease = watcher
            unconfirmedCameraderieRelease = linkOpenedAt
        }
        if (watcher != null || dji.scanning) {
            rearmRemoteInput()
            try {
                dji.disconnect()
                log("Camera client closed for Cameraderie. Reconnect manually from Devices.")
            } catch (_: RuntimeException) {
                cameraderieRelease?.close()
                cameraderieRelease = null
                complete("Couldn’t release the camera connection. Check Bluetooth and try again.")
                return
            }
        }
        if (watcher == null) {
            complete(null)
            return
        }
        watcher.await(onReleased = {
            cameraderieRelease = null
            if (!dji.hasOpenGatt && unconfirmedCameraderieRelease == linkOpenedAt) {
                unconfirmedCameraderieRelease = null
            }
            complete(null)
        }, onTimeout = {
            cameraderieRelease = null
            complete("Android didn’t confirm the camera disconnect. Reconnect in Devices before trying again.")
        })
    }

    /** Acquires ownership before releasing R-SDK. The separate gallery client starts afterward. */
    fun acquireGallery(): CameraSessionOwnership.Lease {
        return acquireCameraSession(false)
    }
    internal fun reserveGalleryOnly(): CameraSessionOwnership.Lease {
        check(galleryOnly && !active)
        val lease = cameraOwnership.reserveStandaloneGallery()
        pauseRemoteInput()
        return lease
    }
    internal fun checkGalleryCamera(lease: CameraSessionOwnership.Lease, resolved: (GalleryPreflight.Outcome)->Unit) {
        check(galleryOnly && cameraOwnership.isCurrent(lease) && lease.galleryPreflightPending && galleryCheck == null)
        check(dji.hasAuthorizedBookmark)
        dji.connectSaved()
        galleryCheck = GalleryCheck(lease, SystemClock.elapsedRealtime()+27000, resolved)
    }
    internal fun releaseGalleryPreflightLink(lease: CameraSessionOwnership.Lease) {
        check(galleryOnly && dji.session.profile?.id == 0xFF55)
        check(cameraOwnership.authorizeGalleryHandoff(lease,cameraEvidence()))
        dji.disconnect()
        log("Gallery-only status check confirmed an awake idle camera; releasing status link")
    }
    private fun pauseRemoteInput() {
        cancelDeviceAssignments("Camera session changed. Outcome unknown.")
        markGamepadCutover()
        takeMacros.cancel("Camera session changed. Press again when ready.")
        combined.clear()
        if (remoteUsesDesktop) desktop.stop()
        fenceCasioInput(SystemClock.elapsedRealtimeNanos())
        galleryInput.beginPause(decoder.pressedKeys())
        decoder.reset(); coordinator.resetInput()
    }
    fun acquireZoom(): CameraSessionOwnership.Lease = acquireCameraSession(true)
    private fun acquireCameraSession(zoom: Boolean): CameraSessionOwnership.Lease {
        check(secondaryCamera?.hasOpenGatt != true) { "Disconnect the second camera before opening this camera session." }
        val lease = if(zoom) cameraOwnership.enterZoom(active,cameraEvidence()) else cameraOwnership.enter(active,cameraEvidence())
        pauseRemoteInput()
        try { dji.disconnect() } catch(error: Exception) {
            cameraOwnership.stop(); galleryInput.finishPause(); decoder.reset(); coordinator.resetInput()
            log("Gallery handoff could not release the camera session; no gallery transport was opened")
            if(error is SecurityException) throw SecurityException("Bluetooth access was lost during gallery handoff")
            throw IllegalStateException("Reconnect the camera before opening gallery")
        }
        log("Camera ${if(zoom) "zoom test" else "gallery"} transition started; remote camera actions suspended")
        return lease
    }
    /** Gallery controller must close all of its resources before calling this. */
    fun releaseGallery(lease: CameraSessionOwnership.Lease) {
        if (!cameraOwnership.isCurrent(lease)) return
        if (galleryCheck?.lease === lease) galleryCheck = null
        if (!lease.bridgeWasActive && dji.hasOpenGatt) {
            try { dji.disconnect() } catch (_: SecurityException) { log("Permission revoked during gallery status check") }
        }
        fenceCasioInput(SystemClock.elapsedRealtimeNanos())
        decoder.reset(); coordinator.resetInput()
        if (!cameraOwnership.exit(lease)) { if(cameraOwnership.owner==CameraSessionOwnership.Owner.BRIDGE) galleryInput.finishPause(); return }
        restoringGalleryLease = lease; restoreDeadline = SystemClock.elapsedRealtime()+30000
        if (!active) { cameraOwnership.stop(); restoringGalleryLease = null; galleryInput.finishPause(); return }
        try { dji.connectSaved() } catch (error: Exception) {
            cameraOwnership.restorationFailed(lease,"Bridge reconnection failed. Power on the camera, leave playback, then select Reconnect camera.")
            log("Gallery closed; bridge reconnection failed. Reconnect camera to retry.")
            galleryController?.restorationFailed(0,if(error is SecurityException) GalleryConnectFlow.Category.PERMISSION else GalleryConnectFlow.Category.STATE_LOST)
        }
    }
    fun releaseZoom(lease: CameraSessionOwnership.Lease) = releaseGallery(lease)
    private fun bridgeCameraAction(block: () -> Unit) = safely {
        check(cameraOwnership.bridgeActionsAllowed) { "Close the camera test or gallery before using bridge camera controls" }
        block()
    }
    val logs get() = history.joinToString("\n")
    val nameRestorePending get() = sony.hasNameJournal()
    val sonyBondRecovery get() = sony.useLeBondRecovery
    fun setSonyBondRecovery(enabled: Boolean) { sony.useLeBondRecovery = enabled; log("Experimental Sony LE bond recovery enabled=$enabled; only during explicit pairing") }
    val remoteActionsArmed get() = coordinator.remoteActionsArmed
    val sonyPairingWindowState get() = sony.pairingWindowState
    val sonyPairingWindowRemainingSeconds get() = sony.pairingWindowRemainingSeconds
    val sonySavedBondState get() = sony.savedPeerBondState
    val sonyInputReceivedOnConnection get() = sony.inputReceivedOnConnection
    private val mappingPrefs by lazy { getSharedPreferences("mappings", Context.MODE_PRIVATE) }
    private val namedProfiles by lazy {
        NamedRemoteProfiles(getSharedPreferences("remote_profiles", Context.MODE_PRIVATE), mappingPrefs) { id ->
            getSharedPreferences("remote_profile_$id", Context.MODE_PRIVATE)
        }
    }
    private val profilePrefs get() = namedProfiles.settings
    internal val savedRemoteProfiles get() = namedProfiles.profiles
    internal val activeRemoteProfile get() = namedProfiles.active

    internal fun exportRemoteProfile() = namedProfiles.exportActive()
    internal fun importRemoteProfile(document: PortableRemoteProfile.Document) = namedProfiles.importProfile(document)

    internal fun createNamedRemoteProfile(
        name: String,
        copyCurrent: Boolean = false,
        template: NamedRemoteProfiles.Template? = null,
    ): String? {
        val trimmed = name.trim()
        namedProfiles.nameError(trimmed)?.let { return it }
        if (!prepareRemoteChange()) return remoteFeedback
        val previousDesktop = desktopAddress
        val created = when {
            template != null -> namedProfiles.createTemplate(trimmed, template)
            copyCurrent -> namedProfiles.createCopy(trimmed)
            else -> namedProfiles.createBlank(trimmed)
        }
        if (!created) return "Couldn’t save the profile. Check phone storage and retry."
        applyNamedRemoteProfile(previousDesktop)
        return null
    }

    internal fun renameNamedRemoteProfile(name: String): String? {
        val trimmed = name.trim()
        namedProfiles.nameError(trimmed, activeRemoteProfile.id)?.let { return it }
        if (!namedProfiles.renameActive(trimmed)) return "Couldn’t rename the profile. Check phone storage and retry."
        refreshBridgeProfileNotification()
        return null
    }

    internal fun selectNamedRemoteProfile(profile: NamedRemoteProfiles.Profile) {
        if (profile == activeRemoteProfile || !prepareRemoteChange()) return
        val previousDesktop = desktopAddress
        if (!namedProfiles.select(profile)) {
            remoteFeedback = "Couldn’t switch profiles. Try again."
            return
        }
        applyNamedRemoteProfile(previousDesktop)
    }

    private fun applyNamedRemoteProfile(previousDesktop: String?) {
        desktopManualControls = false
        loadRemoteProfileSettings()
        gadgetbridgeFeedback = ""
        lastGadgetbridgeGesture = null
        refreshGadgetbridgeInput()
        resetCasioProfileActions()
        if (desktopAddress != previousDesktop) {
            desktopResumeTarget = null
            desktop.stop()
        } else releaseDesktopIfUnused()
        refreshBridgeProfileNotification()
    }

    private fun loadRemoteProfileSettings() {
        coordinator.extendedControls = profilePrefs.getBoolean("extended",false)
        coordinator.modeAwareShutter = profilePrefs.getBoolean("mode_aware_shutter",false)
        coordinator.zoomThreshold = profilePrefs.getInt("zoom_threshold",0x50).coerceIn(0,255)
        val savedProfile = profilePrefs.getString("remote_profile",null)
        coordinator.selectProfile(RemoteProfile.entries.firstOrNull { it.name == savedProfile } ?: RemoteProfile.CAMERA)
        mediaTarget = profilePrefs.getString("media_target",null)
        for (key in assignableRemoteKeys) {
            val camera = profilePrefs.getString(key.name, null)
            val media = profilePrefs.getString("media_${key.name}", null)
            val desktop = profilePrefs.getString("desktop_${key.name}", null)
            coordinator.setMapping(key, MappingAction.entries.firstOrNull { it.name == camera }
                ?: BridgeCoordinator.defaultMapping(key))
            coordinator.setMediaMapping(key, MediaMappingAction.entries.firstOrNull { it.name == media }
                ?: BridgeCoordinator.defaultMediaMapping(key))
            coordinator.setMediaMapping(key, MediaMappingAction.options(forDesktop = true).firstOrNull { it.name == desktop }
                ?: BridgeCoordinator.defaultMediaMapping(key), RemoteProfile.DESKTOP_MEDIA)
        }
    }

    private fun refreshBridgeProfileNotification() {
        if (active && cameraOwnership.bridgeActionsAllowed) showGalleryQueueProgress(null)
    }
    val firmZoomPress get() = coordinator.zoomThreshold >= 0x50
    fun requireFirmZoomPress(enabled: Boolean) { if (firmZoomPress == enabled) return; rearmRemoteInput(); coordinator.zoomThreshold = if (enabled) 0x50 else 0; profilePrefs.edit().putInt("zoom_threshold",coordinator.zoomThreshold).apply(); log("Firm T/W press required=$enabled") }
    val extendedControls get() = coordinator.extendedControls
    fun enableExtendedControls(enabled: Boolean) { coordinator.extendedControls = enabled; profilePrefs.edit().putBoolean("extended",enabled).apply(); log("C1 and shutter controls enabled=$enabled; physical validation required") }
    val modeAwareShutter get() = coordinator.modeAwareShutter
    fun enableModeAwareShutter(enabled: Boolean) {
        coordinator.modeAwareShutter = enabled
        profilePrefs.edit().putBoolean("mode_aware_shutter",enabled).apply()
        log("Full shutter follows the active camera mode=$enabled; half-press and release have no action")
    }
    private fun gripExplicitCapture(action: MappingAction, modeAware: Boolean) = when {
        modeAware -> null
        action == MappingAction.CAPTURE_PHOTO -> SonyCapture.PHOTO
        action == MappingAction.START_RECORDING -> SonyCapture.START
        action == MappingAction.STOP_RECORDING -> SonyCapture.STOP
        else -> null
    }

    internal fun gripCameraTarget(key: SonyKey) = profilePrefs.getString(key.cameraTargetKey, null)

    internal fun gripCameraChoices(key: SonyKey, action: MappingAction): Map<String, String> =
        mappedCameraChoices(action, modeAware = key == SonyKey.SHUTTER_FULL && modeAwareShutter)

    private fun mappedCameraChoices(action: MappingAction, modeAware: Boolean): Map<String, String> = buildMap {
        if (action == MappingAction.UNASSIGNED) return@buildMap
        dji.savedCameras.forEach { put(it.address, it.name) }
        val wifiKey = sonyWifi.cameraKey
        val capture = gripExplicitCapture(action, modeAware)
        if (wifiKey != null && capture != null && sonyWifi.supports(capture)) put(wifiKey, sonyWifi.cameraName)
        if (capture != null || action.shootingMode() != null) insta360.key?.let { put(it, "Insta360 X4") }
    }

    private fun gripCameraStatus(target: String?, action: MappingAction, modeAware: Boolean) =
        when {
            target.isInsta360Target() -> insta360Status(target, gripExplicitCapture(action, modeAware) != null || action.shootingMode() != null)
            target?.startsWith(SONY_CAMERA_PREFIX) == true -> sonyWifiStatus(target, gripExplicitCapture(action, modeAware))
            else -> djiCameraStatus(target, gamepadDjiLink(target))
        }

    internal fun gripCameraLabel(key: SonyKey, action: MappingAction,
        modeAware: Boolean = key == SonyKey.SHUTTER_FULL && modeAwareShutter && action == MappingAction.CAPTURE_PHOTO,
    ): String = gripCameraStatus(gripCameraTarget(key), action, modeAware).label

    internal fun setMapping(key: SonyKey, action: MappingAction, target: String?): Boolean {
        if (target != null && target !in gripCameraChoices(key, action)) {
            remoteFeedback = "That camera control is unavailable. Choose another camera or reconnect it."
            return false
        }
        if (coordinator.mapping(key) == action && gripCameraTarget(key) == target) return true
        if (!prepareRemoteChange()) return false
        coordinator.setMapping(key, action)
        profilePrefs.edit().putString(key.name, action.name).putString(key.cameraTargetKey, target).apply()
        return true
    }

    internal fun mapping(key: SonyKey) = coordinator.mapping(key)

    private fun dispatchGripCamera(key: SonyKey, action: MappingAction, modeAware: Boolean, target: String?) {
        if (action == MappingAction.UNASSIGNED) {
            coordinator.dispatchCameraAction(action, key.name)
            return
        }
        val status = gripCameraStatus(target, action, modeAware)
        if (status.problem != null) {
            coordinator.reportBlockedOutput(status.label)
            return
        }
        fun fresh(readyAt: Long, receivedAt: Long = sonyInputReceivedAt): Boolean {
            if (receivedAt > readyAt) return true
            coordinator.reportBlockedOutput("Camera connection changed. Press the grip button again.")
            return false
        }
        if (target != null && target.isInsta360Target()) {
            val revision = gamepadRevision
            dispatchInsta360(target, gripExplicitCapture(action, modeAware), action.shootingMode(),
                sonyInput(key), ShutterInput.SONY) { delivery ->
                if (revision == gamepadRevision) remoteFeedback = delivery.detail
                confirmMappingDelivery(delivery)
                log("${key.name} · ${delivery.detail}")
            }
            return
        }
        if (target?.startsWith(SONY_CAMERA_PREFIX) == true) {
            if (!fresh(sonyWifi.controlsReadyAtNanos)) return
            val capture = gripExplicitCapture(action, modeAware) ?: return
            val revision = gamepadRevision
            routeWifiCamera(sonyInput(key), WifiCameraKind.SONY, target, CameraOperation.from(capture),
                execute = { receipt -> sonyWifi.capture(target, capture, gamepad = false, receipt) },
                onReceipt = { delivery ->
                    if (revision == gamepadRevision) remoteFeedback = delivery.detail
                    confirmMappingDelivery(delivery)
                    log("${key.name} · ${delivery.detail}")
                },
            )
            return
        }
        val client = gamepadDjiLink(target) ?: return
        val devices = registeredDevices()
        val grip = devices[LegacyDeviceRegistrations.gripRef(sony.savedPeerAddress)]?.id ?: LegacyDeviceRegistrations.legacyGrip
        val camera = devices[LegacyDeviceRegistrations.djiRef(client.controlCamera?.address)]?.id ?: LegacyDeviceRegistrations.activeCamera
        DjiAssignmentRouting.dispatch(
            LegacyInputEvents.gripInput(grip, key, sonyInputReceivedAt), action, modeAware, camera,
            send = { mappedAction, shutterByMode, input, receipt ->
                if (fresh(client.controlLinkOpenedAtNanos, input.receivedAtNanos)) {
                    client.remoteAction {
                        if (shutterByMode) client.session.shutterByMode(receipt)
                        else coordinator.dispatchCameraAction(mappedAction, key.name, receipt, session = client.session)
                    }
                    remoteFeedback = if (client === dji) client.session.lastCommand
                        else "${status.name} · ${client.session.lastCommand}"
                }
            },
            onReceipt = ::confirmMappingDelivery,
        )
    }
    internal fun mediaMapping(key: SonyKey) = coordinator.mediaMapping(key, remoteProfile)
    internal fun setMediaMapping(key: SonyKey, action: MediaMappingAction) {
        if (mediaMapping(key) == action || !prepareRemoteChange()) return
        coordinator.setMediaMapping(key, action, remoteProfile)
        profilePrefs.edit().putString(mediaMappingPref(key), action.name).apply()
        releaseDesktopIfUnused()
    }

    private fun mediaMappingPref(key: SonyKey) =
        if (remoteProfile == RemoteProfile.DESKTOP_MEDIA) "desktop_${key.name}" else "media_${key.name}"
    internal fun selectRemoteProfile(profile: RemoteProfile) {
        if (profile == remoteProfile || !prepareRemoteChange()) return
        coordinator.selectProfile(profile)
        profilePrefs.edit().putString("remote_profile",profile.name).apply()
        resetCasioProfileActions()
        releaseDesktopIfUnused()
        refreshBridgeProfileNotification()
    }

    internal fun desktopComputers() = desktop.computers()

    internal fun selectDesktopComputer(address: String): Boolean {
        val target = MediaAssignmentRouting.computerRef(address)
        if (target != null && target == MediaAssignmentRouting.computerRef(desktopAddress)) return true
        val computer = desktopComputers().firstOrNull { target == MediaAssignmentRouting.computerRef(it.address) }
        if (computer == null) {
            remoteFeedback = if (hasPermissions()) "Pair the computer in Android Bluetooth settings before selecting it."
                else "Allow Nearby devices access before selecting the computer."
            return false
        }
        if (!prepareRemoteChange()) return false
        savedComputers.reconcile(namedProfiles.computerSelections() + (computer.address to computer.name))
        desktopManualControls = false
        desktopResumeTarget = null
        desktop.stop()
        profilePrefs.edit().putString("desktop_target", computer.address).putString("desktop_target_name", computer.name)
            .remove(PortableRemoteProfile.DESKTOP_REASSIGN).apply()
        refreshBridgeProfileNotification()
        return true
    }

    private fun desktopAvailable(manualControls: Boolean = desktopManualControls) =
        active && (remoteUsesDesktop || manualControls) && cameraOwnership.bridgeActionsAllowed &&
            hasPermissions() && bluetoothEnabled

    internal fun connectDesktop(manualControls: Boolean = false) {
        val address = desktopAddress ?: return
        if (!desktopAvailable(manualControls) || !prepareRemoteChange()) return
        desktopResumeTarget = null
        desktopManualControls = manualControls
        desktop.connect(address, keepForManualRoutines = !manualControls && !desktopMappingsUseLink)
    }

    internal fun pressMediaControl(action: MediaMappingAction, computer: Boolean): TargetDelivery {
        val event = LegacyInputEvents.activation(DeviceId("software:manual-controls"), ControlId(action.name),
            SystemClock.elapsedRealtimeNanos())
        val kind = if (computer) MediaEndpointKind.COMPUTER else MediaEndpointKind.PHONE
        return routeMedia(event, kind, action) {
            if (computer) desktop.dispatch(action) else mediaOutput.dispatch(mediaTarget, action)
        }
    }

    internal fun pairDesktop(onReady: () -> Unit): Boolean {
        if (!active || !cameraOwnership.bridgeActionsAllowed || !hasPermissions() || !bluetoothEnabled) {
            remoteFeedback = "Turn on the bridge and Bluetooth before pairing a laptop."
            return false
        }
        if (!prepareRemoteChange()) return false
        desktopManualControls = false
        desktopResumeTarget = null
        desktop.pair(onReady)
        return true
    }

    internal fun suspendDesktop() {
        if (!desktopConnected && !desktopConnecting) return
        val keepForManualRoutines = desktop.keepsManualRoutines
        desktopResumeTarget = desktopAddress?.takeIf { keepDesktopLink(keepForManualRoutines) }
            ?.let { DesktopResumeTarget(it, activeRemoteProfile.id, remoteProfile, keepForManualRoutines) }
        desktop.stop("Desktop paused while OpenBridge is in the background.")
    }

    internal fun resumeDesktop() {
        val saved = desktopResumeTarget ?: return
        desktopResumeTarget = null
        val current = DesktopResumeTarget(desktopAddress.orEmpty(), activeRemoteProfile.id, remoteProfile,
            saved.keepForManualRoutines)
        if (saved != current || !desktopAvailable() || !keepDesktopLink(saved.keepForManualRoutines)) {
            desktopManualControls = false
            desktop.stop()
            return
        }
        desktop.connect(saved.address, saved.keepForManualRoutines)
    }

    internal fun disconnectDesktop() {
        desktopManualControls = false
        desktopResumeTarget = null
        desktop.stop()
        remoteFeedback = ""
    }

    private fun releaseDesktopIfUnused() {
        if (!desktopConnected && !desktopConnecting && desktopResumeTarget == null) return
        val keepForManualRoutines = desktopResumeTarget?.keepForManualRoutines ?: desktop.keepsManualRoutines
        if (keepDesktopLink(keepForManualRoutines)) return
        desktopResumeTarget = null
        desktop.stop()
    }
    internal fun pairedCasioWatches() = casio.pairedWatches()
    internal val controlInputsPaused get() = !cameraOwnership.bridgeActionsAllowed || !remoteActionsArmed
    internal val savedSonyGrip get() = sony.hasSavedPeer
    internal val pairedSonyGrip get() = sony.savedPeerBonded
    internal val sonyGripReady get() = active && !controlInputsPaused && runCatching { sony.pairingLinkReady }.getOrDefault(false)
    internal val casioConnected get() = active && casio.connected
    internal val casioListenerState get() = when {
        !hasPermissions() -> "Allow Nearby devices access"
        !bluetoothEnabled -> "Bluetooth off"
        !active -> "Bridge off"
        controlInputsPaused -> "Remote actions paused"
        else -> casio.status
    }

    internal var casioHandsFreeContext = Any()
        private set

    private fun resetCasioProfileActions() {
        fenceCasioInput(SystemClock.elapsedRealtimeNanos())
        casioHandsFreeContext = Any()
        CasioHandsFreeService.disarm(this)
        cnctShortcuts.cancel()
        casioFeedback = ""
    }

    internal fun selectCasioWatch(address: String?) {
        if (address == casioWatchAddress || !prepareRemoteChange()) return
        if (address != null && pairedCasioWatches().none { it.address == address }) return
        mappingPrefs.edit().putString("casio_watch", address).apply()
        resetCasioProfileActions()
        releaseDesktopIfUnused()
        if (active && address != null) casio.start(address) else casio.stop()
    }

    internal fun casioShortActions() = CasioShortAction.entries.filter { action ->
        action == casioShortAction || action in setOf(CasioShortAction.ROUTINE, CasioShortAction.UNASSIGNED) ||
            CasioHoldSlot.entries.none { action.command == casioHoldAction(it).command }
    }

    internal fun setCasioShortAction(action: CasioShortAction, routine: RoutineRef? = null, cameraTarget: String? = null): Boolean {
        if (action !in casioShortActions()) {
            remoteFeedback = "This action is already assigned to another watch button."
            return false
        }
        if (!canAssignRoutine("casio_short_routine", routine)) return false
        if ((action == CasioShortAction.ROUTINE && routine !in routines) ||
            (cameraTarget != null && action.cameraAction?.let { cameraTarget in gamepadCameraChoices(it) } != true)) {
            remoteFeedback = "The selected camera control or routine is unavailable."
            return false
        }
        if (action == casioShortAction && routine == casioShortRoutine && cameraTarget == casioShortCameraTarget) return true
        if (!prepareRemoteChange()) return false
        profilePrefs.edit().putString("casio_short_action", action.name)
            .putBoolean("casio_short_capture", action == CasioShortAction.SHUTTER)
            .putString(CasioShortAction.CAMERA_TARGET_KEY, cameraTarget)
            .putString("casio_short_routine", routine?.id).apply()
        releaseDesktopIfUnused()
        casioFeedback = ""
        return true
    }

    internal val casioFindRoutine get() = casioHoldRoutine(CasioHoldSlot.FIND)
    private val casioHoldsSwapped get() = profilePrefs.getBoolean("casio_holds_swapped", false)

    internal fun setCasioHoldsSwapped(swapped: Boolean) {
        if (swapped == casioHoldsSwapped || !prepareRemoteChange()) return
        profilePrefs.edit().putBoolean("casio_holds_swapped", swapped).apply()
        resetCasioProfileActions()
    }

    internal fun setCasioFindAction(action: CasioFindAction, routine: RoutineRef? = null) {
        setCasioHoldAction(CasioHoldSlot.FIND, CasioHoldSlot.FIND.action(null, action), routine?.id)
    }

    internal fun setCasioCnctAction(action: CasioCnctAction, value: String? = null, cameraTarget: String? = null) =
        setCasioHoldAction(CasioHoldSlot.CNCT, action, value, cameraTarget)

    internal fun setCasioHoldAction(
        slot: CasioHoldSlot, action: CasioCnctAction, value: String? = null, cameraTarget: String? = null,
    ): Boolean {
        if (action !in casioHoldActions(slot)) {
            remoteFeedback = "This action is already assigned to another watch button."
            return false
        }
        val normalized = when (val command = action.command) {
            is CnctCommand.Shortcut -> command.normalize(value.orEmpty()) ?: return false
            CnctCommand.SavedRoutine -> findRoutine(value)?.id ?: return false
            else -> null
        }
        if (cameraTarget != null && cameraTarget !in casioCnctCameraChoices(action)) {
            remoteFeedback = "That camera control is unavailable. Choose another camera or reconnect it."
            return false
        }
        val routine = when (val command = action.command) {
            CnctCommand.SavedRoutine -> findRoutine(normalized)
            is CnctCommand.Macro -> command.take.routine
            else -> null
        }
        if (!canAssignRoutine(slot.valueKey, routine)) return false
        if (action == CasioCnctAction.OPEN_APP && routines.any {
                phoneActionKey(takeMacroSettings(it)) == (PhoneControl.OPEN_APP to normalized) &&
                    it.id in routineBindings().values
            }) {
            remoteFeedback = "This app shortcut is already assigned to another input."
            return false
        }
        if (action == casioHoldAction(slot) && normalized == casioHoldValue(slot) && cameraTarget == casioHoldTarget(slot)) return true
        if (!prepareRemoteChange()) return false
        profilePrefs.edit().putString(slot.actionKey, action.name).putString(slot.valueKey, normalized)
            .putString(slot.cameraKey, cameraTarget).apply()
        resetCasioProfileActions()
        releaseDesktopIfUnused()
        return true
    }

    internal fun mediaTargets() = mediaOutput.targets()
    internal fun mediaRouteSummaries(players: Set<String>) = mediaOutput.routeSummaries(players)
    internal fun loadPhoneAudioDevices(update: (List<String>) -> Unit) = mediaOutput.loadPhoneAudioDevices(update)
    internal fun mediaTargetLabel(name: String) = mediaOutput.label(name)
    internal fun selectMediaTarget(target: String) {
        if (target !in mediaTargets()) {
            remoteFeedback = "The media app is no longer available. Choose an active app."
            return
        }
        if (target == mediaTarget) return
        val share = shareRockerPlayback
        val rockerOutputs = RockerMode.entries.map { mode ->
            rockerRoute(mode).playbackOutput(savedRockerPlayer(mode) ?: target)
        }
        if (!share && rockerOutputs.first() != null && rockerOutputs.first() == rockerOutputs.last()) {
            remoteFeedback = "Give Zoom and Focus different playback outputs under Remote → Routing and assignments."
            return
        }
        if (!prepareRemoteChange()) return
        mediaTarget = target
        profilePrefs.edit().putString("media_target",target).apply()
        refreshBridgeProfileNotification()
    }
    internal fun restoreRemoteMappings() {
        if (remoteProfile == RemoteProfile.COMBINED || !prepareRemoteChange()) return
        val edit = profilePrefs.edit()
        for (key in assignableRemoteKeys) {
            if (remoteProfile == RemoteProfile.CAMERA) {
                coordinator.setMapping(key,BridgeCoordinator.defaultMapping(key))
                edit.remove(key.name).remove(key.cameraTargetKey)
            } else {
                coordinator.setMediaMapping(key, BridgeCoordinator.defaultMediaMapping(key), remoteProfile)
                edit.remove(mediaMappingPref(key))
            }
        }
        edit.apply()
        releaseDesktopIfUnused()
        remoteFeedback = "Default button mappings restored."
    }
    private fun prepareRemoteChange(): Boolean {
        if (!cameraOwnership.bridgeActionsAllowed) {
            remoteFeedback = "Close the camera gallery or test before changing the remote."
            return false
        }
        if (insta360.busy || sonyWifi.busy || !dji.discardUnsentRemoteActions() || secondaryCamera?.discardUnsentRemoteActions() == false) {
            remoteFeedback = "Wait for the camera command to finish sending, then try again."
            return false
        }
        val hadRoutine = routineArmed || takeMacros.executing
        cnctShortcuts.cancel()
        rearmRemoteInput()
        if (!inputIdentificationActive) resetInputIdentificationResults()
        if (!hadRoutine) takeMacros.clear()
        combined.clear()
        remoteFeedback = ""
        return true
    }
    private fun rearmRemoteInput() {
        cancelDeviceAssignments("Remote setup changed. Outcome unknown.")
        cutOverRemoteInput(SystemClock.elapsedRealtimeNanos())
        takeMacros.cancel("Remote or target connection changed. Press again when ready.")
    }

    private fun fenceCasioInput(cutoverNanos: Long, keepRideHighlights: Boolean = false) {
        casioAcceptAfter = maxOf(casioAcceptAfter, cutoverNanos)
        if (!keepRideHighlights) casioRideHighlightAcceptAfter = casioAcceptAfter
        casioPhoneActions = null
    }

    private fun cutOverRemoteInput(cutoverNanos: Long, keepCasioRideHighlights: Boolean = false) {
        markGamepadCutover()
        refreshGadgetbridgeInput()
        fenceCasioInput(cutoverNanos, keepCasioRideHighlights)
        galleryInput.cutOver(decoder.pressedKeys(),casioAcceptAfter)
        coordinator.resetInput()
        if (inputIdentificationActive) resetInputIdentificationResults()
    }
    private fun refreshMediaAccess() {
        val granted = mediaAccessGranted
        if (granted == mediaAccessAtLastCheck) return
        mediaAccessAtLastCheck = granted
        rearmRemoteInput()
        remoteFeedback = if (granted) "" else "Android media access is off."
    }
    val requiredPermissions get() = PermissionPolicy.required(Build.VERSION.SDK_INT).toTypedArray()
    fun hasPermissions() = requiredPermissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    private val adapter get() = getSystemService(BluetoothManager::class.java).adapter
    val bluetoothEnabled get() = adapter?.isEnabled == true

    override fun onCreate() {
        super.onCreate()
        routineAlarm.register()
        // Raw Sony packets are retained in a private per-run log, never uploaded.
        val logDir = java.io.File(filesDir,"logs").apply { mkdirs() }
        val existing = logDir.listFiles()?.sortedBy { it.lastModified() } ?: emptyList()
        existing.dropLast(4).forEach { it.delete() }
        fileLog = java.io.File(logDir,"bridge-${System.currentTimeMillis()}.log").bufferedWriter()
        startupLog("Bridge service lifecycle event=CREATE active=false startup_requested=false")
        RideSessionService.state.observeForever(routineRideObserver)
        ContextCompat.registerReceiver(this, microphoneDetach, IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        dji = DjiCameraClient(this, getSharedPreferences("dji", Context.MODE_PRIVATE),
            log = ::log, changed = { observeRoutineCameraState(RoutineCameraLink.PRIMARY) }, onControlLinkOpened = { openedAt ->
            cutOverRemoteInput(openedAt, keepCasioRideHighlights = true)
            takeMacros.cameraConnectionChanged()
            scheduleBridgeTick()
        }, onControlLinkClosed = {
            cutOverRemoteInput(SystemClock.elapsedRealtimeNanos(), keepCasioRideHighlights = true)
            // The session reports an in-flight recording result. The step owns its failure policy.
            takeMacros.cameraConnectionChanged()
        })
        coordinator = BridgeCoordinator(dji.session,::log) { cameraOwnership.bridgeActionsAllowed }
        loadRemoteProfileSettings()
        coordinator.cameraDestination = { activeCameraDestination() }
        coordinator.sonyCameraDestination = ::gripCameraLabel
        coordinator.registeredSonyOutput = { key ->
            val event = sonyInput(key)
            val action = deviceAssignment(event.trigger)
            if (action.isEmpty()) {
                assignmentRuns.remove(ShutterInput.SONY)
                false
            } else {
                runDeviceAssignment(event, action, ShutterInput.SONY) { results -> remoteFeedback = results }
                true
            }
        }
        coordinator.sonyCameraOutput = { key, action, modeAware ->
            dispatchGripCamera(key, action, modeAware, gripCameraTarget(key))
        }
        coordinator.mediaOutput = { key, action ->
            remoteFeedback = timedMedia("Sony", sonyInput(key), mediaTarget, action).detail
            log(remoteFeedback)
        }
        coordinator.desktopOutput = { key, action ->
            remoteFeedback = timedDesktopMedia("Sony", sonyInput(key), action).detail
            if (remoteFeedback.isNotBlank()) log(remoteFeedback)
        }
        coordinator.sonyShutterBlock = { shutterBlock(ShutterInput.SONY) }
        coordinator.reportBlockedOutput = { remoteFeedback = it; log(it) }
        coordinator.rockerBlock = { mode ->
            if (mode == RockerMode.FOCUS && rockerPlaybackOwner(mode, rockerRoute(mode), rockerPlayer(mode)) != null) {
                "This playback output is reserved for the Zoom rocker."
            } else null
        }
        coordinator.combinedOutput = { dispatchCombined() }
        coordinator.playbackDestination = ::gripPlaybackDestination
        coordinator.combinedPreview = { combinedDestination(ShutterInput.SONY) }
        coordinator.rideMarkerKey = { sonyRideMarkerKey }
        coordinator.sessionOutput = { action ->
            remoteFeedback = "Saving ride highlight…"
            val revision = gamepadRevision
            RideSessionService.dispatch(action, sonyInputReceivedAt.takeIf { it > 0 }) { delivery ->
                if (gamepadRevision == revision) remoteFeedback = delivery.detail
                confirmMappingDelivery(delivery)
                log("Sony · ${delivery.detail}")
            }
        }
        coordinator.sonyRoutine = { sonyTakeMacro(it) }
        coordinator.bankRoutine = ::bankTakeMacro
        coordinator.routineLabel = ::routineName
        coordinator.routineDestination = ::routineDestinations
        coordinator.sonyRoutineOutput = { key, take ->
            runMappedRoutine(sonyInput(key), take, shutterInput = ShutterInput.SONY)?.let { remoteFeedback = it }
        }
        coordinator.rockerRoute = ::rockerRoute
        coordinator.wholeGripRouting = { wholeGripRouting }
        coordinator.bankMediaMapping = ::bankMediaAction
        coordinator.bankCameraMapping = ::bankCameraAction
        coordinator.bankCameraDestination = { mode, action -> gripCameraStatus(bankCameraTarget(mode), action, modeAware = false).label }
        coordinator.bankCameraOutput = { mode, key, action ->
            dispatchGripCamera(key, action, modeAware = false, target = bankCameraTarget(mode))
        }
        coordinator.rockerMediaOutput = { mode, key, action ->
            remoteFeedback = timedMedia("Sony", sonyInput(key), rockerPlayer(mode), action).detail
            log(remoteFeedback)
        }
        coordinator.rockerCameraOutput = { action ->
            dji.remoteAction { coordinator.dispatchCameraAction(action, "Sony rocker", ::confirmMappingDelivery) }
            remoteFeedback = dji.session.lastCommand
        }
        sony = SonyPeripheral(this,::log,::updateSonyState,
            ::acceptRemotePacket,{
                sonyPairingCompletion.resetQuietPeriod()
                rearmRemoteInput()
                decoder.reset()
            }, sonyPairingCompletion::confirmBond)
        // These actions are system-protected. Bluetooth can run under a separate privileged UID.
        if (Build.VERSION.SDK_INT >= 36) {
            registerReceiver(receiver,IntentFilter().apply {
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED); addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_ENCRYPTION_CHANGE)
                if (Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1) {
                    addAction(BluetoothDevice.ACTION_KEY_MISSING)
                }
                addAction(BluetoothDevice.ACTION_PAIRING_REQUEST); addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            },Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(receiver,IntentFilter().apply {
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED); addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_PAIRING_REQUEST); addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            })
        }
        log("OpenBridge ready. Waiting for live device state. No automatic recording or command replay.")
    }
    private fun updateSonyState(detail: String, connected: Boolean, bonded: Boolean) {
        sonyState = detail
        sonyConnected = connected
        sonyBonded = bonded
        if (!remoteActionsArmed && connected && bonded && sony.pairingLinkReady) {
            sonyPairingCompletion.confirmBond()
        }
    }

    private var sonyInputReceivedAt = 0L

    private fun sonyInput(key: SonyKey): InputEvent {
        val grip = registeredDevices()[LegacyDeviceRegistrations.gripRef(sony.savedPeerAddress)]?.id
            ?: LegacyDeviceRegistrations.legacyGrip
        return LegacyInputEvents.gripInput(grip, key, sonyInputReceivedAt)
    }

    private fun routeMedia(
        input: InputEvent, kind: MediaEndpointKind, action: MediaMappingAction,
        computerAddress: String? = desktopAddress, send: () -> TargetDelivery,
    ): TargetDelivery {
        val ref = when (kind) {
            MediaEndpointKind.PHONE -> MediaAssignmentRouting.phone.ref
            MediaEndpointKind.COMPUTER -> MediaAssignmentRouting.computerRef(computerAddress)
        }
        val device = registeredDevices()[ref]?.id ?: DeviceId("legacy:media:${kind.name}")
        return MediaAssignmentRouting.dispatch(input, kind, device, action, send)
    }

    private fun timedMedia(input: String, event: InputEvent, target: String?, action: MediaMappingAction, confirm: Boolean = true): TargetDelivery {
        val delivery = routeMedia(event, MediaEndpointKind.PHONE, action) { mediaOutput.dispatch(target, action) }
        recordBleMediaTiming(input, "phone", event.receivedAtNanos, action, delivery)
        if (confirm) confirmMappingDelivery(delivery)
        return delivery
    }

    private fun timedDesktopMedia(input: String, event: InputEvent, action: MediaMappingAction, confirm: Boolean = true): TargetDelivery {
        val delivery = routeMedia(event, MediaEndpointKind.COMPUTER, action) { desktop.dispatch(action) }
        recordBleMediaTiming(input, "desktop", event.receivedAtNanos, action, delivery)
        if (confirm) confirmMappingDelivery(delivery)
        return delivery
    }

    private fun recordBleMediaTiming(
        input: String, output: String, receivedAt: Long, action: MediaMappingAction, delivery: TargetDelivery,
    ) {
        if (receivedAt <= 0) return
        val ageMs = (SystemClock.elapsedRealtimeNanos() - receivedAt) / 1_000_000L
        logMediaTiming(input, output, action, delivery, receivedAt / 1_000_000L, ageMs, "elapsed")
    }

    private fun logMediaTiming(
        input: String, output: String, action: MediaMappingAction, delivery: TargetDelivery,
        eventMs: Long, ageMs: Long, clock: String,
    ) {
        Log.i("OpenGripMediaTiming", "input=$input output=$output action=${action.name} state=${delivery.state} " +
            "input_to_request_ms=${ageMs.coerceAtLeast(0L)} event_${clock}_ms=$eventMs")
    }

    private fun acceptRemotePacket(bytes: ByteArray, receivedAtNanos: Long) {
        if (!active) return
        if (!remoteActionsArmed) sonyPairingCompletion.resetQuietPeriod()
        val receivedAtMillis = receivedAtNanos / 1_000_000
        if (!cameraOwnership.bridgeActionsAllowed) {
            galleryInput.observePaused(bytes,receivedAtMillis)
            decoder.reset()
            coordinator.resetInput()
            log("Sony input ignored while camera gallery owns the session")
            return
        }
        val event = decoder.decode(bytes,receivedAtMillis)
        lastButton = if(event == null) "Unknown / suppressed: ${bytes.hex()}" else "${event.key} ${event.edge} intensity=${event.intensity}"
        log(lastButton)
        if (event == null) return
        if (remoteProfile.usesAndroid) refreshMediaAccess()
        if (!galleryInput.allow(event,receivedAtNanos)) {
            log("${event.key} ignored until released after a remote or camera transition")
            return
        }
        if (inputIdentificationActive) {
            val trigger = sonyInput(event.key).trigger.takeUnless { it.device == LegacyDeviceRegistrations.legacyGrip }
            val control = IdentifiedControl.Grip(event.key).takeIf { event.edge == Edge.PRESS }
            val observed = identifyInput("Sony grip · ${event.key.label()} · ${event.edge.name.lowercase()}", control, trigger)
            if (!observed) return
            coordinator.preview(event) { key, action, destination ->
                if (identifiedControl == IdentifiedControl.Grip(key)) {
                    identifiedSonyAssignment = listOf(action, destination).filter(String::isNotBlank).joinToString("\n")
                    identifiedSonyBank = coordinator.activeGripBank
                }
            }
            return
        }
        sonyInputReceivedAt = receivedAtNanos
        try {
            if (remoteProfile == RemoteProfile.CAMERA) dji.remoteAction { coordinator.accept(event) }
            else coordinator.accept(event)
        } finally {
            sonyInputReceivedAt = 0L
        }
    }
    private fun confirmedRecordingState(client: DjiCameraClient?): Recording {
        val session = client?.session ?: return Recording.UNKNOWN
        return if (session.hasFreshStatus && session.camera?.power == 0 && !session.trafficSuspended)
            session.recording else Recording.UNKNOWN
    }

    private fun observeRoutineCameraState(link: RoutineCameraLink) {
        if (!takeMacros.awaitingRecordingChange) return
        val client = if (link == RoutineCameraLink.PRIMARY) dji else secondaryCamera
        if (takeMacros.observeRecording(confirmedRecordingState(client), link)) {
            activateArmedRoutineWake()
            // Leave the camera callback before any step can issue the next command.
            scheduleBridgeTick()
        }
    }

    internal fun routineSupportsRecordingTrigger(take: RoutineRef): Boolean {
        val target = takeMacroSettings(take).cameraTarget
        return target?.let { !it.isInsta360Target() && !it.startsWith(SONY_CAMERA_PREFIX) } ?: true
    }

    internal fun runTakeMacroFromUi(
        take: RoutineRef,
        delayMs: Long = 0,
        description: String = "",
        recordingTarget: Recording? = null,
        keepAwakeForCountdown: Boolean = false,
        wakeAtScheduledTime: Boolean = false,
    ) {
        remoteFeedback = when {
            !active || !cameraOwnership.bridgeActionsAllowed ->
                "Turn on the bridge and close any camera test before running a routine."
            recordingTarget != null && !routineSupportsRecordingTrigger(take) ->
                "Recording-event triggers require a DJI camera with current recording status."
            recordingTarget != null -> {
                val target = takeMacroSettings(take).cameraTarget
                val current = confirmedRecordingState(routineDjiLink(target))
                if (current == Recording.UNKNOWN) "${routineCameraLabel(target)} · wait for normal Video status."
                else runTakeMacro(take, delayMs = 15 * 60_000L, description = description,
                    recordingChange = RecordingRoutineStart(recordingTarget, current)).orEmpty()
            }
            else -> runTakeMacro(take, delayMs = delayMs, description = description,
                keepAwakeForCountdown = keepAwakeForCountdown, wakeAtScheduledTime = wakeAtScheduledTime).orEmpty()
        }
    }

    private fun routinePhoneTarget(settings: TakeMacroSettings): String? =
        if (settings.phoneAction == MediaMappingAction.LIKE_TRACK) SPOTIFY_PACKAGE
        else settings.phonePlayer.takeIf { settings.usesSelectedPhonePlayer } ?: mediaTarget

    internal fun prepareRideStartRoutine(take: RoutineRef): (String) -> String? {
        val revision = gamepadRevision
        val profile = activeRemoteProfile.id
        val startedAt = SystemClock.elapsedRealtimeNanos()
        val settings = takeMacroSettings(take)
        val needsPlayer = settings.usesSelectedPhonePlayer
        val target = routinePhoneTarget(settings)
        val player = if (needsPlayer) mediaOutput.routineTargetSession(target) else null
        val preparedPhone = if (needsPlayer) mediaOutput.prepareRoutineAction(target, settings.phoneAction, player) else null
        var pending = true
        return run@{ rideId ->
            if (!pending) return@run null
            pending = false
            val reason = when {
                !active || !cameraOwnership.bridgeActionsAllowed -> "The bridge is unavailable."
                activeRemoteProfile.id != profile || gamepadRevision != revision -> "The remote or its target changed."
                RideSessionService.state.value?.rideId != rideId -> "The ride is no longer active."
                SystemClock.elapsedRealtimeNanos() - startedAt >= 5_000_000_000L -> "Ride startup took too long."
                needsPlayer && target == PHONE_PLAYER_REASSIGN -> "Reassign the routine’s phone media app."
                needsPlayer && mediaOutput.routineTargetSession(target) != player -> "The selected player session changed."
                else -> runTakeMacro(take, receivedAtNanos = startedAt, preparedPhone = preparedPhone,
                    rideHighlightAtNanos = null)
            }
            reason?.let {
                "${routineName(take)} · Missed ride start · $it".also { feedback ->
                    remoteFeedback = feedback
                    log(feedback)
                }
            }
        }
    }

    private fun runMappedRoutine(
        event: InputEvent,
        routine: RoutineRef,
        shutterInput: ShutterInput?,
        gamepad: Boolean = false,
        preparedPhone: (() -> TargetDelivery)? = null,
    ): String? {
        var result: RoutineLaunchResult? = null
        RoutineAssignmentRouting.route(event, event.trigger, routine.id,
            launch = { id, input ->
                val saved = findRoutine(id)
                if (saved == null) RoutineLaunchResult.Blocked("Choose a saved routine.")
                else runTakeMacro(saved, receivedAtNanos = input.receivedAtNanos.takeIf { it > 0 },
                    gamepad = gamepad, confirmMapping = true, preparedPhone = preparedPhone, shutterInput = shutterInput,
                    sourceEvent = input)
                    ?.let { RoutineLaunchResult.Blocked(it) } ?: RoutineLaunchResult.Started
            },
            onLaunch = { result = it },
        )
        return when (val launch = result) {
            RoutineLaunchResult.Started -> null
            is RoutineLaunchResult.Blocked -> launch.detail
            null -> "Routine assignment unavailable."
        }
    }

    private fun runTakeMacro(
        take: RoutineRef,
        receivedAtNanos: Long? = null,
        gamepad: Boolean = false,
        delayMs: Long = 0,
        description: String = "",
        recordingChange: RecordingRoutineStart? = null,
        confirmMapping: Boolean = false,
        preparedPhone: (() -> TargetDelivery)? = null,
        rideHighlightAtNanos: Long? = receivedAtNanos,
        shutterInput: ShutterInput? = null,
        keepAwakeForCountdown: Boolean = false,
        wakeAtScheduledTime: Boolean = false,
        sourceEvent: InputEvent? = null,
        executionOwner: Any? = null,
        onFinished: (ActionReceipt) -> Unit = {},
    ): String? {
        if (findRoutine(take.id) == null) return "Choose a saved routine."
        val settings = takeMacroSettings(take)
        if (settings.deviceSteps.any { it.action == null }) return "Reassign the device actions in this routine before running it."
        val cameraClient = routineDjiLink(settings.cameraTarget)
        val instaTarget = settings.cameraTarget?.takeIf { settings.cameraEnabled && it.isInsta360Target() }
        val instaOpenedAt = instaTarget?.takeIf { it == insta360.key }?.let { insta360.readyAtNanos }
        fun instaUnavailable(): String? = when {
            instaTarget == null -> null
            instaOpenedAt == null || insta360.key != instaTarget -> "Reconnect the assigned Insta360 X4."
            insta360.readyAtNanos != instaOpenedAt -> "X4 connection changed. Trigger the routine again."
            else -> null
        }
        val sonyTarget = settings.cameraTarget?.takeIf { settings.cameraEnabled && it.startsWith(SONY_CAMERA_PREFIX) }
        val sonyCapture = settings.sonyCapture().takeIf { sonyTarget != null }
        val sonyOpenedAt = sonyTarget?.takeIf { sonyWifi.cameraKey == it }?.let { sonyWifi.controlsReadyAtNanos }
        if (sonyOpenedAt != null && receivedAtNanos != null && receivedAtNanos <= sonyOpenedAt)
            return "Sony camera connection changed. Trigger the routine again."
        fun sonyUnavailable(): String? = when {
            sonyTarget == null -> null
            sonyCapture == null -> "Choose photo, start recording, or stop recording for the Sony camera."
            sonyWifi.cameraKey != sonyTarget || sonyOpenedAt == null -> "Reconnect the assigned Sony camera."
            sonyWifi.controlsReadyAtNanos != sonyOpenedAt -> "Sony camera connection changed. Trigger the routine again."
            !sonyWifi.supports(sonyCapture) -> "The Sony camera does not report ${sonyCapture.label} right now."
            else -> null
        }
        if (settings.cameraEnabled && profilePrefs.contains("take_${take.id}_x4_preset")) {
            if (settings.x4Preset == null) return "Edit the invalid X4 shooting preset before running this routine."
            if (instaTarget == null) return "Reassign the X4 camera for this shooting preset."
        }
        if (instaTarget != null && receivedAtNanos != null && receivedAtNanos <= insta360.readyAtNanos)
            return "Camera connection changed. Trigger the routine again."
        if (instaTarget != null && settings.condition == RoutineCondition.CAMERA_READY) {
            instaUnavailable()?.let { return it }
        }
        if (settings.cameraEnabled && receivedAtNanos != null && cameraClient != null &&
            receivedAtNanos <= cameraClient.controlLinkOpenedAtNanos)
            return "Camera connection changed. Trigger the routine again."
        val cameraSession = cameraClient?.session
        val cameraOpenedAt = cameraClient?.controlLinkOpenedAtNanos
        val phoneTarget = routinePhoneTarget(settings)
        fun allowed() = when (settings.condition) {
            RoutineCondition.ALWAYS -> true
            RoutineCondition.CAMERA_READY -> when {
                instaTarget != null -> instaUnavailable() == null
                sonyTarget != null -> sonyUnavailable() == null
                else -> cameraSession?.hasFreshStatus == true &&
                    cameraSession.camera?.power == 0 && !cameraSession.trafficSuspended
            }
            RoutineCondition.PLAYER_ACTIVE -> phoneTarget in mediaTargets()
            RoutineCondition.RIDE_ACTIVE -> RideSessionService.state.value?.rideId != null
        }
        if (!allowed()) return "${routineName(take)} skipped · ${settings.condition.label} required."
        if (!settings.hasActions) return "Add an action to this routine."
        val directory by lazy(::registeredDevices)
        val mic = routineMic
        val computerAddress = desktopAddress
        val needsDesktop = settings.desktopAction != MediaMappingAction.UNASSIGNED
        val needsPlayer = settings.usesSelectedPhonePlayer
        val player = if (needsPlayer && preparedPhone == null) {
            mediaOutput.routineTargetSession(phoneTarget)
        } else null
        val trigger = if (delayMs > 0) {
            val profile = activeRemoteProfile.id
            val needsRide = settings.rideHighlight || settings.condition == RoutineCondition.RIDE_ACTIVE
            val ride = if (needsRide) {
                RideSessionService.state.value?.rideId ?: return "Start a ride in Sessions before arming."
            } else null
            val needsCamera = settings.cameraEnabled || settings.condition == RoutineCondition.CAMERA_READY ||
                recordingChange != null
            val microphoneRefs = settings.deviceSteps.mapNotNull { step -> step.action?.device?.let(directory::ref) }
                .filter { it.adapter == SavedOutputDevices.microphoneAdapter }
            val needsMicrophone = settings.micPreset != RoutineMicPreset.NONE || microphoneRefs.isNotEmpty()
            val selectedMicrophone = mic?.identity?.let(SavedOutputDevices::receiverRef)
            fun unavailable(): String? {
                if (needsCamera) {
                    (instaUnavailable() ?: sonyUnavailable())?.let { return it }
                }
                return when {
                    !active || !cameraOwnership.bridgeActionsAllowed -> "The bridge is unavailable."
                    activeRemoteProfile.id != profile -> "The remote profile changed."
                    !allowed() -> "${settings.condition.label} required."
                    needsCamera && instaTarget == null && sonyTarget == null && (cameraSession?.auth != DjiSession.Auth.AUTHORIZED ||
                        !cameraSession.hasFreshStatus || cameraSession.trafficSuspended ||
                        cameraClient?.controlLinkOpenedAtNanos != cameraOpenedAt) -> "${routineCameraLabel(settings.cameraTarget)} · unavailable."
                    ride != null && RideSessionService.state.value?.rideId != ride ->
                        "The original ride is no longer active."
                    needsPlayer && phoneTarget == PHONE_PLAYER_REASSIGN -> "Reassign the routine’s phone media app."
                    needsPlayer && (player == null || player != mediaOutput.routineTargetSession(phoneTarget)) ->
                        "The selected player session is unavailable."
                    needsDesktop && !desktop.readyForRoutine(computerAddress) -> "Connect the selected computer before arming."
                    settings.usesObs && settings.obsNeedsAssignment -> "Reassign the OBS connection in this routine."
                    settings.usesObs && (obsAddress == null || obsPermissionRequired) -> "OBS is unavailable."
                    settings.micPreset != RoutineMicPreset.NONE && micNeedsReassignment(settings, mic) ->
                        "Reassign the USB microphone in this routine."
                    needsMicrophone && (mic == null || mic !== routineMic || micUsb?.available(mic.device) != true ||
                        microphoneRefs.any { it != selectedMicrophone }) ->
                        "Read the assigned USB receiver in Devices before arming this routine."
                    else -> null
                }
            }
            unavailable()?.let { return it }
            TakeMacroRunner.Trigger(
                SystemClock.elapsedRealtime() + delayMs, description, recordingChange,
                requiresCamera = needsCamera,
                requiresMicrophone = needsMicrophone,
                cameraLink = when {
                    instaTarget != null || sonyTarget != null -> RoutineCameraLink.WIFI
                    cameraClient === dji -> RoutineCameraLink.PRIMARY
                    else -> RoutineCameraLink.SECONDARY
                },
                requiresDesktop = needsDesktop,
                rideId = ride,
                unavailable = ::unavailable,
            )
        } else null
        val cameraWrite = Any()
        fun routineInput(): InputEvent = sourceEvent ?: LegacyInputEvents.activation(
            DeviceId("software:routines"), ControlId(take.id), receivedAtNanos ?: SystemClock.elapsedRealtimeNanos(),
        )
        val camera = if (instaTarget != null) {
            var cancelCapture: (() -> Unit)? = null
            TakeMacroRunner.Step("Insta360 X4", settings.camera, cancel = { cancelCapture?.invoke() },
                observesCompletion = true) { deadline, finish ->
                val blocked = shutterInput?.takeIf { settings.cameraPhoto }?.let(::shutterBlock) ?: instaUnavailable()
                when {
                    blocked != null -> finish(TargetDelivery.failed(blocked))
                    insta360.busy -> finish(TargetDelivery.failed("The Insta360 X4 is busy."))
                    else -> {
                        val preset = settings.x4Preset
                        val mode = settings.shootingMode
                        val operation = when {
                            preset != null -> CameraOperation.PRESET
                            mode != null -> CameraOperation.from(mode)
                            settings.cameraPhoto -> CameraOperation.PHOTO
                            settings.recording -> CameraOperation.START
                            else -> CameraOperation.STOP
                        }
                        routeWifiCamera(routineInput(), WifiCameraKind.INSTA360, instaTarget, operation,
                            execute = { receipt ->
                                cancelCapture = when {
                                    preset != null -> insta360.applyPreset(instaTarget, preset, deadline, receipt)
                                    mode != null -> insta360.selectMode(instaTarget, mode, deadline, receipt)
                                    else -> insta360.capture(instaTarget, settings.cameraPhoto, settings.recording, deadline, receipt)
                                }
                            },
                            onReceipt = finish,
                        )
                    }
                }
            }
        } else if (sonyTarget != null) {
            TakeMacroRunner.Step("Sony Wi-Fi camera", settings.camera, cancel = {
                sonyWifi.cancelCapture(owner = cameraWrite)
            }) { deadline, finish ->
                val blocked = shutterInput?.takeIf { settings.cameraPhoto }?.let(::shutterBlock)
                val unavailable = blocked ?: sonyUnavailable()
                if (unavailable != null) finish(TargetDelivery.failed(unavailable))
                else {
                    val capture = checkNotNull(sonyCapture)
                    routeWifiCamera(routineInput(), WifiCameraKind.SONY, sonyTarget, CameraOperation.from(capture),
                        execute = { receipt -> sonyWifi.captureOwned(sonyTarget, capture, false, cameraWrite, deadline, receipt) },
                        onReceipt = finish,
                    )
                }
            }
        } else if (settings.cameraEnabled) {
            val send = when (settings.shootingMode) {
                ShootingMode.PHOTO -> cameraSession?.let { session ->
                    { complete: (TargetDelivery) -> Unit -> session.selectPhotoMode(complete) }
                }
                ShootingMode.VIDEO -> cameraSession?.let { session ->
                    { complete: (TargetDelivery) -> Unit -> session.selectVideoMode(complete) }
                }
                null -> if (settings.cameraPhoto) cameraSession?.prepareRoutinePhoto()
                    else cameraSession?.prepareRoutineRecording(settings.recording)
            }
            val shutterBlocked = shutterInput?.takeIf { settings.cameraPhoto }?.let(::shutterBlock)
            TakeMacroRunner.Step("Camera", settings.camera, cancel = { cameraClient?.discardUnsentAction(cameraWrite) },
                observesCompletion = settings.shootingMode != null || !settings.cameraPhoto) { deadlineMs, finish ->
                if (shutterBlocked != null) {
                    finish(TargetDelivery.failed(shutterBlocked))
                } else if (cameraClient == null || send == null) {
                    finish(TargetDelivery.failed(routineCameraLabel(settings.cameraTarget)))
                } else {
                    cameraClient.remoteAction(gamepad, limit = DjiCameraClient.WriteLimit(cameraWrite, deadlineMs)) {
                        send { delivery ->
                            cameraClient.discardUnsentAction(cameraWrite)
                            finish(delivery)
                        }
                    }
                }
            }
        } else null
        val phone = if (settings.phoneAction != MediaMappingAction.UNASSIGNED) {
            val send = if (phoneTarget == PHONE_PLAYER_REASSIGN) {
                { TargetDelivery.failed("Reassign the routine’s phone media app.") }
            } else preparedPhone ?: mediaOutput.prepareRoutineAction(phoneTarget, settings.phoneAction, player)
            TakeMacroRunner.Step("Android media", settings.phone) { _, finish ->
                finish(routeMedia(routineInput(), MediaEndpointKind.PHONE, settings.phoneAction, send = send))
            }
        } else null
        val computer = if (needsDesktop) {
            val send = desktop.prepareRoutineAction(computerAddress, settings.desktopAction)
            TakeMacroRunner.Step("Computer media", settings.desktop) { _, finish ->
                finish(routeMedia(routineInput(), MediaEndpointKind.COMPUTER, settings.desktopAction, computerAddress, send))
            }
        } else null
        val obs = if (settings.obsRecording) {
            var cancelObs: (() -> Unit)? = null
            TakeMacroRunner.Step("OBS", settings.obs, cancel = { cancelObs?.invoke() },
                observesCompletion = true) { deadlineMs, finish ->
                if (settings.obsNeedsAssignment) {
                    finish(TargetDelivery.failed("Reassign the OBS connection in this routine."))
                } else {
                    cancelObs = sendObs(ObsAction.Recording(settings.recording), deadlineMs, complete = finish)
                }
            }
        } else null
        val ride = if (settings.rideHighlight) {
            val marker = RideSessionService.prepare(SessionAction.ADD_HIGHLIGHT, rideHighlightAtNanos)
            TakeMacroRunner.Step("Ride highlight", settings.ride, cancel = marker::cancel,
                observesCompletion = true, send = marker::send)
        } else null
        val microphone = microphoneStep(settings, mic)
        val tasker = if (settings.taskerEnabled) {
            TakeMacroRunner.Step("Tasker", settings.tasker) { _, finish ->
                finish(taskerOutput.send(settings.taskerTask))
            }
        } else null
        val wake = if (settings.wakeEnabled) wakeStep(settings) else null
        val phoneControl = settings.phoneControl?.let { command ->
            TakeMacroRunner.Step(phoneControlLabel(settings), settings.phoneControlPolicy,
                observesCompletion = command == PhoneControl.DND_OFF) { _, finish ->
                val result = if (command == PhoneControl.OPEN_APP) {
                    settings.shortcutApp?.let { cnctShortcuts.openApp(it, cnctMainActivityVisible) }
                        ?: TargetDelivery.failed("Reassign the installed app for this shortcut.")
                } else phoneControls.send(command)
                if (!result.accepted && confirmMapping) vibrateMapping(false)
                finish(result)
            }
        }
        val configured = mapOf(
            RoutineStepKind.CAMERA to camera, RoutineStepKind.PHONE to phone, RoutineStepKind.DESKTOP to computer,
            RoutineStepKind.OBS to obs, RoutineStepKind.RIDE to ride, RoutineStepKind.MIC to microphone,
            RoutineStepKind.TASKER to tasker, RoutineStepKind.WAKE to wake, RoutineStepKind.PHONE_CONTROL to phoneControl,
        )
        val planned = settings.steps()
        val event = routineInput()
        val steps = planned.mapNotNull { step ->
            when (step) {
                is RoutineStep.BuiltIn -> configured[RoutineStepKind.valueOf(step.slot)]
                is RoutineStep.DeviceAction -> prepareRoutineDeviceStep(directory, step, event, shutterInput)
            }
        }
        val started = takeMacros.start(routineName(take), steps, trigger, executionOwner, onFinished) {
            if (confirmMapping) playMappingSound()
        }
        if (!started) return "A routine is already running."
        if (trigger != null) {
            // A timed lease also covers a missed callback or a stalled step.
            val wakeBudget = steps.sumOf { (it.policy.timeoutSeconds + 1) * 1_000L } + 5_000L
            if (wakeAtScheduledTime) {
                if (!routineAlarm.schedule(trigger.deadlineMs)) {
                    takeMacros.cancel("Android alarm access is unavailable.")
                    return "Allow Alarms & reminders or arm while awake."
                }
                armedRoutineWake = ArmedRoutineWake("OpenBridge:ScheduledRoutine", wakeBudget)
            } else if (recordingChange != null) {
                armedRoutineWake = ArmedRoutineWake("OpenBridge:CameraEventRoutine", wakeBudget)
            } else if (keepAwakeForCountdown && delayMs in 1..60_000L) {
                holdRoutineWakeLock("OpenBridge:RoutineCountdown", delayMs + wakeBudget)
            }
        }
        scheduleBridgeTick()
        gamepadMacro = gamepad
        remoteFeedback = ""
        return null
    }

    private fun prepareRoutineDeviceStep(
        directory: DeviceDirectory, step: RoutineStep.DeviceAction, input: InputEvent, shutterInput: ShutterInput?,
    ): TakeMacroRunner.Step {
        val action = checkNotNull(step.action)
        val device = directory.find(action.device)
        val isMicrophone = device?.adapter == SavedOutputDevices.microphoneAdapter
        val selectedMicrophone = routineMic.takeIf { isMicrophone }
        val media = MediaAssignmentRouting.mapping(action.id)
        val prepared = when {
            media == null -> null
            device?.adapter == MediaEndpointKind.PHONE.adapter -> {
                val player = if (media == MediaMappingAction.LIKE_TRACK) SPOTIFY_PACKAGE else mediaTarget
                mediaOutput.prepareRoutineAction(player, media)
            }
            device?.adapter == MediaEndpointKind.COMPUTER.adapter ->
                desktop.prepareRoutineAction(directory.ref(action.device)?.localId, media)
            else -> null
        }
        var execution: AssignmentExecution? = null
        return TakeMacroRunner.Step.withReceipt(DeviceAssignments.actionLabel(directory, action), step.policy,
            cancel = { execution?.cancel("Device action interrupted. Outcome unknown.") },
            kind = RoutineStepKind.MIC.takeIf { isMicrophone }) { deadline, finish ->
            if (isMicrophone && selectedMicrophone !== routineMic) {
                val failure = TargetDelivery.failed("USB microphone connection changed. Read the receiver and run the routine again.")
                finish(ActionReceipt(failure))
                return@withReceipt
            }
            val dispatch = AssignmentExecution(listOf(action), SystemClock::elapsedRealtime,
                timeoutMs = { (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0) }) { update ->
                finish(update.receipt)
            }
            execution = dispatch
            dispatchDeviceActions(registeredDevices(), input, listOf(action),
                DeviceActionOrigin(shutterInput, fromRoutine = true, preparedMedia = prepared), dispatch)
        }
    }

    private fun wakeStep(settings: TakeMacroSettings): TakeMacroRunner.Step {
        val canceled = AtomicBoolean()
        val obsProbe = if (settings.waitForObs && !settings.obsNeedsAssignment) newObsOutput() else null
        return TakeMacroRunner.Step("Wake computer", settings.wake, cancel = {
            canceled.set(true)
            obsProbe?.cancel()
        }) send@{ deadline, finish ->
            if (settings.waitForObs && settings.obsNeedsAssignment) {
                finish(TargetDelivery.failed("Reassign the OBS connection in this routine."))
                return@send
            }
            val target = settings.wakeTarget
            if (target == null || obsPermissionRequired) {
                finish(TargetDelivery.failed(if (target == null) "Configure the wake target in the routine."
                    else "Allow Local network access in Devices → Outputs."))
                return@send
            }
            val credentials = if (obsProbe != null) runCatching { obsSettings.credentials() }.getOrNull() else null
            if (obsProbe != null && credentials == null) {
                finish(TargetDelivery.failed("Configure the OBS connection before waiting for OBS."))
                return@send
            }
            fun verifyObs() {
                if (canceled.get()) return
                val now = SystemClock.elapsedRealtime()
                if (now >= deadline - 500) {
                    finish(TargetDelivery(TargetDelivery.State.UNKNOWN, "Wake sent. OBS did not respond."))
                    return
                }
                checkNotNull(obsProbe).execute(checkNotNull(credentials), ObsAction.Readiness,
                    minOf(now + 1_500, deadline - 500)) { result ->
                    when (result.state) {
                        TargetDelivery.State.ACKNOWLEDGED -> finish(TargetDelivery(result.state, "Wake sent. OBS ready."))
                        TargetDelivery.State.FAILED -> finish(TargetDelivery.failed("Wake sent. ${result.detail}"))
                        else -> handler.postDelayed({ verifyObs() }, minOf(500L,
                            (deadline - 500 - SystemClock.elapsedRealtime()).coerceAtLeast(0)))
                    }
                }
            }
            wakeWorker.execute {
                if (canceled.get() || SystemClock.elapsedRealtime() >= deadline) return@execute
                val sent = runCatching { target.send() }.isSuccess
                handler.post {
                    if (!canceled.get()) {
                        when {
                            !sent -> finish(TargetDelivery.failed("Couldn’t send the wake packet. Check Wi-Fi and Local network access."))
                            obsProbe != null -> verifyObs()
                            else -> finish(TargetDelivery(TargetDelivery.State.SENT, "Wake packet sent."))
                        }
                    }
                }
            }
        }
    }

    private fun combinedDestination(input: ShutterInput): String {
        val actions = combinedActions
        return listOfNotNull(
            if (actions.photo) {
                val action = shutterBlock(input) ?: "Take photo"
                "$action · ${activeCameraDestination()}"
            } else null,
            actions.android.takeUnless { it == MediaMappingAction.UNASSIGNED }?.let {
                "${it.label()} · ${phonePlaybackDestination(it)}"
            },
            actions.desktop.takeUnless { it == MediaMappingAction.UNASSIGNED }?.let {
                "${it.label()} · ${desktopPlaybackDestination()}"
            },
        ).joinToString("\n").ifBlank { "No action assigned" }
    }

    private fun dispatchCombined(casioEvent: InputEvent? = null, preparedPhone: (() -> TargetDelivery)? = null) {
        val input = if (casioEvent == null) "Sony" else "Casio"
        val source = casioEvent ?: sonyInput(SonyKey.MOVIE)
        val receivedAt = source.receivedAtNanos
        combined.send(
            combinedActions,
            photo = { complete ->
                val block = shutterBlock(if (casioEvent == null) ShutterInput.SONY else ShutterInput.CASIO)
                if (block != null) complete(TargetDelivery.failed(block))
                else if (casioEvent != null && receivedAt <= dji.controlLinkOpenedAtNanos) {
                    complete(TargetDelivery.failed("Camera connection changed. Hold CNCT again."))
                } else {
                    dji.remoteAction { dji.session.capturePhoto(complete) }
                }
            },
            android = { action ->
                if (casioEvent == null) timedMedia(input, source, mediaTarget, action, confirm = false)
                else {
                    val delivery = routeMedia(source, MediaEndpointKind.PHONE, action) {
                        preparedPhone?.invoke() ?: TargetDelivery.failed("The watch mapping changed. Press the watch again.")
                    }
                    recordBleMediaTiming(input, "phone", receivedAt, action, delivery)
                    delivery
                }
            },
            desktop = { action -> timedDesktopMedia(input, source, action, confirm = false) },
            onSuccess = ::playMappingSound,
        )
        remoteFeedback = ""
        log(combinedFeedback.replace("\n", " | "))
    }

    private val controlTest = ControlTest<IdentifiedControl>()
    internal val inputIdentificationActive get() = controlTest.listening
    internal val inputIdentificationTarget get() = controlTest.target
    internal val inputIdentificationFeedback get() = controlTest.feedback
    internal sealed interface IdentifiedControl {
        val label: String

        data class Controller(val button: PadButton, val device: DeviceId? = null) : IdentifiedControl {
            override val label get() = button.label
        }

        data class Grip(val key: SonyKey) : IdentifiedControl {
            override val label get() = key.label()
        }

        data class Gadgetbridge(val gesture: GadgetbridgeGesture) : IdentifiedControl {
            override val label get() = "Gadgetbridge ${gesture.label.lowercase()}"
        }

        enum class Watch(override val label: String) : IdentifiedControl {
            SHORT_PRESS("Casio short press"), CNCT("Casio CNCT"), FIND("Casio FIND")
        }
    }

    internal val identifiedControl get() = controlTest.selection?.control
    internal val identifiedTrigger get() = controlTest.selection?.trigger
    internal var identifiedSonyAssignment: String? = null
        private set
    internal var identifiedSonyBank: RockerMode? = null
        private set

    private fun clearIdentifiedSonyRoute() {
        identifiedSonyAssignment = null
        identifiedSonyBank = null
    }

    private fun resetInputIdentificationResults() {
        controlTest.reset()
        clearIdentifiedSonyRoute()
    }

    internal fun startInputIdentification(device: DeviceId? = null): Boolean {
        if (device != null) {
            val input = registeredDevices().find(device)
            if (input?.enabled != true || input.capabilities.controls.isEmpty()) {
                remoteFeedback = "Open the input in Devices to reconnect or turn it on."
                return false
            }
        }
        if (!prepareRemoteChange()) return false
        controlTest.start(device)
        clearIdentifiedSonyRoute()
        refreshBridgeProfileNotification()
        return true
    }

    internal fun stopInputIdentification(clearResults: Boolean = false) {
        val listening = inputIdentificationActive
        controlTest.stop(clearResults)
        if (clearResults) clearIdentifiedSonyRoute()
        if (!listening) return
        rearmRemoteInput()
        refreshBridgeProfileNotification()
    }

    private fun identifyInput(
        detail: String, control: IdentifiedControl? = null, trigger: Trigger? = null, source: DeviceId? = trigger?.device,
    ): Boolean {
        val selected = control?.takeIf {
            trigger == null || registeredDevices().find(trigger.device)?.let { device ->
                DeviceAssignments.control(device, trigger)
            } != null
        }?.let { ControlTest.Selection(it, trigger) }
        val observed = controlTest.observe(detail, source, selected)
        if (observed && selected != null) clearIdentifiedSonyRoute()
        return observed
    }

    internal var learningFeedback = ""; private set
    private var learningRemote = false

    internal fun startRemoteLearning(): Boolean {
        if (inputIdentificationActive) {
            remoteFeedback = "Finish Test a button before starting another dry run."
            return false
        }
        if (!active || !remoteActionsArmed) return false
        if (!prepareRemoteChange()) return false
        learningRemote = true
        learningFeedback = ""
        coordinator.learnAssignment = { key, action, target ->
            showLearnedInput("Sony · ${key.label()}", action, target)
        }
        return true
    }

    internal fun stopRemoteLearning() {
        if (!learningRemote) return
        learningRemote = false
        coordinator.learnAssignment = null
        rearmRemoteInput()
    }

    private fun activeCameraDestination(client: DjiCameraClient = dji): String {
        val name = client.controlCameraName ?: client.savedCamera?.name ?: "DJI camera"
        return when {
            !client.hasOpenGatt -> "$name · Not connected"
            !client.connected -> "$name · Connecting"
            client.session.auth != DjiSession.Auth.AUTHORIZED -> "$name · Camera not authorized"
            !client.session.hasFreshStatus || client.session.trafficSuspended -> "$name · Camera not ready"
            else -> name
        }
    }

    private fun showLearnedInput(input: String, action: String, target: String) {
        learningFeedback = listOf(activeRemoteProfile.name, input, action, target, "Dry run")
            .filter(String::isNotBlank).joinToString(" · ")
    }

    private fun prepareCasioPhoneActions(receivedAtNanos: Long) {
        casioPhoneActions = null
        if (receivedAtNanos <= casioAcceptAfter || inputIdentificationActive || learningRemote || controlInputsPaused) return
        val actions = buildMap {
            for ((button, slot) in listOf(
                WatchButton.LOWER_LEFT to casioHoldSlot(find = false),
                WatchButton.FIND_PHONE to casioHoldSlot(find = true),
            )) {
                prepareCasioPhoneAction(casioHoldAction(slot).command, casioHoldValue(slot))?.let { put(button, it) }
            }
            prepareCasioPhoneAction(casioShortAction.command, casioShortRoutine?.id)?.let { put(WatchButton.LOWER_RIGHT, it) }
        }
        if (actions.isNotEmpty()) casioPhoneActions = CasioPhoneActions(receivedAtNanos, actions)
    }

    private fun prepareCasioPhoneAction(command: CnctCommand?, value: String?): (() -> TargetDelivery)? {
        if (command is CnctCommand.PhoneMedia) return mediaOutput.prepareWatchAction(mediaTarget, command.action)
        if (command == CnctCommand.Combined) return combinedActions.android
            .takeUnless { it == MediaMappingAction.UNASSIGNED }?.let { mediaOutput.prepareWatchAction(mediaTarget, it) }
        val routine = when (command) {
            is CnctCommand.Macro -> command.take.routine
            CnctCommand.SavedRoutine -> findRoutine(value)
            else -> null
        } ?: return null
        val settings = takeMacroSettings(routine)
        if (settings.phoneAction == MediaMappingAction.UNASSIGNED) return null
        return mediaOutput.prepareRoutineAction(routinePhoneTarget(settings), settings.phoneAction)
    }

    private fun isIndependentCasioRideHighlight(button: WatchButton): Boolean {
        val slot = when (button) {
            WatchButton.LOWER_LEFT -> casioHoldSlot(find = false)
            WatchButton.FIND_PHONE -> casioHoldSlot(find = true)
            else -> null
        }
        val command = if (slot != null) casioHoldAction(slot).command else casioShortAction.command
        if (command is CnctCommand.Session) return true
        val routine = (if (slot != null) casioHoldRoutine(slot) else casioShortRoutine) ?: return false
        val settings = takeMacroSettings(routine)
        return settings.condition in setOf(RoutineCondition.ALWAYS, RoutineCondition.RIDE_ACTIVE) &&
            settings.rideHighlight && settings.deviceSteps.isEmpty() &&
            settings.order.none { it != RoutineStepKind.RIDE && settings.includes(it) }
    }

    private fun acceptCasioGesture(button: WatchButton, receivedAtNanos: Long) {
        val preparedPhone = casioPhoneActions?.takeIf { it.receivedAtNanos == receivedAtNanos }?.actions?.get(button)
        casioPhoneActions = null
        if (!active || !hasPermissions() || !cameraOwnership.bridgeActionsAllowed ||
            !remoteActionsArmed || receivedAtNanos <= casioRideHighlightAcceptAfter
        ) return
        if (receivedAtNanos <= casioAcceptAfter && !isIndependentCasioRideHighlight(button)) return
        if (button == WatchButton.LOWER_RIGHT) {
            val scanToReadMs = (SystemClock.elapsedRealtimeNanos() - receivedAtNanos) / 1_000_000
            log("Casio lower-right short press scan_to_read_ms=$scanToReadMs")
        }
        if (inputIdentificationActive) {
            val gesture = when (button) {
                WatchButton.LOWER_LEFT -> IdentifiedControl.Watch.CNCT
                WatchButton.FIND_PHONE -> IdentifiedControl.Watch.FIND
                WatchButton.LOWER_RIGHT -> IdentifiedControl.Watch.SHORT_PRESS
                else -> null
            }
            val trigger = casioInput(button, receivedAtNanos).trigger.takeUnless { it.device == LegacyDeviceRegistrations.legacyWatch }
            identifyInput(gesture?.label ?: "Casio watch · ${button.name}", gesture, trigger)
            return
        }
        if (learningRemote) {
            when (button) {
                WatchButton.LOWER_LEFT, WatchButton.FIND_PHONE -> {
                    val find = button == WatchButton.FIND_PHONE
                    val slot = casioHoldSlot(find)
                    val input = if (find) "Casio FIND hold" else "Casio CNCT hold"
                    showLearnedInput(input, casioHoldSummary(slot), casioHoldDestination(slot).orEmpty())
                }
                WatchButton.LOWER_RIGHT -> {
                    val command = casioShortAction.command
                    val target = casioShortDestination ?: when (command) {
                        is CnctCommand.Session -> "Ride session"
                        CnctCommand.SavedRoutine -> "Routine"
                        else -> ""
                    }
                    val action = if (command == CnctCommand.Shutter || command is CnctCommand.Camera && command.action == MappingAction.CAPTURE_PHOTO)
                        shutterBlock(ShutterInput.CASIO) ?: casioShortSummary else casioShortSummary
                    showLearnedInput("Casio · Lower-right short press", action, target)
                }
                else -> Unit
            }
            return
        }
        val event = casioInput(button, receivedAtNanos)
        val assigned = deviceAssignment(event.trigger)
        if (assigned.isNotEmpty()) {
            if (receivedAtNanos <= casioAcceptAfter) return
            val receipt = ++casioReceipt
            runDeviceAssignment(event, assigned, ShutterInput.CASIO, isCurrent = { receipt == casioReceipt }) { results ->
                casioFeedback = results
            }
            return
        }
        casioReceipt++
        when (button) {
            WatchButton.LOWER_LEFT, WatchButton.FIND_PHONE -> {
                val find = button == WatchButton.FIND_PHONE
                val slot = casioHoldSlot(find)
                val input = if (find) "Casio FIND hold" else "Casio CNCT hold"
                dispatchCasioCommand(button, input, casioHoldAction(slot).command, casioHoldValue(slot),
                    receivedAtNanos, casioHoldTarget(slot), preparedPhone)
            }
            WatchButton.LOWER_RIGHT -> casioShortAction.command?.let { command ->
                val input = "Casio lower-right short press"
                dispatchCasioCommand(button, input, command, casioShortRoutine?.id, receivedAtNanos, casioShortCameraTarget, preparedPhone)
            }
            else -> Unit
        }
    }

    private val mappingSoundPreferences by lazy { getSharedPreferences("interface", Context.MODE_PRIVATE) }
    private val mappingBeepUri get() = Uri.parse("android.resource://$packageName/${R.raw.mapping_confirmation}")
    private var mappingSoundPlayer: MediaPlayer? = null

    private fun stopMappingSound() {
        mappingSoundPlayer?.release()
        mappingSoundPlayer = null
    }

    private fun vibrateMapping(accepted: Boolean) {
        if (active && remoteActionsArmed && !inputIdentificationActive && !learningRemote &&
            mappingSoundPreferences.getBoolean("mapping_vibration", false)) phoneControls.vibrate(accepted)
    }

    private fun confirmMappingDelivery(delivery: TargetDelivery) {
        if (delivery.accepted) playMappingSound() else vibrateMapping(false)
    }

    private fun playMappingSound() {
        if (!active || !remoteActionsArmed || inputIdentificationActive || learningRemote) return
        vibrateMapping(true)
        if (!mappingSoundPreferences.getBoolean(MAPPING_SOUND_ENABLED, false)) return
        val audio = getSystemService(AudioManager::class.java)
        if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        stopMappingSound()
        val sound = mappingSoundPreferences.getString(MAPPING_SOUND_URI, null)?.let(Uri::parse)
        if (sound != null && sound == DEFAULT_MAPPING_SOUND_URI) {
            if (RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_NOTIFICATION) != null) {
                startMappingSound(sound)
            }
            return
        }
        if (sound == null || !startMappingSound(sound)) startMappingSound(mappingBeepUri)
    }

    private fun startMappingSound(uri: Uri): Boolean {
        fun playbackFailed() {
            stopMappingSound()
            if (uri != mappingBeepUri && uri != DEFAULT_MAPPING_SOUND_URI) startMappingSound(mappingBeepUri)
            else Log.w("OpenBridgeFeedback", "Confirmation sound could not play")
        }
        return runCatching {
            val player = MediaPlayer().also { mappingSoundPlayer = it }
            player.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build())
            player.setDataSource(this, uri)
            player.setOnPreparedListener {
                if (mappingSoundPlayer === player) {
                    if (runCatching { player.start() }.isFailure) {
                        playbackFailed()
                    } else {
                        Log.d("OpenBridgeFeedback", "Confirmation sound started")
                        handler.postDelayed({
                            if (mappingSoundPlayer === player) stopMappingSound()
                        }, 2_000L)
                    }
                }
            }
            player.setOnCompletionListener {
                if (mappingSoundPlayer === player) stopMappingSound()
            }
            player.setOnErrorListener { _, _, _ ->
                if (mappingSoundPlayer === player) playbackFailed()
                true
            }
            player.prepareAsync()
        }.onFailure { stopMappingSound() }.isSuccess
    }

    private fun dispatchCasioCommand(
        button: WatchButton, input: String, command: CnctCommand, value: String?, receivedAtNanos: Long, cameraTarget: String?,
        preparedPhone: (() -> TargetDelivery)?,
    ) {
        lastButton = input
        val sendPhone = preparedPhone ?: { TargetDelivery.failed("The watch mapping changed. Press the watch again.") }
        val mapping = command.cameraMapping
        casioFeedback = if (mapping != null && cameraTarget != null) {
            dispatchPinnedCasioCamera(button, input, receivedAtNanos, cameraTarget, mapping,
                modeAware = command == CnctCommand.Shutter)
        } else when (command) {
            CnctCommand.NextTarget, CnctCommand.NextProfile -> {
                switchProfileFromCasio(input, command)
                return
            }
            CnctCommand.WatchReady -> "Watch ready · $input received"
            CnctCommand.Shazam -> cnctShortcuts.launchShazam(cnctMainActivityVisible, ::playMappingSound)
            is CnctCommand.Shortcut -> value?.let(command::normalize)?.let {
                cnctShortcuts.run(button, command, it, cnctMainActivityVisible, receivedAtNanos, ::playMappingSound)
            } ?: "Configure this watch shortcut in Remote."
            is CnctCommand.PhoneMedia -> {
                val delivery = routeMedia(casioInput(button, receivedAtNanos), MediaEndpointKind.PHONE, command.action, send = sendPhone)
                recordBleMediaTiming("Casio", "phone", receivedAtNanos, command.action, delivery)
                confirmMappingDelivery(delivery)
                delivery.detail
            }
            is CnctCommand.DesktopMedia -> timedDesktopMedia("Casio", casioInput(button, receivedAtNanos), command.action).detail
            is CnctCommand.Volume -> adjustCnctVolume(command)
            CnctCommand.Shutter -> shutterBlock(ShutterInput.CASIO)
                ?: casioDjiAssignment(button, input, receivedAtNanos, MappingAction.CAPTURE_PHOTO, modeAware = true)
            is CnctCommand.Camera -> {
                val block = if (command.action == MappingAction.CAPTURE_PHOTO) shutterBlock(ShutterInput.CASIO) else null
                block ?: casioDjiAssignment(button, input, receivedAtNanos, command.action, modeAware = false)
            }
            is CnctCommand.Macro -> runMappedRoutine(casioInput(button, receivedAtNanos), command.take.routine,
                preparedPhone = sendPhone, shutterInput = ShutterInput.CASIO) ?: "${command.take.label} · $input received"
            CnctCommand.SavedRoutine -> findRoutine(value)?.let { routine ->
                runMappedRoutine(casioInput(button, receivedAtNanos), routine, preparedPhone = sendPhone,
                    shutterInput = ShutterInput.CASIO) ?: "${routineName(routine)} · Routine started"
            } ?: "Choose a saved routine for this watch button."
            is CnctCommand.Session -> {
                casioFeedback = "Saving ride highlight…"
                val revision = gamepadRevision
                val receipt = casioReceipt
                RideSessionService.dispatch(command.action, receivedAtNanos) { delivery ->
                    if (gamepadRevision == revision && casioReceipt == receipt) casioFeedback = delivery.detail
                    confirmMappingDelivery(delivery)
                    log("$input · ${delivery.detail}")
                }
                return
            }
            CnctCommand.Combined -> {
                dispatchCombined(casioInput(button, receivedAtNanos), sendPhone)
                combined.summary().ifEmpty { "Configure at least one Combined action in Remote." }
            }
        }
        log("$lastButton · ${casioFeedback.replace("\n", " | ")}")
    }

    private fun casioInput(button: WatchButton, receivedAtNanos: Long): InputEvent {
        val watch = registeredDevices()[LegacyDeviceRegistrations.watchRef(casioWatchAddress)]?.id
            ?: LegacyDeviceRegistrations.legacyWatch
        return LegacyInputEvents.watchInput(watch, button, receivedAtNanos)
    }

    private fun casioDjiAssignment(
        button: WatchButton, label: String, receivedAtNanos: Long, action: MappingAction,
        modeAware: Boolean, client: DjiCameraClient = dji, pinned: Boolean = false,
    ): String {
        if (receivedAtNanos <= client.controlLinkOpenedAtNanos) return "Camera connection changed. Press the watch again."
        val devices = registeredDevices()
        val camera = devices[LegacyDeviceRegistrations.djiRef(client.controlCamera?.address)]?.id ?: LegacyDeviceRegistrations.activeCamera
        val event = casioInput(button, receivedAtNanos)
        return casioCameraResult(label, { client.session.lastCommand }) { finish ->
            DjiAssignmentRouting.dispatch(
                event, action, modeAware, camera,
                send = { mapping, byMode, _, receipt ->
                    client.remoteAction {
                        when {
                            !byMode -> coordinator.dispatchCameraAction(mapping, label, receipt, client.session)
                            pinned -> client.session.shutterByMode(receipt)
                            else -> coordinator.acceptCasioCapture(receipt)
                        }
                    }
                },
                onReceipt = finish,
            )
        }
    }

    private fun dispatchPinnedCasioCamera(
        button: WatchButton, input: String, receivedAtNanos: Long, target: String, action: MappingAction, modeAware: Boolean,
    ): String {
        if (action == MappingAction.CAPTURE_PHOTO) shutterBlock(ShutterInput.CASIO)?.let { return it }
        val status = gripCameraStatus(target, action, modeAware)
        if (status.problem != null) return status.label
        if (target.isInsta360Target()) {
            return casioCameraResult(input, { "Waiting for Insta360 X4…" }) { finish ->
                dispatchInsta360(target, gripExplicitCapture(action, modeAware), action.shootingMode(),
                    casioInput(button, receivedAtNanos), ShutterInput.CASIO, finish = finish)
            }
        }
        if (target.startsWith(SONY_CAMERA_PREFIX)) {
            val capture = gripExplicitCapture(action, modeAware) ?: return "Choose an available Sony camera control."
            if (receivedAtNanos <= sonyWifi.controlsReadyAtNanos) return "Sony camera connection changed. Press the watch again."
            return casioCameraResult(input, { "Waiting for Sony camera…" }) { finish ->
                routeWifiCamera(casioInput(button, receivedAtNanos), WifiCameraKind.SONY, target, CameraOperation.from(capture),
                    execute = { receipt -> sonyWifi.capture(target, capture, gamepad = false, receipt) },
                    onReceipt = finish,
                )
            }
        }
        val client = gamepadDjiLink(target) ?: return "Reconnect the assigned camera."
        return casioDjiAssignment(button, input, receivedAtNanos, action, modeAware, client, pinned = true)
    }

    private fun casioCameraResult(input: String, pending: () -> String, dispatch: ((TargetDelivery) -> Unit) -> Unit): String {
        val receipt = casioReceipt
        val cutover = casioAcceptAfter
        val revision = gamepadRevision
        var result: String? = null
        dispatch { delivery ->
            result = delivery.detail
            confirmMappingDelivery(delivery)
            if (casioReceipt == receipt && casioAcceptAfter == cutover && gamepadRevision == revision)
                casioFeedback = delivery.detail
            log("$input · ${delivery.detail}")
        }
        return result ?: pending()
    }

    private fun adjustCnctVolume(command: CnctCommand.Volume): String {
        val audio = getSystemService(AudioManager::class.java)
        val stream = AudioManager.STREAM_MUSIC
        if (audio.isVolumeFixed) return "Android has fixed media volume."
        val adjustment = when (command) {
            CnctCommand.Volume.UP -> AudioManager.ADJUST_RAISE
            CnctCommand.Volume.DOWN -> AudioManager.ADJUST_LOWER
            CnctCommand.Volume.MUTE_TOGGLE -> AudioManager.ADJUST_TOGGLE_MUTE
        }
        return try {
            audio.adjustStreamVolume(stream, adjustment, 0)
            playMappingSound()
            if (audio.isStreamMute(stream)) "Media muted" else
                "Media volume ${audio.getStreamVolume(stream)} of ${audio.getStreamMaxVolume(stream)}"
        } catch (_: SecurityException) {
            "Android blocked the media volume change."
        }
    }

    private fun switchProfileFromCasio(input: String, command: CnctCommand) {
        val result = when (command) {
            CnctCommand.NextTarget -> {
                val target = remoteProfile.casioFindTarget()
                selectRemoteProfile(target)
                if (remoteProfile == target) playMappingSound()
                if (remoteProfile == target) "Switched to ${target.label()}" else remoteFeedback
            }
            CnctCommand.NextProfile -> {
                val target = namedProfiles.next
                if (target == null) "Create another named profile first."
                else {
                    selectNamedRemoteProfile(target)
                    if (activeRemoteProfile == target) playMappingSound()
                    if (activeRemoteProfile == target) "Switched to ${target.name}" else remoteFeedback
                }
            }
            else -> return
        }
        lastButton = input
        casioFeedback = result
        log("$lastButton · $result")
    }

    fun log(message: String) {
        val redacted = message.replace(Regex("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}"),"[address redacted]")
        val line = "${OffsetDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)} $redacted"
        if (history.size >= 600) history.removeFirst()
        history.addLast(line)
        try {
            if (logBytes + line.toByteArray().size < 8*1024*1024) { fileLog?.appendLine(line); fileLog?.flush(); logBytes += line.toByteArray().size+1 }
            else if (fileLog != null) { fileLog?.appendLine("Log limit reached; start a new bridge session for a new file."); fileLog?.close(); fileLog = null }
        } catch (_: java.io.IOException) { fileLog = null }
    }
    private fun startupLog(message: String) {
        val line = "$message receipt_elapsed_ms=${SystemClock.elapsedRealtime()}"
        Log.i("GripBridgeStartup",line); log(line)
    }
    override fun onBind(intent: Intent): IBinder {
        startupLog("Bridge service lifecycle event=BIND active=$active startup_requested=false")
        return binder
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val receipt = BridgeStartup.captureServiceReceipt(intent?.action,
            intent?.securityExtra(BridgeStartup.EXTRA_ACTIVATION_ORIGIN),startId,flags,active)
        startupLog(receipt.line())
        val discoveredCamera = (intent?.securityExtra(EXTRA_DISCOVERED_CAMERA) as? String)?.takeIf {
            receipt.claimedOrigin == BridgeStartup.ClaimedOrigin.UI_USER_ACTIVATION && !receipt.redelivery && !receipt.retry
        }
        val confirmCameraAgain = intent?.securityExtra(EXTRA_CONFIRM_CAMERA_AGAIN) == true
        fun connectSelectedCamera(address: String) {
            cameraSetupError = connectDiscoveredCamera(address, confirmCameraAgain)
            cameraSetupError?.let(::log)
        }
        when(receipt.action) {
            BridgeStartup.CommandAction.STOP -> if (active) stopBridge() else if (!galleryOnly) stopSelf(startId)
            BridgeStartup.CommandAction.START -> if (!galleryOnly) {
                if (active && discoveredCamera != null) connectSelectedCamera(discoveredCamera)
                else BridgeStartup.startService(
                    active = active,
                    hasPermissions = ::hasPermissions,
                    bluetoothEnabled = { bluetoothEnabled },
                    promoteForeground = {
                        promoteCameraForeground()
                    },
                    startBluetooth = {
                        val savedSonyName = getSharedPreferences("interface", MODE_PRIVATE).getBoolean("sony_name", false)
                        useSonyName = intent?.getBooleanExtra("sonyName", savedSonyName) ?: savedSonyName
                        active = true
                        sony.start(useSonyName)
                        refreshGadgetbridgeInput()
                        scheduleBridgeTick()
                        updateBridgeControls()
                        log("Bridge started; incoming Sony and outgoing DJI roles independent")
                        casioWatchAddress?.let(casio::start)
                        if (discoveredCamera != null) {
                            connectSelectedCamera(discoveredCamera)
                        } else if ((remoteProfile.usesCamera || casioWatchAddress != null) && dji.autoConnectSaved && dji.savedCamera != null) {
                            log("Reconnecting saved camera; no button commands will be replayed")
                            safely { dji.connectSaved() }
                        }
                    },
                    failed = { error ->
                        log("Start failed (${error.javaClass.simpleName}): ${error.message}")
                        stopBridge()
                        BridgeControls.invalidateIdleNotification(this)
                    },
                )
            }
            else -> if (!active) stopSelf(startId)
        }
        return START_NOT_STICKY
    }
    private fun promoteCameraForeground() {
        BridgeControls.createChannel(this)
        startForeground(1,bridgeNotification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
    }
    internal fun bridgeNotification(
        queuePercent: Int? = null,
        resumeTicket: String? = null,
        pauseTicket: String? = null,
        reconnecting: Boolean = false,
    ): Notification {
        val open = PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this,1,Intent(this,BridgeService::class.java)
            .setAction("STOP")
            .putExtra(BridgeStartup.EXTRA_ACTIVATION_ORIGIN,"NOTIFICATION_ACTION"),PendingIntent.FLAG_IMMUTABLE)
        val builder=Notification.Builder(this,BridgeControls.CHANNEL).setSmallIcon(R.drawable.ic_bridge)
            .setContentTitle(when {
                resumeTicket != null -> "Camera downloads paused"
                reconnecting -> "Reconnecting camera downloads"
                queuePercent != null -> "Downloading camera originals"
                else -> getString(R.string.bridge_on)
            })
            .setContentText(when {
                resumeTicket != null -> queuePercent?.let { "Total progress · $it%" } ?: "Resume checks the saved bytes before continuing."
                reconnecting -> queuePercent?.let { "Total progress · $it% · Refreshing library" } ?: "Refreshing camera library."
                queuePercent != null -> "Total progress · $queuePercent%"
                inputIdentificationActive -> "Testing buttons · mapped actions paused"
                else -> bridgeProfileSummary()
            })
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
        if (queuePercent != null) builder.setProgress(100, queuePercent, false)
        if (pauseTicket != null) {
            val command = GalleryQueueNotificationCommand.PAUSE
            builder.addAction(Notification.Action.Builder(null, command.label, command.pendingIntent(this, pauseTicket)).build())
        } else if (resumeTicket != null) {
            val command = GalleryQueueNotificationCommand.RESUME
            builder.addAction(Notification.Action.Builder(null, command.label, command.pendingIntent(this, resumeTicket)).build())
        }
        return builder.addAction(Notification.Action.Builder(null,"Stop bridge",stop).build()).build()
    }
    private fun bridgeProfileSummary(): String {
        val target = when (remoteProfile) {
            RemoteProfile.CAMERA -> dji.savedCamera?.name
            RemoteProfile.ANDROID_MEDIA -> mediaTarget?.let(::mediaTargetLabel)
            RemoteProfile.DESKTOP_MEDIA -> desktopName ?: desktopTargetLabel.takeIf { desktopNeedsAssignment }
            RemoteProfile.COMBINED -> null
        }
        return "${activeRemoteProfile.name} · ${remoteProfile.label()}" + (target?.let { " · $it" } ?: "")
    }

    internal fun showGalleryQueueProgress(percent: Int?, resumeTicket: String? = null, pauseTicket: String? = null, reconnecting: Boolean = false) {
        if (galleryServiceActive) runCatching {
            getSystemService(NotificationManager::class.java).notify(1, bridgeNotification(percent, resumeTicket, pauseTicket, reconnecting))
        }
    }
    fun wakeSavedCamera() = bridgeCameraAction {
        check(active) { "Start Bridge first" }
        dji.wakeSavedCamera()
        scheduleBridgeTick()
    }
    internal fun connectSecondaryCamera(address: String): String? {
        if (!active || !cameraOwnership.bridgeActionsAllowed) return "Start the bridge and close camera tests first."
        if (availableSecondaryCameras.none { it.address == address }) return "Choose a different saved camera."
        if (secondaryCamera?.hasOpenGatt == true) return "Disconnect the second camera before choosing another."
        val client = secondaryCamera ?: DjiCameraClient(this, getSharedPreferences("dji", Context.MODE_PRIVATE),
            log = { log("Second camera · $it") },
            changed = { observeRoutineCameraState(RoutineCameraLink.SECONDARY) },
            onControlLinkOpened = { openedAt ->
                cutOverRemoteInput(openedAt, keepCasioRideHighlights = true)
                takeMacros.cameraConnectionChanged(RoutineCameraLink.SECONDARY)
                scheduleBridgeTick()
            },
            onControlLinkClosed = {
                cutOverRemoteInput(SystemClock.elapsedRealtimeNanos(), keepCasioRideHighlights = true)
                takeMacros.cameraConnectionChanged(RoutineCameraLink.SECONDARY)
            },
            selectAuthorizedCamera = false).also { secondaryCamera = it }
        return try {
            client.connectRemembered(address)
            null
        } catch (_: SecurityException) {
            "Allow Bluetooth access to connect the second camera."
        } catch (error: IllegalStateException) {
            error.message ?: "Couldn’t connect the second camera."
        }
    }

    internal fun disconnectSecondaryCamera(): String? {
        val client = secondaryCamera ?: return null
        if (client.session.auth == DjiSession.Auth.AUTHORIZED && !cameraEvidence(client).idle)
            return "Stop recording or wait for the second camera to report idle."
        return try {
            client.disconnect()
            null
        } catch (_: RuntimeException) {
            "Couldn’t disconnect the second camera."
        }
    }

    internal fun switchToRememberedCamera(address: String): String? =
        chooseCamera(address) { dji.connectRemembered(address) }

    private fun chooseCamera(address: String?, connect: () -> Unit): String? {
        if (address != null && secondaryCamera?.controlCamera?.address == address)
            return "Disconnect this camera from the second link before selecting it here."
        if (!cameraOwnership.bridgeActionsAllowed) return "Close the current camera test before switching."
        if (!active) return "Start the bridge to choose a camera."
        if (dji.waking || takeMacros.executing) return "Wait for the camera operation or routine to finish."
        if (dji.hasOpenGatt && !cameraEvidence().idle) return "Wait for the current camera to report that it is idle."
        return try {
            connect()
            null
        } catch (error: IllegalStateException) {
            error.message ?: "Couldn’t connect to the saved camera."
        } catch (_: SecurityException) {
            "Allow Bluetooth access to reconnect the saved camera."
        }
    }

    fun reconnectSavedCamera() = safely {
        check(active) { "Start Bridge first" }
        check(cameraOwnership.owner in setOf(CameraSessionOwnership.Owner.BRIDGE,CameraSessionOwnership.Owner.RESTORING_BRIDGE)) { "Close camera gallery before reconnecting bridge controls" }
        if (restoringGalleryLease != null) restoreDeadline = SystemClock.elapsedRealtime()+30000
        dji.connectSaved()
    }
    fun forgetSavedCamera() = bridgeCameraAction { dji.forgetSavedCamera() }
    internal fun discoverDjiCameras(): DjiCameraClient.Discovery {
        check(!galleryOnly && cameraOwnership.bridgeActionsAllowed) { "Close the camera test or Gallery before scanning." }
        cameraSetupError = null
        return dji.discover()
    }

    internal fun connectDiscoveredCamera(address: String, forcePair: Boolean): String? =
        chooseCamera(address) { dji.connectDiscovered(address, forcePair) }
    fun disconnectDji() = bridgeCameraAction { rearmRemoteInput(); dji.disconnect() }
    internal fun refreshSonyReconnect() = safely {
        check(active && remoteActionsArmed) { "Start the bridge and finish pairing first." }
        sony.refreshReconnectAdvertisement()
    }
    internal val sonyPairingNameChanging get() = sony.changingPairingName

    fun pairSony(onNameFailure: (String) -> Unit = {}) = safely {
        fun openPairingWindow() {
            sony.allowNextRemote()
            sonyPairingCompletion.begin()
            rearmRemoteInput()
            coordinator.beginSonyPairing()
            scheduleBridgeTick()
        }
        val requestedName = getSharedPreferences("interface", MODE_PRIVATE).getBoolean("sony_name", false)
        if (requestedName == useSonyName) {
            openPairingWindow()
        } else if (!sony.changePairingName(requestedName, ready = {
                useSonyName = requestedName
                safely(::openPairingWindow)
            }, failed = { message ->
                log(message)
                onNameFailure(message)
            })) {
            onNameFailure("Finish any pairing and disconnect the grip before changing its Bluetooth name.")
        }
    }
    fun restoreName() = safely { check(!active) { "Stop Bridge before restoring the Bluetooth name" }; sony.restoreName() }
    fun startRecording() = bridgeCameraAction { dji.session.record(true) }
    fun stopRecording() = bridgeCameraAction { dji.session.record(false) }
    fun resync() = bridgeCameraAction { dji.session.requestStatus() }
    fun queryFirmware() = bridgeCameraAction { dji.session.queryFirmware() }
    fun sleepCamera() = bridgeCameraAction { dji.session.sleepCamera() }
    fun nextMode() = bridgeCameraAction { dji.session.nextMode() }
    fun selectPhotoMode() = bridgeCameraAction { dji.session.selectPhotoMode() }
    fun selectVideoMode() = bridgeCameraAction { dji.session.selectVideoMode() }
    fun captureInCurrentMode() = bridgeCameraAction { dji.session.shutterByMode() }
    fun capturePhoto() = bridgeCameraAction { dji.session.capturePhoto() }
    private fun safely(block: () -> Unit) { try { block() } catch(e: SecurityException) { log("Bluetooth permission lost: ${e.message}"); stopBridge() } catch(e: Exception) { log(e.message ?: "Operation failed") } }
    fun stopBridge() {
        desktopManualControls = false
        desktopResumeTarget = null
        cancelDeviceAssignments("Bridge stopped. Outcome unknown.")
        takeMacros.cancel("Bridge stopped.")
        releaseRoutineWakeLock()
        stopInputIdentification()
        stopRemoteLearning()
        sonyWifi.cancelCapture()
        insta360.cancel()
        active = false
        gadgetbridgeInput.stop()
        gadgetbridgeFeedback = ""
        lastGadgetbridgeGesture = null
        stopMappingSound()
        resetCasioProfileActions()
        markGamepadCutover()
        if (obsAddress != null) {
            obsOutput.cancel()
            obsStatusOutput.cancel()
        }
        obsFeedback = ""
        combined.clear()
        desktop.stop()
        if (casioWatchAddress != null) casio.stop()
        handler.removeCallbacks(tick)
        galleryCheck = null
        galleryController?.stop(); zoomController?.stop(); galleryInput.reset()
        cameraOwnership.stop(); restoringGalleryLease = null
        try { secondaryCamera?.disconnect() } catch (_: SecurityException) { log("Permission revoked; Android will release second DJI link") }
        try { dji.disconnect() } catch (_: SecurityException) { log("Permission revoked; Android will release DJI link") }
        try { sony.stop() } catch (_: SecurityException) { log("Permission revoked; Bluetooth name restoration may need permission and retry") }
        decoder.reset(); coordinator.resetInput(); remoteFeedback = ""
        sonyConnected = false; sonyBonded = false; sonyState = "Stopped"
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
        updateBridgeControls()
    }

    private fun updateBridgeControls() = BridgeControls.update(this, active, galleryOnly)

    private fun scheduleBridgeTick(delayMs: Long = 0L) {
        handler.removeCallbacks(tick)
        if (active) handler.postDelayed(tick, delayMs)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (galleryServiceActive) safely {
                if (!hasPermissions()) { log("Nearby devices permission revoked; bridge stopped"); stopBridge() }
                else {
                    if (active || galleryCheck != null) dji.tick()
                    if (active) secondaryCamera?.tick()
                    if (active && !remoteActionsArmed) finishSonyPairingWhenReady()
                    if (active && remoteUsesAndroid && cameraOwnership.bridgeActionsAllowed) refreshMediaAccess()
                    if (active && cameraOwnership.bridgeActionsAllowed) {
                        takeMacros.tick()
                        for (execution in activeAssignments.keys.toList()) execution.expire()
                    }
                    galleryCheck?.let { check ->
                        val outcome = GalleryPreflight.evaluate(cameraEvidence(),dji.session.profile?.id,dji.hasOpenGatt,
                            SystemClock.elapsedRealtime(),check.deadline)
                        if(outcome!=GalleryPreflight.Outcome.WAITING) {
                            galleryCheck=null
                            if(cameraOwnership.isCurrent(check.lease))check.resolved(outcome)
                        }
                    }
                    restoringGalleryLease?.let { lease ->
                        if (cameraOwnership.restored(lease,cameraEvidence())) {
                            restoringGalleryLease = null; galleryInput.finishPause(); rearmRemoteInput(); decoder.reset()
                            log("Fresh authorized camera status restored bridge control; no input replayed")
                            galleryController?.restored()
                        } else if (restoreDeadline != 0L && SystemClock.elapsedRealtime() >= restoreDeadline) {
                            restoreDeadline = 0L
                            cameraOwnership.restorationFailed(lease,"Bridge reconnection timed out. Power on the camera, leave playback, then select Reconnect camera.")
                            log("Gallery closed; bridge reconnection timed out. Reconnect camera to retry.")
                            galleryController?.restorationFailed()
                        }
                    }
                }
            }
            if (active) {
                val hasTimedWork = dji.hasOpenGatt || dji.waking || secondaryCamera?.hasOpenGatt == true ||
                    !remoteActionsArmed || takeMacros.armed || takeMacros.executing || activeAssignments.isNotEmpty() ||
                    galleryCheck != null || restoringGalleryLease != null
                scheduleBridgeTick(if (hasTimedWork) 250L else 1_000L)
            }
        }
    }
    private fun finishSonyPairingWhenReady() {
        val linkReady = sonyBonded && sony.pairingLinkReady
        val savedBondReady = !sonyConnected && sonyPairingCompletion.bondConfirmed && sony.savedPeerBonded
        if (!sonyPairingCompletion.ready(linkReady, savedBondReady, SystemClock.elapsedRealtime())) return
        rearmRemoteInput()
        coordinator.finishSonyPairing()
    }

    @Suppress("DEPRECATION")
    private fun Intent.securityExtra(name: String): Any? = try { extras?.get(name) } catch (_: BadParcelableException) { null }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val receiptElapsedMs = SystemClock.elapsedRealtime()
            safely {
                if (intent.action == BluetoothDevice.ACTION_BOND_STATE_CHANGED) {
                    val device = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE,BluetoothDevice::class.java)
                        else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    val observation = SonySecurityDiagnostics.captureBond(receiptElapsedMs,
                        intent.securityExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE),intent.securityExtra(BluetoothDevice.EXTRA_BOND_STATE))
                    if (device != null) {
                        val bondState = observation.current
                        val address = casioWatchAddress
                        if (active && address != null && device.address == address && bondState != null) {
                            if (bondState != BluetoothDevice.BOND_BONDED) {
                                resetCasioProfileActions()
                            }
                            casio.onBondChanged(address, bondState)
                        }
                        sony.onBondChanged(device,observation)
                    }
                }
                if (Build.VERSION.SDK_INT >= 36 && intent.action == BluetoothDevice.ACTION_ENCRYPTION_CHANGE) {
                    val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE,BluetoothDevice::class.java)
                    val observation = SonySecurityDiagnostics.captureEncryption(receiptElapsedMs,
                        intent.securityExtra(BluetoothDevice.EXTRA_TRANSPORT),intent.securityExtra(BluetoothDevice.EXTRA_ENCRYPTION_STATUS),
                        intent.securityExtra(BluetoothDevice.EXTRA_ENCRYPTION_ENABLED),intent.securityExtra(BluetoothDevice.EXTRA_KEY_SIZE),
                        intent.securityExtra(BluetoothDevice.EXTRA_ENCRYPTION_ALGORITHM))
                    if (device != null) sony.onEncryptionChanged(device,observation)
                }
                if (Build.VERSION.SDK_INT >= 36 &&
                    Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1 &&
                    intent.action == BluetoothDevice.ACTION_KEY_MISSING) {
                    val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    if (device != null) sony.onKeyMissing(device, receiptElapsedMs,
                        intent.securityExtra(BluetoothDevice.EXTRA_BOND_LOSS_REASON))
                }
                if (intent.action == BluetoothDevice.ACTION_PAIRING_REQUEST) {
                    val device = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE,BluetoothDevice::class.java)
                        else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    val pairingContext = if (Build.VERSION.SDK_INT >= 37) intent.securityExtra(BluetoothDevice.EXTRA_PAIRING_CONTEXT) else null
                    val observation = SonySecurityDiagnostics.capturePairing(receiptElapsedMs,
                        intent.securityExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT),pairingContext)
                    if (device != null) sony.onPairingRequest(device,observation)
                }
                if (intent.action == BluetoothDevice.ACTION_ACL_DISCONNECTED &&
                    intent.getIntExtra(BluetoothDevice.EXTRA_TRANSPORT,BluetoothDevice.TRANSPORT_LE) == BluetoothDevice.TRANSPORT_LE) {
                    val device = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE,BluetoothDevice::class.java)
                        else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    if (device != null) sony.onAclDisconnected(device,receiptElapsedMs)
                }
                if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE,-1)
                    if (state == BluetoothAdapter.STATE_TURNING_OFF && galleryServiceActive) {
                        log("Bluetooth turning off: both links cleared; enable and Start Bridge to reconnect")
                        stopBridge()
                    } else if (state == BluetoothAdapter.STATE_ON && sony.hasNameJournal() && !active) sony.restoreName()
                    if (state == BluetoothAdapter.STATE_ON || state == BluetoothAdapter.STATE_OFF) {
                        BridgeControls.showIdleNotification(this@BridgeService)
                    }
                }
            }
        }
    }
    override fun onDestroy() {
        startupLog("Bridge service lifecycle event=DESTROY active=$active startup_requested=false")
        RideSessionService.state.removeObserver(routineRideObserver)
        micWorker.shutdownNow()
        wakeWorker.shutdownNow()
        handler.removeCallbacksAndMessages(null)
        cameraderieRelease?.close()
        cameraderieRelease = null
        try { unregisterReceiver(receiver) } catch (_: IllegalArgumentException) {}
        unregisterReceiver(microphoneDetach)
        sonyWifi.close()
        insta360.close()
        stopBridge()
        routineAlarm.close()
        fileLog?.close(); fileLog = null
        super.onDestroy()
    }
}
