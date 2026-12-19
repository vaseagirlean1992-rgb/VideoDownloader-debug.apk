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

        // Direct HTTPS JSON endpoint (reject insecure http://)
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

    suspend fun checkForUpdates(
        rawSource: String,
        currentVersion: String
    ): AppUpdateState = withContext(Dispatchers.IO) {
        if (rawSource.isBlank()) {
            return@withContext AppUpdateState.NoSourceConfigured
        }
        val apiUrl = normalizeReleaseApiUrl(rawSource)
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
                val latestTag = json.optString("tag_name")
                    .ifBlank { json.optString("versionName") }
                    .ifBlank { json.optString("version") }
                    .trim()
                if (latestTag.isBlank()) {
                    return@withContext AppUpdateState.Error(AppUpdateState.ErrorKind.PARSE)
                }

                val htmlUrl = json.optString("html_url")
                    .ifBlank { json.optString("downloadUrl") }
                    .ifBlank { json.optString("url") }
                    .trim()
                if (!isSafeHttpsUrl(htmlUrl)) {
                    return@withContext AppUpdateState.Error(AppUpdateState.ErrorKind.PARSE)
                }

                val title = json.optString("name").trim().ifBlank { latestTag }
                val notes = json.optString("body")
                    .ifBlank { json.optString("notes") }
                    .ifBlank { json.optString("changelog") }
                    .trim()
                    .take(500)

                val cmp = compareVersions(latestTag, currentVersion)
                if (cmp > 0) {
                    AppUpdateState.UpdateAvailable(
                        currentVersion = currentVersion,
                        latestVersion = latestTag.removePrefix("v").removePrefix("V"),
                        releaseTitle = title,
                        releaseNotes = notes,
                        downloadPageUrl = htmlUrl
                    )
                } else {
                    AppUpdateState.UpToDate(
                        currentVersion = currentVersion,
                        latestVersion = latestTag.removePrefix("v").removePrefix("V")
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
