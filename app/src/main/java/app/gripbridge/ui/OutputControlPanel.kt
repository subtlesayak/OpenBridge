package app.gripbridge.ui

import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import app.gripbridge.interop.ActionCapability
import app.gripbridge.interop.ActionId
import app.gripbridge.interop.ActionReceipt
import app.gripbridge.interop.ActionStatus
import app.gripbridge.interop.OutputControls

/** Manual actions for the connected device shown in the output page. */
internal class OutputControlPanel(
    private val ui: UiKit,
    parent: LinearLayout,
    private val runAction: (OutputControls, ActionId, (ActionReceipt) -> Unit) -> Unit,
) {
    private val controls = ui.column().apply { visibility = View.GONE }
    private val mode = ui.text("", secondary = true)
    private val actions = ui.column()
    private val status = ui.text("", UiKit.Type.small, secondary = true).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private var current: OutputControls? = null
    private var buttons = emptyList<Button>()
    private var feedback: ActionReceipt? = null
    private var press = 0L

    init {
        ui.add(parent, controls, 8)
        ui.add(controls, mode, 4)
        ui.add(controls, actions)
        ui.add(controls, status, 8)
    }

    fun render(next: OutputControls?) {
        val previous = current
        current = next
        val sameConnection = previous.sameConnection(next)
        if (!sameConnection) {
            press++
            feedback = null
        }
        if (!sameConnection || previous?.actions != next?.actions || previous?.mainAction != next?.mainAction) {
            actions.removeAllViews()
            buttons = if (next == null) emptyList() else buildButtons(next)
        }
        controls.visibility = if (buttons.isEmpty()) View.GONE else View.VISIBLE
        for (button in buttons) button.isEnabled = next?.unavailable == null
        val modeLabel = next?.mode.orEmpty()
        if (mode.text.toString() != modeLabel) mode.text = modeLabel
        mode.visibility = if (modeLabel.isEmpty()) View.GONE else View.VISIBLE
        renderStatus()
    }

    private fun buildButtons(state: OutputControls): List<Button> {
        fun button(capability: ActionCapability) = ui.action(capability.label) {
            if (!controls.isShown || !current.sameConnection(state)) return@action
            val request = ++press
            runAction(state, capability.id) { receipt ->
                if (request == press && current.sameConnection(state)) {
                    feedback = receipt
                    renderStatus()
                }
            }
        }
        val (main, other) = state.actions.partition { it.id == state.mainAction }
        val mainButtons = main.map(::button)
        for (button in mainButtons) ui.add(actions, button, 4)
        val otherButtons = other.map(::button)
        for (row in otherButtons.chunked(2)) {
            if (row.size == 2) ui.row(actions, row[0], row[1])
            else ui.add(actions, row.single(), 4)
        }
        return mainButtons + otherButtons
    }

    private fun renderStatus() {
        val receipt = feedback
        val result = receipt?.let {
            if (it.status == ActionStatus.WAITING) it.detail
            else listOfNotNull(it.status.label, it.detail.takeIf(String::isNotBlank)).joinToString(" · ")
        }
        val reason = current?.unavailable?.takeUnless { receipt?.status == ActionStatus.WAITING }
        val message = (reason ?: result).orEmpty()
        if (status.text.toString() != message) status.text = message
        status.visibility = if (message.isBlank()) View.GONE else View.VISIBLE
    }

    private fun OutputControls?.sameConnection(other: OutputControls?) =
        this?.target == other?.target && this?.openedAtNanos == other?.openedAtNanos
}
