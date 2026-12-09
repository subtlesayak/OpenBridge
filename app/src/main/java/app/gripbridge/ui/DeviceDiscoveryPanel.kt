package app.gripbridge.ui

import android.os.SystemClock
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import app.gripbridge.interop.AdapterId
import app.gripbridge.interop.DeviceDirectory
import app.gripbridge.interop.DeviceDiscoverySession
import app.gripbridge.interop.DeviceRole
import app.gripbridge.interop.DeviceSearch
import app.gripbridge.interop.DiscoveredDevice

/** Hosts one discovery screen for each role. Setup still belongs to individual adapters. */
internal class DeviceDiscoveryPanel(private val activity: AppCompatActivity, private val ui: UiKit) {
    data class Scan(
        val adapter: AdapterId,
        val label: String,
        val progress: String,
        val start: (isCurrent: () -> Boolean, resume: () -> Unit) -> DeviceSearch?,
    )
    data class Access(val label: String, val message: String, val request: () -> Unit)

    private var dialog: ScrollableDialog? = null
    private var session: DeviceDiscoverySession? = null
    private var update: ((Boolean) -> Unit)? = null

    fun show(
        role: DeviceRole,
        read: () -> List<DiscoveredDevice>,
        registered: () -> DeviceDirectory?,
        select: (DiscoveredDevice) -> Boolean,
        guides: List<Pair<String, () -> Unit>>,
        scans: List<Scan> = emptyList(),
        openScan: AdapterId? = null,
        access: () -> Access? = { null },
    ) {
        close()
        val discovery = DeviceDiscoverySession(role, read).also { session = it }
        val content = ui.column().apply { setPaddingRelative(ui.dp(24), ui.dp(4), ui.dp(24), ui.dp(16)) }
        val results = ui.column()
        ui.add(content, ui.text("Available now", bold = true))
        val accessMessage = ui.text("", UiKit.Type.small, secondary = true)
            .apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        val accessButton = ui.action("") { access()?.request?.invoke() }
        ui.add(content, accessMessage, 4)
        ui.add(content, accessButton, 4)
        var activeScan: Scan? = null
        var requestId = 0
        fun startScan(option: Scan) {
            activeScan = option
            val requested = ++requestId
            fun isCurrent() = session === discovery && dialog?.isShowing == true && requested == requestId
            discovery.start(option.adapter) {
                option.start(::isCurrent) {
                    if (isCurrent()) startScan(option)
                }
            }
            update?.invoke(true)
        }
        val scanButtons = scans.associateWith { option ->
            ui.action(option.label) {
                if (activeScan === option && discovery.snapshot().searching) {
                    requestId++
                    discovery.stop()
                    update?.invoke(true)
                } else {
                    startScan(option)
                }
            }.also { ui.add(content, it, 4) }
        }
        val scanStatus = ui.text("", secondary = true).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        ui.add(content, scanStatus)
        val empty = ui.text("No devices to add yet. Search or choose a connection guide.", secondary = true)
            .apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        ui.add(content, empty)
        ui.add(content, results)
        ui.add(content, ui.text("Connection guides", bold = true), 16)
        for ((label, start) in guides) ui.add(content, ui.action(label) {
            close()
            start()
        }, 4)

        var previous: List<Pair<DiscoveredDevice, Boolean>>? = null
        var lastRead: Long? = null
        update = refresh@{ force ->
            val now = SystemClock.uptimeMillis()
            if (!force && lastRead?.let { now - it < 750 } == true) return@refresh
            lastRead = now
            val snapshot = discovery.snapshot()
            val requiredAccess = access()
            val accessText = requiredAccess?.message.orEmpty()
            if (accessMessage.text.toString() != accessText) accessMessage.text = accessText
            accessMessage.visibility = if (requiredAccess != null) View.VISIBLE else View.GONE
            accessButton.visibility = accessMessage.visibility
            if (requiredAccess != null && accessButton.text.toString() != requiredAccess.label) accessButton.text = requiredAccess.label
            for ((option, button) in scanButtons) {
                val label = if (activeScan === option && snapshot.searching) "Stop search" else option.label
                if (button.text.toString() != label) button.text = label
            }
            val message = if (snapshot.searching) activeScan?.progress.orEmpty() else snapshot.message.orEmpty()
            if (scanStatus.text.toString() != message) scanStatus.text = message
            scanStatus.visibility = if (message.isEmpty()) View.GONE else View.VISIBLE
            val directory = if (snapshot.devices.isEmpty()) null else registered()
            val items = snapshot.devices.map { it to (directory?.get(it.ref) != null) }
            empty.visibility = if (items.isEmpty() && !snapshot.searching && requiredAccess == null && message.isEmpty())
                View.VISIBLE else View.GONE
            if (items == previous) return@refresh
            previous = items
            results.removeAllViews()
            val names = items.groupingBy { it.first.label }.eachCount()
            for ((candidate, added) in items) {
                val status = if (added) " · Saved" else ""
                val label = if (names.getValue(candidate.label) < 2) candidate.label
                    else "${candidate.label} · ${candidate.ref.storageKey().takeLast(4)}"
                ui.add(results, ui.action("$label · ${candidate.transport.label}$status") {
                    requestId++
                    discovery.stop()
                    val window = dialog
                    if (select(candidate) && dialog === window) close()
                    else update?.invoke(true)
                }, 4)
            }
        }
        val title = if (role == DeviceRole.INPUT) "Find input devices" else "Find output devices"
        val window = ScrollableDialog(activity, ui, content, title = title, closeLabel = "Close")
        dialog = window
        window.setOnDismissListener { if (dialog === window) close() }
        window.show()
        if (openScan != null) scans.firstOrNull { it.adapter == openScan }?.let(::startScan)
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
