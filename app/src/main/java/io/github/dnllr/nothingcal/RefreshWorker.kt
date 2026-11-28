package io.github.dnllr.nothingcal

import android.content.Context
import android.provider.CalendarContract
import androidx.work.*
import java.time.Duration
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit

// Aggiorna il widget ogni 15 minuti (il minimo permesso da Android)
class RefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        CalendarWidget.refreshAll(applicationContext)
        return Result.success()
    }

    companion object {
        private const val PERIODIC = "calendar_widget_refresh"
        private const val ON_CHANGE = "calendar_widget_on_change"
        private const val MIDNIGHT = "calendar_widget_midnight"
        private const val TIMED = "calendar_widget_timed"

        fun schedule(context: Context) {
            val periodic = PeriodicWorkRequestBuilder<RefreshWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, periodic)
            watchChanges(context, ExistingWorkPolicy.KEEP)
            scheduleMidnight(context)
        }

        // Aggiornamento subito dopo mezzanotte, così "oggi" cambia giorno senza aspettare
        fun scheduleMidnight(context: Context) {
            val now = LocalDateTime.now()
            val next = now.toLocalDate().plusDays(1).atStartOfDay().plusSeconds(30)
            val delay = Duration.between(now, next).toMillis()
            val request = OneTimeWorkRequestBuilder<MidnightWorker>()
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(MIDNIGHT, ExistingWorkPolicy.REPLACE, request)
        }

        // Si attiva appena cambia qualcosa nel calendario del telefono
        fun watchChanges(context: Context, policy: ExistingWorkPolicy) {
            val constraints = Constraints.Builder()
                .addContentUriTrigger(CalendarContract.Events.CONTENT_URI, true)
                .addContentUriTrigger(CalendarContract.Calendars.CONTENT_URI, true)
                .setTriggerContentUpdateDelay(2, TimeUnit.SECONDS)
                .setTriggerContentMaxDelay(10, TimeUnit.SECONDS)
                .build()
            val request = OneTimeWorkRequestBuilder<ChangeWorker>()
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(ON_CHANGE, policy, request)
        }

        // Aggiornamento al prossimo momento in cui il widget cambia da solo:
        // inizio o fine di un evento (per "ORA" e i grigi), oppure quando un evento entra
        // nei soonMinutes; mentre un evento sta per iniziare, ogni 5 minuti (per "TRA X MIN")
        fun scheduleForEvents(context: Context, events: List<CalEvent>, soonMinutes: Int) {
            val now = System.currentTimeMillis()
            val soonMs = soonMinutes * 60_000L
            val limit = now + 24 * 3_600_000L
            val timed = events.filter { !it.allDay }
            var next = timed
                .flatMap { listOf(it.begin - soonMs, it.begin, it.end) }
                .filter { it > now && it < limit }
                .minOrNull()
            if (timed.any { it.begin > now && it.begin - now <= soonMs }) {
                next = minOf(next ?: Long.MAX_VALUE, now + 5 * 60_000L)
            }
            val wm = WorkManager.getInstance(context)
            if (next == null) {
                wm.cancelUniqueWork(TIMED)
                return
            }
            val request = OneTimeWorkRequestBuilder<TimedWorker>()
                .setInitialDelay(next - now + 5_000, TimeUnit.MILLISECONDS)
                .build()
            wm.enqueueUniqueWork(TIMED, ExistingWorkPolicy.REPLACE, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
            WorkManager.getInstance(context).cancelUniqueWork(ON_CHANGE)
            WorkManager.getInstance(context).cancelUniqueWork(MIDNIGHT)
            WorkManager.getInstance(context).cancelUniqueWork(TIMED)
        }
    }
}

// Aggiorna il widget e si riarma per il prossimo cambiamento
class ChangeWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        CalendarWidget.refreshAll(applicationContext)
        RefreshWorker.watchChanges(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        return Result.success()
    }
}

// Ridisegna il widget a mezzanotte e si riprogramma per la notte seguente
class MidnightWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        CalendarWidget.refreshAll(applicationContext)
        RefreshWorker.scheduleMidnight(applicationContext)
        return Result.success()
    }
}

// Ridisegna il widget all'inizio/fine di un evento (il prossimo lo programma il widget stesso)
class TimedWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        CalendarWidget.refreshAll(applicationContext)
        return Result.success()
    }
}
