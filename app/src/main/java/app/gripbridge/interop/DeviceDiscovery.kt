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
