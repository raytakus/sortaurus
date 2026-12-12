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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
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

// ── Infos zu Filmen und Serien von Hand: anderen TMDB-Treffer wählen oder selbst eintragen ──
// Was von Hand festgelegt ist, ändert die Automatik nicht mehr (Werk.fest); bei Serien kommen neue Staffeln trotzdem dazu.

private class WerkOrt(val werk: Werk, val ordner: VideoOrdner, val staffeln: List<Int>)

private fun werkOrt(id: String, serie: Boolean): WerkOrt? {
    val b = Videos.bib
    return if (serie) b.serieNach[id]?.let { WerkOrt(it.werk, it.ordner, it.staffeln.keys.toList()) }
           else b.filmNach[id]?.let { WerkOrt(it.werk, it.ordner, emptyList()) }
}

// Knopf am Ende der Film-/Serienseite
@Composable
fun InfosKnopf(id: String, serie: Boolean, oeffnen: (Seite) -> Unit) {
    var blatt by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
        Knopf(if (serie) "Falsche Serie? Infos bearbeiten" else "Falscher Film? Infos bearbeiten", art = KnopfArt.TEXT, symbol = Symbole.Bearbeiten) { blatt = true }
    }
    if (blatt) InfosBlatt(id, serie, oeffnen) { blatt = false }
}

@Composable
fun InfosBlatt(id: String, serie: Boolean, oeffnen: (Seite) -> Unit, schliessen: () -> Unit) {
    val c = LocalContext.current
    val ort = werkOrt(id, serie) ?: return
    val w = ort.werk
    Blatt(schliessen) {
        BlattKopf(w.titel, when { w.fest -> "Von Hand festgelegt"; w.tmdb > 0 -> "Erkannt über TMDB"; else -> "Nicht erkannt – nur der Dateiname" }) {
            VBild(w.poster, w.titel, Modifier.width(48.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)))
        }
        BlattPunkt(Symbole.Suchen, "Anderen Treffer suchen", aktiv = VideoNetz.schluesselDa && Videos.einstellung("tmdb", true),
            unter = if (VideoNetz.schluesselDa) "In TMDB – wenn die App danebenlag" else "Ohne TMDB-Schlüssel nicht möglich") {
            schliessen(); oeffnen(VideoSeite.InfoSuche(id, serie))
        }
        BlattPunkt(Symbole.Bearbeiten, "Selbst eintragen", unter = "Titel, Inhalt, Genres, Altersfreigabe, Bilder") {
            schliessen(); oeffnen(VideoSeite.InfoBearbeiten(id, serie))
        }
        if (w.fest) BlattPunkt(Symbole.Abgleichen, "Wieder automatisch erkennen", unter = "Deine Angaben werden verworfen") {
            schliessen()
            musikScope.launch {
                runCatching { VideoNetz.automatisch(c.applicationContext, ort.ordner, w) }
                    .onSuccess { Meldungen.zeigen("„${w.titel}“ wird neu erkannt") }
                    .onFailure { Meldungen.zeigen("Nicht zurückgesetzt: ${it.message}") }
            }
        }
    }
}

// ── Anderen Treffer in TMDB suchen ──
@Composable
fun InfoSucheSeite(id: String, serie: Boolean, zurueck: () -> Unit) {
    val scope = rememberCoroutineScope()
    val ort = werkOrt(id, serie) ?: run { Column { Kopfzeile("Treffer suchen", null, zurueck); Leer(Symbole.Film, "Nicht gefunden") }; return }
    val w = ort.werk
    var text by remember { mutableStateOf(w.titel + if (w.jahr > 0 && !serie) " ${w.jahr}" else "") }
    var suche by remember { mutableIntStateOf(0) }
    var treffer by remember { mutableStateOf<List<VideoNetz.Treffer>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var laeuft by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(suche) {
        treffer = null; problem = null
        runCatching { VideoNetz.suchen(text, serie) }
            .onSuccess { treffer = it }
            .onFailure { problem = if (it is java.io.IOException) "Keine Verbindung zu TMDB" else (it.message ?: "Fehler") }
    }
    fun nehmen(t: VideoNetz.Treffer) {
        if (laeuft != null) return
        laeuft = t.id
        scope.launch {
            runCatching { VideoNetz.uebernehmen(ort.ordner, w, t, ort.staffeln) }
                .onSuccess { Meldungen.zeigen("Übernommen: ${it.titel}"); zurueck() }
                .onFailure { Meldungen.zeigen("Nicht übernommen: ${it.message}"); laeuft = null }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Kopfzeile(if (serie) "Serie suchen" else "Film suchen", w.titel, zurueck) }
        item {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Feld(text, { text = it }, "Titel, gern mit Jahr", symbol = Symbole.Suchen, aktion = ImeAction.Search, onAktion = { suche++ })
                Text("Tipp: ein Jahr am Ende grenzt ein, z. B. „Dune 2021“.", style = Schrift.klein, color = Farbe.leise, modifier = Modifier.padding(horizontal = 4.dp))
            }
        }
        when {
            problem != null -> item { FehlerAnzeige(problem!!) }
            treffer == null -> item { LadeZeilen(4) }
            treffer!!.isEmpty() -> item { Box(Modifier.padding(16.dp)) { Hinweis("Nichts gefunden – anders schreiben oder ohne Jahr versuchen.") } }
            else -> items(treffer!!, key = { it.id }) { t -> TrefferZeile(t, laeuft == t.id) { nehmen(t) } }
        }
        item { Text("Daten von TMDB.", style = Schrift.mini, color = Farbe.leise, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
    }
}

@Composable
private fun TrefferZeile(t: VideoNetz.Treffer, laeuft: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).antippen(form = RoundedCornerShape(20.dp), federn = false, onClick = onClick)
        .background(Farbe.flaeche).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        AsyncImage(t.posterAdresse, null, contentScale = ContentScale.Crop,
            modifier = Modifier.width(64.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).background(Farbe.flaeche2))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(t.titel, style = Schrift.zeile.copy(fontWeight = FontWeight.SemiBold), color = Farbe.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val unter = listOfNotNull(t.jahr.takeIf { it > 0 }?.toString(), t.original.takeIf { it.isNotBlank() && it != t.titel }).joinToString(" · ")
            if (unter.isNotBlank()) Text(unter, style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (t.inhalt.isNotBlank()) Text(t.inhalt, style = Schrift.klein, color = Farbe.text.copy(alpha = 0.8f), maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (laeuft) Box(Modifier.padding(top = 8.dp)) { Kreisel(24.dp) }
    }
}

// ── Selbst eintragen ──
@Composable
fun InfoBearbeitenSeite(id: String, serie: Boolean, zurueck: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val ort = werkOrt(id, serie) ?: run { Column { Kopfzeile("Infos bearbeiten", null, zurueck); Leer(Symbole.Film, "Nicht gefunden") }; return }
    val w = ort.werk
    var titel by remember { mutableStateOf(w.titel) }
    var jahr by remember { mutableStateOf(w.jahr.takeIf { it > 0 }?.toString() ?: "") }
    var slogan by remember { mutableStateOf(w.slogan) }
    var inhalt by remember { mutableStateOf(w.inhalt) }
    var genres by remember { mutableStateOf(w.genres.joinToString(", ")) }
    var regie by remember { mutableStateOf(w.regie) }
    var fsk by remember { mutableIntStateOf(w.fsk) }
    var poster by remember { mutableStateOf(w.poster) }
    var hintergrund by remember { mutableStateOf(w.hintergrund) }
    val neueBilder = remember { mutableStateListOf<String>() }
    var speichert by remember { mutableStateOf(false) }
    var bildZiel by remember { mutableStateOf("poster") }
    val waehler = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val ziel = bildZiel
        scope.launch {
            val k = kurzHash("eigen:${w.schluessel}:$ziel:${System.currentTimeMillis()}")
            val ok = withContext(Dispatchers.IO) {
                runCatching { c.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
                    ?.let { VideoEinlesen.bildSpeichern(it, k, if (ziel == "poster") 500 else 1280) } ?: false
            }
            if (!ok) { Meldungen.zeigen("Das Bild lässt sich nicht lesen"); return@launch }
            neueBilder += k
            if (ziel == "poster") poster = k else hintergrund = k
        }
    }
    fun bildWaehlen(ziel: String) { bildZiel = ziel; waehler.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    fun speichern() {
        speichert = true
        val neu = w.copy(titel = titel.trim().ifBlank { w.titel }, jahr = jahr.trim().toIntOrNull() ?: 0, slogan = slogan.trim(), inhalt = inhalt.trim(),
            genres = genres.split(',').map { it.trim() }.filter { it.isNotBlank() }.distinct(), regie = regie.trim(), fsk = fsk,
            poster = poster, hintergrund = hintergrund, fest = true)
        scope.launch {
            runCatching { VideoNetz.speichern(ort.ordner, neu, neueBilder.toList()) }
                .onSuccess { Meldungen.zeigen("Gespeichert – gilt für alle mit Zugriff auf den Ordner"); zurueck() }
                .onFailure { Meldungen.zeigen("Nicht gespeichert: ${if (it is java.io.IOException) "keine Verbindung zur Cloud" else it.message}"); speichert = false }
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Kopfzeile("Infos bearbeiten", w.titel, zurueck) }
        item {
            Karte {
                Text("Titel", style = Schrift.abschnitt, color = Farbe.text)
                FeldMitName(if (serie) "Name der Serie" else "Titel", titel, { titel = it })
                FeldMitName("Jahr", jahr, { jahr = it.filter { ch -> ch.isDigit() }.take(4) }, tastatur = KeyboardType.Number)
                FeldMitName("Slogan", slogan, { slogan = it }, "frei lassen, wenn es keinen gibt")
            }
        }
        item {
            Karte {
                Text("Worum geht es?", style = Schrift.abschnitt, color = Farbe.text)
                Feld(inhalt, { inhalt = it }, "Kurze Inhaltsangabe", mehrzeilig = true)
            }
        }
        item {
            Karte {
                Text("Genres und Regie", style = Schrift.abschnitt, color = Farbe.text)
                FeldMitName("Genres", genres, { genres = it }, "z. B. Drama, Komödie")
                FeldMitName(if (serie) "Idee / Macher" else "Regie", regie, { regie = it })
            }
        }
        item {
            Karte {
                Text("Altersfreigabe", style = Schrift.abschnitt, color = Farbe.text)
                val stufen = listOf(-1, 0, 6, 12, 16, 18)
                Segmente(stufen.map { Segment(if (it < 0) "–" else it.toString(), null, if (it < 0) "ohne Angabe" else "FSK $it") },
                    stufen.indexOf(fsk).coerceAtLeast(0), breit = true) { fsk = stufen[it] }
                Text("Zählt für den Kinderbereich. „–“ heißt: keine Angabe.", style = Schrift.klein, color = Farbe.leise)
            }
        }
        item {
            Karte {
                Text("Bilder", style = Schrift.abschnitt, color = Farbe.text)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(0.4f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        VBild(poster, titel, Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)))
                        Knopf("Poster", Modifier.fillMaxWidth(), symbol = Symbole.Bild) { bildWaehlen("poster") }
                    }
                    Column(Modifier.weight(0.6f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        VBild(hintergrund, titel, Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)))
                        Knopf("Hintergrund", Modifier.fillMaxWidth(), symbol = Symbole.Bild) { bildWaehlen("hintergrund") }
                    }
                }
                Text("Bilder kommen aus deiner Galerie und werden im Ordner in der Cloud abgelegt.", style = Schrift.klein, color = Farbe.leise)
            }
        }
        item {
            Box(Modifier.padding(horizontal = 16.dp)) {
                Knopf(if (speichert) "Speichert …" else "Speichern", Modifier.fillMaxWidth(), KnopfArt.HAUPT, aktiv = !speichert, symbol = Symbole.Haken) { speichern() }
            }
        }
    }
}
