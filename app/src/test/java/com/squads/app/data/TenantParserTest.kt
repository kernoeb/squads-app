package com.squads.app.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TenantParserTest {
    @Test
    fun `parseTenants sorts home tenant first, marks guests, and skips invalid entries`() {
        val raw =
            """
            [
              {"tenantId": "BBBB-GUEST", "tenantName": "Partner Org", "userType": "guest", "userId": "AB-12"},
              {"tenantId": "AAAA-HOME", "tenantName": "Home Org", "userType": "member"},
              {"tenantName": "Missing Id"},
              {"tenantId": "bbbb-guest", "tenantName": "Duplicate Guest", "userType": "guest"}
            ]
            """.trimIndent()

        val tenants = TenantParser.parseTenants(raw)
        assertEquals(
            listOf(
                TeamsTenant(id = "aaaa-home", name = "Home Org", isGuest = false, userId = null),
                TeamsTenant(id = "bbbb-guest", name = "Partner Org", isGuest = true, userId = "ab-12"),
            ),
            tenants,
        )
    }
}
