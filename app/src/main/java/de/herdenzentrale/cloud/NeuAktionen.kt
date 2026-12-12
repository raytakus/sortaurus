package de.herdenzentrale.cloud

import androidx.compose.runtime.LaunchedEffect
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ── „Neu“ in einem Ordner: Ordner, Hochladen, Foto/Video aufnehmen, Dokument scannen, Notiz ──
// Hochladen läuft als Vorgang im Hintergrund weiter (Benachrichtigung mit Fortschritt).
object Hochladen {
    private fun zeit() = SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.GERMANY).format(Date())

    fun dateien(c: Context, repo: String, ordner: String, uris: List<Uri>) {
        Vorgaenge.starten(c, if (uris.size == 1) "Lade 1 Datei hoch" else "Lade ${uris.size} Dateien hoch") { v ->
            var ok = 0
            for ((i, uri) in uris.withIndex()) {
                var name = "Datei"; var groesse = -1L
                c.contentResolver.query(uri, null, null, null, null)?.use { cur ->
                    if (cur.moveToFirst()) {
                        cur.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = cur.getString(it) ?: name }
                        cur.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !cur.isNull(it) }?.let { groesse = cur.getLong(it) }
                    }
                }
                v.stand.value = "${i + 1} von ${uris.size} · $name"
                Api.hochladen(repo, ordner, Geteilt.sauber(name), groesse, { c.contentResolver.openInputStream(uri)!! }) { sum, g ->
                    v.anteil.value = (i + if (g > 0) sum.toFloat() / g else 0f) / uris.size
                }
                ok++
            }
            if (ok == 1) "1 Datei hochgeladen" else "$ok Dateien hochgeladen"
        }
    }

    // Aufnahme aus der Kamera (liegt im Zwischenspeicher) hochladen und danach löschen
    fun aufnahme(c: Context, repo: String, ordner: String, datei: File, video: Boolean) {
        val name = (if (video) "Video " else "Foto ") + zeit() + (if (video) ".mp4" else ".jpg")
        Vorgaenge.starten(c, if (video) "Lade das Video hoch" else "Lade das Foto hoch") { v ->
            v.stand.value = name
            Api.hochladen(repo, ordner, name, datei.length(), { datei.inputStream() }) { sum, g -> v.anteil.value = if (g > 0) sum.toFloat() / g else null }
            datei.delete()
            "„$name“ gespeichert"
        }
    }

    fun scan(c: Context, repo: String, ordner: String, uri: Uri, seiten: Int, name: String = Scanner.dateiname()) {
        Vorgaenge.starten(c, "Speichere den Scan") { v ->
            v.stand.value = "$seiten ${if (seiten == 1) "Seite" else "Seiten"}"
            val n = Scanner.hochladen(c, uri, repo, ordner, name)
            "„$n“ gespeichert (${if (seiten == 1) "1 Seite" else "$seiten Seiten"})"
        }
    }
}

@Composable
fun NeuAktionen(bib0: Bibliothek, pfad0: String, titel0: String, ueber0: String?, offen: Boolean, schliessen: () -> Unit,
                namen0: List<String>, oeffnen: (Seite) -> Unit, neueBibliothek: (() -> Unit)? = null, geaendert: () -> Unit) {
    val c = LocalContext.current
    // anderes Ziel gewählt („Ändern“) – gilt, bis das Blatt wieder zu ist
    var anders by remember { mutableStateOf<Ablage?>(null) }
    var waehlen by remember { mutableStateOf(false) }
    LaunchedEffect(offen) { if (offen) anders = null }
    val a = anders
    val bib = a?.let { x -> Clouds.alleAblagen().firstOrNull { it.id == x.repo } } ?: bib0
    val pfad = a?.pfad ?: pfad0
    val titel = a?.let { if (it.pfad.trim('/').isEmpty()) it.repoName else it.pfad.trimEnd('/').substringAfterLast('/') } ?: titel0
    val ueber = a?.let { pfadText(it) } ?: ueber0
    val namen = if (a == null) namen0 else emptyList()
    if (waehlen) Vollbild { OrdnerWaehler("Neu in …", Ablage(bib.id, bib.name, pfad), { waehlen = false }, verb = "wählen") { x -> anders = x; waehlen = false } }
    var neuerOrdner by remember { mutableStateOf(false) }
    var neueNotiz by remember { mutableStateOf(false) }
    val waehler = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) Hochladen.dateien(c, bib.id, pfad, uris)
    }
    var scanFertig by remember { mutableStateOf<Pair<android.net.Uri, Int>?>(null) }
    val scannen = scannerMerken { uri, seiten -> scanFertig = uri to seiten }
    scanFertig?.let { (uri, seiten) ->
        ScanBenennen(seiten, titel, { scanFertig = null }) { n -> scanFertig = null; Hochladen.scan(c, bib.id, pfad, uri, seiten, n) }
    }
    val fotoDatei = remember { File(File(c.cacheDir, "kamera").apply { mkdirs() }, "neu-foto.jpg") }
    val videoDatei = remember { File(File(c.cacheDir, "kamera").apply { mkdirs() }, "neu-video.mp4") }
    fun uri(f: File) = androidx.core.content.FileProvider.getUriForFile(c, c.packageName + ".dateien", f)
    // Kopie mit eigenem Namen, damit eine zweite Aufnahme die erste nicht überschreibt, solange sie noch hochlädt
    fun sichern(f: File) = File(f.parentFile, "auf-" + System.currentTimeMillis() + "-" + f.name).also { f.renameTo(it) }
    val foto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) Hochladen.aufnahme(c, bib.id, pfad, sichern(fotoDatei), false) }
    val video = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()) { ok -> if (ok) Hochladen.aufnahme(c, bib.id, pfad, sichern(videoDatei), true) }

    if (offen) NeuBlatt(titel, ueber, schliessen, ordner = { neuerOrdner = true }, hochladen = { waehler.launch(arrayOf("*/*")) },
        notiz = { neueNotiz = true }, scannen = scannen,
        foto = { runCatching { foto.launch(uri(fotoDatei)) }.onFailure { Meldungen.zeigen("Keine Kamera-App gefunden") } },
        video = { runCatching { video.launch(uri(videoDatei)) }.onFailure { Meldungen.zeigen("Keine Kamera-App gefunden") } },
        bibliothek = neueBibliothek.takeIf { a == null }, aendern = { waehlen = true })
    if (neueNotiz) AnlegenFenster("Neue Notiz", Symbole.NotizNeu, "In „$titel“ – als Markdown-Datei", "Titel, z. B. Einkaufsliste",
        namen.map { it.substringBeforeLast('.') }, { neueNotiz = false }, anlegen = { n -> Notizen.anlegen(bib.id, pfad, n) }) { _, (p, e) ->
        neueNotiz = false; geaendert()
        oeffnen(Seite.Ansicht(Quelle.Fern(bib, p, e), ortText(bib.name, pfad)))
    }
    if (neuerOrdner) AnlegenFenster("Neuer Ordner", Symbole.OrdnerNeu, "In „$titel“", "Name des Ordners", namen, { neuerOrdner = false },
        anlegen = { n -> Api.ordnerNeu(bib.id, pfad.trimEnd('/') + "/" + n) }) { n, _ ->
        neuerOrdner = false; geaendert()
        Meldungen.zeigen("Ordner „$n“ angelegt", "Öffnen") { oeffnen(Seite.Ordner(bib, pfad.trimEnd('/') + "/" + n)) }
    }
}

// Leiste oben, solange mehrere Dateien/Ordner gewählt sind
@Composable
fun DateiAuswahlLeiste(anzahl: Int, alleZahl: Int, nurLesen: Boolean, alle: () -> Unit, beenden: () -> Unit, aktion: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            RundKnopf(Symbole.Schliessen, "Auswahl beenden", onClick = beenden)
            Text(if (anzahl == 1) "1 gewählt" else "$anzahl gewählt", style = Schrift.titel, color = Farbe.text, modifier = Modifier.weight(1f).padding(start = 4.dp))
            Knopf(if (anzahl == alleZahl) "Keine" else "Alle", art = KnopfArt.TEXT, symbol = Symbole.AlleWaehlen, onClick = alle)
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Kopieren", symbol = Symbole.Kopieren) { aktion("kopieren") }
            if (!nurLesen) Chip("Verschieben", symbol = Symbole.Verschieben) { aktion("verschieben") }
            if (!nurLesen) Chip("Umbenennen", symbol = Symbole.Bearbeiten) { aktion("umbenennen") }
            Chip("Herunterladen", symbol = Symbole.Herunterladen) { aktion("herunterladen") }
            Chip("Senden", symbol = Symbole.Teilen) { aktion("teilen") }
            Chip("Zusammenpacken", symbol = Symbole.Stapel) { aktion("packen") }
            Chip("Offline", symbol = Symbole.OfflineFertig) { aktion("offline") }
            if (!nurLesen) Chip("Löschen", symbol = Symbole.Loeschen, farbe = Farbe.rot) { aktion("loeschen") }
        }
    }
}
