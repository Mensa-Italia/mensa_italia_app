package it.mensa.app.features.wrap

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import it.mensa.app.features.documents.DocumentIntents
import it.mensa.app.services.audio.AudioPlayerController
import it.mensa.app.services.push.PendingPushTarget
import it.mensa.app.services.push.PushDeepLinkRouter
import it.mensa.app.support.ExternalLinks
import it.mensa.app.support.koinAccess
import it.mensa.app.support.tr
import it.mensa.app.ui.theme.MensaTheme
import it.mensa.shared.api.endpoints.WrapUnavailableException
import it.mensa.shared.wrap.WrapBridge
import it.mensa.shared.wrap.WrapMessage
import it.mensa.shared.wrap.WrapMessageClose
import it.mensa.shared.wrap.WrapMessageError
import it.mensa.shared.wrap.WrapMessageOpenEvent
import it.mensa.shared.wrap.WrapMessageReady
import it.mensa.shared.wrap.WrapMessageShare
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject
import java.io.File

/** Il blu del marchio dietro la pagina, anche prima che carichi: niente lampo bianco. */
private val WrapBlue = Color(0xFF2949A5)

/** Oltre questo tempo senza `ready` (pagina, asset, musica) si mostra l'errore. */
private const val READY_TIMEOUT_MS = 45_000L

/**
 * Il wrap a tutto schermo: la pagina HTML del server (canvas, musica, storie e
 * comandi suoi) in una `WebView`, con attorno solo quello che deve essere
 * nativo: caricamento, errore, condivisione, ciclo di vita. Contratto
 * server/pagina/app, §3 e §5.
 *
 * Un'Activity a parte e non una schermata del grafo: edge to edge con le icone
 * chiare sul blu, schermo acceso, e alla chiusura la `WebView` si smonta e la
 * musica si ferma davvero. Mirrors iOS `WrapPlayerView`.
 */
class WrapActivity : ComponentActivity() {

    private val audioPlayer: AudioPlayerController by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val wrapId = intent.getStringExtra(EXTRA_WRAP_ID)?.takeIf { it.isNotBlank() }
        if (wrapId == null) {
            finish()
            return
        }

        // Sul blu, icone chiare in entrambi i temi.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Il wrap ha la sua musica: il podcast si ferma invece di sovrapporsi.
        runCatching { audioPlayer.pause() }

        setContent {
            MensaTheme(darkTheme = true) {
                WrapScreen(wrapId = wrapId, onClose = ::finish)
            }
        }
    }

    companion object {
        private const val EXTRA_WRAP_ID = "wrap_id"

        /** Apre il wrap [wrapId]: dalla scheda in Home, dalla push o dalla lista notifiche. */
        fun open(context: Context, wrapId: String) {
            val intent = Intent(context, WrapActivity::class.java).putExtra(EXTRA_WRAP_ID, wrapId)
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
        }
    }
}

/** Dove si trova il lettore. Dopo [Ready] i comandi sono quelli della pagina. */
private sealed class WrapPhase {
    object Loading : WrapPhase()
    object Ready : WrapPhase()
    /** [unavailable]: il wrap non c'e' piu' (404), "Riprova" non servirebbe. */
    data class Failed(val unavailable: Boolean) : WrapPhase()
}

@Composable
private fun WrapScreen(wrapId: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var phase by remember { mutableStateOf<WrapPhase>(WrapPhase.Loading) }
    var attempt by remember { mutableIntStateOf(0) }
    var webView by remember { mutableStateOf<WebView?>(null) }

    BackHandler(onBack = onClose)

    val onMessage by rememberUpdatedState<(WrapMessage) -> Unit> { msg ->
        when (msg) {
            WrapMessageReady -> {
                if (phase == WrapPhase.Loading) phase = WrapPhase.Ready
            }
            WrapMessageClose -> onClose()
            is WrapMessageError -> phase = WrapPhase.Failed(unavailable = false)
            is WrapMessageOpenEvent -> {
                // Stessa strada delle push di tipo evento: il guscio della
                // MainActivity naviga appena torna davanti.
                PendingPushTarget.set(
                    msg.eventId?.let { PushDeepLinkRouter.NotificationTarget.Event(it) }
                        ?: PushDeepLinkRouter.NotificationTarget.EventsList,
                )
                onClose()
            }
            is WrapMessageShare -> {
                // Ferma subito; riparte con ON_RESUME, al ritorno dal foglio.
                webView?.evaluateJavascript(WrapBridge.PAUSE_SCRIPT, null)
                scope.launch { shareImage(context, msg) }
            }
        }
    }

    // Una pagina che non dice mai `ready` non lascia il socio sul caricamento;
    // un errore dopo `ready` ferma la musica sotto il messaggio nativo.
    LaunchedEffect(phase) {
        when (phase) {
            WrapPhase.Loading -> {
                delay(READY_TIMEOUT_MS)
                if (phase == WrapPhase.Loading) phase = WrapPhase.Failed(unavailable = false)
            }
            is WrapPhase.Failed -> webView?.evaluateJavascript(WrapBridge.PAUSE_SCRIPT, null)
            WrapPhase.Ready -> Unit
        }
    }

    // La pagina: scaricata con il client autenticato, caricata con l'origine
    // del server come indirizzo base (asset con percorso assoluto, canvas pulito).
    LaunchedEffect(webView, attempt) {
        val view = webView ?: return@LaunchedEffect
        phase = WrapPhase.Loading
        try {
            val repo = koinAccess().wrap
            val html = repo.html(wrapId)
            view.loadDataWithBaseURL(repo.baseUrl + "/", html, "text/html", "utf-8", null)
        } catch (e: CancellationException) {
            throw e
        } catch (_: WrapUnavailableException) {
            phase = WrapPhase.Failed(unavailable = true)
        } catch (_: Exception) {
            phase = WrapPhase.Failed(unavailable = false)
        }
    }

    // Margini sicuri alla pagina, in px CSS (= dp), dopo `ready` e a ogni cambio.
    val density = LocalDensity.current
    val insets = WindowInsets.safeDrawing
    val top = insets.getTop(density) / density.density
    val bottom = insets.getBottom(density) / density.density
    val left = insets.getLeft(density, LayoutDirection.Ltr) / density.density
    val right = insets.getRight(density, LayoutDirection.Ltr) / density.density
    LaunchedEffect(phase, webView, top, bottom, left, right) {
        if (phase == WrapPhase.Ready) {
            webView?.evaluateJavascript(
                WrapBridge.setInsetsScript(top.toDouble(), right.toDouble(), bottom.toDouble(), left.toDouble()),
                null,
            )
        }
    }

    // In secondo piano (o sotto il foglio di condivisione) la pagina si ferma.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, webView) {
        val view = webView
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> view?.evaluateJavascript(WrapBridge.PAUSE_SCRIPT, null)
                Lifecycle.Event.ON_STOP -> view?.onPause()
                Lifecycle.Event.ON_START -> view?.onResume()
                Lifecycle.Event.ON_RESUME -> view?.evaluateJavascript(WrapBridge.RESUME_SCRIPT, null)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(WrapBlue),
    ) {
        // Sempre montata (anche durante caricamento ed errore), sotto barre e
        // ritagli: la pagina usa i margini che le passiamo.
        AndroidView(
            factory = { ctx -> createWrapWebView(ctx, onMessage = { onMessage(it) }, onPageFailed = {
                phase = WrapPhase.Failed(unavailable = false)
            }).also { webView = it } },
            onRelease = { view -> destroyWrapWebView(view) },
            modifier = Modifier.fillMaxSize(),
        )

        when (val p = phase) {
            WrapPhase.Ready -> Unit
            WrapPhase.Loading -> WrapLoading(onClose = onClose)
            is WrapPhase.Failed -> WrapFailure(
                unavailable = p.unavailable,
                onRetry = { attempt++ },
                onClose = onClose,
            )
        }
    }
}

// ─── WebView ──────────────────────────────────────────────────────────────────

/**
 * Il ponte `MensaWrapAndroid`: la pagina chiama `postMessage(String)` con il
 * JSON del messaggio. Arriva su un thread della WebView, quindi si passa al
 * principale. Messaggi sconosciuti o malformati li scarta [WrapBridge.parse].
 */
private class WrapJsBridge(private val onMessage: (WrapMessage) -> Unit) {
    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun postMessage(raw: String?) {
        val msg = WrapBridge.parse(raw) ?: return
        main.post { onMessage(msg) }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun createWrapWebView(
    context: Context,
    onMessage: (WrapMessage) -> Unit,
    onPageFailed: () -> Unit,
): WebView = WebView(context).apply {
    setBackgroundColor(WrapBlue.toArgb())
    settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        // La musica parte senza un tocco: la pagina la avvia da sola.
        mediaPlaybackRequiresUserGesture = false
        setSupportZoom(false)
        builtInZoomControls = false
        displayZoomControls = false
        // Solo la pagina e i suoi asset sul server: niente file locali.
        allowFileAccess = false
        allowContentAccess = false
        setSupportMultipleWindows(false)
        javaScriptCanOpenWindowsAutomatically = false
    }
    overScrollMode = View.OVER_SCROLL_NEVER
    isVerticalScrollBarEnabled = false
    isHorizontalScrollBarEnabled = false
    // Niente selezione del testo ne' menu al tocco lungo.
    isLongClickable = false
    setOnLongClickListener { true }
    isHapticFeedbackEnabled = false
    keepScreenOn = true

    addJavascriptInterface(WrapJsBridge(onMessage), WrapBridge.ANDROID_INTERFACE)

    webViewClient = object : WebViewClient() {
        /**
         * La vista web non lascia mai la pagina: un link verso fuori toccato dal
         * socio va nel browser (Custom Tab), il resto si ignora.
         */
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url
            if (request.hasGesture() && (url.scheme == "https" || url.scheme == "http")) {
                ExternalLinks.open(view.context, url.toString())
            }
            return true
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) onPageFailed()
        }

        /** Il processo che disegna la pagina e' morto: errore nativo, non un crash dell'app. */
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            onPageFailed()
            return true
        }
    }
}

/** Alla chiusura la musica si ferma davvero: la WebView si svuota e si distrugge. */
private fun destroyWrapWebView(view: WebView) {
    runCatching {
        view.stopLoading()
        view.removeJavascriptInterface(WrapBridge.ANDROID_INTERFACE)
        view.loadUrl("about:blank")
        view.onPause()
        view.destroy()
    }
}

// ─── Condivisione ─────────────────────────────────────────────────────────────

/**
 * Decodifica l'immagine (qualche MB di base64, fuori dal thread principale) in
 * un PNG nella cache e apre il foglio di condivisione di sistema, attraverso il
 * FileProvider dell'app come per i documenti.
 */
private suspend fun shareImage(context: Context, msg: WrapMessageShare) {
    val file = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = Base64.decode(msg.data, Base64.DEFAULT)
            val dir = File(context.cacheDir, "wrap").apply { mkdirs() }
            // Una condivisione alla volta: quelle di prima non servono piu'.
            dir.listFiles()?.forEach { it.delete() }
            File(dir, msg.filename).apply { writeBytes(bytes) }
        }.getOrNull()
    } ?: return
    DocumentIntents.share(context, file, msg.text)
}

// ─── Caricamento ed errore nativi ─────────────────────────────────────────────

@Composable
private fun CloseButton(onClose: () -> Unit, modifier: Modifier = Modifier) {
    FilledTonalIconButton(
        onClick = onClose,
        modifier = modifier,
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = Color.White.copy(alpha = 0.18f),
            contentColor = Color.White,
        ),
    ) {
        Icon(Icons.Filled.Close, contentDescription = tr("app.close", fallback = "Chiudi"))
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WrapLoading(onClose: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(WrapBlue)
            .safeDrawingPadding(),
    ) {
        CloseButton(onClose, Modifier.align(Alignment.TopEnd).padding(8.dp))
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            LoadingIndicator(color = Color.White)
            Spacer(Modifier.height(16.dp))
            Text(
                text = tr("wrap.loading", fallback = "Stiamo preparando il tuo anno…"),
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun WrapFailure(unavailable: Boolean, onRetry: () -> Unit, onClose: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(WrapBlue)
            .safeDrawingPadding(),
    ) {
        CloseButton(onClose, Modifier.align(Alignment.TopEnd).padding(8.dp))
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = if (unavailable) Icons.Outlined.HourglassEmpty else Icons.Outlined.CloudOff,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(48.dp),
            )
            Text(
                text = if (unavailable) {
                    tr("wrap.unavailable.title", fallback = "Questo wrap non è più disponibile")
                } else {
                    tr("wrap.error.title", fallback = "Non riusciamo a caricare il tuo anno")
                },
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
                textAlign = TextAlign.Center,
            )
            Text(
                text = if (unavailable) {
                    tr("wrap.unavailable.body", fallback = "Il riepilogo di quest'anno non è più visibile. Ti aspettiamo al prossimo!")
                } else {
                    tr("wrap.error.body", fallback = "Controlla la connessione e riprova.")
                },
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.88f),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            if (!unavailable) {
                Button(
                    onClick = onRetry,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = WrapBlue),
                ) { Text(tr("wrap.retry", fallback = "Riprova")) }
            }
            OutlinedButton(
                onClick = onClose,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
            ) { Text(tr("app.close", fallback = "Chiudi")) }
        }
    }
}
