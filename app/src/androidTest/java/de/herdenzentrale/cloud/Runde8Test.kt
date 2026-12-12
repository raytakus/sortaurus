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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.PlayerView
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

// Runde 8: Abzeichen + Aufklappen, Anpinnen (Leiste/Lasche), Favoriten, Sammlungen (Ansichten, mehrere Kategorien, Einklappen,
// Suche, Kurz-Fenster), Neuigkeiten, Bildbearbeitung für jede Bilddatei, Zoom im Bildbetrachter – und der eigene
// FFmpeg-Decoder für XviD/DivX (Probefilme liegen im WebDAV-Testordner). Nur erzeugte Bilder, keine echten Fotos.
class Runde8Test {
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
        cv.drawCircle(w * 0.7f, h * 0.35f, h * 0.22f, Paint().apply { color = 0x55FFFFFF })
        for (i in 0..8) cv.drawRect(i * w / 9f, h * 0.8f, i * w / 9f + 20, h * 0.95f, Paint().apply { color = 0xAAFFFFFF.toInt() })
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
    }

    @Test
    fun runde8() = runBlocking<Unit> {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        shell("mkdir -p /data/local/tmp/fotos"); shell("cmd statusbar collapse")
        regel.runOnUiThread { Konto.laden(c); Offline.bereit(c); Bereiche.laden(c); Fotos.laden(c); Ansichten.laden(c); MedienAnsichten.laden(c); Impressions.laden(c); Sammlungen.laden(c) }
        Fotos.warten()
        Konten.liste.toList().forEach { Konten.entfernen(it.id) }
        if (!erreichbar("http://10.0.2.2:8090/")) { log("FALSCH WebDAV-Testserver nicht erreichbar"); return@runBlocking }
        val dav = FremdKonto(FremdKonto.neueId(Anbieter.WEBDAV), Anbieter.WEBDAV, "Box", "http://10.0.2.2:8090", "probe")
        Konten.hinzufuegen(dav, "probe-Passwort-123")
        Clouds.alleLaden()
        val repo = Clouds.stand[dav.id]?.bibs?.firstOrNull()?.id ?: run { log("FALSCH WebDAV ohne Ablage"); return@runBlocking }
        val bib = Clouds.stand[dav.id]!!.bibs!!.first()

        // ── 1. Neuigkeiten ──
        val neu = Neuigkeiten.laden(c)
        pruefen(neu.isNotEmpty() && neu.all { it.punkte.isNotEmpty() } && (neu.firstOrNull { it.titel == "Runde 8" }?.punkte?.size ?: 0) >= 5, "Neuigkeiten in der App: ${neu.map { "${it.titel} (${it.punkte.size})" }}")

        // ── 2. Eigener MPEG-4-Decoder ──
        pruefen(FfmpegVideoDekoder.kann(MimeTypes.VIDEO_MP4V), "FFmpeg kann MPEG-4 (XviD/DivX)")
        val filme = listOf("xvid-probe.avi", "divx-probe.avi").map { n ->
            File(c.cacheDir, n).also { f -> runCatching { Api.herunterladen(repo, "/Filme/$n", f) }.onFailure { log("FALSCH Probefilm $n: $it") } }
        }

        // ── 3. Sammlung „Screenshots“ mit mehreren Kategorien je Eintrag ──
        val sOrdner = "/Sammlung-Probe-${System.currentTimeMillis() % 100000}"
        Api.ordnerAnlegen(repo, sOrdner)
        Api.bytesSpeichern(repo, sOrdner, "Screenshot_1.jpg", bild(0xFF3E63DD.toInt(), 0xFF8FB4EC.toInt(), 720, 1280))
        Api.bytesSpeichern(repo, sOrdner, "Screenshot_2.jpg", bild(0xFF7A3E9D.toInt(), 0xFFE96F8F.toInt(), 720, 1280))
        val v = Sammlungen.anlegen(Ablage(repo, bib.name, sOrdner), false, Vorlagen.von("screenshots").def())
        Sammlungen.aktualisieren(v)
        val s = Sammlungen.inhalt[v.schluessel]!!
        val kat = s.def.felder.first { it.typ == FeldTyp.KATEGORIE }
        val e1 = s.eintraege.first { it.pfad == "/Screenshot_1.jpg" }
        Sammlungen.eintragSpeichern(v, e1.copy(titel = "Fahrplan Zingst", werte = e1.werte + (kat.id to "Reise, Merken")))
        val e2 = s.eintraege.first { it.pfad == "/Screenshot_2.jpg" }
        Sammlungen.eintragSpeichern(v, e2.copy(titel = "Einkaufsliste", werte = e2.werte + (kat.id to "Einkaufen")))
        pruefen(Vorlagen.alle.any { it.id == "screenshots" }, "Vorlage „Screenshots“ vorhanden")
        Standardordner.setzen("sammlungen", Ablage(repo, bib.name, "/Sammlungen"))
        pruefen(Standardordner.vorschlag("sammlungen", "Meine Rezepte")?.pfad == "/Sammlungen/Meine Rezepte", "Standardordner: Vorschlag ${Standardordner.vorschlag("sammlungen", "Meine Rezepte")?.pfad}")

        // ── 4. Anpinnen und Favoriten ──
        Schnellzugriff.pinsSetzen(emptyList()); Schnellzugriff.favoritenSetzen(emptyList()); Schnellzugriff.sammlungsPinsSetzen(emptyList())
        Schnellzugriff.pinUmschalten(Merkpunkt(repo, bib.name, "/Filme", true, "Filme"))
        Schnellzugriff.pinUmschalten(Merkpunkt(repo, bib.name, sOrdner, true, "Sammlung"))
        Schnellzugriff.sammlungsPinUmschalten(v.id)
        Schnellzugriff.favoritUmschalten(Merkpunkt(repo, bib.name, "/Filme/xvid-probe.avi", false, "xvid-probe.avi"))
        Schnellzugriff.wegSetzen("dateien", false)
        pruefen(Schnellzugriff.pins().size == 2 && Schnellzugriff.favoriten().size == 1, "Angepinnt: ${Schnellzugriff.pins().map { it.titel }}, Favoriten: ${Schnellzugriff.favoriten().map { it.titel }}")
        Clouds.aufklappen(dav.id, true)

        // Spieler für den Decoder-Test
        val dekoderName = mutableStateOf("")
        var fehler: PlaybackException? = null
        lateinit var spieler: ExoPlayer
        regel.runOnUiThread {
            spieler = ExoPlayer.Builder(c, SortaurusRenderers(c).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)).build()
            spieler.addAnalyticsListener(object : AnalyticsListener {
                override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) { dekoderName.value = decoderName }
            })
            spieler.addListener(object : Player.Listener { override fun onPlayerError(error: PlaybackException) { fehler = error } })
        }

        val bildDatei = File(c.cacheDir, "zoom-probe.jpg").apply { writeBytes(bild(0xFF2E7D4F.toInt(), 0xFFA8D672.toInt(), 3000, 2000)) }
        val loseK = LoseFotos.merken(repo, "$sOrdner/Screenshot_1.jpg", Api.ordner(repo, sOrdner).first { it.name == "Screenshot_1.jpg" })
        val schritt = mutableIntStateOf(0)
        regel.setContent {
            CloudThema {
                Box(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding()) {
                    when (schritt.intValue) {
                        0 -> StartSeite("Internet", {}, {}, {}) {}
                        1 -> FavoritenSeite({}) {}
                        2 -> SammlungUebersicht(v.id, {}, {})
                        3 -> SammlungStart {}
                        4 -> KurzEintragFenster(v.id, e2.id, {}) {}
                        5 -> NeuigkeitenBlatt(neu, "1.0.99", true) {}
                        6 -> BetrachterSeite(Quelle.Lokal(bildDatei), "Probe", {}, {}) {}
                        7 -> AndroidView({ PlayerView(it).apply { player = spieler; useController = false } }, Modifier.fillMaxSize())
                        8 -> FotoBearbeitenSeite(loseK, {})
                    }
                }
            }
        }
        warten(4000)
        pruefen(da("Filme"), "Dateien: aufgeklappte Cloud mit „Filme“ (Leiste „Angepinnt“ liegt seit Runde 9 im Hauptteil, Runde9-Logik)")
        foto("800_start_angepinnt")
        Schnellzugriff.wegSetzen("dateien", true); warten(1200)
        pruefen(!da("Angepinnt"), "Leiste nach links weggeschoben – nur die Lasche bleibt")
        foto("801_start_lasche")
        runCatching { regel.onAllNodesWithText("Angepinnt zeigen", useUnmergedTree = true).fetchSemanticsNodes() }
        Schnellzugriff.wegSetzen("dateien", false)
        schritt.intValue = 1; warten(1500)
        pruefen(da("xvid-probe.avi"), "Favoriten zeigen die Datei")
        foto("802_favoriten")
        schritt.intValue = 2; warten(4000)
        Merker.setzen("sammlung-sicht:${v.id}", "LISTE"); warten(800)
        pruefen(da("Reise · ") && da("Merken · ") && da("Einkaufen · "), "Sammlung: Eintrag in zwei Kategorien gruppiert")
        pruefen(da("Merken · 1") && da("Reise · 1") && da("Einkaufen · 1"), "„Fahrplan Zingst“ zählt in „Merken“ und „Reise“")
        foto("803_sammlung_liste")
        Merker.umschalten("sammlung-zu:${v.id}", "Reise"); Merker.umschalten("sammlung-zu:${v.id}", "Merken"); warten(800)
        pruefen(!da("Fahrplan Zingst"), "Kategorien eingeklappt")
        foto("804_sammlung_zugeklappt")
        Merker.mengeSetzen("sammlung-zu:${v.id}", emptySet())
        for (sicht in listOf("GALERIE", "MINIATUR", "DETAILS")) { Merker.setzen("sammlung-sicht:${v.id}", sicht); warten(1200); foto("805_sammlung_${sicht.lowercase()}") }
        schritt.intValue = 3; warten(2500)
        foto("806_sammlungen_start")
        runCatching { regel.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Einkauf") }.onFailure { log("FALSCH Suche tippen: ${it.message}") }
        warten(1200)
        pruefen(da("Einkaufsliste"), "Suche über alle Sammlungen findet den Eintrag")
        foto("807_sammlungen_suche")
        schritt.intValue = 4; warten(1500)
        pruefen(da("Screenshot ergänzen") && da("Kategorie"), "Kurz-Fenster fragt die Felder der Sammlung ab")
        foto("808_kurzfenster")
        schritt.intValue = 5; warten(1200); foto("809_neuigkeiten")

        // Zoom: zwei Finger aufziehen, dann mit einem Finger verschieben – das Bild muss bleiben
        schritt.intValue = 6; warten(2500); foto("810_bild")
        runCatching {
            regel.onRoot().performTouchInput {
                pinch(center - Offset(60f, 0f), center - Offset(300f, 0f), center + Offset(60f, 0f), center + Offset(300f, 0f), durationMillis = 400)
            }
        }.onFailure { log("FALSCH Zoom-Geste: ${it.message}") }
        warten(800); foto("811_bild_gezoomt")
        runCatching { regel.onRoot().performTouchInput { swipe(center, center + Offset(250f, 120f), 400) } }.onFailure { log("FALSCH Verschieben: ${it.message}") }
        warten(1200); foto("812_bild_verschoben")
        runCatching { regel.onRoot().performTouchInput { swipe(center, center - Offset(400f, 200f), 400) } }
        warten(1200); foto("813_bild_verschoben2")

        // Filme abspielen
        schritt.intValue = 7; warten(500)
        for (f in filme.filter { it.length() > 10_000 }) {
            fehler = null; dekoderName.value = ""
            regel.runOnUiThread { spieler.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(f))); spieler.prepare(); spieler.play() }
            warten(6000)
            var lage = ""; var gezeigt = 0; var verworfen = 0; var stand = 0L; var mime = ""
            regel.runOnUiThread {
                stand = spieler.currentPosition; lage = spieler.playbackState.toString(); mime = spieler.videoFormat?.sampleMimeType ?: "?"
                spieler.videoDecoderCounters?.let { gezeigt = it.renderedOutputBufferCount; verworfen = it.droppedBufferCount }
            }
            pruefen(fehler == null && stand > 3000 && gezeigt > 60 && dekoderName.value.contains("sortaurus"),
                "${f.name}: $mime über „${dekoderName.value}“, Stand $stand ms, $gezeigt Bilder gezeigt, $verworfen verworfen, Fehler ${fehler?.errorCodeName}")
            foto("814_film_${f.nameWithoutExtension}")
            regel.runOnUiThread { spieler.stop() }
        }
        regel.runOnUiThread { spieler.release() }

        // Bildbearbeitung für eine Bilddatei außerhalb der Fotoordner
        schritt.intValue = 8; warten(5000)
        pruefen(da("Verbessern") || da("Zuschneiden"), "Bildbearbeitung öffnet sich für eine beliebige Bilddatei")
        foto("815_bild_bearbeiten")

        // Aufräumen
        runCatching { Api.loeschen(repo, sOrdner) }
        Sammlungen.verweise.filter { it.pfad == sOrdner }.forEach { runCatching { Sammlungen.entfernen(it) } }
        Schnellzugriff.pinsSetzen(emptyList()); Schnellzugriff.favoritenSetzen(emptyList()); Schnellzugriff.sammlungsPinsSetzen(emptyList())
        Konten.liste.toList().forEach { Konten.entfernen(it.id) }
        log("Runde-8-Test zu Ende")
    }
}
