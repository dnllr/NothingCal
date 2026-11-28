package io.github.dnllr.nothingcal

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.roundToInt

// Meteo attuale da Open-Meteo (servizio gratuito, senza account né chiave), per la posizione
// del telefono oppure per la città scelta nelle impostazioni. A Open-Meteo arrivano solo
// coordinate arrotondate (circa 1 km) o il nome della città.
data class Weather(
    val temp: Int, val code: Int, val min: Int, val max: Int,   // oggi: ora, minima, massima
    val tCode: Int, val tMin: Int, val tMax: Int                 // domani
)

object WeatherRepository {

    private const val PREFS = "nothingcal_weather"
    private const val CACHE_MS = 30 * 60_000L       // non richiedo il meteo più di ogni 30 minuti
    private const val MAX_AGE_MS = 6 * 3_600_000L   // senza rete mostro il dato salvato fino a 6 ore

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // Meteo da mostrare in testata, oppure null (meteo spento, nessuna posizione/città o dato troppo vecchio)
    suspend fun current(context: Context): Weather? = withContext(Dispatchers.IO) {
        if (!WidgetSettings.showWeather(context)) return@withContext null

        val p = prefs(context)
        val now = System.currentTimeMillis()
        val time = p.getLong("time", 0)

        // Dove: posizione del telefono (se attiva), altrimenti la città
        var coords = locationCoords(context)
        if (coords == null) {
            val city = WidgetSettings.city(context).trim()
            if (city.isEmpty()) return@withContext null
            if (p.getString("geo_city", null) != city) {
                try {
                    geocode(context, city) ?: return@withContext null
                } catch (e: Exception) {
                    return@withContext null
                }
            }
            coords = p.getFloat("lat", 0f).toDouble() to p.getFloat("lon", 0f).toDouble()
        }
        val lat = round(coords.first)
        val lon = round(coords.second)
        val key = "$lat,$lon"

        val cached = if (p.getString("for_key", null) == key && p.contains("tmax"))
            Weather(
                p.getInt("temp", 0), p.getInt("code", 0), p.getInt("min", 0), p.getInt("max", 0),
                p.getInt("tcode", 0), p.getInt("tmin", 0), p.getInt("tmax", 0)
            )
        else null
        if (cached != null && now - time < CACHE_MS) return@withContext cached

        try {
            val json = getJson(
                "https://api.open-meteo.com/v1/forecast?latitude=" + lat + "&longitude=" + lon +
                    "&current=temperature_2m,weather_code" +
                    "&daily=weather_code,temperature_2m_min,temperature_2m_max&forecast_days=2&timezone=auto"
            )
            val cur = json.getJSONObject("current")
            val daily = json.getJSONObject("daily")
            val mins = daily.getJSONArray("temperature_2m_min")
            val maxs = daily.getJSONArray("temperature_2m_max")
            val codes = daily.getJSONArray("weather_code")
            val w = Weather(
                cur.getDouble("temperature_2m").roundToInt(),
                cur.getInt("weather_code"),
                mins.getDouble(0).roundToInt(),
                maxs.getDouble(0).roundToInt(),
                codes.getInt(1),
                mins.getDouble(1).roundToInt(),
                maxs.getDouble(1).roundToInt()
            )
            p.edit().putString("for_key", key).putInt("temp", w.temp).putInt("code", w.code)
                .putInt("min", w.min).putInt("max", w.max)
                .putInt("tcode", w.tCode).putInt("tmin", w.tMin).putInt("tmax", w.tMax)
                .putLong("time", now).apply()
            w
        } catch (e: Exception) {
            if (cached != null && now - time < MAX_AGE_MS) cached else null
        }
    }

    // Coordinate arrotondate a 2 decimali (circa 1 km): bastano per il meteo
    private fun round(v: Double) = Math.round(v * 100) / 100.0

    // ---- Posizione del telefono ----

    fun hasLocationPermission(context: Context) =
        context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    // Posizione da usare: l'ultima nota al telefono, o quella salvata l'ultima volta.
    // Senza il permesso "Consenti sempre", in background Android non la dà: resta quella salvata.
    private fun locationCoords(context: Context): Pair<Double, Double>? {
        if (!WidgetSettings.useLocation(context) || !hasLocationPermission(context)) return null
        lastKnown(context)?.let { saveLocation(context, it) }
        val p = prefs(context)
        if (!p.contains("loc_lat")) return null
        return p.getFloat("loc_lat", 0f).toDouble() to p.getFloat("loc_lon", 0f).toDouble()
    }

    // Ultima posizione nota tra tutti i fornitori (rete, GPS...): se uno rifiuta, uso gli altri
    private fun lastKnown(context: Context): Location? {
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        return lm.getProviders(true).mapNotNull { provider ->
            try {
                lm.getLastKnownLocation(provider)
            } catch (e: SecurityException) {
                null
            }
        }.maxByOrNull { it.time }
    }

    // Su Android 8 e 9 non esiste "Consenti sempre": la posizione approssimativa vale già sempre
    fun hasBackgroundLocation(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun saveLocation(context: Context, loc: Location) {
        prefs(context).edit()
            .putFloat("loc_lat", loc.latitude.toFloat())
            .putFloat("loc_lon", loc.longitude.toFloat())
            .apply()
    }

    // Chiede al telefono una posizione aggiornata (con l'app aperta) e la salva
    fun refreshLocation(context: Context, onDone: () -> Unit) {
        if (!hasLocationPermission(context)) return
        val lm = context.getSystemService(LocationManager::class.java)
        try {
            lastKnown(context)?.let { saveLocation(context, it) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            ) {
                lm.getCurrentLocation(
                    LocationManager.NETWORK_PROVIDER, null, context.mainExecutor
                ) { loc ->
                    if (loc != null) saveLocation(context, loc)
                    onDone()
                }
            } else {
                onDone()
            }
        } catch (e: SecurityException) {
            // permesso tolto nel frattempo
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
