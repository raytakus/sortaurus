package de.herdenzentrale.cloud

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ── Detailseiten: Film, Serie, Ereignis ──

// Bühne oben: großes Bild, das nach unten in den Hintergrund ausläuft; Zurück-Knopf darüber
@Composable
private fun Buehne(bild: String?, name: String, zurueck: () -> Unit, symbol: androidx.compose.ui.graphics.vector.ImageVector = Symbole.Film,
                   rechts: @Composable () -> Unit = {}) {
    Box(Modifier.fillMaxWidth()) {
        VBild(bild, name, Modifier.fillMaxWidth().aspectRatio(16f / 10f), symbol) {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.35f), 0.3f to Color.Transparent,
                0.7f to Color.Transparent, 1f to Farbe.grund)))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            RundKnopf(Symbole.Zurueck, "Zurück", hintergrund = Color.Black.copy(alpha = 0.4f), farbe = Color.White, onClick = zurueck)
            Spacer(Modifier.weight(1f))
            rechts()
        }
    }
}

@Composable
private fun Marke(text: String, betont: Boolean = false) {
    Text(text, style = Schrift.mini.copy(fontWeight = FontWeight.Bold), color = if (betont) Farbe.aufAkzentFlaeche else Farbe.leise,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(if (betont) Farbe.akzentFlaeche else Farbe.flaeche2).padding(horizontal = 7.dp, vertical = 3.dp))
}

// Jahr · Dauer · Bewertung und Marken (FSK, 4K, HDR) – bricht auf schmalen Handys um statt abzuschneiden
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun MetaZeile(teile: List<String>, marken: List<String>) {
    androidx.compose.foundation.layout.FlowRow(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        teile.forEach { Text(it, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = Farbe.leise, maxLines = 1) }
        marken.forEach { Marke(it, it.startsWith("FSK") || it == "4K" || it == "HDR") }
    }
}

@Composable
private fun Inhalt(slogan: String, text: String) {
    var offen by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 20.dp).animateContentSize().antippen(federn = false) { offen = !offen }) {
        if (slogan.isNotBlank()) Text(slogan, style = Schrift.zeile.copy(fontStyle = FontStyle.Italic), color = Farbe.text, modifier = Modifier.padding(bottom = 6.dp))
        if (text.isNotBlank()) Text(text, style = Schrift.text, color = Farbe.text.copy(alpha = 0.88f), maxLines = if (offen) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Besetzung(w: Werk, oeffnen: (Seite) -> Unit) {
    if (w.besetzung.isEmpty()) return
    Column {
        AbschnittTitel("Besetzung") { if (w.regie.isNotBlank()) Text(if (w.serie) "Idee: ${w.regie}" else "Regie: ${w.regie}", style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(w.besetzung) { p ->
                Column(Modifier.width(76.dp).antippen(form = RoundedCornerShape(12.dp)) { oeffnen(VideoSeite.Liste("person:${p.name}", p.name)) },
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    VBild(p.bild, p.name, Modifier.size(68.dp).clip(CircleShape), Symbole.Konto)
                    Text(p.name, style = Schrift.mini.copy(fontWeight = FontWeight.SemiBold), color = Farbe.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp))
                    Text(p.rolle, style = Schrift.mini, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

// Technische Angaben einer Datei (ausklappbar wäre zu viel – kurz und lesbar)
@Composable
private fun Technik(d: VideoDatei, titel: String) {
    Karte {
        Text(titel, style = Schrift.abschnitt, color = Farbe.text)
        Text(listOfNotNull(d.aufloesung.ifBlank { null }, d.vcodec.ifBlank { null }, if (d.hdr) "HDR" else null, groesseText(d.groesse),
            d.dauer.takeIf { it > 0 }?.let { Videos.dauerText(it) }, d.bitrate.takeIf { it > 0 }?.let { "%.1f Mbit/s".format(it / 1_000_000.0).replace('.', ',') }).joinToString(" · "),
            style = Schrift.klein, color = Farbe.leise)
        d.tonspuren.takeIf { it.isNotEmpty() }?.let { l ->
            Text("Ton: " + l.joinToString(", ") { listOfNotNull(Videos.sprachName(it.sprache), it.codec, kanalText(it.kanaele)).joinToString(" ") }, style = Schrift.klein, color = Farbe.text)
        }
        val ut = d.untertitelSpuren.map { Videos.sprachName(it.sprache) + if (it.titel.isNotBlank()) " (${it.titel})" else "" } +
            d.untertitel.map { it.substringAfterLast('/') }
        if (ut.isNotEmpty()) Text("Untertitel: " + ut.joinToString(", "), style = Schrift.klein, color = Farbe.text)
        Text(d.name, style = Schrift.mini, color = Farbe.leise, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

private fun kanalText(k: Int) = when (k) { 0 -> null; 1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> "$k Kanäle" }

private fun fskMarke(w: Werk) = w.fsk.takeIf { it >= 0 }?.let { "FSK $it" }

@Composable
private fun DetailWerkzeug(symbol: androidx.compose.ui.graphics.vector.ImageVector, text: String, farbe: Color = Farbe.text, onClick: () -> Unit) {
    Column(Modifier.width(84.dp).antippen(form = RoundedCornerShape(14.dp), onClick = onClick).padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(symbol, null, tint = farbe, modifier = Modifier.size(24.dp))
        Text(text, style = Schrift.mini.copy(fontWeight = FontWeight.SemiBold), color = farbe, maxLines = 1, modifier = Modifier.padding(top = 4.dp))
    }
}

// Aufs Handy laden: Original oder klein (das Handy rechnet beim Laden um)
@Composable
fun LadenBlatt(d: VideoDatei, titel: String, schliessen: () -> Unit) {
    val c = LocalContext.current
    val erlaubnis = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    fun start(klein: Boolean) {
        if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(c, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) erlaubnis.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        VideoLaden.hinzufuegen(c, d, titel, klein)
        Meldungen.zeigen(if (klein) "Wird klein gerechnet und geladen – siehe Benachrichtigung" else "Wird geladen – siehe Benachrichtigung")
        schliessen()
    }
    val frei = remember { runCatching { android.os.StatFs(VideoLaden.ordner(c).path).availableBytes }.getOrDefault(-1L) }
    Blatt(schliessen) {
        if (VideoLaden.istGeladen(d)) {
            val f = VideoLaden.fertig[d.schluessel]
            BlattKopf("Auf dem Handy", titel + (f?.let { " · " + groesseText(it.groesse) + if (it.klein) " · klein" else "" } ?: "")) { NeuKachel(Symbole.OfflineVoll, 52.dp) }
            BlattPunkt(Symbole.Loeschen, "Vom Handy löschen", Farbe.rot) { VideoLaden.entfernen(c, d); schliessen() }
            return@Blatt
        }
        if (VideoLaden.laeuft(d)) {
            BlattKopf("Wird geladen", "$titel · ${((VideoLaden.fortschritt[d.schluessel] ?: 0f) * 100).toInt()} %") { NeuKachel(Symbole.Herunterladen, 52.dp) }
            BlattPunkt(Symbole.Schliessen, "Abbrechen", Farbe.rot) { VideoLaden.abbrechen(d); schliessen() }
            return@Blatt
        }
        BlattKopf("Aufs Handy laden", titel + if (frei > 0) " · frei: ${groesseText(frei)}" else "") { NeuKachel(Symbole.Herunterladen, 52.dp) }
        BlattPunkt(Symbole.Herunterladen, "Originalfassung", unter = listOfNotNull(groesseText(d.groesse), d.aufloesung.ifBlank { null }, "beste Qualität").joinToString(" · ")) { start(false) }
        BlattPunkt(Symbole.Handy, "Klein für unterwegs", unter = "ca. ${groesseText(VideoLaden.kleinGroesse(d))} · 720p · das Handy rechnet beim Laden um – am besten am Ladekabel") { start(true) }
    }
}

@Composable
private fun LadenWerkzeug(d: VideoDatei, oeffnen: () -> Unit) {
    val anteil = VideoLaden.fortschritt[d.schluessel]
    when {
        VideoLaden.istGeladen(d) -> DetailWerkzeug(Symbole.OfflineVoll, "Auf Handy", Farbe.gruen, oeffnen)
        anteil != null -> DetailWerkzeug(Symbole.Herunterladen, "${(anteil * 100).toInt()} %", Farbe.akzent, oeffnen)
        else -> DetailWerkzeug(Symbole.Herunterladen, "Laden", onClick = oeffnen)
    }
}

// ── Film ──
@Composable
fun FilmSeite(id: String, oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val c = LocalContext.current
    val b = Videos.bib
    val f = b.filmNach[id] ?: run { Column { Kopfzeile("Film", null, zurueck); Leer(Symbole.Film, "Nicht gefunden", "Der Film ist nicht mehr da.") }; return }
    val w = f.werk
    val d = f.datei
    val stelle = VideoNutzer.startStelle(d)
    var fernseher by remember { mutableStateOf(false) }
    var laden by remember { mutableStateOf(false) }
    var dateiBlatt by remember { mutableStateOf(false) }
    LaunchedEffect(d.schluessel) { VideoCache.anwaermen(c, d, stelle) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Buehne(bildVon(f), w.titel, zurueck) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(w.titel, style = Schrift.anzeige.copy(fontSize = 28.sp, lineHeight = 33.sp), color = Farbe.text, modifier = Modifier.padding(horizontal = 20.dp))
                MetaZeile(listOfNotNull(w.jahr.takeIf { it > 0 }?.toString(), (w.laufzeit.takeIf { it > 0 }?.let { it * 60_000L } ?: d.dauer.takeIf { it > 0 })?.let { Videos.dauerText(it) },
                    w.bewertung.takeIf { it > 0 }?.let { "★ " + "%.1f".format(it).replace('.', ',') }),
                    listOfNotNull(fskMarke(w), d.aufloesung.ifBlank { null }, if (d.hdr) "HDR" else null))
                if (w.genres.isNotEmpty()) Text(w.genres.joinToString(" · "), style = Schrift.klein, color = Farbe.leise, modifier = Modifier.padding(horizontal = 20.dp))
            }
        }
        item {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Knopf(if (stelle > 0) "Weiterschauen · noch ${Videos.dauerText(maxOf(0, (d.dauer.takeIf { it > 0 } ?: (w.laufzeit * 60_000L)) - stelle))}" else "Abspielen",
                    Modifier.fillMaxWidth(), KnopfArt.HAUPT, symbol = Symbole.Abspielen) { VideoStarten.film(c, f) }
                if (stelle > 0) Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(4.dp).clip(CircleShape).background(Farbe.flaeche2)) {
                    Box(Modifier.fillMaxWidth(VideoNutzer.fortschritt(d)).height(4.dp).background(Farbe.akzent))
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                if (stelle > 0) DetailWerkzeug(Symbole.VonVorn, "Von vorn") { VideoStarten.film(c, f, vonVorn = true) }
                if (w.trailer.isNotBlank()) DetailWerkzeug(Symbole.Trailer, "Trailer") {
                    runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=${w.trailer}"))) }
                }
                val gesehen = f.versionen.any { VideoNutzer.istGesehen(it) }
                DetailWerkzeug(if (gesehen) Symbole.Gesehen else Symbole.Vorschau, if (gesehen) "Gesehen" else "Als gesehen", if (gesehen) Farbe.gruen else Farbe.text) {
                    VideoNutzer.gesehenSetzen(f.versionen, !gesehen)
                }
                LadenWerkzeug(d) { laden = true }
                DetailWerkzeug(Symbole.Fernseher, "Fernseher") { fernseher = true }
                if (!Kinder.aktiv) DetailWerkzeug(Symbole.OrdnerOffen, "Datei") { dateiBlatt = true }
            }
        }
        item { Inhalt(w.slogan, w.inhalt) }
        item { Besetzung(w, oeffnen) }
        b.reihen[w.reihe]?.filter { it.werk.schluessel != w.schluessel && Videos.erlaubt(it.werk) }?.takeIf { it.isNotEmpty() }?.let { reihe ->
            item { VReihe("Mehr aus „${w.reihe}“") { items(reihe, key = { it.werk.schluessel }) { x -> WerkPoster(x.werk, b, oeffnen) } } }
        }
        val aehnlich = (b.filme.map { it.werk } + b.serien.map { it.werk }).filter { it.schluessel != w.schluessel && Videos.erlaubt(it) && it.genres.any { g -> g in w.genres } }
            .sortedByDescending { x -> x.genres.count { it in w.genres } }.take(15)
        if (aehnlich.size >= 2) item { VReihe("Ähnliche Titel") { items(aehnlich, key = { it.schluessel }) { x -> WerkPoster(x, b, oeffnen) } } }
        f.versionen.forEachIndexed { i, v -> item(key = "technik:$i") { Technik(v, if (f.versionen.size > 1) "Fassung ${i + 1}" else "Datei") } }
        item(key = "infos") { InfosKnopf(id, false, oeffnen) }
    }
    if (fernseher) FernseherBlatt { fernseher = false }
    if (laden) LadenBlatt(d, w.titel) { laden = false }
    if (dateiBlatt) VideoDateiBlatt(d, w.titel) { dateiBlatt = false }
}

// Die Datei hinter einem Video: verschieben/kopieren (Untertitel daneben ziehen mit) oder in „Dateien“ zeigen
@Composable
fun VideoDateiBlatt(d: VideoDatei, titel: String, schliessen: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val repoName = Videos.ordner.firstOrNull { it.repo == d.repo }?.repoName ?: ""
    val objekte = (listOf(d.pfad) + d.untertitel).distinct().map { Objekt(d.repo, repoName, it, false) }
    val mit = if (d.untertitel.isEmpty()) null else "mit ${d.untertitel.size} ${if (d.untertitel.size == 1) "Untertitel" else "Untertiteln"}"
    Blatt(schliessen) {
        BlattKopf(titel, ortText(repoName, d.pfad.substringBeforeLast('/').ifEmpty { "/" })) { TypKachel(Art.VIDEO) }
        BlattPunkt(Symbole.Verschieben, "Verschieben nach …", unter = mit) { schliessen(); DateiAktionen.zielWahl.value = DateiAktionen.ZielAuftrag(objekte, true) }
        BlattPunkt(Symbole.Kopieren, "Kopieren nach …", unter = mit) { schliessen(); DateiAktionen.zielWahl.value = DateiAktionen.ZielAuftrag(objekte, false) }
        BlattPunkt(Symbole.OrdnerOffen, "Im Ordner zeigen", unter = d.pfad.substringAfterLast('/')) { schliessen(); Auftraege.imOrdnerZeigen(d.repo, d.pfad) }
        BlattPunkt(Symbole.Teilen, "Datei senden", unter = "Mail, Messenger … – große Filme lieber als Freigabelink") { schliessen(); DateiAktionen.teilen(ctx, listOf(Objekt(d.repo, repoName, d.pfad, false))) }
    }
}

// ── Serie ──
@Composable
fun SerieSeite(id: String, oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val c = LocalContext.current
    val b = Videos.bib
    val s = b.serieNach[id] ?: run { Column { Kopfzeile("Serie", null, zurueck); Leer(Symbole.Fernseher, "Nicht gefunden", "Die Serie ist nicht mehr da.") }; return }
    val w = s.werk
    val naechste = VideoNutzer.naechsteFolge(s)
    val nummern = s.staffeln.keys.toList()
    var staffel by remember(id) { mutableIntStateOf(naechste?.staffel ?: nummern.first()) }
    var menue by remember { mutableStateOf<Folge?>(null) }
    var laden by remember { mutableStateOf<Folge?>(null) }
    var dateiFolge by remember { mutableStateOf<Folge?>(null) }
    var fernseher by remember { mutableStateOf(false) }
    LaunchedEffect(naechste?.datei?.schluessel) { naechste?.let { VideoCache.anwaermen(c, it.datei, VideoNutzer.startStelle(it.datei)) } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Buehne(bildVon(s), w.titel, zurueck, Symbole.Fernseher) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(w.titel, style = Schrift.anzeige.copy(fontSize = 28.sp, lineHeight = 33.sp), color = Farbe.text, modifier = Modifier.padding(horizontal = 20.dp))
                MetaZeile(listOfNotNull(w.jahr.takeIf { it > 0 }?.toString(), if (nummern.size == 1) "1 Staffel" else "${nummern.size} Staffeln", "${s.folgen.size} Folgen",
                    w.bewertung.takeIf { it > 0 }?.let { "★ " + "%.1f".format(it).replace('.', ',') }), listOfNotNull(fskMarke(w)))
                if (w.genres.isNotEmpty()) Text(w.genres.joinToString(" · "), style = Schrift.klein, color = Farbe.leise, modifier = Modifier.padding(horizontal = 20.dp))
            }
        }
        naechste?.let { n ->
            item {
                val stelle = VideoNutzer.startStelle(n.datei)
                Knopf(if (stelle > 0) "Weiter: ${n.kurz}" else if (n == s.folgen.first()) "Abspielen: ${n.kurz}" else "Nächste: ${n.kurz}",
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp), KnopfArt.HAUPT, symbol = Symbole.Abspielen) { VideoStarten.serie(c, s, n) }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                if (w.trailer.isNotBlank()) DetailWerkzeug(Symbole.Trailer, "Trailer") {
                    runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=${w.trailer}"))) }
                }
                DetailWerkzeug(Symbole.VonVorn, "Von vorn") { VideoStarten.serie(c, s, s.folgen.first(), vonVorn = true) }
                DetailWerkzeug(Symbole.Fernseher, "Fernseher") { fernseher = true }
            }
        }
        item { Inhalt(w.slogan, w.inhalt) }
        item { Besetzung(w, oeffnen) }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                items(nummern) { nr -> Chip(w.staffeln[nr]?.name?.takeIf { it.isNotBlank() } ?: "Staffel $nr", gewaehlt = nr == staffel, onClick = { staffel = nr }) }
            }
        }
        val folgen = s.staffeln[staffel].orEmpty()
        items(folgen, key = { "${it.staffel}:${it.nr}:${it.datei.pfad}" }) { f -> FolgeZeile(f, f == naechste, { VideoStarten.serie(c, s, f) }) { menue = f } }
        item(key = "infos") { InfosKnopf(id, true, oeffnen) }
    }
    menue?.let { f ->
        Blatt({ menue = null }) {
            BlattKopf(f.titel, "${w.titel} · ${f.kurz}") { VBild(f.info?.bild ?: f.datei.bild, f.titel, Modifier.width(80.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp))) }
            BlattPunkt(Symbole.Abspielen, "Abspielen") { menue = null; VideoStarten.serie(c, s, f) }
            if (VideoNutzer.startStelle(f.datei) > 0) BlattPunkt(Symbole.VonVorn, "Von vorn abspielen") { menue = null; VideoStarten.serie(c, s, f, vonVorn = true) }
            val gesehen = VideoNutzer.istGesehen(f.datei)
            BlattPunkt(if (gesehen) Symbole.Ungesehen else Symbole.Gesehen, if (gesehen) "Als ungesehen markieren" else "Als gesehen markieren") {
                VideoNutzer.gesehenSetzen(listOf(f.datei), !gesehen); menue = null
            }
            BlattPunkt(Symbole.Haken, "Bis hier alles gesehen", unter = "Alle Folgen davor und diese") {
                VideoNutzer.gesehenSetzen(s.folgen.take(s.folgen.indexOf(f) + 1).map { it.datei }, true); menue = null
            }
            BlattPunkt(if (VideoLaden.istGeladen(f.datei)) Symbole.OfflineVoll else Symbole.Herunterladen,
                if (VideoLaden.istGeladen(f.datei)) "Auf dem Handy" else "Aufs Handy laden") { menue = null; laden = f }
            if (!Kinder.aktiv) BlattPunkt(Symbole.OrdnerOffen, "Datei …", unter = "Verschieben, kopieren, im Ordner zeigen") { menue = null; dateiFolge = f }
        }
    }
    dateiFolge?.let { f -> VideoDateiBlatt(f.datei, "${w.titel} · ${f.kurz}") { dateiFolge = null } }
    laden?.let { f -> LadenBlatt(f.datei, "${w.titel} · ${f.kurz}") { laden = null } }
    if (fernseher) FernseherBlatt { fernseher = false }
}

@Composable
private fun FolgeZeile(f: Folge, naechste: Boolean, abspielen: () -> Unit, menue: () -> Unit) {
    val gesehen = VideoNutzer.istGesehen(f.datei)
    Column(Modifier.fillMaxWidth().antippen(federn = false, lang = menue, onClick = abspielen).padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            VBild(f.info?.bild ?: f.datei.bild, f.titel, Modifier.width(132.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)), Symbole.Fernseher) {
                Box(Modifier.size(34.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                    Icon(Symbole.Abspielen, null, tint = Color.White, modifier = Modifier.size(20.dp))
                }
                Fortschritt(if (gesehen) 0f else VideoNutzer.fortschritt(f.datei))
            }
            Column(Modifier.weight(1f)) {
                Text("${f.nr}" + (if (f.bis > f.nr) "–${f.bis}" else "") + ". " + f.titel, style = Schrift.zeile.copy(fontWeight = FontWeight.SemiBold),
                    color = if (naechste) Farbe.akzent else Farbe.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (gesehen) Icon(Symbole.Gesehen, "gesehen", tint = Farbe.gruen, modifier = Modifier.size(14.dp))
                    if (VideoLaden.istGeladen(f.datei)) Icon(Symbole.OfflineVoll, "auf dem Handy", tint = Farbe.akzent, modifier = Modifier.size(14.dp))
                    VideoLaden.fortschritt[f.datei.schluessel]?.let { Text("${(it * 100).toInt()} %", style = Schrift.klein, color = Farbe.akzent) }
                    Text(listOfNotNull((f.datei.dauer.takeIf { it > 0 } ?: f.info?.laufzeit?.takeIf { it > 0 }?.let { it * 60_000L })?.let { Videos.dauerText(it) },
                        f.datei.aufloesung.ifBlank { null }).joinToString(" · "), style = Schrift.klein, color = Farbe.leise)
                }
            }
        }
        f.info?.inhalt?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = Schrift.klein, color = Farbe.leise, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

// ── Ereignis (Erinnerungen) ──
@Composable
fun EreignisSeite(id: String, oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val c = LocalContext.current
    val e = Videos.bib.ereignisNach[id] ?: run { Column { Kopfzeile("Erinnerung", null, zurueck); Leer(Symbole.Erinnerungen, "Nicht gefunden", "Diese Erinnerung ist nicht mehr da.") }; return }
    var bearbeiten by remember { mutableStateOf(false) }
    var clipMenue by remember { mutableStateOf<Int?>(null) }
    var dateiClip by remember { mutableStateOf<VideoDatei?>(null) }
    LaunchedEffect(e.id) { e.clips.firstOrNull()?.let { VideoCache.anwaermen(c, it) } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Buehne(e.titelbild?.bild, e.titel, zurueck, Symbole.Erinnerungen) {
                    RundKnopf(Symbole.Bearbeiten, "Bearbeiten", hintergrund = Color.Black.copy(alpha = 0.4f), farbe = Color.White) { bearbeiten = true }
                }
                Text(e.titel, style = Schrift.anzeige.copy(fontSize = 28.sp, lineHeight = 33.sp), color = Farbe.text, modifier = Modifier.padding(horizontal = 20.dp))
                MetaZeile(listOfNotNull(VideoBibliothek.zeitraumText(e.von, e.bis), e.ort.takeIf { it != e.titel }), emptyList())
                Text((if (e.clips.size == 1) "1 Video" else "${e.clips.size} Videos") + " · " + Videos.dauerText(e.dauer), style = Schrift.klein, color = Farbe.leise,
                    modifier = Modifier.padding(horizontal = 20.dp))
                if (e.text.isNotBlank()) Text(e.text, style = Schrift.text, color = Farbe.text, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
                Knopf("Als Film abspielen", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), KnopfArt.HAUPT, symbol = Symbole.FilmAb) { VideoStarten.ereignis(c, e) }
                AbschnittTitel("Alle Videos")
            }
        }
        // je zwei nebeneinander
        items(e.clips.indices.chunked(2), key = { it.first() }) { paar ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                paar.forEach { i -> ClipKarte(e, i, Modifier.weight(1f), { VideoStarten.ereignis(c, e, i) }) { clipMenue = i } }
                if (paar.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
    if (bearbeiten) EreignisBearbeiten(e) { bearbeiten = false }
    clipMenue?.let { i ->
        val d = e.clips[i]
        Blatt({ clipMenue = null }) {
            BlattKopf(d.name, VideoBibliothek.zeitraumText(d.zeit, d.zeit)) { VBild(d.bild, d.name, Modifier.width(80.dp).aspectRatio(16f / 10f).clip(RoundedCornerShape(8.dp))) }
            BlattPunkt(Symbole.Abspielen, "Nur dieses Video") { clipMenue = null; VideoAuftrag.starten(c, listOf(VideoAuftrag.Eintrag(d, e.titel, d.name, e.id)), startMs = 0) }
            BlattPunkt(Symbole.FilmAb, "Ab hier als Film") { clipMenue = null; VideoStarten.ereignis(c, e, i) }
            BlattPunkt(Symbole.Bild, "Als Titelbild verwenden") {
                clipMenue = null
                val k = Videos.kataloge[e.ordner.schluessel]?.ereignisse?.get(e.id) ?: EreignisInfo()
                VideoEinlesen.ereignisAendern(e, k.copy(titelbild = d.pfad))
            }
            if (!Kinder.aktiv) BlattPunkt(Symbole.OrdnerOffen, "Datei …", unter = "Verschieben, kopieren, im Ordner zeigen") { clipMenue = null; dateiClip = d }
        }
    }
    dateiClip?.let { d -> VideoDateiBlatt(d, d.name) { dateiClip = null } }
}

@Composable
private fun ClipKarte(e: Ereignis, i: Int, modifier: Modifier, abspielen: () -> Unit, menue: () -> Unit) {
    val d = e.clips[i]
    VBild(d.bild, d.name, modifier.aspectRatio(16f / 10f).clip(RoundedCornerShape(14.dp)).antippen(form = RoundedCornerShape(14.dp), lang = menue, onClick = abspielen), Symbole.Erinnerungen) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.6f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.6f))))
        Text(java.text.SimpleDateFormat("d. MMM · HH:mm", java.util.Locale.GERMANY).format(java.util.Date(d.zeit)), color = Color.White,
            style = Schrift.mini.copy(fontWeight = FontWeight.SemiBold), modifier = Modifier.align(Alignment.BottomStart).padding(8.dp))
        if (d.dauer > 0) Text(zeitText(d.dauer), color = Color.White, style = Schrift.mini.copy(fontWeight = FontWeight.Bold),
            modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(RoundedCornerShape(5.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 5.dp, vertical = 1.dp))
        if (d.hochkant) Icon(Symbole.Handy, "hochkant", tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).size(16.dp))
        if (e.titelbild?.pfad == d.pfad && e.clips.size > 1) Text("Titelbild", color = Color.White, style = Schrift.mini.copy(fontWeight = FontWeight.Bold),
            modifier = Modifier.align(Alignment.TopStart).padding(8.dp).clip(RoundedCornerShape(5.dp)).background(Farbe.akzent).padding(horizontal = 6.dp, vertical = 2.dp))
    }
}

@Composable
private fun EreignisBearbeiten(e: Ereignis, schliessen: () -> Unit) {
    val alt = Videos.kataloge[e.ordner.schluessel]?.ereignisse?.get(e.id) ?: EreignisInfo()
    var titel by remember { mutableStateOf(if (e.eigenerTitel) e.titel else "") }
    var text by remember { mutableStateOf(e.text) }
    Fenster(schliessen, "Erinnerung bearbeiten", Symbole.Bearbeiten, "Gilt auf allen Geräten, die diesen Ordner nutzen.") {
        Feld(titel, { titel = it }, e.titel, aktion = ImeAction.Next, autofokus = true)
        Feld(text, { text = it }, "Ein paar Worte dazu (optional)", aktion = ImeAction.Done)
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT, onClick = schliessen)
            Knopf("Speichern", art = KnopfArt.HAUPT) {
                VideoEinlesen.ereignisAendern(e, alt.copy(titel = titel.trim(), text = text.trim()))
                if (!(Videos.kataloge[e.ordner.schluessel]?.schreibbar ?: true)) Meldungen.zeigen("Nur auf diesem Handy gespeichert – der Ordner ist schreibgeschützt")
                schliessen()
            }
        }
    }
}
