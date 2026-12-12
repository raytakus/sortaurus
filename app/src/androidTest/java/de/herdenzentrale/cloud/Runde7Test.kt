package de.herdenzentrale.cloud

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

// Für ältere Tests: Startseite mit einer Seafile-Cloud und den gegebenen Bibliotheken
fun probeCloud() = Cloud(Clouds.HAUPT, Anbieter.SEAFILE, "Seafile", "probe@example.org")

@Composable
fun StartProbe(bibs: List<Bibliothek>, neu: (() -> Unit)? = null) {
    val c = probeCloud()
    StartInhalt(listOf(c), mapOf(c.id to CloudStand(bibs, null, Platz(bibs.sumOf { it.groesse }, 1_000_000_000_000L), null, false, System.currentTimeMillis())),
        "Heimnetz", {}, {}, {}, {}, {}, neu = neu)
}

// Runde 7 (Plan vom 28.11.): Clouds als Einträge, Zustand je Cloud (nichts verschwindet still), Fehler ≠ leerer Ordner,
// Umbenennen, Standard-Cloud je Cloud, Ordnerauswahl ab Cloud, Rückkehr nach der Anmeldung, Impressions (Auswahl,
// automatisch, Abspieler, MP4-Export mit Media3). Nur erzeugte Bilder – keine echten Fotos.
class Runde7Test {
    @get:Rule val regel = createAndroidComposeRule<ComponentActivity>()
    private fun log(t: String) = android.util.Log.i("CloudTest", t)
    private fun pruefen(ok: Boolean, text: String) = log((if (ok) "OK " else "FALSCH ") + text)
    private fun warten(ms: Long) { val ende = System.currentTimeMillis() + ms; regel.waitUntil(ms + 5000) { System.currentTimeMillis() >= ende } }
    private fun shell(befehl: String) { InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(befehl).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
    private fun foto(name: String) { warten(1500); shell("screencap -p /data/local/tmp/fotos/$name.png"); log("Foto $name") }
    private fun da(text: String) = runCatching { regel.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
    private fun tippen(text: String) = runCatching { regel.onAllNodesWithText(text, substring = true).onFirst().performClick() }.onFailure { log("FALSCH Tippen „$text“: ${it.message}") }
    private fun erreichbar(adresse: String) = runCatching {
        (URL(adresse).openConnection() as HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 8000 }.let { it.responseCode; it.disconnect(); true }
    }.getOrDefault(false)

    private fun bitmap(a: Int, z: Int, w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), a, z, Shader.TileMode.CLAMP) })
        cv.drawCircle(w * 0.7f, h * 0.35f, h * 0.22f, Paint().apply { color = 0x44FFFFFF })
        return bmp
    }
    private fun jpeg(b: Bitmap) = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()

    @Test
    fun runde7() = runBlocking<Unit> {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        shell("mkdir -p /data/local/tmp/fotos")
        shell("cmd statusbar collapse")          // ein früherer Test kann die Benachrichtigungen offen gelassen haben
        regel.runOnUiThread { Konto.laden(c); Offline.bereit(c); Bereiche.laden(c); Fotos.laden(c); Ansichten.laden(c); MedienAnsichten.laden(c); Impressions.laden(c) }
        Fotos.warten()
        Konten.liste.toList().forEach { Konten.entfernen(it.id) }

        // ── 1. Rückkehr nach der Anmeldung im Browser: sortaurus://angemeldet öffnet Sortaurus ──
        val ziel = c.packageManager.resolveActivity(Intent(Intent.ACTION_VIEW, Uri.parse("sortaurus://angemeldet")).setPackage(c.packageName), 0)
        pruefen(ziel?.activityInfo?.name?.endsWith("MainActivity") == true, "Rückkehr-Adresse führt zu ${ziel?.activityInfo?.name}")
        pruefen(SchrittFehler("Code-Tausch", "Keine Verbindung").message == "Code-Tausch: Keine Verbindung", "Fehler nennt den Schritt")

        // ── 2. Clouds: Seafile nicht erreichbar, WebDAV da, eine kaputte Adresse ──
        val webdavDa = erreichbar("http://10.0.2.2:8090/")
        if (!webdavDa) log("FALSCH WebDAV-Testserver nicht erreichbar")
        Konto.adressenSetzen("http://10.0.2.2:9", "http://10.0.2.2:9")
        Konto.angemeldet("probe@example.org", "probe-token")
        val dav = FremdKonto(FremdKonto.neueId(Anbieter.WEBDAV), Anbieter.WEBDAV, "WebDAV", "http://10.0.2.2:8090", "probe")
        val kaputt = FremdKonto(FremdKonto.neueId(Anbieter.WEBDAV), Anbieter.WEBDAV, "Alte Box", "http://10.0.2.2:9", "niemand")
        Konten.hinzufuegen(dav, "probe-Passwort-123")
        Konten.hinzufuegen(kaputt, "x")
        val t0 = System.currentTimeMillis()
        Clouds.alleLaden()
        log("Alle Clouds geladen in ${System.currentTimeMillis() - t0} ms")
        val sDav = Clouds.stand[dav.id]; val sKaputt = Clouds.stand[kaputt.id]; val sHaupt = Clouds.stand[Clouds.HAUPT]
        pruefen(Clouds.liste().map { it.id } == listOf(Clouds.HAUPT, dav.id, kaputt.id), "Drei Clouds: ${Clouds.liste().map { it.name }}")
        pruefen(sDav?.fehler == null && sDav?.bibs?.size == 1 && sDav.wurzel != null, "WebDAV geladen: ${sDav?.bibs?.size} Ablage, Wurzel ${sDav?.wurzel?.size} Einträge, Fehler ${sDav?.fehler}")
        pruefen(sKaputt?.fehler != null, "Kaputte Cloud mit Grund: ${sKaputt?.fehler}")
        pruefen(sHaupt?.fehler?.contains("nicht erreichbar") == true, "Seafile mit Grund: ${sHaupt?.fehler}")
        val ablagen = runCatching { Api.bibliotheken() }.onFailure { log("FALSCH Api.bibliotheken warf: $it") }.getOrDefault(emptyList())
        pruefen(ablagen.any { Speicherorte.kontoVon(it.id) == dav.id }, "Auswahllisten bekommen WebDAV trotz Ausfällen: ${ablagen.map { it.name }}")
        pruefen(Speicherorte.kontoVon("sf3a9c1b~1234-uuid") == "sf3a9c1b", "Weitere Seafile-Konten: Kennung vorn")

        // Umbenennen: Name neu, Anbieter und Konto bleiben darunter
        Clouds.umbenennen(dav.id, "Meine Box")
        val umb = Clouds.nach(dav.id)
        pruefen(umb?.name == "Meine Box" && umb.unter.contains("WebDAV") && umb.unter.contains("probe"), "Umbenannt: ${umb?.name} – ${umb?.unter}")

        // Standard-Cloud: WebDAV → Hauptverzeichnis ohne Rückfrage; Seafile → keine feste Ablage (dort wird gefragt)
        Konten.standardSetzen(dav.id)
        pruefen(Clouds.standardAblage()?.repo?.startsWith(dav.id) == true, "Standard WebDAV: ${Clouds.standardAblage()}")
        Konten.standardSetzen(Clouds.HAUPT)
        pruefen(Clouds.standardAblage() == null && Clouds.standard()?.id == Clouds.HAUPT, "Standard Seafile: fragt nach der Bibliothek")

        // Leerer Ordner vs. Fehler
        val davBib = sDav?.bibs?.firstOrNull()
        val leer = "/Leer-${System.currentTimeMillis() % 100000}"
        if (davBib != null) runCatching { Api.ordnerAnlegen(davBib.id, leer) }.onFailure { log("FALSCH Ordner anlegen: $it") }
        val kaputtBib = Bibliothek("${kaputt.id}~root", "Alte Box", false, 0, 0, false, false)

        val schritt = mutableIntStateOf(0)
        val impS = androidx.compose.runtime.mutableStateOf<Impression?>(null)
        val reiseS = androidx.compose.runtime.mutableStateOf<List<FotoEintrag>>(emptyList())
        regel.setContent {
            CloudThema {
                Box(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding()) {
                    when (schritt.intValue) {
                        0 -> StartInhalt(Clouds.liste(), Clouds.stand, "Internet", {}, {}, {}, {}, {}, neu = {})
                        1 -> StartInhalt(Clouds.liste(), Clouds.stand, "Internet", {}, {}, {}, {}, {}, neu = {})
                        2 -> OrdnerSeite(Seite.Ordner(kaputtBib, "/"), {}, {}, {}, {}, {})
                        3 -> davBib?.let { OrdnerSeite(Seite.Ordner(it, leer), {}, {}, {}, {}, {}) }
                        4 -> OrdnerWaehler("Kopieren nach", null, {}) {}
                        5 -> LazyColumn { item { KontenKarte() }; item { DateienEinstellungen() } }
                        6 -> StandardWahlFenster(Clouds.liste(), {}) {}
                        7 -> SeafileVerbindenFenster({}) {}
                        8 -> CloudSeite(Clouds.HAUPT, {}, {}, {}, {}, {})
                        9 -> Clouds.nach(dav.id)?.let { CloudMenue(it, {}) }
                        20 -> impS.value?.let { ImpressionSpieler(it.id) {} }
                        21 -> ImpressionsReihe({}, {})
                        22 -> ImpressionNeuBlatt({}) {}
                        23 -> impS.value?.let { MusikWahlFenster(it.musik, {}) {} }
                        24 -> ImpressionAnlegenFenster(reiseS.value, "zeitraum", "zeit:probe", {}) {}
                    }
                }
            }
        }
        warten(1500)
        pruefen(da("Meine Box") && da("Alte Box") && da("nicht erreichbar"), "Start getrennt: alle drei Clouds sichtbar, Gründe stehen da")
        pruefen(da("1 von 3 Clouds erreichbar"), "Verbindungsanzeige zählt Clouds")
        foto("700_start_getrennt")
        Konten.getrenntSetzen(false); schritt.intValue = 1; warten(800)
        pruefen(da("Alte Box") && da("Meine Box"), "Start zusammen: Ausfälle als eigene Zeile, Einträge mit Cloud-Namen")
        foto("701_start_zusammen")
        Konten.getrenntSetzen(true)
        schritt.intValue = 2; warten(5000)
        pruefen(da("Ordner nicht geladen") && !da("Dieser Ordner ist leer"), "Fehler wird als Fehler gezeigt, nicht als leerer Ordner")
        foto("702_ordner_fehler")
        if (davBib != null) {
            schritt.intValue = 3; warten(3000)
            pruefen(da("Dieser Ordner ist leer"), "Leerer Ordner bleibt „leer“")
            foto("703_ordner_leer")
        }
        schritt.intValue = 4; warten(1500)
        pruefen(da("Cloud wählen") && da("Meine Box"), "Ordnerauswahl beginnt bei den Clouds")
        foto("704_ordnerwahl_clouds")
        tippen("Meine Box"); warten(2500)
        pruefen(da("Hier ablegen"), "Ordnerauswahl: WebDAV direkt im Hauptverzeichnis")
        foto("705_ordnerwahl_webdav")
        schritt.intValue = 5; warten(1500); foto("706_konto_clouds")
        schritt.intValue = 6; warten(800)
        pruefen(da("Standard-Cloud") && da("Meine Box") && da("Seafile"), "Standard-Cloud: Auswahl unter Clouds")
        foto("707_standard_wahl")
        schritt.intValue = 7; warten(800); foto("708_seafile_verbinden")
        schritt.intValue = 8; warten(2500)
        pruefen(da("Nicht erreichbar") || da("nicht erreichbar"), "Cloud-Seite Seafile zeigt den Grund")
        foto("709_cloud_seafile")
        schritt.intValue = 9; warten(800); foto("710_cloud_menue")

        // Aufräumen Clouds
        if (davBib != null) runCatching { Api.loeschen(davBib.id, leer) }
        Konto.abmelden()
        Konten.liste.toList().forEach { Konten.entfernen(it.id) }
        pruefen(Clouds.stand[Clouds.HAUPT] == null && Konten.standard.value == null, "Abmelden: Seafile-Zustand und Standard vergessen")

        // ── 3. Impressions ──
        val o = FotoOrdner("0000-impr", "Probe", "/")
        regel.runOnUiThread { Fotos.ordner.toList().forEach { Fotos.ordnerEntfernen(it) }; Fotos.ordnerHinzufuegen(o) }
        val jetzt = FotoZeit.jetzt(); val tag = 86_400_000L
        val farben = listOf(0xFFE8743B to 0xFFF5C26B, 0xFF7A3E9D to 0xFFE96F8F, 0xFF2E7D4F to 0xFFA8D672, 0xFF3E63DD to 0xFF8FB4EC, 0xFF0B7A75 to 0xFF7BE0D6)
        val fotos = ArrayList<Foto>()
        fun neu(pfad: String, zeit: Long, i: Int, ort: String?, quer: Boolean = true) {
            val (a, z) = farben[i % farben.size]
            val f = Foto(o.repo, pfad, "id$i", 900_000, zeit / 1000, zeit = zeit, breite = if (quer) 4000 else 3000, hoehe = if (quer) 3000 else 4000,
                ort = ort, farbe = a.toInt(), gelesen = true)
            File(Fotos.bilderOrdner, kurzHash(f.schluessel + ":" + f.id) + ".jpg").writeBytes(jpeg(bitmap(a.toInt(), z.toInt(), if (quer) 800 else 600, if (quer) 600 else 800)))
            fotos += f
        }
        var i = 0
        // Reise vor 30 Tagen: 3 Tage, 24 Fotos in Zingst, dazu ein Serienbild und ein Screenshot
        val reise = jetzt - 30 * tag
        repeat(24) { neu("/Reise/IMG_$it.jpg", reise + it * 3 * 3_600_000L, i++, "Zingst, Mecklenburg-Vorpommern", quer = it % 3 != 0) }
        neu("/Reise/IMG_serie.jpg", reise + 1_500, i++, "Zingst, Mecklenburg-Vorpommern")
        neu("/Reise/Screenshot_karte.png", reise + 7_200_000L, i++, null)
        // Alltag verstreut
        repeat(10) { neu("/Alltag/IMG_$it.jpg", jetzt - (60 + it * 5) * tag, i++, null) }
        regel.runOnUiThread { Fotos.katalogSetzen(FotoKatalog(o, fotos, emptyMap(), null, System.currentTimeMillis(), true)) }
        warten(500)
        val reiseFotos = Fotos.alle.filter { it.foto.pfad.startsWith("/Reise/") }
        val wahl = Impressions.auswaehlen(reiseFotos)
        pruefen(wahl.none { it.contains("Screenshot") }, "Auswahl ohne Screenshots")
        pruefen(!(wahl.contains("${o.repo}:/Reise/IMG_0.jpg") && wahl.contains("${o.repo}:/Reise/IMG_serie.jpg")), "Serienbild zusammengefasst")
        pruefen(Impressions.auswaehlen(Fotos.alle, max = 12).size == 12, "Höchstzahl wird eingehalten")
        val (titel, unter) = Impressions.titelVorschlag(reiseFotos)
        pruefen(titel == "Zingst" && unter.isNotBlank(), "Titel aus dem Ort: $titel · $unter")
        log("Zeiträume: ${Impressions.zeitraumText(reise, reise)} | ${Impressions.zeitraumText(reise, reise + 2 * tag)} | ${Impressions.zeitraumText(reise, reise + 70 * tag)}")

        Impressions.liste.toList().forEach { Impressions.loeschen(it.id) }
        val auto = Impressions.automatisch(c)
        pruefen(auto.any { it.art == "reise" && it.titel == "Zingst" }, "Automatisch: ${auto.map { "${it.art}: ${it.titel} (${it.fotos.size})" }}")
        val nochmal = Impressions.automatisch(c)
        pruefen(nochmal.none { n -> auto.any { it.quelle == n.quelle } }, "Keine doppelte Impression")
        val imp = auto.firstOrNull() ?: Impressions.erstellen(reiseFotos, "reise", "probe", false)!!
        pruefen(imp.musik.startsWith("cc0:") && ImpressionMusik.von(imp.musik.removePrefix("cc0:")) != null, "Musik gewählt: ${imp.musikTitel}")
        val asset = runCatching { c.assets.open("impressions/${imp.musik.removePrefix("cc0:")}.ogg").use { it.readBytes().size } }.getOrDefault(0)
        pruefen(asset > 100_000, "Musik liegt in der App: $asset Bytes")

        // Abspieler, Alben-Reiter, „Neue Impression“, Musikwahl
        impS.value = imp; reiseS.value = reiseFotos
        // Die Diashow läuft im Takt der Bildschirmbilder – die Testuhr liefe ohne Bremse durch; darum von Hand weiterstellen
        regel.mainClock.autoAdvance = false
        schritt.intValue = 20
        regel.mainClock.advanceTimeBy(1200); warten(1500)
        pruefen(da(imp.titel), "Abspieler: Titel steht da")
        foto("720_impression_titel")
        regel.mainClock.advanceTimeBy(4200); warten(2500); foto("721_impression_foto")
        regel.mainClock.advanceTimeBy(500); warten(800); foto("721b_impression_ueberblendung")
        regel.mainClock.advanceTimeBy(3600); warten(2500); foto("722_impression_foto2")
        runCatching { regel.onRoot().performTouchInput { click(center) } }.onFailure { log("FALSCH Mitte antippen: ${it.message}") }   // Mitte → Bedienung
        regel.mainClock.advanceTimeBy(600); warten(800)
        pruefen(da(imp.musikTitel.substringBefore(" · ")), "Bedienung zeigt die Musik: ${imp.musikTitel}")
        foto("723_impression_bedienung")
        regel.mainClock.autoAdvance = true
        schritt.intValue = 21; warten(1500); foto("724_impressions_reihe")
        schritt.intValue = 22; warten(1000); foto("725_impression_neu")
        schritt.intValue = 23; warten(800); foto("726_musikwahl")
        schritt.intValue = 24; warten(800); foto("727_impression_anlegen")

        // MP4-Export mit Media3 (echte Kodierung im Emulator)
        val t1 = System.currentTimeMillis()
        val klein = imp.copy(fotos = imp.fotos.take(4))      // kurz halten: der Emulator rechnet ohne Grafikchip
        val mp4 = runCatching { ImpressionExport.rechnenFuerTest(c, klein) }.onFailure { log("FALSCH Export: $it"); android.util.Log.w("CloudTest", "Export", it) }.getOrNull()
        if (mp4 != null) {
            val m = MediaMetadataRetriever().apply { setDataSource(mp4.path) }
            val dauer = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            val ton = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            val b = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH); val h = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            m.release()
            val erwartet = 3200L + klein.fotos.size * klein.takt
            pruefen(mp4.length() > 100_000 && ton && kotlin.math.abs(dauer - erwartet) < 2500,
                "Export: ${mp4.length() / 1024} KB, ${dauer} ms (erwartet ~$erwartet), Ton $ton, $b×$h, gerechnet in ${(System.currentTimeMillis() - t1) / 1000} s")
            mp4.copyTo(File(c.getExternalFilesDir(null), "impression-probe.mp4"), overwrite = true)
        }

        Impressions.liste.toList().forEach { Impressions.loeschen(it.id) }
        regel.runOnUiThread { Fotos.ordnerEntfernen(o) }
        log("Runde-7-Test zu Ende")
    }
}
