package com.squads.app.data

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup

data class AmsUploadedImage(
    val objectId: String,
    val url: String,
    val filename: String,
    val width: Int,
    val height: Int,
)

data class ComposedChatMessage(
    val html: String,
    val plainText: String,
    val amsReferences: List<String>,
    val imageUrls: List<String>,
)

/** A file shared in a message, as its chip shows it. Without a [url] it cannot be opened. */
data class SharedFile(
    val name: String,
    val url: String?,
    val isBlocked: Boolean,
) {
    val kind: String get() =
        name
            .substringAfterLast('.', "")
            .takeIf { it.length in 1..5 }
            .orEmpty()
            .lowercase()
}

/**
 * Pure builder & parser for Teams `RichText/Html` messages with replies, inline AMS images,
 * and non-image / security-blocked file attachments from `properties.files`.
 */
object ChatMessageComposer {
    private val WHITESPACE_RUN = Regex("\\s+")
    private val IMAGE_FILE_TYPES = setOf("png", "jpg", "jpeg", "gif", "bmp", "webp", "svg")
    private val BLOCKED_FILE_STATES = setOf("blocked", "malware", "malicious", "infected", "quarantined")

    fun compose(
        text: String,
        replyTo: ChatMessage? = null,
        senderDisplayName: String = "You",
        images: List<AmsUploadedImage> = emptyList(),
    ): ComposedChatMessage {
        val bodyHtml = text.escapeForTeamsHtml()
        val htmlParts = mutableListOf<String>()

        if (replyTo != null) {
            val replyName =
                (if (replyTo.isFromMe) senderDisplayName else replyTo.senderName)
                    .replace(WHITESPACE_RUN, " ")
                    .trim()
                    .escapeForTeamsHtml()
            val preview = replyTo.content.take(200).escapeForTeamsHtml()
            htmlParts +=
                "<blockquote itemtype=\"http://schema.skype.com/Reply\">" +
                "<strong>$replyName</strong>" +
                "<div itemprop=\"preview\">$preview</div>" +
                "</blockquote>"
        }

        if (bodyHtml.isNotBlank()) {
            htmlParts += if (replyTo != null || images.isNotEmpty()) "<p>$bodyHtml</p>" else bodyHtml
        }

        for (img in images) {
            val safeUrl = img.url.escapeForTeamsHtml()
            val safeId = img.objectId.escapeForTeamsHtml()
            val safeAlt = img.filename.escapeForTeamsHtml()
            htmlParts +=
                "<p><img itemscope=\"\" itemtype=\"http://schema.skype.com/AMSImage\" " +
                "src=\"$safeUrl\" itemid=\"$safeId\" width=\"${img.width}\" height=\"${img.height}\" alt=\"$safeAlt\"></p>"
        }

        val plainSummary =
            buildList {
                if (text.isNotBlank()) add(text.trim())
                if (images.isNotEmpty()) add(if (images.size == 1) "[Image]" else "[${images.size} images]")
            }.joinToString(" ")

        return ComposedChatMessage(
            html = htmlParts.joinToString(""),
            plainText = plainSummary,
            amsReferences = images.map { it.objectId },
            imageUrls = images.map { it.url },
        )
    }

    /**
     * Extracts non-image file attachments (and security-blocked/malicious file notices)
     * from Teams message `properties.files` so file-only messages and blocked files
     * are visible in the chat instead of being dropped.
     */
    fun parseNonImageFiles(
        properties: JSONObject?,
        existingHtml: String = "",
    ): String {
        if (properties == null) return ""
        val filesStr = properties.optString("files", "")
        if (filesStr.isBlank() || filesStr == "[]") return ""

        val files =
            try {
                JSONArray(filesStr)
            } catch (_: Exception) {
                return ""
            }

        val htmlParts = mutableListOf<String>()
        val links by lazy {
            Jsoup
                .parse(existingHtml)
                .select("a[href]")
                .map { it.attr("href") }
                .toSet()
        }

        for (i in 0 until files.length()) {
            val file = files.optJSONObject(i) ?: continue
            val fileType = file.optString("fileType", "").lowercase()
            val fileName =
                file
                    .str("fileName")
                    .ifBlank { file.str("title") }
                    .ifBlank { "Attachment" }
            val fileInfo = file.optJSONObject("fileInfo")
            val isBlocked = isBlockedFile(file)

            // Image attachments that are not blocked are already rendered by parseFileAttachmentImages.
            if (fileType in IMAGE_FILE_TYPES && !isBlocked) continue

            val objectUrl =
                file
                    .str("objectUrl")
                    .ifBlank { fileInfo?.str("shareUrl").orEmpty() }
                    .ifBlank { fileInfo?.str("fileUrl").orEmpty() }

            // Avoid duplicating a link already present in the message body.
            if (!isBlocked && objectUrl.isNotBlank() && objectUrl in links) continue

            val safeName = fileName.escapeForTeamsHtml()
            if (isBlocked) {
                htmlParts += "<p><strong>⚠ $safeName</strong> <em>(blocked by security policy)</em></p>"
            } else if (objectUrl.isNotBlank()) {
                val safeUrl = objectUrl.escapeForTeamsHtml()
                htmlParts += "<p>📎 <a href=\"$safeUrl\">$safeName</a></p>"
            } else {
                htmlParts += "<p>📎 $safeName</p>"
            }
        }

        return htmlParts.joinToString("")
    }

    /** Reads back the files of [parseNonImageFiles], which Room stores as HTML. */
    fun sharedFiles(fileNoticesHtml: String): List<SharedFile> =
        if (fileNoticesHtml.isBlank()) {
            emptyList()
        } else {
            Jsoup.parse(fileNoticesHtml).select("p").map { p ->
                val blocked = p.selectFirst("strong")
                SharedFile(
                    name =
                        (blocked ?: p)
                            .text()
                            .removePrefix("⚠")
                            .removePrefix("📎")
                            .trim(),
                    url = p.selectFirst("a[href]")?.attr("href"),
                    isBlocked = blocked != null,
                )
            }
        }

    /** Copies the files and image references of [original] into an [edit], which would otherwise leave them out. */
    internal fun keepAttachments(
        edit: JSONObject,
        original: JSONObject,
        hasFiles: Boolean,
    ) {
        val files = original.optJSONObject("properties")?.str("files").orEmpty()
        val found = files.isNotBlank() && files != "[]"
        // Better no edit than an edit that removes the file for everyone.
        check(found || !hasFiles) { "Attached files not found" }
        if (found) edit.getJSONObject("properties").put("files", files)
        original.optJSONArray("amsreferences")?.let { edit.put("amsreferences", it) }
    }

    internal fun isDeleted(properties: JSONObject?): Boolean = properties?.str("deletetime").orEmpty().let { it.isNotBlank() && it != "0" }

    // A message-level policy_violation can concern text or an overridden decision.
    internal fun isBlockedFile(file: JSONObject): Boolean =
        file.optString("state").lowercase() in BLOCKED_FILE_STATES ||
            file.optBoolean("isMalware") ||
            file.optJSONObject("fileInfo")?.optBoolean("isMalware") == true ||
            file.optBoolean("malware") ||
            file.optJSONObject("malware")?.optString("verdict")?.lowercase() in BLOCKED_FILE_STATES
}

/** What the chat list shows for a chat whose last message is this one. */
internal fun ChatMessage.listPreview(): String =
    when {
        content.isNotBlank() -> content
        imageUrls.isNotEmpty() -> "Sent a photo"
        fileNoticesHtml.isNotBlank() -> "Sent an attachment"
        else -> ""
    }
