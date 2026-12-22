package com.squads.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MailApi
    @Inject
    constructor(
        private val api: TeamsApiClient,
    ) {
        suspend fun getMailFolders(): List<MailFolder> {
            if (api.isDemoMode) return api.mockRepository.getMailFolders()
            val url = "https://graph.microsoft.com/v1.0/me/mailFolders?\$top=25"
            val arr = JSONObject(api.graphGet(url)).optJSONArray("value") ?: return emptyList()
            return arr.objects().map { f ->
                MailFolder(
                    id = f.optString("id"),
                    displayName = f.optString("displayName"),
                    unreadItemCount = f.optInt("unreadItemCount", 0),
                )
            }
        }

        suspend fun getMailPage(
            limit: Int = 25,
            folderId: String? = null,
            nextLink: String? = null,
        ): MailPage {
            if (api.isDemoMode) {
                return MailPage(
                    messages = if (nextLink == null) api.mockRepository.getMail(folderId) else emptyList(),
                    nextLink = null,
                )
            }
            val url =
                if (nextLink != null) {
                    require(isAllowedGraphUrl(nextLink)) { "Unexpected mail nextLink host" }
                    nextLink
                } else {
                    val base =
                        if (folderId != null) {
                            "$GRAPH_BASE/me/mailFolders/$folderId/messages"
                        } else {
                            "$GRAPH_BASE/me/messages"
                        }
                    "$base?\$top=$limit&\$orderby=receivedDateTime desc&\$select=$SEARCH_FIELDS,body"
                }
            val page = JSONObject(api.graphGet(url))
            // A malformed response must not look like an authoritative empty folder.
            val arr = page.getJSONArray("value")
            val next = page.optString("@odata.nextLink", "").takeIf { it.isNotEmpty() }
            require(next == null || isAllowedGraphUrl(next)) { "Unexpected mail nextLink host" }
            return MailPage(
                messages = arr.objects().map { parseMailMessage(it, folderId ?: "") },
                nextLink = next,
            )
        }

        /** Searches every folder on the server. Graph sorts the results by date sent, newest first. */
        suspend fun searchMail(
            query: String,
            limit: Int = 25,
        ): List<MailMessage> {
            if (api.isDemoMode) return api.mockRepository.searchMail(query)
            val url = mailSearchUrl(query, limit) ?: return emptyList()
            val arr = JSONObject(api.graphGet(url)).optJSONArray("value") ?: return emptyList()
            return arr.objects().map { parseMailMessage(it) }
        }

        suspend fun getMailDetail(messageId: String): MailMessage {
            if (api.isDemoMode) return api.mockRepository.getMailDetail(messageId)
            // Expanding all contentBytes here would buffer even large downloadable files as Base64.
            val url = "$GRAPH_BASE/me/messages/$messageId"
            val json = JSONObject(api.graphGet("$url?\$expand=attachments(\$select=id,name,size,contentType,isInline)"))
            val mail = parseMailMessage(json)
            val attachmentsArr = json.optJSONArray("attachments") ?: return mail
            return resolveAttachments(mail, attachmentsArr) { id ->
                JSONObject(api.graphGet("$url/attachments/$id"))
            }
        }

        suspend fun downloadAttachment(
            messageId: String,
            attachmentId: String,
            destination: OutputStream,
        ) {
            if (api.isDemoMode) {
                destination.write("Demo attachment content".toByteArray())
                return
            }
            val url = "$GRAPH_BASE/me/messages/$messageId/attachments/$attachmentId/\$value"
            api.graphRequest("GET", url, destination = destination)
        }

        suspend fun setRead(
            messageId: String,
            isRead: Boolean,
        ) {
            if (api.isDemoMode) {
                api.mockRepository.setMailRead(messageId, isRead)
                return
            }
            val payload = JSONObject().put("isRead", isRead).toString()
            api.graphRequest("PATCH", "$GRAPH_BASE/me/messages/$messageId", payload)
        }

        suspend fun deleteMail(messageId: String) {
            if (api.isDemoMode) {
                api.mockRepository.deleteMail(messageId)
                return
            }
            api.graphRequest("DELETE", "$GRAPH_BASE/me/messages/$messageId")
        }

        suspend fun moveMail(
            messageId: String,
            destinationFolderId: String,
        ) {
            if (api.isDemoMode) {
                api.mockRepository.moveMail(messageId, destinationFolderId)
                return
            }
            val payload = JSONObject().put("destinationId", destinationFolderId).toString()
            api.graphPost("$GRAPH_BASE/me/messages/$messageId/move", payload)
        }

        suspend fun wellKnownFolderId(name: String): String {
            if (api.isDemoMode) return name
            val json = JSONObject(api.graphGet("$GRAPH_BASE/me/mailFolders/$name?\$select=id"))
            return json.getString("id").also { require(it.isNotBlank()) }
        }

        suspend fun getGraphToken(): String? = api.getHomeGraphToken()

        companion object {
            internal suspend fun resolveAttachments(
                mail: MailMessage,
                attachmentsArr: JSONArray,
                loadInline: suspend (String) -> JSONObject,
            ): MailMessage {
                val referenced = CID_REGEX.findAll(mail.body).map { it.groupValues[2] }.toSet()
                val files =
                    attachmentsArr.objects().filter { isFileAttachment(it) && it.str("id").isNotBlank() }
                // Pick what to fetch first, in mail order, so the size budget does not depend on timing.
                var inlineBudget = 4L * 1024 * 1024
                val toFetch =
                    if (referenced.isEmpty()) {
                        emptySet()
                    } else {
                        files
                            .filter { att ->
                                val size = att.optLong("size", 0L)
                                // Some clients label body images application/octet-stream, so the type is not checked.
                                (att.optBoolean("isInline") && size in 1..inlineBudget).also { if (it) inlineBudget -= size }
                            }.map { it.str("id") }
                            .toSet()
                    }
                val gate = Semaphore(MAX_PARALLEL_INLINE)
                val fetched =
                    coroutineScope {
                        toFetch
                            .map { id ->
                                async {
                                    gate.withPermit {
                                        id to
                                            try {
                                                loadInline(id)
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (_: Exception) {
                                                null
                                            }
                                    }
                                }
                            }.awaitAll()
                            .toMap()
                    }
                val cidMap = mutableMapOf<String, String>()
                val visibleAttachments = mutableListOf<MailAttachment>()
                for (att in files) {
                    val attId = att.str("id")
                    val contentType = att.str("contentType", "application/octet-stream")
                    val inline = fetched[attId]
                    val cid = inline?.str("contentId")?.trim('<', '>')
                    val bytes = inline?.str("contentBytes")
                    if (cid != null && cid in referenced && !bytes.isNullOrEmpty()) {
                        cidMap[cid] = "data:$contentType;base64,$bytes"
                        continue
                    }
                    visibleAttachments +=
                        MailAttachment(
                            id = attId,
                            name = att.optString("name", "Attachment"),
                            contentType = contentType,
                            size = att.optLong("size", 0L),
                            isInline = false,
                        )
                }
                // An image left unresolved (too large, or failed to load) stays a chip; a blank pixel avoids a broken icon.
                val body =
                    if (referenced.isEmpty()) {
                        mail.body
                    } else {
                        CID_REGEX.replace(mail.body) { match ->
                            match.groupValues[1] + (cidMap[match.groupValues[2]] ?: BLANK_IMAGE)
                        }
                    }
                return mail.copy(body = body, attachments = visibleAttachments)
            }

            internal fun parseMailMessage(
                m: JSONObject,
                folderId: String = "",
            ): MailMessage {
                val from = m.optJSONObject("from")?.optJSONObject("emailAddress")
                val toList =
                    (m.optJSONArray("toRecipients") ?: JSONArray())
                        .objects()
                        .map { it.optJSONObject("emailAddress")?.optString("address", "") ?: "" }

                return MailMessage(
                    id = m.optString("id"),
                    subject = m.optString("subject", "(No subject)"),
                    bodyPreview = m.optString("bodyPreview", ""),
                    body = m.optJSONObject("body")?.optString("content", "") ?: "",
                    fromName = from?.optString("name", "Unknown") ?: "Unknown",
                    fromAddress = from?.optString("address", "") ?: "",
                    toRecipients = toList,
                    receivedDateTime = parseTimestamp(m.optString("receivedDateTime", "")),
                    isRead = m.optBoolean("isRead", true),
                    isDraft = m.optBoolean("isDraft", false),
                    hasAttachments = m.optBoolean("hasAttachments", false),
                    importance = MailImportance.fromString(m.optString("importance", "normal")),
                    folderId = m.optString("parentFolderId", folderId),
                )
            }

            private const val GRAPH_BASE = "https://graph.microsoft.com/v1.0"
            private const val GRAPH_HOST_PREFIX = "https://graph.microsoft.com/"
            private const val MAX_PARALLEL_INLINE = 4
            private const val BLANK_IMAGE = "data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7"

            // Only where an image is loaded: "CID:12345" in the text of an email is not an image.
            private val CID_REGEX =
                Regex(
                    """(\b(?:src|background)\s*=\s*["']?|url\(\s*["']?)cid:([^"'\s)>]+)""",
                    RegexOption.IGNORE_CASE,
                )
            private val SEARCH_SPECIAL = Regex("""["\\]""")
            private const val SEARCH_FIELDS =
                "id,subject,bodyPreview,from,toRecipients,receivedDateTime,isRead,isDraft,hasAttachments,importance,parentFolderId"

            internal fun isAllowedGraphUrl(url: String): Boolean = url.startsWith(GRAPH_HOST_PREFIX)

            internal fun isFileAttachment(attachment: JSONObject): Boolean =
                attachment.optString("@odata.type") == "#microsoft.graph.fileAttachment"

            // Null when nothing is left to search. Quotes and backslashes are dropped:
            // the whole term sits inside one pair of quotes.
            internal fun mailSearchUrl(
                query: String,
                limit: Int,
            ): String? {
                val term = query.replace(SEARCH_SPECIAL, " ").trim()
                if (term.isEmpty()) return null
                return "https://graph.microsoft.com/v1.0/me/messages"
                    .toHttpUrl()
                    .newBuilder()
                    .addQueryParameter("\$search", "\"$term\"")
                    .addQueryParameter("\$top", limit.toString())
                    .addQueryParameter("\$select", SEARCH_FIELDS)
                    .build()
                    .toString()
            }
        }
    }
