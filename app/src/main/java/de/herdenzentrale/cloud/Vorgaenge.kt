package de.herdenzentrale.cloud

import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// ── Lange Vorgänge: Hochladen, Kopieren, Verschieben, Löschen, Herunterladen ──
// Laufen in einem Vordergrund-Dienst weiter, auch wenn man die App verlässt. Fortschritt in der Benachrichtigung,
// am Ende eine Meldung (in der App) bzw. Benachrichtigung (draußen) – bei Fehlern mit „Erneut“.

// Eine Datei oder ein Ordner irgendwo in einer Cloud
data class Objekt(val repo: String, val repoName: String, val pfad: String, val ordner: Boolean) {
    val name get() = pfad.trimEnd('/').substringAfterLast('/')
}

object Hinweise {
    const val VORGAENGE = "vorgaenge"; const val FERTIG = "vorgaenge-fertig"; const val SPEICHER = "speicher"; const val NEUES = "neues"; const val KAMERA = "kamera"
    fun kanaele(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(VORGAENGE, "Laufende Vorgänge", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(FERTIG, "Vorgänge fertig oder fehlgeschlagen", NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(SPEICHER, "Speicher fast voll", NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(NEUES, "Neues in beobachteten Ordnern", NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(KAMERA, "Kamera-Upload", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(ImpressionWerk.KANAL, "Neue Impressions", NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(ScreenshotAuto.KANAL, "Screenshots ergänzen", NotificationManager.IMPORTANCE_DEFAULT))
    }
    fun appOeffnen(c: Context): PendingIntent = PendingIntent.getActivity(c, 0,
        Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
    fun zeigen(c: Context, kanal: String, nr: Int, titel: String, text: String, aktion: NotificationCompat.Action? = null, intent: Intent? = null) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(c, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) return
        kanaele(c)
        val n = NotificationCompat.Builder(c, kanal).setSmallIcon(R.drawable.ic_stat_sortaurus).setContentTitle(titel).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(intent?.let { PendingIntent.getActivity(c, nr, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) } ?: appOeffnen(c))
            .setAutoCancel(true)
            .apply { aktion?.let { addAction(it) } }.build()
        c.getSystemService(NotificationManager::class.java).notify(nr, n)
    }
}

class Vorgang(val titel: String, val arbeit: suspend (Vorgang) -> String) {
    val id = naechste++
    val stand = mutableStateOf("Wartet …")
    val anteil = mutableStateOf<Float?>(null)
    @Volatile var fehler: String? = null
    companion object { private var naechste = 1 }
}

object Vorgaenge {
    val liste = mutableStateListOf<Vorgang>()             // wartend und laufend
    val fertig = mutableIntStateOf(0)                     // zählt hoch, wenn einer fertig ist → Ordner neu laden
    internal val schlange = ConcurrentLinkedQueue<Vorgang>()
    internal val fehlgeschlagen = HashMap<Int, Vorgang>()
    @Volatile var appSichtbar = false                     // in der App reicht die Meldung unten

    fun starten(c: Context, v: Vorgang) {
        liste += v; schlange += v
        ContextCompat.startForegroundService(c, Intent(c, VorgangDienst::class.java))
    }
    fun starten(c: Context, titel: String, arbeit: suspend (Vorgang) -> String) = starten(c, Vorgang(titel, arbeit))
}

class VorgangDienst : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    override fun onBind(intent: Intent?): IBinder? = null

    private fun laufend(v: Vorgang?): android.app.Notification =
        NotificationCompat.Builder(this, Hinweise.VORGAENGE).setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(v?.titel ?: "Sortaurus").setContentText(v?.stand?.value ?: "")
            .setProgress(100, ((v?.anteil?.value ?: 0f) * 100).toInt(), v?.anteil?.value == null)
            .setOngoing(true).setContentIntent(Hinweise.appOeffnen(this))
            .apply { if (Vorgaenge.schlange.size > 0) setSubText("noch ${Vorgaenge.schlange.size} weitere") }.build()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Hinweise.kanaele(this)
        intent?.getIntExtra("erneut", -1)?.takeIf { it >= 0 }?.let { id ->
            Vorgaenge.fehlgeschlagen.remove(id)?.let { alt -> Vorgang(alt.titel, alt.arbeit).also { Vorgaenge.liste += it; Vorgaenge.schlange += it } }
            getSystemService(NotificationManager::class.java).cancel(5000 + id)
        }
        val n = laufend(Vorgaenge.schlange.peek())
        if (Build.VERSION.SDK_INT >= 29) startForeground(4720, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(4720, n)
        if (job?.isActive != true) job = scope.launch { abarbeiten() }
        return START_NOT_STICKY
    }

    private suspend fun abarbeiten() {
        val nm = getSystemService(NotificationManager::class.java)
        while (true) {
            val v = Vorgaenge.schlange.poll() ?: break
            v.stand.value = "Startet …"
            // Fortschritt höchstens zweimal je Sekunde in die Benachrichtigung
            val melder = scope.launch { while (true) { nm.notify(4720, laufend(v)); kotlinx.coroutines.delay(500) } }
            val beginn = System.currentTimeMillis()
            val ergebnis = runCatching { v.arbeit(v) }
            melder.cancel()
            Vorgaenge.liste.remove(v)
            Vorgaenge.fertig.intValue++
            val dauer = System.currentTimeMillis() - beginn
            ergebnis.onSuccess { text ->
                Meldungen.zeigen(text)
                if (!Vorgaenge.appSichtbar && dauer > 3000) Hinweise.zeigen(this, Hinweise.FERTIG, 5000 + v.id, v.titel, text)
            }.onFailure { e ->
                val grund = if (e is java.io.IOException) "Keine Verbindung: ${e.message}" else (e.message ?: "Fehler")
                v.fehler = grund
                Vorgaenge.fehlgeschlagen[v.id] = v
                Meldungen.zeigen("${v.titel}: $grund", "Erneut") { Vorgaenge.fehlgeschlagen.remove(v.id)?.let { Vorgaenge.starten(applicationContext, Vorgang(it.titel, it.arbeit)) } }
                val erneut = PendingIntent.getService(this, v.id, Intent(this, VorgangDienst::class.java).putExtra("erneut", v.id), PendingIntent.FLAG_IMMUTABLE)
                Hinweise.zeigen(this, Hinweise.FERTIG, 5000 + v.id, "${v.titel} – nicht geklappt", grund,
                    NotificationCompat.Action(0, "Erneut", erneut))
            }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }
    private fun CoroutineScope.cancel() = (coroutineContext[Job])?.cancel()
}

// ── Die Aktionen für Dateien und Ordner (einzeln oder mehrere gewählt) ──
object DateiAktionen {
    // Was die Oberfläche gerade zeigen soll (Hauptteil zeichnet die Fenster)
    class ZielAuftrag(val objekte: List<Objekt>, val verschieben: Boolean)
    val zielWahl = mutableStateOf<ZielAuftrag?>(null)
    val loeschenFrage = mutableStateOf<List<Objekt>?>(null)
    val umbenennen = mutableStateOf<Objekt?>(null)

    private fun mehrzahl(n: Int, eins: String, viele: String) = if (n == 1) "1 $eins" else "$n $viele"
    private fun was(l: List<Objekt>) = if (l.size == 1) "„${l[0].name}“" else mehrzahl(l.size, "Element", "Elemente")

    fun kopieren(c: Context, l: List<Objekt>, ziel: Ablage, verschieben: Boolean) {
        Vorgaenge.starten(c, if (verschieben) "Verschiebe ${was(l)}" else "Kopiere ${was(l)}") { v ->
            val fertig = java.util.concurrent.atomic.AtomicInteger(0)
            fun eltern(o: Objekt) = o.pfad.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" }
            val zu = l.filter { o -> !(o.repo == ziel.repo && eltern(o) == ziel.pfad.trimEnd('/').ifEmpty { "/" } && verschieben) }
            // Seafile → Seafile (gleiches Konto): ein Auftrag je Quellordner
            val zs = runCatching { Speicherorte.fuer(ziel.repo) }.getOrNull()
            val (sammel, rest) = zu.partition { o -> zs is SeafileSpeicher && runCatching { Speicherorte.fuer(o.repo) }.getOrNull() === zs }
            sammel.groupBy { it.repo to eltern(it) }.forEach { (k, teil) ->
                v.stand.value = "${fertig.get() + 1} von ${l.size} · ${teil.size} aus „${k.second.substringAfterLast('/').ifEmpty { "/" }}“"
                (zs as SeafileSpeicher).sammelMehrere(if (verschieben) "move" else "copy", k.first, k.second, teil.map { it.name }, ziel.repo, ziel.pfad)
                fertig.addAndGet(teil.size); v.anteil.value = fertig.get().toFloat() / l.size
            }
            // alles andere: bis zu 3 gleichzeitig (über das Handy zwischen Clouds dauert jede Datei, gleichzeitig geht es schneller)
            val sperre = kotlinx.coroutines.sync.Semaphore(3)
            kotlinx.coroutines.coroutineScope { rest.map { o -> async { sperre.withPermit {
                val auf = { n: String -> v.stand.value = "${fertig.get() + 1} von ${l.size} · $n" }
                auf(o.name)
                if (verschieben) Api.verschieben(o.repo, o.pfad, ziel.repo, ziel.pfad, o.ordner, auf)
                else Api.kopieren(o.repo, o.pfad, ziel.repo, ziel.pfad, o.ordner, auf)
                fertig.incrementAndGet(); v.anteil.value = fertig.get().toFloat() / l.size
            } } }.awaitAll() }
            for (o in zu) {
                if (verschieben) {
                    Offline.favoriten.filter { it.repo == o.repo && it.pfad == o.pfad }.forEach { Offline.entfernen(it) }
                    withContext(Dispatchers.Main) { runCatching { FotoEinlesen.umgezogen(o.repo, o.pfad, ziel.repo, ziel.pfad, o.ordner) } }
                }
            }
            // Fotos/Musik/Videos: Ziel- und Quellordner sofort neu einlesen (sonst erst beim nächsten Besuch des Bereichs)
            withContext(Dispatchers.Main) { runCatching { Pruefen.fotos(c, true); Pruefen.musik(c, true); Pruefen.videos(c, true) } }
            "${if (l.size == 1) "„${l[0].name}“" else mehrzahl(l.size, "Element", "Elemente")} ${if (verschieben) "verschoben" else "kopiert"} nach „${ziel.name}“"
        }
    }

    fun loeschen(c: Context, l: List<Objekt>) {
        Vorgaenge.starten(c, "Lösche ${was(l)}") { v ->
            val weg = Api.loeschenMehrere(l.map { it.repo to it.pfad }) { n -> v.anteil.value = n.toFloat() / l.size; v.stand.value = "$n von ${l.size}" }
            val ok = weg.size
            weg.forEach { (r, p) -> Offline.favoriten.filter { it.repo == r && it.pfad == p }.forEach { Offline.entfernen(it) } }
            if (ok == 1) "„${l[0].name}“ gelöscht" else "$ok gelöscht"
        }
    }

    fun offline(c: Context, l: List<Objekt>) {
        Vorgaenge.starten(c, "Offline: ${was(l)}") { v ->
            for ((i, o) in l.withIndex()) {
                v.anteil.value = i.toFloat() / l.size; v.stand.value = "${i + 1} von ${l.size} · ${o.name}"
                Offline.hinzufuegen(Favorit(o.repo, o.repoName, o.pfad, o.ordner))
            }
            if (l.size == 1) "„${l[0].name}“ offline verfügbar" else "${l.size} offline verfügbar"
        }
    }

    // Herunterladen in den Download-Ordner des Handys (Download/Sortaurus); Ordner als ZIP
    fun herunterladen(c: Context, l: List<Objekt>) {
        Vorgaenge.starten(c, "Lade ${was(l)} herunter") { v ->
            for ((i, o) in l.withIndex()) {
                v.anteil.value = i.toFloat() / l.size
                val name = if (o.ordner) o.name.ifEmpty { o.repoName } + ".zip" else o.name
                withContext(Dispatchers.IO) {
                    Download.schreiben(c, name) { aus ->
                        if (o.ordner) ZipOutputStream(aus).use { zip -> zipOrdner(o.repo, o.pfad, "", zip) { v.stand.value = "${i + 1} von ${l.size} · $it" } }
                        else { v.stand.value = "${i + 1} von ${l.size} · ${o.name}"; laden(o.repo, o.pfad, aus) }
                    }
                }
            }
            if (l.size == 1) "„${l[0].name}“ unter Downloads/Sortaurus gespeichert" else "${l.size} unter Downloads/Sortaurus gespeichert"
        }
    }

    // Teilen an andere Apps: Dateien aufs Handy holen, dann das Teilen-Menü (Ordner gehen nicht)
    fun teilen(c: Context, l: List<Objekt>) {
        val dateien = l.filter { !it.ordner }
        if (dateien.isEmpty()) { Meldungen.zeigen("Ordner lassen sich nicht teilen – nur Dateien"); return }
        Vorgaenge.starten(c, "Bereite ${was(dateien)} zum Teilen vor") { v ->
            val ordner = File(c.cacheDir, "teilen").apply { deleteRecursively(); mkdirs() }
            val uris = ArrayList<Uri>()
            for ((i, o) in dateien.withIndex()) {
                v.anteil.value = i.toFloat() / dateien.size; v.stand.value = "${i + 1} von ${dateien.size} · ${o.name}"
                val f = File(ordner, o.name)
                Offline.lokal(o.repo, o.pfad)?.copyTo(f, overwrite = true) ?: Api.herunterladen(o.repo, o.pfad, f)
                uris += androidx.core.content.FileProvider.getUriForFile(c, c.packageName + ".dateien", f)
            }
            withContext(Dispatchers.Main) {
                val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
                        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                i.type = "*/*"; i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                c.startActivity(Intent.createChooser(i, "Teilen").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            if (dateien.size == 1) "Bereit zum Teilen" else "${dateien.size} Dateien bereit zum Teilen"
        }
    }

    private fun laden(repo: String, pfad: String, aus: OutputStream) {
        val link = kotlinx.coroutines.runBlocking { Api.downloadLink(repo, pfad) }
        val v = (URL(link).openConnection() as HttpURLConnection).apply { connectTimeout = 15_000; readTimeout = 60_000 }
        if (v.responseCode !in 200..299) throw java.io.IOException("Download fehlgeschlagen (${v.responseCode})")
        v.inputStream.use { it.copyTo(aus, 64 * 1024) }
    }

    private fun zipOrdner(repo: String, pfad: String, vorn: String, zip: ZipOutputStream, stand: (String) -> Unit) {
        val liste = kotlinx.coroutines.runBlocking { Api.ordner(repo, pfad) }
        if (liste.isEmpty() && vorn.isNotEmpty()) { zip.putNextEntry(ZipEntry("$vorn/")); zip.closeEntry() }
        for (e in liste) {
            val p = pfad.trimEnd('/') + "/" + e.name
            val n = if (vorn.isEmpty()) e.name else "$vorn/${e.name}"
            if (e.ordner) zipOrdner(repo, p, n, zip, stand)
            else { stand(e.name); zip.putNextEntry(ZipEntry(n).apply { time = e.geaendert * 1000 }); laden(repo, p, zip); zip.closeEntry() }
        }
    }
}

// In den öffentlichen Download-Ordner schreiben (ab Android 10 ohne Erlaubnis; davor in den App-Ordner unter Android/data)
object Download {
    fun schreiben(c: Context, name: String, inhalt: (OutputStream) -> Unit) {
        if (Build.VERSION.SDK_INT >= 29) {
            val werte = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Sortaurus")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val r = c.contentResolver
            val uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, werte) ?: throw java.io.IOException("Download-Ordner nicht erreichbar")
            try {
                r.openOutputStream(uri)!!.use(inhalt)
                r.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) { r.delete(uri, null, null); throw e }
        } else {
            val ordner = File(c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "Sortaurus").apply { mkdirs() }
            File(ordner, name).outputStream().use(inhalt)
        }
    }
}
