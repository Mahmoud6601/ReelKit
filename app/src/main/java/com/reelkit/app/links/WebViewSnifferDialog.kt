package com.reelkit.app.links

import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.reelkit.app.R
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import android.net.Uri

@Composable
fun WebViewSnifferDialog(url: String, onCaptured: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Text(stringResource(R.string.webview_open_page), style = MaterialTheme.typography.titleLarge)
            AndroidView(modifier = Modifier.weight(1f).fillMaxWidth(), factory = {
                WebView(context).apply {
                    settings.javaScriptEnabled = true
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(view: WebView?, request: android.webkit.WebResourceRequest?): android.webkit.WebResourceResponse? {
                            val candidate = request?.url?.toString().orEmpty()
                            if (candidate.substringBefore('?').substringAfterLast('.').lowercase() in setOf("mp4", "webm", "m4a")) post { onCaptured(candidate) }
                            return super.shouldInterceptRequest(view, request)
                        }
                    }
                    loadUrl(url, mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/123 Mobile Safari/537.36"))
                }
            })
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
        }
    }
}
