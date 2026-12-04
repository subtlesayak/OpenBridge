package app.gripbridge.remote

import android.app.Activity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import androidx.core.widget.doAfterTextChanged
import app.gripbridge.ui.UiKit
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal data class PairedDeviceChoice(val address: String, val name: String)

internal fun pairedDeviceMatches(
    devices: List<PairedDeviceChoice>,
    selectedAddress: String?,
    query: String,
): List<PairedDeviceChoice> {
    val search = query.trim()
    return devices.filter { it.name.contains(search, ignoreCase = true) }
        .sortedWith(compareBy<PairedDeviceChoice> { it.address != selectedAddress }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
}

internal fun MaterialAlertDialogBuilder.setPairedDeviceChoices(
    activity: Activity,
    ui: UiKit,
    choices: List<PairedDeviceChoice>,
    selectedAddress: String?,
    onSelected: (PairedDeviceChoice) -> Unit,
) {
    val content = ui.column().apply {
        setPaddingRelative(ui.dp(24), ui.dp(8), ui.dp(24), 0)
    }
    val search = EditText(activity).apply {
        hint = "Search by device name"
        setSingleLine()
        visibility = if (choices.size > 5) View.VISIBLE else View.GONE
    }
    val list = ListView(activity)
    val empty = ui.text("No matching devices", secondary = true).apply {
        visibility = View.GONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    val rows = FrameLayout(activity).apply {
        addView(list, FrameLayout.LayoutParams(-1, -1))
        addView(empty, FrameLayout.LayoutParams(-1, -2))
    }
    val maxRows = minOf(6, choices.size)
    val rowHeight = (56 * activity.resources.configuration.fontScale).toInt().coerceAtLeast(56)
    val maxHeight = (activity.resources.configuration.screenHeightDp / 2).coerceAtMost(336)
    content.addView(search, LinearLayout.LayoutParams(-1, -2))
    content.addView(rows, LinearLayout.LayoutParams(-1, ui.dp(minOf(maxRows * rowHeight, maxHeight))))
    var matching: List<PairedDeviceChoice> = emptyList()
    fun render(query: String) {
        matching = pairedDeviceMatches(choices, selectedAddress, query)
        list.adapter = ui.choices(matching.map {
            if (it.address == selectedAddress) "${it.name} · Selected" else it.name
        })
        empty.visibility = if (matching.isEmpty()) View.VISIBLE else View.GONE
    }
    render("")
    search.doAfterTextChanged { render(it?.toString().orEmpty()) }
    setView(content)
    val dialog = create()
    list.setOnItemClickListener { _, _, row, _ ->
        val item = matching.getOrNull(row) ?: return@setOnItemClickListener
        dialog.dismiss()
        onSelected(item)
    }
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
    dialog.show()
}
