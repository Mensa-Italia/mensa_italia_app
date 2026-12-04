package it.mensa.shared.archive.render

import it.mensa.shared.archive.ZipIndex

// ---------------------------------------------------------------------------
// OpenDocument (LibreOffice)
// ---------------------------------------------------------------------------

/**
 * `.odt`, `.ods`, `.odp` (e `.odg`): tutti hanno il contenuto in
 * `content.xml`, con gli stessi elementi per testo, tabelle e immagini.
 * Grassetto e corsivo stanno negli stili automatici e si leggono da li'.
 */
internal class OdfRenderer(private val zip: ZipIndex) {
    private val bold = HashSet<String>()
    private val italic = HashSet<String>()
    private val underline = HashSet<String>()

    fun render(): String {
        val content = zip.text("content.xml")?.let(::parseXml) ?: return ""
        content.find("automatic-styles")?.let(::loadStyles)
        zip.text("styles.xml")?.let(::parseXml)?.find("styles")?.let(::loadStyles)
        val body = content.find("body") ?: return ""
        return buildString { blocks(body) }
    }

    private fun loadStyles(container: XmlNode) {
        for (style in container.elements("style")) {
            val name = style.attr("name") ?: continue
            val text = style.child("text-properties") ?: continue
            if (text.attr("font-weight") == "bold") bold += name
            if (text.attr("font-style") == "italic") italic += name
            val u = text.attr("text-underline-style")
            if (u != null && u != "none") underline += name
        }
    }

    private fun StringBuilder.blocks(container: XmlNode) {
        for (node in container.elements()) {
            when (node.name) {
                "h" -> {
                    val level = (node.attr("outline-level")?.toIntOrNull() ?: 1).coerceIn(1, 6)
                    append("<h").append(level).append(">")
                    inline(node)
                    append("</h").append(level).append(">")
                }
                "p" -> {
                    val content = StringBuilder().apply { inline(node) }
                    if (content.isBlank()) append("<p class=\"empty\"></p>") else append("<p>").append(content).append("</p>")
                }
                "list" -> {
                    append("<ul>")
                    for (item in node.elements("list-item")) {
                        append("<li>")
                        blocks(item)
                        append("</li>")
                    }
                    append("</ul>")
                }
                "table" -> table(node)
                "page" -> {
                    append("<section class=\"slide\"><div class=\"slide-title\">").append(esc(node.attr("name").orEmpty())).append("</div>")
                    blocks(node)
                    append("</section>")
                }
                "frame" -> frame(node)
                "section", "text", "spreadsheet", "presentation", "drawing", "custom-shape", "text-box",
                "index-body", "table-of-content", "illustration-index", "g" -> blocks(node)
            }
        }
    }

    private fun StringBuilder.frame(frame: XmlNode) {
        val image = frame.child("image")
        val href = image?.attr("href")
        if (href != null && !href.startsWith("http")) {
            append("<p>").append(imageTag(zip.bytes(href.removePrefix("./"), MAX_IMAGE), href)).append("</p>")
        }
        frame.child("text-box")?.let { blocks(it) }
    }

    private fun StringBuilder.inline(container: XmlNode) {
        for (c in container.children) {
            if (c is String) {
                append(esc(c))
                continue
            }
            val node = c as XmlNode
            when (node.name) {
                "span" -> {
                    val style = node.attr("style-name")
                    val tags = buildList {
                        if (style in bold) add("b")
                        if (style in italic) add("i")
                        if (style in underline) add("u")
                    }
                    tags.forEach { append("<").append(it).append(">") }
                    inline(node)
                    tags.asReversed().forEach { append("</").append(it).append(">") }
                }
                "s" -> repeat((node.attr("c")?.toIntOrNull() ?: 1).coerceIn(1, 100)) { append("&nbsp;") }
                "tab" -> append("&emsp;")
                "line-break" -> append("<br>")
                "a" -> {
                    val href = node.attr("href")
                    if (href != null) append("<a href=\"").append(esc(href)).append("\">")
                    inline(node)
                    if (href != null) append("</a>")
                }
                "frame" -> node.child("image")?.attr("href")?.takeIf { !it.startsWith("http") }?.let {
                    append(imageTag(zip.bytes(it.removePrefix("./"), MAX_IMAGE), it))
                }
                "note", "annotation", "bookmark", "bookmark-start", "bookmark-end", "soft-page-break" -> Unit
                else -> inline(node)
            }
        }
    }

    /**
     * Le righe e le celle ripetute (`number-rows-repeated`) si espandono solo
     * se hanno contenuto: un foglio di calcolo vuoto ne dichiara un milione.
     */
    private fun StringBuilder.table(table: XmlNode) {
        val rows = ArrayList<List<String>>()
        for (row in table.findAll("table-row")) {
            val cells = ArrayList<String>()
            for (cell in row.elements()) {
                if (cell.name != "table-cell" && cell.name != "covered-table-cell") continue
                val content = StringBuilder().apply {
                    cell.elements("p").forEachIndexed { i, p ->
                        if (i > 0) append("<br>")
                        inline(p)
                    }
                }.toString()
                val repeat = cell.attr("number-columns-repeated")?.toIntOrNull() ?: 1
                repeat(if (content.isBlank()) minOf(repeat, 1) else minOf(repeat, 60)) { cells += content }
                if (cells.size >= 60) break
            }
            while (cells.isNotEmpty() && cells.last().isBlank()) cells.removeAt(cells.lastIndex)
            val repeat = row.attr("number-rows-repeated")?.toIntOrNull() ?: 1
            repeat(if (cells.isEmpty()) 1 else minOf(repeat, 500)) { rows += cells }
            if (rows.size >= 2000) break
        }
        while (rows.isNotEmpty() && rows.last().isEmpty()) rows.removeAt(rows.lastIndex)
        if (rows.isEmpty()) return
        val width = rows.maxOf { it.size }
        val name = table.attr("name")
        if (name != null && table.findAll("table-row").size > 1) {
            append("<div class=\"sheet-title\">").append(esc(name)).append("</div>")
        }
        tableWrap {
            for (row in rows) {
                append("<tr>")
                for (i in 0 until width) append("<td>").append(row.getOrElse(i) { "" }).append("</td>")
                append("</tr>")
            }
        }
    }
}

// ---------------------------------------------------------------------------
// ePub
// ---------------------------------------------------------------------------

/** Un libro ePub: i capitoli nell'ordine di lettura, uno dopo l'altro. */
internal class EpubRenderer(private val zip: ZipIndex) {
    fun render(): String {
        val container = zip.text("META-INF/container.xml")?.let(::parseXml) ?: return ""
        val opfPath = container.find("rootfile")?.attr("full-path") ?: return ""
        val opf = zip.text(opfPath)?.let(::parseXml) ?: return ""
        val base = dirOf(opfPath)
        val manifest = opf.findAll("item").associate { (it.attr("id") ?: "") to (it.attr("href") ?: "") }
        val spine = opf.find("spine")?.elements("itemref").orEmpty().mapNotNull { manifest[it.attr("idref")] }
        return buildString {
            for (href in spine) {
                val path = resolvePath(base, href.substringBefore('#'))
                val doc = zip.text(path)?.let(::parseXml) ?: continue
                val body = doc.find("body") ?: continue
                append("<section>")
                append(XhtmlWriter(zip, dirOf(path)).write(body))
                append("</section>")
                if (length > 30 * 1024 * 1024) break
            }
        }
    }
}

/** Riscrive XHTML gia' letto, solo con gli elementi innocui e le immagini dentro la pagina. */
internal class XhtmlWriter(private val zip: ZipIndex?, private val baseDir: String) {
    fun write(node: XmlNode): String = buildString { children(node) }

    private fun StringBuilder.children(node: XmlNode) {
        for (c in node.children) {
            if (c is String) append(esc(c)) else element(c as XmlNode)
        }
    }

    private fun StringBuilder.element(node: XmlNode) {
        val name = node.name.lowercase()
        when {
            name in DROP -> Unit
            name == "img" || name == "image" -> {
                val src = node.attr("src") ?: node.attr("href")
                if (src != null && zip != null && !src.startsWith("http")) {
                    val path = resolvePath(baseDir, src)
                    append(imageTag(zip.bytes(path, MAX_IMAGE), path, node.attr("alt").orEmpty()))
                }
            }
            name == "br" -> append("<br>")
            name == "hr" -> append("<hr>")
            name in KEEP -> {
                append("<").append(name)
                if (name == "a") node.attr("href")?.takeIf { it.startsWith("http") || it.startsWith("mailto:") }?.let {
                    append(" href=\"").append(esc(it)).append("\"")
                }
                if (name == "td" || name == "th") node.attr("colspan")?.let { append(" colspan=\"").append(esc(it)).append("\"") }
                append(">")
                children(node)
                append("</").append(name).append(">")
            }
            else -> children(node)
        }
    }

    private companion object {
        val DROP = setOf("script", "style", "head", "title", "iframe", "object", "embed", "form", "input", "button", "svg", "math")
        val KEEP = setOf(
            "p", "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "li", "b", "strong", "i", "em", "u", "s",
            "sub", "sup", "blockquote", "pre", "code", "table", "thead", "tbody", "tr", "td", "th", "a",
            "dl", "dt", "dd", "figure", "figcaption", "small", "mark", "cite", "q",
        )
    }
}

// ---------------------------------------------------------------------------
// RTF
// ---------------------------------------------------------------------------

/**
 * RTF ridotto a testo con grassetto, corsivo e paragrafi. Si saltano i
 * gruppi che non sono testo (tabelle di font e colori, stili, informazioni,
 * immagini) e si decodificano gli accenti (`\'e0`, `\u224?`).
 */
internal object RtfRenderer {
    private val SKIP = setOf("fonttbl", "colortbl", "stylesheet", "info", "pict", "header", "footer", "listtable", "listoverridetable", "rsidtbl", "generator", "themedata", "colorschememapping", "latentstyles", "datastore", "xmlnstbl", "mmathPr", "object", "shp")

    fun render(text: String): String {
        val out = StringBuilder()
        val para = StringBuilder()
        var bold = false
        var italic = false
        val stack = ArrayList<Triple<Boolean, Boolean, Boolean>>()
        var skipping = false
        var skipDepth = 0
        var depth = 0
        var unicodeSkip = 1
        var pendingSkip = 0
        var i = 0

        fun flush() {
            out.append("<p>").append(para.ifBlank { "&nbsp;" }).append("</p>")
            para.setLength(0)
        }

        fun emit(s: String) {
            if (skipping) return
            if (pendingSkip > 0) {
                pendingSkip--
                return
            }
            para.append(esc(s))
        }

        while (i < text.length) {
            val c = text[i]
            when (c) {
                '{' -> {
                    stack += Triple(bold, italic, skipping)
                    depth++
                    i++
                }
                '}' -> {
                    if (stack.isNotEmpty()) {
                        val (b, it, sk) = stack.removeAt(stack.lastIndex)
                        if (bold != b) para.append(if (b) "<b>" else "</b>")
                        if (italic != it) para.append(if (it) "<i>" else "</i>")
                        bold = b
                        italic = it
                        skipping = sk
                    }
                    depth--
                    if (depth < skipDepth) skipDepth = 0
                    i++
                }
                '\\' -> {
                    i++
                    if (i >= text.length) break
                    val n = text[i]
                    when {
                        n == '\'' && i + 2 < text.length -> {
                            text.substring(i + 1, i + 3).toIntOrNull(16)?.let {
                                emit(decodeSingleByte(byteArrayOf(it.toByte()), cp1252 = true))
                            }
                            i += 3
                        }
                        n == '*' -> {
                            skipping = true
                            i++
                        }
                        n == '\\' || n == '{' || n == '}' -> {
                            emit(n.toString())
                            i++
                        }
                        n == '~' -> { emit(" "); i++ }
                        n == '-' || n == '_' -> i++
                        n == '\n' || n == '\r' -> {
                            if (!skipping) flush()
                            i++
                        }
                        n.isLetter() -> {
                            val start = i
                            while (i < text.length && text[i].isLetter()) i++
                            val word = text.substring(start, i)
                            val numStart = i
                            if (i < text.length && (text[i] == '-' || text[i].isDigit())) {
                                i++
                                while (i < text.length && text[i].isDigit()) i++
                            }
                            val param = text.substring(numStart, i).toIntOrNull()
                            if (i < text.length && text[i] == ' ') i++
                            when (word) {
                                in SKIP -> skipping = true
                                "par", "sect", "page" -> if (!skipping) flush()
                                "line" -> if (!skipping) para.append("<br>")
                                "tab", "cell" -> emit(" ")
                                "row" -> if (!skipping) flush()
                                "b" -> if (!skipping) {
                                    val on = param != 0
                                    if (on != bold) para.append(if (on) "<b>" else "</b>")
                                    bold = on
                                }
                                "i" -> if (!skipping) {
                                    val on = param != 0
                                    if (on != italic) para.append(if (on) "<i>" else "</i>")
                                    italic = on
                                }
                                "plain" -> if (!skipping) {
                                    if (bold) para.append("</b>")
                                    if (italic) para.append("</i>")
                                    bold = false
                                    italic = false
                                }
                                "uc" -> unicodeSkip = param ?: 1
                                "u" -> if (param != null) {
                                    emit(codePointString(if (param < 0) param + 65536 else param))
                                    pendingSkip = unicodeSkip
                                }
                                "emdash" -> emit("—")
                                "endash" -> emit("–")
                                "bullet" -> emit("•")
                                "lquote" -> emit("‘")
                                "rquote" -> emit("’")
                                "ldblquote" -> emit("“")
                                "rdblquote" -> emit("”")
                            }
                        }
                        else -> i++
                    }
                }
                '\r', '\n' -> i++
                else -> {
                    emit(c.toString())
                    i++
                }
            }
        }
        if (bold) para.append("</b>")
        if (italic) para.append("</i>")
        if (para.isNotBlank()) flush()
        return out.toString()
    }
}

// ---------------------------------------------------------------------------
// Testo
// ---------------------------------------------------------------------------

internal object TextRenderer {
    fun plain(text: String): String = "<pre class=\"plain\">" + linkify(esc(text)) + "</pre>"

    /** CSV o TSV come tabella; il separatore e' quello che compare di piu' nella prima riga. */
    fun csv(text: String): String {
        val firstLine = text.lineSequence().firstOrNull().orEmpty()
        val separator = listOf(';', ',', '\t', '|').maxBy { sep -> firstLine.count { it == sep } }
        val rows = parseCsv(text, separator)
        if (rows.isEmpty()) return plain(text)
        return buildString {
            tableWrap {
                rows.take(5000).forEachIndexed { index, row ->
                    append("<tr>")
                    val tag = if (index == 0) "th" else "td"
                    for (cell in row) append("<").append(tag).append(">").append(esc(cell)).append("</").append(tag).append(">")
                    append("</tr>")
                }
            }
            if (rows.size > 5000) append("<p class=\"note\">Mostrate le prime 5000 righe di ${rows.size}.</p>")
        }
    }

    private fun parseCsv(text: String, sep: Char): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') {
                        cell.append('"')
                        i++
                    } else {
                        quoted = false
                    }
                } else {
                    cell.append(c)
                }
            } else {
                when (c) {
                    '"' -> quoted = true
                    sep -> {
                        row += cell.toString()
                        cell.setLength(0)
                    }
                    '\r' -> Unit
                    '\n' -> {
                        row += cell.toString()
                        cell.setLength(0)
                        rows += row
                        row = ArrayList()
                    }
                    else -> cell.append(c)
                }
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) {
            row += cell.toString()
            rows += row
        }
        return rows
    }

    private val URL = Regex("""\b(https?://[^\s<>"]+[^\s<>".,;:!?)\]])""")

    /** Indirizzi web cliccabili dentro testo gia' sicuro per HTML. */
    fun linkify(escaped: String): String = URL.replace(escaped) { "<a href=\"${it.value}\">${it.value}</a>" }
}
