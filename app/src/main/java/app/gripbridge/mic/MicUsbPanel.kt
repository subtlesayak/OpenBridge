package app.gripbridge.mic

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.gripbridge.BridgeService
import app.gripbridge.ui.UiKit
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.concurrent.Executors

internal class MicUsbPanel(
    private val activity: AppCompatActivity,
    ui: UiKit,
    parent: LinearLayout,
    private val bridge: () -> BridgeService?,
) : DefaultLifecycleObserver {
    private val manager = activity.getSystemService(UsbManager::class.java)
    private val usb = manager?.let(::DjiMicUsb)
    private val worker = Executors.newSingleThreadExecutor()
    private val permissionAction = "${activity.packageName}.MIC_USB_PERMISSION"
    private val card = ui.card(parent, "DJI microphone")
    val setupView get() = card.parent as View
    private val status = ui.text("", secondary = true).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val read = ui.action("Read USB receiver") { chooseReceiver() }
    private val clipping = ui.action("Clipping control") { chooseClippingControl() }
    private var selected: UsbDevice? = null
    @Volatile private var selectionEpoch = 0L
    private var requesting: UsbDevice? = null
    private var reading: DjiMicUsb.Reading? = null
    private var busy = false
    private var message = ""
    private var setupRequested = false
    private val usbEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                val detached = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                if (detached != null && selected == detached) clearSelection()
                render()
                return
            }
            if (intent.action != permissionAction) return
            val pending = requesting ?: return
            requesting = null
            if (manager?.hasPermission(pending) == true && pending in usb?.attached().orEmpty()) {
                readReceiver(pending)
            } else {
                message = "USB access was not granted, or the receiver disconnected."
                render()
            }
        }
    }

    init {
        ui.add(card, status)
        ui.add(card, read, 8)
        ui.add(card, clipping, 8)
        clipping.visibility = View.GONE
        activity.lifecycle.addObserver(this)
        ContextCompat.registerReceiver(activity, usbEvents, IntentFilter(permissionAction).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        },
            ContextCompat.RECEIVER_NOT_EXPORTED)
        render()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        activity.unregisterReceiver(usbEvents)
        clearSelection()
        worker.shutdownNow()
    }

    private fun clearSelection() {
        selectionEpoch++
        selected = null
        requesting = null
        reading = null
        message = ""
    }

    fun showSetup(requested: Boolean) {
        setupRequested = requested
        render()
    }

    private fun render() {
        val receivers = usb?.attached().orEmpty()
        val mic2Connected = manager?.deviceList?.values?.any {
            DjiMicUsbProtocol.isOriginalMic2Receiver(it.vendorId, it.productId)
        } == true
        (card.parent as View).visibility =
            if (setupRequested || receivers.isNotEmpty() || mic2Connected) View.VISIBLE else View.GONE
        if (requesting != null && requesting !in receivers) requesting = null
        if (selected != null && selected !in receivers) clearSelection()
        val current = reading
        val text = when {
            requesting != null -> "Waiting for USB access"
            busy -> "Reading receiver status…"
            current != null -> buildString {
                appendLine("${current.identity.name} · ${current.identity.firmware}")
                appendLine("Clipping control ${if (current.status.clippingControl) "on" else "off"}")
                for ((slot, transmitter) in current.status.transmitters) {
                    val details = listOfNotNull(
                        "Transmitter $slot",
                        transmitter.model,
                        "Low cut ${if (transmitter.lowCut) "on" else "off"}",
                        transmitter.gainDb?.let { "Gain $it dB" },
                        transmitter.recording?.let { if (it) "Recording" else "Not recording" },
                        transmitter.float32?.let { "32-bit float ${if (it) "on" else "off"}" },
                    )
                    appendLine(details.joinToString(" · "))
                }
                append(message)
            }.trimEnd()
            message.isNotBlank() -> message
            receivers.isEmpty() && mic2Connected -> "DJI Mic 2 receiver connected. USB settings control is unavailable."
            receivers.isEmpty() -> "Connect a compatible DJI receiver to the phone by USB."
            else -> "${receivers.size} USB receiver${if (receivers.size == 1) "" else "s"} detected"
        }
        if (status.text.toString() != text) status.text = text
        read.isEnabled = !busy && requesting == null && receivers.isNotEmpty()
        clipping.visibility = if (current == null || current.identity.serial.isBlank()) View.GONE else View.VISIBLE
        clipping.isEnabled = !busy && requesting == null
    }

    private fun chooseReceiver() {
        val receivers = usb?.attached().orEmpty()
        when (receivers.size) {
            0 -> render()
            1 -> accessReceiver(receivers.single())
            else -> MaterialAlertDialogBuilder(activity).setTitle("Choose USB receiver")
                .setItems(receivers.mapIndexed { index, device ->
                    "${index + 1}. ${device.productName ?: "DJI receiver"}"
                }.toTypedArray()) { _, index -> accessReceiver(receivers[index]) }
                .setNegativeButton("Cancel", null).show()
        }
    }

    private fun accessReceiver(device: UsbDevice) {
        if (busy || requesting != null || device !in usb?.attached().orEmpty()) return
        clearSelection()
        selected = device
        val host = manager ?: return
        if (host.hasPermission(device)) readReceiver(device) else {
            requesting = device
            val reply = PendingIntent.getBroadcast(activity, device.deviceId,
                Intent(permissionAction).setPackage(activity.packageName),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
            try {
                host.requestPermission(device, reply)
            } catch (_: RuntimeException) {
                requesting = null
                message = "Couldn’t request USB access."
            }
            render()
        }
    }

    private fun chooseClippingControl() {
        val device = selected ?: return
        val before = reading ?: return
        val epoch = selectionEpoch
        val enabled = !before.status.clippingControl
        val action = if (enabled) "Turn on" else "Turn off"
        MaterialAlertDialogBuilder(activity).setTitle("$action clipping control?")
            .setPositiveButton(action) { _, _ ->
                if (selectionEpoch == epoch && selected == device && reading === before &&
                    manager?.hasPermission(device) == true)
                    readReceiver(device, DjiMicUsb.Change(before.identity, enabled) { selectionEpoch == epoch })
            }.setNegativeButton("Cancel", null).show()
    }

    private fun readReceiver(device: UsbDevice, change: DjiMicUsb.Change? = null) {
        val link = usb ?: return
        if (busy) return
        val epoch = selectionEpoch
        busy = true
        render()
        worker.execute {
            val result = runCatching { link.read(device, change) }.getOrElse {
                DjiMicUsb.Result(message = "USB access ended. Reconnect the receiver and read status.")
            }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                busy = false
                if (selectionEpoch == epoch && selected == device && device in link.attached()) {
                    reading = result.reading
                    message = result.message
                    if (change == null) result.reading?.let { bridge()?.selectRoutineMic(device, it.identity) }
                }
                render()
            }
        }
    }
}
