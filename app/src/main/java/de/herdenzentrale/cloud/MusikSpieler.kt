package de.herdenzentrale.cloud

import android.content.ComponentName
import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.palette.graphics.Palette
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.Options
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Path.Companion.toOkioPath
import java.io.File
import java.io.IOException
import java.util.Calendar
import kotlin.random.Random

// ── Steuerung der Wiedergabe aus der Oberfläche (MediaController → MusikDienst) ──
object Spieler {
    private var controller: MediaController? = null
    private var verbindet = false

    val aktuell = mutableStateOf<MediaItem?>(null)
    val spielt = mutableStateOf(false)
    val laedt = mutableStateOf(false)
    val position = mutableLongStateOf(0L)
    val dauer = mutableLongStateOf(0L)
    val zufall = mutableStateOf(false)
    val wiederholen = mutableIntStateOf(Player.REPEAT_MODE_OFF)
    val warteschlange = mutableStateListOf<MediaItem>()
    val index = mutableIntStateOf(0)
    val tempo = mutableFloatStateOf(1f)
    val offen = mutableStateOf(false)                 // Vollbild-Player sichtbar
    val herkunft = mutableStateOf("")                 // „Album · Abbey Road“ …

    fun verbinden(c: Context) {
        if (controller != null || verbindet) return
        verbindet = true
        val app = c.applicationContext
        val f = MediaController.Builder(app, SessionToken(app, ComponentName(app, MusikDienst::class.java))).buildAsync()
        f.addListener({
            runCatching { controller = f.get(); anmelden() }.onFailure { android.util.Log.w("CloudMusik", "Verbinden", it) }
            verbindet = false
        }, ContextCompat.getMainExecutor(app))
    }

    private fun anmelden() {
        val p = controller ?: return
        p.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                uebernehmen(events.contains(Player.EVENT_TIMELINE_CHANGED) || events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION))
            }
            override fun onPlayerError(error: PlaybackException) {
                laedt.value = false
                Meldungen.zeigen("Wiedergabe gestoppt: " + wiedergabeFehlerText(error))
            }
        })
        uebernehmen(true)
    }

    private fun uebernehmen(liste: Boolean) {
        val p = controller ?: return
        aktuell.value = p.currentMediaItem
        spielt.value = p.isPlaying
        laedt.value = p.playbackState == Player.STATE_BUFFERING
        zufall.value = p.shuffleModeEnabled
        wiederholen.intValue = p.repeatMode
        index.intValue = p.currentMediaItemIndex
        tempo.floatValue = p.playbackParameters.speed
        dauer.longValue = p.duration.coerceAtLeast(0)
        position.longValue = p.currentPosition
        if (liste || warteschlange.size != p.mediaItemCount) {
            warteschlange.clear(); for (i in 0 until p.mediaItemCount) warteschlange += p.getMediaItemAt(i)
        }
    }

    fun ticken() {
        val p = controller ?: return
        position.longValue = p.currentPosition; dauer.longValue = p.duration.coerceAtLeast(0); spielt.value = p.isPlaying
    }

    val stueck: Stueck? get() = aktuell.value?.mediaId?.let { stueckVon(it) }
    fun stueckVon(id: String): Stueck? = if (id.startsWith("t:")) Musik.katalog.value?.nachPfad?.get(id.removePrefix("t:").substringBefore('@')) else null

    // kontext: (Typ, ID, Name) für „Weiterhören“, z. B. ("album", schlüssel, "Abbey Road")
    fun abspielen(liste: List<Stueck>, start: Int = 0, zufaellig: Boolean = false, startMs: Long = 0, kontext: Triple<String, String, String>? = null) {
        val k = Musik.katalog.value ?: return
        if (liste.isEmpty()) return
        itemsAbspielen(liste.map { MusikItems.item(it, k) }, if (zufaellig && start == 0) Random.nextInt(liste.size) else start, zufaellig, startMs)
        kontext?.let { (typ, id, name) ->
            MusikNutzer.kontext(typ, id, name)
            herkunft.value = when (typ) { "album" -> "Album"; "playlist" -> "Playlist"; "kuenstler" -> "Künstler"; "genre" -> "Genre"; "mix" -> "Für dich"; else -> "" } + " · " + name
        } ?: run { herkunft.value = "" }
    }

    fun itemsAbspielen(items: List<MediaItem>, start: Int = 0, zufaellig: Boolean = false, startMs: Long = 0) {
        val p = controller ?: return
        p.shuffleModeEnabled = zufaellig
        p.setMediaItems(items, start.coerceIn(0, maxOf(0, items.lastIndex)), startMs)
        p.prepare(); p.play()
        if (items.firstOrNull()?.mediaMetadata?.mediaType == androidx.media3.common.MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER)
            p.setPlaybackSpeed(Musik.einstellungZahl("hoerbuchTempo", 1f))
        else p.setPlaybackSpeed(1f)
    }

    // Audiodatei aus einem Cloud-Ordner: alle Audiodateien des Ordners als Warteschlange
    fun ordnerAbspielen(repo: String, ordner: String, eintraege: List<Eintrag>, name: String) {
        val k = Musik.katalog.value?.takeIf { it.ordner.repo == repo }
        val audios = eintraege.filter { !it.ordner && it.art == Art.AUDIO }.sortedBy { it.name.lowercase() }
        val items = audios.map { e ->
            val pfad = ordner.trimEnd('/') + "/" + e.name
            val s = k?.nachPfad?.get(pfad)
            if (s != null && k != null) MusikItems.item(s, k) else MusikItems.datei(repo, pfad, Offline.lokal(repo, pfad))
        }
        if (items.isEmpty()) return
        itemsAbspielen(items, audios.indexOfFirst { it.name == name }.coerceAtLeast(0))
        herkunft.value = "Ordner · " + ordner.trimEnd('/').substringAfterLast('/').ifEmpty { "Bibliothek" }
        offen.value = true
    }

    fun lokalAbspielen(dateien: List<File>, start: File) {
        val audios = dateien.filter { it.isFile && Art.von(it.name) == Art.AUDIO }.sortedBy { it.name.lowercase() }
        if (audios.isEmpty()) return
        itemsAbspielen(audios.map { MusikItems.lokal(it) }, audios.indexOf(start).coerceAtLeast(0))
        herkunft.value = "Offline · " + (start.parentFile?.name ?: "")
        offen.value = true
    }

    // Einzelne Audiodatei (Suche, Offline-Liste)
    fun quelleAbspielen(q: Quelle) {
        val item = when (q) {
            is Quelle.Lokal -> MusikItems.lokal(q.datei)
            is Quelle.Fern -> {
                val k = Musik.katalog.value?.takeIf { it.ordner.repo == q.bib.id }
                k?.nachPfad?.get(q.pfad)?.let { MusikItems.item(it, k) } ?: MusikItems.datei(q.bib.id, q.pfad, Offline.lokal(q.bib.id, q.pfad))
            }
        }
        itemsAbspielen(listOf(item))
        herkunft.value = ""
        offen.value = true
    }

    fun hoerbuch(a: Album) {
        val pos = MusikNutzer.positionen[a.schluessel]
        val i = pos?.let { p -> a.stuecke.indexOfFirst { it.pfad == p.pfad } }?.takeIf { it >= 0 } ?: 0
        abspielen(a.stuecke, i, false, pos?.ms?.let { maxOf(0, it - 5000) } ?: 0, Triple("album", a.schluessel, a.name))
    }

    fun alsNaechstes(liste: List<Stueck>) {
        val p = controller ?: return; val k = Musik.katalog.value ?: return
        if (p.mediaItemCount == 0) { abspielen(liste); return }
        p.addMediaItems(p.currentMediaItemIndex + 1, liste.map { MusikItems.item(it, k) })
        Meldungen.zeigen(if (liste.size == 1) "Wird als Nächstes gespielt" else "${liste.size} Titel als Nächstes")
    }

    fun anhaengen(liste: List<Stueck>) {
        val p = controller ?: return; val k = Musik.katalog.value ?: return
        if (p.mediaItemCount == 0) { abspielen(liste); return }
        p.addMediaItems(liste.map { MusikItems.item(it, k) })
        Meldungen.zeigen(if (liste.size == 1) "Zur Warteschlange hinzugefügt" else "${liste.size} Titel zur Warteschlange")
    }

    fun entfernen(i: Int) { controller?.removeMediaItem(i) }
    fun verschieben(von: Int, nach: Int) { controller?.moveMediaItem(von, nach) }
    fun springen(i: Int) { controller?.let { it.seekToDefaultPosition(i); it.play() } }
    fun leeren() { controller?.let { p -> val i = p.currentMediaItemIndex; if (p.mediaItemCount > i + 1) p.removeMediaItems(i + 1, p.mediaItemCount) } }

    fun pausieren() { controller?.pause() }

    // Mini-Player schließen: anhalten und Warteschlange leeren. Die Hörbuch-Stelle merkt der Dienst beim Anhalten,
    // die Benachrichtigung verschwindet, und beim nächsten Start ist nichts mehr vorgemerkt.
    fun schliessen() {
        val p = controller ?: return
        p.pause(); p.stop(); p.clearMediaItems()
        offen.value = false
        aktuell.value = null
    }

    fun umschalten() {
        val p = controller ?: return
        if (p.isPlaying) { p.pause(); return }
        if (p.playbackState == Player.STATE_IDLE) p.prepare()
        if (p.playbackState == Player.STATE_ENDED) p.seekToDefaultPosition()
        p.play()
    }
    fun weiter() { controller?.seekToNext() }
    fun zurueck() { controller?.seekToPrevious() }
    fun suchen(ms: Long) { controller?.seekTo(ms); position.longValue = ms }
    fun spulen(ms: Long) { controller?.let { suchen((it.currentPosition + ms).coerceIn(0, maxOf(0, it.duration))) } }
    fun zufallUmschalten() { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }
    fun wiederholenUmschalten() {
        controller?.let { it.repeatMode = when (it.repeatMode) { Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL; Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF } }
    }
    fun tempoSetzen(f: Float) {
        controller?.setPlaybackSpeed(f)
        if (stueck?.hoerbuch == true) Musik.einstellungZahlSetzen("hoerbuchTempo", f)
    }
}

// ── Albumcover laden: vom Handy oder aus <Musikordner>/.cloud-musik/cover/ ──
data class CoverBild(val kennung: String)

class CoverAbruf(private val d: CoverBild) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val f = Musik.coverDatei(d.kennung)
        if (!f.isFile) ausDerCloud(d.kennung)
        if (!f.isFile) throw IOException("Cover fehlt")
        return SourceResult(ImageSource(f.toOkioPath()), "image/jpeg", DataSource.DISK)
    }

    class Fabrik : Fetcher.Factory<CoverBild> {
        override fun create(data: CoverBild, options: Options, imageLoader: ImageLoader): Fetcher = CoverAbruf(data)
    }

    companion object {
        private val laufend = HashSet<String>()
        suspend fun ausDerCloud(kennung: String) = withContext(Dispatchers.IO) {
            val o = Musik.ordner.value ?: return@withContext
            synchronized(laufend) { if (!laufend.add(kennung)) return@withContext }
            try {
                val b = Api.bytesLaden(o.repo, o.datenPfad + "/cover/$kennung.jpg")
                val ziel = Musik.coverDatei(kennung)
                val tmp = File(ziel.path + ".teil"); tmp.writeBytes(b); tmp.renameTo(ziel)
            } catch (_: Exception) { } finally { synchronized(laufend) { laufend.remove(kennung) } }
        }
    }
}

// Ersatz ohne Cover: Farbverlauf aus dem Namen, damit jedes Album seine eigene Farbe hat
private val VERLAEUFE = listOf(
    Color(0xFF5B4CF5) to Color(0xFF2C1F8F), Color(0xFFE5484D) to Color(0xFF7A1F3D), Color(0xFF12A594) to Color(0xFF0B4F63),
    Color(0xFFF5A623) to Color(0xFFB5371F), Color(0xFF3E63DD) to Color(0xFF1B2A6B), Color(0xFFD6409F) to Color(0xFF5B1D6E),
    Color(0xFF46A758) to Color(0xFF1C4A2E), Color(0xFF8E4EC6) to Color(0xFF34195C),
)
fun namensFarben(name: String) = VERLAEUFE[Math.floorMod(name.hashCode(), VERLAEUFE.size)]

@Composable
fun Cover(kennung: String?, name: String, modifier: Modifier, rund: Dp = 12.dp, kreis: Boolean = false, symbol: androidx.compose.ui.graphics.vector.ImageVector = Symbole.MusikVoll) {
    val c = LocalContext.current
    val form = if (kreis) CircleShape else RoundedCornerShape(rund)
    val (a, b) = namensFarben(name)
    Box(modifier.clip(form).background(Brush.linearGradient(listOf(a, b))), contentAlignment = Alignment.Center) {
        if (kreis && name.isNotBlank()) Text(name.trim().take(1).uppercase(), color = Color.White.copy(alpha = 0.9f), style = Schrift.anzeige.copy(fontSize = 28.sp))
        else Icon(symbol, null, tint = Color.White.copy(alpha = 0.55f), modifier = Modifier.fillMaxSize(0.38f))
        if (kennung != null) {
            val v = Musik.version.value
            AsyncImage(
                model = remember(kennung, v) {
                    ImageRequest.Builder(c).data(CoverBild(kennung)).memoryCacheKey("cover:$kennung").diskCachePolicy(CachePolicy.DISABLED).crossfade(true).build()
                },
                imageLoader = Vorschaubilder.lader(c), contentDescription = name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

// Collage aus bis zu vier Covern (Playlists, Mixe)
@Composable
fun Collage(kennungen: List<String>, name: String, modifier: Modifier, rund: Dp = 12.dp) {
    val k = kennungen.distinct().take(4)
    if (k.size < 4) { Cover(k.firstOrNull(), name, modifier, rund); return }
    Box(modifier.clip(RoundedCornerShape(rund))) {
        androidx.compose.foundation.layout.Column {
            androidx.compose.foundation.layout.Row(Modifier.weight(1f)) {
                Cover(k[0], name, Modifier.weight(1f).fillMaxSize(), 0.dp); Cover(k[1], name, Modifier.weight(1f).fillMaxSize(), 0.dp)
            }
            androidx.compose.foundation.layout.Row(Modifier.weight(1f)) {
                Cover(k[2], name, Modifier.weight(1f).fillMaxSize(), 0.dp); Cover(k[3], name, Modifier.weight(1f).fillMaxSize(), 0.dp)
            }
        }
    }
}

// Leuchtende Farbe aus dem Cover (für Player-Hintergrund und Mini-Player)
@Composable
fun coverFarbe(kennung: String?, name: String): Color {
    val ersatz = namensFarben(name).second
    val f by produceState(ersatz, kennung, Musik.version.value) {
        value = withContext(Dispatchers.Default) {
            val datei = kennung?.let { Musik.coverDatei(it) }?.takeIf { it.isFile } ?: return@withContext ersatz
            runCatching {
                val bmp = BitmapFactory.decodeFile(datei.path, BitmapFactory.Options().apply { inSampleSize = 4 }) ?: return@runCatching ersatz
                val p = Palette.from(bmp).generate()
                val rgb = p.darkVibrantSwatch?.rgb ?: p.vibrantSwatch?.rgb ?: p.darkMutedSwatch?.rgb ?: p.dominantSwatch?.rgb ?: return@runCatching ersatz
                Color(rgb)
            }.getOrDefault(ersatz)
        }
    }
    return f
}

// Farbe abdunkeln (für weiße Schrift darauf)
fun Color.dunkler(anteil: Float): Color = Color(red * (1 - anteil), green * (1 - anteil), blue * (1 - anteil), alpha)

// ── Vorschläge: Mixe aus dem eigenen Hörverlauf (ohne fremde Dienste) ──
class Mix(val id: String, val titel: String, val unter: String, val stuecke: List<Stueck>) {
    fun cover(k: Katalog) = stuecke.mapNotNull { k.coverVon(it) }.distinct().take(4)
}

object Vorschlaege {
    fun mixe(k: Katalog): List<Mix> {
        val tag = Calendar.getInstance().get(Calendar.DAY_OF_YEAR) + Calendar.getInstance().get(Calendar.YEAR) * 400
        val musik = k.stuecke.filter { !it.hoerbuch }
        if (musik.isEmpty()) return emptyList()
        val zaehler = MusikNutzer.zaehlen(System.currentTimeMillis() - 90L * 24 * 3600_000)
        val nachKuenstler = HashMap<String, Int>()
        val nachGenre = HashMap<String, Int>()
        for ((pfad, n) in zaehler) {
            val s = k.nachPfad[pfad] ?: continue
            nachKuenstler.merge(s.kuenstlerName, n, Int::plus)
            val g = genreName(s.genre).ifEmpty { k.albumVon(s)?.genre ?: "" }
            if (g.isNotEmpty()) nachGenre.merge(g, n, Int::plus)
        }
        val mixe = ArrayList<Mix>()
        val topKuenstler = nachKuenstler.entries.sortedByDescending { it.value }.take(3).map { it.key }
        for ((i, name) in topKuenstler.withIndex()) {
            val r = Random(tag * 31 + i)
            val eigene = musik.filter { it.kuenstlerName == name }.shuffled(r).take(15)
            val genres = eigene.mapNotNull { genreName(it.genre).ifEmpty { k.albumVon(it)?.genre }?.ifEmpty { null } }.toSet()
            val aehnlich = musik.filter { it.kuenstlerName != name && genreName(it.genre).ifEmpty { k.albumVon(it)?.genre ?: "" } in genres }.shuffled(r).take(20)
            if (eigene.size + aehnlich.size >= 8) mixes(mixe, Mix("mix:k:$name", "$name Mix", "Mit ähnlicher Musik", (eigene + aehnlich).shuffled(r)))
        }
        val topGenres = (if (nachGenre.isEmpty()) k.genres.take(3).map { it.name } else nachGenre.entries.sortedByDescending { it.value }.take(3).map { it.key })
        for ((i, g) in topGenres.withIndex()) {
            val r = Random(tag * 17 + i)
            val liste = k.genreNach[norm(g)]?.stuecke?.shuffled(r)?.take(40) ?: continue
            if (liste.size >= 8) mixes(mixe, Mix("mix:g:$g", "$g Mix", "Quer durch dein $g", liste))
        }
        val fav = MusikNutzer.favoritenTitel(k)
        if (fav.size >= 5) mixes(mixe, Mix("mix:fav", "Lieblings-Mix", "Deine Herzen, neu gemischt", fav.shuffled(Random(tag))))
        // Wiederentdecken: früher gehört, seit 60 Tagen nicht mehr – sonst nie gehörte Titel
        val alle = MusikNutzer.zaehlen()
        val kuerzlich = MusikNutzer.zaehlen(System.currentTimeMillis() - 60L * 24 * 3600_000).keys
        val frueher = alle.keys.filter { it !in kuerzlich }.mapNotNull { k.nachPfad[it] }.filter { !it.hoerbuch }
        val wieder = if (frueher.size >= 10) frueher.shuffled(Random(tag + 7)).take(40) else musik.filter { it.pfad !in alle }.shuffled(Random(tag + 7)).take(40)
        if (wieder.size >= 8) mixes(mixe, Mix("mix:wieder", "Wiederentdecken", if (frueher.size >= 10) "Lange nicht gehört" else "Noch nie gehört", wieder))
        mixes(mixe, Mix("mix:zufall", "Zufallsmix", "Querbeet aus ${musik.size} Titeln", musik.shuffled(Random(tag + 3)).take(50)))
        return mixe
    }

    private fun mixes(liste: MutableList<Mix>, m: Mix) { if (liste.none { it.id == m.id }) liste += m }

    fun mix(k: Katalog, id: String): Mix? = mixe(k).firstOrNull { it.id == id }
}

// ── Ziehen zum Umsortieren in Listen (Warteschlange, Playlists) ──
class ZiehZustand(val liste: LazyListState, private val verschieben: (Int, Int) -> Unit, private val fertig: (Int, Int) -> Unit) {
    var gezogen by mutableStateOf<Int?>(null); private set
    var versatz by mutableFloatStateOf(0f); private set
    private var start: Int? = null

    fun beginnen(index: Int) { gezogen = index; start = index; versatz = 0f }
    fun ziehen(dy: Float) {
        val i = gezogen ?: return
        versatz += dy
        val info = liste.layoutInfo.visibleItemsInfo
        val aktuell = info.firstOrNull { it.index == i } ?: return
        val mitte = aktuell.offset + versatz + aktuell.size / 2
        val ziel = info.firstOrNull { it.index != i && mitte.toInt() in it.offset..(it.offset + it.size) } ?: return
        verschieben(i, ziel.index)
        versatz += (aktuell.offset - ziel.offset)
        gezogen = ziel.index
    }
    fun ende() { val s = start; val z = gezogen; gezogen = null; versatz = 0f; start = null; if (s != null && z != null && s != z) fertig(s, z) }
}

// Griff (≡) zum Ziehen; Modifier für die Zeile, die beim Ziehen mitwandert
fun Modifier.ziehGriff(z: ZiehZustand, index: Int): Modifier = this.pointerInput(index) {
    detectDragGesturesAfterLongPress(
        onDragStart = { z.beginnen(index) }, onDragEnd = { z.ende() }, onDragCancel = { z.ende() },
        onDrag = { change, d -> change.consume(); z.ziehen(d.y) })
}

fun Modifier.ziehZeile(z: ZiehZustand, index: Int): Modifier = this.graphicsLayer {
    if (z.gezogen == index) { translationY = z.versatz; shadowElevation = 12f; scaleX = 1.02f; scaleY = 1.02f }
}

// Zeitangaben: 3:07 · 1:02:33
fun zeitText(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

fun dauerText(ms: Long): String {
    val min = ms / 60_000
    return if (min >= 60) "${min / 60} Std. ${min % 60} Min." else "$min Min."
}
