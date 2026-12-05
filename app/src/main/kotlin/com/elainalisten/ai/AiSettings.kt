package com.elainalisten.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.core.content.edit
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

internal enum class AiUse(val label: String) { Writing("写作"), Translation("翻译") }

internal data class AiEndpoint(val name: String, val url: String, val model: String) {
    val isDeepSeek: Boolean get() = url == deepSeekUrl

    fun valid(): Boolean {
        val address = url.toHttpUrlOrNull() ?: return false
        return name.isNotBlank() && address.isHttps && address.username.isEmpty() && address.password.isEmpty() &&
            address.query == null && address.fragment == null && model.isNotBlank()
    }

    companion object {
        const val deepSeekUrl = "https://api.deepseek.com/chat/completions"
        val default = AiEndpoint("DeepSeek", deepSeekUrl, "deepseek-flash")
    }
}

internal class AiSettings(context: Context, private val namespace: String = "ai") {
    private val preferences = context.getSharedPreferences("${namespace}_options", Context.MODE_PRIVATE)
    private val privateDir = context.noBackupFilesDir
    private val enabledState = MutableStateFlow(preferences.getBoolean("enabled", false))
    val enabled = enabledState.asStateFlow()

    fun enable(value: Boolean) {
        preferences.edit { putBoolean("enabled", value) }
        enabledState.value = value
    }

    fun endpoint(use: AiUse): AiEndpoint {
        val name = use.name
        val default = AiEndpoint.default
        return AiEndpoint(
            preferences.getString("${name}_name", null) ?: default.name,
            preferences.getString("${name}_url", null) ?: default.url,
            preferences.getString("${name}_model", null) ?: default.model,
        )
    }

    @Synchronized
    fun save(use: AiUse, endpoint: AiEndpoint, newSecret: String, clearSecret: Boolean) {
        require(endpoint.valid())
        require(newSecret.length <= 1024 && newSecret.all { it.code in 33..126 })
        val name = use.name
        if (newSecret.isNotEmpty()) {
            val cipher = Cipher.getInstance(transformation)
            cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
            val payload = JSONObject().put("url", endpoint.url).put("key", newSecret)
            val encrypted = cipher.iv + cipher.doFinal(payload.toString().toByteArray(Charsets.UTF_8))
            val file = secretFile(use)
            val output = file.startWrite()
            try {
                output.write(encrypted)
                file.finishWrite(output)
            } catch (failure: Exception) {
                file.failWrite(output)
                throw failure
            }
        } else if (clearSecret || this.endpoint(use).url != endpoint.url) {
            secretFile(use).delete()
        }
        check(preferences.edit().putString("${name}_name", endpoint.name).putString("${name}_url", endpoint.url)
            .putString("${name}_model", endpoint.model).commit())
    }

    @Synchronized
    fun secret(use: AiUse, endpoint: AiEndpoint): String? = try {
        val bytes = secretFile(use).readFully()
        val cipher = Cipher.getInstance(transformation)
        cipher.init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(128, bytes, 0, 12))
        val payload = JSONObject(cipher.doFinal(bytes, 12, bytes.size - 12).toString(Charsets.UTF_8))
        payload.getString("key").takeIf { payload.getString("url") == endpoint.url }
    } catch (_: Exception) {
        null
    }

    private fun secretFile(use: AiUse) = AtomicFile(File(privateDir, "$namespace-${use.name}.credential"))

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            generateKey()
        }
    }

    private companion object {
        const val transformation = "AES/GCM/NoPadding"
        const val alias = "elaina-ai-provider"
    }
}
