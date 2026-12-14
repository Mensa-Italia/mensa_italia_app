package it.mensa.shared.wrap

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** I messaggi della pagina del wrap (contratto §5), come li manda `wrapPost`. */
class WrapBridgeTest {

    @Test
    fun readyCloseAndError() {
        assertEquals(WrapMessageReady, WrapBridge.parse("""{"type":"ready"}"""))
        assertEquals(WrapMessageClose, WrapBridge.parse("""{"type":"close","extra":true}"""))
        assertEquals(WrapMessageError("audio rotto"), WrapBridge.parse("""{"type":"error","message":"audio rotto"}"""))
        // Un errore senza messaggio resta un errore: l'app ha il suo testo.
        assertEquals(WrapMessageError(""), WrapBridge.parse("""{"type":"error"}"""))
    }

    @Test
    fun share() {
        val msg = WrapBridge.parse(
            """{"type":"share","kind":"slide","mime":"image/png","filename":"mensa-2026.png","data":"iVBORw0KGgo=","text":"Il mio 2026"}""",
        )
        assertEquals(WrapMessageShare("slide", "image/png", "mensa-2026.png", "iVBORw0KGgo=", "Il mio 2026"), msg)
    }

    @Test
    fun shareWithoutCaptionOrFilename() {
        val msg = WrapBridge.parse("""{"type":"share","kind":"card","mime":"image/png","data":"AAAA"}""") as WrapMessageShare
        assertNull(msg.text)
        assertEquals("mensa-wrap-card.png", msg.filename)
    }

    @Test
    fun shareThatIsNotAPngOrHasNoDataIsIgnored() {
        assertNull(WrapBridge.parse("""{"type":"share","mime":"text/html","data":"PGgxPg=="}"""))
        assertNull(WrapBridge.parse("""{"type":"share","mime":"image/png"}"""))
        assertNull(WrapBridge.parse("""{"type":"share","mime":"image/png","data":""}"""))
        assertNull(WrapBridge.parse("""{"type":"share","mime":"image/png","data":42}"""))
    }

    @Test
    fun unknownOrMalformedMessagesAreIgnored() {
        listOf(
            null, "", "   ", "ready", "[]", "42", "{", """{"type":"navigate","url":"https://x"}""",
            """{"type":7}""", """{"kind":"card"}""", """{"type":null}""",
        ).forEach { assertNull(WrapBridge.parse(it), "doveva ignorare: $it") }
    }

    @Test
    fun openEventOrEvents() {
        assertEquals(WrapMessageOpenEvent("ev1"), WrapBridge.parse("""{"type":"open","kind":"event","id":"ev1"}"""))
        assertEquals(WrapMessageOpenEvent(null), WrapBridge.parse("""{"type":"open","kind":"events"}"""))
        // Un `id` in piu' sull'elenco non cambia niente.
        assertEquals(WrapMessageOpenEvent(null), WrapBridge.parse("""{"type":"open","kind":"events","id":"x"}"""))
    }

    @Test
    fun openWithUnknownKindOrMissingIdIsIgnored() {
        assertNull(WrapBridge.parse("""{"type":"open","kind":"event"}"""))
        assertNull(WrapBridge.parse("""{"type":"open","kind":"event","id":""}"""))
        assertNull(WrapBridge.parse("""{"type":"open","kind":"event","id":5}"""))
        assertNull(WrapBridge.parse("""{"type":"open","kind":"deal","id":"d1"}"""))
        assertNull(WrapBridge.parse("""{"type":"open"}"""))
    }

    @Test
    fun filenamesAreSafeAndAlwaysPng() {
        assertEquals("mensa-2026.png", WrapBridge.safeFilename("mensa-2026.png"))
        assertEquals("mensa-2026.png", WrapBridge.safeFilename("mensa-2026.PNG"))
        assertEquals("passwd.png", WrapBridge.safeFilename("../../etc/passwd"))
        assertEquals("il-mio-anno.png", WrapBridge.safeFilename("il mio anno?.png"))
        assertEquals("foto.jpg.png", WrapBridge.safeFilename("foto.jpg"))
        assertEquals("mensa-wrap-slide.png", WrapBridge.safeFilename("...", "slide"))
        assertEquals("mensa-wrap-card.png", WrapBridge.safeFilename(null, "../"))
        assertTrue(WrapBridge.safeFilename("a".repeat(500)).length <= 84)
    }

    @Test
    fun insetsScript() {
        assertEquals(
            "window.MensaWrap&&window.MensaWrap.setInsets&&window.MensaWrap.setInsets(59,0,34.5,0);",
            WrapBridge.setInsetsScript(59.0, 0.0, 34.47, 0.0),
        )
        // Niente NaN o negativi nello script.
        assertEquals(
            "window.MensaWrap&&window.MensaWrap.setInsets&&window.MensaWrap.setInsets(0,0,0,12);",
            WrapBridge.setInsetsScript(Double.NaN, -3.0, Double.POSITIVE_INFINITY, 12.0),
        )
    }

    @Test
    fun handlerNamesMatchTheContract() {
        assertEquals("mensaWrap", WrapBridge.IOS_HANDLER)
        assertEquals("MensaWrapAndroid", WrapBridge.ANDROID_INTERFACE)
        assertTrue(WrapBridge.PAUSE_SCRIPT.contains("MensaWrap.pause()"))
        assertTrue(WrapBridge.RESUME_SCRIPT.contains("MensaWrap.resume()"))
    }
}
