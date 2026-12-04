package app.gripbridge.remote

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

internal class WakeOnLanTarget private constructor(
    val mac: String,
    val address: String,
    val port: Int,
) {
    fun encode() = "$mac|$address|$port"

    fun packet(): ByteArray {
        val hardware = mac.split(':').map { it.toInt(16).toByte() }.toByteArray()
        return ByteArray(102) { if (it < 6) 0xff.toByte() else hardware[(it - 6) % 6] }
    }

    /** Sends locally. Delivery and power state have no acknowledgment in Wake-on-LAN. */
    fun send() {
        val destination = InetAddress.getByAddress(address.split('.').map { it.toInt().toByte() }.toByteArray())
        val bytes = packet()
        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.send(DatagramPacket(bytes, bytes.size, destination, port))
        }
    }

    companion object {
        private val macPattern = Regex("[0-9a-fA-F]{2}([:-])[0-9a-fA-F]{2}(?:\\1[0-9a-fA-F]{2}){4}")

        fun parse(mac: String, address: String, port: Int): WakeOnLanTarget? {
            val raw = mac.trim()
            if (!macPattern.matches(raw)) return null
            val normalized = raw.lowercase().replace('-', ':')
            if (normalized == "00:00:00:00:00:00" || normalized.take(2).toInt(16) and 1 != 0) return null
            val ip = address.trim()
            if (port !in 1..65535 || (ip != "255.255.255.255" && ObsAddress.parse(ip, port) == null)) return null
            return WakeOnLanTarget(normalized, ip, port)
        }

        fun decode(encoded: String): WakeOnLanTarget? {
            val fields = encoded.split('|')
            if (fields.size != 3) return null
            return parse(fields[0], fields[1], fields[2].toIntOrNull() ?: return null)
        }
    }
}
