package de.herdenzentrale.cloud

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ── Projektseite: Inhalt eines Ordner-Eintrags, nach Art sortiert ──
// Notizen (.md/.txt im Ordner und in „Notizen/“), Dokumente, Bilder, weitere Ordner. Oben: Neue Notiz · Scannen · Foto · Datei.
// Gilt für alle Sammlungen mit „Jeder Unterordner ein Eintrag“ (Projekte, Geräte, Verträge) – überall nützlich.

class ProjektDateien(val wurzel: List<Eintrag>, val notizOrdner: String?, val notizen: List<Eintrag>)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProjektBereich(v: SammlungsVerweis, e: SammelEintrag, oeffnen: (Seite) -> Unit, vorgabe: ProjektDateien? = null,   // vorgabe: nur für den Emulator-Test
                   dateiOeffnen: (String, Eintrag) -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val rel = e.pfad ?: return
    val ordner = v.absolut(rel)
    var inhalt by remember(rel) { mutableStateOf(vorgabe) }
    var fehler by remember(rel) { mutableStateOf<String?>(null) }
    var laden by remember { mutableIntStateOf(0) }
    var laeuft by remember { mutableStateOf<String?>(null) }
    var neueNotiz by remember { mutableStateOf(false) }

    LaunchedEffect(rel, laden) {
        if (vorgabe != null && laden == 0) return@LaunchedEffect
        runCatching {
            val w = Api.ordner(v.repo, ordner).filter { !it.name.startsWith(".") }
            val no = w.firstOrNull { it.ordner && it.name.equals("Notizen", ignoreCase = true) }
            val n = no?.let { Api.ordner(v.repo, "$ordner/${it.name}").filter { x -> !x.ordner && Notizen.istNotiz(x.name) } } ?: emptyList()
            ProjektDateien(w, no?.name, n)
        }.onSuccess { inhalt = it; fehler = null }
            .onFailure { fehler = if (it is java.io.IOException) "Keine Verbindung zur Cloud" else (it.message ?: "Nicht geladen") }
    }
    fun fertig(text: String) {
        laeuft = null; Meldungen.zeigen(text); laden++
        scope.launch { runCatching { Sammlungen.aktualisieren(v) } }   // Vorschaubild des Eintrags kann sich ändern
    }
    fun fehlgeschlagen(was: String, t: Throwable) { laeuft = null; Meldungen.zeigen("$was: ${if (t is java.io.IOException) "keine Verbindung zur Cloud" else t.message}") }

    var scanFertig by remember { mutableStateOf<Pair<android.net.Uri, Int>?>(null) }
    scanFertig?.let { (uri, seiten) -> ScanBenennen(seiten, ordner.trimEnd('/').substringAfterLast('/').ifEmpty { v.name }, { scanFertig = null }) { n ->
        scanFertig = null
        laeuft = "Speichert den Scan …"
        scope.launch {
            runCatching { Scanner.hochladen(c, uri, v.repo, ordner, n) }
                .onSuccess { fertig("„$it“ gespeichert (${if (seiten == 1) "1 Seite" else "$seiten Seiten"})") }
                .onFailure { fehlgeschlagen("Scan nicht gespeichert", it) }
        }
    } }
    val scannen = scannerMerken { uri, seiten -> scanFertig = uri to seiten }
    val aufnahme = remember { File(File(c.cacheDir, "kamera").apply { mkdirs() }, "projekt.jpg") }
    val kamera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (!ok) return@rememberLauncherForActivityResult
        laeuft = "Lädt das Foto hoch …"
        val name = "Foto " + SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.GERMANY).format(Date()) + ".jpg"
        scope.launch {
            runCatching { Api.hochladen(v.repo, ordner, name, aufnahme.length(), { aufnahme.inputStream() }) { _, _ -> } }
                .onSuccess { aufnahme.delete(); fertig("Foto gespeichert") }.onFailure { fehlgeschlagen("Foto nicht gespeichert", it) }
        }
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
                laeuft = "Lädt hoch · ${i + 1} von ${uris.size}"
                runCatching { Api.hochladen(v.repo, ordner, Geteilt.sauber(name), groesse, { c.contentResolver.openInputStream(uri)!! }) { _, _ -> } }
                    .onSuccess { ok++ }.onFailure { Meldungen.zeigen("„$name“ nicht hochgeladen: ${it.message}") }
            }
            if (ok > 0) fertig(if (ok == 1) "1 Datei hinzugefügt" else "$ok Dateien hinzugefügt") else laeuft = null
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!v.nurLesen) FlowRow(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Neue Notiz", symbol = Symbole.NotizNeu) { neueNotiz = true }
            scannen?.let { s -> Chip("Scannen", symbol = Symbole.Scannen) { s() } }
            Chip("Foto", symbol = Symbole.Kamera) {
                runCatching { kamera.launch(androidx.core.content.FileProvider.getUriForFile(c, c.packageName + ".dateien", aufnahme)) }
                    .onFailure { Meldungen.zeigen("Keine Kamera-App gefunden") }
            }
            Chip("Datei", symbol = Symbole.DateiNeu) { waehler.launch(arrayOf("*/*")) }
        }
        laeuft?.let { Band(it, Symbole.Hochladen, Farbe.akzent, Farbe.akzentFlaeche) }
        val i = inhalt
        when {
            i == null && fehler != null -> Hinweis(fehler!!, Farbe.rot)
            i == null -> LadeZeilen(3)
            else -> ProjektListen(v, rel, i, oeffnen, dateiOeffnen)
        }
    }
    if (neueNotiz) AnlegenFenster("Neue Notiz", Symbole.NotizNeu, "In „${e.anzeigeTitel}“ › Notizen – als Markdown-Datei", "Titel, z. B. Besprechung",
        inhalt?.notizen?.map { it.name.substringBeforeLast('.') } ?: emptyList(), { neueNotiz = false },
        anlegen = { n -> Notizen.anlegen(v.repo, "$ordner/${inhalt?.notizOrdner ?: "Notizen"}", n) }) { _, (pfad, d) ->
        neueNotiz = false; laden++
        dateiOeffnen(pfad.removePrefix(v.pfad.trimEnd('/')).trimStart('/').let { "/$it" }, d)
    }
}

@Composable
private fun ProjektListen(v: SammlungsVerweis, rel: String, i: ProjektDateien, oeffnen: (Seite) -> Unit, dateiOeffnen: (String, Eintrag) -> Unit) {
    val c = LocalContext.current
    val dateien = i.wurzel.filter { !it.ordner }
    val notizen = (dateien.filter { Notizen.istNotiz(it.name) }.map { "$rel/${it.name}" to it } +
        i.notizen.map { "$rel/${i.notizOrdner}/${it.name}" to it }).sortedByDescending { it.second.geaendert }
    val bilder = dateien.filter { it.art == Art.BILD || it.art == Art.VIDEO }.sortedByDescending { it.geaendert }
    val dokumente = dateien.filter { it.art != Art.BILD && it.art != Art.VIDEO && !Notizen.istNotiz(it.name) }.sortedByDescending { it.geaendert }
    val ordner = i.wurzel.filter { it.ordner && !it.name.equals(i.notizOrdner ?: "", ignoreCase = true) }.sortedBy { it.name.lowercase() }

    if (notizen.isEmpty() && bilder.isEmpty() && dokumente.isEmpty() && ordner.isEmpty()) {
        Hinweis("Noch leer. Notizen, Scans, Fotos und Dateien landen alle in diesem Ordner – auch über „Dateien“ oder das Teilen-Menü.")
        return
    }
    if (notizen.isNotEmpty()) {
        AbschnittTitel("Notizen")
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            notizen.forEachIndexed { k, (p, d) ->
                Zeile(d.name.substringBeforeLast('.'), "Geändert ${datumText(d.geaendert)}", gruppenForm(k, notizen.size), onClick = { dateiOeffnen(p, d) }) { TypKachel(Art.TEXT) }
            }
        }
    }
    if (dokumente.isNotEmpty()) {
        AbschnittTitel("Dokumente")
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            dokumente.forEachIndexed { k, d ->
                Zeile(d.name, listOf(groesseText(d.groesse), datumText(d.geaendert)).joinToString(" · "), gruppenForm(k, dokumente.size),
                    onClick = { dateiOeffnen("$rel/${d.name}", d) }) { TypKachel(d.art) }
            }
        }
    }
    if (bilder.isNotEmpty()) {
        AbschnittTitel("Bilder", rechts = { androidx.compose.material3.Text("${bilder.size}", style = Schrift.klein, color = Farbe.leise) })
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(bilder, key = { it.name }) { d ->
                val p = v.absolut("$rel/${d.name}")
                Box(Modifier.size(112.dp).clip(RoundedCornerShape(16.dp)).background(Farbe.flaeche2).antippen(federn = false) { dateiOeffnen("$rel/${d.name}", d) },
                    contentAlignment = Alignment.Center) {
                    Icon(if (d.art == Art.VIDEO) Symbole.Film else Symbole.Bild, null, tint = Farbe.leise, modifier = Modifier.size(28.dp))
                    if (!v.bib.verschluesselt) {
                        val vs = if (d.art == Art.VIDEO) Vorschau.Video(VideoStandbild("${v.repo}:$p:${d.dateiId}", null, v.repo, p)) else Vorschau.Server(v.repo, p, d.dateiId)
                        AsyncImage(Vorschaubilder.anfrage(c, vs, 256), d.name, imageLoader = Vorschaubilder.lader(c), contentScale = ContentScale.Crop,
                            modifier = Modifier.matchParentSize())
                    }
                }
            }
        }
    }
    if (ordner.isNotEmpty()) {
        AbschnittTitel("Ordner")
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            ordner.forEachIndexed { k, d ->
                Zeile(d.name, "In „Dateien“ öffnen", gruppenForm(k, ordner.size), onClick = { oeffnen(Seite.Ordner(v.bib, v.absolut("$rel/${d.name}"))) }) { TypKachel(Art.ORDNER) }
            }
        }
    }
}
