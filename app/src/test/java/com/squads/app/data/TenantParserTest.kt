package com.squads.app.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TenantParserTest {
    @Test
    fun `parseTenants sorts home tenant first, marks guests, and normalizes userId`() {
        val raw =
            """
            [
              {
                "tenantId": "22222222-3333-4444-5555-666666666666",
                "tenantName": "Partner Org",
                "userType": "guest",
                "userId": "8:orgid:D4E5F6A7-1234-4ABC-9DEF-0123456789AB"
              },
              {
                "tenantId": "11111111-2222-3333-4444-555555555555",
                "tenantName": "Home Org",
                "userType": "member",
                "userId": "A1B2C3D4-5678-4EF0-9ABC-1234567890AB"
              },
              {"tenantName": "Missing Id"},
              {
                "tenantId": "22222222-3333-4444-5555-666666666666",
                "tenantName": "Duplicate Guest",
                "userType": "guest"
              }
            ]
            """.trimIndent()

        val tenants = TenantParser.parseTenants(raw)
        assertEquals(
            listOf(
                TeamsTenant(
                    id = "11111111-2222-3333-4444-555555555555",
                    name = "Home Org",
                    isGuest = false,
                    userId = "a1b2c3d4-5678-4ef0-9abc-1234567890ab",
                ),
                TeamsTenant(
                    id = "22222222-3333-4444-5555-666666666666",
                    name = "Partner Org",
                    isGuest = true,
                    userId = "d4e5f6a7-1234-4abc-9def-0123456789ab",
                ),
            ),
            tenants,
        )
    }
}
