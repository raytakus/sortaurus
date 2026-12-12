package de.herdenzentrale.cloud

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

// ── Webseiten und PDF.js in der App ──
// Alles läuft über die erfundene Adresse https://cloud.app/ – die App beantwortet jede Anfrage selbst:
//   /pdfjs/…   PDF.js aus den App-Assets
//   /datei/…   die gerade geöffnete Datei
//   /bib/…     weitere Dateien derselben Bibliothek (Bilder/CSS einer Webseite): offline oder vom Server
private const val HOST = "cloud.app"
const val WEB_BASIS = "https://$HOST"
private const val BASIS = WEB_BASIS

private fun mime(name: String): String = when (val e = Art.endung(name)) {
    "mjs", "js" -> "text/javascript"
    "wasm" -> "application/wasm"
    "ftl" -> "text/plain"
    "svg" -> "image/svg+xml"
    "json" -> "application/json"
    "css" -> "text/css"
    "html", "htm" -> "text/html"
    else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(e) ?: "application/octet-stream"
}

private fun antwort(name: String, daten: java.io.InputStream): WebResourceResponse {
    val m = mime(name)
    return WebResourceResponse(m, if (m.startsWith("text/") || m.endsWith("json") || m.endsWith("xml")) "utf-8" else null, daten)
}

private fun nichtDa() = WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))

private fun pfadAdresse(pfad: String) = pfad.split('/').joinToString("/") { Uri.encode(it) }

// Wo eine Datei herkommt: Bibliothek + Pfad (für Nachbardateien und zum Zurückspeichern)
data class Herkunft(val repo: String, val pfad: String) {
    val ordner get() = pfad.substringBeforeLast('/').ifEmpty { "/" }
    companion object {
        fun von(q: Quelle): Herkunft? = when (q) {
            is Quelle.Fern -> Herkunft(q.bib.id, q.pfad)
            is Quelle.Lokal -> Offline.herkunft(q.datei)?.let { Herkunft(it.first, it.second) }
        }
    }
}

class Beantworter(private val c: Context, private val datei: File, private val herkunft: Herkunft?) {
    // Im Editor: statt der Datei auf der Platte den gerade getippten Text ausliefern (Visuell/Vorschau)
    @Volatile var ersatz: String? = null

    private fun selbst(): WebResourceResponse =
        ersatz?.let { antwort(datei.name, ByteArrayInputStream(it.toByteArray())) } ?: antwort(datei.name, datei.inputStream())

    // Adresse, unter der die Datei selbst geladen wird
    val adresse: String = if (herkunft != null) "$BASIS/bib${pfadAdresse(herkunft.pfad)}" else "$BASIS/datei/${Uri.encode(datei.name)}"

    fun beantworten(r: WebResourceRequest): WebResourceResponse? {
        val u = r.url
        if (u.host != HOST) return null           // fremde Seiten lädt die WebView selbst
        val pfad = u.path ?: return nichtDa()
        return runCatching {
            when {
                pfad.startsWith("/pdfjs/") || pfad.startsWith("/editor/") -> antwort(pfad, c.assets.open(pfad.removePrefix("/")))
                pfad.startsWith("/datei/") -> selbst()
                pfad.startsWith("/bib/") && herkunft != null -> {
                    val p = pfad.removePrefix("/bib")
                    if (p == herkunft.pfad) selbst()
                    else Offline.lokal(herkunft.repo, p)?.let { antwort(it.name, it.inputStream()) } ?: vomServer(herkunft.repo, p)
                }
                else -> nichtDa()
            }
        }.getOrElse { android.util.Log.e("CloudWeb", "Anfrage $pfad fehlgeschlagen", it); nichtDa() }
    }

    // Läuft im Hintergrund-Thread der WebView – darum darf hier blockiert werden
    private fun vomServer(repo: String, p: String): WebResourceResponse {
        if (!Konto.verbunden) return nichtDa()
        val link = runBlocking { Api.downloadLink(repo, p) }
        val v = URL(link).openConnection() as HttpURLConnection
        v.connectTimeout = 15_000; v.readTimeout = 60_000
        return if (v.responseCode in 200..299) antwort(p, v.inputStream) else nichtDa()
    }
}

// Dunkelmodus für Webseiten: assets/dunkel.js (Quelle editor-quelle/dunkel.js) färbt nur Weiß/Grau/Schwarz um,
// Bilder und bunte Farben bleiben. Das Skript ist klein und wird einmal gelesen.
@Volatile private var dunkelSkript: String? = null
internal fun dunkelJs(c: Context, an: Boolean): String {
    val s = dunkelSkript ?: c.assets.open("dunkel.js").bufferedReader().use { it.readText() }.also { dunkelSkript = it }
    return "$s;__cloudDunkel(document,$an)"
}

@SuppressLint("SetJavaScriptEnabled")
internal fun neueWebView(c: Context, b: Beantworter, dunkel: () -> Boolean, verlauf: (Boolean) -> Unit, pdf: Boolean): WebView =
    WebView(c).apply {
        // Compose gibt der WebView sonst WRAP_CONTENT – dann ist die Seitenhöhe für „height: 100 %“ 0 Pixel
        // (PDF.js blieb leer, der Editor brauchte deshalb position: fixed)
        layoutParams = android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.builtInZoomControls = !pdf
        settings.displayZoomControls = false
        settings.useWideViewPort = !pdf
        settings.loadWithOverviewMode = !pdf
        setBackgroundColor(if (dunkel()) Farbe.webDunkel.toArgb() else Color.White.toArgb())
        // Websites erst zeigen, wenn das erste Bild der Seite fertig (und ggf. abgedunkelt) ist – sonst blitzt es weiß
        if (!pdf) alpha = 0f
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) = b.beantworten(request)
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.host == HOST) return false
                // Links nach draußen öffnet der normale Browser
                runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, request.url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                return true
            }
            override fun onPageCommitVisible(view: WebView, url: String?) {
                if (!pdf) view.evaluateJavascript(dunkelJs(c, dunkel())) { view.alpha = 1f }
            }
            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) { android.util.Log.i("CloudWeb", "Seite startet: $url") }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                android.util.Log.e("CloudWeb", "Ladefehler ${request.url}: ${error.errorCode} ${error.description}")
            }
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                android.util.Log.e("CloudWeb", "Anzeigeprozess beendet (Absturz: ${detail.didCrash()})"); return true
            }
            override fun onPageFinished(view: WebView, url: String?) {
                android.util.Log.i("CloudWeb", "Seite fertig: $url (${view.width}x${view.height})"); if (!pdf) view.evaluateJavascript(dunkelJs(c, dunkel())) { view.alpha = 1f } }
            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) { verlauf(view.canGoBack()) }
        }
    }

// ── HTML als Website ──
@Composable
// sichtbar = false: bleibt geladen im Hintergrund (Wechsel zu „Code“ und zurück ohne Neuladen)
fun WebAnsicht(q: Quelle, datei: File, dunkel: Boolean, sichtbar: Boolean = true) {
    val c = LocalContext.current
    val b = remember(datei) { Beantworter(c, datei, Herkunft.von(q)) }
    var zurueckMoeglich by remember { mutableStateOf(false) }
    val dunkelJetzt by rememberUpdatedState(dunkel)
    val web = remember(datei) { neueWebView(c, b, { dunkelJetzt }, { zurueckMoeglich = it }, pdf = false).also { it.loadUrl(b.adresse) } }
    DisposableEffect(web) { onDispose { web.destroy() } }
    LaunchedEffect(dunkel) {
        web.setBackgroundColor(if (dunkel) Farbe.webDunkel.toArgb() else Color.White.toArgb())
        web.evaluateJavascript(dunkelJs(c, dunkel), null)
    }
    BackHandler(zurueckMoeglich && sichtbar) { web.goBack() }
    AndroidView({ web }, Modifier.fillMaxSize(), update = { it.visibility = if (sichtbar) android.view.View.VISIBLE else android.view.View.INVISIBLE })
}

// ── HTML als Code: Zeilennummern, Tags/Attribute/Texte farbig ──
// Farben je nach Hell/Dunkel, damit Tags und Werte auf beiden Gründen gut lesbar sind
private fun faerben(text: String, dunkel: Boolean): AnnotatedString = buildAnnotatedString {
    val C_TAG = SpanStyle(color = if (dunkel) Color(0xFF8AB4FF) else Color(0xFF3A4FD0))
    val C_ATTR = SpanStyle(color = if (dunkel) Color(0xFFF5A623) else Color(0xFFA35200))
    val C_TEXT = SpanStyle(color = if (dunkel) Color(0xFF7FD48B) else Color(0xFF1E7A34))
    val C_KOMMENTAR = SpanStyle(color = if (dunkel) Color(0xFF7A7A8C) else Color(0xFF8A8A9A))
    append(text)
    Regex("""(</?)([A-Za-z][\w:-]*)""").findAll(text).forEach { addStyle(C_TAG, it.groups[2]!!.range.first, it.groups[2]!!.range.last + 1) }
    // Attribute und Werte nur innerhalb von Tags
    Regex("""<[A-Za-z][^<>]*>""").findAll(text).forEach { tag ->
        val o = tag.range.first
        Regex("""\s([A-Za-z_:@][\w:.-]*)(?=\s*=)""").findAll(tag.value).forEach { addStyle(C_ATTR, o + it.groups[1]!!.range.first, o + it.groups[1]!!.range.last + 1) }
        Regex(""""[^"]*"|'[^']*'""").findAll(tag.value).forEach { addStyle(C_TEXT, o + it.range.first, o + it.range.last + 1) }
    }
    Regex("""<!--[\s\S]*?-->""").findAll(text).forEach { addStyle(C_KOMMENTAR, it.range.first, it.range.last + 1) }
}

private const val CODE_GRENZE = 512 * 1024

@Composable
fun CodeAnsicht(datei: File) {
    val dunkel = Thema.dunkel
    val zeilen by produceState<List<AnnotatedString>?>(null, datei, dunkel) {
        value = withContext(Dispatchers.Default) {
            val roh = datei.inputStream().use { ein ->
                val puffer = ByteArray(minOf(datei.length(), CODE_GRENZE.toLong()).toInt())
                var n = 0
                while (n < puffer.size) { val r = ein.read(puffer, n, puffer.size - n); if (r < 0) break; n += r }
                String(puffer, 0, n, Charsets.UTF_8)
            }
            val gefaerbt = faerben(roh.replace("\r\n", "\n"), dunkel)
            val liste = mutableListOf<AnnotatedString>()
            var start = 0
            while (true) {
                val i = gefaerbt.text.indexOf('\n', start)
                if (i < 0) { liste += gefaerbt.subSequence(start, gefaerbt.length); break }
                liste += gefaerbt.subSequence(start, i); start = i + 1
            }
            if (datei.length() > CODE_GRENZE) liste += AnnotatedString("… (gekürzt, ${groesseText(datei.length())})")
            liste
        }
    }
    val z = zeilen ?: return Warten("Lese …")
    val breite = (z.size.toString().length * 9 + 8).dp
    SelectionContainer {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 6.dp), contentPadding = innen) {
            itemsIndexed(z) { i, zeile ->
                Row {
                    Text("${i + 1}", color = Farbe.leise.copy(alpha = 0.7f), fontSize = 12.sp, fontFamily = FontFamily.Monospace,
                        textAlign = TextAlign.End, modifier = Modifier.width(breite).padding(end = 8.dp))
                    Text(zeile, color = Farbe.text, fontSize = 12.sp, fontFamily = FontFamily.Monospace, lineHeight = 17.sp, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

// ── PDF ausfüllen mit PDF.js ──
private class Werkzeug(val id: String, val titel: String, val symbol: () -> androidx.compose.ui.graphics.vector.ImageVector)
private val WERKZEUGE = listOf(
    Werkzeug("AUSFUELLEN", "Felder") { Symbole.Antippen }, Werkzeug("TEXT", "Text") { Symbole.Textfeld },
    Werkzeug("HAKEN", "Haken") { Symbole.Haken }, Werkzeug("KREUZ", "Kreuz") { Symbole.Schliessen },
    Werkzeug("ZEICHNEN", "Zeichnen") { Symbole.Zeichnen }, Werkzeug("UNTERSCHRIFT", "Unterschrift") { Symbole.Unterschrift },
)

@SuppressLint("JavascriptInterface")
@Composable
// lesen = nur anzeigen (PDF-Betrachter): keine Werkzeuge, Formularfelder fest, Zurück schließt sofort
fun PdfBearbeiten(q: Quelle, datei: File, dunkel: Boolean, verlassenWunsch: Int, beenden: () -> Unit, melden: (String) -> Unit, lesen: Boolean = false) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val herkunft = remember(q) { Herkunft.von(q) }
    val b = remember(datei) { Beantworter(c, datei, null) }
    var werkzeug by remember { mutableStateOf("AUSFUELLEN") }
    var speichert by remember { mutableStateOf<String?>(null) }
    var nachfragen by remember { mutableStateOf(false) }
    var nachSpeichernBeenden by remember { mutableStateOf(false) }

    val web = remember(datei) {
        neueWebView(c, b, { dunkel }, {}, pdf = true).also { w ->
            w.addJavascriptInterface(object {
                @JavascriptInterface fun gespeichert(b64: String) {
                    scope.launch {
                        val name = datei.name.substringBeforeLast('.') + " (ausgefüllt).pdf"
                        try {
                            if (herkunft == null) throw Exception("Unbekannter Ablageort")
                            val bytes = withContext(Dispatchers.Default) { Base64.decode(b64, Base64.DEFAULT) }
                            speichert = "Lade hoch …"
                            Api.hochladen(herkunft.repo, herkunft.ordner, name, bytes.size.toLong(), { ByteArrayInputStream(bytes) }) { s, g ->
                                speichert = "Lade hoch … ${if (g > 0) s * 100 / g else 0} %"
                            }
                            melden("Gespeichert als „$name“")
                            if (nachSpeichernBeenden) beenden()
                        } catch (e: Exception) {
                            melden("Nicht gespeichert: ${e.message}")
                        } finally { speichert = null; nachSpeichernBeenden = false }
                    }
                }
                @JavascriptInterface fun fehler(text: String) { scope.launch { speichert = null; melden("PDF-Fehler: $text") } }
            }, "Android")
            w.loadUrl("$BASIS/pdfjs/web/viewer.html?file=${Uri.encode("/datei/" + datei.name)}&dunkel=${if (dunkel) 1 else 0}&lesen=${if (lesen) 1 else 0}")
        }
    }
    DisposableEffect(web) { onDispose { web.destroy() } }
    LaunchedEffect(dunkel) { web.evaluateJavascript("window.CloudApp && CloudApp.dunkel($dunkel)", null) }

    fun speichern() { speichert = "Speichere …"; web.evaluateJavascript("CloudApp.speichern()", null) }

    // Verlassen: bei ungespeicherten Änderungen erst fragen
    fun verlassen() {
        web.evaluateJavascript("window.CloudApp ? CloudApp.geaendert() : false") { if (it == "true") nachfragen = true else beenden() }
    }
    LaunchedEffect(verlassenWunsch) { if (verlassenWunsch > 0) verlassen() }
    BackHandler(!lesen) { verlassen() }

    if (lesen) { AndroidView({ web }, Modifier.fillMaxSize()); return }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            WERKZEUGE.forEach { w ->
                Auswahl(w.titel, werkzeug == w.id, symbol = w.symbol()) { werkzeug = w.id; web.evaluateJavascript("CloudApp.modus('${w.id}')", null) }
            }
            RundKnopf(Symbole.Rueckgaengig, "Rückgängig", hintergrund = Farbe.flaeche2) { web.evaluateJavascript("CloudApp.rueckgaengig()", null) }
            RundKnopf(Symbole.Loeschen, "Markiertes löschen", hintergrund = Farbe.flaeche2) { web.evaluateJavascript("CloudApp.loeschen()", null) }
            Knopf(speichert ?: "Speichern", art = KnopfArt.HAUPT, aktiv = speichert == null && herkunft != null, symbol = Symbole.Speichern) { speichern() }
        }
        if (herkunft == null) Hinweis("Diese Datei gehört zu keiner Bibliothek – Speichern nicht möglich.", Farbe.orange)
        Box(Modifier.fillMaxSize()) { AndroidView({ web }, Modifier.fillMaxSize()) }
    }

    if (nachfragen) Fenster({ nachfragen = false }, "Änderungen speichern?", Symbole.Speichern,
        "Gespeichert wird als Kopie „… (ausgefüllt).pdf“ im selben Ordner.") {
        Knopf("Speichern", Modifier.fillMaxWidth(), KnopfArt.HAUPT, aktiv = herkunft != null, symbol = Symbole.Speichern) {
            nachfragen = false; nachSpeichernBeenden = true; speichern()
        }
        Knopf("Verwerfen", Modifier.fillMaxWidth(), KnopfArt.GEFAHR) { nachfragen = false; beenden() }
        Knopf("Weiter bearbeiten", Modifier.fillMaxWidth(), KnopfArt.TEXT) { nachfragen = false }
    }
}
