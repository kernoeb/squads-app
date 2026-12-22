package com.squads.app.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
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
                    "$base?\$top=$limit&\$orderby=receivedDateTime desc&\$select=$SEARCH_FIELDS"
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
            val json = JSONObject(api.graphGet("$GRAPH_BASE/me/messages/$messageId?\$expand=attachments"))
            val mail = parseMailMessage(json)
            val attachmentsArr = json.optJSONArray("attachments") ?: return mail
            val cidMap = mutableMapOf<String, String>()
            val visibleAttachments = mutableListOf<MailAttachment>()
            for (att in attachmentsArr.objects()) {
                if (!isFileAttachment(att)) continue
                val isInline = att.optBoolean("isInline", false)
                if (isInline) {
                    val contentId = att.optString("contentId", "").ifEmpty { continue }
                    val contentType = att.optString("contentType", "image/png")
                    val contentBytes = att.optString("contentBytes", "").ifEmpty { continue }
                    cidMap[contentId] = "data:$contentType;base64,$contentBytes"
                } else {
                    val attId = att.optString("id", "").ifEmpty { continue }
                    visibleAttachments +=
                        MailAttachment(
                            id = attId,
                            name = att.optString("name", "Attachment"),
                            contentType = att.optString("contentType", "application/octet-stream"),
                            size = att.optLong("size", 0L),
                            isInline = false,
                        )
                }
            }
            val body =
                if (cidMap.isEmpty()) {
                    mail.body
                } else {
                    CID_REGEX.replace(mail.body) { match ->
                        cidMap[match.groupValues[1]] ?: match.value
                    }
                }
            return mail.copy(body = body, attachments = visibleAttachments)
        }

        suspend fun downloadAttachment(
            messageId: String,
            attachmentId: String,
        ): ByteArray {
            if (api.isDemoMode) return "Demo attachment content".toByteArray()
            val url = "$GRAPH_BASE/me/messages/$messageId/attachments/$attachmentId/\$value"
            return api.graphRequest("GET", url)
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

        private fun parseMailMessage(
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

        companion object {
            private const val GRAPH_BASE = "https://graph.microsoft.com/v1.0"
            private const val GRAPH_HOST_PREFIX = "https://graph.microsoft.com/"
            private val CID_REGEX = Regex("""cid:([^"'\s)]+)""")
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
