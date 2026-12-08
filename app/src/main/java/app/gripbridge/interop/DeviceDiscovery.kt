package app.gripbridge.interop

internal enum class DeviceRole { INPUT, OUTPUT }

internal enum class Transport(val label: String) {
    BLUETOOTH("Bluetooth"),
    ANDROID_HID("Android input"),
    USB("USB"),
    NETWORK("Wi-Fi"),
    SOFTWARE("App"),
}

internal data class DiscoveredDevice<Setup>(
    val ref: DeviceRef,
    val label: String,
    val transport: Transport,
    val roles: Set<DeviceRole>,
    val setup: Setup,
)

internal fun <Setup> discoveredFor(
    role: DeviceRole,
    sources: Iterable<DiscoveredDevice<Setup>>,
): List<DiscoveredDevice<Setup>> = sources.asSequence()
    .filter { role in it.roles }
    .distinctBy { it.ref }
    .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    .toList()

internal data class DiscoverySnapshot<Setup>(
    val devices: List<DiscoveredDevice<Setup>> = emptyList(),
    val searching: Boolean = false,
    val message: String? = null,
)

internal interface DeviceSearch<Setup> : AutoCloseable {
    fun snapshot(): DiscoverySnapshot<Setup>
    override fun close()
}

/** Owns active discovery for one visible picker. Passive sources stay usable between scans. */
internal class DeviceDiscoverySession<Setup>(
    private val role: DeviceRole,
    private val passive: () -> List<DiscoveredDevice<Setup>>,
) : AutoCloseable {
    private var search: DeviceSearch<Setup>? = null
    private var stopped = DiscoverySnapshot<Setup>()

    fun start(open: () -> DeviceSearch<Setup>?) {
        close()
        search = open()
    }

    fun stop() {
        val active = search ?: return
        val devices = active.snapshot().devices.toList()
        close()
        stopped = DiscoverySnapshot(devices, message = "Search stopped.")
    }

    fun snapshot(): DiscoverySnapshot<Setup> {
        val current = search?.snapshot() ?: stopped
        return current.copy(devices = discoveredFor(role, passive() + current.devices))
    }

    override fun close() {
        val active = search
        search = null
        stopped = DiscoverySnapshot()
        active?.close()
    }
}
