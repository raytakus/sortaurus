package de.herdenzentrale.cloud

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.TimeUnit

// ── Fristen aus Sammlungen: Datumsfelder mit „Erinnern“ melden sich 30 und 7 Tage vorher und am Tag selbst ──
// Läuft zweimal täglich im Hintergrund (WorkManager) und braucht kein Netz: es zählt der zuletzt bekannte Stand auf dem Handy.
class FristenArbeit(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        runCatching { Fristen.melden(applicationContext) }.onFailure { android.util.Log.w("CloudFristen", "Prüfen", it) }
        return Result.success()
    }
}

object Fristen {
    private const val KANAL = "fristen"
    private val DATUM = DateTimeFormatter.ofPattern("d. MMMM", Locale.GERMANY)
    val STUFEN = listOf(30L, 7L, 0L)

    fun planen(c: Context) {
        runCatching {
            WorkManager.getInstance(c.applicationContext).enqueueUniquePeriodicWork("fristen", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<FristenArbeit>(12, TimeUnit.HOURS).build())
        }.onFailure { android.util.Log.w("CloudFristen", "Planen", it) }
    }

    data class Faellig(val v: SammlungsVerweis, val e: SammelEintrag, val f: FeldDef, val tage: Long, val datum: LocalDate) {
        val schluessel get() = "${v.id}:${e.id}:${f.id}:$datum:$tage"
        val text get() = when (tage) {
            0L -> "${f.name}: heute"
            else -> "${f.name}: in $tage Tagen, am ${datum.format(DATUM)}"
        }
    }

    // Alle Fristen, die heute an der Reihe sind
    fun faellige(heute: LocalDate = LocalDate.now()): List<Faellig> = Sammlungen.verweise.toList().flatMap { v ->
        val s = Sammlungen.inhalt[v.schluessel] ?: return@flatMap emptyList()
        s.def.felder.filter { it.typ == FeldTyp.DATUM && it.erinnern }.flatMap { f ->
            s.sichtbar.mapNotNull { e ->
                val d = runCatching { LocalDate.parse(e.wert(f).trim()) }.getOrNull() ?: return@mapNotNull null
                val t = ChronoUnit.DAYS.between(heute, d)
                if (t in STUFEN) Faellig(v, e, f, t, d) else null
            }
        }
    }

    fun melden(c: Context) {
        val app = c.applicationContext
        Sammlungen.laden(app)
        val nm = NotificationManagerCompat.from(app)
        if (!nm.areNotificationsEnabled()) return
        app.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(KANAL, "Fristen aus Sammlungen", NotificationManager.IMPORTANCE_DEFAULT))
        val gemeldet = app.getSharedPreferences("fristen", Context.MODE_PRIVATE)
        for (x in faellige()) {
            if (gemeldet.getBoolean(x.schluessel, false)) continue
            val oeffnen = Intent(app, MainActivity::class.java).putExtra("sammlung", x.v.id).putExtra("eintrag", x.e.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pi = PendingIntent.getActivity(app, x.schluessel.hashCode(), oeffnen, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(app, KANAL).setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle(x.e.anzeigeTitel).setContentText(x.text).setSubText(x.v.name)
                .setContentIntent(pi).setAutoCancel(true).build()
            runCatching { nm.notify(x.schluessel.hashCode(), n) }   // ohne Erlaubnis: still übergehen
            gemeldet.edit().putBoolean(x.schluessel, true).apply()
        }
    }
}
