package it.mensa.shared.archive.render

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** Una parte MIME: intestazioni, corpo gia' decodificato, eventuali sottoparti. */
internal class MimePart(
    val headers: List<Pair<String, String>>,
    val body: ByteArray,
    val parts: List<MimePart>,
) {
    fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

    val contentType: String get() = header("Content-Type")?.substringBefore(';')?.trim()?.lowercase() ?: "text/plain"
    fun param(header: String, name: String): String? = header(header)?.let { mimeParam(it, name) }
    val charset: String? get() = param("Content-Type", "charset")
    val isAttachment: Boolean get() = header("Content-Disposition")?.trim()?.lowercase()?.startsWith("attachment") == true
    val fileName: String? get() = param("Content-Disposition", "filename") ?: param("Content-Type", "name")
    val contentId: String? get() = header("Content-ID")?.trim()?.removePrefix("<")?.removeSuffix(">")
}

/** Un allegato da scrivere su disco. */
internal class MailAttachment(val name: String, val bytes: ByteArray)

internal class RenderedMail(val html: String, val title: String, val attachments: List<MailAttachment>)

/**
 * Le email salvate (`.eml`, e `.mht` che e' lo stesso formato): intestazioni
 * in chiaro, il corpo (HTML se c'e', altrimenti testo) con le immagini interne
 * al loro posto, e gli allegati da parte, da aprire con lo stesso visore.
 */
internal object EmailRenderer {
    private const val MAX_DEPTH = 12

    fun render(bytes: ByteArray): RenderedMail {
        val root = parse(bytes, 0)
        val attachments = ArrayList<MailAttachment>()
        val inline = HashMap<String, Pair<String, ByteArray>>()
        val bodies = ArrayList<MimePart>()
        collect(root, attachments, inline, bodies)

        val subject = root.header("Subject")?.let(::decodeHeader).orEmpty()
        val html = StringBuilder()
        html.append("<div class=\"mail-head\"><h1>").append(esc(subject.ifBlank { "(senza oggetto)" })).append("</h1>")
        for ((label, name) in listOf("Da" to "From", "A" to "To", "Cc" to "Cc", "Data" to "Date")) {
            val value = root.header(name)?.let(::decodeHeader)?.takeIf { it.isNotBlank() } ?: continue
            html.append("<div><span>").append(label).append("</span> ").append(esc(value)).append("</div>")
        }
        if (attachments.isNotEmpty()) {
            html.append("<div><span>📎</span> ").append(esc(attachments.joinToString(", ") { it.name })).append("</div>")
        }
        html.append("</div>")
        var extraHead = ""
        for (part in bodies) {
            val text = decodeCharset(part.body, part.charset)
            if (part.contentType == "text/html") {
                val (styles, body) = htmlBody(text)
                extraHead += styles
                html.append(replaceCids(body, inline))
            } else {
                html.append("<div class=\"mail-text\">").append(TextRenderer.linkify(esc(text))).append("</div>")
            }
        }
        return RenderedMail(HtmlPage.build(subject, html.toString(), extraHead), subject, attachments)
    }

    /**
     * Cosa mostrare e cosa mettere da parte. In un `multipart/alternative` si
     * sceglie una sola versione (HTML se c'e'); in un `multipart/related` le
     * parti con `Content-ID` sono le immagini del corpo, non allegati.
     */
    private fun collect(
        part: MimePart,
        attachments: MutableList<MailAttachment>,
        inline: MutableMap<String, Pair<String, ByteArray>>,
        bodies: MutableList<MimePart>,
    ) {
        val type = part.contentType
        when {
            type == "multipart/alternative" -> {
                val best = part.parts.lastOrNull { it.contentType == "text/html" }
                    ?: part.parts.lastOrNull { it.contentType.startsWith("multipart/") }
                    ?: part.parts.lastOrNull { it.contentType == "text/plain" }
                    ?: part.parts.lastOrNull()
                if (best != null) collect(best, attachments, inline, bodies)
            }
            type.startsWith("multipart/") -> part.parts.forEach { collect(it, attachments, inline, bodies) }
            part.isAttachment || (part.fileName != null && !type.startsWith("text/")) -> {
                val cid = part.contentId
                val image = cid != null && type.startsWith("image/")
                if (image) inline[cid!!] = type to part.body
                // Un'immagine solo "inline" con Content-ID sta gia' nel corpo.
                if (part.isAttachment || !image) attachments += MailAttachment(attachmentName(part, attachments.size), part.body)
            }
            type == "text/html" || type == "text/plain" -> bodies += part
            type.startsWith("image/") && part.contentId != null -> inline[part.contentId!!] = type to part.body
            type == "message/rfc822" -> attachments += MailAttachment(attachmentName(part, attachments.size, ".eml"), part.body)
            else -> attachments += MailAttachment(attachmentName(part, attachments.size), part.body)
        }
    }

    private fun attachmentName(part: MimePart, index: Int, extension: String = ""): String {
        val raw = part.fileName?.let(::decodeHeader)?.substringAfterLast('/')?.substringAfterLast('\\')?.trim()
        return raw?.takeIf { it.isNotEmpty() } ?: ("allegato-${index + 1}" + extension.ifEmpty { extensionFor(part.contentType) })
    }

    private fun extensionFor(type: String): String = when (type) {
        "application/pdf" -> ".pdf"
        "image/jpeg" -> ".jpg"
        "image/png" -> ".png"
        "image/gif" -> ".gif"
        "text/calendar" -> ".ics"
        "text/plain" -> ".txt"
        "text/html" -> ".html"
        else -> ""
    }

    /** Il corpo di una pagina HTML e i suoi stili; se non e' una pagina intera, tutto. */
    private fun htmlBody(html: String): Pair<String, String> {
        val styles = Regex("(?is)<style[^>]*>.*?</style>").findAll(html).joinToString("") { it.value }
        val body = Regex("(?is)<body[^>]*>(.*)</body>").find(html)?.groupValues?.get(1) ?: html
        val clean = body.replace(Regex("(?is)<script[^>]*>.*?</script>"), "")
        return styles to clean
    }

    private fun replaceCids(html: String, inline: Map<String, Pair<String, ByteArray>>): String =
        Regex("(?i)cid:([^\"'\\s>)]+)").replace(html) { m ->
            val cid = m.groupValues[1]
            inline[cid]?.let { (type, bytes) -> dataUri(type, bytes) } ?: m.value
        }

    // -----------------------------------------------------------------------
    // MIME

    internal fun parse(bytes: ByteArray, depth: Int): MimePart {
        val split = headerEnd(bytes)
        val headerText = decodeSingleByte(bytes.copyOfRange(0, split.first), cp1252 = false)
        val headers = parseHeaders(headerText)
        val raw = if (split.second <= bytes.size) bytes.copyOfRange(split.second, bytes.size) else ByteArray(0)
        val probe = MimePart(headers, ByteArray(0), emptyList())
        val type = probe.contentType
        val boundary = probe.param("Content-Type", "boundary")
        if (type.startsWith("multipart/") && boundary != null && depth < MAX_DEPTH) {
            val parts = splitMultipart(raw, boundary).map { parse(it, depth + 1) }
            return MimePart(headers, ByteArray(0), parts)
        }
        val body = decodeTransfer(raw, probe.header("Content-Transfer-Encoding"))
        return MimePart(headers, body, emptyList())
    }

    /** Dove finiscono le intestazioni (riga vuota) e dove comincia il corpo. */
    private fun headerEnd(bytes: ByteArray): Pair<Int, Int> {
        var i = 0
        while (i < bytes.size) {
            if (bytes[i] == '\n'.code.toByte()) {
                if (i + 1 < bytes.size && bytes[i + 1] == '\n'.code.toByte()) return i to i + 2
                if (i + 2 < bytes.size && bytes[i + 1] == '\r'.code.toByte() && bytes[i + 2] == '\n'.code.toByte()) return i to i + 3
            }
            i++
        }
        return bytes.size to bytes.size
    }

    private fun parseHeaders(text: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        for (line in text.replace("\r\n", "\n").split('\n')) {
            if (line.isEmpty()) continue
            if ((line[0] == ' ' || line[0] == '\t') && out.isNotEmpty()) {
                val (k, v) = out.removeAt(out.lastIndex)
                out += k to (v + " " + line.trim())
            } else {
                val colon = line.indexOf(':')
                if (colon > 0) out += line.substring(0, colon).trim() to line.substring(colon + 1).trim()
            }
        }
        return out
    }

    private fun splitMultipart(body: ByteArray, boundary: String): List<ByteArray> {
        val text = decodeSingleByte(body, cp1252 = false)
        val marker = "--$boundary"
        val parts = ArrayList<ByteArray>()
        var start = -1
        var i = 0
        while (i <= text.length) {
            val lineEnd = text.indexOf('\n', i).let { if (it < 0) text.length else it }
            val line = text.substring(i, lineEnd).trimEnd('\r')
            if (line.startsWith(marker)) {
                if (start >= 0) {
                    var end = i
                    if (end > start && text[end - 1] == '\n') end--
                    if (end > start && text[end - 1] == '\r') end--
                    parts += body.copyOfRange(start, maxOf(start, end))
                }
                if (line.startsWith("$marker--")) break
                start = lineEnd + 1
            }
            i = lineEnd + 1
        }
        return parts
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun decodeTransfer(raw: ByteArray, encoding: String?): ByteArray = when (encoding?.trim()?.lowercase()) {
        "base64" -> decodeBase64(decodeSingleByte(raw, cp1252 = false))
        "quoted-printable" -> decodeQuotedPrintable(decodeSingleByte(raw, cp1252 = false), underscoreIsSpace = false)
        else -> raw
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun decodeBase64(text: String): ByteArray {
        val clean = text.filter { it.isLetterOrDigit() || it == '+' || it == '/' }
        val padded = clean + "=".repeat((4 - clean.length % 4) % 4)
        return try {
            Base64.decode(padded)
        } catch (_: IllegalArgumentException) {
            ByteArray(0)
        }
    }

    private fun decodeQuotedPrintable(text: String, underscoreIsSpace: Boolean): ByteArray {
        val out = ByteArrayOutputStreamLite(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '=' && i + 1 < text.length && (text[i + 1] == '\n' || text[i + 1] == '\r') -> {
                    i++
                    if (text[i] == '\r') i++
                    if (i < text.length && text[i] == '\n') i++
                    continue
                }
                c == '=' && i + 2 < text.length -> {
                    val v = text.substring(i + 1, i + 3).toIntOrNull(16)
                    if (v != null) {
                        out.write(v)
                        i += 3
                        continue
                    }
                    out.write(c.code)
                }
                c == '_' && underscoreIsSpace -> out.write(' '.code)
                c.code < 256 -> out.write(c.code)
                else -> out.write('?'.code)
            }
            i++
        }
        return out.toByteArray()
    }

    /** Intestazioni con le parole codificate RFC 2047 (`=?utf-8?B?...?=`). */
    internal fun decodeHeader(value: String): String {
        val word = Regex("=\\?([^?]+)\\?([bBqQ])\\?([^?]*)\\?=")
        // Tra due parole codificate gli spazi non contano.
        val joined = value.replace(Regex("\\?=\\s+=\\?"), "?==?")
        return word.replace(joined) { m ->
            val charset = m.groupValues[1].substringBefore('*')
            val bytes = if (m.groupValues[2].equals("B", ignoreCase = true)) decodeBase64(m.groupValues[3])
            else decodeQuotedPrintable(m.groupValues[3], underscoreIsSpace = true)
            decodeCharset(bytes, charset)
        }
    }

    private class ByteArrayOutputStreamLite(initial: Int) {
        private var data = ByteArray(maxOf(16, initial))
        private var size = 0
        fun write(b: Int) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = b.toByte()
        }
        fun toByteArray() = data.copyOf(size)
    }
}

/**
 * Un parametro di un'intestazione MIME (`charset`, `boundary`, `filename`),
 * anche nella forma RFC 2231 (`filename*=utf-8''nome%20con%20spazi`).
 */
internal fun mimeParam(header: String, name: String): String? {
    val parts = header.split(';').drop(1).map { it.trim() }
    for (p in parts) {
        val key = p.substringBefore('=').trim().lowercase()
        val raw = p.substringAfter('=', "").trim()
        if (key == name) return raw.trim('"')
        if (key == "$name*") {
            val charset = raw.substringBefore('\'')
            val encoded = raw.substringAfterLast('\'')
            val bytes = ArrayList<Byte>()
            var i = 0
            while (i < encoded.length) {
                val hex = if (encoded[i] == '%' && i + 2 < encoded.length) encoded.substring(i + 1, i + 3).toIntOrNull(16) else null
                if (hex != null) {
                    bytes += hex.toByte()
                    i += 3
                    continue
                }
                bytes += encoded[i].code.toByte()
                i++
            }
            return decodeCharset(bytes.toByteArray(), charset)
        }
    }
    // filename*0*=... spezzato in piu' parti: si ricompongono.
    val pieces = parts.filter { it.lowercase().startsWith("$name*") }.sortedBy { it.substringAfter('*').substringBefore('*').substringBefore('=').toIntOrNull() ?: 0 }
    if (pieces.isNotEmpty()) return pieces.joinToString("") { it.substringAfter('=').trim().trim('"') }.substringAfterLast("''")
    return null
}
