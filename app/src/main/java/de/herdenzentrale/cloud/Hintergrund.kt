package de.herdenzentrale.cloud

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// ── Einlesen (Fotos, Musik, Videos) als Android-Hintergrundarbeit ──
// Früher lief das Einlesen nur, solange die App offen war, und zeigte ein großes Band. Jetzt trägt WorkManager die Arbeit:
// Sie läuft weiter, wenn man die App schließt (mit leiser Benachrichtigung), und wird nach einem Abbruch neu angestoßen –
// dann geht es beim gemerkten Stand weiter (unveränderte und schon gelesene Dateien werden übersprungen).
object Hintergrund {
    fun einlesen(c: Context, art: String, voll: Boolean = false) {
        WorkManager.getInstance(c).enqueueUniqueWork("einlesen-$art", if (voll) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<EinlesenArbeit>().setInputData(workDataOf("art" to art, "voll" to voll)).build())
    }
}

class EinlesenArbeit(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        val c = applicationContext
        val art = inputData.getString("art") ?: return Result.success()
        val voll = inputData.getBoolean("voll", false)
        Konto.laden(c)
        if (!Konto.verbunden) return Result.success()
        withContext(Dispatchers.Main) {
            when (art) {
                "fotos" -> { Fotos.laden(c); }
                "musik" -> Musik.laden(c)
                "videos" -> Videos.laden(c)
            }
        }
        if (art == "fotos") Fotos.warten()
        withContext(Dispatchers.Main) {
            when (art) {
                "fotos" -> if (!FotoEinlesen.laeuft) FotoEinlesen.direkt(c, voll)
                "musik" -> if (!Einlesen.laeuft) Einlesen.direkt(c, voll)
                "videos" -> if (!VideoEinlesen.laeuft) VideoEinlesen.direkt(c, voll)
            }
        }
        // warten, bis der Lauf fertig ist; bei längeren Läufen als Vordergrund-Arbeit (leise Benachrichtigung) – so beendet Android sie nicht
        var runden = 0
        while (when (art) { "fotos" -> FotoEinlesen.laeuft; "musik" -> Einlesen.laeuft; else -> VideoEinlesen.laeuft }) {
            if (runden == 5 || runden % 30 == 0 && runden > 0) runCatching { setForeground(vordergrund(c, art)) }
            delay(1000); runden++
        }
        return Result.success()
    }

    private fun vordergrund(c: Context, art: String): ForegroundInfo {
        val text = when (art) { "fotos" -> Fotos.einlesen.value; "musik" -> Musik.einlesen.value; else -> Videos.einlesen.value } ?: "Liest ein …"
        val nm = c.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel("einlesen", "Einlesen", android.app.NotificationManager.IMPORTANCE_MIN))
        val n = NotificationCompat.Builder(c, "einlesen").setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(when (art) { "fotos" -> "Fotos einlesen"; "musik" -> "Musik einlesen"; else -> "Videos einlesen" })
            .setContentText(text).setOngoing(true).setSilent(true).build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(4713, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(4713, n)
    }
}

// Kleine Zeile statt Band: „Lese Fotos · 120 von 5000“ mit dünnem Balken – stört nicht, man kann einfach weitermachen
@Composable
fun HintergrundZeile(text: String, anteil: Float?) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Kreisel(12.dp)
            Text("$text · läuft im Hintergrund", style = Schrift.mini, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (anteil != null) Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(2.dp).clip(CircleShape).background(Farbe.flaeche2)) {
            Box(Modifier.fillMaxWidth(anteil.coerceIn(0f, 1f)).fillMaxHeight().background(Farbe.akzent))
        }
    }
}
