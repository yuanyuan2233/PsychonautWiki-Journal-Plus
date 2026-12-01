package com.isaakhanimann.journal.data.map

import com.isaakhanimann.journal.data.datapack.DataPackManager
import com.isaakhanimann.journal.data.datapack.DataPackSyncResult
import com.isaakhanimann.journal.data.datapack.InstalledDataPackState
import com.isaakhanimann.journal.data.map.cloud.DefaultCloudMapStyleProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultCloudMapStyleProviderTest {

    private class FakeDataPackManager(initialPureOffline: Boolean) : DataPackManager {
        val pureOfflineState = MutableStateFlow(initialPureOffline)
        override val isPureOfflineEnabledFlow: Flow<Boolean> = pureOfflineState
        override val installedPacksFlow: Flow<List<InstalledDataPackState>> = flowOf(emptyList())
        override suspend fun setPureOfflineEnabled(enabled: Boolean) {
            pureOfflineState.value = enabled
        }
        override suspend fun refreshManifest(): DataPackSyncResult = DataPackSyncResult.SkippedPureOffline
        override suspend fun installOrUpdatePack(packId: String): DataPackSyncResult = DataPackSyncResult.SkippedPureOffline
        override suspend fun removePack(packId: String): Boolean = false
        override suspend fun getActivePackFilePath(packId: String): String? = null
    }

    @Test
    fun pureOfflineModeHardBlocksCloudStyleUrlAndProvidesMinimalValidFallbackJson() = runBlocking {
        val manager = FakeDataPackManager(initialPureOffline = true)
        val provider = DefaultCloudMapStyleProvider(
            dataPackManager = manager,
            lightStyleUrl = "https://tiles.example.org/styles/light.json",
            darkStyleUrl = "https://tiles.example.org/styles/dark.json"
        )

        val light = provider.getStyleConfig(isDarkTheme = false)
        val dark = provider.getStyleConfig(isDarkTheme = true)

        assertFalse(DefaultCloudMapStyleProvider.isCloudRequestAllowed(true))
        assertNull("纯离线开启时必须硬阻断在线 styleUrl", light.styleUrl)
        assertNull("纯离线开启时必须硬阻断在线 styleUrl", dark.styleUrl)
        assertEquals(DefaultCloudMapStyleProvider.STYLE_ID_LIGHT, light.styleId)
        assertEquals(DefaultCloudMapStyleProvider.STYLE_ID_DARK, dark.styleId)

        val lightJson = JSONObject(light.styleJsonFallback!!)
        val darkJson = JSONObject(dark.styleJsonFallback!!)
        assertEquals(8, lightJson.getInt("version"))
        assertEquals(8, darkJson.getInt("version"))
        assertEquals(0, lightJson.getJSONObject("sources").length())
        assertTrue(lightJson.getJSONArray("layers").length() >= 1)
        assertTrue(darkJson.getJSONArray("layers").length() >= 1)
    }

    @Test
    fun onlineModeAllowsConfiguredHttpsUrlAndRejectsUnsafeSchemes() = runBlocking {
        val manager = FakeDataPackManager(initialPureOffline = false)
        val provider = DefaultCloudMapStyleProvider(
            dataPackManager = manager,
            lightStyleUrl = "https://tiles.example.org/styles/light.json",
            darkStyleUrl = "file:///local/invalid.json"
        )

        assertTrue(DefaultCloudMapStyleProvider.isCloudRequestAllowed(false))

        val light = provider.getStyleConfig(isDarkTheme = false)
        val dark = provider.getStyleConfig(isDarkTheme = true)

        assertEquals("https://tiles.example.org/styles/light.json", light.styleUrl)
        assertNull("非 HTTP(S) 样式 URL 必须被拒绝", dark.styleUrl)
        assertNotNull(light.styleJsonFallback)
        assertNotNull(dark.styleJsonFallback)
    }
}
