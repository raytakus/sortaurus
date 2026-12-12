package de.herdenzentrale.cloud

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate

// Sammlungen im Emulator: erfundene Rezepte und Verträge (Bilder sind erzeugte Farbflächen), Bildschirmfotos nach /data/local/tmp/fotos,
// dazu Rezept-Leser (fest eingebautes Beispiel), Open Library (echte Abfrage), Fristen, Zusammenführen, Anheften.
class SammlungTest {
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

    private fun bild(a: Long, z: Long): ByteArray {
        val bmp = Bitmap.createBitmap(600, 450, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        cv.drawRect(0f, 0f, 600f, 450f, Paint().apply { shader = LinearGradient(0f, 0f, 600f, 450f, a.toInt(), z.toInt(), Shader.TileMode.CLAMP) })
        cv.drawCircle(420f, 160f, 110f, Paint().apply { color = 0x33FFFFFF })
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }

    @Test
    fun sammlungen() {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        shell("mkdir -p /data/local/tmp/fotos")
        regel.runOnUiThread { Konto.laden(c); Offline.bereit(c); Sammlungen.laden(c); Bereiche.laden(c) }

        // 1. Rezept-Leser mit einem festen Beispiel (JSON-LD wie auf Rezeptseiten üblich, mit @graph und Abschnitten)
        val html = """<html><head><script type="application/ld+json">{"@context":"https://schema.org","@graph":[{"@type":"WebPage","name":"x"},
            {"@type":["Recipe"],"name":"Kürbissuppe mit Ingwer","description":"Cremig &amp; wärmend.","image":[{"@type":"ImageObject","url":"https://example.org/k.jpg"}],
            "recipeYield":["4","4 Portionen"],"totalTime":"PT1H5M","recipeCategory":"Suppen","keywords":"Herbst, vegetarisch, schnell",
            "recipeIngredient":["1 Hokkaido","1 Stück Ingwer","500 ml Brühe"],
            "recipeInstructions":[{"@type":"HowToSection","name":"Vorbereiten","itemListElement":[{"@type":"HowToStep","text":"Kürbis würfeln."}]},
              {"@type":"HowToStep","text":"Alles 20 Minuten köcheln und pürieren."}]}]}</script></head><body></body></html>"""
        val r = SammlungNetz.rezeptAusHtml(html, "https://example.org/kuerbis")
        pruefen(r != null && r.name == "Kürbissuppe mit Ingwer" && r.zutaten.size == 3 && r.schritte.size == 2 && r.minuten == 65 &&
            r.portionen == "4" && r.bildAdresse == "https://example.org/k.jpg" && "vegetarisch" in r.schlagworte && r.beschreibung == "Cremig & wärmend.",
            "Rezept gelesen: ${r?.name}, ${r?.zutaten?.size} Zutaten, ${r?.schritte?.size} Schritte, ${r?.minuten} Min., ${r?.portionen} Portionen, Kategorie „${r?.kategorie}“")
        pruefen(SammlungNetz.minuten("PT45M") == 45 && SammlungNetz.minuten("P0DT2H") == 120, "ISO-Dauer")
        log("Markdown:\n" + r?.markdown()?.lines()?.take(6)?.joinToString("\n"))

        // 2. Open Library (echte Abfrage)
        val buch = runCatching { runBlocking { SammlungNetz.buecherSuchen("9780140328721") } }
        pruefen(buch.getOrNull()?.firstOrNull()?.titel?.contains("Fox", true) == true, "Open Library ISBN: ${buch.getOrNull()?.firstOrNull() ?: buch.exceptionOrNull()}")

        // 3. Beispielsammlungen (ohne Server: direkt in den Speicher)
        val jetzt = System.currentTimeMillis()
        val rezeptDef = Vorlagen.von("rezepte").def()
        fun fid(d: SammlungDef, n: String) = d.felder.first { it.name == n }.id
        val vr = SammlungsVerweis("0000-familie", "Familie", "/Rezepte", "Rezepte")
        val farben = listOf(0xFFE8743B to 0xFFF5C26B, 0xFF7A3E9D to 0xFFE96F8F, 0xFF2E7D4F to 0xFFA8D672, 0xFF3E63DD to 0xFF8FB4EC, 0xFFB5371F to 0xFFF5A623, 0xFF14141B to 0xFF8E4EC6)
        val rezepte = listOf(
            Triple("Kürbissuppe mit Ingwer", "Suppe", 35), Triple("Omas Apfelkuchen", "Backen", 80), Triple("Linsen-Dal", "Hauptgericht", 40),
            Triple("Pfannkuchen", "Frühstück", 20), Triple("Tomaten-Mozzarella", "Salat", 10), Triple("Schokomousse", "Dessert", 25),
        ).mapIndexed { i, (t, kat, min) ->
            val k = Sammlungen.bildSpeichern(bild(farben[i].first, farben[i].second))
            SammelEintrag("p$i", "/$t.pdf", false, t, mapOf(fid(rezeptDef, "Kategorie") to kat, fid(rezeptDef, "Zeit") to "$min", fid(rezeptDef, "Bewertung") to "${3 + i % 3}",
                fid(rezeptDef, "Portionen") to "4", fid(rezeptDef, "Schlagwörter") to if (i % 2 == 0) "vegetarisch, schnell" else "für Gäste",
                fid(rezeptDef, "Zutaten") to "1 Hokkaido\n1 Stück Ingwer\n500 ml Gemüsebrühe\n200 ml Kokosmilch", fid(rezeptDef, "Zubereitung") to "1. Kürbis würfeln.\n2. Alles köcheln und pürieren."),
                bild = k, angelegt = jetzt - i * 86_400_000L, geaendert = jetzt)
        }
        val vertragDef = Vorlagen.von("vertraege").def()
        val vv = SammlungsVerweis("0000-meine", "Meine Bibliothek", "/Verträge", "Verträge & Dokumente")
        val heute = LocalDate.now()
        val vertraege = listOf(
            Triple("Hausratversicherung", "Versicherung", heute.plusDays(7)), Triple("Stromvertrag", "Strom & Gas", heute.plusDays(45)),
            Triple("Handyvertrag", "Telefon & Internet", heute.plusDays(300)), Triple("Zeitungsabo", "Abo", heute.minusDays(3)),
        ).mapIndexed { i, (t, art, bis) ->
            SammelEintrag("v$i", "/$t", true, "", mapOf(fid(vertragDef, "Art") to art, fid(vertragDef, "Anbieter") to listOf("Allfinanz", "Stadtwerke", "Funkfix", "Tageblatt")[i],
                fid(vertragDef, "Kündbar bis") to bis.toString(), fid(vertragDef, "Kosten") to listOf("8.90", "64", "19.99", "34.5")[i]), angelegt = jetzt, geaendert = jetzt)
        }
        regel.runOnUiThread {
            Sammlungen.verweise.clear(); Sammlungen.verweise += listOf(vr, vv)
            Sammlungen.inhalt[vr.schluessel] = Sammlung(vr, rezeptDef, rezepte, jetzt, jetzt)
            Sammlungen.inhalt[vv.schluessel] = Sammlung(vv, vertragDef, vertraege, jetzt, jetzt)
        }

        // 4. Fristen: Hausrat in 7 Tagen ist heute fällig, Strom in 45 Tagen nicht
        val faellig = Fristen.faellige()
        pruefen(faellig.size == 1 && faellig[0].e.id == "v0" && faellig[0].tage == 7L, "Fristen heute: ${faellig.map { it.e.anzeigeTitel + " · " + it.text }}")

        // 5. Zusammenführen: anderes Gerät hat einen Eintrag geändert, dieses einen neuen
        val a = Sammlung(vr, rezeptDef, rezepte, jetzt, jetzt)
        val b = Sammlung(vr, rezeptDef, rezepte.map { if (it.id == "p1") it.copy(titel = "Omas bester Apfelkuchen", geaendert = jetzt + 1000) else it }, jetzt + 1000, jetzt)
        val zus = Sammlung.zusammen(a.mit(eintraege = a.eintraege + SammelEintrag("neu", null, titel = "Neu hier", geaendert = jetzt)), b)
        pruefen(zus.eintrag("p1")?.titel == "Omas bester Apfelkuchen" && zus.eintrag("neu") != null && zus.eintraege.size == 7, "Zusammenführen: ${zus.eintraege.size} Einträge")
        val json = Sammlung.aus(vr, a.json())
        pruefen(json.eintraege.size == 6 && json.def.felder.size == rezeptDef.felder.size && json.eintrag("p0")?.werte == rezepte[0].werte, "Sammlung als JSON hin und zurück")

        // 6. Anheften an die Leiste
        regel.runOnUiThread { Bereiche.anheften(vr) }
        val r1 = Bereiche.reihenfolge.firstOrNull { it.sammlung == vr.id }
        pruefen(r1 != null && r1.titel == "Rezepte" && reiterSymbole(r1).first == Symbole.Rezept, "Angeheftet: ${Bereiche.reihenfolge.map { it.titel }}")

        // 7. Bildschirmfotos
        val schritt = mutableIntStateOf(0)
        regel.setContent {
            CloudThema {
                Box(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding()) {
                    when (schritt.intValue) {
                        0 -> Column(Modifier.fillMaxSize()) { Box(Modifier.weight(1f)) { SammlungStart {} }; UntereLeiste(Reiter.SAMMLUNGEN, Bereiche.sichtbar) {} }
                        1 -> SammlungUebersicht(vr.id, {}, {})
                        2 -> SammlungUebersicht(vv.id, {}, {})
                        3 -> EintragSeite(vr.id, "p0", {}, {})
                        4 -> EintragBearbeiten(vr.id, "p0", {}, {})
                        5 -> SammlungEinstellungen(vr.id, {}, {})
                        6 -> SammlungNeu({}, {})
                        7 -> EintragSeite(vv.id, "v0", {}, {})
                        8 -> MehrereBearbeiten(vr.id, listOf("p0", "p1", "p2"), {})
                    }
                }
            }
        }
        val m = c.resources.displayMetrics
        fun hoch() = shell("input swipe ${m.widthPixels / 2} ${m.heightPixels * 4 / 5} ${m.widthPixels / 2} ${m.heightPixels / 5} 500")
        Thema.wahl.value = Erscheinung.HELL
        warten(3000); foto("90_sammlungen_start")
        schritt.intValue = 1; warten(3000); foto("91_rezepte"); hoch(); foto("92_rezepte_weiter")
        Thema.wahl.value = Erscheinung.DUNKEL
        schritt.intValue = 2; warten(3000); foto("93_vertraege_dunkel")
        Thema.wahl.value = Erscheinung.HELL
        schritt.intValue = 3; warten(3000); foto("94_rezept"); hoch(); foto("95_rezept_unten")
        schritt.intValue = 4; warten(2500); foto("96_rezept_bearbeiten"); hoch(); foto("97_rezept_bearbeiten_unten")
        schritt.intValue = 5; warten(2500); foto("98_einstellungen"); hoch(); foto("99_einstellungen_felder")
        schritt.intValue = 6; warten(2500); foto("100_neue_sammlung")
        Thema.wahl.value = Erscheinung.DUNKEL
        schritt.intValue = 7; warten(2500); foto("101_vertrag_dunkel")
        Thema.wahl.value = Erscheinung.HELL
        schritt.intValue = 8; warten(2500); foto("102_mehrere_bearbeiten"); hoch(); foto("103_mehrere_bearbeiten_unten")

        // aufräumen
        regel.runOnUiThread { Bereiche.loesen(vr.id) }
        pruefen(Bereiche.reihenfolge.none { it.sammlung != null }, "Gelöst: ${Bereiche.reihenfolge.map { it.titel }}")
        log("Sammlungstest zu Ende")
    }
}
