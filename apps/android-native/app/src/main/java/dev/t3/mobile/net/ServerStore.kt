package dev.t3.mobile.net

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

internal data class SavedServer(
    val server: T3Server,
    /** The server's own identity, checked before each use of the credential. */
    val environmentId: String,
    /** Null when the device can no longer decrypt it, so the user has to pair again. */
    val token: String?,
) {
    override fun toString() = "SavedServer(${server.id})"
}

internal interface ServerStore {
    fun load(): List<SavedServer>
    fun save(servers: List<SavedServer>)
    var activeId: String?
}

/** Keeps tokens encrypted under a key that never leaves the Android Keystore. */
internal class KeystoreServerStore(context: Context) : ServerStore {
    private val prefs = context.getSharedPreferences("t3_servers", Context.MODE_PRIVATE)

    override var activeId: String?
        get() = prefs.getString("active", null)
        set(value) = prefs.edit().putString("active", value).apply()

    override fun load(): List<SavedServer> {
        val stored = prefs.getString("servers", null) ?: return emptyList()
        return runCatching { JSONArray(stored) }.getOrNull().objects().mapNotNull { row ->
            val id = row.str("id") ?: return@mapNotNull null
            SavedServer(
                server = T3Server(
                    id = id,
                    label = row.str("label") ?: return@mapNotNull null,
                    httpBaseUrl = row.str("url") ?: return@mapNotNull null,
                    expiresAt = row.long("expiresAt"),
                ),
                environmentId = row.str("environmentId") ?: return@mapNotNull null,
                // A restored backup has the ciphertext without the key.
                token = row.str("token")?.let { runCatching { decrypt(it, id) }.getOrNull() },
            )
        }
    }

    override fun save(servers: List<SavedServer>) {
        val rows = JSONArray()
        for (saved in servers) {
            rows.put(
                jsonOf(
                    "id" to saved.server.id,
                    "label" to saved.server.label,
                    "url" to saved.server.httpBaseUrl,
                    "expiresAt" to saved.server.expiresAt,
                    "environmentId" to saved.environmentId,
                    "token" to saved.token?.let { encrypt(it, saved.server.id) },
                ),
            )
        }
        prefs.edit().putString("servers", rows.toString()).commit()
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    // The server id is authenticated with the token, so one cannot be moved onto another address.
    private fun encrypt(token: String, serverId: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(serverId.toByteArray())
        val sealed = cipher.doFinal(token.toByteArray())
        return JSONObject()
            .put("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .put("data", Base64.encodeToString(sealed, Base64.NO_WRAP))
            .toString()
    }

    private fun decrypt(stored: String, serverId: String): String {
        val sealed = JSONObject(stored)
        val iv = Base64.decode(sealed.getString("iv"), Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        cipher.updateAAD(serverId.toByteArray())
        return String(cipher.doFinal(Base64.decode(sealed.getString("data"), Base64.NO_WRAP)))
    }

    private companion object {
        const val KEY_ALIAS = "t3_server_tokens"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
