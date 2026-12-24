package com.squads.app.calling.signaling

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.net.URLDecoder

data class MeetingTarget(
    val threadId: String,
    val messageId: String = "0",
    val tenantId: String,
    val organizerId: String,
    val meetingData: JSONObject? = null,
)

sealed class ParsedMeetingUrl {
    data class Direct(
        val target: MeetingTarget,
    ) : ParsedMeetingUrl()

    data class ByCode(
        val meetingCode: String,
        val passcode: String?,
        val meetingUrl: String,
    ) : ParsedMeetingUrl()
}

/**
 * Parses Microsoft Teams meeting join URLs from Calendar events:
 * 1. `https://teams.microsoft.com/l/meetup-join/{encodedThreadId}/{messageId}?context={encodedJson}`
 * 2. `https://teams.microsoft.com/meet/{meetingCode}?p={passcode}`
 */
object MeetingUrlParser {
    fun parse(rawUrl: String): ParsedMeetingUrl? {
        val url = rawUrl.trim().toHttpUrlOrNull() ?: return null
        val host = url.host.lowercase()
        if (!host.endsWith("teams.microsoft.com") && !host.endsWith("teams.live.com") && !host.endsWith("teams.cloud.microsoft")) {
            return null
        }

        val segments = url.pathSegments.filter { it.isNotEmpty() }

        // Form 1: /l/meetup-join/<threadId>/<messageId>?context=<json>
        val joinIdx = segments.indexOf("meetup-join")
        if (joinIdx >= 0 && joinIdx + 1 < segments.size) {
            val threadId = decode(segments[joinIdx + 1])
            val messageId = segments.getOrNull(joinIdx + 2)?.takeIf { it.isNotBlank() } ?: "0"
            val contextRaw = url.queryParameter("context") ?: return null
            val ctx =
                try {
                    JSONObject(contextRaw)
                } catch (_: Exception) {
                    try {
                        JSONObject(decode(contextRaw))
                    } catch (_: Exception) {
                        return null
                    }
                }
            val tenantId = ctx.optString("Tid", "").ifBlank { return null }
            val organizerId = ctx.optString("Oid", "").ifBlank { return null }
            return ParsedMeetingUrl.Direct(
                MeetingTarget(
                    threadId = threadId,
                    messageId = messageId,
                    tenantId = tenantId,
                    organizerId = organizerId,
                ),
            )
        }

        // Form 2: /meet/<meetingCode>?p=<passcode>
        val meetIdx = segments.indexOf("meet")
        if (meetIdx >= 0 && meetIdx + 1 < segments.size) {
            val code = segments[meetIdx + 1].trim()
            if (code.isNotEmpty()) {
                return ParsedMeetingUrl.ByCode(
                    meetingCode = code,
                    passcode = url.queryParameter("p")?.ifBlank { null },
                    meetingUrl = rawUrl.trim(),
                )
            }
        }

        return null
    }

    private fun decode(raw: String): String =
        try {
            URLDecoder.decode(raw, "UTF-8")
        } catch (_: Exception) {
            raw
        }
}
