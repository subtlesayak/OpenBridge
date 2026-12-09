package app.gripbridge

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import app.gripbridge.interop.AndroidBleInspector
import app.gripbridge.interop.BleInspectionSamples
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.SECONDS
import org.junit.Test

/** The client and peripheral run on two isolated Android 12 emulators sharing a virtual radio. */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class BleInspectorProbe {
    private val runner get() = NativeChecks.instance
    private val manager get() = runner.targetContext.getSystemService(BluetoothManager::class.java)

    @Test
    fun observeSyntheticPeripheral() {
        check(Build.HARDWARE == "ranchu" && Build.VERSION.SDK_INT == 31)
        when (runner.bleInspectorProbe) {
            "client" -> inspectPeripheral()
            "peripheral" -> advertisePeripheral()
            else -> error("Choose a virtual Bluetooth probe role")
        }
    }

    private fun inspectPeripheral() {
        val inspector = AndroidBleInspector(runner.targetContext)
        fun await(label: String, ready: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 13_000
            do {
                if (onMain(ready)) return
                SystemClock.sleep(50)
            } while (SystemClock.elapsedRealtime() < deadline)
            error("$label unavailable. ${onMain { inspector.status }}")
        }

        try {
            repeat(2) { visit ->
                onMain { inspector.scan() }
                fun findPeer() = inspector.nearby.firstOrNull {
                    val record = it.result.scanRecord
                    record?.serviceUuids?.contains(ParcelUuid(serviceId)) == true &&
                        record.getManufacturerSpecificData(testManufacturer)?.contentEquals(visitMarker(visit)) == true
                }
                await("Test advertisement") { findPeer() != null }
                onMain {
                    val peer = checkNotNull(findPeer())
                    check(peer.advertisements.snapshot().isNotEmpty())
                    inspector.inspect(peer)
                    inspector.inspect(peer)
                    check(inspector.inspecting && inspector.samples.isEmpty())
                }
                fun testCharacteristics() = inspector.characteristics.filter { it.service?.uuid == serviceId }
                await("Test characteristics") { testCharacteristics().size == 2 }
                onMain {
                    check(inspector.canListen && inspector.inspecting)
                    val characteristics = testCharacteristics()
                    check(characteristics.all(inspector::supportsNotifications))
                    inspector.listen(characteristics.single { it.uuid == if (visit == 0) notifyId else indicateId })
                }
                val expected = BleInspectionSamples().apply { payloads[visit].forEach { record(it) } }.snapshot()
                await("Repeated test samples") { inspector.samples == expected }
                onMain {
                    inspector.disconnect()
                    check(!inspector.inspecting && !inspector.listening)
                    check(inspector.samples == expected)
                }
            }
        } finally {
            onMain {
                inspector.close()
                check(!inspector.inspecting && !inspector.scanning)
                check(inspector.nearby.isEmpty() && inspector.characteristics.isEmpty() && inspector.samples.isEmpty())
            }
        }
    }

    private fun advertisePeripheral() {
        val advertiser = checkNotNull(manager.adapter.bluetoothLeAdvertiser)
        val service = BluetoothGattService(serviceId, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        fun addCharacteristic(uuid: UUID, property: Int): BluetoothGattCharacteristic {
            val characteristic = BluetoothGattCharacteristic(uuid, property, 0)
            check(characteristic.addDescriptor(BluetoothGattDescriptor(configurationId,
                BluetoothGattDescriptor.PERMISSION_WRITE)))
            check(service.addCharacteristic(characteristic))
            return characteristic
        }
        val notification = addCharacteristic(notifyId, BluetoothGattCharacteristic.PROPERTY_NOTIFY)
        val indication = addCharacteristic(indicateId, BluetoothGattCharacteristic.PROPERTY_INDICATE)
        val serviceAdded = LinkedBlockingQueue<Int>()
        val subscriptions = LinkedBlockingQueue<Subscription>()
        val delivery = LinkedBlockingQueue<Int>()
        val disconnected = LinkedBlockingQueue<BluetoothDevice>()
        val server = checkNotNull(manager.openGattServer(runner.targetContext, object : BluetoothGattServerCallback() {
            override fun onServiceAdded(status: Int, added: BluetoothGattService) {
                if (added.uuid == serviceId) serviceAdded.add(status)
            }

            override fun onDescriptorWriteRequest(device: BluetoothDevice, requestId: Int,
                descriptor: BluetoothGattDescriptor, preparedWrite: Boolean, responseNeeded: Boolean,
                offset: Int, value: ByteArray) {
                if (responseNeeded) serviceServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
                subscriptions.add(Subscription(device, descriptor.uuid, descriptor.characteristic.uuid, value.copyOf()))
            }

            override fun onNotificationSent(device: BluetoothDevice, status: Int) {
                delivery.add(status)
            }

            override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_DISCONNECTED) disconnected.add(device)
            }
        })).also { serviceServer = it }
        val settings = AdvertiseSettings.Builder().setConnectable(true)
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY).build()
        try {
            check(server.addService(service) && serviceAdded.poll(12, SECONDS) == BluetoothGatt.GATT_SUCCESS)
            for ((visit, characteristic) in listOf(notification, indication).withIndex()) {
                val advertising = LinkedBlockingQueue<Int>()
                val callback = object : AdvertiseCallback() {
                    override fun onStartSuccess(settingsInEffect: AdvertiseSettings) { advertising.add(0) }
                    override fun onStartFailure(errorCode: Int) { advertising.add(errorCode) }
                }
                val data = AdvertiseData.Builder().addServiceUuid(ParcelUuid(serviceId))
                    .addManufacturerData(testManufacturer, visitMarker(visit)).build()
                advertiser.startAdvertising(settings, data, callback)
                val subscription = try {
                    check(advertising.poll(12, SECONDS) == 0) { "Test advertisement did not start" }
                    Log.i("OpenBridgeBleProbe", "Virtual peripheral ready for visit ${visit + 1}")
                    checkNotNull(subscriptions.poll(40, SECONDS)) { "No subscription received" }
                } finally {
                    advertiser.stopAdvertising(callback)
                }
                val confirm = characteristic == indication
                val expectedValue = if (confirm) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                    else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                check(subscription.descriptor == configurationId && subscription.characteristic == characteristic.uuid)
                check(subscription.value.contentEquals(expectedValue))
                for (payload in payloads[visit]) {
                    characteristic.value = payload
                    check(server.notifyCharacteristicChanged(subscription.device, characteristic, confirm))
                    check(delivery.poll(8, SECONDS) == BluetoothGatt.GATT_SUCCESS) { "Test sample was not sent" }
                }
                check(disconnected.poll(15, SECONDS) == subscription.device) { "Inspector did not release the link" }
            }
        } finally {
            serviceServer = null
            server.close()
        }
    }

    @Volatile private var serviceServer: android.bluetooth.BluetoothGattServer? = null

    private data class Subscription(val device: BluetoothDevice, val descriptor: UUID,
        val characteristic: UUID, val value: ByteArray)

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        runner.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private companion object {
        const val testManufacturer = 0xffff
        fun visitMarker(visit: Int) = byteArrayOf((visit + 1).toByte())
        val serviceId: UUID = UUID.fromString("742a547c-9590-42ad-b544-6617841678d1")
        val notifyId: UUID = UUID.fromString("742a547c-9590-42ad-b544-6617841678d2")
        val indicateId: UUID = UUID.fromString("742a547c-9590-42ad-b544-6617841678d3")
        val configurationId: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        val payloads = listOf(listOf(byteArrayOf(1, 42), byteArrayOf(1, 42), byteArrayOf(2, 17)),
            listOf(byteArrayOf(1, 42), byteArrayOf(3, 16)))
    }
}
