package de.herdenzentrale.cloud

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

// ── Schnellzugriff: angepinnte Ordner/Bibliotheken (Dateien), angepinnte Sammlungen, Favoriten (Dateien und Ordner) ──
// Angepinntes steht unten über der Leiste (daumennah) und lässt sich nach links wegschieben; dann bleibt eine Lasche.
// Favoriten sind ein eigener Bereich – nur ein Schnellzugriff, nicht offline. Alles gilt für dieses Handy (Merker).

data class Merkpunkt(val repo: String, val repoName: String, val pfad: String, val ordner: Boolean, val titel: String) {
    val schluessel get() = "$repo:$pfad"
    fun json(): JSONObject = JSONObject().put("r", repo).put("n", repoName).put("p", pfad).put("o", ordner).put("t", titel)
    fun objekt() = Objekt(repo, repoName, pfad, ordner)
    companion object {
        fun aus(o: JSONObject) = Merkpunkt(o.getString("r"), o.optString("n"), o.getString("p"), o.optBoolean("o"), o.optString("t"))
        fun von(z: Ziel) = Merkpunkt(z.repo, z.repoName, z.pfad, z.ordner, z.name)
    }
}

object Schnellzugriff {
    private fun lesen(k: String): List<Merkpunkt> = runCatching {
        JSONArray(Merker.text(k, "[]")).let { a -> (0 until a.length()).map { Merkpunkt.aus(a.getJSONObject(it)) } }
    }.getOrDefault(emptyList())
    private fun schreiben(k: String, l: List<Merkpunkt>) = Merker.setzen(k, JSONArray().apply { l.forEach { put(it.json()) } }.toString())

    // Angepinnte Ordner und Bibliotheken (Dateien)
    fun pins(): List<Merkpunkt> = lesen("pins:dateien")
    fun istPin(repo: String, pfad: String) = pins().any { it.repo == repo && it.pfad == pfad }
    fun pinUmschalten(m: Merkpunkt): Boolean {
        val l = pins()
        return if (l.any { it.schluessel == m.schluessel }) { schreiben("pins:dateien", l.filterNot { it.schluessel == m.schluessel }); false }
        else { schreiben("pins:dateien", l + m); Merker.setzen("pins-weg:dateien", "0"); true }
    }
    fun pinsSetzen(l: List<Merkpunkt>) = schreiben("pins:dateien", l)

    // Angepinnte Sammlungen (Kennungen)
    fun sammlungsPins(): List<String> = Merker.text("pins:sammlungen", "").split(',').filter { it.isNotBlank() }
    fun sammlungsPinUmschalten(id: String): Boolean {
        val l = sammlungsPins()
        val an = id !in l
        Merker.setzen("pins:sammlungen", (if (an) l + id else l - id).joinToString(","))
        if (an) Merker.setzen("pins-weg:sammlungen", "0")
        return an
    }
    fun sammlungsPinsSetzen(l: List<String>) = Merker.setzen("pins:sammlungen", l.joinToString(","))

    // Favoriten: häufig genutzte Dateien und Ordner aus allen Clouds
    fun favoriten(): List<Merkpunkt> = lesen("favoriten")
    fun istFavorit(repo: String, pfad: String) = favoriten().any { it.repo == repo && it.pfad == pfad }
    fun favoritUmschalten(m: Merkpunkt): Boolean {
        val l = favoriten()
        return if (l.any { it.schluessel == m.schluessel }) { schreiben("favoriten", l.filterNot { it.schluessel == m.schluessel }); false }
        else { schreiben("favoriten", listOf(m) + l); true }
    }
    fun favoritenSetzen(l: List<Merkpunkt>) = schreiben("favoriten", l)

    // Leiste weggeschoben? (je Bereich)
    fun weg(bereich: String) = Merker.text("pins-weg:$bereich", "0") == "1"
    fun wegSetzen(bereich: String, w: Boolean) = Merker.setzen("pins-weg:$bereich", if (w) "1" else "0")
    // Wie viel Platz die Leiste unten braucht (für Listenende und „Neu“-Knopf)
    fun hoehe(bereich: String, anzahl: Int): Dp = if (anzahl == 0 || weg(bereich)) 0.dp else 150.dp
}

class LeistenEintrag(val schluessel: String, val titel: String, val kachel: @Composable () -> Unit, val oeffnen: () -> Unit)

// Die Leiste „Angepinnt“ unten im Bereich. Wischen nach links (oder Griff antippen) schiebt sie weg; dann bleibt links eine Lasche –
// eingerückt um die Gestenzone des Systems, damit sie nicht die Zurück-Geste auslöst. Antippen der Lasche holt sie zurück.
@Composable
fun AngepinntLeiste(bereich: String, eintraege: List<LeistenEintrag>, modifier: Modifier = Modifier, bearbeiten: () -> Unit) {
    if (eintraege.isEmpty()) return
    val scope = rememberCoroutineScope()
    val weg = Schnellzugriff.weg(bereich)
    val dichte = LocalDensity.current
    val gesten = WindowInsets.systemGestures.asPaddingValues().calculateLeftPadding(LocalLayoutDirection.current)
    val rand = maxOf(gesten, 16.dp) + 8.dp
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val breitePx = with(dichte) { maxWidth.toPx() }
        val versatz = remember { Animatable(if (weg) -breitePx else 0f) }
        LaunchedEffect(weg) { versatz.animateTo(if (weg) -breitePx else 0f, tween(260)) }
        fun wegschieben(w: Boolean) { Schnellzugriff.wegSetzen(bereich, w) }
        // Lasche (sichtbar, sobald die Leiste weg ist)
        if (weg || versatz.value < -breitePx * 0.6f) {
            Column(Modifier.align(Alignment.BottomStart).padding(start = rand, bottom = 16.dp).clip(RoundedCornerShape(22.dp)).background(Farbe.flaeche)
                .antippen(form = RoundedCornerShape(22.dp)) { wegschieben(false) }.padding(horizontal = 8.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(34.dp).clip(CircleShape).background(Farbe.akzentFlaeche), contentAlignment = Alignment.Center) {
                    Icon(Symbole.Anheften, "Angepinnt zeigen", tint = Farbe.aufAkzentFlaeche, modifier = Modifier.size(18.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.width(4.dp).height(26.dp).clip(CircleShape).background(Farbe.leise))
                    Box(Modifier.width(4.dp).height(26.dp).clip(CircleShape).background(Farbe.leise))
                }
            }
        }
        if (!weg || versatz.value > -breitePx) {
            Column(Modifier.offset { IntOffset(versatz.value.roundToInt(), 0) }.fillMaxWidth().background(Farbe.flaeche)
                .pointerInput(bereich) {
                    var summe = 0f
                    detectHorizontalDragGestures(onDragStart = { summe = 0f }, onDragEnd = {
                        scope.launch { if (summe < -size.width * 0.25f) wegschieben(true) else versatz.animateTo(0f, tween(180)) }
                    }) { ch, d ->
                        summe += d
                        if (summe < 0) { ch.consume(); scope.launch { versatz.snapTo(summe) } }
                    }
                }) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(Farbe.flaeche2))
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Angepinnt", style = Schrift.abschnitt.copy(fontSize = 16.sp), color = Farbe.text, modifier = Modifier.weight(1f))
                    Knopf("Bearbeiten", art = KnopfArt.TEXT, onClick = bearbeiten)
                    // Griff: antippen schiebt nach links weg
                    Box(Modifier.size(44.dp).clip(CircleShape).antippen(form = CircleShape) { wegschieben(true) }, contentAlignment = Alignment.Center) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(Modifier.width(4.dp).height(22.dp).clip(CircleShape).background(Farbe.leise))
                            Box(Modifier.width(4.dp).height(22.dp).clip(CircleShape).background(Farbe.leise))
                        }
                    }
                }
                LazyRow(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(eintraege, key = { it.schluessel }) { e ->
                        Column(Modifier.width(72.dp).clip(RoundedCornerShape(16.dp)).antippen(form = RoundedCornerShape(16.dp), onClick = e.oeffnen),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.size(60.dp), contentAlignment = Alignment.Center) { e.kachel() }
                            Text(e.titel, style = Schrift.mini.copy(fontWeight = FontWeight.SemiBold), color = Farbe.text, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }
            }
        }
    }
}

// Runde Kachel in App-Farben (Symbol hell auf Violett), optional mit Anbieter-Abzeichen
@Composable
fun RundKachel(symbol: androidx.compose.ui.graphics.vector.ImageVector, anbieter: Anbieter? = null) {
    Box(Modifier.size(60.dp)) {
        Box(Modifier.size(56.dp).clip(CircleShape).background(Farbe.akzentFlaeche).align(Alignment.Center), contentAlignment = Alignment.Center) {
            Icon(symbol, null, tint = Farbe.aufAkzentFlaeche, modifier = Modifier.size(26.dp))
        }
        anbieter?.let { Box(Modifier.align(Alignment.BottomEnd)) { AnbieterAbzeichen(it, 24.dp) } }
    }
}

// Angepinnte Ordner/Bibliotheken bearbeiten: Reihenfolge (nach vorn) und lösen
@Composable
fun PinsBearbeiten(titel: String, namen: List<String>, schliessen: () -> Unit, nachVorn: (Int) -> Unit, loesen: (Int) -> Unit) {
    Blatt(schliessen, scrollen = false) {
        BlattKopf(titel, "Reihenfolge ändern oder lösen") { NeuKachel(Symbole.Anheften) }
        LazyColumn(Modifier.padding(bottom = 16.dp)) {
            itemsIndexed(namen) { i, n ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(n, style = Schrift.zeile, color = Farbe.text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (i > 0) RundKnopf(Symbole.Hoch, "Nach vorn", farbe = Farbe.leise) { nachVorn(i) }
                    RundKnopf(Symbole.Schliessen, "Lösen", farbe = Farbe.rot) { loesen(i) }
                }
            }
        }
    }
}

// ── Bereich „Favoriten“: häufig genutzte Dateien und Ordner aus allen Clouds (nicht offline – nur Schnellzugriff) ──
@Composable
fun FavoritenSeite(oeffnen: (Seite) -> Unit, menue: (Ziel) -> Unit) {
    val l = Schnellzugriff.favoriten()
    var bearbeiten by remember { mutableStateOf(false) }
    fun bib(m: Merkpunkt) = Clouds.alleAblagen().firstOrNull { it.id == m.repo } ?: Bibliothek(m.repo, m.repoName, false, 0, 0, false, false)
    fun eintrag(m: Merkpunkt) = Eintrag(m.titel, m.ordner, 0, 0, "")
    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        item {
            GrossKopf("Favoriten", unter = when (l.size) { 0 -> null; 1 -> "1 Favorit"; else -> "${l.size} Favoriten" }) {
                if (l.size > 1) RundKnopf(Symbole.Sortieren, "Reihenfolge") { bearbeiten = true }
                KontoKnopf(oeffnen)
            }
        }
        if (l.isEmpty()) item {
            Leer(Symbole.SternLeer, "Noch keine Favoriten", "Bei einer Datei oder einem Ordner auf ⋮ → „Zu den Favoriten“ – dann ist sie hier immer griffbereit.")
        }
        itemsIndexed(l, key = { _, m -> m.schluessel }) { i, m ->
            val b = bib(m)
            val ort = if (m.pfad.trimEnd('/').isEmpty()) Clouds.name(Clouds.von(m.repo))
                      else ortText(m.repoName.ifBlank { b.name }, m.pfad.trimEnd('/').substringBeforeLast('/'))
            Zeile(m.titel, ort, gruppenForm(i, l.size), onClick = {
                when {
                    m.ordner -> oeffnen(Seite.Ordner(b, m.pfad.ifEmpty { "/" }))
                    Art.von(m.titel) == Art.AUDIO -> Spieler.quelleAbspielen(Quelle.Fern(b, m.pfad, eintrag(m)))
                    else -> oeffnen(Seite.Ansicht(Quelle.Fern(b, m.pfad, eintrag(m)), ort))
                }
            }, onLang = { menue(Ziel(b, m.repo, m.repoName.ifBlank { b.name }, m.pfad, m.ordner, if (m.ordner) null else Quelle.Fern(b, m.pfad, eintrag(m)))) }) {
                Api.anbieter(m.repo)?.let { a -> MitAnbieter(a) { if (m.pfad.trimEnd('/').isEmpty()) BibKachel(b) else TypKachel(if (m.ordner) Art.ORDNER else Art.von(m.titel)) } }
                    ?: TypKachel(if (m.ordner) Art.ORDNER else Art.von(m.titel))
            }
        }
    }
    if (bearbeiten) PinsBearbeiten("Favoriten", l.map { it.titel }, { bearbeiten = false },
        nachVorn = { i -> Schnellzugriff.favoritenSetzen(l.toMutableList().apply { add(i - 1, removeAt(i)) }) },
        loesen = { i -> Schnellzugriff.favoritenSetzen(l.filterIndexed { j, _ -> j != i }) })
}

// ── Standardordner je Bereich: Ziel für Neues (Fotos: Kamera-Upload, Screenshots, Impressions · Musik · Videos · Sammlungen: neue Sammlungen)
// und zugleich Quelle des Bereichs. Gilt für dieses Handy.
object Standardordner {
    val bereiche = listOf("fotos" to "Fotos", "musik" to "Musik", "videos" to "Videos", "sammlungen" to "Sammlungen")
    fun von(bereich: String): Ablage? = runCatching {
        val o = JSONObject(Merker.text("standard:$bereich", "").ifBlank { return null })
        Ablage(o.getString("r"), o.optString("n"), o.optString("p", "/"))
    }.getOrNull()

    fun setzen(bereich: String, a: Ablage) {
        Merker.setzen("standard:$bereich", JSONObject().put("r", a.repo).put("n", a.repoName).put("p", a.pfad).toString())
        // als Quelle aufnehmen, wenn der Bereich den Ordner noch nicht kennt
        when (bereich) {
            "fotos" -> if (Fotos.ordner.none { it.enthaelt(a.repo, a.pfad.trimEnd('/') + "/x") }) Fotos.ordnerHinzufuegen(FotoOrdner(a.repo, a.repoName, a.pfad))
            "musik" -> if (Musik.ordner.value == null) Musik.ordnerSetzen(MusikOrdner(a.repo, a.repoName, a.pfad))
            "videos" -> if (Videos.ordner.none { it.repo == a.repo && (a.pfad + "/").startsWith(it.pfad.trimEnd('/') + "/") })
                Videos.ordnerHinzufuegen(VideoOrdner(a.repo, a.repoName, a.pfad, Bereich.ERINNERUNGEN))
        }
    }
    // Vorschlag für einen neuen Unterordner („<Standardordner>/<Name>“)
    fun vorschlag(bereich: String, name: String): Ablage? = von(bereich)?.let { a ->
        Ablage(a.repo, a.repoName, a.pfad.trimEnd('/') + "/" + Geteilt.sauber(name.trim()).ifBlank { "Neu" })
    }
}

// Karte im Konto: Standardordner der Bereiche
@Composable
fun StandardordnerKarte(waehlen: (String, (Ablage) -> Unit) -> Unit) {
    Karte {
        Text("Standardordner", style = Schrift.abschnitt, color = Farbe.text)
        Text("Wo Neues hinkommt – z. B. neue Sammlungen, Kamera-Upload und Screenshots. Der Ordner wird zugleich Quelle des Bereichs.",
            style = Schrift.klein, color = Farbe.leise)
        Standardordner.bereiche.forEach { (b, titel) ->
            val a = Standardordner.von(b)
            Row(Modifier.fillMaxWidth().antippen(form = RoundedCornerShape(16.dp), federn = false) { waehlen("Standardordner für $titel") { Standardordner.setzen(b, it) } }
                .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(titel, style = Schrift.zeile, color = Farbe.text)
                    Text(a?.let { ortText(it.repoName, it.pfad) } ?: "Noch nicht festgelegt", style = Schrift.klein,
                        color = if (a == null) Farbe.leise else Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(Symbole.Rechts, null, tint = Farbe.leise, modifier = Modifier.size(22.dp))
            }
        }
    }
}

// ── Neuigkeiten: was ein Update bringt (assets/neuigkeiten.json). Nach einem Update einmal als Blatt, dauerhaft im Konto ──
data class Neuigkeit(val titel: String, val datum: String, val punkte: List<String>)

object Neuigkeiten {
    fun laden(c: android.content.Context): List<Neuigkeit> = runCatching {
        val a = JSONArray(c.assets.open("neuigkeiten.json").bufferedReader().use { it.readText() })
        (0 until a.length()).map { i -> a.getJSONObject(i).let { o ->
            Neuigkeit(o.getString("titel"), o.optString("datum"), o.getJSONArray("punkte").let { p -> (0 until p.length()).map { p.getString(it) } })
        } }
    }.getOrDefault(emptyList())
    // Einmal je Version zeigen (beim allerersten Start nicht – da ist alles neu)
    fun zeigen(c: android.content.Context, version: String): Boolean {
        val gesehen = Merker.text("neuigkeiten-gesehen", "")
        if (gesehen == version) return false
        Merker.setzen("neuigkeiten-gesehen", version)
        return gesehen.isNotEmpty()
    }
}

@Composable
fun NeuigkeitenBlatt(liste: List<Neuigkeit>, version: String, nurNeueste: Boolean, schliessen: () -> Unit) {
    Blatt(schliessen, scrollen = false) {
        BlattKopf(if (nurNeueste) "Neu in Sortaurus" else "Neuigkeiten", "Version $version") { NeuKachel(Symbole.Neu) }
        LazyColumn(Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            (if (nurNeueste) liste.take(1) else liste).forEach { n ->
                item(key = n.titel) {
                    Text(n.titel + (n.datum.takeIf { it.isNotBlank() }?.let { " · " + runCatching { java.time.LocalDate.parse(it).format(java.time.format.DateTimeFormatter.ofPattern("d. MMMM yyyy", java.util.Locale.GERMANY)) }.getOrDefault(it) } ?: ""),
                        style = Schrift.abschnitt, color = Farbe.text, modifier = Modifier.padding(top = 8.dp))
                }
                items(n.punkte) { p ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.padding(top = 8.dp).size(6.dp).clip(CircleShape).background(Farbe.akzent))
                        Text(p, style = Schrift.text, color = Farbe.text)
                    }
                }
            }
        }
        Box(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) { Knopf("Schön", Modifier.fillMaxWidth(), KnopfArt.HAUPT, onClick = schliessen) }
    }
}
