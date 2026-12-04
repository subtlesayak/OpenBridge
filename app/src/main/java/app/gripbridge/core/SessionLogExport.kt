package app.gripbridge.core

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

/** Private snapshot survives Activity recreation; only an opaque token enters saved state. */
internal class SessionLogExport(private val directory:File) {
    private val pairingCode = Regex("(?i)(DJI verification code:\\s*)[0-9]+")
    private fun redact(text:String) = pairingCode.replace(text) { "${it.groupValues[1]}[redacted]" }

    fun prepare(text:String):String {
        check(directory.isDirectory || directory.mkdirs()) { "Could not create the local log snapshot" }
        // An abandoned document picker must not leave an unbounded private archive.
        directory.listFiles()?.filter { valid(it.name) }?.sortedByDescending { it.lastModified() }?.drop(7)?.forEach { it.delete() }
        val token=UUID.randomUUID().toString().replace("-","")
        val snapshot=File(directory,token)
        try { snapshot.writeText(redact(text),Charsets.UTF_8) } catch(error:Exception) { snapshot.delete();throw error }
        return token
    }
    fun write(token:String?,open:()->OutputStream?) {
        val snapshot=file(token) ?: throw IOException("The log snapshot is unavailable; start a new export")
        val text=redact(snapshot.readText(Charsets.UTF_8))
        val output=open() ?: throw IOException("The selected document could not be opened")
        output.use { it.write(text.toByteArray(Charsets.UTF_8));it.flush() }
    }
    fun discard(token:String?) { file(token)?.delete() }
    private fun file(token:String?)=token?.takeIf(::valid)?.let { File(directory,it) }
    private fun valid(token:String)=Regex("[a-f0-9]{32}").matches(token)
}
