package io.github.dnllr.nothingcal

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

// link = indirizzo diretto del task su Google Tasks (può mancare)
data class GTask(
    val title: String,
    val due: LocalDate,
    val listTitle: String,
    val link: String? = null,
    val done: Boolean = false,  // completato oggi: nel widget appare barrato
    val id: String? = null,     // identificativi su Google, per spuntarlo dal widget
    val listId: String? = null
)

object TasksRepository {

    // Lettura e modifica: la modifica serve per spuntare i task dal widget.
    // Chi era collegato con il vecchio permesso di sola lettura deve ricollegarsi.
    private const val SCOPE = "https://www.googleapis.com/auth/tasks"
    private const val PREFS = "nothingcal_tasks"
    private const val KEY_ACCOUNT = "account"
    private const val KEY_CACHE = "cache"
    private const val KEY_DISCONNECTED = "disconnected"
    private const val KEY_SYNC = "last_sync"   // esito dell'ultimo aggiornamento, mostrato nell'app
    private const val KEY_SYNC_TIME = "last_sync_time" // quando ho scaricato i task l'ultima volta
    private const val KEY_SYNC_DAYS = "last_sync_days" // per quanti giorni li ho scaricati
    private const val KEY_FRESH = "fresh"      // prossima lettura: scarica subito, senza usare il ricordo
    private const val MEMORY_MS = 5 * 60_000L  // riuso i task scaricati da meno di 5 minuti

    // Al prossimo aggiornamento scarica i task anche se li ho appena scaricati
    // (tasto aggiorna, app aperta, impostazioni cambiate)
    fun requestFresh(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_FRESH, true).apply()
    }

    // ---- Account e autorizzazione ----

    fun savedAccount(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ACCOUNT, null)

    // Chiamata dopo il consenso: ricorda l'account (se Google lo comunica) e riattiva i task
    fun saveAccount(context: Context, email: String?) {
        val edit = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_DISCONNECTED, false)
        if (email != null) edit.putString(KEY_ACCOUNT, email)
        edit.apply()
    }

    fun isDisconnected(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DISCONNECTED, false)

    // Scollega Google Tasks: revoca il permesso dato all'app e cancella account e copia salvata
    suspend fun disconnect(context: Context) {
        val email = savedAccount(context)
        if (email != null) {
            try {
                val req = RevokeAccessRequest.builder()
                    .setAccount(Account(email, "com.google"))
                    .setScopes(listOf(Scope(SCOPE)))
                    .build()
                Identity.getAuthorizationClient(context).revokeAccess(req).awaitResult()
            } catch (e: Exception) {
                // Senza rete la revoca non riesce: l'app smette comunque di leggere i task
            }
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_ACCOUNT)
            .remove(KEY_CACHE)
            .putBoolean(KEY_DISCONNECTED, true)
            .apply()
    }

    // Se email è null, Google fa scegliere l'account
    fun request(email: String?): AuthorizationRequest {
        val builder = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(SCOPE)))
        if (email != null) builder.setAccount(Account(email, "com.google"))
        return builder.build()
    }

    private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { cont.resume(it) }
        addOnFailureListener { cont.resumeWithException(it) }
    }

    private sealed class TokenResult {
        class Ok(val token: String) : TokenResult()
        object NotAuthorized : TokenResult()  // consenso mai dato o revocato
        object Failed : TokenResult()         // per esempio niente rete
    }

    // Token in background: funziona solo se hai già dato il consenso dall'app
    private suspend fun accessToken(context: Context): TokenResult {
        return try {
            val result = Identity.getAuthorizationClient(context)
                .authorize(request(savedAccount(context)))
                .awaitResult()
            val token = result.accessToken
            if (result.hasResolution() || token == null) TokenResult.NotAuthorized
            else TokenResult.Ok(token)
        } catch (e: Exception) {
            TokenResult.Failed
        }
    }

    // Stato del collegamento chiesto a Google: true = autorizzato, false = da collegare,
    // null = non si sa (es. niente rete)
    suspend fun checkConnected(context: Context): Boolean? {
        if (isDisconnected(context)) return false
        return when (accessToken(context)) {
            is TokenResult.Ok -> true
            TokenResult.NotAuthorized -> false
            TokenResult.Failed -> null
        }
    }

    // ---- Lettura dei task ----

    // Task con scadenza entro daysAhead giorni (anche quelli già scaduti), di tutte le liste:
    // quelli da fare e quelli completati oggi
    suspend fun upcoming(context: Context, daysAhead: Int): List<GTask> = withContext(Dispatchers.IO) {
        if (isDisconnected(context)) return@withContext emptyList()

        // Il widget si ridisegna spesso (calendario che cambia, "tra X min"...): se ho scaricato
        // i task da poco riuso quelli, a meno che sia stato chiesto un aggiornamento vero
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val fresh = prefs.getBoolean(KEY_FRESH, false)
        val recent = System.currentTimeMillis() - prefs.getLong(KEY_SYNC_TIME, 0) < MEMORY_MS &&
            prefs.getInt(KEY_SYNC_DAYS, -1) == daysAhead
        if (!fresh && recent) return@withContext loadCache(context)
        prefs.edit().putBoolean(KEY_FRESH, false).apply()
        val token = when (val r = accessToken(context)) {
            is TokenResult.Ok -> r.token
            TokenResult.NotAuthorized -> {
                saveSync(context, "autorizzazione scaduta o revocata: ricollega Google Tasks")
                return@withContext emptyList()
            }
            TokenResult.Failed -> {
                saveSync(context, "nessuna connessione, uso l'ultimo elenco salvato")
                return@withContext loadCache(context) // senza rete: ultimo elenco
            }
        }
        try {
            // Google salva la scadenza come "giorno T00:00Z": il limite va dato in UTC
            val dueMax = LocalDate.now().plusDays(daysAhead.toLong())
                .atStartOfDay(ZoneOffset.UTC).toInstant().toString()
            // Inizio di oggi, per i task completati oggi
            val completedMin = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toString()
            val out = mutableListOf<GTask>()
            var doneError: String? = null

            val lists = getAll(
                "https://tasks.googleapis.com/tasks/v1/users/@me/lists?maxResults=100", token
            )
            for (l in lists) {
                val listId = l.getString("id")
                val id = URLEncoder.encode(listId, "UTF-8")
                val listTitle = l.optString("title")
                val items = getAll(
                    "https://tasks.googleapis.com/tasks/v1/lists/" + id +
                        "/tasks?showCompleted=false&showHidden=false&maxResults=100" +
                        "&dueMax=" + URLEncoder.encode(dueMax, "UTF-8"),
                    token
                )
                for (t in items) toTask(t, listTitle, listId, false)?.let { out += it }

                // Completati oggi (Google li segna anche come "nascosti").
                // Se questa richiesta fallisce, i task da fare restano comunque aggiornati.
                try {
                    val done = getAll(
                        "https://tasks.googleapis.com/tasks/v1/lists/" + id +
                            "/tasks?showCompleted=true&showHidden=true&maxResults=100" +
                            "&completedMin=" + URLEncoder.encode(completedMin, "UTF-8") +
                            "&dueMax=" + URLEncoder.encode(dueMax, "UTF-8"),
                        token
                    )
                    for (t in done) {
                        if (t.optString("status") != "completed") continue
                        toTask(t, listTitle, listId, true)?.let { out += it }
                    }
                } catch (e: Exception) {
                    doneError = e.message
                }
            }
            saveCache(context, out)
            prefs.edit().putLong(KEY_SYNC_TIME, System.currentTimeMillis())
                .putInt(KEY_SYNC_DAYS, daysAhead).apply()
            val todo = out.count { !it.done }
            saveSync(
                context,
                "" + todo + " task da fare in " + lists.size + " liste" +
                    (doneError?.let { " (completati di oggi non letti: $it)" } ?: "")
            )
            out
        } catch (e: Exception) {
            // Errore di rete o del server: uso l'ultimo elenco salvato
            saveSync(context, "errore (" + e.message + "), uso l'ultimo elenco salvato")
            loadCache(context)
        }
    }

    private fun toTask(t: JSONObject, listTitle: String, listId: String, done: Boolean): GTask? {
        val title = t.optString("title", "")
        val due = t.optString("due", "")
        if (title.isBlank() || due.length < 10) return null
        val link = t.optString("webViewLink", "").ifBlank { null }
        val id = t.optString("id", "").ifBlank { null }
        return GTask(title, LocalDate.parse(due.substring(0, 10)), listTitle, link, done, id, listId)
    }

    // Segna un task come fatto (done = true) o di nuovo da fare. Restituisce false se non riesce
    // (niente rete, oppure collegamento fatto con il vecchio permesso di sola lettura).
    suspend fun setDone(context: Context, listId: String, taskId: String, done: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            val token = (accessToken(context) as? TokenResult.Ok)?.token ?: return@withContext false
            val body = if (done) JSONObject().put("status", "completed")
            else JSONObject().put("status", "needsAction").put("completed", JSONObject.NULL)
            val url = "https://tasks.googleapis.com/tasks/v1/lists/" +
                URLEncoder.encode(listId, "UTF-8") + "/tasks/" + URLEncoder.encode(taskId, "UTF-8")
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                // HttpURLConnection non conosce PATCH: Google accetta POST con questa intestazione
                conn.requestMethod = "POST"
                conn.setRequestProperty("X-HTTP-Method-Override", "PATCH")
                conn.setRequestProperty("Authorization", "Bearer " + token)
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                conn.connectTimeout = 10000
                conn.readTimeout = 10000
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
                conn.responseCode == 200
            } catch (e: Exception) {
                false
            } finally {
                conn.disconnect()
            }
        }

    // Legge tutte le pagine di un elenco di Google (al massimo 100 elementi per pagina)
    private fun getAll(url: String, token: String): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        var pageToken: String? = null
        do {
            val pageUrl = if (pageToken == null) url
            else url + "&pageToken=" + URLEncoder.encode(pageToken, "UTF-8")
            val json = getJson(pageUrl, token)
            val items = json.optJSONArray("items")
            if (items != null) for (i in 0 until items.length()) out += items.getJSONObject(i)
            pageToken = json.optString("nextPageToken", "").ifBlank { null }
        } while (pageToken != null)
        return out
    }

    private fun getJson(url: String, token: String): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.setRequestProperty("Authorization", "Bearer " + token)
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            if (conn.responseCode != 200) {
                // Nel messaggio metto anche l'inizio della risposta di Google, utile per capire l'errore
                val body = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    .replace(Regex("\\s+"), " ").take(120)
                throw RuntimeException("HTTP " + conn.responseCode + " " + body)
            }
            return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }

    // ---- Copia salvata, per quando non c'è rete ----

    // ---- Esito dell'ultimo aggiornamento, per l'app ----

    private fun saveSync(context: Context, text: String) {
        val time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_SYNC, "ultimo aggiornamento alle $time: $text").apply()
    }

    fun lastSync(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_SYNC, null)

    private fun saveCache(context: Context, tasks: List<GTask>) {
        val arr = JSONArray()
        tasks.forEach {
            arr.put(
                JSONObject()
                    .put("t", it.title)
                    .put("d", it.due.toString())
                    .put("l", it.listTitle)
                    .put("w", it.link ?: "")
                    .put("c", it.done)
                    .put("i", it.id ?: "")
                    .put("li", it.listId ?: "")
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_CACHE, arr.toString()).apply()
    }

    private fun loadCache(context: Context): List<GTask> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CACHE, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                GTask(
                    o.getString("t"), LocalDate.parse(o.getString("d")), o.optString("l"),
                    o.optString("w").ifBlank { null },
                    o.optBoolean("c", false),
                    o.optString("i").ifBlank { null },
                    o.optString("li").ifBlank { null }
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }
}
