package it.mensa.shared.wrap

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Un messaggio della pagina del wrap all'app (contratto §5). La pagina li manda
 * con `wrapPost(msg)`: su iOS arrivano come oggetto al `WKScriptMessageHandler`
 * `mensaWrap`, su Android come stringa JSON a `MensaWrapAndroid.postMessage`.
 * Le due app li leggono qui, cosi' un messaggio strano viene scartato allo
 * stesso modo su entrambe.
 *
 * Classi al primo livello, come `NotificationTarget*`: in Swift diventano
 * `WrapMessageReady`, `WrapMessageShare`…
 */
sealed class WrapMessage

/** La pagina e' pronta e ha i suoi comandi: via la schermata di caricamento nativa. */
object WrapMessageReady : WrapMessage()

/** Chiude il wrap. */
object WrapMessageClose : WrapMessage()

/** La pagina non ce la fa: l'app mostra il suo errore con "Riprova" e "Chiudi". */
data class WrapMessageError(val message: String) : WrapMessage()

/**
 * Condividi un'immagine. [data] e' il base64 senza prefisso (puo' pesare
 * qualche MB: si decodifica fuori dal thread principale), [filename] e' gia'
 * ripulito da [WrapBridge.safeFilename], [text] e' la didascalia, se c'e'.
 */
data class WrapMessageShare(
    val kind: String,
    val mime: String,
    val filename: String,
    val data: String,
    val text: String?,
) : WrapMessage()

/**
 * Porta a un evento ([eventId]) o, con [eventId] null, all'elenco eventi: l'app
 * chiude il wrap e naviga come per una notifica di tipo evento. Serve all'ultima
 * slide di chi non ha timbri ("il prossimo evento vicino a te").
 */
data class WrapMessageOpenEvent(val eventId: String?) : WrapMessage()

object WrapBridge {

    /** Nome del `WKScriptMessageHandler` su iOS. */
    const val IOS_HANDLER = "mensaWrap"

    /** Nome dell'oggetto di `addJavascriptInterface` su Android. */
    const val ANDROID_INTERFACE = "MensaWrapAndroid"

    private const val SHARE_MIME = "image/png"
    private const val MAX_FILENAME = 80

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * Legge un messaggio della pagina. Null per tutto quello che non e' nel
     * contratto o e' malformato: tipo sconosciuto, campi mancanti, un `share`
     * che non e' un PNG o senza dati. Non lancia mai.
     */
    fun parse(raw: String?): WrapMessage? {
        if (raw.isNullOrBlank()) return null
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        return parse(obj)
    }

    private fun parse(obj: JsonObject): WrapMessage? {
        fun str(key: String): String? =
            (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }
        return when (str("type")) {
            "ready" -> WrapMessageReady
            "close" -> WrapMessageClose
            "error" -> WrapMessageError(str("message").orEmpty())
            // `{"type":"open","kind":"event","id":"..."}` o `{"type":"open","kind":"events"}`.
            "open" -> when (str("kind")) {
                "event" -> str("id")?.let { WrapMessageOpenEvent(it) }
                "events" -> WrapMessageOpenEvent(null)
                else -> null
            }
            "share" -> {
                val mime = str("mime") ?: SHARE_MIME
                val data = str("data")
                if (mime != SHARE_MIME || data == null) {
                    null
                } else {
                    val kind = str("kind") ?: "card"
                    WrapMessageShare(
                        kind = kind,
                        mime = mime,
                        filename = safeFilename(str("filename"), kind),
                        data = data,
                        text = str("text"),
                    )
                }
            }
            else -> null
        }
    }

    /**
     * Un nome di file che le app di destinazione accettano: senza cartelle ne'
     * caratteri strani, non vuoto, sempre `.png`. Instagram, WhatsApp e "Salva
     * immagine" guardano l'estensione, non il contenuto.
     */
    fun safeFilename(raw: String?, kind: String = "card"): String {
        val base = raw.orEmpty()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("""(?i)\.png$"""), "")
            .replace(Regex("""[^A-Za-z0-9._-]+"""), "-")
            .trim('-', '.', '_')
            .take(MAX_FILENAME)
        val safeKind = kind.replace(Regex("""[^A-Za-z0-9]+"""), "").ifEmpty { "card" }
        return "${base.ifEmpty { "mensa-wrap-$safeKind" }}.png"
    }

    /**
     * Lo script per passare i margini sicuri alla pagina, in px CSS. Protetto:
     * se la pagina non espone ancora `MensaWrap` non succede niente.
     */
    fun setInsetsScript(top: Double, right: Double, bottom: Double, left: Double): String =
        "window.MensaWrap&&window.MensaWrap.setInsets&&window.MensaWrap.setInsets(" +
            "${css(top)},${css(right)},${css(bottom)},${css(left)});"

    /** `MensaWrap.pause()`: app in secondo piano o foglio di condivisione aperto. */
    const val PAUSE_SCRIPT = "window.MensaWrap&&window.MensaWrap.pause&&window.MensaWrap.pause();"

    /** `MensaWrap.resume()`: di nuovo davanti. */
    const val RESUME_SCRIPT = "window.MensaWrap&&window.MensaWrap.resume&&window.MensaWrap.resume();"

    /** Un numero valido in JS: niente NaN, infiniti o negativi; al massimo un decimale. */
    private fun css(value: Double): String {
        val v = if (value.isNaN() || value.isInfinite() || value < 0) 0.0 else value
        val tenths = kotlin.math.round(v * 10).toLong()
        return if (tenths % 10 == 0L) "${tenths / 10}" else "${tenths / 10}.${tenths % 10}"
    }
}
