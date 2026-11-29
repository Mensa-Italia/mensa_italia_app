package it.mensa.shared.localgroup

import it.mensa.shared.model.EventExpand
import it.mensa.shared.model.EventModel
import it.mensa.shared.model.LocalOfficeAdminModel
import it.mensa.shared.model.LocalOfficeLinktreeRowModel
import it.mensa.shared.model.LocalOfficeModel
import it.mensa.shared.model.LocationModel
import it.mensa.shared.model.MemberChangeModel
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocalGroupTest {
    private val repo = LocalGroupRepository

    @Test
    fun laChiaveDelServerVinceSulNome() {
        assertEquals("Puglia", repo.officeRegionKey(LocalOfficeModel(region = "Qualcosa", regionKey = "Puglia")))
    }

    @Test
    fun senzaChiaveSiUsaLaMappaDelServer() {
        val cases = mapOf(
            "Basilicata e Puglia" to "Puglia",
            "Piemonte e Val d'Aosta" to "Piemonte",
            "Emilia Romagna" to "Emilia-Romagna",
            "Friuli Venezia Giulia" to "Friuli-Venezia Giulia",
            "Trentino Alto Adige" to "Trentino-Alto Adige",
            "Lombardia" to "Lombardia",
        )
        cases.forEach { (region, key) ->
            assertEquals(key, repo.officeRegionKey(LocalOfficeModel(region = region, regionKey = "")), region)
        }
    }

    @Test
    fun unEventoInValleDAostaEDelPiemonte() {
        val event = EventModel(expand = EventExpand(position = LocationModel(state = "Valle d'Aosta")))
        assertTrue(repo.belongsTo(event, "piemonte", "Piemonte"))
        assertFalse(repo.belongsTo(event, "lombardia", "Lombardia"))
        assertTrue(repo.belongsTo(EventModel(localOfficeId = "lombardia"), "lombardia", "Lombardia"))
    }

    @Test
    fun ilSegretarioPrimaPoiIcoSegretariPerNome() {
        val sorted = repo.sortAdmins(
            listOf(
                LocalOfficeAdminModel(name = "Zeno"),
                LocalOfficeAdminModel(name = "Mario", isTheOfficer = true),
                LocalOfficeAdminModel(name = "anna"),
            ),
        )
        assertEquals(listOf("Mario", "anna", "Zeno"), sorted.map { it.name })
    }

    @Test
    fun ilPeriodoDellaStagioneParteDalPrimoOttobre() {
        val today = LocalDate(2026, 11, 8)
        assertEquals(LocalDate(2026, 10, 1), LocalGroupPeriod.SEASON.range(today).from)
        assertEquals(LocalDate(2026, 11, 1), LocalGroupPeriod.DAYS_7.range(today).from)
        assertEquals(LocalDate(2025, 10, 1), LocalGroupPeriod.SEASON.range(LocalDate(2026, 3, 2)).from)
    }

    @Test
    fun leFixtureHannoUnMesePerMeseDaDueStagioni() {
        val rows = LocalGroupFixtures.monthly(LocalDate(2026, 12, 3))
        assertEquals(15, rows.size)
        assertEquals("2025-10", rows.first().month)
        assertEquals("2026-12", rows.last().month)
        assertEquals(listOf("2025/26", "2026/27"), rows.map { it.season }.distinct())
        assertEquals(3, LocalGroupFixtures.newMembers().size)
        val changes = LocalGroupFixtures.changes(LocalDate(2026, 10, 1), LocalDate(2026, 11, 8))
        assertEquals(12, changes.size)
        assertEquals("2026-11-08", changes.first().dayIso)
        assertEquals(3, LocalGroupFixtures.snapshot().nextEvents.size)
        assertEquals(8, LocalGroupFixtures.officeEvents().size)
    }

    @Test
    fun ilGiornoDelServerELaMezzanotteDiRoma() {
        assertEquals("2026-11-01 23:00:00.000Z", LocalGroupDates.romeMidnight(LocalDate(2026, 11, 2)))
        assertEquals("2026-07-14 22:00:00.000Z", LocalGroupDates.romeMidnight(LocalDate(2026, 7, 15)))
        assertEquals("2026-11-02", MemberChangeModel(day = "2026-11-01 23:00:00.000Z").dayIso)
        assertEquals("2026-11-02", MemberChangeModel(day = "2026-11-02 00:00:00.000Z").dayIso)
        assertEquals("2026-11-0", MemberChangeModel(day = "2026-11-0").dayIso)
    }

    @Test
    fun laRegioneDiCasaEQuellaDellaSedeOIlSuoNome() {
        assertEquals("Lombardia", repo.homeRegionOf(LocalOfficeModel(name = "Mensa Lombardia", region = " Lombardia ")))
        assertEquals("Mensa Estero", repo.homeRegionOf(LocalOfficeModel(name = "Mensa Estero", region = "  ")))
        assertEquals("", repo.homeRegionOf(LocalOfficeModel()))
    }

    @Test
    fun unaVecchiaFotografiaSiLeggeAncoraSenzaRegioneDiCasa() {
        val json = Json { ignoreUnknownKeys = true }
        val raw = json.encodeToString(LocalGroupSnapshot.serializer(), LocalGroupFixtures.snapshot())
            .replace(",\"homeRegion\":\"Lombardia\"", "")
        assertFalse(raw.contains("homeRegion"))
        assertEquals("", json.decodeFromString(LocalGroupSnapshot.serializer(), raw).homeRegion)
    }

    @Test
    fun leFixtureDelSocioInItalia() {
        LocalGroupFixtures.abroad = false
        val own = LocalGroupFixtures.snapshot()
        assertFalse(own.isOverride)
        assertEquals("Lombardia", own.homeRegion)
        val other = LocalGroupFixtures.snapshot(officeId = "fixture-lazio")
        assertTrue(other.isOverride)
        assertEquals("fixture-lazio", other.office.id)
        assertEquals("Lombardia", other.homeRegion)
        assertFalse(LocalGroupFixtures.offices().any { it.id == LocalGroupFixtures.OFFICE_ID })
        val state = LocalGroupFixtures.state()
        assertTrue(state is LocalGroupState.Ready && !state.snapshot.isOverride)
    }

    @Test
    fun leFixtureDelSocioAllEstero() {
        LocalGroupFixtures.abroad = true
        try {
            assertEquals(LocalGroupState.NoRegion, LocalGroupFixtures.state())
            assertTrue(LocalGroupFixtures.offices().any { it.id == LocalGroupFixtures.OFFICE_ID })
            assertEquals(4, LocalGroupFixtures.offices().size)
            listOf(LocalGroupFixtures.OFFICE_ID, "fixture-puglia").forEach { id ->
                val state = LocalGroupFixtures.state(officeId = id)
                assertTrue(state is LocalGroupState.Ready, id)
                assertEquals(id, state.snapshot.office.id)
                assertTrue(state.snapshot.isOverride, id)
                assertEquals("", state.snapshot.homeRegion, id)
                assertFalse(state.snapshot.isAdmin, id)
            }
            assertEquals(4, LocalGroupFixtures.allOfficeStats().size)
        } finally {
            LocalGroupFixtures.abroad = false
        }
    }

    private fun section(id: String, order: Int, active: Boolean = true, parent: String = "") =
        LocalOfficeLinktreeRowModel(id = id, kind = "section", sortOrder = order, active = active, parent = parent)

    private fun link(id: String, order: Int, parent: String = "", active: Boolean = true, url: String = "https://x/$id") =
        LocalOfficeLinktreeRowModel(id = id, kind = "link", url = url, sortOrder = order, parent = parent, active = active)

    @Test
    fun iLinkTuttiDentroLeSezioniSiVedonoComunque() {
        val rows = listOf(
            section("social", 2), section("contatti", 1),
            link("ig", 2, "social"), link("fb", 1, "social"),
            link("mail", 1, "contatti"),
        )
        val out = repo.activeLinks(rows)
        assertEquals(listOf("mail", "fb", "ig"), out.map { it.id })
        assertTrue(out.all { it.parent == "" && it.kind != "section" })
    }

    @Test
    fun iLinkDellaRadiceEDelleSezioniSiAlternanoNellOrdine() {
        val rows = listOf(
            link("sito", 3), section("social", 2), link("mail", 1),
            link("fb", 1, "social"), link("vuoto", 2, "social", url = " "), link("ig", 3, "social"),
            section("sub", 4, parent = "social"), link("tg", 1, "sub"),
            link("spento", 0, active = false),
        )
        assertEquals(listOf("mail", "fb", "ig", "tg", "sito"), repo.activeLinks(rows).map { it.id })
    }

    @Test
    fun unaSezioneSpentaNascondeISuoiLinkGliOrfaniVannoInFondo() {
        val rows = listOf(
            section("vecchia", 1, active = false), link("a", 1, "vecchia"),
            link("orfano2", 2, "sparita"), link("orfano1", 1, "sparita"),
            link("root", 5),
        )
        val out = repo.activeLinks(rows)
        assertEquals(listOf("root", "orfano1", "orfano2"), out.map { it.id })
        assertTrue(out.all { it.parent == "" })
        assertTrue(repo.activeLinks(emptyList()).isEmpty())
    }

    @Test
    fun ilNomeDelFile() {
        val office = LocalOfficeModel(name = "Mensa Lombardia", slug = "lombardia")
        assertEquals(
            "soci-nuovi-lombardia-2026-10-01_2026-11-08.xlsx",
            LocalGroupExportFile.fileName(office, ExportKind.NEW, LocalDate(2026, 10, 1), LocalDate(2026, 11, 8)),
        )
    }
}
