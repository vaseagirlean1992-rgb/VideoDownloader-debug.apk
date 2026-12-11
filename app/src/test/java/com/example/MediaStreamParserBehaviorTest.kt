package com.example

import com.example.download.MediaStreamParser
import com.example.download.ParsedPlaylist
import com.example.download.StreamInspectionResult
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MediaStreamParserBehaviorTest {

    private val parser = MediaStreamParser(OkHttpClient())

    @Test
    fun parseHlsPlaylistText_parsesInitAndContiguousByteRanges() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-TARGETDURATION:6
            #EXT-X-MAP:URI="https://cdn.example.com/movie.mp4",BYTERANGE="820@0"
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:100000@820
            https://cdn.example.com/movie.mp4
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:150000
            https://cdn.example.com/movie.mp4
        """.trimIndent()

        val parsed = parser.parseHlsPlaylistText(
            streamUrl = "https://cdn.example.com/playlist.m3u8",
            body = m3u8
        )
        assertTrue(parsed is ParsedPlaylist.HlsMedia)
        val hls = parsed as ParsedPlaylist.HlsMedia
        assertEquals(0L, hls.initByteRangeStart)
        assertEquals(820L, hls.initByteRangeLength)
        assertEquals(2, hls.segments.size)
        assertEquals(820L, hls.segments[0].byteRangeStart)
        assertEquals(100000L, hls.segments[0].byteRangeLength)
        assertEquals(100820L, hls.segments[1].byteRangeStart)
        assertEquals(150000L, hls.segments[1].byteRangeLength)
    }

    @Test
    fun inferLanguage_handlesRussianEnglishAndDubLabels() {
        val (enCode, enLabel) = MediaStreamParser.inferLanguageFromFreeText("Английский") ?: ("" to "")
        assertEquals("en", enCode)
        assertTrue(enLabel.startsWith("EN"))

        val (ruCode, ruLabel) = MediaStreamParser.inferLanguageFromFreeText("Дубляж") ?: ("" to "")
        assertEquals("ru", ruCode)
        assertTrue(ruLabel.startsWith("RU"))

        val (urlCode, urlLabel) = MediaStreamParser.inferAudioLanguageFromUrl("https://cdn.ivi.ru/video_en.mp4?token=abc")
        assertEquals("en", urlCode)
        assertTrue(urlLabel.startsWith("EN"))
    }

    @Test
    fun parseHlsByteRange_parsesOffsetAndFallback() {
        assertEquals(120L to 4096L, MediaStreamParser.parseHlsByteRange("4096@120", 0L))
        assertEquals(4216L to 2048L, MediaStreamParser.parseHlsByteRange("\"2048\"", 4216L))
    }

    @Test
    fun streamProfileTokens_areRejectedAsAudioLanguages() {
        assertTrue(MediaStreamParser.isStreamProfileNotLanguage("MP4-HD1080"))
        assertTrue(MediaStreamParser.isStreamProfileNotLanguage("VODDASH-ABRHD1080"))
        assertTrue(MediaStreamParser.isStreamProfileNotLanguage("MP4-SHQ"))
        assertTrue(MediaStreamParser.isStreamProfileNotLanguage("MP4-hi"))
        assertTrue(MediaStreamParser.isStreamProfileNotLanguage("512 kbps"))

        assertEquals("", MediaStreamParser.formatAudioLanguageTag("MP4-HD1080"))
        assertEquals("", MediaStreamParser.formatAudioLanguageTag("VODDASH-ABRHD1080"))
        assertEquals("", MediaStreamParser.formatAudioLanguageTag("MP4-hi"))
        assertEquals("RU • Русский", MediaStreamParser.formatAudioLanguageTag("ru"))
        assertEquals("EN • English", MediaStreamParser.formatAudioLanguageTag("en"))
        assertEquals("RO • Română", MediaStreamParser.formatAudioLanguageTag("ro"))
        assertEquals("HI • हिन्दी", MediaStreamParser.formatAudioLanguageTag("hi"))
        assertEquals("RU • Rusă", MediaStreamParser.formatAudioLanguageTag("", "Rusă"))
        assertEquals("EN • Engleză", MediaStreamParser.formatAudioLanguageTag("", "Engleză"))
        assertEquals("LT • Lituaniană", MediaStreamParser.formatAudioLanguageTag("", "Lituaniană"))
    }

    @Test
    fun untaggedAudioTracks_collapseAndDoNotTriggerLanguageSelector() {
        val untagged = listOf(
            com.example.download.StreamQualityOption(
                height = 0,
                titleLabel = "512 kbps",
                bandwidthBps = 512_000L,
                targetUrl = "https://cdn.example.com/a512.m4a",
                formatTag = "m4a",
                audioBitrateKbps = 512
            ),
            com.example.download.StreamQualityOption(
                height = 0,
                titleLabel = "256 kbps",
                bandwidthBps = 256_000L,
                targetUrl = "https://cdn.example.com/a256.m4a",
                formatTag = "m4a",
                audioBitrateKbps = 256
            ),
            com.example.download.StreamQualityOption(
                height = 0,
                titleLabel = "128 kbps",
                bandwidthBps = 128_000L,
                targetUrl = "https://cdn.example.com/a128.m4a",
                formatTag = "m4a",
                audioBitrateKbps = 128
            )
        )
        assertTrue(!MediaStreamParser.hasMultipleAudioLanguages(untagged))
        val collapsed = MediaStreamParser.deduplicateAudioTracksByLanguage(untagged)
        assertEquals(1, collapsed.size)
        assertEquals(512, collapsed.first().audioBitrateKbps)
    }

    @Test
    fun probeDashQualities_extractsRealAudioLanguagesFromXmlLangAndAdaptationSet() {
        val mpd = """
            <?xml version="1.0" encoding="utf-8"?>
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" mediaPresentationDuration="PT1H30M0S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <Representation id="v1080" bandwidth="4500000" height="1080" codecs="avc1.640028">
                    <BaseURL>video_1080.mp4</BaseURL>
                  </Representation>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" contentType="audio" xml:lang="ru" id="aud_rus">
                  <Representation id="a_ru" bandwidth="256000" codecs="mp4a.40.2">
                    <BaseURL>audio_ru.m4a</BaseURL>
                  </Representation>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" contentType="audio" lang="en" id="aud_eng">
                  <Representation id="a_en" bandwidth="192000" codecs="mp4a.40.2">
                    <BaseURL>audio_en.m4a</BaseURL>
                  </Representation>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" contentType="audio" id="audio_ro_dub">
                  <Representation id="a_ro" bandwidth="192000" codecs="mp4a.40.2">
                    <BaseURL>audio_ro.m4a</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val videoQualities = parser.probeDashQualities(
            mpdUrl = "https://cdn.example.com/manifest.mpd",
            xmlContent = mpd,
            preferAudio = false
        )
        val audioQualities = parser.probeDashQualities(
            mpdUrl = "https://cdn.example.com/manifest.mpd",
            xmlContent = mpd,
            preferAudio = true
        )
        assertEquals(1, videoQualities.size)
        assertEquals(3, audioQualities.size)
        assertTrue(MediaStreamParser.hasMultipleAudioLanguages(audioQualities))
        val codes = audioQualities.map { it.languageCode }.toSet()
        assertEquals(setOf("ru", "en", "ro"), codes)
    }

    @Test
    fun inspectDashManifest_ignoresImageStoryboardAndFlagsWidevineDrm() {
        val mpd = """
            <?xml version="1.0" encoding="utf-8"?>
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" mediaPresentationDuration="PT1H31M0S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video" height="960">
                  <ContentProtection schemeIdUri="urn:mpeg:dash:mp4protection:2011" value="cenc"/>
                  <ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"/>
                  <Representation id="v960" bandwidth="9102336" codecs="avc1.640028">
                    <BaseURL>video_960.mp4</BaseURL>
                  </Representation>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" contentType="audio" xml:lang="ru">
                  <ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"/>
                  <Representation id="a_ru" bandwidth="192000" codecs="mp4a.40.2">
                    <BaseURL>audio_ru.m4a</BaseURL>
                  </Representation>
                </AdaptationSet>
                <AdaptationSet mimeType="image/jpeg" contentType="image">
                  <Representation id="thumbs" bandwidth="80">
                    <BaseURL>storyboard.jpg</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val result = parser.inspectDashManifest(
            mpdUrl = "https://strm-playlists.kp.yandex.net/manifest.mpd",
            xmlContent = mpd
        )
        assertTrue(result is com.example.download.StreamInspectionResult.SingleStream)
        val single = result as com.example.download.StreamInspectionResult.SingleStream
        assertTrue(single.isDrmProtected)
        assertEquals("DRM", single.label)
        assertEquals(0L, single.bandwidthBps)
        assertEquals(0L, single.sizeBytes)
        assertEquals(5460.0, single.durationSec, 0.5)
    }

    @Test
    fun inspectDashManifest_inheritsAdaptationSetHeightAndComputesMultiGbMovieSize() {
        val mpd = """
            <?xml version="1.0" encoding="utf-8"?>
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" mediaPresentationDuration="PT1H30M0S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video" height="960">
                  <Representation id="v960" bandwidth="9102336" width="1920" codecs="avc1.640028">
                    <BaseURL>video_960.mp4</BaseURL>
                  </Representation>
                  <Representation id="v512" bandwidth="3825664" width="1024" height="512" codecs="avc1.4d401f">
                    <BaseURL>video_512.mp4</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val result = parser.inspectDashManifest(
            mpdUrl = "https://cdn.example.com/movie.mpd",
            xmlContent = mpd
        )
        assertTrue(result is com.example.download.StreamInspectionResult.MasterVariants)
        val mv = result as com.example.download.StreamInspectionResult.MasterVariants
        assertEquals(2, mv.variants.size)
        val top = mv.variants.first()
        assertEquals(960, top.height)
        assertEquals("960p", top.titleLabel)
        // 9,102,336 bps * 5400s / 8 = 6,144,076,800 bytes (~5.7 GiB / ~6.14 GB)
        assertTrue(top.contentLengthBytes > 6_000_000_000L)
    }

    @Test
    fun inspectDetectedStream_measuresRealVbrHlsSegmentsPlusPairedAudioInsteadOfPeakBandwidth() {
        // Simulate a ~114-minute movie (1140 * 6s = 6840s) with peak BANDWIDTH=9.1 Mbps (~7.2 GiB)
        // whose actual fMP4 video segments average 2.75 MB/6s (~3.1 GB total with 192k audio)
        val masterM3u8 = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Русский",LANGUAGE="ru",DEFAULT=YES,AUTOSELECT=YES,URI="https://cdn.example.com/audio_ru.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=9100000,RESOLUTION=1920x804,AUDIO="aud"
            https://cdn.example.com/video_804p.m3u8
        """.trimIndent()

        val videoChild = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-TARGETDURATION:6")
            appendLine("#EXT-X-MAP:URI=\"https://cdn.example.com/v_init.mp4\"")
            for (i in 0 until 1140) {
                appendLine("#EXTINF:6.0,")
                appendLine("https://cdn.example.com/v_seg_$i.m4s")
            }
            appendLine("#EXT-X-ENDLIST")
        }

        val audioChild = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-TARGETDURATION:6")
            appendLine("#EXT-X-MAP:URI=\"https://cdn.example.com/a_init.mp4\"")
            for (i in 0 until 1140) {
                appendLine("#EXTINF:6.0,")
                appendLine("https://cdn.example.com/a_seg_$i.m4s")
            }
            appendLine("#EXT-X-ENDLIST")
        }

        val interceptor = Interceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            when {
                url.endsWith("master.m3u8") -> Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(masterM3u8.toResponseBody("application/vnd.apple.mpegurl".toMediaType()))
                    .build()
                url.endsWith("video_804p.m3u8") -> Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(videoChild.toResponseBody("application/vnd.apple.mpegurl".toMediaType()))
                    .build()
                url.endsWith("audio_ru.m3u8") -> Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(audioChild.toResponseBody("application/vnd.apple.mpegurl".toMediaType()))
                    .build()
                url.contains("v_init.mp4") || url.contains("a_init.mp4") -> Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .header("Content-Length", "1024")
                    .body(ByteArray(0).toResponseBody("video/mp4".toMediaType()))
                    .build()
                url.contains("v_seg_") -> Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .header("Content-Length", "2750000")
                    .body(ByteArray(0).toResponseBody("video/mp4".toMediaType()))
                    .build()
                url.contains("a_seg_") -> Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .header("Content-Length", "144000")
                    .body(ByteArray(0).toResponseBody("audio/mp4".toMediaType()))
                    .build()
                else -> Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(404).message("Not Found")
                    .body(ByteArray(0).toResponseBody(null))
                    .build()
            }
        }
        val mockedParser = MediaStreamParser(OkHttpClient.Builder().addInterceptor(interceptor).build())
        val result = mockedParser.inspectDetectedStream("https://cdn.example.com/master.m3u8")
        assertTrue(result is StreamInspectionResult.MasterVariants)
        val mv = result as StreamInspectionResult.MasterVariants
        val videoOpt = mv.variants.first()
        assertTrue(videoOpt.isMeasuredSize)
        assertEquals(804, videoOpt.height)
        // Video (~3.135 GB decimal / 2.92 GiB) + Audio (~164 MB decimal / 156 MiB) = ~3.07 GiB (between 2.9 GiB and 3.4 GiB), NOT 7.2 GiB
        assertTrue(videoOpt.contentLengthBytes in 3_100_000_000L..3_650_000_000L)

        val qualityOpts = mockedParser.probeAvailableQualities("https://cdn.example.com/master.m3u8", preferAudio = false)
        assertEquals(videoOpt.contentLengthBytes, qualityOpts.first().contentLengthBytes)
    }

    @Test
    fun inspectDetectedStream_prefersAverageBandwidthWhenSegmentHeadUnavailable() {
        val masterM3u8 = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=9200000,AVERAGE-BANDWIDTH=3800000,RESOLUTION=1920x1080
            https://cdn.example.com/v1080.m3u8
        """.trimIndent()
        val child = buildString {
            appendLine("#EXTM3U")
            for (i in 0 until 600) {
                appendLine("#EXTINF:10.0,")
                appendLine("https://cdn.example.com/seg_$i.ts")
            }
            appendLine("#EXT-X-ENDLIST")
        }
        val interceptor = Interceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            when {
                url.endsWith("master.m3u8") -> Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(masterM3u8.toResponseBody("application/vnd.apple.mpegurl".toMediaType()))
                    .build()
                url.endsWith("v1080.m3u8") -> Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(child.toResponseBody("application/vnd.apple.mpegurl".toMediaType()))
                    .build()
                else -> Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(405).message("Method Not Allowed")
                    .body(ByteArray(0).toResponseBody(null))
                    .build()
            }
        }
        val mockedParser = MediaStreamParser(OkHttpClient.Builder().addInterceptor(interceptor).build())
        val result = mockedParser.inspectDetectedStream("https://cdn.example.com/master.m3u8")
        assertTrue(result is StreamInspectionResult.MasterVariants)
        val top = (result as StreamInspectionResult.MasterVariants).variants.first()
        assertEquals(3_800_000L, top.bandwidthBps)
        // 3,800,000 bps * 6000s / 8 = 2,850,000,000 bytes (NOT ~6.9e9 from peak BANDWIDTH=9200000)
        assertEquals(2_850_000_000L, top.contentLengthBytes)
    }

    @Test
    fun probeAvailableQualities_reusesCachedMeasurementsWithoutDuplicateNetworkCalls() {
        val networkCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val masterM3u8 = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Русский",LANGUAGE="ru",DEFAULT=YES,AUTOSELECT=YES,URI="https://cdn.example.com/a_ru.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=1280x720,AUDIO="aud"
            https://cdn.example.com/v_720.m3u8
        """.trimIndent()
        val mediaPlaylist = buildString {
            appendLine("#EXTM3U")
            for (i in 0 until 20) {
                appendLine("#EXTINF:5.0,")
                appendLine("https://cdn.example.com/seg_$i.ts")
            }
            appendLine("#EXT-X-ENDLIST")
        }
        val interceptor = Interceptor { chain ->
            networkCalls.incrementAndGet()
            val req = chain.request()
            val url = req.url.toString()
            when {
                url.endsWith("master.m3u8") -> Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(masterM3u8.toResponseBody("application/vnd.apple.mpegurl".toMediaType()))
                    .build()
                url.endsWith(".m3u8") -> Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(mediaPlaylist.toResponseBody("application/vnd.apple.mpegurl".toMediaType()))
                    .build()
                else -> Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .header("Content-Length", "1000000")
                    .body(ByteArray(0).toResponseBody("video/mp2t".toMediaType()))
                    .build()
            }
        }
        val mockedParser = MediaStreamParser(OkHttpClient.Builder().addInterceptor(interceptor).build())
        val first = mockedParser.inspectDetectedStream("https://cdn.example.com/master.m3u8")
        assertTrue(first is StreamInspectionResult.MasterVariants)
        val callsAfterFirst = networkCalls.get()
        assertTrue(callsAfterFirst > 0)

        val secondQualities = mockedParser.probeAvailableQualities("https://cdn.example.com/master.m3u8", preferAudio = false)
        val secondAudio = mockedParser.probeAvailableAudioTracks("https://cdn.example.com/master.m3u8")
        assertEquals(1, secondQualities.size)
        assertEquals(1, secondAudio.size)
        assertEquals(callsAfterFirst, networkCalls.get())
    }

    @Test
    fun collapseVideoOptionsForDisplay_filtersBySelectedAudioLanguageAcrossSeparateMasters() {
        val en1080 = com.example.download.StreamQualityOption(
            height = 1080,
            titleLabel = "1080p",
            bandwidthBps = 4_400_000L,
            targetUrl = "https://vs51.vcdn.biz/en/v1080.m3u8",
            formatTag = "1080p • m3u8",
            audioBitrateKbps = 64,
            audioLanguageLabel = "EN • English",
            languageCode = "en",
            isMuxedVideoSource = false
        )
        val ru1080 = com.example.download.StreamQualityOption(
            height = 1080,
            titleLabel = "1080p",
            bandwidthBps = 4_300_000L,
            targetUrl = "https://vs51.vcdn.biz/ru/v1080.m3u8",
            formatTag = "1080p • m3u8",
            audioBitrateKbps = 64,
            audioLanguageLabel = "RU • Русский",
            languageCode = "ru",
            isMuxedVideoSource = false
        )
        val lt1080 = com.example.download.StreamQualityOption(
            height = 1080,
            titleLabel = "1080p",
            bandwidthBps = 4_200_000L,
            targetUrl = "https://vs51.vcdn.biz/lt/v1080.m3u8",
            formatTag = "1080p • m3u8",
            audioBitrateKbps = 64,
            audioLanguageLabel = "LT • lietuvių kalba",
            languageCode = "lt",
            isMuxedVideoSource = false
        )
        val ruAudio = com.example.download.StreamQualityOption(
            height = 0,
            titleLabel = "RU • Русский",
            bandwidthBps = 64_000L,
            targetUrl = "https://vs51.vcdn.biz/ru/a64.m3u8",
            formatTag = "m3u8",
            audioBitrateKbps = 64,
            audioLanguageLabel = "RU • Русский",
            languageCode = "ru",
            isMuxedVideoSource = false
        )
        val roAudio = com.example.download.StreamQualityOption(
            height = 0,
            titleLabel = "RO • Română",
            bandwidthBps = 64_000L,
            targetUrl = "https://vs51.vcdn.biz/ro/a64.m3u8",
            formatTag = "m3u8",
            audioBitrateKbps = 64,
            audioLanguageLabel = "RO • Română",
            languageCode = "ro",
            isMuxedVideoSource = false
        )

        val collapsedRu = com.example.ui.MainViewModel.collapseVideoOptionsForDisplay(
            listOf(en1080, ru1080, lt1080),
            ruAudio
        )
        assertEquals(1, collapsedRu.size)
        assertEquals("ru", collapsedRu.first().languageCode)
        assertEquals("https://vs51.vcdn.biz/ru/v1080.m3u8", collapsedRu.first().targetUrl)

        // Single-master multi-audio fallback (no RO video variant exists) keeps highest shared video variant
        val collapsedFallback = com.example.ui.MainViewModel.collapseVideoOptionsForDisplay(
            listOf(en1080, ru1080),
            roAudio
        )
        assertEquals(1, collapsedFallback.size)
        assertEquals(1080, collapsedFallback.first().height)
    }

    @Test
    fun formatTreeUriDisplayName_formatsSdCardAndSubfolderPaths() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val sdRootLabel = com.example.download.MediaStoreSaver.formatTreeUriDisplayName(
            context = context,
            treeUriString = "content://com.android.externalstorage.documents/tree/9A1B-2C3D%3A",
            fallbackSdName = "Cartelă SD"
        )
        assertTrue(sdRootLabel != null && sdRootLabel.contains("Cartelă SD"))

        val sdMoviesLabel = com.example.download.MediaStoreSaver.formatTreeUriDisplayName(
            context = context,
            treeUriString = "content://com.android.externalstorage.documents/tree/9A1B-2C3D%3AMovies%2FFilms",
            fallbackSdName = "Cartelă SD"
        )
        assertTrue(sdMoviesLabel != null && sdMoviesLabel.endsWith("/Movies/Films"))

        val primaryLabel = com.example.download.MediaStoreSaver.formatTreeUriDisplayName(
            context = context,
            treeUriString = "content://com.android.externalstorage.documents/tree/primary%3ADownload",
            fallbackSdName = "Cartelă SD"
        )
        assertEquals("Download", primaryLabel)
    }
}
