package com.squads.app.data

import org.json.JSONArray
import org.json.JSONObject

data class AmsUploadedImage(
    val objectId: String,
    val url: String,
    val filename: String,
)

data class ComposedChatMessage(
    val html: String,
    val plainText: String,
    val amsReferences: List<String>,
    val imageUrls: List<String>,
)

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
                "src=\"$safeUrl\" itemid=\"$safeId\" alt=\"$safeAlt\"></p>"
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
    ): Pair<String, String> {
        if (properties == null) return "" to ""
        val filesStr = properties.optString("files", "")
        if (filesStr.isBlank() || filesStr == "[]") return "" to ""

        val hasPolicyViolation =
            !properties.isNull("policy_violation") &&
                properties.optString("policy_violation", "").isNotBlank() &&
                properties.optString("policy_violation", "") != "null"

        val files =
            try {
                JSONArray(filesStr)
            } catch (_: Exception) {
                return "" to ""
            }

        val plainParts = mutableListOf<String>()
        val htmlParts = mutableListOf<String>()

        for (i in 0 until files.length()) {
            val file = files.optJSONObject(i) ?: continue
            val fileType = file.optString("fileType", "").lowercase()
            val fileName =
                file
                    .optString("fileName", "")
                    .ifBlank { file.optString("title", "") }
                    .ifBlank { "Attachment" }
            val state = file.optString("state", "").lowercase()
            val fileInfo = file.optJSONObject("fileInfo")
            val isBlocked =
                state in BLOCKED_FILE_STATES ||
                    file.optBoolean("isMalware", false) ||
                    fileInfo?.optBoolean("isMalware", false) == true ||
                    !file.isNull("malware") ||
                    hasPolicyViolation

            // Image attachments that are not blocked are already rendered by parseFileAttachmentImages.
            if (fileType in IMAGE_FILE_TYPES && !isBlocked) continue

            val objectUrl =
                file
                    .optString("objectUrl", "")
                    .ifBlank { fileInfo?.optString("shareUrl", "").orEmpty() }
                    .ifBlank { fileInfo?.optString("fileUrl", "").orEmpty() }

            // Avoid duplicating a link already present in the message body.
            if (!isBlocked && objectUrl.isNotBlank() && existingHtml.contains(objectUrl)) continue

            val safeName = fileName.escapeForTeamsHtml()
            if (isBlocked) {
                plainParts += "⚠ $fileName (blocked by security policy)"
                htmlParts += "<p><strong>⚠ $safeName</strong> <em>(blocked by security policy)</em></p>"
            } else if (objectUrl.isNotBlank()) {
                val safeUrl = objectUrl.escapeForTeamsHtml()
                plainParts += "📎 $fileName"
                htmlParts += "<p>📎 <a href=\"$safeUrl\">$safeName</a></p>"
            } else {
                plainParts += "📎 $fileName"
                htmlParts += "<p>📎 $safeName</p>"
            }
        }

        return plainParts.joinToString("\n") to htmlParts.joinToString("")
    }
}
