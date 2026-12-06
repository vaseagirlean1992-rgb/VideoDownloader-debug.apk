package com.example.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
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
import org.json.JSONArray

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebBrowserExtractorScreen(
    initialUrl: String,
    preferredOutputType: MediaOutputType,
    detectedStreams: List<DetectedStream>,
    autoCloseOnDetect: Boolean,
    onResourceSeen: (resourceUrl: String, pageUrl: String, pageTitle: String, userAgent: String?) -> Unit,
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

    val webView = remember {
        WebView(context).apply {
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
                                    onPageTitleChanged(title)
                                }
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                if (url != null) {
                                    currentPageUrl = url
                                    addressText = url
                                }
                            }

                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val resUrl = request?.url?.toString()
                                if (resUrl != null) {
                                    val ua = request.requestHeaders?.get("User-Agent")
                                        ?: MediaStreamParser.DEFAULT_USER_AGENT
                                    onResourceSeen(resUrl, currentPageUrl, currentPageTitle, ua)
                                }
                                return super.shouldInterceptRequest(view, request)
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                val page = url ?: currentPageUrl
                                val js = """
                                    (function() {
                                        var urls = [];
                                        document.querySelectorAll('video, audio, source').forEach(function(el) {
                                            if (el.src) urls.push(el.src);
                                            if (el.currentSrc) urls.push(el.currentSrc);
                                        });
                                        if (window.performance && performance.getEntriesByType) {
                                            performance.getEntriesByType('resource').forEach(function(r) {
                                                if (/\.(m3u8|mpd|mp4|mp3|m4a|webm|aac)/i.test(r.name)) {
                                                    urls.push(r.name);
                                                }
                                            });
                                        }
                                        return JSON.stringify(urls);
                                    })();
                                """.trimIndent()
                                view?.evaluateJavascript(js) { rawJson ->
                                    try {
                                        val clean = rawJson?.trim('"')?.replace("\\\"", "\"")?.replace("\\/", "/")
                                        if (!clean.isNullOrBlank() && clean.startsWith("[")) {
                                            val arr = JSONArray(clean)
                                            for (i in 0 until arr.length()) {
                                                val found = arr.optString(i)
                                                if (found.startsWith("http")) {
                                                    onResourceSeen(found, page, currentPageTitle, MediaStreamParser.DEFAULT_USER_AGENT)
                                                }
                                            }
                                        }
                                    } catch (_: Exception) {
                                    }
                                }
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
                            val isBestQuality = !stream.isAudioOnly && (stream.height >= 1080 || (index == 0 && stream.height > 0))
                            val qualityBadgeBg = when {
                                stream.isAudioOnly -> MintSection.copy(alpha = 0.22f)
                                isBestQuality -> MintSection.copy(alpha = 0.22f)
                                stream.height >= 720 -> VioletPrimary.copy(alpha = 0.28f)
                                else -> Color.White.copy(alpha = 0.10f)
                            }
                            val qualityBadgeFg = when {
                                stream.isAudioOnly -> MintSection
                                isBestQuality -> MintSection
                                stream.height >= 720 -> VioletBright
                                else -> Color.White
                            }
                            val qualityText = stream.qualityLabel.ifBlank { stream.formatTag.uppercase() }
                            val tierLabel = strings.describeShortTier(stream.height)
                            val metaParts = buildList {
                                if (tierLabel.isNotEmpty()) add(tierLabel)
                                add(stream.formatTag.uppercase())
                                if (stream.sizeBytes > 0L) {
                                    add(MediaStoreSaver.formatFileSize(stream.sizeBytes))
                                } else if (stream.bandwidthBps > 0L) {
                                    val kbps = stream.bandwidthBps / 1000L
                                    if (kbps >= 1000L) {
                                        add(String.format("%.1f Mbps", stream.bandwidthBps / 1_000_000.0))
                                    } else {
                                        add("$kbps kbps")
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
                                                    if (stream.isProbing && stream.height == 0) {
                                                        CircularProgressIndicator(
                                                            modifier = Modifier.size(11.dp),
                                                            strokeWidth = 1.6.dp,
                                                            color = qualityBadgeFg
                                                        )
                                                    }
                                                    Text(
                                                        text = qualityText,
                                                        style = MaterialTheme.typography.labelMedium,
                                                        fontWeight = FontWeight.Bold,
                                                        color = qualityBadgeFg
                                                    )
                                                }
                                            }
                                            Text(
                                                text = if (stream.isProbing && stream.height == 0) {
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
                                    val mp4Label = when {
                                        stream.isAudioOnly -> "MP4"
                                        stream.height > 0 -> "MP4 ${stream.height}p"
                                        stream.qualityLabel.isNotBlank() && stream.qualityLabel != stream.formatTag.uppercase() ->
                                            "MP4 ${stream.qualityLabel}"
                                        else -> "MP4"
                                    }
                                    FilledTonalButton(
                                        onClick = {
                                            onDownloadStream(stream, MediaOutputType.VIDEO)
                                        },
                                        colors = ButtonDefaults.filledTonalButtonColors(
                                            containerColor = if (isBestQuality) MintSection else VioletPrimary,
                                            contentColor = if (isBestQuality) Color.Black else Color.White
                                        ),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                        modifier = Modifier
                                            .heightIn(min = 42.dp)
                                            .testTag("stream_mp4_button_$index")
                                    ) {
                                        Icon(Icons.Filled.VideoFile, null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = mp4Label,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1
                                        )
                                    }
                                    Spacer(Modifier.width(6.dp))
                                    FilledTonalButton(
                                        onClick = {
                                            onDownloadStream(stream, MediaOutputType.AUDIO)
                                        },
                                        colors = ButtonDefaults.filledTonalButtonColors(
                                            containerColor = MintSection.copy(alpha = 0.22f),
                                            contentColor = MintSection
                                        ),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                        modifier = Modifier
                                            .heightIn(min = 42.dp)
                                            .testTag("stream_mp3_button_$index")
                                    ) {
                                        Icon(Icons.Filled.AudioFile, null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = "MP3",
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
