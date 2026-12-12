package de.herdenzentrale.cloud

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import kotlinx.coroutines.delay

private val WEISS = Color.White
private val WEISS_LEISE = Color.White.copy(alpha = 0.7f)

// ── Mini-Player über der unteren Leiste ──
@Composable
fun MiniSpieler() {
    val item = Spieler.aktuell.value ?: return
    val s = Spieler.stueck
    val k = Musik.katalog.value
    val kennung = s?.let { k?.coverVon(it) }
    val albumName = item.mediaMetadata.albumTitle?.toString() ?: item.mediaMetadata.title?.toString() ?: ""
    val farbe = coverFarbe(kennung, albumName)
    LaunchedEffect(Unit) { while (true) { Spieler.ticken(); delay(1000) } }
    var wisch by remember { mutableFloatStateOf(0f) }
    var runter by remember { mutableFloatStateOf(0f) }
    // Seitlich wischen: nächster/voriger Titel · nach unten wischen: Player schließen
    Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
        .graphicsLayer { translationX = wisch * 0.4f; translationY = runter * 0.6f; alpha = 1f - (runter / 260f).coerceIn(0f, 0.6f) }
        .pointerInput(Unit) {
            detectHorizontalDragGestures(onDragEnd = {
                if (wisch < -160) Spieler.weiter() else if (wisch > 160) Spieler.zurueck()
                wisch = 0f
            }, onDragCancel = { wisch = 0f }) { _, d -> wisch += d }
        }
        .pointerInput(Unit) {
            detectVerticalDragGestures(onDragEnd = { if (runter > 120) Spieler.schliessen(); runter = 0f },
                onDragCancel = { runter = 0f }) { _, d -> runter = (runter + d).coerceAtLeast(0f) }
        }
        .antippen(form = RoundedCornerShape(14.dp), federn = false) { Spieler.offen.value = true }
        .background(farbe.dunkler(0.35f))) {
        Row(Modifier.fillMaxWidth().height(62.dp).padding(start = 7.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Cover(kennung, albumName, Modifier.size(46.dp), 8.dp)
            Column(Modifier.weight(1f)) {
                Text(item.mediaMetadata.title?.toString() ?: "", style = Schrift.zeile.copy(fontSize = 14.sp), color = WEISS, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(item.mediaMetadata.artist?.toString() ?: "", style = Schrift.klein, color = WEISS_LEISE, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (Spieler.laedt.value && !Spieler.spielt.value) Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { Kreisel(22.dp, WEISS) }
            else RundKnopf(if (Spieler.spielt.value) Symbole.Pause else Symbole.Abspielen, if (Spieler.spielt.value) "Pause" else "Abspielen", farbe = WEISS, symbolGroesse = 28.dp) { Spieler.umschalten() }
            RundKnopf(Symbole.Weiter, "Nächster Titel", farbe = WEISS) { Spieler.weiter() }
            // Angehalten: schließen per Knopf (läuft die Musik, schließt nur Wischen nach unten – kein versehentliches Stoppen)
            if (!Spieler.spielt.value && !Spieler.laedt.value) RundKnopf(Symbole.Schliessen, "Player schließen", farbe = WEISS_LEISE, groesse = 40.dp, symbolGroesse = 22.dp) { Spieler.schliessen() }
        }
        val d = Spieler.dauer.longValue
        if (d > 0) Box(Modifier.align(Alignment.BottomStart).padding(horizontal = 10.dp).fillMaxWidth((Spieler.position.longValue.toFloat() / d).coerceIn(0f, 1f))
            .height(2.dp).clip(CircleShape).background(WEISS))
    }
}

// ── Vollbild-Player ──
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun VollSpieler(oeffnen: (Seite) -> Unit) {
    val item = Spieler.aktuell.value
    if (item == null) { LaunchedEffect(Unit) { Spieler.offen.value = false }; return }
    val s = Spieler.stueck
    val k = Musik.katalog.value
    val kennung = s?.let { k?.coverVon(it) }
    val titel = item.mediaMetadata.title?.toString() ?: ""
    val kuenstler = item.mediaMetadata.artist?.toString() ?: ""
    val albumName = item.mediaMetadata.albumTitle?.toString() ?: titel
    val farbe = coverFarbe(kennung, albumName)
    val hoerbuch = s?.hoerbuch == true
    var songtext by remember { mutableStateOf(false) }
    var blatt by remember { mutableStateOf<String?>(null) }
    var zug by remember { mutableFloatStateOf(0f) }
    val schliessen = { Spieler.offen.value = false }
    val hinUndZu: (Seite) -> Unit = { Spieler.offen.value = false; oeffnen(it) }
    LaunchedEffect(Unit) { while (true) { Spieler.ticken(); delay(400) } }
    BackHandler { if (songtext) songtext = false else schliessen() }

    // Nach unten wischen schließt
    val zuWischen = Modifier.pointerInput(Unit) {
        detectVerticalDragGestures(onDragEnd = { if (zug > 220) schliessen(); zug = 0f }, onDragCancel = { zug = 0f }) { _, d -> zug = (zug + d).coerceAtLeast(0f) }
    }
    Column(Modifier.fillMaxSize().graphicsLayer { translationY = zug }
        .background(Brush.verticalGradient(listOf(farbe.dunkler(0.1f), farbe.dunkler(0.55f), Color(0xFF0B0B10))))
        .statusBarsPadding().navigationBarsPadding().padding(horizontal = 22.dp)) {
        Row(zuWischen.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            RundKnopf(Symbole.Runter, "Schließen", farbe = WEISS, symbolGroesse = 30.dp, onClick = schliessen)
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (hoerbuch) "Hörbuch" else "Wiedergabe", style = Schrift.mini, color = WEISS_LEISE)
                Text(Spieler.herkunft.value.substringAfter(" · ", albumName).ifEmpty { albumName }, style = Schrift.klein.copy(fontWeight = FontWeight.Bold),
                    color = WEISS, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            RundKnopf(Symbole.Mehr, "Mehr", farbe = WEISS) { blatt = "menue" }
        }

        Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 18.dp), contentAlignment = Alignment.Center) {
            if (songtext) SongtextAnsicht(s, Modifier.fillMaxSize())
            else {
                var wisch by remember { mutableFloatStateOf(0f) }
                Box(zuWischen.fillMaxWidth().aspectRatio(1f, matchHeightConstraintsFirst = true)
                    .graphicsLayer { translationX = wisch * 0.5f; rotationZ = wisch / 60f }
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures(onDragEnd = {
                            if (wisch < -200) Spieler.weiter() else if (wisch > 200) Spieler.zurueck()
                            wisch = 0f
                        }, onDragCancel = { wisch = 0f }) { _, d -> wisch += d }
                    }
                    .shadow(28.dp, RoundedCornerShape(22.dp))) {
                    Cover(kennung, albumName, Modifier.fillMaxSize(), 22.dp, symbol = if (hoerbuch) Symbole.Hoerbuch else Symbole.MusikVoll)
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(titel, style = Schrift.anzeige.copy(fontSize = 22.sp, lineHeight = 28.sp), color = WEISS, maxLines = 1, modifier = Modifier.basicMarquee())
                Text(kuenstler, style = Schrift.zeile.copy(fontWeight = FontWeight.Medium), color = WEISS_LEISE, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = if (s != null && !hoerbuch) Modifier.antippen(form = CircleShape, federn = false) { hinUndZu(MusikSeite.KuenstlerS(s.kuenstlerName)) } else Modifier)
            }
            if (s != null) {
                val fav = MusikNutzer.istFavorit("t:" + s.pfad)
                RundKnopf(if (fav) Symbole.HerzVoll else Symbole.Herz, if (fav) "Aus Lieblingssongs" else "Zu Lieblingssongs",
                    farbe = if (fav) Color(0xFFFF6B9A) else WEISS, symbolGroesse = 28.dp) { MusikNutzer.favoritUmschalten("t:" + s.pfad) }
            }
        }

        // Zeitleiste
        var ziehen by remember { mutableStateOf<Float?>(null) }
        val d = Spieler.dauer.longValue.coerceAtLeast(1)
        Slider(value = ziehen ?: (Spieler.position.longValue.toFloat() / d).coerceIn(0f, 1f), onValueChange = { ziehen = it },
            onValueChangeFinished = { ziehen?.let { Spieler.suchen((it * d).toLong()) }; ziehen = null },
            colors = SliderDefaults.colors(thumbColor = WEISS, activeTrackColor = WEISS, inactiveTrackColor = WEISS.copy(alpha = 0.25f)),
            modifier = Modifier.padding(top = 10.dp))
        Row(Modifier.fillMaxWidth()) {
            Text(zeitText(((ziehen ?: -1f).takeIf { it >= 0 }?.let { (it * d).toLong() }) ?: Spieler.position.longValue), style = Schrift.mini, color = WEISS_LEISE)
            Spacer(Modifier.weight(1f))
            Text(if (Spieler.dauer.longValue > 0) "-" + zeitText(Spieler.dauer.longValue - Spieler.position.longValue) else "", style = Schrift.mini, color = WEISS_LEISE)
        }

        // Steuerung
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            if (hoerbuch) RundKnopf(Symbole.Zurueck10, "10 s zurück", farbe = WEISS, groesse = 52.dp, symbolGroesse = 30.dp) { Spieler.spulen(-10_000) }
            else RundKnopf(Symbole.Zufall, if (Spieler.zufall.value) "Zufall aus" else "Zufall an", farbe = if (Spieler.zufall.value) Color(0xFFB3AAFF) else WEISS,
                groesse = 52.dp, symbolGroesse = 26.dp) { Spieler.zufallUmschalten() }
            RundKnopf(Symbole.Vorher, "Vorheriger Titel", farbe = WEISS, groesse = 56.dp, symbolGroesse = 40.dp) { Spieler.zurueck() }
            Box(Modifier.size(76.dp).antippen(form = CircleShape) { Spieler.umschalten() }.background(WEISS), contentAlignment = Alignment.Center) {
                if (Spieler.laedt.value && !Spieler.spielt.value) Kreisel(32.dp, Color(0xFF14141B))
                else Icon(if (Spieler.spielt.value) Symbole.Pause else Symbole.Abspielen, if (Spieler.spielt.value) "Pause" else "Abspielen",
                    tint = Color(0xFF14141B), modifier = Modifier.size(42.dp))
            }
            RundKnopf(Symbole.Weiter, "Nächster Titel", farbe = WEISS, groesse = 56.dp, symbolGroesse = 40.dp) { Spieler.weiter() }
            if (hoerbuch) RundKnopf(Symbole.Vor30, "30 s vor", farbe = WEISS, groesse = 52.dp, symbolGroesse = 30.dp) { Spieler.spulen(30_000) }
            else {
                val w = Spieler.wiederholen.intValue
                RundKnopf(if (w == Player.REPEAT_MODE_ONE) Symbole.WiederholenEins else Symbole.WiederholenAlle,
                    when (w) { Player.REPEAT_MODE_OFF -> "Wiederholen: aus"; Player.REPEAT_MODE_ALL -> "Wiederholen: alle"; else -> "Wiederholen: dieser Titel" },
                    farbe = if (w != Player.REPEAT_MODE_OFF) Color(0xFFB3AAFF) else WEISS, groesse = 52.dp, symbolGroesse = 26.dp) { Spieler.wiederholenUmschalten() }
            }
        }

        // Werkzeuge
        Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Werkzeug(Symbole.Songtext, "Songtext", songtext) { songtext = !songtext }
            Werkzeug(Symbole.Timer, Schlaf.ende.value?.let { "${((it - System.currentTimeMillis()) / 60_000 + 1)} Min." } ?: if (Schlaf.amTitelEnde.value) "Titelende" else "Timer",
                Schlaf.ende.value != null || Schlaf.amTitelEnde.value) { blatt = "timer" }
            Werkzeug(Symbole.Tempo, tempoText(Spieler.tempo.floatValue), Spieler.tempo.floatValue != 1f) { blatt = "tempo" }
            Werkzeug(Symbole.Equalizer, "Klang", Klang.an.value) { blatt = "eq" }
            Werkzeug(Symbole.Warteschlange, "Nächste", false) { blatt = "schlange" }
        }
    }

    when (blatt) {
        "schlange" -> WarteschlangeBlatt { blatt = null }
        "eq" -> EqualizerBlatt { blatt = null }
        "timer" -> TimerBlatt { blatt = null }
        "tempo" -> TempoBlatt { blatt = null }
        "menue" -> if (s != null) TitelBlatt(s, hinUndZu, { blatt = null }) else LaunchedEffect(Unit) { blatt = null }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Werkzeug(symbol: ImageVector, text: String, an: Boolean, onClick: () -> Unit) {
    Column(Modifier.weight(1f).antippen(form = RoundedCornerShape(14.dp), onClick = onClick).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(symbol, text, tint = if (an) Color(0xFFB3AAFF) else WEISS_LEISE, modifier = Modifier.size(24.dp))
        Text(text, style = Schrift.mini.copy(fontSize = 11.sp), color = if (an) Color(0xFFB3AAFF) else WEISS_LEISE, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 3.dp))
    }
}

// ── Songtext: mitlaufend (LRC) oder zum Scrollen ──
private sealed class TextStand {
    object Laedt : TextStand()
    object Keiner : TextStand()
    class Da(val t: Songtexte.Text) : TextStand()
}

@Composable
fun SongtextAnsicht(s: Stueck?, modifier: Modifier) {
    val stand by produceState<TextStand>(TextStand.Laedt, s?.pfad) {
        value = TextStand.Laedt
        value = s?.let { st -> runCatching { Songtexte.laden(st) }.getOrNull()?.let { TextStand.Da(it) } } ?: TextStand.Keiner
    }
    when (val x = stand) {
        TextStand.Laedt -> Box(modifier, contentAlignment = Alignment.Center) { Kreisel(32.dp, WEISS) }
        TextStand.Keiner -> Box(modifier, contentAlignment = Alignment.Center) {
            Text(if (s == null) "Kein Songtext" else "Kein Songtext gefunden", style = Schrift.zeile, color = WEISS_LEISE, textAlign = TextAlign.Center)
        }
        is TextStand.Da -> {
            val t = x.t
            if (t.synchron) {
                val liste = rememberLazyListState()
                val pos = Spieler.position.longValue
                val aktiv = t.zeilen.indexOfLast { it.ms <= pos + 300 }
                LaunchedEffect(aktiv) { if (aktiv >= 0) liste.animateScrollToItem((aktiv - 2).coerceAtLeast(0)) }
                LazyColumn(modifier, state = liste, contentPadding = PaddingValues(vertical = 40.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    itemsIndexed(t.zeilen) { i, z ->
                        Text(z.text.ifEmpty { "♪" }, style = Schrift.anzeige.copy(fontSize = 23.sp, lineHeight = 30.sp),
                            color = if (i == aktiv) WEISS else WEISS.copy(alpha = if (i < aktiv) 0.45f else 0.3f),
                            modifier = Modifier.fillMaxWidth().antippen(form = RoundedCornerShape(8.dp), federn = false) { Spieler.suchen(z.ms) })
                    }
                    item { Text("Songtext: ${t.quelle}", style = Schrift.mini, color = WEISS_LEISE, modifier = Modifier.padding(top = 20.dp)) }
                }
            } else Column(modifier.verticalScroll(rememberScrollState())) {
                t.zeilen.forEach { z -> Text(z.text, style = Schrift.zeile.copy(fontSize = 19.sp, lineHeight = 28.sp), color = WEISS.copy(alpha = 0.9f)) }
                Text("Songtext: ${t.quelle}", style = Schrift.mini, color = WEISS_LEISE, modifier = Modifier.padding(top = 20.dp))
            }
        }
    }
}

// ── Warteschlange ──
@Composable
fun WarteschlangeBlatt(schliessen: () -> Unit) {
    val k = Musik.katalog.value
    val zustand = rememberLazyListState(initialFirstVisibleItemIndex = Spieler.index.intValue.coerceAtLeast(0))
    val zieh = remember(zustand) { ZiehZustand(zustand, { von, nach -> Spieler.verschieben(von, nach) }) { _, _ -> } }
    Blatt(schliessen, scrollen = false) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Warteschlange", style = Schrift.titel, color = Farbe.text)
                Text("${Spieler.warteschlange.size} Titel" + if (Spieler.zufall.value) " · Zufall an" else "", style = Schrift.klein, color = Farbe.leise)
            }
            Knopf("Leeren", art = KnopfArt.TEXT) { Spieler.leeren() }
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp), state = zustand) {
            itemsIndexed(Spieler.warteschlange.toList(), key = { i, _ -> i }) { i, m ->
                val aktiv = i == Spieler.index.intValue
                val s = Spieler.stueckVon(m.mediaId)
                Row(Modifier.fillMaxWidth().ziehZeile(zieh, i).background(if (zieh.gezogen == i) Farbe.flaeche2 else Color.Transparent)
                    .antippen(federn = false) { Spieler.springen(i) }.padding(start = 20.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Cover(s?.let { k?.coverVon(it) }, m.mediaMetadata.albumTitle?.toString() ?: "", Modifier.size(44.dp), 8.dp)
                        if (aktiv) Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) { SpieltZeichen(WEISS) }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(m.mediaMetadata.title?.toString() ?: "", style = Schrift.zeile.copy(fontWeight = FontWeight.Medium), color = if (aktiv) Farbe.akzent else Farbe.text,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(m.mediaMetadata.artist?.toString() ?: "", style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (!aktiv) RundKnopf(Symbole.Schliessen, "Entfernen", farbe = Farbe.leise, groesse = 40.dp, symbolGroesse = 20.dp) { Spieler.entfernen(i) }
                    Icon(Symbole.Ziehen, "Ziehen zum Verschieben", tint = Farbe.leise, modifier = Modifier.ziehGriff(zieh, i).size(44.dp).padding(10.dp))
                }
            }
        }
    }
}

// ── Equalizer ──
@Composable
fun EqualizerBlatt(schliessen: () -> Unit) {
    Blatt(schliessen) {
        Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Equalizer", style = Schrift.titel, color = Farbe.text)
                    Text("Gilt für alle Titel", style = Schrift.klein, color = Farbe.leise)
                }
                Switch(Klang.an.value, { Klang.an.value = it; Klang.anwenden() }, colors = SwitchDefaults.colors(
                    checkedThumbColor = Farbe.aufAkzent, checkedTrackColor = Farbe.akzent, uncheckedThumbColor = Farbe.leise, uncheckedTrackColor = Farbe.flaeche2))
            }
            if (!Klang.verfuegbar.value) Text("Der Equalizer steht bereit, sobald Musik läuft.", style = Schrift.klein, color = Farbe.leise)
            else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Chip("Eigene", gewaehlt = Klang.voreinstellung.intValue < 0) { Klang.voreinstellung.intValue = -1; Klang.an.value = true; Klang.anwenden() } }
                    itemsIndexed(Klang.voreinstellungen.toList()) { i, n ->
                        Chip(n, gewaehlt = Klang.voreinstellung.intValue == i) { Klang.voreinstellung.intValue = i; Klang.an.value = true; Klang.anwenden() }
                    }
                }
                val (min, max) = Klang.bereich.value
                Row(Modifier.fillMaxWidth().height(210.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    Klang.baender.forEachIndexed { b, wert ->
                        Column(Modifier.fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text((if (wert > 0) "+" else "") + "%.0f".format(wert / 100f), style = Schrift.mini, color = Farbe.leise)
                            SenkrechterRegler(wert, min, max, Modifier.weight(1f).padding(vertical = 6.dp), Klang.an.value) { Klang.an.value = true; Klang.bandSetzen(b, it) }
                            val f = Klang.frequenzen.getOrNull(b) ?: 0
                            Text(if (f >= 1000) "${f / 1000}k" else "$f", style = Schrift.mini, color = Farbe.leise)
                        }
                    }
                }
                Text("Werte in dB, Frequenzen in Hz", style = Schrift.mini.copy(fontWeight = FontWeight.Medium), color = Farbe.leise)
            }
            ReglerZeile("Bass", Klang.bassStaerke.intValue) { Klang.bassStaerke.intValue = it; Klang.an.value = true; Klang.anwenden() }
            ReglerZeile("Raumklang", Klang.raumStaerke.intValue) { Klang.raumStaerke.intValue = it; Klang.an.value = true; Klang.anwenden() }
            ReglerZeile("Lauter (leise Titel anheben)", Klang.lautGewinn.intValue) { Klang.lautGewinn.intValue = it; Klang.an.value = true; Klang.anwenden() }
        }
    }
}

@Composable
private fun ReglerZeile(titel: String, wert: Int, setzen: (Int) -> Unit) {
    Column {
        Row { Text(titel, style = Schrift.zeile.copy(fontWeight = FontWeight.Medium), color = Farbe.text, modifier = Modifier.weight(1f)); Text("${wert / 10} %", style = Schrift.klein, color = Farbe.leise) }
        Slider(wert / 1000f, { setzen((it * 1000).toInt()) }, colors = SliderDefaults.colors(thumbColor = Farbe.akzent, activeTrackColor = Farbe.akzent, inactiveTrackColor = Farbe.flaeche2))
    }
}

// Senkrechter Schieberegler für ein Equalizer-Band
@Composable
private fun SenkrechterRegler(wert: Int, min: Int, max: Int, modifier: Modifier, aktiv: Boolean, setzen: (Int) -> Unit) {
    val akzent = if (aktiv) Farbe.akzent else Farbe.leise
    val spur = Farbe.flaeche2
    fun ausY(y: Float, h: Float) = (max - (y / h).coerceIn(0f, 1f) * (max - min)).toInt()
    Box(modifier.width(36.dp)
        .pointerInput(min, max) { detectTapGestures { setzen(ausY(it.y, size.height.toFloat())) } }
        .pointerInput(min, max) { detectVerticalDragGestures { change, _ -> change.consume(); setzen(ausY(change.position.y, size.height.toFloat())) } }) {
        Canvas(Modifier.fillMaxSize()) {
            val mitte = size.width / 2
            val anteil = (wert - min).toFloat() / (max - min)
            val y = size.height * (1 - anteil)
            val null0 = size.height * (max.toFloat() / (max - min))
            drawRoundRect(spur, Offset(mitte - 3.dp.toPx(), 0f), Size(6.dp.toPx(), size.height), CornerRadius(3.dp.toPx()))
            drawRect(akzent, Offset(mitte - 3.dp.toPx(), minOf(y, null0)), Size(6.dp.toPx(), kotlin.math.abs(null0 - y)))
            drawCircle(akzent, 10.dp.toPx(), Offset(mitte, y))
        }
    }
}

// ── Schlaf-Timer ──
@Composable
fun TimerBlatt(schliessen: () -> Unit) {
    Blatt(schliessen) {
        Text("Schlaf-Timer", style = Schrift.titel, color = Farbe.text, modifier = Modifier.padding(start = 24.dp, bottom = 4.dp))
        val ende = Schlaf.ende.value
        if (ende != null || Schlaf.amTitelEnde.value) {
            Text(if (ende != null) "Hält in ${((ende - System.currentTimeMillis()) / 60_000) + 1} Minuten an" else "Hält am Ende dieses Titels an",
                style = Schrift.text, color = Farbe.akzent, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
            BlattPunkt(Symbole.Schliessen, "Timer ausschalten", Farbe.rot) { Schlaf.aus(); schliessen() }
        }
        listOf(5, 10, 15, 30, 45, 60, 90).forEach { m -> BlattPunkt(Symbole.Timer, "$m Minuten") { Schlaf.minuten(m); schliessen(); Meldungen.zeigen("Musik hält in $m Minuten an") } }
        BlattPunkt(Symbole.Timer, if (Spieler.stueck?.hoerbuch == true) "Am Ende des Kapitels" else "Am Ende des Titels") { Schlaf.titelEnde(); schliessen() }
    }
}

// ── Geschwindigkeit ──
@Composable
fun TempoBlatt(schliessen: () -> Unit) {
    Blatt(schliessen) {
        Text("Geschwindigkeit", style = Schrift.titel, color = Farbe.text, modifier = Modifier.padding(start = 24.dp, bottom = 4.dp))
        Text(if (Spieler.stueck?.hoerbuch == true) "Wird für Hörbücher gemerkt" else "Gilt für diese Wiedergabe", style = Schrift.klein, color = Farbe.leise,
            modifier = Modifier.padding(start = 24.dp, bottom = 12.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)) { _, f ->
                Chip(tempoText(f), gewaehlt = Spieler.tempo.floatValue == f) { Spieler.tempoSetzen(f); schliessen() }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

fun tempoText(f: Float) = String.format(java.util.Locale.US, "%.2f", f).trimEnd('0').trimEnd('.').replace('.', ',') + "×"
