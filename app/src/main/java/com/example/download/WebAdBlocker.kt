package com.example.download

import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream

object WebAdBlocker {

    private val SAFE_AUTH_OR_MEDIA_HOSTS = listOf(
        "passport.",
        "sso.",
        "oauth.",
        "login.",
        "accounts.google.",
        "smartcaptcha.",
        "captcha.",
        "recaptcha.",
        "hcaptcha.",
        "challenges.cloudflare.com",
        "strm.yandex",
        "strm-playlists.",
        "googlevideo.com"
    )

    private val AD_HOSTS = listOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "google-analytics.com",
        "googletagmanager.com",
        "googletagservices.com",
        "imasdk.googleapis.com",
        "pagead2.googlesyndication.com",
        "an.yandex.ru",
        "an.yandex.com",
        "mc.yandex.ru",
        "mc.yandex.com",
        "mc.yandex.by",
        "mc.yandex.kz",
        "ads.adfox.ru",
        "banners.adfox.ru",
        "adfox.ru",
        "adfox.yandex.ru",
        "bs.yandex.ru",
        "awaps.yandex.net",
        "awaps.yandex.ru",
        "adsdk.yandex.ru",
        "direct.yandex.ru",
        "direct.yandex.com",
        "yabs.yandex.ru",
        "ads.kinopoisk.ru",
        "yandexadexchange.net",
        "ads.vk.com",
        "ad.mail.ru",
        "rs.mail.ru",
        "r.mradx.net",
        "top-fwz1.mail.ru",
        "target.my.com",
        "adriver.ru",
        "adnxs.com",
        "criteo.com",
        "criteo.net",
        "taboola.com",
        "outbrain.com",
        "mgid.com",
        "marketgid.com",
        "adhigh.net",
        "betweendigital.com",
        "buzzoola.com",
        "hybrid.ai",
        "otm-r.com",
        "relap.io",
        "directadvert.ru",
        "lentainform.com",
        "smi2.ru",
        "scorecardresearch.com",
        "quantserve.com",
        "moatads.com",
        "amazon-adsystem.com",
        "pubmatic.com",
        "rubiconproject.com",
        "openx.net",
        "casalemedia.com",
        "smartadserver.com",
        "indexww.com",
        "bidswitch.net",
        "3lift.com",
        "sharethrough.com",
        "popads.net",
        "popcash.net",
        "propellerads.com",
        "exoclick.com",
        "juicyads.com",
        "trafficstars.com",
        "clickadu.com",
        "richads.com",
        "teasernet.com",
        "connect.facebook.net"
    )

    private val AD_URL_SUBSTRINGS = listOf(
        "yastatic.net/pcode/adfox",
        "yastatic.net/s3/home/direct",
        "yastatic.net/partner-code-bundles",
        "avatars.mds.yandex.net/get-direct",
        "avatars.mds.yandex.net/get-adfox",
        "avatars.mds.yandex.net/get-bs-",
        "avatars.mds.yandex.net/get-yabs",
        "avatars.mds.yandex.net/get-banner",
        "yandex.ru/ads/",
        "yandex.ru/an/",
        "yandex.ru/clck/",
        "yandex.ru/watch/",
        "facebook.com/tr?",
        "facebook.com/tr/",
        "/adfox/",
        "/pagead/",
        "/vast.xml",
        "/vast?",
        "/vpaid",
        "/preroll",
        "/midroll",
        "/postroll"
    )

    private val NON_AD_ASSET_EXTENSIONS = setOf(
        ".css", ".woff", ".woff2", ".ttf", ".svg", "favicon.ico"
    )

    private fun hostMatchesDomain(host: String, domain: String): Boolean {
        return host == domain || host.endsWith(".$domain")
    }

    fun isAdOrTrackerRequest(
        url: String,
        isMainFrame: Boolean,
        customIgnorePatterns: List<String> = emptyList()
    ): Boolean {
        if (isMainFrame) return false
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false

        val host = runCatching { Uri.parse(lower).host.orEmpty() }.getOrDefault("")
        if (SAFE_AUTH_OR_MEDIA_HOSTS.any { safe ->
                if (safe.endsWith(".")) host.startsWith(safe) || host.contains(".$safe")
                else hostMatchesDomain(host, safe) || host.contains(safe)
            }
        ) {
            return false
        }

        if (host.isNotBlank() && AD_HOSTS.any { domain -> hostMatchesDomain(host, domain) }) {
            return true
        }
        if (AD_URL_SUBSTRINGS.any { sub -> lower.contains(sub) }) {
            return true
        }
        return customIgnorePatterns.any { rawPattern ->
            val p = rawPattern.trim().lowercase()
            p.isNotBlank() &&
                p !in NON_AD_ASSET_EXTENSIONS &&
                !lower.endsWith(".m3u8") &&
                !lower.endsWith(".mpd") &&
                lower.contains(p)
        }
    }

    fun emptyAdBlockResponse(): WebResourceResponse {
        return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
    }

    val AD_BLOCK_JS: String = """
        (function() {
            try {
                if (!document.getElementById('__vdAdBlockStyle')) {
                    var style = document.createElement('style');
                    style.id = '__vdAdBlockStyle';
                    style.textContent = [
                        '[id^="yandex_rtb_"]',
                        '[id*="yandex_rtb"]',
                        '[class*="yandex_rtb"]',
                        '[id^="adfox_"]',
                        '[class*="adfox"]',
                        '.ya-direct',
                        'ins.adsbygoogle',
                        '[id^="google_ads_"]',
                        '[id^="div-gpt-ad"]',
                        'iframe[src*="an.yandex"]',
                        'iframe[src*="adfox"]',
                        'iframe[src*="doubleclick"]',
                        'iframe[src*="googlesyndication"]',
                        'iframe[src*="adriver"]',
                        '[data-testid*="banner-ad"]',
                        '[data-test-id*="ad-banner"]',
                        '[class*="AdBanner"]',
                        '[class*="ad-banner"]',
                        '[class*="BannerAd"]',
                        '[class*="PromoAd"]',
                        'a[href*="yabs.yandex"]',
                        'a[href*="an.yandex"]',
                        'a[href*="adfox.ru"]'
                    ].join(',') + '{display:none!important;visibility:hidden!important;width:0!important;height:0!important;pointer-events:none!important;}';
                    (document.head || document.documentElement).appendChild(style);
                }
            } catch(e) {}

            var exactAdLabelRe = /^(?:реклама|advertisement|sponsored|промо)(?:\s*[•·:]\s*.*)?${'$'}/i;
            var linkAdHostsRe = /(?:^|\/|\.)(?:an\.yandex|yabs\.yandex|adfox\.|ads\.adfox|doubleclick\.net|googlesyndication\.com|adservice\.google|adriver\.ru)/i;

            function hideNode(el) {
                if (!el || el.nodeType !== 1) return;
                if (el.getAttribute('data-vd-ad-hidden') === '1') return;
                el.setAttribute('data-vd-ad-hidden', '1');
                el.style.setProperty('display', 'none', 'important');
                el.style.setProperty('visibility', 'hidden', 'important');
                el.style.setProperty('pointer-events', 'none', 'important');
            }

            function findCohesiveAdContainer(startEl) {
                var vw = window.innerWidth || document.documentElement.clientWidth || 360;
                var vh = window.innerHeight || document.documentElement.clientHeight || 640;
                var cur = startEl;
                var best = startEl;
                for (var depth = 0; depth < 7 && cur && cur.nodeType === 1; depth++) {
                    var tag = cur.tagName;
                    if (tag === 'BODY' || tag === 'HTML' || tag === 'MAIN' || tag === 'HEADER' || tag === 'NAV' || tag === 'FORM') {
                        break;
                    }
                    if (cur.querySelector && cur.querySelector('video, audio, h1, input')) {
                        break;
                    }
                    var rect = cur.getBoundingClientRect ? cur.getBoundingClientRect() : null;
                    if (!rect) break;
                    if (rect.width > vw * 0.96 && rect.height > vh * 0.72) {
                        break;
                    }
                    var cls = (typeof cur.className === 'string' ? cur.className : '').toLowerCase();
                    var st = window.getComputedStyle ? window.getComputedStyle(cur) : null;
                    var isFloating = st && (st.position === 'fixed' || st.position === 'sticky' || st.position === 'absolute');
                    best = cur;
                    if (isFloating || cls.indexOf('ad') !== -1 || cls.indexOf('banner') !== -1 || cls.indexOf('direct') !== -1 || cls.indexOf('popup') !== -1 || cls.indexOf('promo') !== -1) {
                        if (rect.width >= 100 && rect.height >= 40) {
                            return cur;
                        }
                    }
                    cur = cur.parentElement;
                }
                return best;
            }

            function sweepAds() {
                try {
                    if (!document.body) return;
                    var candidates = document.body.querySelectorAll('span, div, p, a, button, label, strong');
                    for (var i = 0; i < candidates.length; i++) {
                        var el = candidates[i];
                        if (!el || el.getAttribute('data-vd-ad-hidden') === '1') continue;
                        if (el.childElementCount > 1) continue;
                        var txt = (el.textContent || '').replace(/\s+/g, ' ').trim();
                        if (!txt || txt.length > 28) continue;
                        if (exactAdLabelRe.test(txt)) {
                            var target = findCohesiveAdContainer(el);
                            if (target && target !== document.body && target !== document.documentElement) {
                                hideNode(target);
                            }
                        }
                    }
                    var adLinks = document.body.querySelectorAll('a[href]');
                    for (var j = 0; j < adLinks.length; j++) {
                        var a = adLinks[j];
                        var href = a.getAttribute('href') || '';
                        if (linkAdHostsRe.test(href)) {
                            var container = findCohesiveAdContainer(a);
                            if (container && container !== document.body && container !== document.documentElement) {
                                hideNode(container);
                            }
                        }
                    }
                } catch(e) {}
            }

            window.__vdAdBlockSweep = sweepAds;
            if (!window.__vdAdBlockInstalled) {
                window.__vdAdBlockInstalled = true;
                var timer = null;
                try {
                    var obs = new MutationObserver(function() {
                        if (timer) return;
                        timer = setTimeout(function() {
                            timer = null;
                            sweepAds();
                        }, 250);
                    });
                    obs.observe(document.documentElement || document.body, { childList: true, subtree: true });
                } catch(e) {}
                setInterval(sweepAds, 1800);
            }
            sweepAds();
        })();
    """.trimIndent()
}
