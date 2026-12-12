package de.herdenzentrale.cloud

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.MediaItem
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Calendar

// Videobereich im Emulator: erfundene Filme, Serien und Erinnerungen (Bilder sind erzeugte Farbflächen, keine echten Fotos),
// Bildschirmfotos nach /data/local/tmp/fotos, Namensregeln im Log (Tag CloudTest), dazu echte Wiedergabe eines erzeugten Videos.
class VideoTest {
    @get:Rule val regel = createAndroidComposeRule<ComponentActivity>()

    private fun log(t: String) = android.util.Log.i("CloudTest", t)
    private fun warten(ms: Long) { val ende = System.currentTimeMillis() + ms; regel.waitUntil(ms + 5000) { System.currentTimeMillis() >= ende } }
    private fun shell(befehl: String) {
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(befehl).use { pfd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).readBytes()
        }
    }
    private fun foto(name: String) { warten(1500); shell("screencap -p /data/local/tmp/fotos/$name.png"); log("Foto $name") }

    // Farbverlauf mit großer Schrift – Ersatz für Poster, Hintergründe und Standbilder
    private fun bild(b: Int, h: Int, a: Long, z: Long, text: String = ""): Bitmap {
        val bmp = Bitmap.createBitmap(b, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        cv.drawRect(0f, 0f, b.toFloat(), h.toFloat(), Paint().apply { shader = LinearGradient(0f, 0f, b.toFloat(), h.toFloat(), a.toInt(), z.toInt(), Shader.TileMode.CLAMP) })
        cv.drawCircle(b * 0.7f, h * 0.35f, h * 0.22f, Paint().apply { color = 0x33FFFFFF })
        if (text.isNotEmpty()) cv.drawText(text, b * 0.08f, h * 0.55f, Paint().apply { color = 0xCCFFFFFF.toInt(); textSize = h * 0.11f; isFakeBoldText = true; isAntiAlias = true })
        return bmp
    }
    private fun ablegen(name: String, bmp: Bitmap): String { val k = kurzHash("test:$name"); VideoEinlesen.bildSpeichern(bmp, k, bmp.width); return k }

    @Test
    fun videos() {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        shell("mkdir -p /data/local/tmp/fotos")
        shell("settings put global hide_error_dialogs 1")
        regel.runOnUiThread { Konto.laden(c); Videos.laden(c); Offline.bereit(c) }
        // Automatische TMDB-Ergänzung aus: sonst holt die App mitten im Test echte Daten für die erfundenen Filme
        // (Poster, Hintergründe, Darsteller) und verändert die Beispiele; die Suche von Hand wird unten eigens geprüft
        Videos.einstellungSetzen("tmdb", false)

        // 1. Namensregeln
        listOf(
            "/Der Name der Rose (1986)/Der.Name.der.Rose.1986.German.1080p.BluRay.x264.mkv" to Triple(false, "Der Name der Rose", 1986),
            "/Blade.Runner.2049.2017.2160p.UHD.HDR.mkv" to Triple(false, "Blade Runner 2049", 2017),
            "/1917 (2019).mp4" to Triple(false, "1917", 2019),
            "/Filme/Inception (2010)/movie.mkv" to Triple(false, "Inception", 2010),
            "/Breaking Bad/Staffel 1/Breaking.Bad.S01E02.Die.Katze.ist.im.Sack.mkv" to Triple(true, "Breaking Bad", 0),
            "/Serien/Dark/S02E05 - Verloren.mkv" to Triple(true, "Dark", 0),
            "/Die Sendung mit der Maus/Staffel 3/04 - Kuchen.mp4" to Triple(true, "Die Sendung mit der Maus", 0),
            "/Mr. Robot (2015)/Season 1/Mr.Robot.1x03.mkv" to Triple(true, "Mr. Robot", 0),
        ).forEach { (pfad, soll) ->
            val e = Namen.erkennen(pfad)
            val ok = e.serie == soll.first && norm(e.titel) == norm(soll.second) && (soll.third == 0 || e.jahr == soll.third)
            log((if (ok) "OK " else "FALSCH ") + "Namen.erkennen($pfad) = ${if (e.serie) "Serie" else "Film"} „${e.titel}“ ${e.jahr} S${e.staffel}F${e.folge}")
        }
        log((if (VideoEinlesen.datumAusName("VID_20250712_143012.mp4") > 0) "OK " else "FALSCH ") + "datumAusName")

        log("Abschnitt 2: Beispielkatalog und Oberfläche")
        // 2. Beispielkatalog
        val jetzt = System.currentTimeMillis() / 1000
        val tag = 86_400L
        val kino = VideoOrdner("r1", "Filme", "/Filme", Bereich.KINO)
        val fam = VideoOrdner("r2", "Familie", "/Videos", Bereich.ERINNERUNGEN)
        val farben = listOf(0xFF1D2B64 to 0xFFF8CDDA, 0xFF0F2027 to 0xFF2C5364, 0xFF42275A to 0xFF734B6D, 0xFFB24592 to 0xFFF15F79, 0xFF136A8A to 0xFF267871,
            0xFF4B1248 to 0xFFF0C27B, 0xFF283048 to 0xFF859398)
        val filme = listOf(
            Triple("Nordlicht", 2021, listOf("Drama", "Abenteuer")), Triple("Sternenfahrer", 2018, listOf("Science-Fiction", "Abenteuer")),
            Triple("Sternenfahrer II", 2022, listOf("Science-Fiction", "Action")), Triple("Der kleine Leuchtturm", 2020, listOf("Familie", "Animation")),
            Triple("Stille Wasser", 2019, listOf("Thriller", "Drama")),
        )
        val dateien = ArrayList<VideoDatei>()
        val werke = HashMap<String, Werk>()
        filme.forEachIndexed { i, (titel, jahr, genres) ->
            val (a, z) = farben[i]
            val pfad = "/Filme/$titel ($jahr)/$titel ($jahr).mkv"
            val standbild = ablegen("frame$i", bild(960, 540, z, a, titel))
            dateien += VideoDatei("r1", pfad, "id$i", 4_000_000_000L + i * 300_000_000L, jetzt - i * 3 * tag, 6_600_000L + i * 300_000, if (i == 0) 3840 else 1920,
                if (i == 0) 1600 else 800, 0, if (i == 0) "HEVC" else "H.264", i == 0,
                listOf(Spur("a", "de", "DTS", 6), Spur("a", "en", "Dolby Digital", 6), Spur("u", "de", "SRT", 0, "Erzwungen")), emptyList(), bild = standbild, gelesen = true)
            val key = Namen.erkennen(pfad.removePrefix("/Filme")).werkSchluessel
            werke[key] = Werk(key, false, titel, jahr, tmdb = 100 + i, inhalt = "Eine erfundene Geschichte für den Test: $titel erzählt von Mut, Freundschaft und einem langen Weg nach Hause.",
                slogan = if (i == 0) "Manche Lichter leuchten nur einmal." else "", poster = ablegen("poster$i", bild(500, 750, a, z, titel.take(10))),
                hintergrund = ablegen("hg$i", bild(1280, 720, a, z)), genres = genres, fsk = if (i == 3) 0 else 12, bewertung = 7.1 + i * 0.3, laufzeit = 110 + i * 5,
                besetzung = (1..5).map { p -> Person("Person $p", "Rolle $p", ablegen("person$p", bild(185, 278, farben[p % 7].first, farben[p % 7].second))) },
                regie = "Erfundene Regie", reihe = if (titel.startsWith("Sternenfahrer")) "Sternenfahrer" else "", reiheId = 9)
        }
        // Serie mit zwei Staffeln
        val serie = "Küstenwache Nord"
        val folgen = listOf(1 to 1, 1 to 2, 1 to 3, 2 to 1, 2 to 2)
        val staffeln = HashMap<Int, StaffelInfo>()
        folgen.forEachIndexed { i, (st, nr) ->
            val pfad = "/Filme/$serie/Staffel $st/$serie S0${st}E0$nr.mkv"
            dateien += VideoDatei("r1", pfad, "s$i", 900_000_000L, jetzt - tag * (10 - i), 2_700_000L, 1920, 1080, 0, "H.264", false, listOf(Spur("a", "de", "AAC", 2)), emptyList(), gelesen = true)
            val info = FolgeInfo("Folge $nr der Staffel $st", "Die Crew muss bei Sturm auslaufen – eine erfundene Inhaltsangabe für den Test.", ablegen("still$i", bild(480, 270, farben[(i + 2) % 7].first, farben[(i + 2) % 7].second, "S${st}F$nr")), 45)
            staffeln[st] = StaffelInfo("Staffel $st", null, (staffeln[st]?.folgen ?: emptyMap()) + (nr to info))
        }
        val sKey = "s:" + norm(serie)
        werke[sKey] = Werk(sKey, true, serie, 2023, tmdb = 900, inhalt = "Erfundene Serie über eine Rettungsstation an der Küste.", poster = ablegen("sposter", bild(500, 750, 0xFF0B486B, 0xFFF56217, "Küste")),
            hintergrund = ablegen("shg", bild(1280, 720, 0xFF0B486B, 0xFFF56217)), genres = listOf("Drama", "Action"), fsk = 12, bewertung = 8.0, staffeln = staffeln)
        Videos.ordnerHinzufuegen(kino)
        Videos.katalogSetzen(VideoKatalog(kino, dateien, werke, emptyMap(), emptyMap(), emptyMap(), null, System.currentTimeMillis(), true))

        // Erinnerungen: ein benannter Ordner, ein Kamera-Ordner mit zwei Zeiträumen
        val clips = ArrayList<VideoDatei>()
        fun clip(ordner: String, name: String, ms: Long, ort: String?, i: Int, hochkant: Boolean = false) {
            val (a, z) = farben[i % 7]
            clips += VideoDatei("r2", "/Videos/$ordner/$name", "c$i", 80_000_000, ms / 1000, 25_000L + i * 4000, if (hochkant) 1080 else 1920, if (hochkant) 1920 else 1080,
                0, "HEVC", false, emptyList(), emptyList(), aufgenommen = ms, ort = ort, bild = ablegen("clip$i", bild(960, 540, a, z, name.take(12))), bildWert = 50 + i, gelesen = true)
        }
        val k = Calendar.getInstance()
        k.set(2025, 6, 12, 15, 0); val ostsee = k.timeInMillis
        listOf(0, 1, 1, 2, 4).forEachIndexed { i, t -> clip("Sommer an der Ostsee 2025", "VID_2025071${2 + t}_15$i.mp4", ostsee + t * 86_400_000L + i * 3_600_000L, "Zingst", i, i == 2) }
        k.set(2024, 11, 24, 18, 0); val weihnacht = k.timeInMillis
        (0..2).forEach { i -> clip("Kamera", "PXL_20241224_18$i.mp4", weihnacht + i * 1_800_000L, "Berlin", 10 + i) }
        val heute = Calendar.getInstance(); heute.add(Calendar.YEAR, -2)
        (0..1).forEach { i -> clip("Kamera", "PXL_damals_$i.mp4", heute.timeInMillis + i * 600_000L, "Hamburg", 20 + i) }
        Videos.ordnerHinzufuegen(fam)
        Videos.katalogSetzen(VideoKatalog(fam, clips, emptyMap(), emptyMap(), emptyMap(), emptyMap(), null, System.currentTimeMillis(), true))

        // Angeschaut: Film 2 zur Hälfte, Serie Folge 1 gesehen, Folge 2 angefangen
        val b = Videos.bib
        log("Bibliothek: ${b.filme.size} Filme, ${b.serien.size} Serien, ${b.ereignisse.size} Ereignisse: " + b.ereignisse.joinToString { "„${it.titel}“ (${it.clips.size})" })
        log((if (b.filme.size == 5 && b.serien.size == 1 && b.serien[0].folgen.size == 5 && b.ereignisse.size == 3) "OK " else "FALSCH ") + "Bibliothek gebaut")
        b.filmNach.values.firstOrNull { it.werk.titel == "Sternenfahrer" }?.let { VideoNutzer.stelle(it.datei, it.werk.schluessel, 3_000_000, it.datei.dauer) }
        b.serien[0].let { s -> VideoNutzer.gesehenSetzen(listOf(s.folgen[0].datei), true); VideoNutzer.stelle(s.folgen[1].datei, s.werk.schluessel, 1_200_000, 2_700_000) }

        val schritt = mutableIntStateOf(0)
        regel.setContent {
            CloudThema {
                Box(Modifier.fillMaxSize().background(Farbe.grund)) {
                    when (schritt.intValue) {
                        0 -> Column(Modifier.fillMaxSize()) { Box(Modifier.weight(1f)) { VideoStart {} }; UntereLeiste(Reiter.VIDEOS) {} }
                        1 -> FilmSeite(b.filme.first { it.werk.titel == "Nordlicht" }.werk.schluessel, {}, {})
                        2 -> SerieSeite(sKey, {}, {})
                        3 -> EreignisSeite(b.ereignisse.first { it.titel.startsWith("Sommer") }.id, {}, {})
                        4 -> VideoEinstellungen({}, {})
                        5 -> VideoListe("reihe:Sternenfahrer", "Sternenfahrer", {}, {})
                        6 -> InfoSucheSeite(b.filme.first { it.werk.titel == "Nordlicht" }.werk.schluessel, false) {}
                        7 -> InfoBearbeitenSeite(b.filme.first { it.werk.titel == "Nordlicht" }.werk.schluessel, false) {}
                        8 -> FilmSeite(b.filme.first { it.werk.titel == "Nordlicht" }.werk.schluessel, {}, {})
                    }
                }
            }
        }
        Thema.wahl.value = Erscheinung.DUNKEL
        Videos.bereichSetzen(Bereich.KINO)
        val ma = c.resources.displayMetrics
        val (sw, sh) = ma.widthPixels to ma.heightPixels
        fun hoch() = shell("input swipe ${sw / 2} ${sh * 4 / 5} ${sw / 2} ${sh / 5} 500")
        warten(4000); foto("50_kino_start_dunkel")
        hoch(); foto("51_kino_start_gescrollt")
        hoch(); foto("51b_kino_start_weiter")
        Thema.wahl.value = Erscheinung.HELL
        schritt.intValue = 5; warten(300); schritt.intValue = 0; warten(800); foto("52_kino_start_hell")
        Thema.wahl.value = Erscheinung.DUNKEL
        schritt.intValue = 1; warten(3000); foto("53_film")
        hoch(); foto("54_film_unten")
        schritt.intValue = 2; warten(3000); foto("55_serie")
        // kein Scrollen auf der Serienseite: daran verliert der GitHub-Emulator seit Runde 3 oft das ganze Gerät (kein App-Absturz)
        schritt.intValue = 0; Videos.bereichSetzen(Bereich.ERINNERUNGEN); warten(3000); foto("57_erinnerungen")
        Thema.wahl.value = Erscheinung.HELL
        schritt.intValue = 3; warten(3000); foto("58_ereignis_hell")
        schritt.intValue = 4; warten(2500); foto("59_einstellungen")
        Thema.wahl.value = Erscheinung.DUNKEL
        Videos.kinderSetzen(true); Videos.bereichSetzen(Bereich.KINO); schritt.intValue = 0; warten(3000); foto("60_kinderbereich")
        Videos.kinderSetzen(false)
        schritt.intValue = 5; warten(2500); foto("61_reihe")

        // Infos von Hand: echte TMDB-Suche, Treffer übernehmen (Katalog wird ohne Server nur auf dem Handy gesetzt), Formular
        log("Abschnitt 2b: Infos von Hand")
        schritt.intValue = 6; warten(6000); foto("64_film_suchen")
        schritt.intValue = 7; warten(2500); foto("65_film_bearbeiten")
        val rose = runCatching { kotlinx.coroutines.runBlocking { VideoNetz.suchen("Der Name der Rose 1986", false) } }
        log((if (rose.getOrNull()?.firstOrNull()?.id == 192) "OK " else "FALSCH ") + "TMDB-Suche von Hand: ${rose.getOrNull()?.take(3)?.map { "${it.titel} ${it.jahr} (${it.id})" } ?: rose.exceptionOrNull()}")
        val nordlicht = Videos.bib.filme.first { it.werk.titel == "Nordlicht" }
        rose.getOrNull()?.firstOrNull()?.let { t ->
            runCatching { kotlinx.coroutines.runBlocking { VideoNetz.uebernehmen(nordlicht.ordner, nordlicht.werk, t, emptyList()) } }
                .onFailure { log("Übernehmen (ohne Server erwartet): ${it.javaClass.simpleName}") }
        }
        val danach = Videos.kataloge[nordlicht.ordner.schluessel]?.werke?.get(nordlicht.werk.schluessel)
        log((if (danach?.tmdb == 192 && danach.fest && danach.titel == "Der Name der Rose") "OK " else "FALSCH ") +
            "Treffer übernommen: „${danach?.titel}“ TMDB ${danach?.tmdb}, fest=${danach?.fest}, FSK ${danach?.fsk}")
        schritt.intValue = 8; warten(3000); foto("66_film_nach_wahl")

        log("Abschnitt 3: DTS-Ton")
        // 3. DTS-Ton: kann der FFmpeg-Tondecoder ihn abspielen? (Testbild + Sinuston, im Test-APK mitgeliefert)
        fun ausAssets(name: String) = File(c.filesDir, "test-video/$name").apply {
            parentFile?.mkdirs(); InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { e -> outputStream().use { e.copyTo(it) } }
        }
        val dts = ausAssets("testfilm-dts.mkv")
        log("FFmpeg-Bibliothek verfügbar: ${androidx.media3.decoder.ffmpeg.FfmpegLibrary.isAvailable()} (${androidx.media3.decoder.ffmpeg.FfmpegLibrary.getVersion()})")
        var tondecoder: String? = null
        var tonFehler: String? = null
        var probe: androidx.media3.exoplayer.ExoPlayer? = null
        regel.runOnUiThread {
            val p = androidx.media3.exoplayer.ExoPlayer.Builder(c, androidx.media3.exoplayer.DefaultRenderersFactory(c)
                .setExtensionRendererMode(androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)).build()
            p.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
                override fun onAudioDecoderInitialized(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) { tondecoder = decoderName }
                override fun onPlayerError(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, error: androidx.media3.common.PlaybackException) { tonFehler = error.errorCodeName }
            })
            p.volume = 0.2f
            p.setMediaItem(MediaItem.fromUri(Uri.fromFile(dts))); p.prepare(); p.play()
            probe = p
        }
        warten(5000)
        var stelle = 0L
        regel.runOnUiThread { stelle = probe?.currentPosition ?: 0; probe?.release() }
        log((if (tondecoder?.contains("ffmpeg", ignoreCase = true) == true && tonFehler == null && stelle > 1500) "OK " else "FALSCH ") +
            "DTS-Ton: Decoder „$tondecoder“, Stelle $stelle ms, Fehler ${tonFehler ?: "keiner"}")

        log("Abschnitt 4: Video-Player")
        // 4. Echte Wiedergabe im Video-Player (MP4 aus dem Test-APK)
        val m = c.resources.displayMetrics
        val w = m.widthPixels; val h = m.heightPixels
        val mp4 = ausAssets("testfilm.mp4")
        val d = VideoDatei(VideoAuftrag.LOKAL, mp4.path, "", mp4.length(), mp4.lastModified() / 1000, dauer = 8000, breite = 640, hoehe = 360)
        val akt = regel.activity
        regel.runOnUiThread { VideoAuftrag.starten(akt, listOf(VideoAuftrag.Eintrag(d, "Testfilm", "Testbild mit Sinuston", null)), startMs = 0) }
        log("Player gestartet")
        // Der Player dreht ins Querformat: Tippen in die Mitte des kürzeren Randes trifft in beiden Lagen das Bild
        val mitte = minOf(w, h) / 2
        warten(5500); shell("screencap -p /data/local/tmp/fotos/62_player.png"); log("Foto 62_player")
        shell("input tap $mitte $mitte"); warten(900); shell("screencap -p /data/local/tmp/fotos/63_player_bedienung.png"); log("Foto 63_player_bedienung")
        shell("input keyevent 4"); log("Zurück gedrückt")
        // Der Emulator ist langsam: bis zu 10 s warten, bis der Player beim Schließen die Stelle gemerkt hat
        val bis = System.currentTimeMillis() + 10_000
        while (VideoNutzer.staende[d.schluessel] == null && System.currentTimeMillis() < bis) Thread.sleep(200)
        val stand = VideoNutzer.staende[d.schluessel]
        log((if (stand != null && stand.ms > 1000) "OK " else "FALSCH ") + "Video gespielt, Stelle gemerkt: ${stand?.ms} ms von ${stand?.dauer} ms")
        Videos.einstellungSetzen("tmdb", true)
        log("Videotest zu Ende")
    }
}
