package com.squads.app.data

import android.content.Context
import androidx.core.content.edit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RegionConfig
    @Inject
    constructor(
        context: Context,
    ) {
        private val prefs = context.getSharedPreferences("squads_region", Context.MODE_PRIVATE)

        @Volatile
        var region: String? = prefs.getString("region", null)
            private set

        @Volatile
        var homeRegion: String? = prefs.getString("home_region", null)
            private set

        val isResolved: Boolean get() = region != null

        fun setRegion(value: String) {
            region = value
            prefs.edit { putString("region", value) }
        }

        fun setHomeRegion(value: String) {
            homeRegion = value
            prefs.edit { putString("home_region", value) }
        }

        /** Clears the active tenant's region on org switch while preserving [homeRegion] for tenant listing. */
        fun clearActiveRegion() {
            region = null
            prefs.edit { remove("region") }
        }

        fun clear() {
            region = null
            homeRegion = null
            prefs.edit { clear() }
        }

        // ─── URL builders ────────────────────────────────────────────

        fun chatsvcBase(): String = "https://teams.microsoft.com/api/chatsvc/${region ?: DEFAULT}/v1/users/ME"

        fun chatsvcThreadsBase(): String = "https://teams.microsoft.com/api/chatsvc/${region ?: DEFAULT}/v1/threads"

        // Reactions go through this host, as in the Teams web client.
        fun chatsvcCloudBase(): String = "https://teams.cloud.microsoft/api/chatsvc/${region ?: DEFAULT}/v1/users/ME"

        fun csaBase(): String = "https://teams.microsoft.com/api/csa/${region ?: DEFAULT}/api/v2/teams"

        fun upsSubscriptionUrl(endpointId: String): String =
            "https://teams.cloud.microsoft/ups/${region ?: DEFAULT}/v1/pubsub/subscriptions/$endpointId"

        fun customEmojiUrl(
            tenantId: String,
            objectId: String,
        ): String = "https://${regionCode()}-prod.asyncgw.teams.microsoft.com/v1/$tenantId/objects/$objectId/views/imgt2_anim"

        fun trouterDefaultUrl(): String = "wss://go-${regionCode()}.trouter.teams.microsoft.com/v4/c"

        fun amsBase(): String = "https://${regionCode()}-prod.asyncgw.teams.microsoft.com"

        private fun regionCode(): String =
            when (region) {
                "amer" -> "us"
                "apac" -> "ap"
                else -> "eu"
            }

        companion object {
            const val DEFAULT = "emea"
            private val REGION_REGEX = Regex("/api/(?:csa|chatsvc)/(\\w+)/")
            val KNOWN_REGIONS = setOf("emea", "amer", "apac")

            fun extractRegionFromUrl(url: String): String? =
                REGION_REGEX
                    .find(url)
                    ?.groupValues
                    ?.get(1)
                    ?.takeIf { it in KNOWN_REGIONS }
        }
    }
