package dev.postbox.android.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONObject

data class UpdateManifest(
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val sizeBytes: Long?,
    val notes: String,
)

object UpdateManifestParser {
    private val SHA256 = Regex("^[0-9a-f]{64}$")

    fun parse(raw: String): Result<UpdateManifest> = runCatching {
        val json = JSONObject(raw)
        val versionCode = json.optLong("versionCode", -1)
        require(versionCode > 0) { "Update manifest has no versionCode" }
        val versionName = json.optString("versionName").trim()
        require(versionName.isNotEmpty()) { "Update manifest has no versionName" }
        val apkUrl = json.optString("apkUrl").trim()
        require(apkUrl.startsWith("https://")) { "Update manifest apkUrl must use https" }
        val sha256 = json.optString("sha256").trim().lowercase(Locale.ROOT)
        require(SHA256.matches(sha256)) { "Update manifest sha256 is not a SHA-256 hex digest" }
        UpdateManifest(
            versionCode = versionCode,
            versionName = versionName,
            apkUrl = apkUrl,
            sha256 = sha256,
            sizeBytes = json.optLong("sizeBytes", -1).takeIf { it > 0 },
            notes = json.optString("notes").trim(),
        )
    }

    fun isNewer(manifest: UpdateManifest, currentVersionCode: Long): Boolean = manifest.versionCode > currentVersionCode
}

object ApkChecksum {
    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun matches(file: File, expected: String): Boolean = sha256Hex(file) == expected.trim().lowercase(Locale.ROOT)

    private const val BUFFER_BYTES = 64 * 1024
}

interface UpdateTransport {
    fun fetchText(url: String): String

    fun download(url: String, target: File, expectedBytes: Long?, onProgress: (Float) -> Unit)
}

class HttpUpdateTransport : UpdateTransport {
    override fun fetchText(url: String): String = open(url).useBody { input ->
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            out.write(buffer, 0, read)
            if (out.size() > MAX_MANIFEST_BYTES) throw IOException("Update manifest is too large")
        }
        out.toString(Charsets.UTF_8.name())
    }

    override fun download(url: String, target: File, expectedBytes: Long?, onProgress: (Float) -> Unit) {
        val connection = open(url)
        val total = expectedBytes ?: connection.contentLengthLong.takeIf { it > 0 }
        connection.useBody { input ->
            target.outputStream().buffered().use { output ->
                val buffer = ByteArray(64 * 1024)
                var copied = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    copied += read
                    if (copied > MAX_APK_BYTES) throw IOException("Update APK is too large")
                    output.write(buffer, 0, read)
                    if (total != null) onProgress((copied.toFloat() / total).coerceIn(0f, 1f))
                }
            }
        }
    }

    private fun open(url: String): HttpURLConnection {
        require(url.startsWith("https://")) { "Updates download over https only" }
        return (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("User-Agent", AppUpdater.USER_AGENT)
            setRequestProperty("Accept", "application/json, application/vnd.android.package-archive, */*")
        }
    }

    private fun <T> HttpURLConnection.useBody(block: (java.io.InputStream) -> T): T = try {
        if (responseCode !in 200..299) throw IOException("Update server answered HTTP $responseCode")
        inputStream.use(block)
    } finally {
        disconnect()
    }

    private companion object {
        const val TIMEOUT_MS = 20_000
        const val MAX_MANIFEST_BYTES = 64 * 1024
        const val MAX_APK_BYTES = 200L * 1024 * 1024
    }
}

class AppUpdater(
    private val cacheDir: File,
    private val currentVersionCode: Long,
    private val manifestUrl: String,
    private val transport: UpdateTransport = HttpUpdateTransport(),
) {
    fun check(): Result<UpdateManifest?> = runCatching {
        val manifest = UpdateManifestParser.parse(transport.fetchText(manifestUrl)).getOrThrow()
        manifest.takeIf { UpdateManifestParser.isNewer(it, currentVersionCode) }
    }

    fun download(manifest: UpdateManifest, onProgress: (Float) -> Unit = {}): Result<File> = runCatching {
        val dir = File(cacheDir, UPDATES_DIR).apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val partial = File(dir, "postbox-android.apk.part")
        val target = File(dir, "postbox-android-${manifest.versionCode}.apk")
        try {
            transport.download(manifest.apkUrl, partial, manifest.sizeBytes, onProgress)
            if (!ApkChecksum.matches(partial, manifest.sha256)) {
                throw IOException("Checksum mismatch. The download was discarded.")
            }
            if (!partial.renameTo(target)) throw IOException("Could not save the update")
            target
        } finally {
            partial.delete()
        }
    }

    companion object {
        const val USER_AGENT = "postbox-android"
        const val UPDATES_DIR = "updates"
        const val APK_MIME = "application/vnd.android.package-archive"

        fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

        fun installIntent(context: Context, apk: File): Intent {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
            return Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, APK_MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        fun installPermissionIntent(context: Context): Intent =
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
