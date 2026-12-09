package app.gripbridge.ui

import android.Manifest
import android.content.Context
import android.view.View
import app.gripbridge.BridgeService
import app.gripbridge.interop.AdapterId
import app.gripbridge.interop.ControlId
import app.gripbridge.interop.Device
import app.gripbridge.interop.DeviceDirectory
import app.gripbridge.interop.DeviceRef
import app.gripbridge.interop.DeviceRole
import app.gripbridge.interop.DeviceSearch
import app.gripbridge.interop.DiscoveredDevice
import app.gripbridge.interop.OutputControls

internal val bluetoothDiscoveryPermissions = listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)

internal data class DeviceGuide(
    val id: String,
    val role: DeviceRole,
    val title: String,
    val label: String = title,
    val panel: () -> View? = { null },
    val launch: (() -> Unit)? = null,
    val outputControls: ((BridgeService, DeviceDirectory) -> OutputControls?)? = null,
)

internal data class DeviceScan(
    val label: String,
    val progress: String,
    val needsBluetooth: Boolean = false,
    val permissions: (Context) -> List<String> = { emptyList() },
    val open: (BridgeService) -> DeviceSearch,
)

internal data class DeviceDetailContent(
    val view: View? = null,
    val buttons: List<Pair<String, () -> Unit>> = emptyList(),
    val showControls: Boolean = true,
    val showSupportedActions: Boolean = true,
    val forget: (() -> Unit)? = null,
    val hint: String? = null,
)

internal data class DeviceUiAdapter(
    val id: AdapterId,
    val roles: Set<DeviceRole> = emptySet(),
    val guide: DeviceGuide? = null,
    val scans: List<DeviceScan> = emptyList(),
    val observations: (BridgeService) -> List<DiscoveredDevice> = { emptyList() },
    val enroll: ((BridgeService, DiscoveredDevice, Boolean) -> Boolean)? = null,
    val state: (BridgeService, DeviceRef) -> String = { _, _ -> "Saved" },
    val detail: (BridgeService, Device, DeviceRef, DeviceRole) -> DeviceDetailContent = { _, _, _, _ -> DeviceDetailContent() },
    val testStatus: ((BridgeService, Device) -> String?)? = null,
    val pressOnScreenControl: ((BridgeService, ControlId) -> Unit)? = null,
)

/** Connects Android device screens to the owning adapter using the same ID as the service. */
internal class DeviceUiAdapters(private val adapters: List<DeviceUiAdapter>) {
    private val byId = adapters.associateBy(DeviceUiAdapter::id)
    private val guides = adapters.mapNotNull(DeviceUiAdapter::guide)
    private val guidesById = guides.associateBy(DeviceGuide::id)

    init {
        require(byId.size == adapters.size) { "Device UI adapter IDs must be unique." }
        require(guidesById.size == guides.size) { "Device guide IDs must be unique." }
    }

    operator fun get(adapter: AdapterId): DeviceUiAdapter? = byId[adapter]

    fun guide(id: String): DeviceGuide? = guidesById[id]

    fun guidesFor(role: DeviceRole): List<DeviceGuide> = guides.filter { it.role == role }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, DeviceGuide::label))

    fun scansFor(role: DeviceRole): List<Pair<AdapterId, DeviceScan>> =
        adapters.filter { role in it.roles }.flatMap { adapter -> adapter.scans.map { adapter.id to it } }

    fun read(current: BridgeService, role: DeviceRole): List<DiscoveredDevice> =
        adapters.filter { role in it.roles }.flatMap { adapter ->
            adapter.observations(current).filter { it.ref.adapter == adapter.id }
        }
}
