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
        "auth.",
        "signin.",
        "accounts.google.",
        "apis.google.",
        "appleid.apple.",
        "id.vk.",
        "oauth.vk.",
        "connect.ok.ru",
        "oauth.mail.ru",
        "smartcaptcha.",
        "captcha.",
        "recaptcha.",
        "hcaptcha.",
        "challenges.cloudflare.com",
        "turnstile.",
        "strm.yandex",
        "strm-playlists.",
        "vcdn.biz",
        "googlevideo.com"
    )

    private val AUTH_ONLY_HOST_MARKERS = listOf(
        "passport.",
        "sso.",
        "oauth.",
        "login.",
        "auth.",
        "signin.",
        "accounts.google.",
        "apis.google.",
        "appleid.apple.",
        "id.vk.",
        "oauth.vk.",
        "connect.ok.ru",
        "oauth.mail.ru",
        "smartcaptcha.",
        "captcha.",
        "recaptcha.",
        "hcaptcha.",
        "challenges.cloudflare.com",
        "turnstile."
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
        "an.yandex.net",
        "ads.kinopoisk.ru",
        "ads.megogo.net",
        "ad.megogo.net",
        "ads-api.megogo.net",
        "adv.megogo.net",
        "vast.megogo.net",
        "yandexadexchange.net",
        "ads.vk.com",
        "ad.mail.ru",
        "rs.mail.ru",
        "r.mradx.net",
        "top-fwz1.mail.ru",
        "target.my.com",
        "adriver.ru",
        "ad.adriver.ru",
        "content.adriver.ru",
        "videonow.ru",
        "nativeroll.tv",
        "viads.ru",
        "moe.video",
        "pladform.ru",
        "digitaltarget.ru",
        "dsp-rambler.ru",
        "ad.rambler.ru",
        "getintent.com",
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
        "yastatic.net/pcode/video",
        "yastatic.net/s3/home/direct",
        "avatars.mds.yandex.net/get-direct",
        "avatars.mds.yandex.net/get-adfox",
        "avatars.mds.yandex.net/get-bs-",
        "avatars.mds.yandex.net/get-yabs",
        "avatars.mds.yandex.net/get-banner",
        "yandex.ru/ads/",
        "yandex.ru/an/",
        "megogo.net/p/ads",
        "megogo.net/ads/",
        "megogo.net/v1/ads",
        "megogo.net/v2/ads",
        "facebook.com/tr?",
        "facebook.com/tr/",
        "/adfox/",
        "/pagead/",
        "/vast.xml",
        "/vast?",
        "/vast/",
        "/vmap.xml",
        "/vmap?",
        "/vmap/",
        "/ad_vast",
        "/adtag",
        "/ad_tag",
        "/vpaid",
        "/preroll",
        "/midroll",
        "/postroll"
    )

    private val VIDEO_PLAYER_PAGE_HOSTS = listOf(
        "hd.kinopoisk.ru",
        "ott-widget.kinopoisk.ru",
        "runtime.video.cloud.yandex.net"
    )

    private val NON_AD_ASSET_EXTENSIONS = setOf(
        ".css", ".woff", ".woff2", ".ttf", ".svg", "favicon.ico"
    )

    private fun hostMatchesDomain(host: String, domain: String): Boolean {
        return host == domain || host.endsWith(".$domain")
    }

    fun isVideoPlayerPage(pageUrl: String?): Boolean {
        if (pageUrl.isNullOrBlank()) return false
        val lower = pageUrl.lowercase()
        val host = runCatching { Uri.parse(lower).host.orEmpty() }.getOrDefault("")
        if (host.isBlank()) return false
        return VIDEO_PLAYER_PAGE_HOSTS.any { hostMatchesDomain(host, it) } ||
            lower.contains("/video_ext") ||
            lower.contains("/videoembed") ||
            lower.contains("/play/embed")
    }

    fun isAuthOrVerificationPage(pageUrl: String?): Boolean {
        if (pageUrl.isNullOrBlank()) return false
        val lower = pageUrl.lowercase()
        val parsed = runCatching { Uri.parse(lower) }.getOrNull() ?: return false
        val host = parsed.host.orEmpty()
        val path = parsed.path.orEmpty()
        if (host.isNotBlank() && AUTH_ONLY_HOST_MARKERS.any { marker ->
                if (marker.endsWith(".")) host.startsWith(marker) || host.contains(".$marker")
                else hostMatchesDomain(host, marker) || host.contains(marker)
            }
        ) {
            return true
        }
        return path.startsWith("/new_auth") ||
            path.contains("/new_auth") ||
            path.startsWith("/auth") ||
            path.contains("/auth/") ||
            path.startsWith("/oauth") ||
            path.contains("/oauth/") ||
            path.startsWith("/login") ||
            path.contains("/login/") ||
            path.startsWith("/signin") ||
            path.startsWith("/sign-in") ||
            path.startsWith("/sso") ||
            path.contains("/sso/")
    }

    fun isAdOrTrackerRequest(
        url: String,
        isMainFrame: Boolean,
        customIgnorePatterns: List<String> = emptyList(),
        pageUrl: String? = null
    ): Boolean {
        if (isMainFrame) return false
        if (isAuthOrVerificationPage(pageUrl) || isAuthOrVerificationPage(url)) return false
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

        // Dedicated OTT/streaming video players (e.g. hd.kinopoisk.ru) rely on Yandex player SDK,
        // VAST/ad-pod initialization, and telemetry responses; blocking those stalls playback on a spinner.
        if (isVideoPlayerPage(pageUrl)) {
            if (hostMatchesDomain(host, "yandex.ru") ||
                hostMatchesDomain(host, "yandex.com") ||
                hostMatchesDomain(host, "yandex.net") ||
                hostMatchesDomain(host, "yastatic.net") ||
                hostMatchesDomain(host, "adfox.ru") ||
                hostMatchesDomain(host, "kinopoisk.ru") ||
                lower.contains("/vast") ||
                lower.contains("/vpaid") ||
                lower.contains("/preroll") ||
                lower.contains("/midroll") ||
                lower.contains("/postroll")
            ) {
                return false
            }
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

    fun emptyAdBlockResponse(url: String? = null): WebResourceResponse {
        val lower = url.orEmpty().lowercase()
        val (mime, body) = when {
            lower.contains("vast") || lower.contains("vmap") || lower.contains(".xml") ->
                "application/xml" to "<?xml version=\"1.0\" encoding=\"UTF-8\"?><VAST version=\"3.0\"/>"
            lower.contains(".js") || lower.contains("callback=") ->
                "application/javascript" to "/* blocked */"
            lower.contains("/meta") || lower.contains("getcode") || lower.contains("json") ->
                "application/json" to "{}"
            else ->
                "text/plain" to ""
        }
        return WebResourceResponse(
            mime,
            "utf-8",
            200,
            "OK",
            mapOf("Access-Control-Allow-Origin" to "*"),
            ByteArrayInputStream(body.toByteArray(Charsets.UTF_8))
        )
    }

    val AD_BLOCK_JS: String = """
        (function() {
            try {
                var pageHost = (window.location && window.location.hostname || '').toLowerCase();
                if (pageHost === 'hd.kinopoisk.ru' || pageHost.endsWith('.hd.kinopoisk.ru') ||
                    pageHost === 'ott-widget.kinopoisk.ru' || pageHost.endsWith('.ott-widget.kinopoisk.ru')) {
                    return;
                }
            } catch(e) {}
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
                        '[class*="BannerAd"]',
                        '[class*="PromoAd"]',
                        'a[href*="yabs.yandex"]',
                        'a[href*="an.yandex"]',
                        'a[href*="adfox.ru"]'
                    ].join(',') + '{display:none!important;visibility:hidden!important;width:0!important;height:0!important;pointer-events:none!important;}';
                    (document.head || document.documentElement).appendChild(style);
                }
            } catch(e) {}

            var exactAdLabelRe = /^(?:реклама|advertisement|sponsored)(?:\s*[•·:]\s*.*)?${'$'}/i;
            var linkAdHostsRe = /(?:^|\/|\.)(?:an\.yandex|yabs\.yandex|adfox\.|ads\.adfox|doubleclick\.net|googlesyndication\.com|adservice\.google|adriver\.ru)/i;
            var adClassWordRe = /\b(?:ad|ads|advert|advertisement|adfox|adbanner|yandex_rtb)\b|BannerAd|PromoAd|AdBanner/i;
            var didBlockAd = false;

            function hideNode(el) {
                if (!el || el.nodeType !== 1) return;
                if (el === document.body || el === document.documentElement) return;
                if (el.getAttribute('data-vd-ad-hidden') === '1') return;
                el.setAttribute('data-vd-ad-hidden', '1');
                el.style.setProperty('display', 'none', 'important');
                el.style.setProperty('visibility', 'hidden', 'important');
                el.style.setProperty('pointer-events', 'none', 'important');
                didBlockAd = true;
            }

            function tryClickCloseButton(container) {
                try {
                    if (!container || !container.querySelectorAll) return;
                    var btns = container.querySelectorAll('button, [role="button"], a');
                    for (var i = 0; i < btns.length; i++) {
                        var b = btns[i];
                        if (b.getAttribute('data-vd-closed') === '1') continue;
                        var aria = (b.getAttribute('aria-label') || '').toLowerCase();
                        var cls = (typeof b.className === 'string' ? b.className : '').toLowerCase();
                        var txt = (b.textContent || '').trim();
                        if (aria.indexOf('закры') !== -1 || aria.indexOf('close') !== -1 ||
                            cls.indexOf('close') !== -1 || txt === '×' || txt === '✕' || txt === '✖') {
                            b.setAttribute('data-vd-closed', '1');
                            b.click();
                            return;
                        }
                    }
                } catch(e) {}
            }

            function findCohesiveAdContainer(startEl) {
                var vw = window.innerWidth || document.documentElement.clientWidth || 360;
                var vh = window.innerHeight || document.documentElement.clientHeight || 640;
                var cur = startEl;
                var best = startEl;
                for (var depth = 0; depth < 6 && cur && cur.nodeType === 1; depth++) {
                    var tag = cur.tagName;
                    if (tag === 'BODY' || tag === 'HTML' || tag === 'MAIN' || tag === 'HEADER' || tag === 'NAV' || tag === 'FORM' || tag === 'ARTICLE') {
                        break;
                    }
                    if (cur.id === '__next' || cur.id === 'root' || cur.id === 'app') {
                        break;
                    }
                    if (cur.querySelector && cur.querySelector('video, audio, h1, input, main, nav')) {
                        break;
                    }
                    var rect = cur.getBoundingClientRect ? cur.getBoundingClientRect() : null;
                    if (!rect) break;
                    if (rect.width > vw * 0.94 && rect.height > vh * 0.68) {
                        break;
                    }
                    var cls = typeof cur.className === 'string' ? cur.className : '';
                    var st = window.getComputedStyle ? window.getComputedStyle(cur) : null;
                    var isFloating = st && (st.position === 'fixed' || st.position === 'sticky' || st.position === 'absolute');
                    best = cur;
                    if (isFloating || adClassWordRe.test(cls)) {
                        if (rect.width >= 100 && rect.height >= 40) {
                            return cur;
                        }
                    }
                    cur = cur.parentElement;
                }
                return best;
            }

            function cleanupEmptyFixedBackdropsAndUnlockScroll() {
                try {
                    if (!document.body || !didBlockAd) return;
                    if (document.fullscreenElement || document.webkitFullscreenElement) return;
                    var vw = window.innerWidth || document.documentElement.clientWidth || 360;
                    var vh = window.innerHeight || document.documentElement.clientHeight || 640;
                    var hasActiveRealModal = false;
                    var fixedEls = document.body.querySelectorAll('div, section, aside');
                    for (var i = 0; i < fixedEls.length; i++) {
                        var el = fixedEls[i];
                        if (!el || el.getAttribute('data-vd-ad-hidden') === '1') continue;
                        if (el.id === '__next' || el.id === 'root' || el.id === 'app') continue;
                        var idCls = ((el.id || '') + ' ' + (typeof el.className === 'string' ? el.className : '')).toLowerCase();
                        if (idCls.indexOf('player') !== -1 || idCls.indexOf('spinner') !== -1 || idCls.indexOf('loader') !== -1) continue;
                        var st = window.getComputedStyle(el);
                        if (!st || st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity) <= 0.02) continue;
                        if (st.position === 'fixed') {
                            var r = el.getBoundingClientRect();
                            var txtLen = (el.innerText || '').trim().length;
                            var hasCoreUi = !!(el.querySelector && el.querySelector('video, audio, canvas, svg, h1, input, form, nav, main, [role="progressbar"]'));
                            if (r.width >= vw * 0.55 && r.height >= vh * 0.55 && (hasCoreUi || txtLen >= 16)) {
                                hasActiveRealModal = true;
                                continue;
                            }
                            if (r.width >= vw * 0.85 && r.height >= vh * 0.80 && !hasCoreUi && txtLen === 0) {
                                var hasLoadedImg = false;
                                var imgs = el.querySelectorAll('img');
                                for (var k = 0; k < imgs.length; k++) {
                                    var img = imgs[k];
                                    var ir = img.getBoundingClientRect();
                                    var ist = window.getComputedStyle(img);
                                    if (ist && ist.display !== 'none' && ist.visibility !== 'hidden' &&
                                        img.complete && img.naturalWidth > 24 && ir.width > 24 && ir.height > 24) {
                                        hasLoadedImg = true;
                                        break;
                                    }
                                }
                                if (!hasLoadedImg) {
                                    tryClickCloseButton(el);
                                    hideNode(el);
                                }
                            }
                        }
                    }
                    if (!hasActiveRealModal) {
                        var dialogs = document.body.querySelectorAll('[role="dialog"], dialog[open], [aria-modal="true"]');
                        for (var d = 0; d < dialogs.length; d++) {
                            var dlg = dialogs[d];
                            if (dlg.getAttribute('data-vd-ad-hidden') === '1') continue;
                            var dst = window.getComputedStyle(dlg);
                            if (dst && dst.display !== 'none' && dst.visibility !== 'hidden' && parseFloat(dst.opacity) > 0.02) {
                                var dr = dlg.getBoundingClientRect();
                                if (dr.width > 40 && dr.height > 40 && ((dlg.innerText || '').trim().length > 0 || dlg.querySelector('input, video, nav, form'))) {
                                    hasActiveRealModal = true;
                                    break;
                                }
                            }
                        }
                    }
                    if (!hasActiveRealModal) {
                        [document.documentElement, document.body].forEach(function(root) {
                            if (!root) return;
                            var rcs = window.getComputedStyle(root);
                            if (rcs.overflow === 'hidden' || rcs.overflowY === 'hidden') {
                                root.style.setProperty('overflow', 'auto', 'important');
                                root.style.setProperty('overflow-y', 'auto', 'important');
                            }
                            if (rcs.touchAction === 'none') {
                                root.style.setProperty('touch-action', 'pan-y pinch-zoom', 'important');
                            }
                            if (root === document.body && rcs.position === 'fixed') {
                                root.style.setProperty('position', 'static', 'important');
                            }
                        });
                    }
                } catch(e) {}
            }

            var preRollCueRe = /(?:эта реклама помогает|перейти на сайт рекламодателя|пропустить рекламу|ролик\s+\d+\s+из\s+\d+|skip\s+ad|skip\s+ads|ad\s+\d+\s+of\s+\d+)/i;

            function autoSkipVideoPreRollAds() {
                try {
                    if (!document.body) return;
                    var videos = document.querySelectorAll('video');
                    if (!videos || videos.length === 0) return;
                    var hasPreRollCue = false;
                    var skipTarget = null;
                    var uiNodes = document.body.querySelectorAll('button, a, div, span, p, [role="button"]');
                    for (var i = 0; i < uiNodes.length; i++) {
                        var el = uiNodes[i];
                        if (!el || el.childElementCount > 2) continue;
                        var txt = (el.textContent || '').replace(/\s+/g, ' ').trim();
                        if (!txt || txt.length > 90) continue;
                        if (preRollCueRe.test(txt)) {
                            var st = window.getComputedStyle(el);
                            if (st && st.display !== 'none' && st.visibility !== 'hidden') {
                                hasPreRollCue = true;
                            }
                        }
                        if (/^(?:пропустить(?:\s+рекламу)?|skip(?:\s+ads?)?)$/i.test(txt) && !el.disabled) {
                            var est = window.getComputedStyle(el);
                            if (est && est.display !== 'none' && est.visibility !== 'hidden') {
                                skipTarget = el;
                            }
                        }
                    }
                    if (!hasPreRollCue && !skipTarget) return;
                    if (skipTarget && skipTarget.getAttribute('data-vd-skipped') !== '1') {
                        skipTarget.setAttribute('data-vd-skipped', '1');
                        setTimeout(function() { try { skipTarget.removeAttribute('data-vd-skipped'); } catch(e) {} }, 600);
                        skipTarget.click();
                    }
                    for (var v = 0; v < videos.length; v++) {
                        var vid = videos[v];
                        if (isFinite(vid.duration) && vid.duration > 0 && vid.duration <= 180) {
                            vid.muted = true;
                            if (vid.playbackRate < 12) vid.playbackRate = 16;
                            if (vid.currentTime < vid.duration - 0.25) {
                                vid.currentTime = Math.max(0, vid.duration - 0.08);
                            }
                        }
                    }
                } catch(e) {}
            }

            function sweepAds() {
                try {
                    if (!document.body) return;
                    autoSkipVideoPreRollAds();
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
                                tryClickCloseButton(target);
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
                                tryClickCloseButton(container);
                                hideNode(container);
                            }
                        }
                    }
                    if (!didBlockAd && document.body.querySelector('[id^="yandex_rtb_"], [id^="adfox_"], [class*="adfox"], ins.adsbygoogle, iframe[src*="an.yandex"], iframe[src*="adfox"], [class*="BannerAd"], [class*="PromoAd"]')) {
                        didBlockAd = true;
                    }
                    cleanupEmptyFixedBackdropsAndUnlockScroll();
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
                setInterval(sweepAds, 600);
            }
            sweepAds();
        })();
    """.trimIndent()
}
