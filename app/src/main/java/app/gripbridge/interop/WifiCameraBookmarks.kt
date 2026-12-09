package app.gripbridge.interop

import android.content.SharedPreferences

/** Verified camera bookmarks store labels and hashed device references, never Wi-Fi credentials. */
internal class WifiCameraBookmarks(private val preferences: SharedPreferences) {
    fun remember(kind: WifiCameraKind, key: String, label: String, operations: Set<CameraOperation>) {
        val prefix = "${kind.name}:${kind.ref(key).localId}"
        val controlIds = operations.mapTo(mutableSetOf(), CameraOperation::name)
        if (preferences.getString("$prefix.label", null) == label &&
            preferences.getStringSet("$prefix.actions", emptySet()) == controlIds) return
        preferences.edit().putString("$prefix.label", label).putStringSet("$prefix.actions", controlIds).apply()
    }

    fun forget(kind: WifiCameraKind, ref: DeviceRef): Boolean {
        require(ref.adapter == kind.adapter)
        val prefix = "${kind.name}:${ref.localId}"
        return preferences.edit().remove("$prefix.label").remove("$prefix.actions").commit()
    }

    fun snapshot(kind: WifiCameraKind): List<DeviceRegistration> {
        val values = preferences.all
        val prefix = "${kind.name}:"
        return values.mapNotNull { (key, value) ->
            val label = value as? String ?: return@mapNotNull null
            if (!key.startsWith(prefix) || !key.endsWith(".label")) return@mapNotNull null
            val ref = DeviceRef(kind.adapter, key.removePrefix(prefix).removeSuffix(".label"))
            val ids = values[key.removeSuffix(".label") + ".actions"] as? Set<*> ?: emptySet<Any>()
            val capabilities = CameraOperation.entries.filter { it.name in ids }.map { ActionCapability(it.action, it.label, requiresConfiguration = it == CameraOperation.PRESET) }
            DeviceRegistration(ref, label, DeviceCapabilities(actions = capabilities))
        }.sortedBy { it.ref.localId }
    }
}
