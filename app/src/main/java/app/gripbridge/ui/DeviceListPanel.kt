package app.gripbridge.ui

import android.view.View
import android.widget.LinearLayout
import app.gripbridge.interop.Device
import app.gripbridge.interop.DeviceId

internal class DeviceListPanel(
    private val ui: UiKit,
    parent: LinearLayout,
    private val open: (DeviceId) -> Unit,
) {
    private val list = ui.column()
    private val empty = ui.text("Tap + to find and add a device.", secondary = true)
    private var entries = emptyList<Pair<DeviceId, String>>()
    private var rows = emptyList<android.widget.Button>()

    init {
        ui.add(parent, empty, 6)
        ui.add(parent, list)
    }

    fun render(devices: List<Device>, status: (Device) -> String) {
        val titles = devices.groupingBy { it.label }.eachCount()
        val labels = devices.map {
            val label = if (titles.getValue(it.label) > 1) "${it.label} · ${it.id.value.takeLast(4)}" else it.label
            it.id to label
        }
        if (entries != labels) {
            entries = labels
            list.removeAllViews()
            rows = labels.map { (id, label) ->
                ui.action(label) { open(id) }.also { ui.add(list, it, 4) }
            }
        }
        empty.visibility = if (devices.isEmpty()) View.VISIBLE else View.GONE
        for ((index, row) in rows.withIndex()) {
            val label = labels[index].second
            val detail = status(devices[index])
            val text = if (detail.isBlank()) label else "$label\n$detail"
            if (row.text.toString() != text) row.text = text
        }
    }
}
