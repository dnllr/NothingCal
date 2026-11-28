package io.github.dnllr.nothingcal

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.time.temporal.IsoFields
import java.util.Locale

// Logica del widget senza Android: quali giorni mostrare e cosa c'è in ognuno.
// È separata dal disegno così si può verificare con i test (WidgetLogicTest).

const val NOW_LABEL = "ORA"        // al posto dell'orario per l'evento in corso
const val ALL_DAY_LABEL = ""       // testo al posto dell'orario per gli eventi di tutto il giorno (es. "24H")

private val TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm")
private val DUE_FORMAT = DateTimeFormatter.ofPattern("dd/MM") // data originale dei task scaduti

// Un evento in un certo giorno; part/parts servono per gli eventi su più giorni (es. 2/5)
data class DayEvent(val e: CalEvent, val part: Int, val parts: Int)

data class EventInfo(
    val de: DayEvent,
    val time: String,          // "20:45", "20:45-22:30", "ORA", oppure vuoto
    val title: String,         // titolo, con "(2/5)" per gli eventi su più giorni
    val finished: Boolean,     // già finito (oggi): va in grigio
    val soonMinutes: Long?     // minuti all'inizio, se è il prossimo evento entro la soglia
)

data class TaskInfo(val task: GTask, val title: String) // titolo con la data se è scaduto

data class DayPlan(val day: LocalDate, val events: List<EventInfo>, val tasks: List<TaskInfo>) {
    val isEmpty get() = events.isEmpty() && tasks.isEmpty()
}

object WidgetLogic {

    // Giorni da mostrare (oggi sempre, gli altri solo se hanno eventi o task), fino a lastShown
    fun plan(
        events: List<CalEvent>,
        tasks: List<GTask>,
        today: LocalDate,
        now: Long,
        zone: ZoneId,
        lastShown: LocalDate,
        soonMinutes: Int,
        showEnd: Boolean
    ): List<DayPlan> {
        // Eventi giorno per giorno. Un evento su più giorni compare in ognuno (es. "2/5").
        // Gli eventi "tutto il giorno" hanno la fine in UTC ed esclusiva.
        val eventsByDay = sortedMapOf<LocalDate, MutableList<DayEvent>>()
        for (e in events) {
            val lastDay = lastDay(e, zone)
            if (lastDay.isBefore(today)) continue // già finito (es. un compleanno di ieri)
            val parts = (ChronoUnit.DAYS.between(e.day, lastDay) + 1).toInt()
            var d = if (e.day.isBefore(today)) today else e.day
            while (!d.isAfter(lastDay) && !d.isAfter(lastShown)) {
                val part = (ChronoUnit.DAYS.between(e.day, d) + 1).toInt()
                eventsByDay.getOrPut(d) { mutableListOf() } += DayEvent(e, part, parts)
                d = d.plusDays(1)
            }
        }

        // Task per giorno di scadenza: gli scaduti vanno su oggi; prima da fare, poi completati
        val tasksByDay = tasks
            .filter { !it.due.isAfter(lastShown) }
            .groupBy { if (it.due.isBefore(today)) today else it.due }

        // Il prossimo evento con orario che inizia entro soonMinutes
        val soon = if (soonMinutes <= 0) null else events
            .filter { !it.allDay && it.begin > now && it.begin - now <= soonMinutes * 60_000L }
            .minByOrNull { it.begin }

        val days = (eventsByDay.keys + tasksByDay.keys + today)
            .filter { !it.isAfter(lastShown) }
            .toSortedSet()

        return days.map { day ->
            val evs = eventsByDay[day].orEmpty().map { de ->
                val e = de.e
                val ongoing = !e.allDay && e.begin <= now && now < e.end
                val endTime = if (showEnd && !e.allDay && de.parts == 1)
                    "-" + Instant.ofEpochMilli(e.end).atZone(zone).format(TIME_FORMAT) else ""
                val time = when {
                    ongoing && day == today -> NOW_LABEL + endTime
                    e.allDay || de.part > 1 -> ALL_DAY_LABEL
                    else -> Instant.ofEpochMilli(e.begin).atZone(zone).format(TIME_FORMAT) + endTime
                }
                var title = e.title
                if (de.parts > 1) title += " (" + de.part + "/" + de.parts + ")"
                val minutes = if (e == soon && de.part == 1)
                    ((e.begin - now + 59_999) / 60_000).coerceAtLeast(1) else null
                EventInfo(de, time, title, !e.allDay && e.end <= now, minutes)
            }
            val tks = tasksByDay[day].orEmpty().sortedBy { it.done }.map { t ->
                val title = if (t.due.isBefore(today)) t.title + " (" + t.due.format(DUE_FORMAT) + ")"
                else t.title
                TaskInfo(t, title)
            }
            DayPlan(day, evs, tks)
        }
    }

    // Ultimo giorno in cui l'evento è in corso
    fun lastDay(e: CalEvent, zone: ZoneId): LocalDate {
        val endDay = if (e.allDay)
            Instant.ofEpochMilli(e.end).atZone(ZoneOffset.UTC).toLocalDate().minusDays(1)
        else
            Instant.ofEpochMilli(maxOf(e.end - 1, e.begin)).atZone(zone).toLocalDate()
        return if (endDay.isBefore(e.day)) e.day else endDay
    }

    // Giorno abbreviato ("MER 26"), oppure "OGGI" / "DOMANI" se relative è attivo
    fun dayLabel(day: LocalDate, today: LocalDate, relative: Boolean): String = when {
        relative && day == today -> "OGGI"
        relative && day == today.plusDays(1) -> "DOMANI"
        else -> day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ITALIAN).uppercase() + " " + day.dayOfMonth
    }

    // true se tra prev e day inizia una nuova settimana (da lunedì)
    fun newWeek(prev: LocalDate?, day: LocalDate): Boolean =
        prev != null && (prev.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) != day.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) ||
            ChronoUnit.DAYS.between(prev, day) >= 7)
}
