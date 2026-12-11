package dev.hooky.android.ui

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream

private const val GALLERY_ORIGIN = "appassets.androidplatform.net"

/** The comparison bundle is local, with no project or provider access. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ThemeGallery() {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.blockNetworkLoads = true
                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setBackgroundColor(android.graphics.Color.rgb(16, 17, 20))
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = !isGalleryUri(request.url)

                    @Suppress("DEPRECATION")
                    override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = !isGalleryUri(Uri.parse(url))

                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                        val uri = request.url
                        if (!isGalleryUri(uri)) return missingAsset()
                        val path = uri.path?.removePrefix("/assets/") ?: return missingAsset()
                        val type = when (path.substringAfterLast('.')) {
                            "html" -> "text/html"
                            "css" -> "text/css"
                            "js" -> "application/javascript"
                            "json" -> "application/json"
                            "jpg", "jpeg" -> "image/jpeg"
                            "png" -> "image/png"
                            "woff2" -> "font/woff2"
                            else -> "text/plain"
                        }
                        return try {
                            WebResourceResponse(type, "UTF-8", context.assets.open(path))
                        } catch (_: java.io.IOException) { missingAsset() }
                    }
                }
                loadUrl("https://$GALLERY_ORIGIN/assets/theme-lab/index.html")
            }
        },
        onRelease = { it.stopLoading(); it.destroy() },
    )
}

private fun isGalleryUri(uri: Uri): Boolean = uri.scheme == "https" && uri.host == GALLERY_ORIGIN &&
    uri.path.orEmpty().startsWith("/assets/theme-lab/") && uri.path.orEmpty().split('/').none { it == ".." }

private fun missingAsset() = WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
