package it.mensa.app.features.documents

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import it.mensa.app.support.ExternalLinks
import java.io.File

/**
 * La pagina in cui `shared` ha trasformato un documento (Word, Excel, email,
 * testo…), in una WebView chiusa: niente JavaScript, niente rete, solo il file
 * locale. La pagina stessa vieta i caricamenti remoti; qui lo si vieta anche
 * alla WebView, cosi' un pixel tracciante in un'email non parte comunque.
 *
 * Lo zoom e' quello delle dita, libero, come per le immagini. I collegamenti
 * si aprono fuori, nel browser o nell'app giusta.
 */
@Composable
fun HtmlDocumentView(path: String, finder: DocumentFinder) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        onRelease = { finder.unbind(it) },
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = false
                settings.blockNetworkLoads = true
                settings.allowFileAccess = true
                settings.allowContentAccess = false
                settings.setSupportZoom(true)
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val scheme = request.url.scheme.orEmpty()
                        if (scheme == "http" || scheme == "https" || scheme == "mailto" || scheme == "tel") {
                            ExternalLinks.open(context, request.url.toString())
                        }
                        // Dentro la pagina non si naviga da nessuna parte.
                        return true
                    }
                }
                finder.bind(this)
                loadUrl(Uri.fromFile(File(path)).toString())
            }
        },
    )
}
