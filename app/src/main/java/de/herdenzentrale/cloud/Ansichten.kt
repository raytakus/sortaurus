package de.herdenzentrale.cloud

import androidx.compose.ui.draw.shadow
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.composed
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.ImageLoader
import coil.compose.SubcomposeAsyncImage
import coil.disk.DiskCache
import coil.request.ImageRequest
import java.io.File

// ── Ansichten für Ordner: Liste, Details, Miniatur, Galerie – mit Vorschaubildern ──

enum class Darstellung(val titel: String) { LISTE("Liste"), DETAILS("Details"), MINIATUR("Miniatur"), GALERIE("Galerie") }

val Darstellung.symbol: ImageVector get() = when (this) {
    Darstellung.LISTE -> Symbole.ListenAnsicht; Darstellung.DETAILS -> Symbole.DetailAnsicht
    Darstellung.MINIATUR -> Symbole.MiniaturAnsicht; Darstellung.GALERIE -> Symbole.Raster
}

enum class Sortierung(val titel: String) { NAME("Name"), DATUM("Datum"), GROESSE("Größe") }

data class Ansicht(val darstellung: Darstellung, val sortierung: Sortierung)

// Gemerkt wird pro Ordner; ein Ordner ohne eigene Wahl nimmt die zuletzt gewählte Ansicht.
object Ansichten {
    private lateinit var prefs: SharedPreferences
    fun laden(c: Context) { prefs = c.getSharedPreferences("ansichten", Context.MODE_PRIVATE) }

    private fun lesen(s: String?): Ansicht? = s?.split(':')?.takeIf { it.size == 2 }?.let { (d, o) ->
        runCatching { Ansicht(Darstellung.valueOf(d), Sortierung.valueOf(o)) }.getOrNull()
    }

    fun fuer(ordner: String): Ansicht =
        lesen(prefs.getString("o:$ordner", null)) ?: lesen(prefs.getString("zuletzt", null)) ?: Ansicht(Darstellung.LISTE, Sortierung.NAME)

    fun setzen(ordner: String, a: Ansicht) {
        val wert = "${a.darstellung.name}:${a.sortierung.name}"
        prefs.edit().putString("o:$ordner", wert).putString("zuletzt", wert).apply()
    }

    // Betrachter: Hell/Dunkel je für PDF und Webseiten, Website oder Code für HTML
    fun dunkel(a: Art) = prefs.getBoolean("dunkel:${a.name}", false)
    fun dunkelSetzen(a: Art, an: Boolean) = prefs.edit().putBoolean("dunkel:${a.name}", an).apply()
    fun htmlCode() = prefs.getBoolean("htmlCode", false)
    fun htmlCodeSetzen(an: Boolean) = prefs.edit().putBoolean("htmlCode", an).apply()
    fun editorUmbruch() = prefs.getBoolean("editorUmbruch", true)
    fun editorUmbruchSetzen(an: Boolean) = prefs.edit().putBoolean("editorUmbruch", an).apply()
}

// Was eine Kachel/Zeile braucht – egal ob vom Server oder offline
// onLang = lange drücken (Auswahl beginnen), onMenue = ⋮ (Aktionen); gewaehlt: null = keine Auswahl gerade, sonst an/aus
class Element(
    val name: String, val ordner: Boolean, val groesse: Long, val geaendert: Long,
    val vorschau: Vorschau?, val markiert: Boolean,
    val onClick: () -> Unit, val onLang: (() -> Unit)?,
    val onMenue: (() -> Unit)? = onLang, val gewaehlt: Boolean? = null,
) {
    val art get() = if (ordner) Art.ORDNER else Art.von(name)
}

// Woher das Vorschaubild kommt: Seafile rechnet es aus (nicht bei verschlüsselten Bibliotheken),
// eine offline liegende Datei verkleinert das Handy selbst.
sealed class Vorschau {
    data class Server(val repo: String, val pfad: String, val dateiId: String) : Vorschau()
    data class Datei(val datei: File) : Vorschau()
    // Videos: ein Standbild holt die App selbst (Seafile macht keine Video-Vorschau)
    data class Video(val standbild: VideoStandbild) : Vorschau()
    // PDF auf dem Handy: erste Seite selbst zeichnen (auf dem Server macht Seafile die Vorschau)
    data class Pdf(val seite: PdfErsteSeite) : Vorschau()
    data class Handy(val bild: HandyBild) : Vorschau()

    companion object {
        fun fuer(bib: Bibliothek, pfad: String, e: Eintrag): Vorschau? {
            if (e.ordner) return null
            val lokal = Offline.lokal(bib.id, pfad)
            // Dieses Handy: Androids eigene Vorschaubilder (Fotos, Videos)
            if (istHandyAblage(bib.id) && (e.art == Art.BILD || e.art == Art.VIDEO)) return Handy(HandyBild(bib.id, pfad, 256, e.art == Art.VIDEO))
            return when (e.art) {
                Art.BILD -> lokal?.let { Datei(it) } ?: if (bib.verschluesselt) null else Server(bib.id, pfad, e.dateiId)
                Art.PDF -> lokal?.let { Pdf(PdfErsteSeite(it)) } ?: if (bib.verschluesselt) null else Server(bib.id, pfad, e.dateiId)
                Art.VIDEO -> Video(VideoStandbild("${bib.id}:$pfad:${e.dateiId}", lokal, bib.id, pfad))
                else -> null
            }
        }
        fun fuer(f: File): Vorschau? = when {
            !f.isFile -> null
            Art.von(f.name) == Art.BILD -> Datei(f)
            Art.von(f.name) == Art.PDF -> Pdf(PdfErsteSeite(f))
            Art.von(f.name) == Art.VIDEO -> Video(VideoStandbild("datei:${f.path}:${f.length()}:${f.lastModified()}", f, null, null))
            else -> null
        }
    }
}

object Vorschaubilder {
    @Volatile private var loader: ImageLoader? = null

    // Eigener Lader: Seafile schickt keine Cache-Header, die Bilder sollen trotzdem auf dem Handy bleiben.
    // Der Schlüssel enthält die Datei-ID – ändert sich die Datei, wird neu geholt.
    fun lader(c: Context): ImageLoader = loader ?: synchronized(this) {
        loader ?: ImageLoader.Builder(c.applicationContext)
            .respectCacheHeaders(false)
            .crossfade(true)
            .diskCache { DiskCache.Builder().directory(File(c.cacheDir, "vorschau")).maxSizeBytes(150L * 1024 * 1024).build() }
            .components { add(VideoAbruf.Fabrik()); add(PdfAbruf.Fabrik()); add(CoverAbruf.Fabrik()); add(VideoBildAbruf.Fabrik()); add(FernBildAbruf.Fabrik()); add(HandyBildAbruf.Fabrik()) }
            .build().also { loader = it }
    }

    fun anfrage(c: Context, v: Vorschau, groesse: Int): ImageRequest = when (v) {
        is Vorschau.Datei -> ImageRequest.Builder(c).data(v.datei).build()
        is Vorschau.Video -> ImageRequest.Builder(c).data(v.standbild).memoryCacheKey(v.standbild.schluessel).build()
        is Vorschau.Pdf -> ImageRequest.Builder(c).data(v.seite).memoryCacheKey(v.seite.schluessel).build()
        is Vorschau.Handy -> ImageRequest.Builder(c).data(v.bild.copy(groesse = groesse)).build()
        is Vorschau.Server -> {
            val schluessel = "${v.repo}:${v.pfad}:${v.dateiId}:$groesse"
            // Vorschau vom Server des Anbieters (Seafile, Google, OneDrive, Dropbox …); ohne: das Bild selbst, verkleinert
            val (adresse, kopf) = Api.vorschauAnfrage(v.repo, v.pfad, groesse) ?: (FernBild(v.repo, v.pfad, v.dateiId, groesse) to emptyMap())
            ImageRequest.Builder(c).data(adresse).apply { kopf.forEach { (k, w) -> addHeader(k, w) } }
                .memoryCacheKey(schluessel).diskCacheKey(schluessel)
                .build()
        }
    }
}


// ▶ in der Mitte: weißer Kreis, dunkles Dreieck – auf jedem Bild gut zu sehen
@Composable
private fun Abspielzeichen(groesse: Dp) {
    Box(Modifier.size(groesse).clip(CircleShape).background(Color.White.copy(alpha = 0.92f)), contentAlignment = Alignment.Center) {
        Icon(Symbole.Abspielen, "Video", tint = Color(0xFF14141B), modifier = Modifier.size(groesse * 0.5f))
    }
}

// Vorschaubild, wenn eines da ist – sonst (und bei Fehlern) das Typ-Symbol auf getönter Fläche.
// papier = PDF in großen Kacheln: die erste Seite wie ein Blatt auf der Fläche, oben ausgerichtet.
@Composable
private fun Vorschaubild(e: Element, modifier: Modifier, symbolGroesse: Dp, pixel: Int, papier: Boolean = false) {
    val c = LocalContext.current
    val (fl, sy) = typFarben(e.art)
    val video = e.art == Art.VIDEO
    val symbol = @Composable {
        Box(Modifier.fillMaxSize().background(fl), contentAlignment = Alignment.Center) {
            if (!video) Icon(typSymbol(e.art), null, tint = sy, modifier = Modifier.size(symbolGroesse))
        }
    }
    Box(modifier.background(if (papier) Farbe.flaeche2 else fl), contentAlignment = Alignment.Center) {
        val v = e.vorschau
        if (v == null) symbol()
        else SubcomposeAsyncImage(
            model = remember(v, pixel) { Vorschaubilder.anfrage(c, v, pixel) },
            imageLoader = Vorschaubilder.lader(c),
            contentDescription = e.name, contentScale = ContentScale.Crop,
            // Dokumente: oberen Teil der Seite zeigen (Überschrift), nicht die Mitte
            alignment = if (e.art == Art.PDF) Alignment.TopCenter else Alignment.Center,
            modifier = if (papier) Modifier.fillMaxSize().padding(start = 18.dp, end = 18.dp, top = 16.dp)
                .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp)) else Modifier.fillMaxSize(),
            loading = { symbol() },
            error = { symbol() },
        )
        if (video) Abspielzeichen(if (symbolGroesse > 30.dp) 48.dp else (symbolGroesse * 1.1f))
    }
}

fun sortiert(liste: List<Element>, s: Sortierung): List<Element> = liste.sortedWith(
    compareBy<Element> { !it.ordner }.then(when (s) {
        Sortierung.NAME -> compareBy<Element> { it.name.lowercase() }
        Sortierung.DATUM -> compareByDescending<Element> { it.geaendert }.thenBy { it.name.lowercase() }
        Sortierung.GROESSE -> compareByDescending<Element> { if (it.ordner) 0 else it.groesse }.thenBy { it.name.lowercase() }
    })
)

// Leiste über dem Ordnerinhalt: Sortierung (Marke mit Menü) links, Ansicht (verbundene Knöpfe) rechts
@Composable
fun AnsichtLeiste(a: Ansicht, aendern: (Ansicht) -> Unit) {
    var offen by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box {
            Chip(a.sortierung.titel, symbol = Symbole.Sortieren, hintergrund = Farbe.flaeche) { offen = true }
            DropdownMenu(offen, { offen = false }) {
                Text("Sortieren nach", style = Schrift.mini, color = Farbe.leise, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                Sortierung.entries.forEach { s ->
                    DropdownMenuItem(
                        text = { Text(s.titel, style = Schrift.zeile.copy(fontWeight = if (s == a.sortierung) FontWeight.Bold else FontWeight.Medium)) },
                        trailingIcon = { if (s == a.sortierung) Icon(Symbole.Haken, null, tint = Farbe.akzent) },
                        colors = MenuDefaults.itemColors(textColor = Farbe.text),
                        onClick = { aendern(a.copy(sortierung = s)); offen = false })
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Segmente(Darstellung.entries.map { Segment(null, it.symbol, it.titel) }, Darstellung.entries.indexOf(a.darstellung)) {
            aendern(a.copy(darstellung = Darstellung.entries[it]))
        }
    }
}

private fun unterText(e: Element) = if (e.ordner) datumText(e.geaendert) else "${groesseText(e.groesse)} · ${datumText(e.geaendert)}"

// Der Inhalt eines Ordners in der gewählten Ansicht; kopf = Bereich über der Liste (scrollt mit)
@Composable
fun OrdnerInhalt(elemente: List<Element>, a: Ansicht, kopf: (@Composable () -> Unit)? = null, hervor: String? = null,
                 oben: (@Composable () -> Unit)? = null, sortieren: (Sortierung) -> Unit) {
    val liste = remember(elemente, a.sortierung) { sortiert(elemente, a.sortierung) }
    // „Im Ordner zeigen“: einmal zur Datei scrollen (Zeilen vor der Liste: Kopf, ggf. Spaltenköpfe)
    val vorne = (if (kopf != null) 1 else 0) + (if (a.darstellung == Darstellung.DETAILS) 1 else 0)
    val ziel = hervor?.let { h -> liste.indexOfFirst { it.name == h }.takeIf { it >= 0 } }
    val listenStand = androidx.compose.foundation.lazy.rememberLazyListState()
    val rasterStand = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    var gescrollt by remember(hervor) { mutableStateOf(false) }
    LaunchedEffect(ziel) {
        if (ziel == null || gescrollt) return@LaunchedEffect
        gescrollt = true
        if (a.darstellung == Darstellung.LISTE || a.darstellung == Darstellung.DETAILS) listenStand.animateScrollToItem((ziel + vorne - 2).coerceAtLeast(0))
        else rasterStand.animateScrollToItem((ziel + vorne).coerceAtLeast(0))
    }
    fun Modifier.markieren(e: Element) = if (hervor != null && e.name == hervor) this.hervorheben() else this
    // Kopf weggescrollt → schmale Leiste oben (Orientierung; bei Auswahl die Bearbeitungsleiste)
    val gescrolltWeg by remember(a.darstellung) { derivedStateOf {
        if (a.darstellung == Darstellung.LISTE || a.darstellung == Darstellung.DETAILS) listenStand.firstVisibleItemIndex > 0 else rasterStand.firstVisibleItemIndex > 0
    } }
    Box(Modifier.fillMaxSize()) {
    when (a.darstellung) {
        Darstellung.LISTE -> LazyColumn(state = listenStand, contentPadding = innen, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            kopf?.let { k -> item(key = "kopf") { k() } }
            itemsIndexed(liste, key = { _, e -> e.name }) { i, e -> Box(Modifier.animateItem().markieren(e)) { ListenZeile(e, gruppenForm(i, liste.size)) } }
        }
        Darstellung.DETAILS -> LazyColumn(state = listenStand, contentPadding = innen, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            kopf?.let { k -> item(key = "kopf") { k() } }
            item(key = "spalten") { DetailKopf(a.sortierung, sortieren) }
            itemsIndexed(liste, key = { _, e -> e.name }) { i, e -> Box(Modifier.animateItem().markieren(e)) { DetailZeile(e, gruppenForm(i, liste.size)) } }
        }
        Darstellung.MINIATUR -> Raster(liste, 84.dp, kopf, rasterStand, hervor) { e -> Miniatur(e) }
        Darstellung.GALERIE -> Raster(liste, 130.dp, kopf, rasterStand, hervor) { e -> GalerieKachel(e) }
    }
    if (oben != null && kopf != null) androidx.compose.animation.AnimatedVisibility(gescrolltWeg, Modifier.align(Alignment.TopCenter),
        enter = androidx.compose.animation.slideInVertically { -it } + androidx.compose.animation.fadeIn(),
        exit = androidx.compose.animation.slideOutVertically { -it } + androidx.compose.animation.fadeOut()) {
        Box(Modifier.fillMaxWidth().shadow(6.dp).background(Farbe.grund)) { oben() }
    }
    }
}

// Kurzes Aufleuchten (Rahmen und Fläche in Akzentfarbe, blendet nach gut 2 Sekunden aus)
fun Modifier.hervorheben(): Modifier = composed {
    val a = remember { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(1400); a.animateTo(0f, androidx.compose.animation.core.tween(1200)) }
    this.drawWithContent {
        drawContent()
        if (a.value > 0f) {
            val r = androidx.compose.ui.geometry.CornerRadius(18.dp.toPx())
            drawRoundRect(Farbe.akzent.copy(alpha = 0.16f * a.value), cornerRadius = r, topLeft = androidx.compose.ui.geometry.Offset(12.dp.toPx(), 0f),
                size = androidx.compose.ui.geometry.Size(size.width - 24.dp.toPx(), size.height))
            drawRoundRect(Farbe.akzent.copy(alpha = a.value), cornerRadius = r, topLeft = androidx.compose.ui.geometry.Offset(12.dp.toPx(), 0f),
                size = androidx.compose.ui.geometry.Size(size.width - 24.dp.toPx(), size.height), style = androidx.compose.ui.graphics.drawscope.Stroke(2.5.dp.toPx()))
        }
    }
}

@Composable
private fun Raster(liste: List<Element>, breite: Dp, kopf: (@Composable () -> Unit)?, stand: androidx.compose.foundation.lazy.grid.LazyGridState,
                   hervor: String?, kachel: @Composable (Element) -> Unit) {
    LazyVerticalGrid(GridCells.Adaptive(breite), state = stand, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 112.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        kopf?.let { k -> item(key = "kopf", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { Box(Modifier.breiter(16.dp)) { k() } } }
        itemsIndexed(liste, key = { _, e -> e.name }) { _, e -> Box(Modifier.animateItem().then(if (hervor != null && e.name == hervor) Modifier.hervorheben() else Modifier)) { kachel(e) } }
    }
}

// Liste: Vorschaubild, Name, Größe · Datum, offline-Zeichen, ⋮
@Composable
private fun ListenZeile(e: Element, form: androidx.compose.ui.graphics.Shape) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).antippen(form = form, federn = false, lang = e.onLang, onClick = e.onClick)
            .background(if (e.gewaehlt == true) Farbe.akzentFlaeche else Farbe.flaeche)
            .padding(start = 10.dp, end = if (e.onMenue != null && e.gewaehlt == null) 4.dp else 16.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        e.gewaehlt?.let { AuswahlPunkt(it) }
        Vorschaubild(e, Modifier.size(52.dp).clip(RoundedCornerShape(16.dp)), 24.dp, 256)
        Column(Modifier.weight(1f)) {
            Text(e.name, style = Schrift.zeile, color = Farbe.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(unterText(e), style = Schrift.klein, color = Farbe.leise, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
        }
        if (e.markiert) OfflineZeichen()
        if (e.gewaehlt == null) e.onMenue?.let { RundKnopf(Symbole.Mehr, "Aktionen", farbe = Farbe.leise, onClick = it) }
    }
}

// Kreis für die Mehrfachauswahl: gefüllt mit Haken oder leer
@Composable
fun AuswahlPunkt(an: Boolean, modifier: Modifier = Modifier, groesse: Dp = 24.dp, aufBild: Boolean = false) {
    Box(modifier.size(groesse).clip(CircleShape).background(if (an) Farbe.akzent else if (aufBild) Color.Black.copy(alpha = 0.3f) else Color.Transparent)
        .border(2.dp, if (an) Farbe.akzent else if (aufBild) Color.White else Farbe.leise, CircleShape), contentAlignment = Alignment.Center) {
        if (an) Icon(Symbole.Haken, "gewählt", tint = Farbe.aufAkzent, modifier = Modifier.size(groesse * 0.7f))
    }
}

// Details: dichte Zeilen mit Spalten Größe/Datum (den Typ zeigt das Symbol); Tippen auf die Spaltenköpfe sortiert
private val SP_GROESSE = 64.dp
private val SP_DATUM = 70.dp

@Composable
private fun DetailKopf(s: Sortierung, sortieren: (Sortierung) -> Unit) {
    @Composable
    fun Kopf(text: String, sort: Sortierung?, m: Modifier, rechts: Boolean = false) =
        Row(m.then(if (sort != null) Modifier.antippen(form = RoundedCornerShape(8.dp), federn = false) { sortieren(sort) } else Modifier).padding(vertical = 8.dp),
            horizontalArrangement = if (rechts) Arrangement.End else Arrangement.Start, verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = Schrift.mini, color = if (sort == s) Farbe.akzent else Farbe.leise, maxLines = 1)
            if (sort == s) Icon(Symbole.Aufklappen, null, tint = Farbe.akzent, modifier = Modifier.size(16.dp))
        }
    Row(Modifier.fillMaxWidth().padding(horizontal = 28.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.width(32.dp))
        Kopf("Name", Sortierung.NAME, Modifier.weight(1f))
        Kopf("Größe", Sortierung.GROESSE, Modifier.width(SP_GROESSE), rechts = true)
        Kopf("Datum", Sortierung.DATUM, Modifier.width(SP_DATUM), rechts = true)
    }
}

@Composable
private fun DetailZeile(e: Element, form: androidx.compose.ui.graphics.Shape) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).antippen(form = form, federn = false, lang = e.onLang, onClick = e.onClick)
            .background(if (e.gewaehlt == true) Farbe.akzentFlaeche else Farbe.flaeche).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        e.gewaehlt?.let { AuswahlPunkt(it, groesse = 20.dp) }
        Vorschaubild(e, Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)), 18.dp, 256)
        Text(e.name, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold, fontSize = 14.sp), color = Farbe.text, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (e.markiert) OfflineZeichen(Modifier.size(16.dp))
        Text(if (e.ordner) "–" else groesseText(e.groesse), style = Schrift.mini.copy(fontWeight = FontWeight.Medium), color = Farbe.leise,
            maxLines = 1, textAlign = TextAlign.End, modifier = Modifier.width(SP_GROESSE))
        Text(kurzDatum(e.geaendert), style = Schrift.mini.copy(fontWeight = FontWeight.Medium), color = Farbe.leise,
            maxLines = 1, textAlign = TextAlign.End, modifier = Modifier.width(SP_DATUM))
    }
}

private fun kurzDatum(sekunden: Long): String =
    if (sekunden <= 0) "–" else java.text.SimpleDateFormat("dd.MM.yy", java.util.Locale.GERMANY).format(java.util.Date(sekunden * 1000))

// Miniatur: kleine Kachel, Name darunter
@Composable
private fun Miniatur(e: Element) {
    // Unten kleine Ecken: die große Rundung würde sonst den Anfang der Schrift abschneiden
    Column(Modifier.antippen(form = RoundedCornerShape(18.dp, 18.dp, 8.dp, 8.dp), lang = e.onLang, onClick = e.onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            Vorschaubild(e, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(18.dp)), 30.dp, 256)
            if (e.markiert) Abzeichen(Modifier.align(Alignment.TopEnd).padding(6.dp), 22.dp)
            e.gewaehlt?.let { AuswahlPunkt(it, Modifier.align(Alignment.TopStart).padding(6.dp), 22.dp, aufBild = true) }
        }
        Text(e.name, style = Schrift.mini.copy(fontWeight = FontWeight.Medium), color = Farbe.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp))
    }
}

// Galerie: große Kachel, darunter Name und Größe · Datum
@Composable
private fun GalerieKachel(e: Element) {
    Column(Modifier.antippen(form = RoundedCornerShape(22.dp, 22.dp, 8.dp, 8.dp), lang = e.onLang, onClick = e.onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(22.dp))) {
            Vorschaubild(e, Modifier.fillMaxSize(), 52.dp, 512, papier = e.art == Art.PDF)
            if (e.art == Art.PDF) Text("PDF", style = Schrift.mini.copy(fontWeight = FontWeight.ExtraBold, fontSize = 11.sp), color = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).padding(10.dp).clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFFE5484D)).padding(horizontal = 7.dp, vertical = 2.dp))
            if (e.markiert) Abzeichen(Modifier.align(Alignment.TopEnd).padding(10.dp), 26.dp)
            e.gewaehlt?.let { AuswahlPunkt(it, Modifier.align(Alignment.TopStart).padding(10.dp), 26.dp, aufBild = true) }
        }
        Text(e.name, style = Schrift.zeile.copy(fontSize = 14.sp, lineHeight = 19.sp), color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp))
        Text(unterText(e), style = Schrift.mini.copy(fontWeight = FontWeight.Medium), color = Farbe.leise, maxLines = 1,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 1.dp))
    }
}

// Offline-Abzeichen auf Kacheln: grüner Kreis mit Haken
@Composable
private fun Abzeichen(m: Modifier, groesse: Dp) {
    Box(m.size(groesse).clip(CircleShape).background(Farbe.gruen), contentAlignment = Alignment.Center) {
        Icon(Symbole.Haken, "offline verfügbar", tint = if (Thema.dunkel) Color(0xFF0B0B12) else Color.White, modifier = Modifier.size(groesse * 0.65f))
    }
}

// Kopf im Raster: die 16 dp Rand des Rasters links und rechts wieder aufheben, damit er so breit ist wie in der Liste
private fun Modifier.breiter(rand: Dp) = this.layout { m, c ->
    val r = rand.roundToPx()
    val p = m.measure(c.copy(minWidth = c.maxWidth + 2 * r, maxWidth = c.maxWidth + 2 * r))
    layout(c.maxWidth, p.height) { p.place(-r, 0) }
}
