package de.herdenzentrale.cloud

import android.content.Context
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okio.Path.Companion.toOkioPath
import java.io.IOException
import java.util.Calendar

// ── Seiten des Videobereichs ──
sealed class VideoSeite : Seite() {
    object Start : VideoSeite() { override val schluessel = "v:start" }
    data class FilmS(val id: String) : VideoSeite() { override val schluessel get() = "v:f:${kurzHash(id)}" }
    data class SerieS(val id: String) : VideoSeite() { override val schluessel get() = "v:s:${kurzHash(id)}" }
    data class EreignisS(val id: String) : VideoSeite() { override val schluessel get() = "v:e:$id" }
    data class Liste(val art: String, val titel: String) : VideoSeite() { override val schluessel get() = "v:l:${kurzHash(art)}" }
    object Suche : VideoSeite() { override val schluessel = "v:suche" }
    data class InfoSuche(val id: String, val serie: Boolean) : VideoSeite() { override val schluessel get() = "v:is:${kurzHash(id)}" }
    data class InfoBearbeiten(val id: String, val serie: Boolean) : VideoSeite() { override val schluessel get() = "v:ib:${kurzHash(id)}" }
    object Einstellungen : VideoSeite() { override val schluessel = "v:einstellungen" }
    data class OrdnerWahl(val bereich: Bereich, val repo: String?, val repoName: String, val pfad: String, val nurLesen: Boolean = false) : VideoSeite() {
        override val schluessel get() = "v:wahl:${bereich.name}:$repo:$pfad"
    }
}

@Composable
fun VideoSeiteZeigen(s: VideoSeite, oeffnen: (Seite) -> Unit, zurueck: () -> Unit, zumAnfang: () -> Unit) {
    when (s) {
        is VideoSeite.Start -> VideoStart(oeffnen)
        is VideoSeite.FilmS -> FilmSeite(s.id, oeffnen, zurueck)
        is VideoSeite.SerieS -> SerieSeite(s.id, oeffnen, zurueck)
        is VideoSeite.EreignisS -> EreignisSeite(s.id, oeffnen, zurueck)
        is VideoSeite.Liste -> VideoListe(s.art, s.titel, oeffnen, zurueck)
        is VideoSeite.Suche -> VideoSuche(oeffnen, zurueck)
        is VideoSeite.InfoSuche -> InfoSucheSeite(s.id, s.serie, zurueck)
        is VideoSeite.InfoBearbeiten -> InfoBearbeitenSeite(s.id, s.serie, zurueck)
        is VideoSeite.Einstellungen -> VideoEinstellungen(oeffnen, zurueck)
        is VideoSeite.OrdnerWahl -> VideoOrdnerWahl(s, oeffnen, zurueck, zumAnfang)
    }
}

// ── Bilder (Poster, Hintergründe, Standbilder): vom Handy oder aus <Ordner>/.cloud-video/bilder/ ──
data class VideoBild(val kennung: String)

class VideoBildAbruf(private val d: VideoBild) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val f = Videos.bildDatei(d.kennung)
        if (!f.isFile) ausDerCloud(d.kennung)
        if (!f.isFile) throw IOException("Bild fehlt")
        return SourceResult(ImageSource(f.toOkioPath()), "image/jpeg", DataSource.DISK)
    }

    class Fabrik : Fetcher.Factory<VideoBild> {
        override fun create(data: VideoBild, options: Options, imageLoader: ImageLoader): Fetcher = VideoBildAbruf(data)
    }

    companion object {
        private val laufend = HashSet<String>()
        suspend fun ausDerCloud(kennung: String) = withContext(Dispatchers.IO) {
            val o = Videos.ordnerFuerBild(kennung) ?: return@withContext
            synchronized(laufend) { if (!laufend.add(kennung)) return@withContext }
            try {
                val b = Api.bytesLaden(o.repo, o.datenPfad + "/bilder/$kennung.jpg")
                val ziel = Videos.bildDatei(kennung)
                val tmp = java.io.File(ziel.path + ".teil"); tmp.writeBytes(b); tmp.renameTo(ziel)
            } catch (_: Exception) { } finally { synchronized(laufend) { laufend.remove(kennung) } }
        }
    }
}

// Bild mit Farbverlauf als Ersatz (gleiche Farben je Name), damit nichts leer aussieht
@Composable
fun VBild(kennung: String?, name: String, modifier: Modifier, symbol: ImageVector = Symbole.Film, inhalt: @Composable BoxScope.() -> Unit = {}) {
    val c = LocalContext.current
    val (a, b) = namensFarben(name)
    Box(modifier.background(Brush.linearGradient(listOf(a, b))), contentAlignment = Alignment.Center) {
        if (kennung == null) Icon(symbol, null, tint = Color.White.copy(alpha = 0.5f), modifier = Modifier.size(32.dp))
        else {
            val v = Videos.version.intValue
            AsyncImage(
                model = remember(kennung, v) {
                    ImageRequest.Builder(c).data(VideoBild(kennung)).memoryCacheKey("vbild:$kennung").diskCachePolicy(CachePolicy.DISABLED).crossfade(true).build()
                },
                imageLoader = Vorschaubilder.lader(c), contentDescription = name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
            )
        }
        inhalt()
    }
}

// Fortschritt unten im Bild
@Composable
fun BoxScope.Fortschritt(f: Float) {
    if (f <= 0.01f) return
    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp).background(Color.Black.copy(alpha = 0.45f))) {
        Box(Modifier.fillMaxWidth(f.coerceIn(0f, 1f)).fillMaxHeight().background(Farbe.akzent))
    }
}

// Poster (2:3) mit Titel darunter
@Composable
fun PosterKarte(w: Werk, ersatzBild: String?, breite: Dp = 116.dp, fortschritt: Float = 0f, gesehen: Boolean = false, onClick: () -> Unit) {
    Column(Modifier.width(breite).antippen(form = RoundedCornerShape(14.dp, 14.dp, 6.dp, 6.dp), onClick = onClick)) {
        VBild(w.poster ?: ersatzBild, w.titel, Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(14.dp)),
            if (w.serie) Symbole.Fernseher else Symbole.Film) {
            if (w.poster == null) Text(w.titel, color = Color.White, style = Schrift.zeile.copy(fontWeight = FontWeight.Bold, fontSize = 15.sp),
                maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = 0.35f)).fillMaxWidth().padding(8.dp))
            if (gesehen) Icon(Symbole.Gesehen, "gesehen", tint = Color.White, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(20.dp))
            Fortschritt(fortschritt)
        }
        Text(w.titel, style = Schrift.zeile.copy(fontSize = 13.sp, lineHeight = 17.sp), color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp))
        Text(listOfNotNull(w.jahr.takeIf { it > 0 }?.toString(), if (w.serie) "Serie" else null).joinToString(" · ").ifBlank { " " },
            style = Schrift.mini.copy(fontWeight = FontWeight.Medium), color = Farbe.leise, maxLines = 1, modifier = Modifier.padding(horizontal = 2.dp))
    }
}

// Breite Karte (16:9) mit Schrift im Bild: Weiterschauen, Ereignisse, Filmreihen
@Composable
fun BreitKarte(bild: String?, titel: String, unter: String?, breite: Dp? = 264.dp, fortschritt: Float = 0f, symbol: ImageVector = Symbole.Film,
               marke: String? = null, onClick: () -> Unit) {
    val m = if (breite != null) Modifier.width(breite) else Modifier.fillMaxWidth()
    VBild(bild, titel, m.aspectRatio(16f / 9f).clip(RoundedCornerShape(16.dp)).antippen(form = RoundedCornerShape(16.dp), onClick = onClick), symbol) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.78f))))
        Column(Modifier.align(Alignment.BottomStart).padding(start = 12.dp, end = 12.dp, bottom = if (fortschritt > 0.01f) 12.dp else 10.dp)) {
            Text(titel, color = Color.White, style = Schrift.zeile.copy(fontWeight = FontWeight.Bold, fontSize = 15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            unter?.let { Text(it, color = Color.White.copy(alpha = 0.8f), style = Schrift.mini.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        marke?.let {
            Text(it, color = Color.White, style = Schrift.mini.copy(fontWeight = FontWeight.Bold), modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
                .clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 6.dp, vertical = 2.dp))
        }
        Fortschritt(fortschritt)
    }
}

@Composable
fun VReihe(titel: String, mehr: (() -> Unit)? = null, inhalt: LazyListScope.() -> Unit) {
    Column {
        AbschnittTitel(titel, Modifier.padding(top = 4.dp)) { mehr?.let { Knopf("Alle", art = KnopfArt.TEXT, onClick = it) } }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), content = inhalt)
    }
}

// Rundes Kontobild (Anfangsbuchstabe) – Konto liegt seit dem Videobereich nicht mehr in der Leiste
@Composable
fun KontoKnopf(oeffnen: (Seite) -> Unit) {
    ThemaKnopf()
    // Kindermodus: statt Konto ein Schloss zum Beenden (PIN)
    if (Kinder.aktiv) { KinderSchloss(); return }
    Box(Modifier.size(42.dp).antippen(form = CircleShape) { oeffnen(Seite.KontoStart) }.background(Farbe.akzentFlaeche), contentAlignment = Alignment.Center) {
        // Buchstabe des Kontos der Standard-Cloud (früher immer der Seafile-Benutzer)
        val name = Clouds.standard()?.konto?.takeIf { it.isNotBlank() } ?: Konto.benutzer.takeIf { it.isNotBlank() } ?: Konten.liste.firstOrNull()?.benutzer.orEmpty()
        if (name.isBlank()) Icon(Symbole.Konto, null, tint = Farbe.aufAkzentFlaeche, modifier = Modifier.size(22.dp))
        else Text(name.first().uppercase(), style = Schrift.zeile.copy(fontWeight = FontWeight.Bold), color = Farbe.aufAkzentFlaeche)
    }
}

// Hell/Dunkel mit einem Tipp umschalten (neben dem Konto-Knopf); „wie beim Handy“ bleibt im Konto wählbar
@Composable
fun ThemaKnopf(hintergrund: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Transparent) {
    val dunkel = Thema.dunkel
    RundKnopf(if (dunkel) Symbole.Hell else Symbole.Dunkel, if (dunkel) "Hell" else "Dunkel", farbe = Farbe.leise, hintergrund = hintergrund) {
        Thema.setzen(if (dunkel) Erscheinung.HELL else Erscheinung.DUNKEL)
    }
}

fun bildVon(f: Film) = f.werk.hintergrund ?: f.datei.bild
fun bildVon(s: Serie) = s.werk.hintergrund ?: s.folgen.firstNotNullOfOrNull { it.info?.bild ?: it.datei.bild }

// ── Abspielen ──
object VideoStarten {
    fun film(c: Context, f: Film, vonVorn: Boolean = false) {
        val e = VideoAuftrag.Eintrag(f.datei, f.werk.titel, listOfNotNull(f.werk.jahr.takeIf { it > 0 }?.toString(), f.datei.aufloesung.ifBlank { null }).joinToString(" · "),
            f.werk.schluessel, f.versionen.drop(1))
        VideoAuftrag.starten(c, listOf(e), 0, VideoAuftrag.Modus.EINZELN, startMs = if (vonVorn) 0 else null)
    }

    // Ab dieser Folge alle weiteren der Serie (Staffel für Staffel)
    fun serie(c: Context, s: Serie, ab: Folge, vonVorn: Boolean = false) {
        val i = s.folgen.indexOf(ab).coerceAtLeast(0)
        val liste = s.folgen.drop(i).map { f -> VideoAuftrag.Eintrag(f.datei, "${f.kurz} · ${f.titel}", s.werk.titel, s.werk.schluessel) }
        VideoAuftrag.starten(c, liste, 0, VideoAuftrag.Modus.SERIE, startMs = if (vonVorn) 0 else null)
    }

    // Erinnerungen „als Film“: alle Clips am Stück, mit Einblendung, wenn ein neuer Tag beginnt
    fun ereignis(c: Context, e: Ereignis, ab: Int = 0) {
        var letzterTag = -1
        val liste = e.clips.mapIndexed { i, d ->
            val k = Calendar.getInstance().apply { timeInMillis = d.zeit }
            val tag = k.get(Calendar.YEAR) * 400 + k.get(Calendar.DAY_OF_YEAR)
            val text = if (i > ab && tag != letzterTag) tagText(d.zeit) + (d.ort?.let { " · $it" } ?: "") else null
            letzterTag = tag
            VideoAuftrag.Eintrag(d, e.titel, VideoBibliothek.zeitraumText(d.zeit, d.zeit), e.id, einblendung = text)
        }
        VideoAuftrag.starten(c, liste, ab, VideoAuftrag.Modus.FILMABEND, titel = e.titel, startMs = 0)
    }

    private val TAGE = listOf("Sonntag", "Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag")
    fun tagText(ms: Long): String {
        val k = Calendar.getInstance().apply { timeInMillis = ms }
        return "${TAGE[k.get(Calendar.DAY_OF_WEEK) - 1]}, ${VideoBibliothek.zeitraumText(ms, ms)}"
    }
}

// ── Start: Kino oder Erinnerungen ──
@Composable
fun VideoStart(oeffnen: (Seite) -> Unit) {
    val c = LocalContext.current
    LaunchedEffect(Unit) { Videos.laden(c); VideoNutzer.laden(); VideoEinlesen.beiBedarf(c) }
    // Kino oder Erinnerungen lassen sich einzeln abschalten (Einstellungen) – dann ohne Umschalter
    val kinoAn = Merker.text("videos-kino", "1") == "1"
    val erinAn = Merker.text("videos-erinnerungen", "1") == "1"
    val bereich = when { !kinoAn -> Bereich.ERINNERUNGEN; !erinAn -> Bereich.KINO; else -> Videos.bereich.value }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Videos", style = Schrift.anzeige.copy(fontSize = 32.sp), color = Farbe.text, modifier = Modifier.weight(1f))
            RundKnopf(Symbole.Suchen, "Suchen") { oeffnen(VideoSeite.Suche) }
            if (!Kinder.aktiv) RundKnopf(Symbole.Einstellungen, "Einstellungen") { oeffnen(VideoSeite.Einstellungen) }
            Spacer(Modifier.width(4.dp))
            KontoKnopf(oeffnen)
        }
        if (kinoAn && erinAn) Segmente(listOf(Segment("Kino", Symbole.Kino), Segment("Erinnerungen", Symbole.Erinnerungen)), bereich.ordinal,
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp), breit = true) {
            Videos.bereichSetzen(Bereich.entries[it])
        }
        Videos.einlesen.value?.let { HintergrundZeile(it, Videos.fortschritt.value) }
        Aktualisieren({ Pruefen.videos(c, sofort = true); Pruefen.warten { VideoEinlesen.laeuft } }) {
            if (bereich == Bereich.KINO) KinoStart(oeffnen) else ErinnerungenStart(oeffnen)
        }
    }
}

@Composable
private fun OhneOrdner(bereich: Bereich, oeffnen: (Seite) -> Unit) {
    val (titel, text) = if (bereich == Bereich.KINO)
        "Dein eigenes Kino" to "Wähle die Ordner mit Filmen und Serien. Die App erkennt Titel und Folgen am Namen – z. B. „Film (2010).mkv“ oder „Serie/Staffel 1/S01E02.mkv“ – und holt Poster, Inhalt und Besetzung dazu."
    else "Eure Erinnerungen" to "Wähle die Ordner mit euren eigenen Videos – Urlaub, Feste, Familie. Die App bündelt sie zu Ereignissen, sucht schöne Standbilder aus und spielt jedes Ereignis am Stück ab wie einen Film."
    Leer(if (bereich == Bereich.KINO) Symbole.Kino else Symbole.Erinnerungen, titel, text) {
        Knopf("Ordner wählen", art = KnopfArt.HAUPT, symbol = Symbole.OrdnerOffen) { oeffnen(VideoSeite.OrdnerWahl(bereich, null, "", "/")) }
    }
}

@Composable
private fun KinoStart(oeffnen: (Seite) -> Unit) {
    val c = LocalContext.current
    if (Videos.ordner.none { it.bereich == Bereich.KINO }) { OhneOrdner(Bereich.KINO, oeffnen); return }
    val b = Videos.bib
    val kinder = Videos.kinder.value
    val filme = b.filme.filter { Videos.erlaubt(it.werk) }
    val serien = b.serien.filter { Videos.erlaubt(it.werk) }
    if (filme.isEmpty() && serien.isEmpty()) {
        if (kinder) Leer(Symbole.Kind, "Nichts für Kinder freigegeben", "Im Kinderbereich erscheinen nur Filme mit bekannter Altersfreigabe bis FSK ${Videos.kinderFsk.intValue}.") {
            Knopf("Kinderbereich beenden", art = KnopfArt.NORMAL) { Kinder.beendenAnfragen() }
        }
        else if (Videos.einlesen.value == null) Leer(Symbole.Kino, "Noch keine Filme gefunden", "Die Kino-Ordner enthalten keine Videodateien – oder sie werden gerade eingelesen.")
        else LadeZeilen(4)
        return
    }
    val tag = Calendar.getInstance().get(Calendar.DAY_OF_YEAR)
    val weiter = VideoNutzer.weiterschauen(b)
    val neu = (filme.map { it.werk to it.hinzugefuegt } + serien.map { it.werk to it.hinzugefuegt }).sortedByDescending { it.second }.map { it.first }.take(20)
    // Großes Titelbild: neue, noch nicht gesehene Titel mit Hintergrundbild, jeden Tag in anderer Reihenfolge
    val buehne = remember(b, kinder, tag) {
        val kandidaten = filme.filter { bildVon(it) != null && it.versionen.none { d -> VideoNutzer.istGesehen(d) } }.map { it.werk } +
            serien.filter { bildVon(it) != null }.map { it.werk }
        val sortiert = kandidaten.sortedByDescending { w -> (b.filmNach[w.schluessel]?.hinzugefuegt ?: b.serieNach[w.schluessel]?.hinzugefuegt ?: 0) }
        (sortiert.take(3) + sortiert.drop(3).shuffled(java.util.Random(tag.toLong())).take(3)).distinct().take(6)
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (kinder) item {
            Band("Kinderbereich · bis FSK ${Videos.kinderFsk.intValue}", Symbole.Kind, Farbe.gruen, Farbe.gruenFlaeche) {
                Knopf("Beenden", art = KnopfArt.TEXT) { Kinder.beendenAnfragen() }
            }
        }
        if (buehne.isNotEmpty()) item { KinoBuehne(buehne, b, oeffnen) }
        if (weiter.isNotEmpty()) item {
            VReihe("Weiterschauen") {
                items(weiter, key = { it.second.schluessel }) { (was, d) ->
                    when (was) {
                        is Film -> BreitKarte(bildVon(was), was.werk.titel, "noch " + Videos.dauerText(d.dauer - (VideoNutzer.staende[d.schluessel]?.ms ?: 0)), 240.dp,
                            VideoNutzer.fortschritt(d)) { VideoStarten.film(c, was) }
                        is Serie -> {
                            val f = was.folgen.first { it.datei.schluessel == d.schluessel }
                            BreitKarte(f.info?.bild ?: d.bild ?: bildVon(was), was.werk.titel, "${f.kurz} · ${f.titel}", 240.dp, VideoNutzer.fortschritt(d), Symbole.Fernseher) {
                                VideoStarten.serie(c, was, f)
                            }
                        }
                    }
                }
            }
        }
        val aufHandy = (filme.filter { f -> f.versionen.any { VideoLaden.istGeladen(it) } }.map { it.werk } +
            serien.filter { s -> s.folgen.any { VideoLaden.istGeladen(it.datei) } }.map { it.werk })
        if (aufHandy.isNotEmpty()) item { PosterReihe("Auf dem Handy", aufHandy, b, oeffnen) }
        if (neu.isNotEmpty()) item { PosterReihe("Neu hinzugefügt", neu, b, oeffnen) }
        if (serien.isNotEmpty()) item { PosterReihe("Serien", serien.map { it.werk }, b, oeffnen) { oeffnen(VideoSeite.Liste("serien", "Serien")) } }
        if (filme.isNotEmpty()) item { PosterReihe("Filme", filme.map { it.werk }.shuffled(java.util.Random(tag.toLong() + 7)).take(24), b, oeffnen) { oeffnen(VideoSeite.Liste("filme", "Filme")) } }
        // Weil du … gesehen hast: gleiche Genres
        val zuletzt = VideoNutzer.zuletzt.entries.sortedByDescending { it.value }.firstNotNullOfOrNull { (k, _) -> b.filmNach[k]?.werk ?: b.serieNach[k]?.werk }
        if (zuletzt != null && zuletzt.genres.isNotEmpty()) {
            val aehnlich = (filme.map { it.werk } + serien.map { it.werk }).filter { it.schluessel != zuletzt.schluessel && it.genres.any { g -> g in zuletzt.genres } }
                .sortedByDescending { w -> w.genres.count { it in zuletzt.genres } }.take(15)
            if (aehnlich.size >= 3) item { PosterReihe("Weil du „${zuletzt.titel}“ gesehen hast", aehnlich, b, oeffnen) }
        }
        val reihen = b.reihen.filter { (_, l) -> l.any { Videos.erlaubt(it.werk) } }
        if (reihen.isNotEmpty()) item {
            VReihe("Filmreihen") {
                items(reihen.entries.toList(), key = { it.key }) { (name, l) ->
                    BreitKarte(l.firstNotNullOfOrNull { bildVon(it) }, name, "${l.size} Filme", 240.dp) { oeffnen(VideoSeite.Liste("reihe:$name", name)) }
                }
            }
        }
        if (!kinder) {
            val fuerKinder = (filme.map { it.werk } + serien.map { it.werk }).filter { it.fsk in 0..6 }
            if (fuerKinder.size >= 4) item { PosterReihe("Für Kinder", fuerKinder.shuffled(java.util.Random(tag.toLong() + 3)), b, oeffnen) }
        }
        b.genres.take(5).forEach { g ->
            val l = (filme.map { it.werk } + serien.map { it.werk }).filter { g in it.genres }
            if (l.size >= 4) item(key = "genre:$g") { PosterReihe(g, l.shuffled(java.util.Random(tag.toLong() + g.hashCode())), b, oeffnen) { oeffnen(VideoSeite.Liste("genre:$g", g)) } }
        }
    }
}

@Composable
private fun PosterReihe(titel: String, werke: List<Werk>, b: VideoBibliothek, oeffnen: (Seite) -> Unit, mehr: (() -> Unit)? = null) {
    VReihe(titel, mehr) {
        items(werke, key = { it.schluessel }) { w -> WerkPoster(w, b, oeffnen) }
    }
}

@Composable
fun WerkPoster(w: Werk, b: VideoBibliothek, oeffnen: (Seite) -> Unit, breite: Dp = 116.dp) {
    val f = b.filmNach[w.schluessel]
    val s = b.serieNach[w.schluessel]
    val fortschritt = f?.versionen?.maxOfOrNull { VideoNutzer.fortschritt(it) } ?: 0f
    val gesehen = f?.versionen?.any { VideoNutzer.istGesehen(it) } ?: (s != null && s.folgen.all { VideoNutzer.istGesehen(it.datei) })
    PosterKarte(w, f?.datei?.bild ?: s?.folgen?.firstOrNull()?.datei?.bild, breite, if (gesehen) 0f else fortschritt, gesehen) {
        oeffnen(if (w.serie) VideoSeite.SerieS(w.schluessel) else VideoSeite.FilmS(w.schluessel))
    }
}

// Großes Titelbild mit Wischen und automatischem Wechsel
@Composable
private fun KinoBuehne(werke: List<Werk>, b: VideoBibliothek, oeffnen: (Seite) -> Unit) {
    val c = LocalContext.current
    val pager = rememberPagerState { werke.size }
    LaunchedEffect(pager.currentPage, werke.size) { delay(8000); if (werke.size > 1) pager.animateScrollToPage((pager.currentPage + 1) % werke.size) }
    Column {
        HorizontalPager(pager, contentPadding = PaddingValues(horizontal = 16.dp), pageSpacing = 12.dp) { i ->
            val w = werke[i]
            val f = b.filmNach[w.schluessel]; val s = b.serieNach[w.schluessel]
            val bild = f?.let { bildVon(it) } ?: s?.let { bildVon(it) }
            VBild(bild, w.titel, Modifier.fillMaxWidth().aspectRatio(4f / 3.4f).clip(RoundedCornerShape(24.dp))
                .antippen(form = RoundedCornerShape(24.dp)) { oeffnen(if (w.serie) VideoSeite.SerieS(w.schluessel) else VideoSeite.FilmS(w.schluessel)) }) {
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.88f))))
                Column(Modifier.align(Alignment.BottomStart).padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(listOfNotNull(if (w.serie) "Serie" else "Film", w.genres.take(2).joinToString(" · ").ifBlank { null }).joinToString(" · ").uppercase(),
                        color = Color.White.copy(alpha = 0.8f), style = Schrift.mini.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.sp))
                    Text(w.titel, color = Color.White, style = Schrift.anzeige.copy(fontSize = 28.sp, lineHeight = 32.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Knopf("Abspielen", art = KnopfArt.HAUPT, symbol = Symbole.Abspielen) {
                            if (f != null) VideoStarten.film(c, f) else if (s != null) VideoNutzer.naechsteFolge(s)?.let { VideoStarten.serie(c, s, it) }
                        }
                        RundKnopf(Symbole.Info, "Infos", hintergrund = Color.White.copy(alpha = 0.18f), farbe = Color.White, groesse = 48.dp) {
                            oeffnen(if (w.serie) VideoSeite.SerieS(w.schluessel) else VideoSeite.FilmS(w.schluessel))
                        }
                    }
                }
            }
        }
        if (werke.size > 1) Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.Center) {
            werke.indices.forEach { i ->
                val an = i == pager.currentPage
                val breite by animateFloatAsState(if (an) 18f else 6f, label = "punkt")
                Box(Modifier.padding(horizontal = 3.dp).height(6.dp).width(breite.dp).clip(CircleShape).background(if (an) Farbe.akzent else Farbe.rand))
            }
        }
    }
}

// ── Erinnerungen ──
@Composable
private fun ErinnerungenStart(oeffnen: (Seite) -> Unit) {
    val c = LocalContext.current
    if (Videos.ordner.none { it.bereich == Bereich.ERINNERUNGEN }) { OhneOrdner(Bereich.ERINNERUNGEN, oeffnen); return }
    val ereignisse = Videos.bib.ereignisse
    if (ereignisse.isEmpty()) {
        if (Videos.einlesen.value == null) Leer(Symbole.Erinnerungen, "Noch keine Videos gefunden", "Die gewählten Ordner enthalten keine Videos – oder sie werden gerade eingelesen.")
        else LadeZeilen(4)
        return
    }
    val heute = Calendar.getInstance()
    val tagHeute = heute.get(Calendar.DAY_OF_YEAR); val jahrHeute = heute.get(Calendar.YEAR)
    val damals = ereignisse.filter { e ->
        val k = Calendar.getInstance().apply { timeInMillis = e.von }
        k.get(Calendar.YEAR) < jahrHeute && kotlin.math.abs(k.get(Calendar.DAY_OF_YEAR) - tagHeute) <= 3
    }
    val oben = damals.firstOrNull() ?: ereignisse.first()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            val vorJahren = if (oben in damals) jahrHeute - oben.jahr else 0
            VBild(oben.titelbild?.bild, oben.titel, Modifier.padding(horizontal = 16.dp).fillMaxWidth().aspectRatio(4f / 3.4f).clip(RoundedCornerShape(24.dp))
                .antippen(form = RoundedCornerShape(24.dp)) { oeffnen(VideoSeite.EreignisS(oben.id)) }, Symbole.Erinnerungen) {
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.85f))))
                Column(Modifier.align(Alignment.BottomStart).padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(if (vorJahren > 0) (if (vorJahren == 1) "HEUTE VOR EINEM JAHR" else "HEUTE VOR $vorJahren JAHREN") else "ZULETZT",
                        color = Color.White.copy(alpha = 0.8f), style = Schrift.mini.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.sp))
                    Text(oben.titel, color = Color.White, style = Schrift.anzeige.copy(fontSize = 28.sp, lineHeight = 32.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(VideoBibliothek.zeitraumText(oben.von, oben.bis), oben.ort.takeIf { it != oben.titel }).joinToString(" · "),
                        color = Color.White.copy(alpha = 0.85f), style = Schrift.klein)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 4.dp)) {
                        Knopf("Als Film abspielen", art = KnopfArt.HAUPT, symbol = Symbole.FilmAb) { VideoStarten.ereignis(c, oben) }
                    }
                }
            }
        }
        if (damals.size > 1) item {
            VReihe("Heute vor … Jahren") { items(damals.drop(1), key = { it.id }) { e -> EreignisKarte(e, oeffnen) } }
        }
        ereignisse.groupBy { it.jahr }.toSortedMap(compareByDescending { it }).forEach { (jahr, liste) ->
            item(key = "jahr:$jahr") {
                VReihe("$jahr", if (liste.size > 3) ({ oeffnen(VideoSeite.Liste("jahr:$jahr", "$jahr")) }) else null) {
                    items(liste, key = { it.id }) { e -> EreignisKarte(e, oeffnen) }
                }
            }
        }
    }
}

@Composable
fun EreignisKarte(e: Ereignis, oeffnen: (Seite) -> Unit, breite: Dp? = 264.dp) {
    BreitKarte(e.titelbild?.bild, e.titel, listOfNotNull(VideoBibliothek.zeitraumText(e.von, e.bis), e.ort.takeIf { it != e.titel }).joinToString(" · "),
        breite, symbol = Symbole.Erinnerungen, marke = if (e.clips.size > 1) "${e.clips.size} Videos" else Videos.dauerText(e.dauer)) {
        oeffnen(VideoSeite.EreignisS(e.id))
    }
}

// ── Listen: alle Filme, Serien, ein Genre, eine Reihe, eine Person, ein Jahr ──
@Composable
fun VideoListe(art: String, titel: String, oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val b = Videos.bib
    val alle = (b.filme.map { it.werk } + b.serien.map { it.werk }).filter { Videos.erlaubt(it) }
    val werke: List<Werk>? = when {
        art == "filme" -> b.filme.map { it.werk }.filter { Videos.erlaubt(it) }
        art == "serien" -> b.serien.map { it.werk }.filter { Videos.erlaubt(it) }
        art.startsWith("genre:") -> alle.filter { art.removePrefix("genre:") in it.genres }
        art.startsWith("reihe:") -> b.reihen[art.removePrefix("reihe:")]?.map { it.werk }?.filter { Videos.erlaubt(it) } ?: emptyList()
        art.startsWith("person:") -> alle.filter { w -> w.besetzung.any { it.name == art.removePrefix("person:") } || w.regie.contains(art.removePrefix("person:")) }
        else -> null
    }
    val ereignisse = if (art.startsWith("jahr:")) b.ereignisse.filter { it.jahr.toString() == art.removePrefix("jahr:") } else if (art == "ereignisse") b.ereignisse else null
    Column(Modifier.fillMaxSize()) {
        val schluessel = if (werke != null) "video-werke" else "video-ereignisse"
        val erlaubt = if (werke != null) MedienAnsicht.entries else listOf(MedienAnsicht.GALERIE, MedienAnsicht.LISTE)
        val ansicht = MedienAnsichten.von(schluessel, MedienAnsicht.GALERIE)
        GrossKopf(titel, null, werke?.let { "${it.size} Titel" } ?: ereignisse?.let { "${it.size} Ereignisse" }, zurueck) { AnsichtKnoepfe(schluessel, erlaubt, MedienAnsicht.GALERIE) }
        if (werke != null) {
            val sortiert = werke.sortedWith(compareBy({ if (art.startsWith("reihe:")) it.jahr else 0 }, { norm(it.titel) }))
            fun oeffneWerk(w: Werk) = oeffnen(if (w.serie) VideoSeite.SerieS(w.schluessel) else VideoSeite.FilmS(w.schluessel))
            fun unter(w: Werk) = listOfNotNull(w.jahr.takeIf { it > 0 }?.toString(), w.genres.take(2).joinToString(", ").ifBlank { null },
                w.laufzeit.takeIf { it > 0 }?.let { "$it Min." }, if (w.serie) "Serie" else null).joinToString(" · ")
            if (ansicht == MedienAnsicht.GALERIE) LazyVerticalGrid(GridCells.Adaptive(108.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                items(sortiert, key = { it.schluessel }) { w -> WerkPoster(w, b, oeffnen, 200.dp) }
            }
            else androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp)) {
                items(sortiert.size, key = { sortiert[it].schluessel }) { i ->
                    val w = sortiert[i]
                    val bild = w.poster ?: b.filmNach[w.schluessel]?.datei?.bild ?: b.serieNach[w.schluessel]?.folgen?.firstOrNull()?.datei?.bild
                    if (ansicht == MedienAnsicht.LISTE) ListenMedienZeile({ VBild(bild, w.titel, Modifier.fillMaxSize()) }, w.titel, unter(w), 48, 72) { oeffneWerk(w) }
                    else DetailMedienZeile({ VBild(bild, w.titel, Modifier.fillMaxSize()) }, w.titel, w.genres.take(2).joinToString(", ").ifBlank { null },
                        listOf((w.jahr.takeIf { it > 0 }?.toString() ?: "–") to 40, (w.laufzeit.takeIf { it > 0 }?.let { "$it′" } ?: "–") to 40,
                            (if (w.bewertung > 0) "★ %.1f".format(w.bewertung) else "–") to 44)) { oeffneWerk(w) }
                }
            }
        } else if (ereignisse != null) {
            if (ansicht == MedienAnsicht.GALERIE) LazyVerticalGrid(GridCells.Adaptive(240.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(ereignisse, key = { it.id }) { e -> EreignisKarte(e, oeffnen, null) }
            }
            else androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp)) {
                items(ereignisse.size, key = { ereignisse[it].id }) { i ->
                    val e = ereignisse[i]
                    ListenMedienZeile({ VBild(e.titelbild?.bild, e.titel, Modifier.fillMaxSize(), Symbole.Erinnerungen) }, e.titel,
                        listOfNotNull(VideoBibliothek.zeitraumText(e.von, e.bis), e.ort.takeIf { it != e.titel },
                            if (e.clips.size > 1) "${e.clips.size} Videos" else Videos.dauerText(e.dauer)).joinToString(" · "), 96, 54) { oeffnen(VideoSeite.EreignisS(e.id)) }
                }
            }
        }
    }
}

// ── Suche über Titel, Besetzung, Folgen und Erinnerungen ──
@Composable
fun VideoSuche(oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    var wort by remember { mutableStateOf("") }
    val b = Videos.bib
    val t = remember(wort, b) { b.suchen(wort) }
    val fokus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { delay(150); runCatching { fokus.requestFocus() } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RundKnopf(Symbole.Zurueck, "Zurück", onClick = zurueck)
                Feld(wort, { wort = it }, "Filme, Serien, Schauspieler, Erinnerungen", Modifier.padding(start = 4.dp).focusRequester(fokus),
                    symbol = Symbole.Suchen, hintergrund = Farbe.flaeche, form = CircleShape, aktion = ImeAction.Search)
            }
        }
        if (wort.isBlank()) {
            if (b.genres.isNotEmpty()) item { AbschnittTitel("Genres") }
            items(b.genres.take(16)) { g ->
                Zeile(g, "${(b.filme.count { g in it.werk.genres } + b.serien.count { g in it.werk.genres })} Titel", RoundedCornerShape(16.dp),
                    onClick = { oeffnen(VideoSeite.Liste("genre:$g", g)) }) { NeuKachel(Symbole.Kino, 44.dp) }
            }
            return@LazyColumn
        }
        val werke = (t.filme.map { it.werk } + t.serien.map { it.werk }).filter { Videos.erlaubt(it) }
        if (werke.isEmpty() && t.folgen.isEmpty() && t.ereignisse.isEmpty() && t.personen.isEmpty()) item { Leer(Symbole.NichtsGefunden, "Nichts gefunden", "Gesucht wird in Titeln, Besetzung, Folgen und Erinnerungen.") }
        if (werke.isNotEmpty()) item { VReihe("Filme & Serien") { items(werke, key = { it.schluessel }) { w -> WerkPoster(w, b, oeffnen) } } }
        if (t.personen.isNotEmpty()) item { AbschnittTitel("Personen") }
        items(t.personen) { p -> Zeile(p, "Filme und Serien", RoundedCornerShape(16.dp), onClick = { oeffnen(VideoSeite.Liste("person:$p", p)) }) { NeuKachel(Symbole.Konto, 44.dp) } }
        if (t.folgen.isNotEmpty()) item { AbschnittTitel("Folgen") }
        items(t.folgen.filter { Videos.erlaubt(it.first.werk) }) { (s, f) ->
            val c = LocalContext.current
            Zeile(f.titel, "${s.werk.titel} · ${f.kurz}", RoundedCornerShape(16.dp), onClick = { VideoStarten.serie(c, s, f) }) {
                VBild(f.info?.bild ?: f.datei.bild, f.titel, Modifier.width(72.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)), Symbole.Fernseher)
            }
        }
        if (t.ereignisse.isNotEmpty()) item { VReihe("Erinnerungen") { items(t.ereignisse, key = { it.id }) { e -> EreignisKarte(e, oeffnen) } } }
    }
}

// ── Einstellungen: Ordner, Kinderbereich, Filminfos, Orte, Zwischenspeicher ──
@Composable
fun VideoEinstellungen(oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val c = LocalContext.current
    var tmdb by remember { mutableStateOf(Videos.einstellung("tmdb", true)) }
    var orte by remember { mutableStateOf(Videos.einstellung("orte", true)) }
    var photon by remember { mutableStateOf(Videos.einstellung("orte-photon", false)) }
    var cache by remember { mutableStateOf(Videos.cacheMb()) }
    val belegt by produceState(-1L, Videos.version.intValue) { value = withContext(Dispatchers.IO) { VideoCache.belegt(c) } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { GrossKopf("Videos", "Einstellungen", null, zurueck) }
        item {
            Karte {
                Text("Teile", style = Schrift.abschnitt, color = Farbe.text)
                val kino = Merker.text("videos-kino", "1") == "1"
                val erin = Merker.text("videos-erinnerungen", "1") == "1"
                Schalter("Kino (Filme & Serien)", kino, unter = if (!erin) "Einer muss an bleiben – sonst den Bereich Videos ausblenden" else null) {
                    if (it || erin) Merker.setzen("videos-kino", if (it) "1" else "0") else Meldungen.zeigen("Einer muss an bleiben – den ganzen Bereich blendest du unter Konto → Bereiche aus")
                }
                Schalter("Erinnerungen (eigene Videos)", erin) {
                    if (it || kino) Merker.setzen("videos-erinnerungen", if (it) "1" else "0") else Meldungen.zeigen("Einer muss an bleiben – den ganzen Bereich blendest du unter Konto → Bereiche aus")
                }
            }
        }
        Bereich.entries.filter { Merker.text(if (it == Bereich.KINO) "videos-kino" else "videos-erinnerungen", "1") == "1" }.forEach { bereich ->
            item(key = bereich.name) {
                Karte {
                    Text(if (bereich == Bereich.KINO) "Kino: Filme & Serien" else "Erinnerungen: eigene Videos", style = Schrift.abschnitt, color = Farbe.text)
                    val liste = Videos.ordner.filter { it.bereich == bereich }
                    if (liste.isEmpty()) Text("Noch kein Ordner gewählt.", style = Schrift.klein, color = Farbe.leise)
                    liste.forEach { o ->
                        val k = Videos.kataloge[o.schluessel]
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            TypKachel(Art.ORDNER, 40.dp, 20.dp)
                            Column(Modifier.weight(1f)) {
                                Text(o.name, style = Schrift.zeile, color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(ortText(o.repoName, o.pfad.trimEnd('/').substringBeforeLast('/', "")) + (k?.let { " · ${it.dateien.size} Videos" } ?: ""),
                                    style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            RundKnopf(Symbole.Schliessen, "Ordner entfernen", farbe = Farbe.leise) { Videos.ordnerEntfernen(o) }
                        }
                    }
                    Knopf("Ordner hinzufügen", symbol = Symbole.Plus) { oeffnen(VideoSeite.OrdnerWahl(bereich, null, "", "/")) }
                }
            }
        }
        item {
            Karte {
                Text("Einlesen", style = Schrift.abschnitt, color = Farbe.text)
                Text("Neue Videos findet die App von selbst, sobald du die Videos öffnest (höchstens alle 6 Stunden).", style = Schrift.klein, color = Farbe.leise)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Knopf("Jetzt einlesen", Modifier.weight(1f), aktiv = !VideoEinlesen.laeuft, symbol = Symbole.Abgleichen) { VideoEinlesen.starten(c) }
                    Knopf("Alles neu", art = KnopfArt.TEXT, aktiv = !VideoEinlesen.laeuft) { VideoEinlesen.starten(c, voll = true) }
                }
            }
        }
        item {
            Karte {
                Text("Kinderbereich", style = Schrift.abschnitt, color = Farbe.text)
                Schalter("Kinderbereich an", Videos.kinder.value, unter = "Im Kino erscheinen nur Filme und Serien mit Altersfreigabe bis zur gewählten Stufe.") { if (it) Kinder.einschaltenAnfragen() else Kinder.beendenAnfragen() }
                val stufen = listOf(0, 6, 12, 16)
                Segmente(stufen.map { Segment("FSK $it", null) }, stufen.indexOf(Videos.kinderFsk.intValue).coerceAtLeast(0), breit = true) { Videos.kinderFskSetzen(stufen[it]) }
            }
        }
        item {
            Karte {
                Text("Filminfos", style = Schrift.abschnitt, color = Farbe.text)
                Schalter("Infos aus TMDB holen", tmdb, unter = if (BuildConfig.TMDB_SCHLUESSEL.isBlank()) "In dieser Version ohne TMDB-Schlüssel – es bleibt bei Dateinamen und Standbildern."
                    else "Poster, Inhalt, Besetzung und Altersfreigabe aus The Movie Database. Gesendet werden nur die Filmtitel.") {
                    tmdb = it; Videos.einstellungSetzen("tmdb", it); if (it) VideoEinlesen.beiBedarf(c)
                }
                Text("This product uses the TMDB API but is not endorsed or certified by TMDB.", style = Schrift.mini, color = Farbe.leise)
            }
        }
        item {
            Karte {
                Text("Erinnerungen", style = Schrift.abschnitt, color = Farbe.text)
                Schalter("Orte anzeigen", orte, unter = "Ortsnamen aus den GPS-Daten der Videos. Die App sucht sie in ihrer eigenen Ortsliste – " +
                    "ohne Internet, keine Koordinate verlässt das Handy.") {
                    orte = it; Videos.einstellungSetzen("orte", it); if (it) VideoEinlesen.orteNeu(c)
                }
                if (orte) Schalter("Genauer mit Photon", photon, unter = "Zeigt auch Ortsteile, Strände und Sehenswürdigkeiten. Dafür gehen die auf etwa 100 m " +
                    "gerundeten Koordinaten an Photon von komoot (Daten von OpenStreetMap).") {
                    photon = it; Videos.einstellungSetzen("orte-photon", it); VideoEinlesen.orteNeu(c)
                }
                Text("Ortsliste: GeoNames (CC BY 4.0)" + if (photon) " · Photon: © OpenStreetMap-Mitwirkende (ODbL)" else "", style = Schrift.mini, color = Farbe.leise)
            }
        }
        item {
            Karte {
                Text("Zwischenspeicher", style = Schrift.abschnitt, color = Farbe.text)
                Text("Hier legt die App die nächsten Minuten eines Videos vorab ab, damit nichts stockt. Belegt: " + (if (belegt >= 0) groesseText(belegt) else "–"),
                    style = Schrift.klein, color = Farbe.leise)
                val groessen = listOf(1024L, 3072L, 8192L)
                Segmente(groessen.map { Segment(groesseText(it * 1024 * 1024), null) }, groessen.indexOf(cache).coerceAtLeast(0), breit = true) {
                    cache = groessen[it]; Videos.cacheMbSetzen(cache); Meldungen.zeigen("Gilt ab dem nächsten Start der App")
                }
                Knopf("Leeren", art = KnopfArt.TEXT) { VideoCache.leeren(c); Videos.version.intValue++ }
            }
        }
    }
}

// ── Ordner für einen Bereich wählen (wie bei der Musik) ──
@Composable
fun VideoOrdnerWahl(s: VideoSeite.OrdnerWahl, oeffnen: (Seite) -> Unit, zurueck: () -> Unit, zumAnfang: () -> Unit) {
    val c = LocalContext.current
    // einheitliche Ordnerauswahl (Clouds → Bibliotheken → Ordner)
    val start = s.repo?.let { Ablage(it, s.repoName, s.pfad) } ?: Videos.ordner.firstOrNull { it.bereich == s.bereich }?.let { Ablage(it.repo, it.repoName, it.pfad) }
    OrdnerWaehler(if (s.bereich == Bereich.KINO) "Ordner fürs Kino" else "Ordner für Erinnerungen", start, zurueck, verb = "nehmen") { a ->
        Videos.ordnerHinzufuegen(VideoOrdner(a.repo, a.repoName, a.pfad, s.bereich))
        Videos.bereichSetzen(s.bereich)
        VideoEinlesen.starten(c)
        zumAnfang()
    }
}
