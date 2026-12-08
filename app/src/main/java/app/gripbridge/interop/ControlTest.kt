package app.gripbridge.interop

/** Collects input observations while the bridge holds all assignments. */
internal class ControlTest<ControlLabel> {
    data class Selection<ControlLabel>(val control: ControlLabel, val trigger: Trigger?)

    var listening = false; private set
    var target: DeviceId? = null; private set
    var selection: Selection<ControlLabel>? = null; private set
    private val observations = ArrayDeque<String>()
    private var count = 0
    val feedback get() = observations.joinToString("\n")

    fun start(device: DeviceId?) {
        reset()
        target = device
        listening = true
    }

    fun stop(clearResults: Boolean) {
        listening = false
        if (clearResults) {
            target = null
            reset()
        }
    }

    fun reset() {
        observations.clear()
        selection = null
        count = 0
    }

    fun observe(detail: String, source: DeviceId?, selected: Selection<ControlLabel>?): Boolean {
        val observedDevice = selected?.trigger?.device ?: source
        if (!listening || (target != null && target != observedDevice)) return false
        if (selected != null) selection = selected
        val label = detail.filterNot(Char::isISOControl).take(160)
        observations.addFirst("${++count}. $label")
        if (observations.size > 6) observations.removeLast()
        return true
    }
}
