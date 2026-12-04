package it.mensa.shared.archive.render

/**
 * Un albero XML minimo, quanto basta per Word, Excel, PowerPoint, OpenDocument
 * ed ePub: tutti XML ben formati dentro uno zip.
 *
 * Kotlin comune non ha un parser XML, e una libreria in piu' per leggere
 * qualche file di testo strutturato non valeva il prezzo. I nomi di elementi e
 * attributi si tengono **senza prefisso** (`w:p` -> `p`, `r:embed` -> `embed`):
 * i prefissi sono convenzioni del file, non del formato, e un documento
 * scritto da LibreOffice puo' usarne di diversi da quelli di Word.
 */
internal class XmlNode(val name: String, val attrs: Map<String, String>) {
    /** Figli in ordine: [XmlNode] o [String] (testo). */
    val children = ArrayList<Any>(4)

    fun attr(name: String): String? = attrs[name]

    fun child(name: String): XmlNode? = children.firstOrNull { it is XmlNode && it.name == name } as XmlNode?

    fun elements(): List<XmlNode> = children.filterIsInstance<XmlNode>()

    fun elements(name: String): List<XmlNode> = children.filter { it is XmlNode && it.name == name }.map { it as XmlNode }

    /** Il primo discendente con quel nome, in profondita'. */
    fun find(name: String): XmlNode? {
        for (c in children) {
            if (c is XmlNode) {
                if (c.name == name) return c
                c.find(name)?.let { return it }
            }
        }
        return null
    }

    fun findAll(name: String, out: MutableList<XmlNode> = ArrayList()): List<XmlNode> {
        for (c in children) {
            if (c is XmlNode) {
                if (c.name == name) out += c
                c.findAll(name, out)
            }
        }
        return out
    }

    /** Tutto il testo contenuto, concatenato. */
    fun text(): String = buildString { appendText(this) }

    private fun appendText(sb: StringBuilder) {
        for (c in children) if (c is String) sb.append(c) else (c as XmlNode).appendText(sb)
    }
}

/** I byte di un file XML come testo: UTF-8, o UTF-16 se c'e' il BOM. */
internal fun decodeXmlBytes(bytes: ByteArray): String {
    if (bytes.size >= 2) {
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        if (b0 == 0xFE && b1 == 0xFF) return decodeUtf16(bytes, 2, bigEndian = true)
        if (b0 == 0xFF && b1 == 0xFE) return decodeUtf16(bytes, 2, bigEndian = false)
    }
    val start = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) 3 else 0
    return bytes.decodeToString(start, bytes.size)
}

internal fun decodeUtf16(bytes: ByteArray, start: Int, bigEndian: Boolean): String {
    val sb = StringBuilder((bytes.size - start) / 2)
    var i = start
    while (i + 1 < bytes.size) {
        val hi = bytes[if (bigEndian) i else i + 1].toInt() and 0xFF
        val lo = bytes[if (bigEndian) i + 1 else i].toInt() and 0xFF
        sb.append(((hi shl 8) or lo).toChar())
        i += 2
    }
    return sb.toString()
}

/** Parser tollerante: non valida niente e non lancia su XML storto, tiene quel che riesce. */
internal fun parseXml(text: String): XmlNode {
    val root = XmlNode("#document", emptyMap())
    val stack = ArrayList<XmlNode>().apply { add(root) }
    var i = 0
    val n = text.length
    val pending = StringBuilder()

    fun flushText() {
        if (pending.isNotEmpty()) {
            stack.last().children += decodeEntities(pending.toString())
            pending.setLength(0)
        }
    }

    while (i < n) {
        val c = text[i]
        if (c != '<') {
            pending.append(c)
            i++
            continue
        }
        when {
            text.startsWith("<!--", i) -> {
                flushText()
                i = text.indexOf("-->", i + 4).let { if (it < 0) n else it + 3 }
            }
            text.startsWith("<![CDATA[", i) -> {
                flushText()
                val end = text.indexOf("]]>", i + 9).let { if (it < 0) n else it }
                stack.last().children += text.substring(i + 9, end)
                i = minOf(n, end + 3)
            }
            text.startsWith("<?", i) -> {
                flushText()
                i = text.indexOf("?>", i + 2).let { if (it < 0) n else it + 2 }
            }
            text.startsWith("<!", i) -> {
                flushText()
                i = text.indexOf('>', i + 2).let { if (it < 0) n else it + 1 }
            }
            text.startsWith("</", i) -> {
                flushText()
                val end = text.indexOf('>', i + 2).let { if (it < 0) n else it }
                val name = localName(text.substring(i + 2, end).trim())
                // Si chiude l'elemento giusto anche se in mezzo ce n'e' uno
                // lasciato aperto (HTML dentro un ePub scritto male).
                val index = stack.indexOfLast { it.name == name }
                if (index > 0) while (stack.size > index) stack.removeAt(stack.lastIndex)
                i = minOf(n, end + 1)
            }
            else -> {
                flushText()
                val end = findTagEnd(text, i + 1)
                val raw = text.substring(i + 1, end)
                val selfClosing = raw.endsWith("/")
                val body = if (selfClosing) raw.dropLast(1) else raw
                val nameEnd = body.indexOfFirst { it.isWhitespace() }.let { if (it < 0) body.length else it }
                val node = XmlNode(localName(body.substring(0, nameEnd)), parseAttributes(body, nameEnd))
                stack.last().children += node
                if (!selfClosing && node.name !in VOID_HTML) stack += node
                i = minOf(n, end + 1)
            }
        }
    }
    flushText()
    return root
}

/** Elementi HTML senza chiusura: in un ePub XHTML non servirebbe, in pratica si'. */
private val VOID_HTML = setOf("br", "img", "hr", "meta", "link", "input", "col", "area", "base", "wbr")

private fun findTagEnd(text: String, from: Int): Int {
    var quote = 0.toChar()
    var i = from
    while (i < text.length) {
        val c = text[i]
        if (quote != 0.toChar()) {
            if (c == quote) quote = 0.toChar()
        } else if (c == '"' || c == '\'') {
            quote = c
        } else if (c == '>') {
            return i
        }
        i++
    }
    return text.length
}

private fun localName(qualified: String): String = qualified.substringAfter(':')

private fun parseAttributes(body: String, from: Int): Map<String, String> {
    val attrs = HashMap<String, String>()
    var i = from
    val n = body.length
    while (i < n) {
        while (i < n && body[i].isWhitespace()) i++
        val nameStart = i
        while (i < n && body[i] != '=' && !body[i].isWhitespace()) i++
        if (nameStart == i) {
            i++
            continue
        }
        val qualified = body.substring(nameStart, i)
        while (i < n && body[i].isWhitespace()) i++
        var value = ""
        if (i < n && body[i] == '=') {
            i++
            while (i < n && body[i].isWhitespace()) i++
            if (i < n && (body[i] == '"' || body[i] == '\'')) {
                val q = body[i]
                val end = body.indexOf(q, i + 1).let { if (it < 0) n else it }
                value = body.substring(i + 1, end)
                i = end + 1
            } else {
                val start = i
                while (i < n && !body[i].isWhitespace()) i++
                value = body.substring(start, i)
            }
        }
        if (qualified != "xmlns" && !qualified.startsWith("xmlns:")) {
            attrs.getOrPut(localName(qualified)) { decodeEntities(value) }
        }
    }
    return attrs
}

internal fun decodeEntities(s: String): String {
    if ('&' !in s) return s
    val sb = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '&') {
            val semi = s.indexOf(';', i + 1)
            if (semi in (i + 2)..(i + 10)) {
                val entity = s.substring(i + 1, semi)
                val decoded = when {
                    entity == "lt" -> "<"
                    entity == "gt" -> ">"
                    entity == "amp" -> "&"
                    entity == "quot" -> "\""
                    entity == "apos" -> "'"
                    entity == "nbsp" -> " "
                    entity.startsWith("#x") || entity.startsWith("#X") -> entity.substring(2).toIntOrNull(16)?.let(::codePointString)
                    entity.startsWith("#") -> entity.substring(1).toIntOrNull()?.let(::codePointString)
                    else -> null
                }
                if (decoded != null) {
                    sb.append(decoded)
                    i = semi + 1
                    continue
                }
            }
        }
        sb.append(c)
        i++
    }
    return sb.toString()
}

internal fun codePointString(cp: Int): String = when {
    cp < 0 || cp > 0x10FFFF -> "�"
    cp < 0x10000 -> cp.toChar().toString()
    else -> {
        val v = cp - 0x10000
        charArrayOf((0xD800 + (v shr 10)).toChar(), (0xDC00 + (v and 0x3FF)).toChar()).concatToString()
    }
}

/** Testo sicuro dentro HTML. */
internal fun esc(s: String): String {
    if (s.none { it == '<' || it == '>' || it == '&' || it == '"' }) return s
    val sb = StringBuilder(s.length + 16)
    for (c in s) {
        when (c) {
            '<' -> sb.append("&lt;")
            '>' -> sb.append("&gt;")
            '&' -> sb.append("&amp;")
            '"' -> sb.append("&quot;")
            else -> sb.append(c)
        }
    }
    return sb.toString()
}

/** Risolve un percorso relativo dentro uno zip: `word/` + `../media/x.png`. */
internal fun resolvePath(baseDir: String, target: String): String {
    if (target.startsWith("/")) return target.removePrefix("/")
    val parts = ArrayList<String>()
    if (baseDir.isNotEmpty()) parts += baseDir.trim('/').split('/')
    for (segment in target.split('/')) {
        when (segment) {
            "", "." -> Unit
            ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
            else -> parts += segment
        }
    }
    return parts.joinToString("/")
}

/** La cartella di un percorso dentro lo zip (`word/document.xml` -> `word`). */
internal fun dirOf(path: String): String = path.substringBeforeLast('/', "")
