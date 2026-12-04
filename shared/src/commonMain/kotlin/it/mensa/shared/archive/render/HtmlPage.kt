package it.mensa.shared.archive.render

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * La pagina HTML in cui finisce ogni documento letto da noi.
 *
 * Una sola pagina per tutti i formati, cosi' Word, email e CSV si leggono
 * allo stesso modo: corpo leggibile, tabelle con bordi che scorrono di lato,
 * immagini dentro lo schermo, tema chiaro o scuro come il telefono, zoom
 * libero con le dita.
 *
 * La `Content-Security-Policy` blocca qualsiasi caricamento dalla rete e ogni
 * script: un'email puo' contenere pixel traccianti o immagini remote, e
 * aprire un allegato non deve far sapere a nessuno che e' stato aperto. Le
 * immagini del documento viaggiano dentro la pagina come `data:`; quelle
 * remote, bloccate, si nascondono invece di lasciare un'icona rotta.
 */
internal object HtmlPage {
    fun build(title: String, body: String, extraHead: String = ""): String = buildString(body.length + 4096) {
        append("<!DOCTYPE html><html lang=\"it\"><head><meta charset=\"utf-8\">")
        append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, minimum-scale=0.25, maximum-scale=10, user-scalable=yes\">")
        append("<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src data:; style-src 'unsafe-inline'; font-src data:\">")
        append("<title>").append(esc(title)).append("</title>")
        append("<style>").append(CSS).append("</style>")
        append(extraHead)
        append("</head><body><main>")
        append(body)
        append("</main></body></html>")
    }

    private const val CSS = """
:root { color-scheme: light dark; --line: rgba(128,128,128,.35); --soft: rgba(128,128,128,.10); --muted: rgba(128,128,128,1); }
html { -webkit-text-size-adjust: 100%; }
body { margin: 0; font: -apple-system-body; font-family: -apple-system, system-ui, Roboto, "Segoe UI", sans-serif; font-size: 16px; line-height: 1.5; word-wrap: break-word; }
main { padding: 16px 16px 180px; max-width: 900px; margin: 0 auto; }
h1, h2, h3, h4, h5, h6 { line-height: 1.25; margin: 1.2em 0 .5em; }
h1 { font-size: 1.6em; } h2 { font-size: 1.35em; } h3 { font-size: 1.15em; }
p { margin: 0 0 .6em; }
p.empty { min-height: 1em; }
img { max-width: 100%; height: auto; }
img[src^="http:"], img[src^="https:"], img[src^="//"] { display: none; }
a { color: #1a5fb4; }
@media (prefers-color-scheme: dark) { a { color: #78aeed; } }
.table-wrap { overflow-x: auto; margin: .6em 0 1em; }
table { border-collapse: collapse; font-size: .92em; }
td, th { border: 1px solid var(--line); padding: 4px 8px; vertical-align: top; text-align: left; }
th { background: var(--soft); font-weight: 600; }
td.num { text-align: right; font-variant-numeric: tabular-nums; }
pre.plain { white-space: pre-wrap; font-family: ui-monospace, Menlo, monospace; font-size: .9em; margin: 0; }
.sheet-title, .slide-title { font-size: .8em; text-transform: uppercase; letter-spacing: .04em; color: var(--muted); margin: 1.4em 0 .4em; }
section.slide { border: 1px solid var(--line); border-radius: 12px; padding: 14px 16px; margin: 0 0 16px; }
.note { color: var(--muted); font-size: .85em; margin: .8em 0; }
.mail-head { border-bottom: 1px solid var(--line); padding-bottom: 10px; margin-bottom: 14px; }
.mail-head h1 { margin: 0 0 8px; font-size: 1.3em; }
.mail-head div { font-size: .9em; }
.mail-head span { color: var(--muted); display: inline-block; min-width: 3.2em; }
.mail-text { white-space: pre-wrap; }
.missing-image { display: inline-block; border: 1px dashed var(--line); padding: 2px 6px; font-size: .8em; color: var(--muted); }
"""
}

/** Il tipo di un'immagine dal nome, se un browser la sa mostrare. */
internal fun imageMime(name: String): String? = when (name.substringAfterLast('.', "").lowercase()) {
    "png" -> "image/png"
    "jpg", "jpeg", "jpe" -> "image/jpeg"
    "gif" -> "image/gif"
    "bmp" -> "image/bmp"
    "webp" -> "image/webp"
    "svg" -> "image/svg+xml"
    else -> null
}

/** Un'immagine come `data:` URI, o il segnaposto se il formato non e' mostrabile (EMF, WMF, TIFF). */
@OptIn(ExperimentalEncodingApi::class)
internal fun imageTag(bytes: ByteArray?, name: String, alt: String = ""): String {
    val mime = imageMime(name)
    if (bytes == null || mime == null || bytes.size > 15 * 1024 * 1024) {
        return "<span class=\"missing-image\">[" + esc(alt.ifBlank { "immagine" }) + "]</span>"
    }
    return "<img alt=\"" + esc(alt) + "\" src=\"data:" + mime + ";base64," + Base64.encode(bytes) + "\">"
}

/** Dati come `data:` URI (per le immagini `cid:` delle email). */
@OptIn(ExperimentalEncodingApi::class)
internal fun dataUri(mime: String, bytes: ByteArray): String = "data:" + mime + ";base64," + Base64.encode(bytes)

/** Una tabella che scorre di lato invece di allargare la pagina. */
internal fun StringBuilder.tableWrap(body: StringBuilder.() -> Unit) {
    append("<div class=\"table-wrap\"><table>")
    body()
    append("</table></div>")
}

/**
 * Testo nei set di caratteri che si trovano davvero nelle email e nei file
 * di testo. Kotlin comune sa solo UTF-8: Latin-1 e Windows-1252 si
 * convertono qui, il resto si prova come UTF-8 e altrimenti come Latin-1.
 */
internal fun decodeCharset(bytes: ByteArray, charset: String?): String {
    val cs = charset.orEmpty().trim().trim('"').lowercase()
    return when {
        cs == "utf-16" || cs == "utf-16be" -> decodeUtf16(bytes, 0, bigEndian = true)
        cs == "utf-16le" -> decodeUtf16(bytes, 0, bigEndian = false)
        cs in LATIN1_NAMES -> decodeSingleByte(bytes, cp1252 = false)
        cs in CP1252_NAMES -> decodeSingleByte(bytes, cp1252 = true)
        else -> decodeUtf8OrLatin(bytes)
    }
}

/** UTF-8 se lo e' davvero, altrimenti Windows-1252 (il "testo" piu' comune che non e' UTF-8). */
internal fun decodeUtf8OrLatin(bytes: ByteArray): String = try {
    bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("﻿")
} catch (_: CharacterCodingException) {
    decodeSingleByte(bytes, cp1252 = true)
}

private val LATIN1_NAMES = setOf("iso-8859-1", "iso8859-1", "latin1", "latin-1", "l1", "iso_8859-1", "iso-8859-15", "iso8859-15", "latin9")
private val CP1252_NAMES = setOf("windows-1252", "cp1252", "x-cp1252", "ansi_x3.4-1968")

private const val CP1252_HIGH =
    "€�‚ƒ„…†‡ˆ‰Š‹Œ�Ž��‘’“”•–—˜™š›œ�žŸ"

internal fun decodeSingleByte(bytes: ByteArray, cp1252: Boolean): String = buildString(bytes.size) {
    for (b in bytes) {
        val v = b.toInt() and 0xFF
        append(if (cp1252 && v in 0x80..0x9F) CP1252_HIGH[v - 0x80] else v.toChar())
    }
}
