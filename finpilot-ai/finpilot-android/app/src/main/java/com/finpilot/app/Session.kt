package com.finpilot.app

import android.content.Context
import android.net.Uri
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.edit
import androidx.core.net.toUri
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The signed-in account's token, encrypted with a key that cannot leave this phone. */
class Session(private val context: Context) {
    private val store = context.getSharedPreferences("session", Context.MODE_PRIVATE)

    @Volatile
    private var current: String? = read()

    val token: String? get() = current

    /** Opens Google sign-in in the phone's browser. Google does not allow it inside an app. */
    fun startSignIn(activity: Context, reconnect: Boolean = false) {
        val verifier = random()
        val state = random()
        store.edit(commit = true) { putString("verifier", verifier).putString("state", state) }
        val address = (BuildConfig.SERVER + "/api/v1/app/sign-in").toUri().buildUpon()
            .appendQueryParameter("challenge", sha256(verifier))
            .appendQueryParameter("state", state)
            .appendQueryParameter("reconnect", reconnect.toString())
            .build()
        CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(activity, address)
    }

    /** Finishes the sign-in this app started. Links it did not ask for are ignored. */
    suspend fun finishSignIn(link: Uri): Boolean {
        val state = store.getString("state", null)
        val verifier = store.getString("verifier", null)
        if (state == null || verifier == null || link.getQueryParameter("state") != state) return false
        store.edit(commit = true) { remove("state").remove("verifier") }
        val code = link.getQueryParameter("code") ?: throw ApiException("Google sign-in was not completed. Please try again.")
        val previous = current
        save(Api(this).exchange(code, verifier, Build.MODEL))
        // Reconnecting Gmail makes a new token, so the old one is ended.
        if (previous != null) runCatching { Api(this).signOut(previous) }
        return true
    }

    @Synchronized
    fun clear() {
        current = null
        store.edit(commit = true) { clear() }
    }

    @Synchronized
    private fun save(token: String) {
        val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val sealed = cipher.iv + cipher.doFinal(token.toByteArray())
        store.edit(commit = true) { putString("token", Base64.encodeToString(sealed, Base64.NO_WRAP)) }
        current = token
    }

    private fun read(): String? = store.getString("token", null)?.let { saved ->
        runCatching {
            val sealed = Base64.decode(saved, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, IV))
            String(cipher.doFinal(sealed, IV, sealed.size - IV))
        }.getOrNull()
    }

    private fun key(): SecretKey {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keys.getKey(KEY, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
        }.generateKey()
    }

    private fun random() = ByteArray(32).also { SecureRandom().nextBytes(it) }
        .let { Base64.encodeToString(it, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP) }

    private companion object {
        const val KEY = "finpilot-session"
        const val CIPHER = "AES/GCM/NoPadding"
        const val IV = 12
    }
}

fun sha256(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
