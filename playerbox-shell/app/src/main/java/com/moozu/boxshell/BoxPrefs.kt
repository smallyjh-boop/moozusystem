package com.moozu.boxshell

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 设置存储。设备密钥用 Android Keystore 里的 AES-GCM 密钥加密后再存（密钥材料不出 Keystore，App 卸载即失效），
 * 不引 androidx.security-crypto（已停止维护）。其余字段普通存储。
 */
class BoxPrefs(context: Context) {
    private val sp = context.getSharedPreferences("box", Context.MODE_PRIVATE)

    fun load(): BoxConfig = BoxConfig(
        baseUrl = sp.getString("base", null) ?: BuildConfig.DEFAULT_BASE_URL,
        tenantId = sp.getString("tenant", "")!!,
        storeId = sp.getString("store", "")!!,
        deviceCode = sp.getString("device", "")!!,
        secret = sp.getString("secret_enc", null)?.let { SecretStore.decrypt(it) } ?: "",
        mediaUrlTemplate = sp.getString("media", "")!!,
        placeholderSeconds = sp.getInt("placeholder", BoxConfig.DEFAULT_PLACEHOLDER_SECONDS),
        roomLabel = sp.getString("room", "")!!,
    )

    fun save(c: BoxConfig) {
        sp.edit()
            .putString("base", c.baseUrl).putString("tenant", c.tenantId).putString("store", c.storeId)
            .putString("device", c.deviceCode).putString("secret_enc", SecretStore.encrypt(c.secret))
            .putString("media", c.mediaUrlTemplate).putInt("placeholder", c.placeholderSeconds)
            .putString("room", c.roomLabel)
            .apply()
    }

    fun isConfigured(): Boolean = load().validate().isEmpty()
}

object SecretStore {
    private const val ALIAS = "moozu-box-secret"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as SecretKey?)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val out = c.iv + c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    /** 解不开（Keystore 被清、换机恢复备份）返回 null，需要重新填密钥 */
    fun decrypt(enc: String): String? = try {
        val b = Base64.decode(enc, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12))
        String(c.doFinal(b, 12, b.size - 12), Charsets.UTF_8)
    } catch (e: Exception) {
        null
    }
}
