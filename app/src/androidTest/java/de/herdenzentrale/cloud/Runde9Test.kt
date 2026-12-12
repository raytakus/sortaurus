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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

// Runde 9: Zoom (Finger nacheinander heben), AVI mit AC3 (zwei Tonspuren) und MP3-VBR, Ordnerauswahl (Start im Ordner,
// Pfadleiste, Zuletzt benutzt), Teilen-Ziel, Impressions (Stile, Collagen, Ragtimes weg), Einführung und Bereichstipps,
// Album „Bearbeitet“-Filter. Nur erzeugte Bilder und Probefilme.
class Runde9Test {
    @get:Rule val regel = createAndroidComposeRule<ComponentActivity>()
    private fun log(t: String) = android.util.Log.i("CloudTest", t)
    private fun pruefen(ok: Boolean, text: String) = log((if (ok) "OK " else "FALSCH ") + text)
    private fun warten(ms: Long) { val ende = System.currentTimeMillis() + ms; regel.waitUntil(ms + 5000) { System.currentTimeMillis() >= ende } }
    private fun shell(befehl: String) { InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(befehl).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
    private fun foto(name: String) { warten(1500); shell("screencap -p /data/local/tmp/fotos/$name.png"); log("Foto $name") }
    private fun da(text: String) = runCatching { regel.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
    private fun erreichbar(adresse: String) = runCatching {
        (URL(adresse).openConnection() as HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 8000 }.let { it.responseCode; it.disconnect(); true }
    }.getOrDefault(false)
    private fun bild(a: Int, z: Int, w: Int = 1200, h: Int = 900): ByteArray {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(b)
        cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), a, z, Shader.TileMode.CLAMP) })
        cv.drawCircle(w * 0.5f, h * 0.4f, h * 0.2f, Paint().apply { color = 0x66FFFFFF })
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
    }

    // Film abspielen wie im Player (unsere Extraktoren + Renderer); Ergebnis: Fehler oder erreichte Stelle
    private fun abspielen(c: android.content.Context, f: File, ms: Long): Pair<PlaybackException?, Long> {
        var fehler: PlaybackException? = null
        lateinit var p: ExoPlayer
        regel.runOnUiThread {
            p = ExoPlayer.Builder(c, SortaurusRenderers(c).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON))
                .setMediaSourceFactory(DefaultMediaSourceFactory(c, SortaurusExtraktoren())).build()
            p.addListener(object : Player.Listener { override fun onPlayerError(error: PlaybackException) { fehler = error } })
            p.volume = 0f
            p.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(f))); p.prepare(); p.play()
        }
        warten(ms)
        var stelle = 0L; var ton = ""
        regel.runOnUiThread { stelle = p.currentPosition; ton = "${p.audioFormat?.sampleMimeType} ${p.audioFormat?.sampleRate}"; p.release() }
        log("Film ${f.name}: Stelle $stelle ms, Ton $ton, Fehler ${fehler?.errorCodeName}")
        return fehler to stelle
    }

    @Test
    fun runde9() = runBlocking<Unit> {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        shell("mkdir -p /data/local/tmp/fotos"); shell("cmd statusbar collapse")
        regel.runOnUiThread { Konto.laden(c); Offline.bereit(c); Bereiche.laden(c); Fotos.laden(c); Ansichten.laden(c); MedienAnsichten.laden(c); Impressions.laden(c); Sammlungen.laden(c); Konten.laden(c) }
        Fotos.warten()
        Konten.liste.toList().forEach { Konten.entfernen(it.id) }
        if (!erreichbar("http://10.0.2.2:8090/")) { log("FALSCH WebDAV-Testserver nicht erreichbar"); return@runBlocking }
        val dav = FremdKonto(FremdKonto.neueId(Anbieter.WEBDAV), Anbieter.WEBDAV, "Box", "http://10.0.2.2:8090", "probe")
        Konten.hinzufuegen(dav, "probe-Passwort-123")
        Clouds.alleLaden()
        val repo = Clouds.stand[dav.id]?.bibs?.firstOrNull()?.id ?: run { log("FALSCH WebDAV ohne Ablage"); return@runBlocking }
        val bib = Clouds.stand[dav.id]!!.bibs!!.first()

        // ── 1. Filme: AC3 mit zwei Tonspuren, MP3 mit wechselnder Bitrate, dazu die alten Probefilme ──
        for (n in listOf("ac3-probe.avi", "vbr-probe.avi", "xvid-probe.avi")) {
            val f = File(c.cacheDir, n)
            runCatching { Api.herunterladen(repo, "/Filme/$n", f) }.onFailure { log("FALSCH Probefilm $n: $it"); continue }
            val (fehler, stelle) = abspielen(c, f, 5000)
            pruefen(fehler == null && stelle > 2500, "$n spielt (Stelle $stelle ms, Fehler ${fehler?.errorCodeName})")
        }
        // Filmdiagnose: Bericht landet in der Cloud
        val diag = runCatching { diagnoseSpeichern(VideoDatei(repo, "/Filme/ac3-probe.avi", "x", 1, 0), "Probe-Bericht") }
        pruefen(diag.isSuccess && Api.ordner(repo, "/.sortaurus/diagnose").any { it.name.startsWith("ac3-probe") }, "Filmdiagnose gespeichert: ${diag.getOrNull() ?: diag.exceptionOrNull()}")

        // ── 2. Impressions: keine Ragtimes mehr, alte Wahl wird Schubert, Stil passend zur Musik ──
        pruefen(ImpressionMusik.stuecke.none { it.id == "peacherine" || it.id == "pineapple" }, "Ragtimes entfernt: ${ImpressionMusik.stuecke.map { it.id }}")
        pruefen(ImpressionMusik.von("peacherine")?.id == "schubert", "Alte Ragtime-Impressions bekommen Schubert")
        pruefen(ImpressionMusik.stuecke.all { it.bpm in 60..160 }, "Jedes Stück hat einen Takt: ${ImpressionMusik.stuecke.map { "${it.id} ${it.bpm}" }}")

        // ── 3. Ordnerauswahl: Pfadtext und Zuletzt benutzt ──
        val tief = Ablage(repo, bib.name, "/Filme")
        pruefen(pfadText(tief).endsWith("Filme") && pfadText(tief).startsWith("Box"), "Pfadtext: ${pfadText(tief)}")
        Ablagen.zuletzt.clear(); Ablagen.zuletzt += tief

        // ── 4. Einführung zeigen lassen (am Ende sicher wieder aus – sonst verdecken Tour/Tipps die folgenden Tests) ──
        Einfuehrung.imTestZeigen = true; Einfuehrung.alleZuruecksetzen(); Einfuehrung.tourJetzt.value = false
        try {

        val bildDatei = File(c.cacheDir, "zoom9.jpg").apply { writeBytes(bild(0xFF2E7D4F.toInt(), 0xFFA8D672.toInt(), 3000, 2000)) }
        val schritt = mutableIntStateOf(0)
        regel.setContent {
            CloudThema {
                Box(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding()) {
                    when (schritt.intValue) {
                        0 -> EinfuehrungTour { schritt.intValue = 1 }
                        1 -> Box(Modifier.fillMaxSize()) { BereichTipps("FOTOS", Modifier.align(Alignment.BottomCenter)) }
                        2 -> OrdnerWaehler("Kopieren nach", tief, {}, verb = "kopieren") {}
                        3 -> OrdnerWaehler("Wohin damit?", null, {}) {}
                        else -> BetrachterSeite(Quelle.Lokal(bildDatei), "Probe", {}, {}) {}
                    }
                }
            }
        }
        warten(1200)
        pruefen(da("Willkommen bei Sortaurus"), "Tour: erste Seite")
        foto("r9-tour")
        repeat(3) { regel.onAllNodesWithText("Weiter").onFirst().performClick(); warten(500) }
        pruefen(da("Los geht's"), "Tour: letzte Seite mit „Los geht's“")
        regel.onAllNodesWithText("Los geht's").onFirst().performClick(); warten(800)
        pruefen(schritt.intValue == 1 && Einfuehrung.gesehen("tour"), "Tour beendet und gemerkt")
        warten(800)
        pruefen(da("Fotoordner wählen") && da("Tipp 1 von"), "Bereichstipp Fotos sichtbar")
        foto("r9-tipp")
        regel.onAllNodesWithText("Später").onFirst().performClick(); warten(600)
        pruefen(Einfuehrung.gesehen("FOTOS") && !da("Tipp 1 von"), "Bereichstipp weg und gemerkt")

        schritt.intValue = 2; warten(2500)
        pruefen(da("Clouds") && da("Box") && da("Filme"), "Auswahl startet im Ordner „Filme“ mit Pfadleiste")
        pruefen(da("In „Filme“ kopieren"), "Knopf nennt das Ziel")
        foto("r9-waehler-start")
        regel.onAllNodesWithText("Clouds").onFirst().performClick(); warten(1500)
        pruefen(da("Zuletzt benutzt"), "Cloud-Ebene zeigt „Zuletzt benutzt“")
        foto("r9-waehler-oben")

        // ── 5. Zoom: zwei Finger auf, nacheinander heben – das Bild muss bleiben ──
        schritt.intValue = 4; warten(2500)
        foto("r9-zoom-vor")
        regel.onRoot().performTouchInput {
            val m = center
            down(0, m - Offset(60f, 0f)); down(1, m + Offset(60f, 0f))
            repeat(10) { i -> moveTo(0, m - Offset(60f + i * 25f, 0f)); moveTo(1, m + Offset(60f + i * 25f, 0f)) }
            up(0)                         // erster Finger
            moveTo(1, m + Offset(300f, 40f))
            up(1)                         // zweiter Finger – hier verschwand das Bild
        }
        warten(800)
        foto("r9-zoom-nach")
        log("Zoom-Probe: Bildschirmfotos r9-zoom-vor/-nach vergleichen (Bild muss sichtbar bleiben)")
        } finally { Einfuehrung.imTestZeigen = false; Ablagen.zuletzt.removeAll { it.pfad == "/Filme" } }
    }
}
