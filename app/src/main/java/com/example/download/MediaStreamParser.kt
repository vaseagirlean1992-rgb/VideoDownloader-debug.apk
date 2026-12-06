package com.example.download

import android.util.Xml
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.net.URI
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

data class DetectedStream(
    val url: String,
    val title: String,
    val formatTag: String, // "mp4", "m3u8", "mpd", "mp3", "m4a", "webm"
    val qualityLabel: String = "Auto",
    val isAudioOnly: Boolean = false,
    val refererUrl: String? = null,
    val userAgent: String? = null,
    val detectedAt: Long = System.currentTimeMillis()
)

data class StreamQualityOption(
    val height: Int,
    val titleLabel: String, // e.g., "1080p", "720p", "320 kbps", "Original"
    val bandwidthBps: Long,
    val targetUrl: String,
    val formatTag: String,
    val contentLengthBytes: Long = 0L,
    val isRecommended: Boolean = false
)

data class HlsVariant(
    val url: String,
    val bandwidth: Long,
    val resolution: String?
)

data class HlsSegment(
    val url: String,
    val durationSec: Double,
    val keyUrl: String? = null,
    val keyIvHex: String? = null,
    val initSegmentUrl: String? = null
)

sealed class ParsedPlaylist {
    data class DirectMedia(val url: String, val formatTag: String, val isAudio: Boolean) : ParsedPlaylist()
    data class HlsMedia(
        val segments: List<HlsSegment>,
        val initSegmentUrl: String? = null
    ) : ParsedPlaylist()
    data class DashMedia(
        val initUrl: String?,
        val segmentUrls: List<String>,
        val isAudio: Boolean
    ) : ParsedPlaylist()
    data class DrmProtected(val reason: String) : ParsedPlaylist()
}

class MediaStreamParser(private val client: OkHttpClient) {

    companion object {
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        private val MEDIA_URL_REGEX = Regex(
            """https?://[^\s"'<>\\]+?\.(?:m3u8|mpd|mp4|mp3|m4a|webm|aac|ogg)(?:\?[^\s"'<>\\]*)?""",
            RegexOption.IGNORE_CASE
        )

        private val OG_TITLE_REGEX = Regex(
            """<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        )

        private val HTML_TITLE_REGEX = Regex(
            """<title[^>]*>(.*?)</title>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )

        fun detectFormatFromUrl(url: String): String {
            val clean = url.substringBefore('?').substringBefore('#').lowercase()
            return when {
                clean.endsWith(".m3u8") -> "m3u8"
                clean.endsWith(".mpd") -> "mpd"
                clean.endsWith(".mp3") -> "mp3"
                clean.endsWith(".m4a") -> "m4a"
                clean.endsWith(".aac") -> "aac"
                clean.endsWith(".ogg") -> "ogg"
                clean.endsWith(".webm") -> "webm"
                clean.endsWith(".mp4") -> "mp4"
                clean.contains("m3u8") -> "m3u8"
                clean.contains("mpd") -> "mpd"
                else -> "mp4"
            }
        }

        fun isAudioFormat(formatTag: String): Boolean {
            return formatTag.lowercase() in setOf("mp3", "m4a", "aac", "ogg", "opus", "wav")
        }

        fun resolveUrl(baseUrl: String, relativeOrAbsolute: String): String {
            return try {
                URI(baseUrl).resolve(relativeOrAbsolute.trim()).toString()
            } catch (_: Exception) {
                relativeOrAbsolute.trim()
            }
        }
    }

    fun fetchText(url: String, referer: String? = null, userAgent: String? = null): String {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent ?: DEFAULT_USER_AGENT)
        if (!referer.isNullOrBlank()) {
            builder.header("Referer", referer)
        }
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code} while loading $url")
            }
            return response.body?.string().orEmpty()
        }
    }

    fun fetchBytes(url: String, referer: String? = null, userAgent: String? = null): ByteArray {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent ?: DEFAULT_USER_AGENT)
        if (!referer.isNullOrBlank()) {
            builder.header("Referer", referer)
        }
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code} while downloading $url")
            }
            return response.body?.bytes() ?: ByteArray(0)
        }
    }

    fun extractStreamsFromWebpage(
        pageUrl: String,
        ignorePatterns: List<String>,
        preferAudio: Boolean
    ): Pair<String, List<DetectedStream>> {
        val html = fetchText(pageUrl, referer = pageUrl)
        val rawTitle = OG_TITLE_REGEX.find(html)?.groupValues?.getOrNull(1)
            ?: HTML_TITLE_REGEX.find(html)?.groupValues?.getOrNull(1)
            ?: URI(pageUrl).host
            ?: "Downloaded Media"
        val cleanTitle = rawTitle.replace(Regex("\\s+"), " ").trim().take(120)

        val matches = MEDIA_URL_REGEX.findAll(html.replace("\\/", "/"))
            .map { it.value }
            .distinct()
            .filter { url ->
                val lower = url.lowercase()
                ignorePatterns.none { pattern -> pattern.isNotBlank() && lower.contains(pattern.lowercase()) }
            }
            .toList()

        val streams = matches.map { mediaUrl ->
            val fmt = detectFormatFromUrl(mediaUrl)
            DetectedStream(
                url = mediaUrl,
                title = cleanTitle,
                formatTag = fmt,
                qualityLabel = if (isAudioFormat(fmt)) "Audio" else fmt.uppercase(),
                isAudioOnly = isAudioFormat(fmt),
                refererUrl = pageUrl,
                userAgent = DEFAULT_USER_AGENT
            )
        }.sortedByDescending { stream ->
            when {
                preferAudio && stream.isAudioOnly -> 4
                !preferAudio && stream.formatTag == "mp4" -> 4
                stream.formatTag == "m3u8" -> 3
                stream.formatTag == "mpd" -> 2
                else -> 1
            }
        }

        return cleanTitle to streams
    }

    fun probeContentLength(url: String, referer: String? = null, userAgent: String? = null): Long {
        return try {
            val builder = Request.Builder()
                .url(url)
                .head()
                .header("User-Agent", userAgent ?: DEFAULT_USER_AGENT)
            if (!referer.isNullOrBlank()) {
                builder.header("Referer", referer)
            }
            client.newCall(builder.build()).execute().use { resp ->
                resp.header("Content-Length")?.toLongOrNull() ?: 0L
            }
        } catch (_: Exception) {
            0L
        }
    }

    fun probeAvailableQualities(
        streamUrl: String,
        referer: String? = null,
        userAgent: String? = null,
        preferAudio: Boolean = false
    ): List<StreamQualityOption> {
        val format = detectFormatFromUrl(streamUrl)
        if (format in setOf("mp4", "mp3", "m4a", "aac", "ogg", "webm")) {
            val size = probeContentLength(streamUrl, referer, userAgent)
            val inferredHeight = inferHeightFromUrl(streamUrl)
            val label = when {
                preferAudio || isAudioFormat(format) -> "Original Audio (${format.uppercase()})"
                inferredHeight > 0 -> "${inferredHeight}p"
                else -> "Original (${format.uppercase()})"
            }
            return listOf(
                StreamQualityOption(
                    height = inferredHeight,
                    titleLabel = label,
                    bandwidthBps = 0L,
                    targetUrl = streamUrl,
                    formatTag = if (inferredHeight > 0) "${inferredHeight}p • $format" else format,
                    contentLengthBytes = size,
                    isRecommended = true
                )
            )
        }

        if (format == "mpd") {
            val xml = fetchText(streamUrl, referer, userAgent)
            return probeDashQualities(streamUrl, xml, preferAudio)
        }

        val body = fetchText(streamUrl, referer, userAgent)
        if (!body.trimStart().startsWith("#EXTM3U")) {
            val size = probeContentLength(streamUrl, referer, userAgent)
            return listOf(
                StreamQualityOption(
                    height = 0,
                    titleLabel = "Original",
                    bandwidthBps = 0L,
                    targetUrl = streamUrl,
                    formatTag = "mp4",
                    contentLengthBytes = size,
                    isRecommended = true
                )
            )
        }

        val lines = body.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) {
            val rawOptions = mutableListOf<StreamQualityOption>()
            var i = 0
            while (i < lines.size) {
                val line = lines[i]
                if (line.startsWith("#EXT-X-STREAM-INF")) {
                    val bw = Regex("BANDWIDTH=(\\d+)").find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                    val res = Regex("RESOLUTION=([0-9]+x[0-9]+)").find(line)?.groupValues?.getOrNull(1)
                    val height = res?.substringAfter('x')?.toIntOrNull()
                        ?: Regex("""NAME="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                            ?.let { Regex("(\\d{3,4})").find(it)?.groupValues?.getOrNull(1)?.toIntOrNull() }
                        ?: 0
                    val nextUrl = lines.drop(i + 1).firstOrNull { !it.startsWith("#") }
                    if (nextUrl != null) {
                        val resolved = resolveUrl(streamUrl, nextUrl)
                        val h = if (height > 0) height else inferHeightFromUrl(resolved)
                        val label = when {
                            preferAudio && h == 0 -> if (bw > 0) "${bw / 1000} kbps" else "Audio"
                            h > 0 -> "${h}p"
                            bw > 0 -> "${bw / 1000} kbps"
                            else -> "Auto"
                        }
                        rawOptions.add(
                            StreamQualityOption(
                                height = h,
                                titleLabel = label,
                                bandwidthBps = bw,
                                targetUrl = resolved,
                                formatTag = if (h > 0) "${h}p • m3u8" else "m3u8"
                            )
                        )
                    }
                }
                i++
            }

            // Deduplicate by resolution label keeping highest bandwidth, sorted highest first
            val deduped = rawOptions
                .groupBy { it.titleLabel }
                .values
                .map { group -> group.maxByOrNull { it.bandwidthBps }!! }
                .sortedWith(compareByDescending<StreamQualityOption> { it.height }.thenByDescending { it.bandwidthBps })

            if (deduped.isNotEmpty()) {
                return deduped.mapIndexed { idx, opt -> opt.copy(isRecommended = idx == 0) }
            }
        }

        val inferred = inferHeightFromUrl(streamUrl)
        return listOf(
            StreamQualityOption(
                height = inferred,
                titleLabel = if (inferred > 0) "${inferred}p" else if (preferAudio) "Audio" else "Auto",
                bandwidthBps = 0L,
                targetUrl = streamUrl,
                formatTag = if (inferred > 0) "${inferred}p • m3u8" else "m3u8",
                isRecommended = true
            )
        )
    }

    private fun inferHeightFromUrl(url: String): Int {
        val m = Regex("""(?:^|[/_\-.=?])(2160|1440|1080|720|480|360|320|240)p?(?:[/_\-.&?]|$)""", RegexOption.IGNORE_CASE)
            .find(url)
        return m?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
    }

    private fun probeDashQualities(mpdUrl: String, xmlContent: String, preferAudio: Boolean): List<StreamQualityOption> {
        val parser = Xml.newPullParser()
        parser.setInput(StringReader(xmlContent))
        var inSet = false
        var currentMime = ""
        var currentSetProtected = false
        val results = mutableListOf<StreamQualityOption>()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "AdaptationSet" -> {
                        inSet = true
                        currentMime = parser.getAttributeValue(null, "mimeType")?.lowercase().orEmpty()
                        currentSetProtected = false
                    }
                    "ContentProtection" -> {
                        val scheme = parser.getAttributeValue(null, "schemeIdUri")?.lowercase().orEmpty()
                        if (scheme.contains("edef8ba9") || scheme.contains("widevine") || scheme.contains("playready") || scheme.contains("mp4protection")) {
                            if (inSet) currentSetProtected = true
                        }
                    }
                    "Representation" -> {
                        if (inSet && !currentSetProtected) {
                            val repId = parser.getAttributeValue(null, "id").orEmpty()
                            val bw = parser.getAttributeValue(null, "bandwidth")?.toLongOrNull() ?: 0L
                            val h = parser.getAttributeValue(null, "height")?.toIntOrNull() ?: 0
                            val repMime = parser.getAttributeValue(null, "mimeType")?.lowercase() ?: currentMime
                            val isAudio = repMime.startsWith("audio")
                            if (preferAudio == isAudio && repId.isNotEmpty()) {
                                val label = when {
                                    isAudio -> if (bw > 0) "${bw / 1000} kbps" else "Audio"
                                    h > 0 -> "${h}p"
                                    bw > 0 -> "${bw / 1000} kbps"
                                    else -> "Auto"
                                }
                                results.add(
                                    StreamQualityOption(
                                        height = h,
                                        titleLabel = label,
                                        bandwidthBps = bw,
                                        targetUrl = "${mpdUrl.substringBefore("#vd_rep=")}#vd_rep=$repId",
                                        formatTag = if (h > 0) "${h}p • mpd" else "mpd"
                                    )
                                )
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> if (parser.name == "AdaptationSet") inSet = false
            }
            event = parser.next()
        }

        val sorted = results
            .distinctBy { it.titleLabel }
            .sortedWith(compareByDescending<StreamQualityOption> { it.height }.thenByDescending { it.bandwidthBps })

        return if (sorted.isNotEmpty()) {
            sorted.mapIndexed { idx, opt -> opt.copy(isRecommended = idx == 0) }
        } else {
            listOf(
                StreamQualityOption(
                    height = 0,
                    titleLabel = "Auto",
                    bandwidthBps = 0L,
                    targetUrl = mpdUrl,
                    formatTag = "mpd",
                    isRecommended = true
                )
            )
        }
    }

    fun parseStreamPlaylist(
        streamUrl: String,
        referer: String? = null,
        userAgent: String? = null,
        preferAudio: Boolean = false
    ): ParsedPlaylist {
        val selectedDashRepId = if (streamUrl.contains("#vd_rep=")) {
            streamUrl.substringAfter("#vd_rep=").takeIf { it.isNotBlank() }
        } else null
        val cleanUrl = streamUrl.substringBefore("#vd_rep=")

        val format = detectFormatFromUrl(cleanUrl)
        if (format in setOf("mp4", "mp3", "m4a", "aac", "ogg", "webm")) {
            return ParsedPlaylist.DirectMedia(
                url = cleanUrl,
                formatTag = format,
                isAudio = isAudioFormat(format)
            )
        }

        if (format == "mpd") {
            val xml = fetchText(cleanUrl, referer, userAgent)
            return parseDashMpd(cleanUrl, xml, preferAudio, selectedDashRepId)
        }

        val body = fetchText(cleanUrl, referer, userAgent)
        if (!body.trimStart().startsWith("#EXTM3U")) {
            return ParsedPlaylist.DirectMedia(cleanUrl, "mp4", false)
        }

        val lines = body.lines().map { it.trim() }.filter { it.isNotEmpty() }

        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) {
            val variants = mutableListOf<HlsVariant>()
            var i = 0
            while (i < lines.size) {
                val line = lines[i]
                if (line.startsWith("#EXT-X-STREAM-INF")) {
                    val bw = Regex("BANDWIDTH=(\\d+)").find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                    val res = Regex("RESOLUTION=([0-9]+x[0-9]+)").find(line)?.groupValues?.getOrNull(1)
                    val nextUrl = lines.drop(i + 1).firstOrNull { !it.startsWith("#") }
                    if (nextUrl != null) {
                        variants.add(HlsVariant(resolveUrl(streamUrl, nextUrl), bw, res))
                    }
                }
                i++
            }
            val best = variants.maxByOrNull { it.bandwidth }
                ?: return ParsedPlaylist.DrmProtected("No playable HLS variants found in master playlist.")
            return parseStreamPlaylist(best.url, referer, userAgent, preferAudio)
        }

        var currentKeyMethod: String? = null
        var currentKeyUri: String? = null
        var currentKeyIv: String? = null
        var initSegmentUrl: String? = null
        var pendingDuration = 0.0
        val segments = mutableListOf<HlsSegment>()

        for (line in lines) {
            when {
                line.startsWith("#EXT-X-KEY:") -> {
                    val method = Regex("METHOD=([^,]+)").find(line)?.groupValues?.getOrNull(1)?.uppercase()
                    currentKeyMethod = method
                    if (method != null && method != "NONE" && method != "AES-128") {
                        return ParsedPlaylist.DrmProtected(
                            "Stream uses hardware/platform DRM ($method), which cannot be decrypted outside the browser."
                        )
                    }
                    val uriMatch = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                    if (uriMatch != null) {
                        if (uriMatch.startsWith("skd://") || uriMatch.contains("widevine", true) || uriMatch.contains("playready", true)) {
                            return ParsedPlaylist.DrmProtected("DRM key URI detected ($method). Hardware-encrypted streams cannot be saved offline.")
                        }
                        currentKeyUri = resolveUrl(streamUrl, uriMatch)
                    }
                    currentKeyIv = Regex("IV=0x([0-9a-fA-F]+)").find(line)?.groupValues?.getOrNull(1)
                }

                line.startsWith("#EXT-X-MAP:") -> {
                    val uriMatch = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                    if (uriMatch != null) {
                        initSegmentUrl = resolveUrl(streamUrl, uriMatch)
                    }
                }

                line.startsWith("#EXTINF:") -> {
                    pendingDuration = line.removePrefix("#EXTINF:")
                        .substringBefore(',')
                        .trim()
                        .toDoubleOrNull() ?: 0.0
                }

                !line.startsWith("#") -> {
                    segments.add(
                        HlsSegment(
                            url = resolveUrl(streamUrl, line),
                            durationSec = pendingDuration,
                            keyUrl = if (currentKeyMethod == "AES-128") currentKeyUri else null,
                            keyIvHex = currentKeyIv,
                            initSegmentUrl = initSegmentUrl
                        )
                    )
                    pendingDuration = 0.0
                }
            }
        }

        if (segments.isEmpty()) {
            return ParsedPlaylist.DrmProtected("Playlist contains 0 downloadable segments.")
        }

        return ParsedPlaylist.HlsMedia(segments = segments, initSegmentUrl = initSegmentUrl)
    }

    private fun parseDashMpd(
        mpdUrl: String,
        xmlContent: String,
        preferAudio: Boolean,
        preferredRepId: String? = null
    ): ParsedPlaylist {
        val parser = Xml.newPullParser()
        parser.setInput(StringReader(xmlContent))

        var periodDurationSec = 0.0
        var mpdBaseUrl = mpdUrl
        val baseUrls = mutableListOf<String>()
        var hasDrmProtection = false

        var inAdaptationSet = false
        var currentMime = ""
        var currentRepId = ""
        var currentBandwidth = 0L
        var currentTemplateMedia: String? = null
        var currentTemplateInit: String? = null
        var currentTimescale = 1L
        var currentDuration = 0L
        var currentStartNumber = 1
        var currentBaseInRep: String? = null
        val timelineTimes = mutableListOf<Long>()

        data class DashCandidate(
            val isAudio: Boolean,
            val bandwidth: Long,
            val baseUrl: String?,
            val initTemplate: String?,
            val mediaTemplate: String?,
            val repId: String,
            val timescale: Long,
            val segDuration: Long,
            val startNumber: Int,
            val timeline: List<Long>,
            val isProtected: Boolean
        )

        val candidates = mutableListOf<DashCandidate>()
        var currentSetProtected = false
        var currentSetBaseUrl: String? = null

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "MPD" -> {
                            val durAttr = parser.getAttributeValue(null, "mediaPresentationDuration")
                            periodDurationSec = parseIsoDurationSeconds(durAttr)
                        }
                        "ContentProtection" -> {
                            val scheme = parser.getAttributeValue(null, "schemeIdUri")?.lowercase().orEmpty()
                            if (scheme.contains("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed") ||
                                scheme.contains("9a04f079-9840-4286-ab92-e65be0885f95") ||
                                scheme.contains("mp4protection") ||
                                scheme.contains("widevine") ||
                                scheme.contains("playready")
                            ) {
                                hasDrmProtection = true
                                if (inAdaptationSet) currentSetProtected = true
                            }
                        }
                        "AdaptationSet" -> {
                            inAdaptationSet = true
                            currentMime = parser.getAttributeValue(null, "mimeType")?.lowercase().orEmpty()
                            currentSetProtected = false
                            currentSetBaseUrl = null
                            currentTemplateMedia = null
                            currentTemplateInit = null
                            timelineTimes.clear()
                        }
                        "Representation" -> {
                            currentRepId = parser.getAttributeValue(null, "id").orEmpty()
                            currentBandwidth = parser.getAttributeValue(null, "bandwidth")?.toLongOrNull() ?: 0L
                            val repMime = parser.getAttributeValue(null, "mimeType")?.lowercase()
                            if (!repMime.isNullOrBlank()) currentMime = repMime
                            currentBaseInRep = null
                        }
                        "SegmentTemplate" -> {
                            parser.getAttributeValue(null, "media")?.let { currentTemplateMedia = it }
                            parser.getAttributeValue(null, "initialization")?.let { currentTemplateInit = it }
                            parser.getAttributeValue(null, "timescale")?.toLongOrNull()?.let { currentTimescale = it }
                            parser.getAttributeValue(null, "duration")?.toLongOrNull()?.let { currentDuration = it }
                            parser.getAttributeValue(null, "startNumber")?.toIntOrNull()?.let { currentStartNumber = it }
                        }
                        "S" -> {
                            val t = parser.getAttributeValue(null, "t")?.toLongOrNull()
                            val d = parser.getAttributeValue(null, "d")?.toLongOrNull() ?: 0L
                            val r = parser.getAttributeValue(null, "r")?.toIntOrNull() ?: 0
                            var cursor = t ?: (timelineTimes.lastOrNull()?.plus(d) ?: 0L)
                            for (repeatIdx in 0..r) {
                                timelineTimes.add(cursor)
                                cursor += d
                            }
                        }
                        "BaseURL" -> {
                            val text = parser.nextText().trim()
                            if (text.isNotEmpty()) {
                                val resolved = resolveUrl(mpdBaseUrl, text)
                                baseUrls.add(resolved)
                                if (!inAdaptationSet) {
                                    mpdBaseUrl = resolved
                                } else if (currentRepId.isNotEmpty()) {
                                    currentBaseInRep = resolved
                                } else {
                                    currentSetBaseUrl = resolved
                                }
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "Representation" -> {
                            if (inAdaptationSet) {
                                candidates.add(
                                    DashCandidate(
                                        isAudio = currentMime.startsWith("audio"),
                                        bandwidth = currentBandwidth,
                                        baseUrl = currentBaseInRep ?: currentSetBaseUrl,
                                        initTemplate = currentTemplateInit,
                                        mediaTemplate = currentTemplateMedia,
                                        repId = currentRepId,
                                        timescale = currentTimescale,
                                        segDuration = currentDuration,
                                        startNumber = currentStartNumber,
                                        timeline = timelineTimes.toList(),
                                        isProtected = currentSetProtected
                                    )
                                )
                            }
                            currentRepId = ""
                        }
                        "AdaptationSet" -> {
                            inAdaptationSet = false
                        }
                    }
                }
            }
            event = parser.next()
        }

        // Prefer unencrypted candidates first, and match selected representation ID if provided
        val unencrypted = candidates.filter { !it.isProtected }
        val pool = unencrypted.ifEmpty { candidates }
        val exactMatch = if (!preferredRepId.isNullOrBlank()) {
            pool.firstOrNull { it.repId == preferredRepId }
        } else null
        val targetPool = if (preferAudio) {
            pool.filter { it.isAudio }.ifEmpty { pool }
        } else {
            pool.filter { !it.isAudio }.ifEmpty { pool }
        }
        val best = exactMatch ?: targetPool.maxByOrNull { it.bandwidth }

        if (best != null && !best.isProtected) {
            if (best.mediaTemplate != null) {
                val base = best.baseUrl ?: mpdBaseUrl
                val initUrl = best.initTemplate
                    ?.replace("\$RepresentationID\$", best.repId)
                    ?.let { resolveUrl(base, it) }

                val segUrls = if (best.timeline.isNotEmpty()) {
                    best.timeline.mapIndexed { idx, timeVal ->
                        val rel = best.mediaTemplate
                            .replace("\$RepresentationID\$", best.repId)
                            .replace("\$Time\$", timeVal.toString())
                            .replace("\$Number\$", (best.startNumber + idx).toString())
                        resolveUrl(base, rel)
                    }
                } else if (best.segDuration > 0 && periodDurationSec > 0) {
                    val segSec = best.segDuration.toDouble() / best.timescale.coerceAtLeast(1L)
                    val count = kotlin.math.ceil(periodDurationSec / segSec).toInt().coerceIn(1, 5000)
                    (0 until count).map { idx ->
                        val rel = best.mediaTemplate
                            .replace("\$RepresentationID\$", best.repId)
                            .replace("\$Number\$", (best.startNumber + idx).toString())
                        resolveUrl(base, rel)
                    }
                } else emptyList()

                if (segUrls.isNotEmpty()) {
                    return ParsedPlaylist.DashMedia(initUrl, segUrls, best.isAudio)
                }
            }

            if (best.baseUrl != null && best.baseUrl != mpdUrl) {
                val fmt = detectFormatFromUrl(best.baseUrl)
                return ParsedPlaylist.DirectMedia(best.baseUrl, fmt, best.isAudio)
            }
        }

        val directBase = baseUrls.firstOrNull {
            val l = it.lowercase()
            l.endsWith(".mp4") || l.endsWith(".m4v") || l.endsWith(".mp3") || l.endsWith(".m4a")
        }
        if (directBase != null && !hasDrmProtection) {
            val fmt = detectFormatFromUrl(directBase)
            return ParsedPlaylist.DirectMedia(directBase, fmt, isAudioFormat(fmt))
        }

        return if (hasDrmProtection) {
            ParsedPlaylist.DrmProtected(
                "This stream uses Widevine/CENC hardware DRM protection. Widevine-encrypted bytes cannot be decrypted outside the browser; look for an unencrypted .m3u8/.mp4 stream on the page or play it in the built-in browser."
            )
        } else {
            ParsedPlaylist.DrmProtected("Could not extract downloadable DASH segments from this MPD manifest.")
        }
    }

    private fun parseIsoDurationSeconds(iso: String?): Double {
        if (iso.isNullOrBlank()) return 0.0
        val h = Regex("(\\d+(?:\\.\\d+)?)H").find(iso)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: 0.0
        val m = Regex("(\\d+(?:\\.\\d+)?)M").find(iso)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: 0.0
        val s = Regex("(\\d+(?:\\.\\d+)?)S").find(iso)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: 0.0
        return h * 3600.0 + m * 60.0 + s
    }

    fun decryptAes128(data: ByteArray, keyBytes: ByteArray, ivHex: String?, segmentIndex: Int): ByteArray {
        val ivBytes = if (!ivHex.isNullOrBlank() && ivHex.length >= 32) {
            ivHex.take(32).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        } else {
            ByteArray(16).apply {
                this[12] = ((segmentIndex shr 24) and 0xFF).toByte()
                this[13] = ((segmentIndex shr 16) and 0xFF).toByte()
                this[14] = ((segmentIndex shr 8) and 0xFF).toByte()
                this[15] = (segmentIndex and 0xFF).toByte()
            }
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(ivBytes))
        return cipher.doFinal(data)
    }
}
