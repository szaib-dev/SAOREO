package com.codetic.saoreo

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Preserve existing device identities while moving their bearer credentials into Keystore-backed storage. */
internal class PairingCredentialStore(private val preferences: SharedPreferences) {
    private val alias = "saoreo-pairing-credentials-v1"

    fun protectGameTicket(value: String): String = synchronized(PairingCredentialStore::class.java) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        cipher.updateAAD("game-ticket-v1".toByteArray(Charsets.UTF_8))
        encode(cipher.iv) + ":" + encode(cipher.doFinal(value.toByteArray(Charsets.UTF_8)))
    }

    fun openGameTicket(value: String): String = synchronized(PairingCredentialStore::class.java) {
        val parts = value.split(':')
        require(parts.size == 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(128, decode(parts[0])))
        cipher.updateAAD("game-ticket-v1".toByteArray(Charsets.UTF_8))
        String(cipher.doFinal(decode(parts[1])), Charsets.UTF_8)
    }

    fun token(server: String): String = synchronized(PairingCredentialStore::class.java) {
        val legacy = "credential:$server"
        val encrypted = "protected:$legacy"
        val stored = preferences.getString(encrypted, null)
        if (stored != null) {
            val parts = stored.split(':')
            check(parts.size == 2) { "Invalid protected pairing credential" }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(128, decode(parts[0])))
            cipher.updateAAD(server.toByteArray(Charsets.UTF_8))
            return@synchronized String(cipher.doFinal(decode(parts[1])), Charsets.UTF_8)
        }
        val token = preferences.getString(legacy, null) ?: encode(ByteArray(32).also(SecureRandom()::nextBytes))
        check(token.matches(Regex("[A-Za-z0-9_-]{43}"))) { "Invalid pairing credential" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        cipher.updateAAD(server.toByteArray(Charsets.UTF_8))
        val sealed = encode(cipher.iv) + ":" + encode(cipher.doFinal(token.toByteArray(Charsets.UTF_8)))
        check(preferences.edit().putString(encrypted, sealed).remove(legacy).commit()) { "Could not protect pairing credential" }
        token
    }

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create) { "Pairing credential key unavailable" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }

    private fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private fun decode(value: String): ByteArray = Base64.getUrlDecoder().decode(value)
}
