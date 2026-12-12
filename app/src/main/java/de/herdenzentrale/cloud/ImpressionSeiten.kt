package de.herdenzentrale.cloud

import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.draw.drawWithContent
import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import java.time.LocalDate
import java.time.ZoneOffset

// ── Impressions in der Oberfläche: Karten, „Neue Impression“, Abspieler (Vollbild), Musikwahl ──

// Bildgröße im Abspieler: groß genug für ein Handy im Hochformat (die Karten nehmen die kleineren GROSS-Vorschauen)
const val IMPRESSION_BILD = 2048

// Stelle in der Musik: die mitgelieferten Stücke sind 150 s lang und wiederholen sich
fun musikStelle(m: String, ms: Long) = if (m.startsWith("cc0:")) ms % 150_000L else ms

// Uri der Musik für ExoPlayer/Transformer (eigene Musik über den Cloud-Datenweg des Musikbereichs)
fun impressionMusikUri(m: String): String? = when {
    m.startsWith("cc0:") -> ImpressionMusik.asset(m.removePrefix("cc0:"))
    m.startsWith("eigen:") -> m.removePrefix("eigen:").split('|').let { t -> if (t.size >= 2) MusikQuelle.uri(t[0], t[1]).toString() else null }
    else -> null
}

// Karte: Titelbild mit Verlauf, Titel und Zeitraum; ein Punkt, solange sie noch nicht angesehen wurde
@Composable
fun ImpressionKarte(i: Impression, breite: androidx.compose.ui.unit.Dp = 128.dp, oeffnen: () -> Unit) {
    val c = LocalContext.current
    val titel = remember(i.fotos, Fotos.version.intValue) { i.fotos.firstNotNullOfOrNull { k -> Fotos.eintrag(k)?.takeIf { !it.foto.video } } ?: i.fotos.firstNotNullOfOrNull { Fotos.eintrag(it) } }
    Box(Modifier.width(breite).aspectRatio(0.72f).clip(RoundedCornerShape(20.dp)).antippen(form = RoundedCornerShape(20.dp), onClick = oeffnen)
        .background(titel?.foto?.farbe?.takeIf { it != 0 }?.let { Color(it) } ?: Farbe.flaeche2)) {
        titel?.let { t ->
            AsyncImage(model = remember(t.schluessel) { FotoBilder.anfrage(c, t.foto, FotoBilder.GROSS) }, imageLoader = FotoBilder.lader(c),
                contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.8f))))
        Row(Modifier.align(Alignment.TopStart).padding(10.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(Symbole.ImpressionVoll, null, tint = Color.White, modifier = Modifier.size(14.dp))
            if (!i.gesehen) Box(Modifier.size(6.dp).clip(CircleShape).background(Farbe.akzent))
        }
        Column(Modifier.align(Alignment.BottomStart).padding(12.dp)) {
            Text(i.titel, style = Schrift.zeile.copy(fontSize = 15.sp, lineHeight = 18.sp), color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(i.unter, style = Schrift.mini, color = Color.White.copy(alpha = 0.85f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// Reihe mit Impressions (Alben-Reiter: mit „Neu“-Karte vorn)
@Composable
fun ImpressionsReihe(oeffnen: (Seite) -> Unit, neu: (() -> Unit)?, rand: androidx.compose.ui.unit.Dp = 16.dp) {
    val l = Impressions.liste
    LazyRow(contentPadding = PaddingValues(horizontal = rand), horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(vertical = 4.dp)) {
        neu?.let { n ->
            item(key = "neu") {
                Column(Modifier.width(128.dp).aspectRatio(0.72f).clip(RoundedCornerShape(20.dp)).antippen(form = RoundedCornerShape(20.dp), onClick = n)
                    .background(Farbe.akzentFlaeche).padding(14.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Symbole.Impression, null, tint = Farbe.aufAkzentFlaeche, modifier = Modifier.size(36.dp))
                    Text("Neue Impression", style = Schrift.zeile.copy(fontSize = 15.sp), color = Farbe.aufAkzentFlaeche, textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 10.dp))
                    Text("Diashow mit Musik", style = Schrift.mini, color = Farbe.aufAkzentFlaeche.copy(alpha = 0.8f), textAlign = TextAlign.Center)
                }
            }
        }
        items(l, key = { it.id }) { i -> ImpressionKarte(i) { oeffnen(FotoSeite.Impression(i.id)) } }
    }
}

// ── „Neue Impression“: woraus? (Zeitraum, Album, Auswahl in der Zeitachse) ──
@Composable
fun ImpressionNeuBlatt(schliessen: () -> Unit, erstellt: (String) -> Unit) {
    var zeitraum by remember { mutableStateOf(false) }
    var album by remember { mutableStateOf(false) }
    var hinweis by remember { mutableStateOf(false) }
    var anlegen by remember { mutableStateOf<Triple<List<FotoEintrag>, String, String>?>(null) }   // (Fotos, Art, Quelle)
    var blatt by remember { mutableStateOf(true) }
    if (blatt) Blatt(schliessen) {
        BlattKopf("Neue Impression", "Kleine Diashow mit Musik – Sortaurus wählt die schönsten Fotos") { NeuKachel(Symbole.Impression) }
        BlattPunkt(Symbole.Kalender, "Zeitraum", unter = "Von … bis – zum Beispiel ein Urlaub") { blatt = false; zeitraum = true }
        BlattPunkt(Symbole.Album, "Album", unter = "Aus einem deiner Alben") { blatt = false; album = true }
        BlattPunkt(Symbole.Auswahl, "Fotos auswählen", unter = "In der Zeitachse lange drücken, wählen, dann ⋮ → „Impression erstellen“") { blatt = false; hinweis = true }
    }
    if (hinweis) Fenster(schliessen, "Fotos auswählen", Symbole.Auswahl, "Halte in der Zeitachse ein Foto gedrückt und wähle weitere (auch durch Ziehen). Dann oben auf ⋮ und „Impression erstellen“.") {
        FensterKnoepfe { Knopf("Verstanden", art = KnopfArt.HAUPT, onClick = schliessen) }
    }
    if (zeitraum) ZeitraumWahl(schliessen) { von, bis ->
        zeitraum = false
        val l = Fotos.alle.filter { it.tag in von..bis }
        if (l.size < 3) { Meldungen.zeigen("In diesem Zeitraum sind zu wenige Fotos"); schliessen() }
        else anlegen = Triple(l, "zeitraum", "zeit:$von-$bis")
    }
    if (album) Blatt(schliessen) {
        BlattKopf("Album wählen", null) { NeuKachel(Symbole.Album) }
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            val alben = Fotos.alben()
            if (alben.isEmpty()) Hinweis("Noch keine Alben.")
            alben.forEach { (_, a) ->
                BlattPunkt(Symbole.Album, a.name, unter = "${a.fotos.size} Fotos") {
                    album = false
                    val l = Fotos.liste("album:${a.id}")
                    if (l.size < 3) { Meldungen.zeigen("Das Album hat zu wenige Fotos"); schliessen() } else anlegen = Triple(l, "album", "album:${a.id}")
                }
            }
        }
    }
    anlegen?.let { (l, art, quelle) -> ImpressionAnlegenFenster(l, art, quelle, schliessen, erstellt) }
}

// Zeitraum: zwei Tage im Kalender wählen
@Composable
fun ZeitraumWahl(schliessen: () -> Unit, gewaehlt: (Int, Int) -> Unit) {
    var von by remember { mutableStateOf<LocalDate?>(null) }
    if (von == null) KalenderFenster(null, "Von welchem Tag?", schliessen) { von = it }
    else key(von) { KalenderFenster(von, "Bis zu welchem Tag?", schliessen) { bis ->
        val a = von!!; val (x, y) = if (bis.isBefore(a)) bis to a else a to bis
        gewaehlt(x.year * 10000 + x.monthValue * 100 + x.dayOfMonth, y.year * 10000 + y.monthValue * 100 + y.dayOfMonth)
    } }
}

// Titel und Musik festlegen, dann erstellen
@Composable
fun ImpressionAnlegenFenster(l: List<FotoEintrag>, art: String, quelle: String, schliessen: () -> Unit, erstellt: (String) -> Unit) {
    val vorschlag = remember(l) { Impressions.titelVorschlag(l.filter { !it.foto.screenshot }.ifEmpty { l }) }
    var titel by remember { mutableStateOf(vorschlag.first) }
    var musik by remember { mutableStateOf(Impressions.musikVorschlag(l, art)) }
    var musikWahl by remember { mutableStateOf(false) }
    Fenster(schliessen, "Neue Impression", Symbole.Impression, "Aus ${l.size} ${if (l.size == 1) "Foto" else "Fotos"} wählt Sortaurus bis zu 28 – Favoriten zuerst, ohne Serienbilder und Screenshots.") {
        Feld(titel, { titel = it }, "Titel")
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).antippen(form = RoundedCornerShape(16.dp), federn = false) { musikWahl = true }
            .background(Farbe.flaeche2).padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Symbole.Note, null, tint = Farbe.akzent, modifier = Modifier.size(22.dp))
            Column(Modifier.weight(1f)) {
                Text("Musik", style = Schrift.mini, color = Farbe.leise)
                Text(Impression("", "", "", emptyList(), musik, 0, false, "", "").musikTitel, style = Schrift.zeile, color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Symbole.Rechts, null, tint = Farbe.leise, modifier = Modifier.size(20.dp))
        }
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT, onClick = schliessen)
            Knopf("Erstellen", art = KnopfArt.HAUPT, aktiv = titel.isNotBlank()) {
                // Eigener Titel → darunter der Zeitraum; sonst bleibt der Vorschlag (Ort + Zeitraum bzw. Zeitraum + Anzahl)
                val unter = if (titel.trim() == vorschlag.first) vorschlag.second else Impressions.zeitraumText(l.minOf { it.zeit }, l.maxOf { it.zeit })
                val i = Impressions.erstellen(l, art, quelle, false, titel = titel.trim(), unter = unter, musik = musik)
                if (i == null) { Meldungen.zeigen("Zu wenige Fotos für eine Impression"); schliessen() } else { schliessen(); erstellt(i.id) }
            }
        }
    }
    if (musikWahl) MusikWahlFenster(musik, { musikWahl = false }) { musik = it; musikWahl = false }
}

// ── Musik wählen: gemeinfreie Stücke nach Stimmung, eigene Musik, ohne ──
@Composable
fun MusikWahlFenster(jetzt: String, schliessen: () -> Unit, gewaehlt: (String) -> Unit) {
    var eigen by remember { mutableStateOf(false) }
    if (eigen) { EigeneMusikFenster(schliessen, gewaehlt); return }
    Fenster(schliessen, "Musik", Symbole.Note, "Gemeinfreie Aufnahmen (CC0 / Public Domain) – oder ein Stück aus deiner Musik.") {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            ImpressionMusik.stuecke.forEach { s ->
                MusikZeile(s.stimmung, "${s.titel} · ${s.werk}", jetzt == "cc0:${s.id}") { gewaehlt("cc0:${s.id}") }
            }
            if (Musik.katalog.value != null) MusikZeile("Aus deiner Musik …", if (jetzt.startsWith("eigen:")) Impression("", "", "", emptyList(), jetzt, 0, false, "", "").musikTitel else "Ein Stück aus dem Musikbereich",
                jetzt.startsWith("eigen:")) { eigen = true }
            MusikZeile("Ohne Musik", "Nur Bilder", jetzt.isEmpty()) { gewaehlt("") }
        }
        FensterKnoepfe { Knopf("Schließen", art = KnopfArt.TEXT, onClick = schliessen) }
    }
}

@Composable
private fun MusikZeile(titel: String, unter: String, an: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().antippen(form = RoundedCornerShape(14.dp), federn = false, onClick = onClick).padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        AuswahlPunkt(an, groesse = 22.dp)
        Column(Modifier.weight(1f)) {
            Text(titel, style = Schrift.zeile, color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(unter, style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun EigeneMusikFenster(schliessen: () -> Unit, gewaehlt: (String) -> Unit) {
    val k = Musik.katalog.value
    var wort by remember { mutableStateOf("") }
    val treffer = remember(wort, k) {
        val n = wort.trim().lowercase()
        (k?.stuecke ?: emptyList()).filter { !it.hoerbuch && (n.isEmpty() || it.titel.lowercase().contains(n) || it.kuenstler.lowercase().contains(n) || it.album.lowercase().contains(n)) }.take(80)
    }
    Fenster(schliessen, "Aus deiner Musik", Symbole.Note) {
        Feld(wort, { wort = it }, "Titel, Künstler oder Album", symbol = Symbole.Suchen, autofokus = true)
        Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
            if (treffer.isEmpty()) Hinweis("Nichts gefunden.")
            treffer.forEach { s ->
                MusikZeile(s.titel, listOf(s.kuenstler, s.album).filter { it.isNotBlank() }.joinToString(" · "), false) {
                    gewaehlt("eigen:${k!!.ordner.repo}|${s.pfad}|${s.titel}${if (s.kuenstler.isNotBlank()) " · " + s.kuenstler else ""}")
                }
            }
        }
        FensterKnoepfe { Knopf("Abbrechen", art = KnopfArt.TEXT, onClick = schliessen) }
    }
}

// ── Abspieler ──
// Wie ein kleiner Film geschnitten: Titel → Fotos/Collagen/Videos im Takt der Musik → Abspann-Mosaik.
// Stil je Stimmung: Lebhaft (kurze Schnitte, Zoom-Stöße auf dem Schlag, Schieben/Kreis/Wischen/Durchzoomen, Collagen),
// Ruhig (lange Kamerafahrten, weiche Blenden, Unschärfe), Nostalgisch (wie Ruhig, dazu Filmkorn, warme Töne, Vignette).
// Die Kamerafahrt zielt auf erkannte Gesichter. Bilder erscheinen sofort klein und werden scharf, sobald das große da ist.
enum class ImpStil(val titel: String) { LEBHAFT("Lebhaft"), RUHIG("Ruhig"), NOSTALGISCH("Nostalgisch") }

fun stilVon(i: Impression): ImpStil = runCatching { ImpStil.valueOf(i.stil) }.getOrNull()
    ?: ImpressionMusik.von(i.musik.removePrefix("cc0:"))?.let { ImpStil.valueOf(it.stil) }
    ?: if (i.art == "rueckblick") ImpStil.NOSTALGISCH else ImpStil.RUHIG

private enum class Wechsel { BLENDE, ZOOM, SCHIEBEN, HOCH, KREIS, WISCH, UNSCHAERFE }

// art: 0 Titel · 1 Foto/Video · 2 Abspann · 3 Collage (zwei Hochformate) · 4 Collage (drei Querformate)
private class Folie(val medien: List<FotoEintrag>, val ms: Long, val art: Int, val wechsel: Wechsel) { val e get() = medien.firstOrNull() }

private fun hochkant(f: Foto): Boolean { val d = f.ausrichtung in 5..8; return (if (d) f.breite else f.hoehe) > (if (d) f.hoehe else f.breite) }
private fun quer(f: Foto): Boolean { val d = f.ausrichtung in 5..8; return (if (d) f.hoehe else f.breite) > (if (d) f.breite else f.hoehe) * 1.15f }

// Mittelpunkt des größten Gesichts (0…1 im Bild) – Ziel der Kamerafahrt
private fun gesicht(e: FotoEintrag): Pair<Float, Float>? =
    Personen.kataloge.values.firstNotNullOfOrNull { it.fotos[e.schluessel] }?.gesichter?.maxByOrNull { it.box[2] * it.box[3] }
        ?.let { (it.box[0] + it.box[2] / 2f) to (it.box[1] + it.box[3] / 2f) }

private fun folienBauen(medien: List<FotoEintrag>, stil: ImpStil, schlagMs: Long, versatzMs: Long): List<Folie> {
    // Schläge je Foto: Lebhaft kurz, sonst lang – nie unter 1,6 s bzw. 3,2 s
    fun schlaege(minMs: Long) = generateSequence(2) { it + 2 }.first { it * schlagMs >= minMs }
    val foto = schlagMs * schlaege(if (stil == ImpStil.LEBHAFT) 1600 else 3600)
    val collage = schlagMs * schlaege(if (stil == ImpStil.LEBHAFT) 3000 else 5200)
    val lebhaft = listOf(Wechsel.ZOOM, Wechsel.SCHIEBEN, Wechsel.KREIS, Wechsel.HOCH, Wechsel.WISCH, Wechsel.UNSCHAERFE)
    val ruhig = listOf(Wechsel.BLENDE, Wechsel.UNSCHAERFE, Wechsel.BLENDE, Wechsel.ZOOM)
    var n = 0
    fun wechsel() = (if (stil == ImpStil.LEBHAFT) lebhaft else ruhig)[n++ % (if (stil == ImpStil.LEBHAFT) lebhaft.size else ruhig.size)]
    val l = ArrayList<Folie>()
    l += Folie(listOfNotNull(medien.firstOrNull { !it.foto.video } ?: medien.firstOrNull()), versatzMs + schlagMs * schlaege(2800), 0, Wechsel.BLENDE)
    var i = 0
    while (i < medien.size) {
        val e = medien[i]
        val naechste = medien.drop(i + 1).take(2)
        fun nah(a: FotoEintrag, b: FotoEintrag) = kotlin.math.abs(a.zeit - b.zeit) < 20 * 60_000L && !a.foto.video && !b.foto.video
        when {
            e.foto.video -> { l += Folie(listOf(e), (e.foto.dauer.coerceIn(2500, 6000) / schlagMs).coerceAtLeast(2) * schlagMs, 1, wechsel()); i++ }
            // drei Querformate kurz nacheinander → übereinander (nur Lebhaft)
            stil == ImpStil.LEBHAFT && naechste.size == 2 && quer(e.foto) && naechste.all { quer(it.foto) && nah(e, it) } ->
                { l += Folie(listOf(e) + naechste, collage, 4, wechsel()); i += 3 }
            // zwei Hochformate kurz nacheinander → nebeneinander
            naechste.isNotEmpty() && hochkant(e.foto) && hochkant(naechste[0].foto) && nah(e, naechste[0]) ->
                { l += Folie(listOf(e, naechste[0]), collage, 3, wechsel()); i += 2 }
            else -> { l += Folie(listOf(e), foto, 1, wechsel()); i++ }
        }
    }
    l += Folie(medien.filter { !it.foto.video }.let { m -> if (m.size <= 4) m else listOf(m[0], m[m.size / 3], m[2 * m.size / 3], m.last()) },
        schlagMs * schlaege(4800), 2, Wechsel.BLENDE)
    return l
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun ImpressionSpieler(id: String, zurueck: () -> Unit) {
    val c = LocalContext.current
    val imp = Impressions.nach(id)
    if (imp == null) {
        Box(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding()) {
            Leer(Symbole.Impression, "Diese Impression gibt es nicht mehr", null) { Knopf("Zurück", art = KnopfArt.HAUPT, onClick = zurueck) }
        }
        return
    }
    LaunchedEffect(id) { Fotos.laden(c); Impressions.gesehen(id); runCatching { Personen.laden(c) } }
    val stil = stilVon(imp)
    val stueck = ImpressionMusik.von(imp.musik.removePrefix("cc0:"))
    val schlagMs = 60_000L / (stueck?.bpm ?: 90)
    val versatz = stueck?.versatzMs ?: 0L
    val medien = remember(imp.fotos, Fotos.version.intValue) { imp.fotos.mapNotNull { Fotos.eintrag(it) } }
    val folien = remember(medien, stil, schlagMs) { folienBauen(medien, stil, schlagMs, versatz) }
    val anfang = remember(folien) { LongArray(folien.size).also { a -> var s = 0L; folien.forEachIndexed { i, f -> a[i] = s; s += f.ms } } }
    val gesamt = remember(folien) { folien.sumOf { it.ms } }
    val blendeMs = when (stil) { ImpStil.LEBHAFT -> 380L; ImpStil.RUHIG -> 900L; ImpStil.NOSTALGISCH -> 1100L }
    // Stil- oder Musikwechsel ändert die Folien (Collagen nur bei Lebhaft) – dann von vorn, sonst zeigt pos ins Leere
    var pos by rememberSaveable(id, folien.size) { mutableIntStateOf(0) }
    val t = remember { mutableLongStateOf(0L) }
    LaunchedEffect(folien) { t.longValue = 0 }
    var laeuft by remember { mutableStateOf(true) }
    var bedienung by remember { mutableStateOf(false) }
    var menue by remember { mutableStateOf(false) }
    val ueberblenden by remember(blendeMs, folien) { derivedStateOf { pos in 1..folien.lastIndex && t.longValue < blendeMs } }
    // Zeit seit dem letzten Schlag (für Zoom-Stöße im Takt)
    val seitSchlag = { ((anfang[pos] + t.longValue - versatz).coerceAtLeast(0) % schlagMs) }

    val musik = remember {
        ExoPlayer.Builder(c).setMediaSourceFactory(DefaultMediaSourceFactory(c).setDataSourceFactory(MusikCache.netz(c))).build()
            .apply { repeatMode = Player.REPEAT_MODE_ONE; volume = 0f }
    }
    val view = LocalView.current
    DisposableEffect(Unit) {
        Spieler.pausieren()
        view.keepScreenOn = true
        val fenster = (c as? Activity)?.window
        val leisten = fenster?.let { WindowCompat.getInsetsController(it, view) }
        leisten?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        leisten?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { view.keepScreenOn = false; leisten?.show(WindowInsetsCompat.Type.systemBars()); musik.release() }
    }
    LaunchedEffect(imp.musik) {
        val uri = impressionMusikUri(imp.musik)
        if (uri == null) { musik.stop(); musik.clearMediaItems(); return@LaunchedEffect }
        musik.setMediaItem(MediaItem.fromUri(uri)); musik.prepare()
        musik.seekTo(musikStelle(imp.musik, anfang.getOrElse(pos) { 0L } + t.longValue))
        if (laeuft) musik.play()
    }
    val leben = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(leben) {
        val b = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_PAUSE) laeuft = false }
        leben.addObserver(b); onDispose { leben.removeObserver(b) }
    }
    LaunchedEffect(laeuft, folien) {
        if (!laeuft) { musik.pause(); return@LaunchedEffect }
        if (pos == folien.lastIndex && t.longValue >= folien[pos].ms) { pos = 0; t.longValue = 0; musik.seekTo(0) }
        musik.play()
        var letzte = withFrameMillis { it }
        while (true) {
            val jetzt = withFrameMillis { it }
            t.longValue += (jetzt - letzte).coerceIn(0, 100); letzte = jetzt
            val vergangen = anfang[pos] + t.longValue
            musik.volume = ((vergangen / 1500f).coerceIn(0f, 1f) * ((gesamt - vergangen) / 3000f).coerceIn(0f, 1f)) * 0.9f
            if (t.longValue >= folien[pos].ms) {
                if (pos == folien.lastIndex) { laeuft = false; bedienung = true; break }
                pos++; t.longValue = 0
            }
        }
    }
    fun springen(neu: Int) {
        pos = neu.coerceIn(0, folien.lastIndex); t.longValue = blendeMs
        musik.seekTo(musikStelle(imp.musik, anfang[pos] + blendeMs))
        if (!laeuft) laeuft = true
    }
    // Vorladen: die nächsten Bilder klein (sofort sichtbar) und groß
    LaunchedEffect(pos) {
        folien.drop(pos).take(4).flatMap { it.medien }.filter { !it.foto.video }.forEach {
            FotoBilder.lader(c).enqueue(FotoBilder.anfrage(c, it.foto, FotoBilder.GROSS))
            FotoBilder.lader(c).enqueue(FotoBilder.anfrage(c, it.foto, IMPRESSION_BILD))
        }
    }
    BackHandler(menue) { menue = false }

    Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(folien) {
        detectTapGestures { o ->
            when {
                o.x < size.width * 0.25f -> springen(pos - 1)
                o.x > size.width * 0.75f -> springen(pos + 1)
                else -> bedienung = !bedienung
            }
        }
    }) {
        // Übergang: die alte Folie geht, die neue kommt – je nach Art
        fun fortschritt() = if (pos == 0) 1f else (t.longValue.toFloat() / blendeMs).coerceIn(0f, 1f).let { 1f - (1f - it) * (1f - it) * (1f - it) }
        val w = folien[pos].wechsel
        if (ueberblenden) key(pos - 1) {
            Box(Modifier.fillMaxSize().graphicsLayer {
                val p = fortschritt()
                when (w) {
                    Wechsel.ZOOM -> { scaleX = 1f + 0.35f * p; scaleY = scaleX; alpha = 1f - p }
                    Wechsel.SCHIEBEN -> translationX = -size.width * p
                    Wechsel.HOCH -> translationY = -size.height * p
                    Wechsel.UNSCHAERFE -> if (android.os.Build.VERSION.SDK_INT >= 31) renderEffect = androidx.compose.ui.graphics.BlurEffect(1f + 40f * p, 1f + 40f * p)
                    else -> {}
                }
            }) { FolieZeigen(folien[pos - 1], pos - 1, imp, stil, { folien[pos - 1].ms + t.longValue }, folien[pos - 1].ms, seitSchlag, schlagMs) }
        }
        key(pos) {
            Box(Modifier.fillMaxSize().graphicsLayer {
                val p = fortschritt()
                when (w) {
                    Wechsel.BLENDE -> alpha = p
                    Wechsel.ZOOM -> { scaleX = 0.85f + 0.15f * p; scaleY = scaleX; alpha = p }
                    Wechsel.SCHIEBEN -> translationX = size.width * (1f - p)
                    Wechsel.HOCH -> translationY = size.height * (1f - p)
                    Wechsel.UNSCHAERFE -> { alpha = p; if (android.os.Build.VERSION.SDK_INT >= 31 && p < 1f) renderEffect = androidx.compose.ui.graphics.BlurEffect(1f + 30f * (1f - p), 1f + 30f * (1f - p)) }
                    else -> {}
                }
            }.drawWithContent {
                val p = fortschritt()
                when (w) {
                    Wechsel.KREIS -> if (p < 1f) {
                        val r = kotlin.math.hypot(size.width, size.height) / 2f * p
                        clipPath(androidx.compose.ui.graphics.Path().apply { addOval(androidx.compose.ui.geometry.Rect(center, r)) }) { this@drawWithContent.drawContent() }
                    } else drawContent()
                    Wechsel.WISCH -> clipRect(right = size.width * p) { this@drawWithContent.drawContent() }
                    else -> drawContent()
                }
            }) { FolieZeigen(folien[pos], pos, imp, stil, { t.longValue }, folien[pos].ms, seitSchlag, schlagMs) }
        }
        // Nostalgisch: warmes Filmkorn und Vignette über allem
        if (stil == ImpStil.NOSTALGISCH) Filmkorn({ anfang[pos] + t.longValue })
        // Fortschritt oben, dünn
        Box(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().height(3.dp)
            .clip(CircleShape).background(Color.White.copy(alpha = 0.25f))) {
            Box(Modifier.fillMaxSize().graphicsLayer {
                val p = ((anfang[pos] + t.longValue).toFloat() / gesamt).coerceIn(0f, 1f)
                scaleX = p; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f)
            }.background(Color.White))
        }
        // Bedienung
        AnimatedVisibility(bedienung || !laeuft, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f))) {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 16.dp, start = 8.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    RundKnopf(Symbole.Schliessen, "Schließen", farbe = Color.White, onClick = zurueck)
                    Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                        Text(imp.titel, style = Schrift.zeile, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${imp.unter} · ${stil.titel}", style = Schrift.mini, color = Color.White.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    RundKnopf(Symbole.Mehr, "Mehr", farbe = Color.White) { menue = true; laeuft = false }
                }
                Box(Modifier.align(Alignment.Center).size(76.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.18f))
                    .antippen(form = CircleShape) { laeuft = !laeuft; if (laeuft) bedienung = false }, contentAlignment = Alignment.Center) {
                    Icon(if (laeuft) Symbole.Pause else if (pos == folien.lastIndex && t.longValue >= folien[pos].ms) Symbole.VonVorn else Symbole.Abspielen,
                        if (laeuft) "Anhalten" else "Abspielen", tint = Color.White, modifier = Modifier.size(40.dp))
                }
                Row(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 24.dp).clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.16f)).antippen(form = CircleShape) { menue = true; laeuft = false }
                    .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Symbole.Note, null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Text(imp.musikTitel, style = Schrift.klein, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    if (menue) ImpressionMenue(imp, { menue = false }, zurueck)
}

// Filmkorn (wechselndes Rauschen), warme Tönung und dunkle Ränder
@Composable
private fun Filmkorn(zeit: () -> Long) {
    val korn = remember {
        val b = android.graphics.Bitmap.createBitmap(160, 160, android.graphics.Bitmap.Config.ARGB_8888)
        val r = java.util.Random(7)
        for (x in 0 until 160) for (y in 0 until 160) { val v = r.nextInt(256); b.setPixel(x, y, android.graphics.Color.argb(26, v, v, v)) }
        b.asImageBitmap()
    }
    androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
        val f = (zeit() / 42) % 7
        drawRect(Color(0x1FFF9A3C))                                   // warm
        val dx = (f * 37 % 160).toInt(); val dy = (f * 61 % 160).toInt()
        var x = -dx
        while (x < size.width) { var y = -dy; while (y < size.height) { drawImage(korn, androidx.compose.ui.geometry.Offset(x.toFloat(), y.toFloat())); y += 160 }; x += 160 }
        drawRect(Brush.radialGradient(0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.55f), center = center, radius = size.maxDimension * 0.75f))
    }
}

// Eine Folie: Titel, Foto (Kamerafahrt) oder Video (stumm), Collage, Abspann
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun FolieZeigen(f: Folie, index: Int, imp: Impression, stil: ImpStil, zeit: () -> Long, dauer: Long, seitSchlag: () -> Long, schlagMs: Long) {
    Box(Modifier.fillMaxSize()) {
        when (f.art) {
            1 -> { val e = f.e ?: return@Box; if (e.foto.video) VideoFolie(e) else FotoFolie(e, index, zeit, dauer, stil, seitSchlag) }
            3, 4 -> CollageFolie(f.medien, f.art == 4, zeit, schlagMs)
            2 -> MosaikFolie(f.medien, zeit)
            else -> f.e?.let { FotoFolie(it, index, zeit, dauer, ImpStil.RUHIG, seitSchlag, gedimmt = true) }
        }
        if (f.art == 0 || f.art == 2) {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.15f), 0.5f to Color.Black.copy(alpha = 0.35f), 1f to Color.Black.copy(alpha = 0.88f))))
            Column(Modifier.align(if (f.art == 2) Alignment.Center else Alignment.BottomStart).navigationBarsPadding()
                .padding(start = 28.dp, end = 28.dp, bottom = if (f.art == 2) 0.dp else 80.dp),
                horizontalAlignment = if (f.art == 2) Alignment.CenterHorizontally else Alignment.Start) {
                // Titel fliegt von links herein, darunter der Zeitraum
                Text(imp.titel, style = Schrift.anzeige.copy(fontSize = 44.sp, lineHeight = 48.sp, fontWeight = FontWeight.ExtraBold), color = Color.White,
                    textAlign = if (f.art == 2) TextAlign.Center else TextAlign.Start,
                    modifier = Modifier.graphicsLayer {
                        val p = (zeit() / 600f).coerceIn(0f, 1f).let { 1f - (1f - it) * (1f - it) * (1f - it) }
                        alpha = p; translationX = if (f.art == 0) -size.width * 0.35f * (1f - p) else 0f; scaleX = if (f.art == 2) 0.9f + 0.1f * p else 1f; scaleY = scaleX
                    })
                Text(if (f.art == 2) "Sortaurus · Impression" else imp.unter, style = Schrift.zeile, color = Color.White.copy(alpha = 0.9f),
                    modifier = Modifier.padding(top = 10.dp).graphicsLayer { alpha = ((zeit() - 350) / 500f).coerceIn(0f, 1f) })
            }
        }
    }
}

// Bild in Stufen: sofort das kleine (meist schon da), darüber das große, sobald es geladen ist
@Composable
private fun StufenBild(e: FotoEintrag, scale: ContentScale, modifier: Modifier) {
    val c = LocalContext.current
    Box(modifier) {
        AsyncImage(model = remember(e.schluessel) { FotoBilder.anfrage(c, e.foto, FotoBilder.GROSS) }, imageLoader = FotoBilder.lader(c),
            contentDescription = null, contentScale = scale, modifier = Modifier.fillMaxSize())
        AsyncImage(model = remember(e.schluessel) { FotoBilder.anfrage(c, e.foto, IMPRESSION_BILD) }, imageLoader = FotoBilder.lader(c),
            contentDescription = null, contentScale = scale, modifier = Modifier.fillMaxSize())
    }
}

// Foto mit Kamerafahrt (auf das Gesicht, falls erkannt); Lebhaft: Zoom-Stoß auf jedem Schlag.
// Querformat im Hochformat: ganz zeigen, dahinter unscharf vergrößert.
@Composable
private fun FotoFolie(e: FotoEintrag, index: Int, zeit: () -> Long, dauer: Long, stil: ImpStil, seitSchlag: () -> Long, gedimmt: Boolean = false) {
    val f = e.foto
    val ziel = remember(e.schluessel) { gesicht(e) }
    val rein = index % 2 == 0
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        val hochkantBild = maxHeight > maxWidth
        val querImHoch = quer(f) && hochkantBild
        // Gesicht im Bild → Punkt auf dem Bildschirm (bei Zuschneiden auf den Bildschirm)
        val gedreht = f.ausrichtung in 5..8
        val bildA = (if (gedreht) f.hoehe else f.breite).toFloat() / (if (gedreht) f.breite else f.hoehe).coerceAtLeast(1)
        val boxA = maxWidth.value / maxHeight.value
        val ursprung = ziel?.takeIf { !querImHoch && bildA > 0 }?.let { (fx, fy) ->
            if (bildA > boxA) androidx.compose.ui.graphics.TransformOrigin((0.5f + (fx - 0.5f) * bildA / boxA).coerceIn(0.15f, 0.85f), fy.coerceIn(0.15f, 0.85f))
            else androidx.compose.ui.graphics.TransformOrigin(fx.coerceIn(0.15f, 0.85f), (0.5f + (fy - 0.5f) * boxA / bildA).coerceIn(0.15f, 0.85f))
        }
        val kamera = Modifier.fillMaxSize().graphicsLayer {
            val p = (zeit().toFloat() / dauer).coerceIn(0f, 1.25f)
            val stoss = if (stil == ImpStil.LEBHAFT) 0.045f * kotlin.math.exp(-seitSchlag() / 140f) else 0f
            val s = (if (ursprung != null) 1.02f + 0.16f * p else if (rein) 1.03f + 0.09f * p else 1.12f - 0.09f * p) + stoss
            scaleX = s; scaleY = s
            if (ursprung != null) transformOrigin = ursprung
            else {
                translationX = size.width * 0.025f * (if (index % 4 < 2) p - 0.5f else 0.5f - p)
                translationY = size.height * 0.012f * (if (index % 3 == 0) p - 0.5f else 0.5f - p)
            }
        }
        if (querImHoch) {
            StufenBild(e, ContentScale.Crop, Modifier.fillMaxSize().blur(28.dp).graphicsLayer { alpha = 0.55f; scaleX = 1.2f; scaleY = 1.2f })
            StufenBild(e, ContentScale.Fit, kamera)
        } else StufenBild(e, ContentScale.Crop, kamera)
        if (gedimmt) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.2f)))
    }
}

// Collage: zwei Hochformate nebeneinander (das zweite kommt einen Schlag später) oder drei Querformate übereinander
@Composable
private fun CollageFolie(medien: List<FotoEintrag>, drei: Boolean, zeit: () -> Long, schlagMs: Long) {
    Box(Modifier.fillMaxSize().background(Color(0xFF0F0E17)).statusBarsPadding().navigationBarsPadding().padding(12.dp)) {
        if (!drei) Row(Modifier.fillMaxSize().padding(vertical = 40.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            medien.take(2).forEachIndexed { i, e ->
                StufenBild(e, ContentScale.Crop, Modifier.weight(1f).fillMaxHeight().graphicsLayer {
                    val start = i * schlagMs
                    val p = ((zeit() - start) / 420f).coerceIn(0f, 1f).let { 1f - (1f - it) * (1f - it) * (1f - it) }
                    translationY = (if (i == 0) -1f else 1f) * size.height * (1f - p)
                    val k = 1f + 0.06f * (zeit().toFloat() / 6000f).coerceIn(0f, 1f); scaleX = k; scaleY = k
                    clip = true; shape = RoundedCornerShape(22.dp)
                })
            }
        } else Column(Modifier.fillMaxSize().padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            medien.take(3).forEachIndexed { i, e ->
                StufenBild(e, ContentScale.Crop, Modifier.weight(1f).fillMaxWidth().graphicsLayer {
                    val start = i * schlagMs / 2
                    val p = ((zeit() - start) / 360f).coerceIn(0f, 1f).let { 1f - (1f - it) * (1f - it) * (1f - it) }
                    translationX = size.width * 1.1f * (1f - p)
                    clip = true; shape = RoundedCornerShape(20.dp)
                })
            }
        }
    }
}

// Abspann: bis zu vier Fotos als Mosaik, das langsam herauszoomt
@Composable
private fun MosaikFolie(medien: List<FotoEintrag>, zeit: () -> Long) {
    Column(Modifier.fillMaxSize().graphicsLayer { val s = 1.2f - 0.2f * (zeit() / 4000f).coerceIn(0f, 1f); scaleX = s; scaleY = s }) {
        medien.chunked(2).forEach { reihe ->
            Row(Modifier.weight(1f).fillMaxWidth()) { reihe.forEach { e -> StufenBild(e, ContentScale.Crop, Modifier.weight(1f).fillMaxHeight()) } }
        }
    }
}

// Video: stumm (die Musik läuft weiter), ab Anfang, füllt den Bildschirm
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun VideoFolie(e: FotoEintrag) {
    val c = LocalContext.current
    var bereit by remember { mutableStateOf(false) }
    val spieler = remember(e.schluessel) {
        ExoPlayer.Builder(c).setMediaSourceFactory(DefaultMediaSourceFactory(c).setDataSourceFactory(MusikCache.netz(c))).build().apply {
            volume = 0f
            setMediaItem(MediaItem.fromUri(MusikQuelle.uri(e.foto.repo, e.foto.pfad)))
            addListener(object : Player.Listener { override fun onRenderedFirstFrame() { bereit = true } })
            prepare(); playWhenReady = true
        }
    }
    DisposableEffect(spieler) { onDispose { spieler.release() } }
    Box(Modifier.fillMaxSize()) {
        // Standbild, bis das Video läuft
        if (!bereit) AsyncImage(model = remember(e.schluessel) { FotoBilder.anfrage(c, e.foto, FotoBilder.GROSS) }, imageLoader = FotoBilder.lader(c),
            contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        AndroidView({ ctx -> PlayerView(ctx).apply { useController = false; resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM; player = spieler; setShutterBackgroundColor(android.graphics.Color.TRANSPARENT) } },
            Modifier.fillMaxSize().graphicsLayer { alpha = if (bereit) 1f else 0f })
    }
}

// ── Menü im Abspieler: Musik, Titel, als Video teilen / in die Cloud, löschen ──
@Composable
fun ImpressionMenue(imp: Impression, schliessen: () -> Unit, geloescht: () -> Unit) {
    val c = LocalContext.current
    var musik by remember { mutableStateOf(false) }
    var titel by remember { mutableStateOf(false) }
    var loeschen by remember { mutableStateOf(false) }
    var ziel by remember { mutableStateOf(false) }
    var blatt by remember { mutableStateOf(true) }
    if (blatt) Blatt(schliessen) {
        BlattKopf(imp.titel, "${imp.fotos.size} Fotos · ${imp.musikTitel}") { NeuKachel(Symbole.Impression) }
        BlattPunkt(Symbole.Note, "Musik ändern", unter = imp.musikTitel) { blatt = false; musik = true }
        val stil = stilVon(imp)
        BlattPunkt(Symbole.Impression, "Stil: ${stil.titel}", unter = "Antippen wechselt: Lebhaft · Ruhig · Nostalgisch") {
            Impressions.aendern(imp.copy(stil = ImpStil.entries[(stil.ordinal + 1) % ImpStil.entries.size].name)); schliessen()
        }
        BlattPunkt(Symbole.Bearbeiten, "Titel ändern") { blatt = false; titel = true }
        BlattPunkt(Symbole.Teilen, "Als Video teilen", unter = "Sortaurus rechnet eine MP4 – das dauert etwas") { ImpressionExport.starten(c, imp, null); schliessen() }
        BlattPunkt(Symbole.Hochladen, "Als Video in die Cloud", unter = "MP4 in einen Ordner deiner Wahl") { blatt = false; ziel = true }
        BlattPunkt(Symbole.Loeschen, "Löschen", Farbe.rot, unter = "Nur die Impression – die Fotos bleiben") { blatt = false; loeschen = true }
    }
    if (musik) MusikWahlFenster(imp.musik, schliessen) { m -> Impressions.aendern(imp.copy(musik = m)); schliessen() }
    if (titel) AnlegenFenster("Titel ändern", Symbole.Bearbeiten, null, "Titel", emptyList(), schliessen,
        anlegen = { n -> Impressions.aendern(imp.copy(titel = n.trim())) }, vorgabe = imp.titel, knopf = "Speichern") { _, _ -> schliessen() }
    if (loeschen) Fenster(schliessen, "„${imp.titel}“ löschen?", Symbole.Loeschen, "Die Fotos und Videos selbst bleiben, wo sie sind.") {
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT, onClick = schliessen)
            Knopf("Löschen", art = KnopfArt.GEFAHR) { Impressions.loeschen(imp.id); schliessen(); geloescht() }
        }
    }
    if (ziel) Box(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding()) {
        OrdnerWaehler("Video speichern in", Standardordner.von("fotos") ?: Clouds.standardAblage(), schliessen, verb = "speichern") { a -> ImpressionExport.starten(c, imp, a); schliessen() }
    }
}
