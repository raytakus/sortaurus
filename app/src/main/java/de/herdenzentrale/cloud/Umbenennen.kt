package de.herdenzentrale.cloud

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ── Mehrere Dateien umbenennen ──
// Zeilen von oben nach unten: Suchen & Ersetzen (oder ganzen Namen ersetzen) · Text vorne · Text hinten ·
// Nummerierung (vorne/hinten) · Datum aus dem Kalender (vorne/hinten) · Metadaten der Dateien (je vorne/hinten).
// Der neue Name liest sich in dieser Reihenfolge: Text vorne, alles „vorne“, der Name, alles „hinten“, Text hinten.
// Die Endung (.jpg, .pdf …) bleibt immer unverändert.

enum class Stelle(val titel: String) { VORNE("Vorne"), HINTEN("Hinten") }

// Ein Metadatum im Namen (Schlüssel aus DateiMetadaten.FELDER)
data class MetaRegel(val feld: String, val stelle: Stelle = Stelle.VORNE)

data class Regeln(
    val suchen: String = "", val ersetzen: String = "", val ganzErsetzen: Boolean = false,
    val vorne: String = "", val hinten: String = "",
    val nummerieren: Boolean = false, val start: String = "1", val stellen: String = "3", val nummerStelle: Stelle = Stelle.HINTEN,
    // datumWert: Mitternacht UTC des gewählten Tags (so liefert ihn der Kalender); 0 = heute.
    // Kein „System.currentTimeMillis()“ als Vorgabe: Dann wäre jedes neue Regeln() anders, und die Eingaben würden beim Neuzeichnen verworfen.
    val datum: Boolean = false, val datumWert: Long = 0L, val datumStelle: Stelle = Stelle.VORNE,
    val meta: List<MetaRegel> = emptyList(),
)

private val DATUM = SimpleDateFormat("yyyy-MM-dd", Locale.GERMANY)
// Kalendertage sind Mitternacht UTC – in UTC lesen, sonst rutscht der Tag westlich von Greenwich zurück
private val TAG_UTC = SimpleDateFormat("yyyy-MM-dd", Locale.GERMANY).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
fun heuteUtc(): Long = java.time.LocalDate.now().atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
fun Regeln.tagText(): String = TAG_UTC.format(Date(datumWert.takeIf { it != 0L } ?: heuteUtc()))

private fun endung(name: String): String {
    val i = name.lastIndexOf('.')
    return if (i > 0) name.substring(i) else ""   // „.bashrc“ hat keine Endung, sondern ist der Name
}

// nr = Position unter den gewählten Dateien (0, 1, 2 …) in der Sortierung des Ordners; meta = gelesene Metadaten dieser Datei
fun neuerName(e: Eintrag, nr: Int, r: Regeln, meta: Map<String, String> = emptyMap()): String {
    val end = endung(e.name)
    var stamm = e.name.dropLast(end.length)
    if (r.ganzErsetzen) stamm = r.ersetzen
    else if (r.suchen.isNotEmpty()) stamm = stamm.replace(r.suchen, r.ersetzen)
    val vorne = ArrayList<String>(); val hinten = ArrayList<String>()
    fun teil(t: String, st: Stelle) { val x = t.trim().replace('/', '-').replace('\\', '-'); if (x.isEmpty()) return; if (st == Stelle.VORNE) vorne += x else hinten += x }
    if (r.nummerieren) teil(((r.start.toIntOrNull() ?: 1) + nr).toString().padStart((r.stellen.toIntOrNull() ?: 1).coerceIn(1, 6), '0'), r.nummerStelle)
    if (r.datum) teil(r.tagText(), r.datumStelle)
    r.meta.forEach { m -> teil(meta[m.feld].orEmpty(), m.stelle) }
    val mitte = (vorne + stamm.trim() + hinten).filter { it.isNotBlank() }.joinToString(" ")
    return (r.vorne + mitte + r.hinten).trim() + end
}

// ── Metadaten aus den Dateien: Fotos (EXIF über den Dateianfang), Musik und Videos (Tags über Bereichsanfragen) ──
object DateiMetadaten {
    class Feld(val schluessel: String, val titel: String, val arten: Set<Art>)
    val FELDER = listOf(
        Feld("aufnahme", "Aufnahmedatum", setOf(Art.BILD, Art.VIDEO)), Feld("uhrzeit", "Aufnahmezeit", setOf(Art.BILD, Art.VIDEO)),
        Feld("geaendert", "Änderungsdatum", Art.entries.toSet()), Feld("kamera", "Kamera", setOf(Art.BILD)),
        Feld("ort", "Ort", setOf(Art.BILD, Art.VIDEO)), Feld("autor", "Autor", setOf(Art.BILD, Art.AUDIO)),
        Feld("interpret", "Interpret", setOf(Art.AUDIO)), Feld("album", "Album", setOf(Art.AUDIO)), Feld("titel", "Titel", setOf(Art.AUDIO)),
        Feld("nummer", "Titelnummer", setOf(Art.AUDIO)), Feld("jahr", "Jahr", setOf(Art.AUDIO, Art.BILD, Art.VIDEO)),
    )
    fun titel(k: String) = FELDER.firstOrNull { it.schluessel == k }?.titel ?: k
    fun brauchtLesen(felder: Collection<String>) = felder.any { it != "geaendert" }

    private fun wand(ms: Long): Pair<String, String> {
        val t = FotoZeit.tag(ms)
        val min = Math.floorMod(ms / 60_000, 1440L)
        return "%04d-%02d-%02d".format(t / 10000, t / 100 % 100, t % 100) to "%02d-%02d".format(min / 60, min % 60)
    }

    suspend fun lesen(c: android.content.Context, repo: String, ordner: String, e: Eintrag): Map<String, String> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val m = HashMap<String, String>()
        m["geaendert"] = DATUM.format(Date(e.geaendert * 1000))
        val pfad = ordner.trimEnd('/') + "/" + e.name
        fun ort(lat: Double?, lon: Double?) { if (lat != null && lon != null) kotlinx.coroutines.runBlocking { Orte.suchen(c, lat, lon) }?.let { m["ort"] = it } }
        runCatching {
            when (e.art) {
                Art.BILD -> {
                    val indexiert = Fotos.eintrag("$repo:$pfad")
                    if (indexiert != null) {
                        val (d, u) = wand(indexiert.zeit); if (indexiert.foto.zeitQuelle != Foto.Z_DATEI) { m["aufnahme"] = d; m["uhrzeit"] = u; m["jahr"] = d.take(4) }
                        if (indexiert.foto.kamera.isNotEmpty()) m["kamera"] = indexiert.foto.kamera
                        indexiert.ort?.let { m["ort"] = it }
                    }
                    if (indexiert == null || "autor" !in m) {
                        val link = Api.downloadLink(repo, pfad)
                        val kopf = FotoEinlesen.bereich(link, 0, minOf(65_536L, e.groesse.coerceAtLeast(1)).toInt())
                        FotoExif.lesen(Puffer(kopf, e.groesse) { von, n -> runCatching { FotoEinlesen.bereich(link, von, n) }.getOrNull() })?.let { i ->
                            if (i.zeit > 0 && "aufnahme" !in m) { val (d, u) = wand(i.zeit); m["aufnahme"] = d; m["uhrzeit"] = u; m["jahr"] = d.take(4) }
                            kameraName(i.hersteller, i.modell).takeIf { it.isNotEmpty() && "kamera" !in m }?.let { m["kamera"] = it }
                            if (i.autor.isNotEmpty()) m["autor"] = i.autor
                            if ("ort" !in m) ort(i.lat, i.lon)
                        }
                    }
                }
                Art.AUDIO, Art.VIDEO -> {
                    val r = android.media.MediaMetadataRetriever()
                    try {
                        r.setDataSource(FernDatei(Api.downloadLink(repo, pfad), e.groesse))
                        fun t(k: Int) = r.extractMetadata(k)?.trim().orEmpty()
                        if (e.art == Art.AUDIO) {
                            t(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST).ifEmpty { t(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST) }.takeIf { it.isNotEmpty() }?.let { m["interpret"] = it }
                            t(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM).takeIf { it.isNotEmpty() }?.let { m["album"] = it }
                            t(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE).takeIf { it.isNotEmpty() }?.let { m["titel"] = it }
                            t(android.media.MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER).substringBefore('/').toIntOrNull()?.let { m["nummer"] = "%02d".format(it) }
                            t(android.media.MediaMetadataRetriever.METADATA_KEY_YEAR).take(4).takeIf { it.length == 4 }?.let { m["jahr"] = it }
                            t(android.media.MediaMetadataRetriever.METADATA_KEY_AUTHOR).ifEmpty { t(android.media.MediaMetadataRetriever.METADATA_KEY_COMPOSER) }
                                .takeIf { it.isNotEmpty() }?.let { m["autor"] = it }
                        } else {
                            val roh = t(android.media.MediaMetadataRetriever.METADATA_KEY_DATE)
                            if (roh.length >= 15) runCatching {
                                SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(roh.take(15))?.time
                            }.getOrNull()?.takeIf { it > 946_684_800_000L }?.let { val (d, u) = wand(FotoZeit.wand(it)); m["aufnahme"] = d; m["uhrzeit"] = u; m["jahr"] = d.take(4) }
                            Regex("([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)").find(t(android.media.MediaMetadataRetriever.METADATA_KEY_LOCATION))?.let { x ->
                                ort(x.groupValues[1].toDoubleOrNull(), x.groupValues[2].toDoubleOrNull())
                            }
                        }
                    } finally { runCatching { r.release() } }
                }
                else -> {}
            }
        }.onFailure { android.util.Log.w("CloudUmbenennen", "Metadaten ${e.name}", it) }
        m
    }
}

// Was gegen einen neuen Namen spricht – null = in Ordnung
private fun problem(neu: String, alt: String, alleNeuen: List<String>, uebrige: Set<String>): String? = when {
    neu.isBlank() || neu == endung(alt) -> "Name wäre leer"
    neu.any { it in "/\\" } -> "„/“ und „\\“ sind nicht erlaubt"
    neu.lowercase() in uebrige -> "gibt es schon im Ordner"
    alleNeuen.count { it.equals(neu, ignoreCase = true) } > 1 -> "kommt doppelt vor"
    else -> null
}

// Auf dem Server umbenennen. Tauschen zwei Dateien ihre Namen (oder will eine den Namen einer anderen gewählten),
// geht das in zwei Schritten über einen Zwischennamen – sonst hängt Seafile „(1)“ an.
// Gibt zurück, was tatsächlich umbenannt wurde (alt → neu), auch wenn mittendrin etwas schiefgeht.
suspend fun umbenennenAusfuehren(repo: String, ordner: String, paare: List<Pair<String, String>>,
                                 fortschritt: (Int, Int) -> Unit): Pair<List<Pair<String, String>>, Throwable?> {
    val pfad = { n: String -> ordner.trimEnd('/') + "/" + n }
    val erledigt = mutableListOf<Pair<String, String>>()
    val alteNamen = paare.map { it.first.lowercase() }.toSet()
    val zweiStufen = paare.any { (a, n) -> n.lowercase() in alteNamen && !n.equals(a, ignoreCase = true) } ||
        paare.any { (a, n) -> a.equals(n, ignoreCase = true) && a != n }   // nur Groß/Klein geändert
    val schritte = if (zweiStufen) paare.size * 2 else paare.size
    var n = 0
    return try {
        if (zweiStufen) {
            val marke = System.currentTimeMillis().toString(36)
            val zwischen = paare.mapIndexed { i, (a, _) -> a to ".umbenennen-$marke-$i${endung(a)}" }
            for ((a, z) in zwischen) { Api.umbenennen(repo, pfad(a), z); fortschritt(++n, schritte) }
            for ((i, p) in paare.withIndex()) {
                Api.umbenennen(repo, pfad(zwischen[i].second), p.second); fortschritt(++n, schritte)
                erledigt += p
            }
        } else for (p in paare) {
            Api.umbenennen(repo, pfad(p.first), p.second); fortschritt(++n, schritte)
            erledigt += p
        }
        erledigt.forEach { (a, b) -> Offline.umbenannt(repo, pfad(a), pfad(b)) }
        erledigt to null
    } catch (e: Exception) {
        erledigt.forEach { (a, b) -> Offline.umbenannt(repo, pfad(a), pfad(b)) }
        erledigt to e
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun UmbenennenWerkzeug(
    ordnerName: String, eintraege: List<Eintrag>, sortierung: Sortierung,
    laeuft: String?, zurueck: () -> Unit, ausfuehren: (List<Pair<String, String>>) -> Unit,
    startRegeln: Regeln = Regeln(),   // nur für den Emulator-Test
    repo: String = "", ordnerPfad: String = "/",
    startMeta: Map<String, Map<String, String>> = emptyMap(),   // nur für den Emulator-Test
) {
    val c = androidx.compose.ui.platform.LocalContext.current
    // Nur Dateien, in der Sortierung des Ordners (bestimmt die Nummern)
    val dateien = remember(eintraege, sortierung) {
        eintraege.filter { !it.ordner }.sortedWith(when (sortierung) {
            Sortierung.NAME -> compareBy<Eintrag> { it.name.lowercase() }
            Sortierung.DATUM -> compareByDescending<Eintrag> { it.geaendert }.thenBy { it.name.lowercase() }
            Sortierung.GROESSE -> compareByDescending<Eintrag> { it.groesse }.thenBy { it.name.lowercase() }
        })
    }
    var r by remember { mutableStateOf(startRegeln) }
    // Auswahl bleibt, auch wenn der Ordner neu geladen wird – nur Namen, die es nicht mehr gibt, fallen heraus
    var gewaehltRoh by remember { mutableStateOf(dateien.map { it.name }.toSet()) }
    val namen = remember(dateien) { dateien.map { it.name }.toSet() }
    val gewaehlt = gewaehltRoh intersect namen
    BackHandler(laeuft == null) { zurueck() }
    // Metadaten: erst lesen, wenn eines gewählt ist (Dateiname → Feld → Wert)
    val meta = remember { androidx.compose.runtime.mutableStateMapOf<String, Map<String, String>>().apply { putAll(startMeta) } }
    var metaStand by remember { mutableStateOf<String?>(null) }
    var metaWahl by remember { mutableStateOf(false) }
    var kalender by remember { mutableStateOf(false) }
    val brauchtLesen = DateiMetadaten.brauchtLesen(r.meta.map { it.feld })
    androidx.compose.runtime.LaunchedEffect(brauchtLesen, dateien) {
        if (!brauchtLesen || repo.isEmpty()) return@LaunchedEffect
        val offen = dateien.filter { it.name !in meta }
        val sperre = kotlinx.coroutines.sync.Semaphore(4)
        var n = 0
        kotlinx.coroutines.coroutineScope {
            offen.forEach { e ->
                launch {
                    sperre.acquire()
                    try { meta[e.name] = DateiMetadaten.lesen(c, repo, ordnerPfad, e); n++; metaStand = "Lese Metadaten … $n von ${offen.size}" }
                    finally { sperre.release() }
                }
            }
        }
        metaStand = null
    }
    val arten = remember(dateien) { dateien.map { it.art }.toSet() }

    val gewaehlteListe = dateien.filter { it.name in gewaehlt }
    val neu = gewaehlteListe.mapIndexed { i, e -> e.name to neuerName(e, i, r, meta[e.name] ?: mapOf("geaendert" to DATUM.format(Date(e.geaendert * 1000)))) }.toMap()
    val alleNeuen = neu.values.toList()
    // Namen, die stehen bleiben: Ordner, nicht gewählte Dateien
    val uebrige = eintraege.filter { it.ordner || it.name !in gewaehlt }.map { it.name.lowercase() }.toSet()
    val probleme = neu.mapValues { (alt, n) -> if (n == alt) null else problem(n, alt, alleNeuen, uebrige) }
    val aenderungen = neu.filter { (a, n) -> a != n }
    val fehlerZahl = probleme.values.count { it != null }

    Column(Modifier.fillMaxSize().imePadding()) {
        Kopfzeile("Mehrere umbenennen", ordnerName, if (laeuft == null) zurueck else null)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Karte {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { RegelTitel(Symbole.Suchen, if (r.ganzErsetzen) "Ganzen Namen ersetzen" else "Suchen & Ersetzen") }
                        Chip("Ganzer Name", gewaehlt = r.ganzErsetzen) { r = r.copy(ganzErsetzen = !r.ganzErsetzen) }
                    }
                    if (r.ganzErsetzen) Feld(r.ersetzen, { r = r.copy(ersetzen = it) }, "Neuer Name, z. B. Urlaub")
                    else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Feld(r.suchen, { r = r.copy(suchen = it) }, "Suchen", Modifier.weight(1f))
                        Feld(r.ersetzen, { r = r.copy(ersetzen = it) }, "Ersetzen durch", Modifier.weight(1f))
                    }
                }
            }
            item { Karte { RegelTitel(Symbole.Textfeld, "Text vorne"); Feld(r.vorne, { r = r.copy(vorne = it) }, "z. B. „Urlaub “") } }
            item { Karte { RegelTitel(Symbole.Textfeld, "Text hinten"); Feld(r.hinten, { r = r.copy(hinten = it) }, "z. B. „ (Kopie)“") } }
            item {
                Karte {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { Schalter("Nummerierung", r.nummerieren) { r = r.copy(nummerieren = it) } }
                    }
                    AnimatedVisibility(r.nummerieren) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("ab", style = Schrift.klein, color = Farbe.leise)
                            Feld(r.start, { r = r.copy(start = it.filter(Char::isDigit).take(6)) }, "1", Modifier.width(64.dp), tastatur = KeyboardType.Number)
                            Text("Stellen", style = Schrift.klein, color = Farbe.leise)
                            Feld(r.stellen, { r = r.copy(stellen = it.filter(Char::isDigit).take(1)) }, "3", Modifier.width(52.dp), tastatur = KeyboardType.Number)
                            Box(Modifier.weight(1f)) { StelleWahl(r.nummerStelle) { r = r.copy(nummerStelle = it) } }
                        }
                    }
                }
            }
            item {
                Karte {
                    Schalter("Datum", r.datum) { r = r.copy(datum = it) }
                    AnimatedVisibility(r.datum) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Knopf(r.tagText(), symbol = Symbole.Kalender) { kalender = true }
                            Box(Modifier.weight(1f)) { StelleWahl(r.datumStelle) { r = r.copy(datumStelle = it) } }
                        }
                    }
                }
            }
            item {
                Karte {
                    RegelTitel(Symbole.Info, "Metadaten")
                    r.meta.forEachIndexed { i, m ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(DateiMetadaten.titel(m.feld), style = Schrift.zeile, color = Farbe.text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            StelleWahl(m.stelle) { st -> r = r.copy(meta = r.meta.mapIndexed { j, x -> if (j == i) x.copy(stelle = st) else x }) }
                            RundKnopf(Symbole.Schliessen, "Entfernen", farbe = Farbe.leise, groesse = 40.dp) { r = r.copy(meta = r.meta.filterIndexed { j, _ -> j != i }) }
                        }
                    }
                    metaStand?.let { Text(it, style = Schrift.klein, color = Farbe.orange) }
                    Knopf(if (r.meta.isEmpty()) "Metadaten aufnehmen" else "Metadaten hinzufügen", art = KnopfArt.TEXT, symbol = Symbole.Plus) { metaWahl = true }
                }
            }
            item {
                AbschnittTitel("Dateien", Modifier.padding(top = 4.dp)) {
                    Text("${gewaehlt.size} von ${dateien.size}", style = Schrift.klein, color = Farbe.leise, modifier = Modifier.padding(end = 4.dp))
                    Knopf(if (gewaehlt.size == dateien.size) "Keine" else "Alle", art = KnopfArt.TEXT, aktiv = laeuft == null) {
                        gewaehltRoh = if (gewaehlt.size == dateien.size) emptySet() else dateien.map { it.name }.toSet()
                    }
                }
            }
            if (dateien.isEmpty()) item { Hinweis("In diesem Ordner liegen keine Dateien.") }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    dateien.forEachIndexed { i, e ->
                        val an = e.name in gewaehlt
                        val n = neu[e.name]
                        val p = probleme[e.name]
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                            .antippen(laeuft == null, gruppenForm(i, dateien.size), federn = false) { gewaehltRoh = if (an) gewaehlt - e.name else gewaehlt + e.name }
                            .background(Farbe.flaeche).padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Icon(if (an) Symbole.KastenAn else Symbole.KastenAus, if (an) "gewählt" else "nicht gewählt",
                                tint = if (an) Farbe.akzent else Farbe.leise, modifier = Modifier.size(24.dp))
                            Column(Modifier.weight(1f)) {
                                val geaendert = an && n != null && n != e.name
                                Text(e.name, style = if (geaendert) Schrift.klein else Schrift.zeile.copy(fontWeight = FontWeight.Medium),
                                    color = if (geaendert) Farbe.leise else Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    textDecoration = if (geaendert) TextDecoration.LineThrough else null)
                                if (geaendert) Text(n!!, style = Schrift.zeile, color = if (p != null) Farbe.rot else Farbe.akzent,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                                if (an && p != null) Text(p, style = Schrift.klein, color = Farbe.rot)
                            }
                        }
                    }
                }
            }
        }
        // Fuß: was passiert, und der eine Hauptknopf
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).background(Farbe.flaeche)
            .padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(when {
                laeuft != null -> laeuft
                fehlerZahl > 0 -> "$fehlerZahl Name${if (fehlerZahl == 1) "" else "n"} geht so nicht – rot markiert"
                aenderungen.isEmpty() -> "Noch keine Änderung – oben eine Regel eintragen"
                else -> "${aenderungen.size} von ${gewaehlt.size} Dateien bekommen einen neuen Namen"
            }, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold),
                color = when { laeuft != null -> Farbe.orange; fehlerZahl > 0 -> Farbe.rot; else -> Farbe.leise })
            Knopf(if (laeuft != null) "Läuft …" else if (aenderungen.size == 1) "1 Datei umbenennen" else "${aenderungen.size} Dateien umbenennen",
                Modifier.fillMaxWidth().heightIn(min = 54.dp), KnopfArt.HAUPT, symbol = Symbole.Bearbeiten,
                aktiv = laeuft == null && fehlerZahl == 0 && aenderungen.isNotEmpty()) {
                ausfuehren(aenderungen.toList())
            }
        }
    }
    if (metaWahl) Blatt({ metaWahl = false }) {
        BlattKopf("Metadaten aufnehmen", "In den Namen übernehmen – je Datei gelesen") { TypKachel(Art.SONSTIGE) }
        DateiMetadaten.FELDER.filter { f -> f.arten.any { it in arten } && r.meta.none { it.feld == f.schluessel } }.forEach { f ->
            BlattPunkt(Symbole.Info, f.titel) { metaWahl = false; r = r.copy(meta = r.meta + MetaRegel(f.schluessel)) }
        }
    }
    if (kalender) KalenderFenster(java.time.LocalDate.ofEpochDay(Math.floorDiv(r.datumWert.takeIf { it != 0L } ?: heuteUtc(), 86_400_000L)),
        "Datum für die Namen", { kalender = false }) { d ->
        r = r.copy(datumWert = d.toEpochDay() * 86_400_000L); kalender = false
    }
}

// Vorne / hinten
@Composable
private fun StelleWahl(st: Stelle, waehlen: (Stelle) -> Unit) {
    Segmente(Stelle.entries.map { Segment(it.titel, null) }, st.ordinal, Modifier, breit = false) { waehlen(Stelle.entries[it]) }
}

@Composable
private fun RegelTitel(symbol: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(symbol, null, tint = Farbe.akzent, modifier = Modifier.size(22.dp))
        Text(text, style = Schrift.zeile, color = Farbe.text)
    }
}
