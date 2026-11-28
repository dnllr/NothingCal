package io.github.dnllr.nothingcal

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.CalendarContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.state.PreferencesGlanceStateDefinition
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

// ---- Impostazioni fisse: cambia questi valori per regolare il widget ----
// (giorni, trasparenza, pallino, "tra X min", luogo e meteo si scelgono nell'app)
private const val TEXT_SIZE_SP = 11f      // testo degli eventi
private const val PLACE_SIZE_SP = 9f      // seconda riga grigia con luogo o link della riunione
private const val COMPACT_TEXT_SIZE_SP = 13f // testo nel widget piccolo (solo oggi)
private const val COMPACT_WIDTH_DP = 200f // sotto questa larghezza il widget mostra solo oggi
private const val HEADER_SIZE_SP = 12f    // mese e meteo in testata
private const val ICON_SIZE_DP = 14f      // lato delle icone aggiorna e + in testata
private const val ICON_GAP_DP = 6f        // spazio tra l'icona aggiorna e il +
private const val MAX_LINES = 2           // righe massime per titolo evento
private const val ALL_DAY_LABEL = ""      // testo prima degli eventi di tutto il giorno (es. "24H")
private const val EMPTY_TEXT = "NULLA DA FARE"
private const val NOW_LABEL = "ORA"       // al posto dell'orario per l'evento in corso
private const val SOON_FORMAT = "tra %d min" // testo a destra del prossimo evento (%d = minuti)
private const val DAY_GAP_DP = 4f         // spazio tra il giorno e il simbolo
private const val TASK_MARK = "▸"        // segno prima di ogni task di Google Tasks (deve esistere nel font Ndot 77)
private const val EVENT_MARK = "•"       // pallino prima di ogni evento, colorato come in Google Calendar

// Icone della testata, disegnate punto per punto su una griglia 7x7 (X = punto)
private val REFRESH_ICON = listOf(
    "..XXX.X",
    ".X...XX",
    "X...XXX",
    "X......",
    "X.....X",
    ".X...X.",
    "..XXX..",
)
private val PLUS_ICON = listOf(
    "...X...",
    "...X...",
    "...X...",
    "XXXXXXX",
    "...X...",
    "...X...",
    "...X...",
)

private const val GOOGLE_CALENDAR_PACKAGE = "com.google.android.calendar"
private const val GOOGLE_TASKS_PACKAGE = "com.google.android.apps.tasks"

private const val WHITE =0xFFFFFFFF.toInt()
private const val RED = 0xFFFF2D2D.toInt()
private const val YELLOW = 0xFFFFD400.toInt() // colore del segno dei task
private const val GREY = 0xFF808080.toInt()   // eventi di oggi già finiti, task completati, luogo
private const val SOON_COLOR = YELLOW          // colore di "tra X min"
private const val WEATHER_COLOR = YELLOW       // colore del meteo in testata
private val LINE_COLOR = Color(0xFF666666) // linea grigia sotto la testata

private val DUE_FORMAT = DateTimeFormatter.ofPattern("dd/MM") // data originale dei task scaduti

// Cambia a ogni aggiornamento richiesto: fa rileggere i dati anche se il widget è già attivo
private val REFRESH_KEY = longPreferencesKey("refresh")

// Ogni riga ha colonne: giorno | simbolo | orario | titolo.
// Il simbolo ha una colonna fissa e centrata, così pallini e triangolini sono allineati;
// senza orario (task, eventi di tutto il giorno) il titolo parte dove partirebbe l'orario.
private data class WidgetRow(
    val day: LocalDate,
    val dayLabel: String?,
    val dayColor: Int,    // colore del giorno abbreviato (rosso per oggi, bianco gli altri)
    val textColor: Int,   // colore di orario e titolo (grigio se finito o completato)
    val mark: String?,    // pallino evento / segno task (null = riga senza simbolo, es. NULLA DA FARE)
    val markColor: Int,   // colore del simbolo
    val markSizeSp: Float, // grandezza del simbolo
    val time: String,     // orario (vuoto per task ed eventi di tutto il giorno)
    val text: String,
    val strike: Boolean,  // testo barrato (task completati)
    val intent: Intent?,
    val badge: String? = null, // testo allineato a destra (es. "tra 25 min")
    val place: String? = null  // seconda riga grigia (luogo o link della riunione)
)

// Dati letti dal calendario del telefono, da Google Tasks e dal meteo
private class WidgetData(val events: List<CalEvent>, val tasks: List<GTask>, val weather: Weather?)

// Un evento in un certo giorno; part/parts servono per gli eventi su più giorni (es. 2/5)
private class DayEvent(val e: CalEvent, val part: Int, val parts: Int)

class CalendarWidget : GlanceAppWidget() {

    // Il widget conosce la sua larghezza e si ridisegna quando lo ridimensioni
    override val sizeMode = SizeMode.Exact

    override val stateDefinition = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val initial = load(context)
        provideContent {
            // Se arriva un aggiornamento mentre il widget è attivo, rilegge eventi e task
            val tick = currentState(REFRESH_KEY) ?: 0L
            var data by remember { mutableStateOf(initial) }
            var firstRun by remember { mutableStateOf(true) }
            LaunchedEffect(tick) {
                if (firstRun) firstRun = false else data = load(context)
            }
            Content(data)
        }
    }

    companion object {
        private suspend fun load(context: Context): WidgetData {
            val days = WidgetSettings.daysAhead(context)
            val events = CalendarRepository.upcoming(context, days)
            val tasks = TasksRepository.upcoming(context, days)
            val weather = WeatherRepository.current(context)
            // Prossimo aggiornamento all'inizio/fine degli eventi (per "ORA", "tra X min" e i grigi)
            RefreshWorker.scheduleForEvents(context, events, WidgetSettings.soonMinutes(context))
            return WidgetData(events, tasks, weather)
        }

        // Aggiorna tutti i widget rileggendo calendario e task.
        // freshTasks = scarica subito i task da Google (altrimenti può riusare quelli di pochi minuti fa)
        suspend fun refreshAll(context: Context, freshTasks: Boolean = false) {
            if (freshTasks) TasksRepository.requestFresh(context)
            GlanceAppWidgetManager(context).getGlanceIds(CalendarWidget::class.java)
                .forEach { refresh(context, it) }
        }

        suspend fun refresh(context: Context, id: GlanceId, freshTasks: Boolean = false) {
            if (freshTasks) TasksRepository.requestFresh(context)
            updateAppWidgetState(context, id) { it[REFRESH_KEY] = System.currentTimeMillis() }
            CalendarWidget().update(context, id)
        }
    }

    @Composable
    private fun Content(data: WidgetData) {
        val context = LocalContext.current
        val density = context.resources.displayMetrics.density
        val widthDp = LocalSize.current.width.value
        val today = LocalDate.now()
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()

        // Impostazioni scelte nell'app
        val daysAhead = WidgetSettings.daysAhead(context)
        val bgAlpha = WidgetSettings.bgAlpha(context)
        val dotColors = WidgetSettings.dotColor(context)
        val soonMinutes = WidgetSettings.soonMinutes(context)
        val showPlace = WidgetSettings.showLocation(context)
        val showRefresh = WidgetSettings.showRefresh(context)

        // Widget stretto (es. 2x2): solo oggi, senza colonna del giorno, testo più grande
        val compact = widthDp < COMPACT_WIDTH_DP
        val textSp = if (compact) COMPACT_TEXT_SIZE_SP else TEXT_SIZE_SP
        val markSp = WidgetSettings.dotSizeSp(context) * textSp / TEXT_SIZE_SP
        val placeSp = PLACE_SIZE_SP * textSp / TEXT_SIZE_SP
        val lastShown = if (compact) today else today.plusDays((daysAhead - 1).toLong())

        // Larghezze delle colonne
        val padDp = 8f
        val gapDp = if (compact) 0f else DAY_GAP_DP
        val leftPx = if (compact) 0 else DotText.measure(context, "MER 88", textSp)
        val leftDp = leftPx / density
        val rightPx = ((widthDp - 2 * padDp - leftDp - gapDp - 1f) * density)
            .toInt().coerceAtLeast(60)
        // Dentro la colonna destra: simbolo (colonna fissa), orario, poi il titolo
        // Colonna del simbolo larga quanto il simbolo disegnato più largo (senza bordi vuoti)
        val glyphPx = maxOf(
            DotText.inkWidth(context, EVENT_MARK, markSp),
            DotText.inkWidth(context, TASK_MARK, textSp)
        )
        val markPx = glyphPx + DotText.measure(context, " ", textSp)
        val timePx = DotText.measure(context, "00:00 ", textSp)
        val afterMarkPx = (rightPx - markPx).coerceAtLeast(40)
        val titlePx = (afterMarkPx - timePx).coerceAtLeast(40)

        // Eventi giorno per giorno. Un evento su più giorni compare in ognuno (es. "2/5").
        // Gli eventi "tutto il giorno" hanno la fine in UTC ed esclusiva.
        val eventsByDay = sortedMapOf<LocalDate, MutableList<DayEvent>>()
        for (e in data.events) {
            val endDay = if (e.allDay)
                Instant.ofEpochMilli(e.end).atZone(ZoneOffset.UTC).toLocalDate().minusDays(1)
            else
                Instant.ofEpochMilli(maxOf(e.end - 1, e.begin)).atZone(zone).toLocalDate()
            val lastDay = if (endDay.isBefore(e.day)) e.day else endDay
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
        val tasksByDay = data.tasks
            .filter { !it.due.isAfter(lastShown) }
            .groupBy { if (it.due.isBefore(today)) today else it.due }

        // Il prossimo evento che inizia entro soonMinutes: a destra compare "tra X min"
        val soon = if (soonMinutes <= 0) null else data.events
            .filter { !it.allDay && it.begin > now && it.begin - now <= soonMinutes * 60_000L }
            .minByOrNull { it.begin }

        // Giorni da mostrare: quelli con eventi o task, più sempre oggi
        val days = (eventsByDay.keys + tasksByDay.keys + today)
            .filter { !it.isAfter(lastShown) }
            .toSortedSet()

        val rows = mutableListOf<WidgetRow>()
        for (day in days) {
            val color = if (day == today) RED else WHITE
            val dayLabel = dayLabel(day)
            val dayEvents = eventsByDay[day].orEmpty()
            val dayTasks = tasksByDay[day].orEmpty().sortedBy { it.done }

            if (dayEvents.isEmpty() && dayTasks.isEmpty()) {
                rows += WidgetRow(day, dayLabel, color, color, null, color, textSp, "", EMPTY_TEXT, false, null)
                continue
            }

            // Il giorno abbreviato va solo sulla prima riga del giorno
            var labelDone = false
            fun label(): String? = if (labelDone) null else { labelDone = true; dayLabel }

            for (de in dayEvents) {
                val e = de.e
                val ongoing = !e.allDay && e.begin <= now && now < e.end
                val finished = !e.allDay && e.end <= now
                val time = when {
                    ongoing && day == today -> NOW_LABEL
                    e.allDay || de.part > 1 -> ALL_DAY_LABEL
                    else -> Instant.ofEpochMilli(e.begin).atZone(zone)
                        .format(DateTimeFormatter.ofPattern("HH:mm"))
                }
                var title = e.title
                if (de.parts > 1) title += " (" + de.part + "/" + de.parts + ")"
                val badge = if (e == soon && de.part == 1) {
                    val minutes = ((e.begin - now + 59_999) / 60_000).coerceAtLeast(1)
                    String.format(Locale.ITALIAN, SOON_FORMAT, minutes)
                } else null
                val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, e.id)
                val intent = Intent(Intent.ACTION_VIEW).setData(uri)
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, e.begin)
                    .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, e.end)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // Pallino con il colore dell'evento in Google Calendar (reso opaco), oppure
                // dello stesso colore del testo se il colore è spento nelle impostazioni; grigio se finito
                val dotColor = when {
                    finished -> GREY
                    dotColors -> (e.color ?: color) or 0xFF000000.toInt()
                    else -> color
                }
                rows += WidgetRow(
                    day, label(), color, if (finished) GREY else color,
                    EVENT_MARK, dotColor, markSp, time, title, false, intent, badge,
                    if (showPlace && de.part == 1) e.place else null
                )
            }
            // Dopo gli eventi, i task del giorno: un tocco apre il task in Google Tasks
            // (se manca il link, Google Calendar su quel giorno). I completati sono grigi e barrati,
            // gli scaduti hanno la data originale tra parentesi.
            for (t in dayTasks) {
                val title = if (t.due.isBefore(today)) t.title + " (" + t.due.format(DUE_FORMAT) + ")"
                else t.title
                rows += WidgetRow(
                    day, label(), color, if (t.done) GREY else color,
                    TASK_MARK, if (t.done) GREY else YELLOW, textSp, "", title, t.done,
                    t.link?.let { openTaskIntent(context, it) } ?: openDayIntent(context, day, zone)
                )
            }
        }

        // Testata: mese a sinistra (un tocco apre il calendario); meteo, aggiorna e + a destra.
        // Nel widget piccolo al posto del mese c'è il giorno di oggi, in rosso, e niente meteo.
        val headerLabel = if (compact)
            dayLabel(today) + " " + today.month.getDisplayName(TextStyle.SHORT, Locale.ITALIAN).uppercase()
        else
            today.month.getDisplayName(TextStyle.FULL, Locale.ITALIAN).uppercase() + " " + today.year
        val headerBitmap = DotText.render(
            context, headerLabel, HEADER_SIZE_SP, if (compact) RED else WHITE,
            DotText.measure(context, headerLabel, HEADER_SIZE_SP)
        )
        // Meteo: simbolo, temperatura attuale, minima/massima di oggi (es. "☁ 7° 3/11")
        val weatherBitmap = data.weather?.takeIf { !compact }?.let {
            val text = WeatherRepository.symbol(it.code) + " " + it.temp + "° " + it.min + "/" + it.max
            DotText.render(context, text, HEADER_SIZE_SP, WEATHER_COLOR, DotText.measure(context, text, HEADER_SIZE_SP))
        }
        val plusBitmap = DotText.renderGrid(context, PLUS_ICON, ICON_SIZE_DP, WHITE)
        val refreshBitmap = DotText.renderGrid(context, REFRESH_ICON, ICON_SIZE_DP, WHITE)
        val addIntent = Intent(Intent.ACTION_INSERT)
            .setData(CalendarContract.Events.CONTENT_URI)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        val openUri = CalendarContract.CONTENT_URI.buildUpon()
            .appendPath("time")
            .also { ContentUris.appendId(it, System.currentTimeMillis()) }
            .build()
        val openIntent = Intent(Intent.ACTION_VIEW).setData(openUri)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = bgAlpha))
                .padding(start = padDp.dp, end = padDp.dp, top = 2.dp, bottom = padDp.dp)
        ) {
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = GlanceModifier
                        .clickable(actionStartActivity(openIntent))
                        .padding(end = 12.dp)
                ) {
                    Bmp(headerBitmap)
                }
                Spacer(modifier = GlanceModifier.defaultWeight())
                // Meteo a destra, accanto ai tasti
                if (weatherBitmap != null) Bmp(weatherBitmap)
                // Tasto aggiorna: ricarica subito eventi e task (si può nascondere nelle impostazioni)
                if (showRefresh) {
                    Box(
                        modifier = GlanceModifier
                            .clickable(actionRunCallback<RefreshAction>())
                            .padding(start = 8.dp, end = (ICON_GAP_DP / 2).dp)
                    ) {
                        Bmp(refreshBitmap)
                    }
                }
                Box(
                    modifier = GlanceModifier
                        .clickable(actionStartActivity(addIntent))
                        .padding(start = (if (showRefresh) ICON_GAP_DP / 2 else 8f).dp, end = 8.dp)
                ) {
                    Bmp(plusBitmap)
                }
            }

            // Linea grigia sottile tra testata e corpo
            Spacer(modifier = GlanceModifier.height(1.dp))
            Box(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(LINE_COLOR)
            ) {}
            Spacer(modifier = GlanceModifier.height(1.dp))

            LazyColumn(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
                items(rows) { r ->
                    val base = GlanceModifier.fillMaxWidth().padding(vertical = 1.dp)
                    val mod = if (r.intent != null)
                        base.clickable(actionStartActivity(r.intent))
                    else base

                    Row(modifier = mod, verticalAlignment = Alignment.Top) {
                        if (!compact) {
                            if (r.dayLabel != null) {
                                // Tocco sul giorno: apre Google Calendar su quel giorno
                                Box(
                                    modifier = GlanceModifier.clickable(
                                        actionStartActivity(openDayIntent(context, r.day, zone))
                                    )
                                ) {
                                    Bmp(DotText.render(context, r.dayLabel, textSp, r.dayColor, leftPx))
                                }
                            } else {
                                Spacer(modifier = GlanceModifier.width(leftDp.dp))
                            }
                            Spacer(modifier = GlanceModifier.width(gapDp.dp))
                        }
                        // Eventuale "tra X min" a destra: il titolo si stringe per lasciargli spazio
                        val badgeBmp = r.badge?.let {
                            DotText.render(context, it, textSp, SOON_COLOR, DotText.measure(context, it, textSp))
                        }
                        val badgePx = badgeBmp?.let { it.width + (6 * density).toInt() } ?: 0
                        if (r.mark == null) {
                            Bmp(DotText.render(context, r.text, textSp, r.textColor, rightPx, MAX_LINES, fit = true))
                        } else {
                            Bmp(DotText.renderMark(
                                context, r.mark, textSp, r.markSizeSp, r.markColor, glyphPx, markPx
                            ))
                            if (r.time.isNotBlank()) {
                                Bmp(DotText.render(context, r.time, textSp, r.textColor, timePx))
                            }
                            val textPx = (if (r.time.isBlank()) afterMarkPx else titlePx) - badgePx
                            // Titolo e, sotto, l'eventuale luogo o link della riunione in grigio
                            Column {
                                Bmp(DotText.render(
                                    context, r.text, textSp, r.textColor, textPx.coerceAtLeast(40), MAX_LINES,
                                    fit = true, strike = r.strike
                                ))
                                if (r.place != null) {
                                    Bmp(DotText.render(
                                        context, r.place, placeSp, GREY, textPx.coerceAtLeast(40), 1, fit = true
                                    ))
                                }
                            }
                        }
                        if (badgeBmp != null) {
                            Spacer(modifier = GlanceModifier.defaultWeight())
                            Bmp(badgeBmp)
                        }
                    }
                }
            }
        }
    }

    // Giorno abbreviato, es. "MER 26"
    private fun dayLabel(day: LocalDate): String =
        day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ITALIAN).uppercase() + " " + day.dayOfMonth

    // Apre Google Calendar (o, se manca, l'app calendario predefinita) sul giorno indicato.
    // Google non permette di aprire direttamente un singolo task da un'altra app.
    private fun openDayIntent(context: Context, day: LocalDate, zone: ZoneId): Intent {
        val millis = day.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
        val uri = CalendarContract.CONTENT_URI.buildUpon()
            .appendPath("time")
            .also { ContentUris.appendId(it, millis) }
            .build()
        val intent = Intent(Intent.ACTION_VIEW).setData(uri)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .setPackage(GOOGLE_CALENDAR_PACKAGE)
        if (intent.resolveActivity(context.packageManager) == null) intent.setPackage(null)
        return intent
    }

    // Apre il singolo task: nell'app Google Tasks se c'è e accetta il link, altrimenti nel browser
    private fun openTaskIntent(context: Context, link: String): Intent {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .setPackage(GOOGLE_TASKS_PACKAGE)
        if (intent.resolveActivity(context.packageManager) == null) intent.setPackage(null)
        return intent
    }

    // Mostra una bitmap alla sua dimensione reale, senza ingrandirla
    @Composable
    private fun Bmp(bitmap: Bitmap) {
        val d = LocalContext.current.resources.displayMetrics.density
        Image(
            provider = ImageProvider(bitmap),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = GlanceModifier
                .width((bitmap.width / d).dp)
                .height((bitmap.height / d).dp)
        )
    }
}

// Tocco sul tasto aggiorna: ridisegna il widget rileggendo eventi e task
class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        CalendarWidget.refresh(context, glanceId, freshTasks = true)
    }
}
