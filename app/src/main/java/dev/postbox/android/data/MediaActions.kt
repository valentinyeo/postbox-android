package dev.postbox.android.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale
import java.util.UUID

object MediaActions {
    fun formatFileSize(bytes: Long?): String {
        val size = bytes ?: return ""
        return when {
            size < 1024L -> "$size B"
            size < 1_048_576L -> "${(size + 1023L) / 1024L} KB"
            else -> String.format(Locale.ROOT, "%.1f MB", size / 1_048_576.0)
        }
    }

    fun formatDuration(totalSecs: Int): String {
        val clamped = totalSecs.coerceAtLeast(0)
        val mins = clamped / 60
        val secs = clamped % 60
        return String.format(Locale.ROOT, "%d:%02d", mins, secs)
    }

    fun formatDurationMs(ms: Long): String = formatDuration((ms / 1000L).toInt())

    fun inferMimeType(filename: String): String = when (filename.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "mp4", "m4v" -> "video/mp4"
        "mov" -> "video/quicktime"
        "webm" -> "video/webm"
        "ogg", "opus" -> "audio/ogg"
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        "pdf" -> "application/pdf"
        "txt" -> "text/plain"
        "zip" -> "application/zip"
        else -> "application/octet-stream"
    }

    fun inferMediaKind(filename: String, mimeType: String?): String {
        val mime = (mimeType?.takeIf { it.isNotBlank() } ?: inferMimeType(filename)).lowercase()
        return when {
            mime == "image/gif" -> "gif"
            mime.startsWith("image/") -> "image"
            mime.startsWith("video/") -> "video"
            mime.startsWith("audio/") -> "audio"
            else -> "document"
        }
    }

    fun stageUriToCache(context: Context, uri: Uri): Result<StagedAttachment> = runCatching {
        val resolver = context.contentResolver
        val queried = queryDisplayNameAndSize(context, uri)
        val mime = resolver.getType(uri)?.takeIf { it.isNotBlank() }
            ?: queried.first?.let(::inferMimeType)
            ?: "application/octet-stream"
        val fallbackExt = extensionForMime(mime)
        val rawName = queried.first?.takeIf { it.isNotBlank() } ?: "attachment$fallbackExt"
        val safeName = rawName.replace(Regex("[^A-Za-z0-9._ -]"), "_")
        val dir = File(context.cacheDir, "staged_attachments").apply { mkdirs() }
        val target = File(dir, "${UUID.randomUUID()}-$safeName")
        val input = resolver.openInputStream(uri) ?: error("Unable to open selected file")
        input.use { src -> target.outputStream().use { dst -> src.copyTo(dst) } }
        val bytes = target.length()
        StagedAttachment(
            id = UUID.randomUUID().toString(),
            filePath = target.absolutePath,
            filename = safeName,
            mimeType = mime,
            mediaKind = inferMediaKind(safeName, mime),
            fileSize = bytes,
        )
    }

    fun createCameraCaptureFile(context: Context): Pair<File, Uri> {
        val dir = File(context.cacheDir, "camera_captures").apply { mkdirs() }
        val file = File(dir, "photo-${System.currentTimeMillis()}.jpg")
        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, file)
        return file to uri
    }

    fun saveMediaToGallery(
        context: Context,
        filePath: String,
        filename: String,
        mimeType: String,
    ): Result<String> = runCatching {
        val source = File(filePath)
        require(source.isFile) { "Media file is not available locally" }
        val cleanName = filename.ifBlank { source.name }.replace(Regex("[^A-Za-z0-9._ -]"), "_")
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = when {
                mimeType.startsWith("image/") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                mimeType.startsWith("video/") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
            }
            val relDir = when {
                mimeType.startsWith("image/") -> "${Environment.DIRECTORY_PICTURES}/Postbox"
                mimeType.startsWith("video/") -> "${Environment.DIRECTORY_MOVIES}/Postbox"
                else -> "${Environment.DIRECTORY_DOWNLOADS}/Postbox"
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, cleanName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val inserted = resolver.insert(collection, values) ?: error("Could not create MediaStore entry")
            resolver.openOutputStream(inserted)?.use { dst ->
                source.inputStream().use { src -> src.copyTo(dst) }
            } ?: error("Could not write to gallery")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(inserted, values, null, null)
            cleanName
        } else {
            val downloads = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.cacheDir
            val outDir = File(downloads, "Postbox").apply { mkdirs() }
            val dest = File(outDir, cleanName)
            source.copyTo(dest, overwrite = true)
            cleanName
        }
    }

    fun shareMediaFile(context: Context, filePath: String, mimeType: String): Result<Unit> = runCatching {
        val source = File(filePath)
        require(source.isFile) { "Media file is not available locally" }
        val shareDir = File(context.cacheDir, "shared_media").apply { mkdirs() }
        val shareFile = File(shareDir, source.name)
        if (source.canonicalPath != shareFile.canonicalPath) {
            source.copyTo(shareFile, overwrite = true)
        }
        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, shareFile)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType.ifBlank { "*/*" }
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "Share media").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    private fun queryDisplayNameAndSize(context: Context, uri: Uri): Pair<String?, Long?> {
        var name: String? = null
        var size: Long? = null
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0) name = cursor.getString(nameIdx)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                    }
                }
        }
        return name to size
    }

    private fun extensionForMime(mime: String): String = when (mime.lowercase()) {
        "image/png" -> ".png"
        "image/jpeg" -> ".jpg"
        "image/gif" -> ".gif"
        "image/webp" -> ".webp"
        "video/mp4" -> ".mp4"
        "audio/ogg" -> ".ogg"
        "application/pdf" -> ".pdf"
        else -> ".bin"
    }
}
