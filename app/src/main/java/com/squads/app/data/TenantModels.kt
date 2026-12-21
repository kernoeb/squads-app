package com.squads.app.data

import org.json.JSONArray

data class TeamsTenant(
    val id: String,
    val name: String,
    /** True when the signed-in account is a guest in this organization; false for the home tenant. */
    val isGuest: Boolean,
    val userId: String? = null,
)

object TenantParser {
    fun parseTenants(rawJson: String): List<TeamsTenant> {
        val arr = JSONArray(rawJson)
        val out = mutableListOf<TeamsTenant>()
        for (i in 0 until arr.length()) {
            val entry = arr.optJSONObject(i) ?: continue
            val id = entry.optString("tenantId", "").trim().lowercase()
            val name = entry.optString("tenantName", "").trim()
            if (id.isEmpty() || name.isEmpty()) continue
            val isGuest = entry.optString("userType", "").equals("guest", ignoreCase = true)
            val userId =
                entry
                    .optString("userId", "")
                    .trim()
                    .lowercase()
                    .removePrefix("8:orgid:")
                    .ifEmpty { null }
            out += TeamsTenant(id = id, name = name, isGuest = isGuest, userId = userId)
        }
        return out.distinctBy { it.id }.sortedBy { it.isGuest }
    }
}
