package app.gripbridge.ui

import android.bluetooth.BluetoothGattCharacteristic
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import app.gripbridge.interop.AndroidBleInspector
import app.gripbridge.interop.BleSample
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal class BleInspectorPanel(private val activity: AppCompatActivity, private val ui: UiKit) {
    private val handler = Handler(Looper.getMainLooper())
    private var dialog: AlertDialog? = null
    private var session: AndroidBleInspector? = null
    private var render: (() -> Unit)? = null
    private val refresh = object : Runnable {
        override fun run() {
            val update = render ?: return
            update()
            handler.postDelayed(this, 500)
        }
    }

    fun show() {
        close()
        val inspector = AndroidBleInspector(activity)
        session = inspector
        val content = content()
        val status = ui.text("", secondary = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        ui.add(content, ui.text("Use this on a device you’re setting up. The scan runs for 12 seconds. Observations stay in this dialog.", secondary = true))
        ui.add(content, status, 12)
        val scan = ui.action("Stop scan") {
            if (inspector.scanning) inspector.stopScan() else inspector.scan()
        }
        ui.add(content, scan, 4)
        val rows = ui.column()
        ui.add(content, rows, 8)
        var devices = emptyList<AndroidBleInspector.Observation>()
        render = {
            if (status.text != inspector.status) status.text = inspector.status
            scan.text = if (inspector.scanning) "Stop scan" else "Scan again"
            val current = inspector.nearby
            if (current != devices) {
                devices = current
                rows.removeAllViews()
                current.forEachIndexed { index, device ->
                    ui.add(rows, ui.action("${device.label} · Device ${index + 1}") { details(inspector, device) }, 4)
                }
            }
        }
        open("Bluetooth inspector", content)
        inspector.scan()
        handler.post(refresh)
    }

    private fun details(inspector: AndroidBleInspector, device: AndroidBleInspector.Observation) {
        inspector.stopScan("Select Read services to open a Bluetooth connection.")
        val content = content()
        val advertisement = device.result.scanRecord
        ui.add(content, ui.text("Advertisement", bold = true))
        ui.add(content, ui.text("Signal ${device.result.rssi} dBm", secondary = true))
        advertisement?.serviceUuids.orEmpty().forEach { uuid ->
            ui.add(content, ui.text(uuid.toString(), UiKit.Type.small, secondary = true))
        }
        val manufacturerData = advertisement?.manufacturerSpecificData
        if (manufacturerData != null) {
            for (index in 0 until manufacturerData.size()) {
                val id = manufacturerData.keyAt(index)
                val bytes = manufacturerData.valueAt(index).size
                ui.add(content, ui.text("Manufacturer %04X · %d bytes".format(id, bytes), UiKit.Type.small, secondary = true))
            }
        }
        for ((service, value) in advertisement?.serviceData.orEmpty()) {
            ui.add(content, ui.text("Service data · ${value.size} bytes\n$service", UiKit.Type.small, secondary = true))
        }
        ui.add(content, ui.text(sampleText(device.advertisements.snapshot(), "No advertisement payload received."), UiKit.Type.small, secondary = true), 4)
        if (!device.result.isConnectable) {
            ui.add(content, ui.text("This advertisement does not offer a connection.", secondary = true), 16)
            render = null
            open(device.label, content)
            return
        }
        val status = ui.text("", secondary = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val services = ui.column()
        val samples = ui.text("", UiKit.Type.small, secondary = true)
        ui.add(content, ui.text("Services and notifications", bold = true), 20)
        ui.add(content, status, 4)
        var disconnectShown = false
        val read = ui.action("Read services") {
            if (disconnectShown) inspector.disconnect() else inspector.inspect(device)
            render?.invoke()
        }
        ui.add(content, read, 4)
        ui.add(content, samples, 8)
        ui.add(content, services, 8)
        var previous = emptyList<BluetoothGattCharacteristic>()
        var notificationButtons = emptyList<View>()
        render = {
            if (status.text != inspector.status) status.text = inspector.status
            if (disconnectShown != inspector.inspecting) {
                disconnectShown = inspector.inspecting
                read.text = if (disconnectShown) "Disconnect" else "Read services"
            }
            if (previous != inspector.characteristics) {
                previous = inspector.characteristics
                services.removeAllViews()
                notificationButtons = buildList {
                    for ((service, characteristics) in previous.groupBy { it.service }) {
                        ui.add(services, ui.text(service.uuid.toString(), UiKit.Type.small, bold = true), 12)
                        for (characteristic in characteristics) {
                            ui.add(services, ui.text(characteristicLabel(characteristic), UiKit.Type.small, secondary = true), 4)
                            if (inspector.supportsNotifications(characteristic)) {
                                val listen = ui.action("Watch notifications") { inspector.listen(characteristic) }
                                add(listen)
                                ui.add(services, listen, 4)
                            }
                        }
                    }
                }
                if (notificationButtons.isNotEmpty() && !inspector.canListen) {
                    ui.add(services, ui.text("Notification observation is available for unpaired devices.", secondary = true), 8)
                }
            }
            notificationButtons.forEach { it.isEnabled = inspector.canListen && !inspector.listening }
            val observations = sampleText(inspector.samples, "")
            if (samples.text != observations) samples.text = observations
            samples.visibility = if (observations.isBlank()) View.GONE else View.VISIBLE
        }
        open(device.label, content)
        handler.removeCallbacks(refresh)
        handler.post(refresh)
    }

    private fun content() = ui.column().apply { setPaddingRelative(ui.dp(24), ui.dp(4), ui.dp(24), ui.dp(16)) }

    private fun open(title: String, body: View) {
        val previous = dialog
        dialog = null
        previous?.dismiss()
        val scroll = ScrollView(activity).apply { addView(body) }
        dialog = MaterialAlertDialogBuilder(activity).setTitle(title).setView(scroll)
            .setNegativeButton("Close", null).create().also { window ->
                window.setOnDismissListener { if (dialog === window) close() }
                window.show()
            }
    }

    fun close() {
        handler.removeCallbacks(refresh)
        render = null
        val previous = dialog
        dialog = null
        previous?.dismiss()
        session?.close()
        session = null
    }

    private fun sampleText(samples: List<BleSample>, empty: String) =
        if (samples.isEmpty()) empty else samples.joinToString("\n") {
            "${it.signature} · ${it.bytes} bytes · ${it.occurrences} observed"
        }

    private fun characteristicLabel(characteristic: BluetoothGattCharacteristic): String {
        val properties = listOf(
            BluetoothGattCharacteristic.PROPERTY_READ to "Read",
            BluetoothGattCharacteristic.PROPERTY_WRITE to "Write",
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE to "Write without response",
            BluetoothGattCharacteristic.PROPERTY_NOTIFY to "Notify",
            BluetoothGattCharacteristic.PROPERTY_INDICATE to "Indicate",
        ).mapNotNull { (flag, label) -> label.takeIf { characteristic.properties and flag != 0 } }
        return "${characteristic.uuid}\n${properties.joinToString(" · ")}"
    }
}
