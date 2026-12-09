package app.gripbridge.interop

import java.security.MessageDigest

internal data class BleSample(val signature: String, val occurrences: Int, val bytes: Int)

/** Counts observations for one stream without retaining the payload or device address. */
internal class BleInspectionSamples {
    private val samples = linkedMapOf<String, BleSample>()
    private var previous: String? = null

    fun record(value: ByteArray, changesOnly: Boolean = false) {
        val signature = MessageDigest.getInstance("SHA-256").digest(value)
            .take(8).joinToString("") { "%02x".format(it) }
        if (changesOnly && signature == previous) return
        previous = signature
        val prior = samples.remove(signature)
        samples[signature] = BleSample(signature, (prior?.occurrences ?: 0) + 1, value.size)
        if (samples.size > 8) samples.remove(samples.keys.first())
    }

    fun snapshot(): List<BleSample> = samples.values.toList().asReversed()

    fun clear() {
        samples.clear()
        previous = null
    }
}
