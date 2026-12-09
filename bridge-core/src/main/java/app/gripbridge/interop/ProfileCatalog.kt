package app.gripbridge.interop

import java.util.UUID

data class Profile(val id: String, val name: String) {
    companion object {
        const val MAX_NAME_LENGTH = 40

        fun acceptsName(name: String): Boolean = name.length in 1..MAX_NAME_LENGTH && name.none(Char::isISOControl)
    }
}

data class ProfileCatalogState(val names: Map<String, String>, val activeId: String?)

interface ProfileCatalogStore {
    fun read(): ProfileCatalogState
    fun write(previous: ProfileCatalogState, next: ProfileCatalogState): Boolean
}

/** Manages named profiles and their selection independently of the settings each adapter stores. */
class ProfileCatalog(private val store: ProfileCatalogStore) {
    private var state = store.read()
    private val default get() = Profile("", state.names[""] ?: "Default")
    val active: Profile
        get() = state.activeId?.takeIf(String::isNotEmpty)?.let { id ->
            state.names[id]?.let { Profile(id, it) }
        } ?: default

    val profiles: List<Profile>
        get() = listOf(default) + state.names.mapNotNull { (id, name) ->
            Profile(id, name).takeIf { id.isNotEmpty() }
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, Profile::name))

    val next: Profile?
        get() {
            val choices = profiles
            if (choices.size < 2) return null
            return choices[(choices.indexOf(active) + 1) % choices.size]
        }

    fun nameError(name: String, exceptId: String? = null): String? = when {
        !Profile.acceptsName(name) -> "Enter a name of 1 to ${Profile.MAX_NAME_LENGTH} characters."
        profiles.any { it.id != exceptId && it.name.equals(name, ignoreCase = true) } -> "A profile already uses this name."
        else -> null
    }

    fun importedName(name: String): String {
        val names = profiles.map(Profile::name)
        var candidate = name
        var copyNumber = 2
        while (names.any { it.equals(candidate, ignoreCase = true) }) {
            val suffix = " (${copyNumber++})"
            candidate = name.take(Profile.MAX_NAME_LENGTH - suffix.length).trimEnd() + suffix
        }
        return candidate
    }

    fun create(
        name: String,
        makeActive: Boolean,
        saveSettings: (String) -> Boolean,
        discardSettings: (String) -> Unit,
    ): Profile? {
        if (nameError(name) != null) return null
        val profile = Profile(UUID.randomUUID().toString(), name)
        val updated = state.copy(names = state.names + (profile.id to name),
            activeId = if (makeActive) profile.id else state.activeId)
        if (!saveSettings(profile.id) || !save(updated)) {
            discardSettings(profile.id)
            return null
        }
        return profile
    }

    fun renameActive(name: String): Boolean {
        val id = active.id
        if (nameError(name, id) != null) return false
        if (name == active.name) return true
        return save(state.copy(names = state.names + (id to name)))
    }

    fun select(id: String): Boolean {
        if (id.isNotEmpty() && id !in state.names) return false
        return state.activeId == id || save(state.copy(activeId = id))
    }

    private fun save(next: ProfileCatalogState): Boolean {
        if (!store.write(state, next)) return false
        state = next
        return true
    }
}
