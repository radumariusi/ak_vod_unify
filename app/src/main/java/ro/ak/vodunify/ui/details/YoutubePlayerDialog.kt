package ro.ak.vodunify.ui.details

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import ro.ak.vodunify.ui.components.OutlinedButton
import ro.ak.vodunify.ui.components.openUrl

internal enum class YoutubeRemoteAction {
    NONE,
    CLOSE,
    TOGGLE_PLAY_PAUSE,
    SEEK_BACK,
    SEEK_FORWARD,
}

internal object YoutubePlayerHelper {
    private val VIDEO_KEY_RE = Regex("^[A-Za-z0-9_-]{6,32}$")
    private val EMBED_FALLBACK_ERRORS = setOf(101, 150, 152, 153)

    fun sanitizeVideoKey(raw: String?): String? {
        val trimmed = raw?.trim() ?: return null
        return trimmed.takeIf { VIDEO_KEY_RE.matches(it) }
    }

    fun watchUrl(videoKey: String): String =
        "https://www.youtube.com/watch?v=${videoKey.trim()}"

    fun embedUrl(videoKey: String): String =
        "https://www.youtube-nocookie.com/embed/${videoKey.trim()}?autoplay=1&rel=0&modestbranding=1&playsinline=1&enablejsapi=1"

    fun isEmbedFallbackError(errorCode: Int): Boolean =
        errorCode in EMBED_FALLBACK_ERRORS

    fun iframeHtml(videoKey: String): String {
        val safeKey = sanitizeVideoKey(videoKey) ?: videoKey.trim().replace("'", "")
        return """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8" />
              <meta name="referrer" content="strict-origin-when-cross-origin" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
              <style>
                html, body {
                  margin: 0;
                  padding: 0;
                  width: 100%;
                  height: 100%;
                  background: #000000;
                  overflow: hidden;
                }
                #player {
                  position: fixed;
                  inset: 0;
                  width: 100%;
                  height: 100%;
                }
              </style>
            </head>
            <body>
              <div id="player"></div>
              <script src="https://www.youtube.com/iframe_api"></script>
              <script>
                var akPlayer = null;
                function onYouTubeIframeAPIReady() {
                  akPlayer = new YT.Player('player', {
                    host: 'https://www.youtube-nocookie.com',
                    width: '100%',
                    height: '100%',
                    videoId: '$safeKey',
                    playerVars: {
                      autoplay: 1,
                      rel: 0,
                      modestbranding: 1,
                      playsinline: 1,
                      enablejsapi: 1,
                      origin: window.location.origin
                    },
                    events: {
                      onReady: function(e) {
                        try { e.target.playVideo(); } catch (_) {}
                      },
                      onError: function(e) {
                        if (window.AndroidBridge && typeof window.AndroidBridge.onPlayerError === 'function') {
                          window.AndroidBridge.onPlayerError(e.data);
                        }
                      }
                    }
                  });
                }
                window.akTogglePlay = function() {
                  if (!akPlayer || typeof akPlayer.getPlayerState !== 'function') return;
                  var state = akPlayer.getPlayerState();
                  if (state === 1) {
                    akPlayer.pauseVideo();
                  } else {
                    akPlayer.playVideo();
                  }
                };
                window.akSeekBy = function(deltaSeconds) {
                  if (!akPlayer || typeof akPlayer.getCurrentTime !== 'function') return;
                  var target = Math.max(0, (akPlayer.getCurrentTime() || 0) + deltaSeconds);
                  akPlayer.seekTo(target, true);
                };
              </script>
            </body>
            </html>
        """.trimIndent()
    }

    fun resolveRemoteKey(
        key: Key,
        type: KeyEventType,
        repeatCount: Int,
        onExternalButtonFocused: Boolean,
    ): YoutubeRemoteAction {
        if (type != KeyEventType.KeyDown) return YoutubeRemoteAction.NONE
        return when (key) {
            Key.Back, Key.Escape ->
                if (repeatCount == 0) YoutubeRemoteAction.CLOSE else YoutubeRemoteAction.NONE
            Key.DirectionLeft, Key.MediaRewind ->
                if (!onExternalButtonFocused) YoutubeRemoteAction.SEEK_BACK else YoutubeRemoteAction.NONE
            Key.DirectionRight, Key.MediaFastForward ->
                if (!onExternalButtonFocused) YoutubeRemoteAction.SEEK_FORWARD else YoutubeRemoteAction.NONE
            Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause, Key.Spacebar ->
                if (repeatCount == 0) YoutubeRemoteAction.TOGGLE_PLAY_PAUSE else YoutubeRemoteAction.NONE
            Key.DirectionCenter, Key.Enter, Key.NumPadEnter ->
                if (!onExternalButtonFocused && repeatCount == 0) {
                    YoutubeRemoteAction.TOGGLE_PLAY_PAUSE
                } else {
                    YoutubeRemoteAction.NONE
                }
            else -> YoutubeRemoteAction.NONE
        }
    }
}

internal class YoutubeAndroidBridge(
    private val onError: (Int) -> Unit,
) {
    @JavascriptInterface
    fun onPlayerError(code: Int) {
        onError(code)
    }
}

@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
fun YoutubePlayerDialog(
    videoKey: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val sanitized = remember(videoKey) { YoutubePlayerHelper.sanitizeVideoKey(videoKey) }

    if (sanitized == null) {
        LaunchedEffect(videoKey) {
            if (videoKey.isNotBlank()) {
                context.openUrl(YoutubePlayerHelper.watchUrl(videoKey))
            }
            currentOnDismiss()
        }
        return
    }

    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val bridge = remember(sanitized) {
        var fallbackTriggered = false
        YoutubeAndroidBridge { code ->
            if (YoutubePlayerHelper.isEmbedFallbackError(code)) {
                mainHandler.post {
                    if (!fallbackTriggered) {
                        fallbackTriggered = true
                        context.openUrl(YoutubePlayerHelper.watchUrl(sanitized))
                        currentOnDismiss()
                    }
                }
            }
        }
    }

    val webView = remember(sanitized) {
        runCatching {
            WebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                isFocusable = false
                isFocusableInTouchMode = false
                setBackgroundColor(android.graphics.Color.BLACK)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                webChromeClient = WebChromeClient()
                webViewClient = WebViewClient()
                addJavascriptInterface(bridge, "AndroidBridge")
                val originBaseUrl = "https://${context.packageName.ifBlank { "ro.ak.vodunify" }}/"
                loadDataWithBaseURL(
                    originBaseUrl,
                    YoutubePlayerHelper.iframeHtml(sanitized),
                    "text/html",
                    "utf-8",
                    null,
                )
            }
        }.getOrNull()
    }

    if (webView == null) {
        LaunchedEffect(sanitized) {
            context.openUrl(YoutubePlayerHelper.watchUrl(sanitized))
            currentOnDismiss()
        }
        return
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, webView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> webView.onPause()
                Lifecycle.Event.ON_RESUME -> webView.onResume()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(webView) {
        onDispose {
            mainHandler.removeCallbacksAndMessages(null)
            webView.removeJavascriptInterface("AndroidBridge")
            webView.onPause()
            webView.loadUrl("about:blank")
            webView.stopLoading()
            webView.removeAllViews()
            webView.destroy()
        }
    }

    Dialog(
        onDismissRequest = { currentOnDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        BackHandler { currentOnDismiss() }

        val playerFocus = remember { FocusRequester() }
        val externalFocus = remember { FocusRequester() }
        var externalFocused by remember { mutableStateOf(false) }

        LaunchedEffect(Unit) {
            runCatching { playerFocus.requestFocus() }
        }

        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .onPreviewKeyEvent { event ->
                    when (
                        YoutubePlayerHelper.resolveRemoteKey(
                            key = event.key,
                            type = event.type,
                            repeatCount = event.nativeKeyEvent.repeatCount,
                            onExternalButtonFocused = externalFocused,
                        )
                    ) {
                        YoutubeRemoteAction.CLOSE -> {
                            currentOnDismiss()
                            true
                        }
                        YoutubeRemoteAction.TOGGLE_PLAY_PAUSE -> {
                            webView.evaluateJavascript("window.akTogglePlay && window.akTogglePlay()", null)
                            true
                        }
                        YoutubeRemoteAction.SEEK_BACK -> {
                            webView.evaluateJavascript("window.akSeekBy && window.akSeekBy(-10)", null)
                            true
                        }
                        YoutubeRemoteAction.SEEK_FORWARD -> {
                            webView.evaluateJavascript("window.akSeekBy && window.akSeekBy(10)", null)
                            true
                        }
                        YoutubeRemoteAction.NONE -> false
                    }
                },
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .focusRequester(playerFocus)
                    .focusProperties { up = externalFocus }
                    .focusable(),
            )
            AndroidView(
                factory = { webView },
                modifier = Modifier.fillMaxSize(),
            )
            OutlinedButton(
                onClick = {
                    context.openUrl(YoutubePlayerHelper.watchUrl(sanitized))
                    currentOnDismiss()
                },
                compact = true,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
                    .focusRequester(externalFocus)
                    .focusProperties { down = playerFocus }
                    .onFocusChanged { externalFocused = it.hasFocus },
            ) {
                Text("Deschide în YouTube", maxLines = 1, softWrap = false)
            }
        }
    }
}
