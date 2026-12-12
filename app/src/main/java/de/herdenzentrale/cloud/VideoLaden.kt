package de.herdenzentrale.cloud

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import android.os.IBinder
import androidx.annotation.OptIn
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.resume

// ── Videos fürs Handy: Originalfassung oder „klein für unterwegs“ (das Handy rechnet auf 720p um) ──
object VideoLaden {
    data class Auftrag(val datei: VideoDatei, val titel: String, val klein: Boolean)
    data class Fertig(val pfad: String, val klein: Boolean, val groesse: Long, val untertitel: List<String>)

    val warteschlange = mutableStateListOf<Auftrag>()
    val fortschritt = mutableStateMapOf<String, Float>()           // Dateischlüssel → 0…1
    val fertig = mutableStateMapOf<String, Fertig>()               // Dateischlüssel → Datei auf dem Handy
    private var geladen = false
    private lateinit var prefs: android.content.SharedPreferences

    // Kleine Fassung: 720p, H.264, etwa 2,5 Mbit/s Bild + Ton
    const val KLEIN_BITRATE = 2_500_000
    fun kleinGroesse(d: VideoDatei) = if (d.dauer > 0) (KLEIN_BITRATE + 160_000L) / 8 * d.dauer / 1000 else d.groesse / 4

    fun laden(c: Context) {
        if (geladen) return
        geladen = true
        prefs = c.applicationContext.getSharedPreferences("video-laden", Context.MODE_PRIVATE)
        runCatching {
            val j = JSONObject(prefs.getString("fertig", "{}") ?: "{}")
            j.keys().forEach { k ->
                val o = j.getJSONObject(k)
                val ut = o.optJSONArray("u")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
                val f = Fertig(o.getString("p"), o.optBoolean("k"), o.optLong("g"), ut)
                if (File(f.pfad).isFile) fertig[k] = f
            }
        }
    }

    private fun merken() {
        val j = JSONObject()
        fertig.forEach { (k, f) -> j.put(k, JSONObject().put("p", f.pfad).put("k", f.klein).put("g", f.groesse).put("u", org.json.JSONArray(f.untertitel))) }
        prefs.edit().putString("fertig", j.toString()).apply()
    }

    fun datei(d: VideoDatei): File? = fertig[d.schluessel]?.pfad?.let { File(it) }?.takeIf { it.isFile }
    fun istGeladen(d: VideoDatei) = datei(d) != null
    fun laeuft(d: VideoDatei) = warteschlange.any { it.datei.schluessel == d.schluessel }

    fun ordner(c: Context): File = File(c.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: c.filesDir, "cloud").apply { mkdirs() }

    fun hinzufuegen(c: Context, d: VideoDatei, titel: String, klein: Boolean) {
        laden(c)
        if (istGeladen(d) || laeuft(d)) return
        warteschlange += Auftrag(d, titel, klein)
        fortschritt[d.schluessel] = 0f
        androidx.core.content.ContextCompat.startForegroundService(c, Intent(c, VideoLadeDienst::class.java))
    }

    fun abbrechen(d: VideoDatei) { warteschlange.removeAll { it.datei.schluessel == d.schluessel }; fortschritt.remove(d.schluessel); VideoLadeDienst.abbrechen(d.schluessel) }

    fun entfernen(c: Context, d: VideoDatei) {
        laden(c)
        fertig.remove(d.schluessel)?.let { f -> File(f.pfad).delete(); f.untertitel.forEach { File(it).delete() } }
        merken()
    }

    fun belegt(): Long = fertig.values.sumOf { File(it.pfad).length() }

    internal fun fertigMelden(d: VideoDatei, f: Fertig) { fertig[d.schluessel] = f; fortschritt.remove(d.schluessel); merken() }
}

// ── Der Dienst dazu (läuft weiter, wenn die App im Hintergrund ist) ──
@OptIn(UnstableApi::class)
class VideoLadeDienst : Service() {
    companion object {
        private const val KANAL = "videos-laden"
        private const val NR = 4711
        @Volatile private var aktuell: String? = null
        @Volatile private var transformer: Transformer? = null
        @Volatile private var abbruch: String? = null
        fun abbrechen(schluessel: String) { if (aktuell == schluessel) { abbruch = schluessel; transformer?.let { t -> android.os.Handler(android.os.Looper.getMainLooper()).post { runCatching { t.cancel() } } } } }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(KANAL, "Videos herunterladen", NotificationManager.IMPORTANCE_LOW))
        val typ = if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
                  else if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NR, meldung("Bereite vor …", 0f), typ)
        if (job?.isActive != true) job = scope.launch { abarbeiten() }
        return START_NOT_STICKY
    }

    private fun meldung(text: String, anteil: Float): Notification =
        NotificationCompat.Builder(this, KANAL).setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("Videos fürs Handy")
            .setContentText(text).setOngoing(true).setOnlyAlertOnce(true).setProgress(100, (anteil * 100).toInt(), anteil <= 0f).build()

    private fun zeigen(text: String, anteil: Float) = getSystemService(NotificationManager::class.java).notify(NR, meldung(text, anteil))

    private suspend fun abarbeiten() {
        Konto.laden(this); Videos.laden(this); VideoLaden.laden(this)
        var ok = 0; var fehler = 0
        while (VideoLaden.warteschlange.isNotEmpty()) {
            val a = VideoLaden.warteschlange.first()
            aktuell = a.datei.schluessel; abbruch = null
            val ergebnis = runCatching { if (a.klein) klein(a) else original(a) }
            ergebnis.onSuccess { ok++ }.onFailure {
                if (abbruch != a.datei.schluessel) { fehler++; android.util.Log.w("CloudVideo", "Laden ${a.datei.pfad}", it)
                    Meldungen.zeigen("„${a.titel}“ nicht geladen: " + (if (it is ExportException) "Das Handy kann dieses Format nicht umrechnen – lade die Originalfassung." else it.message)) }
            }
            VideoLaden.warteschlange.removeAll { it.datei.schluessel == a.datei.schluessel }
            VideoLaden.fortschritt.remove(a.datei.schluessel)
            aktuell = null
        }
        if (ok > 0) Meldungen.zeigen(if (ok == 1) "1 Video ist jetzt auf dem Handy" else "$ok Videos sind jetzt auf dem Handy")
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun zielDatei(d: VideoDatei, endung: String) = File(VideoLaden.ordner(this), kurzHash(d.schluessel + d.id) + "." + endung)

    private suspend fun untertitelLaden(d: VideoDatei): List<String> = d.untertitel.mapNotNull { p ->
        runCatching {
            val f = File(VideoLaden.ordner(this), kurzHash(d.schluessel) + "-" + p.substringAfterLast('/'))
            Api.herunterladen(d.repo, p, f); f.path
        }.getOrNull()
    }

    private suspend fun original(a: VideoLaden.Auftrag) {
        val d = a.datei
        val ziel = zielDatei(d, d.endung.ifBlank { "mp4" })
        zeigen("Lade „${a.titel}“", 0f)
        var zuletzt = 0L
        Api.herunterladen(d.repo, d.pfad, ziel) { n, gesamt ->
            if (abbruch == d.schluessel) throw java.util.concurrent.CancellationException("abgebrochen")
            val anteil = if (gesamt > 0) n.toFloat() / gesamt else 0f
            val jetzt = System.currentTimeMillis()
            if (jetzt - zuletzt > 700) { zuletzt = jetzt; VideoLaden.fortschritt[d.schluessel] = anteil; zeigen("Lade „${a.titel}“ · ${(anteil * 100).toInt()} %", anteil) }
        }
        val ut = untertitelLaden(d)
        withContext(Dispatchers.Main) { VideoLaden.fertigMelden(d, VideoLaden.Fertig(ziel.path, false, ziel.length(), ut)) }
    }

    // Klein: direkt aus der Cloud lesen, auf 720p und ~2,5 Mbit/s umrechnen (Hardware-Encoder), Ton nach AAC
    private suspend fun klein(a: VideoLaden.Auftrag) {
        val d = a.datei
        val ziel = zielDatei(d, "mp4")
        val teil = File(ziel.path + ".teil.mp4").apply { delete() }
        zeigen("Rechne „${a.titel}“ klein", 0f)
        val c = this
        // Tonspur, die das Handy selbst entschlüsseln kann (AAC, Dolby) und lieber Deutsch
        val auswahl = androidx.media3.exoplayer.trackselection.TrackSelector.Factory { ctx ->
            DefaultTrackSelector(ctx).apply {
                parameters = buildUponParameters().setPreferredAudioMimeTypes(MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_MPEG, MimeTypes.AUDIO_OPUS)
                    .setPreferredAudioLanguages("de", "deu", "ger").build()
            }
        }
        val lader = DefaultAssetLoaderFactory(c, DefaultDecoderFactory.Builder(c).build(), Clock.DEFAULT,
            DefaultMediaSourceFactory(c).setDataSourceFactory(MusikCache.netz(c)), DataSourceBitmapLoader(c), auswahl)
        val encoder = DefaultEncoderFactory.Builder(c).setEnableFallback(true)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(VideoLaden.KLEIN_BITRATE).build()).build()
        val item = EditedMediaItem.Builder(MediaItem.fromUri(MusikQuelle.uri(d.repo, d.pfad)))
            .setEffects(Effects(emptyList(), listOf(Presentation.createForShortSide(720)))).build()
        suspendCancellableCoroutine { k ->
            val t = Transformer.Builder(c).setAssetLoaderFactory(lader).setEncoderFactory(encoder)
                .setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) { if (k.isActive) k.resume(Unit) }
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        if (k.isActive) k.resumeWith(Result.failure(exportException))
                    }
                }).build()
            transformer = t
            t.start(item, teil.path)
            k.invokeOnCancellation { runCatching { t.cancel() } }
            // Fortschritt abfragen
            scope.launch {
                val h = ProgressHolder()
                while (k.isActive) {
                    if (abbruch == d.schluessel) { runCatching { t.cancel() }; if (k.isActive) k.resumeWith(Result.failure(java.util.concurrent.CancellationException("abgebrochen"))); break }
                    if (t.getProgress(h) == Transformer.PROGRESS_STATE_AVAILABLE) {
                        VideoLaden.fortschritt[d.schluessel] = h.progress / 100f
                        zeigen("Rechne „${a.titel}“ klein · ${h.progress} %", h.progress / 100f)
                    }
                    delay(1000)
                }
            }
        }
        transformer = null
        teil.renameTo(ziel)
        val ut = untertitelLaden(d)
        VideoLaden.fertigMelden(d, VideoLaden.Fertig(ziel.path, true, ziel.length(), ut))
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
