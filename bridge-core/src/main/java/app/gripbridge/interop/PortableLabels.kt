package app.gripbridge.interop

import java.util.Base64

/** Human-readable labels for portable profiles without transport addresses or control characters. */
internal object PortableLabels {
    private const val MAX_LENGTH = 100
    private val bluetoothAddress = Regex("(?i)(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}")

    fun encode(value: String): String {
        val label = bluetoothAddress.replace(value, "Bluetooth device").filterNot(Char::isISOControl).trim().take(MAX_LENGTH)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(label.ifEmpty { "Unnamed" }.toByteArray())
    }

    fun decode(value: String): String {
        require(value.length <= MAX_LENGTH * 4)
        val label = Base64.getUrlDecoder().decode(value).decodeToString(throwOnInvalidSequence = true)
        require(label.length in 1..MAX_LENGTH && label.none(Char::isISOControl))
        return bluetoothAddress.replace(label, "Bluetooth device").take(MAX_LENGTH)
    }
}
