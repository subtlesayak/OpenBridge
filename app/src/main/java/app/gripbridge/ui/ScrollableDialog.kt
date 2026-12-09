package app.gripbridge.ui

import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Keeps form actions in view when the normal dialog has too little room for its content. */
internal class ScrollableDialog(
    activity: AppCompatActivity,
    ui: UiKit,
    body: LinearLayout,
    title: String? = null,
    closeLabel: String = "Cancel",
    saveLabel: String? = null,
) {
    private val fullHeight = activity.resources.configuration.run {
        screenWidthDp <= 320 || screenHeightDp < 480 || fontScale >= 1.3f
    }
    private val scroll = ScrollView(activity).apply { addView(body) }
    private val compactSave = saveLabel?.takeIf { fullHeight }?.let { ui.action(it, primary = true) { } }
    private val dialog: AppCompatDialog = if (fullHeight) AppCompatDialog(activity).apply {
        supportRequestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.setBackgroundDrawable(ColorDrawable(ui.tone.background))
        setCanceledOnTouchOutside(false)
        val root = ui.column()
        if (title != null) {
            root.accessibilityPaneTitle = title
            val heading = ui.text(title, UiKit.Type.section, bold = true).apply { isAccessibilityHeading = true }
            body.addView(heading, 0, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ui.dp(12) })
        }
        scroll.isScrollbarFadingEnabled = false
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        val footer = ui.column().apply {
            setBackgroundColor(ui.tone.surface)
            setPaddingRelative(ui.dp(16), 0, ui.dp(16), ui.dp(8))
        }
        val close = ui.action(closeLabel, onClick = ::dismiss)
        if (compactSave == null) ui.add(footer, close, 8) else ui.row(footer, close, compactSave)
        ui.add(root, footer)
        setContentView(root)
    } else MaterialAlertDialogBuilder(activity).setTitle(title).setView(scroll)
        .setNegativeButton(closeLabel, null).apply {
            if (saveLabel != null) setPositiveButton(saveLabel, null)
        }.create()

    val isShowing get() = dialog.isShowing
    val saveButton: Button get() = checkNotNull(compactSave ?: (dialog as? AlertDialog)?.getButton(AlertDialog.BUTTON_POSITIVE))

    fun show() {
        dialog.show()
        if (fullHeight) dialog.window?.apply {
            setLayout(MATCH_PARENT, MATCH_PARENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    fun setOnDismissListener(listener: () -> Unit) = dialog.setOnDismissListener { listener() }

    fun dismiss() = dialog.dismiss()
}

internal fun <T> showChoiceDialog(
    activity: AppCompatActivity,
    ui: UiKit,
    title: String,
    choices: List<T>,
    label: (T) -> String,
    onSelect: (T) -> Unit,
) {
    val body = ui.column().apply { setPaddingRelative(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(16)) }
    val dialog = ScrollableDialog(activity, ui, body, title = title)
    for (choice in choices) ui.add(body, ui.action(label(choice)) {
        dialog.dismiss()
        onSelect(choice)
    }, 4)
    dialog.show()
}
