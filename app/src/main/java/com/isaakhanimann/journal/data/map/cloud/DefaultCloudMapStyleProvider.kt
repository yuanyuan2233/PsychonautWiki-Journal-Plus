package com.isaakhanimann.journal.data.map.cloud

import com.isaakhanimann.journal.data.datapack.DataPackManager
import com.isaakhanimann.journal.data.map.CloudMapStyleConfig
import com.isaakhanimann.journal.data.map.CloudMapStyleProvider
import com.isaakhanimann.journal.data.map.CoordinateCrs
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 云端矢量底图样式端点配置（不包含任何闭源商业 API Key）。
 */
data class CloudMapStyleEndpointConfig(
    val lightStyleUrl: String? = null,
    val darkStyleUrl: String? = null,
    val displayCrs: CoordinateCrs = CoordinateCrs.WGS84
)

/**
 * MapLibre 云端样式配置提供器实现。
 *
 * - 不硬编码任何闭源商业 API Key，不向 APK 内置离线底图瓦片。
 * - 内置明/暗两套零瓦片最小合法 Style JSON 兜底，供纯离线模式或无外部样式端点时安全初始化。
 * - 监听 DataPackManager.isPureOfflineEnabledFlow，纯离线模式开启时硬阻断一切在线 styleUrl。
 */
@Singleton
class DefaultCloudMapStyleProvider private constructor(
    private val dataPackManager: DataPackManager,
    private val endpointConfig: CloudMapStyleEndpointConfig
) : CloudMapStyleProvider {

    @Inject
    constructor(dataPackManager: DataPackManager) : this(
        dataPackManager = dataPackManager,
        endpointConfig = CloudMapStyleEndpointConfig()
    )

    constructor(
        dataPackManager: DataPackManager,
        lightStyleUrl: String?,
        darkStyleUrl: String?,
        displayCrs: CoordinateCrs = CoordinateCrs.WGS84
    ) : this(
        dataPackManager = dataPackManager,
        endpointConfig = CloudMapStyleEndpointConfig(
            lightStyleUrl = lightStyleUrl?.trim()?.takeIf { it.isNotEmpty() },
            darkStyleUrl = darkStyleUrl?.trim()?.takeIf { it.isNotEmpty() },
            displayCrs = displayCrs
        )
    )

    override suspend fun getStyleConfig(isDarkTheme: Boolean): CloudMapStyleConfig {
        val pureOffline = dataPackManager.isPureOfflineEnabledFlow.first()
        val configuredUrl = if (isDarkTheme) {
            endpointConfig.darkStyleUrl
        } else {
            endpointConfig.lightStyleUrl
        }
        val resolvedUrl = resolveAllowedStyleUrl(
            isPureOfflineEnabled = pureOffline,
            configuredStyleUrl = configuredUrl
        )
        return CloudMapStyleConfig(
            styleId = if (isDarkTheme) STYLE_ID_DARK else STYLE_ID_LIGHT,
            styleUrl = resolvedUrl,
            styleJsonFallback = if (isDarkTheme) FALLBACK_DARK_STYLE_JSON else FALLBACK_LIGHT_STYLE_JSON,
            displayCrs = endpointConfig.displayCrs
        )
    }

    companion object {
        const val STYLE_ID_LIGHT: String = "journal-maplibre-light-v1"
        const val STYLE_ID_DARK: String = "journal-maplibre-dark-v1"

        val FALLBACK_LIGHT_STYLE_JSON: String = """
            {
              "version": 8,
              "name": "Journal Minimal Light",
              "sources": {},
              "layers": [
                {
                  "id": "background",
                  "type": "background",
                  "paint": {
                    "background-color": "#F4F6F8"
                  }
                }
              ]
            }
        """.trimIndent()

        val FALLBACK_DARK_STYLE_JSON: String = """
            {
              "version": 8,
              "name": "Journal Minimal Dark",
              "sources": {},
              "layers": [
                {
                  "id": "background",
                  "type": "background",
                  "paint": {
                    "background-color": "#12161B"
                  }
                }
              ]
            }
        """.trimIndent()

        fun isCloudRequestAllowed(isPureOfflineEnabled: Boolean): Boolean = !isPureOfflineEnabled

        fun resolveAllowedStyleUrl(
            isPureOfflineEnabled: Boolean,
            configuredStyleUrl: String?
        ): String? {
            if (!isCloudRequestAllowed(isPureOfflineEnabled)) {
                return null
            }
            val candidate = configuredStyleUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return candidate.takeIf {
                it.startsWith("https://", ignoreCase = true) ||
                    it.startsWith("http://", ignoreCase = true)
            }
        }
    }
}
