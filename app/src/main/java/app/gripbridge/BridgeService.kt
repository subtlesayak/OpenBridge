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
import android.media.session.MediaSession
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
import app.gripbridge.interop.CasioWatchRegistrations
import app.gripbridge.interop.DeviceAdapter
import app.gripbridge.interop.DeviceAdapters
import app.gripbridge.interop.Control
import app.gripbridge.interop.ControlId
import app.gripbridge.interop.ControlTest
import app.gripbridge.interop.Gesture
import app.gripbridge.interop.Action as DeviceAction
import app.gripbridge.interop.ActionCapability
import app.gripbridge.interop.ActionId
import app.gripbridge.interop.Assignment
import app.gripbridge.interop.AssignmentEngine
import app.gripbridge.interop.AssignmentExecution
import app.gripbridge.interop.AssignmentProgress
import app.gripbridge.interop.CombinedAssignment
import app.gripbridge.interop.ActionReceipt
import app.gripbridge.interop.ActionStatus
import app.gripbridge.interop.AssignmentHistory
import app.gripbridge.interop.ActionRequest
import app.gripbridge.interop.DeviceAssignments
import app.gripbridge.interop.PortableDeviceAssignments
import app.gripbridge.interop.Profile
import app.gripbridge.interop.ProfileAction
import app.gripbridge.interop.Device
import app.gripbridge.interop.DeviceRef
import app.gripbridge.interop.DeviceRegistration
import app.gripbridge.interop.Trigger
import app.gripbridge.interop.ControllerAssignmentSlot
import app.gripbridge.interop.DeviceId
import app.gripbridge.interop.DeviceDirectory
import app.gripbridge.interop.DeviceIdentityPreferences
import app.gripbridge.interop.DeviceRegistry
import app.gripbridge.interop.DeviceInputRouter
import app.gripbridge.interop.DeviceInputRouter.Outcome as InputOutcome
import app.gripbridge.interop.InputObservation
import app.gripbridge.interop.DjiAssignmentRouting
import app.gripbridge.interop.MediaAssignmentRouting
import app.gripbridge.interop.MediaEndpointKind
import app.gripbridge.interop.ObsRecordingAction
import app.gripbridge.interop.CameraOperation
import app.gripbridge.interop.ActionReadiness
import app.gripbridge.interop.WifiCameraBookmarks
import app.gripbridge.interop.WifiCameraKind
import app.gripbridge.interop.OutputControls
import app.gripbridge.interop.GadgetbridgeRegistration
import app.gripbridge.interop.InputEvent
import app.gripbridge.interop.HandsFreeAction
import app.gripbridge.interop.HandsFreeBinding
import app.gripbridge.interop.HandsFreePhone
import app.gripbridge.interop.RoutineAssignmentRouting
import app.gripbridge.interop.ConfiguredRoutineActions
import app.gripbridge.interop.ConfiguredCameraAction
import app.gripbridge.interop.RideHighlightDevice
import app.gripbridge.interop.WakeOnLanDevice
import app.gripbridge.net.LocalNetworkAccess
import app.gripbridge.interop.routineDeviceStep
import app.gripbridge.interop.toActionReceipt
import app.gripbridge.interop.toTargetDelivery
import app.gripbridge.interop.RoutineStartControl
import app.gripbridge.interop.RoutinePlan
import app.gripbridge.interop.RoutineStep
import app.gripbridge.interop.RoutineConnectionId
import app.gripbridge.interop.RoutineReport
import app.gripbridge.interop.RoutineRunner
import app.gripbridge.interop.RoutineStepPolicy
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
import app.gripbridge.remote.HandsFreePhoneService
import app.gripbridge.remote.PhoneShortcutOutput
import app.gripbridge.remote.GadgetbridgeGesture
import app.gripbridge.remote.GadgetbridgeInput
import app.gripbridge.remote.DesktopHidOutput
import app.gripbridge.remote.NamedRemoteProfiles
import app.gripbridge.sessions.RideSessionService
import app.gripbridge.remote.PortableRemoteProfile
import app.gripbridge.remote.ObsAction
import app.gripbridge.remote.ObsAddress
import app.gripbridge.remote.ObsCredentials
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

    internal fun registeredDevices(): DeviceDirectory = deviceRegistry.reconcile(deviceAdapters.registrations())

    internal fun addHidInput(descriptor: String): DeviceId? {
        val manager = getSystemService(InputManager::class.java)
        val device = AndroidGamepadInput.connectedControls(manager).singleOrNull { it.descriptor == descriptor } ?: return null
        val ref = AndroidHidRegistrations.ref(descriptor)
        return if (hidRegistrations.save(device)) registeredDevices()[ref]?.id else null
    }

    internal fun refreshHidCapabilities() {
        val manager = getSystemService(InputManager::class.java)
        val byDescriptor = AndroidGamepadInput.connectedControls(manager).groupBy { it.descriptor }
        for (matches in byDescriptor.values) matches.singleOrNull()?.let(hidRegistrations::refreshCapabilities)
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
    private val hasSavedX4 get() = outputDevicePrefs.getBoolean("verified_x4", false)

    internal val insta360: Insta360Camera by lazy {
        Insta360Camera(getSystemService(android.net.ConnectivityManager::class.java)) {
            insta360.key?.let { key ->
                if (!hasSavedX4) outputDevicePrefs.edit().putBoolean("verified_x4", true).apply()
                rememberLinkedCamera(WifiCameraKind.INSTA360, key)
            }
            takeMacros.connectionChanged(RoutineCameraLink.X4_WIFI.connection)
        }
    }

    internal fun canForgetWifiCamera(kind: WifiCameraKind, ref: DeviceRef): Boolean = when (kind) {
        WifiCameraKind.SONY -> !sonyWifi.active ||
            sonyWifi.requestedCameraKey?.let { !kind.matchesSaved(it, ref) } == true
        WifiCameraKind.INSTA360 -> insta360.key?.let { !kind.matchesSaved(it, ref) } ?: !insta360.busy
    }

    internal fun deviceRemovalImpact(ref: DeviceRef): String {
        val directory = registeredDevices()
        val device = directory[ref] ?: return ""
        val direct = namedProfiles.countAssignmentsUsing(device.id)
        val wifiKind = WifiCameraKind.entries.firstOrNull { it.adapter == ref.adapter }
        val activeDjiAddress = dji.controlCamera?.address ?: dji.savedCamera?.address
        val computerProfiles = mutableListOf<String>()
        val affectedProfiles = namedProfiles.profiles.mapNotNull { profile ->
            val preferences = namedProfiles.settingsFor(profile.id)
            val usesProfileComputer = ref.adapter == MediaEndpointKind.COMPUTER.adapter &&
                MediaAssignmentRouting.computerRef(preferences.getString("desktop_target", null)) == ref
            if (usesProfileComputer) computerProfiles += profile.name
            val names = routinesIn(preferences).mapNotNull { routine ->
                val settings = takeMacroSettings(routine, preferences)
                val cameraRef = if (!settings.cameraEnabled) null else if (wifiKind != null) {
                    settings.cameraTarget?.let(wifiKind::ref)
                } else LegacyDeviceRegistrations.djiRef(settings.cameraTarget ?: activeDjiAddress)
                val usesDevice = cameraRef == ref ||
                    (usesProfileComputer && settings.desktopAction != MediaMappingAction.UNASSIGNED) ||
                    routineDeviceActions(routine, settings, directory).any { it.device == device.id }
                (settings.name ?: routine.label).takeIf { usesDevice }
            }
            names.takeIf { it.isNotEmpty() }?.joinToString(separator = "\n", prefix = "${profile.name}\n")
        }
        return buildList {
            if (direct > 0) add(if (direct == 1) "1 saved assignment uses this device."
                else "$direct saved assignments use this device.")
            if (computerProfiles.isNotEmpty()) add("Profile computer in ${computerProfiles.joinToString()}.")
            if (affectedProfiles.isNotEmpty()) add("Affected routines\n" + affectedProfiles.joinToString("\n\n"))
        }.joinToString("\n\n")
    }

    internal fun forgetWifiCamera(kind: WifiCameraKind, ref: DeviceRef): String? {
        if (kind.adapter != ref.adapter || registeredDevices()[ref] == null) return "This camera is no longer saved."
        if (!canForgetWifiCamera(kind, ref)) return "Disconnect this camera and let any connection check finish, then try again."
        val lastX4 = kind == WifiCameraKind.INSTA360 && wifiBookmarks.snapshot(kind).size <= 1
        // Clear the legacy marker first so the last removed camera cannot reappear after a restart.
        if (lastX4 && hasSavedX4 && !outputDevicePrefs.edit().remove("verified_x4").commit()) {
            return "Couldn’t forget the saved camera. Check phone storage and retry."
        }
        if (!wifiBookmarks.forget(kind, ref)) return "Couldn’t forget the saved camera. Check phone storage and retry."
        return null
    }

    internal val sonyWifi: SonyRemoteConnection by lazy {
        SonyRemoteConnection(getSystemService(android.net.ConnectivityManager::class.java)) {
            markGamepadCutover()
            rememberLinkedCamera(WifiCameraKind.SONY, sonyWifi.cameraKey)
            takeMacros.connectionChanged(RoutineCameraLink.SONY_WIFI.connection)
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

    private var combinedRun: Long? = null
    internal var combinedFeedback = ""; private set

    private fun clearCombinedFeedback() {
        combinedRun = null
        combinedFeedback = ""
    }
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
    private var gamepadReceipt = 0L

    private fun controllerSlot(button: PadButton, device: DeviceId?) =
        ControllerAssignmentSlot(button, device.takeUnless { button.onScreen }).effective(profilePrefs::contains)

    private fun registeredHidInput(descriptor: String): Device? =
        if (hidRegistrations.contains(descriptor)) registeredDevices()[AndroidHidRegistrations.ref(descriptor)] else null

    private fun controllerDevice(descriptor: String): DeviceId? = registeredHidInput(descriptor)?.id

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
        WifiCameraKind.SONY -> SonyCapture.entries.filter(sonyWifi::supports).mapTo(mutableSetOf(), SonyCapture::operation)
        WifiCameraKind.INSTA360 -> CameraOperation.entries.toSet()
    }

    private fun rememberLinkedCamera(kind: WifiCameraKind, key: String?, capabilities: Set<CameraOperation> = wifiOperations(kind)) {
        if (key == null || capabilities.isEmpty()) return
        val label = if (kind == WifiCameraKind.SONY) sonyWifi.cameraName else kind.fallbackLabel
        wifiBookmarks.remember(kind, key, label, capabilities)
    }

    internal val routineCameraChoices get() = buildMap {
        dji.savedCameras.forEach { put(it.address, it.name) }
        insta360.key?.let { put(it, "Insta360 X4") }
        sonyWifi.cameraKey?.takeIf { SonyCapture.entries.any(sonyWifi::supports) }?.let { put(it, sonyWifi.cameraName) }
    }

    private fun linkedWifiCameraKey(kind: WifiCameraKind) = when (kind) {
        WifiCameraKind.SONY -> sonyWifi.cameraKey
        WifiCameraKind.INSTA360 -> insta360.key
    }

    internal fun wifiCameraControls(kind: WifiCameraKind, devices: DeviceDirectory): OutputControls? =
        linkedWifiCameraKey(kind)?.let { devices[kind.ref(it)]?.id }?.let { outputControls(it, devices) }

    private fun cameraControlProblem() = when {
        cameraderieRelease != null -> cameraderieReleaseStatus
        !shortcutActivityVisible -> "Open OpenBridge to use the camera controls."
        !cameraOwnership.bridgeActionsAllowed -> "Close the current camera test or Gallery session."
        else -> null
    }

    private fun wifiOutputControls(kind: WifiCameraKind, device: Device, ref: DeviceRef): OutputControls? {
        val key = linkedWifiCameraKey(kind) ?: return null
        if (kind.ref(key) != ref) return null
        val x4 = kind == WifiCameraKind.INSTA360
        val supported = wifiOperations(kind).mapTo(mutableSetOf(), CameraOperation::action)
        val actions = device.capabilities.actions.filter { it.id in supported && !it.requiresConfiguration }
        val busy = if (x4) insta360.busy else sonyWifi.busy
        val unavailable = cameraControlProblem() ?: when {
            localNetworkPermissionRequired -> LocalNetworkAccess.CAMERA_CONTROL_REQUIRED
            takeMacros.executing -> "Wait for the running routine."
            busy -> "Wait for the current camera command."
            else -> null
        }
        val openedAt = if (x4) insta360.readyAtNanos else sonyWifi.controlsReadyAtNanos
        return OutputControls(device.id, openedAt, actions, mainAction = CameraOperation.PHOTO.action,
            unavailable = unavailable)
    }

    private fun secondDjiControls(device: Device, ref: DeviceRef): OutputControls? {
        val client = gamepadDjiLink(ref.localId)?.takeIf { it === secondaryCamera } ?: return null
        val session = client.session
        val status = session.camera
        val recording = status?.state == 3
        val ready = djiCameraReady(client)
        val captureAction = when {
            status?.mode in setOf(0x1A, 0x23) -> null
            session.inPhotoMode -> CameraOperation.PHOTO.action
            session.inVideoMode -> if (recording) CameraOperation.STOP.action else CameraOperation.START.action
            else -> DjiAssignmentRouting.actionId(MappingAction.CAPTURE_PHOTO, modeAware = true)
        }
        val choices = buildList {
            captureAction?.let(::add)
            if (!recording) {
                if (!session.inPhotoMode) add(CameraOperation.PHOTO_MODE.action)
                if (!session.inVideoMode) add(CameraOperation.VIDEO_MODE.action)
                DjiAssignmentRouting.actionId(MappingAction.NEXT_MODE)?.let(::add)
            }
        }
        val actions = choices.mapNotNull { action ->
            val capability = device.capabilities.actions.firstOrNull { it.id == action } ?: return@mapNotNull null
            if (DjiAssignmentRouting.isModeAware(action)) {
                capability.copy(label = if (recording) "Stop capture" else "Capture in current mode")
            } else capability
        }
        val mode = when {
            !ready -> null
            recording -> "Recording"
            session.inPhotoMode -> "Photo mode"
            session.inVideoMode -> "Video mode"
            else -> null
        }
        val unavailable = cameraControlProblem() ?: when {
            !active -> "Start the bridge to control this camera."
            session.trafficSuspended -> "Wake the camera to use its controls."
            !ready -> "Waiting for this camera to report that it is awake."
            session.busy || session.firmwareBusy -> "Wait for the current camera command."
            status?.state !in setOf(0, 1, 3) || (recording && session.inPhotoMode) ->
                "Wait for the camera to finish its current operation."
            else -> null
        }
        return OutputControls(device.id, client.controlLinkOpenedAtNanos, actions, captureAction, mode, unavailable)
    }

    private fun desktopOutputControls(device: Device, ref: DeviceRef): OutputControls? {
        val openedAt = desktop.connectedAt(ref.localId) ?: return null
        return OutputControls(device.id, openedAt, device.capabilities.actions,
            mainAction = MediaAssignmentRouting.actionId(MediaMappingAction.PLAY_PAUSE),
            unavailable = desktopConnectionProblem())
    }

    internal fun outputControls(target: DeviceId, devices: DeviceDirectory = registeredDevices()): OutputControls? =
        deviceAdapters.outputControls(devices, target)

    internal fun pressOutputControl(
        shown: OutputControls, action: ActionId, complete: (ActionReceipt) -> Unit,
    ) {
        val devices = registeredDevices()
        val controls = outputControls(shown.target, devices)
        val problem = when {
            !shortcutActivityVisible -> "Open OpenBridge to use this control."
            controls == null || controls.openedAtNanos != shown.openedAtNanos -> "Device connection changed. Press again."
            controls.unavailable != null -> controls.unavailable
            controls.actions.none { it.id == action } -> "This action is unavailable in the current state."
            else -> null
        }
        if (problem != null) {
            complete(ActionReceipt.failed(problem))
            return
        }
        val input = InputEvent.activation(
            DeviceId("software:manual-controls"), ControlId(action.value), SystemClock.elapsedRealtimeNanos(),
        )
        val label = devices.find(shown.target)?.label.orEmpty()
        complete(ActionReceipt(ActionStatus.WAITING, "Waiting for $label…"))
        executeAssignedOutputs(++assignmentRun, devices, input, listOf(DeviceAction(shown.target, action)),
            DeviceActionOrigin(null)) { update -> complete(update.receipt) }
    }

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
        return when {
            desktopProfileNeedsAdding -> "$name · Add again in Devices"
            desktopProfileConnected -> name
            else -> "$name · Reconnect computer"
        }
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
            acceptDeviceInput(null, InputObservation(detail, null, descriptor?.let(::controllerDevice)), dispatch = null)
            return
        }
        gamepadReceipt++
        gamepadFeedback = detail
    }

    internal fun onGamepadModeChanged() {
        markGamepadCutover()
        stopGamepadInput()
    }

    internal fun onHidInputConnectionChanged(descriptor: String) {
        val inputs = setOfNotNull(controllerDevice(descriptor), AndroidHidRegistrations.unregisteredId(descriptor))
        cancelDeviceAssignments("Controller connection changed. Outcome unknown.", inputDevices = inputs)
    }

    internal fun stopGamepadInput() {
        gamepadReceipt++
        cancelDeviceAssignments("Controller input ended. Outcome unknown.", ShutterInput.GAMEPAD)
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

    internal fun supportsDeviceAssignments(device: Device) = device.listed && device.capabilities.controls.isNotEmpty()

    internal fun deviceAssignment(trigger: Trigger): List<DeviceAction> = namedProfiles.assignment(trigger)

    private fun registeredAssignmentEntries(includeDisabledInputs: Boolean = true): Map<String, List<DeviceAction>> {
        val stored = namedProfiles.storedAssignments()
        if (stored.isEmpty()) return emptyMap()
        val registered = registeredDevices().devices.filter { includeDisabledInputs || it.enabled }
            .mapTo(mutableSetOf(), Device::id)
        return stored.filter { it.assignment.trigger.device in registered }
            .associate { it.key to it.assignment.actions }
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

    internal val importedDeviceAssignments get() = namedProfiles.importedAssignments

    internal fun setDeviceAssignment(
        trigger: Trigger,
        actions: List<DeviceAction>,
        restored: PortableDeviceAssignments.Binding? = null,
    ): Boolean {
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
        val pending = restored?.let { binding ->
            val remaining = importedDeviceAssignments.toMutableList()
            if (actions.size != binding.actions.size || !remaining.remove(binding)) {
                remoteFeedback = "This imported assignment changed. Open it again."
                return false
            }
            remaining
        }
        val previous = deviceAssignment(trigger)
        if (previous == actions && pending == null) return true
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
        namedProfiles.saveAssignment(trigger, actions, pending)
        releaseDesktopIfUnused()
        return true
    }

    internal var deviceAssignmentFeedback = ""; private set
    private val assignmentHistory = AssignmentHistory()
    internal val latestAssignment get() = assignmentHistory.latest
    internal fun recentAssignments() = assignmentHistory.recent()

    private var assignmentRun = 0L
    private val assignmentRuns = mutableMapOf<ShutterInput?, Long>()
    private data class ActiveAssignment(
        val source: ShutterInput?,
        val inputDevice: DeviceId,
        val run: Long,
        val requiresVisibleActivity: Boolean,
    )
    private val activeAssignments = mutableMapOf<AssignmentExecution, ActiveAssignment>()

    private fun cancelVisibleAssignments(reason: String) {
        val pending = activeAssignments.filterValues(ActiveAssignment::requiresVisibleActivity)
        for ((execution, assignment) in pending) {
            assignmentRuns.remove(assignment.source, assignment.run)
            execution.cancel(reason)
        }
    }

    private fun cancelDeviceAssignments(
        reason: String, origin: ShutterInput? = null, keep: ActionRequest? = null, inputDevices: Set<DeviceId>? = null,
    ) {
        val affected = activeAssignments.filterValues {
            (origin == null || it.source == origin) && (inputDevices == null || it.inputDevice in inputDevices)
        }
        val retained = keep?.let { request -> activeAssignments.entries.firstOrNull { it.key.owns(request) }?.value }
        if (origin == null && inputDevices == null) {
            assignmentRuns.entries.removeAll { (source, run) -> retained == null || retained.source != source || retained.run != run }
        } else if (inputDevices == null) {
            assignmentRuns.remove(origin)
        } else {
            for (assignment in affected.values) {
                if (assignment != retained) assignmentRuns.remove(assignment.source, assignment.run)
            }
        }
        for (execution in affected.keys) execution.cancel(reason, keep)
        if (origin == null && inputDevices == null && retained == null) deviceAssignmentFeedback = ""
    }

    private data class DeviceActionOrigin(
        val input: ShutterInput?,
        val fromRoutine: Boolean = false,
        val preparedMedia: PreparedMediaAction? = null,
        val phonePlayer: String? = null,
        val preparedCamera: PreparedRoutineCamera? = null,
        val configuration: ActionConfiguration? = null,
        val routineStart: RoutineStart? = null,
    )

    private data class RoutineStart(
        val control: RoutineStartControl? = null,
        val delayMs: Long = 0L,
        val description: String = "",
        val recordingChange: RecordingRoutineStart? = null,
        val keepAwakeForCountdown: Boolean = false,
        val wakeAtScheduledTime: Boolean = false,
        val confirmMapping: Boolean = false,
        val playback: PreparedRoutinePlayback? = null,
    )

    private data class PreparedRoutinePlayback(
        val routineId: String,
        val configured: (() -> TargetDelivery)?,
        val steps: Map<DeviceAction, () -> TargetDelivery>,
    )

    private data class PreparedMediaAction(val action: DeviceAction, val send: () -> TargetDelivery) {
        fun sendFor(device: Device, id: ActionId): TargetDelivery? =
            if (action == DeviceAction(device.id, id)) send() else null
    }

    private sealed interface ActionConfiguration {
        data class LaunchShortcut(val shortcut: PhoneShortcut, val value: String) : ActionConfiguration
        data class RideMarker(val marker: RideSessionService.PreparedAction) : ActionConfiguration
        data class WakeComputer(
            val target: WakeOnLanTarget,
            val waitForObs: Boolean,
            val obs: DeviceRef?,
        ) : ActionConfiguration
    }

    private sealed interface PreparedRoutineCamera {
        val binding: ConfiguredCameraAction

        data class Dji(
            override val binding: ConfiguredCameraAction,
            val client: DjiCameraClient,
            val gamepad: Boolean,
            val send: ((TargetDelivery) -> Unit) -> Unit,
        ) : PreparedRoutineCamera

        data class Wifi(
            override val binding: ConfiguredCameraAction,
            val x4Preset: X4Preset? = null,
        ) : PreparedRoutineCamera
    }

    private val deviceAdapters by lazy {
        DeviceAdapters<DeviceActionOrigin, ActionReceipt>(listOf(
            DeviceAdapter(LegacyDeviceRegistrations.gripAdapter, {
                listOfNotNull(LegacyDeviceRegistrations.grip(sony.savedPeerAddress))
            }),
            DeviceAdapter(LegacyDeviceRegistrations.watchAdapter, casioWatchRegistrations::snapshot),
            DeviceAdapter(AndroidHidRegistrations.adapter, hidRegistrations::snapshot),
            DeviceAdapter(GadgetbridgeRegistration.ref.adapter, {
                listOfNotNull(GadgetbridgeRegistration.saved(gadgetbridgeEnabled, configured = gadgetbridgeAction != null))
            }),
            DeviceAdapter(MediaEndpointKind.PHONE.adapter, { listOf(MediaAssignmentRouting.phone) }) { device, _, action, _, origin, _, complete ->
                val player = origin.phonePlayer ?: mediaTarget
                val prepared = origin.preparedMedia?.sendFor(device, action)
                val delivery = when {
                    prepared != null -> prepared
                    origin.input == ShutterInput.CASIO && !origin.fromRoutine -> watchPlaybackChanged()
                    player == PHONE_PLAYER_REASSIGN -> TargetDelivery.failed("Reassign this button's phone media app.")
                    else -> MediaAssignmentRouting.mapping(action)?.let { mediaOutput.dispatch(player, it) }
                        ?: TargetDelivery.failed("Media action unavailable.")
                }
                complete(delivery.toActionReceipt())
            },
            DeviceAdapter(MediaEndpointKind.COMPUTER.adapter, { savedComputers.reconcile(namedProfiles.computerSelections()) },
                outputControls = ::desktopOutputControls,
            ) { device, ref, action, _, origin, _, complete ->
                val delivery = origin.preparedMedia?.sendFor(device, action)
                    ?: MediaAssignmentRouting.mapping(action)?.let { desktop.dispatch(ref.localId, it) }
                    ?: TargetDelivery.failed("Computer media action unavailable.")
                complete(delivery.toActionReceipt())
            },
            DeviceAdapter(LegacyDeviceRegistrations.djiAdapter, { LegacyDeviceRegistrations.cameras(dji.savedCameras) },
                readiness = { device, ref, _, receivedAt -> djiCameraReadiness(device, ref, receivedAt) },
                outputControls = ::secondDjiControls,
            ) { device, ref, action, input, origin, request, complete ->
                registeredDjiAction(input, device.id, ref.localId, action, origin, request, complete)
            },
            DeviceAdapter(WifiCameraKind.SONY.adapter, { wifiBookmarks.snapshot(WifiCameraKind.SONY) },
                readiness = { device, ref, action, receivedAt ->
                    wifiCameraReadiness(WifiCameraKind.SONY, device, ref, action, receivedAt)
                },
                outputControls = { device, ref -> wifiOutputControls(WifiCameraKind.SONY, device, ref) },
            ) { device, ref, action, input, origin, request, complete ->
                registeredWifiAction(input, WifiCameraKind.SONY, device.id, ref, action, origin, request, complete)
            },
            DeviceAdapter(WifiCameraKind.INSTA360.adapter, {
                val saved = wifiBookmarks.snapshot(WifiCameraKind.INSTA360)
                if (saved.isEmpty() && hasSavedX4) listOf(SavedOutputDevices.legacyX4()) else saved
            }, hasConfiguration = { device, action, origin ->
                val camera = origin.preparedCamera as? PreparedRoutineCamera.Wifi
                action == CameraOperation.PRESET.action && camera?.x4Preset != null &&
                    camera.binding.matchesAction(device.id, action)
            }, readiness = { device, ref, action, receivedAt ->
                wifiCameraReadiness(WifiCameraKind.INSTA360, device, ref, action, receivedAt)
            }, outputControls = { device, ref -> wifiOutputControls(WifiCameraKind.INSTA360, device, ref) }) { device, ref, action, input, origin, request, complete ->
                registeredWifiAction(input, WifiCameraKind.INSTA360, device.id, ref, action, origin, request, complete)
            },
            DeviceAdapter(AndroidPhoneDevice.ref.adapter, { listOf(localPhone) }, hasConfiguration = { _, action, origin ->
                val configured = origin.configuration as? ActionConfiguration.LaunchShortcut
                configured != null && AndroidPhoneDevice.command(action)?.shortcut == configured.shortcut
            }) { _, _, action, _, origin, _, complete ->
                val command = AndroidPhoneDevice.command(action)
                val configured = origin.configuration as? ActionConfiguration.LaunchShortcut
                val receipt = when {
                    command == null -> ActionReceipt.failed("Phone action unavailable.")
                    configured != null && command.shortcut == configured.shortcut ->
                        phoneShortcuts.send(configured.shortcut, configured.value, shortcutActivityVisible).toActionReceipt()
                    command == PhoneControl.SHAZAM -> phoneShortcuts.launchShazam(shortcutActivityVisible).toActionReceipt()
                    else -> phoneControls.send(command).toActionReceipt(observedCompletion = true)
                }
                complete(receipt)
            },
            DeviceAdapter(HandsFreePhone.ref.adapter, { listOf(HandsFreePhone.registration) }) {
                    _, _, action, input, origin, request, complete ->
                val command = HandsFreePhone.action(action)
                val binding = handsFreeSetup(input.trigger)?.binding
                if (origin.fromRoutine || command == null || binding == null || binding.action != command || !canArmHandsFree) {
                    complete(ActionReceipt.failed("Arm this control in Assignments first."))
                } else {
                    HandsFreePhoneService.trigger(binding, input, request) { result ->
                        complete(result.toActionReceipt(observedCompletion = command == HandsFreeAction.VOICE_NOTE))
                    }
                }
            },
            DeviceAdapter(RideHighlightDevice.ref.adapter, { listOf(RideHighlightDevice.registration) },
                hasConfiguration = { _, action, origin ->
                    action == RideHighlightDevice.addHighlight.id && origin.configuration is ActionConfiguration.RideMarker
                }) { _, _, _, _, origin, request, complete ->
                val marker = (origin.configuration as? ActionConfiguration.RideMarker)?.marker
                if (marker == null) {
                    complete(ActionReceipt.failed("Ride highlight unavailable."))
                } else {
                    request.onCancel(marker::cancel)
                    marker.send(request.deadlineMs) { complete(it.toActionReceipt(observedCompletion = true)) }
                }
            },
            DeviceAdapter(WakeOnLanDevice.adapter, ::wakeDevices, hasConfiguration = { _, action, origin ->
                action == WakeOnLanDevice.wake.id &&
                    origin.fromRoutine && origin.configuration is ActionConfiguration.WakeComputer
            }) { _, ref, _, _, origin, request, complete ->
                val wake = origin.configuration as? ActionConfiguration.WakeComputer
                if (wake == null || WakeOnLanDevice.ref(wake.target) != ref) {
                    complete(ActionReceipt.failed("Reassign the wake target in this routine."))
                } else {
                    sendWakeAction(wake, request) { complete(it.toActionReceipt()) }
                }
            },
            DeviceAdapter(SavedOutputDevices.obsAdapter, { listOfNotNull(SavedOutputDevices.obs(obsAddress)) }) { _, ref, action, _, _, request, complete ->
                val command = ObsRecordingAction.entries.firstOrNull { it.capability.id == action }
                if (command == null) {
                    complete(ActionReceipt.failed("OBS action unavailable."))
                } else {
                    val cancel = sendObs(ObsAction.Recording(command.recording), request.deadlineMs, expected = ref) { delivery ->
                        complete(delivery.toActionReceipt(observedCompletion = true))
                    }
                    if (cancel != null) request.onCancel(cancel)
                }
            },
            DeviceAdapter(SavedOutputDevices.microphoneAdapter, { listOfNotNull(savedMicrophone.registration()) }) { _, ref, action, _, _, request, complete ->
                val command = MicrophoneAction.entries.firstOrNull { it.capability.id == action }
                if (command == null) {
                    complete(ActionReceipt.failed("USB microphone action unavailable."))
                } else {
                    val target = routineMic?.takeIf { SavedOutputDevices.receiverRef(it.identity) == ref }
                    val task = sendMicrophoneClipping(target, command.clippingEnabled, request.deadlineMs) { delivery ->
                        complete(delivery.toActionReceipt(observedCompletion = true))
                    }
                    if (task != null) request.onCancel { task.cancel(true) }
                }
            },
            DeviceAdapter(ProfileAction.ref.adapter, { listOf(ProfileAction.registration) }) {
                    _, _, action, _, origin, request, complete ->
                val selection = ProfileAction.find(action)
                val delivery = if (selection != null && !origin.fromRoutine) performProfileAction(selection, request)
                    else TargetDelivery.failed("Assign this profile change to a control.")
                complete(delivery.toActionReceipt(observedCompletion = true))
            },
            DeviceAdapter(RoutineAssignmentRouting.ref.adapter, {
                listOf(RoutineAssignmentRouting.registration(routines.map {
                    it.id to (profilePrefs.getString("take_${it.id}_name", null) ?: it.label)
                }))
            }) { _, _, action, input, origin, request, complete ->
                if (origin.fromRoutine) {
                    complete(ActionReceipt.failed("Choose a device action for this routine step."))
                } else {
                    val routine = findRoutine(RoutineAssignmentRouting.routineId(action))
                    if (routine == null) complete(ActionReceipt.failed("Choose a saved routine."))
                    else {
                        request.onCancel { takeMacros.cancel(checkNotNull(request.cancellationReason), owner = request) }
                        runTakeMacro(routine, input, origin, request, complete)?.let {
                            complete(ActionReceipt.failed(it))
                        }
                    }
                }
            },
        ))
    }

    private fun wakeDevices(): List<DeviceRegistration> = routines.mapNotNull { routine ->
        val prefix = "take_${routine.id}"
        if (profilePrefs.getBoolean("${prefix}_wake_enabled", false)) {
            profilePrefs.getString("${prefix}_wake_target", null)?.let(WakeOnLanTarget::decode)
        } else null
    }.distinctBy(WakeOnLanDevice::ref).map(WakeOnLanDevice::registration)

    private fun runDeviceAssignment(
        input: InputEvent,
        assigned: List<DeviceAction>,
        origin: DeviceActionOrigin,
        isCurrent: () -> Boolean = { true },
        devices: DeviceDirectory = registeredDevices(),
        unavailableLabels: Map<DeviceAction, String> = emptyMap(),
        show: (String) -> Unit,
    ) {
        val run = ++assignmentRun
        assignmentRuns[origin.input] = run
        fun current() = assignmentRuns[origin.input] == run && isCurrent()
        fun render(results: List<Pair<DeviceAction, ActionReceipt?>>) {
            val summary = results.joinToString("\n") { (action, receipt) ->
                assignmentOutputResult(devices, action, receipt, unavailableLabels[action])
            }
            if (assignmentRun == run) deviceAssignmentFeedback = summary
            if (current()) show(summary)
        }
        render(assigned.map { it to null })
        executeAssignedOutputs(run, devices, input, assigned, origin, unavailableLabels) { update ->
            if (current()) {
                if (update.firstSuccess) confirmMappingDelivery(update.receipt.toTargetDelivery())
                else if (update.results.all { it.second?.accepted == false }) vibrateMapping(false)
            }
            render(update.results)
        }
    }

    private fun assignmentOutputResult(
        devices: DeviceDirectory, action: DeviceAction, receipt: ActionReceipt?, unavailableLabel: String?,
    ): String {
        val label = DeviceAssignments.actionLabel(devices, action, unavailableLabel)
        val state = receipt?.status?.label ?: "Waiting"
        return listOfNotNull(label, state, receipt?.detail?.takeIf(String::isNotBlank)).joinToString(" · ")
    }

    private fun executeAssignedOutputs(
        run: Long,
        devices: DeviceDirectory,
        input: InputEvent,
        assigned: List<DeviceAction>,
        origin: DeviceActionOrigin,
        unavailableLabels: Map<DeviceAction, String> = emptyMap(),
        updateResults: (AssignmentProgress.Update<ActionReceipt>) -> Unit,
    ) {
        if (assigned.isEmpty()) return
        assignmentHistory.start(run, input, assigned, devices, activeRemoteProfile, System.currentTimeMillis(), unavailableLabels)
        lateinit var execution: AssignmentExecution
        execution = AssignmentExecution(assigned, SystemClock::elapsedRealtime, timeoutMs = { action ->
            if (devices.find(action.device)?.adapter == RoutineAssignmentRouting.ref.adapter) {
                // An armed routine owns its request until the start window and its step deadlines end.
                val delay = origin.routineStart?.delayMs?.coerceAtLeast(0L) ?: 0L
                val stepBudget = (RoutineStepKind.entries.size + RoutinePlan.MAX_DEVICE_STEPS) *
                    (RoutineStepPolicy.MAX_TIMEOUT_SECONDS + 1) * 1_000L
                delay + stepBudget + RoutineRunner.START_GRACE_MS
            } else if (devices.ref(action.device) == HandsFreePhone.ref &&
                HandsFreePhone.action(action.id) == HandsFreeAction.SOS_TEXT) HandsFreePhoneService.SOS_TIMEOUT_MS
            else 15_000L
        }) { update ->
            assignmentHistory.update(run, update.results)
            if (!execution.running) activeAssignments.remove(execution)
            updateResults(update)
        }
        val requiresVisibleActivity = !active
        activeAssignments[execution] = ActiveAssignment(origin.input, input.trigger.device, run, requiresVisibleActivity)
        if (requiresVisibleActivity && !shortcutActivityVisible) {
            for (action in assigned) execution.record(action, ActionReceipt.failed("Open OpenBridge to run this action."))
            return
        }
        dispatchDeviceActions(devices, input, assigned, origin, execution)
        if (execution.running) scheduleBridgeTick()
    }

    private fun dispatchDeviceActions(
        devices: DeviceDirectory, input: InputEvent, assigned: List<DeviceAction>, origin: DeviceActionOrigin,
        execution: AssignmentExecution,
    ) {
        // Record ordinary outputs before applying a scope change that retires pending requests.
        val (profileChanges, ordinary) = assigned.partition { devices.ref(it.device) == ProfileAction.ref }
        val engine = AssignmentEngine<ActionReceipt> { id ->
            deviceAdapters.endpoint(devices, id, origin, execution::request)
        }
        for (outputs in listOf(ordinary, profileChanges)) {
            val decisions = engine.route(input, listOf(Assignment(input.trigger, outputs)),
                isolateDispatchFailures = true, onReceipt = execution::record)
            for ((action, outcome) in decisions) {
                when (outcome) {
                    AssignmentEngine.Outcome.UNAVAILABLE ->
                        execution.record(action, ActionReceipt.failed("The assigned device is unavailable."))
                    AssignmentEngine.Outcome.UNSUPPORTED ->
                        execution.record(action, ActionReceipt.failed("The assigned action is unavailable."))
                    AssignmentEngine.Outcome.DISPATCH_FAILED -> execution.failedDispatch(action)
                    else -> Unit
                }
            }
        }
    }

    private fun djiCameraReady(client: DjiCameraClient) =
        cameraEvidence(client).awake && !client.session.trafficSuspended

    private fun djiCameraReadiness(device: Device, ref: DeviceRef, receivedAtNanos: Long?): ActionReadiness {
        val client = gamepadDjiLink(ref.localId)
        val openedAt = client?.controlLinkOpenedAtNanos
        val link = client?.let { if (it === dji) RoutineCameraLink.PRIMARY else RoutineCameraLink.SECONDARY }
        return ActionReadiness(link?.connection) {
            when {
                cameraderieRelease != null -> cameraderieReleaseStatus
                client == null || openedAt == null -> "Connect ${device.label} in Devices to run this routine."
                gamepadDjiLink(ref.localId) !== client || client.controlLinkOpenedAtNanos != openedAt ||
                    (receivedAtNanos != null && receivedAtNanos <= openedAt) ->
                    "${device.label} connection changed. Trigger the routine again."
                !djiCameraReady(client) -> "Wait for ${device.label} to report that it is awake."
                else -> null
            }
        }
    }

    private fun wifiCameraReadiness(
        kind: WifiCameraKind, device: Device, ref: DeviceRef, action: ActionId, receivedAtNanos: Long?,
    ): ActionReadiness {
        val x4 = kind == WifiCameraKind.INSTA360
        fun key() = if (x4) insta360.key else sonyWifi.cameraKey
        fun openedAt() = if (x4) insta360.readyAtNanos else sonyWifi.controlsReadyAtNanos
        val selected = key()?.takeIf { kind.ref(it) == ref }
        val readyAt = openedAt()
        val link = if (x4) RoutineCameraLink.X4_WIFI else RoutineCameraLink.SONY_WIFI
        return ActionReadiness(link.connection) {
            when {
                cameraderieRelease != null -> cameraderieReleaseStatus
                localNetworkPermissionRequired -> LocalNetworkAccess.CAMERA_CONTROL_REQUIRED
                selected == null -> "Connect ${device.label} in Devices to run this routine."
                key() != selected || openedAt() != readyAt || (receivedAtNanos != null && receivedAtNanos <= readyAt) ->
                    "${device.label} connection changed. Trigger the routine again."
                wifiOperations(kind).none { it.action == action } -> "${device.label} doesn’t offer this camera action."
                else -> null
            }
        }
    }

    private fun registeredDjiAction(
        input: InputEvent, device: DeviceId, address: String, action: ActionId,
        origin: DeviceActionOrigin, request: ActionRequest, onReceipt: (ActionReceipt) -> Unit,
    ) {
        val client = gamepadDjiLink(address)
        val mapping = DjiAssignmentRouting.mapping(action)
        val prepared = origin.preparedCamera as? PreparedRoutineCamera.Dji
        val problem = when {
            cameraderieRelease != null -> cameraderieReleaseStatus
            client == null -> "Reconnect the assigned camera."
            input.receivedAtNanos <= client.controlLinkOpenedAtNanos -> "Camera connection changed. Press again."
            origin.preparedCamera != null && (prepared == null || prepared.client !== client ||
                !prepared.binding.matches(device, action, client.controlLinkOpenedAtNanos)) ->
                "Camera connection changed. Trigger the routine again."
            mapping == null -> "The assigned camera action is unavailable."
            mapping == MappingAction.CAPTURE_PHOTO -> origin.input?.let(::shutterBlock)
            else -> null
        }
        if (problem != null) {
            onReceipt(ActionReceipt.failed(problem))
            return
        }
        checkNotNull(client)
        request.onCancel { client.discardUnsentAction(request) }
        val gamepad = prepared?.gamepad ?: (origin.input == ShutterInput.GAMEPAD)
        client.remoteAction(gamepad, limit = DjiCameraClient.WriteLimit(request, request.deadlineMs)) {
            val observedCompletion = DjiAssignmentRouting.observesCompletion(action, client.session.inVideoMode)
            fun receive(delivery: TargetDelivery) {
                if (prepared != null) client.discardUnsentAction(request)
                onReceipt(delivery.toActionReceipt(observedCompletion))
            }
            when {
                prepared != null -> prepared.send(::receive)
                DjiAssignmentRouting.isModeAware(action) -> client.session.shutterByMode(::receive)
                else -> coordinator.dispatchCameraAction(checkNotNull(mapping), "Assigned control", ::receive, client.session)
            }
        }
    }

    private fun registeredWifiAction(
        input: InputEvent, kind: WifiCameraKind, device: DeviceId, ref: DeviceRef, action: ActionId,
        origin: DeviceActionOrigin, request: ActionRequest, onReceipt: (ActionReceipt) -> Unit,
    ) {
        val isX4 = kind == WifiCameraKind.INSTA360
        val key = if (isX4) insta360.key else sonyWifi.cameraKey
        val openedAt = if (isX4) insta360.readyAtNanos else sonyWifi.controlsReadyAtNanos
        val operation = CameraOperation.entries.firstOrNull { it.action == action }
        val prepared = origin.preparedCamera as? PreparedRoutineCamera.Wifi
        val problem = when {
            cameraderieRelease != null -> cameraderieReleaseStatus
            !cameraOwnership.bridgeActionsAllowed -> "Close the current camera test or Gallery session."
            localNetworkPermissionRequired -> LocalNetworkAccess.CAMERA_CONTROL_REQUIRED
            key == null || kind.ref(key) != ref || operation == null -> "Reconnect the assigned camera."
            input.receivedAtNanos <= openedAt -> "Camera connection changed. Press again."
            origin.preparedCamera != null && prepared?.binding?.matches(device, action, openedAt) != true ->
                "Camera connection changed. Trigger the routine again."
            isX4 && takeMacros.executing && !origin.fromRoutine -> "Wait for the running routine."
            operation == CameraOperation.PHOTO -> origin.input?.let(::shutterBlock)
            else -> null
        }
        if (problem != null) {
            onReceipt(ActionReceipt.failed(problem))
            return
        }
        checkNotNull(key)
        checkNotNull(operation)
        if (isX4) {
            val deadline = if (prepared != null) request.deadlineMs
                else minOf(SystemClock.elapsedRealtime() + 12_000L, request.deadlineMs)
            val cancel = sendX4Action(key, operation, prepared?.x4Preset, deadline) { delivery ->
                onReceipt(delivery.toActionReceipt(observedCompletion = true))
            }
            if (cancel != null) request.onCancel(cancel)
            return
        }

        val capture = SonyCapture.entries.firstOrNull { it.operation == operation }
        if (capture == null) {
            onReceipt(ActionReceipt.failed("The camera control is unavailable."))
            return
        }
        request.onCancel { sonyWifi.cancelCapture(owner = request) }
        val gamepad = prepared == null && origin.input == ShutterInput.GAMEPAD
        sonyWifi.captureOwned(key, capture, gamepad, request, request.deadlineMs) { delivery ->
            onReceipt(delivery.toActionReceipt())
        }
    }

    private fun sendX4Action(
        key: String, operation: CameraOperation, preset: X4Preset?, deadline: Long, finish: (TargetDelivery) -> Unit,
    ): (() -> Unit)? = when (operation) {
        CameraOperation.PHOTO -> insta360.capture(key, photo = true, recording = false, deadline, finish)
        CameraOperation.START -> insta360.capture(key, photo = false, recording = true, deadline, finish)
        CameraOperation.STOP -> insta360.capture(key, photo = false, recording = false, deadline, finish)
        CameraOperation.PHOTO_MODE -> insta360.selectMode(key, ShootingMode.PHOTO, deadline, finish)
        CameraOperation.VIDEO_MODE -> insta360.selectMode(key, ShootingMode.VIDEO, deadline, finish)
        CameraOperation.PRESET -> if (preset != null) insta360.applyPreset(key, preset, deadline, finish) else {
            finish(TargetDelivery.failed("Choose an X4 shooting preset."))
            null
        }
    }

    private fun triggerForController(device: DeviceId, button: PadButton) =
        InputEvent.activation(device, ControlId(button.name), 0).trigger

    internal fun capturesControllerButton(descriptor: String, button: PadButton): Boolean {
        if (!shortcutActivityVisible) return false
        val device = controllerDevice(descriptor)
        return (device == null || !controllerIdentityIsShared(descriptor)) &&
            (gamepadAction(button, device) != PadAction.UNASSIGNED ||
                device?.let { deviceAssignment(triggerForController(it, button)).isNotEmpty() } == true)
    }

    internal fun capturesKeyboardKey(descriptor: String, control: ControlId): Boolean {
        if (!shortcutActivityVisible) return false
        val device = controllerDevice(descriptor) ?: return false
        return !controllerIdentityIsShared(descriptor) &&
            deviceAssignment(Trigger(device, control, Gesture.ACTIVATE)).isNotEmpty()
    }

    internal fun configuredHidKeyGestures(descriptor: String, control: ControlId): Set<Gesture> {
        if (!shortcutActivityVisible) return emptySet()
        val input = registeredHidInput(descriptor) ?: return emptySet()
        val observable = input.capabilities.controls.firstOrNull { it.id == control }?.gestures.orEmpty()
        val timed = observable - Gesture.ACTIVATE
        if (timed.isEmpty() || !input.enabled || controllerIdentityIsShared(descriptor)) return emptySet()
        if (inputIdentificationActive) return timed
        return timed.filterTo(mutableSetOf()) { deviceAssignment(Trigger(input.id, control, it)).isNotEmpty() }
    }

    internal fun acceptHidKey(
        name: String, descriptor: String, control: Control, dryRun: Boolean, eventUptimeMs: Long, gesture: Gesture,
    ) {
        if (!shortcutActivityVisible) return
        val device = controllerDevice(descriptor)
        val pressed = if (gesture == Gesture.ACTIVATE) control.label else "${control.label} · ${gesture.label}"
        val label = "$name · $pressed"
        if (device == null) {
            if (inputIdentificationActive) observeGamepad("$label · Add this keyboard in Devices to assign it.", descriptor)
            return
        }
        if (controllerIdentityIsShared(descriptor)) {
            observeGamepad("$name · Disconnect the other matching input to use its saved mappings.", descriptor)
            return
        }
        val detectedAt = gamepadEventElapsedNanos(eventUptimeMs, SystemClock.uptimeMillis(), SystemClock.elapsedRealtime())
        val input = InputEvent(Trigger(device, control.id, gesture), detectedAt ?: 0L)
        dispatchRegisteredButton(input, label, IdentifiedControl.Registered(pressed), onScreen = false,
            dryRun = dryRun, unavailable = directButtonProblem(), eventUptimeMs = eventUptimeMs)
    }

    internal fun acceptHidGamepad(
        name: String, descriptor: String, button: PadButton, dryRun: Boolean, eventUptimeMs: Long,
        gesture: Gesture = Gesture.ACTIVATE,
    ) {
        if (!shortcutActivityVisible || button.onScreen) return
        val device = controllerDevice(descriptor)
        if (device != null && controllerIdentityIsShared(descriptor)) {
            observeGamepad("$name · Disconnect the other matching input to use its saved mappings.", descriptor)
            return
        }
        val unregistered = if (device == null) AndroidHidRegistrations.unregisteredId(descriptor) else null
        dispatchButton(name, button, dryRun, eventUptimeMs, device, unregisteredInput = unregistered, gesture = gesture)
    }

    internal fun acceptGamepad(device: String, button: PadButton, dryRun: Boolean, eventUptimeMs: Long, deviceId: DeviceId? = null) {
        if (!button.onScreen) dispatchButton(device, button, dryRun, eventUptimeMs, deviceId)
    }

    private fun showDirectButtonResult(onScreen: Boolean, label: String, result: String) {
        if (onScreen) phoneButtonFeedback = "$label · $result" else gamepadFeedback = "$label · $result"
    }

    private fun directButtonProblem() = when {
        !cameraOwnership.bridgeActionsAllowed -> "Close the camera test before using this control."
        !remoteActionsArmed -> "Finish pairing before using this control."
        !active && !shortcutActivityVisible -> "Open OpenBridge to use this control."
        else -> null
    }

    private fun dispatchRegisteredButton(
        input: InputEvent?, label: String, identified: IdentifiedControl, onScreen: Boolean,
        dryRun: Boolean, unavailable: String?, eventUptimeMs: Long,
    ): InputOutcome {
        val shutterInput = ShutterInput.GAMEPAD.takeUnless { onScreen }
        val observation = InputObservation("$label · Press", identified)
        val outcome = acceptDeviceInput(input, observation) { event, assigned ->
            val receipt = if (onScreen) ++phoneButtonReceipt else ++gamepadReceipt
            fun current() = receipt == (if (onScreen) phoneButtonReceipt else gamepadReceipt)
            fun show(result: String) {
                if (current()) showDirectButtonResult(onScreen, label, result)
            }
            when {
                dryRun -> show("Dry run")
                unavailable != null -> show(unavailable)
                eventUptimeMs <= gamepadCutoverAt -> show("Press again after the input or output change.")
                else -> runDeviceAssignment(event, assigned, DeviceActionOrigin(shutterInput), isCurrent = ::current, show = ::show)
            }
        }
        val message = when (outcome) {
            InputOutcome.UNAVAILABLE -> "This saved control is unavailable."
            InputOutcome.STALE -> when {
                dryRun -> "Dry run"
                unavailable != null -> unavailable
                else -> "Press again after the input or output change."
            }
            else -> null
        }
        if (message != null) {
            if (onScreen) phoneButtonReceipt++ else gamepadReceipt++
            showDirectButtonResult(onScreen, label, message)
        }
        return outcome
    }

    private fun dispatchButton(
        device: String, button: PadButton, dryRun: Boolean, eventUptimeMs: Long,
        deviceId: DeviceId? = null, unregisteredInput: DeviceId? = null, gesture: Gesture = Gesture.ACTIVATE,
    ) {
        val onScreen = button.onScreen
        val shutterInput = ShutterInput.GAMEPAD.takeUnless { onScreen }
        val unavailable = directButtonProblem()
        val uptime = SystemClock.uptimeMillis()
        val detectedAt = gamepadEventElapsedNanos(eventUptimeMs, uptime, SystemClock.elapsedRealtime())
        val registeredEvent = deviceId?.let { InputEvent(Trigger(it, ControlId(button.name), gesture), detectedAt ?: 0L) }
        val pressed = if (gesture == Gesture.ACTIVATE) button.label else "${button.label} · ${gesture.label}"
        val identified = if (gesture == Gesture.ACTIVATE) IdentifiedControl.Controller(button, deviceId.takeUnless { onScreen })
            else IdentifiedControl.Registered(pressed)
        val label = "$device · $pressed"
        val outcome = dispatchRegisteredButton(registeredEvent, label, identified, onScreen,
            dryRun, unavailable, eventUptimeMs)
        if (outcome != InputOutcome.NO_ASSIGNMENT) return
        if (gesture != Gesture.ACTIVATE) {
            showDirectButtonResult(onScreen, label, "No action")
            return
        }
        val action = gamepadAction(button, deviceId)
        val routine = if (action == PadAction.RUN_ROUTINE) gamepadRoutine(button, deviceId) else null
        val playback = gamepadMediaTarget(button, deviceId).resolve(remoteProfile)
        val cameraTarget = if (action.usesActiveCamera) gamepadCameraTarget(button, deviceId) else null
        val cameraStatus = if (action.usesActiveCamera) gamepadCameraStatus(action, cameraTarget, gamepadDjiLink(cameraTarget)) else null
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
        if (unavailable != null) {
            show(unavailable)
            return
        }
        if (detectedAt == null || eventUptimeMs <= gamepadCutoverAt) {
            show("Press again after the input or output change.")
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
        val source = deviceId ?: unregisteredInput ?: DeviceId(if (onScreen) "legacy:phone" else "legacy:controller")
        val event = InputEvent.activation(source, ControlId(button.name), detectedAt)
        val media = action.media
        if (media != null) {
            val delivery = when (playback) {
                PadMediaTarget.PHONE -> {
                    val player = gamepadPhonePlayer(button, deviceId).takeIf { action.canPinPhonePlayer }
                    sendRegisteredMedia(event, MediaEndpointKind.PHONE, media, shutterInput, phonePlayer = player)
                }
                PadMediaTarget.COMPUTER -> sendRegisteredMedia(event, MediaEndpointKind.COMPUTER, media, shutterInput)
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
            fun current() = revision == gamepadRevision &&
                receipt == (if (onScreen) phoneButtonReceipt else gamepadReceipt)
            runSavedCameraMapping(event, cameraMapping, action == PadAction.SHUTTER, cameraTarget, shutterInput,
                isCurrent = ::current) { result -> showDirectButtonResult(onScreen, label, result) }
            return
        }
        fun runControllerRoutine(routine: RoutineRef): String {
            return runMappedRoutine(event, routine, shutterInput)
                ?: "Routine started. See step results below."
        }
        when (action) {
            PadAction.RIDE_HIGHLIGHT -> {
                fun current() = revision == gamepadRevision &&
                    receipt == (if (onScreen) phoneButtonReceipt else gamepadReceipt)
                runRideHighlight(event, SessionAction.ADD_HIGHLIGHT, shutterInput, ::current, ::show)
            }
            PadAction.START_TAKE, PadAction.STOP_TAKE -> {
                val take = if (action == PadAction.START_TAKE) TakeMacro.START else TakeMacro.STOP
                show(runControllerRoutine(take.routine))
            }
            PadAction.RUN_ROUTINE -> show(if (routine == null) "Choose a routine for this button."
                else runControllerRoutine(routine))
            PadAction.NEXT_TARGET, PadAction.NEXT_PROFILE -> {
                val change = if (action == PadAction.NEXT_TARGET) ProfileAction.NEXT_CONTROL_TARGET else ProfileAction.NEXT_PROFILE
                val delivery = sendProfileAction(event, change, shutterInput)
                confirmMappingDelivery(delivery)
                show(if (delivery.accepted) "Confirmed · ${delivery.detail}" else delivery.detail)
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
    private val takeMacros = RoutineRunner(SystemClock::elapsedRealtime, ::publishRoutineStatus)
    private val routineRideConnection = RoutineConnectionId("ride.session")
    private val routineMicConnection = RoutineConnectionId("microphone.usb")
    private val routineDesktopConnection = RoutineConnectionId("computer.hid")
    private val microphoneInterruptions = mapOf(
        routineMicConnection to "USB microphone connection changed. Read the receiver to verify the setting.",
    )

    private fun publishRoutineStatus(report: RoutineReport) {
        remoteFeedback = ""
        if (!takeMacros.armed) {
            routineAlarm.cancel()
            if (takeMacros.executing) activateArmedRoutineWake()
            else {
                armedRoutineWake = null
                releaseRoutineWakeLock()
            }
        }
        log(report.summary.replace("\n", " | "))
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
    private val routineRideObserver = Observer<RideSessionService.Status> {
        takeMacros.connectionChanged(routineRideConnection)
    }
    internal val takeMacroFeedback get() = takeMacros.summary
    internal val routineArmed get() = takeMacros.armed
    internal val canWakeScheduledRoutine get() = routineAlarm.canWake

    internal fun cancelArmedRoutine() {
        if (routineArmed) takeMacros.cancel("Routine canceled.")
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
            takeMacros.connectionChanged(routineMicConnection)
        }
    }

    internal fun selectRoutineMic(device: UsbDevice, identity: DjiMicUsbProtocol.Identity) {
        if (identity.serial.isBlank() || micUsb?.available(device) != true) return
        savedMicrophone.remember(identity)
        val target = MicTarget(device, identity)
        if (target != routineMic) {
            routineMic = target
            takeMacros.connectionChanged(routineMicConnection)
            rearmRemoteInput()
        }
    }

    internal fun routineMicIdentity() = routineMic?.takeIf { micUsb?.available(it.device) == true }?.identity

    internal fun forgetMicrophone(ref: DeviceRef): String? {
        if (routineMicIdentity()?.let(SavedOutputDevices::receiverRef) == ref) {
            return "Unplug this receiver before forgetting it."
        }
        return if (savedMicrophone.forget(ref)) null else "Couldn’t forget the saved receiver. Try again."
    }

    private fun micNeedsReassignment(settings: TakeMacroSettings, target: MicTarget?) =
        settings.micNeedsAssignment ||
            (target != null && settings.micReceiverSerial?.let { it != target.identity.serial } == true)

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
    internal val localNetworkPermissionRequired get() = LocalNetworkAccess.isMissing(this)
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

    internal fun forgetObs(expected: ObsAddress): Boolean {
        if (obsAddress != expected) {
            remoteFeedback = "The OBS connection changed. Open OBS controls again."
            return false
        }
        if (!prepareRemoteChange()) return false
        if (!obsSettings.forget()) {
            remoteFeedback = "Couldn’t forget the saved OBS connection. Try again."
            return false
        }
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
        if (localNetworkPermissionRequired) {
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

    internal val routines get() = routinesIn(profilePrefs)

    private fun routinesIn(preferences: SharedPreferences): List<RoutineRef> = TakeMacro.entries.map(TakeMacro::routine) +
        RoutineRef.customIds(preferences.getString(RoutineRef.LIST_KEY, null)).map { RoutineRef(it) }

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

    private fun routineDeviceActions(id: String?): Set<DeviceAction> {
        val routine = findRoutine(id) ?: return emptySet()
        return routineDeviceActions(routine, takeMacroSettings(routine))
    }

    private fun routineDeviceActions(
        take: RoutineRef,
        settings: TakeMacroSettings,
        directory: DeviceDirectory? = null,
    ): Set<DeviceAction> = buildSet {
        addAll(settings.deviceSteps.mapNotNull { it.action })
        val directPhoneAction = settings.phoneControl?.let { it.shortcut == null } == true
        if (settings.obsRecording || settings.micPreset != RoutineMicPreset.NONE || directPhoneAction) {
            val configured = ConfiguredRoutineActions.resolve(
                settings, directory ?: registeredDevices(), computer = null,
                obs = obsAddress?.let(SavedOutputDevices::obsRef),
                microphone = savedMicrophone.registration()?.ref,
                recording = if (take.isCustom) settings.recording else take.recording,
            )
            configured[RoutineStepKind.OBS]?.let(::add)
            configured[RoutineStepKind.MIC]?.let(::add)
            if (directPhoneAction) configured[RoutineStepKind.PHONE_CONTROL]?.let(::add)
        }
    }

    private fun occupiedDeviceActions(exceptSlots: Set<String>): Set<DeviceAction> {
        val direct = registeredAssignmentEntries().filterKeys { it !in exceptSlots }.values.flatten()
        val legacy = legacyHandsFreeAssignments().filterKeys { it !in exceptSlots }.values
        val routineIds = routineBindings(includePhoneButtons = true).filterKeys { it !in exceptSlots }.values.toSet()
        return direct.toSet() + legacy + routineIds.flatMap(::routineDeviceActions)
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
        } + legacyHandsFreeAssignments().values
        return claims.size != claims.toSet().size
    }

    private fun phoneActionKey(settings: TakeMacroSettings): Pair<PhoneControl, String?>? =
        settings.phoneControl?.let { it to settings.phoneShortcutValue.takeIf { _ -> it.shortcut != null } }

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
        if (!enabled) {
            cancelDeviceAssignments("Gadgetbridge input turned off. Outcome unknown.", ShutterInput.GADGETBRIDGE)
            val gadgetbridge = registeredDevices()[GadgetbridgeRegistration.ref]?.id
            if (gadgetbridge != null) invalidateHandsFree(gadgetbridge)
        }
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
        val observation = InputObservation(input, IdentifiedControl.Gadgetbridge(gesture))
        val outcome = acceptDeviceInput(event, observation, dispatch = if (learningRemote) null else { activation, assigned ->
            runDeviceAssignment(activation, assigned, DeviceActionOrigin(ShutterInput.GADGETBRIDGE),
                isCurrent = { lastGadgetbridgeGesture == gesture }) { results -> gadgetbridgeFeedback = "$input\n$results" }
        })
        if (outcome != InputOutcome.NO_ASSIGNMENT) return
        val name = routine?.let(::routineName) ?: "No routine assigned"
        if (learningRemote) {
            showLearnedInput(input, name, "")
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

    private fun routineDesktopAction(take: RoutineRef, preferences: SharedPreferences = profilePrefs): MediaMappingAction {
        val action = preferences.getString("take_${take.id}_desktop_action", null)
        return MediaMappingAction.options(forDesktop = true).firstOrNull { it.name == action }
            ?: MediaMappingAction.UNASSIGNED
    }

    internal fun takeMacroSettings(take: RoutineRef): TakeMacroSettings = takeMacroSettings(take, profilePrefs)

    private fun takeMacroSettings(take: RoutineRef, preferences: SharedPreferences): TakeMacroSettings {
        val prefix = "take_${take.id}"
        fun policy(step: String, timeout: Int) = RoutineStepPolicy(
            preferences.getInt("${prefix}_${step}_timeout", timeout).coerceIn(1, 30),
            preferences.getBoolean("${prefix}_${step}_continue", false),
        )
        val action = preferences.getString("${prefix}_phone_action", null)
        val phoneControl = PhoneControl.entries.firstOrNull { it.name == preferences.getString("${prefix}_phone_control", null) }
        val shortcut = phoneControl?.shortcut
        return TakeMacroSettings(policy("camera", 7),
            MediaMappingAction.entries.firstOrNull { it.name == action } ?: MediaMappingAction.UNASSIGNED,
            policy("phone", 2),
            preferences.getBoolean("${prefix}_obs_recording", false),
            policy("obs", 8),
            preferences.getString("${prefix}_name", null),
            RoutineCondition.entries.firstOrNull { it.name == preferences.getString("${prefix}_condition", null) } ?: RoutineCondition.ALWAYS,
            RoutineOrder.restore(preferences.getString("${prefix}_steps", null), preferences.getString("${prefix}_order", null)),
            preferences.getBoolean("${prefix}_camera_enabled", !take.isCustom),
            preferences.getBoolean("${prefix}_ride_highlight", false),
            policy("ride", 3),
            if (take.isCustom) preferences.getBoolean("${prefix}_recording", true) else take.recording,
            RoutineMicPreset.entries.firstOrNull { it.name == preferences.getString("${prefix}_mic_preset", null) }
                ?: RoutineMicPreset.NONE,
            policy("mic", 8),
            preferences.getBoolean("${prefix}_tasker_enabled", false),
            preferences.getString("${prefix}_tasker_task", null)?.let(::taskerTaskName),
            policy("tasker", 3),
            preferences.getBoolean("${prefix}_wake_enabled", false),
            preferences.getString("${prefix}_wake_target", null)?.let(WakeOnLanTarget::decode),
            preferences.getBoolean("${prefix}_wake_wait_obs", false),
            policy("wake", 20),
            preferences.getString("${prefix}_camera_target", null),
            routineDesktopAction(take, preferences),
            policy("desktop", 2),
            preferences.getString("${prefix}_phone_player", null),
            cameraPhoto = take.isCustom && preferences.getBoolean("${prefix}_camera_photo", false),
            obsNeedsAssignment = preferences.getBoolean("${prefix}_obs_needs_assignment", false),
            micNeedsAssignment = preferences.getBoolean("${prefix}_mic_needs_assignment", false),
            micReceiverSerial = preferences.getString("${prefix}_mic_receiver_serial", null),
            phoneControl = phoneControl,
            phoneShortcutValue = shortcut?.let { preferences.getString("${prefix}_${it.preferenceSuffix}", null)?.let(it::normalize) },
            phoneControlPolicy = policy("phone_control", 3),
            x4Preset = preferences.getString("${prefix}_x4_preset", null)
                .takeIf { take.isCustom }?.let(X4Preset::decode),
            shootingMode = ShootingMode.entries.firstOrNull {
                take.isCustom && it.name == preferences.getString("${prefix}_camera_mode", null)
            },
            devicePlan = RoutinePlan.read(preferences.getString("${prefix}_${RoutinePlan.FIELD}", null), RoutineStepKind.slots),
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
                is RoutineStep.DeviceAction -> DeviceAssignments.actionLabel(directory, step)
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
                localNetworkPermissionRequired -> "OBS · Allow Local network access"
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

    internal fun phoneControlLabel(settings: TakeMacroSettings): String {
        val command = settings.phoneControl ?: return ""
        val shortcut = command.shortcut ?: return command.label
        return settings.phoneShortcutValue?.let { phoneShortcuts.label(shortcut, it) } ?: "${command.label} · Reassign"
    }

    internal fun saveTakeMacroSettings(take: RoutineRef, settings: TakeMacroSettings): Boolean {
        val shortcut = settings.phoneControl?.shortcut
        val shortcutValue = settings.phoneShortcutValue?.let { shortcut?.normalize(it) }
        if (shortcut != null && shortcutValue == null) {
            remoteFeedback = shortcut.missingValue
            return false
        }
        val action = settings.phoneControl?.let { it to shortcutValue }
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
            .putString("${prefix}_${PhoneShortcut.APP_SETTING}", shortcutValue.takeIf { shortcut == PhoneShortcut.APP })
            .putString("${prefix}_${PhoneShortcut.VALUE_SETTING}", shortcutValue.takeIf { shortcut != PhoneShortcut.APP })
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
            takeMacros.connectionChanged(routineDesktopConnection)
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
    internal val desktopProfileRef get() = MediaAssignmentRouting.computerRef(desktopAddress)
    internal val desktopProfileNeedsAdding get() = desktopProfileRef?.let(savedComputers::isForgotten) == true
    internal val desktopHostRef get() = MediaAssignmentRouting.computerRef(desktop.targetAddress)
    internal val desktopProfileConnected get() = desktopConnected && desktopHostRef?.let { it == desktopProfileRef } == true
    internal val desktopProfileConnecting get() = desktopConnecting && desktopHostRef?.let { it == desktopProfileRef } == true
    internal fun desktopStatusFor(ref: DeviceRef) = desktop.statusFor(ref.localId)

    private data class DesktopResumeTarget(
        val address: String,
        val profileId: String,
        val target: RemoteProfile,
        val manualControls: Boolean,
        val keepForManualRoutines: Boolean,
    )
    private var desktopResumeTarget: DesktopResumeTarget? = null
    private var desktopManualControls = false
    private val casio by lazy {
        CasioWatchInput(this, ::acceptCasioGesture, ::log, onAdvertisement = ::prepareCasioPhoneActions)
    }
    internal var shortcutActivityVisible = false
        set(visible) {
            if (field == visible) return
            field = visible
            if (!visible) {
                cancelVisibleAssignments("OpenBridge left the foreground. Outcome unknown.")
                if (!active) stopMappingSound()
            }
        }
    private val phoneShortcuts by lazy { PhoneShortcutOutput(this) }
    private val phoneControls by lazy { PhoneControlOutput(this) }
    internal val hasDndAccess get() = phoneControls.hasDndAccess

    internal fun pressPhoneControl(action: ActionId): TargetDelivery =
        AndroidPhoneDevice.command(action)?.let(phoneControls::send)
            ?: TargetDelivery.failed("This phone action is unavailable.")
    internal fun shortcutAppLabel(packageName: String) = phoneShortcuts.appLabel(packageName)
    internal fun installedShortcutApps() = phoneShortcuts.apps()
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
        return value?.let { setting ->
            shortcut.phoneControl?.shortcut?.let { phoneShortcuts.label(it, setting) } ?: shortcut.label
        } ?: if (shortcut.requiresLocalDestination) "${shortcut.label} · Reassign" else action.summary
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
        val actions: Map<WatchButton, CapturedCasioPlayback>,
    )
    private data class CapturedCasioPlayback(
        val phone: (() -> TargetDelivery)?,
        val registeredPhone: PreparedMediaAction?,
        val routine: PreparedRoutinePlayback?,
    )
    private var casioPhoneActions: CasioPhoneActions? = null
    private var casioFeedback = ""
    private var casioReceipt = 0L
    internal val casioWatchStatus get() = if (casioWatchAddress != null && !active) "Start the bridge to listen"
        else listOf(casioFeedback, casio.status).filter { it.isNotEmpty() }.joinToString("\n")
    private val casioWatchRegistrations by lazy { CasioWatchRegistrations(mappingPrefs) }
    internal val savedCasioWatchAddress get() = casioWatchRegistrations.selectedAddress
    internal val casioWatchAddress get() = casioWatchRegistrations.activeAddress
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
        CnctCommand.NextTarget -> remoteProfile.nextControlTarget().label()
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
    internal data class CameraderieLinks(
        val djiEpoch: Long,
        val djiConnected: Boolean,
        val sony: Any?,
        val x4: Any?,
    ) {
        val hasConnections get() = djiConnected || sony != null || x4 != null
    }

    internal fun cameraderieLinks() = CameraderieLinks(
        dji.controlLinkOpenedAtNanos, dji.hasOpenGatt, sonyWifi.connectionToken, insta360.connectionToken,
    )

    private var unconfirmedCameraderieRelease: Long? = null
    private var cameraderieRelease: GalleryBleRelease? = null
    private val cameraderieReleaseStatus get() = if (cameraderieRelease != null)
        "Waiting for the camera’s Bluetooth connection to close." else null

    internal fun cameraderieHandoffBlock(): String? {
        cameraderieReleaseStatus?.let { return it }
        if (galleryOnly) return "Close the current Gallery session first."
        if (secondaryCamera?.hasOpenGatt == true) return "Disconnect the second camera before opening Cameraderie."
        if (!dji.hasOpenGatt && unconfirmedCameraderieRelease != null && bluetoothEnabled)
            return "Reconnect the camera in Devices before trying the handoff again."
        return cameraOwnership.companionHandoffBlock(
            dji.hasOpenGatt, cameraEvidence(), dji.waking,
            sonyWifi.requestPending || insta360.busy || (cameraderieLinks().hasConnections && takeMacros.executing),
        )
    }

    internal fun releaseCameraForCameraderie(
        links: CameraderieLinks, stillRequested: () -> Boolean, complete: (String?) -> Unit,
    ) {
        if (!stillRequested()) return
        val changed = "The camera connection changed. Try opening Cameraderie again."
        if (links != cameraderieLinks()) {
            complete(changed)
            return
        }
        cameraderieHandoffBlock()?.let { complete(it); return }
        val watcher = if (links.djiConnected) {
            val camera = dji.controlCamera
            if (camera == null) {
                complete(changed)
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

        fun releaseWifiAndFinish() {
            if (!stillRequested()) return
            if (dji.scanning || links.copy(djiConnected = false) != cameraderieLinks()) {
                complete(changed)
                return
            }
            cameraderieHandoffBlock()?.let { complete(it); return }
            if (links.sony != null && !sonyWifi.releaseNetwork()) {
                complete("Couldn’t release Sony camera Wi-Fi. Disconnect it in Devices and try again.")
                return
            }
            if (links.x4 != null) insta360.disconnect()
            if (watcher == null && links.hasConnections) {
                cancelArmedRoutine()
                rearmRemoteInput()
            }
            complete(null)
        }

        if (watcher != null) {
            cameraderieRelease = watcher
            unconfirmedCameraderieRelease = links.djiEpoch
            cancelArmedRoutine()
        }
        if (watcher != null || dji.scanning) {
            rearmRemoteInput()
            try {
                dji.disconnect()
                log("Camera client closed for Cameraderie. Reconnect manually from Devices.")
            } catch (_: RuntimeException) {
                watcher?.close()
                cameraderieRelease = null
                complete("Couldn’t release the camera connection. Check Bluetooth and try again.")
                return
            }
        }
        if (watcher == null) {
            releaseWifiAndFinish()
            return
        }
        watcher.await(onReleased = {
            cameraderieRelease = null
            if (!dji.hasOpenGatt && unconfirmedCameraderieRelease == links.djiEpoch) {
                unconfirmedCameraderieRelease = null
            }
            releaseWifiAndFinish()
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
        invalidateHandsFree()
        markGamepadCutover()
        clearCombinedFeedback()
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

    internal fun exportRemoteProfile() = namedProfiles.exportActive(registeredDevices())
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

    internal fun selectNamedRemoteProfile(profile: Profile, keep: ActionRequest? = null) {
        if (profile.id == activeRemoteProfile.id || !prepareRemoteChange(keep)) return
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
        val linkedComputer = desktopHostRef ?: MediaAssignmentRouting.computerRef(desktopResumeTarget?.address)
        if (desktopAddress != previousDesktop || linkedComputer != null && linkedComputer != desktopProfileRef) {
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
        val revision = gamepadRevision
        runSavedCameraMapping(sonyInput(key), action, modeAware, target, ShutterInput.SONY,
            isCurrent = { gamepadRevision == revision }) { remoteFeedback = it }
    }

    private fun runSavedCameraMapping(
        input: InputEvent,
        mapping: MappingAction,
        modeAware: Boolean,
        target: String?,
        shutterInput: ShutterInput?,
        isCurrent: () -> Boolean,
        show: (String) -> Unit,
    ) {
        val wifi = when {
            target.isInsta360Target() -> WifiCameraKind.INSTA360
            target?.startsWith(SONY_CAMERA_PREFIX) == true -> WifiCameraKind.SONY
            else -> null
        }
        val actionId = if (wifi == null) DjiAssignmentRouting.actionId(mapping, modeAware) else {
            val capture = gripExplicitCapture(mapping, modeAware)?.operation
            val mode = mapping.shootingMode()?.takeIf { wifi == WifiCameraKind.INSTA360 }?.let(CameraOperation::from)
            (mode ?: capture)?.action
        }
        if (actionId == null) {
            show("Choose an available camera control.")
            return
        }
        val ref = if (wifi == null) LegacyDeviceRegistrations.djiRef(target ?: dji.controlCamera?.address) else {
            val key = checkNotNull(target)
            val linked = if (wifi == WifiCameraKind.SONY) sonyWifi.cameraKey else insta360.key
            if (key == linked) rememberLinkedCamera(wifi, key)
            wifi.ref(key)
        }
        val devices = registeredDevices()
        val camera = devices[ref]
        val action = DeviceAction(camera?.id ?: LegacyDeviceRegistrations.activeCamera, actionId)
        val unavailable = if (camera == null) mapOf(action to gripCameraStatus(target, mapping, modeAware).label) else emptyMap()
        runDeviceAssignment(input, listOf(action), DeviceActionOrigin(shutterInput), isCurrent = isCurrent,
            devices = devices, unavailableLabels = unavailable, show = show)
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
    internal fun selectRemoteProfile(profile: RemoteProfile, keep: ActionRequest? = null) {
        if (profile == remoteProfile || !prepareRemoteChange(keep)) return
        coordinator.selectProfile(profile)
        profilePrefs.edit().putString("remote_profile",profile.name).apply()
        resetCasioProfileActions()
        releaseDesktopIfUnused()
        refreshBridgeProfileNotification()
    }

    internal fun desktopComputers() = desktop.computers()

    private fun pairedDesktopComputer(address: String): DesktopHidOutput.Computer? {
        val target = MediaAssignmentRouting.computerRef(address)
        val computer = desktopComputers().firstOrNull { target == MediaAssignmentRouting.computerRef(it.address) }
        if (computer == null) remoteFeedback = when {
            !hasPermissions() -> "Allow Nearby devices access to use this computer."
            !bluetoothEnabled -> "Turn on Bluetooth to use this computer."
            else -> "Pair this computer in Android Bluetooth settings."
        }
        return computer
    }

    internal fun addDesktopComputer(address: String): Boolean {
        val computer = pairedDesktopComputer(address) ?: return false
        return rememberDesktopComputer(computer)
    }

    private fun rememberDesktopComputer(computer: DesktopHidOutput.Computer): Boolean {
        if (savedComputers.remember(computer.address, computer.name)) return true
        remoteFeedback = "Couldn’t save this computer. Check phone storage and retry."
        return false
    }

    internal fun forgetDesktopComputer(ref: DeviceRef): String? {
        if (ref.adapter != MediaEndpointKind.COMPUTER.adapter || registeredDevices()[ref] == null) {
            return "This computer is no longer saved."
        }
        if (!savedComputers.forget(ref)) return "Couldn’t forget the saved computer. Check phone storage and retry."
        if (ref == desktopHostRef) {
            disconnectDesktop()
        } else if (ref == MediaAssignmentRouting.computerRef(desktopResumeTarget?.address)) {
            desktopResumeTarget = null
            if (desktopHostRef == null) desktopManualControls = false
        }
        return null
    }

    internal fun selectDesktopComputer(address: String): Boolean {
        val target = MediaAssignmentRouting.computerRef(address)
        val alreadySelected = target != null && target == desktopProfileRef
        if (alreadySelected && !desktopProfileNeedsAdding) return true
        val computer = pairedDesktopComputer(address) ?: return false
        if (alreadySelected) return rememberDesktopComputer(computer)
        if (!prepareRemoteChange() || !rememberDesktopComputer(computer)) return false
        if (!desktopManualControls) {
            desktopResumeTarget = null
            desktop.stop()
        }
        profilePrefs.edit().putString("desktop_target", computer.address).putString("desktop_target_name", computer.name)
            .remove(PortableRemoteProfile.DESKTOP_REASSIGN).apply()
        refreshBridgeProfileNotification()
        return true
    }

    private fun desktopConnectionProblem() = when {
        !active -> "Turn on the bridge in the header to connect this computer."
        !cameraOwnership.bridgeActionsAllowed -> "Close the current camera test or Gallery session first."
        !hasPermissions() -> "Allow Nearby devices access to use this computer."
        !bluetoothEnabled -> "Turn on Bluetooth to use this computer."
        else -> null
    }

    internal fun connectDesktopOutput(ref: DeviceRef): Boolean {
        val problem = when {
            ref.adapter != MediaEndpointKind.COMPUTER.adapter || registeredDevices()[ref]?.enabled != true ->
                "Add this computer in Devices before connecting."
            !shortcutActivityVisible -> "Open OpenBridge to connect this computer."
            else -> desktopConnectionProblem()
        }
        if (problem != null) {
            remoteFeedback = problem
            return false
        }
        val computer = pairedDesktopComputer(ref.localId) ?: return false
        if (desktopHostRef != ref) {
            if (!prepareRemoteChange()) return false
            if (!desktop.connect(computer.address, keepForManualRoutines = false)) {
                if (desktopHostRef == null) desktopManualControls = false
                remoteFeedback = desktopStatusFor(ref) ?: "Couldn’t connect this computer. Check its Bluetooth pairing."
                return false
            }
        }
        desktopManualControls = true
        desktopResumeTarget = null
        remoteFeedback = ""
        return true
    }

    internal fun pressPhoneMediaControl(action: MediaMappingAction): TargetDelivery {
        val event = InputEvent.activation(DeviceId("software:manual-controls"), ControlId(action.name),
            SystemClock.elapsedRealtimeNanos())
        return sendRegisteredMedia(event, MediaEndpointKind.PHONE, action)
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
        desktopResumeTarget = desktop.targetAddress?.takeIf { keepDesktopLink(keepForManualRoutines) }
            ?.let { DesktopResumeTarget(it, activeRemoteProfile.id, remoteProfile, desktopManualControls, keepForManualRoutines) }
        desktop.stop("Desktop paused while OpenBridge is in the background.")
    }

    internal fun resumeDesktop() {
        val saved = desktopResumeTarget ?: return
        desktopResumeTarget = null
        if (desktopHostRef != null || desktopPairing) return
        if (saved.profileId != activeRemoteProfile.id || saved.target != remoteProfile ||
            saved.manualControls != desktopManualControls || !saved.manualControls && saved.address != desktopAddress ||
            desktopConnectionProblem() != null || !keepDesktopLink(saved.keepForManualRoutines)
        ) {
            desktopManualControls = false
            desktop.stop()
            return
        }
        if (!desktop.connect(saved.address, saved.keepForManualRoutines)) desktopManualControls = false
    }

    internal fun disconnectDesktopOutput(ref: DeviceRef): Boolean {
        if (ref != desktopHostRef) {
            remoteFeedback = "The computer connection changed."
            return false
        }
        disconnectDesktop()
        return true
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

    internal data class HandsFreeSetup(val binding: HandsFreeBinding, val controlLabel: String, val savedValue: String? = null)

    internal var handsFreeArmContext = Any()
        private set
    internal val canArmHandsFree get() = active && hasPermissions() && !controlInputsPaused &&
        !inputIdentificationActive && !learningRemote

    private fun invalidateHandsFree(device: DeviceId? = null) {
        handsFreeArmContext = Any()
        if (device == null || HandsFreePhoneService.armedBinding?.trigger?.device == device) HandsFreePhoneService.disarm(this)
    }

    internal fun casioHandsFreeTrigger(find: Boolean): Trigger? {
        val watch = registeredDevices()[LegacyDeviceRegistrations.watchRef(casioWatchAddress)] ?: return null
        val button = if (find) WatchButton.FIND_PHONE else WatchButton.LOWER_LEFT
        return InputEvent.activation(watch.id, ControlId(button.name), 0L).trigger
    }

    internal fun handsFreeSetup(trigger: Trigger): HandsFreeSetup? {
        val directory = registeredDevices()
        val source = directory.find(trigger.device)?.takeIf(Device::enabled) ?: return null
        val control = DeviceAssignments.control(source, trigger) ?: return null
        val label = listOfNotNull(source.label, control.label, trigger.gesture.label.takeIf { control.gestures.size > 1 })
            .joinToString(" · ")
        val actions = deviceAssignment(trigger)
        if (actions.isNotEmpty()) {
            val target = directory[HandsFreePhone.ref]?.id ?: return null
            val command = actions.firstOrNull { it.device == target }?.let { HandsFreePhone.action(it.id) } ?: return null
            return HandsFreeSetup(HandsFreeBinding(trigger, command), label)
        }
        if (source.adapter != LegacyDeviceRegistrations.watchAdapter) return null
        return legacyWatchHandsFree(trigger, label)
    }

    private fun legacyHandsFreeAssignments(): Map<String, DeviceAction> {
        val directory = registeredDevices()
        val watch = directory[LegacyDeviceRegistrations.watchRef(savedCasioWatchAddress)] ?: return emptyMap()
        val phone = directory[HandsFreePhone.ref] ?: return emptyMap()
        return listOf(WatchButton.LOWER_LEFT, WatchButton.FIND_PHONE).mapNotNull { button ->
            val trigger = InputEvent.activation(watch.id, ControlId(button.name), 0L).trigger
            if (deviceAssignment(trigger).isNotEmpty()) return@mapNotNull null
            val command = legacyWatchHandsFree(trigger, watch.label)?.binding?.action ?: return@mapNotNull null
            DeviceAssignments.key(trigger) to DeviceAction(phone.id, command.capability.id)
        }.toMap()
    }

    private fun legacyWatchHandsFree(trigger: Trigger, label: String): HandsFreeSetup? {
        // Legacy holds keep their saved value and physical gesture after a profile upgrade.
        val find = when (trigger.control.value) {
            WatchButton.FIND_PHONE.name -> true
            WatchButton.LOWER_LEFT.name -> false
            else -> return null
        }
        val slot = casioHoldSlot(find)
        val shortcut = casioHoldAction(slot).command as? CnctCommand.Shortcut ?: return null
        val command = shortcut.handsFreeAction ?: return null
        val value = casioHoldValue(slot)?.let(command::normalize)
        return HandsFreeSetup(HandsFreeBinding(trigger, command), label, value)
    }

    private fun resetCasioProfileActions() {
        fenceCasioInput(SystemClock.elapsedRealtimeNanos())
        phoneShortcuts.cancel()
        casioFeedback = ""
    }

    internal fun addCasioWatch(address: String) = saveCasioWatch(address, activate = casioWatchAddress == null)

    internal fun selectCasioWatch(address: String) = saveCasioWatch(address, activate = true)

    internal fun setCasioWatchEnabled(enabled: Boolean, address: String? = savedCasioWatchAddress): Boolean {
        val ref = LegacyDeviceRegistrations.watchRef(address) ?: return false
        if (enabled) return selectCasioWatch(ref.localId)
        if (ref.localId != casioWatchAddress) return true
        if (!prepareRemoteChange()) return false
        casioWatchRegistrations.turnOff()
        updateCasioListener()
        return true
    }

    @SuppressLint("MissingPermission")
    private fun saveCasioWatch(address: String, activate: Boolean): Boolean {
        val ref = LegacyDeviceRegistrations.watchRef(address) ?: return false
        val paired = pairedCasioWatches().firstOrNull { LegacyDeviceRegistrations.watchRef(it.address) == ref }
        if (paired == null) {
            remoteFeedback = when {
                checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED ->
                    "Allow Nearby devices access in Android settings, then choose this watch."
                !bluetoothEnabled -> "Turn on Bluetooth, then choose this watch."
                else -> "Pair this watch in Android Bluetooth settings, then choose it again."
            }
            return false
        }
        val changesListener = activate && ref.localId != casioWatchAddress
        if (changesListener && !prepareRemoteChange()) return false
        val label = try { paired.name } catch (_: SecurityException) { null }
        casioWatchRegistrations.remember(ref, label, activate)
        if (changesListener) updateCasioListener()
        return true
    }

    internal fun forgetCasioWatch(ref: DeviceRef): Boolean {
        if (ref.adapter != LegacyDeviceRegistrations.watchAdapter) return false
        val wasActive = ref.localId == casioWatchAddress
        if (wasActive && !prepareRemoteChange()) return false
        casioWatchRegistrations.forget(ref)
        if (wasActive) updateCasioListener()
        return true
    }

    private fun updateCasioListener() {
        resetCasioProfileActions()
        releaseDesktopIfUnused()
        val address = casioWatchAddress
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
        val handsFree = (action.command as? CnctCommand.Shortcut)?.handsFreeAction
        if (handsFree != null && action != casioHoldAction(slot) && !shareRoutinesAcrossRemotes) {
            val trigger = casioHandsFreeTrigger(find = casioHoldSlot(true) == slot)
            val target = registeredDevices()[HandsFreePhone.ref]
            if (trigger != null && target != null && deviceAssignment(trigger).isEmpty() &&
                DeviceAction(target.id, handsFree.capability.id) in
                occupiedDeviceActions(setOf(DeviceAssignments.key(trigger), DeviceAssignments.legacyKey(trigger)))) {
                remoteFeedback = "This action is already assigned to another control."
                return false
            }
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
    private fun prepareRemoteChange(keep: ActionRequest? = null): Boolean {
        if (!cameraOwnership.bridgeActionsAllowed) {
            remoteFeedback = "Close the camera gallery or test before changing the remote."
            return false
        }
        if (insta360.busy || sonyWifi.busy || !dji.discardUnsentRemoteActions() || secondaryCamera?.discardUnsentRemoteActions() == false) {
            remoteFeedback = "Wait for the camera command to finish sending, then try again."
            return false
        }
        val hadRoutine = routineArmed || takeMacros.executing
        phoneShortcuts.cancel()
        rearmRemoteInput(keep)
        if (!inputIdentificationActive) resetInputIdentificationResults()
        if (!hadRoutine) takeMacros.clear()
        clearCombinedFeedback()
        remoteFeedback = ""
        return true
    }
    private fun rearmRemoteInput(keep: ActionRequest? = null) {
        cancelDeviceAssignments("Remote setup changed. Outcome unknown.", keep = keep)
        invalidateHandsFree()
        cutOverRemoteInput(SystemClock.elapsedRealtimeNanos())
    }

    private fun fenceCasioInput(cutoverNanos: Long, keepRideHighlights: Boolean = false) {
        casioAcceptAfter = maxOf(casioAcceptAfter, cutoverNanos)
        if (!keepRideHighlights) casioRideHighlightAcceptAfter = casioAcceptAfter
        casioPhoneActions = null
    }

    private fun cutOverRemoteInput(cutoverNanos: Long, keepCasioRideHighlights: Boolean = false) {
        markGamepadCutover()
        deviceInputs.cutOver(cutoverNanos)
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
            takeMacros.connectionChanged(RoutineCameraLink.PRIMARY.connection)
            scheduleBridgeTick()
        }, onControlLinkClosed = {
            cutOverRemoteInput(SystemClock.elapsedRealtimeNanos(), keepCasioRideHighlights = true)
            // The session reports an in-flight recording result. The step owns its failure policy.
            takeMacros.connectionChanged(RoutineCameraLink.PRIMARY.connection)
        })
        coordinator = BridgeCoordinator(dji.session,::log) { cameraOwnership.bridgeActionsAllowed }
        loadRemoteProfileSettings()
        coordinator.cameraDestination = { activeCameraDestination() }
        coordinator.sonyCameraDestination = ::gripCameraLabel
        coordinator.registeredSonyOutput = { key ->
            val outcome = acceptDeviceInput(sonyInput(key)) { activation, assigned ->
                runDeviceAssignment(activation, assigned, DeviceActionOrigin(ShutterInput.SONY)) { results -> remoteFeedback = results }
            }
            if (outcome == InputOutcome.NO_ASSIGNMENT) assignmentRuns.remove(ShutterInput.SONY)
            outcome != InputOutcome.NO_ASSIGNMENT
        }
        coordinator.sonyCameraOutput = { key, action, modeAware ->
            dispatchGripCamera(key, action, modeAware, gripCameraTarget(key))
        }
        coordinator.mediaOutput = { key, action ->
            remoteFeedback = timedBleMedia(sonyInput(key), ShutterInput.SONY, MediaEndpointKind.PHONE, action).detail
            log(remoteFeedback)
        }
        coordinator.desktopOutput = { key, action ->
            remoteFeedback = timedBleMedia(sonyInput(key), ShutterInput.SONY, MediaEndpointKind.COMPUTER, action).detail
            if (remoteFeedback.isNotBlank()) log(remoteFeedback)
        }
        coordinator.sonyShutterBlock = { shutterBlock(ShutterInput.SONY) }
        coordinator.reportBlockedOutput = { remoteFeedback = it; log(it) }
        coordinator.rockerBlock = { mode ->
            if (mode == RockerMode.FOCUS && rockerPlaybackOwner(mode, rockerRoute(mode), rockerPlayer(mode)) != null) {
                "This playback output is reserved for the Zoom rocker."
            } else null
        }
        coordinator.combinedOutput = { dispatchCombined(sonyInput(SonyKey.MOVIE), ShutterInput.SONY) }
        coordinator.playbackDestination = ::gripPlaybackDestination
        coordinator.combinedPreview = { combinedDestination(ShutterInput.SONY) }
        coordinator.rideMarkerKey = { sonyRideMarkerKey }
        coordinator.sessionOutput = { key, action ->
            val revision = gamepadRevision
            runRideHighlight(sonyInput(key), action, ShutterInput.SONY, { gamepadRevision == revision }) { result ->
                remoteFeedback = result
                log("Sony · $result")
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
            remoteFeedback = timedBleMedia(sonyInput(key), ShutterInput.SONY, MediaEndpointKind.PHONE, action, phonePlayer = rockerPlayer(mode)).detail
            log(remoteFeedback)
        }
        coordinator.rockerCameraOutput = { key, action ->
            dispatchGripCamera(key, action, modeAware = false, target = null)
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

    private fun sonyInput(key: SonyKey, receivedAtNanos: Long = sonyInputReceivedAt): InputEvent {
        val grip = registeredDevices()[LegacyDeviceRegistrations.gripRef(sony.savedPeerAddress)]?.id
            ?: LegacyDeviceRegistrations.legacyGrip
        return InputEvent.activation(grip, ControlId(key.name), receivedAtNanos)
    }

    private fun sendRegisteredMedia(
        input: InputEvent,
        kind: MediaEndpointKind,
        mapping: MediaMappingAction,
        shutterInput: ShutterInput? = null,
        phonePlayer: String? = null,
        preparedPhone: (() -> TargetDelivery)? = null,
    ): TargetDelivery {
        val devices = registeredDevices()
        val action = MediaAssignmentRouting.savedAction(devices, kind, mapping, MediaAssignmentRouting.computerRef(desktopAddress))
        val origin = DeviceActionOrigin(shutterInput,
            preparedMedia = preparedPhone?.let { PreparedMediaAction(action, it) }, phonePlayer = phonePlayer)
        val unavailable = if (kind == MediaEndpointKind.COMPUTER) desktopTargetLabel else "Phone media"
        return sendImmediateAction(devices, input, action, origin, unavailable)
    }

    private fun sendImmediateAction(
        devices: DeviceDirectory, input: InputEvent, action: DeviceAction, origin: DeviceActionOrigin,
        unavailableLabel: String? = null,
    ): TargetDelivery {
        val run = ++assignmentRun
        val labels = unavailableLabel?.let { mapOf(action to it) }.orEmpty()
        var delivery = TargetDelivery(TargetDelivery.State.WAITING, "Waiting for output.")
        executeAssignedOutputs(run, devices, input, listOf(action), origin, labels) { update ->
            delivery = update.receipt.toTargetDelivery()
            if (assignmentRun == run) deviceAssignmentFeedback =
                assignmentOutputResult(devices, action, update.receipt, unavailableLabel)
        }
        return delivery
    }

    private fun timedBleMedia(
        input: InputEvent,
        source: ShutterInput,
        kind: MediaEndpointKind,
        action: MediaMappingAction,
        phonePlayer: String? = null,
        preparedPhone: (() -> TargetDelivery)? = null,
    ): TargetDelivery {
        val delivery = sendRegisteredMedia(input, kind, action, source, phonePlayer, preparedPhone)
        val label = if (source == ShutterInput.CASIO) "Casio" else "Sony"
        val output = if (kind == MediaEndpointKind.PHONE) "phone" else "desktop"
        recordBleMediaTiming(label, output, input.receivedAtNanos, action, delivery)
        confirmMappingDelivery(delivery)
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
            val input = sonyInput(event.key, receivedAtNanos).takeUnless { it.trigger.device == LegacyDeviceRegistrations.legacyGrip }
            val control = IdentifiedControl.Grip(event.key).takeIf { event.edge == Edge.PRESS }
            val observation = InputObservation("Sony grip · ${event.key.label()} · ${event.edge.name.lowercase()}", control)
            if (!acceptDeviceInput(input, observation, dispatch = null).observed) return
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
            coordinator.accept(event)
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
        val ready = takeMacros.observeRecording(link) {
            confirmedRecordingState(if (link == RoutineCameraLink.PRIMARY) dji else secondaryCamera)
        }
        if (ready) {
            activateArmedRoutineWake()
            // Leave the camera callback before any step can issue the next command.
            scheduleBridgeTick()
        }
    }

    internal fun routineSupportsRecordingTrigger(take: RoutineRef): Boolean {
        val target = takeMacroSettings(take).cameraTarget
        return target?.let { !it.isInsta360Target() && !it.startsWith(SONY_CAMERA_PREFIX) } ?: true
    }

    internal fun routineRecordingTriggerReady(take: RoutineRef): Boolean =
        routineSupportsRecordingTrigger(take) &&
            confirmedRecordingState(routineDjiLink(takeMacroSettings(take).cameraTarget)) != Recording.UNKNOWN

    internal fun runTakeMacroFromUi(
        take: RoutineRef,
        delayMs: Long = 0,
        description: String = "",
        recordingTarget: Recording? = null,
        keepAwakeForCountdown: Boolean = false,
        wakeAtScheduledTime: Boolean = false,
    ) {
        remoteFeedback = when {
            !cameraOwnership.bridgeActionsAllowed -> "Close the current camera test before running a routine."
            !active && (delayMs > 0 || recordingTarget != null) -> "Start the bridge to arm this routine."
            !active && !shortcutActivityVisible -> "Open OpenBridge to run this routine."
            recordingTarget != null && !routineSupportsRecordingTrigger(take) ->
                "Recording-event triggers require a DJI camera with current recording status."
            recordingTarget != null -> {
                val target = takeMacroSettings(take).cameraTarget
                val client = routineDjiLink(target)
                val current = confirmedRecordingState(client)
                val link = if (client === dji) RoutineCameraLink.PRIMARY else RoutineCameraLink.SECONDARY
                if (current == Recording.UNKNOWN) "${routineCameraLabel(target)} · wait for normal Video status."
                else {
                    val start = RoutineStart(RoutineStartControl.CAMERA_RECORDING, delayMs = 15 * 60_000L,
                        description = description, recordingChange = RecordingRoutineStart(link, recordingTarget, current))
                    dispatchRoutine(take, DeviceActionOrigin(null, routineStart = start)).orEmpty()
                }
            }
            else -> {
                val control = if (delayMs > 0) RoutineStartControl.SCHEDULE else RoutineStartControl.RUN_NOW
                val start = RoutineStart(control, delayMs, description, keepAwakeForCountdown = keepAwakeForCountdown,
                    wakeAtScheduledTime = wakeAtScheduledTime)
                dispatchRoutine(take, DeviceActionOrigin(null, routineStart = start)).orEmpty()
            }
        }
    }

    private fun routinePhoneTarget(settings: TakeMacroSettings): String? =
        if (settings.phoneAction == MediaMappingAction.LIKE_TRACK) SPOTIFY_PACKAGE
        else settings.phonePlayer.takeIf { settings.usesSelectedPhonePlayer } ?: mediaTarget

    private fun prepareRoutinePlayback(
        take: RoutineRef,
        settings: TakeMacroSettings,
        directory: DeviceDirectory,
        configuredSession: MediaSession.Token? = if (settings.usesSelectedPhonePlayer)
            mediaOutput.routineTargetSession(routinePhoneTarget(settings)) else null,
    ): PreparedRoutinePlayback {
        val configured = settings.phoneAction.takeUnless { it == MediaMappingAction.UNASSIGNED }?.let { media ->
            mediaOutput.prepareRoutineAction(routinePhoneTarget(settings), media, configuredSession)
        }
        val phone = directory[MediaAssignmentRouting.phone.ref]?.id
        val steps = settings.deviceSteps.mapNotNull { step ->
            val action = step.action?.takeIf { it.device == phone } ?: return@mapNotNull null
            val media = MediaAssignmentRouting.mapping(action.id) ?: return@mapNotNull null
            action to prepareAssignedRoutinePlayback(media)
        }.toMap()
        return PreparedRoutinePlayback(take.id, configured, steps)
    }

    private fun prepareAssignedRoutinePlayback(media: MediaMappingAction): () -> TargetDelivery {
        val player = if (media == MediaMappingAction.LIKE_TRACK) SPOTIFY_PACKAGE else mediaTarget
        return mediaOutput.prepareRoutineAction(player, media)
    }

    internal fun prepareRideStartRoutine(take: RoutineRef): (String) -> String? {
        val revision = gamepadRevision
        val profile = activeRemoteProfile.id
        val startedAt = SystemClock.elapsedRealtimeNanos()
        val settings = takeMacroSettings(take)
        val needsPlayer = settings.usesSelectedPhonePlayer
        val target = routinePhoneTarget(settings)
        val player = if (needsPlayer) mediaOutput.routineTargetSession(target) else null
        val playback = prepareRoutinePlayback(take, settings, registeredDevices(), player)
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
                else -> {
                    val start = RoutineStart(RoutineStartControl.RIDE_START, playback = playback)
                    dispatchRoutine(take, DeviceActionOrigin(null, routineStart = start), receivedAtNanos = startedAt)
                }
            }
            reason?.let {
                "${routineName(take)} · Missed ride start · $it".also { feedback ->
                    remoteFeedback = feedback
                    log(feedback)
                }
            }
        }
    }

    private fun runRideHighlight(
        input: InputEvent, action: SessionAction, source: ShutterInput?, isCurrent: () -> Boolean, show: (String) -> Unit,
    ) {
        val directory = registeredDevices()
        val ride = directory[RideHighlightDevice.ref]
        if (ride == null) {
            show("Ride highlight unavailable.")
            return
        }
        val marker = RideSessionService.prepare(action, input.receivedAtNanos.takeIf { it > 0 })
        val origin = DeviceActionOrigin(source, configuration = ActionConfiguration.RideMarker(marker))
        runDeviceAssignment(input, listOf(DeviceAction(ride.id, RideHighlightDevice.addHighlight.id)), origin,
            isCurrent = isCurrent, devices = directory, show = show)
    }

    private fun runMappedRoutine(
        event: InputEvent, routine: RoutineRef, shutterInput: ShutterInput?, playback: PreparedRoutinePlayback? = null,
    ): String? = dispatchRoutine(routine, DeviceActionOrigin(shutterInput,
        routineStart = RoutineStart(confirmMapping = true, playback = playback)), input = event)

    private fun dispatchRoutine(
        routine: RoutineRef,
        origin: DeviceActionOrigin,
        input: InputEvent? = null,
        receivedAtNanos: Long = SystemClock.elapsedRealtimeNanos(),
    ): String? {
        val devices = registeredDevices()
        val output = devices[RoutineAssignmentRouting.ref] ?: return "Choose a saved routine."
        val trigger = input ?: RoutineAssignmentRouting.startInput(output.id,
            checkNotNull(origin.routineStart?.control), receivedAtNanos)
        val action = DeviceAction(output.id, RoutineAssignmentRouting.actionId(routine.id))
        val run = ++assignmentRun
        var immediate: ActionReceipt? = null
        executeAssignedOutputs(run, devices, trigger, listOf(action), origin) { update ->
            immediate = update.receipt
            if (assignmentRun == run) deviceAssignmentFeedback = assignmentOutputResult(devices, action, update.receipt, null)
            if (origin.routineStart?.confirmMapping == true && update.receipt.accepted) playMappingSound()
        }
        return immediate?.takeUnless(ActionReceipt::accepted)?.detail
    }

    private fun runTakeMacro(
        take: RoutineRef, event: InputEvent, origin: DeviceActionOrigin, request: ActionRequest, onFinished: (ActionReceipt) -> Unit,
    ): String? {
        if (!cameraOwnership.bridgeActionsAllowed) return "Close the current camera test before running a routine."
        val start = origin.routineStart ?: RoutineStart()
        val delayMs = start.delayMs
        val recordingChange = start.recordingChange
        if (!active && (delayMs > 0 || recordingChange != null)) return "Start the bridge to arm this routine."
        val receivedAtNanos = event.receivedAtNanos.takeIf {
            it > 0 && (start.control == null || start.control == RoutineStartControl.RIDE_START)
        }
        val rideHighlightAtNanos = receivedAtNanos.takeIf { start.control == null }
        val shutterInput = origin.input
        val gamepad = shutterInput == ShutterInput.GAMEPAD
        val playback = start.playback?.takeIf { it.routineId == take.id }
        val preparedPhone = playback?.configured ?: if (shutterInput == ShutterInput.CASIO) ::watchPlaybackChanged else null
        val settings = takeMacroSettings(take)
        if (settings.deviceSteps.any { it.action == null }) return "Reassign the device actions in this routine before running it."
        val directory by lazy(::registeredDevices)
        val cameraChecks = if (settings.condition == RoutineCondition.CAMERA_READY) {
            settings.deviceSteps.mapNotNull { step ->
                val action = checkNotNull(step.action)
                if (!action.id.value.startsWith("camera.")) return@mapNotNull null
                val readiness = deviceAdapters.readiness(directory, action, receivedAtNanos)
                    ?: if (directory.find(action.device) == null) {
                        ActionReadiness(null) { "Add the assigned camera again in Devices." }
                    } else null
                readiness?.let { action to it }
            }.toMap()
        } else emptyMap()
        val checkSelectedCamera = settings.condition == RoutineCondition.CAMERA_READY &&
            (settings.cameraEnabled || settings.cameraTarget != null || cameraChecks.isEmpty())
        val cameraClient = routineDjiLink(settings.cameraTarget)
        val usesSelectedCamera = settings.cameraEnabled || checkSelectedCamera
        val instaTarget = settings.cameraTarget?.takeIf { usesSelectedCamera && it.isInsta360Target() }
        val instaOpenedAt = instaTarget?.takeIf { it == insta360.key }?.let { insta360.readyAtNanos }
        fun instaUnavailable(): String? = when {
            instaTarget == null -> null
            localNetworkPermissionRequired -> LocalNetworkAccess.CAMERA_CONTROL_REQUIRED
            instaOpenedAt == null || insta360.key != instaTarget -> "Reconnect the assigned Insta360 X4."
            insta360.readyAtNanos != instaOpenedAt -> "X4 connection changed. Trigger the routine again."
            else -> null
        }
        val sonyTarget = settings.cameraTarget?.takeIf { usesSelectedCamera && it.startsWith(SONY_CAMERA_PREFIX) }
        val sonyCapture = settings.sonyCapture().takeIf { sonyTarget != null && settings.cameraEnabled }
        val sonyOpenedAt = sonyTarget?.takeIf { sonyWifi.cameraKey == it }?.let { sonyWifi.controlsReadyAtNanos }
        if (sonyOpenedAt != null && receivedAtNanos != null && receivedAtNanos <= sonyOpenedAt)
            return "Sony camera connection changed. Trigger the routine again."
        fun sonyUnavailable(): String? = when {
            sonyTarget == null -> null
            localNetworkPermissionRequired -> LocalNetworkAccess.CAMERA_CONTROL_REQUIRED
            settings.cameraEnabled && sonyCapture == null -> "Choose photo, start recording, or stop recording for the Sony camera."
            sonyWifi.cameraKey != sonyTarget || sonyOpenedAt == null -> "Reconnect the assigned Sony camera."
            sonyWifi.controlsReadyAtNanos != sonyOpenedAt -> "Sony camera connection changed. Trigger the routine again."
            sonyCapture != null && !sonyWifi.supports(sonyCapture) -> "The Sony camera does not report ${sonyCapture.label} right now."
            else -> null
        }
        if (settings.cameraEnabled && profilePrefs.contains("take_${take.id}_x4_preset")) {
            if (settings.x4Preset == null) return "Edit the invalid X4 shooting preset before running this routine."
            if (instaTarget == null) return "Reassign the X4 camera for this shooting preset."
        }
        if (instaTarget != null && receivedAtNanos != null && receivedAtNanos <= insta360.readyAtNanos)
            return "Camera connection changed. Trigger the routine again."
        if (usesSelectedCamera && receivedAtNanos != null && cameraClient != null &&
            receivedAtNanos <= cameraClient.controlLinkOpenedAtNanos)
            return "Camera connection changed. Trigger the routine again."
        val cameraSession = cameraClient?.session
        val cameraOpenedAt = cameraClient?.controlLinkOpenedAtNanos
        val phoneTarget = routinePhoneTarget(settings)
        fun conditionProblem(): String? {
            val required = "${routineName(take)} skipped · ${settings.condition.label} required."
            return when (settings.condition) {
                RoutineCondition.ALWAYS -> null
                RoutineCondition.CAMERA_READY -> {
                    cameraChecks.values.firstNotNullOfOrNull { it.unavailable() }?.let { return it }
                    when {
                        !checkSelectedCamera -> null
                        instaTarget != null -> instaUnavailable()
                        sonyTarget != null -> sonyUnavailable()
                        cameraClient == null || !djiCameraReady(cameraClient) -> required
                        else -> null
                    }
                }
                RoutineCondition.PLAYER_ACTIVE -> required.takeIf { phoneTarget !in mediaTargets() }
                RoutineCondition.RIDE_ACTIVE -> required.takeIf { RideSessionService.state.value?.rideId == null }
            }
        }
        conditionProblem()?.let { return it }
        if (!settings.hasActions) return "Add an action to this routine."
        if (instaOpenedAt != null) rememberLinkedCamera(WifiCameraKind.INSTA360, instaTarget)
        if (sonyOpenedAt != null) rememberLinkedCamera(WifiCameraKind.SONY, sonyTarget)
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
            val needsCamera = usesSelectedCamera || recordingChange != null
            val microphoneRefs = settings.deviceSteps.mapNotNull { step -> step.action?.device?.let(directory::ref) }
                .filter { it.adapter == SavedOutputDevices.microphoneAdapter }
            val needsMicrophone = settings.micPreset != RoutineMicPreset.NONE || microphoneRefs.isNotEmpty()
            val selectedMicrophone = mic?.identity?.let(SavedOutputDevices::receiverRef)
            val assignedComputers = settings.deviceSteps.mapNotNull { step ->
                step.action?.device?.let(directory::ref)?.takeIf { it.adapter == MediaEndpointKind.COMPUTER.adapter }?.localId
            }.toSet()
            fun unavailable(): String? {
                if (!active || !cameraOwnership.bridgeActionsAllowed) return "The bridge is unavailable."
                if (activeRemoteProfile.id != profile) return "The remote profile changed."
                if (needsCamera) (instaUnavailable() ?: sonyUnavailable())?.let { return it }
                conditionProblem()?.let { return it }
                return when {
                    needsCamera && instaTarget == null && sonyTarget == null && (cameraSession?.auth != DjiSession.Auth.AUTHORIZED ||
                        !cameraSession.hasFreshStatus || cameraSession.trafficSuspended ||
                        cameraClient?.controlLinkOpenedAtNanos != cameraOpenedAt) -> "${routineCameraLabel(settings.cameraTarget)} · unavailable."
                    ride != null && RideSessionService.state.value?.rideId != ride ->
                        "The original ride is no longer active."
                    needsPlayer && phoneTarget == PHONE_PLAYER_REASSIGN -> "Reassign the routine’s phone media app."
                    needsPlayer && (player == null || player != mediaOutput.routineTargetSession(phoneTarget)) ->
                        "The selected player session is unavailable."
                    needsDesktop && desktopProfileNeedsAdding -> "Add the routine’s computer again in Devices before arming."
                    (needsDesktop && !desktop.readyForRoutine(computerAddress)) ||
                        assignedComputers.any { !desktop.readyForRoutine(it) } -> "Connect the selected computer before arming."
                    settings.usesObs && settings.obsNeedsAssignment -> "Reassign the OBS connection in this routine."
                    settings.usesObs && (obsAddress == null || localNetworkPermissionRequired) -> "OBS is unavailable."
                    settings.micPreset != RoutineMicPreset.NONE && micNeedsReassignment(settings, mic) ->
                        "Reassign the USB microphone in this routine."
                    needsMicrophone && (mic == null || mic !== routineMic || micUsb?.available(mic.device) != true ||
                        microphoneRefs.any { it != selectedMicrophone }) ->
                        "Read the assigned USB receiver in Devices before arming this routine."
                    else -> null
                }
            }
            unavailable()?.let { return it }
            val dependencies = buildMap<RoutineConnectionId, () -> String?> {
                if (needsCamera) {
                    when {
                        instaTarget != null -> put(RoutineCameraLink.X4_WIFI.connection, ::instaUnavailable)
                        sonyTarget != null -> put(RoutineCameraLink.SONY_WIFI.connection, ::sonyUnavailable)
                        else -> {
                            val link = if (cameraClient === dji) RoutineCameraLink.PRIMARY else RoutineCameraLink.SECONDARY
                            put(link.connection) { "Camera connection changed. Arm the routine again." }
                        }
                    }
                }
                for (check in cameraChecks.values) {
                    val link = check.connection ?: continue
                    val previous = get(link)
                    put(link) { previous?.invoke() ?: check.unavailable() }
                }
                if (needsMicrophone) put(routineMicConnection) {
                    "USB microphone connection changed. Read the receiver again before arming."
                }
                if (needsDesktop || assignedComputers.isNotEmpty()) put(routineDesktopConnection) {
                    "Computer connection changed. Arm the routine again."
                }
                if (ride != null) put(routineRideConnection) {
                    "The original ride is no longer active. Arm the routine again."
                        .takeIf { RideSessionService.state.value?.rideId != ride }
                }
            }
            RoutineRunner.Trigger(SystemClock.elapsedRealtime() + delayMs, start.description, recordingChange,
                dependencies = dependencies, unavailable = ::unavailable)
        } else null
        val configuredOutputs by lazy {
            ConfiguredRoutineActions.resolve(
                settings, directory,
                computer = MediaAssignmentRouting.computerRef(computerAddress),
                obs = obsAddress?.let(SavedOutputDevices::obsRef),
                microphone = mic?.identity?.let(SavedOutputDevices::receiverRef),
            )
        }

        fun configuredActionStep(
            kind: RoutineStepKind,
            policy: RoutineStepPolicy,
            missing: String,
            title: String = kind.label,
            preparedMedia: (() -> TargetDelivery)? = null,
            unavailable: () -> String? = { null },
            onFailure: () -> Unit = {},
            preparedCamera: PreparedRoutineCamera? = null,
            configuration: ActionConfiguration? = null,
            interruptOn: Map<RoutineConnectionId, String> = emptyMap(),
        ): RoutineRunner.Step {
            val action = if (kind == RoutineStepKind.CAMERA) preparedCamera?.binding?.action else configuredOutputs[kind]
            if (action == null) return RoutineRunner.Step(title, policy) { _, finish ->
                onFailure()
                finish(ActionReceipt.failed(missing))
            }
            val origin = DeviceActionOrigin(shutterInput, fromRoutine = true,
                preparedMedia = preparedMedia?.let { PreparedMediaAction(action, it) },
                preparedCamera = preparedCamera, configuration = configuration)
            return routineDeviceStep(action, title, policy, SystemClock::elapsedRealtime, interruptOn, unavailable,
                onResult = { if (it.status == ActionStatus.FAILED) onFailure() }) { execution ->
                dispatchDeviceActions(registeredDevices(), event, listOf(action), origin, execution)
            }
        }

        val camera = if (settings.cameraEnabled) {
            val ref = when {
                instaTarget != null -> WifiCameraKind.INSTA360.ref(instaTarget)
                sonyTarget != null -> WifiCameraKind.SONY.ref(sonyTarget)
                else -> LegacyDeviceRegistrations.djiRef(cameraClient?.controlCamera?.address)
            }
            val openedAt = when {
                instaTarget != null -> instaOpenedAt
                sonyTarget != null -> sonyOpenedAt
                else -> cameraOpenedAt
            }
            val binding = if (ref != null && openedAt != null) {
                ConfiguredCameraAction.resolve(settings, directory, ref, openedAt)
            } else null
            val prepared = binding?.let {
                when {
                    instaTarget != null -> PreparedRoutineCamera.Wifi(it, settings.x4Preset)
                    sonyTarget != null -> PreparedRoutineCamera.Wifi(it)
                    cameraClient != null && cameraSession != null -> {
                        val send = when (settings.shootingMode) {
                            ShootingMode.PHOTO -> cameraSession.prepareRoutineMode(photo = true)
                            ShootingMode.VIDEO -> cameraSession.prepareRoutineMode(photo = false)
                            null -> if (settings.cameraPhoto) cameraSession.prepareRoutinePhoto()
                                else cameraSession.prepareRoutineRecording(settings.recording)
                        }
                        PreparedRoutineCamera.Dji(it, cameraClient, gamepad, send)
                    }
                    else -> null
                }
            }
            val title = when {
                instaTarget != null -> "Insta360 X4"
                sonyTarget != null -> "Sony Wi-Fi camera"
                else -> "Camera"
            }
            fun unavailable() = shutterInput?.takeIf { settings.cameraPhoto }?.let(::shutterBlock)
                ?: instaUnavailable() ?: sonyUnavailable()
            val missing = unavailable() ?: if (ref == null || openedAt == null) routineCameraLabel(settings.cameraTarget)
                else "This camera does not offer the saved routine action."
            configuredActionStep(RoutineStepKind.CAMERA, settings.camera, missing,
                title = title, unavailable = ::unavailable, preparedCamera = prepared)
        } else null
        val phone = if (settings.phoneAction != MediaMappingAction.UNASSIGNED) {
            val send = if (phoneTarget == PHONE_PLAYER_REASSIGN) {
                { TargetDelivery.failed("Reassign the routine’s phone media app.") }
            } else preparedPhone ?: mediaOutput.prepareRoutineAction(phoneTarget, settings.phoneAction, player)
            configuredActionStep(RoutineStepKind.PHONE, settings.phone,
                "This media action is unavailable.", preparedMedia = send)
        } else null
        val computer = if (needsDesktop) {
            val missing = if (desktopProfileNeedsAdding) "Add the routine’s computer again in Devices."
                else "Connect the selected computer in Devices → Outputs."
            configuredActionStep(RoutineStepKind.DESKTOP, settings.desktop, missing,
                preparedMedia = desktop.prepareRoutineAction(computerAddress, settings.desktopAction))
        } else null
        val obs = if (settings.obsRecording) {
            val missing = when {
                settings.obsNeedsAssignment -> "Reassign the OBS connection in this routine."
                localNetworkPermissionRequired -> "Allow Local network access under Devices → Outputs → OBS Studio."
                else -> "Configure OBS Studio under Devices → Outputs."
            }
            configuredActionStep(RoutineStepKind.OBS, settings.obs, missing)
        } else null
        val ride = if (settings.rideHighlight) {
            val marker = RideSessionService.prepare(SessionAction.ADD_HIGHLIGHT, rideHighlightAtNanos)
            configuredActionStep(RoutineStepKind.RIDE, settings.ride, "Ride highlight unavailable.",
                configuration = ActionConfiguration.RideMarker(marker))
        } else null
        val microphone = if (settings.micPreset != RoutineMicPreset.NONE) {
            val missing = if (micNeedsReassignment(settings, mic)) "Reassign the USB microphone in this routine."
                else "Read the assigned USB receiver in Devices before sending this action."
            configuredActionStep(RoutineStepKind.MIC, settings.mic, missing, interruptOn = microphoneInterruptions, unavailable = {
                if (mic !== routineMic) "USB microphone connection changed. Read the receiver and run the routine again."
                else null
            })
        } else null
        val tasker = if (settings.taskerEnabled) {
            RoutineRunner.Step("Tasker", settings.tasker) { _, finish ->
                finish(taskerOutput.send(settings.taskerTask).toActionReceipt())
            }
        } else null
        val wake = if (settings.wakeEnabled) {
            val missing = if (settings.waitForObs && settings.obsNeedsAssignment) "Reassign the OBS connection in this routine."
                else "Configure the wake target in the routine."
            val configuration = settings.wakeTarget?.let {
                ActionConfiguration.WakeComputer(it, settings.waitForObs, obsAddress?.let(SavedOutputDevices::obsRef))
            }
            configuredActionStep(RoutineStepKind.WAKE, settings.wake, missing, configuration = configuration)
        } else null
        val phoneControl = settings.phoneControl?.let { command ->
            fun signalFailure() { if (start.confirmMapping) vibrateMapping(false) }
            val missing = when (command) {
                PhoneControl.FLASHLIGHT_ON, PhoneControl.FLASHLIGHT_OFF -> "No rear flashlight is available on this phone."
                else -> command.shortcut?.missingValue ?: "Phone action unavailable."
            }
            val configuration = command.shortcut?.let { shortcut ->
                settings.phoneShortcutValue?.let { ActionConfiguration.LaunchShortcut(shortcut, it) }
            }
            configuredActionStep(RoutineStepKind.PHONE_CONTROL, settings.phoneControlPolicy, missing,
                title = phoneControlLabel(settings), onFailure = ::signalFailure, configuration = configuration)
        }
        val configured = mapOf(
            RoutineStepKind.CAMERA to camera, RoutineStepKind.PHONE to phone, RoutineStepKind.DESKTOP to computer,
            RoutineStepKind.OBS to obs, RoutineStepKind.RIDE to ride, RoutineStepKind.MIC to microphone,
            RoutineStepKind.TASKER to tasker, RoutineStepKind.WAKE to wake, RoutineStepKind.PHONE_CONTROL to phoneControl,
        )
        val planned = settings.steps()
        val steps = planned.mapNotNull { step ->
            when (step) {
                is RoutineStep.BuiltIn -> configured[RoutineStepKind.valueOf(step.slot)]
                is RoutineStep.DeviceAction -> prepareRoutineDeviceStep(directory, step, event, shutterInput, playback,
                    cameraChecks[step.action])
            }
        }
        val started = takeMacros.start(routineName(take), steps, trigger, request, onFinished)
        if (!started) return "A routine is already running."
        if (trigger != null) {
            // A timed lease also covers a missed callback or a stalled step.
            val wakeBudget = steps.sumOf { (it.policy.timeoutSeconds + 1) * 1_000L } + 5_000L
            if (start.wakeAtScheduledTime) {
                if (!routineAlarm.schedule(trigger.deadlineMs)) {
                    val reason = "Allow Alarms & reminders or arm while awake."
                    takeMacros.cancel(reason, owner = request)
                    return reason
                }
                armedRoutineWake = ArmedRoutineWake("OpenBridge:ScheduledRoutine", wakeBudget)
            } else if (recordingChange != null) {
                armedRoutineWake = ArmedRoutineWake("OpenBridge:CameraEventRoutine", wakeBudget)
            } else if (start.keepAwakeForCountdown && delayMs in 1..60_000L) {
                holdRoutineWakeLock("OpenBridge:RoutineCountdown", delayMs + wakeBudget)
            }
        }
        scheduleBridgeTick()
        remoteFeedback = ""
        return null
    }

    private fun prepareRoutineDeviceStep(
        directory: DeviceDirectory, step: RoutineStep.DeviceAction, input: InputEvent, shutterInput: ShutterInput?,
        playback: PreparedRoutinePlayback?, cameraReadiness: ActionReadiness?,
    ): RoutineRunner.Step {
        val action = checkNotNull(step.action)
        val device = directory.find(action.device)
        val isMicrophone = device?.adapter == SavedOutputDevices.microphoneAdapter
        val selectedMicrophone = routineMic.takeIf { isMicrophone }
        val media = MediaAssignmentRouting.mapping(action.id)
        val prepared = when {
            media == null -> null
            device?.adapter == MediaEndpointKind.PHONE.adapter -> {
                playback?.steps?.get(action) ?: if (shutterInput == ShutterInput.CASIO) ::watchPlaybackChanged
                else prepareAssignedRoutinePlayback(media)
            }
            device?.adapter == MediaEndpointKind.COMPUTER.adapter ->
                desktop.prepareRoutineAction(directory.ref(action.device)?.localId, media)
            else -> null
        }
        val origin = DeviceActionOrigin(shutterInput, fromRoutine = true,
            preparedMedia = prepared?.let { PreparedMediaAction(action, it) })
        val interruptions = if (isMicrophone) microphoneInterruptions else cameraReadiness?.connection?.let {
            mapOf(it to "Camera connection ended. Outcome unknown.")
        }.orEmpty()
        return routineDeviceStep(action, DeviceAssignments.actionLabel(directory, action), step.policy,
            SystemClock::elapsedRealtime, interruptOn = interruptions, unavailable = {
                if (isMicrophone && selectedMicrophone !== routineMic) {
                    "USB microphone connection changed. Read the receiver and run the routine again."
                } else cameraReadiness?.unavailable?.invoke()
            }) { execution ->
            dispatchDeviceActions(registeredDevices(), input, listOf(action), origin, execution)
        }
    }

    private fun sendWakeAction(
        configuration: ActionConfiguration.WakeComputer,
        request: ActionRequest,
        finish: (TargetDelivery) -> Unit,
    ) {
        if (localNetworkPermissionRequired) {
            finish(TargetDelivery.failed("Allow Local network access in the routine’s Wake computer step."))
            return
        }
        val credentials = if (configuration.waitForObs) runCatching { obsSettings.credentials() }.getOrNull() else null
        if (configuration.waitForObs && credentials == null) {
            finish(TargetDelivery.failed("Configure the OBS connection before waiting for OBS."))
            return
        }
        if (credentials != null && SavedOutputDevices.obsRef(credentials.address) != configuration.obs) {
            finish(TargetDelivery.failed("The OBS connection changed. Run the routine again."))
            return
        }
        val obsProbe = credentials?.let { newObsOutput() }
        val canceled = AtomicBoolean()
        var readinessRetry: Runnable? = null
        request.onCancel {
            canceled.set(true)
            readinessRetry?.let(handler::removeCallbacks)
            obsProbe?.cancel()
        }

        val deadline = request.deadlineMs
        fun verifyObs(credentials: ObsCredentials, probe: ObsOutput) {
            readinessRetry = null
            if (canceled.get()) return
            val now = SystemClock.elapsedRealtime()
            if (now >= deadline - 500) {
                finish(TargetDelivery(TargetDelivery.State.UNKNOWN, "Wake sent. OBS did not respond."))
                return
            }
            probe.execute(credentials, ObsAction.Readiness, minOf(now + 1_500, deadline - 500)) { result ->
                when (result.state) {
                    TargetDelivery.State.ACKNOWLEDGED -> finish(TargetDelivery(result.state, "Wake sent. OBS ready."))
                    TargetDelivery.State.FAILED -> finish(TargetDelivery.failed("Wake sent. ${result.detail}"))
                    else -> {
                        val retry = Runnable { verifyObs(credentials, probe) }
                        readinessRetry = retry
                        handler.postDelayed(retry, minOf(500L,
                            (deadline - 500 - SystemClock.elapsedRealtime()).coerceAtLeast(0)))
                    }
                }
            }
        }

        wakeWorker.execute {
            if (canceled.get() || SystemClock.elapsedRealtime() >= deadline) return@execute
            val sent = runCatching { configuration.target.send() }.isSuccess
            handler.post {
                if (!canceled.get()) {
                    when {
                        !sent -> finish(TargetDelivery.failed("Couldn’t send the wake packet. Check Wi-Fi and Local network access."))
                        credentials != null && obsProbe != null -> verifyObs(credentials, obsProbe)
                        else -> finish(TargetDelivery.sent("Wake packet sent."))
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

    private fun dispatchCombined(input: InputEvent, shutterInput: ShutterInput, preparedPhone: (() -> TargetDelivery)? = null) {
        val devices = registeredDevices()
        val settings = combinedActions
        val assignment = CombinedAssignment(settings, devices,
            primaryCamera = LegacyDeviceRegistrations.djiRef(dji.controlCamera?.address),
            computer = MediaAssignmentRouting.computerRef(desktopAddress))
        val phone = assignment.outputs[CombinedAssignment.Output.PHONE]
        val computer = assignment.outputs[CombinedAssignment.Output.COMPUTER]
        val watchReceipt = casioReceipt.takeIf { shutterInput == ShutterInput.CASIO }
        val run = ++assignmentRun
        combinedRun = run
        combinedFeedback = assignment.summary(emptyList())
        deviceAssignmentFeedback = combinedFeedback
        remoteFeedback = ""
        val origin = DeviceActionOrigin(shutterInput, preparedMedia = preparedPhone?.let { send ->
            phone?.let { PreparedMediaAction(it, send) }
        })
        executeAssignedOutputs(run, devices, input, assignment.outputs.values.toList(), origin,
            unavailableLabels = assignment.outputs.entries.associate { (output, action) -> action to output.label }) { update ->
            val source = if (watchReceipt == null) "Sony" else "Casio"
            when (update.action) {
                phone -> recordBleMediaTiming(source, "phone", input.receivedAtNanos, settings.android, update.receipt.toTargetDelivery())
                computer -> recordBleMediaTiming(source, "desktop", input.receivedAtNanos, settings.desktop, update.receipt.toTargetDelivery())
            }
            if (combinedRun == run) {
                combinedFeedback = assignment.summary(update.results)
                if (assignmentRun == run) deviceAssignmentFeedback = combinedFeedback
                if (watchReceipt == null || watchReceipt == casioReceipt) {
                    if (watchReceipt != null) casioFeedback = combinedFeedback
                    if (update.results.all { it.second?.accepted == true }) playMappingSound()
                }
                if (update.results.all { it.second != null }) log(combinedFeedback.replace("\n", " | "))
            }
        }
    }

    private val controlTest = ControlTest<IdentifiedControl>()
    private val deviceInputs = DeviceInputRouter(controlTest, { registeredDevices().find(it) }, ::deviceAssignment) { device, control, gesture ->
        val label = if (control.gestures.size == 1) control.label else "${control.label} · ${gesture.label}"
        InputObservation("${device.label} · $label", IdentifiedControl.Registered(label))
    }
    internal val inputIdentificationActive get() = controlTest.listening
    internal val inputIdentificationTarget get() = controlTest.target
    internal val inputIdentificationFeedback get() = controlTest.feedback
    internal sealed interface IdentifiedControl {
        val label: String

        data class Registered(override val label: String) : IdentifiedControl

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

    /** Accepts a normalized control after the adapter has admitted and decoded the transport event. */
    internal fun acceptDeviceInput(
        input: InputEvent?,
        observation: InputObservation<IdentifiedControl>? = null,
        dispatch: ((InputEvent, List<DeviceAction>) -> Unit)? = ::dispatchRegisteredControl,
    ): InputOutcome {
        val result = deviceInputs.route(input, observation, dispatch)
        if (result == InputOutcome.SELECTED) clearIdentifiedSonyRoute()
        return result
    }

    private fun dispatchRegisteredControl(input: InputEvent, actions: List<DeviceAction>) {
        if (!active || !hasPermissions() || controlInputsPaused || learningRemote) return
        runDeviceAssignment(input, actions, DeviceActionOrigin(null)) {}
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
        val directory = registeredDevices()
        val watch = directory[LegacyDeviceRegistrations.watchRef(casioWatchAddress)]?.id
        val phone = directory[MediaAssignmentRouting.phone.ref]?.id
        val routines = directory[RoutineAssignmentRouting.ref]?.id
        val actions = buildMap {
            fun capture(button: WatchButton, command: CnctCommand?, value: String?) {
                val registered = watch?.let { deviceAssignment(InputEvent.activation(it, ControlId(button.name), receivedAtNanos).trigger) }
                    .orEmpty()
                val savedPhone = if (registered.isEmpty()) prepareCasioPhoneAction(command) else null
                val registeredPhone = registered.firstOrNull { it.device == phone }?.let { output ->
                    MediaAssignmentRouting.mapping(output.id)?.let { media ->
                        PreparedMediaAction(output, mediaOutput.prepareWatchAction(mediaTarget, media))
                    }
                }
                val routine = if (registered.isEmpty()) {
                    when (command) {
                        is CnctCommand.Macro -> command.take.routine
                        CnctCommand.SavedRoutine -> findRoutine(value)
                        else -> null
                    }
                } else registered.firstOrNull { it.device == routines }?.let { findRoutine(RoutineAssignmentRouting.routineId(it.id)) }
                val playback = routine?.let { prepareRoutinePlayback(it, takeMacroSettings(it), directory) }
                if (savedPhone != null || registeredPhone != null || playback != null) {
                    put(button, CapturedCasioPlayback(savedPhone, registeredPhone, playback))
                }
            }
            for ((button, slot) in listOf(
                WatchButton.LOWER_LEFT to casioHoldSlot(find = false),
                WatchButton.FIND_PHONE to casioHoldSlot(find = true),
            )) capture(button, casioHoldAction(slot).command, casioHoldValue(slot))
            capture(WatchButton.LOWER_RIGHT, casioShortAction.command, casioShortRoutine?.id)
        }
        if (actions.isNotEmpty()) casioPhoneActions = CasioPhoneActions(receivedAtNanos, actions)
    }

    private fun prepareCasioPhoneAction(command: CnctCommand?): (() -> TargetDelivery)? {
        val media = when (command) {
            is CnctCommand.PhoneMedia -> command.action
            CnctCommand.Combined -> combinedActions.android.takeUnless { it == MediaMappingAction.UNASSIGNED }
            else -> null
        }
        return media?.let { mediaOutput.prepareWatchAction(mediaTarget, it) }
    }

    private fun watchPlaybackChanged(): TargetDelivery =
        TargetDelivery.failed("The watch mapping changed. Press the watch again.")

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
        val capturedPlayback = casioPhoneActions?.takeIf { it.receivedAtNanos == receivedAtNanos }?.actions?.get(button)
        casioPhoneActions = null
        if (!active || !hasPermissions() || !cameraOwnership.bridgeActionsAllowed ||
            !remoteActionsArmed || receivedAtNanos <= casioRideHighlightAcceptAfter
        ) return
        if (receivedAtNanos <= casioAcceptAfter && !isIndependentCasioRideHighlight(button)) return
        if (button == WatchButton.LOWER_RIGHT) {
            val scanToReadMs = (SystemClock.elapsedRealtimeNanos() - receivedAtNanos) / 1_000_000
            log("Casio lower-right short press scan_to_read_ms=$scanToReadMs")
        }
        val event = casioInput(button, receivedAtNanos).takeUnless { it.trigger.device == LegacyDeviceRegistrations.legacyWatch }
        val label = when (button) {
            WatchButton.LOWER_LEFT -> IdentifiedControl.Watch.CNCT
            WatchButton.FIND_PHONE -> IdentifiedControl.Watch.FIND
            WatchButton.LOWER_RIGHT -> IdentifiedControl.Watch.SHORT_PRESS
            else -> null
        }
        val observation = InputObservation(label?.label ?: "Casio watch · ${button.name}", label)
        val outcome = acceptDeviceInput(event, observation, dispatch = if (learningRemote) null else assign@{ activation, actions ->
            if (receivedAtNanos <= casioAcceptAfter) return@assign
            val receipt = ++casioReceipt
            val origin = DeviceActionOrigin(ShutterInput.CASIO, preparedMedia = capturedPlayback?.registeredPhone,
                routineStart = capturedPlayback?.routine?.let { RoutineStart(playback = it) })
            runDeviceAssignment(activation, actions, origin, isCurrent = { receipt == casioReceipt }) { results ->
                casioFeedback = results
            }
        })
        if (outcome != InputOutcome.NO_ASSIGNMENT) return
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
        casioReceipt++
        when (button) {
            WatchButton.LOWER_LEFT, WatchButton.FIND_PHONE -> {
                val find = button == WatchButton.FIND_PHONE
                val slot = casioHoldSlot(find)
                val input = if (find) "Casio FIND hold" else "Casio CNCT hold"
                dispatchCasioCommand(button, input, casioHoldAction(slot).command, casioHoldValue(slot),
                    receivedAtNanos, casioHoldTarget(slot), capturedPlayback)
            }
            WatchButton.LOWER_RIGHT -> casioShortAction.command?.let { command ->
                val input = "Casio lower-right short press"
                dispatchCasioCommand(button, input, command, casioShortRoutine?.id, receivedAtNanos, casioShortCameraTarget, capturedPlayback)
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
        if ((active || shortcutActivityVisible) && remoteActionsArmed && !inputIdentificationActive && !learningRemote &&
            mappingSoundPreferences.getBoolean("mapping_vibration", false)) phoneControls.vibrate(accepted)
    }

    private fun confirmMappingDelivery(delivery: TargetDelivery) {
        if (delivery.accepted) playMappingSound() else vibrateMapping(false)
    }

    private fun playMappingSound() {
        if ((!active && !shortcutActivityVisible) || !remoteActionsArmed || inputIdentificationActive || learningRemote) return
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
        playback: CapturedCasioPlayback?,
    ) {
        lastButton = input
        val sendPhone = playback?.phone ?: ::watchPlaybackChanged
        casioFeedback = when (command) {
            CnctCommand.NextTarget, CnctCommand.NextProfile -> {
                val action = if (command == CnctCommand.NextTarget) ProfileAction.NEXT_CONTROL_TARGET else ProfileAction.NEXT_PROFILE
                val delivery = sendProfileAction(casioInput(button, receivedAtNanos), action, ShutterInput.CASIO)
                confirmMappingDelivery(delivery)
                delivery.detail
            }
            CnctCommand.WatchReady -> "Watch ready · $input received"
            CnctCommand.Shazam -> dispatchWatchPhoneControl(button, receivedAtNanos, PhoneControl.SHAZAM)
            is CnctCommand.Shortcut -> {
                val handsFree = command.handsFreeAction
                if (handsFree != null) {
                    dispatchSavedWatchHandsFree(button, receivedAtNanos, handsFree)
                    return
                }
                val setting = value?.let(command::normalize)
                val control = command.phoneControl
                if (setting != null && control != null) dispatchWatchPhoneControl(button, receivedAtNanos, control, setting)
                else "Configure this phone shortcut in Assignments."
            }
            is CnctCommand.PhoneMedia -> timedBleMedia(casioInput(button, receivedAtNanos), ShutterInput.CASIO,
                MediaEndpointKind.PHONE, command.action, preparedPhone = sendPhone).detail
            is CnctCommand.DesktopMedia -> timedBleMedia(casioInput(button, receivedAtNanos), ShutterInput.CASIO,
                MediaEndpointKind.COMPUTER, command.action).detail
            is CnctCommand.Volume -> dispatchWatchPhoneControl(button, receivedAtNanos, command.phoneControl)
            CnctCommand.Shutter, is CnctCommand.Camera -> {
                val mapping = checkNotNull(command.cameraMapping)
                val block = if (mapping == MappingAction.CAPTURE_PHOTO) shutterBlock(ShutterInput.CASIO) else null
                if (block != null) block else {
                    val revision = gamepadRevision
                    val receipt = casioReceipt
                    val cutover = casioAcceptAfter
                    runSavedCameraMapping(casioInput(button, receivedAtNanos), mapping, command == CnctCommand.Shutter,
                        cameraTarget, ShutterInput.CASIO,
                        isCurrent = { revision == gamepadRevision && receipt == casioReceipt && cutover == casioAcceptAfter }) {
                        casioFeedback = it
                    }
                    return
                }
            }
            is CnctCommand.Macro -> runMappedRoutine(casioInput(button, receivedAtNanos), command.take.routine,
                ShutterInput.CASIO, playback?.routine) ?: "${command.take.label} · $input received"
            CnctCommand.SavedRoutine -> findRoutine(value)?.let { routine ->
                runMappedRoutine(casioInput(button, receivedAtNanos), routine,
                    ShutterInput.CASIO, playback?.routine) ?: "${routineName(routine)} · Routine started"
            } ?: "Choose a saved routine for this watch button."
            is CnctCommand.Session -> {
                val revision = gamepadRevision
                val receipt = casioReceipt
                fun current() = gamepadRevision == revision && casioReceipt == receipt
                runRideHighlight(casioInput(button, receivedAtNanos), command.action, ShutterInput.CASIO, ::current) { result ->
                    casioFeedback = result
                    log("$input · $result")
                }
                return
            }
            CnctCommand.Combined -> {
                dispatchCombined(casioInput(button, receivedAtNanos), ShutterInput.CASIO, sendPhone)
                combinedFeedback.ifEmpty { "Configure Combined actions before using this watch button." }
            }
        }
        log("$lastButton · ${casioFeedback.replace("\n", " | ")}")
    }

    private fun casioInput(button: WatchButton, receivedAtNanos: Long): InputEvent {
        val watch = registeredDevices()[LegacyDeviceRegistrations.watchRef(casioWatchAddress)]?.id
            ?: LegacyDeviceRegistrations.legacyWatch
        return InputEvent.activation(watch, ControlId(button.name), receivedAtNanos)
    }

    private fun dispatchSavedWatchHandsFree(button: WatchButton, receivedAtNanos: Long, action: HandsFreeAction) {
        val event = casioInput(button, receivedAtNanos)
        val directory = registeredDevices()
        val target = directory[HandsFreePhone.ref] ?: return
        val receipt = casioReceipt
        runDeviceAssignment(event, listOf(DeviceAction(target.id, action.capability.id)), DeviceActionOrigin(ShutterInput.CASIO),
            isCurrent = { receipt == casioReceipt }, devices = directory) { result -> casioFeedback = result }
    }

    private fun dispatchWatchPhoneControl(
        button: WatchButton, receivedAtNanos: Long, command: PhoneControl, value: String? = null,
    ): String {
        val devices = registeredDevices()
        val phone = devices[AndroidPhoneDevice.ref] ?: return "Phone controls are unavailable."
        val action = checkNotNull(AndroidPhoneDevice.actionId(command))
        val configuration = value?.let { ActionConfiguration.LaunchShortcut(checkNotNull(command.shortcut), it) }
        val delivery = sendImmediateAction(devices, casioInput(button, receivedAtNanos), DeviceAction(phone.id, action),
            DeviceActionOrigin(ShutterInput.CASIO, configuration = configuration))
        confirmMappingDelivery(delivery)
        return delivery.detail
    }

    private fun sendProfileAction(input: InputEvent, action: ProfileAction, source: ShutterInput?): TargetDelivery {
        val devices = registeredDevices()
        val target = devices[ProfileAction.ref] ?: return TargetDelivery.failed("OpenBridge profiles are unavailable.")
        return sendImmediateAction(devices, input, DeviceAction(target.id, action.capability.id), DeviceActionOrigin(source))
    }

    private fun performProfileAction(action: ProfileAction, request: ActionRequest): TargetDelivery {
        val selected = when (action) {
            ProfileAction.NEXT_CONTROL_TARGET -> {
                val target = remoteProfile.nextControlTarget()
                selectRemoteProfile(target, keep = request)
                target.label().takeIf { remoteProfile == target }
            }
            ProfileAction.NEXT_PROFILE -> {
                val target = namedProfiles.next ?: return TargetDelivery.failed("Create another named profile first.")
                selectNamedRemoteProfile(target, keep = request)
                target.name.takeIf { activeRemoteProfile == target }
            }
        }
        return if (selected == null) TargetDelivery.failed(remoteFeedback.ifBlank { "Couldn’t switch profiles. Try again." })
            else TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, "Switched to $selected")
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
                takeMacros.connectionChanged(RoutineCameraLink.SECONDARY.connection)
                scheduleBridgeTick()
            },
            onControlLinkClosed = {
                cutOverRemoteInput(SystemClock.elapsedRealtimeNanos(), keepCasioRideHighlights = true)
                takeMacros.connectionChanged(RoutineCameraLink.SECONDARY.connection)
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
    internal fun forgetDjiCamera(ref: DeviceRef): String? {
        val camera = dji.savedCameras.firstOrNull { LegacyDeviceRegistrations.djiRef(it.address) == ref }
            ?: return "This camera is no longer saved."
        if (!cameraOwnership.bridgeActionsAllowed || takeMacros.executing ||
            (dji.waking && dji.savedCamera?.address == camera.address)) {
            return "Wait for the camera operation or routine to finish."
        }
        val client = listOfNotNull(dji, secondaryCamera).firstOrNull { it.controlCamera?.address == camera.address }
        if (client?.session?.auth == DjiSession.Auth.AUTHORIZED && !cameraEvidence(client).idle) {
            return "Stop recording or wait for this camera to report idle."
        }
        return try {
            client?.disconnect()
            dji.forgetRememberedCamera(camera.address)
            null
        } catch (_: RuntimeException) {
            "Couldn’t forget the camera. Check phone storage and the camera connection, then retry."
        }
    }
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
        invalidateHandsFree()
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
        clearCombinedFeedback()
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

    private val hasVisibleAssignments get() = shortcutActivityVisible &&
        activeAssignments.values.any(ActiveAssignment::requiresVisibleActivity)

    private fun scheduleBridgeTick(delayMs: Long = 0L) {
        handler.removeCallbacks(tick)
        if (active || hasVisibleAssignments) handler.postDelayed(tick, delayMs)
    }

    private fun tickAssignments() {
        takeMacros.tick()
        for (execution in activeAssignments.keys.toList()) execution.expire()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!active && hasVisibleAssignments) {
                if (cameraOwnership.bridgeActionsAllowed) tickAssignments()
                else cancelVisibleAssignments("Camera controls paused. Outcome unknown.")
                if (hasVisibleAssignments) scheduleBridgeTick(250L)
                return
            }
            if (galleryServiceActive) safely {
                if (!hasPermissions()) { log("Nearby devices permission revoked; bridge stopped"); stopBridge() }
                else {
                    if (active || galleryCheck != null) dji.tick()
                    if (active) secondaryCamera?.tick()
                    if (active && !remoteActionsArmed) finishSonyPairingWhenReady()
                    if (active && remoteUsesAndroid && cameraOwnership.bridgeActionsAllowed) refreshMediaAccess()
                    if (active && cameraOwnership.bridgeActionsAllowed) tickAssignments()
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
                                val watch = registeredDevices()[LegacyDeviceRegistrations.watchRef(address)]?.id
                                if (watch != null) invalidateHandsFree(watch)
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
