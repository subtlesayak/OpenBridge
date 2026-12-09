package app.gripbridge.interop

enum class DeviceRole { INPUT, OUTPUT }

enum class Transport(val label: String) {
    BLUETOOTH("Bluetooth"),
    ANDROID_HID("Android input"),
    USB("USB"),
    NETWORK("Wi-Fi"),
    SOFTWARE("App"),
}

data class DiscoveredDevice(
    val ref: DeviceRef,
    val label: String,
    val transport: Transport,
    val roles: Set<DeviceRole>,
)

fun discoveredFor(
    role: DeviceRole,
    sources: Iterable<DiscoveredDevice>,
): List<DiscoveredDevice> = sources.asSequence()
    .filter { role in it.roles }
    .distinctBy { it.ref }
    .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    .toList()

data class DiscoverySnapshot(
    val devices: List<DiscoveredDevice> = emptyList(),
    val searching: Boolean = false,
    val message: String? = null,
)

interface DeviceSearch : AutoCloseable {
    fun snapshot(): DiscoverySnapshot
    override fun close()
}

/** Owns active discovery for one visible picker. Passive sources stay usable between scans. */
class DeviceDiscoverySession(
    private val role: DeviceRole,
    private val passive: () -> List<DiscoveredDevice>,
) : AutoCloseable {
    private var search: DeviceSearch? = null
    private var owner: AdapterId? = null
    private var stopped = DiscoverySnapshot()

    fun start(adapter: AdapterId, open: () -> DeviceSearch?) {
        close()
        search = open()
        if (search != null) owner = adapter
    }

    fun stop() {
        val devices = currentSearch()?.devices ?: return
        close()
        stopped = DiscoverySnapshot(devices, message = "Search stopped.")
    }

    private fun currentSearch() = search?.snapshot()?.let { snapshot ->
        snapshot.copy(devices = snapshot.devices.filter { it.ref.adapter == owner })
    }

    fun snapshot(): DiscoverySnapshot {
        val current = currentSearch() ?: stopped
        return current.copy(devices = discoveredFor(role, passive() + current.devices))
    }

    override fun close() {
        val active = search
        search = null
        owner = null
        stopped = DiscoverySnapshot()
        active?.close()
    }
}
