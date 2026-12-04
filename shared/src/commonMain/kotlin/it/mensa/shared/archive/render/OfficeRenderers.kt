package it.mensa.shared.archive.render

import it.mensa.shared.archive.ZipIndex
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

/** Le relazioni di una parte OOXML (`_rels/x.xml.rels`): id -> percorso nello zip, o URL. */
internal class Relationships(private val targets: Map<String, String>, private val external: Set<String>) {
    fun path(id: String?): String? = id?.let { targets[it] }?.takeIf { id !in external }
    fun url(id: String?): String? = id?.let { targets[it] }?.takeIf { id in external }

    companion object {
        fun of(zip: ZipIndex, partPath: String): Relationships {
            val relsPath = resolvePath(dirOf(partPath), "_rels/" + partPath.substringAfterLast('/') + ".rels")
            val xml = zip.text(relsPath) ?: return Relationships(emptyMap(), emptySet())
            val targets = HashMap<String, String>()
            val external = HashSet<String>()
            for (rel in parseXml(xml).findAll("Relationship")) {
                val id = rel.attr("Id") ?: continue
                val target = rel.attr("Target") ?: continue
                if (rel.attr("TargetMode") == "External") {
                    external += id
                    targets[id] = target
                } else {
                    targets[id] = resolvePath(dirOf(partPath), target)
                }
            }
            return Relationships(targets, external)
        }
    }
}

private fun onOff(node: XmlNode?): Boolean {
    if (node == null) return false
    val v = node.attr("val") ?: return true
    return v != "0" && v != "false" && v != "none"
}

// ---------------------------------------------------------------------------
// Word
// ---------------------------------------------------------------------------

/**
 * Un `.docx` in HTML: paragrafi, titoli, grassetto/corsivo/sottolineato,
 * elenchi, tabelle, immagini e collegamenti. Non e' l'impaginazione di Word
 * (niente colonne, intestazioni di pagina, caselle di testo posizionate), ma
 * il testo c'e' tutto e si legge bene.
 */
internal class DocxRenderer(private val zip: ZipIndex) {
    private val docPath = "word/document.xml"
    private val rels = Relationships.of(zip, docPath)
    private val headingLevel = HashMap<String, Int>()
    private val orderedLists = HashSet<String>()

    fun render(): String {
        loadStyles()
        loadNumbering()
        val xml = zip.text(docPath) ?: return ""
        val body = parseXml(xml).find("body") ?: return ""
        return buildString { blocks(body) }
    }

    private fun loadStyles() {
        val styles = zip.text("word/styles.xml")?.let(::parseXml) ?: return
        for (style in styles.findAll("style")) {
            val id = style.attr("styleId") ?: continue
            val name = style.child("name")?.attr("val")?.lowercase().orEmpty()
            val outline = style.find("outlineLvl")?.attr("val")?.toIntOrNull()
            val level = when {
                name == "title" || name == "titolo" -> 1
                name.startsWith("heading ") -> name.removePrefix("heading ").toIntOrNull()
                outline != null && outline < 6 -> outline + 1
                else -> null
            }
            if (level != null) headingLevel[id] = level.coerceIn(1, 6)
        }
    }

    /** Quali elenchi sono numerati (e non puntati), dal `numbering.xml`. */
    private fun loadNumbering() {
        val numbering = zip.text("word/numbering.xml")?.let(::parseXml) ?: return
        val orderedAbstract = HashSet<String>()
        for (abstract in numbering.findAll("abstractNum")) {
            val id = abstract.attr("abstractNumId") ?: continue
            val fmt = abstract.elements("lvl").firstOrNull()?.child("numFmt")?.attr("val")
            if (fmt != null && fmt != "bullet" && fmt != "none") orderedAbstract += id
        }
        for (num in numbering.findAll("num")) {
            val id = num.attr("numId") ?: continue
            if (num.child("abstractNumId")?.attr("val") in orderedAbstract) orderedLists += id
        }
    }

    private fun StringBuilder.blocks(container: XmlNode) {
        var openList: String? = null
        fun closeList() {
            openList?.let { append("</").append(it).append(">") }
            openList = null
        }
        for (node in container.elements()) {
            when (node.name) {
                "p" -> {
                    val numId = node.child("pPr")?.child("numPr")?.child("numId")?.attr("val")
                    if (numId != null && numId != "0") {
                        val tag = if (numId in orderedLists) "ol" else "ul"
                        if (openList != tag) {
                            closeList()
                            append("<").append(tag).append(">")
                            openList = tag
                        }
                        append("<li>")
                        inline(node)
                        append("</li>")
                    } else {
                        closeList()
                        paragraph(node)
                    }
                }
                "tbl" -> {
                    closeList()
                    table(node)
                }
                "sdt" -> {
                    closeList()
                    node.child("sdtContent")?.let { blocks(it) }
                }
                "customXml", "ins", "smartTag" -> {
                    closeList()
                    blocks(node)
                }
            }
        }
        closeList()
    }

    private fun StringBuilder.paragraph(p: XmlNode) {
        val pPr = p.child("pPr")
        val level = pPr?.child("pStyle")?.attr("val")?.let { headingLevel[it] }
            ?: pPr?.child("outlineLvl")?.attr("val")?.toIntOrNull()?.takeIf { it < 6 }?.plus(1)
        val align = when (pPr?.child("jc")?.attr("val")) {
            "center" -> "center"
            "right", "end" -> "right"
            "both", "distribute" -> "justify"
            else -> null
        }
        val content = StringBuilder().apply { inline(p) }
        val tag = if (level != null) "h$level" else "p"
        if (content.isBlank() && level == null) {
            append("<p class=\"empty\"></p>")
            return
        }
        append("<").append(tag)
        if (align != null) append(" style=\"text-align:").append(align).append("\"")
        append(">").append(content).append("</").append(tag).append(">")
    }

    private fun StringBuilder.inline(container: XmlNode) {
        for (node in container.elements()) {
            when (node.name) {
                "r" -> run(node)
                "hyperlink" -> {
                    val url = rels.url(node.attr("id"))
                    if (url != null) append("<a href=\"").append(esc(url)).append("\">")
                    inline(node)
                    if (url != null) append("</a>")
                }
                "ins", "smartTag", "fldSimple", "customXml", "bdo", "dir" -> inline(node)
                "sdt" -> node.child("sdtContent")?.let { inline(it) }
            }
        }
    }

    private fun StringBuilder.run(r: XmlNode) {
        val rPr = r.child("rPr")
        val tags = buildList {
            if (onOff(rPr?.child("b"))) add("b")
            if (onOff(rPr?.child("i"))) add("i")
            if (onOff(rPr?.child("u"))) add("u")
            if (onOff(rPr?.child("strike")) || onOff(rPr?.child("dstrike"))) add("s")
            when (rPr?.child("vertAlign")?.attr("val")) {
                "superscript" -> add("sup")
                "subscript" -> add("sub")
            }
        }
        tags.forEach { append("<").append(it).append(">") }
        for (node in r.elements()) {
            when (node.name) {
                "t" -> append(esc(node.text()))
                "tab" -> append("&emsp;")
                "br", "cr" -> append("<br>")
                "noBreakHyphen" -> append("&#8209;")
                "sym" -> node.attr("char")?.toIntOrNull(16)?.let { append(codePointString(it)) }
                "drawing", "pict", "object" -> images(node)
            }
        }
        tags.asReversed().forEach { append("</").append(it).append(">") }
    }

    private fun StringBuilder.images(node: XmlNode) {
        val ids = node.findAll("blip").mapNotNull { it.attr("embed") } +
            node.findAll("imagedata").mapNotNull { it.attr("id") }
        for (id in ids.distinct()) {
            val path = rels.path(id) ?: continue
            append(imageTag(zip.bytes(path, MAX_IMAGE), path))
        }
    }

    private fun StringBuilder.table(tbl: XmlNode) {
        tableWrap {
            for (tr in tbl.elements("tr")) {
                append("<tr>")
                for (tc in tr.elements("tc")) {
                    val span = tc.child("tcPr")?.child("gridSpan")?.attr("val")?.toIntOrNull()
                    // Le celle unite in verticale ("continue") si lasciano vuote.
                    append(if (span != null && span > 1) "<td colspan=\"$span\">" else "<td>")
                    blocks(tc)
                    append("</td>")
                }
                append("</tr>")
            }
        }
    }
}

internal const val MAX_IMAGE = 15 * 1024 * 1024

// ---------------------------------------------------------------------------
// Excel
// ---------------------------------------------------------------------------

/**
 * Un `.xlsx` in tabelle, un foglio dopo l'altro. Si vedono i valori (anche
 * dei calcoli, come Excel li ha salvati), le date come date; non formati,
 * colori, grafici. Oltre [MAX_ROWS] righe o [MAX_COLS] colonne si taglia
 * e lo si dice.
 */
internal class XlsxRenderer(private val zip: ZipIndex) {
    private val workbookPath = "xl/workbook.xml"
    private val strings = ArrayList<String>()
    private val dateStyles = HashSet<Int>()

    fun render(): String {
        val workbook = zip.text(workbookPath)?.let(::parseXml) ?: return ""
        val rels = Relationships.of(zip, workbookPath)
        loadSharedStrings()
        loadDateStyles()
        return buildString {
            for (sheet in workbook.findAll("sheet")) {
                if (sheet.attr("state") == "hidden" || sheet.attr("state") == "veryHidden") continue
                val path = rels.path(sheet.attr("id")) ?: continue
                val xml = zip.text(path)?.let(::parseXml) ?: continue
                append("<div class=\"sheet-title\">").append(esc(sheet.attr("name").orEmpty())).append("</div>")
                sheetTable(xml)
            }
        }
    }

    private fun loadSharedStrings() {
        val sst = zip.text("xl/sharedStrings.xml")?.let(::parseXml) ?: return
        for (si in sst.findAll("si")) {
            // Il testo e' nei `t`, ma non in quelli della pronuncia fonetica (`rPh`).
            strings += buildString { si.elements().forEach { appendSiText(it) } }
        }
    }

    private fun StringBuilder.appendSiText(node: XmlNode) {
        when (node.name) {
            "t" -> append(node.text())
            "r" -> node.elements("t").forEach { append(it.text()) }
        }
    }

    private fun loadDateStyles() {
        val styles = zip.text("xl/styles.xml")?.let(::parseXml) ?: return
        val customDate = HashSet<Int>()
        for (fmt in styles.findAll("numFmt")) {
            val id = fmt.attr("numFmtId")?.toIntOrNull() ?: continue
            if (looksLikeDateFormat(fmt.attr("formatCode").orEmpty())) customDate += id
        }
        val cellXfs = styles.find("cellXfs") ?: return
        cellXfs.elements("xf").forEachIndexed { index, xf ->
            val id = xf.attr("numFmtId")?.toIntOrNull() ?: return@forEachIndexed
            if (id in 14..22 || id in 45..47 || id in customDate) dateStyles += index
        }
    }

    private fun looksLikeDateFormat(code: String): Boolean {
        val bare = code.replace(Regex("\"[^\"]*\"|\\[[^]]*]|\\\\."), "").lowercase()
        return bare.any { it == 'd' || it == 'y' } || (bare.contains('m') && bare.contains('h'))
    }

    private fun StringBuilder.sheetTable(sheet: XmlNode) {
        val rows = sheet.find("sheetData")?.elements("row").orEmpty()
        val grid = ArrayList<Pair<Int, Map<Int, Pair<String, Boolean>>>>()
        var maxCol = -1
        var truncated = false
        for ((rowIndex, row) in rows.withIndex()) {
            if (grid.size >= MAX_ROWS) {
                truncated = true
                break
            }
            val number = row.attr("r")?.toIntOrNull() ?: (rowIndex + 1)
            val cells = HashMap<Int, Pair<String, Boolean>>()
            var next = 0
            for (c in row.elements("c")) {
                val col = c.attr("r")?.let(::columnIndex) ?: next
                next = col + 1
                if (col >= MAX_COLS) {
                    truncated = true
                    continue
                }
                val value = cellValue(c) ?: continue
                if (value.first.isEmpty()) continue
                cells[col] = value
                if (col > maxCol) maxCol = col
            }
            if (cells.isNotEmpty()) grid += number to cells
        }
        if (grid.isEmpty()) {
            append("<p class=\"note\">Foglio vuoto</p>")
            return
        }
        tableWrap {
            append("<tr><th></th>")
            for (col in 0..maxCol) append("<th>").append(columnName(col)).append("</th>")
            append("</tr>")
            for ((number, cells) in grid) {
                append("<tr><th>").append(number).append("</th>")
                for (col in 0..maxCol) {
                    val cell = cells[col]
                    if (cell == null) append("<td></td>")
                    else append(if (cell.second) "<td class=\"num\">" else "<td>").append(esc(cell.first)).append("</td>")
                }
                append("</tr>")
            }
        }
        if (truncated) append("<p class=\"note\">Il foglio e' piu' grande: qui ci sono le prime $MAX_ROWS righe e $MAX_COLS colonne.</p>")
    }

    /** Il valore da mostrare e se e' un numero (allineato a destra). */
    private fun cellValue(c: XmlNode): Pair<String, Boolean>? {
        val type = c.attr("t")
        val v = c.child("v")?.text()
        return when (type) {
            "s" -> v?.toIntOrNull()?.let { strings.getOrNull(it) }?.let { it to false }
            "inlineStr" -> c.child("is")?.let { node -> buildString { node.elements().forEach { appendSiText(it) } } }?.let { it to false }
            "b" -> (if (v == "1") "VERO" else "FALSO") to false
            "str", "e" -> v?.let { it to false }
            else -> {
                val number = v?.toDoubleOrNull() ?: return v?.let { it to false }
                val style = c.attr("s")?.toIntOrNull()
                if (style != null && style in dateStyles) excelDate(number) to false
                else formatNumber(number) to true
            }
        }
    }

    private companion object {
        const val MAX_ROWS = 2000
        const val MAX_COLS = 60
    }
}

/** "AB12" -> 27 (colonne da zero). */
internal fun columnIndex(ref: String): Int? {
    var col = 0
    var any = false
    for (ch in ref) {
        if (ch in 'A'..'Z') {
            col = col * 26 + (ch - 'A' + 1)
            any = true
        } else if (ch in 'a'..'z') {
            col = col * 26 + (ch - 'a' + 1)
            any = true
        } else {
            break
        }
    }
    return if (any) col - 1 else null
}

internal fun columnName(index: Int): String {
    var n = index + 1
    val sb = StringBuilder()
    while (n > 0) {
        val r = (n - 1) % 26
        sb.append('A' + r)
        n = (n - 1) / 26
    }
    return sb.reverse().toString()
}

/** Un numero senza ".0" inutili e senza code da virgola mobile (0.1+0.2). */
internal fun formatNumber(value: Double): String {
    if (value == kotlin.math.floor(value) && kotlin.math.abs(value) < 1e15) return value.toLong().toString()
    val rounded = (kotlin.math.round(value * 1e10) / 1e10)
    return rounded.toString().replace('.', ',')
}

/** Un numero di serie di Excel (giorni dal 30/12/1899) come data italiana, con l'ora se c'e'. */
internal fun excelDate(serial: Double): String {
    if (serial < 0 || serial > 2_958_465) return formatNumber(serial)
    val days = kotlin.math.floor(serial).toLong()
    val date = LocalDate(1899, 12, 30).plus(days, DateTimeUnit.DAY)
    val dayPart = date.dayOfMonth.toString().padStart(2, '0') + "/" +
        date.monthNumber.toString().padStart(2, '0') + "/" + date.year
    val seconds = kotlin.math.round((serial - days) * 86_400).toLong()
    if (seconds <= 0 || seconds >= 86_400) return dayPart
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    return if (days == 0L) "$h:${m.toString().padStart(2, '0')}" else "$dayPart $h:${m.toString().padStart(2, '0')}"
}

// ---------------------------------------------------------------------------
// PowerPoint
// ---------------------------------------------------------------------------

/**
 * Un `.pptx` come una serie di schede, una per diapositiva: titolo, testi,
 * elenchi, tabelle e immagini, nell'ordine in cui stanno. Niente
 * impaginazione o animazioni: il contenuto.
 */
internal class PptxRenderer(private val zip: ZipIndex) {
    fun render(): String {
        val presentationPath = "ppt/presentation.xml"
        val presentation = zip.text(presentationPath)?.let(::parseXml) ?: return ""
        val rels = Relationships.of(zip, presentationPath)
        val slides = presentation.find("sldIdLst")?.elements("sldId").orEmpty().mapNotNull { rels.path(it.attr("id")) }
        return buildString {
            slides.forEachIndexed { index, path ->
                val slide = zip.text(path)?.let(::parseXml) ?: return@forEachIndexed
                val slideRels = Relationships.of(zip, path)
                append("<section class=\"slide\"><div class=\"slide-title\">Diapositiva ").append(index + 1).append("</div>")
                slide.find("spTree")?.let { shapes(it, slideRels) }
                append("</section>")
            }
        }
    }

    private fun StringBuilder.shapes(tree: XmlNode, rels: Relationships) {
        for (shape in tree.elements()) {
            when (shape.name) {
                "sp" -> textBody(shape)
                "pic" -> shape.findAll("blip").mapNotNull { rels.path(it.attr("embed")) }.forEach {
                    append("<p>").append(imageTag(zip.bytes(it, MAX_IMAGE), it)).append("</p>")
                }
                "graphicFrame" -> shape.find("tbl")?.let { table(it) }
                "grpSp" -> shapes(shape, rels)
            }
        }
    }

    private fun StringBuilder.textBody(shape: XmlNode) {
        val body = shape.child("txBody") ?: return
        val placeholder = shape.find("ph")?.attr("type")
        val isTitle = placeholder == "title" || placeholder == "ctrTitle"
        for (p in body.elements("p")) {
            val text = StringBuilder()
            for (node in p.elements()) {
                when (node.name) {
                    "r", "fld" -> {
                        val rPr = node.child("rPr")
                        val bold = rPr?.attr("b") == "1"
                        val italic = rPr?.attr("i") == "1"
                        val t = esc(node.child("t")?.text().orEmpty())
                        if (bold) text.append("<b>")
                        if (italic) text.append("<i>")
                        text.append(t)
                        if (italic) text.append("</i>")
                        if (bold) text.append("</b>")
                    }
                    "br" -> text.append("<br>")
                }
            }
            if (text.isBlank()) continue
            val level = p.child("pPr")?.attr("lvl")?.toIntOrNull() ?: 0
            when {
                isTitle -> append("<h2>").append(text).append("</h2>")
                level > 0 -> append("<p style=\"margin-left:").append(level * 1.2).append("em\">• ").append(text).append("</p>")
                else -> append("<p>").append(text).append("</p>")
            }
        }
    }

    private fun StringBuilder.table(tbl: XmlNode) {
        tableWrap {
            for (tr in tbl.elements("tr")) {
                append("<tr>")
                for (tc in tr.elements("tc")) {
                    if (tc.attr("hMerge") == "1" || tc.attr("vMerge") == "1") continue
                    val span = tc.attr("gridSpan")?.toIntOrNull()
                    append(if (span != null && span > 1) "<td colspan=\"$span\">" else "<td>")
                    tc.findAll("p").forEachIndexed { i, p ->
                        if (i > 0) append("<br>")
                        append(esc(p.findAll("t").joinToString("") { it.text() }))
                    }
                    append("</td>")
                }
                append("</tr>")
            }
        }
    }
}
