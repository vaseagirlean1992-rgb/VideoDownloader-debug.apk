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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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

    @Test
    fun parseHlsPlaylistText_propagatesMediaSequenceForAes128() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:6
            #EXT-X-MEDIA-SEQUENCE:42
            #EXT-X-KEY:METHOD=AES-128,URI="https://cdn.example.com/key.bin"
            #EXTINF:6.0,
            https://cdn.example.com/seg42.ts
            #EXTINF:6.0,
            https://cdn.example.com/seg43.ts
        """.trimIndent()

        val parsed = parser.parseHlsPlaylistText("https://cdn.example.com/list.m3u8", m3u8)
        assertTrue(parsed is ParsedPlaylist.HlsMedia)
        val hls = parsed as ParsedPlaylist.HlsMedia
        assertEquals(2, hls.segments.size)
        assertEquals(42, hls.segments[0].sequenceNumber)
        assertEquals(43, hls.segments[1].sequenceNumber)

        val key = ByteArray(16) { (it + 1).toByte() }
        val plaintext = "0123456789ABCDEFHelloHLSWorld!".toByteArray()
        val cipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
        val iv = ByteArray(16).apply { this[15] = 42.toByte() }
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(key, "AES"),
            javax.crypto.spec.IvParameterSpec(iv)
        )
        val encrypted = cipher.doFinal(plaintext)
        val decrypted = parser.decryptAes128(encrypted, key, null, hls.segments[0].sequenceNumber)
        assertEquals(String(plaintext), String(decrypted))
    }

    @Test
    fun mediaMuxerHelper_detectsEncryptedMp4BoxesAndSkipsClearMdat() {
        fun mp4Box(type: String, payload: ByteArray): ByteArray {
            val size = 8 + payload.size
            val out = ByteArray(size)
            out[0] = ((size ushr 24) and 0xFF).toByte()
            out[1] = ((size ushr 16) and 0xFF).toByte()
            out[2] = ((size ushr 8) and 0xFF).toByte()
            out[3] = (size and 0xFF).toByte()
            val t = type.toByteArray(Charsets.US_ASCII)
            System.arraycopy(t, 0, out, 4, 4)
            System.arraycopy(payload, 0, out, 8, payload.size)
            return out
        }

        val ftyp = mp4Box("ftyp", "isom\u0000\u0000\u0002\u0000isommp41".toByteArray(Charsets.US_ASCII))
        // Clear MP4 with "encv" literal inside mdat payload (must NOT false-positive)
        val clearStsdPayload = ByteArray(8) + mp4Box("avc1", ByteArray(16))
        val clearMoov = mp4Box("moov", mp4Box("trak", mp4Box("mdia", mp4Box("minf", mp4Box("stbl", mp4Box("stsd", clearStsdPayload))))))
        val clearMdat = mp4Box("mdat", "encvsinf".toByteArray(Charsets.US_ASCII) + ByteArray(64))

        val clearFile = kotlin.io.path.createTempFile("clear_test", ".mp4").toFile()
        val encFile = kotlin.io.path.createTempFile("enc_test", ".mp4").toFile()
        try {
            clearFile.writeBytes(ftyp + clearMoov + clearMdat)
            assertTrue(com.example.download.MediaMuxerHelper.looksLikeMp4File(clearFile))
            assertTrue(!com.example.download.MediaMuxerHelper.containsEncryptedMp4Track(clearFile))

            val encStsdPayload = ByteArray(8) + mp4Box("encv", mp4Box("sinf", ByteArray(8)))
            val encMoov = mp4Box("moov", mp4Box("trak", mp4Box("mdia", mp4Box("minf", mp4Box("stbl", mp4Box("stsd", encStsdPayload))))))
            encFile.writeBytes(ftyp + encMoov + mp4Box("mdat", ByteArray(64)))
            assertTrue(com.example.download.MediaMuxerHelper.containsEncryptedMp4Track(encFile))
        } finally {
            clearFile.delete()
            encFile.delete()
        }
    }

    @Test
    fun mediaMuxerHelper_detectsTsSyncOffsetAcrossDisguisedHeaders() {
        val tsPackets = ByteArray(188 * 3).apply {
            this[0] = 0x47
            this[188] = 0x47
            this[376] = 0x47
        }
        assertEquals(0, com.example.download.MediaMuxerHelper.findMpegTsSyncOffset(tsPackets))

        val pngPrefix = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00)
        val disguised = pngPrefix + tsPackets
        assertEquals(pngPrefix.size, com.example.download.MediaMuxerHelper.findMpegTsSyncOffset(disguised))

        val largePngPrefix = ByteArray(16 * 1024).apply {
            this[0] = 0x89.toByte()
            this[1] = 0x50
            this[2] = 0x4E
            this[3] = 0x47
        }
        val largeDisguised = largePngPrefix + tsPackets
        assertEquals(largePngPrefix.size, com.example.download.MediaMuxerHelper.findMpegTsSyncOffset(largeDisguised))

        val htmlBytes = "<!DOCTYPE html><html><body>403 Forbidden</body></html>".toByteArray()
        assertEquals(-1, com.example.download.MediaMuxerHelper.findMpegTsSyncOffset(htmlBytes))
    }

    @Test
    fun mediaMuxerHelper_compareSourceAndUriHeadTail_detectsCorruptionAndTruncation() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val src = kotlin.io.path.createTempFile("src_vid", ".mp4").toFile()
        val dstOk = kotlin.io.path.createTempFile("dst_ok", ".mp4").toFile()
        val dstCorruptMid = kotlin.io.path.createTempFile("dst_bad_mid", ".mp4").toFile()
        val dstCorruptTail = kotlin.io.path.createTempFile("dst_bad_tail", ".mp4").toFile()
        val dstTruncated = kotlin.io.path.createTempFile("dst_trunc", ".mp4").toFile()
        try {
            val payload = ByteArray(128 * 1024) { idx -> ((idx * 31) and 0xFF).toByte() }
            src.writeBytes(payload)

            dstOk.writeBytes(payload)
            assertEquals(
                null,
                com.example.download.MediaMuxerHelper.compareSourceAndUriHeadTail(
                    context,
                    src,
                    android.net.Uri.fromFile(dstOk)
                )
            )

            // Corrupt only the middle of the file (~50%), leaving first 4 KB and last 4 KB completely intact
            val corruptMid = payload.copyOf()
            val midStart = (corruptMid.size / 2) - 256
            for (i in midStart until (midStart + 512)) {
                corruptMid[i] = (corruptMid[i].toInt() xor 0x55).toByte()
            }
            dstCorruptMid.writeBytes(corruptMid)
            val midErr = com.example.download.MediaMuxerHelper.compareSourceAndUriHeadTail(
                context,
                src,
                android.net.Uri.fromFile(dstCorruptMid)
            )
            assertTrue("Expected mid-file corruption error, got null", midErr != null)

            val corruptTail = payload.copyOf()
            for (i in (corruptTail.size - 512) until corruptTail.size) {
                corruptTail[i] = 0
            }
            dstCorruptTail.writeBytes(corruptTail)
            val tailErr = com.example.download.MediaMuxerHelper.compareSourceAndUriHeadTail(
                context,
                src,
                android.net.Uri.fromFile(dstCorruptTail)
            )
            assertTrue("Expected tail mismatch error, got null", tailErr != null)

            dstTruncated.writeBytes(payload.copyOf(8192))
            val truncErr = com.example.download.MediaMuxerHelper.compareSourceAndUriHeadTail(
                context,
                src,
                android.net.Uri.fromFile(dstTruncated)
            )
            assertTrue("Expected truncation error, got null", truncErr != null)
        } finally {
            src.delete()
            dstOk.delete()
            dstCorruptMid.delete()
            dstCorruptTail.delete()
            dstTruncated.delete()
        }
    }

    @Test
    fun mediaStoreSaver_classifiesExternalVsPhoneUrisCorrectly() {
        assertTrue(
            !com.example.download.MediaStoreSaver.isExternalStorageUri(
                "/storage/emulated/0/Movies/movie.mp4",
                null
            )
        )
        assertTrue(
            !com.example.download.MediaStoreSaver.isExternalStorageUri(
                null,
                "content://media/external_primary/video/media/42"
            )
        )
        assertTrue(
            !com.example.download.MediaStoreSaver.isExternalStorageUri(
                null,
                "content://com.android.externalstorage.documents/document/primary%3AMovies%2Fmovie.mp4"
            )
        )
        assertTrue(
            com.example.download.MediaStoreSaver.isExternalStorageUri(
                null,
                "content://media/9016-4ef8/video/media/7"
            )
        )
        assertTrue(
            com.example.download.MediaStoreSaver.isExternalStorageUri(
                null,
                "content://com.android.externalstorage.documents/tree/9016-4EF8%3A/document/9016-4EF8%3Amovie.mp4"
            )
        )
    }

    @Test
    fun mediaMuxerHelper_validatesLargeMp4Co64VsStcoOverflow() {
        fun mp4Box(type: String, payload: ByteArray): ByteArray {
            val size = 8 + payload.size
            val out = ByteArray(size)
            out[0] = ((size ushr 24) and 0xFF).toByte()
            out[1] = ((size ushr 16) and 0xFF).toByte()
            out[2] = ((size ushr 8) and 0xFF).toByte()
            out[3] = (size and 0xFF).toByte()
            System.arraycopy(type.toByteArray(Charsets.US_ASCII), 0, out, 4, 4)
            System.arraycopy(payload, 0, out, 8, payload.size)
            return out
        }

        val largeOffset = 4_300_000_000L
        val mdatLen = largeOffset - 24L
        val ftyp = mp4Box("ftyp", "isom\u0000\u0000\u0002\u0000isommp41".toByteArray(Charsets.US_ASCII))
        val mdatHdr = ByteArray(16).apply {
            this[3] = 1
            System.arraycopy("mdat".toByteArray(Charsets.US_ASCII), 0, this, 4, 4)
            for (b in 0..7) {
                this[8 + b] = ((mdatLen ushr ((7 - b) * 8)) and 0xFF).toByte()
            }
        }
        val stcoMoov = mp4Box("moov", mp4Box("trak", mp4Box("mdia", mp4Box("minf", mp4Box("stbl", mp4Box("stco", ByteArray(8)))))))
        val co64Moov = mp4Box("moov", mp4Box("trak", mp4Box("mdia", mp4Box("minf", mp4Box("stbl", mp4Box("co64", ByteArray(8)))))))

        val badFile = kotlin.io.path.createTempFile("bad_4gb", ".mp4").toFile()
        val okFile = kotlin.io.path.createTempFile("ok_4gb", ".mp4").toFile()
        try {
            java.io.RandomAccessFile(badFile, "rw").use { raf ->
                raf.write(ftyp)
                raf.write(mdatHdr)
                raf.seek(ftyp.size + mdatLen)
                raf.write(stcoMoov)
                val totalLen = raf.length()
                assertTrue(totalLen > 0xFFFFFFFFL)
                assertTrue(!com.example.download.MediaMuxerHelper.hasValidLargeMp4ContainerForLength(raf, totalLen))
            }

            java.io.RandomAccessFile(okFile, "rw").use { raf ->
                raf.write(ftyp)
                raf.write(mdatHdr)
                raf.seek(ftyp.size + mdatLen)
                raf.write(co64Moov)
                val totalLen = raf.length()
                assertTrue(totalLen > 0xFFFFFFFFL)
                assertTrue(com.example.download.MediaMuxerHelper.hasValidLargeMp4ContainerForLength(raf, totalLen))
            }
        } finally {
            badFile.delete()
            okFile.delete()
        }
    }

    @Test
    fun resolveBrowserInputUrl_searchesKeywordsAndNormalizesDomains() {
        assertEquals(
            "https://www.google.com/search?q=viju",
            MediaStreamParser.resolveBrowserInputUrl("viju")
        )
        assertEquals(
            "https://www.google.com/search?q=viju+filme+online",
            MediaStreamParser.resolveBrowserInputUrl("viju filme online")
        )
        assertEquals(
            "https://viju.am/movies/123",
            MediaStreamParser.resolveBrowserInputUrl("viju.am/movies/123")
        )
        assertEquals(
            "https://hd.kinopoisk.ru",
            MediaStreamParser.resolveBrowserInputUrl("https://hd.kinopoisk.ru")
        )
        assertEquals(
            "http://192.168.1.5:8080/video",
            MediaStreamParser.resolveBrowserInputUrl("192.168.1.5:8080/video")
        )
    }

    @Test
    fun mediaMuxerHelper_moveMoovToFrontFastStart_shiftsStcoAndMovesMoovBeforeMdat() {
        fun be32(v: Int): ByteArray = byteArrayOf(
            ((v ushr 24) and 0xFF).toByte(),
            ((v ushr 16) and 0xFF).toByte(),
            ((v ushr 8) and 0xFF).toByte(),
            (v and 0xFF).toByte()
        )
        fun mp4Box(type: String, payload: ByteArray): ByteArray {
            return be32(8 + payload.size) + type.toByteArray(Charsets.US_ASCII) + payload
        }
        fun readUInt32At(bytes: ByteArray, offset: Int): Long {
            return ((bytes[offset].toLong() and 0xFF) shl 24) or
                ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
                ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
                (bytes[offset + 3].toLong() and 0xFF)
        }

        val ftyp = mp4Box("ftyp", "isom\u0000\u0000\u0002\u0000isommp41".toByteArray(Charsets.US_ASCII))
        val free = mp4Box("free", ByteArray(16))
        val sampleChunk0 = "CHUNK_ZERO_PAYLOAD".toByteArray(Charsets.US_ASCII)
        val sampleChunk1 = "CHUNK_ONE_PAYLOAD!".toByteArray(Charsets.US_ASCII)
        val mdatPayload = ByteArray(20) + sampleChunk0 + ByteArray(25) + sampleChunk1 + ByteArray(10)
        val mdat = mp4Box("mdat", mdatPayload)

        val oldMdatDataStart = ftyp.size + free.size + 8
        val oldOff0 = oldMdatDataStart + 20
        val oldOff1 = oldMdatDataStart + 20 + sampleChunk0.size + 25
        val stcoPayload = ByteArray(4) + be32(2) + be32(oldOff0) + be32(oldOff1)
        val moov = mp4Box(
            "moov",
            mp4Box("mvhd", ByteArray(32)) +
                mp4Box("trak", mp4Box("mdia", mp4Box("minf", mp4Box("stbl", mp4Box("stco", stcoPayload)))))
        )

        val tmpDir = kotlin.io.path.createTempDirectory("faststart_test").toFile()
        val mp4File = java.io.File(tmpDir, "movie.mp4")
        try {
            mp4File.writeBytes(ftyp + free + mdat + moov)
            val moved = com.example.download.MediaMuxerHelper.moveMoovToFrontFastStart(mp4File, tmpDir)
            assertTrue("Expected moveMoovToFrontFastStart to return true", moved)

            val out = mp4File.readBytes()
            // Top-level order must now be ftyp -> moov -> mdat (with free removed)
            assertEquals("ftyp", String(out, 4, 4, Charsets.US_ASCII))
            val moovPos = readUInt32At(out, 0).toInt()
            assertEquals("moov", String(out, moovPos + 4, 4, Charsets.US_ASCII))
            val moovSize = readUInt32At(out, moovPos).toInt()
            val mdatPos = moovPos + moovSize
            assertEquals("mdat", String(out, mdatPos + 4, 4, Charsets.US_ASCII))
            assertEquals(ftyp.size + moov.size + mdat.size, out.size)

            // Find stco inside rewritten moov and confirm offsets point to exact chunk payloads
            val moovSlice = String(out, moovPos, moovSize, Charsets.ISO_8859_1)
            val stcoIdx = moovPos + moovSlice.indexOf("stco") - 4
            assertTrue(stcoIdx > moovPos)
            val entryCount = readUInt32At(out, stcoIdx + 12).toInt()
            assertEquals(2, entryCount)
            val newOff0 = readUInt32At(out, stcoIdx + 16).toInt()
            val newOff1 = readUInt32At(out, stcoIdx + 20).toInt()
            assertEquals("CHUNK_ZERO_PAYLOAD", String(out, newOff0, sampleChunk0.size, Charsets.US_ASCII))
            assertEquals("CHUNK_ONE_PAYLOAD!", String(out, newOff1, sampleChunk1.size, Charsets.US_ASCII))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun mediaMuxerHelper_transformMoovForFastStart_upgradesStcoToCo64Near4GbAndShiftsCo64() {
        fun be32(v: Long): ByteArray = byteArrayOf(
            ((v ushr 24) and 0xFF).toByte(),
            ((v ushr 16) and 0xFF).toByte(),
            ((v ushr 8) and 0xFF).toByte(),
            (v and 0xFF).toByte()
        )
        fun be64(v: Long): ByteArray = byteArrayOf(
            ((v ushr 56) and 0xFF).toByte(),
            ((v ushr 48) and 0xFF).toByte(),
            ((v ushr 40) and 0xFF).toByte(),
            ((v ushr 32) and 0xFF).toByte(),
            ((v ushr 24) and 0xFF).toByte(),
            ((v ushr 16) and 0xFF).toByte(),
            ((v ushr 8) and 0xFF).toByte(),
            (v and 0xFF).toByte()
        )
        fun mp4Box(type: String, payload: ByteArray): ByteArray {
            return be32(8L + payload.size) + type.toByteArray(Charsets.US_ASCII) + payload
        }
        fun readUInt32At(bytes: ByteArray, offset: Int): Long {
            return ((bytes[offset].toLong() and 0xFF) shl 24) or
                ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
                ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
                (bytes[offset + 3].toLong() and 0xFF)
        }
        fun readInt64At(bytes: ByteArray, offset: Int): Long {
            return ((bytes[offset].toLong() and 0xFF) shl 56) or
                ((bytes[offset + 1].toLong() and 0xFF) shl 48) or
                ((bytes[offset + 2].toLong() and 0xFF) shl 40) or
                ((bytes[offset + 3].toLong() and 0xFF) shl 32) or
                ((bytes[offset + 4].toLong() and 0xFF) shl 24) or
                ((bytes[offset + 5].toLong() and 0xFF) shl 16) or
                ((bytes[offset + 6].toLong() and 0xFF) shl 8) or
                (bytes[offset + 7].toLong() and 0xFF)
        }

        // Case (a): stco entry near 4 GiB crosses 0xFFFFFFFFL once moov moves before mdat -> upgrades to co64
        val stcoNearMax = 0xFFFFFFF0L
        val stcoPayload = ByteArray(4) + be32(2L) + be32(1024L) + be32(stcoNearMax)
        val moovWithStco = mp4Box(
            "moov",
            mp4Box("trak", mp4Box("mdia", mp4Box("minf", mp4Box("stbl", mp4Box("stco", stcoPayload)))))
        )
        val patchedUpgraded = com.example.download.MediaMuxerHelper.transformMoovForFastStart(
            moovBytes = moovWithStco,
            moovHeaderSize = 8,
            ftypLen = 32L,
            oldMdatStart = 48L // after skipping 16-byte free + shifting forward by newMoovSize
        )!!
        assertEquals(moovWithStco.size + 8, patchedUpgraded.size)
        assertEquals(patchedUpgraded.size.toLong(), readUInt32At(patchedUpgraded, 0))
        // Walk box hierarchy to ensure every parent container grew by +8 bytes and stco became co64
        val trakPos = 8
        assertEquals("trak", String(patchedUpgraded, trakPos + 4, 4, Charsets.US_ASCII))
        assertEquals(patchedUpgraded.size.toLong() - 8L, readUInt32At(patchedUpgraded, trakPos))
        val stblPos = 8 + 8 + 8 + 8
        assertEquals("stbl", String(patchedUpgraded, stblPos + 4, 4, Charsets.US_ASCII))
        val co64Pos = stblPos + 8
        assertEquals("co64", String(patchedUpgraded, co64Pos + 4, 4, Charsets.US_ASCII))
        val expectedShift = (32L + patchedUpgraded.size) - 48L
        assertEquals(1024L + expectedShift, readInt64At(patchedUpgraded, co64Pos + 16))
        assertEquals(stcoNearMax + expectedShift, readInt64At(patchedUpgraded, co64Pos + 24))
        assertTrue(readInt64At(patchedUpgraded, co64Pos + 24) > 0xFFFFFFFFL)

        // Case (b): existing co64 past 4.3 GB preserves co64 and shifts 64-bit offsets cleanly
        val over4GbOffset = 4_450_000_000L
        val co64Payload = ByteArray(4) + be32(2L) + be64(4096L) + be64(over4GbOffset)
        val moovWithCo64 = mp4Box(
            "moov",
            mp4Box("trak", mp4Box("mdia", mp4Box("minf", mp4Box("stbl", mp4Box("co64", co64Payload)))))
        )
        val patchedCo64 = com.example.download.MediaMuxerHelper.transformMoovForFastStart(
            moovBytes = moovWithCo64,
            moovHeaderSize = 8,
            ftypLen = 32L,
            oldMdatStart = 48L
        )!!
        assertEquals(moovWithCo64.size, patchedCo64.size)
        val shiftCo64 = (32L + patchedCo64.size) - 48L
        assertEquals("co64", String(patchedCo64, co64Pos + 4, 4, Charsets.US_ASCII))
        assertEquals(4096L + shiftCo64, readInt64At(patchedCo64, co64Pos + 16))
        assertEquals(over4GbOffset + shiftCo64, readInt64At(patchedCo64, co64Pos + 24))
    }

    @Test
    fun parseHlsPlaylistText_parsesDiscontinuityAndSequenceTags() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:6
            #EXT-X-DISCONTINUITY-SEQUENCE:2
            #EXTINF:5.0,
            https://cdn.example.com/ad_0.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:6.0,
            https://cdn.example.com/main_0.ts
            #EXTINF:6.0,
            https://cdn.example.com/main_1.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:4.0,
            https://cdn.example.com/outro_0.ts
        """.trimIndent()

        val parsed = parser.parseHlsPlaylistText("https://cdn.example.com/playlist.m3u8", m3u8)
        assertTrue(parsed is ParsedPlaylist.HlsMedia)
        val segs = (parsed as ParsedPlaylist.HlsMedia).segments
        assertEquals(4, segs.size)
        assertEquals(2, segs[0].discontinuitySequence)
        assertEquals(3, segs[1].discontinuitySequence)
        assertEquals(3, segs[2].discontinuitySequence)
        assertEquals(4, segs[3].discontinuitySequence)
    }

    @Test
    fun mp4FormatHelper_parsesH264SpsCropAndSanitizesVideoFormat() {
        class BitWriter {
            private val bytes = java.io.ByteArrayOutputStream()
            private var cur = 0
            private var bitCount = 0

            fun writeBit(b: Int) {
                cur = (cur shl 1) or (b and 1)
                bitCount++
                if (bitCount == 8) {
                    bytes.write(cur)
                    cur = 0
                    bitCount = 0
                }
            }

            fun writeBits(v: Int, count: Int) {
                for (i in (count - 1) downTo 0) {
                    writeBit((v ushr i) and 1)
                }
            }

            fun writeUe(v: Int) {
                val codeNum = v + 1
                val bits = 32 - Integer.numberOfLeadingZeros(codeNum)
                for (i in 0 until (bits - 1)) writeBit(0)
                writeBits(codeNum, bits)
            }

            fun finishWithRbspTrailing(): ByteArray {
                writeBit(1)
                while (bitCount != 0) writeBit(0)
                return bytes.toByteArray()
            }
        }

        fun buildSpsNal(
            profileIdc: Int,
            mbWidthMinus1: Int,
            mbHeightMinus1: Int,
            cropTopUnits: Int,
            cropBottomUnits: Int
        ): ByteArray {
            val bw = BitWriter()
            bw.writeBits(0x67, 8) // nal_unit_type = 7 (SPS)
            bw.writeBits(profileIdc, 8)
            bw.writeBits(0x00, 8) // constraint flags
            bw.writeBits(40, 8) // level 4.0
            bw.writeUe(0) // seq_parameter_set_id
            if (profileIdc == 100) {
                bw.writeUe(1) // chroma_format_idc = 1 (4:2:0)
                bw.writeUe(0) // bit_depth_luma_minus8
                bw.writeUe(0) // bit_depth_chroma_minus8
                bw.writeBit(0) // qpprime_y_zero_transform_bypass_flag
                bw.writeBit(0) // seq_scaling_matrix_present_flag
            }
            bw.writeUe(0) // log2_max_frame_num_minus4
            bw.writeUe(0) // pic_order_cnt_type
            bw.writeUe(4) // log2_max_pic_order_cnt_lsb_minus4
            bw.writeUe(4) // max_num_ref_frames
            bw.writeBit(0) // gaps_in_frame_num_value_allowed_flag
            bw.writeUe(mbWidthMinus1)
            bw.writeUe(mbHeightMinus1)
            bw.writeBit(1) // frame_mbs_only_flag
            bw.writeBit(1) // direct_8x8_inference_flag
            val hasCrop = cropTopUnits > 0 || cropBottomUnits > 0
            bw.writeBit(if (hasCrop) 1 else 0)
            if (hasCrop) {
                bw.writeUe(0) // left
                bw.writeUe(0) // right
                bw.writeUe(cropTopUnits)
                bw.writeUe(cropBottomUnits)
            }
            bw.writeBit(0) // vui_parameters_present_flag
            return bw.finishWithRbspTrailing()
        }

        // 1920x804 CinemaScope encoded inside 1920x816 coded MBs (bottom crop 6 * 2 = 12px)
        val spsBottomCrop = buildSpsNal(profileIdc = 100, mbWidthMinus1 = 119, mbHeightMinus1 = 50, cropTopUnits = 0, cropBottomUnits = 6)
        val annexB = byteArrayOf(0, 0, 0, 1) + spsBottomCrop
        val parsedAnnexB = com.example.download.Mp4FormatAndTimingHelper.parseH264SpsCropInfo(annexB)
        assertTrue(parsedAnnexB != null)
        assertEquals(1920, parsedAnnexB!!.codedWidth)
        assertEquals(816, parsedAnnexB.codedHeight)
        assertEquals(1920, parsedAnnexB.croppedWidth)
        assertEquals(804, parsedAnnexB.croppedHeight)
        assertEquals(12, parsedAnnexB.cropBottomPx)

        // Wrap same SPS in avcC record and verify identical result
        val avcC = byteArrayOf(
            0x01, 0x64, 0x00, 0x28, 0xFF.toByte(), 0xE1.toByte(),
            ((spsBottomCrop.size ushr 8) and 0xFF).toByte(),
            (spsBottomCrop.size and 0xFF).toByte()
        ) + spsBottomCrop
        val parsedAvcC = com.example.download.Mp4FormatAndTimingHelper.parseH264SpsCropInfo(avcC)
        assertEquals(parsedAnnexB, parsedAvcC)

        // 1920x804 with TOP crop = 12px (cropTopUnits = 6) — top-edge padding scenario
        val spsTopCrop = buildSpsNal(profileIdc = 100, mbWidthMinus1 = 119, mbHeightMinus1 = 50, cropTopUnits = 6, cropBottomUnits = 0)
        val parsedTop = com.example.download.Mp4FormatAndTimingHelper.parseH264SpsCropInfo(spsTopCrop)!!
        assertEquals(1920, parsedTop.croppedWidth)
        assertEquals(804, parsedTop.croppedHeight)
        assertEquals(12, parsedTop.cropTopPx)
        assertEquals(0, parsedTop.cropBottomPx)

        // MediaFormat sanitization fixes coded 816 height + strips raw crop/stride & stale coded display-height
        val rawFmt = android.media.MediaFormat.createVideoFormat(android.media.MediaFormat.MIMETYPE_VIDEO_AVC, 1920, 816).apply {
            setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(annexB))
            setInteger("crop-left", 0)
            setInteger("crop-top", 12)
            setInteger("crop-right", 1919)
            setInteger("crop-bottom", 815)
            setInteger("stride", 1920)
            setInteger("slice-height", 816)
            setInteger("display-width", 1920)
            setInteger("display-height", 816)
        }
        val cleanFmt = com.example.download.Mp4FormatAndTimingHelper.inspectAndSanitizeVideoFormat(rawFmt)
        assertEquals(1920, cleanFmt.getInteger(android.media.MediaFormat.KEY_WIDTH))
        assertEquals(804, cleanFmt.getInteger(android.media.MediaFormat.KEY_HEIGHT))
        assertTrue(!cleanFmt.containsKey("crop-top"))
        assertTrue(!cleanFmt.containsKey("stride"))
        assertTrue(!cleanFmt.containsKey("slice-height"))
        assertTrue(!cleanFmt.containsKey("display-height"))
    }

    @Test
    fun mp4FormatHelper_computeInitialTrackShifts_alignsBFrameAndLeadAudioWithoutClamping() {
        // Shared clock within 2s: B-frame min video = 1_166_667us, audio = 1_120_000us (I-frame was 1_250_000us)
        val (vShiftShared, aShiftShared) = com.example.download.Mp4FormatAndTimingHelper.computeInitialTrackShifts(
            vMinPtsUs = 1_166_667L,
            aMinPtsUs = 1_120_000L
        )
        assertEquals(aShiftShared, vShiftShared)
        assertEquals(250_000L, 1_120_000L + aShiftShared)
        assertEquals(296_667L, 1_166_667L + vShiftShared)

        // Separate timeline origins > 2s apart: align both independently to 250_000us
        val (vShiftIndep, aShiftIndep) = com.example.download.Mp4FormatAndTimingHelper.computeInitialTrackShifts(
            vMinPtsUs = 10_000_000L,
            aMinPtsUs = 500_000L
        )
        assertEquals(250_000L, 10_000_000L + vShiftIndep)
        assertEquals(250_000L, 500_000L + aShiftIndep)
    }

    @Test
    fun mp4FormatHelper_repairVideoTimingInMoovIfNeeded_reconstructsExactCttsAndEdts() {
        fun be32(v: Long): ByteArray = byteArrayOf(
            ((v ushr 24) and 0xFF).toByte(),
            ((v ushr 16) and 0xFF).toByte(),
            ((v ushr 8) and 0xFF).toByte(),
            (v and 0xFF).toByte()
        )
        fun mp4Box(type: String, payload: ByteArray): ByteArray {
            return be32(8L + payload.size) + type.toByteArray(Charsets.US_ASCII) + payload
        }
        fun readU32(b: ByteArray, off: Int): Long =
            ((b[off].toLong() and 0xFF) shl 24) or
                ((b[off + 1].toLong() and 0xFF) shl 16) or
                ((b[off + 2].toLong() and 0xFF) shl 8) or
                (b[off + 3].toLong() and 0xFF)

        // 8 samples in decode order (24fps -> ~41,667us per frame) with B-frame pyramid reordering
        val intendedPtsUs = longArrayOf(
            250_000L, // I0 (display 0)
            416_667L, // P4 (display 4)
            333_333L, // B2 (display 2)
            291_667L, // B1 (display 1)
            375_000L, // B3 (display 3)
            583_333L, // P8 (display 8)
            500_000L, // B6 (display 6)
            458_333L  // B5 (display 5)
        )

        val mvhd = mp4Box("mvhd", ByteArray(12) + be32(1000L) + be32(500L) + ByteArray(80))
        val tkhd = mp4Box("tkhd", ByteArray(20) + be32(500L) + ByteArray(60))
        val hdlr = mp4Box("hdlr", ByteArray(8) + "vide".toByteArray(Charsets.US_ASCII) + ByteArray(12))
        val mdhd = mp4Box("mdhd", ByteArray(12) + be32(90000L) + be32(30000L) + ByteArray(4))
        val clampedStts = mp4Box("stts", ByteArray(4) + be32(1L) + be32(8L) + be32(1L))
        val stsz = mp4Box("stsz", ByteArray(8) + be32(8L) + ByteArray(8 * 4))
        val stco = mp4Box("stco", ByteArray(4) + be32(1L) + be32(1024L))
        val stbl = mp4Box("stbl", clampedStts + stsz + stco)
        val minf = mp4Box("minf", stbl)
        val mdia = mp4Box("mdia", mdhd + hdlr + minf)
        val trak = mp4Box("trak", tkhd + mdia)
        val moov = mp4Box("moov", mvhd + trak)

        val patched = com.example.download.MediaMuxerHelper.transformMoovForFastStart(
            moovBytes = moov,
            moovHeaderSize = 8,
            ftypLen = 28L,
            oldMdatStart = 64L,
            videoIntendedPtsUs = intendedPtsUs,
            forceRepairCtts = true
        )!!

        // Locate ctts, stts, and elst in the patched moov
        val patchedIso = String(patched, Charsets.ISO_8859_1)
        val sttsIdx = patchedIso.indexOf("stts") - 4
        val cttsIdx = patchedIso.indexOf("ctts") - 4
        val elstIdx = patchedIso.indexOf("elst") - 4
        assertTrue("Expected stts box", sttsIdx > 0)
        assertTrue("Expected ctts box", cttsIdx > 0)
        assertTrue("Expected elst box", elstIdx > 0)

        // Expand stts -> per-sample DTS in 90kHz ticks
        val sttsCount = readU32(patched, sttsIdx + 12).toInt()
        val dtsTicks = ArrayList<Long>()
        var curDts = 0L
        for (i in 0 until sttsCount) {
            val cnt = readU32(patched, sttsIdx + 16 + i * 8)
            val delta = readU32(patched, sttsIdx + 20 + i * 8)
            assertTrue(delta > 0L)
            repeat(cnt.toInt()) {
                dtsTicks.add(curDts)
                curDts += delta
            }
        }
        assertEquals(8, dtsTicks.size)

        // Expand ctts -> per-sample unsigned offset
        val cttsCount = readU32(patched, cttsIdx + 12).toInt()
        val cttsOffsets = ArrayList<Long>()
        for (i in 0 until cttsCount) {
            val cnt = readU32(patched, cttsIdx + 16 + i * 8)
            val off = readU32(patched, cttsIdx + 20 + i * 8)
            repeat(cnt.toInt()) {
                cttsOffsets.add(off)
            }
        }
        assertEquals(8, cttsOffsets.size)

        // Read elst media_time (mdhd 90kHz ticks)
        val elstMediaTime = readU32(patched, elstIdx + 20)

        val originUs = intendedPtsUs.min()
        for (i in 0 until 8) {
            val reconstructedPtsUs = ((dtsTicks[i] + cttsOffsets[i] - elstMediaTime) * 1_000_000.0) / 90_000.0
            val expectedRelativeUs = (intendedPtsUs[i] - originUs).toDouble()
            assertEquals(
                "Sample $i PTS mismatch",
                expectedRelativeUs,
                reconstructedPtsUs,
                50.0
            )
        }
    }

    private fun runTool(vararg cmd: String): Pair<Int, String> {
        val pb = ProcessBuilder(*cmd)
        pb.redirectErrorStream(true)
        val proc = pb.start()
        val out = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        return code to out
    }

    @Test
    fun media3Remuxer_hlsTsWithBFramesCroppedHeightAndDiscontinuity_preservesExactSyncAndFastStart() {
        val ffmpeg = java.io.File("/usr/bin/ffmpeg")
        val ffprobe = java.io.File("/usr/bin/ffprobe")
        org.junit.Assume.assumeTrue(ffmpeg.exists() && ffprobe.exists())

        val workDir = java.nio.file.Files.createTempDirectory("m3_hls_ts_test").toFile()
        try {
            val seg1 = java.io.File(workDir, "seg_000.ts")
            val seg2 = java.io.File(workDir, "seg_001.ts")

            // Segment 1: non-mod16 640x364 video with B-frames + 48kHz AAC, starting at PTS ~10s
            val (c1, o1) = runTool(
                ffmpeg.absolutePath, "-y",
                "-f", "lavfi", "-i", "testsrc2=size=640x364:rate=24:duration=2.0",
                "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=2.0",
                "-c:v", "libx264", "-profile:v", "high", "-bf", "3", "-g", "24", "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-b:a", "128k",
                "-output_ts_offset", "10.0",
                "-f", "mpegts", seg1.absolutePath
            )
            assertEquals("ffmpeg seg1 failed: $o1", 0, c1)

            // Segment 2: discontinuity reset back to PTS 0s
            val (c2, o2) = runTool(
                ffmpeg.absolutePath, "-y",
                "-f", "lavfi", "-i", "testsrc2=size=640x364:rate=24:duration=2.0",
                "-f", "lavfi", "-i", "sine=frequency=660:sample_rate=48000:duration=2.0",
                "-c:v", "libx264", "-profile:v", "high", "-bf", "3", "-g", "24", "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-b:a", "128k",
                "-output_ts_offset", "0.0",
                "-f", "mpegts", seg2.absolutePath
            )
            assertEquals("ffmpeg seg2 failed: $o2", 0, c2)

            val (outFile, ext) = com.example.download.MediaMuxerHelper.mergeSegmentsToOutput(
                segmentFiles = listOf(seg1, seg2),
                initSegmentFile = null,
                workDir = workDir,
                wantAudioOnly = false,
                segmentDiscontinuities = listOf(0, 1)
            )
            assertEquals("mp4", ext)
            assertTrue(outFile.exists() && outFile.length() > 1024L)

            // Verify FastStart layout by walking top-level MP4 boxes: moov appears before mdat
            val fileBytes = outFile.readBytes()
            var pos = 0L
            var moovPos = -1L
            var mdatPos = -1L
            while (pos + 8L <= fileBytes.size.toLong()) {
                val off = pos.toInt()
                val size32 = ((fileBytes[off].toLong() and 0xFF) shl 24) or
                    ((fileBytes[off + 1].toLong() and 0xFF) shl 16) or
                    ((fileBytes[off + 2].toLong() and 0xFF) shl 8) or
                    (fileBytes[off + 3].toLong() and 0xFF)
                val boxType = String(fileBytes, off + 4, 4, Charsets.ISO_8859_1)
                if (boxType == "moov" && moovPos < 0L) moovPos = pos
                if (boxType == "mdat" && mdatPos < 0L) mdatPos = pos
                val boxSize = if (size32 == 1L && pos + 16L <= fileBytes.size.toLong()) {
                    ((fileBytes[off + 8].toLong() and 0xFF) shl 56) or
                        ((fileBytes[off + 9].toLong() and 0xFF) shl 48) or
                        ((fileBytes[off + 10].toLong() and 0xFF) shl 40) or
                        ((fileBytes[off + 11].toLong() and 0xFF) shl 32) or
                        ((fileBytes[off + 12].toLong() and 0xFF) shl 24) or
                        ((fileBytes[off + 13].toLong() and 0xFF) shl 16) or
                        ((fileBytes[off + 14].toLong() and 0xFF) shl 8) or
                        (fileBytes[off + 15].toLong() and 0xFF)
                } else size32
                if (boxSize < 8L) break
                pos += boxSize
            }
            assertTrue("Expected moov before mdat (moov=$moovPos, mdat=$mdatPos)", moovPos > 0L && mdatPos > moovPos)

            // Verify stream count, visible cropped dimensions (640x364), and A/V sync via ffprobe
            val (pc, pOut) = runTool(
                ffprobe.absolutePath, "-v", "error",
                "-show_entries", "stream=codec_type,codec_name,width,height,sample_rate,duration",
                "-of", "default=noprint_wrappers=1",
                outFile.absolutePath
            )
            assertEquals("ffprobe failed: $pOut", 0, pc)
            assertTrue("Expected h264 640x364 in ffprobe:\n$pOut", pOut.contains("width=640") && pOut.contains("height=364"))
            assertTrue("Expected aac 48000 in ffprobe:\n$pOut", pOut.contains("codec_name=aac") && pOut.contains("sample_rate=48000"))

            val durations = Regex("duration=([0-9.]+)").findAll(pOut).map { it.groupValues[1].toDouble() }.toList()
            assertEquals("Expected 2 stream durations:\n$pOut", 2, durations.size)
            assertTrue("Expected ~4.0s durations, got $durations", durations.all { it in 3.8..4.3 })
            assertTrue("A/V duration drift too high: $durations", kotlin.math.abs(durations[0] - durations[1]) < 0.12)

            // Verify B-frame reordering offsets (pts != dts) exist in packets
            val (kc, kOut) = runTool(
                ffprobe.absolutePath, "-v", "error",
                "-select_streams", "v:0",
                "-show_entries", "packet=pts,dts",
                "-of", "csv=p=0",
                "-read_intervals", "%+#24",
                outFile.absolutePath
            )
            assertEquals(0, kc)
            val hasReorderedBFrames = kOut.lines().any { line ->
                val parts = line.trim().split(',')
                parts.size == 2 && parts[0].toLongOrNull() != null && parts[1].toLongOrNull() != null && parts[0] != parts[1]
            }
            assertTrue("Expected valid B-frame PTS/DTS composition offsets (ctts), got:\n$kOut", hasReorderedBFrames)

            // Decode every frame with ffmpeg to verify zero macroblock/bitstream errors
            val (dc, dOut) = runTool(ffmpeg.absolutePath, "-v", "error", "-i", outFile.absolutePath, "-f", "null", "-")
            assertEquals("Decode errors found: $dOut", 0, dc)
            assertTrue("Expected clean stderr from decode, got: $dOut", dOut.isBlank())
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun media3Remuxer_segmentedFmp4VideoAndSeparateAudio_preservesAlignmentAndSync() {
        val ffmpeg = java.io.File("/usr/bin/ffmpeg")
        val ffprobe = java.io.File("/usr/bin/ffprobe")
        org.junit.Assume.assumeTrue(ffmpeg.exists() && ffprobe.exists())

        val workDir = java.nio.file.Files.createTempDirectory("m3_fmp4_test").toFile()
        try {
            val vFull = java.io.File(workDir, "v_fmp4.mp4")
            val aFull = java.io.File(workDir, "a_fmp4.mp4")

            val (vc, vo) = runTool(
                ffmpeg.absolutePath, "-y",
                "-f", "lavfi", "-i", "testsrc2=size=640x364:rate=24:duration=3.0",
                "-c:v", "libx264", "-bf", "2", "-g", "24", "-pix_fmt", "yuv420p",
                "-movflags", "+frag_keyframe+empty_moov+default_base_moof",
                "-output_ts_offset", "5.0",
                vFull.absolutePath
            )
            assertEquals("ffmpeg fmp4 video failed: $vo", 0, vc)

            val (ac, ao) = runTool(
                ffmpeg.absolutePath, "-y",
                "-f", "lavfi", "-i", "sine=frequency=523:sample_rate=48000:duration=3.0",
                "-c:a", "aac", "-b:a", "128k",
                "-movflags", "+frag_keyframe+empty_moov+default_base_moof",
                "-output_ts_offset", "5.0",
                aFull.absolutePath
            )
            assertEquals("ffmpeg fmp4 audio failed: $ao", 0, ac)

            // Split fMP4 into [init(ftyp+moov), seg1(moof+mdat...)] to exercise segmented fMP4 path
            fun splitFmp4(src: java.io.File, prefix: String): Pair<java.io.File, List<java.io.File>> {
                val raw = src.readBytes()
                val firstMoof = String(raw, Charsets.ISO_8859_1).indexOf("moof") - 4
                assertTrue("Expected moof in ${src.name}", firstMoof > 8)
                val initF = java.io.File(workDir, "${prefix}_init.mp4").apply { writeBytes(raw.copyOfRange(0, firstMoof)) }
                val segF = java.io.File(workDir, "${prefix}_seg0.m4s").apply { writeBytes(raw.copyOfRange(firstMoof, raw.size)) }
                return initF to listOf(segF)
            }

            val (vInit, vSegs) = splitFmp4(vFull, "v")
            val (aInit, aSegs) = splitFmp4(aFull, "a")

            val (outFile, ext) = com.example.download.MediaMuxerHelper.mergeSegmentsToOutput(
                segmentFiles = vSegs,
                initSegmentFile = vInit,
                workDir = workDir,
                wantAudioOnly = false,
                audioSegmentFiles = aSegs,
                audioInitSegmentFile = aInit
            )
            assertEquals("mp4", ext)
            assertTrue(outFile.exists() && outFile.length() > 1024L)

            val (pc, pOut) = runTool(
                ffprobe.absolutePath, "-v", "error",
                "-show_entries", "stream=codec_type,codec_name,width,height,duration",
                "-of", "default=noprint_wrappers=1",
                outFile.absolutePath
            )
            assertEquals("ffprobe failed: $pOut", 0, pc)
            val durations = Regex("duration=([0-9.]+)").findAll(pOut).map { it.groupValues[1].toDouble() }.toList()
            assertEquals("Expected 2 tracks:\n$pOut", 2, durations.size)
            assertTrue("Expected ~3.0s durations, got $durations", durations.all { it in 2.8..3.3 })
            assertTrue("A/V duration drift too high: $durations", kotlin.math.abs(durations[0] - durations[1]) < 0.12)

            val (dc, dOut) = runTool(ffmpeg.absolutePath, "-v", "error", "-i", outFile.absolutePath, "-f", "null", "-")
            assertEquals("Decode errors found: $dOut", 0, dc)
            assertTrue("Expected clean stderr from decode, got: $dOut", dOut.isBlank())
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun media3Remuxer_sanitizeAnnexBToAvcc_inPlace4ByteAndCopy3ByteWithFillerStrip() {
        // 1) Pure 4-byte start codes (SPS + IDR) -> rewritten IN-PLACE with zero allocation
        val fourByte = byteArrayOf(
            0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1E,
            0, 0, 0, 1, 0x65, 0x11, 0x22, 0x33, 0x44
        )
        val res4 = com.example.download.Media3Remuxer.sanitizeAnnexBToAvcc(fourByte, "video/avc")
        assertNotNull(res4)
        assertSame("Expected zero-copy in-place rewrite for 4-byte start codes", fourByte, res4!!.first)
        assertEquals(androidx.media3.common.C.BUFFER_FLAG_KEY_FRAME, res4.second)
        assertArrayEquals(
            byteArrayOf(
                0, 0, 0, 4, 0x67, 0x42, 0x00, 0x1E,
                0, 0, 0, 5, 0x65, 0x11, 0x22, 0x33, 0x44
            ),
            res4.first
        )

        // 2) Mixed 3-byte start code + H.264 Filler NAL (0x0C) + non-IDR slice (0x41)
        val mixed = byteArrayOf(
            0, 0, 1, 0x0C, 0xFF.toByte(), 0x80.toByte(),
            0, 0, 1, 0x41, 0x9A.toByte(), 0x02
        )
        val resMixed = com.example.download.Media3Remuxer.sanitizeAnnexBToAvcc(mixed, "video/avc")
        assertNotNull(resMixed)
        assertEquals(0, resMixed!!.second)
        assertArrayEquals(
            byteArrayOf(0, 0, 0, 3, 0x41, 0x9A.toByte(), 0x02),
            resMixed.first
        )

        // 3) HEVC IRAP (BLA_W_LP = 16 -> 0x20) + FD_NUT (38 -> 0x4C) stripped
        val hevc = byteArrayOf(
            0, 0, 0, 1, 0x4C, 0x01, 0xFF.toByte(),
            0, 0, 1, 0x20, 0x01, 0xAA.toByte(), 0xBB.toByte()
        )
        val resHevc = com.example.download.Media3Remuxer.sanitizeAnnexBToAvcc(hevc, "video/hevc")
        assertNotNull(resHevc)
        assertEquals(androidx.media3.common.C.BUFFER_FLAG_KEY_FRAME, resHevc!!.second)
        assertArrayEquals(
            byteArrayOf(0, 0, 0, 4, 0x20, 0x01, 0xAA.toByte(), 0xBB.toByte()),
            resHevc.first
        )

        // 4) Filler-only sample returns null
        val fillerOnly = byteArrayOf(0, 0, 0, 1, 0x0C, 0xFF.toByte(), 0x80.toByte())
        assertNull(com.example.download.Media3Remuxer.sanitizeAnnexBToAvcc(fillerOnly, "video/avc"))
    }

    @Test
    fun media3Remuxer_inPlaceMoovRelocation_handlesRemainderExactFitAndOverflow() {
        fun makeBox(type: String, payloadSize: Int, fill: Byte): ByteArray {
            val total = 8 + payloadSize
            val b = ByteArray(total) { fill }
            b[0] = (total ushr 24).toByte()
            b[1] = (total ushr 16).toByte()
            b[2] = (total ushr 8).toByte()
            b[3] = total.toByte()
            for (i in 0 until 4) b[4 + i] = type[i].code.toByte()
            return b
        }

        val dir = java.nio.file.Files.createTempDirectory("m3_moov_reloc").toFile()
        try {
            // Case 1: free (64) > moov (24) with remainder 40 >= 8
            val f1 = java.io.File(dir, "rem.mp4")
            val ftyp = makeBox("ftyp", 12, 1)
            val free64 = makeBox("free", 56, 0)
            val mdat = makeBox("mdat", 100, 7)
            val moov24 = makeBox("moov", 16, 9)
            f1.writeBytes(ftyp + free64 + mdat + moov24)
            assertTrue(com.example.download.Media3Remuxer.tryMoveMoovIntoLeadingFreeBoxInPlace(f1))
            val out1 = f1.readBytes()
            assertEquals(ftyp.size + free64.size + mdat.size, out1.size)
            assertEquals("moov", String(out1, ftyp.size + 4, 4, Charsets.US_ASCII))
            assertEquals("free", String(out1, ftyp.size + moov24.size + 4, 4, Charsets.US_ASCII))
            val remSize = ((out1[ftyp.size + moov24.size].toInt() and 0xFF) shl 24) or
                ((out1[ftyp.size + moov24.size + 1].toInt() and 0xFF) shl 16) or
                ((out1[ftyp.size + moov24.size + 2].toInt() and 0xFF) shl 8) or
                (out1[ftyp.size + moov24.size + 3].toInt() and 0xFF)
            assertEquals(40, remSize)
            assertEquals("mdat", String(out1, ftyp.size + free64.size + 4, 4, Charsets.US_ASCII))

            // Case 2: exact fit free (24) == moov (24)
            val f2 = java.io.File(dir, "exact.mp4")
            val free24 = makeBox("free", 16, 0)
            f2.writeBytes(ftyp + free24 + mdat + moov24)
            assertTrue(com.example.download.Media3Remuxer.tryMoveMoovIntoLeadingFreeBoxInPlace(f2))
            val out2 = f2.readBytes()
            assertEquals(ftyp.size + free24.size + mdat.size, out2.size)
            assertEquals("moov", String(out2, ftyp.size + 4, 4, Charsets.US_ASCII))
            assertEquals("mdat", String(out2, ftyp.size + moov24.size + 4, 4, Charsets.US_ASCII))

            // Case 3: overflow free (16) < moov (24) -> returns false, leaves file untouched
            val f3 = java.io.File(dir, "overflow.mp4")
            val free16 = makeBox("free", 8, 0)
            val orig3 = ftyp + free16 + mdat + moov24
            f3.writeBytes(orig3)
            assertFalse(com.example.download.Media3Remuxer.tryMoveMoovIntoLeadingFreeBoxInPlace(f3))
            assertArrayEquals(orig3, f3.readBytes())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun media3Remuxer_multiSegment60sHlsTs_remuxesFastAndStreamable() {
        val ffmpeg = java.io.File("/usr/bin/ffmpeg")
        val ffprobe = java.io.File("/usr/bin/ffprobe")
        org.junit.Assume.assumeTrue(ffmpeg.exists() && ffprobe.exists())

        val workDir = java.nio.file.Files.createTempDirectory("m3_perf_test").toFile()
        try {
            val playlist = java.io.File(workDir, "prog.m3u8")
            val (ec, eOut) = runTool(
                ffmpeg.absolutePath, "-y",
                "-f", "lavfi", "-i", "color=c=blue:s=320x180:r=24:d=60",
                "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=60",
                "-c:v", "libx264", "-preset", "ultrafast", "-bf", "2", "-g", "48", "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-b:a", "64k",
                "-f", "hls", "-hls_time", "2", "-hls_list_size", "0",
                "-hls_segment_filename", java.io.File(workDir, "seg_%03d.ts").absolutePath,
                playlist.absolutePath
            )
            assertEquals("ffmpeg hls encode failed: $eOut", 0, ec)
            val segs = workDir.listFiles { f -> f.name.startsWith("seg_") && f.name.endsWith(".ts") }
                ?.sortedBy { it.name }
                .orEmpty()
            assertTrue("Expected ~30 segments, got ${segs.size}", segs.size >= 25)

            val outMp4 = java.io.File(workDir, "out_60s.mp4")
            val startNs = System.nanoTime()
            val stats = com.example.download.Media3Remuxer.remuxTsSegmentsToMp4(
                segmentFiles = segs,
                outputMp4 = outMp4,
                includeEmbeddedAudio = true
            )
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            assertTrue("Remux failed: $stats", stats.success)
            assertTrue("Expected >= 1400 video frames, got ${stats.videoSamples}", stats.videoSamples >= 1400)
            assertTrue("Expected >= 2700 audio frames, got ${stats.audioSamples}", stats.audioSamples >= 2700)
            assertTrue("60s remux took too long: ${elapsedMs}ms", elapsedMs < 15_000L)

            // Verify moov sits right after ftyp (relocated in-place before mdat)
            val head = outMp4.inputStream().use { it.readNBytes(64) }
            assertEquals("ftyp", String(head, 4, 4, Charsets.US_ASCII))
            val ftypSize = ((head[0].toInt() and 0xFF) shl 24) or
                ((head[1].toInt() and 0xFF) shl 16) or
                ((head[2].toInt() and 0xFF) shl 8) or
                (head[3].toInt() and 0xFF)
            assertEquals("Expected moov immediately after ftyp", "moov", String(head, ftypSize + 4, 4, Charsets.US_ASCII))

            val (pc, pOut) = runTool(
                ffprobe.absolutePath, "-v", "error",
                "-show_entries", "stream=codec_type,duration",
                "-of", "default=noprint_wrappers=1",
                outMp4.absolutePath
            )
            assertEquals("ffprobe failed: $pOut", 0, pc)
            val durations = Regex("duration=([0-9.]+)").findAll(pOut).map { it.groupValues[1].toDouble() }.toList()
            assertEquals("Expected 2 tracks:\n$pOut", 2, durations.size)
            assertTrue("A/V drift too high on 60s stream: $durations", kotlin.math.abs(durations[0] - durations[1]) < 0.15)
        } finally {
            workDir.deleteRecursively()
        }
    }
}



