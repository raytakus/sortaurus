package de.herdenzentrale.cloud

import androidx.compose.ui.platform.LocalContext
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// ── Clouds in der Oberfläche: Zeile je Cloud, Cloud-Seite (Seafile-Bibliotheken wie Ordner), Cloud-Menü, Seafile verbinden ──

// „Stand 14:32“ (heute) oder „Stand 27.11. 14:32“
fun standText(ms: Long): String {
    if (ms <= 0) return ""
    val heute = Calendar.getInstance().get(Calendar.DAY_OF_YEAR) == Calendar.getInstance().apply { timeInMillis = ms }.get(Calendar.DAY_OF_YEAR) &&
        System.currentTimeMillis() - ms < 86_400_000L
    return "Stand " + SimpleDateFormat(if (heute) "HH:mm" else "dd.MM. HH:mm", Locale.GERMANY).format(Date(ms))
}

// Logo des Anbieters (Abzeichen an der Cloud-Kachel); WebDAV/S3 ohne Marke → Server-Symbol
fun anbieterLogo(a: Anbieter): Int? = when (a) {
    Anbieter.SEAFILE -> R.drawable.logo_seafile; Anbieter.DROPBOX -> R.drawable.logo_dropbox; Anbieter.ONEDRIVE -> R.drawable.logo_onedrive
    Anbieter.GOOGLE -> R.drawable.logo_gdrive; Anbieter.NEXTCLOUD -> R.drawable.logo_nextcloud; Anbieter.OWNCLOUD -> R.drawable.logo_owncloud
    Anbieter.WEBDAV, Anbieter.S3, Anbieter.HANDY, Anbieter.SMB -> null
}

// Rundes Abzeichen mit dem Anbieter-Logo: heller Kreis, Ring in der Farbe des Untergrunds
@Composable
fun AnbieterAbzeichen(a: Anbieter, groesse: Dp, ring: androidx.compose.ui.graphics.Color = Farbe.flaeche) {
    Box(Modifier.size(groesse).clip(CircleShape).background(ring).padding(groesse * 0.1f).clip(CircleShape)
        .background(androidx.compose.ui.graphics.Color(0xFFF3F2F8)), contentAlignment = Alignment.Center) {
        val logo = anbieterLogo(a)
        if (logo != null) androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(logo), a.titel, Modifier.size(groesse * 0.52f))
        else Icon(anbieterSymbol(a), a.titel, tint = androidx.compose.ui.graphics.Color(0xFF4B4470), modifier = Modifier.size(groesse * 0.5f))
    }
}

// Cloud-Kachel: großes Logo des Anbieters auf heller Kachel; ohne Marke (WebDAV, S3) das Server-Symbol in App-Farben.
// Nicht erreichbar: roter Rand.
@Composable
fun CloudKachel(a: Anbieter, groesse: Dp = 48.dp, fehler: Boolean = false, ring: androidx.compose.ui.graphics.Color = Farbe.flaeche) {
    val logo = anbieterLogo(a)
    val form = RoundedCornerShape(groesse * 0.33f)
    Box(Modifier.size(groesse).clip(form).background(if (logo != null) androidx.compose.ui.graphics.Color(0xFFF3F2F8) else if (fehler) Farbe.rotFlaeche else Farbe.akzentFlaeche)
        .then(if (fehler) Modifier.border(2.dp, Farbe.rot, form) else Modifier), contentAlignment = Alignment.Center) {
        if (logo != null) androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(logo), a.titel, Modifier.size(groesse * if (a == Anbieter.SEAFILE) 0.72f else 0.58f))
        else Icon(anbieterSymbol(a), a.titel, tint = if (fehler) Farbe.rot else Farbe.aufAkzentFlaeche, modifier = Modifier.size(groesse * 0.5f))
    }
}

// Kleines Anbieter-Zeichen unten rechts an einer Kachel („Zusammen“-Ansicht: wo liegt das?)
@Composable
fun MitAnbieter(a: Anbieter, inhalt: @Composable () -> Unit) {
    Box {
        inhalt()
        Box(Modifier.align(Alignment.BottomEnd).offset(5.dp, 5.dp)) { AnbieterAbzeichen(a, 22.dp) }
    }
}

// Belegung in Worten: „3,2 GB von 2 TB“, sonst Größe der Bibliotheken
fun belegungText(c: Cloud, st: CloudStand?): String {
    val p = st?.platz
    val bibs = st?.bibs ?: return ""
    return when {
        p != null && p.gesamt != null -> "${groesseText(p.belegt)} von ${groesseText(p.gesamt)}"
        p != null -> "${groesseText(p.belegt)} belegt"
        c.anbieter == Anbieter.SEAFILE -> "${bibs.size} ${if (bibs.size == 1) "Bibliothek" else "Bibliotheken"} · ${groesseText(bibs.sumOf { it.groesse })}"
        st.wurzel != null -> when (val n = st.wurzel.count { !it.name.startsWith(".") }) { 0 -> "Leer"; 1 -> "1 Eintrag"; else -> "$n Einträge" }
        else -> ""
    }
}

// Eine Cloud als Zeile: Name, Anbieter · Konto, Füllstand – oder der Grund, warum sie gerade nicht erreichbar ist
@Composable
fun CloudZeile(c: Cloud, st: CloudStand?, standard: Boolean, form: Shape, onClick: () -> Unit, onLang: () -> Unit, erneut: () -> Unit,
               auf: Boolean? = null, klappen: () -> Unit = {}) {
    val fehler = st?.fehler
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).antippen(form = form, federn = false, lang = onLang, onClick = onClick)
        .background(Farbe.flaeche).padding(start = 12.dp, end = 4.dp, top = 12.dp, bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            CloudKachel(c.anbieter, fehler = fehler != null)
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(c.name, style = Schrift.zeile, color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (standard) Text("Standard", style = Schrift.mini.copy(fontWeight = FontWeight.Bold), color = Farbe.aufAkzentFlaeche,
                        modifier = Modifier.clip(CircleShape).background(Farbe.akzentFlaeche).padding(horizontal = 8.dp, vertical = 2.dp))
                }
                if (c.unter.isNotBlank()) Text(c.unter, style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp))
                when {
                    fehler != null -> Text(fehler + (st.zeit.takeIf { it > 0 }?.let { " · " + standText(it) } ?: ""),
                        style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = if (st.bibs != null) Farbe.orange else Farbe.rot,
                        maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                    st?.vorladen != null -> Text(st.vorladen, style = Schrift.klein, color = Farbe.akzent, modifier = Modifier.padding(top = 2.dp))
                    st?.bibs == null -> Text("Verbinde …", style = Schrift.klein, color = Farbe.leise, modifier = Modifier.padding(top = 2.dp))
                    else -> belegungText(c, st).takeIf { it.isNotEmpty() }?.let { Text(it, style = Schrift.klein, color = Farbe.leise, modifier = Modifier.padding(top = 2.dp)) }
                }
            }
            when {
                st == null || st.laedt -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { Kreisel(20.dp) }
                fehler != null -> RundKnopf(Symbole.Abgleichen, "Erneut versuchen", farbe = Farbe.akzent, onClick = erneut)
                else -> {
                    // nur Anzeige – aufgeklappt wird durch Antippen der ganzen Zeile
                    if (auf != null) androidx.compose.material3.Icon(if (auf) Symbole.Zuklappen else Symbole.Aufklappen, null, tint = Farbe.leise, modifier = Modifier.size(22.dp))
                    RundKnopf(Symbole.Mehr, "Aktionen", farbe = Farbe.leise, onClick = onLang)
                }
            }
        }
        // Füllstand als dünner Balken (nur, wo der Anbieter eine Obergrenze nennt)
        val p = st?.platz
        if (fehler == null && p?.gesamt != null && p.gesamt > 0) {
            val anteil = (p.belegt.toFloat() / p.gesamt).coerceIn(0f, 1f)
            val farbe = when { anteil >= 0.9f -> Farbe.rot; anteil >= 0.75f -> Farbe.orange; else -> Farbe.akzent }
            Box(Modifier.padding(start = 62.dp, end = 16.dp, top = 8.dp).fillMaxWidth().height(4.dp).clip(CircleShape).background(Farbe.flaeche2)) {
                Box(Modifier.fillMaxWidth(anteil).height(4.dp).clip(CircleShape).background(farbe))
            }
        }
    }
}

// Ein Eintrag der gemischten obersten Ebene („Zusammen“): Seafile-Bibliothek oder Ordner/Datei im Hauptverzeichnis einer Cloud
class MischEintrag(val cloud: Cloud, val bib: Bibliothek, val e: Eintrag?) {
    val name get() = e?.name ?: bib.name
    val ordner get() = e == null || e.ordner
    val pfad get() = if (e == null) "/" else "/" + e.name
}

fun mischListe(clouds: List<Cloud>, staende: Map<String, CloudStand>): List<MischEintrag> = clouds.flatMap { c ->
    val st = staende[c.id] ?: return@flatMap emptyList()
    val eine = st.einzeln(c.anbieter)
    if (eine != null) (st.wurzel ?: emptyList()).filter { !it.name.startsWith(".") }.map { MischEintrag(c, eine, it) }
    else (st.bibs ?: emptyList()).map { MischEintrag(c, it, null) }
}.sortedWith(compareBy<MischEintrag> { !it.ordner }.thenBy { it.name.lowercase() })

// ── Cloud-Seite: bei Seafile die Bibliotheken (wie Ordner, „Neu“ = neue Bibliothek), sonst gleich das Hauptverzeichnis ──
@Composable
fun CloudSeite(id: String, oeffnen: (Seite) -> Unit, zurueck: () -> Unit, menue: (Ziel) -> Unit, fehler: (Throwable) -> Unit, melden: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val c = Clouds.nach(id)
    if (c == null) { Column { GrossKopf("Cloud", null, null, zurueck); Leer(Symbole.Offline, "Nicht mehr verbunden", "Diese Cloud wurde unter „Konto“ getrennt.") }; return }
    val st = Clouds.stand[id]
    LaunchedEffect(id) { if (st?.bibs == null || st.laedt.not() && System.currentTimeMillis() - st.zeit > 30_000) Clouds.laden(id) }
    var cloudMenue by remember { mutableStateOf(false) }
    var neueBib by remember { mutableStateOf(false) }
    var entsperren by remember { mutableStateOf<Bibliothek?>(null) }
    var freigabeWeg by remember { mutableStateOf<Bibliothek?>(null) }
    val kx = LocalContext.current
    val handyWahl = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> if (u != null) handyOrdnerFreigeben(kx, u) }
    val eine = st?.einzeln(c.anbieter)
    if (eine != null) {
        OrdnerSeite(Seite.Ordner(eine, "/"), oeffnen, zurueck, menue, fehler, melden)
        return
    }
    val bibs = st?.bibs
    Aktualisieren({ Clouds.laden(id) }) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 112.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            item(key = "kopf") {
                Column {
                    GrossKopf(c.name, c.unter, bibs?.let { "${it.size} ${if (it.size == 1) "Bibliothek" else "Bibliotheken"}" }, zurueck) {
                        RundKnopf(Symbole.Mehr, "Cloud-Menü") { cloudMenue = true }
                    }
                    CloudBaender(c, st) { scope.launch { Clouds.laden(id) } }
                }
            }
            when {
                bibs == null && st?.fehler != null -> item(key = "fehler") {
                    Leer(Symbole.Fehler, "Nicht erreichbar", st.fehler, Farbe.rot, Farbe.rotFlaeche) {
                        Knopf("Erneut versuchen", art = KnopfArt.HAUPT, symbol = Symbole.Abgleichen) { scope.launch { Clouds.laden(id) } }
                        if (c.anbieter in OAUTH_ANBIETER) NeuAnmeldenKnopf(c, st.fehler) { scope.launch { Clouds.laden(id) } }
                    }
                }
                bibs == null -> item(key = "laden") { LadeZeilen(5) }
                bibs.isEmpty() -> item(key = "leer") {
                    if (c.anbieter == Anbieter.HANDY) Leer(Symbole.Handy, "Noch kein Ordner freigegeben", "Tippe auf „Ordner freigeben“ und wähle z. B. Download oder DCIM.")
                    else Leer(Symbole.OrdnerOffen, "Noch keine Bibliotheken", if (c.anbieter == Anbieter.SEAFILE) "Tippe auf „Neue Bibliothek“, um deine erste anzulegen." else "Hier liegt noch nichts.")
                }
                else -> itemsIndexed(bibs, key = { _, b -> b.id }) { i, b ->
                    val unter = buildList {
                        if (b.nurLesen) add("nur lesen")
                        if (b.groesse > 0 || c.anbieter == Anbieter.SEAFILE) add(groesseText(b.groesse))
                        datumText(b.geaendert).takeIf { it.isNotEmpty() }?.let { add(it) }
                    }.joinToString(" · ")
                    Zeile(b.name, unter, gruppenForm(i, bibs.size), onClick = { if (b.verschluesselt) entsperren = b else oeffnen(Seite.Ordner(b, "/")) },
                        onLang = { if (c.anbieter == Anbieter.HANDY) freigabeWeg = b else menue(Ziel(b, b.id, b.name, "/", true, null)) },
                        markiert = Offline.ist(b.id, "/")) { if (c.anbieter == Anbieter.HANDY) TypKachel(Art.ORDNER) else BibKachel(b) }
                }
            }
        }
        if (c.anbieter == Anbieter.SEAFILE && bibs != null && st.fehler == null)
            SchwebeKnopf("Neue Bibliothek", Symbole.BibliothekNeu, Modifier.align(Alignment.BottomEnd)) { neueBib = true }
        if (c.anbieter == Anbieter.HANDY)
            SchwebeKnopf("Ordner freigeben", Symbole.OrdnerNeu, Modifier.align(Alignment.BottomEnd)) { handyWahl.launch(null) }
    }
    freigabeWeg?.let { b ->
        Fenster({ freigabeWeg = null }, "Freigabe von „${b.name}“ entfernen?", Symbole.Handy,
            "Die Dateien bleiben auf dem Handy – Sortaurus zeigt den Ordner nur nicht mehr.") {
            FensterKnoepfe {
                Knopf("Abbrechen", art = KnopfArt.TEXT) { freigabeWeg = null }
                Knopf("Entfernen", art = KnopfArt.GEFAHR) {
                    HandyOrdnerListe.entfernen(kx, b.id); freigabeWeg = null; Zwischenspeicher.bibliotheken = null; scope.launch { Clouds.laden(id) }
                }
            }
        }
    }
    if (cloudMenue) CloudMenue(c, { cloudMenue = false }, zurueck)
    if (neueBib) AnlegenFenster("Neue Bibliothek", Symbole.BibliothekNeu, "Ein eigener Bereich in „${c.name}“ – zum Beispiel für Musik, Fotos oder Dokumente.",
        "Name der Bibliothek", bibs?.map { it.name } ?: emptyList(), { neueBib = false }, anlegen = { n -> Api.bibliothekNeu(n, id) }) { n, neueId ->
        neueBib = false
        scope.launch { Clouds.laden(id) }
        val b = Bibliothek(neueId, n, false, 0, System.currentTimeMillis() / 1000, false, false)
        Meldungen.zeigen("Bibliothek „$n“ angelegt", "Öffnen") { oeffnen(Seite.Ordner(b, "/")) }
    }
    entsperren?.let { b -> EntsperrenDialog(b, { entsperren = null }) { entsperren = null; oeffnen(Seite.Ordner(b, "/")) } }
}

// Bänder oben auf Cloud- und Ordnerseiten: Fehler mit „Erneut“, Ordnerbaum wird gelesen, verbindet gerade
@Composable
fun CloudBaender(c: Cloud, st: CloudStand?, erneut: () -> Unit) {
    when {
        st?.fehler != null && st.bibs != null -> Band("Nicht erreichbar: ${st.fehler}" + (st.zeit.takeIf { it > 0 }?.let { " · " + standText(it) } ?: ""),
            Symbole.Offline, Farbe.orange, Farbe.orangeFlaeche) { Knopf("Erneut", art = KnopfArt.TEXT, onClick = erneut) }
        st?.vorladen != null -> Band("Lese den Ordnerbaum von „${c.name}“ … ${st.vorladen.substringAfter("… ")}", Symbole.Abgleichen, Farbe.akzent, Farbe.akzentFlaeche, fortschritt = null)
        st == null || (st.laedt && st.bibs == null) -> Band("Verbinde mit „${c.name}“ …", Symbole.Abgleichen, Farbe.akzent, Farbe.akzentFlaeche)
    }
}

// ── Cloud-Menü: umbenennen, als Standard, neu laden, trennen ──
@Composable
fun CloudMenue(c: Cloud, schliessen: () -> Unit, getrennt: () -> Unit = {}, oeffnen: (() -> Unit)? = null) {
    val scope = rememberCoroutineScope()
    var umbenennen by remember { mutableStateOf(false) }
    var trennen by remember { mutableStateOf(false) }
    var adressen by remember { mutableStateOf(false) }
    var neuAnmelden by remember { mutableStateOf(false) }
    var blatt by remember { mutableStateOf(true) }
    if (blatt) Blatt(schliessen) {
        BlattKopf(c.name, c.unter.ifBlank { null }) { CloudKachel(c.anbieter) }
        oeffnen?.let { o -> BlattPunkt(Symbole.OrdnerOffen, "Öffnen", unter = if (c.anbieter == Anbieter.HANDY) "Auch: weitere Ordner freigeben" else if (c.anbieter == Anbieter.SEAFILE) "Auch: neue Bibliothek" else null) { schliessen(); o() } }
        BlattPunkt(Symbole.Bearbeiten, "Umbenennen", unter = "Name in der App – Anbieter und Konto bleiben darunter stehen") { blatt = false; umbenennen = true }
        if (Konten.standard.value != c.id && Clouds.liste().size > 1)
            BlattPunkt(Symbole.Stern, "Als Standard-Cloud", unter = "Hier landet Neues von der Startseite") { Konten.standardSetzen(c.id); Meldungen.zeigen("„${c.name}“ ist jetzt die Standard-Cloud"); schliessen() }
        BlattPunkt(Symbole.Abgleichen, "Neu laden") { scope.launch { Clouds.laden(c.id) }; schliessen() }
        if (c.anbieter in OAUTH_ANBIETER) BlattPunkt(Symbole.Konto, "Neu anmelden", unter = "Wenn der Zugang abgelaufen ist oder ${c.anbieter.titel} neu zustimmen möchte") {
            blatt = false; neuAnmelden = true
        }
        if (c.anbieter in setOf(Anbieter.SEAFILE, Anbieter.WEBDAV, Anbieter.NEXTCLOUD, Anbieter.OWNCLOUD))
            BlattPunkt(Symbole.Server, "Adressen", unter = "Server-Adresse und wahlweise eine schnellere im Heimnetz") { blatt = false; adressen = true }
        // jede Cloud lässt sich trennen – auch das erste Seafile-Konto (kein Sonderfall mehr)
        BlattPunkt(Symbole.Loeschen, "Trennen", Farbe.rot, unter = "Zugang vergessen – die Dateien beim Anbieter bleiben") { blatt = false; trennen = true }
    }
    if (umbenennen) AnlegenFenster("Cloud umbenennen", Symbole.Bearbeiten, c.unter.ifBlank { null }, "Name", emptyList(), schliessen,
        anlegen = { n -> Clouds.umbenennen(c.id, n) }, vorgabe = c.name, knopf = "Umbenennen") { n, _ -> Meldungen.zeigen("Heißt jetzt „$n“"); schliessen() }
    if (adressen) AdressenFenster(c) { adressen = false; schliessen() }
    if (neuAnmelden) Konten.nach(c.id)?.let { k -> OAuthVerbinden(c.anbieter, bestehend = k) { neuAnmelden = false; schliessen() } }
    if (trennen) Fenster(schliessen, "„${c.name}“ trennen?", Symbole.Loeschen,
        "Sortaurus vergisst die Zugangsdaten. Die Dateien bei ${c.anbieter.titel} bleiben unverändert. Offline gespeicherte Kopien bleiben auf dem Handy.") {
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT, onClick = schliessen)
            Knopf("Trennen", art = KnopfArt.GEFAHR) {
                if (c.haupt) { Konto.abmelden(); Clouds.vergessen(Clouds.HAUPT) } else Konten.entfernen(c.id)
                Meldungen.zeigen("„${c.name}“ getrennt"); schliessen(); getrennt()
            }
        }
    }
}

// ── Seafile: Bibliothek für Neues wählen (Seafile kennt keine Dateien außerhalb von Bibliotheken) ──
@Composable
fun BibliothekWahlFenster(c: Cloud, schliessen: () -> Unit, neueBibliothek: () -> Unit, gewaehlt: (Bibliothek) -> Unit) {
    val st = Clouds.stand[c.id]
    LaunchedEffect(c.id) { if (st?.bibs == null) Clouds.laden(c.id) }
    val bibs = st?.bibs?.filter { !it.nurLesen && !it.verschluesselt }
    Fenster(schliessen, "Wohin?", Symbole.Wolke, "Neues in „${c.name}“ liegt immer in einer Bibliothek.") {
        Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth().antippen(form = RoundedCornerShape(14.dp), federn = false) { neueBibliothek() }.padding(vertical = 8.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                NeuKachel(Symbole.BibliothekNeu, 40.dp)
                Text("Neue Bibliothek", style = Schrift.zeile, color = Farbe.akzent)
            }
            when {
                bibs == null && st?.fehler != null -> Text(st.fehler, style = Schrift.klein, color = Farbe.rot, modifier = Modifier.padding(8.dp))
                bibs == null -> LadeZeilen(3)
                else -> bibs.forEach { b ->
                    Row(Modifier.fillMaxWidth().antippen(form = RoundedCornerShape(14.dp), federn = false) { gewaehlt(b) }.padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        BibKachel(b, 40.dp)
                        Column(Modifier.weight(1f)) {
                            Text(b.name, style = Schrift.zeile, color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(groesseText(b.groesse), style = Schrift.klein, color = Farbe.leise)
                        }
                    }
                }
            }
        }
        FensterKnoepfe { Knopf("Abbrechen", art = KnopfArt.TEXT, onClick = schliessen) }
    }
}

// ── Seafile verbinden: Hauptkonto (wenn keins da ist) oder ein weiteres Konto (zweiter Server oder Benutzer) ──
@Composable
fun SeafileVerbindenFenster(schliessen: () -> Unit, erfolg: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val haupt = !Konto.angemeldet
    var heim by remember { mutableStateOf(if (haupt) Konto.heim else "") }
    var fern by remember { mutableStateOf(if (haupt) Konto.fern.ifEmpty { "https://" } else "https://") }
    var benutzer by remember { mutableStateOf(if (haupt) Konto.benutzer else "") }
    var kennwort by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var codeNoetig by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var laeuft by remember { mutableStateOf<String?>(null) }
    var fehler by remember { mutableStateOf<String?>(null) }
    val bereit = laeuft == null && benutzer.isNotBlank() && kennwort.isNotBlank() && (heim.length > 8 || fern.length > 9)

    fun verbinden() {
        if (!bereit) return
        laeuft = "Suche den Server …"; fehler = null
        scope.launch {
            try {
                val h = heim.trim().trimEnd('/'); val f = fern.trim().trimEnd('/').takeIf { it.length > 9 } ?: ""
                if (haupt) {
                    Konto.adressenSetzen(h.ifBlank { f }, f.ifBlank { h })
                    if (!Konto.serverWaehlen()) throw Exception("Server nicht erreichbar – stimmt die Adresse? Im Heimnetz oder mit VPN/Tailscale verbunden?")
                    laeuft = "Melde an …"
                    val token = Api.anmelden(Konto.basis, benutzer.trim(), kennwort, if (codeNoetig) code else null)
                    Konto.angemeldet(benutzer.trim(), token)
                    if (name.isNotBlank()) Clouds.umbenennen(Clouds.HAUPT, name)
                    erfolg(Clouds.HAUPT)
                } else {
                    val basis = listOf(h, f).filter { it.isNotBlank() }.firstOrNull { Api.erreichbar(it, if (it == h) 1500 else 6000) }
                        ?: throw Exception("Server nicht erreichbar – stimmt die Adresse?")
                    laeuft = "Melde an …"
                    val token = Api.anmelden(basis, benutzer.trim(), kennwort, if (codeNoetig) code else null)
                    val host = (f.ifBlank { h }).substringAfter("://").substringBefore('/').substringBefore(':')
                    val k = FremdKonto(FremdKonto.neueId(Anbieter.SEAFILE), Anbieter.SEAFILE, name.trim().ifEmpty { "Seafile · $host" },
                        h.ifBlank { f }, benutzer.trim(), if (h.isNotBlank() && f.isNotBlank()) mapOf("fern" to f) else emptyMap())
                    Konten.hinzufuegen(k, token)
                    erfolg(k.id)
                }
                Meldungen.zeigen("Seafile verbunden – erscheint unter „Dateien“")
                schliessen()
            } catch (e: ZweiterFaktorNoetig) {
                codeNoetig = true; fehler = "Bitte den Code aus deiner Authenticator-App eingeben."
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) {
                fehler = if (e is SeafileFehler && (e.code == 400 || e.code == 401)) "E-Mail oder Kennwort stimmt nicht." else e.message ?: "Anmeldung fehlgeschlagen"
            } finally { laeuft = null }
        }
    }

    Fenster(schliessen, if (haupt) "Seafile" else "Weiteres Seafile-Konto", Symbole.Wolke,
        if (haupt) "Dein Seafile-Server: eine Adresse fürs Heimnetz (schnell) und eine für unterwegs – eine reicht auch." else "Zweiter Server oder anderer Benutzer – erscheint als eigene Cloud.") {
        Feld(heim, { heim = it }, "Heimnetz (optional)", tastatur = KeyboardType.Uri, symbol = Symbole.Heim, autofokus = true)
        Feld(fern, { fern = it }, "Server-Adresse (unterwegs)", tastatur = KeyboardType.Uri, symbol = Symbole.Unterwegs)
        Feld(benutzer, { benutzer = it }, "E-Mail", tastatur = KeyboardType.Email, symbol = Symbole.Konto)
        Feld(kennwort, { kennwort = it }, "Kennwort", geheim = true, tastatur = KeyboardType.Password, symbol = Symbole.Schloss)
        if (codeNoetig) Feld(code, { code = it }, "Bestätigungscode (2FA)", tastatur = KeyboardType.Number, symbol = Symbole.Info)
        Feld(name, { name = it }, "Name (optional)")
        laeuft?.let { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) { Kreisel(20.dp); Text(it, style = Schrift.klein, color = Farbe.akzent) } }
        fehler?.let { Text(it, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = Farbe.rot) }
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT, onClick = schliessen)
            Knopf("Verbinden", art = KnopfArt.HAUPT, aktiv = bereit) { verbinden() }
        }
    }
}

// Adressen einer Cloud ändern: Server-Adresse (überall) + wahlweise Heimnetz-Adresse (schneller zu Hause) – für jedes Konto gleich
@Composable
fun AdressenFenster(c: Cloud, schliessen: () -> Unit) {
    val scope = rememberCoroutineScope()
    val k = Konten.nach(c.id)
    val (fern0, heim0) = when {
        c.haupt -> Konto.fern to Konto.heim.takeIf { it != Konto.fern }.orEmpty()
        k?.anbieter == Anbieter.SEAFILE -> (k.extra["fern"] ?: k.adresse) to (if (k.extra["fern"] != null && k.adresse != k.extra["fern"]) k.adresse else "")
        else -> (k?.adresse ?: "") to (k?.extra?.get("heim") ?: "")
    }
    var fern by remember { mutableStateOf(fern0) }
    var heim by remember { mutableStateOf(heim0) }
    Fenster(schliessen, "Adressen von „${c.name}“", Symbole.Server, "Die Server-Adresse gilt überall. Mit Heimnetz-Adresse nimmt Sortaurus zu Hause automatisch den schnelleren Weg.") {
        Feld(fern, { fern = it }, "Server-Adresse", tastatur = KeyboardType.Uri, symbol = Symbole.Unterwegs)
        Feld(heim, { heim = it }, "Adresse im Heimnetz (optional)", tastatur = KeyboardType.Uri, symbol = Symbole.Heim)
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT) { schliessen() }
            Knopf("Speichern", art = KnopfArt.HAUPT, aktiv = fern.length > 8) {
                val f = fern.trim().trimEnd('/'); val h = heim.trim().trimEnd('/').takeIf { it.length > 8 }.orEmpty()
                when {
                    c.haupt -> Konto.adressenSetzen(h.ifBlank { f }, f)
                    k?.anbieter == Anbieter.SEAFILE -> Konten.aendern(k.copy(adresse = h.ifBlank { f }, extra = k.extra + ("fern" to f)))
                    k != null -> Konten.aendern(k.copy(adresse = f, extra = if (h.isBlank()) k.extra - "heim" else k.extra + ("heim" to h)))
                }
                scope.launch { if (c.haupt) Konto.serverWaehlen(); Clouds.laden(c.id) }
                Meldungen.zeigen("Adressen gespeichert"); schliessen()
            }
        }
    }
}

// Anbieter mit Anmeldung beim Anbieter (Zugang kann ablaufen oder neue Zustimmung brauchen)
val OAUTH_ANBIETER = setOf(Anbieter.GOOGLE, Anbieter.DROPBOX, Anbieter.ONEDRIVE)

// Fehlerband-Knopf: bei „Nicht mehr angemeldet“ direkt neu anmelden, sonst erneut laden
@Composable
fun NeuAnmeldenKnopf(c: Cloud?, fehler: String?, erneut: () -> Unit) {
    var neu by remember { mutableStateOf(false) }
    val anmelden = c != null && c.anbieter in OAUTH_ANBIETER && fehler != null && (fehler.contains("angemeldet") || fehler.startsWith("Google kennt"))
    if (anmelden) Knopf("Neu anmelden", art = KnopfArt.TEXT) { neu = true } else Knopf("Erneut", art = KnopfArt.TEXT) { erneut() }
    if (neu && c != null) Konten.nach(c.id)?.let { k -> OAuthVerbinden(c.anbieter, bestehend = k) { neu = false; erneut() } }
}
