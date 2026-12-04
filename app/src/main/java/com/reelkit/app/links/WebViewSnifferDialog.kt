package com.reelkit.app.links

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.reelkit.app.R
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebViewSnifferDialog(
    url: String,
    onCaptured: (String) -> Unit,
    onBlockedYouTube: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val captured = remember(url) { AtomicBoolean(false) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Text(stringResource(R.string.webview_open_page), style = MaterialTheme.typography.titleLarge)
            AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                factory = {
                    WebView(context).apply {
                        settings.javaScriptEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        settings.userAgentString =
                            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/123 Mobile Safari/537.36"
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val next = request?.url?.toString().orEmpty()
                                return when (PlatformPolicyGuard.check(next)) {
                                    LinkCheckResult.BlockedYouTube -> {
                                        post { onBlockedYouTube() }
                                        true
                                    }
                                    LinkCheckResult.Invalid -> true
                                    is LinkCheckResult.Allowed -> false
                                }
                            }

                            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                                val candidate = request?.url?.toString().orEmpty()
                                val status = PlatformPolicyGuard.check(candidate)
                                if (status !is LinkCheckResult.Allowed) {
                                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                                }
                                val ext = candidate.substringBefore('?').substringAfterLast('.').lowercase()
                                if (ext in setOf("mp4", "webm", "m4a") && captured.compareAndSet(false, true)) {
                                    post { onCaptured(candidate) }
                                }
                                return super.shouldInterceptRequest(view, request)
                            }
                        }
                        if (PlatformPolicyGuard.check(url) is LinkCheckResult.Allowed) {
                            loadUrl(url)
                        }
                    }
                },
                onRelease = { webView ->
                    webView.stopLoading()
                    webView.loadUrl("about:blank")
                    webView.clearHistory()
                    webView.clearCache(true)
                    CookieManager.getInstance().removeAllCookies(null)
                    webView.destroy()
                },
            )
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
        }
    }
}
