package com.fdbase.mobile.navigation

import com.fdbase.mobile.core.model.FdbDeepLinkParser
import com.fdbase.mobile.core.model.FdbRoute
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FdbNavKeyTest {

    private val json = Json

    @Test
    fun `expanded workspace routes map cleanly to shell nav keys and survive serialization`() {
        val cases = listOf(
            "fdb://kb/ops-handbook" to FdbNavKey.KnowledgeBase(spaceSlug = "ops-handbook"),
            "fdb://tables/finance/tbl_42" to FdbNavKey.Tables(spaceSlug = "finance", tableId = "tbl_42"),
            "fdb://tables/finance" to FdbNavKey.Tables(spaceSlug = "finance", tableId = null),
            "fdb://calendar" to FdbNavKey.Calendar(spaceSlug = null),
            "fdb://calendar/team-alpha" to FdbNavKey.Calendar(spaceSlug = "team-alpha"),
            "fdb://ontology/supply-chain/ops" to FdbNavKey.Ontology(spaceSlug = "supply-chain", namespace = "ops"),
            "fdb://ontology/supply-chain" to FdbNavKey.Ontology(spaceSlug = "supply-chain", namespace = null),
        )

        for ((uri, expectedKey) in cases) {
            val route = FdbDeepLinkParser.parse(uri)
            val mapped = route?.toShellNavKey()
            assertEquals(expectedKey, mapped, "Failed route->NavKey mapping for $uri")

            val encoded = json.encodeToString<FdbNavKey>(expectedKey)
            val decoded = json.decodeFromString<FdbNavKey>(encoded)
            assertEquals(expectedKey, decoded, "Failed NavKey serialization round-trip for $uri")
        }

        assertEquals(null, FdbRoute.Onboarding.toShellNavKey())
    }
}
