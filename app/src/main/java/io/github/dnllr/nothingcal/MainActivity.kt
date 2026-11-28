package io.github.dnllr.nothingcal

import android.Manifest
import android.accounts.Account
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.CalendarContract
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.SeekBar
import android.widget.Switch
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import kotlinx.coroutines.launch

// Schermata dell'app: permesso al calendario, collegamento a Google Tasks
// scelta dei calendari da mostrare nel widget e pulsanti per attivare
// i calendari nascosti o non sincronizzati.
class MainActivity : ComponentActivity() {

    private lateinit var status: TextView
    private lateinit var fixBox: LinearLayout
    private lateinit var calBox: LinearLayout

    private val calendarPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { showCalendars() }

    // Calendario da attivare in attesa del permesso di scrittura
    private var pendingFix: HiddenCalendar? = null

    private lateinit var locationStatus: TextView
    private lateinit var syncInfo: TextView
    private var locationSwitch: Switch? = null

    // Permesso di posizione approssimativa per il meteo
    private val locationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            WidgetSettings.setBool(this, WidgetSettings.USE_LOCATION, true)
            WeatherRepository.refreshLocation(this) {
                lifecycleScope.launch { CalendarWidget.refreshAll(this@MainActivity, freshTasks = true) }
            }
        } else {
            WidgetSettings.setBool(this, WidgetSettings.USE_LOCATION, false)
            locationSwitch?.isChecked = false
        }
        updateLocationStatus()
    }

    // "Consenti sempre": il widget aggiorna la posizione anche senza aprire l'app
    private val backgroundLocationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { updateLocationStatus() }

    private val writePermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val cal = pendingFix
        pendingFix = null
        if (granted && cal != null) enableCalendar(cal)
        else status.text = "Permesso di modifica del calendario non concesso"
    }

    private val tasksConsent = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        try {
            val result = Identity.getAuthorizationClient(this)
                .getAuthorizationResultFromIntent(res.data)
            onTasksAuthorized(result)
        } catch (e: Exception) {
            status.text = "Google Tasks: autorizzazione non riuscita (" + e.message + ")"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Aperta come impostazioni del widget (tieni premuto il widget): confermo subito,
        // così aggiungere il widget funziona anche se esci con "indietro"
        val widgetId = intent?.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        }

        status = TextView(this).apply {
            textSize = 18f
            text = "Google Tasks: verifica in corso..." // lo stato vero lo chiedo a Google in onResume
        }
        // Esito dell'ultimo aggiornamento dei task (utile se qualcosa non compare)
        syncInfo = TextView(this).apply {
            textSize = 13f
            text = TasksRepository.lastSync(this@MainActivity) ?: ""
        }
        val button = Button(this).apply {
            text = "Collega Google Tasks"
            setOnClickListener { connectTasks() }
        }
        val disconnectButton = Button(this).apply {
            text = "Scollega Google Tasks"
            setOnClickListener { disconnectTasks() }
        }
        fixBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        calBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val settingsBox = buildSettings()

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 80, 40, 40)
            addView(status)
            addView(syncInfo)
            addView(button)
            addView(disconnectButton)
            addView(settingsBox)
            addView(calBox)
            addView(fixBox)
            addView(TextView(this@MainActivity).apply {
                textSize = 12f
                setPadding(0, 60, 0, 0)
                text = "NothingCal " + appVersion()
            })
        }
        setContentView(ScrollView(this).apply { addView(column) })

        calendarPermission.launch(Manifest.permission.READ_CALENDAR)
    }

    // ---- Impostazioni del widget ----

    private fun buildSettings(): LinearLayout {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(sectionTitle("Impostazioni del widget:"))

        box.addView(slider("Giorni da mostrare", 1, 30, WidgetSettings.daysAhead(this), { "$it" }) {
            WidgetSettings.setInt(this, WidgetSettings.DAYS, it)
        })
        box.addView(slider("Sfondo (opacità)", 0, 100, (WidgetSettings.bgAlpha(this) * 100).toInt(), { "$it%" }) {
            WidgetSettings.setInt(this, WidgetSettings.BG, it)
        })
        box.addView(slider("Grandezza del pallino", 8, 30, WidgetSettings.dotSizeSp(this).toInt(), { "$it" }) {
            WidgetSettings.setInt(this, WidgetSettings.DOT_SIZE, it)
        })
        box.addView(slider(
            "\"tra X min\" prima di un evento", 0, 120, WidgetSettings.soonMinutes(this),
            { if (it == 0) "mai" else "$it min" }
        ) {
            WidgetSettings.setInt(this, WidgetSettings.SOON, it)
        })
        box.addView(toggle("\"OGGI\" e \"DOMANI\" al posto del giorno", WidgetSettings.relativeDays(this)) {
            WidgetSettings.setBool(this, WidgetSettings.RELATIVE_DAYS, it)
        })
        box.addView(toggle("Riga tra una settimana e l'altra", WidgetSettings.weekLine(this)) {
            WidgetSettings.setBool(this, WidgetSettings.WEEK_LINE, it)
        })
        box.addView(toggle("Orario di fine degli eventi", WidgetSettings.showEnd(this)) {
            WidgetSettings.setBool(this, WidgetSettings.SHOW_END, it)
        })
        box.addView(toggle("Pallino con il colore di Google Calendar", WidgetSettings.dotColor(this)) {
            WidgetSettings.setBool(this, WidgetSettings.DOT_COLOR, it)
        })
        box.addView(toggle("Luogo o link della riunione sotto l'evento", WidgetSettings.showLocation(this)) {
            WidgetSettings.setBool(this, WidgetSettings.LOCATION, it)
        })
        box.addView(toggle("Meteo in testata", WidgetSettings.showWeather(this)) {
            WidgetSettings.setBool(this, WidgetSettings.WEATHER, it)
        })
        box.addView(toggle("Icona aggiorna in testata", WidgetSettings.showRefresh(this)) {
            WidgetSettings.setBool(this, WidgetSettings.SHOW_REFRESH, it)
        })

        // Meteo dalla posizione del telefono
        locationStatus = TextView(this).apply { textSize = 14f }
        val allowAlways = Button(this).apply {
            text = "Consenti sempre la posizione"
            setOnClickListener {
                // Da Android 11 si apre la pagina dei permessi: scegli "Consenti sempre".
                // (Il pulsante compare solo da Android 10, dove questo permesso esiste.)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    backgroundLocationPermission.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                }
            }
        }
        locationAlwaysButton = allowAlways
        locationSwitch = toggle(
            "Meteo dalla posizione del telefono", WidgetSettings.useLocation(this)
        ) { on ->
            if (on && !WeatherRepository.hasLocationPermission(this)) {
                locationPermission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
            } else {
                WidgetSettings.setBool(this, WidgetSettings.USE_LOCATION, on)
                if (on) WeatherRepository.refreshLocation(this) {
                    lifecycleScope.launch { CalendarWidget.refreshAll(this@MainActivity, freshTasks = true) }
                }
                updateLocationStatus()
            }
        }
        box.addView(locationSwitch)
        box.addView(locationStatus)
        box.addView(allowAlways)
        updateLocationStatus()

        // Città per il meteo (o di riserva se la posizione non c'è): la cerco su Open-Meteo per conferma
        val cityStatus = TextView(this).apply {
            textSize = 14f
            val city = WidgetSettings.city(this@MainActivity)
            text = if (city.isBlank()) "Meteo: scrivi la tua città" else "Meteo: $city"
        }
        val cityField = EditText(this).apply {
            hint = "Città (es. Milano)"
            setSingleLine()
            setText(WidgetSettings.city(this@MainActivity))
        }
        val citySave = Button(this).apply {
            text = "Salva città"
            setOnClickListener {
                val city = cityField.text.toString().trim()
                cityStatus.text = "Meteo: ricerca in corso..."
                lifecycleScope.launch {
                    val found = try {
                        WeatherRepository.geocode(this@MainActivity, city)
                    } catch (e: Exception) {
                        cityStatus.text = "Meteo: nessuna connessione, riprova"
                        return@launch
                    }
                    if (found == null) {
                        cityStatus.text = "Meteo: città non trovata"
                    } else {
                        WidgetSettings.setString(this@MainActivity, WidgetSettings.CITY, city)
                        cityStatus.text = "Meteo: $found"
                        CalendarWidget.refreshAll(this@MainActivity, freshTasks = true)
                    }
                }
            }
        }
        box.addView(cityStatus)
        box.addView(cityField)
        box.addView(citySave)
        return box
    }

    private var locationAlwaysButton: Button? = null

    // Spiega da dove arriva il meteo e mostra "Consenti sempre" solo se serve
    private fun updateLocationStatus() {
        if (!::locationStatus.isInitialized) return
        val on = WidgetSettings.useLocation(this) && WeatherRepository.hasLocationPermission(this)
        val always = WeatherRepository.hasBackgroundLocation(this)
        locationStatus.text = when {
            !on -> "Il meteo usa la città qui sotto"
            always -> "Posizione: il meteo segue i tuoi spostamenti"
            else -> "Posizione: aggiornata quando apri l'app. Con \"Consenti sempre\" anche in background"
        }
        locationAlwaysButton?.visibility = if (on && !always) View.VISIBLE else View.GONE
    }

    // Chiede a Google se l'autorizzazione è attiva (l'email non sempre viene comunicata)
    private fun refreshTasksStatus() {
        lifecycleScope.launch {
            val connected = TasksRepository.checkConnected(this@MainActivity)
            val saved = TasksRepository.savedAccount(this@MainActivity)
            status.text = when (connected) {
                true -> if (saved != null) "Google Tasks: collegato ($saved)" else "Google Tasks: collegato"
                false -> "Google Tasks: non collegato"
                null -> "Google Tasks: stato non verificabile (nessuna connessione)"
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshTasksStatus()
        updateLocationStatus()
        if (::syncInfo.isInitialized) syncInfo.text = TasksRepository.lastSync(this) ?: ""
        // Con l'app aperta aggiorno la posizione per il meteo
        if (WidgetSettings.useLocation(this) && WeatherRepository.hasLocationPermission(this)) {
            WeatherRepository.refreshLocation(this) {
                lifecycleScope.launch { CalendarWidget.refreshAll(this@MainActivity, freshTasks = true) }
            }
        }
    }

    // Versione dell'app (versionName in build.gradle.kts), per sapere quale APK hai
    private fun appVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (e: Exception) {
        ""
    }

    private fun sectionTitle(text: String) = TextView(this).apply {
        textSize = 16f
        setPadding(0, 40, 0, 0)
        this.text = text
    }

    // Cursore con etichetta e valore; salva e aggiorna il widget quando lo lasci
    private fun slider(
        label: String, min: Int, max: Int, value: Int,
        format: (Int) -> String, onSave: (Int) -> Unit
    ): LinearLayout {
        val title = TextView(this).apply { textSize = 14f; text = label + ": " + format(value) }
        val bar = SeekBar(this).apply {
            this.min = min
            this.max = max
            progress = value.coerceIn(min, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, v: Int, fromUser: Boolean) {
                    title.text = label + ": " + format(v)
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {
                    onSave(sb.progress)
                    lifecycleScope.launch { CalendarWidget.refreshAll(this@MainActivity, freshTasks = true) }
                }
            })
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 16, 0, 0)
            addView(title)
            addView(bar)
        }
    }

    // Interruttore; salva e aggiorna il widget
    private fun toggle(label: String, value: Boolean, onSave: (Boolean) -> Unit) = Switch(this).apply {
        text = label
        isChecked = value
        setPadding(0, 16, 0, 0)
        setOnCheckedChangeListener { _, checked ->
            onSave(checked)
            lifecycleScope.launch { CalendarWidget.refreshAll(this@MainActivity, freshTasks = true) }
        }
    }

    private fun connectTasks() {
        status.text = "Google Tasks: collegamento in corso..."
        Identity.getAuthorizationClient(this)
            .authorize(TasksRepository.request(null))
            .addOnSuccessListener { result ->
                if (result.hasResolution()) {
                    val pi = result.pendingIntent
                    if (pi != null) {
                        tasksConsent.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                    }
                } else {
                    onTasksAuthorized(result)
                }
            }
            .addOnFailureListener { e ->
                status.text = "Google Tasks: errore (" + e.message + ")"
            }
    }

    // Revoca il permesso a Google Tasks e toglie i task dal widget
    private fun disconnectTasks() {
        status.text = "Google Tasks: scollegamento in corso..."
        lifecycleScope.launch {
            TasksRepository.disconnect(this@MainActivity)
            status.text = "Google Tasks: non collegato"
            CalendarWidget.refreshAll(this@MainActivity, freshTasks = true)
        }
    }

    private fun onTasksAuthorized(result: AuthorizationResult) {
        val email = result.toGoogleSignInAccount()?.email
        TasksRepository.saveAccount(this, email)
        val saved = TasksRepository.savedAccount(this)
        status.text = if (saved != null) "Google Tasks: collegato (" + saved + ")"
        else "Google Tasks: collegato"
        lifecycleScope.launch { CalendarWidget.refreshAll(this@MainActivity, freshTasks = true) }
    }

    private fun showCalendars() {
        RefreshWorker.schedule(this) // applica subito la nuova frequenza di aggiornamento
        lifecycleScope.launch { CalendarWidget.refreshAll(this@MainActivity, freshTasks = true) }

        val hidden = mutableListOf<HiddenCalendar>()
        val active = mutableListOf<Pair<Long, String>>() // calendari visibili e sincronizzati
        try {
            contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(
                    CalendarContract.Calendars._ID,
                    CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                    CalendarContract.Calendars.ACCOUNT_NAME,
                    CalendarContract.Calendars.VISIBLE,
                    CalendarContract.Calendars.SYNC_EVENTS,
                    CalendarContract.Calendars.ACCOUNT_TYPE
                ),
                null, null,
                CalendarContract.Calendars.CALENDAR_DISPLAY_NAME
            )?.use { c ->
                while (c.moveToNext()) {
                    if (c.getInt(3) == 0 || c.getInt(4) == 0) {
                        hidden += HiddenCalendar(
                            c.getLong(0), c.getString(1) ?: "?", c.getString(2), c.getString(5)
                        )
                    } else {
                        active += c.getLong(0) to (c.getString(1) ?: "?")
                    }
                }
            }
        } catch (e: Exception) {
            // permesso non concesso: nessun pulsante
        }

        // Una spunta per ogni calendario: tolta = non compare nel widget
        calBox.removeAllViews()
        if (active.isNotEmpty()) {
            calBox.addView(TextView(this).apply {
                textSize = 16f
                setPadding(0, 40, 0, 0)
                text = "Calendari da mostrare nel widget:"
            })
        }
        val hiddenIds = CalendarSettings.hidden(this)
        active.forEach { (id, name) ->
            calBox.addView(CheckBox(this).apply {
                text = name
                isChecked = id !in hiddenIds
                setOnCheckedChangeListener { _, checked ->
                    CalendarSettings.setShown(this@MainActivity, id, checked)
                    lifecycleScope.launch { CalendarWidget.refreshAll(this@MainActivity, freshTasks = true) }
                }
            })
        }

        // Un pulsante per ogni calendario nascosto o non sincronizzato
        fixBox.removeAllViews()
        if (hidden.isNotEmpty()) {
            fixBox.addView(TextView(this).apply {
                textSize = 16f
                setPadding(0, 40, 0, 0)
                text = "Calendari nascosti o non sincronizzati (non compaiono nel widget):"
            })
        }
        hidden.forEach { cal ->
            fixBox.addView(Button(this).apply {
                text = "Attiva " + cal.name
                setOnClickListener { requestEnable(cal) }
            })
        }
    }

    private fun requestEnable(cal: HiddenCalendar) {
        if (checkSelfPermission(Manifest.permission.WRITE_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            enableCalendar(cal)
        } else {
            pendingFix = cal
            writePermission.launch(Manifest.permission.WRITE_CALENDAR)
        }
    }

    // Rende il calendario visibile e sincronizzato, poi chiede a Google di scaricarne gli eventi
    private fun enableCalendar(cal: HiddenCalendar) {
        try {
            val values = ContentValues().apply {
                put(CalendarContract.Calendars.VISIBLE, 1)
                put(CalendarContract.Calendars.SYNC_EVENTS, 1)
            }
            val uri = ContentUris.withAppendedId(CalendarContract.Calendars.CONTENT_URI, cal.id)
            val n = contentResolver.update(uri, values, null, null)

            if (cal.accountName != null && cal.accountType != null) {
                val extras = Bundle().apply {
                    putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
                    putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
                }
                ContentResolver.requestSync(
                    Account(cal.accountName, cal.accountType), CalendarContract.AUTHORITY, extras
                )
            }
            status.text = if (n > 0) "Attivato: " + cal.name + " (sincronizzazione in corso)"
            else "Non sono riuscito ad attivare " + cal.name
        } catch (e: Exception) {
            status.text = "Errore attivando " + cal.name + ": " + e.message
        }
        showCalendars()
    }
}

private data class HiddenCalendar(
    val id: Long,
    val name: String,
    val accountName: String?,
    val accountType: String?
)
