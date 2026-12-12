package de.herdenzentrale.cloud

import androidx.compose.foundation.lazy.grid.items
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// ── Seiten des Fotobereichs ──
sealed class FotoSeite : Seite() {
    object Start : FotoSeite() { override val schluessel = "f:start" }
    data class Liste(val quelle: String, val titel: String) : FotoSeite() { override val schluessel get() = "f:l:${kurzHash(quelle)}" }
    data class Vollbild(val quelle: String, val start: String) : FotoSeite() { override val schluessel get() = "f:v:${kurzHash(quelle + start)}" }
    data class Auswahl(val albumId: String) : FotoSeite() { override val schluessel get() = "f:a:$albumId" }
    data class Bearbeiten(val foto: String) : FotoSeite() { override val schluessel get() = "f:b:${kurzHash(foto)}" }
    object Orte : FotoSeite() { override val schluessel = "f:orte" }
    object Karte : FotoSeite() { override val schluessel = "f:karte" }
    object Personen : FotoSeite() { override val schluessel = "f:personen" }
    object Ordner : FotoSeite() { override val schluessel = "f:ordner" }
    object Einstellungen : FotoSeite() { override val schluessel = "f:einstellungen" }
    object Papierkorb : FotoSeite() { override val schluessel = "f:papierkorb" }
    data class Impression(val id: String) : FotoSeite() { override val schluessel get() = "f:i:$id" }
    data class Gesichter(val person: String) : FotoSeite() { override val schluessel get() = "f:g:$person" }
}

@Composable
fun FotoSeiteZeigen(s: FotoSeite, oeffnen: (Seite) -> Unit, zurueck: () -> Unit, zumAnfang: () -> Unit) {
    when (s) {
        is FotoSeite.Start -> FotoStart(oeffnen)
        is FotoSeite.Liste -> FotoListe(s, oeffnen, zurueck)
        is FotoSeite.Vollbild -> FotoVollbild(s, oeffnen, zurueck)
        is FotoSeite.Auswahl -> FotoAuswahlSeite(s.albumId, zurueck)
        is FotoSeite.Bearbeiten -> FotoBearbeitenSeite(s.foto, zurueck)
        is FotoSeite.Orte -> FotoOrteSeite(oeffnen, zurueck)
        is FotoSeite.Karte -> FotoKarteSeite(oeffnen, zurueck)
        is FotoSeite.Personen -> FotoPersonenSeite(oeffnen, zurueck)
        is FotoSeite.Ordner -> FotoOrdnerSeite(oeffnen, zurueck)
        is FotoSeite.Einstellungen -> FotoEinstellungen(zurueck)
        is FotoSeite.Papierkorb -> FotoPapierkorb(zurueck)
        is FotoSeite.Impression -> ImpressionSpieler(s.id, zurueck)
        is FotoSeite.Gesichter -> GesichterOrdnen(s.person, zurueck)
    }
}

// ── Start: Fotos (Zeitachse) · Alben · Suche ──
@Composable
fun FotoStart(oeffnen: (Seite) -> Unit) {
    val c = LocalContext.current
    LaunchedEffect(Unit) { Fotos.laden(c); Fotos.warten(); Personen.laden(c); FotoEinlesen.beiBedarf(c); if (Personen.an(c)) Personen.planen(c) }
    var teil by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { FotoAnsicht.laden() }
    val auswahl = remember { mutableStateOf(setOf<String>()) }
    Column(Modifier.fillMaxSize()) {
        if (auswahl.value.isNotEmpty()) AuswahlLeiste(auswahl, null)
        else Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Fotos", style = Schrift.anzeige.copy(fontSize = 32.sp), color = Farbe.text, modifier = Modifier.weight(1f))
            // Ansicht: Raster (mit Zwei-Finger-Zoom: Tage, Monate, Jahre) oder Liste mit Details
            if (teil == 0) RundKnopf(if (FotoAnsicht.liste.value) Symbole.Raster else Symbole.ListenAnsicht, if (FotoAnsicht.liste.value) "Als Raster" else "Als Liste mit Details") {
                FotoAnsicht.setzen(!FotoAnsicht.liste.value)
            }
            RundKnopf(Symbole.Einstellungen, "Einstellungen") { oeffnen(FotoSeite.Einstellungen) }
            Spacer(Modifier.width(4.dp))
            KontoKnopf(oeffnen)
        }
        if (Fotos.ordner.isEmpty() && Fotos.bereit) {
            Leer(Symbole.Foto, "Eure Fotos", "Wähle die Ordner mit euren Fotos und Videos. Sortaurus liest Aufnahmedatum, Ort und Kamera und zeigt alles als Zeitachse – mit Alben, Suche und „Heute vor … Jahren“.") {
                Knopf("Ordner wählen", art = KnopfArt.HAUPT, symbol = Symbole.OrdnerOffen) { oeffnen(FotoSeite.Einstellungen) }
            }
            return
        }
        // Videos haben keinen eigenen Reiter (mehr) – dafür gibt es das Album „Videos“ unter Alben
        Segmente(listOf(Segment("Fotos", Symbole.Foto), Segment("Alben", Symbole.Album), Segment("Suche", Symbole.Suchen)), teil.coerceAtMost(2),
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp), breit = true) { teil = it; auswahl.value = emptySet() }
        Fotos.einlesen.value?.let { HintergrundZeile(it, Fotos.fortschritt.value) }
        Aktualisieren({ Pruefen.fotos(c, sofort = true); Pruefen.warten { FotoEinlesen.laeuft } }) {
        when (teil) {
            0 -> {
                val alle = Fotos.alle
                if (alle.isEmpty()) {
                    if (Fotos.einlesen.value != null || Fotos.indexLaedt.value) LadeRaster()
                    else Leer(Symbole.Foto, "Noch keine Fotos", "Die gewählten Ordner enthalten keine Fotos oder Videos.")
                } else if (FotoAnsicht.liste.value) FotoListe(alle, "zeit", auswahl, oeffnen)
                else FotoRaster(alle, "zeit", auswahl, oeffnen, rueckblick = true, stufeWechselbar = true)
            }
            1 -> AlbenTeil(oeffnen)
            else -> SucheTeil(oeffnen, auswahl)
        }
        }
    }
}

// Ansicht der Zeitachse (gemerkt)
object FotoAnsicht {
    val liste = mutableStateOf(false)
    private var geladen = false
    fun laden() { if (!geladen) { geladen = true; liste.value = Fotos.einstellung("ansichtListe", false) } }
    fun setzen(an: Boolean) { liste.value = an; Fotos.einstellungSetzen("ansichtListe", an) }
}

// Liste mit Details: Vorschaubild, Datum und Uhrzeit, Ort, Kamera bzw. Dauer, Größe – gruppiert nach Monat
@Composable
fun FotoListe(eintraege: List<FotoEintrag>, quelle: String, auswahl: MutableState<Set<String>>, oeffnen: (Seite) -> Unit) {
    val c = LocalContext.current
    val waehlen = auswahl.value.isNotEmpty()
    BackHandler(waehlen) { auswahl.value = emptySet() }
    val gruppen = remember(eintraege) { eintraege.groupBy { it.monat }.toList() }
    val monatName = remember { java.time.format.DateTimeFormatter.ofPattern("LLLL yyyy", java.util.Locale.GERMANY) }
    val zeitFormat = remember { java.time.format.DateTimeFormatter.ofPattern("EE, d. MMM · HH:mm", java.util.Locale.GERMANY) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 112.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        gruppen.forEach { (monat, liste) ->
            item(key = "m$monat") {
                AbschnittTitel(java.time.YearMonth.of(monat / 100, monat % 100).format(monatName).replaceFirstChar { it.uppercase() }) {
                    Text("${liste.size}", style = Schrift.klein, color = Farbe.leise)
                }
            }
            itemsIndexed(liste, key = { _, e -> e.schluessel }) { i, e ->
                val an = e.schluessel in auswahl.value
                val f = e.foto
                val zeit = java.time.Instant.ofEpochMilli(e.zeit).atZone(java.time.ZoneOffset.UTC).format(zeitFormat)
                val unter = listOfNotNull(e.ort, if (f.video && f.dauer > 0) Videos.dauerText(f.dauer) else f.kamera.ifBlank { null },
                    if (f.breite > 0) "${f.breite}×${f.hoehe}" else null, groesseText(f.groesse)).joinToString(" · ")
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                    .antippen(form = gruppenForm(i, liste.size), federn = false, lang = { auswahl.value = if (an) auswahl.value - e.schluessel else auswahl.value + e.schluessel }) {
                        if (waehlen) auswahl.value = if (an) auswahl.value - e.schluessel else auswahl.value + e.schluessel
                        else oeffnen(FotoSeite.Vollbild(quelle, e.schluessel))
                    }.background(if (an) Farbe.akzentFlaeche else Farbe.flaeche).padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (waehlen) AuswahlPunkt(an)
                    Box(Modifier.size(64.dp).clip(RoundedCornerShape(14.dp)).background(Farbe.flaeche2), contentAlignment = Alignment.Center) {
                        coil.compose.AsyncImage(FotoBilder.anfrage(c, f, 256), f.name, imageLoader = FotoBilder.lader(c),
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        if (f.video) Icon(Symbole.Abspielen, null, tint = Color.White, modifier = Modifier.size(24.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(zeit, style = Schrift.zeile, color = Farbe.text, maxLines = 1)
                        Text(unter, style = Schrift.klein, color = Farbe.leise, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(f.name, style = Schrift.mini, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}


@Composable
private fun LadeRaster() {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val n = (maxWidth / 110.dp).toInt().coerceAtLeast(3)
        LazyVerticalGrid(GridCells.Fixed(n), userScrollEnabled = false, modifier = Modifier.padding(top = 40.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(n * 6) { Box(Modifier.aspectRatio(1f).background(Farbe.flaeche2)) }
        }
    }
}

// ── Raster mit Gruppen, Zwei-Finger-Zoom, Mehrfachauswahl (gedrückt halten und ziehen) und Schnell-Scrollleiste ──
private sealed class RZeile {
    class Kopf(val titel: String, val unter: String?, val von: Int, val bis: Int) : RZeile()
    class Zelle(val i: Int) : RZeile()
    object Rueckblick : RZeile()
    object Ende : RZeile()
}

@Composable
fun FotoRaster(eintraege: List<FotoEintrag>, quelle: String, auswahl: MutableState<Set<String>>, oeffnen: (Seite) -> Unit,
               rueckblick: Boolean = false, stufeWechselbar: Boolean = false, immerAuswahl: Boolean = false, festeStufe: Int = 0) {
    val stufe = if (stufeWechselbar) Fotos.stufe.intValue else festeStufe
    val rb = if (rueckblick && stufe == 0) remember(eintraege) { Fotos.rueckblick() } else emptyList()
    val mitReihe = rb.isNotEmpty() || (rueckblick && stufe == 0 && Impressions.liste.isNotEmpty())
    val zeilen = remember(eintraege, stufe, mitReihe) { zeilenBauen(eintraege, stufe, mitReihe) }
    val zeileVon = remember(zeilen) { IntArray(eintraege.size).also { a -> zeilen.forEachIndexed { z, r -> if (r is RZeile.Zelle) a[r.i] = z } } }
    val kopfVon = remember(zeilen) { var k = ""; Array(zeilen.size) { z -> (zeilen[z] as? RZeile.Kopf)?.let { k = it.titel }; k } }
    val state = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val haptik = LocalHapticFeedback.current
    val dichte = LocalDensity.current
    val waehlen = immerAuswahl || auswahl.value.isNotEmpty()
    BackHandler(auswahl.value.isNotEmpty() && !immerAuswahl) { auswahl.value = emptySet() }

    // Beim Wechsel der Dichte das Foto oben im Blick behalten
    var anker by remember { mutableIntStateOf(-1) }
    LaunchedEffect(stufe) { if (anker in zeileVon.indices) state.scrollToItem(zeileVon[anker]) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val spalten = when (stufe) { 0 -> (maxWidth / 110.dp).toInt().coerceAtLeast(3); 1 -> (maxWidth / 66.dp).toInt().coerceAtLeast(5); else -> (maxWidth / 44.dp).toInt().coerceAtLeast(7) }
        val hoehePx = with(dichte) { maxHeight.toPx() }
        fun zelleBei(o: Offset): Int? = state.layoutInfo.visibleItemsInfo.firstOrNull {
            o.x >= it.offset.x && o.x < it.offset.x + it.size.width && o.y >= it.offset.y && o.y < it.offset.y + it.size.height
        }?.let { (zeilen.getOrNull(it.index) as? RZeile.Zelle)?.i }
        fun kopfBei(o: Offset): RZeile.Kopf? = state.layoutInfo.visibleItemsInfo.firstOrNull {
            o.y >= it.offset.y && o.y < it.offset.y + it.size.height
        }?.let { zeilen.getOrNull(it.index) as? RZeile.Kopf }

        // Ziehen beim Auswählen: Bereich von Start bis Finger; am Rand läuft die Liste mit
        var zugStart by remember { mutableIntStateOf(-1) }
        var zugVorher by remember { mutableStateOf(setOf<String>()) }
        var zugAn by remember { mutableStateOf(true) }
        var randTempo by remember { mutableFloatStateOf(0f) }
        var letzterPunkt by remember { mutableStateOf(Offset.Zero) }
        var langGedrueckt by remember { mutableStateOf(false) }
        fun zugAnwenden(o: Offset) {
            val i = zelleBei(o) ?: return
            if (zugStart < 0) return
            val bereich = (minOf(zugStart, i)..maxOf(zugStart, i)).map { eintraege[it].schluessel }
            auswahl.value = if (zugAn) zugVorher + bereich else zugVorher - bereich.toSet()
        }
        LaunchedEffect(randTempo) {
            while (isActive && randTempo != 0f) { state.scrollBy(randTempo); zugAnwenden(letzterPunkt); delay(16) }
        }

        LazyVerticalGrid(
            GridCells.Fixed(spalten), state = state,
            // während man durch Ziehen auswählt, scrollt das Raster nicht selbst (sonst schluckt es die Bewegung); am Rand läuft es über randTempo mit
            userScrollEnabled = zugStart < 0,
            horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.fillMaxSize()
                .pointerInput(stufeWechselbar) {
                    if (!stufeWechselbar) return@pointerInput
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var zoom = 1f; var fertig = false
                        do {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                            if (ev.changes.count { it.pressed } >= 2) {
                                zoom *= ev.calculateZoom()
                                if (!fertig && (zoom > 1.3f || zoom < 0.75f)) {
                                    val neu = (Fotos.stufe.intValue + if (zoom > 1f) -1 else 1).coerceIn(0, 2)
                                    if (neu != Fotos.stufe.intValue) {
                                        anker = (zeilen.getOrNull(state.firstVisibleItemIndex + spalten) as? RZeile.Zelle)?.i
                                            ?: (state.firstVisibleItemIndex until zeilen.size).firstNotNullOfOrNull { (zeilen[it] as? RZeile.Zelle)?.i } ?: -1
                                        Fotos.stufeSetzen(neu)
                                        haptik.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                    fertig = true
                                }
                                ev.changes.forEach { it.consume() }
                            }
                        } while (ev.changes.any { it.pressed })
                    }
                }
                .pointerInput(eintraege, zeilen, waehlen) {
                    detectTapGestures(
                        onPress = { langGedrueckt = false },
                        onTap = { o ->
                            if (langGedrueckt) return@detectTapGestures
                            val i = zelleBei(o)
                            if (i != null) {
                                val k = eintraege[i].schluessel
                                if (waehlen) auswahl.value = if (k in auswahl.value) auswahl.value - k else auswahl.value + k
                                else oeffnen(FotoSeite.Vollbild(quelle, k))
                            } else if (waehlen) kopfBei(o)?.let { kopf ->
                                val gruppe = (kopf.von until kopf.bis).map { eintraege[it].schluessel }
                                auswahl.value = if (gruppe.all { it in auswahl.value }) auswahl.value - gruppe.toSet() else auswahl.value + gruppe
                            }
                        })
                }
                .pointerInput(eintraege, zeilen) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { o ->
                            val i = zelleBei(o) ?: return@detectDragGesturesAfterLongPress
                            langGedrueckt = true
                            haptik.performHapticFeedback(HapticFeedbackType.LongPress)
                            zugStart = i; zugVorher = auswahl.value
                            zugAn = eintraege[i].schluessel !in auswahl.value
                            letzterPunkt = o
                            zugAnwenden(o)
                        },
                        onDrag = { change, _ ->
                            letzterPunkt = change.position
                            if (zugStart < 0) return@detectDragGesturesAfterLongPress
                            val rand = with(dichte) { 72.dp.toPx() }
                            randTempo = when {
                                change.position.y < rand -> -((rand - change.position.y) / rand) * 28f
                                change.position.y > hoehePx - rand -> ((change.position.y - (hoehePx - rand)) / rand) * 28f
                                else -> 0f
                            }
                            zugAnwenden(change.position)
                        },
                        onDragEnd = { zugStart = -1; randTempo = 0f },
                        onDragCancel = { zugStart = -1; randTempo = 0f },
                    )
                },
        ) {
            zeilen.forEachIndexed { z, r ->
                when (r) {
                    is RZeile.Rueckblick -> item(key = "rueckblick", span = { GridItemSpan(maxLineSpan) }) { RueckblickReihe(rb, oeffnen) }
                    is RZeile.Kopf -> item(key = "k$z", span = { GridItemSpan(maxLineSpan) }, contentType = "kopf") {
                        val gruppe = r.von until r.bis
                        val alleDrin = waehlen && gruppe.all { eintraege[it].schluessel in auswahl.value }
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = if (stufe == 0) 18.dp else 14.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (waehlen) {
                                Icon(if (alleDrin) Symbole.OfflineVoll else Symbole.Kreis, if (alleDrin) "Gruppe abwählen" else "Gruppe wählen",
                                    tint = if (alleDrin) Farbe.akzent else Farbe.leise, modifier = Modifier.size(22.dp))
                                Spacer(Modifier.width(10.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(r.titel, style = if (stufe == 2) Schrift.titel else Schrift.zeile, color = Farbe.text, maxLines = 1)
                                r.unter?.let { Text(it, style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            }
                        }
                    }
                    is RZeile.Zelle -> item(key = eintraege[r.i].schluessel, contentType = "zelle") {
                        val e = eintraege[r.i]
                        FotoZelle(e, waehlen, e.schluessel in auswahl.value, klein = stufe > 0)
                    }
                    is RZeile.Ende -> item(key = "ende", span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(96.dp)) }
                }
            }
        }

        // Schnell-Scrollleiste rechts: erscheint beim Blättern; Griff ziehen springt durch Monate und Jahre
        if (zeilen.size > spalten * 30) {
            var sichtbar by remember { mutableStateOf(false) }
            var ziehen by remember { mutableStateOf(false) }
            var zugY by remember { mutableFloatStateOf(0f) }
            LaunchedEffect(state) {
                snapshotFlow { state.isScrollInProgress }.collect { laeuft -> if (laeuft) sichtbar = true else { delay(1500); if (!ziehen) sichtbar = false } }
            }
            val anteil = if (zeilen.isEmpty()) 0f else state.firstVisibleItemIndex.toFloat() / zeilen.size
            val alpha by animateFloatAsState(if (sichtbar || ziehen) 1f else 0f, tween(200), label = "leiste")
            val griffH = 56.dp
            val bahnPx = with(dichte) { (maxHeight - griffH - 16.dp).toPx() }.coerceAtLeast(1f)
            val y = if (ziehen) zugY else anteil * bahnPx
            if (alpha > 0.01f) Box(Modifier.align(Alignment.TopEnd).padding(top = 8.dp).offset { IntOffset(0, y.roundToInt()) }
                .size(width = 44.dp, height = griffH).graphicsLayer { this.alpha = alpha }
                .pointerInput(zeilen) {
                    detectVerticalDragGestures(
                        onDragStart = { ziehen = true; zugY = anteil * bahnPx },
                        onDragEnd = { ziehen = false; sichtbar = false }, onDragCancel = { ziehen = false },
                        onVerticalDrag = { change, dy ->
                            zugY = (zugY + dy).coerceIn(0f, bahnPx)
                            val z = ((zugY / bahnPx) * (zeilen.size - 1)).toInt()
                            scope.launch { state.scrollToItem(z) }
                            change.consume()
                        })
                }, contentAlignment = Alignment.CenterEnd) {
                Box(Modifier.padding(end = 4.dp).size(width = 28.dp, height = 48.dp).clip(RoundedCornerShape(14.dp)).background(Farbe.umgekehrt.copy(alpha = 0.85f)),
                    contentAlignment = Alignment.Center) {
                    Icon(Symbole.Ziehen, "Schnell blättern", tint = Farbe.aufUmgekehrt, modifier = Modifier.size(18.dp))
                }
            }
            if (ziehen) {
                val titel = kopfVon.getOrNull(state.firstVisibleItemIndex).orEmpty()
                if (titel.isNotEmpty()) Box(Modifier.align(Alignment.TopEnd).offset { IntOffset(-with(dichte) { 52.dp.roundToPx() }, y.roundToInt() + with(dichte) { 16.dp.roundToPx() }) }
                    .clip(RoundedCornerShape(16.dp)).background(Farbe.umgekehrt).padding(horizontal = 14.dp, vertical = 8.dp)) {
                    Text(titel, style = Schrift.zeile, color = Farbe.aufUmgekehrt, maxLines = 1)
                }
            }
        }
    }
}

private fun zeilenBauen(l: List<FotoEintrag>, stufe: Int, rueckblick: Boolean): List<RZeile> {
    val z = ArrayList<RZeile>(l.size + l.size / 4 + 4)
    if (rueckblick) z += RZeile.Rueckblick
    var i = 0
    while (i < l.size) {
        val schl = when (stufe) { 0 -> l[i].tag; 1 -> l[i].monat; else -> l[i].jahr }
        var j = i
        while (j < l.size && when (stufe) { 0 -> l[j].tag; 1 -> l[j].monat; else -> l[j].jahr } == schl) j++
        val titel = when (stufe) { 0 -> FotoZeit.tagKopf(l[i].zeit); 1 -> FotoZeit.monatKopf(l[i].zeit); else -> FotoZeit.jahrKopf(l[i].zeit) }
        // Unterzeile: die häufigsten Orte der Gruppe
        val orte = (i until j).mapNotNull { l[it].ort }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(if (stufe == 0) 2 else 3).map { it.key }
        z += RZeile.Kopf(titel, orte.joinToString(" · ").ifEmpty { null }, i, j)
        for (k in i until j) z += RZeile.Zelle(k)
        i = j
    }
    z += RZeile.Ende
    return z
}

// Eine Kachel: Platzhalterfarbe → Vorschaubild; Video mit Dauer, Favorit mit Herz, Auswahl mit Haken
@Composable
fun FotoZelle(e: FotoEintrag, waehlen: Boolean, gewaehlt: Boolean, klein: Boolean = false) {
    val c = LocalContext.current
    val f = e.foto
    val s by animateFloatAsState(if (gewaehlt) 0.86f else 1f, tween(160), label = "wahl")
    val platz = if (f.farbe != 0) Color(f.farbe).copy(alpha = 0.55f) else Farbe.flaeche2
    Box(Modifier.aspectRatio(1f).background(if (gewaehlt) Farbe.akzentFlaeche else Color.Transparent)) {
        Box(Modifier.fillMaxSize().graphicsLayer { scaleX = s; scaleY = s; clip = true; shape = RoundedCornerShape(if (gewaehlt) 12.dp else 0.dp) }.background(platz)) {
            AsyncImage(model = remember(f.schluessel, f.id) { FotoBilder.anfrage(c, f, FotoBilder.RASTER) }, imageLoader = FotoBilder.lader(c),
                contentDescription = f.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (f.video || Fotos.istFavorit(e.schluessel) || f.bewegt) {
                Box(Modifier.fillMaxWidth().height(28.dp).align(Alignment.BottomCenter).background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.45f)))))
            }
            if (f.video) Row(Modifier.align(Alignment.BottomEnd).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!klein) Text(Videos.dauerText(f.dauer).takeIf { f.dauer > 0 } ?: "", style = Schrift.mini, color = Color.White)
                Icon(Symbole.Abspielen, "Video", tint = Color.White, modifier = Modifier.size(if (klein) 14.dp else 18.dp))
            }
            if (Fotos.istFavorit(e.schluessel) && !klein) Icon(Symbole.HerzVoll, "Favorit", tint = Color.White, modifier = Modifier.align(Alignment.BottomStart).padding(5.dp).size(16.dp))
            if (f.bewegt && !f.video && !klein) Icon(Symbole.Bewegt, "Bewegtes Foto", tint = Color.White, modifier = Modifier.align(Alignment.TopEnd).padding(5.dp).size(16.dp))
        }
        if (waehlen) {
            Box(Modifier.padding(6.dp).size(if (klein) 18.dp else 24.dp).clip(CircleShape)
                .background(if (gewaehlt) Farbe.akzent else Color.Black.copy(alpha = 0.25f)), contentAlignment = Alignment.Center) {
                if (gewaehlt) Icon(Symbole.Haken, "gewählt", tint = Farbe.aufAkzent, modifier = Modifier.size(if (klein) 13.dp else 17.dp))
                else Icon(Symbole.Kreis, "nicht gewählt", tint = Color.White, modifier = Modifier.fillMaxSize())
            }
        }
    }
}

// „Heute vor … Jahren“: Karten oben in der Zeitachse
@Composable
private fun RueckblickReihe(rb: List<Pair<Int, List<FotoEintrag>>>, oeffnen: (Seite) -> Unit) {
    val c = LocalContext.current
    val jahrJetzt = FotoZeit.jahrVon(FotoZeit.jetzt())
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 4.dp, bottom = 4.dp)) {
        // neueste Impressions zuerst (ungesehene vorn), dann „Heute vor … Jahren“
        items(Impressions.liste.sortedBy { it.gesehen }.take(6), key = { "i" + it.id }) { i -> ImpressionKarte(i) { oeffnen(FotoSeite.Impression(i.id)) } }
        items(rb, key = { it.first }) { (jahr, liste) ->
            val titel = Fotos.titelbild(liste) ?: return@items
            val vor = jahrJetzt - jahr
            Box(Modifier.width(128.dp).aspectRatio(0.72f).clip(RoundedCornerShape(20.dp))
                .antippen(form = RoundedCornerShape(20.dp)) { oeffnen(FotoSeite.Vollbild("rueckblick:$jahr", titel.schluessel)) }
                .background(if (titel.foto.farbe != 0) Color(titel.foto.farbe) else Farbe.flaeche2)) {
                AsyncImage(model = remember(titel.schluessel) { FotoBilder.anfrage(c, titel.foto, FotoBilder.GROSS) }, imageLoader = FotoBilder.lader(c),
                    contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.75f))))
                Column(Modifier.align(Alignment.BottomStart).padding(12.dp)) {
                    Text(if (vor == 1) "Vor 1 Jahr" else "Vor $vor Jahren", style = Schrift.zeile.copy(fontSize = 15.sp), color = Color.White)
                    Text("${liste.size} ${if (liste.size == 1) "Foto" else "Fotos"}", style = Schrift.mini, color = Color.White.copy(alpha = 0.85f))
                }
            }
        }
    }
}

// ── Auswahlleiste: Anzahl + Teilen, Album, Favorit, Löschen, mehr ──
@Composable
fun AuswahlLeiste(auswahl: MutableState<Set<String>>, album: Pair<FotoOrdner, FotoAlbum>?) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var albumWahl by remember { mutableStateOf(false) }
    var loeschenFragen by remember { mutableStateOf(false) }
    var mehr by remember { mutableStateOf(false) }
    var impression by remember { mutableStateOf<List<FotoEintrag>?>(null) }
    impression?.let { l ->
        if (l.size < 3) { LaunchedEffect(Unit) { Meldungen.zeigen("Für eine Impression bitte mindestens 3 Fotos wählen"); impression = null } }
        else ImpressionAnlegenFenster(l, "auswahl", "auswahl:" + kurzHash(l.joinToString { it.schluessel }), { impression = null }) { id ->
            impression = null; auswahl.value = emptySet(); Auftraege.impression.value = id
        }
    }
    val fotos = { auswahl.value.mapNotNull { Fotos.eintrag(it)?.foto } }
    Row(Modifier.fillMaxWidth().height(64.dp).padding(start = 4.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        RundKnopf(Symbole.Schliessen, "Auswahl beenden") { auswahl.value = emptySet() }
        Text("${auswahl.value.size}", style = Schrift.titel, color = Farbe.text, modifier = Modifier.weight(1f).padding(start = 4.dp))
        RundKnopf(Symbole.Teilen, "Teilen") {
            scope.launch { runCatching { FotoAktionen.teilen(c, fotos()) { Meldungen.zeigen(it) } }.onFailure { Meldungen.zeigen("Nicht geteilt: ${it.message}") } }
        }
        RundKnopf(Symbole.AlbumNeu, "Zu Album hinzufügen") { albumWahl = true }
        val alleFav = auswahl.value.all { Fotos.istFavorit(it) }
        RundKnopf(if (alleFav) Symbole.HerzVoll else Symbole.Herz, if (alleFav) "Kein Favorit mehr" else "Favorit") {
            FotoEinlesen.favoritSetzen(auswahl.value, !alleFav)
        }
        RundKnopf(Symbole.Loeschen, "Löschen") { loeschenFragen = true }
        RundKnopf(Symbole.Mehr, "Mehr") { mehr = true }
    }
    if (albumWahl) AlbumWahlBlatt(auswahl.value.toList(), { albumWahl = false }) { auswahl.value = emptySet() }
    if (mehr) Blatt({ mehr = false }) {
        BlattPunkt(Symbole.Impression, "Impression erstellen", unter = "Kleine Diashow mit Musik aus der Auswahl") {
            mehr = false; impression = auswahl.value.mapNotNull { Fotos.eintrag(it) }
        }
        BlattPunkt(Symbole.Verschieben, "Verschieben nach …", unter = "In einen anderen Ordner – z. B. Projekte oder Dokumente") {
            mehr = false
            val l = fotos().map { f -> Objekt(f.repo, Fotos.ordnerVon(f.repo, f.pfad)?.repoName ?: "", f.pfad, false) }; auswahl.value = emptySet()
            DateiAktionen.zielWahl.value = DateiAktionen.ZielAuftrag(l, true)
        }
        BlattPunkt(Symbole.Kopieren, "Kopieren nach …", unter = "Die Fotos bleiben hier, eine Kopie kommt dorthin") {
            mehr = false
            val l = fotos().map { f -> Objekt(f.repo, Fotos.ordnerVon(f.repo, f.pfad)?.repoName ?: "", f.pfad, false) }; auswahl.value = emptySet()
            DateiAktionen.zielWahl.value = DateiAktionen.ZielAuftrag(l, false)
        }
        BlattPunkt(Symbole.Ausblenden, "Aus Fotos ausblenden", unter = "Bleibt im Ordner, fehlt aber in Fotos, Erinnerungen und Impressions") {
            mehr = false
            val l = fotos(); auswahl.value = emptySet()
            Fotos.ausblenden(l, true)
            Meldungen.zeigen("${l.size} ausgeblendet – wieder einblenden unter Fotos → Einstellungen")
        }
        BlattPunkt(Symbole.Herunterladen, "Herunterladen", unter = "In den Download-Ordner des Handys (Download/Sortaurus)") {
            mehr = false
            val l = fotos().map { f -> Objekt(f.repo, Fotos.ordnerVon(f.repo, f.pfad)?.repoName ?: "", f.pfad, false) }; auswahl.value = emptySet()
            DateiAktionen.herunterladen(c, l)
        }
        BlattPunkt(Symbole.OfflineFertig, "Offline verfügbar machen", unter = "Auf dem Handy speichern") {
            mehr = false
            // Läuft im App-weiten Bereich: Die Leiste verschwindet mit der Auswahl – ihr eigener Bereich würde mit abgebrochen
            val l = fotos(); auswahl.value = emptySet()
            appScope.launch { runCatching { FotoAktionen.offline(l); Meldungen.zeigen("${l.size} auf dem Handy gespeichert") }.onFailure { Meldungen.zeigen("Nicht gespeichert: ${it.message}") } }
        }
        if (album != null) BlattPunkt(Symbole.PlaylistEntfernen, "Aus dem Album nehmen", unter = "Die Fotos selbst bleiben") {
            mehr = false
            val weg = auswahl.value; auswahl.value = emptySet()
            FotoEinlesen.datenAendern(album.first) { d ->
                val a = d.alben[album.second.id] ?: return@datenAendern d
                d.copy(alben = d.alben + (a.id to a.copy(fotos = a.fotos - weg, titel = a.titel.takeIf { it !in weg }, geaendert = System.currentTimeMillis())))
            }
        }
    }
    if (loeschenFragen) {
        val n = auswahl.value.size
        Fenster({ loeschenFragen = false }, if (n == 1) "Foto löschen?" else "$n Fotos löschen?", Symbole.Loeschen,
            "Sie kommen in den Papierkorb der Bibliothek und lassen sich dort wiederherstellen – unter Alben → Papierkorb oder im Seafile-Web.") {
            FensterKnoepfe {
                Knopf("Abbrechen", art = KnopfArt.TEXT) { loeschenFragen = false }
                Knopf("Löschen", art = KnopfArt.GEFAHR) {
                    loeschenFragen = false
                    val l = fotos(); auswahl.value = emptySet()
                    appScope.launch { val ok = FotoAktionen.loeschen(l); Meldungen.zeigen(if (ok == l.size) "$ok gelöscht" else "$ok von ${l.size} gelöscht") }
                }
            }
        }
    }
}

// Album wählen oder neu anlegen
@Composable
fun AlbumWahlBlatt(schluessel: List<String>, schliessen: () -> Unit, fertig: () -> Unit) {
    var neu by remember { mutableStateOf(false) }
    if (!neu) Blatt(schliessen) {
        BlattKopf("Zu Album hinzufügen", "${schluessel.size} ${if (schluessel.size == 1) "Foto" else "Fotos"}") { TypKachel(Art.BILD) }
        BlattPunkt(Symbole.Plus, "Neues Album") { neu = true }
        Fotos.alben().forEach { (o, a) ->
            BlattPunkt(Symbole.Album, a.name, unter = "${a.fotos.size} Fotos") {
                FotoEinlesen.datenAendern(o) { d ->
                    val alt = d.alben[a.id] ?: a
                    d.copy(alben = d.alben + (a.id to alt.copy(fotos = (alt.fotos + schluessel).distinct(), geaendert = System.currentTimeMillis())))
                }
                Meldungen.zeigen("Zu „${a.name}“ hinzugefügt")
                schliessen(); fertig()
            }
        }
    } else AlbumNeuFenster({ neu = false; schliessen() }, schluessel) { schliessen(); fertig() }
}

@Composable
fun AlbumNeuFenster(abbrechen: () -> Unit, schluessel: List<String>, angelegt: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    Fenster(abbrechen, "Neues Album", Symbole.Album) {
        Feld(name, { name = it }, "Name, z. B. „Sommer an der Ostsee“", autofokus = true)
        val ort = schluessel.firstOrNull()?.let { k -> Fotos.ordnerVon(k.substringBefore(':'), k.substringAfter(':')) } ?: Fotos.ordner.firstOrNull()
        if (ort == null) Hinweis("Erst einen Fotoordner wählen.", Farbe.rot)
        else if (Fotos.ordner.size > 1) Text("Liegt in „${ort.name}“ – sichtbar für alle, die diesen Ordner nutzen.", style = Schrift.klein, color = Farbe.leise)
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT, onClick = abbrechen)
            Knopf("Anlegen", art = KnopfArt.HAUPT, aktiv = name.isNotBlank() && ort != null) {
                val a = FotoAlbum(FotoAlbum.neueId(), name.trim(), schluessel.distinct())
                FotoEinlesen.datenAendern(ort!!) { d -> d.copy(alben = d.alben + (a.id to a)) }
                Meldungen.zeigen("Album „${a.name}“ angelegt")
                angelegt(a.id)
            }
        }
    }
}

// ── Alben ──
@Composable
private fun AlbenTeil(oeffnen: (Seite) -> Unit) {
    val c = LocalContext.current
    var neu by remember { mutableStateOf(false) }
    var neueImpression by remember { mutableStateOf(false) }
    if (neueImpression) ImpressionNeuBlatt({ neueImpression = false }) { id -> neueImpression = false; oeffnen(FotoSeite.Impression(id)) }
    val alben = Fotos.alben()
    val alle = Fotos.alle
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val spalten = (maxWidth / 160.dp).toInt().coerceAtLeast(2)
        LazyVerticalGrid(GridCells.Fixed(spalten), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // Impressions: Diashows mit Musik (von Sortaurus zusammengestellt oder selbst angelegt)
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Row(Modifier.padding(start = 4.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Impressions", style = Schrift.abschnitt, color = Farbe.text, modifier = Modifier.weight(1f))
                        if (Impressions.liste.isNotEmpty()) Text("${Impressions.liste.size}", style = Schrift.klein, color = Farbe.leise)
                    }
                    ImpressionsReihe(oeffnen, { neueImpression = true }, rand = 0.dp)
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Knopf("Neues Album", symbol = Symbole.Plus) { neu = true }
                }
            }
            if (alben.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Text("Noch keine eigenen Alben. Lege eins an oder wähle in der Zeitachse Fotos aus (gedrückt halten) und tippe auf „Zu Album hinzufügen“.",
                    style = Schrift.klein, color = Farbe.leise, modifier = Modifier.padding(horizontal = 4.dp))
            }
            items(alben.size, key = { "a" + alben[it].second.id }) { i ->
                val (_, a) = alben[i]
                val fotos = a.fotos.mapNotNull { Fotos.eintrag(it) }.distinct()
                val titel = a.titel?.let { Fotos.eintrag(it) } ?: fotos.maxByOrNull { it.zeit }
                Column(Modifier.antippen(form = RectangleShape) { oeffnen(FotoSeite.Liste("album:${a.id}", a.name)) }) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(20.dp)).background(Farbe.flaeche2), contentAlignment = Alignment.Center) {
                        if (titel != null) AsyncImage(model = remember(titel.schluessel) { FotoBilder.anfrage(c, titel.foto, FotoBilder.GROSS) }, imageLoader = FotoBilder.lader(c),
                            contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        else Icon(Symbole.Album, null, tint = Farbe.leise, modifier = Modifier.size(40.dp))
                    }
                    Text(a.name, style = Schrift.zeile, color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 4.dp, top = 8.dp))
                    Text(if (fotos.isEmpty()) "leer" else listOf("${fotos.size} ${if (fotos.size == 1) "Foto" else "Fotos"}", FotoZeit.zeitraum(fotos.minOf { it.zeit }, fotos.maxOf { it.zeit })).joinToString(" · "),
                        style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 4.dp))
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) { Text("Automatisch", style = Schrift.abschnitt, color = Farbe.text, modifier = Modifier.padding(start = 4.dp, top = 12.dp)) }
            item(span = { GridItemSpan(maxLineSpan) }) {
                val punkte = buildList {
                    if (Personen.an(c)) add(Triple(Symbole.Person, "Personen", "#personen"))
                    add(Triple(Symbole.Herz, "Favoriten", "fav"))
                    add(Triple(Symbole.Ort, "Orte", "#orte"))
                    if (alle.any { it.foto.lat != null }) add(Triple(Symbole.Karte, "Karte", "#karte"))
                    add(Triple(Symbole.Ordner, "Ordner", "#ordner"))
                    if (alle.any { it.foto.video }) add(Triple(Symbole.Film, "Videos", "typ:video"))
                    if (Fotos.daten.values.any { d -> d.bearbeitungen.values.any { !it.geloescht } }) add(Triple(Symbole.Bearbeitet, "Bearbeitet", "typ:bearbeitet"))
                    if (alle.any { it.foto.selfie }) add(Triple(Symbole.Selfie, "Selfies", "typ:selfie"))
                    if (alle.any { it.foto.screenshot }) add(Triple(Symbole.Screenshot, "Screenshots", "typ:screenshot"))
                    if (alle.any { it.foto.panorama }) add(Triple(Symbole.Panorama, "Panoramen", "typ:panorama"))
                    if (alle.any { it.foto.bewegt }) add(Triple(Symbole.Bewegt, "Bewegte Fotos", "typ:bewegt"))
                    add(Triple(Symbole.Neu, "Zuletzt hinzugefügt", "neu"))
                    add(Triple(Symbole.Loeschen, "Papierkorb", "#papierkorb"))
                }
                Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.padding(horizontal = 0.dp)) {
                    punkte.forEachIndexed { i, (sym, titel, q) ->
                        val anzahl = when (q) {
                            "fav" -> Fotos.nutzer.value.an.count { k -> Fotos.eintrag(k) != null }
                            "#orte" -> alle.mapNotNull { it.ort }.distinct().size
                            "#karte" -> alle.count { it.foto.lat != null }
                            "#personen" -> Personen.gruppen().size
                            "#ordner" -> alle.map { it.foto.repo + it.foto.ordnerPfad }.distinct().size
                            "#papierkorb", "neu" -> -1
                            else -> Fotos.liste(q).size
                        }
                        val form = gruppenForm(i, punkte.size)
                        Row(Modifier.fillMaxWidth().antippen(form = form, federn = false) {
                            when (q) {
                                "#orte" -> oeffnen(FotoSeite.Orte); "#ordner" -> oeffnen(FotoSeite.Ordner); "#karte" -> oeffnen(FotoSeite.Karte); "#personen" -> oeffnen(FotoSeite.Personen)
                                "#papierkorb" -> oeffnen(FotoSeite.Papierkorb)
                                else -> oeffnen(FotoSeite.Liste(q, titel))
                            }
                        }.background(Farbe.flaeche).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Box(Modifier.size(40.dp).clip(RoundedCornerShape(13.dp)).background(Farbe.akzentFlaeche), contentAlignment = Alignment.Center) {
                                Icon(sym, null, tint = Farbe.aufAkzentFlaeche, modifier = Modifier.size(22.dp))
                            }
                            Text(titel, style = Schrift.zeile, color = Farbe.text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (anzahl >= 0) Text("$anzahl", style = Schrift.klein, color = Farbe.leise)
                            Icon(Symbole.Rechts, null, tint = Farbe.leise, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
    }
    if (neu) AlbumNeuFenster({ neu = false }, emptyList()) { id -> neu = false; oeffnen(FotoSeite.Auswahl(id)) }
}

// ── Liste (Album, Ort, Ordner, Favoriten, Videos …) ──
@Composable
fun FotoListe(s: FotoSeite.Liste, oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val auswahl = remember { mutableStateOf(setOf<String>()) }
    val album = if (s.quelle.startsWith("album:")) Fotos.album(s.quelle.removePrefix("album:")) else null
    val titelPerson = s.quelle.takeIf { it.startsWith("person:") }?.let { Personen.personAngaben(Personen.ziel(it.removePrefix("person:"))).name.ifEmpty { "Unbenannte Person" } }
    val liste = remember(s.quelle, Fotos.alle, album?.second, Fotos.nutzer.value, Personen.kataloge.toMap(), Fotos.daten.toMap()) { Fotos.liste(s.quelle) }
    var menue by remember { mutableStateOf(false) }
    var umbenennen by remember { mutableStateOf(false) }
    var loeschen by remember { mutableStateOf(false) }
    val personId = s.quelle.removePrefix("person:").takeIf { s.quelle.startsWith("person:") }
    var personMenue by remember { mutableStateOf(false) }
    var personName by remember { mutableStateOf(false) }
    var zusammen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        if (auswahl.value.isNotEmpty()) AuswahlLeiste(auswahl, album)
        else Kopfzeile(album?.second?.name ?: titelPerson ?: s.titel,
            if (liste.isEmpty()) null else listOf("${liste.size} ${if (liste.size == 1) "Foto" else "Fotos"}", FotoZeit.zeitraum(liste.minOf { it.zeit }, liste.maxOf { it.zeit })).joinToString(" · "),
            zurueck) {
            if (album != null) {
                RundKnopf(Symbole.AlbumNeu, "Fotos hinzufügen") { oeffnen(FotoSeite.Auswahl(album.second.id)) }
                RundKnopf(Symbole.Mehr, "Mehr") { menue = true }
            }
            if (personId != null) {
                RundKnopf(Symbole.Bearbeiten, "Namen geben") { personName = true }
                RundKnopf(Symbole.Mehr, "Mehr") { personMenue = true }
            }
        }
        if (liste.isEmpty()) {
            if (album != null) Leer(Symbole.Album, "Album ist leer", "Füge Fotos aus der Zeitachse hinzu.") {
                Knopf("Fotos hinzufügen", art = KnopfArt.HAUPT, symbol = Symbole.Plus) { oeffnen(FotoSeite.Auswahl(album.second.id)) }
            } else Leer(Symbole.Foto, "Nichts gefunden", if (s.quelle == "fav") "Tippe im Vollbild auf das Herz, um ein Foto als Favorit zu merken." else null)
        } else FotoRaster(liste, s.quelle, auswahl, oeffnen)
    }
    if (personId != null) {
        val p = Personen.personAngaben(Personen.ziel(personId))
        if (personMenue) Blatt({ personMenue = false }) {
            BlattKopf(p.name.ifEmpty { "Unbenannte Person" }, "${liste.size} Fotos") { TypKachel(Art.BILD) }
            BlattPunkt(Symbole.Person, "Gesichter ordnen", unter = "Fremde Gesichter herausnehmen – zu einer anderen oder neuen Person") {
                personMenue = false; oeffnen(FotoSeite.Gesichter(p.id))
            }
            BlattPunkt(Symbole.Geteilt, "Mit anderer Person zusammenführen", unter = "Wenn die Erkennung eine Person zweimal sieht") { personMenue = false; zusammen = true }
            // Zusammenführen rückgängig: jede hineingeführte Person einzeln wieder lösen
            Personen.zusammengefuehrtIn(p.id).forEach { z ->
                BlattPunkt(Symbole.Zurueck, "„${z.name.ifEmpty { "Unbenannte Person" }}“ wieder trennen", unter = "Zusammenführung aufheben") {
                    personMenue = false; Personen.aendern(z.id) { it.copy(zu = null) }
                }
            }
            BlattPunkt(Symbole.Ausblenden, "Ausblenden", unter = "Erscheint nicht mehr unter Personen") { personMenue = false; Personen.aendern(p.id) { it.copy(versteckt = true) }; zurueck() }
        }
        if (personName) {
            var name by remember { mutableStateOf(p.name) }
            Fenster({ personName = false }, "Wer ist das?", Symbole.Person) {
                Feld(name, { name = it }, "Name", autofokus = true)
                FensterKnoepfe {
                    Knopf("Abbrechen", art = KnopfArt.TEXT) { personName = false }
                    Knopf("Speichern", art = KnopfArt.HAUPT) { personName = false; Personen.aendern(p.id) { it.copy(name = name.trim()) } }
                }
            }
        }
        if (zusammen) Blatt({ zusammen = false }) {
            BlattKopf("Zusammenführen mit …", p.name.ifEmpty { "Unbenannte Person" }) { TypKachel(Art.BILD) }
            Personen.gruppen().filter { it.person.id != p.id }.take(40).forEach { g ->
                BlattPunkt(Symbole.Person, g.person.name.ifEmpty { "Unbenannt" }, unter = "${g.fotos.size} Fotos") {
                    zusammen = false
                    Personen.aendern(p.id) { it.copy(zu = g.person.id) }
                    if (p.name.isNotEmpty() && g.person.name.isEmpty()) Personen.aendern(g.person.id) { it.copy(name = p.name) }
                    zurueck()
                }
            }
        }
    }
    if (menue && album != null) Blatt({ menue = false }) {
        BlattKopf(album.second.name, "Album in „${album.first.name}“") { TypKachel(Art.BILD) }
        BlattPunkt(Symbole.Bearbeiten, "Umbenennen") { menue = false; umbenennen = true }
        BlattPunkt(Symbole.Loeschen, "Album löschen", Farbe.rot, unter = "Die Fotos selbst bleiben") { menue = false; loeschen = true }
    }
    if (umbenennen && album != null) {
        var name by remember { mutableStateOf(album.second.name) }
        Fenster({ umbenennen = false }, "Album umbenennen", Symbole.Bearbeiten) {
            Feld(name, { name = it }, "Name", autofokus = true)
            FensterKnoepfe {
                Knopf("Abbrechen", art = KnopfArt.TEXT) { umbenennen = false }
                Knopf("Speichern", art = KnopfArt.HAUPT, aktiv = name.isNotBlank()) {
                    umbenennen = false
                    FotoEinlesen.datenAendern(album.first) { d -> d.copy(alben = d.alben + (album.second.id to (d.alben[album.second.id] ?: album.second).copy(name = name.trim(), geaendert = System.currentTimeMillis()))) }
                }
            }
        }
    }
    if (loeschen && album != null) Fenster({ loeschen = false }, "„${album.second.name}“ löschen?", Symbole.Loeschen, "Nur das Album verschwindet – die Fotos bleiben in ihren Ordnern.") {
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT) { loeschen = false }
            Knopf("Löschen", art = KnopfArt.GEFAHR) {
                loeschen = false
                FotoEinlesen.datenAendern(album.first) { d -> d.copy(alben = d.alben + (album.second.id to album.second.copy(geloescht = true, geaendert = System.currentTimeMillis()))) }
                zurueck()
            }
        }
    }
}

// Fotos für ein Album auswählen
@Composable
fun FotoAuswahlSeite(albumId: String, zurueck: () -> Unit) {
    val album = Fotos.album(albumId)
    val auswahl = remember { mutableStateOf(setOf<String>()) }
    LaunchedEffect(Unit) { auswahl.value = emptySet() }
    Column(Modifier.fillMaxSize()) {
        Kopfzeile(if (auswahl.value.isEmpty()) "Fotos wählen" else "${auswahl.value.size} gewählt", album?.second?.name, zurueck) {
            Knopf("Hinzufügen", art = KnopfArt.HAUPT, aktiv = auswahl.value.isNotEmpty() && album != null, modifier = Modifier.padding(end = 4.dp)) {
                val (o, a) = album!!
                val neu = auswahl.value
                FotoEinlesen.datenAendern(o) { d ->
                    val alt = d.alben[a.id] ?: a
                    d.copy(alben = d.alben + (a.id to alt.copy(fotos = (alt.fotos + neu).distinct(), geaendert = System.currentTimeMillis())))
                }
                Meldungen.zeigen("${neu.size} zu „${a.name}“ hinzugefügt")
                zurueck()
            }
        }
        val alle = Fotos.alle
        val liste = remember(alle, album?.second?.fotos) { val schon = album?.second?.fotos?.toSet().orEmpty(); alle.filter { it.schluessel !in schon } }
        FotoRaster(liste, "zeit", auswahl, {}, immerAuswahl = true)
    }
}

// ── Orte und Ordner ──
@Composable
private fun GruppenListe(titel: String, gruppen: List<Triple<String, String, List<FotoEintrag>>>, leer: String, zurueck: () -> Unit, oeffnen: (Seite) -> Unit) {
    val c = LocalContext.current
    Column(Modifier.fillMaxSize()) {
        Kopfzeile(titel, "${gruppen.size}", zurueck)
        if (gruppen.isEmpty()) { Leer(Symbole.Ort, leer); return@Column }
        BoxWithConstraints {
            val spalten = (maxWidth / 110.dp).toInt().coerceAtLeast(3)
            LazyVerticalGrid(GridCells.Fixed(spalten), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 96.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(gruppen.size, key = { gruppen[it].first }) { i ->
                    val (quelle, name, l) = gruppen[i]
                    val t = Fotos.titelbild(l)
                    Column(Modifier.antippen(form = RectangleShape) { oeffnen(FotoSeite.Liste(quelle, name)) }) {
                        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)).background(t?.foto?.farbe?.takeIf { it != 0 }?.let { Color(it).copy(alpha = 0.55f) } ?: Farbe.flaeche2)) {
                            if (t != null) AsyncImage(model = remember(t.schluessel) { FotoBilder.anfrage(c, t.foto, FotoBilder.RASTER) }, imageLoader = FotoBilder.lader(c),
                                contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        }
                        Text(name, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp, start = 2.dp))
                        Text("${l.size}", style = Schrift.mini, color = Farbe.leise, modifier = Modifier.padding(start = 2.dp))
                    }
                }
            }
        }
    }
}

@Composable
fun FotoOrteSeite(oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val gruppen = remember(Fotos.alle) { FotoSuche.orte().map { (o, l) -> Triple("ort:$o", o, l) } }
    GruppenListe("Orte", gruppen, "Noch keine Orte – Fotos ohne GPS-Angaben haben keinen.", zurueck, oeffnen)
}

@Composable
fun FotoOrdnerSeite(oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val gruppen = remember(Fotos.alle) {
        FotoSuche.ordner().map { (k, l) -> Triple("ordner:$k", k.substringAfter(':').trimEnd('/').substringAfterLast('/').ifEmpty { Fotos.ordnerVon(k.substringBefore(':'), "/")?.repoName ?: "/" }, l) }
    }
    GruppenListe("Ordner", gruppen, "Keine Ordner.", zurueck, oeffnen)
}

// ── Suche ──
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SucheTeil(oeffnen: (Seite) -> Unit, auswahl: MutableState<Set<String>>) {
    val c = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    var gesucht by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(text) { delay(250); gesucht = text.trim() }
    Column(Modifier.fillMaxSize()) {
        Feld(text, { text = it }, "Ort, Monat, Jahr, Kamera, Album …", Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth(), symbol = Symbole.Suchen)
        if (gesucht.isNotEmpty()) {
            val treffer = remember(gesucht, Fotos.alle) { FotoSuche.suchen(gesucht) }
            if (treffer.isEmpty()) Leer(Symbole.NichtsGefunden, "Nichts gefunden", "Gesucht wird in Orten, Monaten und Jahren, Kameras, Ordnern, Alben, Beschreibungen und Dateinamen.")
            else {
                Text("${treffer.size} ${if (treffer.size == 1) "Treffer" else "Treffer"}", style = Schrift.klein, color = Farbe.leise, modifier = Modifier.padding(start = 20.dp, top = 6.dp, bottom = 2.dp))
                FotoRaster(treffer, "suche:$gesucht", auswahl, oeffnen)
            }
            return@Column
        }
        val orte = remember(Fotos.alle) { FotoSuche.orte().take(12) }
        val jahre = remember(Fotos.alle) { FotoSuche.jahre() }
        val kameras = remember(Fotos.alle) { FotoSuche.kameras().take(8) }
        LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {
            if (orte.isNotEmpty()) {
                item { AbschnittTitel("Orte") { Text("Alle", style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = Farbe.akzent, modifier = Modifier.antippen(form = CircleShape) { oeffnen(FotoSeite.Orte) }.padding(8.dp)) } }
                item {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(orte, key = { it.first }) { (ort, l) ->
                            val t = Fotos.titelbild(l)
                            Column(Modifier.width(104.dp).antippen(form = RectangleShape) { oeffnen(FotoSeite.Liste("ort:$ort", ort)) }) {
                                Box(Modifier.size(104.dp).clip(RoundedCornerShape(16.dp)).background(Farbe.flaeche2)) {
                                    if (t != null) AsyncImage(model = remember(t.schluessel) { FotoBilder.anfrage(c, t.foto, FotoBilder.RASTER) }, imageLoader = FotoBilder.lader(c),
                                        contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                }
                                Text(ort, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                            }
                        }
                    }
                }
            }
            item { AbschnittTitel("Arten") }
            item {
                FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("Karte", symbol = Symbole.Karte) { oeffnen(FotoSeite.Karte) }
                    Chip("Favoriten", symbol = Symbole.Herz) { oeffnen(FotoSeite.Liste("fav", "Favoriten")) }
                    Chip("Videos", symbol = Symbole.Film) { oeffnen(FotoSeite.Liste("typ:video", "Videos")) }
                    Chip("Selfies", symbol = Symbole.Selfie) { oeffnen(FotoSeite.Liste("typ:selfie", "Selfies")) }
                    Chip("Screenshots", symbol = Symbole.Screenshot) { oeffnen(FotoSeite.Liste("typ:screenshot", "Screenshots")) }
                    Chip("Panoramen", symbol = Symbole.Panorama) { oeffnen(FotoSeite.Liste("typ:panorama", "Panoramen")) }
                }
            }
            if (jahre.isNotEmpty()) {
                item { AbschnittTitel("Jahre") }
                item {
                    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        jahre.forEach { (j, l) -> Chip("$j · ${l.size}") { text = "$j" } }
                    }
                }
            }
            if (kameras.isNotEmpty()) {
                item { AbschnittTitel("Kameras") }
                item {
                    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        kameras.forEach { (k, n) -> Chip("$k · $n", symbol = Symbole.Kamera) { text = k } }
                    }
                }
            }
        }
    }
}

// ── Einstellungen ──
@Composable
fun FotoEinstellungen(zurueck: () -> Unit) {
    val c = LocalContext.current
    var waehlen by remember { mutableStateOf(false) }
    var zielWahl by remember { mutableStateOf<Pair<String, (Ablage) -> Unit>?>(null) }
    var ortsnamen by remember { mutableStateOf(Videos.einstellung("orte", true)) }
    var photon by remember { mutableStateOf(Videos.einstellung("orte-photon", false)) }
    var mobil by remember { mutableStateOf(Fotos.einstellung("originalMobil", false)) }
    var vorbereiten by remember { mutableStateOf(Fotos.einstellung("vorbereiten", false)) }
    var cache by remember { mutableStateOf(Fotos.cacheMb()) }
    LaunchedEffect(Unit) { Fotos.laden(c); Videos.laden(c) }
    if (waehlen) {
        OrdnerWaehler("Fotoordner wählen", null, { waehlen = false }, verb = "nehmen") { a ->
            waehlen = false
            Fotos.ordnerHinzufuegen(FotoOrdner(a.repo, a.repoName, a.pfad))
            FotoEinlesen.starten(c)
        }
        return
    }
    zielWahl?.let { (titel, weiter) ->
        // Vorschlag: die Standard-Cloud (z. B. für den Kamera-Upload)
        val vorschlag = Standardordner.von("fotos") ?: Clouds.standardAblage()
        OrdnerWaehler(titel, vorschlag, { zielWahl = null }) { a -> zielWahl = null; weiter(a) }
        return
    }
    Column(Modifier.fillMaxSize()) {
        Kopfzeile("Fotos einstellen", null, zurueck)
        LazyColumn(contentPadding = PaddingValues(bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Ausgeblendete Fotos: einzeln oder alle wieder einblenden
            val aus = Fotos.ausgeblendete()
            if (aus.isNotEmpty()) item(key = "ausgeblendet") {
                var alle by remember { mutableStateOf(false) }
                Karte {
                    Text("Ausgeblendete Fotos", style = Schrift.abschnitt, color = Farbe.text)
                    Text("${aus.size} ${if (aus.size == 1) "Datei liegt" else "Dateien liegen"} weiter im Ordner, erscheinen aber nicht in Fotos, Erinnerungen und Impressions.",
                        style = Schrift.klein, color = Farbe.leise)
                    (if (alle) aus else aus.take(5)).forEach { f ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (f.video) Symbole.Film else Symbole.Foto, null, tint = Farbe.leise, modifier = Modifier.size(22.dp))
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(f.name, style = Schrift.zeile, color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(f.ordnerPfad, style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Knopf("Einblenden", art = KnopfArt.TEXT) { Fotos.ausblenden(listOf(f), false) }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (aus.size > 5 && !alle) Knopf("Alle ${aus.size} zeigen", art = KnopfArt.TEXT) { alle = true }
                        Knopf("Alle einblenden", art = KnopfArt.NORMAL) { Fotos.ausblenden(aus, false) }
                    }
                }
            }
            item {
                Karte {
                    Text("Fotoordner", style = Schrift.abschnitt, color = Farbe.text)
                    Text("Alle Fotos und Videos darin – auch in Unterordnern – erscheinen in der Zeitachse.", style = Schrift.klein, color = Farbe.leise)
                    Fotos.ordner.forEach { o ->
                        val k = Fotos.kataloge[o.schluessel]
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Symbole.Ordner, null, tint = Farbe.akzent, modifier = Modifier.size(24.dp))
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(o.name, style = Schrift.zeile, color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(listOfNotNull(ortText(o.repoName, o.pfad), k?.let { "${it.fotos.size} Dateien" }, if (k?.schreibbar == false) "nur lesen" else null).joinToString(" · "),
                                    style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            RundKnopf(Symbole.Schliessen, "Ordner entfernen", farbe = Farbe.leise) { Fotos.ordnerEntfernen(o) }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Knopf("Ordner hinzufügen", symbol = Symbole.Plus) { waehlen = true }
                        if (Fotos.ordner.isNotEmpty()) Knopf("Neu einlesen", art = KnopfArt.TEXT, aktiv = !FotoEinlesen.laeuft) { FotoEinlesen.starten(c, voll = true) }
                    }
                }
            }
            item {
                Karte {
                    Text("Ortsnamen", style = Schrift.abschnitt, color = Farbe.text)
                    Schalter("Ortsnamen aus GPS-Daten", ortsnamen, unter = "Aus der Ortsliste in der App – es geht nichts ins Netz") {
                        ortsnamen = it; Videos.einstellungSetzen("orte", it); if (it) { FotoEinlesen.orteNeu(c) }
                    }
                    if (ortsnamen) Schalter("Genauer mit Photon", photon, unter = "Fragt photon.komoot.io (OpenStreetMap) mit auf etwa 100 m gerundeten Koordinaten – kennt auch Ortsteile, Strände, Parks") {
                        photon = it; Videos.einstellungSetzen("orte-photon", it); FotoEinlesen.orteNeu(c); VideoEinlesen.orteNeu(c)
                    }
                    Text("Gilt auch für die Erinnerungen unter Videos.", style = Schrift.klein, color = Farbe.leise)
                }
            }
            item { KameraKarte { titel, weiter -> zielWahl = titel to weiter } }
            item { ScreenshotKarte { titel, weiter -> zielWahl = titel to weiter } }
            item {
                var an by remember { mutableStateOf(Personen.an(c)) }
                var mobilFrage by remember { mutableStateOf<Int?>(null) }
                Karte {
                    Text("Personen", style = Schrift.abschnitt, color = Farbe.text)
                    Schalter("Personen erkennen", an, unter = "Findet Gesichter und bündelt sie zu Personen – komplett auf dem Handy; Cloud-Fotos beim Laden im WLAN. Die Gesichtsdaten liegen nur in deiner Cloud (.sortaurus).") {
                        an = it; c.getSharedPreferences("fotos", android.content.Context.MODE_PRIVATE).edit().putBoolean("personen", it).apply(); Personen.planen(c)
                    }
                    if (an) {
                        val n = Personen.kataloge.values.sumOf { it.fotos.size }
                        Text(Personen.stand.value ?: "$n von ${Fotos.alle.count { !it.foto.video }} Fotos durchsucht · ${Personen.gruppen().size} Personen", style = Schrift.klein, color = Farbe.leise)
                        var handy by remember { mutableStateOf(Personen.handyImmer(c)) }
                        var mobil by remember { mutableStateOf(Personen.mobil(c)) }
                        if (Fotos.ordner.any { istHandyAblage(it.repo) })
                            Schalter("Fotos vom Handy jederzeit", handy, unter = "Ohne WLAN und Ladekabel – es wird nichts heruntergeladen") { handy = it; Personen.handyImmerSetzen(c, it) }
                        Schalter("Auch über mobile Daten", mobil, unter = "Cloud-Fotos: je Foto etwa 0,3 MB") { mobil = it; Personen.mobilSetzen(c, it) }
                        Knopf("Jetzt durchsuchen", art = KnopfArt.NORMAL) {
                            val offen = Personen.offenCloud()
                            if (!mobil && offen > 0 && FotoBilder.mobilnetz(c)) mobilFrage = offen
                            else { Personen.planen(c, sofort = true); Meldungen.zeigen(if (mobil) "Läuft im Hintergrund" else "Läuft im Hintergrund – Cloud-Fotos im WLAN") }
                        }
                    }
                    mobilFrage?.let { offen ->
                        Fenster({ mobilFrage = null }, "Über mobile Daten?", Symbole.Person,
                            "Gerade kein WLAN. $offen Cloud-Fotos sind noch offen – etwa ${groesseText(offen * 300_000L)}. Fotos vom Handy gehen ohne Daten.") {
                            FensterKnoepfe {
                                Knopf("Auf WLAN warten", art = KnopfArt.TEXT) { mobilFrage = null; Personen.planen(c, sofort = true) }
                                Knopf("Nur jetzt", art = KnopfArt.NORMAL) { mobilFrage = null; Personen.planen(c, sofort = true, mobilJetzt = true) }
                                Knopf("Immer", art = KnopfArt.HAUPT) { mobilFrage = null; mobil = true; Personen.mobilSetzen(c, true); Personen.planen(c, sofort = true) }
                            }
                        }
                    }
                }
            }
            item {
                val scope = rememberCoroutineScope()
                var stand by remember { mutableStateOf<String?>(null) }
                Karte {
                    Text("Google Fotos übernehmen", style = Schrift.abschnitt, color = Farbe.text)
                    Text("Liegt ein Google-Takeout-Export in deiner Cloud, übernimmt Sortaurus daraus Datum, Ort, Beschreibung, Favoriten und Alben. Die Dateien bleiben unverändert.",
                        style = Schrift.klein, color = Farbe.leise)
                    stand?.let { Text(it, style = Schrift.klein, color = if (it.startsWith("Fehler")) Farbe.rot else Farbe.text) }
                    Knopf("Takeout-Ordner wählen", symbol = Symbole.OrdnerOffen, aktiv = stand == null || stand!!.contains("gelesen") || stand!!.startsWith("Fehler")) {
                        zielWahl = "Takeout-Ordner wählen" to { a: Ablage ->
                            scope.launch {
                                runCatching {
                                    // Der Ordner muss zur Zeitachse gehören – sonst als Fotoordner hinzufügen und erst einlesen
                                    if (Fotos.ordnerVon(a.repo, a.pfad.trimEnd('/') + "/x") == null) {
                                        Fotos.ordnerHinzufuegen(FotoOrdner(a.repo, a.repoName, a.pfad))
                                        stand = "Lese die Fotos ein …"
                                        FotoEinlesen.direkt(c)      // hier auf das Ergebnis warten (Takeout braucht den Katalog)
                                        while (FotoEinlesen.laeuft || Fotos.einlesen.value != null) kotlinx.coroutines.delay(500)
                                    }
                                    val erg = FotoTakeout.uebernehmen(c, a.repo, a.pfad) { s -> stand = s }
                                    stand = "Fertig – $erg"
                                }.onFailure { stand = "Fehler: ${it.message}" }
                            }
                        }
                    }
                }
            }
            item {
                Karte {
                    var art by remember { mutableStateOf(Fotos.speichernArt()) }
                    Text("Nach dem Bearbeiten", style = Schrift.abschnitt, color = Farbe.text)
                    listOf("fragen" to ("Jedes Mal fragen" to "Beim Speichern wählen: ersetzen oder Kopie"),
                        "ersetzen" to ("Foto ersetzen" to "Das Original bleibt versteckt aufgehoben und lässt sich im Vollbild unter ⋮ zurückholen"),
                        "kopie" to ("Als Kopie speichern" to "Neues Foto „…-bearbeitet.jpg“ neben dem Original")).forEach { (k, t) ->
                        Row(Modifier.fillMaxWidth().antippen(form = RoundedCornerShape(16.dp), federn = false) { art = k; Fotos.speichernArtSetzen(k) }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (art == k) Symbole.OfflineVoll else Symbole.Kreis, null, tint = if (art == k) Farbe.akzent else Farbe.leise, modifier = Modifier.size(22.dp))
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(t.first, style = Schrift.zeile, color = Farbe.text)
                                Text(t.second, style = Schrift.klein, color = Farbe.leise)
                            }
                        }
                    }
                }
            }
            item {
                Karte {
                    Text("Laden", style = Schrift.abschnitt, color = Farbe.text)
                    Schalter("Originale im Mobilnetz laden", mobil, unter = "Sonst zeigt das Vollbild unterwegs eine 1024-Pixel-Vorschau – spart Datenvolumen") {
                        mobil = it; Fotos.einstellungSetzen("originalMobil", it)
                    }
                    Schalter("Vorschaubilder vorbereiten", vorbereiten, unter = "Beim Laden im WLAN holt das Handy alle Vorschaubilder im Voraus – Seafile erzeugt sie dabei nach und nach") {
                        vorbereiten = it; Fotos.einstellungSetzen("vorbereiten", it); FotoVorbereiten.planen(c, it)
                    }
                    Text("Speicher für Vorschaubilder", style = Schrift.zeile, color = Farbe.text, modifier = Modifier.padding(top = 4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(512L, 1024L, 2048L, 4096L).forEach { mb ->
                            Chip(if (mb < 1024) "$mb MB" else "${mb / 1024} GB", gewaehlt = cache == mb) { cache = mb; Fotos.cacheMbSetzen(mb) }
                        }
                    }
                    Text("Gilt nach dem nächsten Start. Etwa 25 KB je Foto – 1 GB reicht für rund 40.000.", style = Schrift.klein, color = Farbe.leise)
                }
            }
        }
    }
}

// ── Papierkorb: gelöschte Fotos und Videos aus den Fotoordnern (Seafile-Papierkorb der Bibliothek) ──
@Composable
fun FotoPapierkorb(zurueck: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var liste by remember { mutableStateOf<List<Geloescht>?>(null) }
    var fehler by remember { mutableStateOf<String?>(null) }
    var neu by remember { mutableIntStateOf(0) }
    LaunchedEffect(neu) {
        fehler = null
        runCatching {
            Fotos.ordner.map { it.repo }.distinct().flatMap { repo -> Api.papierkorb(repo) }
                .filter { g -> !g.istOrdner && FotoArten.passt(g.name) && Fotos.ordner.any { it.enthaelt(g.repo, g.pfad) } }
                .sortedByDescending { it.zeit }
        }.onSuccess { liste = it }.onFailure { fehler = it.message ?: "Fehler" }
    }
    fun holen(l: List<Geloescht>) {
        scope.launch {
            var ok = 0
            l.groupBy { it.repo to it.commit }.forEach { (rc, g) -> runCatching { Api.wiederherstellen(rc.first, rc.second, g.map { it.pfad }) }.onSuccess { ok += g.size } }
            Meldungen.zeigen(if (ok == l.size) "$ok wiederhergestellt" else "$ok von ${l.size} wiederhergestellt")
            neu++
            FotoEinlesen.starten(c)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Kopfzeile("Papierkorb", liste?.let { "${it.size} gelöscht" }, zurueck) {
            if (!liste.isNullOrEmpty()) Knopf("Alle zurück", art = KnopfArt.TEXT) { holen(liste!!) }
        }
        when {
            fehler != null -> FehlerAnzeige(fehler!!)
            liste == null -> LadeZeilen(5)
            liste!!.isEmpty() -> Leer(Symbole.Loeschen, "Papierkorb ist leer", "Gelöschte Fotos bleiben hier, solange die Bibliothek ihren Verlauf aufhebt.")
            else -> LazyColumn(contentPadding = PaddingValues(bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                val l = liste!!
                items(l.size) { i ->
                    val g = l[i]
                    Zeile(g.name, listOf(g.zeit.take(10).split('-').reversed().joinToString("."), groesseText(g.groesse), g.ordner).joinToString(" · "), gruppenForm(i, l.size), {}) {
                        TypKachel(if (FotoArten.VIDEO.contains(g.name.substringAfterLast('.').lowercase())) Art.VIDEO else Art.BILD)
                    }
                    Row(Modifier.fillMaxWidth().padding(end = 24.dp), horizontalArrangement = Arrangement.End) {
                        Knopf("Wiederherstellen", art = KnopfArt.TEXT, symbol = Symbole.Wiederherstellen) { holen(listOf(g)) }
                    }
                }
            }
        }
    }
}

// ── Personen: runde Gesichter mit Namen ──
@Composable
fun FotoPersonenSeite(oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val c = LocalContext.current
    LaunchedEffect(Unit) { Personen.laden(c) }
    val gruppen = remember(Fotos.alle, Personen.kataloge.toMap(), Fotos.daten.toMap()) { Personen.gruppen() }
    Column(Modifier.fillMaxSize()) {
        Kopfzeile("Personen", if (gruppen.isEmpty()) null else "${gruppen.size}", zurueck)
        if (gruppen.isEmpty()) {
            Leer(Symbole.Person, "Noch keine Personen", Personen.stand.value ?: "Die Fotos werden beim Laden im WLAN nach Gesichtern durchsucht. Personen erscheinen, sobald jemand auf mindestens zwei Fotos ist.")
            return@Column
        }
        BoxWithConstraints {
            val spalten = (maxWidth / 100.dp).toInt().coerceAtLeast(3)
            LazyVerticalGrid(GridCells.Fixed(spalten), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 96.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                items(gruppen.size, key = { gruppen[it].person.id }) { i ->
                    val g = gruppen[i]
                    Column(Modifier.antippen(form = RectangleShape) { oeffnen(FotoSeite.Liste("person:${g.person.id}", g.person.name.ifEmpty { "Unbenannt" })) },
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        PersonBild(g, Modifier.fillMaxWidth().aspectRatio(1f))
                        Text(g.person.name.ifEmpty { "Namen geben" }, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold),
                            color = if (g.person.name.isEmpty()) Farbe.akzent else Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                        Text("${g.fotos.size}", style = Schrift.mini, color = Farbe.leise)
                    }
                }
            }
        }
    }
}

@Composable
fun PersonBild(g: Personen.Gruppe, modifier: Modifier) {
    val c = LocalContext.current
    Box(modifier.clip(CircleShape).background(Farbe.flaeche2), contentAlignment = Alignment.Center) {
        val t = g.titel
        if (t == null) Icon(Symbole.Person, null, tint = Farbe.leise, modifier = Modifier.size(36.dp))
        else {
            val (e, box) = t
            val trafo = remember(box) { GesichtAusschnitt(box) }
            AsyncImage(model = remember(e.schluessel, box) {
                FotoBilder.anfrage(c, e.foto, FotoBilder.GROSS).newBuilder().transformations(trafo)
                    .memoryCacheKey(FotoBilder.schluessel(e.foto, FotoBilder.GROSS) + ":" + trafo.cacheKey).build()
            }, imageLoader = FotoBilder.lader(c), contentDescription = g.person.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

// ── Gesichter ordnen: alle Gesichter einer Person als Ausschnitte; fremde markieren → andere/neue Person oder ignorieren ──
@Composable
fun GesichterOrdnen(personId: String, zurueck: () -> Unit) {
    val c = LocalContext.current
    val p = Personen.personAngaben(Personen.ziel(personId))
    val gesichter = remember(personId, Personen.kataloge.toMap(), Fotos.daten.toMap(), Fotos.alle) { Personen.gesichterVon(personId) }
    var gewaehlt by remember { mutableStateOf(setOf<String>()) }
    var wohin by remember { mutableStateOf(false) }
    var neuName by remember { mutableStateOf<String?>(null) }
    BackHandler(gewaehlt.isNotEmpty()) { gewaehlt = emptySet() }
    fun anwenden(ziel: String) {
        val l = gesichter.filter { it.schluessel in gewaehlt }
        Personen.umsortieren(l, ziel)
        Meldungen.zeigen(if (ziel == "-") "${l.size} ignoriert" else "${l.size} ${if (l.size == 1) "Gesicht" else "Gesichter"} umsortiert")
        gewaehlt = emptySet(); wohin = false
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Kopfzeile(if (gewaehlt.isEmpty()) "Gesichter ordnen" else "${gewaehlt.size} gewählt",
                if (gewaehlt.isEmpty()) "${p.name.ifEmpty { "Unbenannte Person" }} · ${gesichter.size} Gesichter · fremde antippen" else p.name.ifEmpty { "Unbenannte Person" },
                { if (gewaehlt.isNotEmpty()) gewaehlt = emptySet() else zurueck() }) {
                if (gewaehlt.isEmpty() && gesichter.isNotEmpty()) RundKnopf(Symbole.AlleWaehlen, "Alle wählen") { gewaehlt = gesichter.map { it.schluessel }.toSet() }
            }
            if (gesichter.isEmpty()) Leer(Symbole.Person, "Keine Gesichter", "Dieser Person ist gerade kein Gesicht zugeordnet.")
            else LazyVerticalGrid(GridCells.Adaptive(96.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 120.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(gesichter, key = { it.schluessel }) { x ->
                    val an = x.schluessel in gewaehlt
                    Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(22.dp)).background(Farbe.flaeche2)
                        .antippen(form = RoundedCornerShape(22.dp)) { gewaehlt = if (an) gewaehlt - x.schluessel else gewaehlt + x.schluessel }) {
                        val trafo = remember(x.schluessel) { GesichtAusschnitt(x.g.box) }
                        AsyncImage(model = remember(x.schluessel) {
                            FotoBilder.anfrage(c, x.e.foto, FotoBilder.GROSS).newBuilder().transformations(trafo)
                                .memoryCacheKey(FotoBilder.schluessel(x.e.foto, FotoBilder.GROSS) + ":" + trafo.cacheKey).build()
                        }, imageLoader = FotoBilder.lader(c), contentDescription = null, contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().graphicsLayer { val s = if (an) 0.86f else 1f; scaleX = s; scaleY = s; clip = true; shape = RoundedCornerShape(18.dp) })
                        if (an) Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(26.dp).clip(CircleShape).background(Farbe.akzent), contentAlignment = Alignment.Center) {
                            Icon(Symbole.Haken, null, tint = Farbe.aufAkzent, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
        if (gewaehlt.isNotEmpty()) SchwebeKnopf("Ist jemand anderes", Symbole.Person, Modifier.align(Alignment.BottomEnd)) { wohin = true }
    }
    if (wohin) Blatt({ wohin = false }) {
        BlattKopf("Wer ist das?", "${gewaehlt.size} ${if (gewaehlt.size == 1) "Gesicht" else "Gesichter"} – nicht ${p.name.ifEmpty { "diese Person" }}") { TypKachel(Art.BILD) }
        BlattPunkt(Symbole.Plus, "Neue Person", unter = "Mit Namen anlegen") { wohin = false; neuName = "" }
        BlattPunkt(Symbole.Ausblenden, "Kein Gesicht / ignorieren", unter = "Erscheint bei keiner Person mehr") { anwenden("-") }
        Personen.gruppen().filter { it.person.id != p.id }.take(60).forEach { g ->
            BlattPunkt(Symbole.Person, g.person.name.ifEmpty { "Unbenannt" }, unter = "${g.fotos.size} Fotos") { anwenden(g.person.id) }
        }
    }
    neuName?.let { start ->
        var name by remember { mutableStateOf(start) }
        Fenster({ neuName = null }, "Neue Person", Symbole.Person) {
            Feld(name, { name = it }, "Name (kann leer bleiben)", autofokus = true)
            FensterKnoepfe {
                Knopf("Abbrechen", art = KnopfArt.TEXT) { neuName = null }
                Knopf("Anlegen", art = KnopfArt.HAUPT) {
                    val id = java.util.UUID.randomUUID().toString().take(10)
                    if (name.isNotBlank()) Personen.aendern(id) { it.copy(name = name.trim()) }
                    neuName = null; anwenden(id)
                }
            }
        }
    }
}
