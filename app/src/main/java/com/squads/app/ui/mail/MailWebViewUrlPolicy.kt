package com.squads.app.ui.mail

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private const val GRAPH_HOST = "graph.microsoft.com"

private val EXTERNAL_LINK_SCHEMES = setOf("http", "https", "mailto")

/**
 * Returns true only when [url] is an https URL whose host is exactly [GRAPH_HOST].
 *
 * Email HTML is attacker-controlled, so the Graph bearer token must never be attached based on a
 * substring match. HttpUrl parsing also handles userinfo tricks such as
 * `https://graph.microsoft.com@attacker.example/`, whose real host is `attacker.example`.
 */
internal fun isGraphImageUrl(url: String): Boolean {
    val parsed = url.toHttpUrlOrNull() ?: return false
    return parsed.isHttps && parsed.host.lowercase() == GRAPH_HOST
}

/** What the mail WebView does with a resource request. */
internal enum class MailResourceAction {
    /** Fetch it ourselves with the Graph token (inline CID attachments). */
    LOAD_WITH_GRAPH_TOKEN,

    /** Let the WebView load it normally. */
    ALLOW,

    /** Answer with an empty response so nothing reaches the network. The user can allow it. */
    BLOCK,

    /** Answer with an empty response, whatever the user chose. */
    DENY,
}

private val REMOTE_SCHEMES = setOf("http", "https")

// Content already inside the page: loading it tells no server that the mail was opened.
private val LOCAL_SCHEMES = setOf("data", "about", "blob")

/**
 * Decides how the mail WebView handles a request for [url].
 *
 * Remote content is blocked unless [allowRemote] is true, because senders use it as tracking pixels.
 * Schemes that are neither local nor http(s), such as `file`, `content` or `cid`, are always denied.
 */
internal fun mailResourceAction(
    url: String,
    allowRemote: Boolean,
): MailResourceAction {
    if (isGraphImageUrl(url)) return MailResourceAction.LOAD_WITH_GRAPH_TOKEN
    val scheme = url.substringBefore(':', missingDelimiterValue = "").lowercase()
    return when {
        scheme in LOCAL_SCHEMES -> MailResourceAction.ALLOW
        scheme in REMOTE_SCHEMES && allowRemote -> MailResourceAction.ALLOW
        scheme in REMOTE_SCHEMES -> MailResourceAction.BLOCK
        else -> MailResourceAction.DENY
    }
}

// URLs the page loads by itself: src, srcset, background and poster attributes, and CSS url().
private val REMOTE_RESOURCE_REGEX =
    Regex(
        """(?:(?<![\w-])(?:src|srcset|background|poster)\s*=\s*["']?|url\(\s*(?:["']|&quot;)?)\s*(https?://[^"'\s>)]+)""",
        RegexOption.IGNORE_CASE,
    )

/**
 * Returns true when [html] loads at least one remote resource that [mailResourceAction] blocks.
 * Links (`href`) and URLs in the text do not count: the page never loads them.
 */
internal fun hasBlockableRemoteContent(html: String): Boolean =
    REMOTE_RESOURCE_REGEX.findAll(html).any {
        mailResourceAction(it.groupValues[1], allowRemote = false) == MailResourceAction.BLOCK
    }

// Hints make the WebView resolve or connect to a host without a request it can intercept.
private val RESOURCE_HINT_REGEX =
    Regex(
        """<link\b[^>]*\brel\s*=\s*["']?\s*(?:dns-prefetch|preconnect|prefetch|prerender|preload|modulepreload)\b[^>]*>""",
        RegexOption.IGNORE_CASE,
    )

/** Removes `<link>` resource hints from [html], so a blocked host gets no DNS query or connection. */
internal fun stripResourceHints(html: String): String = RESOURCE_HINT_REGEX.replace(html, "")

/** Returns true when a link tapped in an email body may be handed off to an external app. */
internal fun isAllowedExternalLinkScheme(scheme: String?): Boolean = scheme?.lowercase() in EXTERNAL_LINK_SCHEMES

/** Opens [uri] in an external app when its scheme is allowed. Does nothing otherwise. */
internal fun openExternalLink(
    context: Context,
    uri: Uri,
) {
    if (!isAllowedExternalLinkScheme(uri.scheme)) return
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
    } catch (_: ActivityNotFoundException) {
        // No app can handle this link; ignore.
    }
}
