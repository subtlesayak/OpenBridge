package app.gripbridge.interop

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.UUID

/** One foreground session. Android still enforces connection and attribute access. */
@SuppressLint("MissingPermission")
internal class AndroidBleInspector(context: Context) {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val devices = linkedMapOf<String, Observation>()
    private var stopScanner: (() -> Unit)? = null
    private var gatt: BluetoothGatt? = null
    private var selected: Observation? = null
    private var requested: BluetoothGattCharacteristic? = null
    private var observing: BluetoothGattCharacteristic? = null
    private val received = BleInspectionSamples()

    class Observation(var result: ScanResult) {
        val advertisements = BleInspectionSamples()
        val label: String get() = result.scanRecord?.deviceName?.takeIf { it.isNotBlank() } ?: "Unnamed device"

        fun record(update: ScanResult) {
            result = update
            update.scanRecord?.bytes?.let { advertisements.record(it, changesOnly = true) }
        }
    }

    val nearby get() = devices.values.toList()
    val scanning get() = stopScanner != null
    val inspecting get() = gatt != null
    var status = ""
        private set
    var characteristics = emptyList<BluetoothGattCharacteristic>()
        private set
    val samples get() = received.snapshot()
    val listening get() = requested != null || observing != null
    val canListen get() = runCatching {
        selected?.result?.device?.bondState == BluetoothDevice.BOND_NONE
    }.getOrDefault(false)

    private val scanTimeout = Runnable { stopScan("Scan finished") }
    private val connectTimeout = Runnable { finishConnection("Bluetooth inspection timed out.") }
    private val notificationTimeout = Runnable { finishConnection("Notification observation finished.") }

    fun scan() {
        if (scanning) return
        devices.clear()
        val scanner = runCatching { app.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner }
            .getOrNull()
        if (scanner == null) {
            status = "Turn on Bluetooth and allow Nearby devices to scan."
            return
        }
        lateinit var stop: () -> Unit
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handler.post {
                    if (stopScanner !== stop) return@post
                    val key = result.device.address
                    val observation = devices[key] ?: run {
                        if (devices.size >= 24) return@post
                        Observation(result).also { devices[key] = it }
                    }
                    observation.record(result)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                handler.post { if (stopScanner === stop) stopScan("Scan failed. Try again in a moment.") }
            }
        }
        stop = { runCatching { scanner.stopScan(callback) } }
        stopScanner = stop
        status = "Scanning nearby devices…"
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        if (runCatching { scanner.startScan(null, settings, callback) }.isFailure) {
            stopScan("Couldn’t start scanning. Check Bluetooth and Nearby devices.")
        } else {
            handler.postDelayed(scanTimeout, 12_000)
        }
    }

    fun stopScan(message: String = "Scan stopped") {
        handler.removeCallbacks(scanTimeout)
        val stop = stopScanner
        stopScanner = null
        stop?.invoke()
        status = message
    }

    @Suppress("DEPRECATION")
    fun inspect(device: Observation) {
        if (inspecting) return
        stopScan("Connecting to read service details…")
        characteristics = emptyList()
        received.clear()
        selected = device
        val connection = runCatching {
            device.result.device.connectGatt(app, false, callback, BluetoothDevice.TRANSPORT_LE)
        }.getOrNull()
        gatt = connection
        if (connection == null) {
            finishConnection("Couldn’t open a Bluetooth connection.")
            return
        }
        handler.postDelayed(connectTimeout, 12_000)
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(connection: BluetoothGatt, code: Int, state: Int) {
            handle(connection) {
                when {
                    code != BluetoothGatt.GATT_SUCCESS -> finishConnection("The device did not allow inspection (Bluetooth status $code).")
                    state == BluetoothProfile.STATE_DISCONNECTED -> finishConnection("Device disconnected.")
                    state == BluetoothProfile.STATE_CONNECTED -> {
                        status = "Reading service details…"
                        if (!runCatching { connection.discoverServices() }.getOrDefault(false)) {
                            finishConnection("Couldn’t read the device’s services.")
                        }
                    }
                }
            }
        }

        override fun onServicesDiscovered(connection: BluetoothGatt, code: Int) {
            handle(connection) {
                if (code != BluetoothGatt.GATT_SUCCESS) {
                    finishConnection("Service discovery failed (Bluetooth status $code).")
                    return@handle
                }
                characteristics = connection.services.flatMap { it.characteristics }
                status = if (characteristics.isEmpty()) "No characteristics exposed." else "Service details available."
                handler.removeCallbacks(connectTimeout)
                handler.postDelayed(notificationTimeout, 60_000)
            }
        }

        override fun onDescriptorWrite(connection: BluetoothGatt, descriptor: BluetoothGattDescriptor, code: Int) {
            handle(connection) {
                val expected = requested ?: return@handle
                if (descriptor.uuid != clientConfiguration || descriptor.characteristic !== expected) return@handle
                requested = null
                if (code == BluetoothGatt.GATT_SUCCESS) {
                    observing = expected
                    status = "Listening. Press a control and repeat it to compare samples."
                } else {
                    runCatching { connection.setCharacteristicNotification(expected, false) }
                    status = "Notifications unavailable (Bluetooth status $code)."
                }
            }
        }

        override fun onCharacteristicChanged(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            val sample = value.copyOf()
            handle(connection) { if (characteristic === observing) received.record(sample) }
        }

        @Suppress("DEPRECATION")
        @Deprecated("Uses the characteristic value on Android 12")
        override fun onCharacteristicChanged(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) {
                characteristic.value?.let { onCharacteristicChanged(connection, characteristic, it) }
            }
        }
    }

    private fun handle(connection: BluetoothGatt, update: () -> Unit) {
        handler.post { if (gatt === connection) update() }
    }

    fun supportsNotifications(characteristic: BluetoothGattCharacteristic): Boolean =
        characteristic.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or
            BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0 &&
            characteristic.getDescriptor(clientConfiguration) != null

    @Suppress("DEPRECATION")
    fun listen(characteristic: BluetoothGattCharacteristic) {
        val connection = gatt ?: return
        if (!canListen || listening || characteristic !in characteristics || !supportsNotifications(characteristic)) return
        val descriptor = characteristic.getDescriptor(clientConfiguration) ?: return
        val enable = if (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        }
        val started = runCatching {
            if (!connection.setCharacteristicNotification(characteristic, true)) false
            else if (Build.VERSION.SDK_INT >= 33) {
                connection.writeDescriptor(descriptor, enable) == BluetoothStatusCodes.SUCCESS
            } else {
                descriptor.value = enable
                connection.writeDescriptor(descriptor)
            }
        }.getOrDefault(false)
        if (!started) {
            runCatching { connection.setCharacteristicNotification(characteristic, false) }
            status = "Couldn’t enable notifications."
            return
        }
        requested = characteristic
        status = "Waiting for the device to enable notifications…"
        handler.removeCallbacks(notificationTimeout)
        handler.postDelayed(notificationTimeout, 60_000)
    }

    private fun finishConnection(message: String) {
        handler.removeCallbacks(connectTimeout)
        handler.removeCallbacks(notificationTimeout)
        val connection = gatt
        gatt = null
        val characteristic = observing ?: requested
        observing = null
        requested = null
        selected = null
        if (connection != null) {
            if (characteristic != null) runCatching { connection.setCharacteristicNotification(characteristic, false) }
            runCatching { connection.disconnect() }
            runCatching { connection.close() }
        }
        status = message
    }

    fun disconnect() {
        if (inspecting) finishConnection("Disconnected from the device.")
    }

    fun close() {
        stopScan()
        finishConnection("")
        devices.clear()
        characteristics = emptyList()
        received.clear()
    }

    private companion object {
        val clientConfiguration: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
