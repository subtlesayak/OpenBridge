package app.gripbridge.remote

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.TargetDelivery

/** Runs on the main thread. A connection belongs to one explicitly selected, bonded computer. */
@SuppressLint("MissingPermission")
internal class DesktopHidOutput(context: Context, private val onLinkChanged: () -> Unit) {
    private val app = context.applicationContext
    private val adapter get() = app.getSystemService(BluetoothManager::class.java).adapter
    private val handler = Handler(Looper.getMainLooper())
    private var attempt: Connection? = null
    val pairing get() = attempt?.pairingReady != null
    val connected get() = attempt?.connected == true
    val connecting get() = attempt != null && !pairing && !connected
    val targetAddress get() = attempt?.host?.address
    val keepsManualRoutines get() = attempt?.keepForManualRoutines == true
    var status = "Desktop disconnected"
        private set
    private var statusAddress: String? = null

    fun statusFor(address: String) = status.takeIf { statusAddress == address }

    fun connectedAt(address: String) = attempt?.takeIf { it.connected && it.host?.address == address }?.openedAtNanos

    data class Computer(val address: String, val name: String)

    private fun bondedComputers() = adapter?.bondedDevices.orEmpty().filter {
        it.type != BluetoothDevice.DEVICE_TYPE_LE && it.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.COMPUTER
    }

    fun computers(): List<Computer> = catchPermission(emptyList()) {
        bondedComputers().map { device -> Computer(device.address, device.alias ?: device.name ?: "Paired computer") }
            .sortedBy { it.name }
    }

    fun connect(address: String, keepForManualRoutines: Boolean): Boolean {
        val computer = catchPermission(null) { bondedComputers().firstOrNull { it.address == address } }
        if (computer == null) {
            if (attempt == null) {
                statusAddress = address
                status = "Pair this computer in Android Bluetooth settings."
            }
            return false
        }

        stop()
        val connection = Connection(computer, keepForManualRoutines = keepForManualRoutines)
        open(connection, 20_000)
        return attempt === connection
    }

    fun pair(onReady: () -> Unit) {
        stop()
        open(Connection(null, onReady), 120_000)
    }

    private fun open(request: Connection, timeoutMs: Long) {
        attempt = request
        statusAddress = request.host?.address
        status = "Opening Bluetooth HID…"
        if (!catchPermission(false) { adapter?.getProfileProxy(app, request, BluetoothProfile.HID_DEVICE) == true }) {
            stop("Bluetooth HID Device is unavailable.")
            return
        }
        handler.postDelayed(request.timeout, timeoutMs)
    }

    fun stop(message: String = "Desktop disconnected") {
        val current = attempt
        attempt = null
        statusAddress = current?.host?.address
        status = message
        if (current == null) return
        handler.removeCallbacks(current.timeout)
        handler.removeCallbacks(current.release)
        current.proxy?.let { proxy ->
            current.host?.takeIf { current.connected }?.let { host ->
                catchPermission(false) { proxy.sendReport(host, DesktopMediaReport.ID, DesktopMediaReport.neutral()) }
            }
            if (current.registrationRequested) catchPermission(false) { proxy.unregisterApp() }
            catchPermission(Unit) { adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, proxy) }
        }
        onLinkChanged()
    }

    private fun routineConnection(address: String?) = attempt?.takeIf {
        it.host?.let { host ->
            it.connected && host.address == address && catchPermission(false) { host.bondState == BluetoothDevice.BOND_BONDED }
        } == true
    }

    fun readyForRoutine(address: String?) = routineConnection(address) != null

    fun prepareRoutineAction(address: String?, action: MediaMappingAction): () -> TargetDelivery {
        val expected = routineConnection(address)
        return {
            when {
                expected == null -> TargetDelivery.failed("Connect the selected computer in Devices → Outputs.")
                routineConnection(address) !== expected ->
                    TargetDelivery.failed("Computer connection changed. Trigger the routine again.")
                else -> dispatch(checkNotNull(address), action)
            }
        }
    }

    fun dispatch(address: String, action: MediaMappingAction): TargetDelivery {
        val current = attempt ?: return TargetDelivery.failed("Connect the selected computer in Devices → Outputs.")
        val host = current.host ?: return TargetDelivery.failed("Finish pairing and select the computer.")
        if (host.address != address) return TargetDelivery.failed("Connect the selected computer in Devices → Outputs.")
        val proxy = current.proxy ?: return TargetDelivery.failed("Waiting for Bluetooth HID.")
        if (!current.connected || !catchPermission(false) { host.bondState == BluetoothDevice.BOND_BONDED }) {
            return TargetDelivery.failed("The selected computer is disconnected.")
        }
        if (current.activeReport != null) return TargetDelivery.failed("Wait for the previous desktop button to finish.")

        val report = DesktopMediaReport.forAction(action) ?: return TargetDelivery.failed("")
        if (!catchPermission(false) { proxy.sendReport(host, DesktopMediaReport.ID, report) }) {
            stop("Desktop media report could not be sent. Reconnect the computer.")
            return TargetDelivery.failed(status)
        }
        current.activeReport = report
        handler.postDelayed(current.release, 55)
        return TargetDelivery.sent(when (action) {
            MediaMappingAction.PLAY_PAUSE -> "Desktop play/pause report sent"
            MediaMappingAction.NEXT_TRACK -> "Desktop next-track report sent"
            MediaMappingAction.PREVIOUS_TRACK -> "Desktop previous-track report sent"
            MediaMappingAction.VOLUME_UP -> "Desktop volume-up report sent"
            MediaMappingAction.VOLUME_DOWN -> "Desktop volume-down report sent"
            MediaMappingAction.MUTE -> "Desktop mute report sent"
            else -> error("No report for this media action")
        })
    }

    private inner class Connection(
        val host: BluetoothDevice?,
        val pairingReady: (() -> Unit)? = null,
        val keepForManualRoutines: Boolean = false,
    ) : BluetoothProfile.ServiceListener {
        var proxy: BluetoothHidDevice? = null
        var registrationRequested = false
        var connected = false
        var openedAtNanos = 0L
        var activeReport: ByteArray? = null
        val timeout = Runnable {
            if (attempt === this) stop(if (host == null) "Laptop pairing timed out." else "Laptop did not connect.")
        }
        val release = Runnable {
            if (attempt === this && connected && host != null) {
                activeReport = null
                if (!catchPermission(false) { proxy?.sendReport(host, DesktopMediaReport.ID, DesktopMediaReport.neutral()) == true }) {
                    stop("Desktop button release failed. Reconnect the computer.")
                }
            }
        }

        private val callbacks = object : BluetoothHidDevice.Callback() {
            override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
                if (attempt !== this@Connection) return
                if (!registered) {
                    registrationRequested = false
                    stop("Android ended the computer connection. Reconnect in Devices → Outputs.")
                    return
                }
                if (host == null) {
                    status = "Ready to pair from the laptop’s Bluetooth settings."
                    pairingReady?.invoke()
                    return
                }
                status = "Connecting to the selected computer…"
                if (pluggedDevice != null && pluggedDevice != host) {
                    catchPermission(false) { proxy?.disconnect(pluggedDevice) == true }
                }
                val hostState = catchPermission(BluetoothProfile.STATE_DISCONNECTED) {
                    proxy?.getConnectionState(host) ?: BluetoothProfile.STATE_DISCONNECTED
                }
                when (hostState) {
                    BluetoothProfile.STATE_CONNECTED -> onConnectionStateChanged(host, hostState)
                    BluetoothProfile.STATE_CONNECTING -> Unit
                    else -> if (!catchPermission(false) { proxy?.connect(host) == true }) {
                        stop("The selected computer did not accept a HID connection.")
                    }
                }
            }

            override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
                if (attempt !== this@Connection) return
                if (host == null) return
                if (device != host) {
                    if (state == BluetoothProfile.STATE_CONNECTED) catchPermission(false) { proxy?.disconnect(device) == true }
                    return
                }
                when (state) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        if (!catchPermission(false) { host.bondState == BluetoothDevice.BOND_BONDED }) {
                            stop("The selected computer is no longer paired.")
                            return
                        }
                        if (connected) return
                        openedAtNanos = SystemClock.elapsedRealtimeNanos()
                        connected = true
                        handler.removeCallbacks(timeout)
                        status = "Desktop connected"
                        onLinkChanged()
                    }
                    BluetoothProfile.STATE_DISCONNECTING, BluetoothProfile.STATE_DISCONNECTED ->
                        stop("Computer disconnected. Reconnect in Devices → Outputs.")
                }
            }

            override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
                if (attempt !== this@Connection || !connected || device != host) return
                catchPermission(false) {
                    if (type == BluetoothHidDevice.REPORT_TYPE_INPUT && id.toInt() == DesktopMediaReport.ID) {
                        proxy?.replyReport(host, type, id, activeReport ?: DesktopMediaReport.neutral()) == true
                    } else {
                        proxy?.reportError(host, BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID) == true
                    }
                }
            }

            override fun onVirtualCableUnplug(device: BluetoothDevice) {
                if (attempt === this@Connection && device == host) stop("The computer disconnected its HID device.")
            }
        }

        override fun onServiceConnected(profile: Int, service: BluetoothProfile) {
            if (profile != BluetoothProfile.HID_DEVICE || service !is BluetoothHidDevice) return
            if (attempt !== this) {
                catchPermission(Unit) { adapter?.closeProfileProxy(profile, service) }
                return
            }
            proxy = service
            val settings = BluetoothHidDeviceAppSdpSettings(
                "OpenGrip Media Remote", "Play, pause and next track", "OpenGrip",
                BluetoothHidDevice.SUBCLASS1_NONE, DesktopMediaReport.descriptor()
            )
            registrationRequested = catchPermission(false) { service.registerApp(settings, null, null, app.mainExecutor, callbacks) }
            if (!registrationRequested) {
                stop("Android refused desktop HID registration.")
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.HID_DEVICE && attempt === this) stop("Bluetooth HID service disconnected.")
        }
    }

    private inline fun <T> catchPermission(fallback: T, block: () -> T): T =
        try { block() } catch (_: SecurityException) { fallback }
}
