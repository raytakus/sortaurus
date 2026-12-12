package de.herdenzentrale.cloud

import android.app.Activity
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

// ── Vollbild: wischen zum nächsten Foto, zoomen, nach unten wischen schließt, Tippen blendet die Leisten aus ──
@Composable
fun FotoVollbild(s: FotoSeite.Vollbild, oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val liste = remember(s.quelle, Fotos.alle) { Fotos.liste(s.quelle) }
    if (liste.isEmpty()) { LaunchedEffect(Unit) { zurueck() }; return }
    val start = remember { liste.indexOfFirst { it.schluessel == s.start }.coerceAtLeast(0) }
    val pager = rememberPagerState(initialPage = start) { liste.size }
    var leisten by remember { mutableStateOf(true) }
    var gezoomt by remember { mutableStateOf(false) }
    var runter by remember { mutableStateOf(0f) }
    var info by remember { mutableStateOf(false) }
    var loeschenFragen by remember { mutableStateOf(false) }
    var albumWahl by remember { mutableStateOf(false) }
    var mehr by remember { mutableStateOf(false) }
    val e = liste.getOrNull(pager.currentPage) ?: liste.last()

    DunkleLeisten()
    BackHandler(info) { info = false }

    val hintergrund = (1f - abs(runter) / 900f).coerceIn(0f, 1f)
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = hintergrund))) {
        HorizontalPager(pager, userScrollEnabled = !gezoomt, beyondViewportPageCount = 1, key = { liste[it].schluessel }, modifier = Modifier.fillMaxSize()) { seite ->
            val eintrag = liste[seite]
            val aktiv = seite == pager.settledPage
            Box(Modifier.fillMaxSize().graphicsLayer { if (aktiv) { translationY = runter; val sk = 1f - abs(runter) / 3000f; scaleX = sk; scaleY = sk } }) {
                if (eintrag.foto.video) FotoVideoSeite(eintrag) { leisten = !leisten }
                else FotoZoom(eintrag, aktiv, leisten, { leisten = !leisten }, { gezoomt = it }, { runter = it }) { zurueck() }
            }
        }

        // Obere Leiste
        AnimatedVisibility(leisten && runter == 0f, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent)))
                .statusBarsPadding().padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                RundKnopf(Symbole.Zurueck, "Zurück", farbe = Color.White, onClick = zurueck)
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text(FotoZeit.kurz(e.zeit), style = Schrift.zeile, color = Color.White, maxLines = 1)
                    Text(listOfNotNull("%02d:%02d".format(((e.zeit / 3_600_000) % 24 + 24) % 24, ((e.zeit / 60_000) % 60 + 60) % 60), e.ort).joinToString(" · "),
                        style = Schrift.klein, color = Color.White.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                RundKnopf(Symbole.Mehr, "Mehr", farbe = Color.White) { mehr = true }
            }
        }
        // Untere Leiste
        AnimatedVisibility(leisten && runter == 0f, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f))))
                .navigationBarsPadding().padding(top = 24.dp, bottom = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                RundKnopf(Symbole.Teilen, "Teilen", farbe = Color.White) {
                    scope.launch { runCatching { FotoAktionen.teilen(c, listOf(e.foto)) { Meldungen.zeigen(it) } }.onFailure { Meldungen.zeigen("Nicht geteilt: ${it.message}") } }
                }
                if (!e.foto.video) RundKnopf(Symbole.Anpassen, "Bearbeiten", farbe = Color.White) {
                    if (Fotos.ordnerVon(e.foto.repo, e.foto.pfad)?.let { o -> Fotos.kataloge[o.schluessel]?.schreibbar } == false) Meldungen.zeigen("Dieser Ordner ist nur zum Lesen freigegeben.")
                    else oeffnen(FotoSeite.Bearbeiten(e.schluessel))
                }
                val fav = Fotos.istFavorit(e.schluessel)
                RundKnopf(if (fav) Symbole.HerzVoll else Symbole.Herz, if (fav) "Kein Favorit mehr" else "Favorit", farbe = if (fav) Color(0xFFFF6B8A) else Color.White) {
                    FotoEinlesen.favoritSetzen(listOf(e.schluessel), !fav)
                }
                RundKnopf(Symbole.Info, "Infos", farbe = Color.White) { info = true }
                RundKnopf(Symbole.Loeschen, "Löschen", farbe = Color.White) { loeschenFragen = true }
            }
        }
    }

    if (info) FotoInfoBlatt(e) { info = false }
    if (albumWahl) AlbumWahlBlatt(listOf(e.schluessel), { albumWahl = false }) {}
    if (mehr) Blatt({ mehr = false }) {
        BlattKopf(e.foto.name, ortText(Fotos.ordnerVon(e.foto.repo, e.foto.pfad)?.repoName ?: "", e.foto.ordnerPfad)) { TypKachel(if (e.foto.video) Art.VIDEO else Art.BILD) }
        BlattPunkt(Symbole.AlbumNeu, "Zu Album hinzufügen") { mehr = false; albumWahl = true }
        if (s.quelle.startsWith("album:")) Fotos.album(s.quelle.removePrefix("album:"))?.let { (o, a) ->
            BlattPunkt(Symbole.Bild, "Als Albumbild nehmen") {
                mehr = false
                FotoEinlesen.datenAendern(o) { d -> d.copy(alben = d.alben + (a.id to (d.alben[a.id] ?: a).copy(titel = e.schluessel, geaendert = System.currentTimeMillis()))) }
                Meldungen.zeigen("Albumbild geändert")
            }
        }
        BlattPunkt(Symbole.Herunterladen, "Offline verfügbar machen") {
            mehr = false
            appScope.launch { runCatching { FotoAktionen.offline(listOf(e.foto)); Meldungen.zeigen("Auf dem Handy gespeichert") }.onFailure { Meldungen.zeigen("Nicht gespeichert: ${it.message}") } }
        }
        Fotos.bearbeitung(e.foto)?.takeIf { it.second.versteckt }?.let {
            BlattPunkt(Symbole.VonVorn, "Original wiederherstellen", unter = "Bearbeitung verwerfen, das aufgehobene Original kommt zurück") {
                mehr = false
                scope.launch { runCatching { FotoSpeichern.zuruecksetzen(c, e.foto); Meldungen.zeigen("Original wiederhergestellt") }.onFailure { Meldungen.zeigen("Nicht zurückgeholt: ${it.message}") } }
            }
        }
        val obj = Objekt(e.foto.repo, Fotos.ordnerVon(e.foto.repo, e.foto.pfad)?.repoName ?: "", e.foto.pfad, false)
        BlattPunkt(Symbole.Verschieben, "Verschieben nach …", unter = "In einen anderen Ordner – z. B. Projekte oder Dokumente") {
            mehr = false; DateiAktionen.zielWahl.value = DateiAktionen.ZielAuftrag(listOf(obj), true)
        }
        BlattPunkt(Symbole.Kopieren, "Kopieren nach …") { mehr = false; DateiAktionen.zielWahl.value = DateiAktionen.ZielAuftrag(listOf(obj), false) }
        BlattPunkt(Symbole.Ausblenden, "Aus Fotos ausblenden", unter = "Bleibt im Ordner, fehlt aber in Fotos, Erinnerungen und Impressions") {
            mehr = false; Fotos.ausblenden(listOf(e.foto), true); Meldungen.zeigen("Ausgeblendet – wieder einblenden unter Fotos → Einstellungen"); zurueck()
        }
        BlattPunkt(Symbole.OrdnerOffen, "Im Ordner zeigen", unter = ortText(obj.repoName, e.foto.ordnerPfad)) {
            mehr = false; Auftraege.imOrdnerZeigen(e.foto.repo, e.foto.pfad)
        }
    }
    if (loeschenFragen) Fenster({ loeschenFragen = false }, if (e.foto.video) "Video löschen?" else "Foto löschen?", Symbole.Loeschen,
        "Es kommt in den Papierkorb der Bibliothek und lässt sich dort wiederherstellen.") {
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT) { loeschenFragen = false }
            Knopf("Löschen", art = KnopfArt.GEFAHR) {
                loeschenFragen = false
                val f = e.foto
                appScope.launch { if (FotoAktionen.loeschen(listOf(f)) == 1) Meldungen.zeigen("Gelöscht") else Meldungen.zeigen("Nicht gelöscht") }
            }
        }
    }
}

// Dunkle Fläche (Vollbild, Bearbeiten): helle Symbole in der Statusleiste, untere Leiste der App aus
@Composable
fun DunkleLeisten() {
    val c = LocalContext.current
    val view = LocalView.current
    DisposableEffect(Unit) {
        Oberflaeche.ohneLeiste = true
        val fenster = (c as? Activity)?.window
        val ctl = fenster?.let { WindowCompat.getInsetsController(it, view) }
        val vorher = ctl?.isAppearanceLightStatusBars
        ctl?.isAppearanceLightStatusBars = false
        onDispose { Oberflaeche.ohneLeiste = false; if (vorher != null) ctl?.isAppearanceLightStatusBars = vorher }
    }
}

// Ein Foto mit Zoom: zuerst die Rastervorschau (liegt schon im Speicher), dann groß (Original oder 1024er-Vorschau)
@Composable
private fun FotoZoom(e: FotoEintrag, aktiv: Boolean, leisten: Boolean, tippen: () -> Unit, gezoomt: (Boolean) -> Unit, runter: (Float) -> Unit, schliessen: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val f = e.foto
    var skala by remember { mutableFloatStateOf(1f) }
    var versatz by remember { mutableStateOf(Offset.Zero) }
    var zug by remember { mutableFloatStateOf(0f) }
    var gross by remember(f.schluessel) { mutableStateOf<Bitmap?>(null) }
    var bewegt by remember(f.schluessel) { mutableStateOf<java.io.File?>(null) }      // Video eines bewegten Fotos
    var spielen by remember(f.schluessel) { mutableStateOf(false) }
    var vorschauGross by remember(f.schluessel) { mutableStateOf(false) }

    fun zurueckSetzen() {
        val s0 = skala; val v0 = versatz
        scope.launch { animate(0f, 1f, animationSpec = tween(220)) { t, _ -> skala = s0 + (1f - s0) * t; versatz = v0 * (1f - t) } }
        gezoomt(false)
    }

    LaunchedEffect(f.schluessel, f.id, aktiv) {
        if (!aktiv) return@LaunchedEffect
        if (FotoBilder.mobilnetz(c) && !Fotos.einstellung("originalMobil", false) && FotoBilder.lokal(f) == null) { vorschauGross = true; return@LaunchedEffect }
        runCatching {
            val datei = FotoOriginale.holen(c, f)
            if (f.bewegt) { bewegt = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { FotoBewegt.video(datei) }; if (bewegt != null) spielen = true }
            gross = FotoOriginale.dekodieren(datei, 4096)
        }.onFailure { android.util.Log.w("CloudFotos", "Original ${f.pfad}", it) }
        if (gross == null) vorschauGross = true
    }
    // Nicht mehr sichtbar: großes Bild freigeben, Zoom zurück
    LaunchedEffect(aktiv) { if (!aktiv) { gross = null; skala = 1f; versatz = Offset.Zero; gezoomt(false) } }

    Box(Modifier.fillMaxSize()
        .pointerInput(f.schluessel) {
            detectTapGestures(
                onTap = { tippen() },
                onDoubleTap = { p ->
                    if (skala > 1.05f) zurueckSetzen()
                    else {
                        val ziel = 2.5f
                        val mitte = Offset(size.width / 2f, size.height / 2f)
                        val vZiel = (mitte - p) * (ziel - 1f)
                        scope.launch { animate(0f, 1f, animationSpec = tween(220)) { t, _ -> skala = 1f + (ziel - 1f) * t; versatz = vZiel * t } }
                        gezoomt(true)
                    }
                })
        }
        .pointerInput(f.schluessel) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var richtung = 0                  // 0 offen, 1 waagrecht (Pager), 2 senkrecht (schließen)
                var weg = Offset.Zero
                var zwei = false                  // in dieser Geste waren zwei Finger da
                do {
                    val ev = awaitPointerEvent()
                    val finger = ev.changes.count { it.pressed }
                    if (finger >= 2) zwei = true
                    // Hebt der letzte Finger ab, gibt es keinen Mittelpunkt mehr (NaN) – dann nichts rechnen, sonst verschwindet das Bild
                    val mitte = ev.calculateCentroid()
                    // Nur eine Zoom-Geste verbraucht das Abheben – sonst gehören Tippen und Wischen dem Antippen bzw. dem Blättern
                    if (mitte == Offset.Unspecified || !mitte.isValid()) {
                        if (zwei || skala > 1.01f) ev.changes.forEach { if (it.positionChange() != Offset.Zero) it.consume() }
                    }
                    else if (finger >= 2 || skala > 1.01f) {
                        val z = ev.calculateZoom().takeIf { it.isFinite() && it > 0f } ?: 1f; val p = ev.calculatePan()
                        val neu = (skala * z).coerceIn(1f, 6f)
                        val m = Offset(size.width / 2f, size.height / 2f)
                        // um den Mittelpunkt der Finger zoomen: T' = T·S'/S + (c − m)·(1 − S'/S) + Verschiebung
                        var v = versatz * (neu / skala) + (mitte - m) * (1f - neu / skala) + p
                        val maxX = (size.width * (neu - 1f)) / 2f; val maxY = (size.height * (neu - 1f)) / 2f
                        v = Offset(v.x.coerceIn(-maxX, maxX), v.y.coerceIn(-maxY, maxY))
                        skala = neu; versatz = v
                        gezoomt(neu > 1.01f)
                        ev.changes.forEach { if (it.positionChange() != Offset.Zero) it.consume() }
                    } else if (finger == 1) {
                        val d = ev.changes.first().positionChange()
                        weg += d
                        if (richtung == 0 && weg.getDistance() > viewConfiguration.touchSlop) richtung = if (abs(weg.y) > abs(weg.x) * 1.2f) 2 else 1
                        if (richtung == 2) {
                            zug += d.y; runter(zug)
                            ev.changes.forEach { it.consume() }
                        }
                    }
                } while (ev.changes.any { it.pressed })
                if (richtung == 2) {
                    if (abs(zug) > size.height / 6f) schliessen()
                    else { val z0 = zug; scope.launch { animate(z0, 0f, animationSpec = tween(180)) { v, _ -> zug = v; runter(v) } } }
                }
                if (skala in 1.0001f..1.05f) zurueckSetzen()
            }
        }) {
        val bild = Modifier.fillMaxSize().graphicsLayer {
            scaleX = skala; scaleY = skala
            translationX = versatz.x; translationY = versatz.y
        }
        AsyncImage(model = remember(f.schluessel, f.id) { FotoBilder.anfrage(c, f, FotoBilder.RASTER) }, imageLoader = FotoBilder.lader(c),
            contentDescription = f.name, contentScale = ContentScale.Fit, modifier = bild)
        if (vorschauGross && gross == null) AsyncImage(model = remember(f.schluessel, f.id) { FotoBilder.anfrage(c, f, FotoBilder.GROSS) }, imageLoader = FotoBilder.lader(c),
            contentDescription = null, contentScale = ContentScale.Fit, modifier = bild)
        gross?.let { b -> Image(remember(b) { b.asImageBitmap() }, f.name, contentScale = ContentScale.Fit, modifier = bild) }
        val v = bewegt
        if (v != null && spielen && aktiv) BewegtVideo(v, bild) { spielen = false }
        // Bewegtes Foto: Knopf zum erneuten Abspielen
        if (v != null && leisten && aktiv) Row(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 64.dp).clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.45f)).antippen(form = CircleShape) { spielen = !spielen }.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Symbole.Bewegt, null, tint = Color.White, modifier = Modifier.size(18.dp))
            Text(if (spielen) "Läuft" else "Bewegt abspielen", style = Schrift.klein, color = Color.White)
        }
    }
}

// Video im Vollbild: Standbild mit großem Abspielknopf → Video-Player
@Composable
private fun FotoVideoSeite(e: FotoEintrag, tippen: () -> Unit) {
    val c = LocalContext.current
    val f = e.foto
    Box(Modifier.fillMaxSize().pointerInput(f.schluessel) { detectTapGestures(onTap = { tippen() }) }, contentAlignment = Alignment.Center) {
        AsyncImage(model = remember(f.schluessel) { FotoBilder.anfrage(c, f, FotoBilder.RASTER) }, imageLoader = FotoBilder.lader(c),
            contentDescription = f.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        Box(Modifier.size(76.dp).antippen(form = CircleShape) {
            val d = VideoDatei(f.repo, f.pfad, f.id, f.groesse, f.geaendert, dauer = f.dauer, breite = f.breite, hoehe = f.hoehe, aufgenommen = e.zeit)
            VideoAuftrag.starten(c, listOf(VideoAuftrag.Eintrag(d, FotoZeit.lang(e.zeit, false), e.ort ?: f.name, null)))
        }.background(Color.White.copy(alpha = 0.92f)), contentAlignment = Alignment.Center) {
            Icon(Symbole.Abspielen, "Abspielen", tint = Color(0xFF14141B), modifier = Modifier.size(44.dp))
        }
        if (f.dauer > 0) Text(Videos.dauerText(f.dauer), style = Schrift.zeile, color = Color.White, modifier = Modifier.align(Alignment.Center).padding(top = 120.dp))
    }
}

// ── Infos: Aufnahme, Ort, Kamera, Datei; Datum, Ort und Beschreibung lassen sich korrigieren ──
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FotoInfoBlatt(e: FotoEintrag, schliessen: () -> Unit) {
    val f = e.foto
    val o = Fotos.ordnerVon(f.repo, f.pfad)
    var datum by remember { mutableStateOf(false) }
    var ort by remember { mutableStateOf(false) }
    var beschreibung by remember(e.schluessel) { mutableStateOf(e.beschreibung ?: "") }
    val korr = o?.let { Fotos.daten[it.schluessel]?.korrekturen?.get(f.schluessel) }

    fun korrigieren(aendern: (Korrektur) -> Korrektur) {
        val ordner = o ?: return
        FotoEinlesen.datenAendern(ordner) { d ->
            val alt = d.korrekturen[f.schluessel] ?: Korrektur()
            d.copy(korrekturen = d.korrekturen + (f.schluessel to aendern(alt).copy(geaendert = System.currentTimeMillis())))
        }
    }

    Blatt({ if (beschreibung != (e.beschreibung ?: "")) korrigieren { it.copy(beschreibung = beschreibung.trim()) }; schliessen() }, scrollen = false) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Feld(beschreibung, { beschreibung = it }, "Beschreibung hinzufügen …", mehrzeilig = true)
            FotoInfoZeile(Symbole.Kalender, FotoZeit.lang(e.zeit), when {
                korr?.zeit != null -> "von Hand korrigiert"
                f.zeitQuelle == Foto.Z_NAME -> "aus dem Dateinamen"
                f.zeitQuelle == Foto.Z_DATEI -> "Änderungsdatum der Datei – keine Aufnahmezeit gefunden"
                f.zone != null -> "Zeitzone UTC${if (f.zone >= 0) "+" else "−"}${abs(f.zone) / 60}" + (if (f.zone % 60 != 0) ":%02d".format(abs(f.zone) % 60) else "")
                else -> null
            }, "Ändern") { datum = true }
            FotoInfoZeile(Symbole.Ort, e.ort ?: "Kein Ort", listOfNotNull(
                if (korr?.ort != null) "von Hand eingetragen" else null,
                if (e.ort == null && f.ortEntfernt) "Android hat die Ortsangaben beim Hochladen entfernt – über „Teilen an Sortaurus“ mit Zugriff auf Fotos bleiben sie erhalten" else null,
                if (f.lat != null && f.lon != null) "%.5f, %.5f".format(Locale.US, f.lat, f.lon) else null).joinToString(" · ").ifEmpty { null }, "Ändern") { ort = true }
            if (f.kamera.isNotEmpty() || f.blende > 0) {
                val werte = listOfNotNull(f.blende.takeIf { it > 0 }?.let { "f/" + "%.1f".format(Locale.GERMANY, it).removeSuffix(",0") },
                    f.belichtung.takeIf { it > 0 }?.let { if (it < 1f) "1/${Math.round(1f / it)} s" else "%.1f s".format(Locale.GERMANY, it).replace(",0 s", " s") },
                    f.iso.takeIf { it > 0 }?.let { "ISO $it" }, f.brennweite.takeIf { it > 0 }?.let { "${"%.1f".format(Locale.GERMANY, it).removeSuffix(",0")} mm" }).joinToString(" · ")
                val objektiv = f.objektiv.takeIf { it.isNotEmpty() && !it.startsWith(f.kamera) }
                FotoInfoZeile(Symbole.Kamera, f.kamera.ifEmpty { "Kamera" }, listOfNotNull(werte.ifEmpty { null }, objektiv).joinToString("\n").ifEmpty { null })
            }
            FotoInfoZeile(if (f.video) Symbole.Film else Symbole.Bild, f.name, listOfNotNull(
                if (f.breite > 0) "${f.zeigeBreite} × ${f.zeigeHoehe}" + (if (!f.video) " · ${"%.1f".format(Locale.GERMANY, f.breite.toLong() * f.hoehe / 1e6).removeSuffix(",0")} MP" else "") else null,
                groesseText(f.groesse), f.dauer.takeIf { it > 0 }?.let { Videos.dauerText(it) }).joinToString(" · "))
            FotoInfoZeile(Symbole.Ordner, ortText(o?.repoName ?: "", f.ordnerPfad), null)
            val namen = Personen.namenVon(e.schluessel)
            if (namen.isNotEmpty()) FotoInfoZeile(Symbole.Person, namen.joinToString(", "), "Personen")
            val alben = Fotos.alben().filter { (_, a) -> f.schluessel in a.fotos }
            if (alben.isNotEmpty()) FotoInfoZeile(Symbole.Album, alben.joinToString(", ") { it.second.name }, "Alben")
            Spacer(Modifier.height(8.dp))
        }
    }
    if (datum) KalenderFenster(java.time.LocalDate.ofEpochDay(Math.floorDiv(e.zeit, 86_400_000L)), "Aufnahmedatum", { datum = false },
        links = if (korr?.zeit != null) ({ Knopf("Original", art = KnopfArt.TEXT) { datum = false; korrigieren { it.copy(zeit = null) } } }) else null) { tag ->
        datum = false
        val neu = tag.toEpochDay() * 86_400_000L + Math.floorMod(e.zeit, 86_400_000L)
        korrigieren { it.copy(zeit = neu) }
    }
    if (ort) {
        var text by remember { mutableStateOf(e.ort ?: "") }
        Fenster({ ort = false }, "Ort", Symbole.Ort, "Für Fotos ohne GPS-Angaben oder mit falschem Ort. Die Datei bleibt unverändert.") {
            Feld(text, { text = it }, "z. B. Zingst", autofokus = true)
            FensterKnoepfe {
                if (korr?.ort != null) Knopf("Original", art = KnopfArt.TEXT) { ort = false; korrigieren { it.copy(ort = null) } }
                Knopf("Abbrechen", art = KnopfArt.TEXT) { ort = false }
                Knopf("Speichern", art = KnopfArt.HAUPT) { ort = false; korrigieren { it.copy(ort = text.trim().ifEmpty { null }) } }
            }
        }
    }
}

@Composable
private fun FotoInfoZeile(symbol: androidx.compose.ui.graphics.vector.ImageVector, titel: String, unter: String?, knopf: String? = null, onKnopf: (() -> Unit)? = null) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(symbol, null, tint = Farbe.leise, modifier = Modifier.padding(top = 2.dp).size(22.dp))
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(titel, style = Schrift.zeile, color = Farbe.text)
            unter?.let { Text(it, style = Schrift.klein, color = Farbe.leise, modifier = Modifier.padding(top = 2.dp)) }
        }
        if (knopf != null && onKnopf != null) Text(knopf, style = Schrift.klein, color = Farbe.akzent,
            modifier = Modifier.padding(start = 8.dp).antippen(form = CircleShape, onClick = onKnopf).padding(horizontal = 8.dp, vertical = 4.dp))
    }
}
