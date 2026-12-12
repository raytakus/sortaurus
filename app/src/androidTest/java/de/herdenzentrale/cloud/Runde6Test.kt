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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream

// Runde 28.11.: Kopieren/Verschieben (auch Ordner, auch zwischen Clouds), Herunterladen, Mehrfachauswahl, Aktionsmenü,
// Startseite nach Cloud getrennt, Mehr-Bubbles, Speicher-Übersicht, Bereiche mit allen Sammlungen, Foto-Liste, Musik-Ansichten.
class Runde6Test {
    @get:Rule val regel = createAndroidComposeRule<ComponentActivity>()
    private fun log(t: String) = android.util.Log.i("CloudTest", t)
    private fun pruefen(ok: Boolean, text: String) = log((if (ok) "OK " else "FALSCH ") + text)
    private fun warten(ms: Long) { val ende = System.currentTimeMillis() + ms; regel.waitUntil(ms + 5000) { System.currentTimeMillis() >= ende } }
    private fun shell(befehl: String) { InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(befehl).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
    private fun foto(name: String) { warten(1500); shell("screencap -p /data/local/tmp/fotos/$name.png"); log("Foto $name") }
    private fun da(text: String) = runCatching { regel.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)

    private fun bild(a: Long, z: Long): ByteArray {
        val b = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)
        Canvas(b).drawRect(0f, 0f, 800f, 600f, Paint().apply { shader = LinearGradient(0f, 0f, 800f, 600f, a.toInt(), z.toInt(), Shader.TileMode.CLAMP) })
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }

    @Test
    fun runde6() = runBlocking<Unit> {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        shell("mkdir -p /data/local/tmp/fotos")
        regel.runOnUiThread { Konto.laden(c); Offline.bereit(c); Bereiche.laden(c); Sammlungen.laden(c); Fotos.laden(c); Musik.laden(c); MedienAnsichten.laden(c); Ansichten.laden(c) }
        Fotos.warten()

        // 1. Kopieren und Verschieben über die Tür – auch ganze Ordner, auch zwischen zwei Clouds
        val a = SpeicherTest.ProbeSpeicher("t1aaaa", c); val b = SpeicherTest.ProbeSpeicher("t2bbbb", c)
        Speicherorte.anmelden("t1aaaa", a); Speicherorte.anmelden("t2bbbb", b)
        Api.bytesSpeichern("t1aaaa~root", "/Projekt/Plaene", "grundriss.txt", "Wand".toByteArray())
        Api.bytesSpeichern("t1aaaa~root", "/Projekt", "angebot.txt", "100 €".toByteArray())
        Api.kopieren("t1aaaa~root", "/Projekt", "t2bbbb~root", "/Archiv", ordner = true)
        pruefen(String(b.dateien["/Archiv/Projekt/Plaene/grundriss.txt"] ?: ByteArray(0)) == "Wand" && a.dateien.size == 2,
            "Ordner zwischen Clouds kopiert (Quelle bleibt): ${b.dateien.keys}")
        Api.kopieren("t1aaaa~root", "/Projekt/angebot.txt", "t1aaaa~root", "/Ablage")
        pruefen(a.dateien.containsKey("/Ablage/angebot.txt") && a.dateien.containsKey("/Projekt/angebot.txt"), "Datei im selben Speicher kopiert (Ausweichweg)")
        Api.verschieben("t1aaaa~root", "/Projekt", "t2bbbb~root", "/Neu", ordner = true)
        pruefen(b.dateien.containsKey("/Neu/Projekt/angebot.txt") && a.dateien.keys.none { it.startsWith("/Projekt/") },
            "Ordner zwischen Clouds verschoben (Quelle weg): ${a.dateien.keys}")

        // 2. Herunterladen in den Download-Ordner (Download/Sortaurus)
        val name = "probe-${System.currentTimeMillis() % 100000}.txt"
        Download.schreiben(c, name) { it.write("Inhalt".toByteArray()) }
        val gefunden = if (android.os.Build.VERSION.SDK_INT >= 29) c.contentResolver.query(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(android.provider.MediaStore.Downloads.DISPLAY_NAME, android.provider.MediaStore.Downloads.RELATIVE_PATH),
            "${android.provider.MediaStore.Downloads.DISPLAY_NAME}=?", arrayOf(name), null)?.use { cur -> if (cur.moveToFirst()) cur.getString(1) else null } else "alt"
        pruefen(gefunden?.contains("Sortaurus") == true, "Im Download-Ordner: $gefunden$name")

        // 3. Beobachten: erst merken, dann nur Neues melden
        val o = Objekt("t1aaaa~root", "Probe", "/Ablage", true)
        val an = Beobachtet.umschalten(c, o)
        pruefen(an && Beobachtet.ist(o.repo, o.pfad), "Ordner wird beobachtet")
        Beobachtet.aktualisieren(c, Beobachtet.alle(c).first { it.optString("p") == "/Ablage" }, listOf("angebot.txt"))
        pruefen(Beobachtet.alle(c).first { it.optString("p") == "/Ablage" }.optJSONArray("namen")?.length() == 1, "Bekannte Namen gemerkt")
        pruefen(!Beobachtet.umschalten(c, o) && !Beobachtet.ist(o.repo, o.pfad), "Beobachten wieder aus")

        // 4. Ordner mit Bildern für die Auswahl; Bibliotheken zweier Clouds für die Startseite
        listOf(0xFFE8743B to 0xFFF5C26B, 0xFF3E63DD to 0xFF8FB4EC, 0xFF2E7D4F to 0xFFA8D672).forEachIndexed { i, (x, y) ->
            Api.bytesSpeichern("t1aaaa~root", "/Urlaub", "Strand $i.jpg", bild(x, y))
        }
        Api.bytesSpeichern("t1aaaa~root", "/Urlaub", "Reiseplan.pdf", "%PDF-1.4".toByteArray())
        Api.ordnerAnlegen("t1aaaa~root", "/Urlaub/Unterkünfte")
        val bibA = Bibliothek("t1aaaa~root", "Probe-Ablage", false, 0, System.currentTimeMillis() / 1000, false, false)
        val bibs = listOf(Bibliothek("1f0a2b3c-4d5e-6f70-8192-a3b4c5d6e7f8", "Meine Bibliothek", false, 3_400_000_000, System.currentTimeMillis() / 1000, false, false),
            Bibliothek("2f0a2b3c-4d5e-6f70-8192-a3b4c5d6e7f9", "Familie", false, 12_000_000_000, System.currentTimeMillis() / 1000, false, true), bibA,
            Bibliothek("t2bbbb~root", "Archiv", false, 0, System.currentTimeMillis() / 1000, false, false))
        regel.runOnUiThread { Konten.getrenntSetzen(true) }

        // Sammlungen (zwei, eine angeheftet) für die Bereiche-Karte
        val vr = SammlungsVerweis("0000-familie", "Familie", "/Rezepte", "Rezepte")
        val vp = SammlungsVerweis("0000-familie", "Familie", "/Projekte", "Projekte")
        regel.runOnUiThread {
            Sammlungen.verweise.clear(); Sammlungen.verweise += listOf(vr, vp)
            Sammlungen.inhalt[vr.schluessel] = Sammlung(vr, Vorlagen.von("rezepte").def(), emptyList(), 0, 0)
            Sammlungen.inhalt[vp.schluessel] = Sammlung(vp, Vorlagen.von("projekte").def(), emptyList(), 0, 0)
            Bereiche.loesen(vr.id); Bereiche.loesen(vp.id); Bereiche.anheften(vr)
        }

        // Fotos für die Liste
        val fo = FotoOrdner("0000-fotos", "Familienfotos", "/")
        val jetzt = FotoZeit.jetzt()
        val fotos = (0 until 8).map { i ->
            Foto(fo.repo, "/Kamera/${if (i % 3 == 0) "VID_$i.mp4" else "IMG_$i.jpg"}", "p$i", 2_400_000L + i * 100_000, 0, zeit = jetzt - i * 86_400_000L * 9,
                breite = 4032, hoehe = 3024, zeitQuelle = Foto.Z_AUFNAHME, kamera = "Pixel 8", dauer = if (i % 3 == 0) 42_000 else 0, gelesen = true)
        }
        regel.runOnUiThread {
            Fotos.ordner.toList().forEach { Fotos.ordnerEntfernen(it) }; Fotos.ordnerHinzufuegen(fo)
            Fotos.katalogSetzen(FotoKatalog(fo, fotos, emptyMap(), null, System.currentTimeMillis(), true))
        }

        // Musik: zwei Alben für die Ansichten
        val mo = MusikOrdner("r1", "Musik", "/Musik")
        fun st(p: String, t: String, k: String, al: String, j: Int, n: Int) = Stueck(p, "id$p", 1000, 0, t, k, al, k, "Pop", j, n, 0, 215_000, false)
        val kat = Katalog.leer(mo, true).mit(stuecke = listOf(st("/Musik/A/1.mp3", "Aufbruch", "Nordlicht", "Polarnacht", 2019, 1),
            st("/Musik/A/2.mp3", "Eis", "Nordlicht", "Polarnacht", 2019, 2), st("/Musik/B/1.mp3", "Sommerregen", "Die Wellen", "Küste", 2023, 1)))
        regel.runOnUiThread { Musik.ordnerSetzen(mo); Musik.katalogSetzen(kat, speichern = false); MedienAnsichten.setzen("musik-alben", MedienAnsicht.LISTE) }

        val schritt = mutableIntStateOf(0)
        val auswahl = mutableStateOf(setOf<String>())
        regel.setContent {
            CloudThema {
                Box(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding()) {
                    when (schritt.intValue) {
                        0 -> OrdnerSeite(Seite.Ordner(bibA, "/Urlaub"), {}, {}, {}, {}, {})
                        1 -> AktionenBlatt(Ziel(bibA, bibA.id, bibA.name, "/Urlaub/Strand 0.jpg", false, null), {}) {}
                        2 -> StartProbe(bibs, neu = {})
                        3 -> MehrMenue(Reiter.VIDEOS, listOf(Reiter.VIDEOS, Reiter.SAMMLUNGEN, Reiter.OFFLINE), {}, {})
                        4 -> LazyColumn { item { SpeicherKarte() }; item { DateienEinstellungen() } }
                        5 -> LazyColumn { item { BereicheKarte() } }
                        6 -> FotoListe(Fotos.alle, "zeit", auswahl, {})
                        7 -> MusikListe("alben", {}, {})
                        8 -> StandardWahlFenster(listOf(probeCloud(), Cloud("w1a2b3c", Anbieter.WEBDAV, "Box", "probe @ box.example")), {}) {}
                    }
                }
            }
        }
        warten(3000); foto("300_ordner")
        runCatching { regel.onAllNodes(hasText("Strand 1.jpg")).onFirst().performTouchInput { longClick() } }.onFailure { log("FALSCH Lange drücken: ${it.message}") }
        warten(800)
        runCatching { regel.onAllNodes(hasText("Strand 2.jpg")).onFirst().performClick() }
        warten(800)
        pruefen(da("2 gewählt") && da("Verschieben") && da("Herunterladen"), "Mehrfachauswahl mit Leiste")
        foto("301_auswahl")
        schritt.intValue = 1; warten(1500)
        pruefen(da("Kopieren …") && da("Verschieben …") && da("Umbenennen") && da("Löschen") && da("Herunterladen"), "Aktionsmenü vollständig")
        foto("302_aktionen")
        schritt.intValue = 2; warten(1500)
        pruefen(da("Seafile") && da("Clouds") || da("Cloud"), "Startseite: Clouds als Einträge (seit Runde 7)")
        foto("303_start_getrennt")
        schritt.intValue = 3; warten(1500); foto("304_mehr_bubbles")
        schritt.intValue = 4; warten(3000); foto("305_speicher")
        schritt.intValue = 5; warten(1500)
        pruefen(da("Projekte") && da("Sammlung als eigener Bereich"), "Alle Sammlungen in den Bereichen")
        foto("306_bereiche")
        schritt.intValue = 6; warten(2000); foto("307_foto_liste")
        schritt.intValue = 7; warten(1500)
        pruefen(da("Polarnacht") && da("Nordlicht · 2019"), "Musik-Alben als Liste")
        foto("308_musik_liste")
        regel.runOnUiThread { MedienAnsichten.setzen("musik-alben", MedienAnsicht.DETAILS) }
        warten(1200); foto("309_musik_details")
        schritt.intValue = 8; warten(1500); foto("310_standard_wahl")

        Speicherorte.abmelden("t1aaaa"); Speicherorte.abmelden("t2bbbb")
        log("Runde6-Test zu Ende")
    }
}
