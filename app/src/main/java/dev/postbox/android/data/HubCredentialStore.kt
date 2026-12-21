package dev.postbox.android.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class HubField { Url, Token }

sealed interface HubValidation {
    data class Valid(val normalizedUrl: String, val token: String) : HubValidation

    data class Invalid(val field: HubField, val message: String) : HubValidation {
        fun toException(): PostboxException = when (field) {
            HubField.Url -> PostboxException(PostboxErrorKind.InvalidUrl, message)
            HubField.Token -> PostboxException(PostboxErrorKind.InvalidToken, message)
        }
    }
}

object HubConfigValidator {
    const val LOOPBACK_HOST = "127.0.0.1"
    const val URL_FORMAT_MESSAGE = "Enter your Hub address, like https://hub.example.com"
    const val INSECURE_URL_MESSAGE = "Use https://. Plain http:// only works for 127.0.0.1"
    const val EMPTY_TOKEN_MESSAGE = "Paste your Hub Bearer token"
    const val TOKEN_FORMAT_MESSAGE = "The token must be printable ASCII with no spaces"

    fun validate(url: String, token: String, allowLoopback: Boolean = true): HubValidation {
        val endpoint = normalizeUrl(url, allowLoopback)
        if (endpoint is HubValidation.Invalid) return endpoint
        val cleanToken = token.trim()
        if (cleanToken.isEmpty()) return HubValidation.Invalid(HubField.Token, EMPTY_TOKEN_MESSAGE)
        if (!isValidToken(cleanToken)) return HubValidation.Invalid(HubField.Token, TOKEN_FORMAT_MESSAGE)
        return HubValidation.Valid((endpoint as HubValidation.Valid).normalizedUrl, cleanToken)
    }

    fun isValidToken(token: String): Boolean =
        token.isNotEmpty() && token.all { it.code in 0x21..0x7E }

    fun normalizeUrl(url: String, allowLoopback: Boolean = true): HubValidation {
        val trimmed = url.trim().trimEnd('/')
        val secure = when {
            trimmed.startsWith("https://") -> true
            trimmed.startsWith("http://") -> false
            else -> return invalidUrl()
        }
        val authority = trimmed.substringAfter("://")
        if (authority.isEmpty() || authority.any { it in FORBIDDEN_AUTHORITY_CHARS }) return invalidUrl()
        if (authority.toByteArray(Charsets.UTF_8).any { isControlOrSpace(it) }) return invalidUrl()
        val defaultPort = if (secure) 443 else 80
        val colon = authority.lastIndexOf(':')
        val host = if (colon >= 0) authority.substring(0, colon) else authority
        val port = if (colon >= 0) parsePort(authority.substring(colon + 1)) else defaultPort
        if (host.isEmpty() || port == null || port == 0) return invalidUrl()
        if (!secure && !(allowLoopback && host == LOOPBACK_HOST)) {
            return HubValidation.Invalid(HubField.Url, INSECURE_URL_MESSAGE)
        }
        val scheme = if (secure) "https" else "http"
        val base = if (port == defaultPort) "$scheme://$host" else "$scheme://$host:$port"
        return HubValidation.Valid(base, "")
    }

    private const val FORBIDDEN_AUTHORITY_CHARS = "/?#@\\"

    private fun invalidUrl() = HubValidation.Invalid(HubField.Url, URL_FORMAT_MESSAGE)

    private fun isControlOrSpace(byte: Byte): Boolean {
        val value = byte.toInt() and 0xFF
        return value <= 0x20 || value == 0x7F
    }

    private fun parsePort(raw: String): Int? {
        val digits = raw.removePrefix("+")
        if (digits.isEmpty() || !digits.all { it in '0'..'9' }) return null
        return digits.toIntOrNull()?.takeIf { it in 0..65535 }
    }
}

interface SecretCipher {
    fun encrypt(plain: ByteArray): ByteArray

    fun decrypt(sealed: ByteArray): ByteArray
}

class AndroidKeystoreCipher(private val alias: String = KEY_ALIAS) : SecretCipher {
    override fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        return byteArrayOf(iv.size.toByte()) + iv + cipher.doFinal(plain)
    }

    override fun decrypt(sealed: ByteArray): ByteArray {
        val ivSize = sealed.firstOrNull()?.toInt() ?: 0
        require(ivSize in 12..16 && sealed.size > 1 + ivSize) { "sealed secret is malformed" }
        val iv = sealed.copyOfRange(1, 1 + ivSize)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(sealed, 1 + ivSize, sealed.size - 1 - ivSize)
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(alias, null) as? SecretKey
        if (existing != null) return existing
        val purposes = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        val spec = KeyGenParameterSpec.Builder(alias, purposes)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        const val KEY_ALIAS = "postbox_hub_credentials_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}

class HubCredentialStore(private val prefs: SharedPreferences, private val cipher: SecretCipher) {
    fun load(): HubCredentials? {
        val url = open(KEY_URL) ?: return null
        val token = open(KEY_TOKEN) ?: return null
        return HubCredentials(url, token)
    }

    fun save(credentials: HubCredentials) {
        prefs.edit()
            .putString(KEY_URL, seal(credentials.hubUrl))
            .putString(KEY_TOKEN, seal(credentials.bearerToken))
            .apply()
    }

    fun clear() {
        prefs.edit().remove(KEY_URL).remove(KEY_TOKEN).apply()
    }

    private fun seal(value: String): String =
        Base64.getEncoder().encodeToString(cipher.encrypt(value.toByteArray(Charsets.UTF_8)))

    private fun open(key: String): String? {
        val stored = prefs.getString(key, null) ?: return null
        return runCatching {
            String(cipher.decrypt(Base64.getDecoder().decode(stored)), Charsets.UTF_8)
        }.getOrNull()
    }

    companion object {
        const val PREFS_NAME = "postbox_hub_credentials"
        private const val KEY_URL = "hub_url_sealed"
        private const val KEY_TOKEN = "hub_token_sealed"

        fun create(context: Context): HubCredentialStore {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return HubCredentialStore(prefs, AndroidKeystoreCipher())
        }
    }
}

class ThemePreferences(private val prefs: SharedPreferences) {
    fun load(): ThemeMode {
        val stored = prefs.getString(KEY_THEME, null)
        return ThemeMode.entries.firstOrNull { it.name == stored } ?: ThemeMode.ZincDark
    }

    fun save(mode: ThemeMode) {
        prefs.edit().putString(KEY_THEME, mode.name).apply()
    }

    fun loadDictationLanguage(): DictationLanguage =
        DictationLanguage.fromWire(prefs.getString(KEY_DICTATION_LANGUAGE, null))

    fun saveDictationLanguage(language: DictationLanguage) {
        prefs.edit().putString(KEY_DICTATION_LANGUAGE, language.wire).apply()
    }

    companion object {
        const val PREFS_NAME = "postbox_settings"
        private const val KEY_THEME = "theme_mode"
        private const val KEY_DICTATION_LANGUAGE = "dictation_language"

        fun create(context: Context): ThemePreferences =
            ThemePreferences(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
    }
}
