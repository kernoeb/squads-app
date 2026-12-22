package com.squads.app.ui.mail

import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File
import java.io.OutputStream
import java.util.Locale

object MailAttachmentHelper {
    @Volatile
    var generation = 0L
        private set

    @Synchronized
    fun clearCache(cacheDir: File) {
        generation++
        File(cacheDir, "mail_attachments").deleteRecursively()
    }

    internal suspend fun downloadToCache(
        cacheDir: File,
        downloadGeneration: Long,
        fileName: String,
        download: suspend (OutputStream) -> Unit,
    ): File? {
        val temp =
            synchronized(this) {
                if (generation != downloadGeneration) return null
                val dir = File(cacheDir, "mail_attachments").apply { mkdirs() }
                File.createTempFile("download-", ".part", dir)
            }
        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.').ifBlank { "attachment" }
        try {
            temp.outputStream().buffered().use { download(it) }
            // Never publish a partial download or one from a previous session.
            return synchronized(this) {
                if (generation != downloadGeneration) return null
                val file = File(temp.parentFile, safeName)
                check(temp.renameTo(file))
                file
            }
        } finally {
            temp.delete()
        }
    }

    @Synchronized
    fun open(
        context: Context,
        downloadGeneration: Long,
        outFile: File,
        contentType: String,
    ): Boolean {
        if (generation != downloadGeneration) return false
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
        val mime = mimeTypeFor(contentType, outFile.extension) { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }
        val viewIntent =
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        return try {
            context.startActivity(Intent.createChooser(viewIntent, outFile.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Exception) {
            false
        }
    }

    // Many mail clients label every file application/octet-stream, which no viewer app opens. The extension says more.
    internal fun mimeTypeFor(
        contentType: String,
        extension: String,
        fromExtension: (String) -> String?,
    ): String {
        val declared = contentType.substringBefore(';').trim().lowercase(Locale.US)
        if (declared.isNotEmpty() && declared != "application/octet-stream") return declared
        return fromExtension(extension.lowercase(Locale.US)) ?: declared.ifEmpty { "*/*" }
    }

    fun formatSize(bytes: Long): String =
        when {
            bytes <= 0L -> ""
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        }
}
