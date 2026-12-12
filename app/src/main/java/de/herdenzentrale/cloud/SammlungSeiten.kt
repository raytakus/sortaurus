package de.herdenzentrale.cloud

import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableIntStateOf
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

// ── Seiten der Sammlungen ──
sealed class SammlungSeite : Seite() {
    object Start : SammlungSeite() { override val schluessel = "s:start" }
    object Neu : SammlungSeite() { override val schluessel = "s:neu" }
    // wurzel = als eigener Bereich in der Leiste (dann ohne Zurück, mit Konto-Knopf)
    data class Uebersicht(val id: String, val wurzel: Boolean = false) : SammlungSeite() { override val schluessel get() = "s:u:$id" }
    data class EintragS(val id: String, val eintrag: String) : SammlungSeite() { override val schluessel get() = "s:e:$id:$eintrag" }
    data class Bearbeiten(val id: String, val eintrag: String?) : SammlungSeite() { override val schluessel get() = "s:b:$id:$eintrag" }
    data class Einstellungen(val id: String) : SammlungSeite() { override val schluessel get() = "s:einst:$id" }
    data class BuchSuche(val id: String, val eintrag: String?) : SammlungSeite() { override val schluessel get() = "s:buch:$id:$eintrag" }
    data class MehrereBearbeiten(val id: String, val eintraege: List<String>) : SammlungSeite() { override val schluessel get() = "s:mb:$id:${kurzHash(eintraege.joinToString())}" }
}

@Composable
fun SammlungSeiteZeigen(s: SammlungSeite, oeffnen: (Seite) -> Unit, zurueck: () -> Unit, zumAnfang: () -> Unit) {
    when (s) {
        is SammlungSeite.Start -> SammlungStart(oeffnen)
        is SammlungSeite.Neu -> SammlungNeu(oeffnen, zurueck)
        is SammlungSeite.Uebersicht -> SammlungUebersicht(s.id, oeffnen, zurueck, s.wurzel)
        is SammlungSeite.EintragS -> EintragSeite(s.id, s.eintrag, oeffnen, zurueck)
        is SammlungSeite.Bearbeiten -> EintragBearbeiten(s.id, s.eintrag, oeffnen, zurueck)
        is SammlungSeite.Einstellungen -> SammlungEinstellungen(s.id, zurueck, zumAnfang)
        is SammlungSeite.BuchSuche -> BuchSucheSeite(s.id, s.eintrag, oeffnen, zurueck)
        is SammlungSeite.MehrereBearbeiten -> MehrereBearbeiten(s.id, s.eintraege, zurueck)
    }
}

// Kopf und Abschnittstitel im Raster über die ganze Breite (das Raster selbst hat 16 dp Rand)
private fun Modifier.randlos(rand: Dp = 16.dp) = this.layout { m, c ->
    val r = rand.roundToPx()
    val p = m.measure(c.copy(minWidth = c.maxWidth + 2 * r, maxWidth = c.maxWidth + 2 * r))
    layout(c.maxWidth, p.height) { p.place(-r, 0) }
}

@Composable
private fun NichtDa(titel: String, zurueck: () -> Unit) {
    Column { Kopfzeile(titel, null, zurueck); Leer(Symbole.Sammlung, "Nicht gefunden", "Die Sammlung oder der Eintrag ist nicht mehr da.") }
}

// ── Werte anzeigen ──
private val DATUM_LANG = DateTimeFormatter.ofPattern("d. MMMM yyyy", Locale.GERMANY)
private fun datum(w: String): LocalDate? = runCatching { LocalDate.parse(w.trim()) }.getOrNull()

fun wertText(f: FeldDef, w: String): String = when (f.typ) {
    FeldTyp.DATUM -> datum(w)?.format(DATUM_LANG) ?: w
    FeldTyp.DAUER -> w.toIntOrNull()?.let { SammlungNetz.dauerText(it) } ?: w
    FeldTyp.ZAHL -> w.replace('.', ',') + if (f.einheit.isNotBlank()) " ${f.einheit}" else ""
    FeldTyp.STERNE -> w.toIntOrNull()?.coerceIn(0, 5)?.let { "★".repeat(it) + "☆".repeat(5 - it) } ?: w
    FeldTyp.JANEIN -> if (w == "1") "Ja" else "Nein"
    else -> w
}

// Frist eines Datums mit Erinnerung: Text und Farbe (rot = vorbei, orange = bald)
fun fristText(f: FeldDef, w: String, mitName: Boolean = true): Pair<String, Color>? {
    if (f.typ != FeldTyp.DATUM || !f.erinnern) return null
    val d = datum(w) ?: return null
    val tage = ChronoUnit.DAYS.between(LocalDate.now(), d)
    val vorne = if (mitName) "${f.name}: " else ""
    return when {
        tage < 0 -> vorne + "vorbei" to Farbe.rot
        tage == 0L -> vorne + "heute" to Farbe.orange
        tage <= 60 -> vorne + "noch $tage Tage" to Farbe.orange
        else -> null
    }
}

private fun kartenText(s: Sammlung, e: SammelEintrag): String? =
    s.def.felder.filter { it.aufKarte && !(it.typ == FeldTyp.DATUM && it.erinnern) }.mapNotNull { f -> e.wert(f).ifBlank { null }?.let { wertText(f, it) } }
        .joinToString(" · ").ifBlank { null }

private fun frist(s: Sammlung, e: SammelEintrag): Pair<String, Color>? =
    s.def.felder.firstNotNullOfOrNull { f -> e.wert(f).ifBlank { null }?.let { fristText(f, it) } }
        ?: s.def.felder.firstOrNull { it.aufKarte && it.typ == FeldTyp.DATUM && it.erinnern }?.let { f -> e.wert(f).ifBlank { null }?.let { "${f.name} ${wertText(f, it)}" to Farbe.leise } }

// ── Bild eines Eintrags: eigenes Bild, sonst Vorschau der Datei, sonst getöntes Symbol ──
@Composable
fun EintragBild(v: SammlungsVerweis, s: Sammlung, e: SammelEintrag?, modifier: Modifier, symbolGroesse: Dp = 34.dp) {
    val c = LocalContext.current
    val vorlage = Vorlagen.von(s.def.vorlage)
    val farbe = Color(vorlage.farbe)
    Box(modifier.background(farbe.copy(alpha = if (Thema.dunkel) 0.22f else 0.14f)), contentAlignment = Alignment.Center) {
        Icon(vorlage.symbol, null, tint = farbe, modifier = Modifier.size(symbolGroesse))
        val bild = e?.bild
        val vorschau = e?.vorschau
        when {
            bild != null -> {
                val datei by produceState(Sammlungen.bildDatei(bild).takeIf { it.isFile }, bild) { if (value == null) value = Sammlungen.bildHolen(v, bild) }
                datei?.let { AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize()) }
            }
            vorschau != null && !v.bib.verschluesselt -> {
                val p = v.absolut(vorschau)
                val kennung = e?.vorschauId ?: ""
                val vs = if (Art.von(p) == Art.VIDEO) Vorschau.Video(VideoStandbild("${v.repo}:$p:$kennung", null, v.repo, p))
                         else Vorschau.Server(v.repo, p, kennung)
                AsyncImage(Vorschaubilder.anfrage(c, vs, 512), null, imageLoader = Vorschaubilder.lader(c), contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize())
            }
        }
    }
}

// Titelbild der Sammlung (eigenes Bild aus .sortaurus/bilder)
@Composable
fun SammlungCover(v: SammlungsVerweis, kennung: String, modifier: Modifier) {
    val datei by produceState(Sammlungen.bildDatei(kennung).takeIf { it.isFile }, kennung) { if (value == null) value = Sammlungen.bildHolen(v, kennung) }
    Box(modifier.background(Farbe.flaeche2)) { datei?.let { AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize()) } }
}

// ══ Start: alle Sammlungen ══
@Composable
fun SammlungStart(oeffnen: (Seite) -> Unit) {
    val liste = Sammlungen.verweise.toList()
    var suche by remember { mutableStateOf("") }
    var menue by remember { mutableStateOf<SammlungsVerweis?>(null) }
    var pinsBearbeiten by remember { mutableStateOf(false) }
    LaunchedEffect(liste.size) { liste.forEach { v -> launch { runCatching { Sammlungen.aktualisieren(v) } } } }
    val sicht = SammelSicht.valueOf(Merker.text("sammlungen-sicht", SammelSicht.GALERIE.name))
    val pins = Schnellzugriff.sammlungsPins().mapNotNull { Sammlungen.nach(it) }
    val unten = Schnellzugriff.hoehe("sammlungen", pins.size)
    // Suche über alle Sammlungen: Titel, Felder, Notiz
    val treffer = remember(suche, liste, Sammlungen.inhalt.size) {
        val n = norm(suche)
        if (n.isBlank()) emptyList() else liste.flatMap { v ->
            val s = Sammlungen.inhalt[v.schluessel] ?: return@flatMap emptyList()
            s.sichtbar.filter { e -> norm(e.anzeigeTitel).contains(n) || e.werte.values.any { norm(it).contains(n) } || norm(e.notiz).contains(n) }.map { Triple(v, s, it) }
        }.take(200)
    }
    val kopf = @Composable {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            GrossKopf("Sammlungen", unter = when (liste.size) { 0 -> null; 1 -> "1 Sammlung"; else -> "${liste.size} Sammlungen" }) { KontoKnopf(oeffnen) }
            if (liste.isNotEmpty()) {
                Box(Modifier.padding(horizontal = 16.dp)) {
                    Feld(suche, { suche = it }, "In allen Sammlungen suchen", symbol = Symbole.Suchen, hintergrund = Farbe.flaeche, form = CircleShape, aktion = ImeAction.Search)
                }
                if (suche.isBlank()) SichtKnoepfe("sammlungen-sicht", SammelSicht.GALERIE)
            }
        }
    }
    val oeffneV = { v: SammlungsVerweis -> oeffnen(SammlungSeite.Uebersicht(v.id)) }
    Aktualisieren({ liste.forEach { v -> Sammlungen.aktualisieren(v) } }) {
        when {
            suche.isNotBlank() -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 112.dp + unten), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                item { Box(Modifier.padding(bottom = 8.dp)) { kopf() } }
                if (treffer.isEmpty()) item { Leer(Symbole.NichtsGefunden, "Nichts gefunden", "Kein Eintrag in deinen Sammlungen passt zu „$suche“.") }
                itemsIndexed(treffer, key = { _, t -> t.first.id + ":" + t.third.id }) { i, (v, s, e) ->
                    EintragZeile(v, s, e, gruppenForm(i, treffer.size), unterText = v.name) { oeffnen(SammlungSeite.EintragS(v.id, e.id)) }
                }
            }
            sicht == SammelSicht.LISTE || sicht == SammelSicht.DETAILS -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 112.dp + unten),
                verticalArrangement = Arrangement.spacedBy(if (sicht == SammelSicht.DETAILS) 0.dp else 3.dp)) {
                item { Box(Modifier.padding(bottom = 8.dp)) { kopf() } }
                itemsIndexed(liste, key = { _, v -> v.schluessel }) { i, v ->
                    val s = Sammlungen.inhalt[v.schluessel]
                    val anzahl = s?.sichtbar?.size?.let { if (it == 1) "1 Eintrag" else "$it Einträge" } ?: "Lädt …"
                    val bild = @Composable { m: Modifier -> SammlungsBild(v, m) }
                    if (sicht == SammelSicht.DETAILS) DetailMedienZeile({ bild(Modifier.fillMaxSize()) }, v.name, s?.let { Vorlagen.von(it.def.vorlage).name },
                        listOf(anzahl to 90)) { oeffneV(v) }
                    else Zeile(v.name, anzahl, gruppenForm(i, liste.size), onClick = { oeffneV(v) }, onLang = { menue = v }) {
                        bild(Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)))
                    }
                }
            }
            else -> LazyVerticalGrid(GridCells.Adaptive(if (sicht == SammelSicht.MINIATUR) 92.dp else 132.dp), Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 112.dp + unten),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.randlos()) { kopf() } }
                if (liste.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Leer(Symbole.Sammlung, "Deine eigenen Sammlungen",
                            "Rezepte, Anleitungen, Verträge, Bücher – alles, was in deiner Cloud liegt, schön aufbereitet. Mit eigenen Feldern, Bildern und Kategorien.")
                        Knopf("Erste Sammlung anlegen", art = KnopfArt.HAUPT, symbol = Symbole.Plus) { oeffnen(SammlungSeite.Neu) }
                    }
                }
                items(liste, key = { it.schluessel }) { v -> SammlungKarte(v, klein = sicht == SammelSicht.MINIATUR, lang = { menue = v }) { oeffneV(v) } }
            }
        }
        AngepinntLeiste("sammlungen", pins.map { v ->
            LeistenEintrag(v.schluessel, v.name, { Box(Modifier.size(56.dp).clip(CircleShape)) { SammlungsBild(v, Modifier.fillMaxSize()) } }) { oeffneV(v) }
        }, Modifier.align(Alignment.BottomCenter)) { pinsBearbeiten = true }
        if (liste.isNotEmpty()) SchwebeKnopf("Neue Sammlung", Symbole.Plus, Modifier.align(Alignment.BottomEnd).padding(bottom = unten)) { oeffnen(SammlungSeite.Neu) }
    }
    menue?.let { v ->
        val an = v.id in Schnellzugriff.sammlungsPins()
        Blatt({ menue = null }) {
            BlattKopf(v.name, "Sammlung") { Box(Modifier.size(48.dp).clip(RoundedCornerShape(16.dp))) { SammlungsBild(v, Modifier.fillMaxSize()) } }
            BlattPunkt(Symbole.Anheften, if (an) "Nicht mehr anpinnen" else "Anpinnen", unter = if (an) null else "Unten in „Sammlungen“, mit dem Daumen erreichbar") {
                menue = null; Meldungen.zeigen(if (Schnellzugriff.sammlungsPinUmschalten(v.id)) "„${v.name}“ angepinnt" else "„${v.name}“ gelöst")
            }
            BlattPunkt(Symbole.Einstellungen, "Einstellungen der Sammlung") { menue = null; oeffnen(SammlungSeite.Einstellungen(v.id)) }
        }
    }
    if (pinsBearbeiten) PinsBearbeiten("Angepinnte Sammlungen", pins.map { it.name }, { pinsBearbeiten = false },
        nachVorn = { i -> Schnellzugriff.sammlungsPinsSetzen(pins.map { it.id }.toMutableList().apply { add(i - 1, removeAt(i)) }) },
        loesen = { i -> Schnellzugriff.sammlungsPinsSetzen(pins.map { it.id }.filterIndexed { j, _ -> j != i }); if (pins.size <= 1) pinsBearbeiten = false })
}

// Bild einer Sammlung: Cover, sonst Collage aus den ersten vier Bildern, sonst das Symbol der Vorlage
@Composable
fun SammlungsBild(v: SammlungsVerweis, modifier: Modifier) {
    val s = Sammlungen.inhalt[v.schluessel]
    Box(modifier) {
        if (s == null) Box(Modifier.fillMaxSize().background(Farbe.flaeche2))
        else if (s.def.cover != null) SammlungCover(v, s.def.cover, Modifier.fillMaxSize())
        else {
            val mitBild = s.sichtbar.filter { it.bild != null || it.vorschau != null }.take(4)
            if (mitBild.size >= 4) Column(Modifier.fillMaxSize()) {
                for (r in 0..1) Row(Modifier.weight(1f)) { for (k in 0..1) EintragBild(v, s, mitBild[r * 2 + k], Modifier.weight(1f).fillMaxSize(), 20.dp) }
            } else EintragBild(v, s, mitBild.firstOrNull(), Modifier.fillMaxSize(), 24.dp)
        }
    }
}

@Composable
private fun SammlungKarte(v: SammlungsVerweis, klein: Boolean = false, lang: (() -> Unit)? = null, onClick: () -> Unit) {
    val s = Sammlungen.inhalt[v.schluessel]
    Column(Modifier.antippen(form = RoundedCornerShape(20.dp, 20.dp, 6.dp, 6.dp), lang = lang, onClick = onClick)) {
        SammlungsBild(v, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(if (klein) 14.dp else 20.dp)))
        Text(v.name, style = (if (klein) Schrift.klein else Schrift.zeile).copy(fontWeight = FontWeight.SemiBold), color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = if (klein) 4.dp else 8.dp, start = 2.dp))
        if (!klein) Text(listOfNotNull(s?.sichtbar?.size?.let { if (it == 1) "1 Eintrag" else "$it Einträge" }, if (Bereiche.istAngeheftet(v.id)) "in der Leiste" else null)
            .joinToString(" · ").ifBlank { "Lädt …" }, style = Schrift.klein, color = Farbe.leise, maxLines = 1, modifier = Modifier.padding(start = 2.dp))
    }
}

// ══ Neue Sammlung: Vorlage → Ordner → Name ══
@Composable
fun SammlungNeu(oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val scope = rememberCoroutineScope()
    var vorlage by remember { mutableStateOf<Vorlage?>(null) }
    var ort by remember { mutableStateOf<Ablage?>(null) }
    var waehlen by remember { mutableStateOf(false) }
    var standardWahl by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var laeuft by remember { mutableStateOf(false) }
    if (waehlen) {
        OrdnerWaehler("Ordner für „${name.ifBlank { vorlage?.name ?: "" }}“", Standardordner.von("sammlungen"), { waehlen = false }, verb = "nehmen") { a -> ort = a; waehlen = false }
        return
    }
    if (standardWahl) {
        OrdnerWaehler("Standardordner für Sammlungen", null, { standardWahl = false }, verb = "festlegen") { a -> Standardordner.setzen("sammlungen", a); standardWahl = false }
        return
    }
    // Vorschlag: <Standardordner>/<Name> – solange kein anderer Ordner gewählt ist
    val vorschlag = Standardordner.vorschlag("sammlungen", name.ifBlank { vorlage?.name ?: "" })
    fun anlegen() {
        val vl = vorlage ?: return; val a = ort ?: vorschlag ?: return
        laeuft = true
        scope.launch {
            runCatching {
                if (ort == null) Api.ordnerAnlegen(a.repo, a.pfad)          // neuer Unterordner im Standardordner
                val v = Sammlungen.anlegen(a, false, vl.def().copy(name = name.trim().ifBlank { vl.name }))
                runCatching { Sammlungen.aktualisieren(v) }
                v
            }.onSuccess { v -> zurueck(); oeffnen(SammlungSeite.Uebersicht(v.id)) }
                .onFailure { Meldungen.zeigen("Nicht angelegt: ${if (it is java.io.IOException) "keine Verbindung zur Cloud" else it.message}"); laeuft = false }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { GrossKopf("Neue Sammlung", null, if (vorlage == null) "Womit fangen wir an?" else "Fast fertig", zurueck) }
        if (vorlage == null) {
            items(Vorlagen.alle, key = { it.id }) { vl ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).antippen(form = RoundedCornerShape(22.dp), federn = false) { vorlage = vl; name = vl.name }
                    .background(Farbe.flaeche).padding(16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(52.dp).clip(RoundedCornerShape(16.dp)).background(Color(vl.farbe).copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                        Icon(vl.symbol, null, tint = Color(vl.farbe), modifier = Modifier.size(28.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(vl.name, style = Schrift.zeile.copy(fontWeight = FontWeight.SemiBold), color = Farbe.text)
                        Text(vl.unter, style = Schrift.klein, color = Farbe.leise)
                    }
                }
            }
            item { Text("Felder, Kategorien und Darstellung lassen sich später jederzeit ändern.", style = Schrift.klein, color = Farbe.leise,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
        } else {
            val vl = vorlage!!
            item {
                Karte {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(vl.symbol, null, tint = Color(vl.farbe), modifier = Modifier.size(26.dp))
                        Text(vl.name, style = Schrift.abschnitt, color = Farbe.text, modifier = Modifier.weight(1f))
                        Knopf("Ändern", art = KnopfArt.TEXT) { vorlage = null }
                    }
                    Text("Felder: " + vl.def().felder.joinToString(", ") { it.name }, style = Schrift.klein, color = Farbe.leise)
                }
            }
            item {
                Karte {
                    Text("Name", style = Schrift.abschnitt, color = Farbe.text)
                    Feld(name, { name = it }, vl.name)
                }
            }
            item {
                Karte {
                    Text("Ordner in der Cloud", style = Schrift.abschnitt, color = Farbe.text)
                    val ziel = ort ?: vorschlag
                    Text(when {
                        ort != null -> ortText(ort!!.repoName, ort!!.pfad)
                        vorschlag != null -> "Neu: " + ortText(vorschlag.repoName, vorschlag.pfad)
                        else -> "Noch kein Standardordner – wähle, wo die Sammlung liegen soll."
                    }, style = Schrift.zeile, color = if (ziel == null) Farbe.leise else Farbe.text)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Knopf(if (ziel == null) "Ordner wählen" else "Anderen Ordner", symbol = Symbole.OrdnerOffen) { waehlen = true }
                        if (ort != null && vorschlag != null) Knopf("Vorschlag", art = KnopfArt.TEXT) { ort = null }
                        if (Standardordner.von("sammlungen") == null) Knopf("Standardordner festlegen", art = KnopfArt.TEXT) { standardWahl = true }
                    }
                    Text(if (vl.def().art == EintragArt.ORDNER) "Jeder Unterordner wird ein Eintrag – mit allen Dateien darin." else "Jede Datei im Ordner (auch in Unterordnern) wird ein Eintrag.",
                        style = Schrift.klein, color = Farbe.leise)
                }
            }
            item {
                Box(Modifier.padding(horizontal = 16.dp)) {
                    Knopf(if (laeuft) "Wird angelegt …" else "Sammlung anlegen", Modifier.fillMaxWidth(), KnopfArt.HAUPT, aktiv = (ort ?: vorschlag) != null && !laeuft, symbol = Symbole.Haken) { anlegen() }
                }
            }
        }
    }
}

// ══ Übersicht einer Sammlung ══
private fun sortieren(s: Sammlung, liste: List<SammelEintrag>): List<SammelEintrag> {
    val d = s.def
    val f = d.feld(d.sortierung)
    val sortiert = when {
        d.sortierung == "neu" -> liste.sortedByDescending { it.angelegt }
        f == null -> liste.sortedBy { norm(it.anzeigeTitel) }
        f.typ in setOf(FeldTyp.ZAHL, FeldTyp.DAUER, FeldTyp.STERNE) ->
            liste.sortedWith(compareBy<SammelEintrag> { it.wert(f).replace(',', '.').toDoubleOrNull() == null }.thenBy { it.wert(f).replace(',', '.').toDoubleOrNull() ?: 0.0 }.thenBy { norm(it.anzeigeTitel) })
        f.typ == FeldTyp.DATUM -> liste.sortedWith(compareBy<SammelEintrag> { datum(it.wert(f)) == null }.thenBy { datum(it.wert(f)) }.thenBy { norm(it.anzeigeTitel) })
        else -> liste.sortedWith(compareBy<SammelEintrag> { it.wert(f).isBlank() }.thenBy { norm(it.wert(f)) }.thenBy { norm(it.anzeigeTitel) })
    }
    return if (d.absteigend) sortiert.reversed() else sortiert
}

// Alle Gruppen eines Eintrags (mehrere Kategorien → mehrere Gruppen)
private fun gruppenVon(s: Sammlung, e: SammelEintrag): List<String> {
    val f = s.def.gruppe?.let { s.def.feld(it) }
    if (f != null && f.typ.mehrfach) return e.liste(f).ifEmpty { listOf("Ohne ${f.name}") }
    return listOf(gruppeVon(s, e))
}

private fun gruppeVon(s: Sammlung, e: SammelEintrag): String {
    val g = s.def.gruppe ?: return ""
    if (g == "ordner") return e.unterordner.substringAfterLast('/').ifBlank { "Hauptordner" }
    val f = s.def.feld(g) ?: return ""
    val w = e.wert(f)
    return when (f.typ) {
        FeldTyp.JANEIN -> "${f.name}: " + if (w == "1") "ja" else "nein"
        FeldTyp.SCHLAGWORTE -> e.liste(f).firstOrNull() ?: "Ohne ${f.name}"
        else -> w.ifBlank { "Ohne ${f.name}" }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SammlungUebersicht(id: String, oeffnen: (Seite) -> Unit, zurueck: () -> Unit, wurzel: Boolean = false) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val v = Sammlungen.nach(id) ?: return NichtDa("Sammlung", zurueck)
    val s = Sammlungen.inhalt[v.schluessel] ?: return NichtDa(v.name, zurueck)
    val vorlage = Vorlagen.von(s.def.vorlage)
    var suche by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf<String?>(null) }
    var neu by remember { mutableStateOf(false) }
    var linkFenster by remember { mutableStateOf(false) }
    var ordnerFenster by remember { mutableStateOf(false) }
    var hochladen by remember { mutableStateOf<String?>(null) }
    // Mehrere auswählen (lange drücken) → gemeinsame Angaben auf einmal bearbeiten
    var auswahl by remember { mutableStateOf(setOf<String>()) }
    val waehlen = auswahl.isNotEmpty()
    androidx.activity.compose.BackHandler(waehlen) { auswahl = emptySet() }
    fun umschalten(e: SammelEintrag) { auswahl = if (e.id in auswahl) auswahl - e.id else auswahl + e.id }
    val erlaubnis = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(id) {
        runCatching { Sammlungen.aktualisieren(v) }.onFailure { Meldungen.zeigen("Nicht abgeglichen: ${if (it is java.io.IOException) "keine Verbindung zur Cloud" else it.message}") }
    }
    // Erinnerungen brauchen die Erlaubnis für Benachrichtigungen
    LaunchedEffect(s.def.felder.any { it.erinnern }) {
        if (s.def.felder.any { it.erinnern } && android.os.Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(c, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            erlaubnis.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }
    val waehler = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            var ok = 0
            for ((i, uri) in uris.withIndex()) {
                var name = "Datei"; var groesse = -1L
                c.contentResolver.query(uri, null, null, null, null)?.use { cur ->
                    if (cur.moveToFirst()) {
                        cur.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = cur.getString(it) ?: name }
                        cur.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !cur.isNull(it) }?.let { groesse = cur.getLong(it) }
                    }
                }
                hochladen = "Lädt hoch · ${i + 1} von ${uris.size}"
                runCatching { Api.hochladen(v.repo, v.pfad.ifEmpty { "/" }, Geteilt.sauber(name), groesse, { c.contentResolver.openInputStream(uri)!! }) { _, _ -> } }
                    .onSuccess { ok++ }.onFailure { Meldungen.zeigen("„$name“ nicht hochgeladen: ${it.message}") }
            }
            hochladen = null
            if (ok > 0) { Meldungen.zeigen(if (ok == 1) "1 Datei hinzugefügt" else "$ok Dateien hinzugefügt"); runCatching { Sammlungen.aktualisieren(v) } }
        }
    }

    val gruppenFeld = s.def.feld(s.def.gruppe)
    val gruppenWerte = remember(s, gruppenFeld) {
        when {
            s.def.gruppe == "ordner" -> s.sichtbar.map { gruppeVon(s, it) }.distinct().sorted()
            gruppenFeld?.typ == FeldTyp.KATEGORIE -> s.werteVon(gruppenFeld).filter { w -> s.sichtbar.any { e -> e.liste(gruppenFeld).any { it.equals(w, true) } } }
            else -> emptyList()
        }
    }
    // Schnellfilter (Kennung beginnt mit „§“): Zuletzt hinzugefügt · Frist bald · Ohne Kategorie · Gut bewertet
    val datumFelder = s.def.felder.filter { it.typ == FeldTyp.DATUM }
    val sterneFeld = s.def.felder.firstOrNull { it.typ == FeldTyp.STERNE }
    val katFelder = s.def.felder.filter { it.typ == FeldTyp.KATEGORIE }
    val heute = LocalDate.now()
    fun fristBald(e: SammelEintrag) = datumFelder.any { f -> datum(e.wert(f))?.let { !it.isBefore(heute) && !it.isAfter(heute.plusDays(30)) } == true }
    fun ohneKategorie(e: SammelEintrag) = katFelder.isNotEmpty() && katFelder.all { f -> e.liste(f).isEmpty() }
    fun gutBewertet(e: SammelEintrag) = sterneFeld?.let { f -> (e.wert(f).replace(',', '.').toDoubleOrNull() ?: 0.0) >= 4.0 } == true
    val schnell = remember(s) {
        buildList {
            if (s.sichtbar.size > 1) add("§neu" to "Zuletzt hinzugefügt")
            if (s.sichtbar.any(::fristBald)) add("§frist" to "Frist bald")
            if (s.sichtbar.any(::ohneKategorie)) add("§ohne" to "Ohne Kategorie")
            if (s.sichtbar.any(::gutBewertet)) add("§gut" to "★ 4+")
        }
    }
    val gefiltert = remember(s, suche, filter) {
        val n = norm(suche)
        val treffer = s.sichtbar.filter { e ->
            (filter == null || filter!!.startsWith("§") || gruppenVon(s, e).any { it.equals(filter, true) }) &&
                (n.isBlank() || norm(e.anzeigeTitel).contains(n) || e.werte.values.any { norm(it).contains(n) } || norm(e.notiz).contains(n))
        }
        when (filter) {
            // die 20 neuesten, Neuestes zuerst – unabhängig von der Sortierung der Sammlung
            "§neu" -> treffer.sortedByDescending { it.angelegt.takeIf { a -> a > 0 } ?: it.geaendert }.take(20)
            "§frist" -> treffer.filter(::fristBald).sortedBy { e -> datumFelder.mapNotNull { datum(e.wert(it)) }.filter { !it.isBefore(heute) }.minOrNull() }
            "§ohne" -> sortieren(s, treffer.filter(::ohneKategorie))
            "§gut" -> treffer.filter(::gutBewertet).sortedByDescending { e -> sterneFeld?.let { e.wert(it).replace(',', '.').toDoubleOrNull() } ?: 0.0 }
            else -> sortieren(s, treffer)
        }
    }
    val gruppen: List<Pair<String, List<SammelEintrag>>> = remember(gefiltert, filter) {
        if (s.def.gruppe == null || filter != null || suche.isNotBlank()) listOf("" to gefiltert)
        else {
            val reihenfolge = gruppenWerte.map { norm(it) }
            gefiltert.flatMap { e -> gruppenVon(s, e).map { it to e } }.groupBy({ it.first }, { it.second }).toList().sortedWith(compareBy({ it.first.startsWith("Ohne ") }, { reihenfolge.indexOf(norm(it.first)).let { i -> if (i < 0) Int.MAX_VALUE else i } }, { norm(it.first) }))
        }
    }
    val kopf = @Composable {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            GrossKopf(s.def.name, if (wurzel) null else "Sammlung",
                listOfNotNull(if (s.sichtbar.size == 1) "1 Eintrag" else "${s.sichtbar.size} Einträge", if (v.nurLesen) "nur lesen" else null).joinToString(" · "),
                if (wurzel) null else zurueck) {
                RundKnopf(Symbole.Einstellungen, "Einstellungen der Sammlung") { oeffnen(SammlungSeite.Einstellungen(id)) }
                if (wurzel) KontoKnopf(oeffnen)
            }
            SichtKnoepfe("sammlung-sicht:$id", if (s.def.ansicht == SammlungsAnsicht.LISTE) SammelSicht.LISTE else SammelSicht.GALERIE)
            s.def.cover?.let { k ->
                SammlungCover(v, k, Modifier.padding(horizontal = 16.dp).fillMaxWidth().aspectRatio(2.2f).clip(RoundedCornerShape(24.dp))
                    .then(if (v.nurLesen) Modifier else Modifier.antippen(federn = false) { oeffnen(SammlungSeite.Einstellungen(id)) }))
            }
            Box(Modifier.padding(horizontal = 16.dp)) {
                Feld(suche, { suche = it }, "In „${s.def.name}“ suchen", symbol = Symbole.Suchen, hintergrund = Farbe.flaeche, form = CircleShape, aktion = ImeAction.Search)
            }
            if (gruppenWerte.size > 1 || schnell.isNotEmpty()) LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Chip("Alle", gewaehlt = filter == null) { filter = null } }
                items(schnell) { (k, t) -> Chip(t, gewaehlt = filter == k) { filter = if (filter == k) null else k } }
                items(gruppenWerte) { w -> Chip(w, gewaehlt = filter.equals(w, true)) { filter = if (filter.equals(w, true)) null else w } }
            }
            if (Sammlungen.laedt[v.schluessel] == true) Box(Modifier.padding(horizontal = 16.dp)) { Band("Gleicht mit dem Ordner ab …", Symbole.Abgleichen, Farbe.akzent, Farbe.akzentFlaeche) }
            hochladen?.let { Box(Modifier.padding(horizontal = 16.dp)) { Band(it, Symbole.Hochladen, Farbe.akzent, Farbe.akzentFlaeche) } }
        }
    }
    val sicht = SammelSicht.valueOf(Merker.text("sammlung-sicht:$id", if (s.def.ansicht == SammlungsAnsicht.LISTE) "LISTE" else "GALERIE"))
    val zu = Merker.menge("sammlung-zu:$id")
    // Kopf einer Gruppe (Kategorie): antippen klappt ein und aus – gemerkt je Sammlung
    val gruppenKopf = @Composable { g: String, n: Int ->
        Row(Modifier.fillMaxWidth().antippen(federn = false) { Merker.umschalten("sammlung-zu:$id", g) }.padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { AbschnittTitel("$g · $n") }
            Icon(if (g in zu) Symbole.Aufklappen else Symbole.Zuklappen, if (g in zu) "Aufklappen" else "Zuklappen", tint = Farbe.leise, modifier = Modifier.size(22.dp))
        }
    }
    val oeffneE = { e: SammelEintrag -> if (waehlen) umschalten(e) else oeffnen(SammlungSeite.EintragS(id, e.id)) }
    // Details: nur Spalten, die irgendwo einen Wert haben (sonst nähmen leere Spalten dem Titel den Platz)
    val detailFelder = remember(s) { s.def.felder.filter { f -> f.aufKarte && f.typ != FeldTyp.LANGTEXT && s.sichtbar.any { it.wert(f).isNotBlank() } }.take(2) }
    val langE = { e: SammelEintrag -> if (v.nurLesen) null else ({ umschalten(e) }) }
    Aktualisieren({ Sammlungen.aktualisieren(v) }) {
        if (sicht == SammelSicht.GALERIE || sicht == SammelSicht.MINIATUR) {
            val klein = sicht == SammelSicht.MINIATUR
            LazyVerticalGrid(GridCells.Adaptive(if (klein) 84.dp else if (s.def.bildFormat < 0.9f) 96.dp else 132.dp), Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 112.dp), horizontalArrangement = Arrangement.spacedBy(if (klein) 8.dp else 12.dp),
                verticalArrangement = Arrangement.spacedBy(if (klein) 10.dp else 14.dp)) {
                item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.randlos()) { kopf() } }
                if (gefiltert.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.randlos()) { LeereSammlung(s, suche) } }
                gruppen.forEach { (g, liste) ->
                    if (g.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }, key = "g:$g") { Box(Modifier.randlos()) { gruppenKopf(g, liste.size) } }
                    if (g.isEmpty() || g !in zu) items(liste, key = { "$g:${it.id}" }) { e ->
                        if (klein) MiniaturKachel(v, s, e, gewaehlt = if (waehlen) e.id in auswahl else null, lang = langE(e)) { oeffneE(e) }
                        else EintragKachel(v, s, e, gewaehlt = if (waehlen) e.id in auswahl else null, lang = langE(e)) { oeffneE(e) }
                    }
                }
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 112.dp), verticalArrangement = Arrangement.spacedBy(if (sicht == SammelSicht.DETAILS) 0.dp else 3.dp)) {
                item { Box(Modifier.padding(bottom = 8.dp)) { kopf() } }
                if (gefiltert.isEmpty()) item { LeereSammlung(s, suche) }
                gruppen.forEach { (g, liste) ->
                    if (g.isNotEmpty()) item(key = "g:$g") { gruppenKopf(g, liste.size) }
                    if (g.isEmpty() || g !in zu) itemsIndexed(liste, key = { _, e -> "$g:${e.id}" }) { i, e ->
                        if (sicht == SammelSicht.DETAILS) DetailMedienZeile({ EintragBild(v, s, e, Modifier.fillMaxSize(), 18.dp) }, e.anzeigeTitel, kartenText(s, e),
                            detailFelder.map { f -> wertText(f, e.wert(f)) to 72 }) { oeffneE(e) }
                        else EintragZeile(v, s, e, gruppenForm(i, liste.size), gewaehlt = if (waehlen) e.id in auswahl else null, lang = langE(e)) { oeffneE(e) }
                    }
                }
            }
        }
        if (!v.nurLesen && !waehlen) SchwebeKnopf("Neu", Symbole.Plus, Modifier.align(Alignment.BottomEnd)) {
            if (s.def.vorlage == "rezepte" || s.def.vorlage == "buecher") neu = true else oeffnen(SammlungSeite.Bearbeiten(id, null))
        }
        // Auswahlleiste oben
        if (waehlen) Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Farbe.grund).statusBarsPadding().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            RundKnopf(Symbole.Schliessen, "Auswahl beenden") { auswahl = emptySet() }
            Text("${auswahl.size} gewählt", style = Schrift.titel.copy(fontSize = 18.sp), color = Farbe.text, modifier = Modifier.weight(1f))
            RundKnopf(Symbole.AlleWaehlen, if (auswahl.size == gefiltert.size) "Keine" else "Alle") {
                auswahl = if (auswahl.size == gefiltert.size) emptySet() else gefiltert.map { it.id }.toSet()
            }
            Knopf("Bearbeiten", art = KnopfArt.HAUPT, symbol = Symbole.Bearbeiten) {
                val ids = gefiltert.map { it.id }.filter { it in auswahl }
                auswahl = emptySet()
                oeffnen(SammlungSeite.MehrereBearbeiten(id, ids))
            }
        }
    }
    if (neu) Blatt({ neu = false }) {
        BlattKopf("Neu in „${s.def.name}“", ortText(v.repoName, v.pfad)) { Icon(vorlage.symbol, null, tint = Color(vorlage.farbe), modifier = Modifier.size(32.dp)) }
        if (s.def.vorlage == "rezepte") BlattPunkt(Symbole.Link, "Rezept aus einem Link", unter = "Webseite einfügen – Zutaten, Zeit und Bild kommen von selbst") { neu = false; linkFenster = true }
        if (s.def.vorlage == "buecher") BlattPunkt(Symbole.Strichcode, "Buch über ISBN oder Titel", unter = "Angaben und Cover aus Open Library") { neu = false; oeffnen(SammlungSeite.BuchSuche(id, null)) }
        BlattPunkt(Symbole.Notiz, "Neuer Eintrag", unter = "Angaben, Bild – auf Wunsch mit Datei") { neu = false; oeffnen(SammlungSeite.Bearbeiten(id, null)) }
        if (s.def.art == EintragArt.DATEIEN) BlattPunkt(Symbole.Hochladen, "Mehrere Dateien hinzufügen", unter = "Vom Handy in den Ordner der Sammlung") { neu = false; waehler.launch(arrayOf("*/*")) }
    }
    if (linkFenster) RezeptLinkFenster(v, { linkFenster = false }) { e -> linkFenster = false; oeffnen(SammlungSeite.EintragS(id, e.id)) }
    if (ordnerFenster) AnlegenFenster("Neuer Eintrag", Symbole.OrdnerNeu, "Ein Unterordner in „${s.def.name}“ – darin landen später Anleitung, Rechnung & Co.", "Name, z. B. Waschmaschine",
        s.sichtbar.mapNotNull { it.pfad?.trim('/') }, { ordnerFenster = false }, anlegen = { n -> Api.ordnerNeu(v.repo, v.absolut(n)); Sammlungen.aktualisieren(v) }) { n, _ ->
        ordnerFenster = false
        oeffnen(SammlungSeite.Bearbeiten(id, SammelEintrag.idFuer("/$n")))
    }
}

@Composable
private fun LeereSammlung(s: Sammlung, suche: String) {
    Box(Modifier.padding(top = 24.dp)) {
        if (suche.isNotBlank()) Leer(Symbole.NichtsGefunden, "Nichts gefunden", "Kein Eintrag passt zu „$suche“.")
        else Leer(Vorlagen.von(s.def.vorlage).symbol, "Noch leer",
            if (s.def.art == EintragArt.ORDNER) "Lege Unterordner im Ordner der Sammlung an – oder tippe auf „Neu“." else "Lege Dateien in den Ordner der Sammlung – oder tippe auf „Neu“.")
    }
}

@Composable
private fun EintragKachel(v: SammlungsVerweis, s: Sammlung, e: SammelEintrag, gewaehlt: Boolean? = null, lang: (() -> Unit)? = null, onClick: () -> Unit) {
    Column(Modifier.antippen(form = RoundedCornerShape(18.dp, 18.dp, 6.dp, 6.dp), lang = lang, onClick = onClick)) {
        Box {
            EintragBild(v, s, e, Modifier.fillMaxWidth().aspectRatio(s.def.bildFormat).clip(RoundedCornerShape(18.dp)))
            if (gewaehlt != null) AuswahlKreis(gewaehlt, Modifier.align(Alignment.TopStart).padding(8.dp))
        }
        Text(e.anzeigeTitel, style = Schrift.zeile.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp), color = Farbe.text, maxLines = 2,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp, start = 2.dp, end = 2.dp))
        kartenText(s, e)?.let { Text(it, style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 2.dp)) }
        frist(s, e)?.let { (t, f) -> Text(t, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = f, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 2.dp)) }
    }
}

// Miniatur: nur Bild und kurzer Titel – viele auf einen Blick
@Composable
private fun MiniaturKachel(v: SammlungsVerweis, s: Sammlung, e: SammelEintrag, gewaehlt: Boolean? = null, lang: (() -> Unit)? = null, onClick: () -> Unit) {
    Column(Modifier.antippen(form = RoundedCornerShape(12.dp), lang = lang, onClick = onClick)) {
        Box {
            EintragBild(v, s, e, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp)), 20.dp)
            if (gewaehlt != null) AuswahlKreis(gewaehlt, Modifier.align(Alignment.TopStart).padding(4.dp))
        }
        Text(e.anzeigeTitel, style = Schrift.mini.copy(fontWeight = FontWeight.SemiBold), color = Farbe.text, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp))
    }
}

// Umschalter Galerie · Miniatur · Liste · Details (nur Symbole), gemerkt unter `schluessel`
@Composable
fun SichtKnoepfe(schluessel: String, standard: SammelSicht) {
    val jetzt = SammelSicht.valueOf(Merker.text(schluessel, standard.name))
    val symbole = mapOf(SammelSicht.GALERIE to Symbole.Raster, SammelSicht.MINIATUR to Symbole.MiniaturAnsicht,
        SammelSicht.LISTE to Symbole.ListenAnsicht, SammelSicht.DETAILS to Symbole.DetailAnsicht)
    Segmente(SammelSicht.entries.map { Segment(null, symbole[it]!!, it.titel) }, jetzt.ordinal, Modifier.padding(horizontal = 16.dp)) {
        Merker.setzen(schluessel, SammelSicht.entries[it].name)
    }
}

@Composable
private fun EintragZeile(v: SammlungsVerweis, s: Sammlung, e: SammelEintrag, form: androidx.compose.ui.graphics.Shape, gewaehlt: Boolean? = null,
                         lang: (() -> Unit)? = null, unterText: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).antippen(form = form, federn = false, lang = lang, onClick = onClick)
        .background(if (gewaehlt == true) Farbe.akzentFlaeche else Farbe.flaeche)
        .padding(start = 12.dp, end = 16.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        if (gewaehlt != null) AuswahlKreis(gewaehlt)
        EintragBild(v, s, e, Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)), 24.dp)
        Column(Modifier.weight(1f)) {
            Text(e.anzeigeTitel, style = Schrift.zeile, color = Farbe.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            unterText?.let { Text(it, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = Farbe.akzent, maxLines = 1) }
            kartenText(s, e)?.let { Text(it, style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            frist(s, e)?.let { (t, f) -> Text(t, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = f, maxLines = 1) }
        }
    }
}

// ── Rezept aus Link ──
@Composable
private fun RezeptLinkFenster(v: SammlungsVerweis, schliessen: () -> Unit, fertig: (SammelEintrag) -> Unit) {
    val scope = rememberCoroutineScope()
    @Suppress("DEPRECATION") val ablage = androidx.compose.ui.platform.LocalClipboardManager.current
    var url by remember { mutableStateOf(ablage.getText()?.text?.trim()?.takeIf { it.startsWith("http") } ?: "") }
    var laeuft by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    Fenster(schliessen, "Rezept aus einem Link", Symbole.Link, "Adresse der Rezeptseite einfügen. Zutaten, Zubereitung, Zeit und Bild übernimmt Sortaurus – das Rezept landet als Datei in der Sammlung.") {
        Feld(url, { url = it; problem = null }, "https://…", tastatur = KeyboardType.Uri, symbol = Symbole.Link, autofokus = true)
        problem?.let { Text(it, style = Schrift.klein, color = Farbe.rot) }
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT) { schliessen() }
            Knopf(if (laeuft) "Holt …" else "Übernehmen", art = KnopfArt.HAUPT, aktiv = url.startsWith("http") && !laeuft) {
                laeuft = true
                scope.launch {
                    runCatching { SammlungNetz.rezeptAblegen(v, SammlungNetz.rezept(url.trim())) }
                        .onSuccess { Meldungen.zeigen("„${it.anzeigeTitel}“ ist in der Sammlung"); fertig(it) }
                        .onFailure { problem = if (it is java.io.IOException) "Nicht erreichbar: ${it.message}" else it.message; laeuft = false }
                }
            }
        }
    }
}

// ══ Ein Eintrag ══
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EintragSeite(id: String, eid: String, oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val v = Sammlungen.nach(id) ?: return NichtDa("Eintrag", zurueck)
    val s = Sammlungen.inhalt[v.schluessel] ?: return NichtDa("Eintrag", zurueck)
    val e = s.eintrag(eid) ?: return NichtDa("Eintrag", zurueck)
    var loeschen by remember { mutableStateOf(false) }
    var bildWahl by remember { mutableStateOf(false) }
    VorschaubildWahl(bildWahl, e.bild != null, { bildWahl = false }) { k ->
        scope.launch {
            runCatching { Sammlungen.eintragSpeichern(v, e.copy(bild = k), listOfNotNull(k)) }
                .onSuccess { Meldungen.zeigen(if (k == null) "Eigenes Bild entfernt" else "Vorschaubild gespeichert") }
                .onFailure { Meldungen.zeigen("Nicht gespeichert: ${if (it is java.io.IOException) "keine Verbindung zur Cloud" else it.message}") }
        }
    }
    fun dateiOeffnen(rel: String, bekannt: Eintrag?) {
        scope.launch {
            val d = bekannt ?: Sammlungen.dateien[v.schluessel]?.get(rel)
                ?: runCatching { Api.ordner(v.repo, v.absolut(rel.substringBeforeLast('/', "")).ifEmpty { "/" }).firstOrNull { it.name == rel.substringAfterLast('/') } }.getOrNull()
            if (d == null) { Meldungen.zeigen("Die Datei ist nicht mehr da"); return@launch }
            val ordner = v.absolut(rel).substringBeforeLast('/').ifEmpty { "/" }
            oeffnen(Seite.Ansicht(Quelle.Fern(v.bib, v.absolut(rel), d), ortText(v.repoName, ordner)))
        }
    }
    val kats = s.def.felder.filter { it.typ == FeldTyp.KATEGORIE || it.typ == FeldTyp.SCHLAGWORTE }.flatMap { f -> e.liste(f) }
    val zeilen = s.def.felder.filter { it.typ !in setOf(FeldTyp.LANGTEXT, FeldTyp.KATEGORIE, FeldTyp.SCHLAGWORTE) && e.wert(it).isNotBlank() }
    val lang = s.def.felder.filter { it.typ == FeldTyp.LANGTEXT && e.wert(it).isNotBlank() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Box {
                // Antippen zeigt das Bild groß (mit Zoom); ändern über den Stift unten rechts
                fun bildZeigen(): Boolean {
                    e.bild?.let { b -> Sammlungen.bildDatei(b).takeIf { it.isFile }?.let { oeffnen(Seite.Ansicht(Quelle.Lokal(it), e.anzeigeTitel)); return true } }
                    e.vorschau?.let { p -> val abs = v.absolut(p)
                        if (Art.von(abs) == Art.BILD) { oeffnen(Seite.Ansicht(Quelle.Fern(v.bib, abs, Eintrag(abs.substringAfterLast('/'), false, 0, 0, e.vorschauId)), e.anzeigeTitel)); return true } }
                    return false
                }
                EintragBild(v, s, e, Modifier.fillMaxWidth().aspectRatio(if (s.def.bildFormat < 0.9f) 1f else 4f / 3f)
                    .antippen(federn = false) { if (!bildZeigen() && !v.nurLesen) bildWahl = true }, 64.dp)
                // oben nur Zurück (und Hell/Dunkel); Vorschaubild und Bearbeiten unten am Bild – mit dem Daumen erreichbar
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp)) {
                    RundKnopf(Symbole.Zurueck, "Zurück", hintergrund = Farbe.flaeche, onClick = zurueck)
                    Spacer(Modifier.weight(1f))
                    ThemaKnopf(hintergrund = Farbe.flaeche)
                }
                if (!v.nurLesen) Row(Modifier.align(Alignment.BottomEnd).padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RundKnopf(Symbole.BildNeu, "Vorschaubild ändern", hintergrund = Farbe.flaeche) { bildWahl = true }
                    RundKnopf(Symbole.Bearbeiten, "Bearbeiten", hintergrund = Farbe.flaeche) { oeffnen(SammlungSeite.Bearbeiten(id, eid)) }
                }
            }
        }
        item {
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(e.anzeigeTitel, style = Schrift.anzeige.copy(fontSize = 28.sp, lineHeight = 33.sp), color = Farbe.text)
                if (kats.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { kats.forEach { Chip(it) } }
            }
        }
        if (e.pfad != null && !e.ordner) item {
            Box(Modifier.padding(horizontal = 16.dp)) {
                Knopf("${Art.von(e.pfad).let { if (it == Art.PDF) "PDF" else if (it == Art.BILD) "Bild" else "Datei" }} öffnen", Modifier.fillMaxWidth(), KnopfArt.HAUPT,
                    symbol = Symbole.AndereApp) { dateiOeffnen(e.pfad, null) }
            }
        }
        if (zeilen.isNotEmpty()) item {
            Karte {
                zeilen.forEach { f ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Icon(f.typ.symbol, null, tint = Farbe.leise, modifier = Modifier.size(20.dp))
                        Column(Modifier.weight(1f)) {
                            Text(f.name, style = Schrift.klein, color = Farbe.leise)
                            val w = e.wert(f)
                            if (f.typ == FeldTyp.LINK) Text(w, style = Schrift.zeile, color = Farbe.akzent, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.antippen { runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(w))) } })
                            else Text(wertText(f, w), style = Schrift.zeile, color = Farbe.text)
                            fristText(f, w, mitName = false)?.let { (t, farbe) -> Text(t, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = farbe) }
                        }
                    }
                }
            }
        }
        lang.forEach { f ->
            item(key = "lang:${f.id}") {
                Karte {
                    Text(f.name, style = Schrift.abschnitt, color = Farbe.text)
                    Text(e.wert(f), style = Schrift.text, color = Farbe.text)
                }
            }
        }
        if (e.notiz.isNotBlank()) item { Karte { Text("Notiz", style = Schrift.abschnitt, color = Farbe.text); Text(e.notiz, style = Schrift.text, color = Farbe.text) } }
        if (e.link.isNotBlank() && s.def.felder.none { it.typ == FeldTyp.LINK && e.wert(it) == e.link }) item {
            Box(Modifier.padding(horizontal = 8.dp)) {
                Knopf("Webseite öffnen", art = KnopfArt.TEXT, symbol = Symbole.Link) { runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(e.link))) } }
            }
        }
        // Ordner-Einträge (Projekte, Geräte, Verträge): Inhalt nach Art – Notizen, Dokumente, Bilder, Ordner – mit Knöpfen zum Ergänzen
        if (e.ordner && e.pfad != null) item(key = "projekt") { ProjektBereich(v, e, oeffnen) { rel, d -> dateiOeffnen(rel, d) } }
        item {
            val angelegt = java.time.Instant.ofEpochMilli(e.angelegt.takeIf { it > 0 } ?: e.geaendert).atZone(ZoneId.systemDefault()).toLocalDate()
            Text(listOfNotNull("Hinzugefügt am ${angelegt.format(DATUM_LANG)}", e.pfad?.let { if (e.ordner) "Ordner ${it.trim('/')}" else it.trim('/') }).joinToString(" · "),
                style = Schrift.mini, color = Farbe.leise, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        }
        // Datei oder Ordner des Eintrags in „Dateien“ zeigen
        e.pfad?.let { rel -> item(key = "imordner") {
            Box(Modifier.padding(horizontal = 8.dp)) {
                Knopf("Im Ordner zeigen", art = KnopfArt.TEXT, symbol = Symbole.OrdnerOffen) { Auftraege.imOrdnerZeigen(v.repo, v.pfad.trimEnd('/') + "/" + rel.trim('/')) }
            }
        } }
        e.pfad?.takeIf { !e.ordner }?.let { rel -> item(key = "senden") {
            Box(Modifier.padding(horizontal = 8.dp)) {
                Knopf("Datei senden", art = KnopfArt.TEXT, symbol = Symbole.Teilen) { DateiAktionen.teilen(c, listOf(Objekt(v.repo, v.repoName, v.absolut(rel), false))) }
            }
        } }
        if (!v.nurLesen) item {
            Box(Modifier.padding(horizontal = 8.dp)) { Knopf("Eintrag löschen", art = KnopfArt.TEXT, symbol = Symbole.Loeschen) { loeschen = true } }
        }
    }
    if (loeschen) EintragLoeschenFenster(v, e, { loeschen = false }) { Auftraege.sammlungZurueck(id) }
}

// Löschen-Rückfrage: sagt genau, was weggeht (Eintrag, Datei bzw. Ordner mit N Einträgen); danach zurück zur Sammlung
@Composable
fun EintragLoeschenFenster(v: SammlungsVerweis, e: SammelEintrag, schliessen: () -> Unit, geloescht: () -> Unit) {
    val scope = rememberCoroutineScope()
    var anzahl by remember { mutableStateOf<Int?>(null) }
    var laeuft by remember { mutableStateOf(false) }
    LaunchedEffect(e.id) { if (e.ordner && e.pfad != null) anzahl = runCatching { Api.ordner(v.repo, v.absolut(e.pfad)).count { !it.name.startsWith(".") } }.getOrNull() }
    val cloud = Clouds.nach(Clouds.von(v.repo))?.name ?: v.repoName
    val was = when {
        e.pfad == null -> "Der Eintrag verschwindet aus der Sammlung – auch auf den anderen Geräten."
        e.ordner -> "Eintrag und Ordner „${e.pfad.trimEnd('/').substringAfterLast('/')}“" + (anzahl?.let { " mit $it ${if (it == 1) "Eintrag" else "Einträgen"}" } ?: "") +
            " – kommt in den Papierkorb von $cloud, soweit es dort einen gibt."
        else -> "Eintrag und Datei „${e.pfad.substringAfterLast('/')}“ – kommt in den Papierkorb von $cloud, soweit es dort einen gibt."
    }
    Fenster(schliessen, "„${e.anzeigeTitel}“ löschen?", Symbole.Loeschen, was) {
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT) { schliessen() }
            Knopf(if (laeuft) "Lösche …" else "Löschen", art = KnopfArt.GEFAHR, aktiv = !laeuft) {
                laeuft = true
                // App-weit, nicht im Bereich dieses Fensters: Sobald der Eintrag verschwindet, baut sich die Seite neu auf und nimmt
                // das Fenster mit – der Rest (Sammlung in der Cloud speichern, zurückspringen) muss trotzdem zu Ende laufen
                appScope.launch {
                    val r = runCatching { Sammlungen.eintragLoeschen(v, e) }
                    withContext(Dispatchers.Main) {
                        r.onSuccess { schliessen(); Meldungen.zeigen("„${e.anzeigeTitel}“ gelöscht"); geloescht() }
                            .onFailure { laeuft = false; Meldungen.zeigen("Nicht gelöscht: ${if (it is java.io.IOException) "keine Verbindung zur Cloud" else it.message}") }
                    }
                }
            }
        }
    }
}

// ══ Eintrag bearbeiten (oder neu ohne Datei) ══
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun EintragBearbeiten(id: String, eid: String?, oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val v = Sammlungen.nach(id) ?: return NichtDa("Bearbeiten", zurueck)
    val s = Sammlungen.inhalt[v.schluessel] ?: return NichtDa("Bearbeiten", zurueck)
    val alt = eid?.let { s.eintrag(it) }
    if (eid != null && alt == null) {
        // gerade angelegter Ordner: der Abgleich kommt gleich
        LaunchedEffect(eid) { runCatching { Sammlungen.aktualisieren(v) } }
        Column { Kopfzeile("Bearbeiten", null, zurueck); LadeZeilen(4) }
        return
    }
    val start = alt ?: SammelEintrag(SammelEintrag.neueId(), null, angelegt = System.currentTimeMillis())
    var loeschenFrage by remember { mutableStateOf(false) }
    if (loeschenFrage && alt != null) EintragLoeschenFenster(v, alt, { loeschenFrage = false }) { Auftraege.sammlungZurueck(id) }
    var titel by remember { mutableStateOf(start.titel.ifBlank { if (alt != null) alt.anzeigeTitel else "" }) }
    val werte = remember { mutableStateMapOf<String, String>().apply { putAll(start.werte) } }
    var notiz by remember { mutableStateOf(start.notiz) }
    var bild by remember { mutableStateOf(start.bild) }
    val neueBilder = remember { mutableListOf<String>() }
    var speichert by remember { mutableStateOf(false) }
    var datumFeld by remember { mutableStateOf<FeldDef?>(null) }
    var neuerWert by remember { mutableStateOf<FeldDef?>(null) }
    var bildWahl by remember { mutableStateOf(false) }
    VorschaubildWahl(bildWahl, bild != null, { bildWahl = false }) { k -> if (k != null) neueBilder += k; bild = k }
    // Neuer Eintrag: optional gleich eine Datei mitbringen (wird beim Speichern hochgeladen)
    var datei by remember { mutableStateOf<Pair<Uri, String>?>(null) }
    val dateiWahl = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            var name = "Datei"
            c.contentResolver.query(uri, null, null, null, null)?.use { cur ->
                if (cur.moveToFirst()) cur.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = cur.getString(it) ?: name }
            }
            datei = uri to Geteilt.sauber(name)
            if (titel.isBlank()) titel = name.substringBeforeLast('.')
        }
    }
    fun speichern() {
        speichert = true
        var neu = start.copy(titel = titel.trim().let { t -> if (alt != null && t == alt.anzeigeTitel && alt.titel.isBlank()) "" else t },
            werte = werte.filterValues { it.isNotBlank() }.toMap(), notiz = notiz.trim(), bild = bild)
        scope.launch {
            runCatching {
                datei?.let { (uri, name) ->
                    // Ordner-Sammlung: Unterordner nach dem Titel, Datei hinein; sonst die Datei direkt in den Sammlungsordner
                    val ordnerArt = s.def.art == EintragArt.ORDNER
                    val unter = if (ordnerArt) "/" + Geteilt.sauber(titel.trim().ifBlank { name.substringBeforeLast('.') }) else ""
                    val ziel = v.absolut(unter).ifEmpty { "/" }
                    if (ordnerArt) Api.ordnerAnlegen(v.repo, ziel)
                    Api.hochladen(v.repo, ziel, name, -1, { c.contentResolver.openInputStream(uri)!! }) { _, _ -> }
                    val rel = if (ordnerArt) unter else "/$name"
                    neu = neu.copy(id = SammelEintrag.idFuer(rel), pfad = rel, ordner = ordnerArt,
                        titel = if (ordnerArt || titel.trim() == name.substringBeforeLast('.')) "" else neu.titel)
                }
                Sammlungen.eintragSpeichern(v, neu, neueBilder)
                if (datei != null) Sammlungen.aktualisieren(v)
            }
                .onSuccess { zurueck(); if (alt == null && eid == null) oeffnen(SammlungSeite.EintragS(id, neu.id)) }
                .onFailure { Meldungen.zeigen("Nicht gespeichert: ${if (it is java.io.IOException) "keine Verbindung zur Cloud" else it.message}"); speichert = false }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Kopfzeile(if (alt == null) "Neuer Eintrag" else "Bearbeiten", s.def.name, zurueck) {
                if (alt != null && !v.nurLesen) RundKnopf(Symbole.Loeschen, "Eintrag löschen", farbe = Farbe.rot) { loeschenFrage = true }
            }
        }
        item {
            Karte {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    EintragBild(v, s, start.copy(bild = bild), Modifier.size(72.dp).clip(RoundedCornerShape(14.dp)), 28.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Knopf(if (bild == null) "Vorschaubild wählen" else "Vorschaubild ändern", symbol = Symbole.Bild) { bildWahl = true }
                        if (bild != null) Knopf("Entfernen", art = KnopfArt.TEXT) { bild = null }
                    }
                }
                Feld(titel, { titel = it }, "Titel")
                // Neuer Eintrag: Datei gleich mitbringen (ein Dialog für mit und ohne Datei)
                if (alt == null && !v.nurLesen) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Symbole.Hochladen, null, tint = Farbe.leise, modifier = Modifier.size(20.dp))
                    Text(datei?.second ?: "Ohne Datei", style = Schrift.klein, color = if (datei == null) Farbe.leise else Farbe.text, modifier = Modifier.weight(1f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (datei != null) Knopf("Entfernen", art = KnopfArt.TEXT) { datei = null }
                    Knopf(if (datei == null) "Datei hochladen" else "Andere", symbol = Symbole.Plus) { dateiWahl.launch(arrayOf("*/*")) }
                }
                if (s.def.vorlage == "buecher") Knopf("Angaben aus Open Library", art = KnopfArt.TEXT, symbol = Symbole.Strichcode) {
                    // erst speichern, damit die Suche den Eintrag ergänzen kann
                    if (alt != null) oeffnen(SammlungSeite.BuchSuche(id, alt.id)) else Meldungen.zeigen("Erst speichern, dann ergänzen")
                }
            }
        }
        s.def.felder.forEach { f ->
            item(key = f.id) {
                Karte {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(f.typ.symbol, null, tint = Farbe.leise, modifier = Modifier.size(18.dp))
                        Text(f.name, style = Schrift.abschnitt, color = Farbe.text, modifier = Modifier.weight(1f))
                        val einheit = when (f.typ) { FeldTyp.DAUER -> "in Minuten"; FeldTyp.ZAHL -> f.einheit.ifBlank { null }?.let { "in $it" }; else -> null }
                        einheit?.let { Text(it, style = Schrift.klein, color = Farbe.leise) }
                        if (f.erinnern) Icon(Symbole.Glocke, "Mit Erinnerung", tint = Farbe.orange, modifier = Modifier.size(18.dp))
                    }
                    val w = werte[f.id].orEmpty()
                    when (f.typ) {
                        FeldTyp.TEXT -> Feld(w, { werte[f.id] = it }, f.name)
                        FeldTyp.LINK -> Feld(w, { werte[f.id] = it }, "https://…", tastatur = KeyboardType.Uri)
                        FeldTyp.LANGTEXT -> Feld(w, { werte[f.id] = it }, f.name, mehrzeilig = true)
                        FeldTyp.ZAHL -> Feld(w, { werte[f.id] = it.filter { ch -> ch.isDigit() || ch == ',' || ch == '.' || ch == '-' } }, f.einheit.ifBlank { "Zahl" }, tastatur = KeyboardType.Decimal)
                        FeldTyp.DAUER -> Feld(w, { werte[f.id] = it.filter { ch -> ch.isDigit() } }, "Minuten", tastatur = KeyboardType.Number)
                        FeldTyp.DATUM -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(if (w.isBlank()) "Kein Datum" else wertText(f, w), style = Schrift.zeile, color = if (w.isBlank()) Farbe.leise else Farbe.text, modifier = Modifier.weight(1f))
                            if (w.isNotBlank()) Knopf("Entfernen", art = KnopfArt.TEXT) { werte.remove(f.id) }
                            Knopf("Wählen", symbol = Symbole.Kalender) { datumFeld = f }
                        }
                        FeldTyp.STERNE -> Row {
                            val n = w.toIntOrNull() ?: 0
                            (1..5).forEach { i -> RundKnopf(if (i <= n) Symbole.Stern else Symbole.SternLeer, "$i Sterne", farbe = if (i <= n) Farbe.orange else Farbe.leise) {
                                werte[f.id] = if (n == i) "" else i.toString() } }
                        }
                        FeldTyp.JANEIN -> Schalter(if (w == "1") "Ja" else "Nein", w == "1") { werte[f.id] = if (it) "1" else "0" }
                        FeldTyp.KATEGORIE, FeldTyp.SCHLAGWORTE -> {
                            val mehrere = f.typ.mehrfach
                            val gewaehlt = w.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                (s.werteVon(f) + gewaehlt).distinctBy { norm(it) }.forEach { x ->
                                    val an = gewaehlt.any { it.equals(x, true) }
                                    Chip(x, gewaehlt = an) {
                                        werte[f.id] = if (mehrere) (if (an) gewaehlt.filterNot { it.equals(x, true) } else gewaehlt + x).joinToString(", ")
                                                      else if (an) "" else x
                                    }
                                }
                                Chip("Neu", symbol = Symbole.Plus, hintergrund = Farbe.flaeche) { neuerWert = f }
                            }
                        }
                    }
                }
            }
        }
        item { Karte { Text("Notiz", style = Schrift.abschnitt, color = Farbe.text); Feld(notiz, { notiz = it }, "Was man noch wissen sollte", mehrzeilig = true) } }
        item {
            Box(Modifier.padding(horizontal = 16.dp)) {
                Knopf(if (speichert) "Speichert …" else "Speichern", Modifier.fillMaxWidth(), KnopfArt.HAUPT,
                    aktiv = !speichert && (alt != null || titel.isNotBlank()), symbol = Symbole.Haken) { speichern() }
            }
        }
    }
    datumFeld?.let { f ->
        KalenderFenster(datum(werte[f.id].orEmpty()), f.name, { datumFeld = null }) { d -> werte[f.id] = d.toString(); datumFeld = null }
    }
    neuerWert?.let { f ->
        var text by remember(f.id) { mutableStateOf("") }
        Fenster({ neuerWert = null }, if (f.typ == FeldTyp.KATEGORIE) "Neue Kategorie" else "Neues Schlagwort", f.typ.symbol) {
            Feld(text, { text = it }, f.name, aktion = ImeAction.Done, autofokus = true)
            FensterKnoepfe {
                Knopf("Abbrechen", art = KnopfArt.TEXT) { neuerWert = null }
                Knopf("Hinzufügen", art = KnopfArt.HAUPT, aktiv = text.isNotBlank()) {
                    val w = text.trim().replace(",", " ")
                    val bisher = werte[f.id].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    werte[f.id] = if (f.typ.mehrfach) (bisher + w).distinctBy { norm(it) }.joinToString(", ") else w
                    neuerWert = null
                }
            }
        }
    }
}

// ══ Buch über ISBN oder Titel ══
@Composable
fun BuchSucheSeite(id: String, eid: String?, oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val scope = rememberCoroutineScope()
    val v = Sammlungen.nach(id) ?: return NichtDa("Buch suchen", zurueck)
    val s = Sammlungen.inhalt[v.schluessel] ?: return NichtDa("Buch suchen", zurueck)
    val vorhanden = eid?.let { s.eintrag(it) }
    var text by remember { mutableStateOf(vorhanden?.let { e -> s.def.felder.firstOrNull { it.name == "ISBN" }?.let { e.wert(it) }?.ifBlank { null } ?: e.anzeigeTitel } ?: "") }
    var treffer by remember { mutableStateOf<List<SammlungNetz.Buch>?>(emptyList()) }
    var problem by remember { mutableStateOf<String?>(null) }
    var laeuft by remember { mutableStateOf<String?>(null) }
    fun suchen() {
        if (text.isBlank()) return
        treffer = null; problem = null
        scope.launch {
            runCatching { SammlungNetz.buecherSuchen(text) }.onSuccess { treffer = it }
                .onFailure { problem = if (it is java.io.IOException) "Keine Verbindung zu Open Library" else it.message; treffer = emptyList() }
        }
    }
    LaunchedEffect(Unit) { if (text.isNotBlank()) suchen() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Kopfzeile("Buch suchen", vorhanden?.anzeigeTitel ?: s.def.name, zurueck) }
        item {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Feld(text, { text = it }, "ISBN oder Titel", symbol = Symbole.Strichcode, aktion = ImeAction.Search, onAktion = { suchen() })
                Text("Die ISBN steht hinten auf dem Buch über dem Strichcode.", style = Schrift.klein, color = Farbe.leise, modifier = Modifier.padding(horizontal = 4.dp))
            }
        }
        when {
            problem != null -> item { FehlerAnzeige(problem!!) }
            treffer == null -> item { LadeZeilen(3) }
            else -> items(treffer!!, key = { it.titel + it.isbn + it.coverId }) { b ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).antippen(form = RoundedCornerShape(20.dp), federn = false) {
                    if (laeuft != null) return@antippen
                    laeuft = b.titel
                    scope.launch {
                        runCatching { SammlungNetz.buchAblegen(v, b, vorhanden) }
                            .onSuccess { e -> zurueck(); if (vorhanden == null) oeffnen(SammlungSeite.EintragS(id, e.id)) }
                            .onFailure { Meldungen.zeigen("Nicht übernommen: ${it.message}"); laeuft = null }
                    }
                }.background(Farbe.flaeche).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AsyncImage(b.coverKlein, null, contentScale = ContentScale.Crop,
                        modifier = Modifier.width(56.dp).aspectRatio(0.68f).clip(RoundedCornerShape(8.dp)).background(Farbe.flaeche2))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(b.titel, style = Schrift.zeile.copy(fontWeight = FontWeight.SemiBold), color = Farbe.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (b.autor.isNotBlank()) Text(b.autor, style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(b.jahr.takeIf { it > 0 }?.toString(), b.reihe.ifBlank { null }).joinToString(" · "), style = Schrift.klein, color = Farbe.leise)
                    }
                    if (laeuft == b.titel) Kreisel(24.dp)
                }
            }
        }
        item { Text("Daten und Cover von Open Library.", style = Schrift.mini, color = Farbe.leise, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
    }
}

// ══ Einstellungen einer Sammlung ══
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SammlungEinstellungen(id: String, zurueck: () -> Unit, zumAnfang: () -> Unit) {
    val scope = rememberCoroutineScope()
    val v = Sammlungen.nach(id) ?: return NichtDa("Einstellungen", zurueck)
    val s = Sammlungen.inhalt[v.schluessel] ?: return NichtDa("Einstellungen", zurueck)
    var def by remember(s.defStand) { mutableStateOf(s.def) }
    var feldOffen by remember { mutableStateOf<FeldDef?>(null) }
    var neuesFeld by remember { mutableStateOf<FeldDef?>(null) }
    var entfernen by remember { mutableStateOf(false) }
    var coverWahl by remember { mutableStateOf(false) }
    val geaendert = def != s.def
    VorschaubildWahl(coverWahl, def.cover != null, { coverWahl = false }, titel = "Cover der Sammlung",
        unter = "Erscheint in der Übersicht aller Sammlungen und oben in der Sammlung", entfernen = "Cover entfernen",
        entfernenUnter = "Dann zeigt die Übersicht wieder eine Collage aus den Einträgen", speichern = { Sammlungen.bildSpeichern(it, Sammlungen.COVER_MAX) }) { k ->
        def = def.copy(cover = k)
    }
    fun speichern() {
        scope.launch {
            runCatching { Sammlungen.defSpeichern(v, def, listOfNotNull(def.cover?.takeIf { it != s.def.cover })) }.onSuccess { Meldungen.zeigen("Gespeichert") }
                .onFailure { Meldungen.zeigen("Nicht gespeichert: ${if (it is java.io.IOException) "keine Verbindung zur Cloud" else it.message}") }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 120.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { GrossKopf(def.name, "Einstellungen", ortText(v.repoName, v.pfad), zurueck) }
        item {
            Karte {
                Text("Name", style = Schrift.abschnitt, color = Farbe.text)
                Feld(def.name, { def = def.copy(name = it) }, "Name der Sammlung")
                Schalter("In der unteren Leiste", Bereiche.istAngeheftet(v.id), unter = "Als eigener Bereich, gleich neben Dateien, Musik und Videos") {
                    if (!it) Bereiche.loesen(v.id)
                    else if (!Bereiche.anheften(v.copy(name = def.name))) Meldungen.zeigen("Alle ${Bereiche.PLAETZE} Plätze der Leiste sind belegt – blende erst einen Bereich aus (Konto → Bereiche)")
                }
            }
        }
        item {
            Karte {
                Text("Cover", style = Schrift.abschnitt, color = Farbe.text)
                val k = def.cover
                if (k != null) SammlungCover(v, k, Modifier.fillMaxWidth().aspectRatio(2.2f).clip(RoundedCornerShape(18.dp))
                    .antippen(federn = false, aktiv = !v.nurLesen) { coverWahl = true })
                else Text("Optional: ein eigenes Titelbild statt der Collage aus den Einträgen.", style = Schrift.klein, color = Farbe.leise)
                if (!v.nurLesen) Knopf(if (k == null) "Cover wählen" else "Cover ändern", symbol = Symbole.BildNeu) { coverWahl = true }
            }
        }
        item {
            Karte {
                Text("Darstellung", style = Schrift.abschnitt, color = Farbe.text)
                Segmente(listOf(Segment("Kacheln", Symbole.Raster), Segment("Liste", Symbole.ListenAnsicht)), if (def.ansicht == SammlungsAnsicht.KACHELN) 0 else 1, breit = true) {
                    def = def.copy(ansicht = if (it == 0) SammlungsAnsicht.KACHELN else SammlungsAnsicht.LISTE)
                }
                if (def.ansicht == SammlungsAnsicht.KACHELN) {
                    val formate = listOf(1f to "Quadrat", 0.68f to "Hoch", 1.25f to "Quer")
                    Segmente(formate.map { Segment(it.second, null) }, formate.indexOfFirst { kotlin.math.abs(it.first - def.bildFormat) < 0.05f }.coerceAtLeast(0), breit = true) {
                        def = def.copy(bildFormat = formate[it].first)
                    }
                }
                Text("Gruppieren nach", style = Schrift.zeile.copy(fontWeight = FontWeight.Medium), color = Farbe.text)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("Ohne", gewaehlt = def.gruppe == null) { def = def.copy(gruppe = null) }
                    if (def.art == EintragArt.DATEIEN) Chip("Unterordner", gewaehlt = def.gruppe == "ordner") { def = def.copy(gruppe = "ordner") }
                    def.felder.filter { it.typ == FeldTyp.KATEGORIE || it.typ == FeldTyp.JANEIN }.forEach { f -> Chip(f.name, gewaehlt = def.gruppe == f.id) { def = def.copy(gruppe = f.id) } }
                }
                Text("Sortieren nach", style = Schrift.zeile.copy(fontWeight = FontWeight.Medium), color = Farbe.text)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("Titel", gewaehlt = def.sortierung == "titel") { def = def.copy(sortierung = "titel") }
                    Chip("Neueste", gewaehlt = def.sortierung == "neu") { def = def.copy(sortierung = "neu") }
                    def.felder.filter { it.typ in setOf(FeldTyp.DATUM, FeldTyp.ZAHL, FeldTyp.DAUER, FeldTyp.STERNE, FeldTyp.TEXT) }.forEach { f ->
                        Chip(f.name, gewaehlt = def.sortierung == f.id) { def = def.copy(sortierung = f.id) }
                    }
                }
                Schalter("Umgekehrt", def.absteigend) { def = def.copy(absteigend = it) }
            }
        }
        item {
            Karte {
                Text("Felder", style = Schrift.abschnitt, color = Farbe.text)
                Text("Was zu jedem Eintrag gehört. Tippen zum Ändern.", style = Schrift.klein, color = Farbe.leise)
                def.felder.forEachIndexed { i, f ->
                    Row(Modifier.fillMaxWidth().antippen(form = RoundedCornerShape(12.dp), federn = false) { feldOffen = f }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(f.typ.symbol, null, tint = Farbe.akzent, modifier = Modifier.size(20.dp))
                        Column(Modifier.weight(1f)) {
                            Text(f.name, style = Schrift.zeile, color = Farbe.text)
                            Text(listOfNotNull(f.typ.titel, if (f.erinnern) "mit Erinnerung" else null, if (f.aufKarte) "in der Übersicht" else null).joinToString(" · "),
                                style = Schrift.klein, color = Farbe.leise)
                        }
                        RundKnopf(Symbole.Zuklappen, "Nach oben", aktiv = i > 0, groesse = 36.dp, symbolGroesse = 20.dp) {
                            def = def.copy(felder = def.felder.toMutableList().apply { add(i - 1, removeAt(i)) })
                        }
                        RundKnopf(Symbole.Runter, "Nach unten", aktiv = i < def.felder.lastIndex, groesse = 36.dp, symbolGroesse = 20.dp) {
                            def = def.copy(felder = def.felder.toMutableList().apply { add(i + 1, removeAt(i)) })
                        }
                    }
                }
                Knopf("Feld hinzufügen", symbol = Symbole.Plus) { neuesFeld = FeldDef(FeldDef.neueId(), "", FeldTyp.TEXT) }
            }
        }
        item {
            Karte {
                Text("Ordner", style = Schrift.abschnitt, color = Farbe.text)
                Text("${ortText(v.repoName, v.pfad)}\n${def.art.titel}. Die Angaben liegen in „.sortaurus“ im Ordner – für alle mit Zugriff gleich.",
                    style = Schrift.klein, color = Farbe.leise)
                Knopf("Aus Sortaurus entfernen", art = KnopfArt.GEFAHR, symbol = Symbole.Loeschen) { entfernen = true }
            }
        }
    }
    if (geaendert) Box(Modifier.fillMaxSize()) {
        SchwebeKnopf("Speichern", Symbole.Haken, Modifier.align(Alignment.BottomEnd)) { speichern() }
    }
    (feldOffen ?: neuesFeld)?.let { f ->
        val istNeu = feldOffen == null
        FeldFenster(f, neu = istNeu, { feldOffen = null; neuesFeld = null }, loeschen = {
            def = def.copy(felder = def.felder.filter { it.id != f.id }, gruppe = def.gruppe.takeIf { it != f.id }, sortierung = if (def.sortierung == f.id) "titel" else def.sortierung)
            feldOffen = null
        }) { neu ->
            def = def.copy(felder = if (istNeu) def.felder + neu else def.felder.map { if (it.id == neu.id) neu else it })
            feldOffen = null; neuesFeld = null
        }
    }
    if (entfernen) Fenster({ entfernen = false }, "„${def.name}“ aus Sortaurus entfernen?", Symbole.Loeschen,
        "Die Sammlung verschwindet nur von diesem Handy. Der Ordner, die Dateien und die Angaben in der Cloud bleiben – du kannst sie jederzeit wieder hinzufügen.") {
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT) { entfernen = false }
            Knopf("Entfernen", art = KnopfArt.GEFAHR) { entfernen = false; Sammlungen.entfernen(v); zumAnfang() }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FeldFenster(f: FeldDef, neu: Boolean, schliessen: () -> Unit, loeschen: () -> Unit, fertig: (FeldDef) -> Unit) {
    var name by remember(f.id) { mutableStateOf(f.name) }
    var typ by remember(f.id) { mutableStateOf(f.typ) }
    var auswahl by remember(f.id) { mutableStateOf(f.auswahl.joinToString(", ")) }
    var erinnern by remember(f.id) { mutableStateOf(f.erinnern) }
    var einheit by remember(f.id) { mutableStateOf(f.einheit) }
    var aufKarte by remember(f.id) { mutableStateOf(f.aufKarte) }
    Fenster(schliessen, if (neu) "Neues Feld" else "Feld „${f.name}“", typ.symbol) {
        Feld(name, { name = it }, "Name, z. B. Kaufdatum", autofokus = true)
        if (neu) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FeldTyp.entries.forEach { t -> Chip(t.titel, symbol = t.symbol, gewaehlt = typ == t) { typ = t } }
        } else Text("Art: ${typ.titel}", style = Schrift.klein, color = Farbe.leise)
        if (typ == FeldTyp.KATEGORIE || typ == FeldTyp.SCHLAGWORTE) Feld(auswahl, { auswahl = it }, "Vorschläge, mit Komma getrennt")
        if (typ == FeldTyp.ZAHL) Feld(einheit, { einheit = it }, "Einheit, z. B. € oder kg")
        if (typ == FeldTyp.DATUM) Schalter("Erinnern", erinnern, unter = "Benachrichtigung 30 und 7 Tage vorher und am Tag selbst") { erinnern = it }
        Schalter("In der Übersicht zeigen", aufKarte) { aufKarte = it }
        FensterKnoepfe {
            if (!neu) Knopf("Löschen", art = KnopfArt.GEFAHR) { loeschen() }
            Spacer(Modifier.weight(1f))
            Knopf("Abbrechen", art = KnopfArt.TEXT) { schliessen() }
            Knopf("Fertig", art = KnopfArt.HAUPT, aktiv = name.isNotBlank()) {
                fertig(f.copy(name = name.trim(), typ = typ, auswahl = auswahl.split(',').map { it.trim() }.filter { it.isNotEmpty() },
                    erinnern = erinnern && typ == FeldTyp.DATUM, einheit = einheit.trim(), aufKarte = aufKarte))
            }
        }
    }
}

// ── Vorschaubild wählen: aus der Galerie, aus Dateien oder neu fotografiert; wird gerade gedreht und auf 800 px verkleinert ──
// Die Auswahl-Starter leben so lange wie die Seite (sonst ginge das Ergebnis verloren, wenn sich das Blatt schließt)
@Composable
fun VorschaubildWahl(offen: Boolean, hatBild: Boolean, schliessen: () -> Unit,
                     titel: String = "Vorschaubild", unter: String = "Erscheint in der Galerie der Sammlung – wird auf ${Sammlungen.BILD_MAX} Pixel verkleinert",
                     entfernen: String = "Eigenes Bild entfernen", entfernenUnter: String = "Dann zeigt die Galerie wieder das Bild der Datei",
                     speichern: (ByteArray) -> String? = { Sammlungen.bildSpeichern(it) }, gewaehlt: (String?) -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    fun verarbeiten(lesen: () -> ByteArray?) {
        schliessen()
        // App-weit: Wer das Blatt zeigt, kann mit dem Schließen verschwinden – das Bild soll trotzdem ankommen
        appScope.launch {
            val k = withContext(Dispatchers.IO) { runCatching { lesen()?.let(speichern) }.getOrNull() }
            if (k == null) Meldungen.zeigen("Das Bild lässt sich nicht lesen") else gewaehlt(k)
        }
    }
    val galerie = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) schliessen() else verarbeiten { c.contentResolver.openInputStream(uri)?.use { it.readBytes() } }
    }
    val dateien = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) schliessen() else verarbeiten { c.contentResolver.openInputStream(uri)?.use { it.readBytes() } }
    }
    val aufnahme = remember { java.io.File(java.io.File(c.cacheDir, "kamera").apply { mkdirs() }, "vorschau.jpg") }
    val kamera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (!ok) schliessen() else verarbeiten { aufnahme.readBytes().also { aufnahme.delete() } }
    }
    var ausSortaurus by remember { mutableStateOf(false) }
    if (ausSortaurus) BildAusSortaurus({ ausSortaurus = false; schliessen() }) { lesen -> ausSortaurus = false; verarbeiten(lesen) }
    if (offen && !ausSortaurus) Blatt(schliessen) {
        BlattKopf(titel, unter) { TypKachel(Art.BILD) }
        BlattPunkt(Symbole.Wolke, "Aus Sortaurus", unter = "Deine Fotos oder ein Bild aus einer deiner Clouds") { ausSortaurus = true }
        BlattPunkt(Symbole.Bild, "Aus der Galerie") { galerie.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        BlattPunkt(Symbole.OrdnerOffen, "Aus Dateien", unter = "z. B. aus Downloads oder einer anderen Cloud") { dateien.launch(arrayOf("image/*")) }
        BlattPunkt(Symbole.Kamera, "Foto aufnehmen") {
            runCatching { kamera.launch(androidx.core.content.FileProvider.getUriForFile(c, c.packageName + ".dateien", aufnahme)) }
                .onFailure { Meldungen.zeigen("Keine Kamera-App gefunden") }
        }
        if (hatBild) BlattPunkt(Symbole.Loeschen, entfernen, Farbe.rot, unter = entfernenUnter) { schliessen(); gewaehlt(null) }
    }
}

@Composable
private fun AuswahlKreis(an: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.size(26.dp).clip(CircleShape).background(if (an) Farbe.akzent else Color.Black.copy(alpha = 0.25f)), contentAlignment = Alignment.Center) {
        if (an) Icon(Symbole.Haken, "gewählt", tint = Farbe.aufAkzent, modifier = Modifier.size(18.dp))
        else Icon(Symbole.Kreis, "nicht gewählt", tint = Color.White, modifier = Modifier.fillMaxSize())
    }
}

// ══ Mehrere Einträge auf einmal: alle Angaben, die nicht einzigartig sind (Kategorie, Schlagwörter, Bewertung, Autor, Daten …) ══
// Was gleich ist, steht da; was verschieden ist, ist als „verschieden“ markiert. Übernommen wird nur, was man ändert.
@OptIn(ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun MehrereBearbeiten(id: String, ids: List<String>, zurueck: () -> Unit) {
    val scope = rememberCoroutineScope()
    val v = Sammlungen.nach(id) ?: return NichtDa("Bearbeiten", zurueck)
    val s = Sammlungen.inhalt[v.schluessel] ?: return NichtDa("Bearbeiten", zurueck)
    val gewaehlt = remember(s, ids) { s.eintraege.filter { it.id in ids && !it.geloescht } }
    val felder = s.def.felder.filter { it.typ != FeldTyp.LANGTEXT }
    val neu = remember { mutableStateMapOf<String, String>() }                  // Feld → neuer Wert („“ = leeren)
    val dazu = remember { mutableStateMapOf<String, Set<String>>() }            // Schlagwörter hinzufügen
    val weg = remember { mutableStateMapOf<String, Set<String>>() }             // Schlagwörter entfernen
    var bild by remember { mutableStateOf<String?>(null) }
    var bildWahl by remember { mutableStateOf(false) }
    var speichert by remember { mutableStateOf(false) }
    var datumFeld by remember { mutableStateOf<FeldDef?>(null) }
    var neuerWert by remember { mutableStateOf<FeldDef?>(null) }
    VorschaubildWahl(bildWahl, false, { bildWahl = false }) { k -> bild = k }
    fun gemeinsam(f: FeldDef): String? = gewaehlt.map { it.wert(f) }.distinct().singleOrNull()
    val geaendert = neu.isNotEmpty() || dazu.values.any { it.isNotEmpty() } || weg.values.any { it.isNotEmpty() } || bild != null

    fun anwenden(e: SammelEintrag): SammelEintrag {
        val w = e.werte.toMutableMap()
        neu.forEach { (fid, x) -> if (x.isBlank()) w.remove(fid) else w[fid] = x }
        felder.filter { it.typ.mehrfach }.forEach { f ->
            val plus = dazu[f.id].orEmpty(); val minus = weg[f.id].orEmpty()
            if (plus.isEmpty() && minus.isEmpty()) return@forEach
            val liste = (e.liste(f).filterNot { x -> minus.any { it.equals(x, true) } } + plus).distinctBy { norm(it) }
            if (liste.isEmpty()) w.remove(f.id) else w[f.id] = liste.joinToString(", ")
        }
        return e.copy(werte = w, bild = bild ?: e.bild, geaendert = System.currentTimeMillis())
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Kopfzeile("${gewaehlt.size} Einträge bearbeiten", s.def.name, zurueck) }
        item {
            Hinweis("Übernommen wird nur, was du hier änderst – bei allen ${gewaehlt.size} Einträgen. Titel, Notizen und lange Texte bleiben je Eintrag.")
        }
        item {
            Karte {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(Farbe.flaeche2), contentAlignment = Alignment.Center) {
                        val b = bild
                        if (b != null) EintragBild(v, s, gewaehlt.firstOrNull()?.copy(bild = b), Modifier.fillMaxSize(), 24.dp)
                        else Icon(Symbole.Bild, null, tint = Farbe.leise, modifier = Modifier.size(24.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text("Vorschaubild", style = Schrift.zeile, color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (bild == null) "für alle unverändert" else "wird bei allen gesetzt", style = Schrift.klein, color = Farbe.leise, maxLines = 1)
                    }
                    if (bild != null) Knopf("Zurück", art = KnopfArt.TEXT) { bild = null } else Knopf("Wählen", art = KnopfArt.TEXT) { bildWahl = true }
                }
            }
        }
        felder.forEach { f ->
            item(key = f.id) {
                val g = gemeinsam(f)
                val wert = neu[f.id] ?: g ?: ""
                val verschieden = f.id !in neu && g == null
                Karte {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(f.typ.symbol, null, tint = Farbe.leise, modifier = Modifier.size(18.dp))
                        Text(f.name, style = Schrift.abschnitt, color = Farbe.text, modifier = Modifier.weight(1f))
                        if (verschieden && !f.typ.mehrfach) Text("verschieden", style = Schrift.klein, color = Farbe.orange)
                        if (f.id in neu || dazu[f.id].orEmpty().isNotEmpty() || weg[f.id].orEmpty().isNotEmpty())
                            Text("zurück", style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = Farbe.akzent,
                                modifier = Modifier.antippen(form = CircleShape) { neu.remove(f.id); dazu.remove(f.id); weg.remove(f.id) }.padding(6.dp))
                    }
                    val platz = if (verschieden) "Verschieden – neuer Wert für alle" else f.name
                    when (f.typ) {
                        FeldTyp.TEXT -> Feld(wert, { neu[f.id] = it }, platz)
                        FeldTyp.LINK -> Feld(wert, { neu[f.id] = it }, if (verschieden) platz else "https://…", tastatur = KeyboardType.Uri)
                        FeldTyp.ZAHL -> Feld(wert, { neu[f.id] = it.filter { ch -> ch.isDigit() || ch == ',' || ch == '.' || ch == '-' } }, if (verschieden) platz else f.einheit.ifBlank { "Zahl" }, tastatur = KeyboardType.Decimal)
                        FeldTyp.DAUER -> Feld(wert, { neu[f.id] = it.filter { ch -> ch.isDigit() } }, if (verschieden) platz else "Minuten", tastatur = KeyboardType.Number)
                        FeldTyp.DATUM -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(if (verschieden) "Verschieden" else if (wert.isBlank()) "Kein Datum" else wertText(f, wert), style = Schrift.zeile,
                                color = if (wert.isBlank()) Farbe.leise else Farbe.text, modifier = Modifier.weight(1f))
                            if (wert.isNotBlank() || verschieden) Knopf("Leeren", art = KnopfArt.TEXT) { neu[f.id] = "" }
                            Knopf("Wählen", symbol = Symbole.Kalender) { datumFeld = f }
                        }
                        FeldTyp.STERNE -> Row {
                            val n = if (verschieden) 0 else wert.toIntOrNull() ?: 0
                            (1..5).forEach { i -> RundKnopf(if (i <= n) Symbole.Stern else Symbole.SternLeer, "$i Sterne", farbe = if (i <= n) Farbe.orange else Farbe.leise) {
                                neu[f.id] = if (n == i) "" else i.toString() } }
                        }
                        FeldTyp.JANEIN -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Chip("Ja", gewaehlt = !verschieden && wert == "1") { neu[f.id] = "1" }
                            Chip("Nein", gewaehlt = !verschieden && wert == "0") { neu[f.id] = "0" }
                        }
                        FeldTyp.KATEGORIE, FeldTyp.SCHLAGWORTE -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            (s.werteVon(f) + dazu[f.id].orEmpty()).distinctBy { norm(it) }.forEach { x ->
                                val haben = gewaehlt.count { e -> e.liste(f).any { it.equals(x, true) } }
                                val alle = (x in dazu[f.id].orEmpty()) || (haben == gewaehlt.size && x !in weg[f.id].orEmpty())
                                val teilweise = !alle && haben > 0 && x !in weg[f.id].orEmpty()
                                Chip(if (teilweise) "$x · $haben" else x, gewaehlt = alle, punkt = if (teilweise) Farbe.orange else null) {
                                    if (alle) { dazu[f.id] = dazu[f.id].orEmpty() - x; weg[f.id] = weg[f.id].orEmpty() + x }
                                    else { weg[f.id] = weg[f.id].orEmpty() - x; dazu[f.id] = dazu[f.id].orEmpty() + x }
                                }
                            }
                            Chip("Neu", symbol = Symbole.Plus, hintergrund = Farbe.flaeche) { neuerWert = f }
                        }
                        FeldTyp.LANGTEXT -> {}
                    }
                    if (f.typ.mehrfach) Text("Antippen: bei allen setzen oder bei allen entfernen. Orange = nur bei einigen (Zahl).", style = Schrift.klein, color = Farbe.leise)
                }
            }
        }
        item {
            Box(Modifier.padding(horizontal = 16.dp)) {
                Knopf(if (speichert) "Speichert …" else "Für ${gewaehlt.size} Einträge übernehmen", Modifier.fillMaxWidth(), KnopfArt.HAUPT,
                    aktiv = geaendert && !speichert && gewaehlt.isNotEmpty(), symbol = Symbole.Haken) {
                    speichert = true
                    val ziele = gewaehlt.map { it.id }.toSet()
                    scope.launch {
                        runCatching { Sammlungen.speichern(v, { alt -> alt.mit(eintraege = alt.eintraege.map { e -> if (e.id in ziele) anwenden(e) else e }) }, listOfNotNull(bild)) }
                            .onSuccess { Meldungen.zeigen("${ziele.size} Einträge geändert"); zurueck() }
                            .onFailure { Meldungen.zeigen("Nicht gespeichert: ${if (it is java.io.IOException) "keine Verbindung zur Cloud" else it.message}"); speichert = false }
                    }
                }
            }
        }
    }
    datumFeld?.let { f ->
        KalenderFenster(null, f.name, { datumFeld = null }) { d -> neu[f.id] = d.toString(); datumFeld = null }
    }
    neuerWert?.let { f ->
        var text by remember(f.id) { mutableStateOf("") }
        Fenster({ neuerWert = null }, if (f.typ == FeldTyp.KATEGORIE) "Neue Kategorie" else "Neues Schlagwort", f.typ.symbol) {
            Feld(text, { text = it }, f.name, aktion = ImeAction.Done, autofokus = true)
            FensterKnoepfe {
                Knopf("Abbrechen", art = KnopfArt.TEXT) { neuerWert = null }
                Knopf("Hinzufügen", art = KnopfArt.HAUPT, aktiv = text.isNotBlank()) {
                    val w = text.trim().replace(",", " ")
                    if (f.typ.mehrfach) dazu[f.id] = dazu[f.id].orEmpty() + w else neu[f.id] = w
                    neuerWert = null
                }
            }
        }
    }
}


// ── Bild aus Sortaurus wählen: Fotos (Zeitachse) oder eine Bilddatei aus einer Cloud ──
@Composable
fun BildAusSortaurus(schliessen: () -> Unit, gewaehlt: (() -> ByteArray?) -> Unit) {
    val c = LocalContext.current
    var teil by remember { mutableIntStateOf(if (Fotos.alle.isNotEmpty()) 0 else 1) }
    val stapel = remember { mutableStateListOf<Ablage>() }
    androidx.compose.ui.window.Dialog(schliessen, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding().navigationBarsPadding()) {
            androidx.activity.compose.BackHandler { if (teil == 1 && stapel.isNotEmpty()) stapel.removeAt(stapel.lastIndex) else schliessen() }
            Kopfzeile("Bild wählen", if (teil == 1) stapel.lastOrNull()?.let { it.ort + " › " + it.name } else "Aus deinen Fotos", schliessen)
            Segmente(listOf(Segment("Fotos", Symbole.Foto), Segment("Clouds", Symbole.Wolke)), teil, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), breit = true) { teil = it }
            if (teil == 0) {
                val alle = Fotos.alle.filter { !it.foto.video }
                if (alle.isEmpty()) Leer(Symbole.Foto, "Keine Fotos", "Unter „Fotos“ sind noch keine Ordner gewählt.")
                else LazyVerticalGrid(GridCells.Adaptive(96.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    items(alle.take(3000), key = { it.schluessel }) { e ->
                        AsyncImage(model = remember(e.schluessel) { FotoBilder.anfrage(c, e.foto, FotoBilder.RASTER) }, imageLoader = FotoBilder.lader(c),
                            contentDescription = null, contentScale = ContentScale.Crop,
                            modifier = Modifier.aspectRatio(1f).clip(RoundedCornerShape(6.dp)).background(Farbe.flaeche2).antippen {
                                gewaehlt { kotlinx.coroutines.runBlocking { FotoOriginale.holen(c, e.foto) }.readBytes() }
                            })
                    }
                }
            } else {
                val jetzt = stapel.lastOrNull()
                var liste by remember(jetzt) { mutableStateOf<List<Eintrag>?>(null) }
                var problem by remember(jetzt) { mutableStateOf<String?>(null) }
                LaunchedEffect(jetzt) {
                    if (jetzt != null) runCatching { Api.ordner(jetzt.repo, jetzt.pfad) }
                        .onSuccess { l -> liste = l.filter { (it.ordner || Art.von(it.name) == Art.BILD) && !it.name.startsWith(".") }.sortedWith(compareBy({ !it.ordner }, { it.name.lowercase() })) }
                        .onFailure { problem = Clouds.grund(it) }
                }
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    if (jetzt == null) {
                        val ablagen = Clouds.liste().flatMap { cl -> (Clouds.stand[cl.id]?.bibs ?: emptyList()).filter { !it.verschluesselt }.map { cl to it } }
                        itemsIndexed(ablagen, key = { _, (_, b) -> b.id }) { i, (cl, b) ->
                            Zeile(b.name, cl.name, gruppenForm(i, ablagen.size), onClick = { stapel += Ablage(b.id, b.name, "/") }) { MitAnbieter(cl.anbieter) { BibKachel(b) } }
                        }
                    } else when {
                        problem != null -> item { FehlerAnzeige(problem!!) }
                        liste == null -> item { LadeZeilen(5) }
                        liste!!.isEmpty() -> item { Hinweis("Keine Bilder und Ordner hier.") }
                        else -> itemsIndexed(liste!!, key = { _, x -> x.name }) { i, x ->
                            val pfad = jetzt.pfad.trimEnd('/') + "/" + x.name
                            Zeile(x.name, if (x.ordner) "Ordner" else groesseText(x.groesse), gruppenForm(i, liste!!.size), onClick = {
                                if (x.ordner) stapel += Ablage(jetzt.repo, jetzt.repoName, pfad)
                                else gewaehlt { kotlinx.coroutines.runBlocking { Api.bytesLaden(jetzt.repo, pfad) } }
                            }) { if (x.ordner) TypKachel(Art.ORDNER) else TypKachel(Art.BILD) }
                        }
                    }
                }
            }
        }
    }
}

// ── Schnell eine neue Sammlung anlegen (aus Auswahllisten: Screenshots, Rezept aus Link …): Name, Ordner = Standardordner/Name ──
@Composable
fun SammlungSchnellNeu(vorlageId: String, schliessen: () -> Unit, fertig: (SammlungsVerweis) -> Unit) {
    val scope = rememberCoroutineScope()
    val vl = remember(vorlageId) { Vorlagen.von(vorlageId) }
    var name by remember { mutableStateOf(vl.name) }
    var ort by remember { mutableStateOf<Ablage?>(null) }
    var waehlen by remember { mutableStateOf(false) }
    var laeuft by remember { mutableStateOf(false) }
    if (waehlen) {
        Box(Modifier.fillMaxSize().background(Farbe.grund)) {
            OrdnerWaehler("Ordner für „${name.ifBlank { vl.name }}“", Standardordner.von("sammlungen"), { waehlen = false }, verb = "nehmen") { a -> ort = a; waehlen = false }
        }
        return
    }
    val ziel = ort ?: Standardordner.vorschlag("sammlungen", name.ifBlank { vl.name })
    Fenster(schliessen, "Neue Sammlung", Symbole.Sammlung, "Vorlage „${vl.name}“") {
        Feld(name, { name = it }, "Name", autofokus = true)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(ziel?.let { pfadText(it) } ?: "Ordner wählen", style = Schrift.klein, color = Farbe.leise, modifier = Modifier.weight(1f), maxLines = 2)
            Knopf("Ändern", art = KnopfArt.TEXT) { waehlen = true }
        }
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT) { schliessen() }
            Knopf(if (laeuft) "Lege an …" else "Anlegen", art = KnopfArt.HAUPT, aktiv = !laeuft && ziel != null && name.isNotBlank()) {
                val a = ziel ?: return@Knopf
                laeuft = true
                scope.launch {
                    runCatching {
                        if (ort == null) Api.ordnerAnlegen(a.repo, a.pfad)
                        val v = Sammlungen.anlegen(a, false, vl.def().copy(name = name.trim()))
                        runCatching { Sammlungen.aktualisieren(v) }
                        v
                    }.onSuccess { fertig(it) }.onFailure { laeuft = false; Meldungen.zeigen("Nicht angelegt: ${it.message}") }
                }
            }
        }
    }
}
