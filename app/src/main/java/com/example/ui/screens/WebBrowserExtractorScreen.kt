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
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.example.download.WebAdBlocker
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.DarkBackground
import com.example.ui.theme.DarkSurface
import com.example.ui.theme.DarkSurfaceElevated
import com.example.ui.theme.DarkSurfaceHigh
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.MintSection
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VioletBright
import com.example.ui.theme.VioletHeaderEnd
import com.example.ui.theme.VioletHeaderStart
import com.example.ui.theme.VioletPrimary
import com.example.ui.theme.WarningOrange
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
fun WebBrowserExtractorScreen(
    initialUrl: String,
    preferredLanguageCode: String = "en",
    preferredOutputType: MediaOutputType,
    detectedStreams: List<DetectedStream>,
    autoCloseOnDetect: Boolean,
    blockedUrlPatterns: List<String> = emptyList(),
    adBlockerEnabled: Boolean = true,
    onToggleAdBlocker: (Boolean) -> Unit = {},
    onResourceSeen: (resourceUrl: String, pageUrl: String, pageTitle: String, userAgent: String?, hintIsAudio: Boolean, hintLanguage: String?) -> Unit,
    onPageChanged: (String) -> Unit = {},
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
    var canGoForward by remember { mutableStateOf(false) }
    var pageErrorMessage by remember { mutableStateOf<String?>(null) }
    var isBlankPageHintVisible by remember { mutableStateOf(false) }
    var lastJsError by remember { mutableStateOf<String?>(null) }
    var isWebViewDisposed by remember { mutableStateOf(false) }
    var popupWebView by remember { mutableStateOf<WebView?>(null) }
    var popupTitle by remember { mutableStateOf("") }
    var popupProgress by remember { mutableIntStateOf(0) }

    val latestOnResourceSeen by rememberUpdatedState(onResourceSeen)
    val latestOnPageChanged by rememberUpdatedState(onPageChanged)
    val latestOnPageTitleChanged by rememberUpdatedState(onPageTitleChanged)
    val latestPageUrl by rememberUpdatedState(currentPageUrl)
    val latestPageTitle by rememberUpdatedState(currentPageTitle)
    val latestLanguageCode by rememberUpdatedState(preferredLanguageCode)
    val latestBlockedUrlPatterns by rememberUpdatedState(blockedUrlPatterns)

    val bridgeState = remember {
        object {
            @Volatile var pageUrl: String = initialUrl
            @Volatile var pageTitle: String = ""
            @Volatile var blockedPatterns: List<String> = blockedUrlPatterns
            @Volatile var adBlockerEnabled: Boolean = adBlockerEnabled
            @Volatile var activeUa: String = MediaStreamParser.DEFAULT_USER_AGENT
            @Volatile var resourceCallback: (String, String, String, String?, Boolean, String?) -> Unit = onResourceSeen
        }
    }
    SideEffect {
        bridgeState.pageUrl = currentPageUrl
        bridgeState.pageTitle = currentPageTitle
        bridgeState.blockedPatterns = blockedUrlPatterns
        bridgeState.adBlockerEnabled = adBlockerEnabled
        bridgeState.resourceCallback = onResourceSeen
    }

    fun isCisHostPreferringRussianOverEn(url: String): Boolean {
        val host = runCatching { Uri.parse(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return host.contains("yandex.") ||
            host.contains("kinopoisk.") ||
            host.endsWith("vk.com") || host.contains(".vk.com") ||
            host.endsWith("vk.ru") || host.contains(".vk.ru") ||
            host.endsWith("ok.ru") || host.contains(".ok.ru") ||
            host.contains("rutube.") ||
            host.contains("ivi.ru") ||
            host.contains("megogo.") ||
            host.contains("mail.ru") ||
            host.contains("dzen.ru")
    }

    fun acceptLanguageHeaderFor(url: String, langCode: String): String {
        val norm = langCode.lowercase()
        return when {
            norm.startsWith("ru") -> "ru-RU,ru;q=0.9,ro-RO;q=0.8,ro;q=0.7"
            norm.startsWith("ro") && isCisHostPreferringRussianOverEn(url) ->
                "ru-RU,ru;q=0.9,ro-RO;q=0.8,ro;q=0.7"
            norm.startsWith("ro") -> "ro-RO,ro;q=0.9,ru-RU;q=0.8,ru;q=0.7"
            norm.startsWith("en") -> "en-US,en;q=0.9"
            else -> "$norm,ru;q=0.8,en;q=0.6"
        }
    }

    val compatShimJs = remember(preferredLanguageCode) {
        val normLang = preferredLanguageCode.lowercase()
        val navLangsJson = when {
            normLang.startsWith("ru") -> """["ru-RU","ru","ro-RO","ro"]"""
            normLang.startsWith("ro") -> """["ro-RO","ro","ru-RU","ru"]"""
            normLang.startsWith("en") -> """["en-US","en"]"""
            else -> """["$normLang","ru-RU","en-US"]"""
        }
        val preferRuOnCis = normLang.startsWith("ro") || normLang.startsWith("ru")
        """
        (function() {
            try {
                var h = (window.location && window.location.hostname || '').toLowerCase();
                var isCis = $preferRuOnCis && /(^|\.)(yandex\.|kinopoisk\.|vk\.com|vk\.ru|ok\.ru|rutube\.|ivi\.ru|megogo\.|mail\.ru|dzen\.ru)/.test(h);
                var langs = isCis ? ["ru-RU","ru","ro-RO","ro"] : $navLangsJson;
                var primary = langs[0];
                Object.defineProperty(navigator, 'language', { get: function() { return primary; }, configurable: true });
                Object.defineProperty(navigator, 'languages', { get: function() { return langs; }, configurable: true });
            } catch(e) {}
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
            function isStreamProfileToken(s) {
                if (!s) return true;
                var u = s.trim();
                if (/^(?:mp4|vod|voddash|vodhls|dash|hls|abr|mdrm|shq|hq|fhd|uhd)(?:[\s._-]|${'$'})/i.test(u)) return true;
                if (/^(?:mp4|vod|dash|hls)[_-]?(?:hi|lo|hd|sd|shq|hq)\b/i.test(u)) return true;
                if (/^\d{3,4}p(?:[\s._-]|${'$'})/i.test(u)) return true;
                if (/^\d{2,4}\s*k(?:bps)?${'$'}/i.test(u)) return true;
                if (/^(?:video|audio|stream|auto|original|default|und|unk)${'$'}/i.test(u)) return true;
                return false;
            }
            function cleanLangStr(v) {
                if (!v || typeof v !== 'string') return '';
                var s = v.replace(/[\r\n\t]+/g, ' ').trim();
                if (s.length < 2 || s.length > 48) return '';
                if (/^https?:\/\//i.test(s) || /^[0-9.:/]+${'$'}/.test(s)) return '';
                if (isStreamProfileToken(s)) return '';
                return s;
            }
            function looksLikeLangKeyword(s) {
                var c = cleanLangStr(s);
                if (!c) return false;
                return /(?:^|[\s._-])(ru|rus|en|eng|ro|ron|rum|uk|ukr|ua|lt|lit|es|spa|fr|fra|fre|de|deu|ger|it|ita|pt|por|tr|tur|pl|pol|ja|jpn|ko|kor|zh|zho|chi|ar|ara|hi|hin|orig|dub)(?:${'$'}|[\s._-])|рус|англ|укр|румын|молд|литов|исп|фран|нем|итал|португ|тур|польск|япон|коре|кит|араб|хинди|дубл|многоголос|одноголос|двухголос|закадр|озвуч|оригинал|russian|english|romanian|ukrainian|lithuanian|spanish|french|german|italian|portuguese|turkish|polish|japanese|korean|chinese|arabic|hindi|rusă|rusa|englez|român|ucrain|lituan|spaniol|francez|german|italian|portughez|turc|polonez|original|dubbing/i.test(c);
            }
            function report(url, isAudio, langHint) {
                try {
                    if (!url || typeof url !== 'string') return;
                    var abs = toAbs(url);
                    if (abs.indexOf('http://') !== 0 && abs.indexOf('https://') !== 0) return;
                    var lClean = cleanLangStr(langHint);
                    window.__vdReported = window.__vdReported || {};
                    window.__vdReportedCount = window.__vdReportedCount || 0;
                    var key = abs + '|' + lClean;
                    if (window.__vdReported[key]) return;
                    if (window.__vdReportedCount > 2500) return;
                    window.__vdReported[key] = 1;
                    window.__vdReportedCount++;
                    if (window.AndroidMediaBridge && AndroidMediaBridge.onMediaFound) {
                        AndroidMediaBridge.onMediaFound(abs, bestTitle(), !!isAudio, lClean);
                    }
                } catch(e) {}
            }
            function looksLikeMediaUrl(u) {
                if (!u || typeof u !== 'string') return false;
                var l = u.toLowerCase();
                if (l.indexOf('http') !== 0) return false;
                if (l.indexOf('avatars.mds.yandex.net') !== -1 || l.indexOf('yastatic.net') !== -1) return false;
                if (/\.(js|css|png|jpg|jpeg|gif|webp|svg|woff2?|ttf|ico|vtt|srt)(\?|${'$'})/i.test(l)) return false;
                if (/(?:^|\/)(?:init(?:[._-][^/]*)?|seg-\d+|chunk-\d+|frag-\d+)\.(?:mp4|m4s|m4a|ts|webm)(\?|${'$'})/i.test(l)) return false;
                return /\.(m3u8|mpd|mp4|mp3|m4a|webm|aac|ogg|opus|flac|wav)(\?|${'$'}|#)/i.test(l)
                    || l.indexOf('videoplayback') !== -1
                    || l.indexOf('vcdn.biz') !== -1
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
                    || l.indexOf('mime%3daudio') !== -1
                    || l.indexOf('mime=video') !== -1
                    || l.indexOf('mime%3dvideo') !== -1;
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
                            var ytLang = (f.audioTrack && (f.audioTrack.displayName || f.audioTrack.id)) || '';
                            if (window.AndroidMediaBridge && AndroidMediaBridge.onMediaFound) {
                                AndroidMediaBridge.onMediaFound(f.url, vTitle, isAud, cleanLangStr(ytLang));
                            }
                        }
                    }
                } catch(e) {}
            }
            var EXPLICIT_LANG_KEYS = {
                audio_lang:1, audiolang:1, track_lang:1, lang:1, language:1, lang_iso:1, iso:1, iso_639_1:1,
                lang_short_name:1, lang_short:1, lang_code:1, lang_orig:1, lang_name:1, lang_title:1, lang_label:1,
                display_name:1, audio_title:1, sound_lang:1, audio_language:1,
                localization:1, dub_title:1, dub_name:1, voice_name:1, translation:1,
                dub:1, dubbing:1, voice:1, voice_over:1, voiceover:1,
                translator:1, translator_name:1,
                audio_name:1, audioname:1, track_name:1, soundtrack:1, audio_track:1
            };
            var SOFT_LANG_KEYS = { title:1, name:1, label:1 };
            function extractCleanMediaUrls(textChunk) {
                var raw = textChunk.match(/https?:\/\/[^"'\\\s<>\[\]{}]+/g);
                if (!raw) return [];
                var out = [];
                for (var i = 0; i < raw.length; i++) {
                    var parts = raw[i].split(/,(?=https?:\/\/)/i);
                    for (var j = 0; j < parts.length; j++) {
                        var cleaned = parts[j].replace(/[,;)]+$/, '');
                        if (cleaned) out.push(cleaned);
                    }
                }
                return out;
            }
            function walkJsonForMedia(node, inheritedLang, isAudCtx, depth, budget) {
                if (!node || depth > 10) return;
                if (budget) {
                    budget.visited++;
                    if (budget.visited > 4000) return;
                }
                if (typeof node === 'string') {
                    if (node.indexOf('http') !== -1 && node.length < 4000) {
                        var normS = node.replace(/\\\//g, '/');
                        var urls = extractCleanMediaUrls(normS);
                        var searchFrom = 0;
                        for (var ui = 0; ui < urls.length && ui < 20; ui++) {
                            var u = urls[ui];
                            var uPos = normS.indexOf(u, searchFrom);
                            if (uPos >= 0) searchFrom = uPos + u.length;
                            var prefixChunk = uPos > 0 ? normS.slice(Math.max(0, uPos - 48), uPos) : '';
                            var bracketMatch = prefixChunk.match(/[\[{]([^\[\]{}]{2,40})[\]}]\s*${'$'}/);
                            var inlineLang = (bracketMatch && looksLikeLangKeyword(bracketMatch[1])) ? cleanLangStr(bracketMatch[1]) : inheritedLang;
                            var aud = isAudCtx || isAudioUrlHint(u);
                            if (looksLikeMediaUrl(u) || aud) {
                                report(u, aud, inlineLang);
                            }
                        }
                    }
                    return;
                }
                if (Array.isArray(node)) {
                    for (var ai = 0; ai < node.length; ai++) {
                        if (budget && budget.visited > 4000) return;
                        walkJsonForMedia(node[ai], inheritedLang, isAudCtx, depth + 1, budget);
                    }
                    return;
                }
                if (typeof node === 'object') {
                    var objLang = inheritedLang;
                    var objAud = isAudCtx;
                    var keys = Object.keys(node);
                    for (var ki = 0; ki < keys.length; ki++) {
                        var k = keys[ki];
                        var kl = k.toLowerCase();
                        var v = node[k];
                        if (typeof v === 'string') {
                            if (EXPLICIT_LANG_KEYS[kl]) {
                                var cl = cleanLangStr(v);
                                if (cl) objLang = cl;
                            } else if (SOFT_LANG_KEYS[kl] && looksLikeLangKeyword(v)) {
                                objLang = cleanLangStr(v);
                            }
                        } else if (kl === 'is_audio' || kl === 'audio_only' || kl === 'audioonly') {
                            if (v === true) objAud = true;
                        }
                    }
                    for (var kj = 0; kj < keys.length; kj++) {
                        if (budget && budget.visited > 4000) return;
                        var k2 = keys[kj];
                        var kl2 = k2.toLowerCase();
                        var childLang = looksLikeLangKeyword(k2) ? cleanLangStr(k2) : objLang;
                        var childAud = objAud || /^(audio|audios|audio_tracks|audiotracks|soundtracks)${'$'}/i.test(kl2);
                        walkJsonForMedia(node[k2], childLang, childAud, depth + 1, budget);
                    }
                }
            }
            function extractNearbyLangHint(normalizedTxt, url, knownPos) {
                try {
                    var idx = (typeof knownPos === 'number' && knownPos >= 0) ? knownPos : normalizedTxt.indexOf(url);
                    if (idx === -1) return '';
                    var prefixWin = normalizedTxt.slice(Math.max(0, idx - 60), idx);
                    var bracketM = prefixWin.match(/\[([^\[\]]{2,40})\]\s*${'$'}/);
                    if (bracketM && looksLikeLangKeyword(bracketM[1])) {
                        return cleanLangStr(bracketM[1]);
                    }
                    var win = normalizedTxt.slice(Math.max(0, idx - 260), Math.min(normalizedTxt.length, idx + url.length + 260));
                    var m = win.match(/"(?:lang_short_name|lang_short|lang_code|lang_orig|lang_name|lang_title|display_name|audio_title|sound_lang|audio_language|audio_lang|audioLang|lang|language|lang_iso|iso_639_1|localization|dub_title|dub|dubbing|voice|voiceover|voice_over|translator|translator_name|audio_name|audioName|track_name|soundtrack|audio_track)"\s*:\s*"([^"]{2,40})"/i);
                    return (m && m[1]) ? cleanLangStr(m[1]) : '';
                } catch(e) { return ''; }
            }
            function parseHlsBlobText(txt) {
                try {
                    if (!txt || txt.indexOf('#EXTM3U') === -1) return;
                    var lines = txt.split(/\r?\n/);
                    var audioGroupLang = {};
                    for (var i = 0; i < lines.length; i++) {
                        var line = (lines[i] || '').trim();
                        if (line.indexOf('#EXT-X-MEDIA:') === 0 && /TYPE=AUDIO/i.test(line)) {
                            var gid = (line.match(/GROUP-ID="([^"]+)"/i) || [])[1] || '';
                            var lg = (line.match(/LANGUAGE="([^"]+)"/i) || [])[1] || '';
                            var nm = (line.match(/NAME="([^"]+)"/i) || [])[1] || '';
                            var uri = (line.match(/URI="([^"]+)"/i) || [])[1] || '';
                            var hint = cleanLangStr((lg && nm && lg.toLowerCase() !== nm.toLowerCase()) ? (lg + ' - ' + nm) : (nm || lg));
                            if (gid && hint) audioGroupLang[gid] = hint;
                            if (uri && /^https?:\/\//i.test(uri)) report(uri, true, hint);
                        } else if (line.indexOf('#EXT-X-STREAM-INF') === 0) {
                            var sgid = (line.match(/AUDIO="([^"]+)"/i) || [])[1] || '';
                            var shint = audioGroupLang[sgid] || '';
                            for (var j = i + 1; j < lines.length; j++) {
                                var nxt = (lines[j] || '').trim();
                                if (!nxt) continue;
                                if (nxt.charAt(0) === '#') continue;
                                if (/^https?:\/\//i.test(nxt)) report(nxt, false, shint);
                                break;
                            }
                        }
                    }
                } catch(e) {}
            }
            function collectAudioTrackArrays(node, out, depth) {
                if (!node || depth > 16 || typeof node !== 'object') return;
                if (Array.isArray(node)) {
                    for (var i = 0; i < node.length; i++) collectAudioTrackArrays(node[i], out, depth + 1);
                    return;
                }
                var keys = Object.keys(node);
                for (var k = 0; k < keys.length; k++) {
                    var key = keys[k];
                    var val = node[key];
                    var kl = key.toLowerCase();
                    if (Array.isArray(val) && val.length > 1 &&
                        (kl === 'audio_tracks' || kl === 'audiotracks' || kl === 'audios' || kl === 'audio' ||
                         kl === 'audio_list' || kl === 'audio_streams' || kl === 'audio_variants' ||
                         kl === 'audio_langs' || kl === 'audiolangs' || kl === 'languages' || kl === 'langs' ||
                         kl === 'available_audios' || kl === 'available_audio_tracks' || kl === 'audio_options' ||
                         kl === 'soundtracks' || kl === 'voices' || kl === 'translators' || kl === 'translations' || kl === 'dubs' || kl === 'dubbing' ||
                         ((kl === 'tracks' || kl === 'streams') && val[0] && typeof val[0] === 'object' &&
                          (val[0].lang || val[0].lang_short || val[0].lang_iso || val[0].iso_639_1 || val[0].display_name || val[0].audio_title || val[0].voice_name)))) {
                        out.push(val);
                    } else if (val && typeof val === 'object') {
                        collectAudioTrackArrays(val, out, depth + 1);
                    }
                }
            }
            function firstNonEmptyProp(obj, keys) {
                for (var idx = 0; idx < keys.length; idx++) {
                    var val = obj[keys[idx]];
                    if (val !== undefined && val !== null && String(val).trim() !== '') return val;
                }
                return null;
            }
            function maybeProbeSiblingAudioTracks(parsed, apiUrl, reqMeta, rawFetchFn) {
                try {
                    if (!parsed || typeof parsed !== 'object' || typeof rawFetchFn !== 'function') return;
                    if (!apiUrl || apiUrl.indexOf('http') !== 0) return;
                    var method = ((reqMeta && reqMeta.method) || 'GET').toUpperCase();
                    var lowerApi = apiUrl.toLowerCase();
                    var isSafeStreamApiPost = method === 'POST' &&
                        /(?:\/info|\/stream|\/player|\/video|\/vod|\/playlist|\/manifest|\/p\/info|\/get_file|\/play|\/media|\/cdn|\/tracks|\/audio|\/ajax\/)/i.test(lowerApi);
                    if (method !== 'GET' && !isSafeStreamApiPost) return;
                    var arrays = [];
                    collectAudioTrackArrays(parsed, arrays, 0);
                    if (arrays.length === 0) return;
                    window.__vdSiblingAudioProbed = window.__vdSiblingAudioProbed || {};
                    var tracks = [];
                    for (var a = 0; a < arrays.length; a++) {
                        var arr = arrays[a];
                        for (var i = 0; i < arr.length; i++) {
                            var t = arr[i];
                            if (!t || typeof t !== 'object') continue;
                            var tKind = String(t.kind || t.type || '').toLowerCase();
                            if (tKind === 'subtitles' || tKind === 'subtitle' || tKind === 'captions' || tKind === 'chapters') continue;
                            var directCand = (typeof t.hls === 'string' && t.hls) ||
                                (typeof t.mpd === 'string' && t.mpd) ||
                                (typeof t.src === 'string' && t.src) ||
                                (typeof t.stream_url === 'string' && t.stream_url) ||
                                (typeof t.info_url === 'string' && t.info_url) ||
                                (typeof t.url === 'string' && t.url) || '';
                            var absCand = directCand ? toAbs(directCand) : '';
                            if (absCand && looksLikeMediaUrl(absCand)) continue;
                            var directApiUrl = (absCand && absCand.indexOf('http') === 0 && absCand !== apiUrl) ? absCand : '';
                            var tid = firstNonEmptyProp(t, [
                                'id', 'audio_id', 'audioId', 'track_id', 'trackId',
                                'audio_track_id', 'audioTrackId', 'stream_id', 'streamId',
                                'voice_id', 'voiceId', 'translator_id', 'translatorId',
                                'dub_id', 'lang_id', 'langId'
                            ]);
                            if (tid === null && !directApiUrl) continue;
                            var langHint = cleanLangStr(
                                t.lang || t.lang_short || t.lang_iso || t.iso_639_1 || t.lang_orig ||
                                t.display_name || t.audio_title || t.voice_name || t.title || t.name || t.label || ''
                            );
                            tracks.push({ id: tid !== null ? String(tid) : '', lang: langHint, directApiUrl: directApiUrl });
                        }
                    }
                    if (tracks.length === 0) return;
                    function trackRank(tr) {
                        var l = (tr.lang || '').toLowerCase();
                        if (/(?:^|\b)(ru|rus)|рус|rusă|rusa/.test(l)) return 0;
                        if (/(?:^|\b)(ro|ron|rum)|румын|român/.test(l)) return 1;
                        if (/(?:^|\b)(uk|ukr|ua)|укр|ucrain/.test(l)) return 2;
                        if (/(?:^|\b)(en|eng)|англ|engl/.test(l)) return 3;
                        return 4;
                    }
                    tracks.sort(function(x, y) { return trackRank(x) - trackRank(y); });
                    var fetchedCount = 0;
                    for (var ti = 0; ti < tracks.length && fetchedCount < 5; ti++) {
                        (function(tr) {
                            try {
                                var fetchOpts = { method: method, credentials: 'include' };
                                if (reqMeta && reqMeta.headers) fetchOpts.headers = reqMeta.headers;
                                var targetHref = '';
                                var dedupKey = '';
                                if (tr.directApiUrl) {
                                    targetHref = tr.directApiUrl;
                                    dedupKey = targetHref;
                                    fetchOpts.method = 'GET';
                                } else {
                                    var uObj = new URL(apiUrl, window.location.href);
                                    var vidParam = uObj.searchParams.get('video_id') || uObj.searchParams.get('movie_id');
                                    if (vidParam && vidParam === tr.id) return;
                                    var candidateKeys = ['audio_id', 'audioId', 'audio_track_id', 'audioTrackId', 'audio_track', 'audioTrack', 'audio', 'audio_lang', 'audioLang', 'lang_id', 'langId', 'lang', 'track_id', 'trackId', 'stream_id', 'streamId', 'aid', 'voice_id', 'voiceId', 'translator_id', 'translatorId', 'dub_id'];
                                    if (method === 'GET') {
                                        var paramKey = 'audio_id';
                                        for (var pk = 0; pk < candidateKeys.length; pk++) {
                                            if (uObj.searchParams.has(candidateKeys[pk])) {
                                                paramKey = candidateKeys[pk];
                                                break;
                                            }
                                        }
                                        if (uObj.searchParams.get(paramKey) === tr.id) return;
                                        uObj.searchParams.set(paramKey, tr.id);
                                        targetHref = uObj.href;
                                        dedupKey = targetHref;
                                    } else if (reqMeta && typeof reqMeta.body === 'string' && reqMeta.body.trim().charAt(0) === '{') {
                                        var bodyObj = JSON.parse(reqMeta.body);
                                        var bKey = 'audio_id';
                                        for (var bk = 0; bk < candidateKeys.length; bk++) {
                                            if (Object.prototype.hasOwnProperty.call(bodyObj, candidateKeys[bk])) {
                                                bKey = candidateKeys[bk];
                                                break;
                                            }
                                        }
                                        if (String(bodyObj[bKey] || '') === tr.id) return;
                                        bodyObj[bKey] = /^\d+${'$'}/.test(tr.id) ? Number(tr.id) : tr.id;
                                        fetchOpts.body = JSON.stringify(bodyObj);
                                        targetHref = uObj.href;
                                        dedupKey = targetHref + '#' + tr.id;
                                    } else if (reqMeta && typeof reqMeta.body === 'string' && reqMeta.body.indexOf('=') !== -1) {
                                        var formParams = new URLSearchParams(reqMeta.body);
                                        var fKey = '';
                                        for (var fk = 0; fk < candidateKeys.length; fk++) {
                                            if (formParams.has(candidateKeys[fk])) {
                                                fKey = candidateKeys[fk];
                                                break;
                                            }
                                        }
                                        if (!fKey) return;
                                        if (formParams.get(fKey) === tr.id) return;
                                        formParams.set(fKey, tr.id);
                                        fetchOpts.body = formParams.toString();
                                        targetHref = uObj.href;
                                        dedupKey = targetHref + '#form#' + tr.id;
                                    } else {
                                        return;
                                    }
                                }
                                if (window.__vdSiblingAudioProbed[dedupKey]) return;
                                window.__vdSiblingAudioProbed[dedupKey] = 1;
                                fetchedCount++;
                                rawFetchFn(targetHref, fetchOpts).then(function(r) {
                                    if (!r || !r.ok) return '';
                                    return r.text();
                                }).then(function(bodyTxt) {
                                    if (!bodyTxt || bodyTxt.length > 600000) return;
                                    try {
                                        var obj = JSON.parse(bodyTxt);
                                        walkJsonForMedia(obj, tr.lang, false, 0, { visited: 0 });
                                    } catch(e) {
                                        scanJsonText(bodyTxt);
                                    }
                                }).catch(function(){});
                            } catch(e) {}
                        })(tracks[ti]);
                    }
                } catch(e) {}
            }
            function scanJsonText(txt, sourceUrl, reqMeta, rawFetchFn) {
                try {
                    if (!txt || txt.length > 600000) return;
                    var trimmed = txt.trim();
                    if (trimmed.indexOf('#EXTM3U') === 0) {
                        parseHlsBlobText(trimmed);
                    }
                    if (txt.indexOf('http') === -1) return;
                    if (txt.indexOf('"streamingData"') !== -1) {
                        try { scanYoutubePlayerData(JSON.parse(txt)); } catch(e) {}
                    }
                    if (trimmed.charAt(0) === '{' || trimmed.charAt(0) === '[') {
                        try {
                            var parsed = JSON.parse(trimmed);
                            walkJsonForMedia(parsed, '', false, 0, { visited: 0 });
                            maybeProbeSiblingAudioTracks(parsed, sourceUrl, reqMeta, rawFetchFn);
                            return;
                        } catch(e) {}
                    }
                    var normTxt = txt.replace(/\\\//g, '/');
                    var matches = extractCleanMediaUrls(normTxt);
                    if (!matches || matches.length === 0) return;
                    var searchFrom = 0;
                    var limit = Math.min(matches.length, 200);
                    for (var i = 0; i < limit; i++) {
                        var u = matches[i];
                        var audHint = isAudioUrlHint(u);
                        if (looksLikeMediaUrl(u) || audHint) {
                            var uPos = normTxt.indexOf(u, searchFrom);
                            if (uPos >= 0) searchFrom = uPos + u.length;
                            var pChunk = uPos > 0 ? normTxt.slice(Math.max(0, uPos - 48), uPos) : '';
                            var brM = pChunk.match(/[\[{]([^\[\]{}]{2,40})[\]}]\s*${'$'}/);
                            var lHint = (brM && looksLikeLangKeyword(brM[1])) ? cleanLangStr(brM[1]) : extractNearbyLangHint(normTxt, u, uPos);
                            report(u, audHint, lHint);
                        }
                    }
                } catch(e) {}
            }
            function scanDocumentTree(doc) {
                try {
                    if (!doc) return;
                    doc.querySelectorAll('video, audio, source').forEach(function(el) {
                        var isAud = el.tagName === 'AUDIO' || (el.parentElement && el.parentElement.tagName === 'AUDIO');
                        var elLang = el.getAttribute('label') || el.getAttribute('data-lang') || el.getAttribute('srclang') || el.getAttribute('data-voice') || '';
                        if (el.src) report(el.src, isAud, elLang);
                        if (el.currentSrc) report(el.currentSrc, isAud, elLang);
                    });
                    var docHref = (doc.location && doc.location.href) || window.location.href;
                    if (doc.__vdScriptsScannedUrl !== docHref) {
                        doc.__vdScriptsScannedUrl = docHref;
                        doc.querySelectorAll('script').forEach(function(sc) {
                            try {
                                var stxt = sc.textContent || '';
                                if (stxt.length > 40 && stxt.length <= 600000 && stxt.indexOf('http') !== -1 &&
                                    (stxt.indexOf('.m3u8') !== -1 || stxt.indexOf('.mpd') !== -1 || stxt.indexOf('.mp4') !== -1 || stxt.indexOf('.mp3') !== -1 ||
                                     stxt.indexOf('streams') !== -1 || stxt.indexOf('playlist') !== -1 || stxt.indexOf('audio_lang') !== -1 ||
                                     stxt.indexOf('audio_tracks') !== -1 || stxt.indexOf('audioTracks') !== -1 || stxt.indexOf('voices') !== -1 ||
                                     stxt.indexOf('translators') !== -1 || stxt.indexOf('translations') !== -1 || stxt.indexOf('Playerjs') !== -1 ||
                                     stxt.indexOf('playerjs') !== -1 || stxt.indexOf('vcdn') !== -1 ||
                                     stxt.indexOf('lang_short_name') !== -1 || stxt.indexOf('content_format') !== -1 || stxt.indexOf('soundtrack') !== -1)) {
                                    setTimeout(function() {
                                        scanJsonText(stxt, docHref, { method: 'GET' }, window.__vdRawFetch || null);
                                    }, 0);
                                }
                            } catch(e) {}
                        });
                    }
                    doc.querySelectorAll('iframe').forEach(function(ifr) {
                        try {
                            if (ifr.contentDocument) scanDocumentTree(ifr.contentDocument);
                        } catch(e) {}
                    });
                } catch(e) {}
            }
            function scanDomAndPerf() {
                try {
                    if (window.ytInitialPlayerResponse) {
                        scanYoutubePlayerData(window.ytInitialPlayerResponse);
                    }
                    scanDocumentTree(document);
                    if (window.performance && performance.getEntriesByType) {
                        var entries = performance.getEntriesByType('resource');
                        var startIdx = window.__vdPerfIdx || 0;
                        if (startIdx > entries.length) startIdx = 0;
                        for (var ei = startIdx; ei < entries.length; ei++) {
                            var rName = entries[ei] && entries[ei].name;
                            if (rName && looksLikeMediaUrl(rName)) {
                                report(rName, isAudioUrlHint(rName));
                            }
                        }
                        window.__vdPerfIdx = entries.length;
                    }
                } catch(e) {}
            }
            window.__vdSnifferScan = scanDomAndPerf;
            if (!window.__vdSnifferInstalled) {
                window.__vdSnifferInstalled = true;
                try {
                    if (window.URL && typeof URL.createObjectURL === 'function') {
                        var origCreateUrl = URL.createObjectURL;
                        URL.createObjectURL = function(obj) {
                            var res = origCreateUrl.apply(this, arguments);
                            try {
                                if (obj && typeof obj.text === 'function' && obj.size > 20 && obj.size <= 2500000) {
                                    var bType = (obj.type || '').toLowerCase();
                                    if (!bType || bType.indexOf('mpegurl') !== -1 || bType.indexOf('m3u8') !== -1 ||
                                        bType.indexOf('dash') !== -1 || bType.indexOf('mpd') !== -1 ||
                                        bType.indexOf('text') !== -1 || bType.indexOf('xml') !== -1 || bType.indexOf('json') !== -1) {
                                        obj.text().then(function(btxt) {
                                            if (!btxt) return;
                                            if (btxt.indexOf('#EXTM3U') !== -1) {
                                                parseHlsBlobText(btxt);
                                            } else if (btxt.indexOf('http') !== -1) {
                                                scanJsonText(btxt);
                                            }
                                        }).catch(function(){});
                                    }
                                }
                            } catch(e) {}
                            return res;
                        };
                    }
                } catch(e) {}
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
                function extractHeadersObj(h) {
                    if (!h) return null;
                    var out = {};
                    var count = 0;
                    try {
                        if (typeof h.forEach === 'function') {
                            h.forEach(function(val, key) { out[key] = val; count++; });
                        } else if (typeof h === 'object') {
                            var ks = Object.keys(h);
                            for (var hi = 0; hi < ks.length; hi++) { out[ks[hi]] = h[ks[hi]]; count++; }
                        }
                    } catch(e) {}
                    return count > 0 ? out : null;
                }
                var rawFetchRef = window.fetch ? window.fetch.bind(window) : null;
                if (window.fetch) {
                    var origFetch = window.fetch;
                    rawFetchRef = function(u, opts) { return origFetch.call(window, u, opts); };
                    window.__vdRawFetch = rawFetchRef;
                    window.fetch = function() {
                        var arg0 = arguments[0];
                        var arg1 = arguments[1] || {};
                        var fReqMethod = (arg1.method || (arg0 && arg0.method) || 'GET').toUpperCase();
                        var fReqBody = (typeof arg1.body === 'string') ? arg1.body : null;
                        var fReqHeaders = extractHeadersObj(arg1.headers) || extractHeadersObj(arg0 && arg0.headers);
                        var fMeta = { method: fReqMethod, body: fReqBody, headers: fReqHeaders };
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
                                    } else if ((ct.indexOf('json') !== -1 || ct.indexOf('text') !== -1 ||
                                            (ct === '' && (rl.indexOf('megogo') !== -1 || rl.indexOf('kinopoisk') !== -1 || rl.indexOf('ivi.') !== -1 || rl.indexOf('ok.ru') !== -1 || rl.indexOf('vk.') !== -1))) &&
                                        resp.ok && resp.type !== 'opaque' && !resp.bodyUsed &&
                                        typeof resp.clone === 'function' &&
                                        rl.indexOf('/_next/') === -1 && rl.indexOf('yastatic') === -1 &&
                                        rl.indexOf('metrika') === -1 && rl.indexOf('mc.yandex') === -1 &&
                                        rl.indexOf('passport') === -1 && rl.indexOf('sso.') === -1 &&
                                        rl.indexOf('clck') === -1 && rl.indexOf('sentry') === -1 && rl.indexOf('manifest.json') === -1) {
                                        var cl = parseInt((resp.headers && resp.headers.get && resp.headers.get('content-length')) || '0', 10);
                                        if (!(cl > 600000)) {
                                            resp.clone().text().then(function(bodyTxt) {
                                                setTimeout(function() {
                                                    scanJsonText(bodyTxt, rUrl, fMeta, rawFetchRef);
                                                }, 0);
                                            }).catch(function(){});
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
                    var origSetHdr = XMLHttpRequest.prototype.setRequestHeader;
                    XMLHttpRequest.prototype.open = function(method, url) {
                        this.__vdMethod = (method || 'GET').toUpperCase();
                        this.__vdUrl = url;
                        this.__vdHeaders = {};
                        return origOpen.apply(this, arguments);
                    };
                    XMLHttpRequest.prototype.setRequestHeader = function(k, v) {
                        try {
                            if (this.__vdHeaders && k) this.__vdHeaders[k] = v;
                        } catch(e) {}
                        return origSetHdr.apply(this, arguments);
                    };
                    XMLHttpRequest.prototype.send = function(body) {
                        this.__vdBody = (typeof body === 'string') ? body : null;
                        this.addEventListener('load', function() {
                            try {
                                var ct = (this.getResponseHeader('content-type') || '').toLowerCase();
                                var rUrl = this.responseURL || this.__vdUrl || '';
                                var rl = rUrl.toLowerCase();
                                if (ct.indexOf('audio/') === 0 || ct.indexOf('video/') === 0 || ct.indexOf('mpegurl') !== -1 || ct.indexOf('dash+xml') !== -1) {
                                    report(rUrl, ct.indexOf('audio/') === 0);
                                } else if (ct.indexOf('json') !== -1 || ct.indexOf('mpegurl') !== -1 || ct.indexOf('dash+xml') !== -1 ||
                                    ((ct === '' || ct.indexOf('text') !== -1) && (rl.indexOf('ok.ru') !== -1 || rl.indexOf('vk.') !== -1 || rl.indexOf('soundcloud') !== -1 || rl.indexOf('ivi.') !== -1 || rl.indexOf('kinopoisk') !== -1 || rl.indexOf('megogo') !== -1))) {
                                    var txt = '';
                                    if (this.responseType === 'json') {
                                        if (this.response) txt = JSON.stringify(this.response);
                                    } else if (!this.responseType || this.responseType === 'text') {
                                        txt = this.responseText || '';
                                    }
                                    if (txt && txt.length <= 600000) {
                                        var xUrl = toAbs(rUrl);
                                        var xMeta = { method: this.__vdMethod || 'GET', body: this.__vdBody || null, headers: this.__vdHeaders || null };
                                        setTimeout(function() {
                                            scanJsonText(txt, xUrl, xMeta, rawFetchRef);
                                        }, 0);
                                    }
                                }
                            } catch(e) {}
                        });
                        return origSend.apply(this, arguments);
                    };
                } catch(e) {}
                setInterval(scanDomAndPerf, 3500);
            }
            scanDomAndPerf();
        })();
        """.trimIndent()
    }

    fun closePopupWebView() {
        if (popupWebView == null) return
        popupWebView = null
        popupTitle = ""
        popupProgress = 0
        runCatching { CookieManager.getInstance().flush() }
    }

    fun buildCleanMobileUa(rawUa: String): String {
        return rawUa
            .replace(Regex(""";\s*wv\b"""), "")
            .replace("Version/4.0 ", "")
            .ifBlank { MediaStreamParser.DEFAULT_USER_AGENT }
    }

    fun configureBrowserWebView(target: WebView, desktopMode: Boolean) {
        target.apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            isFocusable = true
            isFocusableInTouchMode = true
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            val realSystemUa = buildCleanMobileUa(settings.userAgentString)
            val chromeVer = Regex("""Chrome/([0-9.]+)""").find(realSystemUa)?.groupValues?.getOrNull(1) ?: "131.0.0.0"
            val desktopUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chromeVer Safari/537.36"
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
                userAgentString = if (desktopMode) desktopUa else realSystemUa
            }
        }
    }

    val webView = remember {
        WebView(context).apply {
            configureBrowserWebView(this, desktopMode = false)
            bridgeState.activeUa = settings.userAgentString.ifBlank { MediaStreamParser.DEFAULT_USER_AGENT }
            runCatching {
                ServiceWorkerController.getInstance().serviceWorkerWebSettings.apply {
                    allowContentAccess = true
                    allowFileAccess = true
                    blockNetworkLoads = false
                    cacheMode = WebSettings.LOAD_DEFAULT
                }
            }
            addJavascriptInterface(
                object {
                    @JavascriptInterface
                    fun onMediaFound(url: String?, trackTitle: String?, isAudioHint: Boolean, langHint: String? = null) {
                        if (!url.isNullOrBlank() && url.startsWith("http")) {
                            val title = trackTitle?.takeIf { it.isNotBlank() } ?: bridgeState.pageTitle
                            bridgeState.resourceCallback(
                                url,
                                bridgeState.pageUrl,
                                title,
                                bridgeState.activeUa,
                                isAudioHint,
                                langHint?.takeIf { it.isNotBlank() }
                            )
                        }
                    }

                    @JavascriptInterface
                    fun onJsError(message: String?) {
                        val clean = message?.trim()?.take(140)
                        if (!clean.isNullOrBlank()) {
                            post {
                                if (lastJsError == null) {
                                    lastJsError = clean
                                }
                            }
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
    SideEffect {
        bridgeState.activeUa = if (isDesktopMode) desktopBrowserUa else mobileBrowserUa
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
                var els = b.querySelectorAll('a,button,input,img,video,svg,h1,h2,h3');
                for (var i = 0; i < els.length; i++) {
                    var el = els[i];
                    var r = el.getBoundingClientRect();
                    if (el.tagName === 'VIDEO' && r.width >= 120 && r.height >= 80 && isVis(el)) {
                        return 1;
                    }
                    if (r.width >= 16 && r.height >= 16 && (r.width < vw * 0.96 || r.height < vh * 0.96) && isVis(el) && isUnoccluded(el)) {
                        uiCount++;
                        if (uiCount >= 2) break;
                    }
                }
                var host = (window.location && window.location.hostname || '').toLowerCase();
                if ((host === 'hd.kinopoisk.ru' || host.endsWith('.hd.kinopoisk.ru')) &&
                    b.querySelector('video, [class*="Player"], [class*="player"], [class*="Spinner"], [class*="spinner"]')) {
                    return 1;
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

    fun loadUrlWithLanguageHeaders(targetUrl: String) {
        if (isWebViewDisposed) return
        val acceptLang = acceptLanguageHeaderFor(targetUrl, latestLanguageCode)
        webView.loadUrl(targetUrl, mapOf("Accept-Language" to acceptLang))
    }

    fun applyDesktopModeAndReload(enableDesktop: Boolean) {
        isDesktopMode = enableDesktop
        pageErrorMessage = null
        isBlankPageHintVisible = false
        lastJsError = null
        webView.settings.userAgentString = if (enableDesktop) desktopBrowserUa else mobileBrowserUa
        webView.settings.useWideViewPort = true
        webView.settings.loadWithOverviewMode = true
        val cur = currentPageUrl
        if (cur.startsWith("http://") || cur.startsWith("https://")) {
            loadUrlWithLanguageHeaders(cur)
        } else {
            webView.reload()
        }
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
            loadUrlWithLanguageHeaders(currentPageUrl.ifBlank { initialUrl })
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

    fun navigateBackInBrowser(exitIfAtRoot: Boolean) {
        if (webView.canGoBack()) {
            webView.goBack()
            return
        }
        val curClean = currentPageUrl.trimEnd('/')
        val initClean = initialUrl.trimEnd('/')
        val rootUrl = runCatching {
            val u = Uri.parse(currentPageUrl.ifBlank { initialUrl })
            if (!u.scheme.isNullOrBlank() && !u.host.isNullOrBlank()) "${u.scheme}://${u.host}" else null
        }.getOrNull()?.trimEnd('/')
        when {
            initClean.isNotBlank() && !curClean.equals(initClean, ignoreCase = true) -> {
                pageErrorMessage = null
                isBlankPageHintVisible = false
                loadUrlWithLanguageHeaders(initialUrl)
            }
            !rootUrl.isNullOrBlank() && !curClean.equals(rootUrl, ignoreCase = true) -> {
                pageErrorMessage = null
                isBlankPageHintVisible = false
                loadUrlWithLanguageHeaders(rootUrl)
            }
            exitIfAtRoot -> onClose()
        }
    }

    BackHandler {
        navigateBackInBrowser(exitIfAtRoot = true)
    }

    DisposableEffect(Unit) {
        onDispose {
            isWebViewDisposed = true
            val orphanPopup = popupWebView
            popupWebView = null
            runCatching { CookieManager.getInstance().flush() }
            if (orphanPopup != null) {
                runCatching { (orphanPopup.parent as? ViewGroup)?.removeView(orphanPopup) }
                runCatching { orphanPopup.stopLoading() }
                runCatching { orphanPopup.destroy() }
            }
            runCatching { (webView.parent as? ViewGroup)?.removeView(webView) }
            webView.stopLoading()
            webView.destroy()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBackground)
    ) {
        // Browser Top Bar (URL Row + Quick Controls Row with prominent AdBlock pill)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Brush.horizontalGradient(listOf(VioletHeaderStart, VioletHeaderEnd)))
                .windowInsetsPadding(WindowInsets.statusBars)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = Color.Black.copy(alpha = 0.28f),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 14.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier.weight(1f),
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
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Text,
                                    imeAction = ImeAction.Go
                                ),
                                keyboardActions = KeyboardActions(
                                    onGo = {
                                        val target = MediaStreamParser.resolveBrowserInputUrl(addressText)
                                        if (target.isNotBlank()) {
                                            pageErrorMessage = null
                                            isBlankPageHintVisible = false
                                            loadUrlWithLanguageHeaders(target)
                                        }
                                    }
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("browser_url_input")
                            )
                        }
                        if (addressText.isNotEmpty()) {
                            IconButton(
                                onClick = { addressText = "" },
                                modifier = Modifier
                                    .size(36.dp)
                                    .testTag("browser_clear_url_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = strings.clearUrl,
                                    tint = Color.White.copy(alpha = 0.72f),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                IconButton(
                    onClick = onClose,
                    modifier = Modifier.testTag("browser_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = strings.close,
                        tint = Color.White
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 12.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { navigateBackInBrowser(exitIfAtRoot = false) },
                    modifier = Modifier.testTag("browser_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = strings.back,
                        tint = Color.White
                    )
                }

                IconButton(
                    onClick = {
                        if (webView.canGoForward()) {
                            webView.goForward()
                            canGoForward = webView.canGoForward()
                        }
                    },
                    enabled = canGoForward,
                    modifier = Modifier.testTag("browser_forward_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = strings.forward,
                        tint = if (canGoForward) Color.White else Color.White.copy(alpha = 0.35f)
                    )
                }

                IconButton(
                    onClick = {
                        pageErrorMessage = null
                        isBlankPageHintVisible = false
                        val cur = currentPageUrl
                        if (cur.startsWith("http://") || cur.startsWith("https://")) {
                            loadUrlWithLanguageHeaders(cur)
                        } else {
                            webView.reload()
                        }
                    },
                    modifier = Modifier.testTag("browser_reload_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = strings.reload,
                        tint = Color.White
                    )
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

                Spacer(modifier = Modifier.weight(1f))

                Box(
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .clickable {
                            val nextState = !adBlockerEnabled
                            bridgeState.adBlockerEnabled = nextState
                            onToggleAdBlocker(nextState)
                            android.widget.Toast.makeText(
                                context,
                                if (nextState) strings.adBlockerOnStatus else strings.adBlockerOffStatus,
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                            val cur = currentPageUrl
                            if (cur.startsWith("http://") || cur.startsWith("https://")) {
                                loadUrlWithLanguageHeaders(cur)
                            } else {
                                webView.reload()
                            }
                        }
                        .testTag("browser_ad_blocker_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        color = if (adBlockerEnabled) {
                            Color(0xFF0E3D2E).copy(alpha = 0.92f)
                        } else {
                            Color.Black.copy(alpha = 0.30f)
                        },
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (adBlockerEnabled) {
                                MintSection.copy(alpha = 0.9f)
                            } else {
                                Color.White.copy(alpha = 0.25f)
                            }
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Shield,
                                contentDescription = null,
                                tint = if (adBlockerEnabled) MintSection else Color.White.copy(alpha = 0.55f),
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (adBlockerEnabled) strings.adBlockChipOn else strings.adBlockChipOff,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (adBlockerEnabled) Color.White else Color.White.copy(alpha = 0.78f),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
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
                                canGoForward = view?.canGoForward() == true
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
                                return try {
                                    closePopupWebView()
                                    val childWebView = WebView(context).apply {
                                        configureBrowserWebView(this, desktopMode = isDesktopMode)
                                        settings.setSupportMultipleWindows(false)
                                        webChromeClient = object : WebChromeClient() {
                                            override fun onProgressChanged(v: WebView?, newProgress: Int) {
                                                popupProgress = newProgress
                                            }

                                            override fun onReceivedTitle(v: WebView?, title: String?) {
                                                if (!title.isNullOrBlank()) {
                                                    popupTitle = title
                                                }
                                            }

                                            override fun onCloseWindow(window: WebView?) {
                                                closePopupWebView()
                                            }
                                        }
                                        webViewClient = object : WebViewClient() {
                                            @Volatile
                                            var curPopupPageUrl: String = bridgeState.pageUrl

                                            override fun shouldOverrideUrlLoading(
                                                childView: WebView?,
                                                request: WebResourceRequest?
                                            ): Boolean {
                                                val uri = request?.url ?: return false
                                                val scheme = uri.scheme?.lowercase().orEmpty()
                                                if (scheme == "http" || scheme == "https") {
                                                    val targetUrl = uri.toString()
                                                    if (bridgeState.adBlockerEnabled &&
                                                        !WebAdBlocker.isAuthOrVerificationPage(targetUrl) &&
                                                        WebAdBlocker.isAdOrTrackerRequest(targetUrl, isMainFrame = false, bridgeState.blockedPatterns, bridgeState.pageUrl)
                                                    ) {
                                                        childView?.post { closePopupWebView() }
                                                        return true
                                                    }
                                                    curPopupPageUrl = targetUrl
                                                    return false
                                                }
                                                if (scheme == "about" || scheme == "data" || scheme == "blob" || scheme == "javascript") {
                                                    return false
                                                }
                                                if (scheme == "intent") {
                                                    val fallback = Regex("""S\.browser_fallback_url=([^;]+)""")
                                                        .find(uri.toString())?.groupValues?.getOrNull(1)
                                                    if (!fallback.isNullOrBlank()) {
                                                        val decoded = Uri.decode(fallback)
                                                        if (decoded.startsWith("http://") || decoded.startsWith("https://")) {
                                                            curPopupPageUrl = decoded
                                                            childView?.post { childView.loadUrl(decoded) }
                                                        }
                                                    }
                                                }
                                                return true
                                            }

                                            override fun onPageStarted(
                                                childView: WebView?,
                                                url: String?,
                                                favicon: Bitmap?
                                            ) {
                                                if (!url.isNullOrBlank()) {
                                                    curPopupPageUrl = url
                                                    if (bridgeState.adBlockerEnabled &&
                                                        !WebAdBlocker.isAuthOrVerificationPage(url) &&
                                                        WebAdBlocker.isAdOrTrackerRequest(url, isMainFrame = false, bridgeState.blockedPatterns, bridgeState.pageUrl)
                                                    ) {
                                                        childView?.post { closePopupWebView() }
                                                        return
                                                    }
                                                    if (popupTitle.isBlank()) {
                                                        popupTitle = runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("")
                                                    }
                                                }
                                            }

                                            override fun shouldInterceptRequest(
                                                childView: WebView?,
                                                request: WebResourceRequest?
                                            ): WebResourceResponse? {
                                                val resUrl = request?.url?.toString()
                                                val isMain = request?.isForMainFrame == true
                                                if (resUrl != null &&
                                                    bridgeState.adBlockerEnabled &&
                                                    WebAdBlocker.isAdOrTrackerRequest(resUrl, isMain, bridgeState.blockedPatterns, curPopupPageUrl)
                                                ) {
                                                    return WebAdBlocker.emptyAdBlockResponse(resUrl)
                                                }
                                                return super.shouldInterceptRequest(childView, request)
                                            }

                                            override fun onPageFinished(childView: WebView?, url: String?) {
                                                super.onPageFinished(childView, url)
                                                if (!url.isNullOrBlank()) {
                                                    curPopupPageUrl = url
                                                }
                                                runCatching { CookieManager.getInstance().flush() }
                                            }
                                        }
                                    }
                                    popupWebView = childWebView
                                    transport.webView = childWebView
                                    resultMsg.sendToTarget()
                                    true
                                } catch (_: Throwable) {
                                    closePopupWebView()
                                    false
                                }
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val uri = request?.url ?: return false
                                val scheme = uri.scheme?.lowercase().orEmpty()
                                if (scheme == "http" || scheme == "https") {
                                    return false
                                }
                                if (scheme == "about" ||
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
                                            view?.post { loadUrlWithLanguageHeaders(decoded) }
                                        }
                                    }
                                }
                                return true
                            }

                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                canGoForward = view?.canGoForward() == true
                                if (url != null) {
                                    currentPageUrl = url
                                    addressText = url
                                    pageErrorMessage = null
                                    isBlankPageHintVisible = false
                                    lastJsError = null
                                    latestOnPageChanged(url)
                                }
                                val isAuthPage = WebAdBlocker.isAuthOrVerificationPage(url ?: currentPageUrl)
                                if (!isAuthPage) {
                                    view?.evaluateJavascript(compatShimJs, null)
                                    if (bridgeState.adBlockerEnabled) {
                                        view?.evaluateJavascript(WebAdBlocker.AD_BLOCK_JS, null)
                                    }
                                }
                            }

                            override fun onPageCommitVisible(view: WebView?, url: String?) {
                                super.onPageCommitVisible(view, url)
                                canGoForward = view?.canGoForward() == true
                                val isAuthPage = WebAdBlocker.isAuthOrVerificationPage(url ?: currentPageUrl)
                                if (!isAuthPage) {
                                    view?.evaluateJavascript(compatShimJs, null)
                                    if (bridgeState.adBlockerEnabled) {
                                        view?.evaluateJavascript(WebAdBlocker.AD_BLOCK_JS, null)
                                    }
                                    view?.evaluateJavascript(snifferJs, null)
                                }
                            }

                            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                super.doUpdateVisitedHistory(view, url, isReload)
                                canGoForward = view?.canGoForward() == true
                                if (url != null) {
                                    currentPageUrl = url
                                    addressText = url
                                    latestOnPageChanged(url)
                                }
                                val isAuthPage = WebAdBlocker.isAuthOrVerificationPage(url ?: currentPageUrl)
                                if (!isAuthPage) {
                                    val adSweep = if (bridgeState.adBlockerEnabled) {
                                        "if(window.__vdAdBlockSweep){window.__vdAdBlockSweep();}"
                                    } else {
                                        ""
                                    }
                                    view?.evaluateJavascript(
                                        "${adSweep}if(window.__vdSnifferScan){window.__vdSnifferScan();}",
                                        null
                                    )
                                }
                            }

                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val resUrl = request?.url?.toString()
                                val isMain = request?.isForMainFrame == true
                                val snapPageUrl = bridgeState.pageUrl
                                val snapTitle = bridgeState.pageTitle
                                val snapBlocked = bridgeState.blockedPatterns
                                val snapAdBlockOn = bridgeState.adBlockerEnabled
                                val snapUa = bridgeState.activeUa
                                if (resUrl != null &&
                                    snapAdBlockOn &&
                                    WebAdBlocker.isAdOrTrackerRequest(resUrl, isMain, snapBlocked, snapPageUrl)
                                ) {
                                    return WebAdBlocker.emptyAdBlockResponse(resUrl)
                                }
                                val isPost = request?.method?.equals("POST", ignoreCase = true) == true
                                if (resUrl != null && !isPost && !WebAdBlocker.isAuthOrVerificationPage(snapPageUrl)) {
                                    val pathLower = resUrl.substringBefore('?').substringBefore('#').lowercase()
                                    val isStaticNonMedia = pathLower.endsWith(".js") || pathLower.endsWith(".css") ||
                                        pathLower.endsWith(".png") || pathLower.endsWith(".jpg") || pathLower.endsWith(".jpeg") ||
                                        pathLower.endsWith(".gif") || pathLower.endsWith(".webp") || pathLower.endsWith(".svg") ||
                                        pathLower.endsWith(".woff") || pathLower.endsWith(".woff2") || pathLower.endsWith(".ttf") ||
                                        pathLower.endsWith(".ico") || pathLower.endsWith(".ts") || pathLower.endsWith(".m4s")
                                    if (!isStaticNonMedia) {
                                        val ua = request.requestHeaders?.get("User-Agent") ?: snapUa
                                        bridgeState.resourceCallback(resUrl, snapPageUrl, snapTitle, ua, false, null)
                                    }
                                }
                                return super.shouldInterceptRequest(view, request)
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                canGoForward = view?.canGoForward() == true
                                runCatching { CookieManager.getInstance().flush() }
                                val isAuthPage = WebAdBlocker.isAuthOrVerificationPage(url ?: currentPageUrl)
                                if (!isAuthPage) {
                                    view?.evaluateJavascript(compatShimJs, null)
                                    if (bridgeState.adBlockerEnabled) {
                                        view?.evaluateJavascript(WebAdBlocker.AD_BLOCK_JS, null)
                                    }
                                    view?.evaluateJavascript(snifferJs, null)
                                }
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
                        loadUrlWithLanguageHeaders(initialUrl)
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
                                if (pageErrorMessage?.contains("ERR_NAME_NOT_RESOLVED", ignoreCase = true) == true) {
                                    val fallbackQuery = runCatching {
                                        Uri.parse(currentPageUrl).host.orEmpty().removePrefix("www.")
                                    }.getOrDefault("").ifBlank {
                                        addressText.removePrefix("https://").removePrefix("http://").trimEnd('/')
                                    }
                                    if (fallbackQuery.isNotBlank()) {
                                        FilledTonalButton(
                                            onClick = {
                                                pageErrorMessage = null
                                                isBlankPageHintVisible = false
                                                val encoded = java.net.URLEncoder.encode(fallbackQuery, "UTF-8")
                                                loadUrlWithLanguageHeaders("https://www.google.com/search?q=$encoded")
                                            },
                                            modifier = Modifier.testTag("browser_search_google_fallback_button")
                                        ) {
                                            Text(strings.searchOnGoogle)
                                        }
                                    }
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
                            val isBestVideo = !stream.isDrmProtected && !stream.isAudioOnly && (stream.height >= 1080 || (index == 0 && stream.height > 0))
                            val isBestAudio = !stream.isDrmProtected && stream.isAudioOnly && (stream.audioBitrateKbps >= 300 || (stream.audioBitrateKbps >= 128 && detectedStreams.filter { it.isAudioOnly }.maxOfOrNull { it.audioBitrateKbps } == stream.audioBitrateKbps))
                            val isBestQuality = isBestVideo || isBestAudio
                            val stillProbing = stream.isProbing && stream.height == 0 && stream.audioBitrateKbps == 0 && !stream.isDrmProtected

                            val qualityBadgeBg = when {
                                stream.isDrmProtected -> WarningOrange.copy(alpha = 0.22f)
                                isBestQuality -> MintSection.copy(alpha = 0.22f)
                                stream.isAudioOnly -> MintSection.copy(alpha = 0.16f)
                                stream.height >= 720 -> VioletPrimary.copy(alpha = 0.28f)
                                else -> Color.White.copy(alpha = 0.10f)
                            }
                            val qualityBadgeFg = when {
                                stream.isDrmProtected -> WarningOrange
                                isBestQuality -> MintSection
                                stream.isAudioOnly -> MintSection
                                stream.height >= 720 -> VioletBright
                                else -> Color.White
                            }
                            val videoSizeText = if (!stream.isDrmProtected && !stream.isAudioOnly) {
                                MediaStoreSaver.formatCompactFileSize(stream.sizeBytes)
                            } else {
                                ""
                            }
                            val matchedAudioTrack = stream.availableAudioTracks.firstOrNull {
                                !stream.pairedAudioUrl.isNullOrBlank() && it.targetUrl == stream.pairedAudioUrl
                            } ?: stream.availableAudioTracks.firstOrNull()
                            val audioSizeBytes = when {
                                stream.isDrmProtected -> 0L
                                stream.isAudioOnly && stream.sizeBytes > 0L -> stream.sizeBytes
                                matchedAudioTrack != null && matchedAudioTrack.contentLengthBytes > 0L ->
                                    matchedAudioTrack.contentLengthBytes
                                stream.audioBitrateKbps > 0 && stream.durationSec > 0.0 ->
                                    ((stream.audioBitrateKbps * 1000.0 * stream.durationSec) / 8.0).toLong()
                                else -> 0L
                            }
                            val audioSizeText = MediaStoreSaver.formatCompactFileSize(audioSizeBytes)

                            val baseQualityText = when {
                                stream.isDrmProtected -> "DRM"
                                stream.isAudioOnly && stream.audioLanguage.isNotBlank() && stream.audioBitrateKbps > 0 ->
                                    "${stream.audioLanguage} • ${stream.audioBitrateKbps}k"
                                stream.isAudioOnly && stream.audioLanguage.isNotBlank() ->
                                    stream.audioLanguage
                                stream.isAudioOnly && stream.audioBitrateKbps > 0 -> "${stream.audioBitrateKbps} kbps"
                                else -> stream.qualityLabel.ifBlank { stream.formatTag.uppercase() }
                            }
                            val qualityBadgeText = when {
                                stream.isDrmProtected -> "DRM"
                                !stream.isAudioOnly && videoSizeText.isNotEmpty() -> "$baseQualityText-$videoSizeText"
                                stream.isAudioOnly && audioSizeText.isNotEmpty() -> "$baseQualityText-$audioSizeText"
                                else -> baseQualityText
                            }
                            val tierLabel = if (stream.isDrmProtected) {
                                ""
                            } else if (stream.isAudioOnly) {
                                strings.describeShortAudioTier(stream.audioBitrateKbps)
                            } else {
                                strings.describeShortTier(stream.height)
                            }
                            val metaParts = buildList {
                                if (stream.durationSec >= 1.0) {
                                    add(MediaStoreSaver.formatDuration((stream.durationSec * 1000.0).toLong()))
                                }
                                add(stream.formatTag.uppercase())
                                if (stream.isDrmProtected) {
                                    add(strings.drmProtectedHint)
                                } else {
                                    if (tierLabel.isNotEmpty()) add(tierLabel)
                                    if (!stream.isAudioOnly && MediaStreamParser.hasMultipleAudioLanguages(stream.availableAudioTracks)) {
                                        val langTracks = stream.availableAudioTracks.filter {
                                            MediaStreamParser.hasIdentifiableAudioLanguage(it)
                                        }
                                        val codes = langTracks
                                            .mapNotNull { it.languageCode.uppercase().takeIf { c -> c.isNotBlank() } ?: it.audioLanguageLabel.takeIf { l -> l.isNotBlank() } }
                                            .distinct()
                                            .take(4)
                                        val codesSuffix = if (codes.isNotEmpty()) " (${codes.joinToString(", ")})" else ""
                                        add("${langTracks.size} ${strings.audioLanguagesShort}$codesSuffix")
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
                                    if (stream.isDrmProtected) {
                                        FilledTonalButton(
                                            onClick = {
                                                val toastMsg = if (stream.drmReason.isNotBlank()) {
                                                    "${strings.drmProtectedToast} (${stream.drmReason})"
                                                } else {
                                                    strings.drmProtectedToast
                                                }
                                                android.widget.Toast.makeText(
                                                    context,
                                                    toastMsg,
                                                    android.widget.Toast.LENGTH_LONG
                                                ).show()
                                            },
                                            colors = ButtonDefaults.filledTonalButtonColors(
                                                containerColor = DarkSurfaceHigh,
                                                contentColor = WarningOrange
                                            ),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                            modifier = Modifier
                                                .heightIn(min = 44.dp)
                                                .testTag("stream_drm_button_$index")
                                        ) {
                                            Icon(Icons.Filled.Warning, null, modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text(
                                                text = "DRM",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1
                                            )
                                        }
                                    } else {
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

        val activePopup = popupWebView
        if (activePopup != null) {
            BackHandler {
                if (activePopup.canGoBack()) {
                    activePopup.goBack()
                } else {
                    closePopupWebView()
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(DarkBackground)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Brush.horizontalGradient(listOf(VioletHeaderStart, VioletHeaderEnd)))
                        .windowInsetsPadding(WindowInsets.statusBars)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = {
                        if (activePopup.canGoBack()) {
                            activePopup.goBack()
                        } else {
                            closePopupWebView()
                        }
                    }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = strings.back,
                            tint = Color.White
                        )
                    }
                    Text(
                        text = popupTitle.ifBlank { "Auth" },
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { closePopupWebView() }) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = strings.close,
                            tint = Color.White
                        )
                    }
                }
                if (popupProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { popupProgress / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp),
                        color = CyanAccent,
                        trackColor = Color.Transparent
                    )
                }
                key(activePopup) {
                    AndroidView(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.navigationBars),
                        factory = { activePopup },
                        onRelease = { wv ->
                            runCatching { CookieManager.getInstance().flush() }
                            runCatching { (wv.parent as? ViewGroup)?.removeView(wv) }
                            runCatching { wv.stopLoading() }
                            runCatching { wv.destroy() }
                        }
                    )
                }
            }
        }
    }
}
