package com.squads.app.data

import org.json.JSONException
import org.json.JSONObject

/**
 * A non-2xx HTTP response, without its body.
 *
 * Bodies can hold names, message text and correlation IDs, and error messages end up in logcat and
 * on screen. Request URLs and headers are never included either.
 *
 * @property code HTTP status code.
 * @property errorCode machine-readable error from a JSON body: the OAuth `error` string
 *   (e.g. `invalid_grant`) or the Graph-style nested `error.code`
 *   (e.g. `InvalidAuthenticationToken`); null when the body has none.
 */
class HttpException(
    val code: Int,
    val errorCode: String?,
) : Exception(if (errorCode != null) "HTTP $code: $errorCode" else "HTTP $code") {
    /** For UI and logging, e.g. `HTTP 400: invalid_grant`. */
    val summary: String get() = message.orEmpty()

    companion object {
        const val INVALID_GRANT = "invalid_grant"
        private const val MAX_ERROR_CODE_CHARS = 64
        private val WHITESPACE_REGEX = Regex("\\s+")

        fun fromResponse(
            code: Int,
            body: String?,
        ): HttpException {
            // Sign-out depends on this code, so it is also found in a body the parser cannot read.
            val unreadable = INVALID_GRANT.takeIf { body.orEmpty().contains(it) }
            return HttpException(code, parseErrorCode(body) ?: unreadable)
        }

        /** Extracts `error` (string) or `error.code` (object) from a JSON body, else null. */
        fun parseErrorCode(body: String?): String? {
            val trimmed = body?.trim().orEmpty()
            if (!trimmed.startsWith("{")) return null
            val raw =
                try {
                    when (val error: Any? = JSONObject(trimmed).opt("error")) {
                        is String -> error
                        is JSONObject -> error.opt("code") as? String
                        else -> null
                    }
                } catch (_: JSONException) {
                    null
                }
            return raw
                ?.replace(WHITESPACE_REGEX, " ")
                ?.trim()
                ?.take(MAX_ERROR_CODE_CHARS)
                ?.takeIf { it.isNotEmpty() }
        }
    }
}
