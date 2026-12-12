package de.herdenzentrale.cloud

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.random.Random

// Personen im Emulator – ohne echte Gesichter (keine Fotos von Menschen im Test): Modelle laden und rechnen,
// Ausrichten, Merkmale packen, Bündeln mit erzeugten Merkmalen, Bildschirmfoto der Personenseite mit Farbflächen.
class PersonenTest {
    @get:Rule val regel = createAndroidComposeRule<ComponentActivity>()
    private fun log(t: String) = android.util.Log.i("CloudTest", t)
    private fun pruefen(ok: Boolean, text: String) = log((if (ok) "OK " else "FALSCH ") + text)
    private fun warten(ms: Long) { val ende = System.currentTimeMillis() + ms; regel.waitUntil(ms + 5000) { System.currentTimeMillis() >= ende } }
    private fun shell(befehl: String) { InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(befehl).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
    private fun verlauf(w: Int, h: Int, a: Int, z: Int) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
        Canvas(it).drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), a, z, Shader.TileMode.CLAMP) })
    }

    @Test
    fun personen() = runBlocking<Unit> {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        shell("mkdir -p /data/local/tmp/fotos")
        var t0 = System.nanoTime()
        GesichtErkennung.laden(c)
        log("Modelle geladen in ${(System.nanoTime() - t0) / 1_000_000} ms")
        t0 = System.nanoTime()
        val keine = GesichtErkennung.finden(c, verlauf(1280, 960, 0xFF3E63DD.toInt(), 0xFFF5C26B.toInt()))
        pruefen(keine.isEmpty(), "Bild ohne Gesicht: ${keine.size} gefunden, ${(System.nanoTime() - t0) / 1_000_000} ms")

        // Merkmale: gleiches Bild → gleiches Merkmal, anderes Bild → deutlich anders
        val rnd = Random(3)
        fun rauschen() = Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888).also { b -> for (y in 0 until 112) for (x in 0 until 112) b.setPixel(x, y, 0xFF000000.toInt() or rnd.nextInt(0xFFFFFF)) }
        val a = rauschen(); val b = rauschen()
        t0 = System.nanoTime()
        val ma = GesichtErkennung.merkmal(c, a); val ma2 = GesichtErkennung.merkmal(c, a); val mb = GesichtErkennung.merkmal(c, b)
        val zeit = (System.nanoTime() - t0) / 3_000_000
        val laenge = kotlin.math.sqrt(ma.sumOf { (it * it).toDouble() })
        pruefen(ma.size == 128 && abs(laenge - 1.0) < 1e-3 && GesichtErkennung.kosinus(ma, ma2) > 0.999f,
            "SFace: 128 Zahlen, Länge ${"%.3f".format(laenge)}, gleich ${"%.4f".format(GesichtErkennung.kosinus(ma, ma2))}, anders ${"%.3f".format(GesichtErkennung.kosinus(ma, mb))}, $zeit ms je Gesicht")
        val zurueck = GesichtErkennung.entpacken(GesichtErkennung.packen(ma))
        pruefen(GesichtErkennung.kosinus(ma, zurueck) > 0.99f, "Gepackt (128 Bytes) und zurück: ${"%.4f".format(GesichtErkennung.kosinus(ma, zurueck))}")

        // Ausrichten: Merkpunkte = Vorlage → keine Änderung; doppelt so groß und verschoben → halbiert
        val vorlage = floatArrayOf(38.2946f, 51.6963f, 73.5318f, 51.5014f, 56.0252f, 71.7366f, 41.5493f, 92.3655f, 70.7299f, 92.2041f)
        val m1 = GesichtErkennung.abbildung(vorlage)
        val m2 = GesichtErkennung.abbildung(FloatArray(10) { if (it % 2 == 0) vorlage[it] * 2 + 100 else vorlage[it] * 2 + 50 })
        pruefen(abs(m1[0] - 1) < 1e-3 && abs(m1[3]) < 1e-3 && abs(m1[2]) < 1e-2 && abs(m2[0] - 0.5f) < 1e-3 && abs(m2[2] + 50) < 0.1,
            "Ausrichten: ${m1.joinToString { "%.3f".format(it) }} / ${m2.joinToString { "%.2f".format(it) }}")

        // Bündeln: zwei erzeugte „Personen“ (Grundmerkmal + leichtes Rauschen) und ein Einzelgänger
        val p1 = GesichtErkennung.normiert(FloatArray(128) { rnd.nextFloat() - 0.5f }); val p2 = GesichtErkennung.normiert(FloatArray(128) { rnd.nextFloat() - 0.5f })
        fun nah(p: FloatArray) = GesichtErkennung.normiert(FloatArray(128) { p[it] + (rnd.nextFloat() - 0.5f) * 0.06f })
        val mitten = HashMap<String, MutableList<FloatArray>>()
        val ids = (0 until 6).map { Personen.zuordnen(nah(p1), mitten) } + (0 until 4).map { Personen.zuordnen(nah(p2), mitten) } + Personen.zuordnen(GesichtErkennung.normiert(FloatArray(128) { rnd.nextFloat() - 0.5f }), mitten)
        pruefen(ids.take(6).distinct().size == 1 && ids.drop(6).take(4).distinct().size == 1 && ids.distinct().size == 3, "Bündeln: ${ids.distinct().size} Personen (${ids.groupingBy { it }.eachCount().values})")
        GesichtErkennung.freigeben()

        // Personenseite mit erzeugten Daten (Farbflächen statt Gesichtern)
        regel.runOnUiThread { Konto.laden(c); Offline.bereit(c); Bereiche.laden(c); Fotos.laden(c) }
        Fotos.warten()
        val o = FotoOrdner("0000-fotos", "Familienfotos", "/")
        val farben = listOf(0xFFE8743B to 0xFFF5C26B, 0xFF7A3E9D to 0xFFE96F8F, 0xFF2E7D4F to 0xFFA8D672, 0xFF3E63DD to 0xFF8FB4EC, 0xFFB5371F to 0xFFF5A623, 0xFF0B7A75 to 0xFF7BE0D6)
        val fotos = (0 until 12).map { i ->
            val f = Foto(o.repo, "/Kamera/IMG_p$i.jpg", "p$i", 1000, 0, zeit = FotoZeit.jetzt() - i * 86_400_000L, breite = 1200, hoehe = 900, zeitQuelle = Foto.Z_AUFNAHME, gelesen = true)
            File(Fotos.bilderOrdner, kurzHash(f.schluessel + ":" + f.id) + ".jpg").writeBytes(ByteArrayOutputStream().also {
                verlauf(1200, 900, farben[i % 6].first.toInt(), farben[i % 6].second.toInt()).compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray())
            f
        }
        val personen = listOf("pa", "pb", "pc", "pd")
        val gk = GesichterKatalog(fotos.mapIndexed { i, f -> f.schluessel to FotoGesichter(f.id, listOf(GesichtEintrag(floatArrayOf(0.35f, 0.25f, 0.25f, 0.33f), p1, personen[i % 4]))) }.toMap(), 1)
        regel.runOnUiThread {
            Fotos.ordner.toList().forEach { Fotos.ordnerEntfernen(it) }; Fotos.ordnerHinzufuegen(o)
            Fotos.katalogSetzen(FotoKatalog(o, fotos, emptyMap(), null, System.currentTimeMillis(), true))
            Fotos.datenSetzen(o, FotoDaten(personen = mapOf("pa" to FotoPerson("pa", "Anna"), "pb" to FotoPerson("pb", "Ben"), "pd" to FotoPerson("pd", zu = "pa"))))
            Personen.kataloge[o.schluessel] = gk
        }
        warten(500)
        val g = Personen.gruppen()
        pruefen(g.size == 3 && g.first { it.person.id == "pa" }.fotos.size == 6, "Gruppen: ${g.map { "${it.person.name.ifEmpty { "?" }} ${it.fotos.size}" }} (pd → Anna zusammengeführt)")
        pruefen(FotoSuche.suchen("anna").size == 6, "Suche nach Namen: ${FotoSuche.suchen("anna").size}")
        regel.setContent { CloudThema { Box(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding()) { FotoPersonenSeite({}, {}) } } }
        warten(4000); shell("screencap -p /data/local/tmp/fotos/140_personen.png"); log("Foto 140_personen")
        log("Personentest zu Ende")
    }
}
