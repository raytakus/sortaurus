package de.herdenzentrale.cloud

import androidx.compose.runtime.rememberCoroutineScope
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon as MIcon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.session.MediaSession
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

// ── Was gespielt werden soll (wird gesetzt, bevor der Video-Player startet) ──
object VideoAuftrag {
    enum class Modus { EINZELN, SERIE, FILMABEND }

    data class Eintrag(
        val datei: VideoDatei, val titel: String, val unter: String, val werk: String?,
        val alternativen: List<VideoDatei> = emptyList(),      // andere Fassungen (falls das Handy die erste nicht kann)
        val einblendung: String? = null,                         // Filmabend: „Samstag, 12. Juli · Zingst“
    )

    var liste: List<Eintrag> = emptyList(); private set
    var index = 0; private set
    var modus = Modus.EINZELN; private set
    var titel = ""; private set                                  // Filmabend: Titel des Ereignisses
    var startMs: Long? = null; private set

    fun starten(c: Context, liste: List<Eintrag>, index: Int = 0, modus: Modus = Modus.EINZELN, titel: String = "", startMs: Long? = null) {
        if (liste.isEmpty()) return
        this.liste = liste; this.index = index.coerceIn(0, liste.lastIndex); this.modus = modus; this.titel = titel; this.startMs = startMs
        Spieler.pausieren()
        c.startActivity(Intent(c, VideoActivity::class.java))
    }

    // Eine einzelne Datei aus „Dateien“ oder „Offline“
    fun datei(c: Context, q: Quelle) {
        val d = when (q) {
            is Quelle.Fern -> VideoDatei(q.bib.id, q.pfad, q.eintrag.dateiId, q.eintrag.groesse, q.eintrag.geaendert)
            is Quelle.Lokal -> VideoDatei(LOKAL, q.datei.path, "", q.datei.length(), q.datei.lastModified() / 1000)
        }
        starten(c, listOf(Eintrag(d, d.stamm, (if (q is Quelle.Fern) q.bib.name else "Offline"), null)))
    }

    const val LOKAL = "lokal"
}

// Deutsche Fehlertexte für die Wiedergabe (Musik und Video)
// Filmdiagnose: alles, was man zur Fehlersuche braucht – ohne Inhalte, nur Technik
@androidx.annotation.OptIn(UnstableApi::class)
fun filmDiagnose(d: VideoDatei?, e: PlaybackException, p: Player, t: Tracks?): String = buildString {
    appendLine("Sortaurus ${BuildConfig.VERSION_NAME} · Filmdiagnose ${java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.GERMANY).format(java.util.Date())}")
    appendLine("Gerät: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.SUPPORTED_ABIS.firstOrNull()}")
    d?.let { appendLine("Datei: ${it.pfad.substringAfterLast('/')} · ${groesseText(it.groesse)} · ${it.breite}×${it.hoehe} · ${it.vcodec}") }
    appendLine("Stelle: ${p.currentPosition / 1000} s von ${p.duration.takeIf { it > 0 }?.let { it / 1000 } ?: "?"} s")
    appendLine("Fehler: ${e.errorCodeName} (${e.errorCode})")
    generateSequence(e as Throwable) { it.cause }.forEach { appendLine("  ${it::class.java.name}: ${it.message}") }
    appendLine("Spuren:")
    t?.groups?.forEach { g -> for (i in 0 until g.length) { val f = g.getTrackFormat(i)
        appendLine("  ${when (g.type) { C.TRACK_TYPE_VIDEO -> "Bild"; C.TRACK_TYPE_AUDIO -> "Ton"; C.TRACK_TYPE_TEXT -> "Text"; else -> "?" }} " +
            "${f.sampleMimeType} ${f.codecs ?: ""} ${if (f.width > 0) "${f.width}×${f.height}" else ""} ${if (f.sampleRate > 0) "${f.sampleRate} Hz ${f.channelCount} K" else ""} " +
            "${if (f.bitrate > 0) "${f.bitrate / 1000} kbit/s" else ""} · ${if (g.isTrackSupported(i)) "kann" else "kann nicht"}${if (g.isTrackSelected(i)) " · gewählt" else ""}") } }
    appendLine("Decoder: ${FfmpegVideoDekoder.kann(MimeTypes.VIDEO_MP4V).let { if (it) "FFmpeg-MPEG-4 bereit" else "FFmpeg-MPEG-4 fehlt" }}")
}

// Bericht in die Cloud: <Bibliothek>/.sortaurus/diagnose/<Film>-<Zeit>.txt
suspend fun diagnoseSpeichern(d: VideoDatei, text: String): String {
    Api.ordnerAnlegen(d.repo, "/.sortaurus/diagnose")                  // samt Eltern; vorhanden ist kein Fehler (ordnerNeu legte bei Seafile „ (1)“ an)
    val name = d.pfad.substringAfterLast('/').substringBeforeLast('.').take(40) + "-" + java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.GERMANY).format(java.util.Date()) + ".txt"
    val b = text.toByteArray()
    Api.hochladen(d.repo, "/.sortaurus/diagnose", name, b.size.toLong(), { b.inputStream() }, ueberschreiben = true) { _, _ -> }
    return "Gespeichert in .sortaurus/diagnose"
}

fun wiedergabeFehlerText(e: PlaybackException): String {
    android.util.Log.w("CloudWiedergabe", "Fehler", e)
    val grund = generateSequence(e as Throwable) { it.cause }.toList()
    return when {
        grund.any { it is SeafileFehler && it.code == 404 } -> "Die Datei gibt es auf dem Server nicht mehr."
        grund.any { it is SeafileFehler && (it.code == 401 || it.code == 403) } -> "Keine Berechtigung für diese Datei."
        e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED || e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            grund.any { it is java.net.UnknownHostException || it is java.net.ConnectException || it is java.net.SocketTimeoutException } -> "Keine Verbindung zum Server."
        e.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS || e.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "Die Datei ließ sich nicht laden."
        e.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED || e.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            e.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> "Dieses Format kann das Handy nicht abspielen."
        e.errorCode in 3000..3999 -> "Die Datei ist beschädigt oder hat ein unbekanntes Format."
        e.errorCode in 4000..4999 -> "Dieses Format kann das Handy nicht abspielen."
        else -> "Fehler ${e.errorCodeName.removePrefix("ERROR_CODE_")}"
    }
}

// ── Zwischenspeicher für Videos: eigener Bereich (LRU), Vorausladen der nächsten Minuten ──
@OptIn(UnstableApi::class)
object VideoCache {
    private var cache: SimpleCache? = null

    @Synchronized fun cache(c: Context): SimpleCache = cache ?: SimpleCache(File(c.applicationContext.cacheDir, "video-zwischen"),
        LeastRecentlyUsedCacheEvictor(Videos.cacheMb() * 1024 * 1024), MusikCache.db(c)).also { cache = it }

    fun schluessel(d: VideoDatei) = d.schluessel + ":" + d.id

    // Dateien vom Handy direkt lesen, alles andere über den Zwischenspeicher aus der Cloud
    fun quelle(c: Context): DataSource.Factory {
        val app = c.applicationContext
        val ausCloud = CacheDataSource.Factory().setCache(cache(app)).setUpstreamDataSourceFactory(MusikCache.netz(app))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val direkt = DefaultDataSource.Factory(app)
        return DataSource.Factory { Weiche(ausCloud.createDataSource(), direkt.createDataSource()) }
    }

    private class Weiche(private val netz: DataSource, private val datei: DataSource) : DataSource {
        private var aktiv: DataSource? = null
        override fun addTransferListener(t: TransferListener) { netz.addTransferListener(t); datei.addTransferListener(t) }
        override fun open(spec: DataSpec): Long {
            val q = if (spec.uri.scheme == "file" || spec.uri.scheme == "content") datei else netz
            aktiv = q; return q.open(spec)
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = aktiv!!.read(buffer, offset, length)
        override fun getUri(): Uri? = aktiv?.uri
        override fun getResponseHeaders(): Map<String, List<String>> = aktiv?.responseHeaders ?: emptyMap()
        override fun close() { try { aktiv?.close() } finally { aktiv = null } }
    }

    private fun schreiber(c: Context) = CacheDataSource.Factory().setCache(cache(c)).setUpstreamDataSourceFactory(MusikCache.netz(c)).createDataSource()

    private fun stueckHolen(c: Context, d: VideoDatei, von: Long, laenge: Long) {
        val spec = DataSpec.Builder().setUri(MusikQuelle.uri(d.repo, d.pfad)).setKey(schluessel(d)).setPosition(von).setLength(laenge).build()
        CacheWriter(schreiber(c), spec, null, null).cache()
    }

    // Schneller Start: Anfang, Ende (Index bei manchen MP4) und die Weiterschau-Stelle schon mal holen
    fun anwaermen(c: Context, d: VideoDatei, startMs: Long = 0) {
        if (d.repo == VideoAuftrag.LOKAL || d.groesse <= 0 || Offline.lokal(d.repo, d.pfad) != null || VideoLaden.istGeladen(d)) return
        val app = c.applicationContext
        musikScope.launch {
            runCatching {
                MusikQuelle.aufloesen(DataSpec(MusikQuelle.uri(d.repo, d.pfad)))       // Link holen (für 40 Minuten gemerkt)
                stueckHolen(app, d, 0, minOf(d.groesse, 3L shl 20))
                if (d.groesse > 8L shl 20) stueckHolen(app, d, d.groesse - (1L shl 20), 1L shl 20)
                if (startMs > 0 && d.dauer > 0) stueckHolen(app, d, (d.groesse * startMs / d.dauer).coerceIn(0, d.groesse - 1), minOf(4L shl 20, d.groesse))
            }
        }
    }

    // Während der Wiedergabe: die nächsten Minuten in 4-MB-Stücken auf den Speicher holen (vor dem Puffer des Players)
    fun vorladen(c: Context, d: VideoDatei, position: () -> Long, gepuffert: () -> Long): Job? {
        if (d.repo == VideoAuftrag.LOKAL || d.dauer <= 0 || d.groesse <= 0 || Offline.lokal(d.repo, d.pfad) != null || VideoLaden.istGeladen(d)) return null
        val app = c.applicationContext
        val key = schluessel(d)
        return musikScope.launch {
            val stueck = 4L shl 20
            while (isActive) {
                val jetzt = position()
                val ab = d.groesse * maxOf(jetzt, gepuffert()) / d.dauer + (8L shl 20)
                val bis = minOf(d.groesse, d.groesse * (jetzt + 8 * 60_000) / d.dauer)
                var p = ab
                var luecke = -1L
                while (p < bis) {
                    val n = cache(app).getCachedLength(key, p, bis - p)
                    if (n < 0) { luecke = p; break }
                    p += maxOf(n, 1)
                }
                if (luecke < 0) { delay(4000); continue }
                val ok = runCatching { stueckHolen(app, d, luecke, minOf(stueck, d.groesse - luecke)) }.isSuccess
                if (!ok) delay(5000)
            }
        }
    }

    fun belegt(c: Context) = runCatching { cache(c).cacheSpace }.getOrDefault(0)
    fun leeren(c: Context) { val z = cache(c); z.keys.toList().forEach { runCatching { z.removeResource(it) } } }
}

// ── Der Video-Player: eigenes Fenster (Querformat, Vollbild, Bild-im-Bild) ──
@OptIn(UnstableApi::class)
class VideoActivity : ComponentActivity() {
    private var player: ExoPlayer? = null
    private var sitzung: MediaSession? = null
    val imBild = mutableStateOf(false)
    private var spielt = false
    private var seitenverhaeltnis = Rational(16, 9)

    companion object { const val PIP_UMSCHALTEN = "de.herdenzentrale.cloud.PIP_UMSCHALTEN" }

    private val empfaenger = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { player?.let { if (it.isPlaying) it.pause() else it.play() } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (VideoAuftrag.liste.isEmpty()) { finish(); return }
        Konto.laden(this); Videos.laden(this); Offline.bereit(this); Thema.laden(this); VideoLaden.laden(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars()); systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        val erste = VideoAuftrag.liste[VideoAuftrag.index].datei
        requestedOrientation = if (erste.hochkant) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val p = bauen()
        player = p
        sitzung = runCatching { MediaSession.Builder(this, p).setId("video").build() }.getOrNull()
        ContextCompat.registerReceiver(this, empfaenger, IntentFilter(PIP_UMSCHALTEN), ContextCompat.RECEIVER_NOT_EXPORTED)
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                spielt = isPlaying
                if (isPlaying) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                bildImBildEinstellen()
            }
            override fun onVideoSizeChanged(v: VideoSize) {
                if (v.width <= 0 || v.height <= 0) return
                val b = (v.width * v.pixelWidthHeightRatio).toInt()
                seitenverhaeltnis = Rational(b, v.height).let { r -> if (r.toFloat() > 2.39f) Rational(239, 100) else if (r.toFloat() < 0.42f) Rational(42, 100) else r }
                requestedOrientation = if (v.height > b) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                bildImBildEinstellen()
            }
        })
        val start = VideoAuftrag.liste[VideoAuftrag.index]
        p.setMediaItems(VideoAuftrag.liste.map { mediaItem(it.datei, it) }, VideoAuftrag.index, VideoAuftrag.startMs ?: VideoNutzer.startStelle(start.datei))
        p.prepare(); p.play()
        setContent { CloudThema { VideoOberflaeche(this, p) } }
    }

    private fun bauen(): ExoPlayer {
        val decoder = SortaurusRenderers(this).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON).setEnableDecoderFallback(true)
        val auswahl = DefaultTrackSelector(this).apply {
            parameters = buildUponParameters().setPreferredAudioLanguages("de", "deu", "ger").setPreferredTextLanguages("de", "deu", "ger")
                .setSelectUndeterminedTextLanguage(false).build()
        }
        // Schnell anfangen (1 s Puffer), dann großzügig puffern; das Vorausladen auf den Speicher kommt dazu
        val puffer = DefaultLoadControl.Builder().setBufferDurationsMs(25_000, 120_000, 1_000, 2_500).setBackBuffer(15_000, true).build()
        return ExoPlayer.Builder(this, decoder)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this, SortaurusExtraktoren()).setDataSourceFactory(VideoCache.quelle(this)))
            .setTrackSelector(auswahl).setLoadControl(puffer)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true).setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
            .build()
    }

    fun mediaItem(d: VideoDatei, e: VideoAuftrag.Eintrag): MediaItem {
        val geladen = VideoLaden.fertig[d.schluessel]?.takeIf { File(it.pfad).isFile }
        val lokal = if (d.repo == VideoAuftrag.LOKAL) File(d.pfad) else geladen?.let { File(it.pfad) } ?: Offline.lokal(d.repo, d.pfad)
        val uri = lokal?.let { Uri.fromFile(it) } ?: MusikQuelle.uri(d.repo, d.pfad)
        // Untertitel: heruntergeladen vom Handy, sonst aus der Cloud
        val quellen: List<Pair<String, Uri>> = when {
            d.repo == VideoAuftrag.LOKAL -> emptyList()
            geladen != null -> geladen.untertitel.map { it.substringAfterLast('/') to Uri.fromFile(File(it)) }
            else -> d.untertitel.map { it to MusikQuelle.uri(d.repo, it) }
        }
        val untertitel = quellen.map { (p, quelle) ->
            val n = p.substringAfterLast('/').lowercase()
            val sprache = when {
                Regex("[._ -](de|deu|ger|german|deutsch)[._ -]").containsMatchIn(n) -> "de"
                Regex("[._ -](en|eng|english|englisch)[._ -]").containsMatchIn(n) -> "en"
                else -> null
            }
            val erzwungen = n.contains("forced") || n.contains("erzwungen")
            MediaItem.SubtitleConfiguration.Builder(quelle)
                .setMimeType(when (n.substringAfterLast('.')) { "ass", "ssa" -> MimeTypes.TEXT_SSA; "vtt" -> MimeTypes.TEXT_VTT; else -> MimeTypes.APPLICATION_SUBRIP })
                .setLanguage(sprache).setLabel((sprache?.let { Videos.sprachName(it) } ?: n.substringBeforeLast('.')) + if (erzwungen) " (erzwungen)" else "")
                .setSelectionFlags(if (erzwungen) C.SELECTION_FLAG_FORCED else 0).build()
        }
        return MediaItem.Builder().setUri(uri).setMediaId(d.schluessel).setCustomCacheKey(VideoCache.schluessel(d))
            .setSubtitleConfigurations(untertitel)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(e.titel).setSubtitle(e.unter).build()).build()
    }

    // Andere Fassung probieren (z. B. HD statt 4K), wenn das Handy die erste nicht kann
    fun fassungWechseln(): Boolean {
        val p = player ?: return false
        val i = p.currentMediaItemIndex
        val e = VideoAuftrag.liste.getOrNull(i) ?: return false
        val versucht = p.currentMediaItem?.mediaId
        val naechste = e.alternativen.firstOrNull { it.schluessel != versucht && it.schluessel != e.datei.schluessel } ?: return false
        val pos = p.currentPosition
        p.replaceMediaItem(i, mediaItem(naechste, e))
        p.seekTo(i, pos); p.prepare(); p.play()
        Meldungen.zeigen("Spiele die ${naechste.aufloesung.ifBlank { "andere" }}-Fassung")
        return true
    }

    fun bildImBildParameter(): PictureInPictureParams? {
        if (Build.VERSION.SDK_INT < 26) return null
        val aktion = RemoteAction(Icon.createWithResource(this, if (spielt) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play),
            if (spielt) "Pause" else "Abspielen", if (spielt) "Pause" else "Abspielen",
            PendingIntent.getBroadcast(this, 0, Intent(PIP_UMSCHALTEN).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        return PictureInPictureParams.Builder().setAspectRatio(seitenverhaeltnis).setActions(listOf(aktion))
            .apply { if (Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(spielt).setSeamlessResizeEnabled(true) }.build()
    }

    private fun bildImBildEinstellen() { if (Build.VERSION.SDK_INT >= 26) runCatching { bildImBildParameter()?.let { setPictureInPictureParams(it) } } }

    fun bildImBild() { if (Build.VERSION.SDK_INT >= 26) runCatching { bildImBildParameter()?.let { enterPictureInPictureMode(it) } } }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT in 26..30 && spielt) bildImBild()
    }

    override fun onPictureInPictureModeChanged(an: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(an, newConfig)
        imBild.value = an
    }

    fun stelleSichern() {
        val p = player ?: return
        val i = p.currentMediaItemIndex
        val e = VideoAuftrag.liste.getOrNull(i) ?: return
        val dauer = p.duration.takeIf { it > 0 } ?: return
        val d = e.datei.let { orig -> if (p.currentMediaItem?.mediaId == orig.schluessel) orig else e.alternativen.firstOrNull { it.schluessel == p.currentMediaItem?.mediaId } ?: orig }
        VideoNutzer.stelle(d, e.werk, p.currentPosition, dauer)
    }

    override fun onStop() {
        super.onStop()
        stelleSichern()
        // Ohne Bild-im-Bild anhalten; wurde das kleine Fenster geschlossen, ganz beenden
        if (!isInPictureInPictureMode) player?.pause()
        if (imBild.value) finish()
    }

    override fun onDestroy() {
        stelleSichern()
        VideoNutzer.jetztSichern()
        runCatching { unregisterReceiver(empfaenger) }
        sitzung?.release(); sitzung = null
        player?.release(); player = null
        super.onDestroy()
    }
}

// ── Oberfläche über dem Bild: Bedienung, Gesten, Einblendungen ──
private val WEISS = Color.White
private val SCHLEIER = Color.Black.copy(alpha = 0.55f)

@OptIn(UnstableApi::class)
@Composable
fun VideoOberflaeche(a: VideoActivity, p: ExoPlayer) {
    val c = a
    var sichtbar by remember { mutableStateOf(true) }
    var gesperrt by remember { mutableStateOf(false) }
    var zoom by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var gepuffert by remember { mutableLongStateOf(0L) }
    var dauer by remember { mutableLongStateOf(0L) }
    var laeuft by remember { mutableStateOf(false) }
    var laedt by remember { mutableStateOf(true) }
    var index by remember { mutableIntStateOf(p.currentMediaItemIndex) }
    var fehler by remember { mutableStateOf<String?>(null) }
    var technik by remember { mutableStateOf<String?>(null) }     // kleine Zeile für die Fehlersuche (Code, Spuren, Ursache)
    var bericht by remember { mutableStateOf<String?>(null) }     // ausführlich, für „Filmdiagnose speichern“
    var berichtStand by remember { mutableStateOf<String?>(null) }
    val berichtScope = rememberCoroutineScope()
    var ziehen by remember { mutableStateOf<Long?>(null) }          // Position beim Ziehen des Reglers
    var sprung by remember { mutableStateOf<Pair<Boolean, Int>?>(null) }   // Doppeltipp: (vor?, Sekunden)
    var regler by remember { mutableStateOf<Pair<ImageVector, Float>?>(null) } // Helligkeit/Lautstärke-Anzeige
    var blatt by remember { mutableStateOf(false) }
    var fernseher by remember { mutableStateOf(false) }
    var naechsteAbgebrochen by remember { mutableStateOf(false) }
    var einblendung by remember { mutableStateOf<String?>(null) }
    var weiterHinweis by remember { mutableStateOf(VideoNutzer.startStelle(VideoAuftrag.liste[VideoAuftrag.index].datei).takeIf { it > 0 && VideoAuftrag.startMs == null }) }
    var stocken by remember { mutableIntStateOf(0) }
    var langsamGemeldet by remember { mutableStateOf(false) }
    var tracks by remember { mutableStateOf(p.currentTracks) }
    var tempo by remember { mutableFloatStateOf(1f) }
    var schwarz by remember { mutableFloatStateOf(0f) }
    val audio = remember { c.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val eintrag = VideoAuftrag.liste.getOrNull(index)

    // Zustand des Players regelmäßig übernehmen
    LaunchedEffect(Unit) {
        while (true) {
            position = p.currentPosition; gepuffert = p.bufferedPosition; dauer = p.duration.coerceAtLeast(0)
            laeuft = p.isPlaying; laedt = p.playbackState == Player.STATE_BUFFERING
            // Filmabend: am Ende jedes Clips weich abblenden
            if (VideoAuftrag.modus == VideoAuftrag.Modus.FILMABEND && dauer > 0) schwarz = if (dauer - position < 450 && p.hasNextMediaItem()) 1f else 0f
            delay(if (VideoAuftrag.modus == VideoAuftrag.Modus.FILMABEND) 80 else 250)
        }
    }
    // Stelle alle 10 s merken
    LaunchedEffect(Unit) { while (true) { delay(10_000); if (p.isPlaying) a.stelleSichern() } }
    // Bedienung nach 3,5 s ausblenden, solange es läuft
    LaunchedEffect(sichtbar, laeuft, ziehen, blatt) { if (sichtbar && laeuft && ziehen == null && !blatt) { delay(3500); sichtbar = false } }
    LaunchedEffect(sprung) { if (sprung != null) { delay(750); sprung = null } }
    LaunchedEffect(regler) { if (regler != null) { delay(900); regler = null } }
    LaunchedEffect(weiterHinweis) { if (weiterHinweis != null) { delay(7000); weiterHinweis = null } }
    LaunchedEffect(einblendung) { if (einblendung != null) { delay(3200); einblendung = null } }

    // Vorausladen für die aktuelle Datei
    DisposableEffect(index) {
        val d = VideoAuftrag.liste.getOrNull(index)?.datei
        val job = d?.let { VideoCache.vorladen(c, it, { position }, { gepuffert }) }
        // nächste Datei schon anwärmen
        VideoAuftrag.liste.getOrNull(index + 1)?.let { VideoCache.anwaermen(c, it.datei, VideoNutzer.startStelle(it.datei)) }
        onDispose { job?.cancel() }
    }

    DisposableEffect(p) {
        val l = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                a.stelleSichern()
                index = p.currentMediaItemIndex; naechsteAbgebrochen = false; p.pauseAtEndOfMediaItems = false; fehler = null; stocken = 0
                val e = VideoAuftrag.liste.getOrNull(index)
                if (VideoAuftrag.modus == VideoAuftrag.Modus.FILMABEND) e?.einblendung?.let { einblendung = it }
                // Serie: an der gemerkten Stelle der nächsten Folge weiter
                if (VideoAuftrag.modus == VideoAuftrag.Modus.SERIE && e != null &&
                    (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK))
                    VideoNutzer.startStelle(e.datei).takeIf { it > 0 }?.let { p.seekTo(it) }
            }
            override fun onTracksChanged(t: Tracks) { tracks = t }
            override fun onPlayerError(error: PlaybackException) {
                val format = error.errorCode in 4000..4999 || error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
                if (format && a.fassungWechseln()) return
                fehler = wiedergabeFehlerText(error)
                technik = listOfNotNull(error.errorCodeName.removePrefix("ERROR_CODE_"),
                    p.videoFormat?.let { "Bild ${it.sampleMimeType?.substringAfter('/')} ${it.width}×${it.height}" },
                    p.audioFormat?.let { "Ton ${it.sampleMimeType?.substringAfter('/')} ${it.sampleRate} Hz" },
                    generateSequence(error as Throwable) { it.cause }.last().let { "${it::class.simpleName}: ${it.message?.take(80)}" }).joinToString(" · ")
                bericht = filmDiagnose(VideoAuftrag.liste.getOrNull(p.currentMediaItemIndex)?.datei, error, p, tracks); berichtStand = null
                sichtbar = true
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_BUFFERING && p.currentPosition > 5000) stocken++
                if (state == Player.STATE_ENDED && !p.hasNextMediaItem()) { a.stelleSichern(); a.finish() }
            }
            override fun onPlaybackParametersChanged(pp: androidx.media3.common.PlaybackParameters) { tempo = pp.speed }
        }
        p.addListener(l)
        if (VideoAuftrag.modus == VideoAuftrag.Modus.FILMABEND) einblendung = VideoAuftrag.titel.ifBlank { null }
        onDispose { p.removeListener(l) }
    }
    // Netz zu langsam für die Datei: einmal ehrlich sagen
    LaunchedEffect(stocken) {
        val d = eintrag?.datei ?: return@LaunchedEffect
        if (stocken >= 2 && !langsamGemeldet && d.bitrate > 0) {
            langsamGemeldet = true
            Meldungen.zeigen("Die Verbindung ist zu langsam für diese Datei (braucht etwa ${d.bitrate / 1_000_000 + 1} Mbit/s). Tipp: vorher herunterladen.")
        }
    }

    val imBild = a.imBild.value
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // Das Bild selbst (mit Untertiteln)
        AndroidView(factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                player = p
                setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                setKeepContentOnPlayerReset(true)
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                subtitleView?.apply {
                    setApplyEmbeddedStyles(true); setFractionalTextSize(0.055f); setBottomPaddingFraction(0.07f)
                    setStyle(CaptionStyleCompat(android.graphics.Color.WHITE, android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT,
                        CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW, android.graphics.Color.BLACK, null))
                }
            }
        }, update = { v -> v.resizeMode = if (zoom) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT },
            modifier = Modifier.fillMaxSize())

        // Filmabend: weiche Übergänge
        val schwarzAnim by animateFloatAsState(schwarz, tween(380), label = "schwarz")
        if (schwarzAnim > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = schwarzAnim)))

        if (imBild) return@Box

        // Gesten: Tippen zeigt/verbirgt, Doppeltippen springt, links wischen = Helligkeit, rechts = Lautstärke, zwei Finger = Zoom
        Box(Modifier.fillMaxSize()
            .pointerInput(gesperrt) {
                detectTapGestures(
                    onTap = { sichtbar = !sichtbar },
                    onDoubleTap = { o ->
                        if (gesperrt) return@detectTapGestures
                        val vor = o.x > size.width / 2
                        p.seekTo((p.currentPosition + if (vor) 10_000 else -10_000).coerceIn(0, maxOf(0, p.duration)))
                        sprung = vor to ((sprung?.takeIf { it.first == vor }?.second ?: 0) + 10)
                    })
            }
            .pointerInput(gesperrt) {
                if (gesperrt) return@pointerInput
                var links = true
                detectVerticalDragGestures(onDragStart = { o -> links = o.x < size.width / 2 }) { change, dy ->
                    val anteil = -dy / (size.height * 0.8f)
                    if (links) {
                        val w = a.window.attributes
                        val jetzt = if (w.screenBrightness < 0) 0.5f else w.screenBrightness
                        val neu = (jetzt + anteil).coerceIn(0.02f, 1f)
                        a.window.attributes = w.apply { screenBrightness = neu }
                        regler = Symbole.Helligkeit to neu
                    } else {
                        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        val ist = (regler?.takeIf { it.first == Symbole.Lautstaerke }?.second ?: (audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max))
                        val neu = (ist + anteil).coerceIn(0f, 1f)
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (neu * max).toInt(), 0)
                        regler = Symbole.Lautstaerke to neu
                    }
                    change.consume()
                }
            }
            .pointerInput(gesperrt) {
                if (gesperrt) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var faktor = 1f; var zwei = false
                    do {
                        val ev = awaitPointerEvent()
                        if (ev.changes.size >= 2) { zwei = true; faktor *= ev.calculateZoom() }
                    } while (ev.changes.any { it.pressed })
                    if (zwei) { if (faktor > 1.12f) zoom = true else if (faktor < 0.9f) zoom = false }
                }
            })

        // Doppeltipp-Anzeige
        sprung?.let { (vor, s) ->
            Box(Modifier.fillMaxHeight().fillMaxWidth(0.4f).align(if (vor) Alignment.CenterEnd else Alignment.CenterStart)
                .background(Brush.horizontalGradient(if (vor) listOf(Color.Transparent, Color.White.copy(alpha = 0.12f)) else listOf(Color.White.copy(alpha = 0.12f), Color.Transparent))),
                contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    MIcon(if (vor) Symbole.Vor10 else Symbole.Zurueck10, null, tint = WEISS, modifier = Modifier.size(40.dp))
                    Text((if (vor) "+" else "−") + "$s s", color = WEISS, style = Schrift.zeile.copy(fontWeight = FontWeight.Bold))
                }
            }
        }
        // Helligkeit / Lautstärke
        regler?.let { (sym, wert) ->
            Row(Modifier.align(Alignment.TopCenter).padding(top = 40.dp).clip(CircleShape).background(SCHLEIER).padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MIcon(sym, null, tint = WEISS, modifier = Modifier.size(22.dp))
                Box(Modifier.width(120.dp).height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.3f))) {
                    Box(Modifier.fillMaxWidth(wert).fillMaxHeight().background(WEISS))
                }
            }
        }
        // Filmabend-Einblendung (Titel, Tag, Ort)
        AnimatedVisibility(einblendung != null, Modifier.align(Alignment.BottomStart), enter = fadeIn(tween(600)), exit = fadeOut(tween(800))) {
            Column(Modifier.safeDrawingPadding().padding(start = 32.dp, bottom = 48.dp)) {
                Text(einblendung ?: "", color = WEISS, style = Schrift.anzeige.copy(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.ExtraBold))
                if (einblendung == VideoAuftrag.titel) Text("Erinnerungen", color = WEISS.copy(alpha = 0.75f), style = Schrift.zeile)
            }
        }

        // Bedienung
        AnimatedVisibility(sichtbar, enter = fadeIn(tween(180)), exit = fadeOut(tween(260))) {
            if (gesperrt) {
                Box(Modifier.fillMaxSize()) {
                    Row(Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = 24.dp).clip(CircleShape).background(SCHLEIER)
                        .antippen(form = CircleShape) { gesperrt = false }.padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MIcon(Symbole.Entsperrt, null, tint = WEISS, modifier = Modifier.size(20.dp))
                        Text("Entsperren", color = WEISS, style = Schrift.knopf)
                    }
                }
                return@AnimatedVisibility
            }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.7f), 0.25f to Color.Transparent,
                0.65f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.8f)))) {
                // oben: zurück, Titel, Fernseher, Ton & Untertitel, Bild-im-Bild
                Row(Modifier.fillMaxWidth().safeDrawingPadding().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    VKnopf(Symbole.Zurueck, "Zurück") { a.finish() }
                    Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        Text(eintrag?.titel ?: "", color = WEISS, style = Schrift.zeile.copy(fontWeight = FontWeight.Bold, fontSize = 17.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        eintrag?.unter?.takeIf { it.isNotBlank() }?.let { Text(it, color = WEISS.copy(alpha = 0.75f), style = Schrift.klein, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    VKnopf(Symbole.Fernseher, "Auf Fernseher") { fernseher = true }
                    VKnopf(Symbole.Untertitel, "Ton & Untertitel") { blatt = true }
                    if (Build.VERSION.SDK_INT >= 26) VKnopf(Symbole.BildImBild, "Bild im Bild") { a.bildImBild() }
                }
                // Mitte: zurück 10 s, Abspielen/Pause, vor 10 s
                Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(36.dp)) {
                    VKnopf(Symbole.Zurueck10, "10 Sekunden zurück", groesse = 56) { p.seekBack() }
                    Box(Modifier.size(76.dp).clip(CircleShape).background(SCHLEIER).antippen(form = CircleShape) {
                        if (p.isPlaying) p.pause() else { if (p.playbackState == Player.STATE_IDLE) p.prepare(); if (p.playbackState == Player.STATE_ENDED) p.seekToDefaultPosition(); p.play() }
                    }, contentAlignment = Alignment.Center) {
                        if (laedt && !laeuft) CircularProgressIndicator(color = WEISS, strokeWidth = 3.dp, modifier = Modifier.size(40.dp))
                        else MIcon(if (laeuft) Symbole.Pause else Symbole.Abspielen, if (laeuft) "Pause" else "Abspielen", tint = WEISS, modifier = Modifier.size(44.dp))
                    }
                    VKnopf(Symbole.Vor10, "10 Sekunden vor", groesse = 56) { p.seekForward() }
                }
                // unten: Zeit, Regler, Werkzeuge
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().safeDrawingPadding().padding(horizontal = 20.dp, vertical = 8.dp)) {
                    val anzeige = ziehen ?: position
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(zeitText(anzeige), color = WEISS, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold))
                        Spacer(Modifier.weight(1f))
                        // Restzeit erst zeigen, wenn die Länge bekannt ist (sonst stünde beim Laden „−0:00“ da)
                        if (dauer > 0) Text("−" + zeitText(maxOf(0, dauer - anzeige)), color = WEISS.copy(alpha = 0.8f), style = Schrift.klein)
                    }
                    ZeitRegler(anzeige, gepuffert, dauer, { ziehen = it }) { ms -> p.seekTo(ms); ziehen = null }
                    Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        VWerkzeug(Symbole.Schloss, "Sperren") { gesperrt = true; sichtbar = true }
                        VWerkzeug(Symbole.Zoom, if (zoom) "Ganzes Bild" else "Füllen") { zoom = !zoom }
                        VWerkzeug(Symbole.Tempo, if (tempo == 1f) "Tempo" else tempoText(tempo)) { blatt = true }
                        Spacer(Modifier.weight(1f))
                        if (p.hasNextMediaItem()) {
                            VWerkzeug(Symbole.Weiter, if (VideoAuftrag.modus == VideoAuftrag.Modus.SERIE) "Nächste Folge" else "Nächstes") { a.stelleSichern(); p.seekToNextMediaItem() }
                        }
                    }
                }
            }
        }

        // Weiter an der gemerkten Stelle – oder von vorn
        weiterHinweis?.let { ms ->
            Row(Modifier.align(Alignment.BottomStart).safeDrawingPadding().padding(start = 20.dp, bottom = 110.dp).clip(RoundedCornerShape(14.dp)).background(SCHLEIER)
                .padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Weiter bei ${zeitText(ms)}", color = WEISS, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold))
                Text("Von vorn", color = Farbe.akzentUmgekehrt, style = Schrift.knopf,
                    modifier = Modifier.padding(start = 8.dp).antippen(form = CircleShape) { p.seekTo(0); weiterHinweis = null }.padding(horizontal = 12.dp, vertical = 10.dp))
            }
        }

        // Serie: nächste Folge gegen Ende anbieten (10 s Countdown)
        val naechste = VideoAuftrag.liste.getOrNull(index + 1)
        val rest = dauer - position
        if (VideoAuftrag.modus == VideoAuftrag.Modus.SERIE && naechste != null && dauer > 120_000 && rest in 1..30_000 && !naechsteAbgebrochen && fehler == null) {
            NaechsteFolgeKarte(naechste, rest, { a.stelleSichern(); p.seekToNextMediaItem() }) { naechsteAbgebrochen = true; p.pauseAtEndOfMediaItems = true }
        }

        // Fehler
        fehler?.let { f ->
            Column(Modifier.align(Alignment.Center).padding(32.dp).widthIn(max = 420.dp).clip(RoundedCornerShape(22.dp)).background(Color(0xEE1B1B1F)).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MIcon(Symbole.Fehler, null, tint = Farbe.rot, modifier = Modifier.size(32.dp))
                Text("Wiedergabe gestoppt", color = WEISS, style = Schrift.titel)
                Text(f, color = WEISS.copy(alpha = 0.8f), style = Schrift.text, textAlign = TextAlign.Center)
                technik?.let { Text(it, color = WEISS.copy(alpha = 0.5f), style = Schrift.mini, textAlign = TextAlign.Center) }
                val d = VideoAuftrag.liste.getOrNull(p.currentMediaItemIndex)?.datei
                if (bericht != null && d != null) {
                    if (berichtStand == null) Knopf("Filmdiagnose speichern", art = KnopfArt.TEXT, symbol = Symbole.Info) {
                        berichtStand = "Speichere …"
                        berichtScope.launch { berichtStand = runCatching { diagnoseSpeichern(d, bericht!!) }.getOrElse { "Nicht gespeichert: ${it.message}" } }
                    } else Text(berichtStand!!, color = WEISS.copy(alpha = 0.7f), style = Schrift.klein, textAlign = TextAlign.Center)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Knopf("Schließen", art = KnopfArt.TEXT) { a.finish() }
                    Knopf("Nochmal", art = KnopfArt.HAUPT) { fehler = null; p.prepare(); p.play() }
                }
            }
        }
    }

    if (blatt) TonUntertitelBlatt(p, tracks, tempo) { blatt = false }
    if (fernseher) FernseherBlatt { fernseher = false }
}

@Composable
private fun VKnopf(symbol: ImageVector, text: String, groesse: Int = 48, onClick: () -> Unit) {
    Box(Modifier.size(groesse.dp).clip(CircleShape).antippen(form = CircleShape, onClick = onClick), contentAlignment = Alignment.Center) {
        MIcon(symbol, text, tint = WEISS, modifier = Modifier.size((groesse * 0.5f).dp))
    }
}

@Composable
private fun VWerkzeug(symbol: ImageVector, text: String, onClick: () -> Unit) {
    Row(Modifier.clip(CircleShape).antippen(form = CircleShape, onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MIcon(symbol, null, tint = WEISS, modifier = Modifier.size(20.dp))
        Text(text, color = WEISS, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), maxLines = 1)
    }
}

// Zeitleiste: Gepuffertes heller, Daumen zum Ziehen
@Composable
private fun ZeitRegler(position: Long, gepuffert: Long, dauer: Long, ziehen: (Long) -> Unit, loslassen: (Long) -> Unit) {
    var breite by remember { mutableIntStateOf(1) }
    var aktuell by remember { mutableLongStateOf(0L) }
    val anteil = if (dauer > 0) position.toFloat() / dauer else 0f
    Box(Modifier.fillMaxWidth().height(36.dp)
        .onSizeChanged { breite = it.width }
        .pointerInput(dauer) {
            detectTapGestures { o -> if (dauer > 0) loslassen((o.x / size.width * dauer).toLong().coerceIn(0, dauer)) }
        }
        .pointerInput(dauer) {
            detectHorizontalDragGestures(
                onDragStart = { o -> aktuell = (o.x / size.width * dauer).toLong(); ziehen(aktuell) },
                onDragEnd = { loslassen(aktuell) }, onDragCancel = { loslassen(aktuell) }) { ch, _ ->
                aktuell = (ch.position.x / size.width * dauer).toLong().coerceIn(0, maxOf(0, dauer)); ziehen(aktuell)
            }
        }, contentAlignment = Alignment.CenterStart) {
        Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f)))
        if (dauer > 0) Box(Modifier.fillMaxWidth((gepuffert.toFloat() / dauer).coerceIn(0f, 1f)).height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.45f)))
        Box(Modifier.fillMaxWidth(anteil.coerceIn(0f, 1f)).height(4.dp).clip(CircleShape).background(Farbe.akzentUmgekehrt))
        // Daumen am Ende des gespielten Teils
        val dichte = androidx.compose.ui.platform.LocalDensity.current.density
        Box(Modifier.padding(start = (((breite * anteil.coerceIn(0f, 1f)) / dichte).dp - 8.dp).coerceAtLeast(0.dp)).size(16.dp).clip(CircleShape).background(WEISS))
    }
}

@Composable
private fun NaechsteFolgeKarte(naechste: VideoAuftrag.Eintrag, rest: Long, jetzt: () -> Unit, abbrechen: () -> Unit) {
    val bis = 10_000L
    val zaehler = ((rest - (30_000 - bis)).coerceAtLeast(0) / 1000).toInt()
    LaunchedEffect(zaehler) { if (rest <= 30_000 - bis + 400) jetzt() }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.align(Alignment.BottomEnd).safeDrawingPadding().padding(end = 20.dp, bottom = 100.dp).widthIn(max = 320.dp)
            .clip(RoundedCornerShape(18.dp)).background(Color(0xEE1B1B1F)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Nächste Folge", color = WEISS.copy(alpha = 0.7f), style = Schrift.mini.copy(fontWeight = FontWeight.Bold))
            Text(naechste.titel, color = WEISS, style = Schrift.zeile.copy(fontWeight = FontWeight.Bold), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Knopf("Abbrechen", art = KnopfArt.TEXT, onClick = abbrechen)
                Knopf(if (zaehler > 0) "Abspielen · $zaehler" else "Abspielen", art = KnopfArt.HAUPT, symbol = Symbole.Abspielen, onClick = jetzt)
            }
        }
    }
}

// Ton, Untertitel und Tempo wählen
@OptIn(UnstableApi::class)
@Composable
private fun TonUntertitelBlatt(p: ExoPlayer, t: Tracks, tempo: Float, schliessen: () -> Unit) {
    Blatt(schliessen, scrollen = false) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            BlattTitel("Ton")
            val ton = t.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
            if (ton.isEmpty()) BlattHinweis("Keine Tonspur")
            ton.forEach { g ->
                for (i in 0 until g.length) {
                    if (!g.isTrackSupported(i, true)) continue
                    val f = g.getTrackFormat(i)
                    val kanaele = when (f.channelCount) { 1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> if (f.channelCount > 0) "${f.channelCount} Kanäle" else "" }
                    val name = listOfNotNull(Videos.sprachName(f.language ?: ""), f.sampleMimeType?.let { VideoEinlesen.codecName(it) }, kanaele.ifBlank { null }).joinToString(" · ")
                    WahlZeile(name, f.label, g.isTrackSelected(i)) {
                        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
                    }
                }
            }
            BlattTitel("Untertitel")
            val text = t.groups.filter { it.type == C.TRACK_TYPE_TEXT }
            val aus = p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT) || text.none { it.isSelected }
            WahlZeile("Aus", null, aus) {
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            }
            text.forEach { g ->
                for (i in 0 until g.length) {
                    if (!g.isTrackSupported(i, true)) continue
                    val f = g.getTrackFormat(i)
                    val name = f.label ?: Videos.sprachName(f.language ?: "")
                    val erzwungen = f.selectionFlags and C.SELECTION_FLAG_FORCED != 0
                    WahlZeile(name + if (erzwungen && f.label == null) " (erzwungen)" else "", f.sampleMimeType?.let { VideoEinlesen.codecName(it) }, !aus && g.isTrackSelected(i)) {
                        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
                    }
                }
            }
            BlattTitel("Tempo")
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0.75f, 1f, 1.25f, 1.5f, 2f).forEach { s -> Chip(tempoText(s), gewaehlt = tempo == s, onClick = { p.setPlaybackSpeed(s) }) }
            }
        }
    }
}

@Composable
private fun ColumnScope.BlattTitel(text: String) =
    Text(text, style = Schrift.abschnitt, color = Farbe.text, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 4.dp))

@Composable
private fun BlattHinweis(text: String) = Text(text, style = Schrift.klein, color = Farbe.leise, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))

@Composable
private fun WahlZeile(titel: String, unter: String?, gewaehlt: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().antippen(federn = false, onClick = onClick).padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
            if (gewaehlt) MIcon(Symbole.Haken, null, tint = Farbe.akzent, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(titel, style = Schrift.zeile.copy(fontWeight = if (gewaehlt) FontWeight.Bold else FontWeight.Medium), color = if (gewaehlt) Farbe.akzent else Farbe.text)
            unter?.takeIf { it.isNotBlank() }?.let { Text(it, style = Schrift.klein, color = Farbe.leise) }
        }
    }
}

// „Auf Fernseher“: in Etappe 2 kommen hier Chromecast- und DLNA-Geräte dazu; jetzt schon: Bildschirm spiegeln
@Composable
fun FernseherBlatt(schliessen: () -> Unit) {
    val c = androidx.compose.ui.platform.LocalContext.current
    Blatt(schliessen) {
        BlattKopf("Auf dem Fernseher abspielen", "Geräte im WLAN") { NeuKachel(Symbole.Fernseher, 52.dp) }
        BlattPunkt(Symbole.Spiegeln, "Bildschirm spiegeln", unter = "Über die Android-Funktion (Miracast, Smart View). Bild und Ton kommen vom Handy.") {
            schliessen()
            val versuche = listOf(Intent(android.provider.Settings.ACTION_CAST_SETTINGS), Intent("android.settings.CAST_SETTINGS"), Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS))
            val ok = versuche.any { i -> runCatching { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false) }
            if (!ok) Meldungen.zeigen("Dein Handy bietet das Spiegeln hier nicht an")
        }
        Text("Chromecast und Smart-TVs (DLNA) erscheinen hier mit dem nächsten Ausbau.", style = Schrift.klein, color = Farbe.leise,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
    }
}
