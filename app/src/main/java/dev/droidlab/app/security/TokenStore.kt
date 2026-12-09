package dev.droidlab.app.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import dev.droidlab.app.tunnel.NamedTunnel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Holds the two API secrets, AES-GCM encrypted with a key that never leaves the Android Keystore,
 * so a copy of the prefs file alone does not reveal them:
 * - the bearer [token], which the agent uses and which allows everything;
 * - the read-only [viewToken], which only the owner's live view page (`/view/…`) accepts, so the
 *   link opened on another device can watch but never act.
 *
 * It also keeps the optional Cloudflare [namedTunnel] (its connector token is a secret too).
 */
class TokenStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _token = MutableStateFlow(load(KEY_TOKEN) ?: generateAndSave(KEY_TOKEN))
    val token: StateFlow<String> = _token.asStateFlow()

    private val _viewToken = MutableStateFlow(load(KEY_VIEW_TOKEN) ?: generateAndSave(KEY_VIEW_TOKEN))
    val viewToken: StateFlow<String> = _viewToken.asStateFlow()

    private val _namedTunnel = MutableStateFlow(loadNamedTunnel())
    val namedTunnel: StateFlow<NamedTunnel?> = _namedTunnel.asStateFlow()

    fun setNamedTunnel(tunnel: NamedTunnel?) {
        if (tunnel == null) {
            prefs.edit { listOf(KEY_TUNNEL_HOST, KEY_TUNNEL_TOKEN).forEach { remove(it); remove(ivKey(it)) } }
        } else {
            save(KEY_TUNNEL_HOST, tunnel.hostname)
            save(KEY_TUNNEL_TOKEN, tunnel.token)
        }
        _namedTunnel.value = tunnel
    }

    private fun loadNamedTunnel(): NamedTunnel? {
        val host = load(KEY_TUNNEL_HOST) ?: return null
        val token = load(KEY_TUNNEL_TOKEN) ?: return null
        return NamedTunnel(host, token)
    }

    /** Constant-time comparison, so response timing doesn't leak how much of a guess was right. */
    fun matches(candidate: String): Boolean = equalsConstantTime(candidate, _token.value)

    fun matchesView(candidate: String): Boolean = equalsConstantTime(candidate, _viewToken.value)

    /** Replaces both secrets: everything handed out so far stops working. */
    fun rotate() {
        _token.value = generateAndSave(KEY_TOKEN)
        _viewToken.value = generateAndSave(KEY_VIEW_TOKEN)
    }

    private fun equalsConstantTime(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    private fun generateAndSave(key: String): String {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP).also { save(key, it) }
    }

    private fun save(key: String, secret: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encrypted = cipher.doFinal(secret.toByteArray())
        prefs.edit {
            putString(ivKey(key), Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            putString(key, Base64.encodeToString(encrypted, Base64.NO_WRAP))
        }
    }

    private fun load(key: String): String? {
        val iv = prefs.getString(ivKey(key), null) ?: return null
        val encrypted = prefs.getString(key, null) ?: return null
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)))
        }.getOrNull() // Key lost (e.g. restored backup): fall back to a fresh secret.
    }

    private fun ivKey(key: String) = if (key == KEY_TOKEN) "token_iv" else "$key.iv"

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val PREFS = "droidlab_secure"
        // "token" + "token_iv" keep the pre-existing main token of installed copies.
        const val KEY_TOKEN = "token"
        const val KEY_VIEW_TOKEN = "view_token"
        const val KEY_TUNNEL_HOST = "tunnel_host"
        const val KEY_TUNNEL_TOKEN = "tunnel_token"
        const val KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "droidlab_token_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
