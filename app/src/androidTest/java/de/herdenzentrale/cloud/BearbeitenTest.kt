package de.herdenzentrale.cloud

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs

// Bearbeiten im Emulator (Grafikprozessor per Software): Rechenweg pixelgenau prüfen, Zeiten messen, Bildschirmfotos der Werkzeuge.
// Nur erzeugte Testbilder (Farbflächen und -verläufe).
class BearbeitenTest {
    @get:Rule val regel = createAndroidComposeRule<ComponentActivity>()

    private fun log(t: String) = android.util.Log.i("CloudTest", t)
    private fun pruefen(ok: Boolean, text: String) = log((if (ok) "OK " else "FALSCH ") + text)
    private fun warten(ms: Long) { val ende = System.currentTimeMillis() + ms; regel.waitUntil(ms + 5000) { System.currentTimeMillis() >= ende } }
    private fun shell(befehl: String) {
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(befehl).use { pfd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).readBytes()
        }
    }
    private fun foto(name: String) { warten(1500); shell("screencap -p /data/local/tmp/fotos/$name.png"); log("Foto $name") }

    // Vier Farbflächen (oben links rot, oben rechts grün, unten links blau, unten rechts gelb) – so sieht man Drehen und Spiegeln eindeutig
    private fun viertel(w: Int, h: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(b); val p = Paint()
        p.color = Color.rgb(200, 40, 40); cv.drawRect(0f, 0f, w / 2f, h / 2f, p)
        p.color = Color.rgb(40, 180, 60); cv.drawRect(w / 2f, 0f, w.toFloat(), h / 2f, p)
        p.color = Color.rgb(40, 60, 200); cv.drawRect(0f, h / 2f, w / 2f, h.toFloat(), p)
        p.color = Color.rgb(220, 200, 40); cv.drawRect(w / 2f, h / 2f, w.toFloat(), h.toFloat(), p)
        return b
    }
    private fun verlauf(w: Int, h: Int, a: Int, z: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(b).drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), a, z, Shader.TileMode.CLAMP) })
        return b
    }
    private fun nah(a: Int, b: Int, tol: Int = 12) = abs(Color.red(a) - Color.red(b)) <= tol && abs(Color.green(a) - Color.green(b)) <= tol && abs(Color.blue(a) - Color.blue(b)) <= tol
    private fun hell(b: Bitmap): Double { var s = 0.0; for (y in 0 until b.height step 4) for (x in 0 until b.width step 4) { val p = b.getPixel(x, y); s += 0.2126 * Color.red(p) + 0.7152 * Color.green(p) + 0.0722 * Color.blue(p) }; return s / ((b.height / 4) * (b.width / 4)) }
    private fun hex(p: Int) = "#%06X".format(p and 0xFFFFFF)

    @Test
    fun bearbeiten() = runBlocking<Unit> {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        shell("mkdir -p /data/local/tmp/fotos")
        val r = FotoRenderer()
        val q = viertel(400, 300)
        r.quelleSetzen(q)
        log("Grafikprozessor: größte Textur ${r.maxTextur} px")

        // 1. Ohne Änderung: gleiches Bild, richtig herum
        val o = r.zeichnen(FotoRezept(), 400)
        pruefen(o.width == 400 && o.height == 300 && nah(o.getPixel(20, 20), q.getPixel(20, 20)) && nah(o.getPixel(380, 280), q.getPixel(380, 280)),
            "Unverändert: ${o.width}×${o.height}, oben links ${hex(o.getPixel(20, 20))}, unten rechts ${hex(o.getPixel(380, 280))}")
        // 2. Vierteldrehung im Uhrzeigersinn: oben links wird, was unten links war
        val d = r.zeichnen(FotoRezept(drehung = 1), 400)
        pruefen(d.width == 300 && d.height == 400 && nah(d.getPixel(20, 20), q.getPixel(20, 280)) && nah(d.getPixel(280, 20), q.getPixel(20, 20)),
            "Gedreht: ${d.width}×${d.height}, oben links ${hex(d.getPixel(20, 20))} (soll blau), oben rechts ${hex(d.getPixel(280, 20))} (soll rot)")
        val s = r.zeichnen(FotoRezept(spiegeln = true), 400)
        pruefen(nah(s.getPixel(20, 20), q.getPixel(380, 20)), "Gespiegelt: oben links ${hex(s.getPixel(20, 20))} (soll grün)")
        val a = r.zeichnen(FotoRezept(ausschnitt = listOf(0.5f, 0.5f, 1f, 1f)), 400)
        pruefen(a.width == 200 && a.height == 150 && nah(a.getPixel(100, 75), q.getPixel(300, 225)), "Ausschnitt: ${a.width}×${a.height}, nur Gelb ${hex(a.getPixel(100, 75))}")
        // Begradigen mit verkleinertem Rahmen: keine schwarzen Ecken
        val sk = FotoRezept.begradigenSkala(400f, 300f, 10f)
        val b10 = r.zeichnen(FotoRezept(begradigen = 10f, ausschnitt = listOf((1 - sk) / 2, (1 - sk) / 2, (1 + sk) / 2, (1 + sk) / 2)), 400)
        val ecken = listOf(b10.getPixel(1, 1), b10.getPixel(b10.width - 2, 1), b10.getPixel(1, b10.height - 2), b10.getPixel(b10.width - 2, b10.height - 2))
        pruefen(ecken.none { Color.red(it) + Color.green(it) + Color.blue(it) < 30 }, "Begradigt 10° (Rahmen ×${"%.2f".format(sk)}): Ecken ${ecken.map { hex(it) }}")

        // 3. Regler wirken in die richtige Richtung
        val g = verlauf(400, 300, Color.rgb(30, 30, 30), Color.rgb(200, 190, 180))
        r.quelleSetzen(g)
        val basis = hell(r.zeichnen(FotoRezept(), 400))
        val heller = hell(r.zeichnen(FotoRezept().mit(Regler.HELLIGKEIT, 60f), 400))
        val dunkler = hell(r.zeichnen(FotoRezept().mit(Regler.HELLIGKEIT, -60f), 400))
        pruefen(heller > basis + 8 && dunkler < basis - 8, "Helligkeit: ${"%.0f".format(dunkler)} < ${"%.0f".format(basis)} < ${"%.0f".format(heller)}")
        val schatten = r.zeichnen(FotoRezept().mit(Regler.SCHATTEN, 80f), 400)
        pruefen(hell(schatten) > basis + 4 && Color.red(schatten.getPixel(10, 10)) > 40, "Schatten aufhellen: dunkle Ecke ${hex(schatten.getPixel(10, 10))}")
        val sw = r.zeichnen(FotoRezept(filter = "sw"), 400).getPixel(300, 200)
        pruefen(abs(Color.red(sw) - Color.blue(sw)) <= 3, "Filter Schwarzweiß: ${hex(sw)}")
        val warm = r.zeichnen(FotoRezept().mit(Regler.WAERME, 80f), 400).getPixel(300, 200)
        pruefen(Color.red(warm) - Color.blue(warm) > 30, "Wärme: ${hex(warm)}")
        val vg = r.zeichnen(FotoRezept().mit(Regler.VIGNETTE, 100f), 400)
        val ohne = r.zeichnen(FotoRezept(), 400)
        pruefen(hell(Bitmap.createBitmap(vg, 0, 0, 40, 40)) < hell(Bitmap.createBitmap(ohne, 0, 0, 40, 40)) * 0.8, "Vignette dunkelt die Ecken")
        for (f in FotoFilter.alleFilter) r.zeichnen(FotoRezept(filter = f.id), 200)
        log("Alle ${FotoFilter.alleFilter.size} Filter gezeichnet")

        // 4. Verbessern auf einem flauen, dunklen Bild
        val flau = verlauf(400, 300, Color.rgb(40, 38, 45), Color.rgb(120, 118, 125))
        val auto = FotoAuto.werte(flau)
        pruefen(auto.containsKey(Regler.WEISSPUNKT) && auto.containsKey(Regler.SCHATTEN), "Verbessern setzt: ${auto.map { "${it.key.titel} ${it.value.toInt()}" }}")

        // 5. Messung: 12 MP voll, Vorschau 1600 px
        val gross = verlauf(4032, 3024, Color.rgb(30, 60, 120), Color.rgb(240, 200, 120))
        var t0 = System.nanoTime(); r.quelleSetzen(gross); val tLaden = (System.nanoTime() - t0) / 1_000_000
        val voll = FotoRezept().mit(Regler.HELLIGKEIT, 20f).mit(Regler.POP, 30f).mit(Regler.SCHAERFEN, 30f).copy(filter = "film")
        t0 = System.nanoTime(); val v = r.zeichnen(voll, 1600); val tVor = (System.nanoTime() - t0) / 1_000_000
        t0 = System.nanoTime(); val ganz = r.zeichnen(voll, Int.MAX_VALUE); val tGanz = (System.nanoTime() - t0) / 1_000_000
        log("Messung (Emulator, Grafik per Software): Hochladen 12 MP $tLaden ms, Vorschau ${v.width}×${v.height} $tVor ms, voll ${ganz.width}×${ganz.height} $tGanz ms")
        pruefen(ganz.width == minOf(4032, r.maxTextur), "Volle Größe: ${ganz.width}×${ganz.height}")
        gross.recycle(); ganz.recycle()

        // 6. Aufnahmedaten bleiben beim Speichern erhalten
        val orig = File(c.cacheDir, "orig.jpg"); orig.writeBytes(ByteArrayOutputStream().also { q.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray())
        android.media.ExifInterface(orig.path).apply {
            setAttribute("DateTimeOriginal", "2021:08:03 10:11:12"); setAttribute("Model", "Pixel 7"); setAttribute("Orientation", "6")
            setAttribute("GPSLatitude", "54/1,26/1,0/1"); setAttribute("GPSLatitudeRef", "N")
            setAttribute("GPSLongitude", "12/1,41/1,0/1"); setAttribute("GPSLongitudeRef", "E"); saveAttributes()
        }
        val neu = File(c.cacheDir, "neu.jpg"); neu.writeBytes(ByteArrayOutputStream().also { o.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray())
        FotoSpeichern.exifUebernehmen(orig, neu, o.width, o.height)
        val x = android.media.ExifInterface(neu.path)
        val ll = FloatArray(2); val gps = x.getLatLong(ll)
        pruefen(x.getAttribute("DateTimeOriginal") == "2021:08:03 10:11:12" && x.getAttribute("Model") == "Pixel 7" && x.getAttribute("Orientation") == "1" && gps,
            "EXIF übernommen: ${x.getAttribute("DateTimeOriginal")}, ${x.getAttribute("Model")}, Ausrichtung ${x.getAttribute("Orientation")}, GPS ${ll.toList()}")
        r.close()

        // 7. Bildschirmfotos der Werkzeuge (Testbild als „schon auf dem Handy“)
        regel.runOnUiThread { Konto.laden(c); Offline.bereit(c); Bereiche.laden(c); Fotos.laden(c) }
        Fotos.warten()
        val ordner = FotoOrdner("0000-fotos", "Familienfotos", "/")
        val f = Foto(ordner.repo, "/Kamera/IMG_test.jpg", "t1", 3_000_000, 0, zeit = FotoZeit.jetzt(), breite = 1600, hoehe = 1200, gelesen = true)
        regel.runOnUiThread { Fotos.ordner.toList().forEach { Fotos.ordnerEntfernen(it) }; Fotos.ordnerHinzufuegen(ordner); Fotos.katalogSetzen(FotoKatalog(ordner, listOf(f), emptyMap(), null, System.currentTimeMillis(), true)) }
        val motiv = verlauf(1600, 1200, Color.rgb(20, 70, 140), Color.rgb(250, 190, 110))
        Canvas(motiv).apply {
            drawCircle(1150f, 380f, 180f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 235, 170) })
            drawRect(0f, 850f, 1600f, 1200f, Paint().apply { shader = LinearGradient(0f, 850f, 0f, 1200f, Color.rgb(40, 90, 60), Color.rgb(15, 40, 25), Shader.TileMode.CLAMP) })
        }
        File(Fotos.bilderOrdner, kurzHash(f.schluessel + ":" + f.id) + ".jpg").writeBytes(ByteArrayOutputStream().also { motiv.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray())
        val schritt = mutableIntStateOf(-1)
        regel.setContent {
            CloudThema {
                Box(Modifier.fillMaxSize().background(Farbe.grund)) {
                    when (val n = schritt.intValue) {
                        in 0..4 -> FotoBearbeitenSeite(f.schluessel, {}, startWerkzeug = n,
                            startRezept = when (n) { 2 -> FotoRezept().mit(Regler.HELLIGKEIT, 25f).mit(Regler.SAETTIGUNG, 20f); 3 -> FotoRezept(filter = "film", filterStaerke = 0.8f)
                                4 -> FotoRezept(striche = listOf(Strich(listOf(0.2f to 0.3f, 0.35f to 0.35f, 0.5f to 0.3f, 0.6f to 0.4f), 0xFFFF3B30.toInt(), 0.008f, false)),
                                    texte = listOf(Beschriftung("Sommer!", 0.5f, 0.7f, 0.08f, 0xFFFFFFFF.toInt())))
                                else -> null })
                        5 -> FotoBearbeitenSeite(f.schluessel, {}, startWerkzeug = 1, startRezept = FotoRezept(begradigen = 6f, ausschnitt = listOf(0.1f, 0.1f, 0.9f, 0.9f)))
                    }
                }
            }
        }
        for ((n, name) in listOf(0 to "130_verbessern", 1 to "131_zuschneiden", 5 to "132_begradigen", 2 to "133_anpassen", 3 to "134_filter", 4 to "135_markieren")) {
            schritt.intValue = -1; warten(600)
            schritt.intValue = n; warten(if (n == 3) 30000 else 14000); foto(name)          // Emulator rechnet ohne Grafikchip: ~8 s je Vorschau
        }
        log("Bearbeitentest zu Ende")
    }
}
