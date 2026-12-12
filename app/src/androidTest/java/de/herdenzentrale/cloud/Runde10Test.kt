package de.herdenzentrale.cloud

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

// Runde 10: Personen (strenger Abgleich, feste Zuordnung, Umsortieren), Fotos ausblenden/umziehen (Schlüssel umschreiben),
// „Im Ordner zeigen“ (Hervorheben), Ordnerauswahl merkt „Zuletzt benutzt“ und sperrt den eigenen Ordner, Umzugsdatei
// (packen/auspacken, falsches Passwort), Über-Seite, Angepinnt-Leiste, App-Kennung. Nur erzeugte Daten.
class Runde10Test {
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
    private fun einheit(seed: Int, n: Int = 128): FloatArray { val r = java.util.Random(seed.toLong()); return GesichtErkennung.normiert(FloatArray(n) { r.nextGaussian().toFloat() }) }
    private fun mische(a: FloatArray, b: FloatArray, t: Float) = GesichtErkennung.normiert(FloatArray(a.size) { a[it] * (1 - t) + b[it] * t })

    @Test
    fun runde10() = runBlocking<Unit> {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        shell("mkdir -p /data/local/tmp/fotos"); shell("cmd statusbar collapse")
        regel.runOnUiThread { Konto.laden(c); Offline.bereit(c); Bereiche.laden(c); Fotos.laden(c); Ansichten.laden(c); MedienAnsichten.laden(c); Impressions.laden(c); Sammlungen.laden(c) }
        Fotos.warten()

        // ── 1. App-Kennung ──
        pruefen(c.packageName == "app.sortaurus", "App-Kennung ${c.packageName}")
        pruefen(Konto.HEIM_STANDARD.isEmpty() && Konto.FERN_STANDARD.isEmpty(), "Keine eingebauten Serveradressen")

        // ── 2. Personen: strenger Abgleich – Ähnliches (Geschwister) wird eigene Person, Gleiches bleibt zusammen ──
        val a = einheit(1); val fremd = einheit(2)
        val mitglieder = HashMap<String, MutableList<FloatArray>>()
        val pA = Personen.zuordnen(a, mitglieder)
        val pA2 = Personen.zuordnen(mische(a, einheit(3), 0.25f), mitglieder)          // dieselbe Person, etwas anders
        // ähnlich, aber jemand anderes: Kosinus 0,44 – über der alten Schwelle (0,42, verschmolz), unter der neuen
        var lo = 0f; var hi = 1f
        repeat(40) { val m = (lo + hi) / 2; if (GesichtErkennung.kosinus(a, mische(a, fremd, m)) > 0.44f) lo = m else hi = m }
        val aehnlich = mische(a, fremd, lo)
        val k = GesichtErkennung.kosinus(a, aehnlich)
        val pB = Personen.zuordnen(aehnlich, mitglieder)
        pruefen(pA == pA2, "Gleiche Person bleibt zusammen")
        pruefen(pB != pA, "Ähnliches Gesicht (Kosinus ${"%.2f".format(k)}) wird eigene Person (Schwelle ${Personen.STRENG})")

        // ── 3. Feste Gesichter, Ausgeblendetes: speichern, zusammenführen, Schlüssel umschreiben ──
        val box = floatArrayOf(0.31f, 0.22f, 0.12f, 0.16f)
        val gk = GesichtFest.schluessel("r~x:/Fotos/a.jpg", box)
        var d = FotoDaten(gesichter = mapOf(gk to GesichtFest("p1", setOf("p0"))), ausgeblendet = mapOf("r~x:/Fotos/scan.jpg" to (true to 5L)),
            alben = mapOf("al" to FotoAlbum("al", "Urlaub", listOf("r~x:/Fotos/a.jpg", "r~x:/Fotos/b.jpg"), "r~x:/Fotos/a.jpg")))
        val rund = FotoDaten.aus(d.json())
        pruefen(rund.gesichter[gk]?.person == "p1" && rund.gesichter[gk]?.nicht == setOf("p0") && rund.ausgeblendet["r~x:/Fotos/scan.jpg"]?.first == true,
            "Feste Gesichter und Ausgeblendetes überstehen JSON")
        val neuer = FotoDaten(gesichter = mapOf(gk to GesichtFest("-", geaendert = System.currentTimeMillis() + 1000)))
        pruefen(FotoDaten.zusammen(rund, neuer).gesichter[gk]?.person == "-", "Zusammenführen: neuere Festlegung gewinnt")
        d = rund.umschreiben { x -> if (x == "r~x:/Fotos/a.jpg") "r~x:/Projekte/a.jpg" else null }!!
        pruefen(d.alben["al"]?.fotos?.first() == "r~x:/Projekte/a.jpg" && d.alben["al"]?.titel == "r~x:/Projekte/a.jpg" &&
            d.gesichter.keys.first().startsWith("r~x:/Projekte/a.jpg|"), "Verschieben nimmt Album, Titelbild und Gesicht mit")
        pruefen(rund.umschreiben { null } == null, "Nichts betroffen → nichts geschrieben")

        // ── 5. Oberfläche ──
        val dav = if (erreichbar("http://10.0.2.2:8090/")) FremdKonto(FremdKonto.neueId(Anbieter.WEBDAV), Anbieter.WEBDAV, "Box", "http://10.0.2.2:8090", "probe") else null
        if (dav != null) { Konten.liste.toList().forEach { Konten.entfernen(it.id) }; Konten.hinzufuegen(dav, "probe-Passwort-123"); Clouds.alleLaden() }
        val bib = dav?.let { Clouds.stand[it.id]?.bibs?.firstOrNull() }
        if (bib == null) log("FALSCH WebDAV-Testserver nicht erreichbar – Oberflächenteil ohne Cloud")
        val filme = bib?.let { Api.ordner(it.id, "/Filme") }.orEmpty()
        val markiert = filme.firstOrNull { !it.ordner }?.name ?: "xvid-probe.avi"
        Ablagen.laden(c); Ablagen.zuletzt.clear()
        Schnellzugriff.pinsSetzen(emptyList())
        val schritt = mutableIntStateOf(0)
        regel.setContent {
            CloudThema {
                Box(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding()) {
                    when (schritt.intValue) {
                        0 -> UeberSeite {}
                        1 -> if (bib != null) OrdnerSeite(Seite.Ordner(bib, "/Filme", hervor = markiert), {}, {}, {}, {}, {})
                        2 -> if (bib != null) OrdnerWaehler("Verschieben nach", Ablage(bib.id, bib.name, "/Filme"), {}, verb = "verschieben",
                            gesperrt = Ablage(bib.id, bib.name, "/Filme")) {}
                        3 -> if (bib != null) OrdnerWaehler("Kopieren nach", Ablage(bib.id, bib.name, "/Filme"), {}, verb = "kopieren") {}
                        4 -> Box(Modifier.fillMaxSize()) {
                            AngepinntLeiste("dateien", listOf(LeistenEintrag("x", "Projekte", { RundKachel(Symbole.Ordner, Anbieter.WEBDAV) }) {}),
                                Modifier.align(Alignment.BottomCenter)) {}
                        }
                    }
                }
            }
        }
        warten(1200)
        pruefen(da("Über Sortaurus") && da("GNU GPL v3") && da("sortaurus@web.de"), "Über-Seite mit Lizenz und Kontakt")
        foto("r10-ueber")
        runCatching { regel.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("FFmpeg", substring = true)) }; warten(600)
        pruefen(da("FFmpeg") && da("LGPL"), "Bestandteile mit Lizenzen")
        runCatching { regel.onAllNodesWithText("FFmpeg", substring = true).onFirst().performClick() }; warten(800)
        pruefen(da("GNU LESSER GENERAL PUBLIC LICENSE") || da("Lesser General Public"), "Lizenztext FFmpeg öffnet")
        if (bib != null) {
            schritt.intValue = 1; warten(2500)
            pruefen(da(markiert), "Ordner mit hervorgehobener Datei „$markiert“")
            foto("r10-hervor")
            schritt.intValue = 2; warten(2500)
            pruefen(da("Liegt schon hier"), "Verschieben in den eigenen Ordner gesperrt")
            foto("r10-gesperrt")
            schritt.intValue = 3; warten(2500)
            runCatching { regel.onAllNodesWithText("In „Filme“ kopieren").onFirst().performClick() }; warten(600)
            pruefen(Ablagen.zuletzt.any { it.pfad == "/Filme" }, "Gewählter Ordner landet in „Zuletzt benutzt“: ${Ablagen.zuletzt.map { it.pfad }}")
        }
        schritt.intValue = 4; warten(1200)
        pruefen(da("Projekte"), "Angepinnt-Leiste zeigt den Eintrag")
        // aufräumen: andere Tests (Teilen-Direktziele) erwarten ihre eigene „Zuletzt benutzt“-Liste
        Ablagen.zuletzt.filter { it.pfad == "/Filme" }.forEach { Ablagen.vergessen(c, it) }
        if (dav != null) Konten.entfernen(dav.id)
    }
}
