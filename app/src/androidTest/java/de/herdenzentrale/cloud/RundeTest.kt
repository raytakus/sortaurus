package de.herdenzentrale.cloud

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test

// Änderungsrunde 27.11.: Umbenennen (Eingaben gingen beim Neuzeichnen verloren), Sammlungs-Cover, Künstlerbild,
// Notizen, Projektseite. Nur erzeugte Daten, keine echten Fotos.
class RundeTest {
    @get:Rule val regel = createAndroidComposeRule<ComponentActivity>()
    private fun log(t: String) = android.util.Log.i("CloudTest", t)
    private fun pruefen(ok: Boolean, text: String) = log((if (ok) "OK " else "FALSCH ") + text)
    private fun warten(ms: Long) { val ende = System.currentTimeMillis() + ms; regel.waitUntil(ms + 5000) { System.currentTimeMillis() >= ende } }
    private fun shell(befehl: String) { InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(befehl).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
    private fun foto(name: String) { warten(1200); shell("screencap -p /data/local/tmp/fotos/$name.png"); log("Foto $name") }
    private fun da(text: String) = runCatching { regel.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
    // In Listen erst hinscrollen (nicht sichtbare Zeilen gibt es noch gar nicht)
    private fun zu(text: String, genau: Boolean = false) = runCatching {
        regel.onAllNodes(androidx.compose.ui.test.hasScrollToNodeAction()).onFirst()
            .performScrollToNode(androidx.compose.ui.test.hasText(text, substring = !genau))
    }

    // Fehler aus 1.0.47: Wurde der Bildschirm von außen neu gezeichnet, setzte das Werkzeug alle Eingaben zurück
    // (Schalter sprangen zurück, das gewählte Datum ging verloren). Hier zeichnet ein Zähler den Gastgeber laufend neu.
    @Test
    fun umbenennenBehaeltEingaben() {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        shell("mkdir -p /data/local/tmp/fotos")
        regel.runOnUiThread { Konto.laden(c); Offline.bereit(c); Bereiche.laden(c) }
        val eintraege = listOf("IMG_1.jpg", "IMG_2.jpg", "IMG_3.jpg").mapIndexed { i, n -> Eintrag(n, false, 1000L * (i + 1), 1_732_400_000L + i * 86_400L, "id$i") }
        var takt by mutableIntStateOf(0)
        regel.setContent {
            CloudThema {
                Box(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding()) {
                    // Der Ordnername ändert sich mit dem Takt → das Werkzeug wird wie in der App neu aufgerufen
                    UmbenennenWerkzeug("Urlaub " + (takt % 2), eintraege, Sortierung.NAME, null, {}, {})
                }
            }
        }
        warten(1500)
        zu("Nummerierung"); regel.onNodeWithText("Nummerierung").performClick()
        zu("Datum"); regel.onNodeWithText("Datum").performClick()
        repeat(6) { takt++; warten(250) }
        val heute = java.time.LocalDate.now().toString()
        zu(heute)
        pruefen(da(heute), "Datum-Schalter bleibt an (Knopf $heute sichtbar)")
        zu("IMG_1 001")
        pruefen(da("IMG_1 001"), "Nummerierung bleibt an (IMG_1 001 in der Vorschau)")
        pruefen(da("3 Dateien umbenennen"), "Umbenennen-Knopf bereit")
        foto("200_umbenennen_schalter")
        zu(heute, genau = true); regel.onAllNodesWithText(heute).onFirst().performClick()
        warten(1500); foto("201_umbenennen_kalender")
        val tag = if (java.time.LocalDate.now().dayOfMonth == 15) "16" else "15"
        // eigener Kalender (Kalender.kt): Tage sind einfache Texte
        runCatching { regel.onAllNodesWithText(tag).onFirst().performClick() }.onFailure { log("FALSCH Tag $tag nicht antippbar: ${it.message}") }
        warten(500)
        regel.onNodeWithText("Fertig").performClick()
        repeat(4) { takt++; warten(250) }
        val gewaehlt = java.time.LocalDate.now().withDayOfMonth(tag.toInt()).toString()
        zu(gewaehlt); pruefen(da(gewaehlt), "Gewähltes Datum übernommen ($gewaehlt)")
        zu("$gewaehlt IMG_1"); pruefen(da("$gewaehlt IMG_1"), "Neuer Name mit gewähltem Datum vorne")
        foto("202_umbenennen_datum")
        log("Umbenennen-Test zu Ende")
    }

    private fun verlauf(a: Long, z: Long): ByteArray {
        val bmp = android.graphics.Bitmap.createBitmap(900, 400, android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(bmp).drawRect(0f, 0f, 900f, 400f, android.graphics.Paint().apply {
            shader = android.graphics.LinearGradient(0f, 0f, 900f, 400f, a.toInt(), z.toInt(), android.graphics.Shader.TileMode.CLAMP) })
        return java.io.ByteArrayOutputStream().also { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }

    // Notizen: Markdown-Regeln, Leseansicht mit Kästchen, Editor mit Formatleiste (lokale Datei – ohne Server)
    @Test
    fun notizen() {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        shell("mkdir -p /data/local/tmp/fotos")
        regel.runOnUiThread { Konto.laden(c); Offline.bereit(c); Bereiche.laden(c) }
        val text = "# Umbau Bad\n\nTermin mit **Fliesenleger** am *Freitag*, siehe [Angebot](https://example.org/angebot).\n\n## Offen\n" +
            "- [x] Fliesen aussuchen\n- [ ] Armaturen bestellen\n- [ ] Silikon `weiß`\n\n1. Ausmessen\n2. Bestellen\n\n> Nicht vor März anfangen\n\n---\nEnde"
        val b = Markdown.bloecke(text)
        val punkte = b.filterIsInstance<MdBlock.Punkt>()
        pruefen(b.first() is MdBlock.Ueberschrift && punkte.size == 5 && punkte[0].haken == true && punkte[1].haken == false && punkte[3].marke == "1." &&
            b.any { it is MdBlock.Zitat } && b.any { it == MdBlock.Linie }, "Markdown-Blöcke: ${b.map { it::class.simpleName }}")
        val abgehakt = Markdown.abhaken(text, punkte[1].zeile)
        pruefen(abgehakt.contains("- [x] Armaturen bestellen") && Markdown.abhaken(abgehakt, punkte[1].zeile) == text, "Abhaken hin und zurück")
        fun tf(t: String, a: Int, e: Int = a) = androidx.compose.ui.text.input.TextFieldValue(t, androidx.compose.ui.text.TextRange(a, e))
        val weiter = NotizFormat.listeFortsetzen(tf("- [ ] Milch", 11), tf("- [ ] Milch\n", 12))
        pruefen(weiter.text == "- [ ] Milch\n- [ ] " && weiter.selection.min == 18, "Checkliste geht mit Eingabe weiter: ${weiter.text.replace("\n", "⏎")}")
        val nummer = NotizFormat.listeFortsetzen(tf("2. Eier", 7), tf("2. Eier\n", 8))
        pruefen(nummer.text == "2. Eier\n3. ", "Nummer zählt weiter: ${nummer.text.replace("\n", "⏎")}")
        val ende = NotizFormat.listeFortsetzen(tf("- Milch\n- ", 10), tf("- Milch\n- \n", 11))
        pruefen(ende.text == "- Milch\n", "Leerer Punkt beendet die Liste: ${ende.text.replace("\n", "⏎")}")
        pruefen(NotizFormat.umschliessen(tf("ganz wichtig", 5, 12), "**").text == "ganz **wichtig**", "Fett um die Markierung")
        pruefen(NotizFormat.zeilenMarke(tf("Eier\nMilch", 0, 10), "- [ ] ").text == "- [ ] Eier\n- [ ] Milch", "Checkliste für zwei Zeilen")
        pruefen(NotizFormat.ueberschrift(tf("Titel", 2)).text == "# Titel" && NotizFormat.ueberschrift(tf("### Titel", 2)).text == "Titel", "Überschrift-Stufen")

        val datei = java.io.File(c.cacheDir, "test-notizen/Umbau Bad.md").apply { parentFile?.mkdirs(); writeText(text) }
        regel.setContent {
            CloudThema {
                Box(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding()) {
                    NotizSeite(Quelle.Lokal(datei), "Projekte › Umbau Bad", {}, {}, {})
                }
            }
        }
        warten(2500); foto("210_notiz_lesen")
        runCatching { regel.onNode(androidx.compose.ui.test.hasContentDescription("offen")).performClick() }
            .onFailure { runCatching { regel.onAllNodes(androidx.compose.ui.test.hasContentDescription("offen")).onFirst().performClick() } }
        warten(2500)
        pruefen(datei.readText().contains("- [x] Armaturen bestellen"), "Kästchen in der Leseansicht abgehakt und gespeichert")
        foto("211_notiz_abgehakt")
        regel.onNode(androidx.compose.ui.test.hasContentDescription("Bearbeiten")).performClick()
        warten(2000); foto("212_notiz_editor")
        log("Notizen-Test zu Ende")
    }

    // Projekte: Vorlage, Projektseite mit erzeugtem Inhalt, Sammlungs-Cover; Künstler-Menü
    @Test
    fun projekteUndCover() {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        shell("mkdir -p /data/local/tmp/fotos")
        regel.runOnUiThread { Konto.laden(c); Offline.bereit(c); Sammlungen.laden(c); Bereiche.laden(c); Musik.laden(c) }
        val jetzt = System.currentTimeMillis()
        val def0 = Vorlagen.von("projekte").def()
        pruefen(def0.art == EintragArt.ORDNER && def0.felder.map { it.name } == listOf("Status", "Frist", "Beteiligte") && def0.felder[1].erinnern,
            "Vorlage Projekte: ${def0.felder.map { it.name + "/" + it.typ }}")
        val cover = Sammlungen.bildSpeichern(verlauf(0xFFD9465F, 0xFF5B4CF5), Sammlungen.COVER_MAX)
        val def = def0.copy(cover = cover)
        pruefen(SammlungDef.aus(def.json()).cover == cover && cover != null, "Cover übersteht JSON: $cover")
        fun fid(n: String) = def.felder.first { it.name == n }.id
        val v = SammlungsVerweis("0000-projekte", "Meine Bibliothek", "/Projekte", "Projekte")
        val projekte = listOf(Triple("Umbau Bad", "Läuft", 12L), Triple("Gartenhaus", "Geplant", 60L), Triple("Steuererklärung", "Wartet", 4L), Triple("Fotobuch 2026", "Idee", 0L))
            .mapIndexed { i, (t, st, tage) ->
                SammelEintrag("pr$i", "/$t", true, "", buildMap {
                    put(fid("Status"), st); if (tage > 0) put(fid("Frist"), java.time.LocalDate.now().plusDays(tage).toString())
                    put(fid("Beteiligte"), listOf("Alex, Sam", "Alex", "Steuerbüro", "Sam")[i])
                }, angelegt = jetzt - i * 86_400_000L, geaendert = jetzt)
            }
        regel.runOnUiThread {
            Sammlungen.verweise.clear(); Sammlungen.verweise += v
            Sammlungen.inhalt[v.schluessel] = Sammlung(v, def, projekte, jetzt, jetzt)
        }
        fun e(n: String, ordner: Boolean = false, alter: Long = 0) = Eintrag(n, ordner, if (ordner) 0 else 120_000L, jetzt / 1000 - alter, "id-$n")
        val inhalt = ProjektDateien(listOf(e("Notizen", true), e("Angebot Fliesen.pdf", alter = 86_400), e("Scan 2026-11-20 10.15.pdf", alter = 600_000),
            e("Grundriss.png", alter = 3600), e("Foto 2026-11-27 09.12.31.jpg", alter = 7200), e("Ideen.md", alter = 50), e("Rechnungen", true)),
            "Notizen", listOf(e("Besprechung Fliesenleger.md", alter = 9000), e("Einkaufsliste Baumarkt.md", alter = 200_000)))
        val schritt = mutableIntStateOf(0)
        regel.setContent {
            CloudThema {
                Box(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding()) {
                    when (schritt.intValue) {
                        0 -> SammlungStart {}
                        1 -> SammlungUebersicht(v.id, {}, {})
                        2 -> androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize()) {
                            item { androidx.compose.material3.Text("Umbau Bad", style = Schrift.anzeige, color = Farbe.text, modifier = Modifier.padding(20.dp)) }
                            item { ProjektBereich(v, projekte[0], {}, vorgabe = inhalt) { _, _ -> } }
                        }
                        3 -> SammlungEinstellungen(v.id, {}, {})
                        4 -> SammlungNeu({}, {})
                        5 -> KuenstlerSeite("Eminem", {}, {})
                        6 -> KuenstlerBildSucheSeite("Eminem") {}
                    }
                }
            }
        }
        warten(2000); foto("220_sammlungen_cover")
        schritt.intValue = 1; warten(1500); foto("221_projekte_uebersicht")
        schritt.intValue = 2; warten(1500); foto("222_projektseite")
        pruefen(da("Besprechung Fliesenleger") && da("Angebot Fliesen.pdf") && da("Rechnungen") && da("Neue Notiz"), "Projektseite zeigt Notizen, Dokumente, Ordner, Knöpfe")
        pruefen(!da("Scannen") || Scanner.verfuegbar(c), "Scannen nur mit Play-Diensten (hier ${if (Scanner.verfuegbar(c)) "da" else "nicht da"})")
        schritt.intValue = 3; warten(1500); foto("223_sammlung_einstellungen_cover")
        schritt.intValue = 4; warten(1500); foto("224_vorlagen")

        // Künstler: Eminem nur auf einem Soundtrack (Album-Interpret „Soundtrack“) bekommt jetzt auch eine Bildsuche; Name ändern führt zusammen
        val mo = MusikOrdner("r1", "Musik", "/Musik")
        fun st(p: String, t: String, k: String, a: String, ak: String) = Stueck(p, "id$p", 1000, 0, t, k, a, ak, "Hip-Hop", 2002, 1, 0, 200_000, false)
        val nurSoundtrack = Katalog.leer(mo, true).mit(stuecke = listOf(st("/Musik/8 Mile.mp3", "8 Mile", "Eminem", "8 Mile", "Soundtrack")))
        pruefen(nurSoundtrack.kuenstler.any { it.name == "Eminem" && it.alben.isEmpty() } && MusikNetz.echterKuenstler("Eminem") &&
            !MusikNetz.echterKuenstler("Soundtrack") && !MusikNetz.echterKuenstler("V.A."), "Eminem ohne eigenes Album wird gesucht, Sammelnamen nicht")
        val kat = nurSoundtrack.mit(stuecke = nurSoundtrack.rohStuecke + st("/Musik/Real Slim Shady.mp3", "The Real Slim Shady", "Slim Shady", "Marshall Mathers LP", "Slim Shady"))
        val umb = kat.mit(kuenstlerNamen = mapOf(norm("Slim Shady") to "Eminem"))
        val mm = umb.alben.first { it.name == "Marshall Mathers LP" }
        pruefen(umb.kuenstler.count { norm(it.name) == "eminem" } == 1 && umb.kuenstler.size == 1 && mm.kuenstler == "Eminem" &&
            mm.schluessel == kat.alben.first { it.name == "Marshall Mathers LP" }.schluessel && umb.kuenstlerNach[norm("Eminem")]?.alben?.size == 1,
            "Name von Hand führt zusammen: ${umb.kuenstler.map { it.name + " (" + it.stuecke.size + ")" }}, Albumschlüssel bleibt")
        pruefen(Katalog.aus(umb.json(), true)?.kuenstlerNamen == umb.kuenstlerNamen, "Künstlernamen übersteht JSON")
        regel.runOnUiThread { Musik.ordnerSetzen(mo); Musik.katalogSetzen(umb, speichern = false) }
        schritt.intValue = 5
        warten(1500)
        regel.onAllNodes(androidx.compose.ui.test.hasContentDescription("Mehr")).onFirst().performClick()
        warten(1500); foto("230_kuenstler_menue")
        schritt.intValue = 6
        warten(8000); foto("231_kuenstler_bildsuche")
        log("Projekte-Test zu Ende")
    }
}
