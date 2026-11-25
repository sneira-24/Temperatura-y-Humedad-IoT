package com.example.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Gestor de almacenamiento seguro conforme a ISO/IEC 27001 / 27002 (Control A.8.24 Uso de criptografía)
 * y política de cero credenciales por defecto (sin secretos hardcodeados en el repositorio).
 *
 * Utiliza Android KeyStore respaldado por hardware (TEE/StrongBox cuando disponible) con cifrado
 * autenticado AES-256-GCM para proteger el token de autorización y metadatos de sesión.
 */
class SecureStorageManager(context: Context) {

    companion object {
        private const val TAG = "SecureStorageManager"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "DuplaSR_IoT_MasterKey"
        private const val PREFS_NAME = "secure_iot_credentials_store"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_LENGTH = 128

        const val KEY_AUTH_TOKEN = "enc_auth_token"
    }

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    init {
        ensureMasterKeyExists()
    }

    private fun ensureMasterKeyExists() {
        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (!keyStore.containsAlias(KEY_ALIAS)) {
                val keyGenerator = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_AES,
                    ANDROID_KEYSTORE
                )
                val keyGenParameterSpec = KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build()

                keyGenerator.init(keyGenParameterSpec)
                keyGenerator.generateKey()
                Log.i(TAG, "Clave maestra AES-256 generada en Android KeyStore.")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error inicializando Android KeyStore: ${e.message}", e)
        }
    }

    private fun getSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.getKey(KEY_ALIAS, null) as SecretKey
    }

    /**
     * Cifra un valor sensible utilizando AES-256-GCM.
     * Devuelve cadena vacía si falla el cifrado para nunca escribir texto plano en disco.
     */
    fun encrypt(plainText: String): String {
        if (plainText.isEmpty()) return ""
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getSecretKey())
            val iv = cipher.iv
            val cipherText = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))

            val combined = ByteArray(iv.size + cipherText.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(cipherText, 0, combined, iv.size, cipherText.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (e: Exception) {
            Log.e(TAG, "Error al cifrar dato en KeyStore: ${e.message}", e)
            ""
        }
    }

    /**
     * Descifra un valor sensible protegido con AES-256-GCM.
     */
    fun decrypt(encryptedBase64: String): String {
        if (encryptedBase64.isEmpty()) return ""
        return try {
            val combined = Base64.decode(encryptedBase64, Base64.NO_WRAP)
            if (combined.size <= GCM_IV_LENGTH) return ""

            val iv = ByteArray(GCM_IV_LENGTH)
            System.arraycopy(combined, 0, iv, 0, GCM_IV_LENGTH)

            val cipherTextSize = combined.size - GCM_IV_LENGTH
            val cipherText = ByteArray(cipherTextSize)
            System.arraycopy(combined, GCM_IV_LENGTH, cipherText, 0, cipherTextSize)

            val cipher = Cipher.getInstance(TRANSFORMATION)
            val spec = GCMParameterSpec(GCM_TAG_LENGTH, iv)
            cipher.init(Cipher.DECRYPT_MODE, getSecretKey(), spec)

            String(cipher.doFinal(cipherText), Charsets.UTF_8)
        } catch (e: Exception) {
            Log.e(TAG, "Error al descifrar dato: ${e.message}", e)
            ""
        }
    }

    /**
     * Guarda el token de autorización cifrado (sin almacenar valores por defecto)
     */
    fun saveAuthToken(token: String): Boolean {
        val clean = token.trim()
        if (clean.isEmpty()) return false
        val encrypted = encrypt(clean)
        if (encrypted.isEmpty()) return false
        prefs.edit().putString(KEY_AUTH_TOKEN, encrypted).apply()
        return true
    }

    /**
     * Obtiene el token de autorización descifrado o null si aún no ha sido provisionado por el usuario.
     */
    fun getAuthToken(): String? {
        val encrypted = prefs.getString(KEY_AUTH_TOKEN, null) ?: return null
        if (encrypted.isEmpty()) return null
        val decrypted = decrypt(encrypted)
        return decrypted.ifEmpty { null }
    }

    fun hasAuthToken(): Boolean = !getAuthToken().isNullOrEmpty()

    fun clearAuthToken() {
        prefs.edit().remove(KEY_AUTH_TOKEN).apply()
    }
}
