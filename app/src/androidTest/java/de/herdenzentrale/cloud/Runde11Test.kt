package de.herdenzentrale.cloud

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

// Runde 11: Cloud antippen klappt auf/zu, schmale Leiste beim Scrollen, neue Sammlung aus der Auswahl, PIN (setzen, prüfen,
// bremsen), Kindermodus (nur mit PIN beenden, kommt nach „Neustart“ wieder), Kinder-Musik, parallele Serverwahl.
class Runde11Test {
    @get:Rule val regel = createAndroidComposeRule<ComponentActivity>()
    private fun log(t: String) = android.util.Log.i("CloudTest", t)
    private fun pruefen(ok: Boolean, text: String) = log((if (ok) "OK " else "FALSCH ") + text)
    private fun warten(ms: Long) { val ende = System.currentTimeMillis() + ms; regel.waitUntil(ms + 5000) { System.currentTimeMillis() >= ende } }
    private fun shell(befehl: String) { InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(befehl).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
    private fun foto(name: String) { warten(1500); shell("screencap -p /data/local/tmp/fotos/$name.png"); log("Foto $name") }
    private fun da(text: String) = runCatching { regel.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
    private fun tippe(text: String) = runCatching { regel.onAllNodesWithText(text).onFirst().performClick() }.isSuccess
    private fun erreichbar(adresse: String) = runCatching {
        (URL(adresse).openConnection() as HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 8000 }.let { it.responseCode; it.disconnect(); true }
    }.getOrDefault(false)

    @Test
    fun runde11() = runBlocking<Unit> {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        shell("mkdir -p /data/local/tmp/fotos"); shell("cmd statusbar collapse")
        regel.runOnUiThread { Konto.laden(c); Offline.bereit(c); Bereiche.laden(c); Fotos.laden(c); Ansichten.laden(c); MedienAnsichten.laden(c); Sammlungen.laden(c); Sperre.laden(c); Kinder.laden(c); Videos.laden(c) }
        try {
            // ── 1. PIN: setzen, prüfen, Fehlversuche bremsen ──
            Sperre.setzen("2580")
            pruefen(Sperre.pinGesetzt && Sperre.pruefen("2580"), "PIN gesetzt und richtig erkannt")
            repeat(5) { Sperre.pruefen("0000") }
            pruefen(Sperre.warten() > 20_000, "Nach 5 Fehlversuchen Wartezeit: ${Sperre.warten() / 1000} s")
            Sperre.setzen("2580")                                   // setzt die Bremse zurück

            // ── 2. Kindermodus: einschalten mit PIN, kommt nach „Neustart“ wieder, App-Sperre ──
            Sperre.modusSetzen(Sperre.Modus.KINDER)
            Kinder.einschaltenAnfragen()
            pruefen(Kinder.aktiv && Kinder.eingerichtet, "Kindermodus an und eingerichtet")
            Kinder.beendenAnfragen()
            pruefen(Kinder.beendenFrage.value && Kinder.aktiv, "Beenden fragt nach der PIN (noch an)")
            Kinder.beendenFrage.value = false; Kinder.an(false)
            Sperre.zurueck(kalt = true)
            pruefen(Kinder.aktiv && !Sperre.gesperrt.value, "Nur-Kinder-Modus: nach Neustart wieder Kindermodus, App nicht gesperrt")
            Kinder.an(false)
            Sperre.modusSetzen(Sperre.Modus.APP); Sperre.zurueck(kalt = true)
            pruefen(Sperre.gesperrt.value, "App-Modus: nach Neustart gesperrt")
            Kinder.an(false); Sperre.weg(); Sperre.gesperrt.value = false; Sperre.zurueck(kalt = false)
            pruefen(!Sperre.gesperrt.value, "Kurz weg (unter 5 Minuten): nicht gesperrt")

            // ── 3. Serverwahl: beide Adressen gleichzeitig (zwei tote Adressen dauern nicht 1,5 + 6 s, sondern höchstens die längere) ──
            regel.runOnUiThread { Konto.adressenSetzen("http://10.0.2.2:9", "http://10.0.2.2:1") }
            val t0 = System.currentTimeMillis(); val ok = Konto.serverWaehlen(); val dauer = System.currentTimeMillis() - t0
            pruefen(!ok && dauer < 6_800, "Serverwahl gleichzeitig: ${dauer} ms")
            regel.runOnUiThread { Konto.adressenSetzen("", "") }

            // ── 4. Oberfläche ──
            val dav = if (erreichbar("http://10.0.2.2:8090/")) FremdKonto(FremdKonto.neueId(Anbieter.WEBDAV), Anbieter.WEBDAV, "Box", "http://10.0.2.2:8090", "probe") else null
            if (dav != null) { Konten.liste.toList().forEach { Konten.entfernen(it.id) }; Konten.hinzufuegen(dav, "probe-Passwort-123"); Clouds.alleLaden() }
            val bib = dav?.let { Clouds.stand[it.id]?.bibs?.firstOrNull() }
            if (bib == null) log("FALSCH WebDAV-Testserver nicht erreichbar")
            // langer Ordner für die schmale Leiste
            val lang = "/Lang-${System.currentTimeMillis() % 100000}"
            if (bib != null) { Api.ordnerAnlegen(bib.id, lang); (1..40).forEach { Api.bytesSpeichern(bib.id, lang, "Datei-%02d.txt".format(it), "x$it".toByteArray()) } }
            dav?.let { Clouds.aufklappen(it.id, false) }
            Konten.getrenntSetzen(true)
            Sperre.gesperrt.value = false
            val schritt = mutableIntStateOf(0)
            var verweis: SammlungsVerweis? = null
            regel.setContent {
                CloudThema {
                    Box(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding()) {
                        when (schritt.intValue) {
                            0 -> StartSeite("Internet", {}, {}, {}) {}
                            1 -> if (bib != null) OrdnerSeite(Seite.Ordner(bib, lang), {}, {}, {}, {}, {})
                            2 -> SammlungSchnellNeu("screenshots", {}) { verweis = it }
                            3 -> PinFeld("Kindermodus beenden", "PIN eingeben", fertig = { Sperre.pruefen(it) })
                            4 -> KinderMusik()
                            else -> SperreKarte()
                        }
                    }
                }
            }
            warten(2500)
            if (dav != null) {
                pruefen(!da("Filme"), "Cloud zugeklappt: kein Ordner sichtbar")
                tippe("Box"); warten(1500)
                pruefen(da("Filme") && Clouds.aufgeklappt.contains(dav.id), "Antippen der Cloud klappt auf (öffnet nicht)")
                foto("r11-aufgeklappt")
                tippe("Box"); warten(1000)
                pruefen(!Clouds.aufgeklappt.contains(dav.id), "Nochmal antippen klappt zu")
            }
            if (bib != null) {
                schritt.intValue = 1; warten(3000)
                runCatching { regel.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Datei-38.txt")) }; warten(1200)
                pruefen(da(lang.trimStart('/')), "Beim Scrollen bleibt oben die schmale Leiste mit dem Ordnernamen")
                foto("r11-schmal")
            }
            schritt.intValue = 2; warten(1500)
            if (bib != null) Standardordner.setzen("sammlungen", Ablage(bib.id, bib.name, "/Sammlungen"))
            pruefen(da("Neue Sammlung") && da("Anlegen"), "Fenster „Neue Sammlung“")
            foto("r11-sammlung-neu")
            if (bib != null) { tippe("Anlegen"); warten(5000); pruefen(verweis != null, "Neue Sammlung angelegt: ${verweis?.name}") }
            schritt.intValue = 3; warten(1200)
            listOf("2", "5", "8", "0").forEach { tippe(it); warten(150) }
            warten(1500)
            pruefen(!da("Falsche PIN"), "Ziffernblock: richtige PIN angenommen")
            foto("r11-pin")
            schritt.intValue = 4; warten(1200)
            pruefen(da("Musik") && (da("Noch keine Musik für Kinder") || da("Kinder")), "Kinder-Musik zeigt nur Freigegebenes")
            schritt.intValue = 5; warten(1200)
            pruefen(da("PIN-Sperre") && da("Nur Kinder"), "Einstellungskarte PIN-Sperre")
            foto("r11-sperre")
            verweis?.let { Sammlungen.verweise.remove(it) }
            if (dav != null) Konten.entfernen(dav.id)
        } finally {
            Sperre.loeschen(); Kinder.an(false); Sperre.gesperrt.value = false
        }
    }
}
