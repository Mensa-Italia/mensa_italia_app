package it.mensa.app.features.documents

import android.graphics.RectF
import android.webkit.WebView
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import it.mensa.app.support.tr

/** Un risultato in un PDF: la pagina e i rettangoli del testo trovato, in punti PDF. */
data class PdfMatch(val page: Int, val rects: List<RectF>)

/**
 * Lo stato della ricerca dentro il documento aperto, uguale per PDF e pagine.
 *
 * Per le pagine (Word, email, testo…) cerca la WebView stessa e ci dice dove
 * e' arrivata; per i PDF i risultati li trova il view model con `PdfRenderer`
 * e qui si tiene quale si sta guardando.
 */
@Stable
class DocumentFinder {
    var active by mutableStateOf(false)
    var query by mutableStateOf("")
    var current by mutableIntStateOf(0)
        private set
    var total by mutableIntStateOf(0)
        private set
    var pdfMatches by mutableStateOf<List<PdfMatch>>(emptyList())
        private set

    private var webView: WebView? = null

    fun bind(view: WebView) {
        webView = view
        view.setFindListener { ordinal, count, _ ->
            current = ordinal
            total = count
        }
    }

    fun unbind(view: WebView) {
        if (webView === view) webView = null
    }

    fun findInPage(text: String) {
        val view = webView ?: return
        if (text.isBlank()) {
            view.clearMatches()
            current = 0
            total = 0
        } else {
            view.findAllAsync(text)
        }
    }

    fun showPdfMatches(matches: List<PdfMatch>) {
        pdfMatches = matches
        total = matches.size
        current = 0
    }

    fun next(forward: Boolean) {
        val view = webView
        if (view != null && pdfMatches.isEmpty()) {
            view.findNext(forward)
            return
        }
        if (total == 0) return
        current = (current + (if (forward) 1 else -1) + total) % total
    }

    fun close() {
        active = false
        query = ""
        webView?.clearMatches()
        pdfMatches = emptyList()
        current = 0
        total = 0
    }
}

/**
 * La barra di ricerca al posto del titolo: campo, "3/12", su, giu', chiudi.
 * La freccia indietro chiude la ricerca, non il documento.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentSearchTopBar(finder: DocumentFinder) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = { finder.close() }) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = tr("addons.documents.search_close", fallback = "Chiudi la ricerca"))
            }
        },
        title = {
            TextField(
                value = finder.query,
                onValueChange = { finder.query = it },
                singleLine = true,
                placeholder = { Text(tr("addons.documents.search_in_document", fallback = "Cerca nel documento")) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { finder.next(forward = true) }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.focusRequester(focus),
            )
        },
        actions = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (finder.query.isNotBlank()) {
                    Text(
                        if (finder.total == 0) "0" else "${finder.current + 1}/${finder.total}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { finder.next(forward = false) }, enabled = finder.total > 0) {
                    Icon(Icons.Outlined.KeyboardArrowUp, contentDescription = tr("addons.documents.search_previous", fallback = "Precedente"))
                }
                IconButton(onClick = { finder.next(forward = true) }, enabled = finder.total > 0) {
                    Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = tr("addons.documents.search_next", fallback = "Successivo"))
                }
                IconButton(onClick = { finder.close() }) {
                    Icon(Icons.Outlined.Close, contentDescription = tr("addons.documents.search_close", fallback = "Chiudi la ricerca"))
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
    )
}
