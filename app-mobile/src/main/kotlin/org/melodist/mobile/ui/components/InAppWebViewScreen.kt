package org.melodist.mobile.ui.components

import android.annotation.SuppressLint
import android.net.Uri
import android.util.Log
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.melodist.api.UserSession
import org.melodist.mobile.ui.navigation.QqMusicLinkNavigator
import org.melodist.core.ui.R as CoreUiR

/**
 * 轻量级应用内系统 WebView 页面：仅按需创建，关闭时销毁释放内存，
 * 并仅对 `*.qq.com` 域自动同步当前账号的登录态 Cookie。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun InAppWebViewScreen(
    url: String,
    initialTitle: String = "",
    onClose: () -> Unit,
    onInterceptQqMusicLink: (String) -> Unit = {},
    qqCookies: Map<String, String> = emptyMap(),
    modifier: Modifier = Modifier,
) {
    val uriHandler = LocalUriHandler.current
    val surfaceColor = MaterialTheme.colorScheme.surface
    val surfaceColorArgb = surfaceColor.toArgb()
    var pageTitle by remember(url, initialTitle) { mutableStateOf(initialTitle.ifBlank { "网页详情" }) }
    var loadProgress by remember(url) { mutableIntStateOf(0) }
    var isPageVisible by remember(url) { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.let { wv ->
                wv.onPause()
                wv.stopLoading()
                wv.webChromeClient = null
                wv.webViewClient = WebViewClient()
                wv.loadUrl("about:blank")
                wv.clearHistory()
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.destroy()
            }
            webViewRef = null
        }
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding(),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = {
                        val wv = webViewRef
                        if (wv != null && wv.canGoBack()) {
                            wv.goBack()
                        } else {
                            onClose()
                        }
                    },
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_arrow_back),
                        contentDescription = "返回",
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = pageTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = {
                        val currentUrl = webViewRef?.url?.takeIf { it.startsWith("http") } ?: url
                        try {
                            uriHandler.openUri(currentUrl)
                        } catch (e: Exception) {
                            Log.w("InAppWebView", "Failed to open external browser for $currentUrl", e)
                        }
                    },
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_open_in_new),
                        contentDescription = "在浏览器打开",
                    )
                }
                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_close),
                        contentDescription = "关闭",
                    )
                }
            }

            if (loadProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { loadProgress / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        syncQqMusicCookiesIfAllowed(url, qqCookies)
                        WebView(ctx).apply {
                            val webView = this
                            setBackgroundColor(surfaceColorArgb)
                            layoutParams =
                                ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                )
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                allowFileAccess = false
                                allowContentAccess = false
                                useWideViewPort = true
                                loadWithOverviewMode = true
                                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                userAgentString = "$userAgentString QQMusic/20050009"
                            }
                            CookieManager.getInstance().apply {
                                setAcceptCookie(true)
                                setAcceptThirdPartyCookies(webView, true)
                            }
                            webChromeClient =
                                object : WebChromeClient() {
                                    override fun onProgressChanged(
                                        view: WebView?,
                                        newProgress: Int,
                                    ) {
                                        loadProgress = newProgress
                                        if (newProgress >= 85) {
                                            isPageVisible = true
                                        }
                                    }

                                    override fun onReceivedTitle(
                                        view: WebView?,
                                        title: String?,
                                    ) {
                                        if (!title.isNullOrBlank() && !title.startsWith("http")) {
                                            pageTitle = title
                                        }
                                    }
                                }
                            webViewClient =
                                object : WebViewClient() {
                                    override fun onPageCommitVisible(
                                        view: WebView?,
                                        url: String?,
                                    ) {
                                        isPageVisible = true
                                    }

                                    override fun onPageFinished(
                                        view: WebView?,
                                        url: String?,
                                    ) {
                                        isPageVisible = true
                                    }

                                    override fun onReceivedError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        error: WebResourceError?,
                                    ) {
                                        if (request?.isForMainFrame == true) {
                                            isPageVisible = true
                                        }
                                    }

                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                    ): Boolean {
                                        val targetUrl = request?.url?.toString().orEmpty()
                                        if (targetUrl.isBlank()) return false

                                        if (targetUrl.startsWith("qqmusic://", ignoreCase = true)) {
                                            val unwrapped = QqMusicLinkNavigator.extractActionableTarget(targetUrl)
                                            if (!unwrapped.isNullOrBlank()) {
                                                if (QqMusicLinkNavigator.isRecognizedShareLink(unwrapped)) {
                                                    onInterceptQqMusicLink(unwrapped)
                                                } else if (unwrapped.startsWith("http", ignoreCase = true)) {
                                                    syncQqMusicCookiesIfAllowed(unwrapped, qqCookies)
                                                    view?.loadUrl(unwrapped)
                                                }
                                            }
                                            return true
                                        }

                                        if (QqMusicLinkNavigator.isRecognizedShareLink(targetUrl)) {
                                            onInterceptQqMusicLink(targetUrl)
                                            return true
                                        }

                                        return !targetUrl.startsWith("http://", ignoreCase = true) &&
                                            !targetUrl.startsWith("https://", ignoreCase = true)
                                    }
                                }
                            webViewRef = this
                            loadUrl(url)
                        }
                    },
                )

                androidx.compose.animation.AnimatedVisibility(
                    visible = !isPageVisible,
                    exit = fadeOut(animationSpec = tween(durationMillis = 200)),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .background(surfaceColor),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(36.dp),
                            strokeWidth = 3.dp,
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = "正在加载页面…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

private fun syncQqMusicCookiesIfAllowed(
    url: String,
    providedCookies: Map<String, String> = emptyMap(),
) {
    val host =
        runCatching {
            Uri
                .parse(url)
                .host
                .orEmpty()
                .lowercase()
        }.getOrDefault("")
    if (host != "qq.com" && !host.endsWith(".qq.com")) return

    val mergedCookies = linkedMapOf<String, String>()
    if (providedCookies.isNotEmpty()) {
        mergedCookies.putAll(providedCookies)
    } else if (UserSession.isLoggedIn) {
        val profile = UserSession.profile
        mergedCookies.putAll(profile.cookies)
        if (profile.uin.isNotBlank()) {
            mergedCookies.putIfAbsent("uin", profile.uin)
            mergedCookies.putIfAbsent("qqmusic_uin", profile.uin)
        }
        if (profile.musicKey.isNotBlank()) {
            mergedCookies.putIfAbsent("qm_keyst", profile.musicKey)
            mergedCookies.putIfAbsent("qqmusic_key", profile.musicKey)
            mergedCookies.putIfAbsent("musickey", profile.musicKey)
        }
        if (profile.encryptedUin.isNotBlank()) {
            mergedCookies.putIfAbsent("euin", profile.encryptedUin)
        }
    }
    if (mergedCookies.isEmpty()) return

    val cookieManager = CookieManager.getInstance()
    cookieManager.setAcceptCookie(true)
    val domains = listOf("https://y.qq.com", "https://i.y.qq.com", "https://i2.y.qq.com")
    mergedCookies.forEach { (key, value) ->
        if (key.isNotBlank() && value.isNotBlank()) {
            val header = "$key=$value; Domain=.y.qq.com; Path=/"
            domains.forEach { domainUrl ->
                cookieManager.setCookie(domainUrl, header)
            }
        }
    }
    cookieManager.flush()
}
