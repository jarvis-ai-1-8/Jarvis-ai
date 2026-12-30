package ai.skydive.agent.core

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.widget.Toast
import java.security.KeyStore
import java.util.WeakHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Reads the existing enc1 format. No secret is ever written to disk without encryption. */
internal class SecurePreferences(
    private val keyProvider: (Boolean) -> SecretKey = ::androidKey,
    private val warn: (Context, String) -> Unit = { context, message ->
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).post { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
    }
) {
    private val temporary = WeakHashMap<SharedPreferences, MutableMap<String, String>>()
    private val notices = mutableSetOf<String>()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(AgentPrefs.PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun read(context: Context, name: String): String {
        val store = prefs(context)
        temporary[store]?.get(name)?.let { return it }
        val stored = store.getString(name, null) ?: return ""
        if (!stored.startsWith(PREFIX)) {
            // Migrate a legacy value as soon as it is accessed, including previously unprotected keys.
            write(context, name, stored)
            return stored
        }
        return try {
            val bytes = Base64.decode(stored.substring(PREFIX.length), Base64.NO_WRAP)
            require(bytes.size >= IV_BYTES + TAG_BITS / 8)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, keyProvider(false), GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
            String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
        } catch (_: Exception) {
            // Never treat unreadable ciphertext as a usable credential or overwrite it on read.
            if (notices.add("locked")) warn(context, "Saved credentials unavailable. Unlock your phone and reopen JARVIS AI.")
            ""
        }
    }

    @Synchronized
    fun write(context: Context, name: String, value: String, revokeOld: Boolean = false) {
        val store = prefs(context)
        temporary[store]?.remove(name)
        if (value.isEmpty()) {
            store.edit().remove(name).apply()
            return
        }
        val encrypted = try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, keyProvider(true))
            require(cipher.iv.size == IV_BYTES)
            PREFIX + Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        } catch (_: Exception) {
            if (revokeOld || store.getString(name, null)?.startsWith(PREFIX) == false) {
                store.edit().remove(name).apply()
            }
            useForSession(context, name, value)
            return
        }
        store.edit().putString(name, encrypted).apply()
    }

    @Synchronized
    fun useForSession(context: Context, name: String, value: String) {
        temporary.getOrPut(prefs(context)) { mutableMapOf() }[name] = value
        if (notices.add("temporary")) {
            warn(context, "Secure storage unavailable. New credentials work only for this session. Save them again after unlocking.")
        }
    }

    private companion object {
        const val PREFIX = "enc1:"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val ALIAS = "skydive_prefs_aes_v1"

        @Synchronized
        fun androidKey(create: Boolean): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
            check(create && !store.containsAlias(ALIAS))
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            return generator.generateKey()
        }
    }
}
