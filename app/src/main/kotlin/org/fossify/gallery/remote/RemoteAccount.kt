package org.fossify.gallery.remote

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * @param baseUrl WebDAV endpoint, e.g. https://files.example.com/dav  (FileBrowser Quantum, Nextcloud, ...)
 * @param roots   dav paths that are scanned and shown as albums, e.g. ["/Photos", "/Camera Uploads"]
 */
data class RemoteAccount(
    val id: String,
    val baseUrl: String,
    val username: String,
    val password: String,
    val roots: List<String>,
)

/** Accounts live in plain SharedPreferences; only the password is encrypted (Android Keystore, AES-GCM). */
class RemoteAccountStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("remote_accounts", Context.MODE_PRIVATE)

    fun all(): List<RemoteAccount> {
        val arr = JSONArray(prefs.getString(KEY, "[]"))
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            RemoteAccount(
                id = o.getString("id"),
                baseUrl = o.getString("baseUrl"),
                username = o.getString("username"),
                password = SecretBox.decrypt(o.getString("password")),
                roots = o.getJSONArray("roots").let { r -> (0 until r.length()).map(r::getString) },
            )
        }
    }

    fun get(id: String) = all().firstOrNull { it.id == id }

    /** True if at least one account is stored. No decryption, no database. */
    fun hasAny(): Boolean = JSONArray(prefs.getString(KEY, "[]")).length() > 0

    /** For the settings export: everything except passwords (they are bound to this device's keystore). */
    fun exportJson(): String {
        val arr = JSONArray()
        all().forEach {
            arr.put(
                JSONObject().put("id", it.id).put("baseUrl", it.baseUrl).put("username", it.username)
                    .put("roots", JSONArray(it.roots))
            )
        }
        return arr.toString()
    }

    /** Imports accounts from a settings file. Existing passwords are kept. @return accounts that still need a password */
    fun importJson(json: String): Int {
        var missing = 0
        val arr = JSONArray(json)
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val id = o.getString("id")
            val password = get(id)?.password.orEmpty()
            if (password.isEmpty()) missing++
            save(
                RemoteAccount(
                    id, o.getString("baseUrl"), o.getString("username"), password,
                    o.getJSONArray("roots").let { r -> (0 until r.length()).map(r::getString) },
                )
            )
            RemoteClients.invalidate(id)
        }
        return missing
    }

    fun save(account: RemoteAccount) {
        val others = all().filter { it.id != account.id }
        write(others + account)
    }

    fun remove(id: String) = write(all().filter { it.id != id })

    private fun write(accounts: List<RemoteAccount>) {
        val arr = JSONArray()
        accounts.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("baseUrl", it.baseUrl)
                    .put("username", it.username)
                    .put("password", SecretBox.encrypt(it.password))
                    .put("roots", JSONArray(it.roots))
            )
        }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    private companion object {
        const val KEY = "accounts"
    }
}

private object SecretBox {
    private const val ALIAS = "gallery_remote_accounts"
    private const val TRANSFORM = "AES/GCM/NoPadding"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = c.iv + c.doFinal(plain.toByteArray())
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    fun decrypt(encoded: String): String {
        val raw = Base64.decode(encoded, Base64.NO_WRAP)
        val c = Cipher.getInstance(TRANSFORM).apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12))
        }
        return String(c.doFinal(raw, 12, raw.size - 12))
    }
}
