package app.gripbridge.remote

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class ObsSettings(context: Context) {
    private val prefs = context.getSharedPreferences("obs_connection", Context.MODE_PRIVATE)
    private val alias = "app.gripbridge.obs.v1"
    val address get() = ObsAddress.parse(prefs.getString("ip", "").orEmpty(), prefs.getInt("port", 4455))

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store.getKey(alias, null) as? SecretKey
            ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            }.generateKey()
    }

    fun save(address: ObsAddress, password: String): Boolean {
        require(password.isNotBlank() && password.length <= 256)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(binding(address))
        val encrypted = cipher.doFinal(password.toByteArray(Charsets.UTF_8))
        val encoder = Base64.getEncoder()
        return prefs.edit().putString("ip", address.ip).putInt("port", address.port)
            .putString("password", encoder.encodeToString(cipher.iv) + ":" + encoder.encodeToString(encrypted)).commit()
    }

    fun credentials(): ObsCredentials? {
        val address = address ?: return null
        val parts = prefs.getString("password", null)?.split(':', limit = 2) ?: return null
        if (parts.size != 2) return null
        val decoder = Base64.getDecoder()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, decoder.decode(parts[0])))
        cipher.updateAAD(binding(address))
        return ObsCredentials(address, cipher.doFinal(decoder.decode(parts[1])).toString(Charsets.UTF_8))
    }

    fun forget() = prefs.edit().clear().commit()

    private fun binding(address: ObsAddress) = "${address.ip}:${address.port}".toByteArray(Charsets.UTF_8)
}
