package com.isaakhanimann.journal.ui.tabs.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.HttpURLConnection
import java.net.URL

const val GITHUB_REPO_URL = "https://github.com/yuanyuan2233/PsychonautWiki-Journal-Plus"
const val GITHUB_ISSUES_URL = "$GITHUB_REPO_URL/issues"
const val GITHUB_RELEASES_LATEST_URL = "$GITHUB_REPO_URL/releases/latest"
const val GITHUB_API_LATEST_RELEASE_URL =
    "https://api.github.com/repos/yuanyuan2233/PsychonautWiki-Journal-Plus/releases/latest"

private const val UPDATE_CHECK_TIMEOUT_MS = 8_000

data class ReleaseUpdateInfo(
    val tagName: String,
    val releaseName: String,
    val body: String,
    val htmlUrl: String,
    val apkDownloadUrl: String?,
    val publishedAt: String?
)

sealed interface UpdateCheckUiState {
    data object Idle : UpdateCheckUiState
    data object Checking : UpdateCheckUiState
    data class UpdateAvailable(
        val currentVersion: String,
        val latest: ReleaseUpdateInfo
    ) : UpdateCheckUiState

    data class UpToDate(
        val currentVersion: String,
        val latest: ReleaseUpdateInfo
    ) : UpdateCheckUiState

    data class Error(val reason: String) : UpdateCheckUiState
}

internal object AppUpdateChecker {
    private val jsonParser = Json { ignoreUnknownKeys = true }
    private val CHANNEL_SUFFIXES = listOf("-zh-plus-debug", "-zh-plus", "-debug")

    internal data class ParsedSemVer(
        val core: List<Int>,
        val preRelease: List<String>
    )

    /**
     * Parses semantic version tags/names such as "v13.5.0" or "13.5.0-zh-plus"
     * into numeric components like [13, 5, 0].
     */
    fun parseVersionTuple(raw: String): List<Int> {
        val core = raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
            .trim()
        if (core.isEmpty()) return emptyList()

        val parts = core.split('.')
        val parsed = parts.mapNotNull { it.trim().toIntOrNull() }
        return if (parsed.size == parts.size) parsed else emptyList()
    }

    /**
     * Strips build/channel suffixes (e.g. "-zh-plus-debug", "-zh-plus") and parses
     * SemVer 2.0 core numeric tuple plus optional pre-release identifiers (e.g. ["beta", "1"]).
     */
    internal fun parseSemVer(raw: String): ParsedSemVer? {
        var cleaned = raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('+')
            .trim()
        if (cleaned.isEmpty()) return null

        var stripped = true
        while (stripped) {
            stripped = false
            for (suffix in CHANNEL_SUFFIXES) {
                if (cleaned.endsWith(suffix, ignoreCase = true)) {
                    cleaned = cleaned.dropLast(suffix.length)
                    stripped = true
                    break
                }
            }
        }

        val dashIndex = cleaned.indexOf('-')
        val corePart = if (dashIndex >= 0) cleaned.substring(0, dashIndex) else cleaned
        val prePart = if (dashIndex >= 0) cleaned.substring(dashIndex + 1).trim() else ""

        val core = parseVersionTuple(corePart)
        if (core.isEmpty()) return null

        val preTokens = if (prePart.isEmpty()) {
            emptyList()
        } else {
            prePart.split('.').map { it.trim() }.filter { it.isNotEmpty() }
        }
        return ParsedSemVer(core = core, preRelease = preTokens)
    }

    /**
     * Returns true strictly when [remoteTagName] represents a newer SemVer 2.0 version
     * than [currentVersionName] (including pre-release -> stable upgrades such as
     * 14.3.0-beta.1-zh-plus -> v14.3.0 and pre-release progression beta.1 -> beta.2 -> rc.1).
     */
    fun isRemoteVersionNewer(currentVersionName: String, remoteTagName: String): Boolean {
        val current = parseSemVer(currentVersionName) ?: return false
        val remote = parseSemVer(remoteTagName) ?: return false

        val maxLen = maxOf(current.core.size, remote.core.size)
        for (i in 0 until maxLen) {
            val remotePart = remote.core.getOrElse(i) { 0 }
            val currentPart = current.core.getOrElse(i) { 0 }
            if (remotePart > currentPart) return true
            if (remotePart < currentPart) return false
        }

        // Core tuples equal: stable (empty preRelease) > pre-release (non-empty preRelease)
        val currentPre = current.preRelease
        val remotePre = remote.preRelease
        if (currentPre.isEmpty() && remotePre.isEmpty()) return false
        if (currentPre.isNotEmpty() && remotePre.isEmpty()) return true
        if (currentPre.isEmpty() && remotePre.isNotEmpty()) return false

        val preLen = minOf(currentPre.size, remotePre.size)
        for (i in 0 until preLen) {
            val curToken = currentPre[i]
            val remToken = remotePre[i]
            if (curToken.equals(remToken, ignoreCase = true)) continue
            val curNum = curToken.toLongOrNull()
            val remNum = remToken.toLongOrNull()
            val cmp = when {
                curNum != null && remNum != null -> remNum.compareTo(curNum)
                curNum != null -> 1 // SemVer 2.0: numeric identifiers have lower precedence than non-numeric
                remNum != null -> -1
                else -> remToken.lowercase().compareTo(curToken.lowercase())
            }
            if (cmp != 0) return cmp > 0
        }
        return remotePre.size > currentPre.size
    }

    fun parseLatestReleaseJson(jsonText: String): ReleaseUpdateInfo {
        val root = jsonParser.parseToJsonElement(jsonText) as? JsonObject
            ?: throw IllegalStateException("Unexpected release response format")

        val tagName = root.stringOrNull("tag_name").orEmpty().trim()
        if (tagName.isEmpty()) {
            throw IllegalStateException("Missing tag_name in release payload")
        }

        val releaseName = root.stringOrNull("name")?.trim()?.takeIf { it.isNotEmpty() } ?: tagName
        val body = root.stringOrNull("body").orEmpty().trim()
        val htmlUrl = root.stringOrNull("html_url")
            ?.trim()
            ?.takeIf { it.startsWith("https://", ignoreCase = true) }
            ?: GITHUB_RELEASES_LATEST_URL
        val publishedAt = root.stringOrNull("published_at")?.trim()?.takeIf { it.isNotEmpty() }

        val apkDownloadUrl = (root["assets"] as? JsonArray)
            ?.asSequence()
            ?.mapNotNull { it as? JsonObject }
            ?.firstOrNull { asset ->
                val name = asset.stringOrNull("name").orEmpty()
                val downloadUrl = asset.stringOrNull("browser_download_url").orEmpty()
                name.endsWith(".apk", ignoreCase = true) &&
                    downloadUrl.startsWith("https://", ignoreCase = true)
            }
            ?.stringOrNull("browser_download_url")
            ?.trim()

        return ReleaseUpdateInfo(
            tagName = tagName,
            releaseName = releaseName,
            body = body,
            htmlUrl = htmlUrl,
            apkDownloadUrl = apkDownloadUrl,
            publishedAt = publishedAt
        )
    }

    suspend fun checkLatestRelease(currentVersionName: String): UpdateCheckUiState =
        withContext(Dispatchers.IO) {
            var connection: HttpURLConnection? = null
            try {
                val url = URL(GITHUB_API_LATEST_RELEASE_URL)
                connection = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = UPDATE_CHECK_TIMEOUT_MS
                    readTimeout = UPDATE_CHECK_TIMEOUT_MS
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty(
                        "User-Agent",
                        "PsychonautWiki-Journal-Plus/$currentVersionName"
                    )
                }

                val code = connection.responseCode
                if (code !in 200..299) {
                    val errorHint = when (code) {
                        404 -> "HTTP 404"
                        403 -> "HTTP 403 (Rate Limit)"
                        else -> "HTTP $code"
                    }
                    return@withContext UpdateCheckUiState.Error(errorHint)
                }

                val payload = connection.inputStream.bufferedReader(Charsets.UTF_8).use {
                    it.readText()
                }
                val releaseInfo = parseLatestReleaseJson(payload)
                if (isRemoteVersionNewer(currentVersionName, releaseInfo.tagName)) {
                    UpdateCheckUiState.UpdateAvailable(
                        currentVersion = currentVersionName,
                        latest = releaseInfo
                    )
                } else {
                    UpdateCheckUiState.UpToDate(
                        currentVersion = currentVersionName,
                        latest = releaseInfo
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                UpdateCheckUiState.Error(
                    e.localizedMessage?.takeIf { it.isNotBlank() }
                        ?: e::class.simpleName
                        ?: "Network error"
                )
            } finally {
                connection?.disconnect()
            }
        }

    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull
}
