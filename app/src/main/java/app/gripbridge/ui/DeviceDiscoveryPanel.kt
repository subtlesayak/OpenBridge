package app.gripbridge.ui

import android.os.SystemClock
import android.view.View
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import app.gripbridge.interop.DeviceDiscoverySession
import app.gripbridge.interop.DeviceRef
import app.gripbridge.interop.DeviceRole
import app.gripbridge.interop.DeviceSearch
import app.gripbridge.interop.DiscoveredDevice
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Hosts one discovery screen for each role. Setup still belongs to individual adapters. */
internal class DeviceDiscoveryPanel<Setup>(private val activity: AppCompatActivity, private val ui: UiKit) {
    data class Scan<Setup>(val label: String, val progress: String, val start: () -> DeviceSearch<Setup>?)

    private var dialog: AlertDialog? = null
    private var session: DeviceDiscoverySession<Setup>? = null
    private var update: ((Boolean) -> Unit)? = null

    fun show(
        role: DeviceRole,
        read: () -> List<DiscoveredDevice<Setup>>,
        registered: (DeviceRef) -> Boolean,
        select: (DiscoveredDevice<Setup>) -> Boolean,
        guides: List<Pair<String, () -> Unit>>,
        scans: List<Scan<Setup>> = emptyList(),
        scanImmediately: Boolean = false,
    ) {
        close()
        val discovery = DeviceDiscoverySession(role, read).also { session = it }
        val content = ui.column().apply { setPaddingRelative(ui.dp(24), ui.dp(4), ui.dp(24), ui.dp(16)) }
        val results = ui.column()
        val scroll = ScrollView(activity).apply { addView(content) }
        ui.add(content, ui.text("Available now", bold = true))
        var activeScan: Scan<Setup>? = null
        val scanButtons = scans.associateWith { option ->
            ui.action(option.label) {
                if (activeScan === option && discovery.snapshot().searching) {
                    discovery.stop()
                } else {
                    activeScan = option
                    discovery.start(option.start)
                }
                update?.invoke(true)
            }.also { ui.add(content, it, 4) }
        }
        val scanStatus = ui.text("", secondary = true).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        ui.add(content, scanStatus)
        ui.add(content, results)
        ui.add(content, ui.text("Connection guides", bold = true), 16)
        for ((label, start) in guides) ui.add(content, ui.action(label) {
            close()
            start()
        }, 4)

        var previous: List<Pair<DiscoveredDevice<Setup>, Boolean>>? = null
        var lastRead: Long? = null
        update = refresh@{ force ->
            val now = SystemClock.uptimeMillis()
            if (!force && lastRead?.let { now - it < 750 } == true) return@refresh
            lastRead = now
            val snapshot = discovery.snapshot()
            for ((option, button) in scanButtons) {
                val label = if (activeScan === option && snapshot.searching) "Stop search" else option.label
                if (button.text.toString() != label) button.text = label
            }
            val message = if (snapshot.searching) activeScan?.progress.orEmpty() else snapshot.message.orEmpty()
            if (scanStatus.text.toString() != message) scanStatus.text = message
            scanStatus.visibility = if (message.isEmpty()) View.GONE else View.VISIBLE
            val items = snapshot.devices.map { it to registered(it.ref) }
            if (items == previous) return@refresh
            previous = items
            results.removeAllViews()
            if (items.isEmpty() && !snapshot.searching) {
                ui.add(results, ui.text("No matching devices found. Choose a connection guide to add one.", secondary = true))
            }
            val names = items.groupingBy { it.first.label }.eachCount()
            for ((candidate, added) in items) {
                val status = if (added) " · Saved" else ""
                val label = if (names.getValue(candidate.label) < 2) candidate.label
                    else "${candidate.label} · ${candidate.ref.storageKey().takeLast(4)}"
                ui.add(results, ui.action("$label · ${candidate.transport.label}$status") {
                    discovery.stop()
                    val window = dialog
                    if (select(candidate) && dialog === window) close()
                    else update?.invoke(true)
                }, 4)
            }
        }
        dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(if (role == DeviceRole.INPUT) "Find input devices" else "Find output devices")
            .setView(scroll)
            .setNegativeButton("Close", null)
            .create().also { window ->
                window.setOnDismissListener {
                    if (dialog === window) close()
                }
                window.show()
            }
        if (scanImmediately) scans.firstOrNull()?.let {
            activeScan = it
            discovery.start(it.start)
        }
        update?.invoke(true)
    }

    fun refresh() { update?.invoke(false) }

    fun pause() {
        session?.close()
        update?.invoke(true)
    }

    fun close() {
        val opened = dialog
        dialog = null
        update = null
        session?.close()
        session = null
        opened?.dismiss()
    }
}
