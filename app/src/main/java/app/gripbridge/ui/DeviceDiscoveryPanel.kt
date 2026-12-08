package app.gripbridge.ui

import android.os.SystemClock
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import app.gripbridge.interop.DeviceRef
import app.gripbridge.interop.DeviceRole
import app.gripbridge.interop.DiscoveredDevice
import app.gripbridge.interop.discoveredFor
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Hosts one discovery screen for each role. Setup still belongs to individual adapters. */
internal class DeviceDiscoveryPanel<Setup>(private val activity: AppCompatActivity, private val ui: UiKit) {
    private var dialog: AlertDialog? = null
    private var update: (() -> Unit)? = null

    fun show(
        role: DeviceRole,
        read: () -> List<DiscoveredDevice<Setup>>,
        registered: (DeviceRef) -> Boolean,
        select: (DiscoveredDevice<Setup>) -> Unit,
        guides: List<Pair<String, () -> Unit>>,
    ) {
        close()
        val content = ui.column().apply { setPaddingRelative(ui.dp(24), ui.dp(4), ui.dp(24), ui.dp(16)) }
        val results = ui.column()
        val scroll = ScrollView(activity).apply { addView(content) }
        ui.add(content, ui.text("Available now", bold = true))
        ui.add(content, results)
        ui.add(content, ui.text("Connection guides", bold = true), 16)
        for ((label, start) in guides) ui.add(content, ui.action(label) {
            close()
            start()
        }, 4)

        var previous: List<Pair<DiscoveredDevice<Setup>, Boolean>>? = null
        var lastRead: Long? = null
        update = refresh@{
            val now = SystemClock.uptimeMillis()
            if (lastRead?.let { now - it < 750 } == true) return@refresh
            lastRead = now
            val items = discoveredFor(role, read()).map { it to registered(it.ref) }
            if (items == previous) return@refresh
            previous = items
            results.removeAllViews()
            if (items.isEmpty()) {
                ui.add(results, ui.text("No matching devices found. Choose a connection guide to add one.", secondary = true))
            }
            for ((candidate, added) in items) {
                val status = if (added) " · Saved" else ""
                ui.add(results, ui.action("${candidate.label} · ${candidate.transport.label}$status") {
                    close()
                    select(candidate)
                }, 4)
            }
        }
        dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(if (role == DeviceRole.INPUT) "Find input devices" else "Find output devices")
            .setView(scroll)
            .setNegativeButton("Close", null)
            .create().also { window ->
                window.setOnDismissListener {
                    if (dialog === window) {
                        update = null
                        dialog = null
                    }
                }
                window.show()
            }
        refresh()
    }

    fun refresh() { update?.invoke() }

    fun close() {
        val opened = dialog
        dialog = null
        update = null
        opened?.dismiss()
    }
}
