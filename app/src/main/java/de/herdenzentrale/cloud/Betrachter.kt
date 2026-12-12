package de.herdenzentrale.cloud

import androidx.compose.ui.draw.clipToBounds
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// ── Was angezeigt wird: eine Datei auf dem Server oder eine schon offline liegende ──
sealed class Quelle {
    abstract val name: String
    data class Fern(val bib: Bibliothek, val pfad: String, val eintrag: Eintrag) : Quelle() { override val name get() = eintrag.name }
    data class Lokal(val datei: File) : Quelle() { override val name get() = datei.name }

    val art get() = Art.von(name)
    // Liegt die Datei schon offline, wird die lokale Kopie genommen – geht auch ohne Netz
    val lokaleDatei: File? get() = when (this) { is Lokal -> datei; is Fern -> Offline.lokal(bib.id, pfad) }
}

// Für PDF, Text und „andere App“: die Datei muss ganz auf dem Handy liegen
suspend fun alsDatei(c: Context, q: Quelle, fortschritt: (String) -> Unit): File {
    q.lokaleDatei?.let { return it }
    val f = q as Quelle.Fern
    val ziel = File(File(File(c.cacheDir, "ansicht"), f.eintrag.dateiId.ifBlank { "x" }), f.eintrag.name)
    if (ziel.isFile && ziel.length() == f.eintrag.groesse) return ziel
    Api.herunterladen(f.bib.id, f.pfad, ziel) { s, g -> fortschritt(if (g > 0) "Lade … ${s * 100 / g} %" else "Lade … ${groesseText(s)}") }
    return ziel
}

// Für Bild, Musik und Video reicht ein Link: gestreamt statt erst ganz geladen
suspend fun alsAdresse(q: Quelle): String =
    q.lokaleDatei?.let { Uri.fromFile(it).toString() } ?: (q as Quelle.Fern).let { Api.downloadLink(it.bib.id, it.pfad) }

fun inAndererAppOeffnen(c: Context, datei: File): String? {
    val uri = FileProvider.getUriForFile(c, c.packageName + ".dateien", datei)
    val typ = MimeTypeMap.getSingleton().getMimeTypeFromExtension(Art.endung(datei.name)) ?: "application/octet-stream"
    return try {
        c.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uri, typ)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Öffnen mit"))
        null
    } catch (e: ActivityNotFoundException) { "Keine App für diese Datei gefunden" }
}

fun teilen(c: Context, text: String) {
    c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Link teilen"))
}

@Composable
fun BetrachterSeite(q: Quelle, unter: String, zurueck: () -> Unit, melden: (String) -> Unit, aktionen: () -> Unit) {
    // Notizen (.md, .txt): eigene Seite mit Leseansicht und Editor
    if (Notizen.istNotiz(q.name)) { NotizSeite(q, unter, zurueck, melden, aktionen); return }
    var dunkel by remember(q.art) { mutableStateOf(Ansichten.dunkel(q.art)) }
    var htmlCode by remember { mutableStateOf(Ansichten.htmlCode()) }
    var bearbeiten by remember(q) { mutableStateOf(false) }
    var bearbeitet by remember(q) { mutableStateOf<File?>(null) }   // Stand nach dem HTML-Editor
    if (q.art == Art.HTML && bearbeiten) {
        HtmlEditor(q, { neu -> if (neu != null) bearbeitet = neu; bearbeiten = false }, melden)
        return
    }
    var verlassenWunsch by remember(q) { mutableStateOf(0) }
    Column(Modifier.fillMaxSize().background(Farbe.grund)) {
        Kopfzeile(q.name, if (bearbeiten) "PDF ausfüllen" else unter, { if (bearbeiten) verlassenWunsch++ else zurueck() }, thema = false) {
            if (q.art == Art.PDF && !bearbeiten) RundKnopf(Symbole.Ausfuellen, "Ausfüllen") { bearbeiten = true }
            if (q.art == Art.HTML) RundKnopf(Symbole.Bearbeiten, "Bearbeiten") { bearbeiten = true }
            if (q.art == Art.PDF || (q.art == Art.HTML && !htmlCode))
                RundKnopf(if (dunkel) Symbole.Hell else Symbole.Dunkel, if (dunkel) "Hell anzeigen" else "Dunkel anzeigen") {
                    dunkel = !dunkel; Ansichten.dunkelSetzen(q.art, dunkel)
                }
            if (!bearbeiten) RundKnopf(Symbole.Mehr, "Aktionen", onClick = aktionen)
        }
        if (q.art == Art.HTML) Segmente(listOf(Segment("Website", Symbole.Vorschau), Segment("Code", Symbole.Code)), if (htmlCode) 1 else 0,
            Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp), breit = true) {
            htmlCode = it == 1; Ansichten.htmlCodeSetzen(htmlCode)
        }
        Box(Modifier.fillMaxSize()) {
            when (q.art) {
                Art.BILD -> BildAnsicht(q)
                Art.AUDIO, Art.VIDEO -> SpielerAnsicht(q)
                Art.PDF -> MitDatei(q) {
                    if (bearbeiten) PdfBearbeiten(q, it, dunkel, verlassenWunsch, { bearbeiten = false; verlassenWunsch = 0 }, melden)
                    else PdfBearbeiten(q, it, dunkel, 0, {}, melden, lesen = true)
                }
                Art.HTML -> {
                    // Website bleibt geladen, Code liegt darüber – so blitzt beim Umschalten nichts weiß auf
                    val zeigen: @Composable (File) -> Unit = { f ->
                        Box(Modifier.fillMaxSize()) {
                            WebAnsicht(q, f, dunkel, sichtbar = !htmlCode)
                            if (htmlCode) Box(Modifier.fillMaxSize().background(Farbe.grund)) { CodeAnsicht(f) }
                        }
                    }
                    bearbeitet?.let { f -> androidx.compose.runtime.key(f.lastModified()) { zeigen(f) } } ?: MitDatei(q) { zeigen(it) }
                }
                Art.TEXT -> MitDatei(q) { TextAnsicht(it) }
                else -> AndereAnsicht(q)
            }
        }
    }
}

// Lädt die Datei (falls nötig) und zeigt dabei den Fortschritt
@Composable
private fun MitDatei(q: Quelle, inhalt: @Composable (File) -> Unit) {
    val c = LocalContext.current
    var datei by remember(q) { mutableStateOf<File?>(null) }
    var stand by remember(q) { mutableStateOf("Lade …") }
    var fehler by remember(q) { mutableStateOf<String?>(null) }
    LaunchedEffect(q) {
        runCatching { alsDatei(c, q) { stand = it } }.onSuccess { datei = it }.onFailure { fehler = it.message ?: "Fehler" }
    }
    when {
        fehler != null -> FehlerAnzeige(fehler!!)
        datei == null -> Warten(stand)
        else -> inhalt(datei!!)
    }
}

@Composable
fun Warten(text: String) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Kreisel()
        Text(text, style = Schrift.klein, color = Farbe.leise, modifier = Modifier.padding(top = 16.dp))
    }
}

private const val TEXT_GRENZE = 512 * 1024

@Composable
private fun TextAnsicht(datei: File) {
    var text by remember(datei) { mutableStateOf<String?>(null) }
    var umbrechen by remember { mutableStateOf(true) }
    LaunchedEffect(datei) {
        text = withContext(Dispatchers.IO) {
            // readNBytes gibt es erst ab Android 13 – darum von Hand
            val bytes = datei.inputStream().use { ein ->
                val puffer = ByteArray(minOf(datei.length(), TEXT_GRENZE.toLong()).toInt())
                var n = 0
                while (n < puffer.size) { val r = ein.read(puffer, n, puffer.size - n); if (r < 0) break; n += r }
                puffer.copyOf(n)
            }
            String(bytes, Charsets.UTF_8) + if (datei.length() > TEXT_GRENZE) "\n\n… (gekürzt, ${groesseText(datei.length())} – ganz lesen über „In anderer App öffnen“)" else ""
        }
    }
    val t = text ?: return Warten("Lese …")
    Column(Modifier.fillMaxSize()) {
        Segmente(listOf(Segment("Umbrechen", Symbole.Umbrechen), Segment("Lange Zeilen", Symbole.Rechts)), if (umbrechen) 0 else 1,
            Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp), breit = true) { umbrechen = it == 0 }
        SelectionContainer {
            val m = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp)
            Text(t, color = Farbe.text, fontSize = 13.sp, fontFamily = FontFamily.Monospace, lineHeight = 19.sp, softWrap = umbrechen,
                modifier = if (umbrechen) m else m.horizontalScroll(rememberScrollState()))
        }
    }
}

@Composable
private fun BildAnsicht(q: Quelle) {
    var adresse by remember(q) { mutableStateOf<String?>(null) }
    var fehler by remember(q) { mutableStateOf<String?>(null) }
    LaunchedEffect(q) { runCatching { alsAdresse(q) }.onSuccess { adresse = it }.onFailure { fehler = it.message } }
    val zoom = remember(q) { Zoom() }
    when {
        fehler != null -> FehlerAnzeige(fehler ?: "")
        adresse == null -> Warten("Lade …")
        else -> Box(Modifier.fillMaxSize().clipToBounds().zoombar(zoom)) {
            AsyncImage(adresse, q.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = zoom.skala; scaleY = zoom.skala
                translationX = zoom.versatz.x; translationY = zoom.versatz.y
            })
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun SpielerAnsicht(q: Quelle) {
    val c = LocalContext.current
    var adresse by remember(q) { mutableStateOf<String?>(null) }
    var fehler by remember(q) { mutableStateOf<String?>(null) }
    LaunchedEffect(q) { runCatching { alsAdresse(q) }.onSuccess { adresse = it }.onFailure { fehler = it.message } }
    val spieler = remember(q) { ExoPlayer.Builder(c).build() }
    DisposableEffect(spieler) { onDispose { spieler.release() } }
    LaunchedEffect(adresse) {
        adresse?.let { spieler.setMediaItem(MediaItem.fromUri(it)); spieler.prepare(); spieler.play() }
    }
    when {
        fehler != null -> FehlerAnzeige(fehler ?: "")
        adresse == null -> Warten("Lade …")
        else -> Column(Modifier.fillMaxSize()) {
            if (q.art == Art.AUDIO) {
                Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 48.dp)) {
                    TypKachel(Art.AUDIO, 160.dp, 72.dp, androidx.compose.foundation.shape.RoundedCornerShape(48.dp))
                }
                Text(q.name, style = Schrift.titel, color = Farbe.text, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(24.dp))
            }
            AndroidView(
                factory = { PlayerView(it).apply { player = spieler; useController = true; controllerShowTimeoutMs = if (q.art == Art.AUDIO) 0 else 3000; controllerHideOnTouch = q.art != Art.AUDIO } },
                modifier = Modifier.fillMaxWidth().weight(1f)
            )
        }
    }
}

@Composable
private fun AndereAnsicht(q: Quelle) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var stand by remember(q) { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        TypKachel(Art.SONSTIGE, 96.dp, 44.dp, androidx.compose.foundation.shape.RoundedCornerShape(30.dp))
        Text(q.name, style = Schrift.titel, color = Farbe.text, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(top = 20.dp, bottom = 6.dp))
        Text("Für diese Art Datei hat die App keinen eigenen Betrachter.", style = Schrift.text, color = Farbe.leise,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Knopf("In anderer App öffnen", Modifier.padding(top = 24.dp).fillMaxWidth(), KnopfArt.HAUPT, symbol = Symbole.AndereApp) {
            scope.launch {
                stand = "Lade …"
                stand = runCatching { inAndererAppOeffnen(c, alsDatei(c, q) { stand = it }) }.getOrElse { "Nicht geladen: ${it.message}" }
            }
        }
        stand?.let { Text(it, style = Schrift.klein, color = Farbe.leise, modifier = Modifier.padding(top = 12.dp)) }
    }
}
