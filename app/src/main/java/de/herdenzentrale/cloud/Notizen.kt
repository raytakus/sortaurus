package de.herdenzentrale.cloud

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ── Notizen: Markdown (.md) und reiner Text (.txt) lesen und bearbeiten ──
// Leseansicht mit abhakbaren Kästchen, Editor mit Formatleiste. Gespeichert wird automatisch kurz nach dem Tippen;
// bis der Server bestätigt, liegt der Text zusätzlich als Entwurf auf dem Handy (wie im HTML-Editor).

object Notizen {
    // „repo:pfad“ einer gerade angelegten Notiz → öffnet gleich im Editor statt in der Leseansicht
    var direktBearbeiten: String? = null
    const val GRENZE = 1_000_000L         // größere Textdateien nur lesen (Editor bliebe sonst hängen)

    fun istNotiz(name: String) = Art.endung(name) in setOf("md", "markdown", "txt")
    fun istMarkdown(name: String) = Art.endung(name) in setOf("md", "markdown")

    // Neue Notiz anlegen: <ordner>/<Titel>.md mit Überschrift; gibt es den Namen schon, kommt „(2)“ dazu. Ergebnis: Pfad.
    suspend fun anlegen(repo: String, ordner: String, titel: String): Pair<String, Eintrag> {
        val name = Geteilt.sauber(titel.trim().ifEmpty { "Notiz" })
        runCatching { Api.ordnerAnlegen(repo, ordner) }
        val vorhanden = runCatching { Api.ordner(repo, ordner).map { it.name.lowercase() }.toSet() }.getOrDefault(emptySet())
        var datei = "$name.md"; var n = 2
        while (datei.lowercase() in vorhanden) datei = "$name ($n).md".also { n++ }
        val inhalt = "# ${titel.trim().ifEmpty { "Notiz" }}\n\n".toByteArray()
        Api.bytesSpeichern(repo, ordner, datei, inhalt)
        val pfad = ordner.trimEnd('/') + "/" + datei
        val e = runCatching { Api.ordner(repo, ordner).firstOrNull { it.name == datei } }.getOrNull()
            ?: Eintrag(datei, false, inhalt.size.toLong(), System.currentTimeMillis() / 1000, "")
        direktBearbeiten = "$repo:$pfad"
        return pfad to e
    }
}

// ══ Markdown: Blöcke und Zeilenformat – bewusst klein gehalten (was man in Notizen braucht) ══
sealed class MdBlock {
    data class Ueberschrift(val ebene: Int, val text: String) : MdBlock()
    data class Absatz(val text: String) : MdBlock()
    // haken: null = kein Kästchen; zeile = Zeilennummer im Text (zum Abhaken)
    data class Punkt(val text: String, val marke: String, val tiefe: Int, val haken: Boolean?, val zeile: Int) : MdBlock()
    data class Zitat(val text: String) : MdBlock()
    data class Code(val text: String) : MdBlock()
    object Linie : MdBlock()
}

object Markdown {
    private val UEBERSCHRIFT = Regex("^(#{1,6})\\s+(.*?)\\s*#*\\s*$")
    val PUNKT = Regex("^(\\s*)([-*+]|\\d{1,3}[.)])\\s+(?:\\[([ xX])]\\s+)?(.*)$")
    private val LINIE = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$")

    fun bloecke(text: String): List<MdBlock> {
        val zeilen = text.replace("\r\n", "\n").split('\n')
        val aus = ArrayList<MdBlock>()
        val absatz = StringBuilder()
        fun absatzEnde() { if (absatz.isNotBlank()) aus += MdBlock.Absatz(absatz.toString().trimEnd()); absatz.clear() }
        var i = 0
        while (i < zeilen.size) {
            val z = zeilen[i]
            when {
                z.trimStart().startsWith("```") -> {
                    absatzEnde()
                    val code = StringBuilder(); i++
                    while (i < zeilen.size && !zeilen[i].trimStart().startsWith("```")) { code.append(zeilen[i]).append('\n'); i++ }
                    aus += MdBlock.Code(code.toString().trimEnd('\n'))
                }
                z.isBlank() -> absatzEnde()
                UEBERSCHRIFT.matches(z) -> { absatzEnde(); val m = UEBERSCHRIFT.find(z)!!; aus += MdBlock.Ueberschrift(m.groupValues[1].length, m.groupValues[2]) }
                LINIE.matches(z) -> { absatzEnde(); aus += MdBlock.Linie }
                z.trimStart().startsWith(">") -> {
                    absatzEnde()
                    val t = StringBuilder()
                    while (i < zeilen.size && zeilen[i].trimStart().startsWith(">")) { t.append(zeilen[i].trimStart().removePrefix(">").removePrefix(" ")).append('\n'); i++ }
                    aus += MdBlock.Zitat(t.toString().trimEnd()); continue
                }
                PUNKT.matches(z) -> {
                    absatzEnde()
                    val m = PUNKT.find(z)!!
                    val tiefe = m.groupValues[1].replace("\t", "    ").length / 2
                    val haken = m.groupValues[3].takeIf { it.isNotEmpty() }?.let { it != " " }
                    val marke = m.groupValues[2].let { if (it.first().isDigit()) it.dropLast(1) + "." else "•" }
                    aus += MdBlock.Punkt(m.groupValues[4], marke, tiefe.coerceAtMost(4), haken, i)
                }
                else -> { if (absatz.isNotEmpty()) absatz.append('\n'); absatz.append(z.trim()) }
            }
            i++
        }
        absatzEnde()
        return aus
    }

    // Kästchen in Zeile `zeile` umschalten: [ ] ↔ [x]
    fun abhaken(text: String, zeile: Int): String {
        val zeilen = text.split('\n').toMutableList()
        if (zeile !in zeilen.indices) return text
        val z = zeilen[zeile]
        zeilen[zeile] = when {
            z.contains("[ ]") -> z.replaceFirst("[ ]", "[x]")
            z.contains("[x]") -> z.replaceFirst("[x]", "[ ]")
            z.contains("[X]") -> z.replaceFirst("[X]", "[ ]")
            else -> z
        }
        return zeilen.joinToString("\n")
    }

    // Zeilenformat: **fett**, *kursiv*, `Code`, ~~durchgestrichen~~, [Text](Adresse) und nackte Adressen
    private val INLINE = Regex(
        "(\\*\\*|__)(.+?)\\1" +                                   // 1,2 fett
        "|(?<![\\w*])\\*(?![\\s*])(.+?)(?<![\\s*])\\*(?!\\*)" +    // 3 kursiv mit *
        "|(?<!\\w)_(?![\\s_])(.+?)(?<![\\s_])_(?!\\w)" +           // 4 kursiv mit _
        "|`([^`]+)`" +                                             // 5 Code
        "|~~(.+?)~~" +                                             // 6 durchgestrichen
        "|\\[([^\\]]+)]\\(([^)\\s]+)\\)" +                         // 7,8 Link
        "|(https?://[^\\s)\\]]+)")                                 // 9 Adresse

    fun zeile(text: String, akzent: androidx.compose.ui.graphics.Color, codeFlaeche: androidx.compose.ui.graphics.Color): AnnotatedString = buildAnnotatedString {
        fun anhaengen(t: String) {
            var pos = 0
            for (m in INLINE.findAll(t)) {
                append(t.substring(pos, m.range.first))
                val g = m.groupValues
                when {
                    g[2].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { anhaengen(g[2]) }
                    g[3].isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { anhaengen(g[3]) }
                    g[4].isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { anhaengen(g[4]) }
                    g[5].isNotEmpty() -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeFlaeche)) { append(g[5]) }
                    g[6].isNotEmpty() -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { anhaengen(g[6]) }
                    g[7].isNotEmpty() -> withLink(LinkAnnotation.Url(g[8], TextLinkStyles(SpanStyle(color = akzent, textDecoration = TextDecoration.Underline)))) { anhaengen(g[7]) }
                    g[9].isNotEmpty() -> withLink(LinkAnnotation.Url(g[9], TextLinkStyles(SpanStyle(color = akzent, textDecoration = TextDecoration.Underline)))) { append(g[9]) }
                }
                pos = m.range.last + 1
            }
            append(t.substring(pos))
        }
        anhaengen(text)
    }
}

// ══ Bearbeiten: Hilfen für die Formatleiste (arbeiten auf Text + Markierung) ══
object NotizFormat {
    private fun zeilenBereich(t: String, sel: TextRange): IntRange {
        val anfang = t.lastIndexOf('\n', (sel.min - 1).coerceAtLeast(-1)).let { if (sel.min == 0) 0 else it + 1 }
        val ende = t.indexOf('\n', sel.max).let { if (it < 0) t.length else it }
        return anfang until ende
    }

    private val MARKEN = Regex("^(\\s*)(?:[-*+]\\s+\\[[ xX]]\\s+|[-*+]\\s+|\\d{1,3}[.)]\\s+|>\\s?|#{1,6}\\s+)")

    // Jede berührte Zeile bekommt die Marke (oder verliert sie, wenn alle sie schon haben). Andere Zeilenmarken werden ersetzt.
    fun zeilenMarke(w: TextFieldValue, marke: String, nummeriert: Boolean = false): TextFieldValue {
        val t = w.text
        val b = zeilenBereich(t, w.selection)
        val zeilen = t.substring(b.first, b.last + 1).split('\n')
        val alleHaben = zeilen.all { z -> if (nummeriert) Regex("^\\s*\\d{1,3}[.)]\\s").containsMatchIn(z) else z.trimStart().startsWith(marke) }
        val neu = zeilen.mapIndexed { i, z ->
            val m = MARKEN.find(z)
            val einzug = m?.groupValues?.get(1) ?: z.takeWhile { it == ' ' }
            val rest = if (m != null) z.substring(m.range.last + 1) else z.trimStart()
            if (alleHaben) einzug + rest else einzug + (if (nummeriert) "${i + 1}. " else marke) + rest
        }.joinToString("\n")
        val text = t.substring(0, b.first) + neu + t.substring(b.last + 1)
        val ende = b.first + neu.length
        return TextFieldValue(text, if (w.selection.collapsed) TextRange(ende.coerceAtMost(text.length)) else TextRange(b.first, ende))
    }

    // Überschrift: keine → # → ## → ### → keine
    fun ueberschrift(w: TextFieldValue): TextFieldValue {
        val t = w.text
        val b = zeilenBereich(t, TextRange(w.selection.min))
        val z = t.substring(b.first, b.last + 1)
        val ebene = Regex("^(#{1,6})\\s").find(z)?.groupValues?.get(1)?.length ?: 0
        val rest = z.replace(Regex("^#{1,6}\\s+"), "")
        val neu = when (ebene) { 0 -> "# "; 1 -> "## "; 2 -> "### "; else -> "" } + rest
        val text = t.substring(0, b.first) + neu + t.substring(b.last + 1)
        return TextFieldValue(text, TextRange(b.first + neu.length))
    }

    // **…**, *…*, `…`: um die Markierung legen (oder wieder entfernen); ohne Markierung Cursor zwischen die Zeichen
    fun umschliessen(w: TextFieldValue, z: String): TextFieldValue {
        val t = w.text; val s = w.selection
        if (s.collapsed) return TextFieldValue(t.substring(0, s.min) + z + z + t.substring(s.min), TextRange(s.min + z.length))
        val innen = t.substring(s.min, s.max)
        val davor = t.substring(0, s.min); val danach = t.substring(s.max)
        if (davor.endsWith(z) && danach.startsWith(z))
            return TextFieldValue(davor.dropLast(z.length) + innen + danach.drop(z.length), TextRange(s.min - z.length, s.max - z.length))
        return TextFieldValue(davor + z + innen + z + danach, TextRange(s.min + z.length, s.max + z.length))
    }

    fun einfuegen(w: TextFieldValue, text: String): TextFieldValue {
        val t = w.text; val s = w.selection
        return TextFieldValue(t.substring(0, s.min) + text + t.substring(s.max), TextRange(s.min + text.length))
    }

    // Eingabetaste in einer Liste: nächste Zeile bekommt dieselbe Marke (Nummer +1, leeres Kästchen);
    // Eingabe in einem leeren Listenpunkt beendet die Liste.
    fun listeFortsetzen(alt: TextFieldValue, neu: TextFieldValue): TextFieldValue {
        val c = neu.selection.min
        if (!neu.selection.collapsed || neu.text.length != alt.text.length + 1 || c < 1 || neu.text[c - 1] != '\n') return neu
        if (alt.text != neu.text.removeRange(c - 1, c)) return neu
        val anfang = neu.text.lastIndexOf('\n', c - 2) + 1
        val vorige = neu.text.substring(anfang, c - 1)
        val m = Markdown.PUNKT.find(vorige) ?: return neu
        val einzug = m.groupValues[1]; val marke = m.groupValues[2]; val kasten = m.groupValues[3]
        if (m.groupValues[4].isBlank()) {
            // leerer Punkt → Marke weg, keine neue Zeile
            val text = neu.text.substring(0, anfang) + neu.text.substring(c)
            return TextFieldValue(text, TextRange(anfang))
        }
        val naechste = einzug + (marke.dropLast(1).toIntOrNull()?.let { "${it + 1}${marke.last()}" } ?: marke) + " " + (if (kasten.isNotEmpty()) "[ ] " else "")
        return TextFieldValue(neu.text.substring(0, c) + naechste + neu.text.substring(c), TextRange(c + naechste.length))
    }
}

private sealed class NotizStand {
    object Aktuell : NotizStand()
    object Geaendert : NotizStand()
    object Laeuft : NotizStand()
    data class Fertig(val zeit: Long) : NotizStand()
    data class Fehler(val text: String) : NotizStand()
}

// ══ Seite einer Notiz: Lesen ⇄ Bearbeiten ══
@Composable
fun NotizSeite(q: Quelle, unter: String, zurueck: () -> Unit, melden: (String) -> Unit, aktionen: () -> Unit) {
    val c = LocalContext.current
    val h = remember(q) { Herkunft.von(q) }
    // Lokale Datei ohne bekannte Herkunft: direkt auf dem Handy speichern
    val schreibbar = !(q is Quelle.Fern && q.bib.nurLesen) && (h != null || q is Quelle.Lokal)
    var start by remember(q) { mutableStateOf<String?>(null) }
    var entwurf by remember(q) { mutableStateOf<Pair<String, Long>?>(null) }
    var vomServer by remember(q) { mutableStateOf("") }
    var fehler by remember(q) { mutableStateOf<String?>(null) }
    var zuGross by remember(q) { mutableStateOf(false) }
    LaunchedEffect(q) {
        runCatching {
            val f = frischLaden(c, q, h)
            if (f.length() > Notizen.GRENZE) { zuGross = true; return@runCatching }
            val text = withContext(Dispatchers.IO) { f.readText() }
            vomServer = text
            val e = h?.let { entwurfDatei(c, it) }?.takeIf { it.isFile }
            val et = e?.let { withContext(Dispatchers.IO) { it.readText() } }
            if (et != null && et != text && schreibbar) entwurf = et to e!!.lastModified() else { e?.delete(); start = text }
        }.onFailure { fehler = it.message ?: "Fehler" }
    }
    when {
        fehler != null -> Column(Modifier.fillMaxSize()) { Kopfzeile(q.name, unter, zurueck, thema = false); FehlerAnzeige(fehler ?: "") }
        zuGross -> Column(Modifier.fillMaxSize()) {
            Kopfzeile(q.name, unter, zurueck, thema = false) { RundKnopf(Symbole.Mehr, "Aktionen", onClick = aktionen) }
            Leer(Symbole.Datei, "Zu groß zum Bearbeiten", "Über 1 MB – zum Lesen über „Aktionen → In anderer App öffnen“.")
        }
        entwurf != null -> Column(Modifier.fillMaxSize()) {
            Kopfzeile(q.name, unter, zurueck, thema = false)
            val (et, zeit) = entwurf!!
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Ungespeicherter Entwurf gefunden", style = Schrift.titel, color = Farbe.text)
                Text("Vom ${SimpleDateFormat("dd.MM. HH:mm", Locale.GERMANY).format(Date(zeit))} – er wurde noch nicht auf den Server übertragen.",
                    style = Schrift.text, color = Farbe.leise)
                Knopf("Entwurf weiterbearbeiten", Modifier.fillMaxWidth(), KnopfArt.HAUPT) { start = et; entwurf = null }
                Knopf("Entwurf verwerfen, Datei vom Server nehmen", Modifier.fillMaxWidth(), KnopfArt.GEFAHR) {
                    h?.let { entwurfDatei(c, it).delete() }; start = vomServer; entwurf = null
                }
            }
        }
        start == null -> Column(Modifier.fillMaxSize()) { Kopfzeile(q.name, unter, zurueck, thema = false); Warten("Lade aktuelle Fassung …") }
        else -> NotizFlaeche(q, h, schreibbar, start!!, unter, zurueck, melden, aktionen)
    }
}

@Composable
private fun NotizFlaeche(q: Quelle, h: Herkunft?, schreibbar: Boolean, startText: String, unter: String,
                         zurueck: () -> Unit, melden: (String) -> Unit, aktionen: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val markdown = Notizen.istMarkdown(q.name)
    val schluessel = h?.let { "${it.repo}:${it.pfad}" }
    var bearbeiten by remember {
        mutableStateOf(schreibbar && (startText.isBlank() || (schluessel != null && Notizen.direktBearbeiten == schluessel)).also { Notizen.direktBearbeiten = null })
    }
    var wert by remember { mutableStateOf(TextFieldValue(startText, TextRange(startText.length))) }
    var gespeichert by remember { mutableStateOf(startText) }
    var stand by remember { mutableStateOf<NotizStand>(NotizStand.Aktuell) }
    var schliessenDanach by remember { mutableStateOf(false) }
    var linkFenster by remember { mutableStateOf(false) }
    // Rückgängig: Stände des Texts (ein neuer Stand nach einer Tipp-Pause oder bei jeder Leistenaktion)
    val verlauf = remember { mutableListOf(startText) }
    var verlaufPos by remember { mutableStateOf(0) }
    var letzteEingabe by remember { mutableStateOf(0L) }
    val sperre = remember { Mutex() }
    val fokus = remember { FocusRequester() }

    fun merken(t: String, sofort: Boolean) {
        val jetzt = System.currentTimeMillis()
        if (t == verlauf.getOrNull(verlaufPos)) return
        if (sofort || jetzt - letzteEingabe > 1200 || verlaufPos < verlauf.lastIndex) {
            while (verlauf.lastIndex > verlaufPos) verlauf.removeAt(verlauf.lastIndex)
            verlauf += t; if (verlauf.size > 200) verlauf.removeAt(0)
            verlaufPos = verlauf.lastIndex
        } else verlauf[verlaufPos] = t
        letzteEingabe = jetzt
    }
    fun setzen(neu: TextFieldValue, sofort: Boolean = false) { wert = neu; merken(neu.text, sofort) }

    suspend fun speichern(text: String) = sperre.withLock {
        if (text == gespeichert) { if (schliessenDanach) zurueck(); return@withLock }
        val hk = h
        if (hk == null) {
            if (q is Quelle.Lokal) runCatching { withContext(Dispatchers.IO) { q.datei.writeText(text) } }
                .onSuccess { gespeichert = text; stand = NotizStand.Fertig(System.currentTimeMillis()) }
                .onFailure { stand = NotizStand.Fehler(it.message ?: "Fehler") }
            if (schliessenDanach) zurueck()
            return@withLock
        }
        stand = NotizStand.Laeuft
        val bytes = text.toByteArray()
        try {
            withContext(Dispatchers.IO) { entwurfDatei(c, hk).apply { parentFile?.mkdirs() }.writeBytes(bytes) }
            Api.bytesSpeichern(hk.repo, hk.ordner, hk.pfad.substringAfterLast('/'), bytes)
            withContext(Dispatchers.IO) { Offline.lokal(hk.repo, hk.pfad)?.writeBytes(bytes); entwurfDatei(c, hk).delete() }
            gespeichert = text
            stand = NotizStand.Fertig(System.currentTimeMillis())
            if (schliessenDanach) zurueck()
        } catch (e: Exception) {
            stand = NotizStand.Fehler(if (e is java.io.IOException) "offline – Entwurf auf dem Handy" else (e.message ?: "Fehler"))
            if (schliessenDanach) { schliessenDanach = false; melden("Nicht gespeichert – der Entwurf bleibt auf dem Handy"); zurueck() }
        }
    }

    // Automatisch speichern: 1,5 s nach der letzten Änderung; nach einem Fehlschlag alle 30 s erneut
    LaunchedEffect(wert.text) {
        if (wert.text == gespeichert) return@LaunchedEffect
        if (stand !is NotizStand.Laeuft) stand = NotizStand.Geaendert
        delay(1500)
        speichern(wert.text)
    }
    LaunchedEffect(stand) { if (stand is NotizStand.Fehler) { delay(30_000); speichern(wert.text) } }

    fun verlassen() {
        if (wert.text != gespeichert && h != null) { schliessenDanach = true; scope.launch { speichern(wert.text) } } else zurueck()
    }
    BackHandler { verlassen() }

    Column(Modifier.fillMaxSize().background(Farbe.grund).imePadding()) {
        // ── Kopf: zurück · Name + Speicherstand · Lesen/Bearbeiten · ↶ ↷ · Aktionen ──
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            RundKnopf(Symbole.Zurueck, "Zurück", Modifier.padding(horizontal = 4.dp)) { verlassen() }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(q.name.substringBeforeLast('.') + if (stand is NotizStand.Geaendert) " ●" else "", style = Schrift.zeile.copy(fontSize = 17.sp),
                    color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val (symbol, text, farbe) = when (val s = stand) {
                    NotizStand.Aktuell -> Triple(if (schreibbar) Symbole.Gespeichert else Symbole.Schloss, if (schreibbar) unter else "Nur lesen · $unter", Farbe.leise)
                    NotizStand.Geaendert -> Triple(Symbole.Hochladen, "Änderungen – speichert gleich", Farbe.leise)
                    NotizStand.Laeuft -> Triple(Symbole.Hochladen, "Speichert …", Farbe.akzent)
                    is NotizStand.Fertig -> Triple(Symbole.Gespeichert, "Gespeichert ${SimpleDateFormat("HH:mm", Locale.GERMANY).format(Date(s.zeit))}", Farbe.gruen)
                    is NotizStand.Fehler -> Triple(Symbole.Offline, "Nicht gespeichert: ${s.text}", Farbe.orange)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(symbol, null, tint = farbe, modifier = Modifier.size(14.dp))
                    Text(text, style = Schrift.mini.copy(fontWeight = FontWeight.Medium), color = farbe, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (bearbeiten) {
                RundKnopf(Symbole.Rueckgaengig, "Rückgängig", aktiv = verlaufPos > 0) {
                    verlaufPos--; val t = verlauf[verlaufPos]; wert = TextFieldValue(t, TextRange(t.length))
                }
                RundKnopf(Symbole.Wiederholen, "Wiederholen", aktiv = verlaufPos < verlauf.lastIndex) {
                    verlaufPos++; val t = verlauf[verlaufPos]; wert = TextFieldValue(t, TextRange(t.length))
                }
            }
            if (schreibbar) RundKnopf(if (bearbeiten) Symbole.Vorschau else Symbole.Bearbeiten, if (bearbeiten) "Lesen" else "Bearbeiten") { bearbeiten = !bearbeiten }
            RundKnopf(Symbole.Mehr, "Aktionen") { scope.launch { if (wert.text != gespeichert) speichern(wert.text); aktionen() } }
        }

        if (!bearbeiten) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (markdown) NotizLesen(wert.text, abhaken = if (schreibbar) ({ zeile -> setzen(TextFieldValue(Markdown.abhaken(wert.text, zeile), wert.selection), sofort = true) }) else null)
                else SelectionContainer {
                    Text(wert.text, style = Schrift.text, color = Farbe.text, modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp))
                }
                if (wert.text.isBlank()) Leer(Symbole.Notiz, "Noch leer", if (schreibbar) "Oben auf den Stift tippen und losschreiben." else null)
            }
        } else {
            LaunchedEffect(Unit) { runCatching { fokus.requestFocus() } }
            BasicTextField(
                wert, { neu ->
                    val fertig = if (markdown) NotizFormat.listeFortsetzen(wert, neu) else neu
                    if (fertig.text != wert.text) merken(fertig.text, false)
                    wert = fertig
                },
                Modifier.weight(1f).fillMaxWidth().focusRequester(fokus).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
                textStyle = Schrift.text.copy(color = Farbe.text, fontSize = 16.sp, lineHeight = 24.sp),
                cursorBrush = SolidColor(Farbe.akzent),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            if (markdown) Row(
                Modifier.fillMaxWidth().background(Farbe.flaeche).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                RundKnopf(Symbole.Ueberschrift, "Überschrift", groesse = 42.dp, symbolGroesse = 22.dp) { setzen(NotizFormat.ueberschrift(wert), true) }
                RundKnopf(Symbole.Fett, "Fett", groesse = 42.dp, symbolGroesse = 22.dp) { setzen(NotizFormat.umschliessen(wert, "**"), true) }
                RundKnopf(Symbole.Kursiv, "Kursiv", groesse = 42.dp, symbolGroesse = 22.dp) { setzen(NotizFormat.umschliessen(wert, "*"), true) }
                RundKnopf(Symbole.Checkliste, "Checkliste", groesse = 42.dp, symbolGroesse = 22.dp) { setzen(NotizFormat.zeilenMarke(wert, "- [ ] "), true) }
                RundKnopf(Symbole.Liste, "Aufzählung", groesse = 42.dp, symbolGroesse = 22.dp) { setzen(NotizFormat.zeilenMarke(wert, "- "), true) }
                RundKnopf(Symbole.NummernListe, "Nummerierte Liste", groesse = 42.dp, symbolGroesse = 22.dp) { setzen(NotizFormat.zeilenMarke(wert, "1. ", nummeriert = true), true) }
                RundKnopf(Symbole.Link, "Link", groesse = 42.dp, symbolGroesse = 22.dp) { linkFenster = true }
                RundKnopf(Symbole.Zitat, "Zitat", groesse = 42.dp, symbolGroesse = 22.dp) { setzen(NotizFormat.zeilenMarke(wert, "> "), true) }
                RundKnopf(Symbole.Code, "Code", groesse = 42.dp, symbolGroesse = 22.dp) { setzen(NotizFormat.umschliessen(wert, "`"), true) }
                RundKnopf(Symbole.Trennlinie, "Trennlinie", groesse = 42.dp, symbolGroesse = 22.dp) { setzen(NotizFormat.einfuegen(wert, "\n---\n"), true) }
            }
        }
    }
    if (linkFenster) {
        val markiert = wert.text.substring(wert.selection.min, wert.selection.max)
        var text by remember { mutableStateOf(markiert) }
        var adresse by remember { mutableStateOf(if (markiert.startsWith("http")) markiert else "https://") }
        Fenster({ linkFenster = false }, "Link einfügen", Symbole.Link) {
            Feld(text, { text = it }, "Text, z. B. Bauantrag", autofokus = true)
            Feld(adresse, { adresse = it }, "Adresse", tastatur = androidx.compose.ui.text.input.KeyboardType.Uri)
            FensterKnoepfe {
                Knopf("Abbrechen", art = KnopfArt.TEXT) { linkFenster = false }
                Knopf("Einfügen", art = KnopfArt.HAUPT, aktiv = adresse.length > 8) {
                    linkFenster = false
                    setzen(NotizFormat.einfuegen(wert, "[${text.ifBlank { adresse }}](${adresse.trim()})"), true)
                }
            }
        }
    }
}

// ══ Leseansicht ══
@Composable
fun NotizLesen(text: String, abhaken: ((Int) -> Unit)?, modifier: Modifier = Modifier) {
    val bloecke = remember(text) { Markdown.bloecke(text) }
    val akzent = Farbe.akzent; val codeFlaeche = Farbe.flaeche2
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 40.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (b in bloecke) when (b) {
            is MdBlock.Ueberschrift -> Text(Markdown.zeile(b.text, akzent, codeFlaeche), color = Farbe.text,
                style = when (b.ebene) { 1 -> Schrift.anzeige.copy(fontSize = 26.sp, lineHeight = 32.sp); 2 -> Schrift.titel; else -> Schrift.abschnitt },
                modifier = Modifier.padding(top = if (b.ebene == 1) 6.dp else 10.dp))
            is MdBlock.Absatz -> Text(Markdown.zeile(b.text, akzent, codeFlaeche), style = Schrift.text.copy(fontSize = 16.sp, lineHeight = 24.sp), color = Farbe.text)
            is MdBlock.Punkt -> Row(Modifier.padding(start = (b.tiefe * 18).dp), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (b.haken != null) {
                    Icon(if (b.haken) Symbole.KastenAn else Symbole.KastenAus, if (b.haken) "erledigt" else "offen",
                        tint = if (b.haken) Farbe.akzent else Farbe.leise,
                        modifier = Modifier.size(24.dp).clip(RoundedCornerShape(6.dp))
                            .then(if (abhaken != null) Modifier.antippen(form = RoundedCornerShape(6.dp)) { abhaken(b.zeile) } else Modifier))
                } else Text(b.marke, style = Schrift.text.copy(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold), color = Farbe.akzent,
                    modifier = Modifier.width(if (b.marke == "•") 12.dp else 24.dp))
                Text(Markdown.zeile(b.text, akzent, codeFlaeche), style = Schrift.text.copy(fontSize = 16.sp, lineHeight = 24.sp,
                    textDecoration = if (b.haken == true) TextDecoration.LineThrough else null),
                    color = if (b.haken == true) Farbe.leise else Farbe.text, modifier = Modifier.weight(1f))
            }
            is MdBlock.Zitat -> Row(Modifier.fillMaxWidth().heightIn(min = 24.dp)) {
                Box(Modifier.width(4.dp).height(24.dp).clip(RoundedCornerShape(2.dp)).background(Farbe.akzent))
                Text(Markdown.zeile(b.text, akzent, codeFlaeche), style = Schrift.text.copy(fontSize = 16.sp, lineHeight = 24.sp, fontStyle = FontStyle.Italic),
                    color = Farbe.leise, modifier = Modifier.padding(start = 12.dp))
            }
            is MdBlock.Code -> Text(b.text, fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp, color = Farbe.text,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Farbe.flaeche2).horizontalScroll(rememberScrollState()).padding(12.dp))
            MdBlock.Linie -> Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).height(1.dp).background(Farbe.rand))
        }
        Spacer(Modifier.height(8.dp))
    }
}
