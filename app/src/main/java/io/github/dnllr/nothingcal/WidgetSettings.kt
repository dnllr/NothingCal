package io.github.dnllr.nothingcal

import android.content.Context

// Impostazioni del widget scelte nell'app (schermata principale).
// Valori predefiniti = quelli usati finora.
object WidgetSettings {

    private const val PREFS = "nothingcal_settings"

    const val DAYS = "days"               // quanti giorni mostrare
    const val BG = "bg"                   // opacità sfondo in % (0 = trasparente, 100 = nero pieno)
    const val DOT_SIZE = "dot_size"       // grandezza del pallino degli eventi, in sp
    const val DOT_COLOR = "dot_color"     // pallino con il colore di Google Calendar (false = bianco/rosso)
    const val SOON = "soon"               // "tra X min" quando mancano al massimo tot minuti (0 = mai)
    const val LOCATION = "location"       // seconda riga con luogo o link della riunione
    const val WEATHER = "weather"         // meteo in testata
    const val CITY = "city"               // città per il meteo
    const val USE_LOCATION = "use_location" // meteo dalla posizione del telefono (la città fa da riserva)
    const val SHOW_REFRESH = "show_refresh" // icona aggiorna in testata
    const val RELATIVE_DAYS = "relative_days" // "OGGI" e "DOMANI" al posto del giorno abbreviato
    const val WEEK_LINE = "week_line"     // riga sottile tra una settimana e l'altra
    const val SHOW_END = "show_end"       // orario di fine degli eventi (es. 20:45-22:30)

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun daysAhead(c: Context) = prefs(c).getInt(DAYS, 14)
    fun bgAlpha(c: Context) = prefs(c).getInt(BG, 60) / 100f
    fun dotSizeSp(c: Context) = prefs(c).getInt(DOT_SIZE, 25).toFloat()
    fun dotColor(c: Context) = prefs(c).getBoolean(DOT_COLOR, true)
    fun soonMinutes(c: Context) = prefs(c).getInt(SOON, 60)
    fun showLocation(c: Context) = prefs(c).getBoolean(LOCATION, true)
    fun showWeather(c: Context) = prefs(c).getBoolean(WEATHER, true)
    fun city(c: Context): String = prefs(c).getString(CITY, "").orEmpty()
    fun useLocation(c: Context) = prefs(c).getBoolean(USE_LOCATION, false)
    fun showRefresh(c: Context) = prefs(c).getBoolean(SHOW_REFRESH, true)
    fun relativeDays(c: Context) = prefs(c).getBoolean(RELATIVE_DAYS, true)
    fun weekLine(c: Context) = prefs(c).getBoolean(WEEK_LINE, false)
    fun showEnd(c: Context) = prefs(c).getBoolean(SHOW_END, false)

    fun setInt(c: Context, key: String, value: Int) = prefs(c).edit().putInt(key, value).apply()
    fun setBool(c: Context, key: String, value: Boolean) = prefs(c).edit().putBoolean(key, value).apply()
    fun setString(c: Context, key: String, value: String) = prefs(c).edit().putString(key, value).apply()
}
