package com.squads.app.ui.mail

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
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

    @Synchronized
    fun saveToCacheAndOpen(
        context: Context,
        downloadGeneration: Long,
        fileName: String,
        contentType: String,
        bytes: ByteArray,
    ): Boolean {
        // A download started before logout or a tenant switch must not recreate the cache.
        if (generation != downloadGeneration) return false
        val dir = File(context.cacheDir, "mail_attachments").apply { mkdirs() }
        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.').ifBlank { "attachment" }
        val outFile = File(dir, safeName)
        outFile.writeBytes(bytes)

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
        val mime = contentType.ifBlank { "*/*" }
        val viewIntent =
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        return try {
            context.startActivity(Intent.createChooser(viewIntent, fileName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Exception) {
            false
        }
    }

    fun formatSize(bytes: Long): String =
        when {
            bytes <= 0L -> ""
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        }
}
