package com.example

import com.example.download.WebAdBlocker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WebAdBlockerTest {

    @Test
    fun blocksYandexAndGlobalAdRequestsButAllowsMainPagesAuthAndMedia() {
        assertTrue(WebAdBlocker.isAdOrTrackerRequest("https://an.yandex.ru/meta/12345", isMainFrame = false))
        assertTrue(WebAdBlocker.isAdOrTrackerRequest("https://ads.adfox.ru/2468/getCode", isMainFrame = false))
        assertTrue(WebAdBlocker.isAdOrTrackerRequest("https://yastatic.net/pcode/adfox/loader.js", isMainFrame = false))
        assertTrue(WebAdBlocker.isAdOrTrackerRequest("https://avatars.mds.yandex.net/get-direct/123/orig", isMainFrame = false))
        assertTrue(WebAdBlocker.isAdOrTrackerRequest("https://securepubads.g.doubleclick.net/gampad/ads", isMainFrame = false))

        assertFalse(WebAdBlocker.isAdOrTrackerRequest("https://www.kinopoisk.ru/film/1316601/", isMainFrame = true))
        assertFalse(WebAdBlocker.isAdOrTrackerRequest("https://passport.yandex.ru/auth?retpath=https://hd.kinopoisk.ru", isMainFrame = false))
        assertFalse(WebAdBlocker.isAdOrTrackerRequest("https://avatars.mds.yandex.net/get-kinopoisk-image/12345/orig", isMainFrame = false))
        assertFalse(WebAdBlocker.isAdOrTrackerRequest("https://strm-playlists.kp.yandex.net/vod/master.m3u8", isMainFrame = false))
        assertFalse(WebAdBlocker.isAdOrTrackerRequest("https://yastatic.net/s3/kinopoisk-frontend/app.css", isMainFrame = false, customIgnorePatterns = listOf(".css", "doubleclick.net")))

        assertFalse(
            WebAdBlocker.isAdOrTrackerRequest(
                url = "https://yandex.ru/an/count/abc123",
                isMainFrame = false,
                customIgnorePatterns = listOf("an.yandex.ru", "mc.yandex.ru"),
                pageUrl = "https://hd.kinopoisk.ru/film/12345"
            )
        )
        assertFalse(
            WebAdBlocker.isAdOrTrackerRequest(
                url = "https://yastatic.net/pcode/adfox/loader.js",
                isMainFrame = false,
                customIgnorePatterns = listOf("ads.adfox.ru"),
                pageUrl = "https://hd.kinopoisk.ru/film/12345"
            )
        )
        assertTrue(
            WebAdBlocker.isAdOrTrackerRequest(
                url = "https://an.yandex.ru/meta/12345",
                isMainFrame = false,
                pageUrl = "https://www.kinopoisk.ru/film/12345"
            )
        )
        assertTrue(WebAdBlocker.isAdOrTrackerRequest("https://ads.megogo.net/vast.xml", isMainFrame = false))
        assertTrue(WebAdBlocker.isAdOrTrackerRequest("https://megogo.net/v1/ads/preroll", isMainFrame = false))
        assertTrue(WebAdBlocker.isAdOrTrackerRequest("https://cdn.example.com/ad/vmap.xml", isMainFrame = false))
        assertFalse(WebAdBlocker.isAdOrTrackerRequest("https://vs51.vcdn.biz/c3/master.m3u8", isMainFrame = false))

        val defaultResp = WebAdBlocker.emptyAdBlockResponse()
        assertTrue(defaultResp.statusCode == 200)

        val vastResp = WebAdBlocker.emptyAdBlockResponse("https://ads.megogo.net/vast.xml")
        assertTrue(vastResp.statusCode == 200)
        assertTrue(vastResp.mimeType == "application/xml")
        val vastBody = vastResp.data.readBytes().toString(Charsets.UTF_8)
        assertTrue(vastBody.contains("<VAST"))

        val jsonResp = WebAdBlocker.emptyAdBlockResponse("https://an.yandex.ru/meta/12345")
        assertTrue(jsonResp.statusCode == 200)
        assertTrue(jsonResp.mimeType == "application/json")
        assertTrue(jsonResp.data.readBytes().toString(Charsets.UTF_8) == "{}")

        val jsResp = WebAdBlocker.emptyAdBlockResponse("https://yastatic.net/pcode/adfox/loader.js")
        assertTrue(jsResp.statusCode == 200)
        assertTrue(jsResp.mimeType == "application/javascript")

        // Auth, OAuth, and captcha flows must never be blocked
        assertTrue(WebAdBlocker.isAuthOrVerificationPage("https://megogo.net/new_auth?redirect=/ru"))
        assertTrue(WebAdBlocker.isAuthOrVerificationPage("https://accounts.google.com/o/oauth2/v2/auth"))
        assertFalse(WebAdBlocker.isAuthOrVerificationPage("https://megogo.net/ru/film/12345"))
        assertFalse(
            WebAdBlocker.isAdOrTrackerRequest(
                url = "https://connect.facebook.net/en_US/sdk.js",
                isMainFrame = false,
                customIgnorePatterns = listOf("connect.facebook.net", "googletagmanager.com"),
                pageUrl = "https://megogo.net/new_auth"
            )
        )
        assertFalse(
            WebAdBlocker.isAdOrTrackerRequest(
                url = "https://www.googletagmanager.com/gtm.js?id=GTM-123",
                isMainFrame = false,
                customIgnorePatterns = listOf("googletagmanager.com"),
                pageUrl = "https://accounts.google.com/v3/signin"
            )
        )
    }
}
