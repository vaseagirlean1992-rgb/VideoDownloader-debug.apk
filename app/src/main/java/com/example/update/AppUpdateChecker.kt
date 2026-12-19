package com.example.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

sealed class AppUpdateState {
    data object Idle : AppUpdateState()
    data object Checking : AppUpdateState()
    data object NoSourceConfigured : AppUpdateState()
    data class UpToDate(
        val currentVersion: String,
        val latestVersion: String
    ) : AppUpdateState()
    data class UpdateAvailable(
        val currentVersion: String,
        val latestVersion: String,
        val releaseTitle: String,
        val releaseNotes: String,
        val downloadPageUrl: String
    ) : AppUpdateState()
    data class Error(val kind: ErrorKind, val detail: String = "") : AppUpdateState()

    enum class ErrorKind {
        INVALID_SOURCE,
        NO_RELEASE_FOUND,
        NETWORK,
        PARSE
    }
}

object AppUpdateChecker {

    /**
     * Built-in official release repository (e.g. "owner/repo").
     * Hidden from regular users so they only see the update status and download button.
     */
    const val DEFAULT_UPDATE_SOURCE: String = "vaseagirlean1992-rgb/VideoDownloader-debug.apk"

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val githubShortRepoRegex = Regex("""^([A-Za-z0-9._-]+)/([A-Za-z0-9._-]+)$""")
    private val githubFullUrlRegex = Regex(
        """^https?://(?:www\.)?github\.com/([A-Za-z0-9._-]+)/([A-Za-z0-9._-]+)(?:/.*)?$""",
        RegexOption.IGNORE_CASE
    )
    private val numericVersionRegex = Regex("""\bv?(\d+(?:\.\d+)+)\b""", RegexOption.IGNORE_CASE)
    private val bodyVersionLineRegex = Regex("""Version:\s*v?(\d+(?:\.\d+)+)\s*(?:\((\d+)\))?""", RegexOption.IGNORE_CASE)

    internal fun normalizeReleaseApiUrl(rawInput: String): String? {
        val trimmed = rawInput.trim().removeSuffix(".git")
        if (trimmed.isEmpty()) return null

        githubShortRepoRegex.matchEntire(trimmed)?.let { m ->
            val owner = m.groupValues[1]
            val repo = m.groupValues[2]
            return "https://api.github.com/repos/$owner/$repo/releases/latest"
        }

        githubFullUrlRegex.matchEntire(trimmed)?.let { m ->
            val owner = m.groupValues[1]
            val repo = m.groupValues[2]
            return "https://api.github.com/repos/$owner/$repo/releases/latest"
        }

        if (trimmed.startsWith("https://", ignoreCase = true) && trimmed.length > 10 && !trimmed.contains(" ")) {
            return trimmed
        }

        return null
    }

    internal fun isSafeHttpsUrl(url: String): Boolean {
        val trimmed = url.trim()
        return trimmed.startsWith("https://", ignoreCase = true) && !trimmed.contains(" ")
    }

    internal fun compareVersions(v1: String, v2: String): Int {
        val clean1 = v1.trim().removePrefix("v").removePrefix("V").substringBefore("-").substringBefore("+")
        val clean2 = v2.trim().removePrefix("v").removePrefix("V").substringBefore("-").substringBefore("+")
        val parts1 = clean1.split(".").mapNotNull { it.toIntOrNull() }
        val parts2 = clean2.split(".").mapNotNull { it.toIntOrNull() }
        if (parts1.isEmpty() || parts2.isEmpty()) {
            return clean1.compareTo(clean2, ignoreCase = true)
        }
        val maxLen = maxOf(parts1.size, parts2.size)
        for (i in 0 until maxLen) {
            val a = parts1.getOrElse(i) { 0 }
            val b = parts2.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }
        return 0
    }

    private fun cleanNotes(raw: String): String {
        return raw
            .replace("**", "")
            .replace("`", "")
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("Automatic debug APK", ignoreCase = true) }
            .joinToString("\n")
            .take(360)
    }

    suspend fun checkForUpdates(
        rawSource: String,
        currentVersion: String,
        currentVersionCode: Int = 0
    ): AppUpdateState = withContext(Dispatchers.IO) {
        val effectiveSource = rawSource.trim().ifBlank { DEFAULT_UPDATE_SOURCE.trim() }
        if (effectiveSource.isBlank()) {
            return@withContext AppUpdateState.NoSourceConfigured
        }
        val apiUrl = normalizeReleaseApiUrl(effectiveSource)
            ?: return@withContext AppUpdateState.Error(AppUpdateState.ErrorKind.INVALID_SOURCE)

        val request = Request.Builder()
            .url(apiUrl)
            .header("Accept", "application/vnd.github+json, application/json")
            .header("User-Agent", "VideoDownloader-Android/$currentVersion")
            .get()
            .build()

        try {
            httpClient.newCall(request).execute().use { response ->
                if (response.code == 404) {
                    return@withContext AppUpdateState.Error(AppUpdateState.ErrorKind.NO_RELEASE_FOUND)
                }
                if (!response.isSuccessful) {
                    return@withContext AppUpdateState.Error(
                        AppUpdateState.ErrorKind.NETWORK,
                        "HTTP ${response.code}"
                    )
                }
                val body = response.body?.string().orEmpty()
                if (body.isBlank() || body.length > 200_000) {
                    return@withContext AppUpdateState.Error(AppUpdateState.ErrorKind.PARSE)
                }
                val json = JSONObject(body)
                val tagName = json.optString("tag_name")
                    .ifBlank { json.optString("versionName") }
                    .ifBlank { json.optString("version") }
                    .trim()
                if (tagName.isBlank()) {
                    return@withContext AppUpdateState.Error(AppUpdateState.ErrorKind.PARSE)
                }

                val htmlUrl = json.optString("html_url")
                    .ifBlank { json.optString("downloadUrl") }
                    .ifBlank { json.optString("url") }
                    .trim()
                if (!isSafeHttpsUrl(htmlUrl)) {
                    return@withContext AppUpdateState.Error(AppUpdateState.ErrorKind.PARSE)
                }

                val title = json.optString("name").trim().ifBlank { tagName }
                val rawNotes = json.optString("body")
                    .ifBlank { json.optString("notes") }
                    .ifBlank { json.optString("changelog") }
                    .trim()

                // Extract real numeric version from tag, body ("Version: 1.2 (3)"), or title
                val tagNumeric = numericVersionRegex.find(tagName)?.groupValues?.getOrNull(1)
                val bodyMatch = bodyVersionLineRegex.find(rawNotes)
                val bodyVersion = bodyMatch?.groupValues?.getOrNull(1)
                val bodyCode = bodyMatch?.groupValues?.getOrNull(2)?.toIntOrNull()
                val titleNumeric = numericVersionRegex.find(title)?.groupValues?.getOrNull(1)

                val resolvedVersion = tagNumeric ?: bodyVersion ?: titleNumeric
                val displayLabel = when {
                    resolvedVersion != null -> "v$resolvedVersion"
                    title.isNotBlank() && !title.equals("latest-debug", ignoreCase = true) -> title
                    else -> tagName
                }

                val isNewer = when {
                    bodyCode != null && currentVersionCode > 0 -> bodyCode > currentVersionCode
                    resolvedVersion != null -> compareVersions(resolvedVersion, currentVersion) > 0
                    // Rolling tag (e.g. "latest-debug") without explicit version metadata -> offer download cleanly
                    tagName.contains("latest", ignoreCase = true) -> true
                    else -> compareVersions(tagName, currentVersion) > 0
                }

                if (isNewer) {
                    AppUpdateState.UpdateAvailable(
                        currentVersion = currentVersion,
                        latestVersion = displayLabel,
                        releaseTitle = title,
                        releaseNotes = cleanNotes(rawNotes),
                        downloadPageUrl = htmlUrl
                    )
                } else {
                    AppUpdateState.UpToDate(
                        currentVersion = currentVersion,
                        latestVersion = displayLabel
                    )
                }
            }
        } catch (_: org.json.JSONException) {
            AppUpdateState.Error(AppUpdateState.ErrorKind.PARSE)
        } catch (e: Exception) {
            AppUpdateState.Error(AppUpdateState.ErrorKind.NETWORK, e.localizedMessage.orEmpty())
        }
    }
}
