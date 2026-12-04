package app.gripbridge.remote

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.gripbridge.core.BleScanBackoff
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.avmedia.gshockapi.GShockAPI
import org.avmedia.gshockapi.io.IO

/** Owned by the bridge foreground service. All state transitions run on the main thread. */
@SuppressLint("MissingPermission")
internal class CasioWatchInput(
    private val context: Context,
    private val onButton: (button: IO.WatchButton, receivedAtNanos: Long) -> Unit,
    private val log: (String) -> Unit,
    private val onAdvertisement: (receivedAtNanos: Long) -> Unit = {},
) {
    private val handler = Handler(Looper.getMainLooper())
    private val api = GShockAPI(context.applicationContext)
    private val bluetooth get() = context.getSystemService(BluetoothManager::class.java).adapter
    private var peer: BluetoothDevice? = null
    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var attempt: Job? = null
    private val scanAgain = Runnable { startScan() }
    private val scanBackoff = BleScanBackoff()

    var status = "Watch input off"
        private set
    internal val isListening get() = scanCallback != null
    internal val acceptsInputOrRecovering get() =
        peer != null && (isListening || attempt != null || handler.hasCallbacks(scanAgain))
    internal val connected get() = attempt != null &&
        peer?.let { api.isConnectedTo(it.address) } == true

    fun pairedWatches(): List<BluetoothDevice> = try {
        bluetooth?.bondedDevices.orEmpty()
            .filter { CasioWatchModels.supportsButtonInput(it.name) }
            .sortedBy { it.name }
    } catch (_: SecurityException) {
        emptyList()
    }

    fun start(address: String) {
        stop()
        peer = pairedWatches().firstOrNull { it.address == address }
        if (peer == null) {
            status = "Watch unavailable. Check Nearby devices access and Bluetooth pairing."
            log("Casio selected watch unavailable")
            return
        }
        startScan()
    }

    fun onBondChanged(address: String, state: Int) {
        when (state) {
            BluetoothDevice.BOND_BONDED -> {
                if (peer?.address != address || !acceptsInputOrRecovering) {
                    log("Casio pairing restored; restarting listener")
                    start(address)
                }
            }
            BluetoothDevice.BOND_BONDING, BluetoothDevice.BOND_NONE -> {
                stop()
                status = if (state == BluetoothDevice.BOND_BONDING) "Waiting for watch pairing…"
                else "Pair your watch in Android Bluetooth settings."
                log("Casio listener suspended; pairing_in_progress=${state == BluetoothDevice.BOND_BONDING}")
            }
        }
    }

    fun stop() {
        peer = null
        handler.removeCallbacks(scanAgain)
        stopScan()
        val current = attempt
        attempt = null
        if (current != null) {
            current.cancel()
            runCatching { api.disconnect() }
        }
        status = "Watch input off"
    }

    private fun startScan() {
        val device = peer ?: return
        if (scanCallback != null || attempt != null) return
        try {
            if (device.bondState != BluetoothDevice.BOND_BONDED) {
                status = "Pair your watch in Android Bluetooth settings."
                stopScan()
                return
            }
            val quotaDelay = scanBackoff.delayMs(SystemClock.elapsedRealtime())
            if (quotaDelay > 0) {
                retryScan("Bluetooth is limiting watch scans. Waiting to retry…", quotaDelay)
                return
            }
            val bluetoothScanner = bluetooth?.bluetoothLeScanner
            if (bluetoothScanner == null) {
                retryScan("Bluetooth scan unavailable. Retrying…")
                return
            }
            val scanStarted = SystemClock.elapsedRealtimeNanos()
            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    handler.post {
                        if (scanCallback !== this || result.device != device || result.timestampNanos < scanStarted) return@post
                        if (pairedWatches().none { it == device }) {
                            stopScan()
                            status = "Pair your watch in Android Bluetooth settings."
                            log("Casio advertisement ignored; watch bond unavailable")
                            return@post
                        }
                        stopScan()
                        onAdvertisement(result.timestampNanos)
                        connect(device, result.timestampNanos)
                    }
                }

                override fun onScanFailed(errorCode: Int) {
                    handler.post {
                        if (scanCallback !== this) return@post
                        stopScan()
                        log("Casio scan interrupted; error=$errorCode")
                        if (errorCode == ScanCallback.SCAN_FAILED_SCANNING_TOO_FREQUENTLY) {
                            val now = SystemClock.elapsedRealtime()
                            scanBackoff.quotaRejected(now)
                            retryScan("Bluetooth is limiting watch scans. Waiting to retry…", scanBackoff.delayMs(now))
                        } else {
                            retryScan("Watch scan interrupted. Retrying…")
                        }
                    }
                }
            }
            val filter = ScanFilter.Builder().setDeviceAddress(device.address).build()
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            scanner = bluetoothScanner
            scanCallback = callback
            bluetoothScanner.startScan(listOf(filter), settings, callback)
            status = "Ready for a watch press"
            log("Casio scan requested; elapsed_ms=${scanStarted / 1_000_000}")
        } catch (_: SecurityException) {
            stopScan()
            status = "Allow Nearby devices access to listen for the watch."
            log("Casio scan unavailable; Nearby devices access missing")
        } catch (_: RuntimeException) {
            stopScan()
            log("Casio scan could not start")
            retryScan("Unable to scan for watch. Retrying…")
        }
    }

    private fun retryScan(message: String, delayMs: Long = SCAN_RETRY_MS) {
        status = message
        handler.removeCallbacks(scanAgain)
        handler.postDelayed(scanAgain, delayMs)
        log("Casio scan paused; retry_in_ms=$delayMs")
    }

    private fun stopScan() {
        val callback = scanCallback
        scanCallback = null
        if (callback != null) {
            runCatching { scanner?.stopScan(callback) }
            log("Casio scan closed; elapsed_ms=${SystemClock.elapsedRealtime()}")
        }
        scanner = null
    }

    private fun connect(device: BluetoothDevice, receivedAtNanos: Long) {
        status = "Reading watch button"
        log("Casio advertisement detected; opening watch connection")
        // Dispatchers.Main posts initial execution, so the job is assigned before it runs.
        attempt = CoroutineScope(Dispatchers.Main).launch {
            val owner = coroutineContext[Job]
            var shortPressReadAt: Long? = null
            fun remainingRecoveryMs() = remainingCasioRecoveryMs(
                SETUP_TIMEOUT_MS, receivedAtNanos, SystemClock.elapsedRealtimeNanos()
            )
            try {
                if (!awaitCasioSetup(remainingRecoveryMs()) { api.waitForConnection(device.address) }) {
                    log("Casio connection setup timed out; scan_to_timeout_ms=${(SystemClock.elapsedRealtimeNanos() - receivedAtNanos) / 1_000_000}")
                    return@launch
                }
                coroutineContext.ensureActive()
                if (api.isConnectedTo(device.address)) {
                    val setupMillis = (SystemClock.elapsedRealtimeNanos() - receivedAtNanos) / 1_000_000
                    // GShockAPI reads the button during initialization and caches it for this connection.
                    val button = readCasioButton(minOf(2_000L, remainingRecoveryMs())) { api.getPressedButton() }
                    coroutineContext.ensureActive()
                    if (!api.isConnectedTo(device.address)) {
                        log("Casio connection ended before button delivery; scan_to_setup_ms=$setupMillis")
                        return@launch
                    }
                    if (device.bondState != BluetoothDevice.BOND_BONDED) {
                        log("Casio bond unavailable at button delivery; scan_to_setup_ms=$setupMillis")
                        return@launch
                    }
                    val delivered = when {
                        button == null -> {
                            log("Casio button read did not complete; scan_to_setup_ms=$setupMillis")
                            false
                        }
                        button == IO.WatchButton.INVALID -> {
                            log("Casio reported invalid button information; scan_to_setup_ms=$setupMillis")
                            false
                        }
                        else -> {
                            if (button == IO.WatchButton.LOWER_RIGHT) shortPressReadAt = SystemClock.elapsedRealtime()
                            onButton(button, receivedAtNanos)
                            true
                        }
                    }
                    // Keep the connection until the watch leaves it to avoid reading the same
                    // connection trigger again while the watch is still in its action window.
                    status = "Waiting for watch to disconnect"
                    val waitMs = if (delivered) 25_000L else remainingRecoveryMs()
                    val disconnected = withTimeoutOrNull(waitMs) {
                        while (api.isConnectedTo(device.address)) delay(350L)
                        true
                    }
                    if (disconnected == null && api.isConnectedTo(device.address)) {
                        log(if (delivered) "Casio watch disconnect timed out; releasing connection"
                            else "Casio failed-button recovery deadline reached; releasing connection")
                    }
                } else log("Casio watch disconnected before button read")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                coroutineContext.ensureActive()
                log("Casio watch connection or button read failed")
            } finally {
                if (attempt === owner) {
                    attempt = null
                    runCatching { api.disconnect() }
                    if (peer == device) {
                        shortPressReadAt?.let {
                            log("Casio short press · scan restart scheduled read_to_restart_ms=${SystemClock.elapsedRealtime() - it + RESCAN_AFTER_SESSION_MS}")
                        }
                        status = "Getting ready for the next watch press…"
                        handler.postDelayed(scanAgain, RESCAN_AFTER_SESSION_MS)
                    }
                }
            }
        }
    }

    private companion object {
        const val SCAN_RETRY_MS = 5_000L
        const val RESCAN_AFTER_SESSION_MS = 800L
        const val SETUP_TIMEOUT_MS = 14_000L
    }
}

/** A failed read shares the setup budget measured from the watch advertisement. */
internal fun remainingCasioRecoveryMs(budgetMs: Long, receivedAtNanos: Long, nowNanos: Long): Long {
    val elapsedMs = (nowNanos - receivedAtNanos).coerceAtLeast(0L) / 1_000_000L
    return (budgetMs - elapsedMs).coerceAtLeast(0L)
}

internal suspend fun awaitCasioSetup(timeoutMs: Long, connect: suspend () -> Unit): Boolean =
    withTimeoutOrNull(timeoutMs) {
        try {
            connect()
        } catch (failure: RuntimeException) {
            // GShockAPI can turn a coroutine timeout into an IllegalStateException.
            coroutineContext.ensureActive()
            throw failure
        }
        coroutineContext.ensureActive()
        true
    } ?: false

internal suspend fun readCasioButton(timeoutMs: Long, read: suspend () -> IO.WatchButton): IO.WatchButton? =
    try {
        withTimeoutOrNull(timeoutMs) { read() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        currentCoroutineContext().ensureActive()
        null
    }
