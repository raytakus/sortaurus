package de.herdenzentrale.cloud

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.File

// Runde 14: Zusammenpacken (PDF aus PDF + Bildern, ZIP, beides mit Passwort), Scan benennen, Datei senden im Menü.
class Runde14Test {
    @get:Rule val regel = createAndroidComposeRule<ComponentActivity>()
    private fun log(t: String) = android.util.Log.i("CloudTest", t)
    private fun pruefen(ok: Boolean, text: String) = log((if (ok) "OK " else "FALSCH ") + text)
    private fun warten(ms: Long) { val ende = System.currentTimeMillis() + ms; regel.waitUntil(ms + 5000) { System.currentTimeMillis() >= ende } }
    private fun shell(befehl: String) { InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(befehl).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
    private fun foto(name: String) { warten(1500); shell("screencap -p /data/local/tmp/fotos/$name.png"); log("Foto $name") }
    private fun da(text: String) = runCatching { regel.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)

    @Test
    fun runde14() = runBlocking<Unit> {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        shell("mkdir -p /data/local/tmp/fotos")
        val ordner = File(c.cacheDir, "r14").apply { deleteRecursively(); mkdirs() }
        // erzeugte Probedateien: ein PDF mit 2 Seiten, zwei Bilder
        val pdf = File(ordner, "Rechnung.pdf")
        PdfDocument().apply {
            repeat(2) { i -> val s = startPage(PdfDocument.PageInfo.Builder(595, 842, i + 1).create()); s.canvas.drawText("Seite ${i + 1}", 100f, 100f, Paint().apply { textSize = 24f }); finishPage(s) }
            pdf.outputStream().use { writeTo(it) }; close()
        }
        fun bild(n: String, farbe: Int) = File(ordner, n).also { f ->
            val b = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888); Canvas(b).drawColor(farbe)
            f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        }
        val b1 = bild("Beleg1.jpg", Color.rgb(200, 120, 60)); val b2 = bild("Beleg2.jpg", Color.rgb(60, 120, 200))

        // ── 1. PDF ohne und mit Passwort ──
        val aus = File(ordner, "Zusammen.pdf")
        Packen.pdf(c, listOf(pdf, b1, b2), aus, null)
        val seiten = com.tom_roush.pdfbox.pdmodel.PDDocument.load(aus).use { it.numberOfPages }
        pruefen(seiten == 4, "PDF: 2 Seiten + 2 Bilder = $seiten Seiten")
        val geschuetzt = File(ordner, "Geschuetzt.pdf")
        Packen.pdf(c, listOf(pdf, b1), geschuetzt, "geheim-14")
        val ohne = runCatching { com.tom_roush.pdfbox.pdmodel.PDDocument.load(geschuetzt).use { it.numberOfPages } }
        val mit = runCatching { com.tom_roush.pdfbox.pdmodel.PDDocument.load(geschuetzt, "geheim-14").use { it.isEncrypted to it.numberOfPages } }
        pruefen(ohne.isFailure && mit.getOrNull() == (true to 3), "PDF mit Passwort: ohne → gesperrt, mit → ${mit.getOrNull() ?: mit.exceptionOrNull()}")

        // ── 2. ZIP ohne und mit Passwort ──
        val zip = File(ordner, "Archiv.zip")
        Packen.zip(listOf(pdf, b1, b2), zip, "geheim-14")
        val z = net.lingala.zip4j.ZipFile(zip, "geheim-14".toCharArray())
        pruefen(z.isEncrypted && z.fileHeaders.map { it.fileName }.toSet() == setOf("Rechnung.pdf", "Beleg1.jpg", "Beleg2.jpg"), "ZIP mit Passwort: ${z.fileHeaders.map { it.fileName }}")
        val entpackt = File(ordner, "entpackt").apply { mkdirs() }
        val falsch = runCatching { net.lingala.zip4j.ZipFile(zip, "falsch".toCharArray()).extractAll(entpackt.path) }
        val richtig = runCatching { z.extractAll(entpackt.path) }
        pruefen(falsch.isFailure && richtig.isSuccess && File(entpackt, "Rechnung.pdf").length() == pdf.length(), "ZIP: falsches Passwort scheitert, richtiges entpackt")

        // ── 3. Oberfläche ──
        val schritt = mutableIntStateOf(0)
        val objekte = listOf(Objekt("r", "Box", "/Rechnung.pdf", false), Objekt("r", "Box", "/Beleg1.jpg", false), Objekt("r", "Box", "/Notiz.docx", false))
        regel.setContent {
            CloudThema {
                Box(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding()) {
                    when (schritt.intValue) {
                        0 -> PackenFenster(objekte.take(2), Ablage("r", "Box", "/Belege")) {}
                        1 -> PackenFenster(objekte, Ablage("r", "Box", "/Belege")) {}
                        2 -> ScanBenennen(3, "Belege", {}) {}
                        else -> AktionenBlatt(Ziel(null, "r", "Box", "/Rechnung.pdf", false, null), {}) {}
                    }
                }
            }
        }
        warten(1200)
        pruefen(da("Ein PDF") && da("ZIP-Archiv") && da("Passwort") && da("Gleich senden"), "Fenster „Zusammenpacken“")
        foto("r14-packen")
        schritt.intValue = 1; warten(1000)
        pruefen(da("nur aus PDFs und Bildern"), "Mit .docx: Hinweis, dass nur ZIP geht")
        schritt.intValue = 2; warten(1200)
        pruefen(da("Scan speichern") && da("3 Seiten") && da("Scan 20"), "Scan benennen: Name vorbelegt")
        foto("r14-scan")
        schritt.intValue = 3; warten(1200)
        pruefen(da("Datei senden") && da("Freigabelink teilen"), "Datei-Menü: senden und Freigabelink getrennt")
        foto("r14-menue")
    }
}
