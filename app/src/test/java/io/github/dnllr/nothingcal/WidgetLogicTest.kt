package io.github.dnllr.nothingcal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

// Test della logica delle date del widget: eventi su più giorni, finiti, in corso,
// "tra X min", task scaduti, OGGI/DOMANI e cambio di settimana.
// Si lanciano con:  .\gradlew.bat testDebugUnitTest
class WidgetLogicTest {

    private val zone = ZoneId.of("Europe/Rome")
    private val today = LocalDate.of(2026, 11, 28)                       // sabato
    private val now = at(today, 12, 0)                                    // mezzogiorno
    private val lastShown = today.plusDays(13)                            // 14 giorni

    private fun at(day: LocalDate, h: Int, m: Int) =
        LocalDateTime.of(day, java.time.LocalTime.of(h, m)).atZone(zone).toInstant().toEpochMilli()

    // Evento con orario
    private fun timed(title: String, day: LocalDate, h: Int, m: Int, endDay: LocalDate, eh: Int, em: Int) =
        CalEvent(1, title, at(day, h, m), at(endDay, eh, em), false, day)

    // Evento "tutto il giorno": inizio e fine (esclusiva) a mezzanotte UTC
    private fun allDay(title: String, first: LocalDate, days: Long): CalEvent {
        val begin = first.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val end = first.plusDays(days).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        return CalEvent(2, title, begin, end, true, first)
    }

    private fun plan(
        events: List<CalEvent> = emptyList(),
        tasks: List<GTask> = emptyList(),
        soon: Int = 60,
        showEnd: Boolean = false
    ) = WidgetLogic.plan(events, tasks, today, now, zone, lastShown, soon, showEnd)

    @Test
    fun oggiCompareSempreAncheSenzaNiente() {
        val p = plan()
        assertEquals(1, p.size)
        assertEquals(today, p[0].day)
        assertTrue(p[0].isEmpty)
    }

    @Test
    fun eventoFinitoIeriNonCompare() {
        val ieri = today.minusDays(1)
        val p = plan(events = listOf(timed("Cena", ieri, 20, 0, ieri, 22, 0)))
        assertTrue(p[0].isEmpty)
    }

    @Test
    fun eventoTuttoIlGiornoDiUnGiornoNonSiRipete() {
        val p = plan(events = listOf(allDay("Compleanno", today, 1)))
        assertEquals(1, p.size)
        assertEquals("Compleanno", p[0].events.single().title)
        assertEquals(ALL_DAY_LABEL, p[0].events.single().time)
    }

    @Test
    fun eventoSuPiuGiorniCompareInOgniGiornoConParte() {
        // vacanza di 3 giorni iniziata ieri: oggi è 2/3, domani 3/3, dopodomani niente
        val p = plan(events = listOf(allDay("Vacanza", today.minusDays(1), 3)))
        assertEquals(listOf(today, today.plusDays(1)), p.map { it.day })
        assertEquals("Vacanza (2/3)", p[0].events.single().title)
        assertEquals("Vacanza (3/3)", p[1].events.single().title)
    }

    @Test
    fun eventoCheSuperaLaMezzanotteCompareNeiDueGiorni() {
        val domani = today.plusDays(1)
        val p = plan(events = listOf(timed("Festa", today, 23, 0, domani, 2, 0)))
        assertEquals("Festa (1/2)", p[0].events.single().title)
        assertEquals("23:00", p[0].events.single().time)
        assertEquals("Festa (2/2)", p[1].events.single().title)
        assertEquals(ALL_DAY_LABEL, p[1].events.single().time) // il secondo giorno senza orario
    }

    @Test
    fun eventoFinitoOggiEGrigioEInCorsoMostraOra() {
        val finito = timed("Riunione", today, 9, 0, today, 10, 0)
        val inCorso = timed("Pranzo", today, 11, 30, today, 13, 0)
        val p = plan(events = listOf(finito, inCorso))
        val evs = p[0].events
        assertTrue(evs[0].finished)
        assertEquals("09:00", evs[0].time)
        assertFalse(evs[1].finished)
        assertEquals(NOW_LABEL, evs[1].time)
    }

    @Test
    fun orarioDiFineSeAttivo() {
        val p = plan(events = listOf(timed("Partita", today, 20, 45, today, 22, 30)), showEnd = true)
        assertEquals("20:45-22:30", p[0].events.single().time)
    }

    @Test
    fun traXMinSoloPerIlProssimoEventoEntroLaSoglia() {
        val tra25 = timed("Chiamata", today, 12, 25, today, 12, 55)
        val tra50 = timed("Dentista", today, 12, 50, today, 13, 30)
        val tra90 = timed("Palestra", today, 13, 30, today, 14, 30)
        val evs = plan(events = listOf(tra25, tra50, tra90))[0].events
        assertEquals(25L, evs[0].soonMinutes)
        assertNull(evs[1].soonMinutes)
        assertNull(evs[2].soonMinutes)
    }

    @Test
    fun traXMinSpentoConSogliaZero() {
        val evs = plan(events = listOf(timed("Chiamata", today, 12, 25, today, 12, 55)), soon = 0)[0].events
        assertNull(evs[0].soonMinutes)
    }

    @Test
    fun taskScadutoVaSuOggiConLaData() {
        val scaduto = GTask("Bolletta", LocalDate.of(2026, 11, 22), "Le mie attività")
        val p = plan(tasks = listOf(scaduto))
        assertEquals("Bolletta (22/11)", p[0].tasks.single().title)
    }

    @Test
    fun taskOltreIGiorniMostratiNonCompare() {
        val lontano = GTask("Rinnovo", lastShown.plusDays(1), "Le mie attività")
        assertTrue(plan(tasks = listOf(lontano)).all { it.tasks.isEmpty() })
    }

    @Test
    fun taskCompletatiDopoQuelliDaFare() {
        val fatto = GTask("Spesa", today, "L", done = true)
        val daFare = GTask("Posta", today, "L")
        val titles = plan(tasks = listOf(fatto, daFare))[0].tasks.map { it.title }
        assertEquals(listOf("Posta", "Spesa"), titles)
    }

    @Test
    fun giornoSenzaEventiNeTaskNonCompare() {
        val p = plan(tasks = listOf(GTask("Posta", today.plusDays(3), "L")))
        assertEquals(listOf(today, today.plusDays(3)), p.map { it.day })
    }

    @Test
    fun etichetteOggiDomani() {
        assertEquals("OGGI", WidgetLogic.dayLabel(today, today, true))
        assertEquals("DOMANI", WidgetLogic.dayLabel(today.plusDays(1), today, true))
        assertEquals("LUN 30", WidgetLogic.dayLabel(today.plusDays(2), today, true))
        assertEquals("SAB 28", WidgetLogic.dayLabel(today, today, false))
    }

    @Test
    fun nuovaSettimanaDaDomenicaALunedi() {
        val domenica = LocalDate.of(2026, 11, 29)
        val lunedi = LocalDate.of(2026, 11, 30)
        assertTrue(WidgetLogic.newWeek(domenica, lunedi))
        assertFalse(WidgetLogic.newWeek(today, domenica))       // sabato -> domenica
        assertFalse(WidgetLogic.newWeek(null, today))
        assertTrue(WidgetLogic.newWeek(today, today.plusDays(9))) // salto di più di una settimana
    }
}
