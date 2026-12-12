package de.herdenzentrale.cloud

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ── Album-Angaben von Hand: in MusicBrainz suchen oder selbst eintragen ──
// Gespeichert wird im Musikkatalog (Katalog.korrekturen); die Musikdateien selbst bleiben unverändert.

// Knopf am Ende der Albumseite
@Composable
fun AlbumInfosKnopf(a: Album, oeffnen: (Seite) -> Unit) {
    var blatt by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
        Knopf("Falsche Angaben? Infos bearbeiten", art = KnopfArt.TEXT, symbol = Symbole.Bearbeiten) { blatt = true }
    }
    if (blatt) AlbumInfosBlatt(a, oeffnen) { blatt = false }
}

@Composable
fun AlbumInfosBlatt(a: Album, oeffnen: (Seite) -> Unit, schliessen: () -> Unit) {
    val k = Musik.katalog.value ?: return
    val korr = k.korrekturen[a.schluessel]
    Blatt(schliessen) {
        BlattKopf(a.name, if (korr != null) "Von Hand korrigiert" else a.kuenstler) { Cover(k.coverVon(a.schluessel), a.name, Modifier.size(48.dp), 8.dp) }
        BlattPunkt(Symbole.Suchen, "In MusicBrainz suchen", aktiv = MusikNetz.erlaubt,
            unter = if (MusikNetz.erlaubt) "Offene Musikdatenbank: Titel, Jahr, Cover" else "Netzsuche ist in den Musik-Einstellungen aus") {
            schliessen(); oeffnen(MusikSeite.InfoSuche(a.schluessel))
        }
        BlattPunkt(Symbole.Bearbeiten, "Selbst eintragen", unter = "Album, Interpret, Jahr, Genre, Cover, Titel") {
            schliessen(); oeffnen(MusikSeite.InfoBearbeiten(a.schluessel))
        }
        if (korr != null) BlattPunkt(Symbole.Rueckgaengig, "Korrektur entfernen", unter = "Wieder die Angaben aus den Dateien") {
            schliessen()
            musikScope.launch {
                runCatching { MusikNetz.korrekturSpeichern(a.schluessel, null, emptyList()) }
                    .onSuccess { Meldungen.zeigen("Korrektur entfernt") }
                    .onFailure { Meldungen.zeigen("Nicht gespeichert: ${it.message}") }
            }
        }
    }
}

// ── In MusicBrainz suchen ──
@Composable
fun AlbumInfoSucheSeite(id: String, zurueck: () -> Unit) {
    val scope = rememberCoroutineScope()
    val k = Musik.katalog.value
    val a = k?.albumNach?.get(id) ?: run { Column { Kopfzeile("Album suchen", null, zurueck); Leer(Symbole.MusikVoll, "Nicht gefunden") }; return }
    var album by remember { mutableStateOf(a.name) }
    var kuenstler by remember { mutableStateOf(a.kuenstler.takeIf { it != "Verschiedene Interpreten" && it != "Unbekannt" } ?: "") }
    var suche by remember { mutableIntStateOf(0) }
    var treffer by remember { mutableStateOf<List<MusikNetz.MbTreffer>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var laeuft by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(suche) {
        treffer = null; problem = null
        runCatching { MusikNetz.releasesSuchen(album, kuenstler) }
            .onSuccess { treffer = it }
            .onFailure { problem = if (it is java.io.IOException) "Keine Verbindung zu MusicBrainz" else (it.message ?: "Fehler") }
    }
    fun nehmen(t: MusikNetz.MbTreffer) {
        if (laeuft != null) return
        laeuft = t.id
        scope.launch {
            runCatching { MusikNetz.releaseUebernehmen(a, t) }
                .onSuccess { korr ->
                    Meldungen.zeigen(if (korr.titel.isEmpty() && t.titelAnzahl != a.stuecke.size)
                        "Übernommen – Titelnamen nicht, die Anzahl passt nicht (${t.titelAnzahl} statt ${a.stuecke.size})" else "Übernommen: ${korr.name}")
                    zurueck()
                }
                .onFailure { Meldungen.zeigen("Nicht übernommen: ${it.message}"); laeuft = null }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Kopfzeile("Album suchen", "${a.name} · ${a.stuecke.size} Titel", zurueck) }
        item {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Feld(album, { album = it }, "Album", symbol = Symbole.MusikVoll, aktion = ImeAction.Search, onAktion = { suche++ })
                Feld(kuenstler, { kuenstler = it }, "Interpret (optional)", symbol = Symbole.Mikrofon, aktion = ImeAction.Search, onAktion = { suche++ })
                Knopf("Suchen", Modifier.fillMaxWidth(), symbol = Symbole.Suchen) { suche++ }
            }
        }
        when {
            problem != null -> item { FehlerAnzeige(problem!!) }
            treffer == null -> item { LadeZeilen(4) }
            treffer!!.isEmpty() -> item { Box(Modifier.padding(16.dp)) { Hinweis("Nichts gefunden – kürzer schreiben oder ohne Interpret versuchen.") } }
            else -> items(treffer!!, key = { it.id }) { t -> MbZeile(t, a.stuecke.size, laeuft == t.id) { nehmen(t) } }
        }
        item { Text("Daten von MusicBrainz (CC0), Cover vom Cover Art Archive.", style = Schrift.mini, color = Farbe.leise, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
    }
}

@Composable
private fun MbZeile(t: MusikNetz.MbTreffer, anzahl: Int, laeuft: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).antippen(form = RoundedCornerShape(20.dp), federn = false, onClick = onClick)
        .background(Farbe.flaeche).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        AsyncImage(t.coverAdresse, null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(64.dp).clip(RoundedCornerShape(10.dp)).background(Farbe.flaeche2))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(t.titel, style = Schrift.zeile.copy(fontWeight = FontWeight.SemiBold), color = Farbe.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(t.kuenstler, style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val passt = t.titelAnzahl == anzahl
            Text(listOfNotNull(t.jahr.takeIf { it > 0 }?.toString(), t.land.ifBlank { null }, t.art.ifBlank { null },
                "${t.titelAnzahl} Titel").joinToString(" · "), style = Schrift.klein.copy(fontWeight = if (passt) FontWeight.SemiBold else FontWeight.Normal),
                color = if (passt) Farbe.gruen else Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (laeuft) Kreisel(24.dp)
    }
}

// ── Selbst eintragen ──
@Composable
fun AlbumInfoBearbeitenSeite(id: String, zurueck: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val k = Musik.katalog.value
    val a = k?.albumNach?.get(id) ?: run { Column { Kopfzeile("Infos bearbeiten", null, zurueck); Leer(Symbole.MusikVoll, "Nicht gefunden") }; return }
    val alt = k.korrekturen[a.schluessel]
    var name by remember { mutableStateOf(a.name) }
    var kuenstler by remember { mutableStateOf(a.kuenstler) }
    var jahr by remember { mutableStateOf(a.jahr.takeIf { it > 0 }?.toString() ?: "") }
    var genre by remember { mutableStateOf(a.genre) }
    var cover by remember { mutableStateOf(k.coverVon(a.schluessel)) }
    val titel = remember { mutableStateMapOf<String, String>().apply { a.stuecke.forEach { put(it.pfad, it.titel) } } }
    val neueCover = remember { mutableStateListOf<String>() }
    var speichert by remember { mutableStateOf(false) }
    val waehler = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val kennung = withContext(Dispatchers.IO) {
                runCatching { c.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
                    ?.let { Einlesen.coverSpeichern(it, "eigen:" + a.schluessel + ":" + System.currentTimeMillis()) }
            }
            if (kennung == null) Meldungen.zeigen("Das Bild lässt sich nicht lesen") else { neueCover += kennung; cover = kennung }
        }
    }
    fun speichern() {
        speichert = true
        val roh = k.rohStuecke.filter { it.albumSchluessel == a.schluessel }.associateBy { it.pfad }
        // nur geänderte Titel merken – der Rest kommt weiter aus den Dateien
        val geaenderteTitel = titel.filter { (p, t) -> t.isNotBlank() && t.trim() != roh[p]?.titel }.mapValues { it.value.trim() }
        val korr = AlbumKorrektur(name.trim(), kuenstler.trim(), jahr.trim().toIntOrNull() ?: 0, genre.trim(),
            cover.takeIf { it != k.cover[a.schluessel] }, geaenderteTitel, alt?.mbid ?: "")
        scope.launch {
            runCatching { MusikNetz.korrekturSpeichern(a.schluessel, korr, neueCover.toList()) }
                .onSuccess { Meldungen.zeigen("Gespeichert"); zurueck() }
                .onFailure { Meldungen.zeigen("Nicht gespeichert: ${if (it is java.io.IOException) "keine Verbindung zur Cloud" else it.message}"); speichert = false }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Kopfzeile("Infos bearbeiten", a.name, zurueck) }
        item {
            Karte {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(cover, name, Modifier.size(96.dp), 14.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Cover", style = Schrift.abschnitt, color = Farbe.text)
                        Knopf("Ändern", symbol = Symbole.Bild) { waehler.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                    }
                }
            }
        }
        item {
            Karte {
                Text("Album", style = Schrift.abschnitt, color = Farbe.text)
                FeldMitName("Name", name, { name = it }, "Name des Albums")
                FeldMitName("Interpret", kuenstler, { kuenstler = it })
                FeldMitName("Jahr", jahr, { jahr = it.filter { ch -> ch.isDigit() }.take(4) }, tastatur = KeyboardType.Number)
                FeldMitName("Genre", genre, { genre = it }, "z. B. Jazz")
            }
        }
        item { AbschnittTitel("Titel") }
        itemsIndexed(a.stuecke, key = { _, s -> s.pfad }) { i, s ->
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${s.nr.takeIf { it > 0 } ?: (i + 1)}", style = Schrift.klein, color = Farbe.leise, modifier = Modifier.width(24.dp))
                Feld(titel[s.pfad] ?: "", { titel[s.pfad] = it }, s.dateiname, Modifier.weight(1f))
            }
        }
        item {
            Box(Modifier.padding(16.dp)) {
                Knopf(if (speichert) "Speichert …" else "Speichern", Modifier.fillMaxWidth(), KnopfArt.HAUPT, aktiv = !speichert, symbol = Symbole.Haken) { speichern() }
            }
        }
        item { Text("Gilt für alle, die diesen Musikordner nutzen. Die Dateien selbst bleiben unverändert.", style = Schrift.klein, color = Farbe.leise,
            modifier = Modifier.padding(horizontal = 20.dp)) }
    }
}

// ══ Künstler von Hand: Bild suchen, eigenes Bild, Name ändern ══
@Composable
fun KuenstlerInfosBlatt(ku: Kuenstler, oeffnen: (Seite) -> Unit, umbenannt: (String) -> Unit, schliessen: () -> Unit) {
    val k = Musik.katalog.value ?: return
    var bildWahl by remember { mutableStateOf(false) }
    var nameFenster by remember { mutableStateOf(false) }
    var offen by remember { mutableStateOf(true) }
    val hatBild = k.bildVon(ku) != null
    val umbenanntVorher = k.kuenstlerNamen.values.any { norm(it) == norm(ku.name) }
    fun fehler(t: Throwable) = Meldungen.zeigen("Nicht gespeichert: ${if (t is java.io.IOException) "keine Verbindung zur Cloud" else t.message}")
    VorschaubildWahl(bildWahl, hatBild, { bildWahl = false; schliessen() }, titel = "Eigenes Bild für „${ku.name}“",
        unter = "Gilt für alle, die diesen Musikordner nutzen", entfernen = "Bild entfernen", entfernenUnter = "Wird danach nicht mehr automatisch gesucht",
        speichern = { MusikNetz.kuenstlerBildAblegen(ku.name, it) }) { kennung ->
        appScope.launch {
            runCatching { MusikNetz.kuenstlerBildSetzen(ku.name, kennung) }
                .onSuccess { Meldungen.zeigen(if (kennung == null) "Bild entfernt" else "Bild gespeichert") }.onFailure { fehler(it) }
        }
    }
    if (offen) Blatt({ offen = false; if (!bildWahl && !nameFenster) schliessen() }) {
        BlattKopf(ku.name, if (umbenanntVorher) "Name von Hand geändert" else "${ku.stuecke.size} Titel") {
            Cover(k.bildVon(ku), ku.name, Modifier.size(48.dp), 24.dp, kreis = true)
        }
        BlattPunkt(Symbole.Bildsuche, "Bild suchen", aktiv = MusikNetz.erlaubt,
            unter = if (MusikNetz.erlaubt) "Wikidata und Wikimedia Commons – Treffer zum Aussuchen" else "Netzsuche ist in den Musik-Einstellungen aus") {
            offen = false; schliessen(); oeffnen(MusikSeite.KuenstlerBildS(ku.name))
        }
        BlattPunkt(Symbole.BildNeu, "Eigenes Bild", unter = "Aus der Galerie, aus Dateien oder fotografieren") { offen = false; bildWahl = true }
        if (hatBild) BlattPunkt(Symbole.Loeschen, "Bild entfernen", Farbe.rot) {
            offen = false; schliessen()
            appScope.launch { runCatching { MusikNetz.kuenstlerBildSetzen(ku.name, null) }.onSuccess { Meldungen.zeigen("Bild entfernt") }.onFailure { fehler(it) } }
        }
        BlattPunkt(Symbole.Bearbeiten, "Name ändern", unter = "Schreibweise korrigieren – gleicher Name wie ein anderer Künstler führt beide zusammen") {
            offen = false; nameFenster = true
        }
        if (umbenanntVorher) BlattPunkt(Symbole.Rueckgaengig, "Namen wie in den Dateien", unter = "Von Hand geänderten Namen zurücknehmen") {
            offen = false; schliessen()
            appScope.launch { runCatching { MusikNetz.kuenstlerNameSetzen(ku.name, null) }.onSuccess { Meldungen.zeigen("Name zurückgesetzt"); umbenannt("") }.onFailure { fehler(it) } }
        }
    }
    if (nameFenster) {
        var name by remember { mutableStateOf(ku.name) }
        val zusammen = k.kuenstler.firstOrNull { norm(it.name) == norm(name) && norm(it.name) != norm(ku.name) }
        Fenster({ nameFenster = false; schliessen() }, "Name ändern", Symbole.Mikrofon,
            "Die Dateien bleiben unverändert – der Name gilt in Sortaurus für alle, die diesen Musikordner nutzen.") {
            Feld(name, { name = it }, "Name des Künstlers", autofokus = true)
            zusammen?.let { androidx.compose.material3.Text("„${it.name}“ gibt es schon – beide werden zu einem Künstler.", style = Schrift.klein, color = Farbe.orange) }
            FensterKnoepfe {
                Knopf("Abbrechen", art = KnopfArt.TEXT) { nameFenster = false; schliessen() }
                Knopf("Speichern", art = KnopfArt.HAUPT, aktiv = name.isNotBlank() && name.trim() != ku.name) {
                    val neu = name.trim(); nameFenster = false; schliessen()
                    appScope.launch {
                        runCatching { MusikNetz.kuenstlerNameSetzen(ku.name, neu) }
                            .onSuccess { Meldungen.zeigen("Heißt jetzt „$neu“"); umbenannt(neu) }.onFailure { fehler(it) }
                    }
                }
            }
        }
    }
}

// Bildsuche: Raster mit Treffern, Antippen übernimmt
@Composable
fun KuenstlerBildSucheSeite(name: String, zurueck: () -> Unit) {
    val c = LocalContext.current
    var suche by remember { mutableStateOf(name) }
    var los by remember { mutableIntStateOf(0) }
    var treffer by remember { mutableStateOf<List<MusikNetz.BildTreffer>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var laeuft by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(los) {
        treffer = null; problem = null
        runCatching { MusikNetz.kuenstlerBilderSuchen(suche.trim()) }
            .onSuccess { treffer = it }
            .onFailure { problem = if (it is java.io.IOException) "Keine Verbindung zu Wikidata/Wikimedia" else (it.message ?: "Fehler") }
    }
    fun nehmen(t: MusikNetz.BildTreffer) {
        if (laeuft != null) return
        laeuft = t.datei
        appScope.launch {
            runCatching {
                val bytes = MusikNetz.commonsBild(t.datei)
                val kennung = withContext(Dispatchers.IO) { MusikNetz.kuenstlerBildAblegen(name, bytes) } ?: throw Exception("Das Bild lässt sich nicht lesen")
                MusikNetz.kuenstlerBildSetzen(name, kennung)
            }.onSuccess { withContext(Dispatchers.Main) { Meldungen.zeigen("Bild für „$name“ übernommen"); zurueck() } }
                .onFailure { withContext(Dispatchers.Main) { laeuft = null; Meldungen.zeigen("Nicht übernommen: ${it.message}") } }
        }
    }
    androidx.compose.foundation.lazy.grid.LazyVerticalGrid(androidx.compose.foundation.lazy.grid.GridCells.Adaptive(104.dp), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.padding(horizontal = 0.dp)) { Kopfzeile("Bild suchen", name, zurueck) }
                Feld(suche, { suche = it }, "Name", symbol = Symbole.Suchen, aktion = ImeAction.Search, onAktion = { los++ })
            }
        }
        when {
            problem != null -> item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { FehlerAnzeige(problem!!) }
            treffer == null -> item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { LadeZeilen(3) }
            treffer!!.isEmpty() -> item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                Hinweis("Nichts gefunden – anders schreiben oder ein eigenes Bild nehmen.")
            }
            else -> items(treffer!!.size, key = { treffer!![it].datei }) { i ->
                val t = treffer!![i]
                Column(Modifier.antippen(form = RoundedCornerShape(16.dp), federn = false) { nehmen(t) }) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)).background(Farbe.flaeche2), contentAlignment = Alignment.Center) {
                        AsyncImage(coil.request.ImageRequest.Builder(c).data(t.vorschau).addHeader("User-Agent", MusikNetz.AGENT).crossfade(true).build(),
                            t.titel, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        if (laeuft == t.datei) Kreisel(32.dp)
                    }
                    Text(t.titel, style = Schrift.mini, color = Farbe.leise, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp))
                }
            }
        }
        item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
            Text("Bilder von Wikimedia Commons (freie Lizenzen, meist CC BY-SA – Urheber auf der Bildseite bei Commons).", style = Schrift.mini, color = Farbe.leise,
                modifier = Modifier.padding(vertical = 8.dp))
        }
    }
}
