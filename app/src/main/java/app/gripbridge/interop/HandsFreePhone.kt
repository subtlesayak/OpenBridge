package app.gripbridge.interop

import app.gripbridge.core.PhoneShortcut

internal enum class HandsFreeAction(val capability: ActionCapability, val needsRecipient: Boolean = false) {
    VOICE_NOTE(ActionCapability(ActionId("hands_free.voice_note"), "Start or stop a voice note")),
    CALL_CONTACT(ActionCapability(ActionId("hands_free.call_contact"), "Call a contact"), needsRecipient = true),
    SOS_TEXT(ActionCapability(ActionId("hands_free.sos_text"), "Send SOS text"), needsRecipient = true);

    fun normalize(value: String): String? = if (needsRecipient) {
        PhoneShortcut.DIAL.normalize(value)?.takeIf { it.count(Char::isDigit) >= 7 }
    } else ""
}

internal object HandsFreePhone {
    val ref = DeviceRef(AdapterId("android-hands-free"), "local")
    val registration = DeviceRegistration(ref, "Hands-free phone actions",
        DeviceCapabilities(actions = HandsFreeAction.entries.map(HandsFreeAction::capability)), listed = false)

    fun action(id: ActionId): HandsFreeAction? = HandsFreeAction.entries.firstOrNull { it.capability.id == id }
}

internal data class HandsFreeBinding(val trigger: Trigger, val action: HandsFreeAction)

/** One explicit arm authorizes one saved control and action for a bounded session. */
internal class HandsFreeAuthorization(
    val binding: HandsFreeBinding,
    armedAtNanos: Long,
    private val untilNanos: Long,
) {
    enum class Decision { ACCEPTED, DIFFERENT_BINDING, EXPIRED, STALE }

    private var lastAcceptedAt = armedAtNanos

    fun accept(binding: HandsFreeBinding, event: InputEvent, nowNanos: Long): Decision = when {
        binding != this.binding || event.trigger != binding.trigger -> Decision.DIFFERENT_BINDING
        nowNanos >= untilNanos -> Decision.EXPIRED
        event.receivedAtNanos <= lastAcceptedAt || event.receivedAtNanos > nowNanos -> Decision.STALE
        else -> {
            lastAcceptedAt = event.receivedAtNanos
            Decision.ACCEPTED
        }
    }
}
