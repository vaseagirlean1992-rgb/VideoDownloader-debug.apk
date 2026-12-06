package com.example.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.Badge
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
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

@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
fun WebBrowserExtractorScreen(
    initialUrl: String,
    preferredOutputType: MediaOutputType,
    detectedStreams: List<DetectedStream>,
    autoCloseOnDetect: Boolean,
    onResourceSeen: (resourceUrl: String, pageUrl: String, pageTitle: String, userAgent: String?, hintIsAudio: Boolean) -> Unit,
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

    val latestOnResourceSeen by rememberUpdatedState(onResourceSeen)
    val latestOnPageTitleChanged by rememberUpdatedState(onPageTitleChanged)
    val latestPageUrl by rememberUpdatedState(currentPageUrl)
    val latestPageTitle by rememberUpdatedState(currentPageTitle)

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
            function report(url, isAudio) {
                try {
                    if (!url || typeof url !== 'string') return;
                    var abs = toAbs(url);
                    if (abs.indexOf('http://') !== 0 && abs.indexOf('https://') !== 0) return;
                    if (window.AndroidMediaBridge && AndroidMediaBridge.onMediaFound) {
                        AndroidMediaBridge.onMediaFound(abs, bestTitle(), !!isAudio);
                    }
                } catch(e) {}
            }
            function looksLikeMediaUrl(u) {
                if (!u || typeof u !== 'string') return false;
                var l = u.toLowerCase();
                if (l.indexOf('http') !== 0) return false;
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
                    || l.indexOf('userapi.com') !== -1
                    || l.indexOf('mime=audio') !== -1
                    || l.indexOf('mime%3daudio') !== -1;
            }
            function isAudioUrlHint(u) {
                var l = (u || '').toLowerCase();
                return /\.(mp3|m4a|aac|ogg|opus|flac|wav)(\?|${'$'})/i.test(l)
                    || l.indexOf('mime=audio') !== -1
                    || l.indexOf('mime%3daudio') !== -1
                    || l.indexOf('mp3-preview') !== -1
                    || l.indexOf('get-mp3') !== -1
                    || l.indexOf('vkuseraudio') !== -1
                    || l.indexOf('bcbits.com/stream') !== -1
                    || l.indexOf('dzcdn.net/stream') !== -1
                    || (l.indexOf('audio') !== -1 && (l.indexOf('mycdn.me') !== -1 || l.indexOf('okcdn') !== -1 || l.indexOf('sndcdn') !== -1));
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
            function scanJsonText(txt) {
                try {
                    if (!txt || txt.length > 900000 || txt.indexOf('http') === -1) return;
                    if (txt.indexOf('"streamingData"') !== -1) {
                        try { scanYoutubePlayerData(JSON.parse(txt)); } catch(e) {}
                    }
                    var matches = txt.replace(/\\\//g, '/').match(/https?:\/\/[^"'\\\s<>]+/g);
                    if (!matches) return;
                    for (var i = 0; i < matches.length; i++) {
                        var u = matches[i];
                        var audHint = isAudioUrlHint(u);
                        if (looksLikeMediaUrl(u) || audHint) {
                            report(u, audHint);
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
            if (!window.__vdSnifferInstalled) {
                window.__vdSnifferInstalled = true;
                var OrigAudio = window.Audio;
                if (OrigAudio) {
                    window.Audio = function(src) {
                        if (src) report(src, true);
                        return arguments.length ? new OrigAudio(src) : new OrigAudio();
                    };
                    window.Audio.prototype = OrigAudio.prototype;
                }
                try {
                    var desc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'src');
                    if (desc && desc.set) {
                        Object.defineProperty(HTMLMediaElement.prototype, 'src', {
                            configurable: true,
                            enumerable: desc.enumerable,
                            get: function() { return desc.get.call(this); },
                            set: function(val) {
                                var isAud = (this.tagName === 'AUDIO') || (OrigAudio && (this instanceof OrigAudio));
                                if (val) report(val, isAud);
                                return desc.set.call(this, val);
                            }
                        });
                    }
                } catch(e) {}
                try {
                    var origPlay = HTMLMediaElement.prototype.play;
                    HTMLMediaElement.prototype.play = function() {
                        var u = this.currentSrc || this.src;
                        var isAud = (this.tagName === 'AUDIO') || (OrigAudio && (this instanceof OrigAudio));
                        if (u) report(u, isAud);
                        return origPlay.apply(this, arguments);
                    };
                    var origLoad = HTMLMediaElement.prototype.load;
                    HTMLMediaElement.prototype.load = function() {
                        var u = this.currentSrc || this.src;
                        var isAud = (this.tagName === 'AUDIO') || (OrigAudio && (this instanceof OrigAudio));
                        if (u) report(u, isAud);
                        return origLoad.apply(this, arguments);
                    };
                } catch(e) {}
                if (window.fetch) {
                    var origFetch = window.fetch;
                    window.fetch = function() {
                        var p = origFetch.apply(this, arguments);
                        p.then(function(resp) {
                            try {
                                var rUrl = resp.url || '';
                                var ct = (resp.headers && resp.headers.get ? (resp.headers.get('content-type') || '') : '').toLowerCase();
                                if (ct.indexOf('audio/') === 0 || ct.indexOf('video/') === 0 || ct.indexOf('mpegurl') !== -1 || ct.indexOf('dash+xml') !== -1) {
                                    report(rUrl, ct.indexOf('audio/') === 0);
                                } else if (ct.indexOf('json') !== -1 || ct.indexOf('javascript') !== -1 || ct.indexOf('text/plain') !== -1) {
                                    resp.clone().text().then(scanJsonText).catch(function(){});
                                }
                            } catch(e) {}
                        }).catch(function(){});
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
                                if (ct.indexOf('audio/') === 0 || ct.indexOf('video/') === 0 || ct.indexOf('mpegurl') !== -1 || ct.indexOf('dash+xml') !== -1) {
                                    report(rUrl, ct.indexOf('audio/') === 0);
                                } else if ((!this.responseType || this.responseType === 'text' || this.responseType === 'json') &&
                                    (ct.indexOf('json') !== -1 || rUrl.indexOf('ok.ru') !== -1 || rUrl.indexOf('vk.') !== -1 || rUrl.indexOf('yandex') !== -1 || rUrl.indexOf('soundcloud') !== -1)) {
                                    var txt = typeof this.responseText === 'string' ? this.responseText : (this.response ? JSON.stringify(this.response) : '');
                                    scanJsonText(txt);
                                }
                            } catch(e) {}
                        });
                        return origSend.apply(this, arguments);
                    };
                } catch(e) {}
                setInterval(scanDomAndPerf, 1500);
            }
            scanDomAndPerf();
        })();
        """.trimIndent()
    }

    val webView = remember {
        WebView(context).apply {
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                loadWithOverviewMode = true
                useWideViewPort = true
                userAgentString = MediaStreamParser.DEFAULT_USER_AGENT
            }
            addJavascriptInterface(
                object {
                    @JavascriptInterface
                    fun onMediaFound(url: String?, trackTitle: String?, isAudioHint: Boolean) {
                        if (!url.isNullOrBlank() && url.startsWith("http")) {
                            val title = trackTitle?.takeIf { it.isNotBlank() } ?: latestPageTitle
                            latestOnResourceSeen(
                                url,
                                latestPageUrl,
                                title,
                                MediaStreamParser.DEFAULT_USER_AGENT,
                                isAudioHint
                            )
                        }
                    }
                },
                "AndroidMediaBridge"
            )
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
                                    webView.loadUrl(target)
                                }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                IconButton(
                    onClick = { webView.reload() },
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
                        }
                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                if (url != null) {
                                    currentPageUrl = url
                                    addressText = url
                                }
                                view?.evaluateJavascript(snifferJs, null)
                            }

                            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                super.doUpdateVisitedHistory(view, url, isReload)
                                if (url != null) {
                                    currentPageUrl = url
                                    addressText = url
                                }
                                view?.evaluateJavascript(snifferJs, null)
                            }

                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val resUrl = request?.url?.toString()
                                val isPost = request?.method?.equals("POST", ignoreCase = true) == true
                                if (resUrl != null && !isPost) {
                                    val ua = request.requestHeaders?.get("User-Agent")
                                        ?: MediaStreamParser.DEFAULT_USER_AGENT
                                    latestOnResourceSeen(resUrl, latestPageUrl, latestPageTitle, ua, false)
                                }
                                return super.shouldInterceptRequest(view, request)
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                view?.evaluateJavascript(snifferJs, null)
                            }
                        }
                        loadUrl(initialUrl)
                    }
                }
            )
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
