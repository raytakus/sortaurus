package de.herdenzentrale.cloud

import android.annotation.SuppressLint
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.JavascriptInterface
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ── HTML-Editor: Code (CodeMirror) | Visuell (direkt in der Seite tippen) | Vorschau ──
// Gespeichert wird automatisch kurz nach dem Tippen; Seafile behält jede alte Fassung im Verlauf.
// Bis der Server bestätigt, liegt der Text zusätzlich als Entwurf auf dem Handy.

private enum class Modus(val js: String, val titel: String) { CODE("code", "Code"), VISUELL("visuell", "Visuell"), VORSCHAU("vorschau", "Vorschau") }

private sealed class Speicherstand {
    object Aktuell : Speicherstand()
    object Geaendert : Speicherstand()
    object Laeuft : Speicherstand()
    data class Fertig(val zeit: Long) : Speicherstand()
    data class Fehler(val text: String) : Speicherstand()
}

internal fun entwurfDatei(c: android.content.Context, h: Herkunft) = File(File(c.filesDir, "entwuerfe/${h.repo}"), h.pfad.trimStart('/'))

// Immer frisch vom Server laden (die Offline-Kopie oder der Anzeige-Zwischenspeicher könnten alt sein)
internal suspend fun frischLaden(c: android.content.Context, q: Quelle, h: Herkunft?): File {
    if (h != null && Konto.verbunden) {
        val ziel = File(File(c.cacheDir, "editor/${h.repo}"), h.pfad.trimStart('/'))
        val ok = runCatching { Api.herunterladen(h.repo, h.pfad, ziel) }.isSuccess
        if (ok) return ziel
    }
    return q.lokaleDatei ?: throw Exception("Datei ist offline nicht verfügbar")
}

private fun relativ(vonOrdner: String, ziel: String): String {
    val a = vonOrdner.trim('/').split('/').filter { it.isNotEmpty() }
    val b = ziel.trim('/').split('/').filter { it.isNotEmpty() }
    var i = 0
    while (i < a.size && i < b.size - 1 && a[i] == b[i]) i++
    return (List(a.size - i) { ".." } + b.drop(i).map { Uri.encode(it) }).joinToString("/")
}

private fun jsText(s: String) = JSONObject.quote(s)

@Composable
fun HtmlEditor(q: Quelle, beenden: (File?) -> Unit, melden: (String) -> Unit) {
    val c = LocalContext.current
    val h = remember(q) { Herkunft.von(q) }
    var datei by remember(q) { mutableStateOf<File?>(null) }
    var start by remember(q) { mutableStateOf<String?>(null) }
    var entwurf by remember(q) { mutableStateOf<Pair<String, Long>?>(null) }
    var fehler by remember(q) { mutableStateOf<String?>(null) }

    LaunchedEffect(q) {
        runCatching {
            val f = frischLaden(c, q, h)
            val text = withContext(Dispatchers.IO) { f.readText() }
            val e = h?.let { entwurfDatei(c, it) }?.takeIf { it.isFile }
            val et = e?.let { withContext(Dispatchers.IO) { it.readText() } }
            datei = f
            if (et != null && et != text) entwurf = et to e!!.lastModified() else { e?.delete(); start = text }
        }.onFailure { fehler = it.message ?: "Fehler" }
    }

    BackHandler(start == null) { beenden(null) }
    when {
        fehler != null -> Column(Modifier.fillMaxSize()) {
            Kopfzeile(q.name, "Bearbeiten", { beenden(null) }, thema = false)
            FehlerAnzeige(fehler ?: "")
        }
        entwurf != null -> Column(Modifier.fillMaxSize()) {
            Kopfzeile(q.name, "Bearbeiten", { beenden(null) }, thema = false)
            val (et, zeit) = entwurf!!
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Ungespeicherter Entwurf gefunden", style = Schrift.titel, color = Farbe.text)
                Text("Vom ${SimpleDateFormat("dd.MM. HH:mm", Locale.GERMANY).format(Date(zeit))} – er wurde noch nicht auf den Server übertragen.",
                    style = Schrift.text, color = Farbe.leise)
                Knopf("Entwurf weiterbearbeiten", Modifier.fillMaxWidth(), KnopfArt.HAUPT) { start = et; entwurf = null }
                Knopf("Entwurf verwerfen, Datei vom Server nehmen", Modifier.fillMaxWidth(), KnopfArt.GEFAHR) {
                    h?.let { entwurfDatei(c, it).delete() }
                    start = datei!!.readText(); entwurf = null
                }
            }
        }
        start == null || datei == null -> Column(Modifier.fillMaxSize()) {
            Kopfzeile(q.name, "Bearbeiten", { beenden(null) }, thema = false)
            Warten("Lade aktuelle Fassung …")
        }
        else -> EditorFlaeche(q, h, datei!!, start!!, beenden, melden)
    }
}

@SuppressLint("JavascriptInterface")
@Composable
private fun EditorFlaeche(q: Quelle, h: Herkunft?, datei: File, startText: String, beenden: (File?) -> Unit, melden: (String) -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val b = remember(datei) { Beantworter(c, datei, h) }
    var modus by remember { mutableStateOf(Modus.CODE) }
    var undo by remember { mutableIntStateOf(0) }
    var redo by remember { mutableIntStateOf(0) }
    var hinweise by remember { mutableIntStateOf(0) }
    var stand by remember { mutableStateOf<Speicherstand>(Speicherstand.Aktuell) }
    var umbruch by remember { mutableStateOf(Ansichten.editorUmbruch()) }
    var vorschauDunkel by remember { mutableStateOf(Ansichten.dunkel(Art.HTML)) }
    var mehrOffen by remember { mutableStateOf(false) }
    var einfuegenOffen by remember { mutableStateOf(false) }
    var linkDialog by remember { mutableStateOf<String?>(null) }   // markierter Text
    var bildDialog by remember { mutableStateOf(false) }
    var schliessenNachSpeichern by remember { mutableStateOf(false) }
    val sperre = remember { Mutex() }
    // Arbeitsdatei: immer der zuletzt gespeicherte Stand – den zeigt der Betrachter danach an
    val arbeit = remember(datei) { File(File(c.cacheDir, "editor-stand"), datei.name).apply { parentFile?.mkdirs(); writeText(startText) } }

    lateinit var web: android.webkit.WebView
    fun js(s: String) = web.evaluateJavascript(s, null)

    suspend fun hochladen(text: String) = sperre.withLock {
        stand = Speicherstand.Laeuft
        val hk = h
        try {
            if (hk == null) throw Exception("keine Bibliothek – nur Entwurf")
            val bytes = text.toByteArray()
            withContext(Dispatchers.IO) {
                entwurfDatei(c, hk).apply { parentFile?.mkdirs() }.writeBytes(bytes)
                arbeit.writeBytes(bytes)
            }
            Api.hochladen(hk.repo, hk.ordner, hk.pfad.substringAfterLast('/'), bytes.size.toLong(), { bytes.inputStream() }, ersetzen = true) { _, _ -> }
            withContext(Dispatchers.IO) {
                Offline.lokal(hk.repo, hk.pfad)?.writeBytes(bytes)   // Offline-Kopie gleich mitziehen
                entwurfDatei(c, hk).delete()
            }
            stand = Speicherstand.Fertig(System.currentTimeMillis())
            if (schliessenNachSpeichern) beenden(arbeit)
        } catch (e: Exception) {
            stand = Speicherstand.Fehler(if (e is java.io.IOException) "offline – Entwurf auf dem Handy" else (e.message ?: "Fehler"))
            js("CloudEditor.nichtGespeichert()")
            if (schliessenNachSpeichern) { schliessenNachSpeichern = false; melden("Nicht gespeichert – der Entwurf bleibt auf dem Handy") ; beenden(arbeit) }
        }
    }

    web = remember(datei) {
        neueWebView(c, b, { false }, {}, pdf = true).also { w ->
            w.setBackgroundColor(android.graphics.Color.parseColor("#282c34"))
            // Fehler aus dem Editor-Skript im Android-Log (adb logcat -s CloudEditor)
            w.webChromeClient = object : android.webkit.WebChromeClient() {
                override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                    if (m.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR)
                        android.util.Log.e("CloudEditor", "${m.message()} (${m.sourceId()}:${m.lineNumber()})")
                    return false
                }
            }
            w.addJavascriptInterface(object {
                @JavascriptInterface fun laden(): String = startText
                @JavascriptInterface fun speichern(text: String) { scope.launch { hochladen(text) } }
                @JavascriptInterface fun vorschauInhalt(text: String) { b.ersatz = text }
                // Editor startet nicht: Text steht auf der Fläche, zusätzlich ins Fehlerprotokoll
                @JavascriptInterface fun panne(text: String) { android.util.Log.e("CloudEditor", text) }
                @JavascriptInterface fun zustand(u: Int, r: Int, ungespeichert: Boolean, fehler: Int) {
                    scope.launch {
                        undo = u; redo = r; hinweise = fehler
                        if (ungespeichert && stand !is Speicherstand.Laeuft && stand !is Speicherstand.Fehler) stand = Speicherstand.Geaendert
                    }
                }
            }, "Android")
            val seite = b.adresse.removePrefix(WEB_BASIS)
            w.loadUrl("$WEB_BASIS/editor/editor.html?seite=${Uri.encode(seite)}&umbruch=${if (umbruch) 1 else 0}&dunkel=${if (vorschauDunkel) 1 else 0}")
        }
    }
    DisposableEffect(web) { onDispose { web.destroy() } }

    // Nach einem Fehlschlag alle 30 s erneut versuchen
    LaunchedEffect(stand) {
        if (stand is Speicherstand.Fehler && h != null) { delay(30_000); js("CloudEditor.jetztSpeichern()") }
    }

    fun verlassen() {
        web.evaluateJavascript("CloudEditor.ungespeichert() ? (CloudEditor.jetztSpeichern(), 1) : 0") { r ->
            if (r == "1" || stand is Speicherstand.Laeuft) { schliessenNachSpeichern = true; stand = Speicherstand.Laeuft }
            else if (stand is Speicherstand.Fehler) { melden("Nicht gespeichert – der Entwurf bleibt auf dem Handy"); beenden(arbeit) }
            else beenden(arbeit)
        }
    }
    BackHandler { verlassen() }

    fun modusSetzen(m: Modus) { modus = m; js("CloudEditor.modus('${m.js}')") }

    val bildWaehler = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? -> uri?.let { u -> bildDialog = false; scope.launch { bildHochladen(c, u, h, melden) { pfad -> js("CloudEditor.bild(${jsText(relativ(h!!.ordner, pfad))}, '')") } } } }

    Column(Modifier.fillMaxSize().imePadding()) {
        // ── Kopf: zurück · Name + Speicherstand · ↶ ↷ 🔍 ⋮ ──
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            RundKnopf(Symbole.Zurueck, "Zurück", Modifier.padding(horizontal = 4.dp)) { verlassen() }
            Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable { js("CloudEditor.jetztSpeichern()") }.padding(horizontal = 4.dp, vertical = 2.dp)) {
                Text(q.name + if (stand is Speicherstand.Geaendert) " ●" else "", style = Schrift.zeile.copy(fontSize = 17.sp), color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    val (symbol, text, farbe) = when (val s = stand) {
                        Speicherstand.Aktuell -> Triple(Symbole.Gespeichert, "Automatisch speichern an", Farbe.leise)
                        Speicherstand.Geaendert -> Triple(Symbole.Hochladen, "Änderungen – speichert gleich", Farbe.leise)
                        Speicherstand.Laeuft -> Triple(Symbole.Hochladen, "Speichert …", Farbe.akzent)
                        is Speicherstand.Fertig -> Triple(Symbole.Gespeichert, "Gespeichert ${SimpleDateFormat("HH:mm", Locale.GERMANY).format(Date(s.zeit))}", Farbe.gruen)
                        is Speicherstand.Fehler -> Triple(Symbole.Offline, "Nicht gespeichert: ${s.text}", Farbe.orange)
                    }
                    Icon(symbol, null, tint = farbe, modifier = Modifier.size(14.dp))
                    Text(text, style = Schrift.mini.copy(fontWeight = FontWeight.Medium), color = farbe, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            SymbolKnopf(Symbole.Rueckgaengig, "Rückgängig", aktiv = modus == Modus.VISUELL || undo > 0) { js("CloudEditor.rueckgaengig()") }
            SymbolKnopf(Symbole.Wiederholen, "Wiederholen", aktiv = modus == Modus.VISUELL || redo > 0) { js("CloudEditor.wiederholen()") }
            if (modus == Modus.CODE) SymbolKnopf(Symbole.Suchen, "Suchen & Ersetzen") { js("CloudEditor.suchen()") }
            Box {
                SymbolKnopf(Symbole.Mehr, "Mehr") { mehrOffen = true }
                DropdownMenu(mehrOffen, { mehrOffen = false }) {
                    MenuePunkt(Symbole.Gespeichert, "Jetzt speichern") { mehrOffen = false; js("CloudEditor.jetztSpeichern()") }
                    if (modus == Modus.CODE) {
                        MenuePunkt(Symbole.Aufraeumen, "Code aufräumen (einrücken)") { mehrOffen = false; js("CloudEditor.aufraeumen()") }
                        MenuePunkt(Symbole.Liste, if (hinweise > 0) "Hinweise anzeigen ($hinweise)" else "Hinweise anzeigen") { mehrOffen = false; js("CloudEditor.hinweise(true)") }
                        MenuePunkt(Symbole.NummernListe, "Gehe zu Zeile …") { mehrOffen = false; js("CloudEditor.zeile()") }
                        MenuePunkt(Symbole.Tab, if (umbruch) "Zeilenumbruch: an" else "Zeilenumbruch: aus") {
                            mehrOffen = false; umbruch = !umbruch; Ansichten.editorUmbruchSetzen(umbruch); js("CloudEditor.umbruch($umbruch)")
                        }
                    }
                    if (modus == Modus.VORSCHAU) MenuePunkt(if (vorschauDunkel) Symbole.Hell else Symbole.Dunkel, if (vorschauDunkel) "Vorschau hell" else "Vorschau dunkel") {
                        mehrOffen = false; vorschauDunkel = !vorschauDunkel; Ansichten.dunkelSetzen(Art.HTML, vorschauDunkel); js("CloudEditor.vorschauDunkel($vorschauDunkel)")
                    }
                }
            }
        }

        // ── Reiter ──
        Segmente(Modus.entries.map { m ->
            Segment(m.titel, when (m) { Modus.CODE -> Symbole.Code; Modus.VISUELL -> Symbole.Bearbeiten; Modus.VORSCHAU -> Symbole.Vorschau })
        }, Modus.entries.indexOf(modus), Modifier.padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 6.dp), breit = true) { modusSetzen(Modus.entries[it]) }

        // ── Formatleiste (Code und Visuell) ──
        if (modus != Modus.VORSCHAU) Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            SymbolKnopf(Symbole.Fett, "Fett") { js("CloudEditor.format('fett')") }
            SymbolKnopf(Symbole.Kursiv, "Kursiv") { js("CloudEditor.format('kursiv')") }
            SymbolKnopf(Symbole.Unterstrichen, "Unterstrichen") { js("CloudEditor.format('unter')") }
            Trenner()
            SymbolKnopf(Symbole.Link, "Link einfügen") {
                web.evaluateJavascript("CloudEditor.markierterText()") { r -> linkDialog = runCatching { JSONArray("[$r]").getString(0) }.getOrDefault("") }
            }
            SymbolKnopf(Symbole.Bild, "Bild einfügen", aktiv = h != null) { bildDialog = true }
            SymbolKnopf(Symbole.Liste, "Aufzählung") { js("CloudEditor.baustein('ul')") }
            SymbolKnopf(Symbole.NummernListe, "Nummerierte Liste") { js("CloudEditor.baustein('ol')") }
            Trenner()
            Box {
                Chip("Einfügen", symbol = Symbole.Plus) { einfuegenOffen = true }
                DropdownMenu(einfuegenOffen, { einfuegenOffen = false }) {
                    val punkte = buildList {
                        add(Triple(Symbole.Ueberschrift, "Überschrift 1", "h1")); add(Triple(Symbole.Ueberschrift, "Überschrift 2", "h2"))
                        add(Triple(Symbole.Ueberschrift, "Überschrift 3", "h3")); add(Triple(Symbole.Liste, "Absatz", "p"))
                        add(Triple(Symbole.Liste, "Tabelle", "tabelle")); add(Triple(Symbole.Mehr, "Trennlinie", "hr"))
                        add(Triple(Symbole.Tab, "Zeilenumbruch", "umbruch"))
                        if (modus == Modus.CODE) { add(Triple(Symbole.Code, "HTML-Grundgerüst", "geruest")); add(Triple(Symbole.Code, "Kommentar", "kommentar")) }
                    }
                    punkte.forEach { (sym, titel, id) -> MenuePunkt(sym, titel) { einfuegenOffen = false; js("CloudEditor.baustein('$id')") } }
                }
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) { AndroidView({ web }, Modifier.fillMaxSize()) }

        // ── Zeichenleiste: was auf Handy-Tastaturen versteckt ist ──
        if (modus == Modus.CODE) Row(
            Modifier.fillMaxWidth().background(Farbe.flaeche).horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Taste(symbol = Symbole.Tab, label = "Einrücken") { js("CloudEditor.zeichen('TAB')") }
            listOf("<", ">", "/", "\"", "=", "'", "{", "}", ";", ":", "#", "!", "-", "&", "(", ")").forEach { z ->
                Taste(text = z) { js("CloudEditor.zeichen(${jsText(z)})") }
            }
            Taste(symbol = Symbole.Links, label = "Cursor links") { js("CloudEditor.zeichen('LINKS')") }
            Taste(symbol = Symbole.Rechts, label = "Cursor rechts") { js("CloudEditor.zeichen('RECHTS')") }
        }
    }

    linkDialog?.let { markiert ->
        LinkDialog(markiert, { linkDialog = null }) { adresse, text -> linkDialog = null; js("CloudEditor.link(${jsText(adresse)}, ${jsText(text)})") }
    }
    if (bildDialog && h != null) BildDialog(h, { bildDialog = false }, hochladen = { bildWaehler.launch("image/*") }) { pfad, name ->
        bildDialog = false
        js("CloudEditor.bild(${jsText(relativ(h.ordner, pfad))}, ${jsText(name.substringBeforeLast('.'))})")
    }
}

private suspend fun bildHochladen(c: android.content.Context, uri: Uri, h: Herkunft?, melden: (String) -> Unit, fertig: (String) -> Unit) {
    if (h == null) return
    var name = "bild.jpg"; var groesse = -1L
    c.contentResolver.query(uri, null, null, null, null)?.use { cur ->
        if (cur.moveToFirst()) {
            cur.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = cur.getString(it) ?: name }
            cur.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !cur.isNull(it) }?.let { groesse = cur.getLong(it) }
        }
    }
    try {
        melden("Lade „$name“ hoch …")
        Api.hochladen(h.repo, h.ordner, name, groesse, { c.contentResolver.openInputStream(uri)!! }) { _, _ -> }
        // Seafile benennt bei Namensgleichheit um – den tatsächlichen Namen aus dem Ordner holen
        val echt = Api.ordner(h.repo, h.ordner).filter { !it.ordner && it.name.substringBeforeLast('.').startsWith(name.substringBeforeLast('.')) }
            .maxByOrNull { it.geaendert }?.name ?: name
        fertig(h.ordner.trimEnd('/') + "/" + echt)
        melden("„$echt“ eingefügt")
    } catch (e: Exception) { melden("Bild nicht hochgeladen: ${e.message}") }
}

// ── Kleine Bausteine der Editor-Oberfläche ──

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SymbolKnopf(symbol: ImageVector, beschreibung: String, aktiv: Boolean = true, onClick: () -> Unit) {
    val c = LocalContext.current
    Box(Modifier.size(42.dp).clip(androidx.compose.foundation.shape.CircleShape)
        .combinedClickable(enabled = aktiv, onClick = onClick, onLongClick = { Toast.makeText(c, beschreibung, Toast.LENGTH_SHORT).show() }),
        contentAlignment = Alignment.Center) {
        Icon(symbol, beschreibung, tint = if (aktiv) Farbe.text else Farbe.leise.copy(alpha = 0.35f), modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun Trenner() { Box(Modifier.padding(horizontal = 4.dp).width(1.dp).heightIn(min = 24.dp).background(Farbe.rand)) }

@Composable
private fun MenuePunkt(symbol: ImageVector, titel: String, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(titel, fontSize = 14.sp) }, onClick = onClick,
        leadingIcon = { Icon(symbol, null, modifier = Modifier.size(20.dp)) },
        colors = MenuDefaults.itemColors(textColor = Farbe.text, leadingIconColor = Farbe.leise))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Taste(text: String? = null, symbol: ImageVector? = null, label: String? = null, onClick: () -> Unit) {
    val c = LocalContext.current
    Box(Modifier.heightIn(min = 42.dp).width(if (symbol != null) 48.dp else 38.dp).clip(RoundedCornerShape(12.dp)).background(Farbe.flaeche2)
        .combinedClickable(onClick = onClick, onLongClick = { label?.let { Toast.makeText(c, it, Toast.LENGTH_SHORT).show() } }),
        contentAlignment = Alignment.Center) {
        if (symbol != null) Icon(symbol, label, tint = Farbe.text, modifier = Modifier.size(20.dp))
        else Text(text ?: "", style = Schrift.zeile.copy(fontSize = 17.sp), color = Farbe.text)
    }
}

@Composable
private fun LinkDialog(markiert: String, schliessen: () -> Unit, einfuegen: (String, String) -> Unit) {
    var adresse by remember { mutableStateOf("https://") }
    var text by remember { mutableStateOf(markiert) }
    Fenster(schliessen, "Link einfügen", Symbole.Link) {
        Feld(adresse, { adresse = it }, "Adresse (https://… oder seite.html)", tastatur = androidx.compose.ui.text.input.KeyboardType.Uri, symbol = Symbole.Link, autofokus = true)
        if (markiert.isEmpty()) Feld(text, { text = it }, "Angezeigter Text")
        else Text("Für: „${markiert.take(60)}“", style = Schrift.klein, color = Farbe.leise)
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT, onClick = schliessen)
            Knopf("Einfügen", art = KnopfArt.HAUPT, aktiv = adresse.isNotBlank() && adresse != "https://") { einfuegen(adresse.trim(), text) }
        }
    }
}

// Bild aus der Cloud wählen: beginnt im Ordner der HTML-Datei, Unterordner und „hoch“ möglich
@Composable
private fun BildDialog(h: Herkunft, schliessen: () -> Unit, hochladen: () -> Unit, gewaehlt: (String, String) -> Unit) {
    var ordner by remember { mutableStateOf(h.ordner) }
    var inhalt by remember(ordner) { mutableStateOf<List<Eintrag>?>(null) }
    var problem by remember(ordner) { mutableStateOf<String?>(null) }
    LaunchedEffect(ordner) {
        runCatching { Api.ordner(h.repo, ordner) }.onSuccess { l -> inhalt = l.filter { it.ordner || it.art == Art.BILD } }.onFailure { problem = it.message }
    }
    Dialog(onDismissRequest = schliessen, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().heightIn(max = 600.dp).clip(RoundedCornerShape(28.dp)).background(Farbe.flaeche).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Symbole.Bild, null, tint = Farbe.akzent); Text("Bild einfügen", style = Schrift.titel, color = Farbe.text, modifier = Modifier.weight(1f))
            }
            Text(ortText("Bibliothek", ordner), style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Knopf("Vom Handy hochladen und einfügen", Modifier.fillMaxWidth(), symbol = Symbole.Hochladen, onClick = hochladen)
            Box(Modifier.weight(1f, fill = false).heightIn(min = 120.dp)) {
                val l = inhalt
                when {
                    problem != null -> Hinweis("Nicht geladen: $problem", Farbe.rot)
                    l == null -> Warten("Lade …")
                    else -> {
                        val bib = Bibliothek(h.repo, "", false, 0, 0, false, false)
                        val elemente = buildList {
                            if (ordner != "/") add(Element("..", true, 0, 0, null, false, onClick = {
                                ordner = ordner.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" }
                            }, onLang = null))
                            l.forEach { e ->
                                val pfad = ordner.trimEnd('/') + "/" + e.name
                                add(Element(e.name, e.ordner, e.groesse, e.geaendert, Vorschau.fuer(bib, pfad, e), false,
                                    onClick = { if (e.ordner) ordner = pfad else gewaehlt(pfad, e.name) }, onLang = null))
                            }
                        }
                        if (elemente.isEmpty()) Hinweis("Keine Bilder in diesem Ordner")
                        else OrdnerInhalt(elemente, Ansicht(Darstellung.MINIATUR, Sortierung.NAME)) {}
                    }
                }
            }
            Knopf("Abbrechen", Modifier.fillMaxWidth(), KnopfArt.TEXT, onClick = schliessen)
        }
    }
}
