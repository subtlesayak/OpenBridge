package app.gripbridge.interop

import java.security.MessageDigest
import java.util.UUID

@JvmInline
value class AdapterId(val value: String)

/** Adapter-local key. Kept out of the public device descriptor and diagnostic events. */
data class DeviceRef(val adapter: AdapterId, val localId: String) {
    fun storageKey(): String {
        val bytes = "${adapter.value}\u0000$localId".toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

data class Control(val id: ControlId, val label: String, val gestures: Set<Gesture>, val group: String? = null)

data class ActionCapability(val id: ActionId, val label: String, val requiresConfiguration: Boolean = false)

enum class InputDelivery { APP_IN_FOCUS, PHONE_BUTTONS, BRIDGE_RUNNING, COMPANION_FORWARDING }

data class DeviceCapabilities(
    val controls: List<Control> = emptyList(),
    val actions: List<ActionCapability> = emptyList(),
    val inputDelivery: InputDelivery? = null,
)

data class DeviceRegistration(
    val ref: DeviceRef,
    val label: String,
    val capabilities: DeviceCapabilities,
    val listed: Boolean = true,
    val enabled: Boolean = true,
)

data class Device(
    val id: DeviceId,
    val adapter: AdapterId,
    val label: String,
    val capabilities: DeviceCapabilities,
    val listed: Boolean = true,
    val enabled: Boolean = true,
) {
    fun supports(role: DeviceRole): Boolean = when (role) {
        DeviceRole.INPUT -> capabilities.controls.isNotEmpty()
        DeviceRole.OUTPUT -> capabilities.actions.isNotEmpty()
    }
}

interface DeviceIdentityStore {
    fun read(): Map<String, DeviceId>
    fun write(identities: Map<String, DeviceId>): Boolean
}

class DeviceDirectory(private val byRef: Map<DeviceRef, Device>) {
    val devices: Collection<Device> get() = byRef.values
    operator fun get(ref: DeviceRef?): Device? = ref?.let(byRef::get)
    fun find(id: DeviceId): Device? = devices.firstOrNull { it.id == id }
    fun ref(id: DeviceId): DeviceRef? = byRef.entries.firstOrNull { it.value.id == id }?.key
    fun hasAdapter(adapter: AdapterId) = devices.any { it.adapter == adapter }
    fun listed(role: DeviceRole): List<Device> = devices.filter { it.listed && it.supports(role) }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, Device::label).thenBy { it.id.value })
}

/** Reconciles identities against complete, adapter-owned registrations on the service thread. */
class DeviceRegistry(private val store: DeviceIdentityStore) {
    private var persisted = store.read()
    private var identities = persisted
    private var previous: List<DeviceRegistration>? = null
    private var directory = DeviceDirectory(emptyMap())

    fun reconcile(registrations: List<DeviceRegistration>): DeviceDirectory {
        if (previous != registrations) {
            // Only current registrations may dispatch. Keep the opaque identity so
            // the same device can recover its assignments when it is added again.
            val current = identities.toMutableMap()
            directory = DeviceDirectory(registrations.associate { registration ->
                val ref = registration.ref
                val key = ref.storageKey()
                val id = current.getOrPut(key) { DeviceId(UUID.randomUUID().toString()) }
                ref to Device(id, ref.adapter, registration.label, registration.capabilities,
                    listed = registration.listed, enabled = registration.enabled)
            })
            identities = current
            previous = registrations.toList()
        }
        if (identities != persisted && store.write(identities)) persisted = identities
        return directory
    }
}
