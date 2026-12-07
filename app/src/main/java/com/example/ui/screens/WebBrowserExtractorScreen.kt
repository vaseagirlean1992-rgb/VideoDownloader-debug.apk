package com.example.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ServiceWorkerController
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.example.data.local.MediaOutputType
import com.example.download.DetectedStream
import com.example.download.MediaStoreSaver
import com.example.download.MediaStreamParser
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.DarkBackground
import com.example.ui.theme.DarkSurface
import com.example.ui.theme.DarkSurfaceElevated
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.MintSection
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VioletBright
import com.example.ui.theme.VioletHeaderEnd
import com.example.ui.theme.VioletHeaderStart
import com.example.ui.theme.VioletPrimary
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
fun WebBrowserExtractorScreen(
    initialUrl: String,
    preferredOutputType: MediaOutputType,
    detectedStreams: List<DetectedStream>,
    autoCloseOnDetect: Boolean,
    onResourceSeen: (resourceUrl: String, pageUrl: String, pageTitle: String, userAgent: String?, hintIsAudio: Boolean, hintLanguage: String?) -> Unit,
    onPageTitleChanged: (String) -> Unit,
    onDownloadStream: (DetectedStream, MediaOutputType) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val strings = LocalAppStrings.current
    var addressText by remember(initialUrl) { mutableStateOf(initialUrl) }
    var currentPageUrl by remember(initialUrl) { mutableStateOf(initialUrl) }
    var currentPageTitle by remember { mutableStateOf("") }
    var loadProgress by remember { mutableIntStateOf(0) }
    var isPanelExpanded by remember { mutableStateOf(true) }
    var isDesktopMode by remember { mutableStateOf(false) }
    var pageErrorMessage by remember { mutableStateOf<String?>(null) }
    var isBlankPageHintVisible by remember { mutableStateOf(false) }
    var lastJsError by remember { mutableStateOf<String?>(null) }
    var isWebViewDisposed by remember { mutableStateOf(false) }

    val latestOnResourceSeen by rememberUpdatedState(onResourceSeen)
    val latestOnPageTitleChanged by rememberUpdatedState(onPageTitleChanged)
    val latestPageUrl by rememberUpdatedState(currentPageUrl)
    val latestPageTitle by rememberUpdatedState(currentPageTitle)

    val compatShimJs = remember {
        """
        (function() {
            if (window.__vdCompatInstalled) return;
            window.__vdCompatInstalled = true;
            try {
                if (typeof window.Notification === 'undefined') {
                    var N = function() {};
                    N.permission = 'denied';
                    N.maxActions = 0;
                    N.requestPermission = function() { return Promise.resolve('denied'); };
                    window.Notification = N;
                }
            } catch(e) {}
            try {
                function reportJsErr(msg) {
                    if (!msg) return;
                    if (window.AndroidMediaBridge && AndroidMediaBridge.onJsError) {
                        AndroidMediaBridge.onJsError(String(msg).slice(0, 160));
                    }
                }
                window.addEventListener('error', function(ev) {
                    if (ev && ev.message) reportJsErr(ev.message);
                });
                window.addEventListener('unhandledrejection', function(ev) {
                    var r = ev && ev.reason;
                    if (r) reportJsErr(r.message || String(r));
                });
            } catch(e) {}
        })();
        """.trimIndent()
    }

    val snifferJs = remember {
        """
        (function() {
            function bestTitle() {
                try {
                    if (navigator.mediaSession && navigator.mediaSession.metadata) {
                        var m = navigator.mediaSession.metadata;
                        var parts = [];
                        if (m.artist) parts.push(m.artist);
                        if (m.title) parts.push(m.title);
                        if (parts.length > 0) return parts.join(' - ');
                    }
                } catch(e) {}
                return document.title || '';
            }
            function toAbs(u) {
                try { return new URL(u, window.location.href).href; } catch(e) { return u; }
            }
            function report(url, isAudio, langHint) {
                try {
                    if (!url || typeof url !== 'string') return;
                    var abs = toAbs(url);
                    if (abs.indexOf('http://') !== 0 && abs.indexOf('https://') !== 0) return;
                    if (window.AndroidMediaBridge && AndroidMediaBridge.onMediaFound) {
                        AndroidMediaBridge.onMediaFound(abs, bestTitle(), !!isAudio, langHint ? String(langHint).slice(0, 48) : '');
                    }
                } catch(e) {}
            }
            function looksLikeMediaUrl(u) {
                if (!u || typeof u !== 'string') return false;
                var l = u.toLowerCase();
                if (l.indexOf('http') !== 0) return false;
                if (l.indexOf('avatars.mds.yandex.net') !== -1 || l.indexOf('yastatic.net') !== -1) return false;
                if (/\.(js|css|png|jpg|jpeg|gif|webp|svg|woff2?|ttf|ico)(\?|${'$'})/i.test(l)) return false;
                return /\.(m3u8|mpd|mp4|mp3|m4a|webm|aac|ogg|opus|flac|wav)(\?|${'$'}|#)/i.test(l)
                    || l.indexOf('videoplayback') !== -1
                    || l.indexOf('mp3-preview') !== -1
                    || l.indexOf('get-mp3') !== -1
                    || l.indexOf('vkuseraudio') !== -1
                    || l.indexOf('bcbits.com/stream') !== -1
                    || l.indexOf('dzcdn.net/stream') !== -1
                    || l.indexOf('sndcdn.com') !== -1
                    || l.indexOf('mycdn.me') !== -1
                    || l.indexOf('okcdn') !== -1
                    || l.indexOf('strm.yandex') !== -1
                    || (l.indexOf('mds.yandex.net') !== -1 && (l.indexOf('get-mp3') !== -1 || l.indexOf('/audio') !== -1))
                    || l.indexOf('userapi.com') !== -1
                    || l.indexOf('mime=audio') !== -1
                    || l.indexOf('mime%3daudio') !== -1;
            }
            function isAudioUrlHint(u) {
                var l = (u || '').toLowerCase();
                if (l.indexOf('avatars.mds.yandex.net') !== -1) return false;
                return /\.(mp3|m4a|aac|ogg|opus|flac|wav)(\?|${'$'})/i.test(l)
                    || l.indexOf('mime=audio') !== -1
                    || l.indexOf('mime%3daudio') !== -1
                    || l.indexOf('mp3-preview') !== -1
                    || l.indexOf('get-mp3') !== -1
                    || l.indexOf('vkuseraudio') !== -1
                    || (l.indexOf('mds.yandex.net') !== -1 && (l.indexOf('get-mp3') !== -1 || l.indexOf('/audio') !== -1))
                    || l.indexOf('bcbits.com/stream') !== -1
                    || l.indexOf('dzcdn.net/stream') !== -1
                    || (l.indexOf('audio') !== -1 && (l.indexOf('mycdn.me') !== -1 || l.indexOf('okcdn') !== -1 || l.indexOf('sndcdn.com') !== -1));
            }
            function scanYoutubePlayerData(obj) {
                try {
                    if (!obj || !obj.streamingData) return;
                    var sd = obj.streamingData;
                    var vTitle = (obj.videoDetails && obj.videoDetails.title) ? obj.videoDetails.title : bestTitle();
                    var list = [].concat(sd.formats || [], sd.adaptiveFormats || []);
                    for (var i = 0; i < list.length; i++) {
                        var f = list[i];
                        if (f && f.url && typeof f.url === 'string' && f.url.indexOf('http') === 0) {
                            var mt = (f.mimeType || '').toLowerCase();
                            var isAud = mt.indexOf('audio/') === 0;
                            if (window.AndroidMediaBridge && AndroidMediaBridge.onMediaFound) {
                                AndroidMediaBridge.onMediaFound(f.url, vTitle, isAud);
                            }
                        }
                    }
                } catch(e) {}
            }
            function extractNearbyLangHint(normalizedTxt, url) {
                try {
                    var idx = normalizedTxt.indexOf(url);
                    if (idx === -1) return '';
                    var win = normalizedTxt.slice(Math.max(0, idx - 180), Math.min(normalizedTxt.length, idx + url.length + 180));
                    var m = win.match(/"(?:audio_lang|audioLang|lang|language|lang_iso|iso|dub|dubbing|voice|audio_name|audioName|track_name)"\s*:\s*"([^"]{2,40})"/i);
                    return (m && m[1]) ? m[1] : '';
                } catch(e) { return ''; }
            }
            function scanJsonText(txt) {
                try {
                    if (!txt || txt.length > 350000 || txt.indexOf('http') === -1) return;
                    if (txt.indexOf('"streamingData"') !== -1) {
                        try { scanYoutubePlayerData(JSON.parse(txt)); } catch(e) {}
                    }
                    var normTxt = txt.replace(/\\\//g, '/');
                    var matches = normTxt.match(/https?:\/\/[^"'\\\s<>]+/g);
                    if (!matches) return;
                    for (var i = 0; i < matches.length; i++) {
                        var u = matches[i];
                        var audHint = isAudioUrlHint(u);
                        if (looksLikeMediaUrl(u) || audHint) {
                            var lHint = extractNearbyLangHint(normTxt, u);
                            report(u, audHint, lHint);
                        }
                    }
                } catch(e) {}
            }
            function scanDomAndPerf() {
                try {
                    if (window.ytInitialPlayerResponse) {
                        scanYoutubePlayerData(window.ytInitialPlayerResponse);
                    }
                    document.querySelectorAll('video, audio, source').forEach(function(el) {
                        var isAud = el.tagName === 'AUDIO' || (el.parentElement && el.parentElement.tagName === 'AUDIO');
                        if (el.src) report(el.src, isAud);
                        if (el.currentSrc) report(el.currentSrc, isAud);
                    });
                    if (window.performance && performance.getEntriesByType) {
                        performance.getEntriesByType('resource').forEach(function(r) {
                            if (looksLikeMediaUrl(r.name)) {
                                report(r.name, isAudioUrlHint(r.name));
                            }
                        });
                    }
                } catch(e) {}
            }
            window.__vdSnifferScan = scanDomAndPerf;
            if (!window.__vdSnifferInstalled) {
                window.__vdSnifferInstalled = true;
                try {
                    var origPlay = HTMLMediaElement.prototype.play;
                    HTMLMediaElement.prototype.play = function() {
                        try {
                            var u = this.currentSrc || this.src;
                            var isAud = (this.tagName === 'AUDIO');
                            if (u) report(u, isAud);
                        } catch(e) {}
                        return origPlay.apply(this, arguments);
                    };
                    var origLoad = HTMLMediaElement.prototype.load;
                    HTMLMediaElement.prototype.load = function() {
                        try {
                            var u = this.currentSrc || this.src;
                            var isAud = (this.tagName === 'AUDIO');
                            if (u) report(u, isAud);
                        } catch(e) {}
                        return origLoad.apply(this, arguments);
                    };
                } catch(e) {}
                if (window.fetch) {
                    var origFetch = window.fetch;
                    window.fetch = function() {
                        var p = origFetch.apply(this || window, arguments);
                        try {
                            p.then(function(resp) {
                                try {
                                    if (!resp) return;
                                    var rUrl = resp.url || '';
                                    var rl = rUrl.toLowerCase();
                                    var ct = (resp.headers && resp.headers.get ? (resp.headers.get('content-type') || '') : '').toLowerCase();
                                    if (ct.indexOf('audio/') === 0 || ct.indexOf('video/') === 0 || ct.indexOf('mpegurl') !== -1 || ct.indexOf('dash+xml') !== -1) {
                                        report(rUrl, ct.indexOf('audio/') === 0);
                                    } else if (ct.indexOf('json') !== -1 && resp.ok && resp.type !== 'opaque' && !resp.bodyUsed &&
                                        typeof resp.clone === 'function' &&
                                        rl.indexOf('/_next/') === -1 && rl.indexOf('yastatic') === -1 &&
                                        rl.indexOf('metrika') === -1 && rl.indexOf('mc.yandex') === -1 &&
                                        rl.indexOf('passport') === -1 && rl.indexOf('sso.') === -1 &&
                                        rl.indexOf('clck') === -1 && rl.indexOf('sentry') === -1 && rl.indexOf('manifest') === -1) {
                                        var cl = parseInt((resp.headers && resp.headers.get && resp.headers.get('content-length')) || '0', 10);
                                        if (!(cl > 350000)) {
                                            resp.clone().text().then(scanJsonText).catch(function(){});
                                        }
                                    }
                                } catch(e) {}
                            }).catch(function(){});
                        } catch(e) {}
                        return p;
                    };
                }
                try {
                    var origOpen = XMLHttpRequest.prototype.open;
                    var origSend = XMLHttpRequest.prototype.send;
                    XMLHttpRequest.prototype.open = function(method, url) {
                        this.__vdUrl = url;
                        return origOpen.apply(this, arguments);
                    };
                    XMLHttpRequest.prototype.send = function() {
                        this.addEventListener('load', function() {
                            try {
                                var ct = (this.getResponseHeader('content-type') || '').toLowerCase();
                                var rUrl = this.responseURL || this.__vdUrl || '';
                                var rl = rUrl.toLowerCase();
                                if (ct.indexOf('audio/') === 0 || ct.indexOf('video/') === 0 || ct.indexOf('mpegurl') !== -1 || ct.indexOf('dash+xml') !== -1) {
                                    report(rUrl, ct.indexOf('audio/') === 0);
                                } else if (ct.indexOf('json') !== -1 || ct.indexOf('mpegurl') !== -1 || ct.indexOf('dash+xml') !== -1 ||
                                    ((ct === '' || ct.indexOf('text') !== -1) && (rl.indexOf('ok.ru') !== -1 || rl.indexOf('vk.') !== -1 || rl.indexOf('soundcloud') !== -1))) {
                                    var txt = '';
                                    if (this.responseType === 'json') {
                                        if (this.response) txt = JSON.stringify(this.response);
                                    } else if (!this.responseType || this.responseType === 'text') {
                                        txt = this.responseText || '';
                                    }
                                    if (txt && txt.length <= 350000) scanJsonText(txt);
                                }
                            } catch(e) {}
                        });
                        return origSend.apply(this, arguments);
                    };
                } catch(e) {}
                setInterval(scanDomAndPerf, 2000);
            }
            scanDomAndPerf();
        })();
        """.trimIndent()
    }

    val webView = remember {
        WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            isFocusable = true
            isFocusableInTouchMode = true
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            val realSystemUa = settings.userAgentString
                .replace("; wv", "")
                .replace("Version/4.0 ", "")
                .ifBlank { MediaStreamParser.DEFAULT_USER_AGENT }
            runCatching {
                ServiceWorkerController.getInstance().serviceWorkerWebSettings.apply {
                    allowContentAccess = true
                    allowFileAccess = true
                    blockNetworkLoads = false
                    cacheMode = WebSettings.LOAD_DEFAULT
                }
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                runCatching {
                    WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet())
                }
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                runCatching {
                    WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, false)
                }
            }
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowContentAccess = true
                allowFileAccess = true
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(true)
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                cacheMode = WebSettings.LOAD_DEFAULT
                loadsImagesAutomatically = true
                blockNetworkLoads = false
                setNeedInitialFocus(true)
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                loadWithOverviewMode = true
                useWideViewPort = true
                userAgentString = realSystemUa
            }
            addJavascriptInterface(
                object {
                    @JavascriptInterface
                    fun onMediaFound(url: String?, trackTitle: String?, isAudioHint: Boolean, langHint: String? = null) {
                        if (!url.isNullOrBlank() && url.startsWith("http")) {
                            val title = trackTitle?.takeIf { it.isNotBlank() } ?: latestPageTitle
                            val currentUa = runCatching { settings.userAgentString }.getOrNull()
                                ?: MediaStreamParser.DEFAULT_USER_AGENT
                            latestOnResourceSeen(
                                url,
                                latestPageUrl,
                                title,
                                currentUa,
                                isAudioHint,
                                langHint?.takeIf { it.isNotBlank() }
                            )
                        }
                    }

                    @JavascriptInterface
                    fun onJsError(message: String?) {
                        val clean = message?.trim()?.take(140)
                        if (!clean.isNullOrBlank() && lastJsError == null) {
                            lastJsError = clean
                        }
                    }
                },
                "AndroidMediaBridge"
            )
        }
    }

    val mobileBrowserUa = remember(webView) {
        webView.settings.userAgentString
    }
    val desktopBrowserUa = remember(mobileBrowserUa) {
        val chromeVer = Regex("""Chrome/([0-9.]+)""").find(mobileBrowserUa)?.groupValues?.getOrNull(1) ?: "131.0.0.0"
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chromeVer Safari/537.36"
    }

    val visibleUiCheckJs = remember {
        """
        (function(){
            var b = document.body;
            if (!b) return 0;
            var vw = window.innerWidth || document.documentElement.clientWidth || 360;
            var vh = window.innerHeight || document.documentElement.clientHeight || 640;
            function isVis(el) {
                if (!el || el.nodeType !== 1) return false;
                var r = el.getBoundingClientRect();
                if (!(r.width > 1 && r.height > 1 && r.bottom > 0 && r.top < vh && r.right > 0 && r.left < vw)) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                    var st = window.getComputedStyle(cur);
                    if (!st || st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity) <= 0.05) return false;
                    if (cur !== b && cur.tagName !== 'HTML' && st.overflow === 'hidden') {
                        var cr = cur.getBoundingClientRect();
                        if (cr.width <= 1 || cr.height <= 1) return false;
                    }
                    cur = cur.parentElement;
                }
                return true;
            }
            function isUnoccluded(el) {
                try {
                    var r = el.getBoundingClientRect();
                    var cx = Math.min(vw - 2, Math.max(1, r.left + r.width / 2));
                    var cy = Math.min(vh - 2, Math.max(1, r.top + r.height / 2));
                    var hit = document.elementFromPoint(cx, cy);
                    if (!hit) return true;
                    return hit === el || el.contains(hit) || hit.contains(el);
                } catch(e) { return true; }
            }
            var textChars = 0;
            try {
                var w = document.createTreeWalker(b, NodeFilter.SHOW_TEXT, null, false);
                var n;
                while ((n = w.nextNode())) {
                    var txt = (n.nodeValue || '').trim();
                    if (!txt) continue;
                    var p = n.parentElement;
                    if (!p) continue;
                    var tag = p.tagName;
                    if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'NOSCRIPT' || tag === 'TEMPLATE') continue;
                    if (isVis(p) && isUnoccluded(p)) {
                        textChars += txt.length;
                        if (textChars >= 12) break;
                    }
                }
            } catch(e) {}
            var uiCount = 0;
            try {
                var els = b.querySelectorAll('a,button,input,img,video,h1,h2,h3');
                for (var i = 0; i < els.length; i++) {
                    var el = els[i];
                    var r = el.getBoundingClientRect();
                    if (r.width >= 16 && r.height >= 16 && (r.width < vw * 0.96 || r.height < vh * 0.96) && isVis(el) && isUnoccluded(el)) {
                        uiCount++;
                        if (uiCount >= 2) break;
                    }
                }
            } catch(e) {}
            return (textChars >= 12 || uiCount >= 2) ? 1 : 0;
        })()
        """.trimIndent()
    }

    fun openInExternalBrowser(url: String) {
        val target = url.ifBlank { initialUrl }
        val launched = runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.isSuccess
        if (!launched) {
            android.widget.Toast.makeText(context, target, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    fun evaluateVisibleContent() {
        if (isWebViewDisposed) return
        runCatching {
            webView.evaluateJavascript(visibleUiCheckJs) { result ->
                if (isWebViewDisposed) return@evaluateJavascript
                val hasContent = result?.trim()?.toIntOrNull() ?: 1
                if (pageErrorMessage == null) {
                    isBlankPageHintVisible = hasContent == 0
                }
            }
        }
    }

    fun applyDesktopModeAndReload(enableDesktop: Boolean) {
        isDesktopMode = enableDesktop
        pageErrorMessage = null
        isBlankPageHintVisible = false
        lastJsError = null
        webView.settings.userAgentString = if (enableDesktop) desktopBrowserUa else mobileBrowserUa
        webView.settings.useWideViewPort = true
        webView.settings.loadWithOverviewMode = true
        webView.reload()
    }

    fun clearSiteDataAndReload() {
        pageErrorMessage = null
        isBlankPageHintVisible = false
        lastJsError = null
        webView.clearCache(true)
        runCatching { WebStorage.getInstance().deleteAllData() }
        runCatching { CookieManager.getInstance().flush() }
        webView.evaluateJavascript(
            "(function(){try{if(navigator.serviceWorker){navigator.serviceWorker.getRegistrations().then(function(rs){rs.forEach(function(r){r.unregister();});});}if(window.caches){caches.keys().then(function(ks){ks.forEach(function(k){caches.delete(k);});});}}catch(e){}})()"
        ) {
            webView.loadUrl(currentPageUrl.ifBlank { initialUrl })
        }
    }

    val pageScopeKey = remember(currentPageUrl) {
        runCatching {
            val u = Uri.parse(currentPageUrl)
            "${u.host.orEmpty()}${u.path.orEmpty()}"
        }.getOrDefault(currentPageUrl)
    }

    LaunchedEffect(pageScopeKey, pageErrorMessage) {
        if (pageErrorMessage == null) {
            delay(4000L)
            if (pageErrorMessage == null) {
                evaluateVisibleContent()
            }
            delay(4000L)
            if (pageErrorMessage == null) {
                evaluateVisibleContent()
            }
        }
    }

    LaunchedEffect(loadProgress, pageErrorMessage) {
        if (loadProgress == 100 && pageErrorMessage == null) {
            delay(2500L)
            if (pageErrorMessage == null) {
                evaluateVisibleContent()
            }
        }
    }

    BackHandler {
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            onClose()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            isWebViewDisposed = true
            runCatching { (webView.parent as? ViewGroup)?.removeView(webView) }
            webView.stopLoading()
            webView.destroy()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBackground)
    ) {
        // Browser Top Bar
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Brush.horizontalGradient(listOf(VioletHeaderStart, VioletHeaderEnd)))
                .windowInsetsPadding(WindowInsets.statusBars)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.testTag("browser_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = Color.White
                    )
                }

                Surface(
                    color = Color.Black.copy(alpha = 0.28f),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        BasicTextField(
                            value = addressText,
                            onValueChange = { addressText = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                color = Color.White,
                                fontFamily = JetBrainsMono
                            ),
                            cursorBrush = SolidColor(VioletBright),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(
                                onGo = {
                                    val target = if (addressText.startsWith("http")) addressText else "https://$addressText"
                                    pageErrorMessage = null
                                    isBlankPageHintVisible = false
                                    webView.loadUrl(target)
                                }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                IconButton(
                    onClick = { applyDesktopModeAndReload(!isDesktopMode) },
                    modifier = Modifier.testTag("browser_desktop_mode_button")
                ) {
                    Icon(
                        imageVector = if (isDesktopMode) Icons.Filled.Computer else Icons.Filled.Smartphone,
                        contentDescription = if (isDesktopMode) strings.desktopMode else strings.mobileMode,
                        tint = if (isDesktopMode) CyanAccent else Color.White
                    )
                }

                IconButton(
                    onClick = {
                        pageErrorMessage = null
                        isBlankPageHintVisible = false
                        webView.reload()
                    },
                    modifier = Modifier.testTag("browser_reload_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "Reload",
                        tint = Color.White
                    )
                }
            }

            if (loadProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { loadProgress / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.5.dp),
                    color = CyanAccent,
                    trackColor = Color.Transparent
                )
            }
        }

        // Embedded WebView Sniffer
        Box(modifier = Modifier.weight(1f)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = {
                    webView.apply {
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                loadProgress = newProgress
                            }

                            override fun onReceivedTitle(view: WebView?, title: String?) {
                                if (!title.isNullOrBlank()) {
                                    currentPageTitle = title
                                    latestOnPageTitleChanged(title)
                                }
                            }

                            override fun onPermissionRequest(request: PermissionRequest?) {
                                val res = request?.resources ?: return
                                val allowed = res.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }.toTypedArray()
                                if (allowed.isNotEmpty()) {
                                    request.grant(allowed)
                                } else {
                                    request.deny()
                                }
                            }

                            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                if (consoleMessage?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                    val msg = consoleMessage.message().orEmpty().take(140)
                                    if (msg.isNotBlank() && lastJsError == null) {
                                        lastJsError = msg
                                    }
                                }
                                return super.onConsoleMessage(consoleMessage)
                            }

                            override fun getDefaultVideoPoster(): Bitmap? {
                                return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                            }

                            override fun onCreateWindow(
                                view: WebView?,
                                isDialog: Boolean,
                                isUserGesture: Boolean,
                                resultMsg: Message?
                            ): Boolean {
                                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                                val mainView = view ?: webView
                                val tempChild = WebView(context).apply {
                                    webViewClient = object : WebViewClient() {
                                        private fun forwardUrl(target: String?) {
                                            if (!target.isNullOrBlank() &&
                                                (target.startsWith("http://") || target.startsWith("https://"))
                                            ) {
                                                mainView.post { mainView.loadUrl(target) }
                                            }
                                            post {
                                                stopLoading()
                                                destroy()
                                            }
                                        }

                                        override fun shouldOverrideUrlLoading(
                                            childView: WebView?,
                                            request: WebResourceRequest?
                                        ): Boolean {
                                            forwardUrl(request?.url?.toString())
                                            return true
                                        }

                                        override fun onPageStarted(
                                            childView: WebView?,
                                            url: String?,
                                            favicon: Bitmap?
                                        ) {
                                            forwardUrl(url)
                                        }
                                    }
                                }
                                transport.webView = tempChild
                                resultMsg.sendToTarget()
                                return true
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val uri = request?.url ?: return false
                                val scheme = uri.scheme?.lowercase().orEmpty()
                                if (scheme == "http" || scheme == "https" || scheme == "about" ||
                                    scheme == "data" || scheme == "blob" || scheme == "javascript"
                                ) {
                                    return false
                                }
                                if (scheme == "intent") {
                                    val raw = uri.toString()
                                    val fallback = Regex("""S\.browser_fallback_url=([^;]+)""")
                                        .find(raw)?.groupValues?.getOrNull(1)
                                    if (!fallback.isNullOrBlank()) {
                                        val decoded = Uri.decode(fallback)
                                        if (decoded.startsWith("http://") || decoded.startsWith("https://")) {
                                            view?.post { view.loadUrl(decoded) }
                                        }
                                    }
                                }
                                return true
                            }

                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                if (url != null) {
                                    currentPageUrl = url
                                    addressText = url
                                    pageErrorMessage = null
                                    isBlankPageHintVisible = false
                                    lastJsError = null
                                }
                                view?.evaluateJavascript(compatShimJs, null)
                            }

                            override fun onPageCommitVisible(view: WebView?, url: String?) {
                                super.onPageCommitVisible(view, url)
                                view?.evaluateJavascript(compatShimJs, null)
                                view?.evaluateJavascript(snifferJs, null)
                            }

                            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                super.doUpdateVisitedHistory(view, url, isReload)
                                if (url != null) {
                                    currentPageUrl = url
                                    addressText = url
                                }
                                view?.evaluateJavascript(
                                    "if(window.__vdSnifferScan){window.__vdSnifferScan();}",
                                    null
                                )
                            }

                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val resUrl = request?.url?.toString()
                                val isPost = request?.method?.equals("POST", ignoreCase = true) == true
                                if (resUrl != null && !isPost) {
                                    val ua = request.requestHeaders?.get("User-Agent")
                                        ?: if (isDesktopMode) desktopBrowserUa else mobileBrowserUa
                                    latestOnResourceSeen(resUrl, latestPageUrl, latestPageTitle, ua, false, null)
                                }
                                return super.shouldInterceptRequest(view, request)
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                runCatching { CookieManager.getInstance().flush() }
                                view?.evaluateJavascript(compatShimJs, null)
                                view?.evaluateJavascript(snifferJs, null)
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?
                            ) {
                                super.onReceivedError(view, request, error)
                                if (request?.isForMainFrame == true) {
                                    val code = error?.errorCode ?: 0
                                    if (code != ERROR_UNSUPPORTED_SCHEME) {
                                        val desc = error?.description?.toString().orEmpty().ifBlank { "Network error" }
                                        pageErrorMessage = "$desc ($code)"
                                    }
                                }
                            }

                            override fun onReceivedSslError(
                                view: WebView?,
                                handler: SslErrorHandler?,
                                error: SslError?
                            ) {
                                handler?.cancel()
                                val errHost = runCatching { Uri.parse(error?.url.orEmpty()).host }.getOrNull()
                                val curHost = runCatching { Uri.parse(currentPageUrl).host }.getOrNull()
                                if (errHost == null || errHost == curHost) {
                                    pageErrorMessage = "SSL error (${error?.url ?: currentPageUrl})"
                                }
                            }

                            override fun onReceivedHttpError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                errorResponse: WebResourceResponse?
                            ) {
                                super.onReceivedHttpError(view, request, errorResponse)
                                val status = errorResponse?.statusCode ?: 0
                                if (request?.isForMainFrame == true) {
                                    if (status >= 400) {
                                        pageErrorMessage = "HTTP $status (${request.url?.host ?: currentPageUrl})"
                                    }
                                } else if (status >= 400 && lastJsError == null) {
                                    val host = request?.url?.host.orEmpty().lowercase()
                                    if (host.isNotBlank() && !host.contains("mc.yandex") && !host.contains("google-analytics")) {
                                        lastJsError = "HTTP $status ($host)"
                                    }
                                }
                            }

                            override fun onRenderProcessGone(
                                view: WebView?,
                                detail: RenderProcessGoneDetail?
                            ): Boolean {
                                pageErrorMessage = "Renderer stopped — tap Retry"
                                return true
                            }
                        }
                        loadUrl(initialUrl)
                    }
                }
            )

            if (isBlankPageHintVisible && pageErrorMessage == null) {
                Surface(
                    color = DarkSurface.copy(alpha = 0.94f),
                    shape = RoundedCornerShape(14.dp),
                    tonalElevation = 6.dp,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(12.dp)
                        .fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = strings.blankPageHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White
                        )
                        if (!lastJsError.isNullOrBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = lastJsError.orEmpty(),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMono,
                                color = TextSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (!isDesktopMode) {
                                FilledTonalButton(
                                    onClick = { applyDesktopModeAndReload(true) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(strings.tryDesktopMode, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            OutlinedButton(
                                onClick = { clearSiteDataAndReload() },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(strings.clearCacheReload, style = MaterialTheme.typography.labelMedium)
                            }
                            OutlinedButton(
                                onClick = { openInExternalBrowser(currentPageUrl) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(strings.openInBrowser, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (currentPageUrl.contains("music.yandex.ru", ignoreCase = true)) {
                                TextButton(
                                    onClick = {
                                        isBlankPageHintVisible = false
                                        webView.loadUrl("https://music.yandex.com")
                                    }
                                ) {
                                    Text("music.yandex.com", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            TextButton(onClick = { isBlankPageHintVisible = false }) {
                                Text(strings.close, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }

            if (pageErrorMessage != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(DarkBackground.copy(alpha = 0.96f))
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        color = DarkSurfaceElevated,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Warning,
                                contentDescription = null,
                                tint = VioletBright,
                                modifier = Modifier.size(36.dp)
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = strings.pageLoadFailedTitle,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = pageErrorMessage.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = JetBrainsMono,
                                color = TextSecondary,
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(16.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        pageErrorMessage = null
                                        webView.reload()
                                    }
                                ) {
                                    Text(strings.retry)
                                }
                                if (!isDesktopMode) {
                                    OutlinedButton(
                                        onClick = { applyDesktopModeAndReload(true) }
                                    ) {
                                        Text(strings.desktopMode)
                                    }
                                }
                                OutlinedButton(
                                    onClick = { openInExternalBrowser(currentPageUrl) }
                                ) {
                                    Text(strings.openInBrowser)
                                }
                            }
                            if (currentPageUrl.contains("music.yandex.ru", ignoreCase = true)) {
                                Spacer(Modifier.height(8.dp))
                                TextButton(
                                    onClick = {
                                        pageErrorMessage = null
                                        webView.loadUrl("https://music.yandex.com")
                                    }
                                ) {
                                    Text("Open music.yandex.com")
                                }
                            }
                        }
                    }
                }
            }
        }

        // Captured Media Bottom Bar / Drawer
        Surface(
            color = DarkSurface,
            tonalElevation = 8.dp,
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
        ) {
            Column {
                HorizontalDivider(color = VioletPrimary.copy(alpha = 0.4f))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { isPanelExpanded = !isPanelExpanded }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (detectedStreams.isEmpty()) {
                                strings.playMediaPrompt
                            } else {
                                strings.detectedStreams
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = if (detectedStreams.isEmpty()) TextSecondary else VioletBright
                        )
                        if (detectedStreams.isNotEmpty()) {
                            Spacer(Modifier.width(8.dp))
                            Badge(containerColor = VioletPrimary) {
                                Text("${detectedStreams.size}", color = Color.White)
                            }
                        }
                    }
                    Icon(
                        imageVector = if (isPanelExpanded) Icons.Filled.ExpandMore else Icons.Filled.ExpandLess,
                        contentDescription = "Toggle detected streams",
                        tint = TextSecondary
                    )
                }

                AnimatedVisibility(visible = isPanelExpanded && detectedStreams.isNotEmpty()) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(detectedStreams, key = { _, it -> it.url }) { index, stream ->
                            val isBestVideo = !stream.isAudioOnly && (stream.height >= 1080 || (index == 0 && stream.height > 0))
                            val isBestAudio = stream.isAudioOnly && (stream.audioBitrateKbps >= 300 || (stream.audioBitrateKbps >= 128 && detectedStreams.filter { it.isAudioOnly }.maxOfOrNull { it.audioBitrateKbps } == stream.audioBitrateKbps))
                            val isBestQuality = isBestVideo || isBestAudio
                            val stillProbing = stream.isProbing && stream.height == 0 && stream.audioBitrateKbps == 0

                            val qualityBadgeBg = when {
                                isBestQuality -> MintSection.copy(alpha = 0.22f)
                                stream.isAudioOnly -> MintSection.copy(alpha = 0.16f)
                                stream.height >= 720 -> VioletPrimary.copy(alpha = 0.28f)
                                else -> Color.White.copy(alpha = 0.10f)
                            }
                            val qualityBadgeFg = when {
                                isBestQuality -> MintSection
                                stream.isAudioOnly -> MintSection
                                stream.height >= 720 -> VioletBright
                                else -> Color.White
                            }
                            val videoSizeText = if (!stream.isAudioOnly) {
                                MediaStoreSaver.formatCompactFileSize(stream.sizeBytes)
                            } else {
                                ""
                            }
                            val audioSizeBytes = when {
                                stream.isAudioOnly && stream.sizeBytes > 0L -> stream.sizeBytes
                                stream.audioBitrateKbps > 0 && stream.durationSec > 0.0 ->
                                    ((stream.audioBitrateKbps * 1000.0 * stream.durationSec) / 8.0).toLong()
                                else -> 0L
                            }
                            val audioSizeText = MediaStoreSaver.formatCompactFileSize(audioSizeBytes)

                            val baseQualityText = when {
                                stream.isAudioOnly && stream.audioLanguage.isNotBlank() && stream.audioBitrateKbps > 0 ->
                                    "${stream.audioLanguage} • ${stream.audioBitrateKbps}k"
                                stream.isAudioOnly && stream.audioLanguage.isNotBlank() ->
                                    stream.audioLanguage
                                stream.isAudioOnly && stream.audioBitrateKbps > 0 -> "${stream.audioBitrateKbps} kbps"
                                else -> stream.qualityLabel.ifBlank { stream.formatTag.uppercase() }
                            }
                            val qualityBadgeText = when {
                                !stream.isAudioOnly && videoSizeText.isNotEmpty() -> "$baseQualityText-$videoSizeText"
                                stream.isAudioOnly && audioSizeText.isNotEmpty() -> "$baseQualityText-$audioSizeText"
                                else -> baseQualityText
                            }
                            val tierLabel = if (stream.isAudioOnly) {
                                strings.describeShortAudioTier(stream.audioBitrateKbps)
                            } else {
                                strings.describeShortTier(stream.height)
                            }
                            val metaParts = buildList {
                                if (tierLabel.isNotEmpty()) add(tierLabel)
                                add(stream.formatTag.uppercase())
                                if (!stream.isAudioOnly && stream.availableAudioTracks.size > 1) {
                                    val codes = stream.availableAudioTracks
                                        .mapNotNull { it.languageCode.uppercase().takeIf { c -> c.isNotBlank() } ?: it.audioLanguageLabel.takeIf { l -> l.isNotBlank() } }
                                        .distinct()
                                        .take(4)
                                    val codesSuffix = if (codes.isNotEmpty()) " (${codes.joinToString(", ")})" else ""
                                    add("${stream.availableAudioTracks.size} ${strings.audioLanguagesShort}$codesSuffix")
                                } else if (!stream.isAudioOnly && stream.audioLanguage.isNotBlank()) {
                                    add(stream.audioLanguage)
                                }
                                if (!stream.isAudioOnly && stream.bandwidthBps > 0L) {
                                    val kbps = stream.bandwidthBps / 1000L
                                    if (kbps >= 1000L) {
                                        add(String.format("%.1f Mbps", stream.bandwidthBps / 1_000_000.0))
                                    } else {
                                        add("$kbps kbps")
                                    }
                                } else if (stream.sizeBytes > 0L) {
                                    add(MediaStoreSaver.formatFileSize(stream.sizeBytes))
                                }
                            }.joinToString(" • ")

                            Surface(
                                color = DarkSurfaceElevated,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Surface(
                                                color = qualityBadgeBg,
                                                shape = RoundedCornerShape(6.dp)
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    if (stillProbing) {
                                                        CircularProgressIndicator(
                                                            modifier = Modifier.size(11.dp),
                                                            strokeWidth = 1.6.dp,
                                                            color = qualityBadgeFg
                                                        )
                                                    }
                                                    Text(
                                                        text = qualityBadgeText,
                                                        style = MaterialTheme.typography.labelMedium,
                                                        fontWeight = FontWeight.Bold,
                                                        color = qualityBadgeFg,
                                                        maxLines = 1
                                                    )
                                                }
                                            }
                                            Text(
                                                text = if (stillProbing) {
                                                    strings.probingQuality
                                                } else {
                                                    metaParts
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (isBestQuality) MintSection else TextSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Spacer(Modifier.height(3.dp))
                                        Text(
                                            text = stream.title,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = stream.url,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMono,
                                            color = TextMuted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    if (!stream.isAudioOnly) {
                                        val shortQuality = when {
                                            stream.height > 0 -> "${stream.height}p"
                                            stream.qualityLabel.isNotBlank() && stream.qualityLabel != stream.formatTag.uppercase() ->
                                                stream.qualityLabel
                                            else -> ""
                                        }
                                        val mp4TopLabel = if (videoSizeText.isNotEmpty()) {
                                            "MP4"
                                        } else if (shortQuality.isNotEmpty()) {
                                            "MP4 $shortQuality"
                                        } else {
                                            "MP4"
                                        }
                                        val mp4BottomLabel = when {
                                            shortQuality.isNotEmpty() && videoSizeText.isNotEmpty() -> "$shortQuality-$videoSizeText"
                                            videoSizeText.isNotEmpty() -> videoSizeText
                                            else -> ""
                                        }
                                        FilledTonalButton(
                                            onClick = {
                                                onDownloadStream(stream, MediaOutputType.VIDEO)
                                            },
                                            colors = ButtonDefaults.filledTonalButtonColors(
                                                containerColor = if (isBestVideo) MintSection else VioletPrimary,
                                                contentColor = if (isBestVideo) Color.Black else Color.White
                                            ),
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                            modifier = Modifier
                                                .heightIn(min = 44.dp)
                                                .testTag("stream_mp4_button_$index")
                                        ) {
                                            Icon(Icons.Filled.VideoFile, null, modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.width(4.dp))
                                            if (mp4BottomLabel.isNotEmpty()) {
                                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                    Text(
                                                        text = mp4TopLabel,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.Bold,
                                                        lineHeight = 12.sp,
                                                        maxLines = 1
                                                    )
                                                    Text(
                                                        text = mp4BottomLabel,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.Bold,
                                                        lineHeight = 12.sp,
                                                        maxLines = 1
                                                    )
                                                }
                                            } else {
                                                Text(
                                                    text = mp4TopLabel,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                        Spacer(Modifier.width(6.dp))
                                    }
                                    val mp3TopLabel = when {
                                        stream.isAudioOnly && stream.audioBitrateKbps > 0 -> "MP3 ${stream.audioBitrateKbps} kbps"
                                        stream.audioBitrateKbps > 0 -> "MP3 ${stream.audioBitrateKbps}k"
                                        else -> "MP3"
                                    }
                                    FilledTonalButton(
                                        onClick = {
                                            onDownloadStream(stream, MediaOutputType.AUDIO)
                                        },
                                        colors = ButtonDefaults.filledTonalButtonColors(
                                            containerColor = if (isBestAudio) MintSection else MintSection.copy(alpha = 0.22f),
                                            contentColor = if (isBestAudio) Color.Black else MintSection
                                        ),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier
                                            .heightIn(min = 44.dp)
                                            .testTag("stream_mp3_button_$index")
                                    ) {
                                        Icon(Icons.Filled.AudioFile, null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(4.dp))
                                        if (audioSizeText.isNotEmpty()) {
                                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                Text(
                                                    text = mp3TopLabel,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    lineHeight = 12.sp,
                                                    maxLines = 1
                                                )
                                                Text(
                                                    text = audioSizeText,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    lineHeight = 12.sp,
                                                    maxLines = 1
                                                )
                                            }
                                        } else {
                                            Text(
                                                text = mp3TopLabel,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
