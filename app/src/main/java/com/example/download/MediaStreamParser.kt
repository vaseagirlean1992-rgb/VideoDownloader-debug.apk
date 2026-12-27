package com.example.download

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.util.Xml
import android.webkit.CookieManager
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileOutputStream
import java.io.StringReader
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

data class DetectedStream(
    val url: String,
    val title: String,
    val formatTag: String, // "mp4", "m3u8", "mpd", "mp3", "m4a", "webm"
    val qualityLabel: String = "",
    val height: Int = 0,
    val audioBitrateKbps: Int = 0,
    val bandwidthBps: Long = 0L,
    val sizeBytes: Long = 0L,
    val durationSec: Double = 0.0,
    val isProbing: Boolean = false,
    val isMultiVariant: Boolean = false,
    val isAudioOnly: Boolean = false,
    val isDrmProtected: Boolean = false,
    val drmReason: String = "",
    val audioLanguage: String = "",
    val languageCode: String = "",
    val availableAudioTracks: List<StreamQualityOption> = emptyList(),
    val pairedAudioUrl: String? = null,
    val refererUrl: String? = null,
    val userAgent: String? = null,
    val detectedAt: Long = System.currentTimeMillis()
)

sealed class StreamInspectionResult {
    data class MasterVariants(
        val variants: List<StreamQualityOption>,
        val audioVariants: List<StreamQualityOption> = emptyList(),
        val isDrmProtected: Boolean = false
    ) : StreamInspectionResult()

    data class SingleStream(
        val height: Int,
        val audioBitrateKbps: Int = 0,
        val bandwidthBps: Long,
        val sizeBytes: Long,
        val durationSec: Double = 0.0,
        val label: String,
        val formatTag: String = "",
        val isAudioOnly: Boolean = false,
        val isDrmProtected: Boolean = false,
        val drmReason: String = "",
        val audioTracks: List<StreamQualityOption> = emptyList(),
        val isMeasuredSize: Boolean = false
    ) : StreamInspectionResult()

    data object NotMedia : StreamInspectionResult()
}

data class StreamQualityOption(
    val height: Int,
    val titleLabel: String, // e.g., "1080p", "720p", "320 kbps", "Original"
    val bandwidthBps: Long,
    val targetUrl: String,
    val formatTag: String,
    val audioBitrateKbps: Int = 0,
    val contentLengthBytes: Long = 0L,
    val durationSec: Double = 0.0,
    val pairedAudioUrl: String? = null,
    val audioLanguageLabel: String = "",
    val languageCode: String = "",
    val isRecommended: Boolean = false,
    val isMuxedVideoSource: Boolean = false,
    val isMeasuredSize: Boolean = false
)

data class HlsVariant(
    val url: String,
    val bandwidth: Long,
    val resolution: String?,
    val pairedAudioUrl: String? = null
)

data class HlsSegment(
    val url: String,
    val durationSec: Double,
    val keyUrl: String? = null,
    val keyIvHex: String? = null,
    val initSegmentUrl: String? = null,
    val byteRangeStart: Long? = null,
    val byteRangeLength: Long? = null,
    val initByteRangeStart: Long? = null,
    val initByteRangeLength: Long? = null,
    val sequenceNumber: Int = 0,
    val discontinuitySequence: Int = 0
)

sealed class ParsedPlaylist {
    data class DirectMedia(
        val url: String,
        val formatTag: String,
        val isAudio: Boolean,
        val pairedAudioUrl: String? = null,
        val preferredAudioTrackIndex: Int? = null
    ) : ParsedPlaylist()
    data class HtmlPage(val url: String) : ParsedPlaylist()
    data class HlsMedia(
        val segments: List<HlsSegment>,
        val initSegmentUrl: String? = null,
        val initByteRangeStart: Long? = null,
        val initByteRangeLength: Long? = null,
        val pairedAudioSegments: List<HlsSegment> = emptyList(),
        val pairedAudioInitUrl: String? = null,
        val pairedAudioInitByteRangeStart: Long? = null,
        val pairedAudioInitByteRangeLength: Long? = null,
        val pairedAudioDirectUrl: String? = null
    ) : ParsedPlaylist()
    data class DashMedia(
        val initUrl: String?,
        val segmentUrls: List<String>,
        val isAudio: Boolean,
        val pairedAudioInitUrl: String? = null,
        val pairedAudioSegmentUrls: List<String> = emptyList(),
        val pairedAudioDirectUrl: String? = null
    ) : ParsedPlaylist()
    data class DrmProtected(val reason: String) : ParsedPlaylist()
}

data class ProbedMediaType(
    val contentType: String,
    val formatTag: String,
    val isAudio: Boolean,
    val isMedia: Boolean,
    val isHtml: Boolean
)

class MediaStreamParser(private val client: OkHttpClient) {

    private data class CachedEntry<T>(val value: T, val timestampMs: Long)

    private class InFlightSlot<T> {
        val latch = CountDownLatch(1)
        @Volatile var value: T? = null
        @Volatile var error: Throwable? = null
    }

    private val probeHttpClient: OkHttpClient by lazy {
        client.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .writeTimeout(4, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    private val probePlaylistClient: OkHttpClient by lazy {
        client.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    private val playlistTextCache = ConcurrentHashMap<String, CachedEntry<String>>()
    private val inFlightPlaylistText = ConcurrentHashMap<String, InFlightSlot<String>>()

    private val hlsMeasurementCache = ConcurrentHashMap<String, CachedEntry<HlsMediaPlaylistMeasurement>>()
    private val inFlightHlsMeasurement = ConcurrentHashMap<String, InFlightSlot<HlsMediaPlaylistMeasurement>>()

    private val dashInspectionCache = ConcurrentHashMap<String, CachedEntry<StreamInspectionResult>>()
    private val inFlightDashInspection = ConcurrentHashMap<String, InFlightSlot<StreamInspectionResult>>()

    private val contentLengthCache = ConcurrentHashMap<String, CachedEntry<Long>>()

    private fun <T> runDeduplicated(
        inFlightMap: ConcurrentHashMap<String, InFlightSlot<T>>,
        cacheMap: ConcurrentHashMap<String, CachedEntry<T>>,
        key: String,
        ttlMs: Long = 180_000L,
        block: () -> T
    ): T {
        val now = System.currentTimeMillis()
        cacheMap[key]?.let { cached ->
            if (now - cached.timestampMs < ttlMs) return cached.value
        }
        val mySlot = InFlightSlot<T>()
        val existing = inFlightMap.putIfAbsent(key, mySlot)
        if (existing != null) {
            existing.latch.await(15, TimeUnit.SECONDS)
            existing.error?.let { throw it }
            existing.value?.let { return it }
        }
        return try {
            val result = block()
            mySlot.value = result
            if (cacheMap.size > 64) cacheMap.clear()
            cacheMap[key] = CachedEntry(result, System.currentTimeMillis())
            result
        } catch (t: Throwable) {
            mySlot.error = t
            throw t
        } finally {
            mySlot.latch.countDown()
            inFlightMap.remove(key, mySlot)
        }
    }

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

        fun resolveBrowserInputUrl(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            val lower = trimmed.lowercase()
            if (lower.startsWith("http://") ||
                lower.startsWith("https://") ||
                lower.startsWith("about:") ||
                lower.startsWith("data:") ||
                lower.startsWith("blob:") ||
                lower.startsWith("file:") ||
                lower.startsWith("javascript:")
            ) {
                return trimmed
            }
            if (trimmed.any { it.isWhitespace() }) {
                val encoded = java.net.URLEncoder.encode(trimmed, "UTF-8")
                return "https://www.google.com/search?q=$encoded"
            }
            val authority = trimmed
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
            val hostOnly = authority.substringBefore(':').lowercase()
            val portSuffix = authority.substringAfter(':', "")
            val hasValidPort = portSuffix.isEmpty() || (portSuffix.toIntOrNull() in 1..65535)
            val isLocalhost = hostOnly == "localhost" && hasValidPort
            val isIpv4 = Regex("""^(\d{1,3}\.){3}\d{1,3}$""").matches(hostOnly) &&
                hostOnly.split('.').all { it.toIntOrNull() in 0..255 } &&
                hasValidPort
            if (isLocalhost || isIpv4) {
                return "http://$trimmed"
            }
            val hasValidDomainDot = hostOnly.contains('.') &&
                !hostOnly.startsWith('.') &&
                !hostOnly.endsWith('.') &&
                !hostOnly.contains("..") &&
                hasValidPort &&
                hostOnly.substringAfterLast('.').let { tld ->
                    tld.length >= 2 && (tld.all { it in 'a'..'z' } || tld.startsWith("xn--"))
                }
            if (hasValidDomainDot) {
                return "https://$trimmed"
            }
            val encoded = java.net.URLEncoder.encode(trimmed, "UTF-8")
            return "https://www.google.com/search?q=$encoded"
        }

        fun hasExplicitMediaExtension(url: String): Boolean {
            val clean = url.substringBefore('?').substringBefore('#').lowercase()
            return clean.endsWith(".m3u8") ||
                clean.endsWith(".mpd") ||
                clean.endsWith(".mp4") ||
                clean.endsWith(".mp3") ||
                clean.endsWith(".m4a") ||
                clean.endsWith(".aac") ||
                clean.endsWith(".ogg") ||
                clean.endsWith(".opus") ||
                clean.endsWith(".flac") ||
                clean.endsWith(".wav") ||
                clean.endsWith(".webm")
        }

        fun detectFormatFromUrl(url: String): String {
            val clean = url.substringBefore('?').substringBefore('#').lowercase()
            val fullLower = url.lowercase()
            return when {
                clean.endsWith(".m3u8") || fullLower.contains("/stream/hls") || (fullLower.contains("vkuseraudio") && fullLower.contains("index.m3u8")) -> "m3u8"
                clean.endsWith(".mpd") -> "mpd"
                clean.endsWith(".mp3") -> "mp3"
                clean.endsWith(".m4a") -> "m4a"
                clean.endsWith(".aac") -> "aac"
                clean.endsWith(".ogg") -> "ogg"
                clean.endsWith(".opus") -> "opus"
                clean.endsWith(".flac") -> "flac"
                clean.endsWith(".wav") -> "wav"
                clean.endsWith(".webm") -> "webm"
                clean.endsWith(".mp4") -> "mp4"
                fullLower.contains("mime=audio%2fmp4") || fullLower.contains("mime=audio/mp4") -> "m4a"
                fullLower.contains("mime=audio%2fwebm") || fullLower.contains("mime=audio/webm") -> "webm"
                fullLower.contains("mime=audio%2fogg") || fullLower.contains("mime=audio/ogg") -> "ogg"
                fullLower.contains("mime=audio%2faac") || fullLower.contains("mime=audio/aac") -> "aac"
                fullLower.contains("mime=audio%2fmpeg") || fullLower.contains("mime=audio/mpeg") -> "mp3"
                fullLower.contains("mp3-preview") || fullLower.contains("get-mp3") ||
                    fullLower.contains("bcbits.com/stream") || fullLower.contains("dzcdn.net/stream") ||
                    fullLower.contains("/stream/progressive") || fullLower.contains("vkuseraudio") -> "mp3"
                clean.contains("m3u8") -> "m3u8"
                clean.contains("mpd") -> "mpd"
                else -> "mp4"
            }
        }

        fun isAudioFormat(formatTag: String): Boolean {
            return formatTag.lowercase() in setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac")
        }

        fun isAudioUrlHint(url: String): Boolean {
            val l = url.lowercase()
            return isAudioFormat(detectFormatFromUrl(url)) ||
                l.contains("mime=audio") ||
                l.contains("mime%3daudio") ||
                l.contains("type=audio") ||
                l.contains("mp3-preview") ||
                l.contains("get-mp3") ||
                l.contains("vkuseraudio") ||
                (!l.contains("avatars.mds.yandex.net") && l.contains("mds.yandex.net") &&
                    (l.contains("get-mp3") || l.contains("/audio") || l.contains("/music") || l.contains("codec="))) ||
                l.contains("bcbits.com/stream") ||
                l.contains("dzcdn.net/stream")
        }

        fun resolveUrl(baseUrl: String, relativeOrAbsolute: String): String {
            return try {
                URI(baseUrl).resolve(relativeOrAbsolute.trim()).toString()
            } catch (_: Exception) {
                relativeOrAbsolute.trim()
            }
        }

        fun inferHeightFromUrl(url: String): Int {
            val resMatch = Regex("""(\d{3,4})x(2160|1440|1080|720|540|480|360|320|240|144)""", RegexOption.IGNORE_CASE)
                .find(url)
            if (resMatch != null) {
                return resMatch.groupValues[2].toIntOrNull() ?: 0
            }
            val pMatch = Regex("""(?:^|[/_\-.=?&])(2160|1440|1080|720|540|480|360|320|240)p(?:[/_\-.&?]|$)""", RegexOption.IGNORE_CASE)
                .find(url)
            if (pMatch != null) {
                return pMatch.groupValues[1].toIntOrNull() ?: 0
            }
            val bareMatch = Regex("""(?:^|[/_\-.=?&])(2160|1440|1080|720|480|360|320|240)(?:[/_\-.&?]|$)""", RegexOption.IGNORE_CASE)
                .find(url)
            return bareMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        }

        fun estimateHeightFromBitrate(bps: Long): Int {
            return when {
                bps >= 6_500_000L -> 1440
                bps >= 3_200_000L -> 1080
                bps >= 1_500_000L -> 720
                bps >= 750_000L -> 480
                bps >= 430_000L -> 360
                bps >= 260_000L -> 320
                bps > 0L -> 240
                else -> 0
            }
        }

        fun inferAudioBitrateFromUrl(url: String): Int {
            val match = Regex("""(?:^|[/_\-.=?&])(320|256|192|160|128|96|64)(?:kbps|k)?(?:[/_\-.&?]|$)""", RegexOption.IGNORE_CASE)
                .find(url)
            return match?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        }

        fun normalizeAudioBitrateKbps(rawKbps: Int): Int {
            if (rawKbps <= 0) return 0
            val standard = listOf(320, 256, 192, 160, 128, 96, 64)
            for (tier in standard) {
                if (kotlin.math.abs(rawKbps - tier) <= (tier * 0.10)) {
                    return tier
                }
            }
            return rawKbps
        }

        private val ISO_LANGUAGE_MAP = mapOf(
            "ru" to ("RU" to "Русский"),
            "rus" to ("RU" to "Русский"),
            "russian" to ("RU" to "Русский"),
            "en" to ("EN" to "English"),
            "eng" to ("EN" to "English"),
            "english" to ("EN" to "English"),
            "ro" to ("RO" to "Română"),
            "ron" to ("RO" to "Română"),
            "rum" to ("RO" to "Română"),
            "romanian" to ("RO" to "Română"),
            "uk" to ("UK" to "Українська"),
            "ukr" to ("UK" to "Українська"),
            "ukrainian" to ("UK" to "Українська"),
            "es" to ("ES" to "Español"),
            "spa" to ("ES" to "Español"),
            "fr" to ("FR" to "Français"),
            "fra" to ("FR" to "Français"),
            "fre" to ("FR" to "Français"),
            "de" to ("DE" to "Deutsch"),
            "deu" to ("DE" to "Deutsch"),
            "ger" to ("DE" to "Deutsch"),
            "it" to ("IT" to "Italiano"),
            "ita" to ("IT" to "Italiano"),
            "pt" to ("PT" to "Português"),
            "por" to ("PT" to "Português"),
            "tr" to ("TR" to "Türkçe"),
            "tur" to ("TR" to "Türkçe"),
            "pl" to ("PL" to "Polski"),
            "pol" to ("PL" to "Polski"),
            "ja" to ("JA" to "日本語"),
            "jpn" to ("JA" to "日本語"),
            "ko" to ("KO" to "한국어"),
            "kor" to ("KO" to "한국어"),
            "zh" to ("ZH" to "中文"),
            "zho" to ("ZH" to "中文"),
            "chi" to ("ZH" to "中文"),
            "ar" to ("AR" to "العربية"),
            "ara" to ("AR" to "العربية"),
            "hi" to ("HI" to "हिन्दी"),
            "hin" to ("HI" to "हिन्दी"),
            "kk" to ("KK" to "Қазақша"),
            "kaz" to ("KK" to "Қазақша"),
            "uz" to ("UZ" to "Oʻzbek"),
            "uzb" to ("UZ" to "Oʻzbek"),
            "az" to ("AZ" to "Azərbaycan"),
            "aze" to ("AZ" to "Azərbaycan"),
            "hy" to ("HY" to "Հայերեն"),
            "hye" to ("HY" to "Հայերեն"),
            "ka" to ("KA" to "ქართული"),
            "kat" to ("KA" to "ქართული"),
            "bg" to ("BG" to "Български"),
            "bul" to ("BG" to "Български"),
            "cs" to ("CS" to "Čeština"),
            "ces" to ("CS" to "Čeština"),
            "hu" to ("HU" to "Magyar"),
            "hun" to ("HU" to "Magyar"),
            "nl" to ("NL" to "Nederlands"),
            "nld" to ("NL" to "Nederlands"),
            "lt" to ("LT" to "Lietuvių"),
            "lit" to ("LT" to "Lietuvių"),
            "el" to ("EL" to "Ελληνικά"),
            "ell" to ("EL" to "Ελληνικά")
        )

        fun inferLanguageFromFreeText(rawText: String?): Pair<String, String>? {
            val clean = rawText.orEmpty().trim()
            if (clean.isBlank()) return null
            val lower = clean.lowercase()
            ISO_LANGUAGE_MAP[lower]?.let { (code, name) ->
                return code.lowercase() to "$code • $name"
            }
            return when {
                lower.contains("рус") || lower.contains("russian") || lower.contains("rusă") || lower.contains("rusa") || Regex("""\b(ru|rus)\b""").containsMatchIn(lower) ->
                    "ru" to "RU • $clean"
                lower.contains("англ") || lower.contains("engl") || lower.contains("english") || Regex("""\b(en|eng)\b""").containsMatchIn(lower) ->
                    "en" to "EN • $clean"
                lower.contains("румын") || lower.contains("român") || lower.contains("roman") || lower.contains("mold") || Regex("""\b(ro|ron|rum)\b""").containsMatchIn(lower) ->
                    "ro" to "RO • $clean"
                lower.contains("укра") || lower.contains("ukrain") || lower.contains("ucrain") || Regex("""\b(uk|ukr|ua)\b""").containsMatchIn(lower) ->
                    "uk" to "UK • $clean"
                lower.contains("литов") || lower.contains("lituan") || lower.contains("lietuvi") || lower.contains("lithuan") || Regex("""\b(lt|lit)\b""").containsMatchIn(lower) ->
                    "lt" to "LT • $clean"
                lower.contains("исп") || lower.contains("espan") || lower.contains("spanish") || lower.contains("spaniol") ->
                    "es" to "ES • $clean"
                lower.contains("фран") || lower.contains("franç") || lower.contains("french") || lower.contains("francez") ->
                    "fr" to "FR • $clean"
                lower.contains("нем") || lower.contains("deutsch") || lower.contains("german") ->
                    "de" to "DE • $clean"
                lower.contains("итал") || lower.contains("italian") ->
                    "it" to "IT • $clean"
                lower.contains("португ") || lower.contains("portug") ->
                    "pt" to "PT • $clean"
                lower.contains("турец") || lower.contains("турк") || lower.contains("türk") || lower.contains("turk") || lower.contains("turc") ->
                    "tr" to "TR • $clean"
                lower.contains("польск") || lower.contains("polsk") || lower.contains("polish") || lower.contains("polonez") ->
                    "pl" to "PL • $clean"
                lower.contains("япон") || lower.contains("japan") || lower.contains("japonez") ->
                    "ja" to "JA • $clean"
                lower.contains("коре") || lower.contains("korean") || lower.contains("coreean") ->
                    "ko" to "KO • $clean"
                lower.contains("кит") || lower.contains("chines") || lower.contains("chinez") ->
                    "zh" to "ZH • $clean"
                lower.contains("араб") || lower.contains("arab") ->
                    "ar" to "AR • $clean"
                lower.contains("дубл") || lower.contains("многоголос") || lower.contains("одноголос") ||
                    lower.contains("закадр") || lower.contains("озвуч") || lower.contains("профес") ||
                    lower.contains("lostfilm") || lower.contains("rhs") || lower.contains("red head sound") ||
                    lower.contains("пифагор") || lower.contains("кубик") || lower.contains("jaskier") ||
                    lower.contains("newstudio") || lower.contains("baibako") ->
                    "ru" to "RU • $clean"
                else -> null
            }
        }

        private val NON_LANGUAGE_TOKENS = setOf(
            "mp4", "m4a", "m4v", "m4s", "mp3", "mpd", "m3u8", "aac", "ogg", "opus",
            "webm", "flac", "wav", "vod", "voddash", "vodhls", "dash", "hls", "abr",
            "mdrm", "shq", "hq", "fhd", "uhd", "hd", "sd", "lo", "und", "unk",
            "video", "audio", "stream", "auto", "original", "default"
        )

        fun isStreamProfileNotLanguage(raw: String?): Boolean {
            val s = raw.orEmpty().trim()
            if (s.isBlank()) return true
            val lower = s.lowercase()
            if (lower in NON_LANGUAGE_TOKENS) return true
            if (Regex("""^(?:mp4|vod|voddash|vodhls|dash|hls|abr|mdrm|shq|hq|fhd|uhd)(?:[\s._-]|$)""", RegexOption.IGNORE_CASE).containsMatchIn(lower)) {
                return true
            }
            if (Regex("""^(?:mp4|vod|dash|hls)[_-]?(?:hi|lo|hd|sd|shq|hq)\b""", RegexOption.IGNORE_CASE).containsMatchIn(lower)) {
                return true
            }
            if (Regex("""^\d{3,4}p(?:[\s._-]|$)""", RegexOption.IGNORE_CASE).containsMatchIn(lower)) return true
            if (Regex("""^\d{2,4}\s*k(?:bps)?$""", RegexOption.IGNORE_CASE).containsMatchIn(lower)) return true
            return false
        }

        fun normalizeLanguageCode(rawLang: String?, rawName: String? = null): String {
            val safeLang = rawLang?.trim()?.takeUnless { isStreamProfileNotLanguage(it) }.orEmpty()
            val safeName = rawName?.trim()?.takeUnless { isStreamProfileNotLanguage(it) }.orEmpty()
            val base = safeLang.lowercase()
                .substringBefore('-')
                .substringBefore('_')
            if (base.isNotBlank() && base !in NON_LANGUAGE_TOKENS) {
                ISO_LANGUAGE_MAP[base]?.first?.lowercase()?.let { return it }
                if (base.length in 2..3 && base.all { it.isLetter() }) return base
            }
            return inferLanguageFromFreeText(safeName)?.first ?: ""
        }

        fun formatAudioLanguageTag(
            rawLang: String?,
            rawName: String? = null,
            role: String? = null
        ): String {
            val safeLang = rawLang?.trim()?.takeUnless { isStreamProfileNotLanguage(it) }.orEmpty()
            val safeName = rawName?.trim()?.takeUnless { isStreamProfileNotLanguage(it) }.orEmpty()
            val langBase = safeLang.lowercase()
                .substringBefore('-')
                .substringBefore('_')
                .takeUnless { it in NON_LANGUAGE_TOKENS }
                .orEmpty()
            val cleanName = safeName
                .replace(Regex("""\b\d{2,4}\s*k(?:bps)?\b""", RegexOption.IGNORE_CASE), "")
                .trim(' ', '-', '•', '(', ')', ',')
                .takeUnless { isStreamProfileNotLanguage(it) }
                .orEmpty()
            val roleSuffix = when (role.orEmpty().trim().lowercase()) {
                "dub" -> "Dub"
                "description" -> "AD"
                else -> ""
            }
            val known = ISO_LANGUAGE_MAP[langBase]
            val inferred = if (known == null) {
                inferLanguageFromFreeText(cleanName)
            } else null
            val codeUpper = known?.first
                ?: inferred?.first?.uppercase()
                ?: if (langBase.length in 2..3 && langBase.all { it.isLetter() }) {
                    langBase.uppercase()
                } else {
                    ""
                }
            val displayName = when {
                cleanName.isNotBlank() -> cleanName
                known != null -> known.second
                else -> ""
            }
            val baseTag = when {
                codeUpper.isNotBlank() && displayName.isNotBlank() && !displayName.equals(codeUpper, ignoreCase = true) ->
                    "$codeUpper • $displayName"
                displayName.isNotBlank() -> displayName
                codeUpper.isNotBlank() -> codeUpper
                else -> ""
            }
            return when {
                baseTag.isNotBlank() && roleSuffix.isNotBlank() && !baseTag.contains(roleSuffix, ignoreCase = true) ->
                    "$baseTag ($roleSuffix)"
                else -> baseTag
            }
        }

        fun inferAudioLanguageFromUrl(url: String): Pair<String, String> {
            val qMatch = Regex("""[?&](?:lang|language|audio_lang|alang|sound_lang|tr|dub|voice)=([a-zA-Z0-9_-]{2,24})(?:[&]|$)""", RegexOption.IGNORE_CASE)
                .find(url)?.groupValues?.getOrNull(1)
            if (!qMatch.isNullOrBlank()) {
                val decoded = try { java.net.URLDecoder.decode(qMatch, "UTF-8") } catch (_: Exception) { qMatch }
                if (!isStreamProfileNotLanguage(decoded)) {
                    val code = normalizeLanguageCode(decoded, decoded)
                    val label = formatAudioLanguageTag(code.ifBlank { decoded }, if (decoded.length > 3) decoded else null)
                    if (label.isNotBlank()) return code to label
                }
            }
            val pathOnly = try { URI(url).path.orEmpty() } catch (_: Exception) { url.substringBefore('?') }
            val pathMatch = Regex("""[/._-](rus|eng|ukr|rum|ron|rom|spa|fra|fre|deu|ger|ita|por|tur|pol|jpn|kor)(?:[/._-]|$)""", RegexOption.IGNORE_CASE)
                .find(pathOnly)?.groupValues?.getOrNull(1)
            if (!pathMatch.isNullOrBlank()) {
                val code = normalizeLanguageCode(pathMatch)
                val label = formatAudioLanguageTag(pathMatch)
                if (label.isNotBlank()) return code to label
            }
            val explicit2LetterMatch = Regex(
                """(?:[/._-](?:audio|lang|track|voice|tr)[/_-](ru|en|uk|ro|es|fr|de|it|tr|pl)(?:[/._-]|$)|/(ru|en|uk|ro|es|fr|de|it|tr|pl)/|[/_-](ru|en|uk|ro)\.(?:m3u8|mp4|m4a|mp3|aac|webm))""",
                RegexOption.IGNORE_CASE
            ).find(pathOnly)
            val twoLetter = explicit2LetterMatch?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }
            if (!twoLetter.isNullOrBlank()) {
                val code = normalizeLanguageCode(twoLetter)
                val label = formatAudioLanguageTag(twoLetter)
                if (label.isNotBlank()) return code to label
            }
            return "" to ""
        }

        fun parseHlsByteRange(rawSpec: String?, fallbackOffset: Long): Pair<Long, Long>? {
            if (rawSpec.isNullOrBlank()) return null
            val clean = rawSpec.trim().removeSurrounding("\"")
            val parts = clean.split('@')
            val len = parts[0].trim().toLongOrNull()?.takeIf { it > 0L } ?: return null
            val offset = parts.getOrNull(1)?.trim()?.toLongOrNull() ?: fallbackOffset
            if (offset < 0L) return null
            return offset to len
        }

        fun hasIdentifiableAudioLanguage(opt: StreamQualityOption): Boolean =
            opt.audioLanguageLabel.isNotBlank() || opt.languageCode.isNotBlank()

        fun hasMultipleAudioLanguages(options: List<StreamQualityOption>): Boolean {
            if (options.size <= 1) return false
            val identifiableKeys = options
                .filter { hasIdentifiableAudioLanguage(it) }
                .map { opt ->
                    opt.audioLanguageLabel.lowercase().ifBlank { opt.languageCode.lowercase() }
                }
                .distinct()
            return identifiableKeys.size > 1
        }

        fun deduplicateAudioTracksByLanguage(options: List<StreamQualityOption>): List<StreamQualityOption> {
            if (options.size <= 1) return options
            return options
                .groupBy { opt ->
                    opt.audioLanguageLabel.lowercase().ifBlank {
                        opt.languageCode.lowercase().ifBlank { "__default__" }
                    }
                }
                .values
                .map { group ->
                    group.sortedWith(
                        compareByDescending<StreamQualityOption> { it.isRecommended }
                            .thenByDescending { it.audioBitrateKbps }
                            .thenByDescending { it.bandwidthBps }
                    ).first()
                }
                .sortedWith(
                    compareByDescending<StreamQualityOption> { it.isRecommended }
                        .thenByDescending { it.audioBitrateKbps }
                        .thenByDescending { it.bandwidthBps }
                )
        }

        fun safeCookieFor(url: String): String? {
            return try {
                CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotBlank() }
            } catch (_: Throwable) {
                null
            }
        }
        fun originFromUrl(url: String?): String? {
            if (url.isNullOrBlank()) return null
            return try {
                val uri = URI(url)
                val scheme = uri.scheme ?: return null
                val host = uri.host ?: return null
                if (uri.port != -1) "$scheme://$host:${uri.port}" else "$scheme://$host"
            } catch (_: Exception) {
                null
            }
        }

        private const val FRAG_REP = "#vd_rep="
        private const val FRAG_AUD = "#vd_aud="
        private const val FRAG_AUD_TRACK = "#vd_aud_track="

        fun stripInternalFragments(url: String): String {
            val idxRep = url.indexOf(FRAG_REP)
            val idxAud = url.indexOf(FRAG_AUD)
            val idxAudTrack = url.indexOf(FRAG_AUD_TRACK)
            val cut = listOf(idxRep, idxAud, idxAudTrack).filter { it >= 0 }.minOrNull()
            return if (cut != null) url.substring(0, cut) else url
        }

        fun extractPreferredAudioTrackIndex(url: String): Int? {
            return Regex("""#vd_aud_track=(\d+)""").find(url)?.groupValues?.getOrNull(1)?.toIntOrNull()
        }

        fun appendAudioTrackFragment(url: String, trackIndex: Int): String {
            val base = url.replace(Regex("""#vd_aud_track=\d+"""), "")
            return "$base$FRAG_AUD_TRACK$trackIndex"
        }

        fun extractInternalFragments(url: String): Triple<String, String?, String?> {
            val cleanUrl = stripInternalFragments(url)
            val repId = Regex("""#vd_rep=([^#]+)""").find(url)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
            val audB64 = Regex("""#vd_aud=([^#]+)""").find(url)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
            val pairedAudio = audB64?.let {
                try {
                    val flags = android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
                    String(android.util.Base64.decode(it, flags), Charsets.UTF_8)
                        .takeIf { decoded -> decoded.startsWith("http://") || decoded.startsWith("https://") }
                } catch (_: Exception) {
                    null
                }
            }
            return Triple(cleanUrl, repId, pairedAudio)
        }

        fun appendPairedAudioFragment(videoUrl: String, audioUrl: String?): String {
            if (audioUrl.isNullOrBlank()) return videoUrl
            val cleanAudio = stripInternalFragments(audioUrl)
            val base = videoUrl.replace(Regex("""#vd_aud=[^#]*"""), "")
            val flags = android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
            val encoded = android.util.Base64.encodeToString(cleanAudio.toByteArray(Charsets.UTF_8), flags)
            return "$base$FRAG_AUD$encoded"
        }
    }

    private fun applyHeaders(
        builder: Request.Builder,
        url: String,
        referer: String?,
        userAgent: String?
    ): Request.Builder {
        builder.header("User-Agent", userAgent ?: DEFAULT_USER_AGENT)
        builder.header("Accept", "*/*")
        if (!referer.isNullOrBlank()) {
            builder.header("Referer", referer)
            originFromUrl(referer)?.let { origin ->
                builder.header("Origin", origin)
            }
        }
        safeCookieFor(url)?.let { cookie ->
            builder.header("Cookie", cookie)
        }
        return builder
    }

    fun fetchText(url: String, referer: String? = null, userAgent: String? = null): String {
        val builder = applyHeaders(Request.Builder().url(url), url, referer, userAgent)
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code} while loading $url")
            }
            return response.body?.string().orEmpty()
        }
    }

    private fun fetchTextForProbe(url: String, referer: String? = null, userAgent: String? = null): String {
        val cacheKey = stripInternalFragments(url)
        return runDeduplicated(inFlightPlaylistText, playlistTextCache, cacheKey) {
            val builder = applyHeaders(Request.Builder().url(url), url, referer, userAgent)
            probePlaylistClient.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("HTTP ${response.code} while loading $url")
                }
                response.body?.string().orEmpty()
            }
        }
    }

    fun fetchBytes(url: String, referer: String? = null, userAgent: String? = null): ByteArray {
        val builder = applyHeaders(Request.Builder().url(url), url, referer, userAgent)
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code} while downloading $url")
            }
            return response.body?.bytes() ?: ByteArray(0)
        }
    }

    fun fetchBytesRange(
        url: String,
        byteStart: Long? = null,
        byteLength: Long? = null,
        referer: String? = null,
        userAgent: String? = null
    ): ByteArray {
        if (byteStart == null || byteLength == null || byteLength <= 0L) {
            return fetchBytes(url, referer, userAgent)
        }
        val builder = applyHeaders(
            Request.Builder().url(url).header("Range", "bytes=$byteStart-${byteStart + byteLength - 1L}"),
            url,
            referer,
            userAgent
        )
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful && response.code != 206) {
                throw IllegalStateException("HTTP ${response.code} while downloading range from $url")
            }
            val body = response.body ?: return ByteArray(0)
            if (response.code == 206) {
                return body.bytes()
            }
            // Server ignored Range header and sent 200 OK; stream-skip to byteStart cleanly
            val out = ByteArray(byteLength.toInt())
            body.byteStream().use { inp ->
                var toSkip = byteStart
                val skipBuf = ByteArray(16 * 1024)
                while (toSkip > 0L) {
                    val skipped = inp.read(skipBuf, 0, minOf(skipBuf.size.toLong(), toSkip).toInt())
                    if (skipped <= 0) break
                    toSkip -= skipped
                }
                var filled = 0
                while (filled < out.size) {
                    val r = inp.read(out, filled, out.size - filled)
                    if (r <= 0) break
                    filled += r
                }
                return if (filled == out.size) out else out.copyOf(filled)
            }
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
            val isAudio = isAudioFormat(fmt)
            val inferredH = if (isAudio) 0 else inferHeightFromUrl(mediaUrl)
            val inferredAudioKbps = if (isAudio) inferAudioBitrateFromUrl(mediaUrl) else 0
            DetectedStream(
                url = mediaUrl,
                title = cleanTitle,
                formatTag = fmt,
                qualityLabel = when {
                    isAudio && inferredAudioKbps > 0 -> "$inferredAudioKbps kbps"
                    isAudio -> "Audio"
                    inferredH > 0 -> "${inferredH}p"
                    else -> fmt.uppercase()
                },
                height = inferredH,
                audioBitrateKbps = inferredAudioKbps,
                isAudioOnly = isAudio,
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
        if (url.contains("videoplayback", ignoreCase = true)) {
            val clen = Regex("""[?&]clen=(\d+)""").find(url)?.groupValues?.getOrNull(1)?.toLongOrNull()
            if (clen != null && clen > 0L) return clen
        }
        val now = System.currentTimeMillis()
        contentLengthCache[url]?.let { cached ->
            if (now - cached.timestampMs < 180_000L) return cached.value
        }
        var headCode = 0
        var headTimedOut = false
        val headLen = try {
            val builder = applyHeaders(Request.Builder().url(url).head(), url, referer, userAgent)
            probeHttpClient.newCall(builder.build()).execute().use { resp ->
                headCode = resp.code
                if (resp.isSuccessful) resp.header("Content-Length")?.toLongOrNull() ?: 0L else 0L
            }
        } catch (_: java.io.InterruptedIOException) {
            headTimedOut = true
            0L
        } catch (_: Exception) {
            0L
        }
        if (headLen > 0L) {
            if (contentLengthCache.size > 128) contentLengthCache.clear()
            contentLengthCache[url] = CachedEntry(headLen, now)
            return headLen
        }
        if (headTimedOut || headCode == 404 || headCode == 410) {
            return 0L
        }

        // Fallback: 1-byte Range request for CDNs that omit Content-Length on HEAD or block HEAD
        val rangeLen = try {
            val builder = applyHeaders(
                Request.Builder().url(url).header("Range", "bytes=0-0"),
                url,
                referer,
                userAgent
            )
            probeHttpClient.newCall(builder.build()).execute().use { resp ->
                if (resp.isSuccessful || resp.code == 206) {
                    val contentRange = resp.header("Content-Range").orEmpty()
                    val totalFromRange = contentRange.substringAfter('/', "").trim().toLongOrNull()
                    totalFromRange ?: resp.header("Content-Length")?.toLongOrNull() ?: 0L
                } else {
                    0L
                }
            }
        } catch (_: Exception) {
            0L
        }
        if (rangeLen > 0L) {
            if (contentLengthCache.size > 128) contentLengthCache.clear()
            contentLengthCache[url] = CachedEntry(rangeLen, System.currentTimeMillis())
        }
        return rangeLen
    }

    private fun parseHlsBandwidthPair(line: String): Pair<Long, Long> {
        val avg = Regex("""(?:^|[,\s])AVERAGE-BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE)
            .find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
        val peak = Regex("""(?:^|[,\s])BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE)
            .find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
        return avg to peak
    }

    private fun effectiveHlsBandwidth(line: String): Long {
        val (avg, peak) = parseHlsBandwidthPair(line)
        return if (avg > 0L) avg else peak
    }

    private fun probeContentLengthsConcurrently(
        urls: List<String>,
        referer: String?,
        userAgent: String?
    ): List<Long> {
        if (urls.isEmpty()) return emptyList()
        if (urls.size == 1) {
            return listOf(runCatching { probeContentLength(urls.first(), referer, userAgent) }.getOrDefault(0L))
        }
        val executor = Executors.newFixedThreadPool(minOf(6, urls.size))
        return try {
            val futures = urls.map { targetUrl ->
                executor.submit(Callable {
                    runCatching { probeContentLength(targetUrl, referer, userAgent) }.getOrDefault(0L)
                })
            }
            futures.map { f -> runCatching { f.get() }.getOrDefault(0L) }
        } finally {
            executor.shutdownNow()
        }
    }

    private data class HlsSegEntry(
        val url: String,
        val durationSec: Double,
        val brStart: Long?,
        val brLen: Long?,
        val discSeq: Int = 0
    )

    private data class HlsMediaPlaylistMeasurement(
        val durationSec: Double,
        val totalBytes: Long,
        val bandwidthBps: Long,
        val height: Int,
        val audioKbps: Int,
        val isDrmProtected: Boolean,
        val isMeasuredSize: Boolean,
        val initSegUrl: String?,
        val initBrStart: Long?,
        val initBrLength: Long?,
        val keyMethod: String?,
        val keyUrl: String?,
        val keyIv: String?,
        val sampleSegment: HlsSegEntry?
    )

    private fun inspectHlsMediaPlaylist(
        playlistUrl: String,
        lines: List<String>,
        knownBandwidthBps: Long,
        audioOnly: Boolean,
        referer: String?,
        userAgent: String?
    ): HlsMediaPlaylistMeasurement {
        val cacheKey = "$audioOnly|${stripInternalFragments(playlistUrl)}"
        return runDeduplicated(inFlightHlsMeasurement, hlsMeasurementCache, cacheKey) {
            inspectHlsMediaPlaylistUncached(
                playlistUrl = playlistUrl,
                lines = lines,
                knownBandwidthBps = knownBandwidthBps,
                audioOnly = audioOnly,
                referer = referer,
                userAgent = userAgent
            )
        }
    }

    private fun inspectHlsMediaPlaylistUncached(
        playlistUrl: String,
        lines: List<String>,
        knownBandwidthBps: Long,
        audioOnly: Boolean,
        referer: String?,
        userAgent: String?
    ): HlsMediaPlaylistMeasurement {
        var height = inferHeightFromUrl(playlistUrl)
        var audioKbps = if (audioOnly) inferAudioBitrateFromUrl(playlistUrl) else 0
        var initSegUrl: String? = null
        var initBrStart: Long? = null
        var initBrLength: Long? = null
        var keyMethod: String? = null
        var keyUrl: String? = null
        var keyIv: String? = null
        var isDrm = false
        var pendingDur = 0.0
        var pendingByteRange: Pair<Long, Long>? = null
        var nextContiguousOffset = 0L
        var lastSegRawUrl = ""
        var totalDurationSec = 0.0
        var currentDiscSeq = 0
        val segmentEntries = mutableListOf<HlsSegEntry>()

        for (line in lines) {
            when {
                line.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE:") -> {
                    currentDiscSeq = line.removePrefix("#EXT-X-DISCONTINUITY-SEQUENCE:")
                        .trim().toIntOrNull() ?: currentDiscSeq
                }
                line == "#EXT-X-DISCONTINUITY" || line.startsWith("#EXT-X-DISCONTINUITY:") -> {
                    currentDiscSeq++
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    val m = Regex("METHOD=([^,]+)").find(line)?.groupValues?.getOrNull(1)?.uppercase()
                    keyMethod = m
                    if (m != null && m != "NONE" && m != "AES-128") {
                        isDrm = true
                    }
                    val u = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                    if (u != null) {
                        if (u.startsWith("skd://") || u.contains("widevine", true) || u.contains("playready", true)) {
                            isDrm = true
                        } else {
                            keyUrl = resolveUrl(playlistUrl, u)
                        }
                    }
                    keyIv = Regex("IV=0x([0-9a-fA-F]+)").find(line)?.groupValues?.getOrNull(1)
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val u = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                    if (u != null) {
                        initSegUrl = resolveUrl(playlistUrl, u)
                        if (height == 0) height = inferHeightFromUrl(initSegUrl)
                        val brAttr = Regex("""BYTERANGE="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                        val parsedInitBr = parseHlsByteRange(brAttr, 0L)
                        initBrStart = parsedInitBr?.first
                        initBrLength = parsedInitBr?.second
                    }
                }
                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    val spec = line.removePrefix("#EXT-X-BYTERANGE:").trim()
                    pendingByteRange = parseHlsByteRange(spec, nextContiguousOffset)
                }
                line.startsWith("#EXTINF:") -> {
                    pendingDur = line.removePrefix("#EXTINF:").substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                }
                !line.startsWith("#") -> {
                    val segResolved = resolveUrl(playlistUrl, line)
                    if (segResolved != lastSegRawUrl && pendingByteRange == null) {
                        nextContiguousOffset = 0L
                    }
                    lastSegRawUrl = segResolved
                    val br = pendingByteRange
                    if (br != null) {
                        nextContiguousOffset = br.first + br.second
                    }
                    segmentEntries.add(HlsSegEntry(segResolved, pendingDur, br?.first, br?.second, currentDiscSeq))
                    totalDurationSec += pendingDur
                    if (segmentEntries.size == 1) {
                        if (height == 0) height = inferHeightFromUrl(segResolved)
                        if (audioKbps == 0 && audioOnly) audioKbps = inferAudioBitrateFromUrl(segResolved)
                    }
                    pendingDur = 0.0
                    pendingByteRange = null
                }
            }
        }

        var bandwidthBps = knownBandwidthBps
        var estimatedTotalBytes = 0L
        var isMeasured = false
        val exactByteRangeSum = segmentEntries.sumOf { it.brLen ?: 0L }
        val isTsWithoutMap = initSegUrl == null && segmentEntries.firstOrNull()?.url
            ?.substringBefore('?')?.substringBefore('#')?.lowercase()?.endsWith(".ts") == true
        // MPEG-TS carries ~6% container/PES packet framing stripped when remuxed to MP4
        val containerFactor = if (isTsWithoutMap && !audioOnly) 0.94 else 1.0

        if (!isDrm && exactByteRangeSum > 0L) {
            val rawTotal = exactByteRangeSum + (initBrLength ?: 0L)
            estimatedTotalBytes = (rawTotal * containerFactor).toLong().coerceAtLeast(1L)
            isMeasured = true
            if (totalDurationSec > 0.1) {
                bandwidthBps = ((estimatedTotalBytes * 8.0) / totalDurationSec).toLong()
            }
        } else if (!isDrm && segmentEntries.isNotEmpty()) {
            val n = segmentEntries.size
            val sampleIndices = when {
                n >= 10 -> listOf(0.16, 0.50, 0.84)
                    .map { ((n - 1) * it).toInt().coerceIn(0, n - 1) }
                    .distinct()
                n >= 3 -> listOf(0, n / 2, n - 1).distinct()
                else -> segmentEntries.indices.toList()
            }
            val needsInitProbe = initBrLength == null && !initSegUrl.isNullOrBlank()
            val probeUrls = sampleIndices.map { segmentEntries[it].url } +
                if (needsInitProbe) listOf(initSegUrl!!) else emptyList()
            val probeResults = probeContentLengthsConcurrently(probeUrls, referer, userAgent)

            var sampledBytes = 0L
            var sampledDur = 0.0
            var sampledCount = 0
            sampleIndices.forEachIndexed { pos, segIdx ->
                val sLen = probeResults.getOrElse(pos) { 0L }
                if (sLen > 0L) {
                    sampledBytes += sLen
                    sampledDur += segmentEntries[segIdx].durationSec
                    sampledCount++
                }
            }
            val initBytes = when {
                initBrLength != null -> initBrLength
                needsInitProbe -> probeResults.getOrElse(sampleIndices.size) { 0L }
                else -> 0L
            }

            if (sampledBytes > 0L) {
                val rawSampledBps = if (sampledDur > 0.1) ((sampledBytes * 8.0) / sampledDur).toLong() else 0L
                val validSampledBps = if (rawSampledBps >= 8_000L) rawSampledBps else 0L
                val rawMediaBytes = if (totalDurationSec > 0.1 && validSampledBps > 0L) {
                    (validSampledBps * totalDurationSec) / 8.0
                } else {
                    (sampledBytes.toDouble() / sampledCount.coerceAtLeast(1)) * segmentEntries.size
                }
                estimatedTotalBytes = (rawMediaBytes * containerFactor).toLong() + initBytes
                isMeasured = estimatedTotalBytes > 0L
                bandwidthBps = if (totalDurationSec > 0.1 && estimatedTotalBytes > 0L) {
                    ((estimatedTotalBytes * 8.0) / totalDurationSec).toLong()
                } else if (validSampledBps > 0L) {
                    (validSampledBps * containerFactor).toLong()
                } else {
                    knownBandwidthBps
                }
            } else if (knownBandwidthBps > 0L && totalDurationSec > 0.1) {
                estimatedTotalBytes = ((knownBandwidthBps * totalDurationSec) / 8.0).toLong()
            }
        } else if (!isDrm && knownBandwidthBps > 0L && totalDurationSec > 0.1) {
            estimatedTotalBytes = ((knownBandwidthBps * totalDurationSec) / 8.0).toLong()
        }

        val dominantGroupSegs = segmentEntries.groupBy { it.discSeq }
            .maxByOrNull { (_, segs) -> segs.size }?.value ?: segmentEntries
        val probeTargetSeg = when {
            dominantGroupSegs.size >= 4 -> dominantGroupSegs[dominantGroupSegs.size / 2]
            else -> dominantGroupSegs.firstOrNull()
        }

        return HlsMediaPlaylistMeasurement(
            durationSec = totalDurationSec,
            totalBytes = estimatedTotalBytes,
            bandwidthBps = bandwidthBps,
            height = height,
            audioKbps = audioKbps,
            isDrmProtected = isDrm,
            isMeasuredSize = isMeasured,
            initSegUrl = initSegUrl,
            initBrStart = initBrStart,
            initBrLength = initBrLength,
            keyMethod = keyMethod,
            keyUrl = keyUrl,
            keyIv = keyIv,
            sampleSegment = probeTargetSeg
        )
    }

    private fun measureMasterHlsVariants(
        videoVariants: List<StreamQualityOption>,
        audioVariants: List<StreamQualityOption>,
        referer: String?,
        userAgent: String?
    ): Triple<List<StreamQualityOption>, List<StreamQualityOption>, Boolean> {
        data class TargetSpec(val cleanUrl: String, val rawUrl: String, val knownBw: Long, val isAudio: Boolean)

        val audioTargets = audioVariants.distinctBy { stripInternalFragments(it.targetUrl) }.take(4).map {
            TargetSpec(stripInternalFragments(it.targetUrl), it.targetUrl, it.bandwidthBps, isAudio = true)
        }
        val audioCleanSet = audioTargets.map { it.cleanUrl }.toSet()
        val videoTargets = videoVariants
            .filter { stripInternalFragments(it.targetUrl) !in audioCleanSet }
            .distinctBy { stripInternalFragments(it.targetUrl) }
            .take(8)
            .map {
                TargetSpec(stripInternalFragments(it.targetUrl), it.targetUrl, it.bandwidthBps, isAudio = false)
            }
        val allTargets = audioTargets + videoTargets
        if (allTargets.isEmpty()) return Triple(videoVariants, audioVariants, false)

        val measurements = HashMap<String, HlsMediaPlaylistMeasurement>()
        val executor = Executors.newFixedThreadPool(minOf(6, allTargets.size))
        try {
            val futures = allTargets.map { spec ->
                spec.cleanUrl to executor.submit(Callable {
                    runCatching {
                        val text = fetchTextForProbe(spec.rawUrl, referer, userAgent)
                        if (!text.trimStart().startsWith("#EXTM3U")) {
                            null
                        } else {
                            val childLines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
                            if (childLines.any { it.startsWith("#EXT-X-STREAM-INF") || it.startsWith("#EXT-X-MEDIA:") }) {
                                null
                            } else {
                                inspectHlsMediaPlaylist(
                                    playlistUrl = spec.rawUrl,
                                    lines = childLines,
                                    knownBandwidthBps = spec.knownBw,
                                    audioOnly = spec.isAudio,
                                    referer = referer,
                                    userAgent = userAgent
                                )
                            }
                        }
                    }.getOrNull()
                })
            }
            for ((key, future) in futures) {
                val m = runCatching { future.get() }.getOrNull()
                if (m != null) measurements[key] = m
            }
        } finally {
            executor.shutdownNow()
        }

        val anyDrm = measurements.values.any { it.isDrmProtected }
        val fallbackDurationSec = measurements.values.maxOfOrNull { it.durationSec } ?: 0.0

        val updatedAudio = audioVariants.map { opt ->
            val m = measurements[stripInternalFragments(opt.targetUrl)]
            val dur = m?.durationSec?.takeIf { it > 0.0 } ?: fallbackDurationSec
            val bytes = when {
                m != null && m.totalBytes > 0L -> m.totalBytes
                opt.contentLengthBytes > 0L -> opt.contentLengthBytes
                dur > 0.0 && opt.bandwidthBps > 0L -> ((opt.bandwidthBps * dur) / 8.0).toLong()
                else -> 0L
            }
            val bw = m?.bandwidthBps?.takeIf { it > 0L } ?: opt.bandwidthBps
            opt.copy(
                durationSec = if (dur > 0.0) dur else opt.durationSec,
                bandwidthBps = bw,
                contentLengthBytes = bytes,
                audioBitrateKbps = opt.audioBitrateKbps.takeIf { it > 0 } ?: (m?.audioKbps ?: 0),
                isMeasuredSize = m?.isMeasuredSize == true
            )
        }

        val audioBytesByCleanUrl = HashMap<String, Long>()
        updatedAudio.forEach { aud ->
            if (aud.contentLengthBytes > 0L) {
                audioBytesByCleanUrl[stripInternalFragments(aud.targetUrl)] = aud.contentLengthBytes
            }
        }

        val updatedVideo = videoVariants.map { opt ->
            val cleanUrl = stripInternalFragments(opt.targetUrl)
            val m = measurements[cleanUrl]
            val dur = m?.durationSec?.takeIf { it > 0.0 } ?: fallbackDurationSec
            val videoOnlyBytes = when {
                m != null && m.totalBytes > 0L -> m.totalBytes
                opt.contentLengthBytes > 0L -> opt.contentLengthBytes
                dur > 0.0 && opt.bandwidthBps > 0L -> ((opt.bandwidthBps * dur) / 8.0).toLong()
                else -> 0L
            }
            val pairedCleanUrl = opt.pairedAudioUrl?.let { stripInternalFragments(it) }?.takeIf { it != cleanUrl }
            val pairedAudioBytes = if (!opt.isMuxedVideoSource && pairedCleanUrl != null && videoOnlyBytes > 0L) {
                audioBytesByCleanUrl[pairedCleanUrl]
                    ?: if (opt.audioBitrateKbps > 0 && dur > 0.0) {
                        ((opt.audioBitrateKbps * 1000.0 * dur) / 8.0).toLong()
                    } else 0L
            } else 0L

            val combinedBytes = if (videoOnlyBytes > 0L) videoOnlyBytes + pairedAudioBytes else 0L
            val effectiveBw = when {
                m?.isMeasuredSize == true && combinedBytes > 0L && dur > 0.1 ->
                    ((combinedBytes * 8.0) / dur).toLong()
                m != null && m.bandwidthBps > 0L -> m.bandwidthBps
                else -> opt.bandwidthBps
            }
            opt.copy(
                durationSec = if (dur > 0.0) dur else opt.durationSec,
                bandwidthBps = effectiveBw,
                contentLengthBytes = combinedBytes,
                isMeasuredSize = m?.isMeasuredSize == true
            )
        }

        return Triple(updatedVideo, updatedAudio, anyDrm)
    }

    fun probeContentTypeInfo(
        url: String,
        referer: String? = null,
        userAgent: String? = null
    ): ProbedMediaType? {
        fun parseMime(rawCt: String?): ProbedMediaType? {
            val ct = rawCt?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            if (ct.isBlank()) return null
            return when {
                ct.contains("text/html") || ct.contains("application/xhtml") ->
                    ProbedMediaType(ct, "html", isAudio = false, isMedia = false, isHtml = true)
                ct.contains("mpegurl") ->
                    ProbedMediaType(ct, "m3u8", isAudio = isAudioUrlHint(url), isMedia = true, isHtml = false)
                ct.contains("dash+xml") ->
                    ProbedMediaType(ct, "mpd", isAudio = false, isMedia = true, isHtml = false)
                ct == "audio/mpeg" || ct == "audio/mp3" ->
                    ProbedMediaType(ct, "mp3", isAudio = true, isMedia = true, isHtml = false)
                ct == "audio/mp4" || ct == "audio/x-m4a" || ct == "audio/m4a" ->
                    ProbedMediaType(ct, "m4a", isAudio = true, isMedia = true, isHtml = false)
                ct == "audio/aac" || ct == "audio/x-aac" || ct == "audio/aacp" ->
                    ProbedMediaType(ct, "aac", isAudio = true, isMedia = true, isHtml = false)
                ct == "audio/ogg" || ct == "audio/opus" ->
                    ProbedMediaType(ct, "ogg", isAudio = true, isMedia = true, isHtml = false)
                ct == "audio/flac" || ct == "audio/x-flac" ->
                    ProbedMediaType(ct, "flac", isAudio = true, isMedia = true, isHtml = false)
                ct == "audio/wav" || ct == "audio/x-wav" ->
                    ProbedMediaType(ct, "wav", isAudio = true, isMedia = true, isHtml = false)
                ct == "audio/webm" ->
                    ProbedMediaType(ct, "webm", isAudio = true, isMedia = true, isHtml = false)
                ct.startsWith("audio/") ->
                    ProbedMediaType(ct, "mp3", isAudio = true, isMedia = true, isHtml = false)
                ct == "video/webm" ->
                    ProbedMediaType(ct, "webm", isAudio = false, isMedia = true, isHtml = false)
                ct.startsWith("video/") ->
                    ProbedMediaType(ct, "mp4", isAudio = false, isMedia = true, isHtml = false)
                ct.startsWith("image/") || ct.startsWith("font/") || ct.contains("javascript") ||
                    ct == "text/css" || ct.contains("application/json") || ct.startsWith("text/") ->
                    ProbedMediaType(ct, "other", isAudio = false, isMedia = false, isHtml = false)
                else -> null
            }
        }

        var headCode = 0
        var headTimedOut = false
        val headResult = try {
            val builder = applyHeaders(Request.Builder().url(url).head(), url, referer, userAgent)
            probeHttpClient.newCall(builder.build()).execute().use { resp ->
                headCode = resp.code
                if (resp.isSuccessful) parseMime(resp.header("Content-Type")) else null
            }
        } catch (_: java.io.InterruptedIOException) {
            headTimedOut = true
            null
        } catch (_: Exception) {
            null
        }
        if (headResult != null) return headResult
        if (headTimedOut || headCode == 404 || headCode == 410) return null

        return try {
            val builder = applyHeaders(
                Request.Builder().url(url).header("Range", "bytes=0-0"),
                url,
                referer,
                userAgent
            )
            probeHttpClient.newCall(builder.build()).execute().use { resp ->
                if (resp.isSuccessful || resp.code == 206) parseMime(resp.header("Content-Type")) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun inspectDetectedStream(
        streamUrl: String,
        referer: String? = null,
        userAgent: String? = null,
        cacheDir: File? = null,
        knownBandwidthBps: Long = 0L
    ): StreamInspectionResult {
        val cleanStreamUrl = stripInternalFragments(streamUrl)
        var format = detectFormatFromUrl(cleanStreamUrl)
        var audioOnly = isAudioFormat(format) || isAudioUrlHint(cleanStreamUrl)
        if (!hasExplicitMediaExtension(cleanStreamUrl)) {
            val probedType = probeContentTypeInfo(cleanStreamUrl, referer, userAgent)
            if (probedType != null) {
                if (!probedType.isMedia) {
                    return StreamInspectionResult.NotMedia
                }
                format = probedType.formatTag
                audioOnly = probedType.isAudio || audioOnly
            }
        }
        if (format in setOf("mp4", "mp3", "m4a", "aac", "ogg", "opus", "flac", "wav", "webm")) {
            val isVideoPlayback = cleanStreamUrl.contains("videoplayback", ignoreCase = true)
            val itag = if (isVideoPlayback) {
                Regex("""[?&]itag=(\d+)""").find(streamUrl)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            } else 0
            val ytSize = if (isVideoPlayback) {
                Regex("""[?&]clen=(\d+)""").find(streamUrl)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
            } else 0L
            val ytDur = if (isVideoPlayback) {
                Regex("""[?&]dur=([0-9]+(?:\.[0-9]+)?)""").find(streamUrl)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: 0.0
            } else 0.0

            val itagInfo = when (itag) {
                139 -> Triple(0, 48, "m4a")
                140 -> Triple(0, 128, "m4a")
                141 -> Triple(0, 256, "m4a")
                249 -> Triple(0, 50, "webm")
                250 -> Triple(0, 70, "webm")
                251 -> Triple(0, 160, "webm")
                18 -> Triple(360, 96, "mp4")
                22 -> Triple(720, 192, "mp4")
                160, 278, 394 -> Triple(144, 0, format)
                133, 242, 395 -> Triple(240, 0, format)
                134, 243, 396 -> Triple(360, 0, format)
                135, 244, 397 -> Triple(480, 0, format)
                136, 247, 298, 302, 398 -> Triple(720, 0, format)
                137, 248, 299, 303, 399 -> Triple(1080, 0, format)
                271, 308, 400 -> Triple(1440, 0, format)
                313, 315, 401 -> Triple(2160, 0, format)
                else -> null
            }

            if (itagInfo != null) {
                if (itagInfo.first == 0 && itagInfo.second > 0) {
                    audioOnly = true
                }
                format = itagInfo.third
            }

            val size = if (ytSize > 0L) ytSize else probeContentLength(streamUrl, referer, userAgent)
            var h = if (audioOnly) 0 else (itagInfo?.first?.takeIf { it > 0 } ?: inferHeightFromUrl(streamUrl))
            var bps = knownBandwidthBps
            var audioKbps = itagInfo?.second?.takeIf { it > 0 } ?: if (audioOnly) inferAudioBitrateFromUrl(streamUrl) else 0
            var durationSec = ytDur
            if (isVideoPlayback && bps == 0L && size > 0L && durationSec > 0.5) {
                bps = ((size * 8.0) / durationSec).toLong()
            }
            var probedAudioTracks: List<StreamQualityOption> = emptyList()
            if (!isVideoPlayback && (h == 0 || audioKbps == 0 || !audioOnly || durationSec == 0.0)) {
                val probed = probeDirectMediaMetadata(cleanStreamUrl, referer, userAgent, audioOnly)
                if (!audioOnly && h == 0) h = probed.height
                if (probed.totalBitrateBps > 0L) bps = probed.totalBitrateBps
                if (audioKbps == 0 && probed.audioKbps > 0) audioKbps = probed.audioKbps
                if (!audioOnly && !probed.hasAudioTrack && itagInfo == null) audioKbps = 0
                if (probed.durationSec > 0.0) durationSec = probed.durationSec
                probedAudioTracks = probed.audioTracks
            }
            if (audioOnly && audioKbps == 0 && bps > 0L) {
                audioKbps = normalizeAudioBitrateKbps((bps / 1000L).toInt())
            }
            val finalSize = if (size > 0L) size else if (bps > 0L && durationSec > 0.0) ((bps * durationSec) / 8.0).toLong() else 0L
            // Drop fMP4 init / single header chunks erroneously captured as standalone MP4 URLs
            if (!audioOnly && !isVideoPlayback && finalSize in 1L..49_152L && durationSec < 1.5) {
                return StreamInspectionResult.NotMedia
            }
            val label = when {
                audioOnly && audioKbps > 0 -> "$audioKbps kbps"
                audioOnly -> "Audio ${format.uppercase()}"
                h > 0 -> "${h}p"
                else -> format.uppercase()
            }
            return StreamInspectionResult.SingleStream(
                height = h,
                audioBitrateKbps = audioKbps,
                bandwidthBps = bps,
                sizeBytes = finalSize,
                durationSec = durationSec,
                label = label,
                formatTag = format,
                isAudioOnly = audioOnly,
                audioTracks = probedAudioTracks
            )
        }

        if (format == "mpd") {
            val xml = fetchTextForProbe(streamUrl, referer, userAgent)
            val inspected = inspectDashManifest(streamUrl, xml)
            return enrichDashInspectionFromNetwork(streamUrl, xml, inspected, referer, userAgent)
        }

        val body = fetchTextForProbe(streamUrl, referer, userAgent)
        if (!body.trimStart().startsWith("#EXTM3U")) {
            val size = probeContentLength(streamUrl, referer, userAgent)
            val h = inferHeightFromUrl(streamUrl)
            return StreamInspectionResult.SingleStream(
                height = h,
                audioBitrateKbps = if (audioOnly) inferAudioBitrateFromUrl(streamUrl) else 0,
                bandwidthBps = knownBandwidthBps,
                sizeBytes = size,
                label = if (h > 0) "${h}p" else "MP4",
                isMeasuredSize = size > 0L
            )
        }

        val lines = body.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") || it.startsWith("#EXT-X-MEDIA:") }) {
            val rawVideo = parseMasterHlsVariants(streamUrl, lines, preferAudio = false)
            val rawAudio = parseMasterHlsAudioVariants(streamUrl, lines)
            if (rawVideo.isNotEmpty() || rawAudio.isNotEmpty()) {
                val (measuredVideo, measuredAudio, childDrm) = measureMasterHlsVariants(
                    videoVariants = rawVideo,
                    audioVariants = rawAudio,
                    referer = referer,
                    userAgent = userAgent
                )
                return StreamInspectionResult.MasterVariants(
                    variants = measuredVideo,
                    audioVariants = measuredAudio,
                    isDrmProtected = childDrm
                )
            }
        }

        // Single HLS media playlist: inspect URL, full duration, byte-ranges/segment sizes, and video+audio metadata
        val measured = inspectHlsMediaPlaylist(
            playlistUrl = streamUrl,
            lines = lines,
            knownBandwidthBps = knownBandwidthBps,
            audioOnly = audioOnly,
            referer = referer,
            userAgent = userAgent
        )
        var height = measured.height
        var audioKbps = measured.audioKbps
        val probeTargetSeg = measured.sampleSegment

        if ((height == 0 || audioKbps == 0) && !measured.isDrmProtected && probeTargetSeg != null && cacheDir != null) {
            val probedMeta = probeHlsSegmentMetadata(
                initUrl = measured.initSegUrl,
                initBrStart = measured.initBrStart,
                initBrLen = measured.initBrLength,
                segUrl = probeTargetSeg.url,
                segBrStart = probeTargetSeg.brStart,
                segBrLen = probeTargetSeg.brLen,
                keyUrl = if (measured.keyMethod == "AES-128") measured.keyUrl else null,
                keyIv = measured.keyIv,
                referer = referer,
                userAgent = userAgent,
                cacheDir = cacheDir
            )
            if (height == 0 && probedMeta.first > 0) {
                height = probedMeta.first
            }
            if (audioKbps == 0 && probedMeta.second > 0) {
                audioKbps = probedMeta.second
            }
        }

        if (height == 0 && audioKbps == 0 && measured.bandwidthBps in 32_000L..420_000L) {
            audioKbps = normalizeAudioBitrateKbps((measured.bandwidthBps / 1000L).toInt())
        }

        val approxHeight = if (height > 0) height else estimateHeightFromBitrate(measured.bandwidthBps)
        val label = when {
            height > 0 -> "${height}p"
            approxHeight > 0 -> "~${approxHeight}p"
            audioKbps > 0 -> "$audioKbps kbps"
            measured.bandwidthBps >= 1000L -> "${measured.bandwidthBps / 1000} kbps"
            else -> "M3U8"
        }

        return StreamInspectionResult.SingleStream(
            height = height.takeIf { it > 0 } ?: approxHeight,
            audioBitrateKbps = audioKbps,
            bandwidthBps = measured.bandwidthBps,
            sizeBytes = measured.totalBytes,
            durationSec = measured.durationSec,
            label = label,
            isDrmProtected = measured.isDrmProtected,
            isMeasuredSize = measured.isMeasuredSize
        )
    }

    private data class DirectMediaMeta(
        val height: Int,
        val totalBitrateBps: Long,
        val audioKbps: Int,
        val durationSec: Double,
        val hasAudioTrack: Boolean,
        val audioTracks: List<StreamQualityOption> = emptyList()
    )

    private fun probeDirectMediaMetadata(
        url: String,
        referer: String?,
        userAgent: String?,
        audioOnly: Boolean
    ): DirectMediaMeta {
        val cleanUrl = stripInternalFragments(url)
        val headers = HashMap<String, String>()
        headers["User-Agent"] = userAgent ?: DEFAULT_USER_AGENT
        if (!referer.isNullOrBlank()) headers["Referer"] = referer
        safeCookieFor(cleanUrl)?.let { headers["Cookie"] = it }

        var height = 0
        var totalBitrate = 0L
        var audioKbps = 0
        var durationSec = 0.0
        var hasAudioTrack = audioOnly

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(cleanUrl, headers)
            if (!audioOnly) {
                height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val hasAudioStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
                if (hasAudioStr.equals("yes", ignoreCase = true)) {
                    hasAudioTrack = true
                }
            }
            totalBitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (durationMs > 0L) {
                durationSec = durationMs / 1000.0
            }
            if (audioOnly && totalBitrate > 0L) {
                audioKbps = normalizeAudioBitrateKbps((totalBitrate / 1000L).toInt())
            }
        } catch (_: Throwable) {
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {
            }
        }

        val discoveredAudioTracks = mutableListOf<StreamQualityOption>()
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(cleanUrl, headers)
            var audioSeq = 0
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && height == 0 && fmt.containsKey(MediaFormat.KEY_HEIGHT)) {
                    height = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                } else if (mime.startsWith("audio/")) {
                    hasAudioTrack = true
                    audioSeq++
                    val trackKbps = if (fmt.containsKey(MediaFormat.KEY_BIT_RATE)) {
                        normalizeAudioBitrateKbps(fmt.getInteger(MediaFormat.KEY_BIT_RATE) / 1000)
                    } else 0
                    if (audioKbps == 0 && trackKbps > 0) {
                        audioKbps = trackKbps
                    }
                    val rawLang = if (fmt.containsKey(MediaFormat.KEY_LANGUAGE)) {
                        fmt.getString(MediaFormat.KEY_LANGUAGE).orEmpty()
                    } else ""
                    val code = normalizeLanguageCode(rawLang, rawLang)
                    val tag = formatAudioLanguageTag(rawLang, null)
                        .ifBlank { if (code.isNotBlank()) code.uppercase() else "Track $audioSeq" }
                    val label = if (trackKbps > 0) "$tag • $trackKbps kbps" else tag
                    discoveredAudioTracks.add(
                        StreamQualityOption(
                            height = 0,
                            titleLabel = label,
                            bandwidthBps = trackKbps * 1000L,
                            targetUrl = appendAudioTrackFragment(cleanUrl, i),
                            formatTag = if (trackKbps > 0) "${trackKbps}k • mp3" else "mp3",
                            audioBitrateKbps = trackKbps,
                            durationSec = durationSec,
                            audioLanguageLabel = tag,
                            languageCode = code,
                            isRecommended = audioSeq == 1,
                            isMuxedVideoSource = true
                        )
                    )
                }
            }
        } catch (_: Throwable) {
        } finally {
            try {
                extractor.release()
            } catch (_: Throwable) {
            }
        }

        if (!audioOnly && hasAudioTrack && audioKbps == 0) {
            audioKbps = 128
        }
        val finalTracks = if (discoveredAudioTracks.size >= 2) {
            deduplicateAudioTracksByLanguage(discoveredAudioTracks)
        } else {
            emptyList()
        }
        return DirectMediaMeta(height, totalBitrate, audioKbps, durationSec, hasAudioTrack, finalTracks)
    }

    private fun probeHlsSegmentMetadata(
        initUrl: String?,
        initBrStart: Long? = null,
        initBrLen: Long? = null,
        segUrl: String,
        segBrStart: Long? = null,
        segBrLen: Long? = null,
        keyUrl: String?,
        keyIv: String?,
        referer: String?,
        userAgent: String?,
        cacheDir: File
    ): Pair<Int, Int> {
        val tempFile = File(cacheDir, "probe_${System.nanoTime()}.bin")
        val extractor = MediaExtractor()
        return try {
            FileOutputStream(tempFile).use { out ->
                if (!initUrl.isNullOrBlank()) {
                    out.write(fetchBytesRange(initUrl, initBrStart, initBrLen, referer, userAgent))
                }
                if (!keyUrl.isNullOrBlank()) {
                    val key = fetchBytes(keyUrl, referer, userAgent)
                    val enc = fetchBytesRange(segUrl, segBrStart, segBrLen, referer, userAgent)
                    out.write(decryptAes128(enc, key, keyIv, 0))
                } else if (segBrStart != null && segBrLen != null && segBrLen > 0L) {
                    val cappedLen = minOf(segBrLen, 524_288L)
                    out.write(fetchBytesRange(segUrl, segBrStart, cappedLen, referer, userAgent))
                } else {
                    val builder = applyHeaders(
                        Request.Builder().url(segUrl).header("Range", "bytes=0-524287"),
                        segUrl,
                        referer,
                        userAgent
                    )
                    client.newCall(builder.build()).execute().use { resp ->
                        if (resp.isSuccessful || resp.code == 206) {
                            resp.body?.byteStream()?.use { input ->
                                val buf = ByteArray(16 * 1024)
                                var written = 0
                                while (written < 524288) {
                                    val r = input.read(buf)
                                    if (r <= 0) break
                                    out.write(buf, 0, r)
                                    written += r
                                }
                            }
                        }
                    }
                }
            }
            if (tempFile.length() < 1024L) return 0 to 0
            extractor.setDataSource(tempFile.absolutePath)
            var videoHeight = 0
            var audioKbps = 0
            var audioTrackIdx = -1

            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && videoHeight == 0 && fmt.containsKey(MediaFormat.KEY_HEIGHT)) {
                    videoHeight = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                }
                if (mime.startsWith("audio/") && audioTrackIdx < 0) {
                    audioTrackIdx = i
                    if (fmt.containsKey(MediaFormat.KEY_BIT_RATE)) {
                        val rawKbps = fmt.getInteger(MediaFormat.KEY_BIT_RATE) / 1000
                        if (rawKbps > 0) {
                            audioKbps = normalizeAudioBitrateKbps(rawKbps)
                        }
                    }
                }
            }

            // Android TSExtractor often omits KEY_BIT_RATE on AAC tracks; compute true kbps from frames
            if (audioKbps == 0 && audioTrackIdx >= 0) {
                try {
                    extractor.selectTrack(audioTrackIdx)
                    val sampleBuf = ByteBuffer.allocate(64 * 1024)
                    var totalBytes = 0L
                    var minPts = Long.MAX_VALUE
                    var maxPts = Long.MIN_VALUE
                    var frames = 0
                    while (frames < 500) {
                        val size = extractor.readSampleData(sampleBuf, 0)
                        if (size < 0) break
                        val pts = extractor.sampleTime
                        if (pts >= 0L) {
                            if (pts < minPts) minPts = pts
                            if (pts > maxPts) maxPts = pts
                        }
                        totalBytes += size
                        frames++
                        if (!extractor.advance()) break
                    }
                    val durationUs = maxPts - minPts
                    if (durationUs > 40_000L && totalBytes > 0L) {
                        val computedKbps = ((totalBytes * 8_000_000L) / durationUs / 1000L).toInt()
                        if (computedKbps in 24..640) {
                            audioKbps = normalizeAudioBitrateKbps(computedKbps)
                        }
                    }
                } catch (_: Throwable) {
                }
            }

            videoHeight to audioKbps
        } catch (_: Throwable) {
            0 to 0
        } finally {
            try {
                extractor.release()
            } catch (_: Throwable) {
            }
            tempFile.delete()
        }
    }

    private data class HlsAudioGroupEntry(
        val groupId: String,
        val name: String,
        val language: String,
        val languageCode: String,
        val languageLabel: String,
        val url: String,
        val hasOwnUri: Boolean,
        val kbps: Int,
        val bandwidth: Long,
        val isDefault: Boolean,
        val autoSelect: Boolean
    )

    private fun extractHlsAttr(line: String, attrName: String): String {
        val m = Regex("""(?:^|[,\s])$attrName=(?:"([^"]*)"|([^,\s]+))""", RegexOption.IGNORE_CASE).find(line)
        return m?.groupValues?.getOrNull(1)?.ifEmpty { m.groupValues.getOrNull(2).orEmpty() }
            ?: m?.groupValues?.getOrNull(2).orEmpty()
    }

    private fun extractHlsAudioEntries(
        streamUrl: String,
        lines: List<String>
    ): List<HlsAudioGroupEntry> {
        val entries = mutableListOf<HlsAudioGroupEntry>()
        for (line in lines) {
            if (line.startsWith("#EXT-X-MEDIA:") && line.contains("TYPE=AUDIO", ignoreCase = true)) {
                val uri = extractHlsAttr(line, "URI").takeIf { it.isNotBlank() }
                val hasOwnUri = uri != null
                val resolved = uri?.let { resolveUrl(streamUrl, it) }.orEmpty()
                val groupId = extractHlsAttr(line, "GROUP-ID")
                val name = extractHlsAttr(line, "NAME")
                val lang = extractHlsAttr(line, "LANGUAGE")
                val characteristics = extractHlsAttr(line, "CHARACTERISTICS")
                val bw = effectiveHlsBandwidth(line)
                val isDefault = Regex("""DEFAULT=YES""", RegexOption.IGNORE_CASE).containsMatchIn(line)
                val autoSelect = Regex("""AUTOSELECT=YES""", RegexOption.IGNORE_CASE).containsMatchIn(line)
                val urlKbps = if (resolved.isNotBlank()) inferAudioBitrateFromUrl(resolved) else 0
                val nameKbps = Regex("""(\d{2,3})\s*k""", RegexOption.IGNORE_CASE).find(name)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                val kbps = when {
                    urlKbps > 0 -> urlKbps
                    nameKbps > 0 -> nameKbps
                    bw > 0L -> normalizeAudioBitrateKbps((bw / 1000L).toInt())
                    else -> 0
                }
                val (inferredCode, inferredLabel) = if (resolved.isNotBlank()) inferAudioLanguageFromUrl(resolved) else ("" to "")
                val groupInferred = if (lang.isBlank() && name.isBlank()) inferLanguageFromFreeText(groupId) else null
                val normCode = normalizeLanguageCode(lang, name).ifBlank { inferredCode }.ifBlank { groupInferred?.first.orEmpty() }
                val roleHint = if (characteristics.contains("describes-video", ignoreCase = true)) "description" else null
                val langLabel = formatAudioLanguageTag(lang.ifBlank { normCode }, name, roleHint)
                    .ifBlank { inferredLabel }
                    .ifBlank { groupInferred?.second.orEmpty() }
                entries.add(
                    HlsAudioGroupEntry(
                        groupId = groupId,
                        name = name,
                        language = lang,
                        languageCode = normCode,
                        languageLabel = langLabel,
                        url = resolved,
                        hasOwnUri = hasOwnUri,
                        kbps = kbps,
                        bandwidth = bw,
                        isDefault = isDefault,
                        autoSelect = autoSelect
                    )
                )
            }
        }
        return entries
    }

    private fun matchAudioEntryForGroup(
        audioEntries: List<HlsAudioGroupEntry>,
        groupId: String?
    ): HlsAudioGroupEntry? {
        if (audioEntries.isEmpty()) return null
        val groupMatches = if (!groupId.isNullOrBlank()) {
            audioEntries.filter { it.groupId == groupId }.ifEmpty { audioEntries }
        } else {
            audioEntries
        }
        return groupMatches.sortedWith(
            compareByDescending<HlsAudioGroupEntry> { it.isDefault }
                .thenByDescending { it.autoSelect }
                .thenByDescending { it.kbps }
                .thenByDescending { it.bandwidth }
        ).firstOrNull()
    }

    private fun parseMasterHlsAudioVariants(
        streamUrl: String,
        lines: List<String>
    ): List<StreamQualityOption> {
        val raw = mutableListOf<StreamQualityOption>()
        val entries = extractHlsAudioEntries(streamUrl, lines)
        // Map AUDIO groupId -> best #EXT-X-STREAM-INF URL for muxed HLS audio variants lacking URI=
        val groupToBestVideoUrl = mutableMapOf<String, Pair<Long, String>>()
        run {
            var idx = 0
            while (idx < lines.size) {
                val line = lines[idx]
                if (line.startsWith("#EXT-X-STREAM-INF")) {
                    val audioGroupId = Regex("""AUDIO="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                    val bw = effectiveHlsBandwidth(line)
                    val nextUrl = lines.drop(idx + 1).firstOrNull { !it.startsWith("#") }
                    if (!audioGroupId.isNullOrBlank() && nextUrl != null) {
                        val resolved = resolveUrl(streamUrl, nextUrl)
                        val existing = groupToBestVideoUrl[audioGroupId]
                        if (existing == null || bw > existing.first) {
                            groupToBestVideoUrl[audioGroupId] = bw to resolved
                        }
                    }
                }
                idx++
            }
        }

        entries.forEach { entry ->
            val targetUrl = if (entry.hasOwnUri && entry.url.isNotBlank()) {
                entry.url
            } else {
                groupToBestVideoUrl[entry.groupId]?.second.orEmpty()
            }
            if (targetUrl.isBlank()) return@forEach
            val isMuxed = !entry.hasOwnUri
            val label = when {
                entry.languageLabel.isNotBlank() && entry.kbps > 0 -> "${entry.languageLabel} • ${entry.kbps} kbps"
                entry.languageLabel.isNotBlank() -> entry.languageLabel
                entry.kbps > 0 -> "${entry.kbps} kbps"
                else -> "Audio"
            }
            raw.add(
                StreamQualityOption(
                    height = 0,
                    titleLabel = label,
                    bandwidthBps = if (entry.bandwidth > 0L) entry.bandwidth else entry.kbps * 1000L,
                    targetUrl = targetUrl,
                    formatTag = if (entry.kbps > 0) "${entry.kbps}k • mp3" else "mp3",
                    audioBitrateKbps = entry.kbps,
                    audioLanguageLabel = entry.languageLabel,
                    languageCode = entry.languageCode,
                    isRecommended = entry.isDefault,
                    isMuxedVideoSource = isMuxed
                )
            )
        }

        // Also check audio-only #EXT-X-STREAM-INF lines (no RESOLUTION or audio-only CODECS)
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                val hasResolution = line.contains("RESOLUTION=", ignoreCase = true)
                val codecs = Regex("""CODECS="([^"]+)"""").find(line)?.groupValues?.getOrNull(1).orEmpty().lowercase()
                val looksAudioOnly = !hasResolution && (codecs.isEmpty() || (!codecs.contains("avc") && !codecs.contains("hvc") && !codecs.contains("hev") && !codecs.contains("vp9") && !codecs.contains("av01")))
                if (looksAudioOnly) {
                    val bw = effectiveHlsBandwidth(line)
                    val nextUrl = lines.drop(i + 1).firstOrNull { !it.startsWith("#") }
                    if (nextUrl != null) {
                        val resolved = resolveUrl(streamUrl, nextUrl)
                        val kbps = inferAudioBitrateFromUrl(resolved).takeIf { it > 0 }
                            ?: if (bw in 32_000L..420_000L) normalizeAudioBitrateKbps((bw / 1000L).toInt()) else 0
                        val (inferredCode, inferredLabel) = inferAudioLanguageFromUrl(resolved)
                        if (kbps > 0 || inferredLabel.isNotBlank()) {
                            val label = when {
                                inferredLabel.isNotBlank() && kbps > 0 -> "$inferredLabel • $kbps kbps"
                                inferredLabel.isNotBlank() -> inferredLabel
                                else -> "$kbps kbps"
                            }
                            raw.add(
                                StreamQualityOption(
                                    height = 0,
                                    titleLabel = label,
                                    bandwidthBps = bw,
                                    targetUrl = resolved,
                                    formatTag = if (kbps > 0) "${kbps}k • mp3" else "mp3",
                                    audioBitrateKbps = kbps,
                                    audioLanguageLabel = inferredLabel,
                                    languageCode = inferredCode
                                )
                            )
                        }
                    }
                }
            }
            i++
        }

        val filtered = filterAndSortAudioOptions(raw)
        return filtered.mapIndexed { idx, opt -> opt.copy(isRecommended = opt.isRecommended || idx == 0) }
    }

    private fun filterAndSortAudioOptions(options: List<StreamQualityOption>): List<StreamQualityOption> {
        if (options.isEmpty()) return emptyList()
        val deduped = options
            .groupBy { opt ->
                val langKey = opt.audioLanguageLabel.lowercase().ifBlank { opt.languageCode.lowercase() }
                if (langKey.isNotBlank()) "${opt.targetUrl}#$langKey" else opt.targetUrl
            }
            .values
            .map { grp -> grp.maxByOrNull { it.audioBitrateKbps.toLong().coerceAtLeast(it.bandwidthBps) }!! }
        val pool = deduped
            .groupBy { opt ->
                opt.audioLanguageLabel.lowercase().ifBlank { opt.languageCode.ifBlank { "__default__" } }
            }
            .values
            .flatMap { langGroup ->
                val highEnough = langGroup.filter { it.audioBitrateKbps >= 128 }
                highEnough.ifEmpty { langGroup }
            }
        return pool.sortedWith(
            compareByDescending<StreamQualityOption> { it.isRecommended }
                .thenByDescending { it.audioBitrateKbps }
                .thenByDescending { it.bandwidthBps }
                .thenBy { it.audioLanguageLabel }
        )
    }

    private fun parseMasterHlsVariants(
        streamUrl: String,
        lines: List<String>,
        preferAudio: Boolean
    ): List<StreamQualityOption> {
        if (preferAudio) {
            val audioOpts = parseMasterHlsAudioVariants(streamUrl, lines)
            if (audioOpts.isNotEmpty()) return audioOpts
        }
        val audioEntries = extractHlsAudioEntries(streamUrl, lines)
        val rawOptions = mutableListOf<StreamQualityOption>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                val bw = effectiveHlsBandwidth(line)
                val res = Regex("RESOLUTION=([0-9]+x[0-9]+)").find(line)?.groupValues?.getOrNull(1)
                val audioGroupId = Regex("""AUDIO="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                val matchedAudio = matchAudioEntryForGroup(audioEntries, audioGroupId)
                val height = res?.substringAfter('x')?.toIntOrNull()
                    ?: Regex("""NAME="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                        ?.let { Regex("(\\d{3,4})").find(it)?.groupValues?.getOrNull(1)?.toIntOrNull() }
                    ?: 0
                val nextUrl = lines.drop(i + 1).firstOrNull { !it.startsWith("#") }
                if (nextUrl != null) {
                    val resolved = resolveUrl(streamUrl, nextUrl)
                    val (urlLangCode, urlLangLabel) = inferAudioLanguageFromUrl(resolved)
                    val effectiveLangLabel = matchedAudio?.languageLabel?.takeIf { it.isNotBlank() } ?: urlLangLabel
                    val effectiveLangCode = matchedAudio?.languageCode?.takeIf { it.isNotBlank() } ?: urlLangCode
                    val h = if (height > 0) height else inferHeightFromUrl(resolved)
                    val estH = if (h > 0) h else estimateHeightFromBitrate(bw)
                    val label = when {
                        preferAudio && h == 0 -> if (bw > 0) "${normalizeAudioBitrateKbps((bw / 1000).toInt())} kbps" else "Audio"
                        h > 0 -> "${h}p"
                        estH > 0 -> "~${estH}p"
                        bw > 0 -> "${bw / 1000} kbps"
                        else -> "Auto"
                    }
                    rawOptions.add(
                        StreamQualityOption(
                            height = h.takeIf { it > 0 } ?: estH,
                            titleLabel = label,
                            bandwidthBps = bw,
                            targetUrl = resolved,
                            formatTag = if (h > 0) "${h}p • m3u8" else "m3u8",
                            audioBitrateKbps = matchedAudio?.kbps ?: 0,
                            pairedAudioUrl = matchedAudio?.url?.takeIf { it.isNotBlank() && matchedAudio.hasOwnUri },
                            audioLanguageLabel = effectiveLangLabel,
                            languageCode = effectiveLangCode,
                            isMuxedVideoSource = matchedAudio != null && !matchedAudio.hasOwnUri
                        )
                    )
                }
            }
            i++
        }

        val deduped = rawOptions
            .groupBy { opt ->
                Triple(opt.titleLabel, opt.languageCode.lowercase(), opt.audioLanguageLabel.lowercase())
            }
            .values
            .map { group -> group.maxByOrNull { it.bandwidthBps }!! }
            .sortedWith(compareByDescending<StreamQualityOption> { it.height }.thenByDescending { it.bandwidthBps })

        return deduped.mapIndexed { idx, opt -> opt.copy(isRecommended = idx == 0) }
    }

    fun probeAvailableQualities(
        streamUrl: String,
        referer: String? = null,
        userAgent: String? = null,
        preferAudio: Boolean = false
    ): List<StreamQualityOption> {
        val cleanUrl = stripInternalFragments(streamUrl)
        val format = detectFormatFromUrl(cleanUrl)
        if (format in setOf("mp4", "mp3", "m4a", "aac", "ogg", "webm")) {
            val size = probeContentLength(cleanUrl, referer, userAgent)
            val inferredHeight = if (preferAudio || isAudioFormat(format)) 0 else inferHeightFromUrl(cleanUrl)
            var audioKbps = if (preferAudio || isAudioFormat(format)) inferAudioBitrateFromUrl(cleanUrl) else 0
            var bps = 0L
            if (preferAudio || isAudioFormat(format) || inferredHeight == 0) {
                val meta = probeDirectMediaMetadata(streamUrl, referer, userAgent, preferAudio || isAudioFormat(format))
                if (audioKbps == 0 && meta.audioKbps > 0) audioKbps = meta.audioKbps
                if (meta.totalBitrateBps > 0L) bps = meta.totalBitrateBps
            }
            val label = when {
                (preferAudio || isAudioFormat(format)) && audioKbps > 0 -> "$audioKbps kbps"
                preferAudio || isAudioFormat(format) -> "Original Audio (${format.uppercase()})"
                inferredHeight > 0 -> "${inferredHeight}p"
                else -> "Original (${format.uppercase()})"
            }
            return listOf(
                StreamQualityOption(
                    height = inferredHeight,
                    titleLabel = label,
                    bandwidthBps = bps,
                    targetUrl = streamUrl,
                    formatTag = when {
                        preferAudio && audioKbps > 0 -> "${audioKbps}k • mp3"
                        inferredHeight > 0 -> "${inferredHeight}p • $format"
                        else -> format
                    },
                    audioBitrateKbps = audioKbps,
                    contentLengthBytes = size,
                    isRecommended = true
                )
            )
        }

        if (format == "mpd") {
            val xml = fetchTextForProbe(streamUrl, referer, userAgent)
            val inspected = inspectDashManifest(streamUrl, xml)
            val enriched = enrichDashInspectionFromNetwork(streamUrl, xml, inspected, referer, userAgent)
            return when (enriched) {
                is StreamInspectionResult.MasterVariants ->
                    if (preferAudio) enriched.audioVariants.ifEmpty { probeDashQualities(streamUrl, xml, preferAudio = true) }
                    else enriched.variants.ifEmpty { probeDashQualities(streamUrl, xml, preferAudio = false) }
                is StreamInspectionResult.SingleStream ->
                    if (preferAudio) probeDashQualities(streamUrl, xml, preferAudio = true)
                    else listOf(
                        StreamQualityOption(
                            height = enriched.height,
                            titleLabel = enriched.label,
                            bandwidthBps = enriched.bandwidthBps,
                            targetUrl = streamUrl,
                            formatTag = "mpd",
                            audioBitrateKbps = enriched.audioBitrateKbps,
                            contentLengthBytes = enriched.sizeBytes,
                            durationSec = enriched.durationSec,
                            isRecommended = true,
                            isMeasuredSize = enriched.isMeasuredSize
                        )
                    )
                StreamInspectionResult.NotMedia -> emptyList()
            }
        }

        val body = fetchTextForProbe(streamUrl, referer, userAgent)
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
                    isRecommended = true,
                    isMeasuredSize = size > 0L
                )
            )
        }

        val lines = body.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") || it.startsWith("#EXT-X-MEDIA:") }) {
            val deduped = parseMasterHlsVariants(streamUrl, lines, preferAudio)
            if (deduped.isNotEmpty()) {
                return if (preferAudio) {
                    val (_, measuredAudio, _) = measureMasterHlsVariants(
                        videoVariants = emptyList(),
                        audioVariants = deduped,
                        referer = referer,
                        userAgent = userAgent
                    )
                    measuredAudio
                } else {
                    val rawAudio = parseMasterHlsAudioVariants(streamUrl, lines)
                    val (measuredVideo, _, _) = measureMasterHlsVariants(
                        videoVariants = deduped,
                        audioVariants = rawAudio,
                        referer = referer,
                        userAgent = userAgent
                    )
                    measuredVideo
                }
            }
        }

        val singleMeasured = inspectHlsMediaPlaylist(
            playlistUrl = streamUrl,
            lines = lines,
            knownBandwidthBps = 0L,
            audioOnly = preferAudio,
            referer = referer,
            userAgent = userAgent
        )
        val inferred = singleMeasured.height.takeIf { it > 0 } ?: inferHeightFromUrl(streamUrl)
        val audioKbps = if (preferAudio) {
            singleMeasured.audioKbps.takeIf { it > 0 } ?: inferAudioBitrateFromUrl(streamUrl)
        } else 0
        return listOf(
            StreamQualityOption(
                height = inferred,
                titleLabel = when {
                    preferAudio && audioKbps > 0 -> "$audioKbps kbps"
                    preferAudio -> "Audio"
                    inferred > 0 -> "${inferred}p"
                    else -> "Auto"
                },
                bandwidthBps = singleMeasured.bandwidthBps,
                targetUrl = streamUrl,
                formatTag = when {
                    preferAudio && audioKbps > 0 -> "${audioKbps}k • mp3"
                    inferred > 0 -> "${inferred}p • m3u8"
                    else -> "m3u8"
                },
                audioBitrateKbps = audioKbps,
                contentLengthBytes = singleMeasured.totalBytes,
                durationSec = singleMeasured.durationSec,
                isRecommended = true,
                isMeasuredSize = singleMeasured.isMeasuredSize
            )
        )
    }

    fun probeAvailableAudioTracks(
        streamUrl: String,
        referer: String? = null,
        userAgent: String? = null
    ): List<StreamQualityOption> {
        val cleanUrl = stripInternalFragments(streamUrl)
        val format = detectFormatFromUrl(cleanUrl)
        if (format in setOf("mp4", "webm", "m4a")) {
            return probeDirectMediaMetadata(cleanUrl, referer, userAgent, audioOnly = false).audioTracks
        }
        if (format != "m3u8" && format != "mpd") return emptyList()
        val raw = probeAvailableQualities(cleanUrl, referer, userAgent, preferAudio = true)
            .filter { it.audioBitrateKbps > 0 || it.audioLanguageLabel.isNotBlank() || it.languageCode.isNotBlank() }
        return deduplicateAudioTracksByLanguage(raw)
    }

    private fun isDashAudioTrack(mime: String, contentType: String, codecs: String, height: Int): Boolean {
        if (mime.startsWith("image/") || mime.startsWith("text/") || mime.startsWith("application/")) return false
        if (contentType in setOf("image", "text", "subtitles", "captions", "metadata")) return false
        if (mime.startsWith("audio") || contentType.equals("audio", ignoreCase = true)) return true
        if (mime.startsWith("video") || contentType.equals("video", ignoreCase = true) || height > 0) return false
        val c = codecs.lowercase()
        return c.contains("mp4a") || c.contains("ec-3") || c.contains("ac-3") || c.contains("ac-4") ||
            c.contains("opus") || c.contains("vorbis") || c.contains("flac") || c.contains("mp3")
    }

    private fun isDashVideoTrack(mime: String, contentType: String, codecs: String, height: Int, width: Int): Boolean {
        if (mime.startsWith("image/") || mime.startsWith("text/") || mime.startsWith("application/")) return false
        if (contentType in setOf("image", "text", "subtitles", "captions", "metadata")) return false
        if (mime.startsWith("video") || contentType.equals("video", ignoreCase = true) || height > 0 || width > 0) return true
        val c = codecs.lowercase()
        return c.contains("avc") || c.contains("hvc") || c.contains("hev") || c.contains("vp9") ||
            c.contains("vp09") || c.contains("vp8") || c.contains("av01") || c.contains("mp4v")
    }

    private fun isMuxerFriendlyAudioCodec(codecs: String): Boolean {
        val c = codecs.lowercase()
        if (c.isBlank()) return true
        return c.contains("mp4a") || c.contains("aac") || c.contains("mp3")
    }

    private fun getXmlAttr(parser: XmlPullParser, vararg names: String): String? {
        for (target in names) {
            val direct = parser.getAttributeValue(null, target)
            if (!direct.isNullOrBlank()) return direct
        }
        for (i in 0 until parser.attributeCount) {
            val attrName = parser.getAttributeName(i).orEmpty()
            val local = attrName.substringAfter(':')
            if (names.any { it.equals(attrName, ignoreCase = true) || it.equals(local, ignoreCase = true) }) {
                val value = parser.getAttributeValue(i)
                if (!value.isNullOrBlank()) return value
            }
        }
        return null
    }

    private data class DashProbeSummary(
        val options: List<StreamQualityOption>,
        val hasRealTracks: Boolean,
        val hasDrmProtection: Boolean,
        val durationSec: Double
    )

    fun inspectDashManifest(mpdUrl: String, xmlContent: String): StreamInspectionResult {
        val vidSummary = probeDashQualitiesInternal(mpdUrl, xmlContent, preferAudio = false)
        val audSummary = probeDashQualitiesInternal(mpdUrl, xmlContent, preferAudio = true)
        val videoVariants = if (vidSummary.hasRealTracks) vidSummary.options else emptyList()
        val audioVariants = if (audSummary.hasRealTracks) {
            audSummary.options.filter { it.audioBitrateKbps > 0 || it.audioLanguageLabel.isNotBlank() || it.titleLabel == "Audio" }
        } else {
            emptyList()
        }
        val anyDrm = vidSummary.hasDrmProtection || audSummary.hasDrmProtection
        if (videoVariants.isEmpty() && audioVariants.isEmpty() && anyDrm) {
            return StreamInspectionResult.SingleStream(
                height = 0,
                audioBitrateKbps = 0,
                bandwidthBps = 0L,
                sizeBytes = 0L,
                durationSec = maxOf(vidSummary.durationSec, audSummary.durationSec),
                label = "DRM",
                formatTag = "mpd",
                isDrmProtected = true
            )
        }
        return if (videoVariants.size > 1 || audioVariants.isNotEmpty()) {
            StreamInspectionResult.MasterVariants(
                variants = videoVariants.ifEmpty { vidSummary.options },
                audioVariants = audioVariants,
                isDrmProtected = false
            )
        } else {
            val first = (videoVariants.ifEmpty { vidSummary.options }).firstOrNull()
            StreamInspectionResult.SingleStream(
                height = first?.height ?: 0,
                audioBitrateKbps = audioVariants.firstOrNull()?.audioBitrateKbps ?: 0,
                bandwidthBps = first?.bandwidthBps ?: 0L,
                sizeBytes = first?.contentLengthBytes ?: 0L,
                durationSec = first?.durationSec ?: maxOf(vidSummary.durationSec, audSummary.durationSec),
                label = first?.titleLabel ?: "MPD",
                formatTag = "mpd",
                isDrmProtected = false
            )
        }
    }

    fun probeDashQualities(mpdUrl: String, xmlContent: String, preferAudio: Boolean): List<StreamQualityOption> {
        return probeDashQualitiesInternal(mpdUrl, xmlContent, preferAudio).options
    }

    private fun probeDashQualitiesInternal(
        mpdUrl: String,
        xmlContent: String,
        preferAudio: Boolean,
        ignoreManifestProtection: Boolean = false
    ): DashProbeSummary {
        val parser = Xml.newPullParser()
        parser.setInput(StringReader(xmlContent))
        var periodDurationSec = 0.0
        var mpdBaseUrl = mpdUrl
        var periodBaseUrl: String? = null
        var inPeriod = false
        var inSet = false
        var inRep = false
        var hasDrmProtection = false

        var setId = ""
        var setMime = ""
        var setContentType = ""
        var setCodecs = ""
        var setHeight = 0
        var setWidth = 0
        var setLang = ""
        var setLabel = ""
        var setRole = ""
        var setBaseUrl: String? = null
        var setTemplateMedia = ""
        var setProtected = false
        var setHasAudioConfig = false

        var repId = ""
        var repBandwidth = 0L
        var repHeight = 0
        var repWidth = 0
        var repMime = ""
        var repContentType = ""
        var repCodecs = ""
        var repLang = ""
        var repLabel = ""
        var repRole = ""
        var repBaseUrl: String? = null
        var repTemplateMedia = ""
        var repProtected = false
        var repHasAudioConfig = false

        val results = mutableListOf<StreamQualityOption>()
        val muxerFriendlyAudioResults = mutableListOf<StreamQualityOption>()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "MPD" -> {
                        val durAttr = getXmlAttr(parser, "mediaPresentationDuration")
                        periodDurationSec = parseIsoDurationSeconds(durAttr)
                    }
                    "Period" -> {
                        inPeriod = true
                        periodBaseUrl = null
                        val pDur = parseIsoDurationSeconds(getXmlAttr(parser, "duration"))
                        if (pDur > 0.0 && periodDurationSec == 0.0) {
                            periodDurationSec = pDur
                        }
                    }
                    "AdaptationSet" -> {
                        inSet = true
                        inRep = false
                        setId = getXmlAttr(parser, "id").orEmpty()
                        setMime = getXmlAttr(parser, "mimeType")?.lowercase().orEmpty()
                        setContentType = getXmlAttr(parser, "contentType")?.lowercase().orEmpty()
                        setCodecs = getXmlAttr(parser, "codecs")?.lowercase().orEmpty()
                        setHeight = getXmlAttr(parser, "height", "maxHeight")?.toIntOrNull() ?: 0
                        setWidth = getXmlAttr(parser, "width", "maxWidth")?.toIntOrNull() ?: 0
                        setLang = getXmlAttr(parser, "xml:lang", "lang").orEmpty()
                        setLabel = getXmlAttr(parser, "label").orEmpty()
                        setRole = ""
                        setBaseUrl = null
                        setTemplateMedia = ""
                        setProtected = false
                        setHasAudioConfig = false
                        repProtected = false
                    }
                    "Label" -> {
                        val txt = runCatching { parser.nextText().trim() }.getOrNull().orEmpty()
                        if (txt.isNotBlank()) {
                            if (inRep) repLabel = txt else if (inSet) setLabel = txt
                        }
                    }
                    "Role" -> {
                        val roleVal = getXmlAttr(parser, "value").orEmpty()
                        if (roleVal.isNotBlank()) {
                            if (inRep) repRole = roleVal else if (inSet) setRole = roleVal
                        }
                    }
                    "AudioChannelConfiguration" -> {
                        if (inRep) repHasAudioConfig = true else if (inSet) setHasAudioConfig = true
                    }
                    "ContentProtection" -> {
                        val scheme = getXmlAttr(parser, "schemeIdUri")?.lowercase().orEmpty()
                        val cpValue = getXmlAttr(parser, "value")?.lowercase().orEmpty()
                        if (cpValue != "none" && cpValue != "clear" &&
                            (scheme.contains("edef8ba9") || scheme.contains("widevine") || scheme.contains("playready") || scheme.contains("mp4protection"))
                        ) {
                            hasDrmProtection = true
                            if (inRep) repProtected = true else if (inSet) setProtected = true
                        }
                    }
                    "SegmentTemplate" -> {
                        val mediaAttr = getXmlAttr(parser, "media").orEmpty()
                        if (mediaAttr.isNotBlank()) {
                            if (inRep) repTemplateMedia = mediaAttr else if (inSet) setTemplateMedia = mediaAttr
                        }
                    }
                    "BaseURL" -> {
                        val text = runCatching { parser.nextText().trim() }.getOrNull().orEmpty()
                        if (text.isNotEmpty()) {
                            when {
                                inRep -> if (repBaseUrl == null) repBaseUrl = resolveUrl(setBaseUrl ?: periodBaseUrl ?: mpdBaseUrl, text)
                                inSet -> if (setBaseUrl == null) setBaseUrl = resolveUrl(periodBaseUrl ?: mpdBaseUrl, text)
                                inPeriod -> if (periodBaseUrl == null) periodBaseUrl = resolveUrl(mpdBaseUrl, text)
                                else -> mpdBaseUrl = resolveUrl(mpdUrl, text)
                            }
                        }
                    }
                    "Representation" -> {
                        if (inSet) {
                            inRep = true
                            repProtected = setProtected
                            repHasAudioConfig = setHasAudioConfig
                            repId = getXmlAttr(parser, "id").orEmpty()
                            repBandwidth = getXmlAttr(parser, "bandwidth")?.toLongOrNull() ?: 0L
                            repHeight = getXmlAttr(parser, "height")?.toIntOrNull() ?: setHeight
                            repWidth = getXmlAttr(parser, "width")?.toIntOrNull() ?: setWidth
                            repMime = getXmlAttr(parser, "mimeType")?.takeIf { it.isNotBlank() }?.lowercase() ?: setMime
                            repContentType = getXmlAttr(parser, "contentType")?.takeIf { it.isNotBlank() }?.lowercase() ?: setContentType
                            repCodecs = getXmlAttr(parser, "codecs")?.takeIf { it.isNotBlank() }?.lowercase() ?: setCodecs
                            repLang = getXmlAttr(parser, "xml:lang", "lang")?.takeIf { it.isNotBlank() } ?: setLang
                            repLabel = getXmlAttr(parser, "label")?.takeIf { it.isNotBlank() } ?: setLabel
                            repRole = setRole
                            repBaseUrl = null
                            repTemplateMedia = setTemplateMedia
                        }
                    }
                }
                XmlPullParser.END_TAG -> when (parser.name) {
                    "Representation" -> {
                        if (inSet && inRep) {
                            val isAudio = isDashAudioTrack(repMime, repContentType, repCodecs, repHeight) ||
                                (repHasAudioConfig && repHeight == 0 && !repMime.startsWith("video") &&
                                    !repMime.startsWith("image/") && !repMime.startsWith("text/"))
                            val isVideo = !isAudio && isDashVideoTrack(repMime, repContentType, repCodecs, repHeight, repWidth)
                            val wantsTrack = (preferAudio && isAudio) || (!preferAudio && isVideo)
                            val effectiveBaseUrl = repBaseUrl ?: setBaseUrl
                            val effectiveRepId = repId.ifBlank {
                                if (effectiveBaseUrl != null || repTemplateMedia.isNotBlank()) "rep_${results.size}" else ""
                            }
                            if ((!repProtected || ignoreManifestProtection) && wantsTrack && effectiveRepId.isNotEmpty()) {
                                val audioKbps = if (isAudio && repBandwidth > 0) normalizeAudioBitrateKbps((repBandwidth / 1000).toInt()) else 0
                                val (urlLangCode, urlLangLabel) = if (isAudio) {
                                    listOfNotNull(effectiveBaseUrl, repTemplateMedia.takeIf { it.isNotBlank() })
                                        .map { inferAudioLanguageFromUrl(it) }
                                        .firstOrNull { it.first.isNotBlank() || it.second.isNotBlank() }
                                        ?: ("" to "")
                                } else ("" to "")
                                val idFallback = if (isAudio && repLang.isBlank() && repLabel.isBlank() && urlLangCode.isBlank()) {
                                    inferLanguageFromFreeText(setId) ?: inferLanguageFromFreeText(repId)
                                } else null
                                val langCode = if (isAudio) {
                                    normalizeLanguageCode(repLang, repLabel)
                                        .ifBlank { urlLangCode }
                                        .ifBlank { idFallback?.first.orEmpty() }
                                } else ""
                                val langLabel = if (isAudio) {
                                    formatAudioLanguageTag(repLang.ifBlank { langCode }, repLabel, repRole)
                                        .ifBlank { urlLangLabel }
                                        .ifBlank { idFallback?.second.orEmpty() }
                                } else ""
                                val estHeight = if (!isAudio && repHeight == 0 && repBandwidth >= 150_000L) {
                                    estimateHeightFromBitrate(repBandwidth)
                                } else 0
                                val label = when {
                                    isAudio && langLabel.isNotBlank() && audioKbps > 0 -> "$langLabel • $audioKbps kbps"
                                    isAudio && langLabel.isNotBlank() -> langLabel
                                    isAudio -> if (audioKbps > 0) "$audioKbps kbps" else "Audio"
                                    repHeight > 0 -> "${repHeight}p"
                                    estHeight > 0 -> "~${estHeight}p"
                                    repBandwidth >= 1000L -> "${repBandwidth / 1000} kbps"
                                    else -> "Auto"
                                }
                                val estBytes = if (repBandwidth > 0L && periodDurationSec > 0.0) {
                                    ((repBandwidth * periodDurationSec) / 8.0).toLong()
                                } else 0L
                                val opt = StreamQualityOption(
                                    height = if (repHeight > 0) repHeight else estHeight,
                                    titleLabel = label,
                                    bandwidthBps = repBandwidth,
                                    targetUrl = "${mpdUrl.substringBefore("#vd_rep=")}#vd_rep=$effectiveRepId",
                                    formatTag = when {
                                        isAudio && audioKbps > 0 -> "${audioKbps}k • mp3"
                                        repHeight > 0 -> "${repHeight}p • mpd"
                                        estHeight > 0 -> "${estHeight}p • mpd"
                                        else -> "mpd"
                                    },
                                    audioBitrateKbps = audioKbps,
                                    contentLengthBytes = estBytes,
                                    durationSec = periodDurationSec,
                                    audioLanguageLabel = langLabel,
                                    languageCode = langCode,
                                    isRecommended = isAudio && repRole.equals("main", ignoreCase = true)
                                )
                                results.add(opt)
                                if (isAudio && isMuxerFriendlyAudioCodec(repCodecs)) {
                                    muxerFriendlyAudioResults.add(opt)
                                }
                            }
                        }
                        inRep = false
                        repId = ""
                    }
                    "AdaptationSet" -> {
                        inSet = false
                        inRep = false
                    }
                    "Period" -> {
                        inPeriod = false
                        inSet = false
                        inRep = false
                    }
                }
            }
            event = parser.next()
        }

        val sorted = if (preferAudio) {
            filterAndSortAudioOptions(muxerFriendlyAudioResults.ifEmpty { results })
        } else {
            results
                .distinctBy { it.titleLabel }
                .sortedWith(compareByDescending<StreamQualityOption> { it.height }.thenByDescending { it.bandwidthBps })
        }

        val finalList = if (sorted.isNotEmpty()) {
            sorted.mapIndexed { idx, opt -> opt.copy(isRecommended = opt.isRecommended || idx == 0) }
        } else {
            listOf(
                StreamQualityOption(
                    height = 0,
                    titleLabel = if (hasDrmProtection) "DRM" else "Auto",
                    bandwidthBps = 0L,
                    targetUrl = mpdUrl,
                    formatTag = "mpd",
                    durationSec = periodDurationSec,
                    isRecommended = true
                )
            )
        }
        return DashProbeSummary(
            options = finalList,
            hasRealTracks = sorted.isNotEmpty(),
            hasDrmProtection = hasDrmProtection,
            durationSec = periodDurationSec
        )
    }

    fun parseStreamPlaylist(
        streamUrl: String,
        referer: String? = null,
        userAgent: String? = null,
        preferAudio: Boolean = false
    ): ParsedPlaylist {
        val preferredAudioTrackIndex = extractPreferredAudioTrackIndex(streamUrl)
        val (cleanUrl, selectedDashRepId, pairedAudioUrl) = extractInternalFragments(streamUrl)
        if (preferAudio && !pairedAudioUrl.isNullOrBlank()) {
            return parseStreamPlaylist(pairedAudioUrl, referer, userAgent, preferAudio = true)
        }

        var format = detectFormatFromUrl(cleanUrl)
        var probedIsAudio = isAudioFormat(format) || isAudioUrlHint(cleanUrl)
        if (!hasExplicitMediaExtension(cleanUrl) && !cleanUrl.contains("m3u8", true) && !cleanUrl.contains("mpd", true)) {
            val probedType = probeContentTypeInfo(cleanUrl, referer, userAgent)
            if (probedType != null) {
                if (probedType.isHtml) {
                    return ParsedPlaylist.HtmlPage(cleanUrl)
                }
                if (probedType.isMedia) {
                    format = probedType.formatTag
                    probedIsAudio = probedType.isAudio || probedIsAudio
                }
            }
        }
        if (format in setOf("mp4", "mp3", "m4a", "aac", "ogg", "opus", "flac", "wav", "webm")) {
            val isAudio = isAudioFormat(format) || probedIsAudio
            return ParsedPlaylist.DirectMedia(
                url = cleanUrl,
                formatTag = format,
                isAudio = isAudio,
                pairedAudioUrl = if (!preferAudio && !isAudio) pairedAudioUrl else null,
                preferredAudioTrackIndex = preferredAudioTrackIndex
            )
        }

        if (format == "mpd") {
            val xml = fetchText(cleanUrl, referer, userAgent)
            return parseDashMpd(cleanUrl, xml, preferAudio, selectedDashRepId, pairedAudioUrl, referer, userAgent)
        }

        val body = fetchText(cleanUrl, referer, userAgent)
        return parseHlsPlaylistText(
            streamUrl = cleanUrl,
            body = body,
            referer = referer,
            userAgent = userAgent,
            preferAudio = preferAudio,
            selectedDashRepId = selectedDashRepId,
            expectedFormat = format,
            pairedAudioUrl = pairedAudioUrl
        )
    }

    fun parseHlsPlaylistText(
        streamUrl: String,
        body: String,
        referer: String? = null,
        userAgent: String? = null,
        preferAudio: Boolean = false,
        selectedDashRepId: String? = null,
        expectedFormat: String = "m3u8",
        pairedAudioUrl: String? = null
    ): ParsedPlaylist {
        val cleanStreamUrl = stripInternalFragments(streamUrl)
        val trimmed = body.trimStart()
        if (!trimmed.startsWith("#EXTM3U")) {
            if (trimmed.contains("<MPD", ignoreCase = true)) {
                return parseDashMpd(cleanStreamUrl, body, preferAudio, selectedDashRepId, pairedAudioUrl, referer, userAgent)
            }
            val looksLikeTextError = expectedFormat == "m3u8" ||
                trimmed.startsWith("{") ||
                trimmed.startsWith("[") ||
                trimmed.startsWith("<!doctype", ignoreCase = true) ||
                trimmed.startsWith("<html", ignoreCase = true) ||
                trimmed.startsWith("<error", ignoreCase = true) ||
                trimmed.startsWith("<?xml", ignoreCase = true)
            if (looksLikeTextError) {
                throw IllegalStateException(
                    "Invalid or expired stream link (server returned ${body.length} B text/error instead of playable media). Re-open the page in browser and tap Play."
                )
            }
            return ParsedPlaylist.DirectMedia(
                url = cleanStreamUrl,
                formatTag = "mp4",
                isAudio = false,
                pairedAudioUrl = if (!preferAudio) pairedAudioUrl else null
            )
        }

        val lines = body.lines().map { it.trim() }.filter { it.isNotEmpty() }

        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") || it.startsWith("#EXT-X-MEDIA:") }) {
            if (preferAudio) {
                val audioOpts = parseMasterHlsAudioVariants(cleanStreamUrl, lines)
                if (audioOpts.isNotEmpty()) {
                    return parseStreamPlaylist(audioOpts.first().targetUrl, referer, userAgent, preferAudio = true)
                }
            }
            val audioEntries = extractHlsAudioEntries(cleanStreamUrl, lines)
            val variants = mutableListOf<HlsVariant>()
            var i = 0
            while (i < lines.size) {
                val line = lines[i]
                if (line.startsWith("#EXT-X-STREAM-INF")) {
                    val bw = effectiveHlsBandwidth(line)
                    val res = Regex("RESOLUTION=([0-9]+x[0-9]+)").find(line)?.groupValues?.getOrNull(1)
                    val audioGroupId = Regex("""AUDIO="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                    val matchedAudio = matchAudioEntryForGroup(audioEntries, audioGroupId)
                    val nextUrl = lines.drop(i + 1).firstOrNull { !it.startsWith("#") }
                    if (nextUrl != null) {
                        variants.add(
                            HlsVariant(
                                url = resolveUrl(cleanStreamUrl, nextUrl),
                                bandwidth = bw,
                                resolution = res,
                                pairedAudioUrl = matchedAudio?.url?.takeIf { it.isNotBlank() && matchedAudio.hasOwnUri }
                            )
                        )
                    }
                }
                i++
            }
            val best = variants.maxByOrNull { it.bandwidth }
                ?: return ParsedPlaylist.DrmProtected("No playable HLS variants found in master playlist.")
            val targetUrl = if (!preferAudio) {
                appendPairedAudioFragment(best.url, best.pairedAudioUrl ?: pairedAudioUrl)
            } else {
                best.url
            }
            return parseStreamPlaylist(targetUrl, referer, userAgent, preferAudio)
        }

        var currentKeyMethod: String? = null
        var currentKeyUri: String? = null
        var currentKeyIv: String? = null
        var initSegmentUrl: String? = null
        var initByteRangeStart: Long? = null
        var initByteRangeLength: Long? = null
        var mediaSequence = 0
        var discontinuitySequence = 0
        var pendingDuration = 0.0
        var pendingByteRange: Pair<Long, Long>? = null
        var nextContiguousOffset = 0L
        var lastSegmentUrl = ""
        val segments = mutableListOf<HlsSegment>()

        for (line in lines) {
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSequence = line.removePrefix("#EXT-X-MEDIA-SEQUENCE:")
                        .trim()
                        .toIntOrNull() ?: 0
                }

                line.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE:") -> {
                    discontinuitySequence = line.removePrefix("#EXT-X-DISCONTINUITY-SEQUENCE:")
                        .trim()
                        .toIntOrNull() ?: discontinuitySequence
                }

                line == "#EXT-X-DISCONTINUITY" || line.startsWith("#EXT-X-DISCONTINUITY:") -> {
                    discontinuitySequence++
                }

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
                        currentKeyUri = resolveUrl(cleanStreamUrl, uriMatch)
                    }
                    currentKeyIv = Regex("IV=0x([0-9a-fA-F]+)").find(line)?.groupValues?.getOrNull(1)
                }

                line.startsWith("#EXT-X-MAP:") -> {
                    val uriMatch = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                    if (uriMatch != null) {
                        initSegmentUrl = resolveUrl(cleanStreamUrl, uriMatch)
                        val brAttr = Regex("""BYTERANGE="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                        val parsedInitBr = parseHlsByteRange(brAttr, 0L)
                        initByteRangeStart = parsedInitBr?.first
                        initByteRangeLength = parsedInitBr?.second
                    }
                }

                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    val spec = line.removePrefix("#EXT-X-BYTERANGE:").trim()
                    pendingByteRange = parseHlsByteRange(spec, nextContiguousOffset)
                }

                line.startsWith("#EXTINF:") -> {
                    pendingDuration = line.removePrefix("#EXTINF:")
                        .substringBefore(',')
                        .trim()
                        .toDoubleOrNull() ?: 0.0
                }

                !line.startsWith("#") -> {
                    val resolvedSeg = resolveUrl(cleanStreamUrl, line)
                    if (resolvedSeg != lastSegmentUrl && pendingByteRange == null) {
                        nextContiguousOffset = 0L
                    }
                    lastSegmentUrl = resolvedSeg
                    val br = pendingByteRange
                    if (br != null) {
                        nextContiguousOffset = br.first + br.second
                    }
                    segments.add(
                        HlsSegment(
                            url = resolvedSeg,
                            durationSec = pendingDuration,
                            keyUrl = if (currentKeyMethod == "AES-128") currentKeyUri else null,
                            keyIvHex = currentKeyIv,
                            initSegmentUrl = initSegmentUrl,
                            byteRangeStart = br?.first,
                            byteRangeLength = br?.second,
                            initByteRangeStart = initByteRangeStart,
                            initByteRangeLength = initByteRangeLength,
                            sequenceNumber = mediaSequence + segments.size,
                            discontinuitySequence = discontinuitySequence
                        )
                    )
                    pendingDuration = 0.0
                    pendingByteRange = null
                }
            }
        }

        if (segments.isEmpty()) {
            return ParsedPlaylist.DrmProtected("Playlist contains 0 downloadable segments.")
        }

        var audioSegs: List<HlsSegment> = emptyList()
        var audioInit: String? = null
        var audioInitBrStart: Long? = null
        var audioInitBrLength: Long? = null
        var audioDirect: String? = null
        if (!preferAudio && !pairedAudioUrl.isNullOrBlank()) {
            val cleanAudioUrl = stripInternalFragments(pairedAudioUrl)
            if (cleanAudioUrl != cleanStreamUrl) {
                try {
                    when (val audioParsed = parseStreamPlaylist(cleanAudioUrl, referer, userAgent, preferAudio = true)) {
                        is ParsedPlaylist.HlsMedia -> {
                            audioSegs = audioParsed.segments
                            audioInit = audioParsed.initSegmentUrl
                            audioInitBrStart = audioParsed.initByteRangeStart
                            audioInitBrLength = audioParsed.initByteRangeLength
                        }
                        is ParsedPlaylist.DirectMedia -> {
                            audioDirect = audioParsed.url
                        }
                        else -> Unit
                    }
                } catch (_: Exception) {
                }
            }
        }

        return ParsedPlaylist.HlsMedia(
            segments = segments,
            initSegmentUrl = initSegmentUrl,
            initByteRangeStart = initByteRangeStart,
            initByteRangeLength = initByteRangeLength,
            pairedAudioSegments = audioSegs,
            pairedAudioInitUrl = audioInit,
            pairedAudioInitByteRangeStart = audioInitBrStart,
            pairedAudioInitByteRangeLength = audioInitBrLength,
            pairedAudioDirectUrl = audioDirect
        )
    }

    private fun parseDashMpd(
        mpdUrl: String,
        xmlContent: String,
        preferAudio: Boolean,
        preferredRepId: String? = null,
        pairedAudioUrl: String? = null,
        referer: String? = null,
        userAgent: String? = null,
        skipManifestDrmCheck: Boolean = false
    ): ParsedPlaylist {
        val parser = Xml.newPullParser()
        parser.setInput(StringReader(xmlContent))

        var mpdDurationSec = 0.0
        var currentPeriodDurationSec = 0.0
        var mpdBaseUrl = mpdUrl
        var mpdBaseUrlSet = false
        val baseUrls = mutableListOf<String>()
        var hasDrmProtection = false

        var currentPeriodIndex = 0
        var inPeriod = false
        var inAdaptationSet = false
        var inRepresentation = false

        // Period-level defaults
        var periodBaseUrl: String? = null
        var periodBaseUrlSet = false
        var periodTemplateMedia: String? = null
        var periodTemplateInit: String? = null
        var periodTemplateInitRange: String? = null
        var periodTimescale = 1L
        var periodSegDuration = 0L
        var periodStartNumber = 1
        val periodTimelineTimes = mutableListOf<Long>()
        var periodTimelineNextTime = 0L

        // AdaptationSet-level defaults
        var setMime = ""
        var setContentType = ""
        var setCodecs = ""
        var setProtected = false
        var setHasAudioConfig = false
        var setBaseUrl: String? = null
        var setBaseUrlSet = false
        var setTemplateMedia: String? = null
        var setTemplateInit: String? = null
        var setTemplateInitRange: String? = null
        var setTimescale = 1L
        var setDuration = 0L
        var setStartNumber = 1
        val setTimelineTimes = mutableListOf<Long>()
        var setTimelineNextTime = 0L
        val setSegmentListUrls = mutableListOf<String>()

        // Representation-level overrides
        var repId = ""
        var repBandwidth = 0L
        var repHeight = 0
        var repMime = ""
        var repContentType = ""
        var repCodecs = ""
        var repProtected = false
        var repHasAudioConfig = false
        var repBaseUrl: String? = null
        var repBaseUrlSet = false
        var repTemplateMedia: String? = null
        var repTemplateInit: String? = null
        var repTemplateInitRange: String? = null
        var repTimescale: Long? = null
        var repDuration: Long? = null
        var repStartNumber: Int? = null
        val repTimelineTimes = mutableListOf<Long>()
        var repTimelineNextTime = 0L
        val repSegmentListUrls = mutableListOf<String>()

        data class DashCandidate(
            val periodIndex: Int,
            val periodDurationSec: Double,
            val isAudio: Boolean,
            val codecs: String,
            val bandwidth: Long,
            val baseUrl: String?,
            val initTemplate: String?,
            val initRange: String?,
            val mediaTemplate: String?,
            val repId: String,
            val timescale: Long,
            val segDuration: Long,
            val startNumber: Int,
            val timeline: List<Long>,
            val segmentListUrls: List<String>,
            val isProtected: Boolean
        )

        val candidates = mutableListOf<DashCandidate>()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "MPD" -> {
                            val durAttr = parser.getAttributeValue(null, "mediaPresentationDuration")
                            mpdDurationSec = parseIsoDurationSeconds(durAttr)
                            currentPeriodDurationSec = mpdDurationSec
                        }
                        "Period" -> {
                            currentPeriodIndex++
                            inPeriod = true
                            val pDur = parseIsoDurationSeconds(parser.getAttributeValue(null, "duration"))
                            currentPeriodDurationSec = if (pDur > 0.0) pDur else mpdDurationSec
                            periodBaseUrl = null
                            periodBaseUrlSet = false
                            periodTemplateMedia = null
                            periodTemplateInit = null
                            periodTemplateInitRange = null
                            periodTimescale = 1L
                            periodSegDuration = 0L
                            periodStartNumber = 1
                            periodTimelineTimes.clear()
                            periodTimelineNextTime = 0L
                        }
                        "ContentProtection" -> {
                            val scheme = parser.getAttributeValue(null, "schemeIdUri")?.lowercase().orEmpty()
                            val cpValue = parser.getAttributeValue(null, "value")?.lowercase().orEmpty()
                            if (cpValue != "none" && cpValue != "clear" &&
                                (scheme.contains("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed") ||
                                    scheme.contains("9a04f079-9840-4286-ab92-e65be0885f95") ||
                                    scheme.contains("mp4protection") ||
                                    scheme.contains("widevine") ||
                                    scheme.contains("playready"))
                            ) {
                                hasDrmProtection = true
                                if (inRepresentation) {
                                    repProtected = true
                                } else if (inAdaptationSet) {
                                    setProtected = true
                                }
                            }
                        }
                        "AudioChannelConfiguration" -> {
                            if (inRepresentation) {
                                repHasAudioConfig = true
                            } else if (inAdaptationSet) {
                                setHasAudioConfig = true
                            }
                        }
                        "AdaptationSet" -> {
                            inAdaptationSet = true
                            inRepresentation = false
                            setMime = parser.getAttributeValue(null, "mimeType")?.lowercase().orEmpty()
                            setContentType = parser.getAttributeValue(null, "contentType")?.lowercase().orEmpty()
                            setCodecs = parser.getAttributeValue(null, "codecs")?.lowercase().orEmpty()
                            setProtected = false
                            setHasAudioConfig = false
                            setBaseUrl = periodBaseUrl
                            setBaseUrlSet = false
                            setTemplateMedia = periodTemplateMedia
                            setTemplateInit = periodTemplateInit
                            setTemplateInitRange = periodTemplateInitRange
                            setTimescale = periodTimescale
                            setDuration = periodSegDuration
                            setStartNumber = periodStartNumber
                            setTimelineTimes.clear()
                            setTimelineTimes.addAll(periodTimelineTimes)
                            setTimelineNextTime = periodTimelineNextTime
                            setSegmentListUrls.clear()
                        }
                        "Representation" -> {
                            inRepresentation = true
                            repId = parser.getAttributeValue(null, "id").orEmpty()
                            repBandwidth = parser.getAttributeValue(null, "bandwidth")?.toLongOrNull() ?: 0L
                            repHeight = parser.getAttributeValue(null, "height")?.toIntOrNull() ?: 0
                            repMime = parser.getAttributeValue(null, "mimeType")?.takeIf { it.isNotBlank() }?.lowercase() ?: setMime
                            repContentType = parser.getAttributeValue(null, "contentType")?.takeIf { it.isNotBlank() }?.lowercase() ?: setContentType
                            repCodecs = parser.getAttributeValue(null, "codecs")?.takeIf { it.isNotBlank() }?.lowercase() ?: setCodecs
                            repProtected = setProtected
                            repHasAudioConfig = setHasAudioConfig
                            repBaseUrl = null
                            repBaseUrlSet = false
                            repTemplateMedia = null
                            repTemplateInit = null
                            repTemplateInitRange = null
                            repTimescale = null
                            repDuration = null
                            repStartNumber = null
                            repTimelineTimes.clear()
                            repTimelineNextTime = 0L
                            repSegmentListUrls.clear()
                        }
                        "SegmentTemplate" -> {
                            val mediaAttr = parser.getAttributeValue(null, "media")
                            val initAttr = parser.getAttributeValue(null, "initialization")
                            val tsAttr = parser.getAttributeValue(null, "timescale")?.toLongOrNull()
                            val durAttr = parser.getAttributeValue(null, "duration")?.toLongOrNull()
                            val startAttr = parser.getAttributeValue(null, "startNumber")?.toIntOrNull()
                            if (inRepresentation) {
                                mediaAttr?.let { repTemplateMedia = it }
                                initAttr?.let { repTemplateInit = it }
                                tsAttr?.let { repTimescale = it }
                                durAttr?.let { repDuration = it }
                                startAttr?.let { repStartNumber = it }
                            } else if (inAdaptationSet) {
                                mediaAttr?.let { setTemplateMedia = it }
                                initAttr?.let { setTemplateInit = it }
                                tsAttr?.let { setTimescale = it }
                                durAttr?.let { setDuration = it }
                                startAttr?.let { setStartNumber = it }
                            } else if (inPeriod) {
                                mediaAttr?.let { periodTemplateMedia = it }
                                initAttr?.let { periodTemplateInit = it }
                                tsAttr?.let { periodTimescale = it }
                                durAttr?.let { periodSegDuration = it }
                                startAttr?.let { periodStartNumber = it }
                            }
                        }
                        "Initialization" -> {
                            val srcUrl = parser.getAttributeValue(null, "sourceURL")
                            val rangeAttr = parser.getAttributeValue(null, "range")?.takeIf { it.isNotBlank() }
                            if (!srcUrl.isNullOrBlank()) {
                                when {
                                    inRepresentation -> repTemplateInit = srcUrl
                                    inAdaptationSet -> setTemplateInit = srcUrl
                                    inPeriod -> periodTemplateInit = srcUrl
                                }
                            }
                            if (rangeAttr != null) {
                                when {
                                    inRepresentation -> repTemplateInitRange = rangeAttr
                                    inAdaptationSet -> setTemplateInitRange = rangeAttr
                                    inPeriod -> periodTemplateInitRange = rangeAttr
                                }
                            }
                        }
                        "SegmentURL" -> {
                            val mediaUrl = parser.getAttributeValue(null, "media")
                            if (!mediaUrl.isNullOrBlank()) {
                                if (inRepresentation) repSegmentListUrls.add(mediaUrl) else if (inAdaptationSet) setSegmentListUrls.add(mediaUrl)
                            }
                        }
                        "S" -> {
                            val targetTimeline = when {
                                inRepresentation -> repTimelineTimes
                                inAdaptationSet -> setTimelineTimes
                                else -> periodTimelineTimes
                            }
                            val t = parser.getAttributeValue(null, "t")?.toLongOrNull()
                            val d = parser.getAttributeValue(null, "d")?.toLongOrNull() ?: 0L
                            val r = parser.getAttributeValue(null, "r")?.toIntOrNull() ?: 0
                            var cursor = t ?: when {
                                inRepresentation -> repTimelineNextTime
                                inAdaptationSet -> setTimelineNextTime
                                else -> periodTimelineNextTime
                            }
                            val repeatCount = if (r >= 0) r else 0
                            for (repeatIdx in 0..repeatCount) {
                                targetTimeline.add(cursor)
                                cursor += d
                            }
                            when {
                                inRepresentation -> repTimelineNextTime = cursor
                                inAdaptationSet -> setTimelineNextTime = cursor
                                else -> periodTimelineNextTime = cursor
                            }
                        }
                        "BaseURL" -> {
                            val text = parser.nextText().trim()
                            if (text.isNotEmpty()) {
                                when {
                                    inRepresentation -> {
                                        val resolved = resolveUrl(setBaseUrl ?: periodBaseUrl ?: mpdBaseUrl, text)
                                        baseUrls.add(resolved)
                                        if (!repBaseUrlSet) {
                                            repBaseUrl = resolved
                                            repBaseUrlSet = true
                                        }
                                    }
                                    inAdaptationSet -> {
                                        val resolved = resolveUrl(periodBaseUrl ?: mpdBaseUrl, text)
                                        baseUrls.add(resolved)
                                        if (!setBaseUrlSet) {
                                            setBaseUrl = resolved
                                            setBaseUrlSet = true
                                        }
                                    }
                                    inPeriod -> {
                                        val resolved = resolveUrl(mpdBaseUrl, text)
                                        baseUrls.add(resolved)
                                        if (!periodBaseUrlSet) {
                                            periodBaseUrl = resolved
                                            periodBaseUrlSet = true
                                        }
                                    }
                                    else -> {
                                        val resolved = resolveUrl(mpdUrl, text)
                                        baseUrls.add(resolved)
                                        if (!mpdBaseUrlSet) {
                                            mpdBaseUrl = resolved
                                            mpdBaseUrlSet = true
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "Representation" -> {
                            if (inAdaptationSet) {
                                val isNonAv = repMime.startsWith("image/") ||
                                    repMime.startsWith("text/") ||
                                    repMime.startsWith("application/") ||
                                    repContentType in setOf("image", "text", "subtitles", "captions", "metadata")
                                val effectiveIsAudio = isDashAudioTrack(repMime, repContentType, repCodecs, repHeight) ||
                                    (repHasAudioConfig && repHeight == 0 && !repMime.startsWith("video") && !isNonAv)
                                if (!isNonAv) {
                                    candidates.add(
                                        DashCandidate(
                                            periodIndex = currentPeriodIndex,
                                            periodDurationSec = currentPeriodDurationSec,
                                            isAudio = effectiveIsAudio,
                                            codecs = repCodecs,
                                            bandwidth = repBandwidth,
                                            baseUrl = repBaseUrl ?: setBaseUrl,
                                            initTemplate = repTemplateInit ?: setTemplateInit,
                                            initRange = repTemplateInitRange ?: setTemplateInitRange,
                                            mediaTemplate = repTemplateMedia ?: setTemplateMedia,
                                            repId = repId,
                                            timescale = repTimescale ?: setTimescale,
                                            segDuration = repDuration ?: setDuration,
                                            startNumber = repStartNumber ?: setStartNumber,
                                            timeline = if (repTimelineTimes.isNotEmpty()) repTimelineTimes.toList() else setTimelineTimes.toList(),
                                            segmentListUrls = if (repSegmentListUrls.isNotEmpty()) repSegmentListUrls.toList() else setSegmentListUrls.toList(),
                                            isProtected = repProtected
                                        )
                                    )
                                }
                            }
                            inRepresentation = false
                            repId = ""
                        }
                        "AdaptationSet" -> {
                            inAdaptationSet = false
                            inRepresentation = false
                        }
                        "Period" -> {
                            inPeriod = false
                            inAdaptationSet = false
                            inRepresentation = false
                        }
                    }
                }
            }
            event = parser.next()
        }

        fun expandDashTemplate(
            template: String,
            repIdVal: String,
            bandwidthVal: Long,
            numberVal: Int? = null,
            timeVal: Long? = null
        ): String {
            var out = template
                .replace("\$RepresentationID\$", repIdVal)
                .replace("\$Bandwidth\$", bandwidthVal.toString())
            if (numberVal != null) {
                out = out.replace("\$Number\$", numberVal.toString())
                out = Regex("\\\$Number%0(\\d+)d\\\$").replace(out) { m ->
                    val width = m.groupValues[1].toIntOrNull() ?: 1
                    numberVal.toString().padStart(width, '0')
                }
                out = out.replace("\$Number%d\$", numberVal.toString())
            }
            if (timeVal != null) {
                out = out.replace("\$Time\$", timeVal.toString())
                out = Regex("\\\$Time%0(\\d+)d\\\$").replace(out) { m ->
                    val width = m.groupValues[1].toIntOrNull() ?: 1
                    timeVal.toString().padStart(width, '0')
                }
                out = out.replace("\$Time%d\$", timeVal.toString())
            }
            return out
        }

        fun buildCandidateUrls(cand: DashCandidate): Pair<String?, List<String>> {
            val base = cand.baseUrl ?: mpdBaseUrl
            val initUrl = cand.initTemplate
                ?.let { expandDashTemplate(it, cand.repId, cand.bandwidth) }
                ?.let { resolveUrl(base, it) }
            val segUrls = if (cand.segmentListUrls.isNotEmpty()) {
                cand.segmentListUrls.map { resolveUrl(base, it) }
            } else if (cand.mediaTemplate == null) {
                emptyList()
            } else if (cand.timeline.isNotEmpty()) {
                cand.timeline.mapIndexed { idx, timeVal ->
                    val rel = expandDashTemplate(
                        template = cand.mediaTemplate,
                        repIdVal = cand.repId,
                        bandwidthVal = cand.bandwidth,
                        numberVal = cand.startNumber + idx,
                        timeVal = timeVal
                    )
                    resolveUrl(base, rel)
                }
            } else if (cand.segDuration > 0 && cand.periodDurationSec > 0) {
                val segSec = cand.segDuration.toDouble() / cand.timescale.coerceAtLeast(1L)
                val count = kotlin.math.ceil(cand.periodDurationSec / segSec).toInt().coerceIn(1, 5000)
                (0 until count).map { idx ->
                    val rel = expandDashTemplate(
                        template = cand.mediaTemplate,
                        repIdVal = cand.repId,
                        bandwidthVal = cand.bandwidth,
                        numberVal = cand.startNumber + idx
                    )
                    resolveUrl(base, rel)
                }
            } else {
                emptyList()
            }
            return initUrl to segUrls
        }

        fun parseDashByteRange(range: String?): Pair<Long, Long>? {
            if (range.isNullOrBlank()) return null
            val parts = range.trim().split('-', limit = 2)
            if (parts.size != 2) return null
            val start = parts[0].trim().toLongOrNull() ?: return null
            val end = parts[1].trim().toLongOrNull() ?: return null
            if (start < 0L || end < start) return null
            return start to (end - start + 1L)
        }

        val probeMemo = HashMap<String, String?>()
        fun probeCandidateEncryptionStatus(cand: DashCandidate, initUrl: String?, segUrls: List<String>): String? {
            val rangePair = parseDashByteRange(cand.initRange)
            val probeTargetUrl: String?
            val probeRangeStart: Long?
            val probeRangeLen: Long?
            when {
                initUrl != null && rangePair != null -> {
                    probeTargetUrl = initUrl
                    probeRangeStart = rangePair.first
                    probeRangeLen = rangePair.second
                }
                initUrl != null -> {
                    probeTargetUrl = initUrl
                    probeRangeStart = null
                    probeRangeLen = null
                }
                rangePair != null && !cand.baseUrl.isNullOrBlank() && cand.baseUrl != mpdUrl -> {
                    probeTargetUrl = cand.baseUrl
                    probeRangeStart = rangePair.first
                    probeRangeLen = rangePair.second
                }
                segUrls.isNotEmpty() -> {
                    probeTargetUrl = segUrls.first()
                    probeRangeStart = 0L
                    probeRangeLen = 262_144L
                }
                !cand.baseUrl.isNullOrBlank() && cand.baseUrl != mpdUrl -> {
                    probeTargetUrl = cand.baseUrl
                    probeRangeStart = 0L
                    probeRangeLen = 262_144L
                }
                else -> return "no-init"
            }
            val cacheKey = "$probeTargetUrl|${probeRangeStart ?: -1L}|${probeRangeLen ?: -1L}"
            if (probeMemo.containsKey(cacheKey)) return probeMemo[cacheKey]
            val result = try {
                val initBytes = if (probeRangeStart != null && probeRangeLen != null) {
                    fetchBytesRange(probeTargetUrl, probeRangeStart, probeRangeLen, referer, userAgent)
                } else {
                    fetchBytes(probeTargetUrl, referer, userAgent)
                }
                MediaMuxerHelper.inspectMp4EncryptionBox(initBytes)
            } catch (e: Exception) {
                val msg = e.message.orEmpty()
                val httpMatch = Regex("HTTP\\s+(\\d{3})").find(msg)?.groupValues?.getOrNull(1)
                if (httpMatch != null) "HTTP$httpMatch" else "IO:${e.javaClass.simpleName}"
            }
            probeMemo[cacheKey] = result
            return result
        }

        val unencrypted = candidates.filter { !it.isProtected }
        val pool = unencrypted.ifEmpty { candidates }
        val exactMatch = if (!preferredRepId.isNullOrBlank()) {
            pool.firstOrNull { it.repId == preferredRepId }
        } else null
        val targetPool = if (preferAudio) {
            val audioAll = pool.filter { it.isAudio }.ifEmpty { pool }
            audioAll.filter { isMuxerFriendlyAudioCodec(it.codecs) }.ifEmpty { audioAll }
        } else {
            pool.filter { !it.isAudio }.ifEmpty { pool }
        }

        var lastProbeReason = ""
        val bestVerifiedPair: Pair<DashCandidate, Boolean>? = when {
            exactMatch != null -> {
                if (!exactMatch.isProtected || skipManifestDrmCheck) {
                    exactMatch to false
                } else {
                    val (pInit, pSegs) = buildCandidateUrls(exactMatch)
                    val reason = probeCandidateEncryptionStatus(exactMatch, pInit, pSegs)
                    if (reason == null) exactMatch to true else {
                        lastProbeReason = reason
                        null
                    }
                }
            }
            else -> {
                val ordered = targetPool.sortedWith(
                    compareByDescending<DashCandidate> { cand ->
                        val c = cand.codecs.lowercase()
                        if (preferAudio) isMuxerFriendlyAudioCodec(c)
                        else c.contains("avc") || c.contains("h264")
                    }.thenByDescending { it.bandwidth }
                )
                var chosen: Pair<DashCandidate, Boolean>? = null
                var probesUsed = 0
                for (cand in ordered) {
                    if (!cand.isProtected || skipManifestDrmCheck) {
                        chosen = cand to false
                        break
                    }
                    if (probesUsed >= 16) break
                    probesUsed++
                    val (pInit, pSegs) = buildCandidateUrls(cand)
                    val reason = probeCandidateEncryptionStatus(cand, pInit, pSegs)
                    if (reason == null) {
                        chosen = cand to true
                        break
                    } else if (lastProbeReason.isEmpty()) {
                        lastProbeReason = reason
                    }
                }
                chosen
            }
        }
        val best = bestVerifiedPair?.first

        if (best != null) {
            val pairedInfo = pairedAudioUrl?.let { extractInternalFragments(it) }
            val preferredAudioRepId = if (pairedInfo != null && pairedInfo.first == mpdUrl) pairedInfo.second else null
            val bestAudio = if (!preferAudio && !best.isAudio) {
                val allAudioRaw = pool.filter { it.isAudio }
                val samePeriodAudio = allAudioRaw.filter { it.periodIndex == best.periodIndex }.ifEmpty { allAudioRaw }
                val exactAudio = preferredAudioRepId?.let { targetId ->
                    samePeriodAudio.firstOrNull { it.repId == targetId }
                        ?: allAudioRaw.firstOrNull { it.repId == targetId }
                }
                val orderedAudio = if (exactAudio != null) {
                    listOf(exactAudio)
                } else {
                    val aacPool = samePeriodAudio.filter { isMuxerFriendlyAudioCodec(it.codecs) }
                    (aacPool.ifEmpty { samePeriodAudio }).sortedByDescending { it.bandwidth }
                }
                var audioChosen: DashCandidate? = null
                var audProbes = 0
                for (audCand in orderedAudio) {
                    if (!audCand.isProtected || skipManifestDrmCheck) {
                        audioChosen = audCand
                        break
                    }
                    if (audProbes >= 12) break
                    audProbes++
                    val (aInit, aSegs) = buildCandidateUrls(audCand)
                    if (probeCandidateEncryptionStatus(audCand, aInit, aSegs) == null) {
                        audioChosen = audCand
                        break
                    }
                }
                audioChosen
            } else null

            var (audioInitUrl, audioSegUrls) = if (bestAudio != null) {
                buildCandidateUrls(bestAudio)
            } else {
                null to emptyList()
            }
            var audioDirectUrl = if (audioSegUrls.isEmpty() && bestAudio?.baseUrl != null && bestAudio.baseUrl != mpdUrl) {
                bestAudio.baseUrl
            } else null

            if (bestAudio == null && !preferAudio && !best.isAudio && !pairedAudioUrl.isNullOrBlank()) {
                val cleanPaired = stripInternalFragments(pairedAudioUrl)
                if (cleanPaired != mpdUrl) {
                    try {
                        when (val extAudio = parseStreamPlaylist(cleanPaired, referer, userAgent, preferAudio = true)) {
                            is ParsedPlaylist.DashMedia -> {
                                audioInitUrl = extAudio.initUrl
                                audioSegUrls = extAudio.segmentUrls
                            }
                            is ParsedPlaylist.HlsMedia -> {
                                audioInitUrl = extAudio.initSegmentUrl
                                audioSegUrls = extAudio.segments.map { it.url }
                            }
                            is ParsedPlaylist.DirectMedia -> {
                                audioDirectUrl = extAudio.url
                            }
                            else -> Unit
                        }
                    } catch (_: Exception) {
                    }
                }
            }

            val (initUrl, segUrls) = buildCandidateUrls(best)
            if (segUrls.isNotEmpty()) {
                return ParsedPlaylist.DashMedia(
                    initUrl = initUrl,
                    segmentUrls = segUrls,
                    isAudio = best.isAudio,
                    pairedAudioInitUrl = audioInitUrl,
                    pairedAudioSegmentUrls = audioSegUrls,
                    pairedAudioDirectUrl = audioDirectUrl
                )
            }

            if (best.baseUrl != null && best.baseUrl != mpdUrl) {
                val fmt = detectFormatFromUrl(best.baseUrl)
                val pairedAudioForDirect = if (!best.isAudio) {
                    audioDirectUrl ?: bestAudio?.takeIf { audioSegUrls.isNotEmpty() }?.let {
                        "${mpdUrl.substringBefore("#vd_rep=")}#vd_rep=${it.repId}"
                    } ?: pairedAudioUrl?.takeIf { stripInternalFragments(it) != mpdUrl }
                } else null
                return ParsedPlaylist.DirectMedia(
                    url = best.baseUrl,
                    formatTag = fmt,
                    isAudio = best.isAudio,
                    pairedAudioUrl = pairedAudioForDirect
                )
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
            val suffix = if (lastProbeReason.isNotBlank()) " [$lastProbeReason]" else ""
            ParsedPlaylist.DrmProtected(
                "This stream uses Widevine/CENC hardware DRM protection$suffix. Widevine-encrypted bytes cannot be decrypted outside the browser; look for an unencrypted .m3u8/.mp4 stream on the page or play it in the built-in browser."
            )
        } else {
            ParsedPlaylist.DrmProtected("Could not extract downloadable DASH segments from this MPD manifest.")
        }
    }

    private fun probeClearDashInspection(
        mpdUrl: String,
        xmlContent: String,
        initial: StreamInspectionResult.SingleStream,
        referer: String?,
        userAgent: String?
    ): StreamInspectionResult {
        val vidSummary = probeDashQualitiesInternal(mpdUrl, xmlContent, preferAudio = false, ignoreManifestProtection = true)
        val audSummary = probeDashQualitiesInternal(mpdUrl, xmlContent, preferAudio = true, ignoreManifestProtection = true)
        val allVideoOpts = if (vidSummary.hasRealTracks) vidSummary.options else emptyList()
        val allAudioOpts = if (audSummary.hasRealTracks) {
            audSummary.options.filter { it.audioBitrateKbps > 0 || it.audioLanguageLabel.isNotBlank() || it.titleLabel == "Audio" }
        } else emptyList()

        val videoToCheck = allVideoOpts
            .sortedWith(
                compareByDescending<StreamQualityOption> { it.height }
                    .thenByDescending { it.bandwidthBps }
            )
            .take(16)
        val audioToCheck = allAudioOpts.take(12)
        val allToCheck = (videoToCheck.map { it to false } + audioToCheck.map { it to true })
        if (allToCheck.isEmpty()) {
            return initial.copy(drmReason = "no-tracks")
        }

        val clearVideoIds = java.util.Collections.synchronizedSet(HashSet<String>())
        val clearAudioIds = java.util.Collections.synchronizedSet(HashSet<String>())
        val reasonCounts = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val executor = Executors.newFixedThreadPool(minOf(6, allToCheck.size))
        try {
            val futures = allToCheck.map { (opt, isAudio) ->
                executor.submit {
                    val repId = extractInternalFragments(opt.targetUrl).second
                    val parsed = runCatching {
                        parseDashMpd(
                            mpdUrl = mpdUrl,
                            xmlContent = xmlContent,
                            preferAudio = isAudio,
                            preferredRepId = repId,
                            pairedAudioUrl = null,
                            referer = referer,
                            userAgent = userAgent,
                            skipManifestDrmCheck = false
                        )
                    }.getOrNull()
                    when (parsed) {
                        is ParsedPlaylist.DashMedia, is ParsedPlaylist.DirectMedia -> {
                            if (repId != null) {
                                if (isAudio) clearAudioIds.add(repId) else clearVideoIds.add(repId)
                            }
                        }
                        is ParsedPlaylist.DrmProtected -> {
                            val token = Regex("\\[([^\\]]+)\\]").find(parsed.reason)?.groupValues?.getOrNull(1) ?: "drm"
                            reasonCounts.merge(token, 1) { a, b -> a + b }
                        }
                        null -> {
                            reasonCounts.merge("parse-err", 1) { a, b -> a + b }
                        }
                        else -> Unit
                    }
                }
            }
            futures.forEach { f -> runCatching { f.get() } }
        } finally {
            executor.shutdownNow()
        }

        val verifiedVideo = allVideoOpts.filter { extractInternalFragments(it.targetUrl).second in clearVideoIds }
        val verifiedAudio = allAudioOpts.filter { extractInternalFragments(it.targetUrl).second in clearAudioIds }

        if (verifiedVideo.isEmpty() && verifiedAudio.isEmpty()) {
            val topReason = reasonCounts.entries.maxByOrNull { it.value }?.key.orEmpty()
            return initial.copy(drmReason = topReason)
        }

        return if (verifiedVideo.size > 1 || verifiedAudio.isNotEmpty()) {
            StreamInspectionResult.MasterVariants(
                variants = verifiedVideo,
                audioVariants = verifiedAudio,
                isDrmProtected = false
            )
        } else {
            val first = verifiedVideo.firstOrNull() ?: verifiedAudio.firstOrNull()
            StreamInspectionResult.SingleStream(
                height = first?.height ?: 0,
                audioBitrateKbps = verifiedAudio.firstOrNull()?.audioBitrateKbps ?: 0,
                bandwidthBps = first?.bandwidthBps ?: 0L,
                sizeBytes = first?.contentLengthBytes ?: 0L,
                durationSec = first?.durationSec ?: maxOf(vidSummary.durationSec, audSummary.durationSec),
                label = first?.titleLabel ?: "MPD",
                formatTag = "mpd",
                isDrmProtected = false
            )
        }
    }

    private fun enrichDashInspectionFromNetwork(
        mpdUrl: String,
        xmlContent: String,
        initial: StreamInspectionResult,
        referer: String?,
        userAgent: String?
    ): StreamInspectionResult {
        val effectiveInitial = when (initial) {
            is StreamInspectionResult.NotMedia -> return initial
            is StreamInspectionResult.SingleStream -> {
                if (initial.isDrmProtected) {
                    val checked = probeClearDashInspection(
                        mpdUrl = mpdUrl,
                        xmlContent = xmlContent,
                        initial = initial,
                        referer = referer,
                        userAgent = userAgent
                    )
                    if (checked is StreamInspectionResult.SingleStream && checked.isDrmProtected) {
                        return checked
                    }
                    checked
                } else {
                    initial
                }
            }
            is StreamInspectionResult.MasterVariants -> {
                if (initial.isDrmProtected) return initial
                initial
            }
        }

        val dashKey = stripInternalFragments(mpdUrl)
        return runDeduplicated(inFlightDashInspection, dashInspectionCache, dashKey) {
            enrichDashInspectionFromNetworkUncached(
                mpdUrl = mpdUrl,
                xmlContent = xmlContent,
                initial = effectiveInitial,
                referer = referer,
                userAgent = userAgent
            )
        }
    }

    private fun enrichDashInspectionFromNetworkUncached(
        mpdUrl: String,
        xmlContent: String,
        initial: StreamInspectionResult,
        referer: String?,
        userAgent: String?
    ): StreamInspectionResult {
        val measuredByRepId = HashMap<String, Pair<Long, Long>>() // repId -> (bytes, bps)
        val initialVariants = when (initial) {
            is StreamInspectionResult.MasterVariants -> initial.variants + initial.audioVariants
            is StreamInspectionResult.SingleStream -> listOf(
                StreamQualityOption(
                    height = initial.height,
                    titleLabel = initial.label,
                    bandwidthBps = initial.bandwidthBps,
                    targetUrl = mpdUrl,
                    formatTag = "mpd",
                    audioBitrateKbps = initial.audioBitrateKbps,
                    contentLengthBytes = initial.sizeBytes,
                    durationSec = initial.durationSec
                )
            )
            StreamInspectionResult.NotMedia -> emptyList()
        }

        val targetsToProbe = when (initial) {
            is StreamInspectionResult.MasterVariants ->
                (initial.audioVariants.take(4) + initial.variants.take(6))
                    .distinctBy { extractInternalFragments(it.targetUrl).second ?: it.targetUrl }
            else -> initialVariants.take(8)
        }
        if (targetsToProbe.isNotEmpty()) {
            val executor = Executors.newFixedThreadPool(minOf(6, targetsToProbe.size))
            try {
                val futures = targetsToProbe.map { opt ->
                    executor.submit(Callable {
                        val repId = extractInternalFragments(opt.targetUrl).second
                        val parsed = runCatching {
                            parseDashMpd(
                                mpdUrl = mpdUrl,
                                xmlContent = xmlContent,
                                preferAudio = opt.height == 0 && opt.audioBitrateKbps > 0,
                                preferredRepId = repId,
                                pairedAudioUrl = null,
                                referer = referer,
                                userAgent = userAgent
                            )
                        }.getOrNull()
                        val measuredBytes = when (parsed) {
                            is ParsedPlaylist.DashMedia -> {
                                val segs = parsed.segmentUrls
                                if (segs.isNotEmpty()) {
                                    val n = segs.size
                                    val sampleIndices = when {
                                        n >= 10 -> listOf(0.16, 0.50, 0.84)
                                            .map { ((n - 1) * it).toInt().coerceIn(0, n - 1) }
                                            .distinct()
                                        n >= 3 -> listOf(0, n / 2, n - 1).distinct()
                                        else -> segs.indices.toList()
                                    }
                                    val probeUrls = sampleIndices.map { segs[it] } +
                                        listOfNotNull(parsed.initUrl)
                                    val lens = probeContentLengthsConcurrently(probeUrls, referer, userAgent)
                                    val validSegLens = sampleIndices.indices.mapNotNull { idx -> lens.getOrNull(idx)?.takeIf { it > 0L } }
                                    val initLen = if (parsed.initUrl != null) lens.getOrElse(sampleIndices.size) { 0L } else 0L
                                    if (validSegLens.isNotEmpty()) {
                                        val avgSegBytes = validSegLens.average()
                                        (avgSegBytes * n).toLong() + initLen
                                    } else 0L
                                } else 0L
                            }
                            is ParsedPlaylist.DirectMedia -> {
                                runCatching { probeContentLength(parsed.url, referer, userAgent) }.getOrDefault(0L)
                            }
                            else -> 0L
                        }
                        if (measuredBytes > 0L && repId != null) {
                            val bps = if (opt.durationSec > 0.1) ((measuredBytes * 8.0) / opt.durationSec).toLong() else opt.bandwidthBps
                            repId to (measuredBytes to bps)
                        } else null
                    })
                }
                futures.forEach { f ->
                    runCatching { f.get() }.getOrNull()?.let { (id, pair) ->
                        measuredByRepId[id] = pair
                    }
                }
            } finally {
                executor.shutdownNow()
            }
        }

        if (measuredByRepId.isEmpty()) return initial

        return when (initial) {
            is StreamInspectionResult.SingleStream -> {
                val firstEntry = measuredByRepId.values.firstOrNull()
                if (firstEntry != null) {
                    initial.copy(
                        sizeBytes = firstEntry.first,
                        bandwidthBps = if (firstEntry.second > 0L) firstEntry.second else initial.bandwidthBps,
                        isMeasuredSize = true
                    )
                } else initial
            }
            is StreamInspectionResult.MasterVariants -> {
                val updatedAudio = initial.audioVariants.map { aud ->
                    val repId = extractInternalFragments(aud.targetUrl).second
                    val m = repId?.let { measuredByRepId[it] }
                    if (m != null) {
                        aud.copy(
                            contentLengthBytes = m.first,
                            bandwidthBps = if (m.second > 0L) m.second else aud.bandwidthBps,
                            isMeasuredSize = true
                        )
                    } else aud
                }
                val defaultAudioOpt = updatedAudio.firstOrNull { it.isRecommended } ?: updatedAudio.firstOrNull()
                val updatedVideos = initial.variants.map { vid ->
                    val repId = extractInternalFragments(vid.targetUrl).second
                    val m = repId?.let { measuredByRepId[it] }
                    val videoBytes = m?.first ?: vid.contentLengthBytes
                    val audioBytes = defaultAudioOpt?.contentLengthBytes ?: 0L
                    val totalBytes = if (videoBytes > 0L && !vid.isMuxedVideoSource) {
                        videoBytes + audioBytes
                    } else videoBytes
                    val effectiveBw = if (m != null && totalBytes > 0L && vid.durationSec > 0.1) {
                        ((totalBytes * 8.0) / vid.durationSec).toLong()
                    } else {
                        m?.second?.takeIf { it > 0L } ?: vid.bandwidthBps
                    }
                    vid.copy(
                        contentLengthBytes = totalBytes,
                        bandwidthBps = effectiveBw,
                        pairedAudioUrl = vid.pairedAudioUrl ?: defaultAudioOpt?.targetUrl,
                        audioBitrateKbps = vid.audioBitrateKbps.takeIf { it > 0 } ?: (defaultAudioOpt?.audioBitrateKbps ?: 0),
                        isMeasuredSize = m != null
                    )
                }
                initial.copy(variants = updatedVideos, audioVariants = updatedAudio)
            }
            StreamInspectionResult.NotMedia -> initial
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
        val cleanHex = ivHex?.trim()?.removePrefix("0x")?.removePrefix("0X").orEmpty()
        val ivBytes = if (cleanHex.isNotEmpty()) {
            cleanHex.padStart(32, '0').takeLast(32).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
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
