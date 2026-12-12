package de.herdenzentrale.cloud

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

// Prüfung im Emulator: zeigt alle Bildschirme mit Beispieldaten (keine echten Fotos – nur erzeugte Farbflächen)
// und legt Bildschirmfotos in /data/local/tmp/fotos ab (der Workflow „Emulator-Test“ holt sie ab).
// Kein Bestehen/Durchfallen – angeschaut wird von Hand; Regelprüfungen landen im Log (Tag CloudTest).
class EditorTest {
    @get:Rule val regel = createAndroidComposeRule<ComponentActivity>()

    // Echte Zeit vergehen lassen, ohne die Compose-Uhr anzuhalten (Thread.sleep würde sie einfrieren)
    private fun warten(ms: Long) {
        val ende = System.currentTimeMillis() + ms
        regel.waitUntil(ms + 5000) { System.currentTimeMillis() >= ende }
    }

    private fun shell(befehl: String) {
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(befehl).use { pfd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).readBytes()
        }
    }

    private fun foto(name: String) { warten(1500); shell("screencap -p /data/local/tmp/fotos/$name.png") }

    // Buntes Testbild: Streifen in Rot/Grün/Blau, dazu Weiß, Grau und Schwarz – im Dunkeln muss es unverändert bleiben
    private fun testbild(): Bitmap {
        val b = Bitmap.createBitmap(240, 120, Bitmap.Config.ARGB_8888)
        val cv = Canvas(b)
        val farben = listOf(0xFFE53935, 0xFF43A047, 0xFF1E88E5, 0xFFFFFFFF, 0xFF9E9E9E, 0xFF000000)
        farben.forEachIndexed { i, f -> cv.drawRect(i * 40f, 0f, i * 40f + 40, 120f, Paint().apply { color = f.toInt() }) }
        return b
    }

    // „Foto“ als Farbstreifen (Himmel, Wasser, Sand) – statt echter Bilder
    private fun streifen(datei: File, vararg farben: Long): File {
        val b = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        val cv = Canvas(b)
        val h = 400f / farben.size
        farben.forEachIndexed { i, f -> cv.drawRect(0f, i * h, 400f, (i + 1) * h, Paint().apply { color = f.toInt() }) }
        datei.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return datei
    }

    private val tag = 86_400L
    private val jetzt = System.currentTimeMillis() / 1000

    @Composable
    private fun Rahmen(inhalt: @Composable () -> Unit) {
        CloudThema { Box(Modifier.fillMaxSize().background(Farbe.grund).systemBarsPadding()) { inhalt() } }
    }

    @Test fun editorWebsitePdf() {
        val c = regel.activity
        Konto.laden(c); Offline.laden(c); Ansichten.laden(c)
        shell("mkdir -p /data/local/tmp/fotos")
        // „App reagiert nicht“-Meldungen des Emulators (Launcher) verdecken sonst die Bildschirmfotos
        shell("settings put global hide_error_dialogs 1")
        shell("am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS")

        // 1) Wie ein typisches Dashboard: dunkel, body { overflow: hidden }, länger als der Bildschirm
        val lang = File(c.cacheDir, "lang.html").apply {
            writeText("<!DOCTYPE html><html><head><meta name=\"viewport\" content=\"width=device-width\"><style>" +
                "body{background:#0b0d11;color:#e8eaf2;min-height:100vh;display:flex;flex-direction:column;overflow:hidden;margin:0;font-family:sans-serif}" +
                "p{margin:14px}</style></head><body>" + (1..40).joinToString("") { "<p>Absatz Nummer $it</p>" } + "</body></html>")
        }
        // 2) Helle Seite mit Bild, bunten Kästen, grauem Text
        val png = ByteArrayOutputStream().also { testbild().compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val hell = File(c.cacheDir, "hell.html").apply {
            writeText("<!DOCTYPE html><html><head><meta name=\"viewport\" content=\"width=device-width\"></head><body style=\"font-family:sans-serif;margin:16px\">" +
                "<h1>Überschrift</h1><p style=\"color:#555\">Grauer Text auf Weiß.</p>" +
                "<div style=\"background:#eee;border:2px solid #ccc;padding:10px\">Hellgrauer Kasten</div>" +
                "<p><button style=\"background:#1e88e5;color:#fff;border:0;padding:10px\">Blauer Knopf</button></p>" +
                "<div style=\"background:#fff3b0;padding:10px\">Gelber Hinweis mit dunkler Schrift</div>" +
                "<p><img width=\"240\" src=\"data:image/png;base64," + Base64.encodeToString(png, Base64.NO_WRAP) + "\"></p>" +
                "<p style=\"color:#c62828\">Roter Text</p></body></html>")
        }
        // 3) PDF mit Text, Flächen und demselben Bild
        val pdf = File(c.cacheDir, "Reiseplan.pdf").apply {
            val d = PdfDocument()
            val s = d.startPage(PdfDocument.PageInfo.Builder(300, 420, 1).create())
            val cv = s.canvas
            cv.drawText("Reiseplan Ostsee", 20f, 40f, Paint().apply { textSize = 20f; isFakeBoldText = true })
            cv.drawText("Grauer Text", 20f, 64f, Paint().apply { textSize = 14f; color = 0xFF777777.toInt() })
            cv.drawRect(20f, 80f, 140f, 130f, Paint().apply { color = 0xFFDDDDDD.toInt() })
            cv.drawRect(160f, 80f, 280f, 130f, Paint().apply { color = 0xFF1E88E5.toInt() })
            cv.drawBitmap(testbild(), 30f, 160f, null)
            d.finishPage(s)
            outputStream().use { d.writeTo(it) }
            d.close()
        }

        // Beispielordner „Urlaub Ostsee“
        val strand = streifen(File(c.cacheDir, "Strand.png"), 0xFF9ECBE8, 0xFF9ECBE8, 0xFF3F7FB3, 0xFFE9D3A3)
        val abend = streifen(File(c.cacheDir, "Sonnenuntergang.png"), 0xFFF6A46B, 0xFFE7735A, 0xFF34507A, 0xFF34507A)
        val elemente = listOf(
            Element("Unterkünfte", true, 0, jetzt - 2 * tag, null, false, {}, {}),
            Element("Strand.png", false, strand.length(), jetzt - 3600, Vorschau.fuer(strand), true, {}, {}),
            Element("Sonnenuntergang.png", false, abend.length(), jetzt - tag, Vorschau.fuer(abend), false, {}, {}),
            Element("Fähre.mp4", false, 48_200_000, jetzt - 2 * tag, null, false, {}, {}),
            Element("Reiseplan.pdf", false, pdf.length(), jetzt - 5 * tag, Vorschau.fuer(pdf), true, {}, {}),
            Element("Packliste.txt", false, 2_100, jetzt - 6 * tag, null, false, {}, {}),
            Element("Ostsee-Karte.html", false, 64_000, jetzt - 7 * tag, null, false, {}, {}),
            Element("Hörspiel Folge 1.mp3", false, 38_500_000, jetzt - 400 * tag, null, false, {}, {}),
        )
        val bibs = listOf(
            Bibliothek("1", "Meine Bibliothek", false, 13_300_000_000, jetzt - 3600, false, false),
            Bibliothek("2", "Familie", false, 92_400_000_000, jetzt - tag, false, true),
            Bibliothek("3", "Fotos", false, 229_000_000_000, jetzt - 3 * tag, false, false),
            Bibliothek("4", "Dokumente", false, 3_400_000_000, jetzt - 7 * tag, true, false),
            Bibliothek("5", "Tresor", true, 1_180_000_000, jetzt - 30 * tag, false, false),
        )
        val probeEintraege = listOf("IMG_1.jpg", "IMG_2.jpg", "Urlaub 1.jpg", "notiz.txt").mapIndexed { i, n ->
            Eintrag(n, false, 1000L * (i + 1), 1_732_400_000L + i * 86_400L, "id$i")
        } + Eintrag("Unterordner", true, 0, 0, "")

        // Beispielmusik: erfundene Alben mit erzeugten Farbcovern
        Musik.laden(c)
        val mo = MusikOrdner("r1", "Musik", "/Musik")
        Musik.ordnerSetzen(mo)
        fun coverBytes(vararg farben: Long) = ByteArrayOutputStream().also { streifen(File(c.cacheDir, "c.png"), *farben).inputStream().use { i -> i.copyTo(it) } }.toByteArray()
        val alben = listOf(
            Triple("Nordlicht", "Lina Berg", listOf(0xFF1B2A6B, 0xFF3E63DD, 0xFF8FB4EC)),
            Triple("Sommer am Meer", "Die Wellen", listOf(0xFFF6A46B, 0xFFE7735A, 0xFF34507A)),
            Triple("Nachtfahrt", "Kilo Echo", listOf(0xFF0B0B12, 0xFF8E4EC6, 0xFFD6409F)),
            Triple("Waldlauf", "Lina Berg", listOf(0xFF1C4A2E, 0xFF46A758, 0xFFE9D3A3)),
            Triple("Der kleine Drache", "Hörspiel", listOf(0xFFF5A623, 0xFFB5371F, 0xFF3A2A14)),
        )
        val stuecke = ArrayList<Stueck>()
        val coverKarte = HashMap<String, String>()
        alben.forEachIndexed { ai, (album, kuenstler, farben) ->
            val hoer = kuenstler == "Hörspiel"
            val titelNamen = if (hoer) (1..6).map { "Kapitel $it" } else listOf("Aufbruch", "Morgenrot", "Weit weg", "Kopfüber", "Leuchtturm", "Ende gut")
            titelNamen.forEachIndexed { i, t ->
                stuecke += Stueck("/Musik/$kuenstler/$album/${i + 1} $t.mp3", "id$ai$i", 5_000_000, jetzt - ai * tag, t, kuenstler, album, kuenstler,
                    if (ai % 2 == 0) "Pop" else "Electronic", 2020 + ai, i + 1, 1, (180 + i * 17) * 1000L, hoer)
            }
            val key = stuecke.last().albumSchluessel
            Einlesen.coverSpeichern(coverBytes(*farben.toLongArray()), key)?.let { coverKarte[key] = it }
        }
        Musik.katalogSetzen(Katalog(mo, stuecke, emptyMap(), null, System.currentTimeMillis(), coverKarte, emptyMap(), emptyMap(), emptyMap(),
            emptyMap(), emptySet(), emptyList(), true))
        stuecke.take(14).forEach { MusikNutzer.gehoert(it) }
        MusikNutzer.kontext("album", stuecke[0].albumSchluessel, "Nordlicht")
        MusikNutzer.favoritUmschalten("t:" + stuecke[2].pfad)

        var schritt by mutableIntStateOf(0)
        regel.setContent {
            val ordner = @Composable { darstellung: Darstellung, blatt: Boolean ->
                var ansicht by remember { mutableStateOf(Ansicht(darstellung, Sortierung.NAME)) }
                Box(Modifier.fillMaxSize()) {
                    OrdnerInhalt(elemente, ansicht, kopf = {
                        Column {
                            GrossKopf("Urlaub Ostsee", "Familie › Reisen", "${elemente.size} Elemente", {}) { RundKnopf(Symbole.Mehr, "Ordnermenü") {} }
                            Band("3 Dateien umbenannt", Symbole.OfflineFertig, Farbe.gruen, Farbe.gruenFlaeche) {
                                Knopf("Rückgängig", art = KnopfArt.TEXT, symbol = Symbole.Rueckgaengig) {}
                            }
                            AnsichtLeiste(ansicht) { ansicht = it }
                        }
                    }) {}
                    SchwebeKnopf("Neu", Symbole.Plus, Modifier.align(Alignment.BottomEnd)) {}
                }
                if (blatt) AktionenBlatt(Ziel(bibs[1], "2", "Familie", "/Reisen/Urlaub Ostsee/Reiseplan.pdf", false, null), {}) {}
            }
            when (schritt) {
                0 -> Rahmen { HtmlEditor(Quelle.Lokal(lang), {}, {}) }
                1, 2 -> Rahmen { WebAnsicht(Quelle.Lokal(hell), hell, dunkel = schritt == 2) }
                3, 4 -> Rahmen { PdfBearbeiten(Quelle.Lokal(pdf), pdf, schritt == 4, 0, {}, {}, lesen = true) }
                5 -> Rahmen { Anmeldung {} }
                6, 7 -> Rahmen { StartProbe(bibs) }
                8 -> Rahmen { ordner(Darstellung.LISTE, false) }
                9 -> Rahmen { ordner(Darstellung.GALERIE, false) }
                10 -> Rahmen { ordner(Darstellung.DETAILS, false) }
                11 -> Rahmen { ordner(Darstellung.MINIATUR, false) }
                12 -> Rahmen { ordner(Darstellung.LISTE, true) }
                13 -> Rahmen { KontoSeite("Heimnetz", {}) }
                14 -> Rahmen { OfflineSeite({}) {} }
                15, 16 -> Rahmen {
                    UmbenennenWerkzeug("Urlaub", probeEintraege, Sortierung.NAME, null, {}, {},
                        startRegeln = Regeln(suchen = "IMG_", ersetzen = "Urlaub ", nummerieren = schritt == 15, datum = schritt == 15,
                            meta = if (schritt == 15) listOf(MetaRegel("kamera", Stelle.HINTEN)) else emptyList()),
                        startMeta = probeEintraege.associate { it.name to mapOf("kamera" to "Pixel 7") })
                }
                17 -> CloudThema { Box(Modifier.fillMaxSize().background(Farbe.grund)) { Hauptteil {} } }
                18 -> Rahmen { EntsperrenDialog(bibs[4], {}, {}) }
                30 -> Rahmen { MusikStart {} }
                31 -> Rahmen { AlbumSeite(stuecke[0].albumSchluessel, {}, {}) }
                32 -> Rahmen { VollSpieler {} }
                33 -> Rahmen { MusikListe("alben", {}, {}) }
                34 -> Rahmen { MusikStart {}; EqualizerBlatt {} }
                35 -> Rahmen { AlbumSeite(stuecke.last().albumSchluessel, {}, {}) }
                36 -> Rahmen { Box(Modifier.fillMaxSize()) { Column(Modifier.align(Alignment.BottomCenter)) { MiniSpieler(); UntereLeiste(Reiter.MUSIK) {} } } }
                37 -> Rahmen { ordner(Darstellung.LISTE, false); NeuBlatt("Urlaub Ostsee", "Familie › Reisen", {}, {}, {}) }
                38 -> Rahmen { ordner(Darstellung.LISTE, false)
                    AnlegenFenster("Neuer Ordner", Symbole.OrdnerNeu, "In „Urlaub Ostsee“", "Name des Ordners", elemente.map { it.name }, {},
                        anlegen = {}, vorgabe = elemente.first { it.ordner }.name) { _, _ -> } }
                39 -> Rahmen { StartProbe(bibs)
                    AnlegenFenster("Neue Bibliothek", Symbole.BibliothekNeu, "Ein eigener Bereich in deiner Cloud – zum Beispiel für Musik, Fotos oder Dokumente.",
                        "Name der Bibliothek", bibs.map { it.name }, {}, anlegen = {}, vorgabe = "Musik") { _, _ -> } }
                40 -> Rahmen { StartProbe(emptyList()) }
                41 -> Rahmen { AlbumInfoBearbeitenSeite(stuecke[0].albumSchluessel) {} }
                42 -> Rahmen { AlbumInfoSucheSeite(stuecke[0].albumSchluessel) {} }
                43 -> Rahmen { AlbumSeite(stuecke[0].albumSchluessel, {}, {}) }
            }
        }
        val m = c.resources.displayMetrics
        val w = m.widthPixels; val h = m.heightPixels
        val dp = m.density
        // Reiter Code | Visuell | Vorschau: unter Statusleiste (~24 dp) + Kopf (56 dp) + 22 dp
        val reiterY = ((24 + 56 + 22) * dp).toInt()
        fun wischen() = shell("input swipe ${w / 2} ${h * 4 / 5} ${w / 2} ${h / 3} 300")

        Thema.wahl.value = Erscheinung.DUNKEL
        warten(8000); foto("01_editor_code")
        shell("input tap ${w / 2} $reiterY"); warten(5000); foto("02_visuell")
        wischen(); foto("03_visuell_gewischt")
        shell("input tap ${w - ((12 + 50) * dp).toInt()} $reiterY"); warten(5000); foto("04_vorschau")
        wischen(); foto("05_vorschau_gewischt")

        Thema.wahl.value = Erscheinung.HELL
        schritt = 1; warten(6000); foto("06_website_hell")
        schritt = 2; warten(3000); foto("07_website_dunkel")
        schritt = 3; warten(8000); foto("08_pdf_hell")
        schritt = 4; warten(5000); foto("09_pdf_dunkel")
        schritt = 5; warten(3000); foto("10_anmeldung_hell")
        schritt = 6; warten(3000); foto("11_start_hell")
        Thema.wahl.value = Erscheinung.DUNKEL
        schritt = 7; warten(3000); foto("12_start_dunkel")
        Thema.wahl.value = Erscheinung.HELL
        schritt = 8; warten(4000); foto("13_ordner_liste_hell")
        Thema.wahl.value = Erscheinung.DUNKEL
        schritt = 9; warten(5000); foto("14_ordner_galerie_dunkel")
        Thema.wahl.value = Erscheinung.HELL
        schritt = 10; warten(3000); foto("15_ordner_details_hell")
        Thema.wahl.value = Erscheinung.DUNKEL
        schritt = 11; warten(3000); foto("16_ordner_miniatur_dunkel")
        Thema.wahl.value = Erscheinung.HELL
        schritt = 12; warten(3000); foto("17_aktionen_hell")
        schritt = 13; warten(3000); foto("18_konto_hell")
        Thema.wahl.value = Erscheinung.DUNKEL
        schritt = 14; warten(3000); foto("19_offline_leer_dunkel")
        Thema.wahl.value = Erscheinung.HELL
        schritt = 15; warten(3000); foto("20_umbenennen_hell")
        Thema.wahl.value = Erscheinung.DUNKEL
        schritt = 16; warten(3000); foto("21_umbenennen_doppelt_dunkel")
        // Musik
        Thema.wahl.value = Erscheinung.HELL
        schritt = 30; warten(4000); foto("25_musik_start_hell")
        Thema.wahl.value = Erscheinung.DUNKEL
        schritt = 31; warten(3000); foto("26_album_dunkel")
        Spieler.aktuell.value = MusikItems.item(stuecke[1], Musik.katalog.value!!)
        Spieler.dauer.longValue = 197_000; Spieler.position.longValue = 64_000
        schritt = 32; warten(4000); foto("27_player")
        Thema.wahl.value = Erscheinung.HELL
        schritt = 33; warten(3000); foto("28_alben_hell")
        schritt = 34; warten(3000); foto("29_equalizer_hell")
        Thema.wahl.value = Erscheinung.DUNKEL
        schritt = 35; warten(3000); foto("30_hoerspiel_dunkel")
        Thema.wahl.value = Erscheinung.HELL
        schritt = 36; warten(3000); foto("31_miniplayer_hell")
        Spieler.aktuell.value = null
        // Anlegen
        schritt = 37; warten(3000); foto("32_neu_blatt_hell")
        Thema.wahl.value = Erscheinung.DUNKEL
        schritt = 38; warten(3000); foto("33_neuer_ordner_doppelt_dunkel")
        Thema.wahl.value = Erscheinung.HELL
        schritt = 39; warten(3000); foto("34_neue_bibliothek_hell")
        schritt = 40; warten(3000); foto("35_start_leer_hell")

        // Musik-Infos von Hand: Bearbeiten-Seite, echte Suche in MusicBrainz, Korrektur speichern (ohne Server: nur auf dem Handy)
        schritt = 41; warten(3000); foto("36_album_infos_bearbeiten")
        Thema.wahl.value = Erscheinung.DUNKEL
        schritt = 42; warten(8000); foto("37_album_suche_musicbrainz")
        val mb = runCatching { kotlinx.coroutines.runBlocking { MusikNetz.releasesSuchen("Abbey Road", "The Beatles") } }
        android.util.Log.i("CloudTest", (if (mb.getOrNull()?.any { it.titelAnzahl == 17 } == true) "OK " else "FALSCH ") +
            "MusicBrainz-Suche Abbey Road: ${mb.getOrNull()?.take(3)?.map { "${it.titel} ${it.jahr} ${it.land} ${it.titelAnzahl}" } ?: mb.exceptionOrNull()}")
        val albumKey = stuecke[0].albumSchluessel
        runCatching { kotlinx.coroutines.runBlocking {
            MusikNetz.korrekturSpeichern(albumKey, AlbumKorrektur(name = "Nordlicht (Deluxe)", jahr = 2019, titel = mapOf(stuecke[0].pfad to "Aufbruch – neu abgemischt")), emptyList())
        } }   // das Hochladen des Katalogs scheitert ohne Server – auf dem Handy ist er schon gesetzt
        val kk = Musik.katalog.value!!
        val al = kk.albumNach[albumKey]
        val roh = Katalog.aus(kk.json(), true)
        android.util.Log.i("CloudTest", (if (al?.name == "Nordlicht (Deluxe)" && al.jahr == 2019 && al.stuecke[0].titel == "Aufbruch – neu abgemischt" &&
            roh?.rohStuecke?.first { it.pfad == stuecke[0].pfad }?.titel == "Aufbruch" && roh.korrekturen.size == 1) "OK " else "FALSCH ") +
            "Album-Korrektur: „${al?.name}“ ${al?.jahr}, Titel 1 „${al?.stuecke?.get(0)?.titel}“, Datei-Titel bleibt „${roh?.rohStuecke?.first { it.pfad == stuecke[0].pfad }?.titel}“")
        schritt = 43; warten(3000); foto("38_album_korrigiert")

        Thema.wahl.value = Erscheinung.HELL
        schritt = 17; warten(12000)
        Meldungen.zeigen("3 Dateien hochgeladen"); foto("22_app_ohne_server_hell")
        Thema.wahl.value = Erscheinung.DUNKEL; warten(1000); foto("23_app_ohne_server_dunkel")
        Thema.wahl.value = Erscheinung.HELL
        schritt = 18; warten(3000); foto("24_entsperren_hell")

        // Regeln ohne Oberfläche prüfen (landet im Log, Tag CloudTest)
        val e = Eintrag("IMG_0042.JPG", false, 1, 1_732_406_400L, "x")
        listOf(
            Regeln(suchen = "IMG_", ersetzen = "Foto ") to "Foto 0042.JPG",
            Regeln(ganzErsetzen = true, ersetzen = "Urlaub", nummerieren = true, start = "7", stellen = "3") to "Urlaub 007.JPG",
            Regeln(vorne = "A-", hinten = "-Z") to "A-IMG_0042-Z.JPG",
            Regeln(datum = true, datumWert = 1_732_406_400_000L, datumStelle = Stelle.VORNE) to "2024-11-24 IMG_0042.JPG",
            Regeln(meta = listOf(MetaRegel("kamera", Stelle.HINTEN), MetaRegel("aufnahme", Stelle.VORNE))) to "2023-07-14 IMG_0042 Pixel 7.JPG",
            Regeln(vorne = "Urlaub ", nummerieren = true, nummerStelle = Stelle.VORNE, start = "1", stellen = "2") to "Urlaub 01 IMG_0042.JPG",
        ).forEach { (regel, soll) ->
            val ist = neuerName(e, 0, regel, mapOf("kamera" to "Pixel 7", "aufnahme" to "2023-07-14"))
            android.util.Log.i("CloudTest", (if (ist == soll) "OK " else "FALSCH ") + "$ist (soll $soll)")
        }
        listOf(0L to "", jetzt to "heute", jetzt - tag to "gestern").forEach { (z, anfang) ->
            val ist = datumText(z)
            android.util.Log.i("CloudTest", (if (ist.startsWith(anfang)) "OK " else "FALSCH ") + "datumText: „$ist“ (soll mit „$anfang“ beginnen)")
        }
        val da = listOf("Musik", "Fotos")
        listOf("" to null, "  Hörbücher " to null, "musik" to "gibt es", "a/b" to "ohne", ".." to "geht nicht", "Party 🎉" to "Emojis", "x".repeat(256) to "zu lang")
            .forEach { (name, soll) ->
                val ist = namensProblem(name, da)
                val ok = if (soll == null) ist == null else ist?.contains(soll) == true
                android.util.Log.i("CloudTest", (if (ok) "OK " else "FALSCH ") + "namensProblem(„${name.take(20)}“) = $ist")
            }
    }
}
