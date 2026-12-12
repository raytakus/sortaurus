package de.herdenzentrale.cloud

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// ── Bearbeiten: Verbessern · Zuschneiden · Anpassen · Filter · Markieren ──
private enum class BearbWerkzeug(val titel: String) { VERBESSERN("Verbessern"), ZUSCHNEIDEN("Zuschneiden"), ANPASSEN("Anpassen"), FILTER("Filter"), MARKIEREN("Markieren") }

@Composable
fun FotoBearbeitenSeite(schluessel: String, zurueck: () -> Unit, startWerkzeug: Int = 0, startRezept: FotoRezept? = null) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val e = remember { Fotos.eintrag(schluessel) ?: LoseFotos.von(schluessel) }
    if (e == null) { LaunchedEffect(Unit) { zurueck() }; return }
    val renderer = remember { FotoRenderer() }
    DisposableEffect(Unit) { onDispose { renderer.close() } }
    DunkleLeisten()
    val frueher = remember { Fotos.bearbeitung(e.foto) }
    var rezept by remember { mutableStateOf(startRezept ?: frueher?.second?.rezept?.let { FotoRezept.aus(it) } ?: FotoRezept()) }
    val verlauf = remember { mutableStateListOf<FotoRezept>() }
    val zukunft = remember { mutableStateListOf<FotoRezept>() }
    fun aendern(neu: FotoRezept, merken: Boolean = true) {
        if (neu == rezept) return
        if (merken) { verlauf += rezept; if (verlauf.size > 60) verlauf.removeAt(0); zukunft.clear() }
        rezept = neu
    }
    var werkzeug by remember { mutableStateOf(BearbWerkzeug.entries[startWerkzeug.coerceIn(0, BearbWerkzeug.entries.size - 1)]) }
    var quelle by remember { mutableStateOf<Bitmap?>(null) }
    var vorschau by remember { mutableStateOf<ImageBitmap?>(null) }
    var original by remember { mutableStateOf<ImageBitmap?>(null) }
    var vergleichen by remember { mutableStateOf(false) }
    var fehler by remember { mutableStateOf<String?>(null) }
    var speichernFragen by remember { mutableStateOf(false) }
    var abbrechenFragen by remember { mutableStateOf(false) }
    var laeuft by remember { mutableStateOf<String?>(null) }
    var autoWerte by remember { mutableStateOf<Map<Regler, Float>?>(null) }
    val geaendert = rezept != (frueher?.second?.rezept?.let { FotoRezept.aus(it) } ?: FotoRezept())

    // Ausgangsbild: das Original (bei schon bearbeiteten Fotos das aufgehobene), für die Vorschau höchstens 2048 px
    LaunchedEffect(Unit) {
        runCatching {
            val datei = FotoSpeichern.originalDatei(c, e.foto, frueher)
            val b = FotoOriginale.dekodieren(datei, 2048) ?: error("Bild ließ sich nicht öffnen")
            renderer.quelleSetzen(b)
            quelle = b
            original = renderer.zeichnen(FotoRezept(), 1600, false).asImageBitmap()
        }.onFailure { fehler = it.message ?: "Fehler"; android.util.Log.w("CloudFotos", "Bearbeiten laden", it) }
    }
    // Vorschau: immer das neueste Rezept zeichnen (Zwischenstände werden übersprungen)
    LaunchedEffect(quelle) {
        if (quelle == null) return@LaunchedEffect
        snapshotFlow { bearbAnzeige(rezept, werkzeug) }.conflate().collect { r ->
            runCatching { vorschau = renderer.zeichnen(r, 1600).asImageBitmap() }.onFailure { fehler = it.message }
        }
    }
    BackHandler { if (geaendert) abbrechenFragen = true else zurueck() }

    Column(Modifier.fillMaxSize().background(Color(0xFF0B0B0F)).statusBarsPadding().navigationBarsPadding()) {
        // Kopf: Abbrechen · Rückgängig/Wiederholen · Speichern
        Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            RundKnopf(Symbole.Schliessen, "Abbrechen", farbe = Color.White) { if (geaendert) abbrechenFragen = true else zurueck() }
            Spacer(Modifier.weight(1f))
            RundKnopf(Symbole.Rueckgaengig, "Rückgängig", aktiv = verlauf.isNotEmpty(), farbe = Color.White) { zukunft += rezept; rezept = verlauf.removeAt(verlauf.lastIndex) }
            RundKnopf(Symbole.Wiederholen, "Wiederholen", aktiv = zukunft.isNotEmpty(), farbe = Color.White) { verlauf += rezept; rezept = zukunft.removeAt(zukunft.lastIndex) }
            Spacer(Modifier.width(8.dp))
            Knopf("Speichern", art = KnopfArt.HAUPT, aktiv = geaendert && laeuft == null && quelle != null) {
                when (val art = Fotos.speichernArt()) {
                    "ersetzen", "kopie" -> { laeuft = "Speichere …"; bearbSpeichern(c, e, rezept, renderer, art == "kopie", { laeuft = it }) { laeuft = null; if (it) zurueck() } }
                    else -> speichernFragen = true
                }
            }
        }
        // Bild
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            when {
                fehler != null -> Text(fehler!!, style = Schrift.text, color = Color(0xFFFF8A80), modifier = Modifier.padding(24.dp))
                vorschau == null -> Kreisel()
                else -> BearbVorschau(vorschau!!, if (vergleichen) original else null, rezept, werkzeug, quelle!!, { aendern(it) }, { vergleichen = it })
            }
            laeuft?.let {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) { Kreisel(); Text(it, style = Schrift.zeile, color = Color.White) }
                }
            }
        }
        // BearbWerkzeug-Bereich
        if (quelle != null) Column(Modifier.fillMaxWidth().background(Color(0xFF15151C)).padding(top = 10.dp, bottom = 6.dp)) {
            when (werkzeug) {
                BearbWerkzeug.VERBESSERN -> VerbessernTeil(rezept, autoWerte, { autoWerte = it }, quelle!!) { aendern(it) }
                BearbWerkzeug.ZUSCHNEIDEN -> ZuschneidenTeil(rezept, quelle!!) { r, merken -> aendern(r, merken) }
                BearbWerkzeug.ANPASSEN -> AnpassenTeil(rezept) { r, merken -> aendern(r, merken) }
                BearbWerkzeug.FILTER -> FilterTeil(rezept, renderer, quelle!!) { r, merken -> aendern(r, merken) }
                BearbWerkzeug.MARKIEREN -> MarkierenTeil(rezept) { aendern(it) }
            }
            // fünf Werkzeuge nebeneinander: Symbol und Name (lange Namen werden etwas kleiner)
            Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 8.dp)) {
                BearbWerkzeug.entries.forEach { w ->
                    val an = w == werkzeug
                    val farbe = if (an) Color.White else Color.White.copy(alpha = 0.55f)
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(if (an) Color.White.copy(alpha = 0.12f) else Color.Transparent)
                        .antippen(form = RoundedCornerShape(16.dp)) { werkzeug = w }.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(when (w) { BearbWerkzeug.VERBESSERN -> Symbole.Aufraeumen; BearbWerkzeug.ZUSCHNEIDEN -> Symbole.Zuschneiden; BearbWerkzeug.ANPASSEN -> Symbole.Anpassen
                            BearbWerkzeug.FILTER -> Symbole.Filter; BearbWerkzeug.MARKIEREN -> Symbole.Pinsel }, null, tint = farbe, modifier = Modifier.size(22.dp))
                        androidx.compose.foundation.text.BasicText(w.titel, style = Schrift.mini.copy(fontWeight = FontWeight.Bold, color = farbe), maxLines = 1, softWrap = false,
                            autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 12.sp, stepSize = 0.5.sp),
                            modifier = Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp))
                    }
                }
            }
        }
    }

    if (speichernFragen) Blatt({ speichernFragen = false }) {
        BlattKopf("Speichern", "Einstellbar unter Fotos → Einstellungen") { TypKachel(Art.BILD) }
        BlattPunkt(Symbole.Speichern, "Foto ersetzen", unter = "Überall bearbeitet zu sehen; das Original bleibt versteckt aufgehoben und lässt sich zurückholen") {
            speichernFragen = false; laeuft = "Speichere …"
            bearbSpeichern(c, e, rezept, renderer, false, { laeuft = it }) { laeuft = null; if (it) zurueck() }
        }
        BlattPunkt(Symbole.AlbumNeu, "Als Kopie speichern", unter = "Neues Foto neben dem Original („…-bearbeitet.jpg“)") {
            speichernFragen = false; laeuft = "Speichere …"
            bearbSpeichern(c, e, rezept, renderer, true, { laeuft = it }) { laeuft = null; if (it) zurueck() }
        }
    }
    if (abbrechenFragen) Fenster({ abbrechenFragen = false }, "Änderungen verwerfen?", Symbole.Bearbeiten) {
        FensterKnoepfe {
            Knopf("Weiter bearbeiten", art = KnopfArt.TEXT) { abbrechenFragen = false }
            Knopf("Verwerfen", art = KnopfArt.GEFAHR) { abbrechenFragen = false; zurueck() }
        }
    }
}

// Beim Zuschneiden das ganze (gedrehte) Bild zeigen, der Rahmen liegt darüber; beim Markieren ohne fertige Striche nichts verändern
private fun bearbAnzeige(r: FotoRezept, w: BearbWerkzeug) = if (w == BearbWerkzeug.ZUSCHNEIDEN) r.copy(ausschnitt = listOf(0f, 0f, 1f, 1f), striche = emptyList(), texte = emptyList()) else r

private fun bearbSpeichern(c: Context, e: FotoEintrag, r: FotoRezept, renderer: FotoRenderer, kopie: Boolean, stand: (String) -> Unit, fertig: (Boolean) -> Unit) {
    musikScope.launch {
        val ok = runCatching { FotoSpeichern.speichern(c, e, r, renderer, kopie) { withContext(Dispatchers.Main) { stand(it) } } }
            .onFailure { android.util.Log.w("CloudFotos", "Speichern", it); Meldungen.zeigen("Nicht gespeichert: ${it.message}") }.isSuccess
        withContext(Dispatchers.Main) { if (ok) Meldungen.zeigen(if (kopie) "Als Kopie gespeichert" else "Gespeichert"); fertig(ok) }
    }
}

// ── Vorschau mit Gesten: gedrückt halten = Original; Zuschneiden = Rahmen ziehen; Markieren = zeichnen / Text setzen ──
@Composable
private fun BearbVorschau(bild: ImageBitmap, vergleich: ImageBitmap?, r: FotoRezept, w: BearbWerkzeug, quelle: Bitmap, aendern: (FotoRezept) -> Unit, vergleichen: (Boolean) -> Unit) {
    val dichte = LocalDensity.current
    var strich by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var stift by remember { mutableIntStateOf(0) }
    var textStelle by remember { mutableStateOf<Offset?>(null) }
    BoxWithConstraints(Modifier.fillMaxSize().padding(12.dp)) {
        val bw = constraints.maxWidth.toFloat(); val bh = constraints.maxHeight.toFloat()
        val zeige = vergleich ?: bild
        val f = min(bw / zeige.width, bh / zeige.height)
        val dw = zeige.width * f; val dh = zeige.height * f
        val rect = Rect(Offset((bw - dw) / 2, (bh - dh) / 2), Size(dw, dh))
        Image(zeige, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()
            .pointerInput(w) {
                if (w == BearbWerkzeug.ZUSCHNEIDEN || w == BearbWerkzeug.MARKIEREN) return@pointerInput
                detectTapGestures(onPress = { vergleichen(true); tryAwaitRelease(); vergleichen(false) })
            })
        if (w == BearbWerkzeug.ZUSCHNEIDEN && vergleich == null) Zuschnittrahmen(rect, r, quelle, aendern)
        if (w == BearbWerkzeug.MARKIEREN) {
            val werkzeugDaten = Markieren.zustand
            Canvas(Modifier.fillMaxSize().pointerInput(werkzeugDaten.art, werkzeugDaten.farbe) {
                if (werkzeugDaten.art == "text") {
                    detectTapGestures { o -> if (rect.contains(o)) textStelle = Offset((o.x - rect.left) / rect.width, (o.y - rect.top) / rect.height) }
                    return@pointerInput
                }
                awaitEachGesture {
                    val d = awaitFirstDown()
                    if (!rect.contains(d.position)) return@awaitEachGesture
                    var punkte = listOf(d.position)
                    strich = punkte
                    do {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.first()
                        if (ch.positionChange() != Offset.Zero) { punkte = punkte + ch.position; strich = punkte; ch.consume() }
                    } while (ev.changes.any { it.pressed })
                    val norm = punkte.map { ((it.x - rect.left) / rect.width).coerceIn(0f, 1f) to ((it.y - rect.top) / rect.height).coerceIn(0f, 1f) }
                    val marker = werkzeugDaten.art == "marker"
                    aendern(r.copy(striche = r.striche + Strich(norm, werkzeugDaten.farbe, if (marker) 0.03f else 0.008f, marker)))
                    strich = emptyList(); stift++
                }
            }) {
                if (strich.size > 1) {
                    val marker = werkzeugDaten.art == "marker"
                    val p = Path().apply { moveTo(strich[0].x, strich[0].y); strich.drop(1).forEach { lineTo(it.x, it.y) } }
                    drawPath(p, Color(werkzeugDaten.farbe).copy(alpha = if (marker) 0.43f else 1f),
                        style = Stroke(width = (if (marker) 0.03f else 0.008f) * max(rect.width, rect.height), cap = if (marker) StrokeCap.Square else StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
        }
    }
    textStelle?.let { stelle ->
        var text by remember { mutableStateOf("") }
        Fenster({ textStelle = null }, "Text", Symbole.Textfeld) {
            Feld(text, { text = it }, "Text", autofokus = true)
            FensterKnoepfe {
                Knopf("Abbrechen", art = KnopfArt.TEXT) { textStelle = null }
                Knopf("Einfügen", art = KnopfArt.HAUPT, aktiv = text.isNotBlank()) {
                    aendern(r.copy(texte = r.texte + Beschriftung(text.trim(), stelle.x, stelle.y, 0.06f, Markieren.zustand.farbe))); textStelle = null
                }
            }
        }
    }
}

// Rahmen mit vier Ecken; innen ziehen verschiebt. Bei festem Seitenverhältnis bleibt es erhalten.
@Composable
private fun Zuschnittrahmen(bild: Rect, r: FotoRezept, quelle: Bitmap, aendern: (FotoRezept) -> Unit) {
    val dichte = LocalDensity.current
    val griff = with(dichte) { 36.dp.toPx() }
    val gb = (if (r.drehung % 2 == 1) quelle.height else quelle.width).toFloat()
    val gh = (if (r.drehung % 2 == 1) quelle.width else quelle.height).toFloat()
    val skala = FotoRezept.begradigenSkala(gb, gh, r.begradigen)
    val lo = (1f - skala) / 2; val hi = 1f - lo
    var a by remember(r.ausschnitt) { mutableStateOf(r.ausschnitt) }
    val verhaeltnis = Zuschnitt.verhaeltnis
    Canvas(Modifier.fillMaxSize().pointerInput(bild, verhaeltnis, skala) {
        awaitEachGesture {
            val d = awaitFirstDown()
            fun px(x: Float, y: Float) = Offset(bild.left + x * bild.width, bild.top + y * bild.height)
            val ecken = listOf(px(a[0], a[1]), px(a[2], a[1]), px(a[0], a[3]), px(a[2], a[3]))
            val ecke = ecken.indexOfFirst { (it - d.position).getDistance() < griff }
            val innen = Rect(px(a[0], a[1]), px(a[2], a[3])).contains(d.position)
            if (ecke < 0 && !innen) return@awaitEachGesture
            var start = a
            do {
                val ev = awaitPointerEvent()
                val ch = ev.changes.first()
                val dx = ch.positionChange().x / bild.width; val dy = ch.positionChange().y / bild.height
                if (dx != 0f || dy != 0f) {
                    var (l, t, rr, b) = start
                    if (ecke < 0) {
                        val w = rr - l; val h = b - t
                        l = (l + dx).coerceIn(lo, hi - w); t = (t + dy).coerceIn(lo, hi - h); rr = l + w; b = t + h
                    } else {
                        if (ecke == 0 || ecke == 2) l = (l + dx).coerceIn(lo, rr - 0.08f) else rr = (rr + dx).coerceIn(l + 0.08f, hi)
                        if (ecke == 0 || ecke == 1) t = (t + dy).coerceIn(lo, b - 0.08f) else b = (b + dy).coerceIn(t + 0.08f, hi)
                        if (verhaeltnis != null) {
                            // Höhe an die Breite anpassen (in Bildpunkten gerechnet)
                            val hSoll = (rr - l) * gb / verhaeltnis / gh
                            if (ecke == 0 || ecke == 1) t = (b - hSoll).coerceAtLeast(lo) else b = (t + hSoll).coerceAtMost(hi)
                        }
                    }
                    start = listOf(l, t, rr, b); a = start
                    ch.consume()
                }
            } while (ev.changes.any { it.pressed })
            aendern(r.copy(ausschnitt = a))
        }
    }) {
        val o = Offset(bild.left + a[0] * bild.width, bild.top + a[1] * bild.height)
        val s = Size((a[2] - a[0]) * bild.width, (a[3] - a[1]) * bild.height)
        val dunkel = Color.Black.copy(alpha = 0.55f)
        drawRect(dunkel, bild.topLeft, Size(bild.width, o.y - bild.top))
        drawRect(dunkel, Offset(bild.left, o.y + s.height), Size(bild.width, bild.bottom - o.y - s.height))
        drawRect(dunkel, Offset(bild.left, o.y), Size(o.x - bild.left, s.height))
        drawRect(dunkel, Offset(o.x + s.width, o.y), Size(bild.right - o.x - s.width, s.height))
        drawRect(Color.White, o, s, style = Stroke(width = 2.dp.toPx()))
        for (i in 1..2) {
            drawLine(Color.White.copy(alpha = 0.5f), Offset(o.x + s.width * i / 3, o.y), Offset(o.x + s.width * i / 3, o.y + s.height), 1.dp.toPx())
            drawLine(Color.White.copy(alpha = 0.5f), Offset(o.x, o.y + s.height * i / 3), Offset(o.x + s.width, o.y + s.height * i / 3), 1.dp.toPx())
        }
        val l = 18.dp.toPx(); val st = 4.dp.toPx()
        listOf(o, Offset(o.x + s.width, o.y), Offset(o.x, o.y + s.height), Offset(o.x + s.width, o.y + s.height)).forEachIndexed { i, p ->
            val sx = if (i % 2 == 0) 1f else -1f; val sy = if (i < 2) 1f else -1f
            drawLine(Color.White, p, Offset(p.x + l * sx, p.y), st, cap = StrokeCap.Round)
            drawLine(Color.White, p, Offset(p.x, p.y + l * sy), st, cap = StrokeCap.Round)
        }
    }
}

private object Zuschnitt { var verhaeltnis by mutableStateOf<Float?>(null) }
private object Markieren {
    class Zustand(val art: String, val farbe: Int)
    var zustand by mutableStateOf(Zustand("stift", 0xFFFF3B30.toInt()))
}

// ── Werkzeugteile ──
@Composable
private fun VerbessernTeil(r: FotoRezept, auto: Map<Regler, Float>?, autoSetzen: (Map<Regler, Float>) -> Unit, quelle: Bitmap, aendern: (FotoRezept) -> Unit) {
    val werte = remember(quelle) { FotoAuto.werte(quelle) }
    val an = auto != null && auto.all { (k, v) -> abs(r.wert(k) - v) < 0.5f }
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(if (an) "Verbessert – Helligkeit, Farben und Kontrast angepasst. Unter „Anpassen“ siehst du die Werte." else "Ein Tipp: Tonwerte, Weißabgleich und etwas Farbe – berechnet aus dem Bild.",
            style = Schrift.klein, color = Color.White.copy(alpha = 0.7f))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Knopf(if (an) "Verbessert" else "Verbessern", art = if (an) KnopfArt.NORMAL else KnopfArt.HAUPT, symbol = Symbole.Aufraeumen) {
                if (an) aendern(r.copy(werte = r.werte - werte.keys)) else { autoSetzen(werte); aendern(r.copy(werte = r.werte + werte)) }
            }
            if (!r.unveraendert) Knopf("Alles zurück", art = KnopfArt.TEXT) { aendern(FotoRezept()) }
        }
    }
}

@Composable
private fun ZuschneidenTeil(r: FotoRezept, quelle: Bitmap, aendernMerken: (FotoRezept, Boolean) -> Unit) {
    val aendern: (FotoRezept) -> Unit = { aendernMerken(it, true) }
    var vorher by remember { mutableStateOf<FotoRezept?>(null) }
    var regler by remember { mutableIntStateOf(0) }          // 0 Begradigen, 1 Senkrecht, 2 Waagrecht
    val gb = (if (r.drehung % 2 == 1) quelle.height else quelle.width).toFloat()
    val gh = (if (r.drehung % 2 == 1) quelle.width else quelle.height).toFloat()
    fun mitVerhaeltnis(v: Float?, rz: FotoRezept = r): FotoRezept {
        Zuschnitt.verhaeltnis = v
        val bb = (if (rz.drehung % 2 == 1) quelle.height else quelle.width).toFloat(); val hh = (if (rz.drehung % 2 == 1) quelle.width else quelle.height).toFloat()
        val s = FotoRezept.begradigenSkala(bb, hh, rz.begradigen)
        if (v == null) return rz.copy(ausschnitt = listOf((1 - s) / 2, (1 - s) / 2, (1 + s) / 2, (1 + s) / 2))
        // größter Rahmen mit diesem Verhältnis in der Mitte
        var w = s; var h = s * bb / v / hh
        if (h > s) { h = s; w = s * hh * v / bb }
        return rz.copy(ausschnitt = listOf(0.5f - w / 2, 0.5f - h / 2, 0.5f + w / 2, 0.5f + h / 2))
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val wahl = listOf<Pair<String, Float?>>("Frei" to null, "Original" to gb / gh, "1:1" to 1f, "4:3" to 4f / 3, "3:4" to 3f / 4, "16:9" to 16f / 9, "9:16" to 9f / 16)
            items(wahl) { (name, v) -> DunkelChip(name, Zuschnitt.verhaeltnis == v && !(name == "Frei" && Zuschnitt.verhaeltnis != null)) { aendern(mitVerhaeltnis(v)) } }
            item { DunkelChip("↺ Drehen", false) { aendern(mitVerhaeltnis(Zuschnitt.verhaeltnis?.let { 1f / it }, r.copy(drehung = (r.drehung + 3) % 4))) } }
            item { DunkelChip("Spiegeln", r.spiegeln) { aendern(r.copy(spiegeln = !r.spiegeln)) } }
            item { DunkelChip("Zurücksetzen", false) { Zuschnitt.verhaeltnis = null; aendern(r.copy(drehung = 0, spiegeln = false, begradigen = 0f, perspektiveH = 0f, perspektiveV = 0f, ausschnitt = listOf(0f, 0f, 1f, 1f))) } }
        }
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Begradigen", "Senkrecht", "Waagrecht").forEachIndexed { i, n -> DunkelChip(n, regler == i, klein = true) { regler = i } }
        }
        val wert = when (regler) { 0 -> r.begradigen / 45f * 100f; 1 -> r.perspektiveV * 100f; else -> r.perspektiveH * 100f }
        DunkelRegler(wert, -100f, 100f, when (regler) { 0 -> "${"%.1f".format(r.begradigen)}°"; else -> "${wert.roundToInt()}" }, { v ->
            val neu = when (regler) {
                0 -> r.copy(begradigen = v / 100f * 45f)
                1 -> r.copy(perspektiveV = v / 100f)
                else -> r.copy(perspektiveH = v / 100f)
            }
            // beim Begradigen den Rahmen so verkleinern, dass keine leeren Ecken entstehen
            if (vorher == null) vorher = r
            aendernMerken(if (regler == 0) mitVerhaeltnis(Zuschnitt.verhaeltnis ?: ((neu.ausschnitt[2] - neu.ausschnitt[0]) * gb / ((neu.ausschnitt[3] - neu.ausschnitt[1]) * gh)).takeIf { neu.ausschnitt != listOf(0f, 0f, 1f, 1f) }, neu) else neu, false)
        }) { vorher?.let { alt -> aendernMerken(alt, false); aendernMerken(r, true) }; vorher = null }
    }
}

@Composable
private fun AnpassenTeil(r: FotoRezept, aendern: (FotoRezept, Boolean) -> Unit) {
    var gewaehlt by remember { mutableStateOf(Regler.HELLIGKEIT) }
    var vorher by remember { mutableStateOf<FotoRezept?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val v = r.wert(gewaehlt)
        DunkelRegler(v, if (gewaehlt.nurPositiv) 0f else -100f, 100f, "${gewaehlt.titel}  ${if (v > 0 && !gewaehlt.nurPositiv) "+" else ""}${v.roundToInt()}",
            { neu -> if (vorher == null) vorher = r; aendern(r.mit(gewaehlt, neu), false) },
            { vorher?.let { alt -> aendern(alt, false); aendern(r, true) }; vorher = null })
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(Regler.entries.toList()) { rg ->
                val w = r.wert(rg)
                DunkelChip(if (w != 0f) "${rg.titel} ${if (w > 0 && !rg.nurPositiv) "+" else ""}${w.roundToInt()}" else rg.titel, rg == gewaehlt,
                    markiert = w != 0f, lang = { aendern(r.mit(rg, 0f), true) }) { gewaehlt = rg }
            }
        }
    }
}

@Composable
private fun FilterTeil(r: FotoRezept, renderer: FotoRenderer, quelle: Bitmap, aendern: (FotoRezept, Boolean) -> Unit) {
    val bildchen = remember { mutableStateOf<Map<String, ImageBitmap>>(emptyMap()) }
    LaunchedEffect(quelle, r.drehung, r.spiegeln, r.ausschnitt) {
        val basis = r.copy(filter = null, striche = emptyList(), texte = emptyList())
        val neu = HashMap<String, ImageBitmap>()
        neu["-"] = renderer.zeichnen(basis, 180, false).asImageBitmap()
        for (f in FotoFilter.alleFilter) { neu[f.id] = renderer.zeichnen(basis.copy(filter = f.id, filterStaerke = 1f), 180, false).asImageBitmap(); bildchen.value = HashMap(neu) }
    }
    var vorher by remember { mutableStateOf<FotoRezept?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (r.filter != null) DunkelRegler(r.filterStaerke * 100f, 0f, 100f, "Stärke ${(r.filterStaerke * 100).roundToInt()}",
            { v -> if (vorher == null) vorher = r; aendern(r.copy(filterStaerke = v / 100f), false) },
            { vorher?.let { alt -> aendern(alt, false); aendern(r, true) }; vorher = null })
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf<FotoFilter?>(null) + FotoFilter.alleFilter) { f ->
                val an = r.filter == f?.id
                Column(Modifier.width(64.dp).antippen(form = RoundedCornerShape(12.dp)) { aendern(r.copy(filter = f?.id, filterStaerke = 1f), true) },
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF2A2A33))
                        .then(if (an) Modifier.border(2.dp, Color.White, RoundedCornerShape(12.dp)) else Modifier)) {
                        bildchen.value[f?.id ?: "-"]?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                    }
                    Text(f?.name ?: "Keiner", style = Schrift.mini, color = if (an) Color.White else Color.White.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}

@Composable
private fun MarkierenTeil(r: FotoRezept, aendern: (FotoRezept) -> Unit) {
    val farben = listOf(0xFFFFFFFF, 0xFF14141B, 0xFFFF3B30, 0xFFFFD60A, 0xFF34C759, 0xFF0A84FF, 0xFF8A7DFF).map { it.toInt() }
    val z = Markieren.zustand
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            DunkelChip("Stift", z.art == "stift") { Markieren.zustand = Markieren.Zustand("stift", z.farbe) }
            DunkelChip("Textmarker", z.art == "marker") { Markieren.zustand = Markieren.Zustand("marker", z.farbe) }
            DunkelChip("Text", z.art == "text") { Markieren.zustand = Markieren.Zustand("text", z.farbe) }
            Spacer(Modifier.weight(1f))
            RundKnopf(Symbole.Rueckgaengig, "Letzte Markierung weg", aktiv = r.striche.isNotEmpty() || r.texte.isNotEmpty(), farbe = Color.White) {
                aendern(if (r.texte.isNotEmpty() && (r.striche.isEmpty())) r.copy(texte = r.texte.dropLast(1)) else r.copy(striche = r.striche.dropLast(1)))
            }
        }
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            farben.forEach { f ->
                Box(Modifier.size(30.dp).clip(CircleShape).background(Color(f))
                    .then(if (f == z.farbe) Modifier.border(3.dp, Color(0xFF8A7DFF), CircleShape) else Modifier.border(1.dp, Color.White.copy(alpha = 0.3f), CircleShape))
                    .antippen(form = CircleShape) { Markieren.zustand = Markieren.Zustand(z.art, f) })
            }
        }
        Text(if (z.art == "text") "Tippe ins Bild, wo der Text stehen soll." else "Mit dem Finger ins Bild zeichnen.", style = Schrift.mini, color = Color.White.copy(alpha = 0.6f),
            modifier = Modifier.padding(horizontal = 16.dp))
    }
}

@Composable
private fun DunkelChip(text: String, an: Boolean, klein: Boolean = false, markiert: Boolean = false, lang: (() -> Unit)? = null, onClick: () -> Unit) {
    Text(text, style = (if (klein) Schrift.mini else Schrift.klein).copy(fontWeight = FontWeight.SemiBold),
        color = if (an) Color(0xFF0B0B12) else if (markiert) Color(0xFFD9D4FF) else Color.White.copy(alpha = 0.85f), maxLines = 1,
        modifier = Modifier.clip(CircleShape).background(if (an) Color.White else if (markiert) Color(0xFF2C2766) else Color.White.copy(alpha = 0.1f))
            .antippen(form = CircleShape, lang = lang, onClick = onClick).padding(horizontal = if (klein) 12.dp else 14.dp, vertical = if (klein) 7.dp else 9.dp))
}

@Composable
private fun DunkelRegler(wert: Float, von: Float, bis: Float, text: String, setzen: (Float) -> Unit, fertig: () -> Unit) {
    Column(Modifier.padding(horizontal = 20.dp)) {
        Text(text, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = Color.White, modifier = Modifier.align(Alignment.CenterHorizontally))
        Slider(wert, setzen, valueRange = von..bis, onValueChangeFinished = fertig,
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color(0xFF8A7DFF), inactiveTrackColor = Color.White.copy(alpha = 0.2f)))
    }
}

// ── Speichern: Original aufheben (beim Ersetzen) oder Kopie anlegen; Aufnahmedaten bleiben; Rezept merken ──
object FotoSpeichern {
    // Ausgangsbild: bei schon bearbeiteten Fotos das aufgehobene Original, sonst die Datei selbst
    suspend fun originalDatei(c: Context, f: Foto, frueher: Pair<FotoOrdner, FotoBearbeitung>?): File {
        if (frueher == null) return FotoOriginale.holen(c, f)
        val b = frueher.second
        val ziel = File(c.cacheDir, "fotos-original/orig-" + kurzHash(f.repo + ":" + b.original) + "." + b.original.substringAfterLast('.', "jpg"))
        if (!ziel.isFile) Api.herunterladen(f.repo, b.original, ziel)
        return ziel
    }

    suspend fun speichern(c: Context, e: FotoEintrag, r: FotoRezept, renderer: FotoRenderer, kopie: Boolean, stand: suspend (String) -> Unit): Foto {
        val f = e.foto
        val o = Fotos.ordnerVon(f.repo, f.pfad) ?: return speichernLose(c, f, r, renderer, kopie, stand)
        val frueher = Fotos.bearbeitung(f)
        stand("Lade Original …")
        val origDatei = originalDatei(c, f, frueher)
        stand("Rechne in voller Größe …")
        val gross = FotoOriginale.dekodieren(origDatei, minOf(renderer.maxTextur, 8192)) ?: error("Original ließ sich nicht öffnen")
        renderer.quelleSetzen(gross)
        val ergebnis = renderer.zeichnen(r, Int.MAX_VALUE)
        gross.recycle()
        val tmp = File(c.cacheDir, "bearbeitet.jpg")
        tmp.outputStream().use { ergebnis.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        exifUebernehmen(origDatei, tmp, ergebnis.width, ergebnis.height)
        val stamm = f.name.substringBeforeLast('.')
        val ordner = f.ordnerPfad
        val jpeg = f.endung == "jpg" || f.endung == "jpeg"
        stand("Lade hoch …")
        val neuerName: String
        val bearbeitung: FotoBearbeitung
        if (kopie) {
            val antwort = Api.hochladen(f.repo, ordner, "$stamm-bearbeitet.jpg", tmp.length(), { tmp.inputStream() }) { _, _ -> }
            neuerName = runCatching { JSONArray(antwort).getJSONObject(0).getString("name") }.getOrDefault("$stamm-bearbeitet.jpg")
            bearbeitung = frueher?.second?.copy(rezept = r.json(), geaendert = System.currentTimeMillis())
                ?: FotoBearbeitung(f.pfad, f.name, r.json(), versteckt = false)
        } else {
            // Original einmalig verstecken: .sortaurus/fotos/originale/<kennung>.<endung>
            val versteckPfad = frueher?.second?.original ?: run {
                val ziel = o.datenPfad + "/originale"
                Api.ordnerAnlegen(f.repo, ziel)
                val name = kurzHash(f.schluessel + ":" + f.id) + "." + f.endung.ifEmpty { "jpg" }
                val quelle = FotoOriginale.holen(c, f)
                Api.hochladen(f.repo, ziel, name, quelle.length(), { quelle.inputStream() }, ueberschreiben = true) { _, _ -> }
                "$ziel/$name"
            }
            if (jpeg) {
                Api.hochladen(f.repo, ordner, f.name, tmp.length(), { tmp.inputStream() }, ersetzen = true) { _, _ -> }
                neuerName = f.name
            } else {
                // HEIC/PNG/WebP: als JPEG daneben, die alte Datei liegt ja versteckt
                val antwort = Api.hochladen(f.repo, ordner, "$stamm.jpg", tmp.length(), { tmp.inputStream() }) { _, _ -> }
                neuerName = runCatching { JSONArray(antwort).getJSONObject(0).getString("name") }.getOrDefault("$stamm.jpg")
                Api.loeschen(f.repo, f.pfad)
            }
            bearbeitung = FotoBearbeitung(versteckPfad, frueher?.second?.originalName ?: f.name, r.json(), versteckt = true)
        }
        // neuen Stand im Index: Kennung vom Server, Bild sofort vom Handy
        val pfad = ordner.trimEnd('/') + "/" + neuerName
        val eintrag = Api.ordner(f.repo, ordner).firstOrNull { it.name == neuerName }
        val neu = f.copy(pfad = pfad, id = eintrag?.dateiId ?: (f.id + "-b"), groesse = eintrag?.groesse ?: tmp.length(), geaendert = eintrag?.geaendert ?: (System.currentTimeMillis() / 1000),
            breite = ergebnis.width, hoehe = ergebnis.height, ausrichtung = 1, farbe = FotoEinlesen.mittelfarbe(ByteArrayOutputStream().also {
                Bitmap.createScaledBitmap(ergebnis, 64, (64f * ergebnis.height / ergebnis.width).roundToInt().coerceAtLeast(1), true).compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()), gelesen = true)
        val vorschau = File(Fotos.bilderOrdner, kurzHash(neu.schluessel + ":" + neu.id) + ".jpg")
        val klein = if (max(ergebnis.width, ergebnis.height) > 2048) { val s = 2048f / max(ergebnis.width, ergebnis.height); Bitmap.createScaledBitmap(ergebnis, (ergebnis.width * s).roundToInt(), (ergebnis.height * s).roundToInt(), true) } else ergebnis
        vorschau.outputStream().use { klein.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        withContext(Dispatchers.Main) {
            Fotos.kataloge.values.firstOrNull { k -> k.fotos.any { it.schluessel == f.schluessel } || k.ordner.enthaelt(f.repo, pfad) }?.let { k ->
                val liste = k.fotos.filter { it.schluessel != neu.schluessel && (kopie || it.schluessel != f.schluessel) } + neu
                Fotos.katalogSetzen(k.mit(fotos = liste))
                if (k.schreibbar) musikScope.launch { runCatching { FotoEinlesen.wolkeSchreiben(Fotos.kataloge[k.ordner.schluessel] ?: return@runCatching) } }
            }
            // Favorit, Alben und Korrekturen ziehen mit, wenn das Foto ersetzt wurde und jetzt anders heißt
            FotoEinlesen.datenAendern(o) { d ->
                var dd = d.copy(bearbeitungen = d.bearbeitungen + (neu.schluessel to bearbeitung))
                if (!kopie && neu.schluessel != f.schluessel) {
                    dd = dd.copy(alben = dd.alben.mapValues { (_, a) -> if (f.schluessel in a.fotos) a.copy(fotos = a.fotos.map { if (it == f.schluessel) neu.schluessel else it }, geaendert = System.currentTimeMillis()) else a },
                        korrekturen = dd.korrekturen[f.schluessel]?.let { k -> dd.korrekturen - f.schluessel + (neu.schluessel to k.copy(geaendert = System.currentTimeMillis())) } ?: dd.korrekturen,
                        bearbeitungen = dd.bearbeitungen - f.schluessel + (neu.schluessel to bearbeitung))
                }
                dd
            }
            if (!kopie && neu.schluessel != f.schluessel && Fotos.istFavorit(f.schluessel)) FotoEinlesen.favoritSetzen(listOf(neu.schluessel), true)
        }
        return neu
    }

    // Bild außerhalb der Fotoordner (Dateien, Sammlungen): als Kopie daneben oder ersetzen – frühere Fassungen hält der Anbieter (Verlauf)
    private suspend fun speichernLose(c: Context, f: Foto, r: FotoRezept, renderer: FotoRenderer, kopie: Boolean, stand: suspend (String) -> Unit): Foto {
        stand("Lade Original …")
        val orig = FotoOriginale.holen(c, f)
        stand("Rechne in voller Größe …")
        val gross = FotoOriginale.dekodieren(orig, minOf(renderer.maxTextur, 8192)) ?: error("Bild ließ sich nicht öffnen")
        renderer.quelleSetzen(gross)
        val ergebnis = renderer.zeichnen(r, Int.MAX_VALUE)
        gross.recycle()
        val tmp = File(c.cacheDir, "bearbeitet.jpg")
        tmp.outputStream().use { ergebnis.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        exifUebernehmen(orig, tmp, ergebnis.width, ergebnis.height)
        val stamm = f.name.substringBeforeLast('.')
        val jpeg = f.endung == "jpg" || f.endung == "jpeg"
        stand("Lade hoch …")
        val name = if (kopie || !jpeg) "$stamm-bearbeitet.jpg" else f.name
        Api.hochladen(f.repo, f.ordnerPfad, name, tmp.length(), { tmp.inputStream() }, ersetzen = !kopie && jpeg) { _, _ -> }
        Vorgaenge.fertig.intValue++
        return f.copy(pfad = f.ordnerPfad.trimEnd('/') + "/" + name, breite = ergebnis.width, hoehe = ergebnis.height, ausrichtung = 1)
    }

    // Original zurückholen (nur bei ersetzten Fotos): aufgehobene Datei wieder an ihren Platz, Bearbeitung vergessen
    suspend fun zuruecksetzen(c: Context, f: Foto) {
        val (o, b) = Fotos.bearbeitung(f) ?: error("Keine Bearbeitung")
        check(b.versteckt) { "Das ist eine Kopie – das Original liegt unverändert an seinem Platz." }
        val ordner = f.ordnerPfad
        val datei = originalDatei(c, f, o to b)
        if (b.originalName == f.name) Api.hochladen(f.repo, ordner, f.name, datei.length(), { datei.inputStream() }, ersetzen = true) { _, _ -> }
        else {
            Api.hochladen(f.repo, ordner, b.originalName, datei.length(), { datei.inputStream() }, ueberschreiben = true) { _, _ -> }
            Api.loeschen(f.repo, f.pfad)
        }
        runCatching { Api.loeschen(f.repo, b.original) }
        withContext(Dispatchers.Main) {
            FotoEinlesen.datenAendern(o) { d -> d.copy(bearbeitungen = d.bearbeitungen + (f.schluessel to b.copy(geloescht = true, geaendert = System.currentTimeMillis()))) }
            FotoEinlesen.entfernt(listOf(f.schluessel))
            FotoEinlesen.starten(c)
        }
    }

    // Aufnahmedaten (Datum, Ort, Kamera …) vom Original übernehmen; Drehung steckt jetzt in den Pixeln
    fun exifUebernehmen(von: File, nach: File, breite: Int, hoehe: Int) {
        runCatching {
            val alt = android.media.ExifInterface(von.path)
            val neu = android.media.ExifInterface(nach.path)
            val tags = listOf("DateTimeOriginal", "DateTimeDigitized", "DateTime", "OffsetTime", "OffsetTimeOriginal", "OffsetTimeDigitized",
                "SubSecTimeOriginal", "Make", "Model", "LensMake", "LensModel", "FNumber", "ExposureTime", "ISOSpeedRatings", "PhotographicSensitivity",
                "FocalLength", "FocalLengthIn35mmFilm", "Flash", "WhiteBalance", "ExposureBiasValue", "Artist", "Copyright", "ImageDescription",
                "GPSLatitude", "GPSLatitudeRef", "GPSLongitude", "GPSLongitudeRef", "GPSAltitude", "GPSAltitudeRef", "GPSTimeStamp", "GPSDateStamp")
            for (t in tags) alt.getAttribute(t)?.let { neu.setAttribute(t, it) }
            neu.setAttribute("Orientation", "1")
            neu.setAttribute("PixelXDimension", breite.toString()); neu.setAttribute("PixelYDimension", hoehe.toString())
            neu.setAttribute("Software", "Sortaurus")
            neu.saveAttributes()
        }.onFailure { android.util.Log.w("CloudFotos", "EXIF übernehmen", it) }
    }
}

// Bilder, die nicht im Fotobereich liegen (Dateien, Sammlungen), für die Bearbeitung anmelden
object LoseFotos {
    private val karte = java.util.concurrent.ConcurrentHashMap<String, FotoEintrag>()
    fun merken(repo: String, pfad: String, e: Eintrag): String {
        val f = Foto(repo, pfad, e.dateiId, e.groesse, e.geaendert, zeit = e.geaendert * 1000, gelesen = true)
        karte[f.schluessel] = FotoEintrag(f, f.zeit, null, null, false)
        return f.schluessel
    }
    fun von(k: String) = karte[k]
}
