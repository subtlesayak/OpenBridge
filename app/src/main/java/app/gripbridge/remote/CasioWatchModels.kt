package app.gripbridge.remote

/** Paired BLE families covered by GShockAPI's connection-button reader. */
internal object CasioWatchModels {
    private val model = Regex(
        "CASIO (?:ABL-100WE|GW-B5600|GMW-B5000|DW-B5600|GA-B2100)(?:[A-Z-][A-Z0-9-]{0,15})?",
        RegexOption.IGNORE_CASE,
    )

    fun supportsButtonInput(name: String?): Boolean = name != null && model.matches(name.trim())
}
