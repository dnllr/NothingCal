package io.github.dnllr.nothingcal

import android.content.ContentUris
import android.content.Context
import android.provider.CalendarContract
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class CalEvent(
    val id: Long,
    val title: String,
    val begin: Long,
    val end: Long,
    val allDay: Boolean,
    val day: LocalDate,
    val color: Int? = null,  // colore dell'evento (o del suo calendario) in Google Calendar
    val calendarId: Long = 0,
    val place: String? = null  // luogo, oppure "meet" / "zoom" / "teams" se c'è un link alla riunione
)

object CalendarRepository {

    fun upcoming(context: Context, days: Int = 7): List<CalEvent> {
        val zone = ZoneId.systemDefault()
        val start = LocalDate.now().atStartOfDay(zone).toInstant().toEpochMilli()
        val end = LocalDate.now().plusDays(days.toLong()).atStartOfDay(zone).toInstant().toEpochMilli()

        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, start)
            ContentUris.appendId(it, end)
        }.build()

        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.DISPLAY_COLOR,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS
        )

        val result = mutableListOf<CalEvent>()
        val hidden = CalendarSettings.hidden(context)
        try {
            context.contentResolver.query(
                uri, projection, null, null,
                CalendarContract.Instances.BEGIN + " ASC"
            )?.use { c ->
                while (c.moveToNext()) {
                    if (c.getLong(6) in hidden) continue // calendario tolto dal widget
                    // Inviti che hai rifiutato: non li mostro
                    if (!c.isNull(9) &&
                        c.getInt(9) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED
                    ) continue
                    val allDay = c.getInt(4) == 1
                    val begin = c.getLong(2)
                    // Gli eventi tutto-il-giorno sono salvati in UTC
                    val day = if (allDay)
                        Instant.ofEpochMilli(begin).atZone(ZoneId.of("UTC")).toLocalDate()
                    else
                        Instant.ofEpochMilli(begin).atZone(zone).toLocalDate()
                    result += CalEvent(
                        id = c.getLong(0),
                        title = c.getString(1) ?: "(senza titolo)",
                        begin = begin,
                        end = c.getLong(3),
                        allDay = allDay,
                        day = day,
                        color = if (c.isNull(5)) null else c.getInt(5),
                        calendarId = c.getLong(6),
                        place = place(c.getString(7), c.getString(8))
                    )
                }
            }
        } catch (e: SecurityException) {
            // permesso non concesso: lista vuota
        }
        return result
    }

    // Cosa mostrare sotto il titolo: l'indirizzo se c'è, altrimenti il tipo di riunione online
    private fun place(location: String?, description: String?): String? {
        val loc = location?.trim().orEmpty()
        if (loc.isNotEmpty() && !loc.startsWith("http")) return loc
        return meeting(loc) ?: meeting(description.orEmpty())
    }

    private fun meeting(text: String): String? = when {
        text.contains("meet.google.com") -> "meet"
        text.contains("zoom.us") -> "zoom"
        text.contains("teams.microsoft.com") || text.contains("teams.live.com") -> "teams"
        text.startsWith("http") -> "link"
        else -> null
    }
}

// Quali calendari NON mostrare nel widget (scelti nell'app)
object CalendarSettings {
    private const val PREFS = "nothingcal_calendars"
    private const val KEY_HIDDEN = "hidden"

    fun hidden(context: Context): Set<Long> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_HIDDEN, emptySet()).orEmpty()
            .mapNotNull { it.toLongOrNull() }.toSet()

    fun setShown(context: Context, calendarId: Long, shown: Boolean) {
        val set = hidden(context).toMutableSet()
        if (shown) set -= calendarId else set += calendarId
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putStringSet(KEY_HIDDEN, set.map { it.toString() }.toSet())
            .apply()
    }
}
