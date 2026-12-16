package ro.ak.vodunify.home

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.playback.StreamingService
import ro.ak.vodunify.core.prefs.HomeRowsConfig
import ro.ak.vodunify.core.prefs.groupForRuntimeRowId
import ro.ak.vodunify.core.prefs.labelForGroup
import ro.ak.vodunify.core.prefs.resolvedOrder
import ro.ak.vodunify.ui.settings.buildHomeRowPrefItems

class HomeRowsConfigTest {

    @Test
    fun resolvedOrderAppendsNewlyInstalledServicesAndPreservesUninstalledInSavedOrder() {
        val saved = HomeRowsConfig(
            order = listOf(
                HomeRowsConfig.ROW_POPULAR,
                HomeRowsConfig.serviceGroupId("prime"),
                HomeRowsConfig.ROW_CONTINUE_MOVIES,
                HomeRowsConfig.serviceGroupId("disney"),
            ),
        )
        val installed = listOf(StreamingService.NETFLIX, StreamingService.DISNEY_PLUS)
        val resolved = saved.resolvedOrder(installed)

        assertEquals(
            listOf(
                HomeRowsConfig.ROW_POPULAR,
                HomeRowsConfig.serviceGroupId("prime"),
                HomeRowsConfig.ROW_CONTINUE_MOVIES,
                HomeRowsConfig.serviceGroupId("disney"),
                HomeRowsConfig.serviceGroupId("netflix"),
            ),
            resolved,
        )

        // Dialog list shows only installed services (skipping uninstalled "prime")
        val prefItems = buildHomeRowPrefItems(saved, installed)
        assertEquals(
            listOf(
                HomeRowsConfig.ROW_POPULAR,
                HomeRowsConfig.ROW_CONTINUE_MOVIES,
                HomeRowsConfig.serviceGroupId("disney"),
                HomeRowsConfig.serviceGroupId("netflix"),
            ),
            prefItems.map { it.id },
        )
    }

    @Test
    fun mapsAllRuntimeRowIdsToGroupIds() {
        val cfg = HomeRowsConfig()
        assertEquals(HomeRowsConfig.ROW_CONTINUE_MOVIES, cfg.groupForRuntimeRowId("p_continue_movies"))
        assertEquals(HomeRowsConfig.ROW_CONTINUE_SHOWS, cfg.groupForRuntimeRowId("p_continue_shows"))
        assertEquals(HomeRowsConfig.ROW_UP_NEXT, cfg.groupForRuntimeRowId("p_up_next"))
        assertEquals(HomeRowsConfig.ROW_BECAUSE_YOU_WATCHED, cfg.groupForRuntimeRowId("because_1"))
        assertEquals(HomeRowsConfig.ROW_BECAUSE_YOU_WATCHED, cfg.groupForRuntimeRowId("because_2"))
        assertEquals(HomeRowsConfig.ROW_NEW_FROM_LIST, cfg.groupForRuntimeRowId("p_new_movies"))
        assertEquals(HomeRowsConfig.ROW_NEW_FROM_LIST, cfg.groupForRuntimeRowId("p_new_episodes"))
        assertEquals(HomeRowsConfig.ROW_SOON, cfg.groupForRuntimeRowId("p_soon_movies"))
        assertEquals(HomeRowsConfig.ROW_SOON, cfg.groupForRuntimeRowId("p_soon_episodes"))
        assertEquals(HomeRowsConfig.ROW_POPULAR, cfg.groupForRuntimeRowId("movies"))
        assertEquals(HomeRowsConfig.ROW_POPULAR, cfg.groupForRuntimeRowId("shows"))
        assertEquals(HomeRowsConfig.ROW_TRENDING, cfg.groupForRuntimeRowId("trending_movies"))
        assertEquals(HomeRowsConfig.ROW_TRENDING, cfg.groupForRuntimeRowId("trending_shows"))
        assertEquals("service_netflix", cfg.groupForRuntimeRowId("service_netflix_RO"))
        assertEquals("service_prime", cfg.groupForRuntimeRowId("service_prime_US"))
        assertEquals("service_disney_plus", cfg.groupForRuntimeRowId("service_disney_plus_RO"))
        assertEquals("service_apple_tv", cfg.groupForRuntimeRowId("service_apple_tv_RO"))
        assertNull(cfg.groupForRuntimeRowId("p_empty"))
        assertNull(cfg.groupForRuntimeRowId("home-loading"))
    }

    @Test
    fun labelsAndVisibilityAndSerializationRoundTrip() {
        val cfg = HomeRowsConfig(
            order = listOf(HomeRowsConfig.ROW_UP_NEXT, "service_netflix"),
            hidden = setOf(HomeRowsConfig.ROW_SOON),
            updatedAt = 99_000L,
        )
        val services = mapOf("netflix" to "Netflix")
        assertEquals("Următorul episod", cfg.labelForGroup(HomeRowsConfig.ROW_UP_NEXT, services))
        assertEquals("Pentru că ai văzut X", cfg.labelForGroup(HomeRowsConfig.ROW_BECAUSE_YOU_WATCHED, services))
        assertEquals("Pe Netflix", cfg.labelForGroup("service_netflix", services))

        val items = buildHomeRowPrefItems(
            HomeRowsConfig(hidden = setOf(HomeRowsConfig.ROW_UP_NEXT)),
            listOf(StreamingService.NETFLIX),
        )
        assertFalse(items.first { it.id == HomeRowsConfig.ROW_UP_NEXT }.visible)
        assertTrue(items.first { it.id == HomeRowsConfig.ROW_POPULAR }.visible)

        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val encoded = json.encodeToString(HomeRowsConfig.serializer(), cfg)
        val decoded = json.decodeFromString(HomeRowsConfig.serializer(), encoded)
        assertEquals(cfg, decoded)
    }
}
