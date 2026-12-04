package app.gripbridge.mic

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.SystemClock
import java.util.concurrent.locks.ReentrantLock

internal class DjiMicUsb(private val manager: UsbManager) {
    data class Reading(val identity: DjiMicUsbProtocol.Identity, val status: DjiMicUsbProtocol.Status)
    data class Result(
        val reading: Reading? = null,
        val message: String = "",
        val confirmed: Boolean = false,
        val unconfirmed: Boolean = false,
    )
    data class Change(
        val identity: DjiMicUsbProtocol.Identity,
        val enabled: Boolean,
        val isCurrent: () -> Boolean = { true },
    )

    fun attached(): List<UsbDevice> = manager.deviceList.values.filter {
        DjiMicUsbProtocol.port(it.vendorId, it.productId) != null
    }.sortedBy { it.deviceId }

    fun available(device: UsbDevice) =
        DjiMicUsbProtocol.port(device.vendorId, device.productId) != null &&
            manager.deviceList[device.deviceName] == device && manager.hasPermission(device)

    fun read(device: UsbDevice, change: Change? = null, deadline: Long = Long.MAX_VALUE): Result {
        if (!operation.tryLock()) return Result(message = "Another USB microphone request is running.")
        try {
            return exchangeWithDevice(device, change, deadline)
        } finally {
            operation.unlock()
        }
    }

    private fun exchangeWithDevice(device: UsbDevice, change: Change?, deadline: Long): Result {
        if (change != null && !change.isCurrent())
            return Result(message = "The receiver connection changed. Read status and try again.")
        val port = DjiMicUsbProtocol.port(device.vendorId, device.productId)
            ?: return Result(message = "This receiver is unsupported.")
        if (!available(device)) return Result(message = "The receiver disconnected or USB access ended.")
        val control = (0 until device.interfaceCount).map(device::getInterface).singleOrNull {
            it.id == port.interfaceId && it.alternateSetting == port.alternate &&
                it.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC
        } ?: return Result(message = "The receiver control interface is unavailable.")
        val endpoints = (0 until control.endpointCount).map(control::getEndpoint)
        fun endpoint(direction: Int) = endpoints.singleOrNull {
            it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.endpointNumber == port.endpoint && it.direction == direction
        }
        val input = endpoint(UsbConstants.USB_DIR_IN)
            ?: return Result(message = "The receiver status endpoint is unavailable.")
        val output = endpoint(UsbConstants.USB_DIR_OUT)
            ?: return Result(message = "The receiver command endpoint is unavailable.")
        val connection = manager.openDevice(device)
            ?: return Result(message = "Couldn’t open the USB receiver.")
        try {
            if (!connection.claimInterface(control, false)) return Result(message = "The receiver control interface is busy.")
            try {
                if (port.alternate != 0 && !connection.setInterface(control))
                    return Result(message = "Couldn’t select the receiver control interface.")
                return exchangeMicStatus(
                    change, deadline, SystemClock::elapsedRealtime,
                    available = { available(device) },
                    read = { buffer, wait -> connection.bulkTransfer(input, buffer, buffer.size, wait) },
                    write = { request, wait -> connection.bulkTransfer(output, request, request.size, wait) },
                )
            } finally {
                connection.releaseInterface(control)
            }
        } finally {
            connection.close()
        }
    }

    private companion object {
        val operation = ReentrantLock()
    }
}

internal fun exchangeMicStatus(
    change: DjiMicUsb.Change?,
    deadline: Long,
    now: () -> Long,
    available: () -> Boolean,
    read: (buffer: ByteArray, waitMs: Int) -> Int,
    write: (request: ByteArray, waitMs: Int) -> Int,
): DjiMicUsb.Result {
    val reader = DjiMicUsbProtocol.Reader()
    val isCurrent = change?.isCurrent ?: { true }
    fun linkCurrent() = isCurrent() && available()
    fun readUntil(accept: (DjiMicUsb.Reading) -> Boolean) = readMicStatusUntil(
        reader, deadline, now, ::linkCurrent, transfer = read, accept = accept,
    )
    val changed = DjiMicUsb.Result(message = "The receiver connection changed. Read status and try again.")
    if (!linkCurrent()) return changed
    val before = readUntil { true }
    if (!linkCurrent()) return changed
    if (before == null) return DjiMicUsb.Result(message = "No supported receiver status was reported.")
    if (change == null) return DjiMicUsb.Result(before, "Receiver status read over USB.")
    if (before.identity.serial.isBlank() || before.identity != change.identity)
        return DjiMicUsb.Result(before, "The receiver identity changed or could not be verified. Read status and try again.")
    if (before.status.clippingControl == change.enabled)
        return DjiMicUsb.Result(before, "Receiver already reports this setting.", confirmed = true)
    val request = DjiMicUsbProtocol.clippingCommand(0, change.enabled)
    if (!linkCurrent()) return changed
    val remaining = (deadline - now()).coerceIn(0L, 500L).toInt()
    if (remaining == 0 || Thread.currentThread().isInterrupted)
        return DjiMicUsb.Result(message = "The microphone request expired before sending.")
    if (!linkCurrent()) return changed
    if (write(request, remaining) != request.size)
        return DjiMicUsb.Result(message = "USB write incomplete. Read the receiver again before retrying.", unconfirmed = true)
    reader.beginReadback()
    val confirmed = readUntil {
        it.identity == before.identity && it.status.clippingControl == change.enabled
    }
    if (!linkCurrent())
        return DjiMicUsb.Result(message = "The receiver connection changed after sending. Read status before retrying.", unconfirmed = true)
    if (confirmed == null)
        return DjiMicUsb.Result(message = "Clipping control was sent. The receiver did not confirm the change.", unconfirmed = true)
    return DjiMicUsb.Result(confirmed, "Clipping control confirmed by fresh receiver status.", confirmed = true)
}

internal fun readMicStatusUntil(
    reader: DjiMicUsbProtocol.Reader,
    requestDeadline: Long,
    now: () -> Long,
    isCurrent: () -> Boolean,
    transfer: (buffer: ByteArray, waitMs: Int) -> Int,
    accept: (DjiMicUsb.Reading) -> Boolean,
): DjiMicUsb.Reading? {
    val deadline = minOf(requestDeadline, now() + 3_000)
    val buffer = ByteArray(1_024)
    while (!Thread.currentThread().isInterrupted && isCurrent()) {
        val remaining = (deadline - now()).coerceAtMost(150).toInt()
        if (remaining <= 0) break
        val count = transfer(buffer, remaining)
        if (!isCurrent() || Thread.currentThread().isInterrupted || now() >= deadline) break
        if (count <= 0) continue
        reader.accept(buffer, count)
        val identity = reader.identity ?: continue
        val status = reader.status ?: continue
        val reading = DjiMicUsb.Reading(identity, status)
        if (accept(reading)) return reading
    }
    return null
}
