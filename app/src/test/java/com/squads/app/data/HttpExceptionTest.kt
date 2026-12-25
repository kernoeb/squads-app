package com.squads.app.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class HttpExceptionTest {
    @Test
    fun `parses OAuth style error string`() {
        val body =
            """{"error":"invalid_grant","error_description":"AADSTS70043: expired",""" +
                """"correlation_id":"abc-123"}"""
        assertEquals("invalid_grant", HttpException.parseErrorCode(body))
    }

    @Test
    fun `parses Graph style nested error code`() {
        val body =
            """{"error":{"code":"InvalidAuthenticationToken","message":"Access token is empty."}}"""
        assertEquals("InvalidAuthenticationToken", HttpException.parseErrorCode(body))
    }

    @Test
    fun `returns null for HTML body`() {
        val body = "<html><head><title>502 Bad Gateway</title></head><body>oops</body></html>"
        assertNull(HttpException.parseErrorCode(body))
    }

    @Test
    fun `returns null for empty or blank body`() {
        assertNull(HttpException.parseErrorCode(""))
        assertNull(HttpException.parseErrorCode("   "))
        assertNull(HttpException.parseErrorCode(null))
    }

    @Test
    fun `returns null for malformed JSON or missing error field`() {
        assertNull(HttpException.parseErrorCode("{not json"))
        assertNull(HttpException.parseErrorCode("""{"message":"nope"}"""))
        assertNull(HttpException.parseErrorCode("""{"error":{"message":"no code"}}"""))
        assertNull(HttpException.parseErrorCode("""{"error":null}"""))
    }

    @Test
    fun `fromResponse sets code errorCode and short message`() {
        val e = HttpException.fromResponse(400, """{"error":"invalid_grant"}""")
        assertEquals(400, e.code)
        assertEquals("invalid_grant", e.errorCode)
        assertEquals("HTTP 400: invalid_grant", e.message)
        assertEquals("HTTP 400: invalid_grant", e.summary)
    }

    @Test
    fun `invalid_grant is found in a body the parser cannot read`() {
        assertEquals("invalid_grant", HttpException.fromResponse(400, """{"error":"invalid_grant",""").errorCode)
        assertEquals("invalid_grant", HttpException.fromResponse(400, "error=invalid_grant").errorCode)
        assertNull(HttpException.fromResponse(400, "{not json").errorCode)
    }

    @Test
    fun `message without body or errorCode is just the status`() {
        val e = HttpException.fromResponse(503, "")
        assertNull(e.errorCode)
        assertEquals("HTTP 503", e.message)
        assertEquals("HTTP 503", e.summary)
    }

    @Test
    fun `message never holds the body`() {
        val body = """{"error":{"code":"NotFound","message":"Ann Example wrote: hello"}}"""
        assertEquals("HTTP 404: NotFound", HttpException.fromResponse(404, body).message)
        assertEquals("HTTP 502", HttpException.fromResponse(502, "<html>Ann Example</html>").message)
    }
}
