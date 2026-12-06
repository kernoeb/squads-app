package com.squads.app.ui.mail

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MailWebViewUrlPolicyTest {
    @Test
    fun `isGraphImageUrl accepts https graph host`() {
        val url = "https://graph.microsoft.com/v1.0/me/messages/abc/attachments/def/\$value"
        assertTrue(isGraphImageUrl(url))
    }

    @Test
    fun `isGraphImageUrl accepts uppercase graph host`() {
        assertTrue(isGraphImageUrl("https://GRAPH.Microsoft.com/v1.0/me/photo/\$value"))
    }

    @Test
    fun `isGraphImageUrl rejects graph host in path`() {
        assertFalse(isGraphImageUrl("https://attacker.example/graph.microsoft.com.png"))
    }

    @Test
    fun `isGraphImageUrl rejects graph host as subdomain prefix`() {
        assertFalse(isGraphImageUrl("https://graph.microsoft.com.attacker.example/"))
    }

    @Test
    fun `isGraphImageUrl rejects graph host in query`() {
        assertFalse(isGraphImageUrl("https://evil.com/?x=graph.microsoft.com"))
    }

    @Test
    fun `isGraphImageUrl rejects plain http`() {
        assertFalse(isGraphImageUrl("http://graph.microsoft.com/"))
    }

    @Test
    fun `isGraphImageUrl rejects graph host as userinfo`() {
        assertFalse(isGraphImageUrl("https://graph.microsoft.com@attacker.example/"))
    }

    @Test
    fun `isGraphImageUrl rejects teams host`() {
        assertFalse(isGraphImageUrl("https://teams.microsoft.com/"))
    }

    @Test
    fun `isGraphImageUrl rejects unparseable and non-http urls`() {
        assertFalse(isGraphImageUrl(""))
        assertFalse(isGraphImageUrl("cid:image001.png"))
        assertFalse(isGraphImageUrl("data:image/png;base64,AAAA"))
    }

    @Test
    fun `mailResourceAction sends graph urls through the token path`() {
        val url = "https://graph.microsoft.com/v1.0/me/messages/abc/attachments/def/\$value"
        assertEquals(MailResourceAction.LOAD_WITH_GRAPH_TOKEN, mailResourceAction(url, allowRemote = false))
        assertEquals(MailResourceAction.LOAD_WITH_GRAPH_TOKEN, mailResourceAction(url, allowRemote = true))
    }

    @Test
    fun `mailResourceAction blocks remote urls by default`() {
        assertEquals(MailResourceAction.BLOCK, mailResourceAction("https://tracker.example/p.gif", allowRemote = false))
        assertEquals(MailResourceAction.BLOCK, mailResourceAction("HTTP://tracker.example/p.gif", allowRemote = false))
        assertEquals(MailResourceAction.BLOCK, mailResourceAction("https://graph.microsoft.com@evil.example/", allowRemote = false))
    }

    @Test
    fun `mailResourceAction allows remote urls once the user opts in`() {
        assertEquals(MailResourceAction.ALLOW, mailResourceAction("https://cdn.example/logo.png", allowRemote = true))
        assertEquals(MailResourceAction.ALLOW, mailResourceAction("http://cdn.example/logo.png", allowRemote = true))
    }

    @Test
    fun `mailResourceAction always allows content inside the page`() {
        assertEquals(MailResourceAction.ALLOW, mailResourceAction("data:image/png;base64,AAAA", allowRemote = false))
        assertEquals(MailResourceAction.ALLOW, mailResourceAction("about:blank", allowRemote = false))
    }

    @Test
    fun `mailResourceAction always denies other schemes`() {
        for (allowRemote in listOf(false, true)) {
            assertEquals(MailResourceAction.DENY, mailResourceAction("file:///sdcard/x.png", allowRemote))
            assertEquals(MailResourceAction.DENY, mailResourceAction("content://media/1", allowRemote))
            assertEquals(MailResourceAction.DENY, mailResourceAction("cid:image001.png@01D", allowRemote))
            assertEquals(MailResourceAction.DENY, mailResourceAction("ftp://host/x.png", allowRemote))
            assertEquals(MailResourceAction.DENY, mailResourceAction("no-scheme", allowRemote))
        }
    }

    @Test
    fun `hasBlockableRemoteContent finds remote src in any quoting`() {
        assertTrue(hasBlockableRemoteContent("""<p>Hi</p><img src="https://tracker.example/p.gif">"""))
        assertTrue(hasBlockableRemoteContent("<img width=1 src='http://tracker.example/p.gif'>"))
        assertTrue(hasBlockableRemoteContent("<IMG SRC=http://tracker.example/p.gif>"))
    }

    @Test
    fun `hasBlockableRemoteContent finds css backgrounds and other attributes`() {
        assertTrue(hasBlockableRemoteContent("""<td background="https://cdn.example/bg.png">"""))
        assertTrue(hasBlockableRemoteContent("""<div style="background: url(https://cdn.example/bg.png)">"""))
        assertTrue(hasBlockableRemoteContent("""<div style="background-image: url('https://cdn.example/bg.png')">"""))
        assertTrue(hasBlockableRemoteContent("""<div style="background-image: url(&quot;https://cdn.example/bg.png&quot;)">"""))
        assertTrue(hasBlockableRemoteContent("""<img srcset="https://cdn.example/a.png 2x">"""))
    }

    @Test
    fun `hasBlockableRemoteContent ignores inline data cid and graph sources`() {
        assertFalse(hasBlockableRemoteContent("""<img src="data:image/png;base64,AAAA">"""))
        assertFalse(hasBlockableRemoteContent("""<img src="cid:image001.png@01D">"""))
        assertFalse(hasBlockableRemoteContent("""<img src="https://graph.microsoft.com/v1.0/me/photo/${'$'}value">"""))
    }

    @Test
    fun `hasBlockableRemoteContent ignores links and plain text urls`() {
        assertFalse(hasBlockableRemoteContent("""<a href="https://example.com">https://example.com/img.png</a>"""))
        assertFalse(hasBlockableRemoteContent(""))
    }

    @Test
    fun `hasBlockableRemoteContent ignores lazy-load data attributes`() {
        assertFalse(hasBlockableRemoteContent("""<img data-src="https://cdn.example/a.png" src="data:image/png;base64,AAAA">"""))
        assertFalse(hasBlockableRemoteContent("""<td data-background="https://cdn.example/bg.png">"""))
    }

    @Test
    fun `stripResourceHints removes hints and keeps other links`() {
        val html =
            """<link rel="dns-prefetch" href="//u1.tracker.example"><link rel=preconnect href="https://t.example">""" +
                """<LINK HREF="https://t.example/x" REL='prefetch'><link rel="stylesheet" href="https://cdn.example/s.css"><p>Hi</p>"""
        assertEquals("""<link rel="stylesheet" href="https://cdn.example/s.css"><p>Hi</p>""", stripResourceHints(html))
    }

    @Test
    fun `hasBlockableRemoteContent finds a remote src after a graph src`() {
        val html = """<img src="https://graph.microsoft.com/x"><img src="https://tracker.example/p">"""
        assertTrue(hasBlockableRemoteContent(html))
    }

    @Test
    fun `isAllowedExternalLinkScheme allows http https and mailto`() {
        assertTrue(isAllowedExternalLinkScheme("http"))
        assertTrue(isAllowedExternalLinkScheme("HTTPS"))
        assertTrue(isAllowedExternalLinkScheme("mailto"))
    }

    @Test
    fun `isAllowedExternalLinkScheme rejects other schemes`() {
        assertFalse(isAllowedExternalLinkScheme("intent"))
        assertFalse(isAllowedExternalLinkScheme("javascript"))
        assertFalse(isAllowedExternalLinkScheme("file"))
        assertFalse(isAllowedExternalLinkScheme("content"))
        assertFalse(isAllowedExternalLinkScheme(null))
    }
}
