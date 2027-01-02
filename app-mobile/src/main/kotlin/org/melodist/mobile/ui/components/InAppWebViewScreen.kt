package org.melodist.mobile.ui.components

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.melodist.api.MusicApiService
import org.melodist.api.QqMusicLinkParser
import org.melodist.api.UserSession
import org.melodist.api.getPlayUrl
import org.melodist.api.getSongDetail
import org.melodist.mobile.ui.navigation.QqMusicLinkNavigator
import org.melodist.model.AudioQualityTier
import java.util.concurrent.ConcurrentHashMap
import org.melodist.core.ui.R as CoreUiR

/**
 * 轻量级应用内系统 WebView 页面：仅按需创建，关闭时销毁释放内存，
 * 并仅对 `*.qq.com` 域自动同步当前账号的登录态 Cookie。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun InAppWebViewScreen(
    url: String,
    onClose: () -> Unit,
    onInterceptQqMusicLink: (String) -> Unit = {},
    qqCookies: Map<String, String> = emptyMap(),
    modifier: Modifier = Modifier,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val apiService = remember { MusicApiService.shared }
    val resolvedSongUrlCache = remember { ConcurrentHashMap<String, String>() }
    val surfaceColor = MaterialTheme.colorScheme.surface
    val surfaceColorArgb = surfaceColor.toArgb()
    var loadProgress by remember(url) { mutableIntStateOf(0) }
    var isPageVisible by remember(url) { mutableStateOf(false) }
    var hasPageCloseChrome by remember(url) { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var resolveSongJob by remember { mutableStateOf<Job?>(null) }
    var isDisposed by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_PAUSE -> {
                        resolveSongJob?.cancel()
                        resolveSongJob = null
                        webViewRef?.let { wv ->
                            wv.evaluateJavascript("window.__melodistPauseBgm && window.__melodistPauseBgm()", null)
                            wv.onPause()
                        }
                    }

                    Lifecycle.Event.ON_RESUME -> {
                        webViewRef?.onResume()
                    }

                    else -> {}
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            isDisposed = true
            resolveSongJob?.cancel()
            resolveSongJob = null
            webViewRef?.let { wv ->
                wv.removeJavascriptInterface("MelodistWebBridge")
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
        Box(modifier = Modifier.fillMaxSize()) {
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
                            mediaPlaybackRequiresUserGesture = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            userAgentString = "$userAgentString QQMusic/21000709"
                        }
                        CookieManager.getInstance().apply {
                            setAcceptCookie(true)
                            setAcceptThirdPartyCookies(webView, true)
                        }
                        addJavascriptInterface(
                            MelodistQqWebBridge(
                                onOpenUrl = { targetUrl ->
                                    webView.post {
                                        if (isDisposed || !isQqDomainUrl(webView.url)) return@post
                                        if (targetUrl.startsWith("http://", ignoreCase = true) ||
                                            targetUrl.startsWith("https://", ignoreCase = true)
                                        ) {
                                            syncQqMusicCookiesIfAllowed(targetUrl, qqCookies)
                                            webView.loadUrl(targetUrl)
                                        }
                                    }
                                },
                                onCloseWebView = {
                                    webView.post {
                                        if (!isDisposed) onClose()
                                    }
                                },
                                onResolveSongUrl = { songId, requestId ->
                                    webView.post {
                                        if (isDisposed || !isQqDomainUrl(webView.url)) return@post
                                        resolveSongJob?.cancel()
                                        resolveSongJob =
                                            scope.launch(Dispatchers.IO) {
                                                val cachedUrl = resolvedSongUrlCache[songId]
                                                val playUrl =
                                                    if (!cachedUrl.isNullOrBlank()) {
                                                        cachedUrl
                                                    } else {
                                                        try {
                                                            val id = songId.toLongOrNull() ?: 0L
                                                            val song = if (id > 0L) apiService.getSongDetail(songId = id) else null
                                                            if (song != null && song.songMid.isNotBlank()) {
                                                                val url =
                                                                    apiService
                                                                        .getPlayUrl(
                                                                            songMid = song.songMid,
                                                                            mediaMid = song.mediaMid,
                                                                            preferredTier = AudioQualityTier.Standard,
                                                                        ).url
                                                                        .orEmpty()
                                                                        .ifBlank {
                                                                            apiService
                                                                                .getPlayUrl(
                                                                                    songMid = song.songMid,
                                                                                    mediaMid = song.mediaMid,
                                                                                    preferredTier = AudioQualityTier.Standard,
                                                                                    forceTrial = true,
                                                                                ).url
                                                                                .orEmpty()
                                                                        }
                                                                if (url.isNotBlank()) {
                                                                    resolvedSongUrlCache[songId] = url
                                                                }
                                                                url
                                                            } else {
                                                                ""
                                                            }
                                                        } catch (e: Exception) {
                                                            if (e is CancellationException) throw e
                                                            Log.w("InAppWebView", "Failed to resolve BGM url for songId=$songId", e)
                                                            ""
                                                        }
                                                    }
                                                val quotedReqId = JSONObject.quote(requestId)
                                                val quotedUrl = JSONObject.quote(playUrl)
                                                webView.post {
                                                    if (isDisposed) return@post
                                                    webView.evaluateJavascript(
                                                        "window.__melodistOnSongUrlResolved && " +
                                                            "window.__melodistOnSongUrlResolved($quotedReqId, $quotedUrl)",
                                                        null,
                                                    )
                                                }
                                            }
                                    }
                                },
                                onPageCloseChromeChanged = { visible ->
                                    webView.post {
                                        if (!isDisposed && isQqDomainUrl(webView.url)) {
                                            hasPageCloseChrome = visible
                                        }
                                    }
                                },
                            ),
                            "MelodistWebBridge",
                        )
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
                            }
                        webViewClient =
                            object : WebViewClient() {
                                override fun onPageStarted(
                                    view: WebView?,
                                    url: String?,
                                    favicon: Bitmap?,
                                ) {
                                    hasPageCloseChrome = false
                                }

                                override fun onPageCommitVisible(
                                    view: WebView?,
                                    url: String?,
                                ) {
                                    isPageVisible = true
                                    injectQqMusicBridgeIfAllowed(view, url)
                                }

                                override fun onPageFinished(
                                    view: WebView?,
                                    url: String?,
                                ) {
                                    isPageVisible = true
                                    injectQqMusicBridgeIfAllowed(view, url)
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
                                            if (isDirectMediaShareLink(unwrapped)) {
                                                onInterceptQqMusicLink(unwrapped)
                                            } else if (unwrapped.startsWith("http", ignoreCase = true)) {
                                                syncQqMusicCookiesIfAllowed(unwrapped, qqCookies)
                                                view?.loadUrl(unwrapped)
                                            }
                                        }
                                        return true
                                    }

                                    if (isDirectMediaShareLink(targetUrl)) {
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

            if (loadProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { loadProgress / 100f },
                    modifier =
                        Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .statusBarsPadding(),
                )
            }

            if (!hasPageCloseChrome) {
                Surface(
                    onClick = onClose,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.52f),
                    contentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f),
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)),
                    shadowElevation = 0.dp,
                    modifier =
                        Modifier
                            .align(Alignment.TopEnd)
                            .statusBarsPadding()
                            .padding(end = 14.dp, top = 12.dp)
                            .size(32.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_close),
                            contentDescription = "关闭",
                            modifier = Modifier.size(16.dp),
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

private class MelodistQqWebBridge(
    private val onOpenUrl: (String) -> Unit,
    private val onCloseWebView: () -> Unit,
    private val onResolveSongUrl: (songId: String, requestId: String) -> Unit,
    private val onPageCloseChromeChanged: (Boolean) -> Unit,
) {
    @JavascriptInterface
    fun openUrl(url: String?) {
        val target = url?.trim().orEmpty()
        if (target.isNotBlank()) {
            onOpenUrl(target)
        }
    }

    @JavascriptInterface
    fun closeWebView() {
        onCloseWebView()
    }

    @JavascriptInterface
    fun resolveSongUrl(
        songId: String?,
        requestId: String?,
    ) {
        val id = songId?.trim().orEmpty()
        val reqId = requestId?.trim().orEmpty()
        if (id.isNotBlank() && reqId.isNotBlank()) {
            onResolveSongUrl(id, reqId)
        }
    }

    @JavascriptInterface
    fun onPageCloseChromeChanged(hasCloseChrome: Boolean) {
        onPageCloseChromeChanged.invoke(hasCloseChrome)
    }
}

private fun isQqDomainUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val host =
        runCatching {
            Uri
                .parse(url)
                .host
                .orEmpty()
                .lowercase()
        }.getOrDefault("")
    return host == "qq.com" || host.endsWith(".qq.com")
}

private fun isDirectMediaShareLink(url: String): Boolean =
    when (QqMusicLinkParser.parse(url)) {
        is QqMusicLinkParser.ParsedInput.PlaylistLink,
        is QqMusicLinkParser.ParsedInput.SongMidLink,
        is QqMusicLinkParser.ParsedInput.SongIdLink,
        is QqMusicLinkParser.ParsedInput.AlbumMidLink,
        is QqMusicLinkParser.ParsedInput.ArtistMidLink,
        is QqMusicLinkParser.ParsedInput.ListenTogether,
        -> true

        else -> false
    }

private const val QQ_MUSIC_BRIDGE_SHIM_JS =
    """
    (function() {
      if (window.__melodistBridgeInstalled) return;
      window.__melodistBridgeInstalled = true;
      var bgmAudio = null;
      var bgmSong = null;
      var bgmState = 'stop';
      var wantPlaying = false;
      var activePlayReqId = 0;
      var pendingSeekMs = 0;
      function ensureBgmAudio() {
        if (!bgmAudio) {
          bgmAudio = document.createElement('audio');
          bgmAudio.loop = true;
          bgmAudio.preload = 'auto';
          bgmAudio.addEventListener('playing', function() { bgmState = 'playing'; });
          bgmAudio.addEventListener('pause', function() {
            if (!wantPlaying) bgmState = 'pause';
          });
          bgmAudio.addEventListener('ended', function() {
            if (!wantPlaying) bgmState = 'stop';
          });
        }
        return bgmAudio;
      }
      function playUrlInBgm(url, seekMs) {
        var a = ensureBgmAudio();
        var applySeek = function() {
          if (seekMs > 0 && isFinite(seekMs)) {
            try { a.currentTime = seekMs / 1000; } catch (e) {}
          }
        };
        if (a.src !== url) {
          a.src = url;
        }
        if (a.readyState >= 1) {
          applySeek();
        } else if (seekMs > 0 && isFinite(seekMs)) {
          a.addEventListener('loadedmetadata', applySeek, { once: true });
        }
        wantPlaying = true;
        bgmState = 'playing';
        var pr = a.play();
        if (pr && pr.catch) {
          pr.catch(function() {
            wantPlaying = false;
            bgmState = 'pause';
          });
        }
      }
      window.__melodistOnSongUrlResolved = function(reqId, url) {
        if (String(reqId) !== String(activePlayReqId) || !wantPlaying) return;
        if (url) {
          if (bgmSong) bgmSong.songUrl = url;
          playUrlInBgm(url, pendingSeekMs);
        } else {
          wantPlaying = false;
          bgmState = 'pause';
        }
      };
      window.M = window.M || {};
      window.M.client = window.M.client || {};
      window.M.client.on = window.M.client.on || function() {};
      window.M.client.off = window.M.client.off || function() {};
      window.M.client.invoke = function(mod, method, params, cb) {
        var fn = typeof params === 'function' ? params : (typeof cb === 'function' ? cb : null);
        var p = (params && typeof params === 'object') ? params : {};
        if (mod === 'ui' && method === 'openUrl' && p.url) {
          if (window.MelodistWebBridge && window.MelodistWebBridge.openUrl) {
            window.MelodistWebBridge.openUrl(String(p.url));
          } else {
            location.href = String(p.url);
          }
          if (fn) fn({ code: 0, msg: '', data: {} });
          return;
        }
        if (mod === 'ui' && method === 'closeWebview') {
          if (window.MelodistWebBridge && window.MelodistWebBridge.closeWebView) {
            window.MelodistWebBridge.closeWebView();
          }
          if (fn) fn({ code: 0, msg: '', data: {} });
          return;
        }
        if (mod === 'media' && method === 'playSonglist') {
          activePlayReqId++;
          var list = Array.isArray(p.song) ? p.song : (Array.isArray(p.list) ? p.list : []);
          var first = list[0] || {};
          var songId = String(first.songid || first.id || '');
          var url = first.songUrl || first.url || '';
          pendingSeekMs = Number(p.initialSeekPos || 0);
          wantPlaying = true;
          bgmState = 'playing';
          if (bgmAudio && (!bgmSong || String(bgmSong.songid) !== songId)) {
            bgmAudio.pause();
          }
          bgmSong = {
            songid: Number(songId) || songId,
            songmid: first.songmid || '',
            songname: first.songname || '',
            songUrl: url
          };
          if (url) {
            playUrlInBgm(url, pendingSeekMs);
          } else if (songId && window.MelodistWebBridge && window.MelodistWebBridge.resolveSongUrl) {
            window.MelodistWebBridge.resolveSongUrl(songId, String(activePlayReqId));
          }
          if (fn) fn({ code: 0, msg: '', data: {} });
          return;
        }
        if (mod === 'media' && method === 'pauseSong') {
          wantPlaying = false;
          bgmState = 'pause';
          if (bgmAudio) {
            bgmAudio.pause();
          }
          if (fn) fn({ code: 0, msg: '', data: {} });
          return;
        }
        if (mod === 'media' && method === 'resumeSong') {
          if (bgmAudio && bgmAudio.src) {
            wantPlaying = true;
            bgmState = 'playing';
            var pr2 = bgmAudio.play();
            if (pr2 && pr2.catch) {
              pr2.catch(function() {
                wantPlaying = false;
                bgmState = 'pause';
              });
            }
            if (fn) fn({ code: 0, msg: '', data: {} });
          } else {
            if (fn) fn({ code: -1, msg: 'no active audio', data: {} });
          }
          return;
        }
        if (mod === 'media' && method === 'getCurrentSong') {
          var st = wantPlaying ? 'playing' : (bgmAudio && !bgmAudio.paused ? 'playing' : 'pause');
          var ct = bgmAudio && isFinite(bgmAudio.currentTime) ? Math.floor(bgmAudio.currentTime) : 0;
          if (fn) fn({
            code: 0,
            msg: '',
            data: {
              index: 0,
              state: bgmSong ? st : 'stop',
              currentTime: ct,
              list: bgmSong ? [bgmSong] : []
            }
          });
          return;
        }
        if (fn) fn({ code: 0, msg: '', data: {} });
      };
      window.__melodistPauseBgm = function() {
        wantPlaying = false;
        bgmState = 'pause';
        if (bgmAudio) {
          bgmAudio.pause();
        }
      };
      var lastCloseChromeVisible = null;
      var closeChromeTimer = null;
      var rootObserver = null;
      var chromeObserver = null;
      var observedChromeEl = null;
      function checkCloseChrome() {
        var chromeEl = document.getElementById('chrome');
        if (chromeEl && chromeEl !== observedChromeEl) {
          observedChromeEl = chromeEl;
          if (rootObserver) {
            try { rootObserver.disconnect(); } catch (e) {}
            rootObserver = null;
          }
          if (chromeObserver) {
            try { chromeObserver.disconnect(); } catch (e) {}
          }
          try {
            chromeObserver = new MutationObserver(scheduleCheckCloseChrome);
            chromeObserver.observe(chromeEl, {
              childList: true,
              subtree: true,
              attributes: true,
              attributeFilter: ['style', 'class', 'hidden']
            });
          } catch (e) {}
        }
        var btn = chromeEl ? chromeEl.querySelector('button[data-action="close"]') : null;
        var visible = false;
        if (btn) {
          var style = window.getComputedStyle(btn);
          var chromeStyle = window.getComputedStyle(chromeEl);
          var rect = btn.getBoundingClientRect();
          visible =
            style.display !== 'none' &&
            style.visibility !== 'hidden' &&
            chromeStyle.display !== 'none' &&
            chromeStyle.visibility !== 'hidden' &&
            rect.width > 0 &&
            rect.height > 0;
        }
        if (visible !== lastCloseChromeVisible) {
          lastCloseChromeVisible = visible;
          if (window.MelodistWebBridge && window.MelodistWebBridge.onPageCloseChromeChanged) {
            window.MelodistWebBridge.onPageCloseChromeChanged(visible);
          }
        }
      }
      function scheduleCheckCloseChrome() {
        if (closeChromeTimer) return;
        closeChromeTimer = setTimeout(function() {
          closeChromeTimer = null;
          checkCloseChrome();
        }, 150);
      }
      try {
        rootObserver = new MutationObserver(scheduleCheckCloseChrome);
        rootObserver.observe(document.documentElement, {
          childList: true,
          subtree: true
        });
      } catch (e) {}
      scheduleCheckCloseChrome();
      window.QQmusicJavaScriptBridgeClient = window.M.client;
      window.WebViewJavascriptBridge = window.WebViewJavascriptBridge || {};
      try {
        var ev = document.createEvent('Events');
        ev.initEvent('WebViewJavascriptBridgeReady', false, false);
        document.dispatchEvent(ev);
      } catch (e) {}
    })();
    """

private fun injectQqMusicBridgeIfAllowed(
    view: WebView?,
    url: String?,
) {
    if (view == null || !isQqDomainUrl(url)) return
    view.evaluateJavascript(QQ_MUSIC_BRIDGE_SHIM_JS, null)
}
