package de.herdenzentrale.cloud

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.EncryptionMethod
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ── Mehrere Dateien zusammenpacken: ein PDF (PDFs + Bilder, Text bleibt auswählbar) oder ein ZIP – beides wahlweise mit Passwort
// (AES-256). Bibliotheken: PdfBox-Android (Apache 2.0), zip4j (Apache 2.0). Ergebnis: im Ordner speichern und/oder gleich senden. ──
object Packen {
    fun pdfTauglich(name: String) = Art.von(name) == Art.PDF || Art.von(name) == Art.BILD

    // PDFs anhängen, Bilder als eigene Seite (A4, Seitenverhältnis bleibt); Passwort schützt Öffnen (AES-256)
    suspend fun pdf(c: Context, quellen: List<File>, ziel: File, passwort: String?) = withContext(Dispatchers.IO) {
        PDFBoxResourceLoader.init(c.applicationContext)
        val offen = ArrayList<PDDocument>()
        PDDocument().use { ergebnis ->
            val merger = PDFMergerUtility()
            try {
                for (f in quellen) {
                    if (Art.von(f.name) == Art.PDF) { val d = PDDocument.load(f); offen += d; merger.appendDocument(ergebnis, d) }
                    else bildSeite(ergebnis, f)
                }
                passwort?.takeIf { it.isNotEmpty() }?.let { pw ->
                    ergebnis.protect(StandardProtectionPolicy(pw, pw, AccessPermission()).apply { encryptionKeyLength = 256 })
                }
                ergebnis.save(ziel)
            } finally { offen.forEach { runCatching { it.close() } } }
        }
    }

    private fun bildSeite(doc: PDDocument, f: File) {
        // verkleinert (max. 2400 px) und richtig gedreht, damit das PDF nicht riesig wird
        val roh = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply {
            val g = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(f.path, g)
            var s = 1; while (maxOf(g.outWidth, g.outHeight) / (s * 2) >= 2400) s *= 2; inSampleSize = s
        }) ?: return
        val kopf = f.inputStream().use { e -> ByteArray(65_536).let { b -> b.copyOf(e.read(b).coerceAtLeast(0)) } }
        val bild = FotoOriginale.drehen(roh, FotoExif.lesen(Puffer(kopf, f.length(), null))?.ausrichtung ?: 1)
        val seite = PDPage(PDRectangle.A4)
        doc.addPage(seite)
        val img = JPEGFactory.createFromImage(doc, bild, 0.85f)
        val rand = 24f
        val bw = seite.mediaBox.width - 2 * rand; val bh = seite.mediaBox.height - 2 * rand
        val f2 = minOf(bw / bild.width, bh / bild.height)
        val w = bild.width * f2; val h = bild.height * f2
        PDPageContentStream(doc, seite).use { it.drawImage(img, (seite.mediaBox.width - w) / 2, (seite.mediaBox.height - h) / 2, w, h) }
    }

    suspend fun zip(quellen: List<File>, ziel: File, passwort: String?) = withContext(Dispatchers.IO) {
        ziel.delete()
        val mitPw = !passwort.isNullOrEmpty()
        val z = if (mitPw) ZipFile(ziel, passwort!!.toCharArray()) else ZipFile(ziel)
        z.use {
            it.addFiles(quellen, ZipParameters().apply {
                if (mitPw) { isEncryptFiles = true; encryptionMethod = EncryptionMethod.AES; aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256 }
            })
        }
    }

    fun vorschlag() = "Dokumente " + SimpleDateFormat("yyyy-MM-dd", Locale.GERMANY).format(Date())

    // Als Vorgang: laden → zusammenbauen → speichern und/oder senden
    fun starten(c: Context, l: List<Objekt>, alsPdf: Boolean, name: String, passwort: String?, ziel: Ablage?, senden: Boolean) {
        val endung = if (alsPdf) ".pdf" else ".zip"
        val datei = Geteilt.sauber(name).removeSuffix(endung) + endung
        Vorgaenge.starten(c, "Packe ${l.size} Dateien zu „$datei“") { v ->
            val arbeit = File(c.cacheDir, "packen").apply { deleteRecursively(); mkdirs() }
            val quellen = ArrayList<File>()
            for ((i, o) in l.withIndex()) {
                v.anteil.value = i.toFloat() / (l.size + 1); v.stand.value = "Lade ${i + 1} von ${l.size} · ${o.name}"
                // gleiche Namen aus verschiedenen Ordnern nicht überschreiben
                var f = File(arbeit, o.name); var n = 2
                while (f.exists()) { f = File(arbeit, o.name.substringBeforeLast('.', o.name) + " ($n)" + (if ('.' in o.name) "." + o.name.substringAfterLast('.') else "")); n++ }
                Offline.lokal(o.repo, o.pfad)?.copyTo(f, overwrite = true) ?: Api.herunterladen(o.repo, o.pfad, f)
                quellen += f
            }
            v.stand.value = if (alsPdf) "Füge zu einem PDF zusammen …" else "Packe das ZIP …"
            val teilen = File(c.cacheDir, "teilen").apply { mkdirs() }
            val ergebnis = File(teilen, datei)
            if (alsPdf) pdf(c, quellen, ergebnis, passwort) else zip(quellen, ergebnis, passwort)
            var gespeichert: String? = null
            if (ziel != null) {
                v.stand.value = "Speichere „$datei“ …"
                gespeichert = Api.hochladen(ziel.repo, ziel.pfad.ifEmpty { "/" }, datei, ergebnis.length(), { ergebnis.inputStream() }) { s, g ->
                    v.anteil.value = if (g > 0) l.size.toFloat() / (l.size + 1) + s.toFloat() / g / (l.size + 1) else null
                }
                runCatching { Pruefen.sammlungen() }
            }
            arbeit.deleteRecursively()
            if (senden) withContext(Dispatchers.Main) {
                val uri = androidx.core.content.FileProvider.getUriForFile(c, c.packageName + ".dateien", ergebnis)
                c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(if (alsPdf) "application/pdf" else "application/zip")
                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "„$datei“ senden").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            "„${gespeichert ?: datei}“ " + listOfNotNull(if (ziel != null) "gespeichert" else null, if (senden) "zum Senden bereit" else null).joinToString(" und ") +
                (if (!passwort.isNullOrEmpty()) " (mit Passwort)" else "")
        }
    }
}

// Fenster: Format, Name, Passwort (optional), speichern und/oder senden
@Composable
fun PackenFenster(l: List<Objekt>, ziel: Ablage?, schliessen: () -> Unit) {
    val c = LocalContext.current
    val dateien = l.filter { !it.ordner }
    val pdfGeht = dateien.isNotEmpty() && dateien.all { Packen.pdfTauglich(it.name) }
    var alsPdf by remember { mutableStateOf(pdfGeht) }
    var name by remember { mutableStateOf(Packen.vorschlag()) }
    var pw by remember { mutableStateOf("") }
    var speichern by remember { mutableStateOf(ziel != null) }
    var senden by remember { mutableStateOf(false) }
    Fenster(schliessen, "Zusammenpacken", Symbole.Stapel, "${dateien.size} ${if (dateien.size == 1) "Datei" else "Dateien"}" +
        (if (l.size > dateien.size) " (Ordner werden ausgelassen)" else "")) {
        Segmente(listOf(Segment("Ein PDF", null), Segment("ZIP-Archiv", null)), if (alsPdf) 0 else 1, breit = true) { alsPdf = it == 0 && pdfGeht }
        if (!pdfGeht) Text("Ein PDF geht nur aus PDFs und Bildern – hier also ZIP.", style = Schrift.klein, color = Farbe.leise)
        Feld(name, { name = it }, "Name")
        Feld(pw, { pw = it }, "Passwort (optional)", geheim = true, tastatur = KeyboardType.Password, symbol = Symbole.Schloss)
        if (pw.isNotEmpty()) Text("Ohne Passwort lässt es sich nicht mehr öffnen – gut merken. Verschlüsselt mit AES-256.", style = Schrift.klein, color = Farbe.orange)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (ziel != null) Schalter("In „${ziel.name}“ speichern", speichern) { speichern = it }
            Schalter("Gleich senden (Mail, Messenger …)", senden) { senden = it }
        }
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT) { schliessen() }
            Knopf("Erstellen", art = KnopfArt.HAUPT, aktiv = dateien.isNotEmpty() && name.isNotBlank() && (speichern || senden)) {
                Packen.starten(c, dateien, alsPdf && pdfGeht, name.trim(), pw.ifEmpty { null }, if (speichern) ziel else null, senden)
                schliessen()
            }
        }
    }
}
