package de.herdenzentrale.cloud

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Virtualizer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

// ── Wiedergabe-Adressen: cloudmusik://<bibliothek>?p=<pfad> wird erst beim Abspielen in einen frischen Seafile-Link übersetzt ──
// (Seafile-Links laufen nach einer Stunde ab; eine lange Warteschlange darf deshalb keine fertigen Links enthalten.)
object MusikQuelle {
    private val links = ConcurrentHashMap<String, Pair<String, Long>>()

    fun uri(repo: String, pfad: String): Uri = Uri.Builder().scheme("cloudmusik").authority(repo).appendQueryParameter("p", pfad).build()

    @androidx.annotation.OptIn(UnstableApi::class)
    fun aufloesen(spec: DataSpec): DataSpec {
        if (spec.uri.scheme != "cloudmusik") return spec
        val repo = spec.uri.authority ?: return spec
        val pfad = spec.uri.getQueryParameter("p") ?: return spec
        val schluessel = "$repo:$pfad"
        val frisch = links[schluessel]?.takeIf { System.currentTimeMillis() - it.second < 40 * 60_000L }?.first
        val link = frisch ?: runBlocking { Api.downloadLink(repo, pfad) }.also { links[schluessel] = it to System.currentTimeMillis() }
        return spec.withUri(Uri.parse(link))
    }
}

// ── Zwischenspeicher: gehörte Titel (begrenzt) und heruntergeladene Titel (bleiben, bis man sie löscht) ──
@androidx.annotation.OptIn(UnstableApi::class)
object MusikCache {
    private var lru: SimpleCache? = null
    private var dauer: SimpleCache? = null
    private var db: StandaloneDatabaseProvider? = null

    // Eine Datenbank für alle Zwischenspeicher (Musik und Video) – zwei Zugänge auf dieselbe Datei vertragen sich nicht
    @Synchronized fun db(c: Context) = db ?: StandaloneDatabaseProvider(c.applicationContext).also { db = it }

    @Synchronized fun zwischen(c: Context): SimpleCache = lru ?: SimpleCache(File(c.applicationContext.cacheDir, "musik-zwischen"),
        LeastRecentlyUsedCacheEvictor(groesse(c)), db(c)).also { lru = it }

    @Synchronized fun dauerhaft(c: Context): SimpleCache = dauer ?: SimpleCache(File(c.applicationContext.filesDir, "musik-offline"),
        NoOpCacheEvictor(), db(c)).also { dauer = it }

    fun groesse(c: Context): Long = c.getSharedPreferences("musik", Context.MODE_PRIVATE).getLong("cacheMb", 1024) * 1024 * 1024

    fun netz(c: Context): DataSource.Factory {
        val http = DefaultHttpDataSource.Factory().setUserAgent(MusikNetz.AGENT).setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000).setReadTimeoutMs(30_000)
        return ResolvingDataSource.Factory(DefaultDataSource.Factory(c.applicationContext, http)) { MusikQuelle.aufloesen(it) }
    }

    // Erst Heruntergeladenes, dann Zwischenspeicher, dann Netz
    fun quelle(c: Context): DataSource.Factory {
        val mitZwischen = CacheDataSource.Factory().setCache(zwischen(c)).setUpstreamDataSourceFactory(netz(c))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        return CacheDataSource.Factory().setCache(dauerhaft(c)).setUpstreamDataSourceFactory(mitZwischen)
            .setCacheWriteDataSinkFactory(null).setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    fun belegtZwischen(c: Context) = runCatching { zwischen(c).cacheSpace }.getOrDefault(0)
    fun belegtDauerhaft(c: Context) = runCatching { dauerhaft(c).cacheSpace }.getOrDefault(0)
    fun zwischenLeeren(c: Context) { val z = zwischen(c); z.keys.toList().forEach { runCatching { z.removeResource(it) } } }
}

fun cacheSchluessel(repo: String, s: Stueck) = "$repo:${s.pfad}:${s.id}"

// ── Herunterladen (offline hören) ──
@androidx.annotation.OptIn(UnstableApi::class)
object MusikLaden {
    val geladen = mutableStateListOf<String>()          // Cache-Schlüssel
    val warteschlange = mutableStateListOf<String>()     // Stück-Pfade, die noch laden
    val stand = mutableStateOf<String?>(null)
    private var job: Job? = null
    private var prefsGeladen = false

    private fun prefs(c: Context) = c.getSharedPreferences("musik", Context.MODE_PRIVATE)

    fun laden(c: Context) {
        if (prefsGeladen) return
        prefsGeladen = true
        geladen.clear(); geladen.addAll(prefs(c).getStringSet("geladen", emptySet()) ?: emptySet())
    }

    private fun merken(c: Context) = prefs(c).edit().putStringSet("geladen", geladen.toSet()).apply()

    fun istGeladen(k: Katalog, s: Stueck) = cacheSchluessel(k.ordner.repo, s) in geladen
    fun alleGeladen(k: Katalog, liste: List<Stueck>) = liste.isNotEmpty() && liste.all { istGeladen(k, it) }

    fun herunterladen(c: Context, liste: List<Stueck>) {
        val k = Musik.katalog.value ?: return
        val app = c.applicationContext
        liste.filter { !istGeladen(k, it) && it.pfad !in warteschlange }.forEach { warteschlange += it.pfad }
        if (job?.isActive == true) return
        job = musikScope.launch {
            val quelle = CacheDataSource.Factory().setCache(MusikCache.dauerhaft(app)).setUpstreamDataSourceFactory(MusikCache.netz(app))
            var fertig = 0
            while (warteschlange.isNotEmpty()) {
                val pfad = warteschlange.first()
                val s = k.nachPfad[pfad]
                if (s != null) {
                    stand.value = "Lädt ${s.titel} · noch ${warteschlange.size}"
                    val schluessel = cacheSchluessel(k.ordner.repo, s)
                    val ok = runCatching {
                        CacheWriter(quelle.createDataSource(), DataSpec.Builder().setUri(MusikQuelle.uri(k.ordner.repo, s.pfad)).setKey(schluessel).build(), null, null).cache()
                    }.isSuccess
                    withContext(Dispatchers.Main) { if (ok) { geladen += schluessel; merken(app); fertig++ } }
                }
                withContext(Dispatchers.Main) { warteschlange.remove(pfad) }
            }
            stand.value = null
            if (fertig > 0) Meldungen.zeigen(if (fertig == 1) "1 Titel heruntergeladen" else "$fertig Titel heruntergeladen")
        }
    }

    fun entfernen(c: Context, liste: List<Stueck>) {
        val k = Musik.katalog.value ?: return
        val cache = MusikCache.dauerhaft(c)
        for (s in liste) { val key = cacheSchluessel(k.ordner.repo, s); runCatching { cache.removeResource(key) }; geladen.remove(key) }
        merken(c)
    }
}

// ── Klang: Equalizer, Bass, Raumklang, Lautstärkeausgleich (Android-Audioeffekte auf der Wiedergabe) ──
object Klang {
    private var eq: Equalizer? = null
    private var bass: BassBoost? = null
    private var raum: Virtualizer? = null
    private var lauter: LoudnessEnhancer? = null
    private var prefs: android.content.SharedPreferences? = null

    val verfuegbar = mutableStateOf(false)
    val an = mutableStateOf(false)
    val baender = mutableStateListOf<Int>()           // Pegel je Band in Millibel
    val frequenzen = mutableStateListOf<Int>()        // Mittenfrequenz je Band in Hz
    val bereich = mutableStateOf(-1500 to 1500)
    val voreinstellungen = mutableStateListOf<String>()
    val voreinstellung = mutableIntStateOf(-1)        // -1 = eigene Einstellung
    val bassStaerke = mutableIntStateOf(0)            // 0…1000
    val raumStaerke = mutableIntStateOf(0)            // 0…1000
    val lautGewinn = mutableIntStateOf(0)             // 0…1000 mB

    fun anbinden(c: Context, sitzung: Int) {
        freigeben()
        prefs = c.getSharedPreferences("klang", Context.MODE_PRIVATE)
        val p = prefs!!
        runCatching {
            val e = Equalizer(0, sitzung); eq = e
            val r = e.bandLevelRange; bereich.value = r[0].toInt() to r[1].toInt()
            frequenzen.clear(); baender.clear()
            for (b in 0 until e.numberOfBands) {
                frequenzen += e.getCenterFreq(b.toShort()) / 1000
                baender += p.getInt("band$b", 0)
            }
            voreinstellungen.clear()
            for (i in 0 until e.numberOfPresets) voreinstellungen += voreinstellungName(e.getPresetName(i.toShort()))
            verfuegbar.value = true
        }.onFailure { verfuegbar.value = false; android.util.Log.w("CloudMusik", "Equalizer", it) }
        runCatching { bass = BassBoost(0, sitzung) }
        runCatching { raum = Virtualizer(0, sitzung) }
        runCatching { lauter = LoudnessEnhancer(sitzung) }
        an.value = p.getBoolean("an", false)
        voreinstellung.intValue = p.getInt("voreinstellung", -1)
        bassStaerke.intValue = p.getInt("bass", 0)
        raumStaerke.intValue = p.getInt("raum", 0)
        lautGewinn.intValue = p.getInt("laut", 0)
        anwenden()
    }

    private fun voreinstellungName(n: String) = when (n.lowercase()) {
        "normal" -> "Normal"; "classical" -> "Klassik"; "dance" -> "Dance"; "flat" -> "Neutral"; "folk" -> "Folk"
        "heavy metal" -> "Metal"; "hip hop" -> "Hip-Hop"; "jazz" -> "Jazz"; "pop" -> "Pop"; "rock" -> "Rock"
        else -> n
    }

    fun anwenden() {
        val e = eq
        runCatching {
            e?.setEnabled(an.value)
            if (e != null && an.value) {
                val v = voreinstellung.intValue
                if (v >= 0 && v < e.numberOfPresets) {
                    e.usePreset(v.toShort())
                    for (b in 0 until e.numberOfBands) if (b < baender.size) baender[b] = e.getBandLevel(b.toShort()).toInt()
                } else for (b in 0 until minOf(e.numberOfBands.toInt(), baender.size)) e.setBandLevel(b.toShort(), baender[b].toShort())
            }
        }
        runCatching { bass?.let { it.setEnabled(an.value && bassStaerke.intValue > 0); if (it.strengthSupported) it.setStrength(bassStaerke.intValue.toShort()) } }
        runCatching { raum?.let { it.setEnabled(an.value && raumStaerke.intValue > 0); if (it.strengthSupported) it.setStrength(raumStaerke.intValue.toShort()) } }
        runCatching { lauter?.let { it.setTargetGain(if (an.value) lautGewinn.intValue else 0); it.setEnabled(an.value && lautGewinn.intValue > 0) } }
        prefs?.edit()?.apply {
            putBoolean("an", an.value); putInt("voreinstellung", voreinstellung.intValue)
            putInt("bass", bassStaerke.intValue); putInt("raum", raumStaerke.intValue); putInt("laut", lautGewinn.intValue)
            baender.forEachIndexed { i, v -> putInt("band$i", v) }
        }?.apply()
    }

    fun bandSetzen(b: Int, wert: Int) { if (b < baender.size) { baender[b] = wert; voreinstellung.intValue = -1; anwenden() } }

    fun freigeben() {
        runCatching { eq?.release() }; runCatching { bass?.release() }; runCatching { raum?.release() }; runCatching { lauter?.release() }
        eq = null; bass = null; raum = null; lauter = null
    }
}

// ── Schlaf-Timer ──
object Schlaf {
    val ende = mutableStateOf<Long?>(null)          // Uhrzeit (ms), zu der angehalten wird
    val amTitelEnde = mutableStateOf(false)
    private var job: Job? = null

    fun minuten(m: Int) {
        aus()
        val bis = System.currentTimeMillis() + m * 60_000L
        ende.value = bis
        job = musikScope.launch {
            while (System.currentTimeMillis() < bis) delay(1000)
            withContext(Dispatchers.Main) {
                // die letzten Sekunden leiser werden lassen
                MusikDienst.spieler?.let { p ->
                    val v = p.volume
                    for (i in 10 downTo 0) { p.volume = v * i / 10f; delay(300) }
                    p.pause(); p.volume = v
                }
                ende.value = null
            }
        }
    }

    fun titelEnde() {
        aus()
        amTitelEnde.value = true
        MusikDienst.spieler?.pauseAtEndOfMediaItems = true
    }

    fun aus() {
        job?.cancel(); job = null; ende.value = null
        if (amTitelEnde.value) { amTitelEnde.value = false; MusikDienst.spieler?.pauseAtEndOfMediaItems = false }
    }
}

// ── Wiedergabe-Einträge aus dem Katalog bauen ──
object MusikItems {
    fun item(s: Stueck, k: Katalog, kontext: String? = null): MediaItem {
        val lokal = Offline.lokal(k.ordner.repo, s.pfad)
        val album = k.albumVon(s)
        val meta = MediaMetadata.Builder()
            .setTitle(s.titel).setArtist(s.kuenstlerName).setAlbumTitle(album?.name ?: s.album)
            .setAlbumArtist(album?.kuenstler).setGenre(s.genre.ifEmpty { null }).setTrackNumber(s.nr.takeIf { it > 0 })
            .setArtworkUri(k.coverVon(s)?.let { CoverProvider.uri(it) })
            .setIsPlayable(true).setIsBrowsable(false)
            .setMediaType(if (s.hoerbuch) MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER else MediaMetadata.MEDIA_TYPE_MUSIC)
            .build()
        return MediaItem.Builder().setMediaId("t:" + s.pfad + (kontext?.let { "@$it" } ?: ""))
            .setUri(lokal?.let { Uri.fromFile(it) } ?: MusikQuelle.uri(k.ordner.repo, s.pfad))
            .setCustomCacheKey(cacheSchluessel(k.ordner.repo, s)).setMediaMetadata(meta).build()
    }

    // Eine Audiodatei außerhalb des Musikordners (aus „Dateien“ geöffnet)
    fun datei(repo: String, pfad: String, lokal: File?): MediaItem {
        val name = pfad.substringAfterLast('/')
        val meta = MediaMetadata.Builder().setTitle(name.substringBeforeLast('.')).setArtist(pfad.substringBeforeLast('/').substringAfterLast('/'))
            .setIsPlayable(true).setIsBrowsable(false).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC).build()
        return MediaItem.Builder().setMediaId("f:$repo|$pfad").setUri(lokal?.let { Uri.fromFile(it) } ?: MusikQuelle.uri(repo, pfad))
            .setCustomCacheKey("$repo:$pfad").setMediaMetadata(meta).build()
    }

    // Eine Audiodatei auf dem Handy (Offline-Ordner)
    fun lokal(f: File): MediaItem = MediaItem.Builder().setMediaId("l:" + f.path).setUri(Uri.fromFile(f))
        .setMediaMetadata(MediaMetadata.Builder().setTitle(f.nameWithoutExtension).setArtist(f.parentFile?.name)
            .setIsPlayable(true).setIsBrowsable(false).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC).build()).build()

    fun ordner(id: String, titel: String, unter: String? = null, cover: String? = null, typ: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED): MediaItem =
        MediaItem.Builder().setMediaId(id).setMediaMetadata(MediaMetadata.Builder().setTitle(titel).setSubtitle(unter)
            .setArtworkUri(cover?.let { CoverProvider.uri(it) }).setIsBrowsable(true).setIsPlayable(false).setMediaType(typ).build()).build()

    // Stück zu einer Wiedergabe-ID (für Android Auto und den Dienst)
    fun aufloesen(id: String): MediaItem? {
        val k = Musik.katalog.value
        return when {
            id.startsWith("t:") && k != null -> k.nachPfad[id.removePrefix("t:").substringBefore('@')]?.let { item(it, k, id.substringAfter('@', "").ifEmpty { null }) }
            id.startsWith("l:") -> File(id.removePrefix("l:")).takeIf { it.isFile }?.let { lokal(it) }
            id.startsWith("f:") -> id.removePrefix("f:").split('|', limit = 2).takeIf { it.size == 2 }?.let { (r, p) -> datei(r, p, Offline.lokal(r, p)) }
            else -> null
        }
    }

    // Inhalt eines Ordners im Auto-Menü (und für „ganzes Album spielen“)
    fun stueckeVon(id: String, k: Katalog): List<Stueck> = when {
        id.startsWith("al:") -> k.albumNach[id.removePrefix("al:")]?.stuecke ?: emptyList()
        id.startsWith("pl:") -> Musik.playlisten.firstOrNull { "${it.repo}|${it.pfad}" == id.removePrefix("pl:") }?.eintraege?.mapNotNull { k.nachPfad[it] } ?: emptyList()
        id.startsWith("ku:") -> k.kuenstlerNach[id.removePrefix("ku:")]?.stuecke ?: emptyList()
        id.startsWith("ge:") -> k.genreNach[id.removePrefix("ge:")]?.stuecke ?: emptyList()
        id == "favoriten" -> MusikNutzer.favoritenTitel(k)
        else -> emptyList()
    }
}

// ── Albumcover für Benachrichtigung, Sperrbildschirm und Android Auto (content://…/<kennung>) ──
class CoverProvider : ContentProvider() {
    companion object {
        var autoritaet = "de.herdenzentrale.cloud.cover"
        fun uri(kennung: String): Uri = Uri.parse("content://$autoritaet/$kennung")
    }

    override fun onCreate(): Boolean { context?.let { autoritaet = it.packageName + ".cover" }; return true }

    // Wird auch von anderen Apps aufgerufen (Android Auto, Sperrbildschirm): eine unerwartete Ausnahme würde hier
    // über den Binder die ganze App beenden – darum alles als „Datei nicht gefunden“ melden.
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? = try {
        val kennung = uri.lastPathSegment?.takeIf { it.matches(Regex("[0-9a-f]{8,40}")) } ?: throw java.io.FileNotFoundException("unbekannt")
        val c = context ?: throw java.io.FileNotFoundException("kein Kontext")
        Musik.laden(c); Konto.laden(c)
        val f = Musik.coverDatei(kennung)
        if (!f.isFile) runBlocking { CoverAbruf.ausDerCloud(kennung) }
        if (f.isFile) ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY) else throw java.io.FileNotFoundException(kennung)
    } catch (e: java.io.FileNotFoundException) { throw e } catch (e: Throwable) { throw java.io.FileNotFoundException(e.message) }

    override fun getType(uri: Uri) = "image/jpeg"
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}

// ── Der Wiedergabedienst ──
@androidx.annotation.OptIn(UnstableApi::class)
class MusikDienst : MediaLibraryService() {
    companion object { @Volatile var spieler: ExoPlayer? = null }

    private var sitzung: MediaLibrarySession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var gehoertJob: Job? = null
    private var stelleJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        Konto.laden(this)
        Offline.bereit(this)
        Musik.laden(this)
        MusikLaden.laden(this)
        // Tondecoder aus FFmpeg nur, wenn das Handy ein Format selbst nicht kann (DTS, TrueHD …)
        val decoder = androidx.media3.exoplayer.DefaultRenderersFactory(this)
            .setExtensionRendererMode(androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        val p = ExoPlayer.Builder(this, decoder)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(MusikCache.quelle(this)))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(30_000)
            .build()
        val sid = Util.generateAudioSessionIdV21(this)
        p.setAudioSessionId(sid)
        Klang.anbinden(this, sid)
        p.addListener(Beobachter(p))
        spieler = p
        val oeffnen = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).putExtra("musik", true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        sitzung = MediaLibrarySession.Builder(this, p, Rueckruf()).setSessionActivity(oeffnen).build()
        wiederherstellen(p)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = sitzung

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = spieler
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        spieler?.let { merken(it) }
        sitzung?.run { player.release(); release() }
        sitzung = null; spieler = null
        Klang.freigeben()
        scope.cancel()
        MusikNutzer.jetztSichern()
        super.onDestroy()
    }

    // Warteschlange merken, damit sie nach einem Neustart wieder da ist (ohne loszuspielen)
    private fun merken(p: Player) {
        val ids = JSONArray(); for (i in 0 until p.mediaItemCount) ids.put(p.getMediaItemAt(i).mediaId)
        getSharedPreferences("musik", MODE_PRIVATE).edit().putString("warteschlange", JSONObject().put("ids", ids)
            .put("index", p.currentMediaItemIndex).put("ms", p.currentPosition).put("zufall", p.shuffleModeEnabled)
            .put("wiederholen", p.repeatMode).toString()).apply()
    }

    private fun wiederherstellen(p: ExoPlayer) {
        runCatching {
            val j = JSONObject(getSharedPreferences("musik", MODE_PRIVATE).getString("warteschlange", null) ?: return)
            val ids = j.getJSONArray("ids")
            val items = (0 until ids.length()).mapNotNull { MusikItems.aufloesen(ids.getString(it)) }
            if (items.isEmpty()) return
            p.setMediaItems(items, j.optInt("index").coerceIn(0, items.lastIndex), j.optLong("ms"))
            p.shuffleModeEnabled = j.optBoolean("zufall"); p.repeatMode = j.optInt("wiederholen")
        }
    }

    private inner class Beobachter(private val p: ExoPlayer) : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            merken(p)
            // „gehört“ zählt, wenn ein Titel 20 s lief
            gehoertJob?.cancel()
            val id = mediaItem?.mediaId ?: return
            gehoertJob = scope.launch {
                var gelaufen = 0
                while (gelaufen < 20) { delay(1000); if (p.currentMediaItem?.mediaId != id) return@launch; if (p.isPlaying) gelaufen++ }
                stueck(id)?.let { MusikNutzer.gehoert(it) }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            stelleJob?.cancel()
            stelleSichern()
            if (!isPlaying) { merken(p); if (Schlaf.amTitelEnde.value && !p.playWhenReady) Schlaf.aus() }
            else stelleJob = scope.launch { while (true) { delay(15_000); stelleSichern() } }
        }

        // Hörbücher: Stelle merken
        private fun stelleSichern() {
            val s = stueck(p.currentMediaItem?.mediaId ?: return) ?: return
            if (!s.hoerbuch) return
            MusikNutzer.position(s.albumSchluessel, s.pfad, p.currentPosition)
        }

        private fun stueck(id: String) = if (id.startsWith("t:")) Musik.katalog.value?.nachPfad?.get(id.removePrefix("t:").substringBefore('@')) else null
    }

    // ── Bibliothek für Android Auto ──
    private inner class Rueckruf : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo,
                                      params: MediaLibraryService.LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(MusikItems.ordner("wurzel", "Sortaurus Musik"), params))

        override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(MusikItems.aufloesen(mediaId)?.let { LibraryResult.ofItem(it, null) } ?: LibraryResult.ofError<MediaItem>(LibraryResult.RESULT_ERROR_BAD_VALUE))

        override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String,
                                   page: Int, pageSize: Int, params: MediaLibraryService.LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val alle = kinder(parentId)
            val von = (page * pageSize).coerceAtMost(alle.size)
            return Futures.immediateFuture(LibraryResult.ofItemList(alle.subList(von, minOf(alle.size, von + pageSize)), params))
        }

        override fun onSearch(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String,
                              params: MediaLibraryService.LibraryParams?): ListenableFuture<LibraryResult<Void>> {
            session.notifySearchResultChanged(browser, query, suche(query).size, params)
            return Futures.immediateFuture(LibraryResult.ofVoid())
        }

        override fun onGetSearchResult(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String,
                                       page: Int, pageSize: Int, params: MediaLibraryService.LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val alle = suche(query)
            val von = (page * pageSize).coerceAtMost(alle.size)
            return Futures.immediateFuture(LibraryResult.ofItemList(alle.subList(von, minOf(alle.size, von + pageSize)), params))
        }

        override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
                                     mediaItems: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(mediaItems.mapNotNull { MusikItems.aufloesen(it.mediaId) ?: it.takeIf { m -> m.localConfiguration != null } }.toMutableList())

        // Ein einzelner Titel aus einem Album/einer Playlist im Auto: ganze Liste ab diesem Titel spielen
        override fun onSetMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
                                     startIndex: Int, startPositionMs: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val k = Musik.katalog.value
            val einzeln = mediaItems.singleOrNull()?.mediaId
            if (k != null && einzeln != null && einzeln.startsWith("t:") && '@' in einzeln) {
                val behaelter = einzeln.substringAfter('@')
                val liste = MusikItems.stueckeVon(behaelter, k)
                val i = liste.indexOfFirst { it.pfad == einzeln.removePrefix("t:").substringBefore('@') }
                if (liste.isNotEmpty() && i >= 0) return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(
                    liste.map { MusikItems.item(it, k) }, i, C.TIME_UNSET))
            }
            val items = mediaItems.mapNotNull { MusikItems.aufloesen(it.mediaId) ?: it.takeIf { m -> m.localConfiguration != null } }
            return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(items, startIndex.coerceIn(0, maxOf(0, items.lastIndex)), startPositionMs))
        }

        private fun suche(q: String): List<MediaItem> {
            val k = Musik.katalog.value ?: return emptyList()
            return k.suchen(q, Musik.playlisten).stuecke.take(50).map { MusikItems.item(it, k) }
        }

        private fun kinder(id: String): List<MediaItem> {
            val k = Musik.katalog.value ?: return emptyList()
            val alb = { a: Album -> MusikItems.ordner("al:" + a.schluessel, a.name, a.kuenstler, k.coverVon(a.schluessel), MediaMetadata.MEDIA_TYPE_ALBUM) }
            val titel = { liste: List<Stueck>, behaelter: String -> liste.map { MusikItems.item(it, k, behaelter) } }
            return when {
                id == "wurzel" -> buildList {
                    if (MusikNutzer.zuletzt.isNotEmpty()) add(MusikItems.ordner("zuletzt", "Weiterhören"))
                    if (Musik.playlisten.isNotEmpty()) add(MusikItems.ordner("playlists", "Playlists", typ = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS))
                    if (MusikNutzer.favoritenTitel(k).isNotEmpty()) add(MusikItems.ordner("favoriten", "Lieblingssongs", typ = MediaMetadata.MEDIA_TYPE_PLAYLIST))
                    add(MusikItems.ordner("alben", "Alben", typ = MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS))
                    add(MusikItems.ordner("kuenstler", "Künstler", typ = MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS))
                    add(MusikItems.ordner("genres", "Genres", typ = MediaMetadata.MEDIA_TYPE_FOLDER_GENRES))
                    if (k.hoerbuecher.isNotEmpty()) add(MusikItems.ordner("hoerbuecher", "Hörbücher & Hörspiele", typ = MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS))
                }
                id == "zuletzt" -> MusikNutzer.zuletzt.mapNotNull { z ->
                    when (z.typ) {
                        "album" -> k.albumNach[z.id]?.let(alb)
                        "playlist" -> MusikItems.ordner("pl:" + z.id, z.name, "Playlist", typ = MediaMetadata.MEDIA_TYPE_PLAYLIST)
                        "kuenstler" -> MusikItems.ordner("ku:" + z.id, z.name, "Künstler", typ = MediaMetadata.MEDIA_TYPE_ARTIST)
                        else -> null
                    }
                }
                id == "playlists" -> Musik.playlisten.map { MusikItems.ordner("pl:${it.repo}|${it.pfad}", it.name, "${it.eintraege.size} Titel", typ = MediaMetadata.MEDIA_TYPE_PLAYLIST) }
                id == "alben" -> k.musikAlben.map(alb)
                id == "hoerbuecher" -> k.hoerbuecher.map(alb)
                id == "kuenstler" -> k.kuenstler.map { MusikItems.ordner("ku:" + norm(it.name), it.name, "${it.stuecke.size} Titel", k.bildVon(it), MediaMetadata.MEDIA_TYPE_ARTIST) }
                id == "genres" -> k.genres.map { MusikItems.ordner("ge:" + norm(it.name), it.name, "${it.stuecke.size} Titel", it.alben.firstNotNullOfOrNull { a -> k.coverVon(a.schluessel) }, MediaMetadata.MEDIA_TYPE_GENRE) }
                id.startsWith("ku:") -> k.kuenstlerNach[id.removePrefix("ku:")]?.alben?.map(alb) ?: emptyList()
                id.startsWith("ge:") -> k.genreNach[id.removePrefix("ge:")]?.alben?.map(alb) ?: emptyList()
                else -> titel(MusikItems.stueckeVon(id, k), id)
            }
        }
    }
}

