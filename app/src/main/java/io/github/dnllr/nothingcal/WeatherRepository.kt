package io.github.dnllr.nothingcal

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.roundToInt

// Meteo attuale della città scelta nelle impostazioni, da Open-Meteo
// (servizio gratuito, senza account né chiave). A Open-Meteo arriva solo il nome della città.
data class Weather(val temp: Int, val code: Int, val min: Int, val max: Int)

object WeatherRepository {

    private const val PREFS = "nothingcal_weather"
    private const val CACHE_MS = 30 * 60_000L       // non richiedo il meteo più di ogni 30 minuti
    private const val MAX_AGE_MS = 6 * 3_600_000L   // senza rete mostro il dato salvato fino a 6 ore

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // Meteo da mostrare in testata, oppure null (meteo spento, città non impostata o dato troppo vecchio)
    suspend fun current(context: Context): Weather? = withContext(Dispatchers.IO) {
        if (!WidgetSettings.showWeather(context)) return@withContext null
        val city = WidgetSettings.city(context).trim()
        if (city.isEmpty()) return@withContext null

        val p = prefs(context)
        val now = System.currentTimeMillis()
        val time = p.getLong("time", 0)
        val cached = if (p.getString("for_city", null) == city && p.contains("max"))
            Weather(p.getInt("temp", 0), p.getInt("code", 0), p.getInt("min", 0), p.getInt("max", 0))
        else null
        if (cached != null && now - time < CACHE_MS) return@withContext cached

        try {
            if (p.getString("geo_city", null) != city) {
                geocode(context, city) ?: return@withContext null
            }
            val lat = p.getFloat("lat", 0f)
            val lon = p.getFloat("lon", 0f)
            val json = getJson(
                "https://api.open-meteo.com/v1/forecast?latitude=" + lat + "&longitude=" + lon +
                    "&current=temperature_2m,weather_code" +
                    "&daily=temperature_2m_min,temperature_2m_max&forecast_days=1&timezone=auto"
            )
            val cur = json.getJSONObject("current")
            val daily = json.getJSONObject("daily")
            val w = Weather(
                cur.getDouble("temperature_2m").roundToInt(),
                cur.getInt("weather_code"),
                daily.getJSONArray("temperature_2m_min").getDouble(0).roundToInt(),
                daily.getJSONArray("temperature_2m_max").getDouble(0).roundToInt()
            )
            p.edit().putString("for_city", city).putInt("temp", w.temp).putInt("code", w.code)
                .putInt("min", w.min).putInt("max", w.max)
                .putLong("time", now).apply()
            w
        } catch (e: Exception) {
            if (cached != null && now - time < MAX_AGE_MS) cached else null
        }
    }

    // Cerca la città e ne salva le coordinate. Restituisce il nome trovato (es. "Milano, Lombardia")
    // oppure null se non esiste. Lancia un'eccezione se manca la rete.
    suspend fun geocode(context: Context, city: String): String? = withContext(Dispatchers.IO) {
        val json = getJson(
            "https://geocoding-api.open-meteo.com/v1/search?count=1&language=it&name=" +
                URLEncoder.encode(city.trim(), "UTF-8")
        )
        val r = json.optJSONArray("results")?.optJSONObject(0) ?: return@withContext null
        val place = listOf(r.optString("name"), r.optString("admin1"))
            .filter { it.isNotBlank() }.joinToString(", ")
        prefs(context).edit()
            .putString("geo_city", city.trim())
            .putFloat("lat", r.getDouble("latitude").toFloat())
            .putFloat("lon", r.getDouble("longitude").toFloat())
            .remove("for_city") // nuova città: il meteo salvato non vale più
            .apply()
        place
    }

    // Simbolo (presente nel font Ndot 77) per il codice meteo WMO
    fun symbol(code: Int): String = when (code) {
        0, 1 -> "☀"                                  // sereno
        2, 3, 45, 48 -> "☁"                           // nuvoloso, nebbia
        in 71..77, 85, 86 -> "❄"                      // neve
        in 51..67, in 80..82, in 95..99 -> "☂"        // pioggia, rovesci, temporale
        else -> "☁"
    }

    private fun getJson(url: String): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            if (conn.responseCode != 200) throw RuntimeException("HTTP " + conn.responseCode)
            return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }
}
