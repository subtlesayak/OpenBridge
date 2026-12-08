package app.gripbridge.ui

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import app.gripbridge.interop.ActionCapability
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Keeps one contextual panel mounted and leaves device-specific callbacks with its adapter. */
internal class DeviceDetailPanel(
    private val activity: AppCompatActivity,
    private val ui: UiKit,
    parent: LinearLayout,
    close: () -> Unit,
) {
    private val root = ui.column().apply { visibility = View.GONE }
    private val heading = ui.text("", UiKit.Type.section, bold = true).apply { isAccessibilityHeading = true }
    private val message = ui.text("", secondary = true)
    private val links = ui.column()
    private val host = ui.column()
    private var operations = emptyList<ActionCapability>()
    private var currentLinks = emptyList<Pair<String, () -> Unit>>()
    private val actions = ui.action("Available actions", onClick = ::showActions)

    init {
        ui.add(parent, root)
        ui.add(root, ui.action("Back to devices", onClick = close), 4)
        ui.add(root, heading, 8)
        ui.add(root, message, 4)
        ui.add(root, actions, 8)
        ui.add(root, links)
        ui.add(root, host, 8)
    }

    fun render(
        label: String,
        status: String,
        operations: List<ActionCapability> = emptyList(),
        buttons: List<Pair<String, () -> Unit>> = emptyList(),
        content: View? = null,
    ) {
        root.visibility = View.VISIBLE
        if (heading.text.toString() != label) heading.text = label
        if (message.text.toString() != status) message.text = status
        message.visibility = if (status.isBlank()) View.GONE else View.VISIBLE
        this.operations = operations
        actions.visibility = if (operations.isEmpty()) View.GONE else View.VISIBLE
        val labels = buttons.map { it.first }
        if (labels != currentLinks.map { it.first }) {
            links.removeAllViews()
            for ((index, title) in labels.withIndex()) {
                ui.add(links, ui.action(title) { currentLinks.getOrNull(index)?.second?.invoke() }, 4)
            }
        }
        currentLinks = buttons
        if (host.getChildAt(0) !== content) {
            host.removeAllViews()
            if (content != null) {
                (content.parent as? ViewGroup)?.removeView(content)
                ui.add(host, content)
            }
        }
    }

    fun clear() {
        root.visibility = View.GONE
        host.removeAllViews()
        links.removeAllViews()
        currentLinks = emptyList()
        operations = emptyList()
    }

    private fun showActions() {
        if (operations.isEmpty()) return
        val content = ui.column().apply { setPaddingRelative(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(16)) }
        for (action in operations) {
            val label = if (action.requiresConfiguration) "${action.label} · Requires setup" else action.label
            ui.add(content, ui.text(label), 6)
        }
        MaterialAlertDialogBuilder(activity).setTitle("Available actions")
            .setView(ScrollView(activity).apply { addView(content) })
            .setPositiveButton("Done", null).show()
    }
}
