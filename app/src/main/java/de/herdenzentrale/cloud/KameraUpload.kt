package de.herdenzentrale.cloud

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.concurrent.TimeUnit

// ── Kamera-Upload: neue Fotos und Videos vom Handy automatisch in die Cloud (nur wenn eingeschaltet) ──
// Löst aus, sobald ein neues Foto im Speicher landet (WorkManager mit Inhalts-Auslöser), dazu alle 6 Stunden ein Nachholen.
// Gesichert werden Kamerabilder (DCIM), auf Wunsch auch Screenshots. Mit Ortsangaben (Berechtigung „Medien-Standort“).
object KameraUpload {
    data class Medium(val uri: Uri, val id: Long, val name: String, val groesse: Long, val hinzu: Long, val aufgenommen: Long, val video: Boolean, val ordner: String)

    private fun p(c: Context) = c.applicationContext.getSharedPreferences("kamera", Context.MODE_PRIVATE)
    fun an(c: Context) = p(c).getBoolean("an", false)
    fun ziel(c: Context): Ablage? = p(c).getString("repo", null)?.let { Ablage(it, p(c).getString("repoName", "")!!, p(c).getString("pfad", "/")!!) }
    fun option(c: Context, n: String, standard: Boolean) = p(c).getBoolean(n, standard)
    fun optionSetzen(c: Context, n: String, v: Boolean) { p(c).edit().putBoolean(n, v).apply(); planen(c) }
    fun stand(c: Context) = p(c).getLong("stand", 0)
    fun status(c: Context): String? = p(c).getString("status", null)

    fun einschalten(c: Context, a: Ablage) {
        p(c).edit().putBoolean("an", true).putString("repo", a.repo).putString("repoName", a.repoName).putString("pfad", a.pfad)
            .apply { if (!p(c).contains("stand")) putLong("stand", System.currentTimeMillis() / 1000) }.apply()
        planen(c)
    }
    fun ausschalten(c: Context) { p(c).edit().putBoolean("an", false).apply(); planen(c) }
    fun vorhandeneAuch(c: Context) { p(c).edit().putLong("stand", 0).apply(); planen(c, sofort = true) }

    fun berechtigungen(): Array<String> = when {
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.ACCESS_MEDIA_LOCATION, Manifest.permission.POST_NOTIFICATIONS)
        Build.VERSION.SDK_INT >= 29 -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.ACCESS_MEDIA_LOCATION)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    private fun hat(c: Context, perm: String) = ContextCompat.checkSelfPermission(c, perm) == PackageManager.PERMISSION_GRANTED
    // Volle Freigabe? (Android 14: „Nur ausgewählte Fotos“ reicht für neue Fotos nicht)
    fun vollZugriff(c: Context) = if (Build.VERSION.SDK_INT >= 33) hat(c, Manifest.permission.READ_MEDIA_IMAGES) else hat(c, Manifest.permission.READ_EXTERNAL_STORAGE)
    fun nurAuswahl(c: Context) = Build.VERSION.SDK_INT >= 34 && !vollZugriff(c) && hat(c, "android.permission.READ_MEDIA_VISUAL_USER_SELECTED")

    // Neue Medien seit dem letzten Stand, älteste zuerst
    fun neue(c: Context, seit: Long = stand(c)): List<Medium> {
        val liste = ArrayList<Medium>()
        val mitVideos = option(c, "videos", true)
        val screenshots = option(c, "screenshots", false)
        val quellen = buildList {
            add(MediaStore.Images.Media.EXTERNAL_CONTENT_URI to false)
            if (mitVideos) add(MediaStore.Video.Media.EXTERNAL_CONTENT_URI to true)
        }
        for ((basis, video) in quellen) {
            val spalten = mutableListOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.DATE_TAKEN)
            val pfadSpalte = if (Build.VERSION.SDK_INT >= 29) MediaStore.MediaColumns.RELATIVE_PATH else MediaStore.MediaColumns.DATA
            spalten += pfadSpalte
            val bedingung = StringBuilder("${MediaStore.MediaColumns.DATE_ADDED} > ? AND (${pfadSpalte} LIKE ?")
            val args = mutableListOf(seit.toString(), if (Build.VERSION.SDK_INT >= 29) "DCIM/%" else "%/DCIM/%")
            if (screenshots) { bedingung.append(" OR $pfadSpalte LIKE ?"); args += "%Screenshots%" }
            bedingung.append(")")
            runCatching {
                c.contentResolver.query(basis, spalten.toTypedArray(), bedingung.toString(), args.toTypedArray(), "${MediaStore.MediaColumns.DATE_ADDED} ASC")?.use { cur ->
                    while (cur.moveToNext()) {
                        val id = cur.getLong(0)
                        val pfad = cur.getString(5).orEmpty()
                        if (pfad.contains("/.") || pfad.startsWith(".")) continue          // versteckte Ordner (Papierkorb anderer Apps)
                        liste += Medium(ContentUris.withAppendedId(basis, id), id, cur.getString(1) ?: "datei_$id", cur.getLong(2), cur.getLong(3),
                            cur.getLong(4), video, pfad.trimEnd('/').substringAfterLast('/'))
                    }
                }
            }.onFailure { android.util.Log.w("CloudKamera", "Abfrage", it) }
        }
        return liste.sortedBy { it.hinzu }
    }

    // Zielordner: <Ziel>/<Jahr>/<Monat> nach Aufnahmedatum (auf Wunsch)
    fun zielOrdner(c: Context, m: Medium, basis: String = ziel(c)?.pfad ?: "/"): String {
        if (!option(c, "monate", true)) return basis
        val ms = if (m.aufgenommen > 0) m.aufgenommen else m.hinzu * 1000
        val k = Calendar.getInstance().apply { timeInMillis = ms }
        return basis.trimEnd('/') + "/%04d/%02d".format(k.get(Calendar.YEAR), k.get(Calendar.MONTH) + 1)
    }

    // Öffnen mit Ortsangaben (ohne „Medien-Standort“ entfernt Android GPS aus den Bildern)
    fun oeffnen(c: Context, m: Medium) = c.contentResolver.openInputStream(
        if (Build.VERSION.SDK_INT >= 29 && hat(c, Manifest.permission.ACCESS_MEDIA_LOCATION)) runCatching { MediaStore.setRequireOriginal(m.uri) }.getOrDefault(m.uri) else m.uri
    ) ?: error("Datei nicht lesbar")

    fun planen(c: Context, sofort: Boolean = false) {
        val wm = WorkManager.getInstance(c)
        if (!an(c)) { wm.cancelUniqueWork("kamera-neu"); wm.cancelUniqueWork("kamera-regel"); return }
        val netz = if (option(c, "wlan", true)) NetworkType.UNMETERED else NetworkType.CONNECTED
        val grund = Constraints.Builder().setRequiredNetworkType(netz).setRequiresCharging(option(c, "laden", false))
        val ausloeser = grund
            .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
            .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
            .setTriggerContentMaxDelay(15, TimeUnit.SECONDS)
            .build()
        val bedingt = Constraints.Builder().setRequiredNetworkType(netz).setRequiresCharging(option(c, "laden", false)).build()
        wm.enqueueUniqueWork("kamera-neu", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<KameraArbeit>().setConstraints(if (sofort) bedingt else ausloeser).setInputData(androidx.work.workDataOf("ausloeser" to true)).build())
        wm.enqueueUniquePeriodicWork("kamera-regel", ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<KameraArbeit>(6, TimeUnit.HOURS).setConstraints(bedingt).build())
    }

    // Eine Runde: alles Neue hochladen. Vorhandene Dateien (gleicher Name, gleiche Größe) werden übersprungen.
    suspend fun runde(c: Context, fortschritt: suspend (Int, Int) -> Unit = { _, _ -> }, hoch: suspend (Medium, String) -> Unit = { m, o -> hochladen(c, m, o) }): Int {
        val z = ziel(c) ?: return 0
        val liste = neue(c)
        if (liste.isEmpty()) return 0
        val vorhanden = HashMap<String, Map<String, Long>>()
        var n = 0
        for ((i, m) in liste.withIndex()) {
            fortschritt(i, liste.size)
            val ordner = zielOrdner(c, m, z.pfad)
            val da = vorhanden.getOrPut(ordner) {
                runCatching { Api.ordner(z.repo, ordner).filter { !it.ordner }.associate { it.name to it.groesse } }.getOrElse { Api.ordnerAnlegen(z.repo, ordner); emptyMap() }
            }
            if (da[m.name] != m.groesse) { hoch(m, ordner); n++ }
            p(c).edit().putLong("stand", m.hinzu).apply()                                  // nach jedem Erfolg: nie doppelt
        }
        return n
    }

    private suspend fun hochladen(c: Context, m: Medium, ordner: String) {
        val z = ziel(c) ?: return
        Api.hochladen(z.repo, ordner, m.name, m.groesse, { oeffnen(c, m) }, ueberschreiben = true) { _, _ -> }
    }

    fun statusSetzen(c: Context, s: String) = p(c).edit().putString("status", s).apply()

    // Für die Tageszusammenfassung und die Warnung „klappt seit Tagen nicht“ (Wachdienst)
    fun gesichert(c: Context, n: Int) {
        val heute = java.time.LocalDate.now().toString()
        val alt = if (p(c).getString("tag", "") == heute) p(c).getInt("heuteZahl", 0) else 0
        p(c).edit().putString("tag", heute).putInt("heuteZahl", alt + n).putLong("zuletztOk", System.currentTimeMillis()).apply()
    }
    fun heuteGesichert(c: Context) = if (p(c).getString("tag", "") == java.time.LocalDate.now().toString()) p(c).getInt("heuteZahl", 0) else 0
    fun zuletztOk(c: Context) = p(c).getLong("zuletztOk", 0L)
}

class KameraArbeit(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        val c = applicationContext
        try {
            Konto.laden(c)
            if (!Konto.verbunden || !KameraUpload.an(c) || !KameraUpload.vollZugriff(c)) return Result.success()
            if (Konto.verbindungPruefen() == "offline") return Result.retry()
            var gesamt = 0
            val n = KameraUpload.runde(c, fortschritt = { i, alle ->
                gesamt = alle
                if (alle > 3) runCatching { setForeground(vordergrund(c, i, alle)) }
            })
            val jetzt = java.text.SimpleDateFormat("dd.MM. HH:mm", java.util.Locale.GERMANY).format(java.util.Date())
            KameraUpload.statusSetzen(c, if (n == 0 && gesamt == 0) "Geprüft $jetzt · nichts Neues" else "Zuletzt $jetzt · $n gesichert")
            KameraUpload.gesichert(c, n)
            if (n > 0) withContext(Dispatchers.Main) { runCatching { Fotos.laden(c); FotoEinlesen.starten(c) } }
            return Result.success()
        } catch (e: Exception) {
            android.util.Log.w("CloudKamera", "Runde", e)
            KameraUpload.statusSetzen(c, "Fehler: ${e.message}")
            return if (runAttemptCount < 5) Result.retry() else Result.failure()
        } finally {
            if (inputData.getBoolean("ausloeser", false)) KameraUpload.planen(c)          // Auslöser für das nächste neue Foto
        }
    }

    private fun vordergrund(c: Context, i: Int, alle: Int): ForegroundInfo {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("kamera", "Kamera-Upload", NotificationManager.IMPORTANCE_LOW))
        val n = NotificationCompat.Builder(c, "kamera").setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Sichere Fotos").setContentText("${i + 1} von $alle").setProgress(alle, i, false).setOngoing(true).build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(4711, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(4711, n)
    }
}

// ── Einstellungen: Karte im Fotobereich ──
@Composable
fun KameraKarte(ordnerWaehlen: (String, (Ablage) -> Unit) -> Unit) {
    val c = LocalContext.current
    var an by remember { mutableStateOf(KameraUpload.an(c)) }
    var ziel by remember { mutableStateOf(KameraUpload.ziel(c)) }
    var neu by remember { mutableIntStateOf(0) }
    var anzahlVorhanden by remember { mutableStateOf<Int?>(null) }
    val erlauben = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { erg ->
        if (KameraUpload.vollZugriff(c) && ziel != null) { KameraUpload.einschalten(c, ziel!!); an = true }
        else if (KameraUpload.nurAuswahl(c)) Meldungen.zeigen("Nur ausgewählte Fotos freigegeben – für den Kamera-Upload „Alle erlauben“ wählen.")
        else Meldungen.zeigen("Ohne Zugriff auf Fotos kann nichts gesichert werden.")
        neu++
    }
    LaunchedEffect(an, neu) { anzahlVorhanden = if (an && KameraUpload.vollZugriff(c)) withContext(Dispatchers.IO) { KameraUpload.neue(c, 0).size } else null }
    Karte {
        Text("Kamera-Upload", style = Schrift.abschnitt, color = Farbe.text)
        Schalter("Neue Fotos automatisch sichern", an, unter = "Sobald ein Foto oder Video entsteht – Kamerabilder aus DCIM") { soll ->
            if (!soll) { KameraUpload.ausschalten(c); an = false; return@Schalter }
            val weiter: (Ablage) -> Unit = { a -> ziel = a; erlauben.launch(KameraUpload.berechtigungen()) }
            if (ziel == null) ordnerWaehlen("Ziel für den Kamera-Upload", weiter) else weiter(ziel!!)
        }
        if (KameraUpload.nurAuswahl(c)) {
            Text("Android gibt nur ausgewählte Fotos frei – neue Fotos werden so nicht gesichert.", style = Schrift.klein, color = Farbe.rot)
            Knopf("Alle Fotos erlauben", art = KnopfArt.NORMAL) {
                c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", c.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        if (an) {
            ziel?.let { z ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Ziel", style = Schrift.klein, color = Farbe.leise)
                        Text(ortText(z.repoName, z.pfad), style = Schrift.zeile, color = Farbe.text)
                    }
                    Knopf("Ändern", art = KnopfArt.TEXT) { ordnerWaehlen("Ziel für den Kamera-Upload") { a -> ziel = a; KameraUpload.einschalten(c, a) } }
                }
            }
            var videos by remember { mutableStateOf(KameraUpload.option(c, "videos", true)) }
            var wlan by remember { mutableStateOf(KameraUpload.option(c, "wlan", true)) }
            var laden by remember { mutableStateOf(KameraUpload.option(c, "laden", false)) }
            var monate by remember { mutableStateOf(KameraUpload.option(c, "monate", true)) }
            var screenshots by remember { mutableStateOf(KameraUpload.option(c, "screenshots", false)) }
            Schalter("Videos auch", videos) { videos = it; KameraUpload.optionSetzen(c, "videos", it) }
            Schalter("Screenshots auch", screenshots) { screenshots = it; KameraUpload.optionSetzen(c, "screenshots", it) }
            Schalter("Nur im WLAN", wlan, unter = "Sonst auch über mobile Daten") { wlan = it; KameraUpload.optionSetzen(c, "wlan", it) }
            Schalter("Nur beim Laden", laden) { laden = it; KameraUpload.optionSetzen(c, "laden", it) }
            Schalter("Ordner nach Jahr und Monat", monate, unter = "z. B. Kamera/2026/11") { monate = it; KameraUpload.optionSetzen(c, "monate", it) }
            KameraUpload.status(c)?.let { Text(it, style = Schrift.klein, color = if (it.startsWith("Fehler")) Farbe.rot else Farbe.leise) }
            if (KameraUpload.stand(c) > 0 && (anzahlVorhanden ?: 0) > 0) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Gesichert wird ab dem Einschalten. Auf dem Handy liegen schon $anzahlVorhanden Fotos und Videos.", style = Schrift.klein, color = Farbe.leise)
                Knopf("Vorhandene auch sichern") { KameraUpload.vorhandeneAuch(c); Meldungen.zeigen("Wird gesichert – bereits Vorhandenes wird übersprungen"); neu++ }
            }
        }
    }
}
