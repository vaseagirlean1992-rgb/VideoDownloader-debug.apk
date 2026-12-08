package com.example

import com.example.download.MediaStreamParser
import com.example.download.ParsedPlaylist
import okhttp3.OkHttpClient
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
}
