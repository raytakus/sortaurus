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
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test

// Ortsnamen ohne Google (Ortsliste + Photon), Bereiche der Leiste, Bildschirmfotos der neuen Einstellungen
class EinstellungenTest {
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

    @Test
    fun einstellungen() {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        shell("mkdir -p /data/local/tmp/fotos")
        regel.runOnUiThread { Konto.laden(c); Offline.bereit(c); Videos.laden(c); Sammlungen.laden(c); Bereiche.laden(c) }

        // 1. Ortsliste in der App
        val start = System.currentTimeMillis()
        Orte.ausListe(c, 52.52, 13.405)
        log("Ortsliste geladen in ${System.currentTimeMillis() - start} ms")
        listOf(
            Triple(54.4370, 12.6890, "Zingst"),
            Triple(52.5200, 13.4050, "Berlin"),          // Mitte
            Triple(52.4986, 13.4033, "Berlin"),          // Kreuzberg: Ortsteile zählen nicht, die Stadt schon
            Triple(52.3906, 13.0645, "Potsdam"),
            Triple(48.1374, 11.5755, "München"),
            Triple(43.7696, 11.2558, "Florenz"),
            Triple(45.4642, 9.1900, "Mailand"),
            Triple(45.4371, 12.3326, "Venedig"),
            Triple(38.7223, -9.1393, "Lissabon"),
            Triple(39.5696, 2.6502, "Palma"),
        ).forEach { (la, lo, soll) ->
            val ist = Orte.ausListe(c, la, lo)
            pruefen(ist == soll, "Ort bei %.4f, %.4f = „%s“ (soll „%s“)".format(java.util.Locale.US, la, lo, ist, soll))
        }
        pruefen(Orte.ausListe(c, 0.0, -30.0) == null, "Mitten im Atlantik: kein Ort")
        val t0 = System.currentTimeMillis()
        repeat(200) { Orte.ausListe(c, 47.0 + it * 0.02, 8.0 + it * 0.03) }
        log("200 Abfragen in ${System.currentTimeMillis() - t0} ms")
        Orte.freigeben()

        // 2. Photon: Namen aus der Antwort bilden (fest) und eine echte Abfrage (Brandenburger Tor)
        val muster = JSONObject("""{"osm_key":"place","osm_value":"suburb","type":"district","name":"Kreuzberg","city":"Berlin","country":"Deutschland"}""")
        pruefen(Orte.photonName(muster) == "Kreuzberg, Berlin", "Photon-Name Ortsteil: „${Orte.photonName(muster)}“")
        val strand = JSONObject("""{"osm_key":"natural","osm_value":"beach","type":"other","name":"Hauptstrand","city":"Zingst","district":null}""")
        pruefen(Orte.photonName(strand) == "Hauptstrand, Zingst", "Photon-Name Strand: „${Orte.photonName(strand)}“")
        val echt = runBlocking { Orte.ausPhoton(52.5163, 13.3777) }
        pruefen(echt?.contains("Berlin") == true, "Photon echt (Brandenburger Tor): „$echt“")
        log("Kennung bei Diensten: ${Orte.AGENT}")

        // 3. Bereiche: „Dateien“ ist Pflicht, höchstens 9 sichtbar, „Mehr“ ab 6
        regel.runOnUiThread { Bereiche.reihenfolge.toList().forEach { Bereiche.anzeigen(it, true) } }
        var dateienAus = true
        regel.runOnUiThread { dateienAus = Bereiche.anzeigen(Reiter.DATEIEN, false) }
        pruefen(!dateienAus && Reiter.DATEIEN in Bereiche.sichtbar, "Dateien lässt sich nicht ausblenden")
        regel.runOnUiThread {
            Bereiche.anzeigen(Reiter.MUSIK, false)
            Bereiche.verschieben(Reiter.VIDEOS, -2)
            Bereiche.startSetzen(Reiter.VIDEOS)
        }
        pruefen(Reiter.MUSIK !in Bereiche.sichtbar && Bereiche.sichtbar.indexOf(Reiter.VIDEOS) < Bereiche.sichtbar.indexOf(Reiter.FOTOS), "Ausgeblendet und verschoben: ${Bereiche.sichtbar}")
        pruefen(Bereiche.startReiter() == Reiter.VIDEOS, "Start: ${Bereiche.startReiter()}")
        regel.runOnUiThread { Bereiche.anzeigen(Reiter.MUSIK, true) }
        val sechs = Reiter.entries.take(6)
        pruefen(Bereiche.aufteilen(sechs).first.size == 4 && Bereiche.aufteilen(sechs).second.size == 2 && Bereiche.aufteilen(sechs.take(5)).second.isEmpty(),
            "Leiste: 5 ohne „Mehr“, ab 6: 4 vorn + Mehr")
        // bis 9 Plätze: angeheftete Sammlungen; danach geht nichts mehr
        val probe = (1..4).map { SammlungsVerweis("0000-test", "Test", "/S$it", "Sammlung $it") }
        val erg = ArrayList<Boolean>()
        regel.runOnUiThread { probe.forEach { erg += Bereiche.anheften(it) } }
        val (vorn, mehr) = Bereiche.aufteilen(Bereiche.sichtbar)
        pruefen(erg.count { it } == Bereiche.PLAETZE - Reiter.entries.size && !erg.last() && Bereiche.sichtbar.size == Bereiche.PLAETZE && vorn.size == 4 && mehr.size == 5,
            "9 Plätze: angeheftet ${erg}, Leiste ${vorn.map { it.titel }} + Mehr ${mehr.map { it.titel }}")

                // 4. Bildschirmfotos
        val schritt = mutableIntStateOf(0)
        regel.setContent {
            CloudThema {
                Box(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding()) {
                    when (schritt.intValue) {
                        0 -> KontoSeite("Heimnetz", {})
                        1 -> VideoEinstellungen({}, {})
                        2 -> Box(Modifier.fillMaxSize()) {
                            Box(Modifier.align(Alignment.BottomCenter)) { UntereLeiste(Reiter.DATEIEN, Bereiche.sichtbar, mehrOffen = true) {} }
                            MehrMenue(Reiter.DATEIEN, Bereiche.aufteilen(Bereiche.sichtbar).second, {}, {})
                        }
                    }
                }
            }
        }
        val m = c.resources.displayMetrics
        val (sw, sh) = m.widthPixels to m.heightPixels
        fun hoch() = shell("input swipe ${sw / 2} ${sh * 4 / 5} ${sw / 2} ${sh / 5} 500")
        Thema.wahl.value = Erscheinung.HELL
        warten(1500); hoch(); hoch(); foto("70_bereiche_hell")
        Thema.wahl.value = Erscheinung.DUNKEL
        foto("71_bereiche_dunkel")
        schritt.intValue = 1; warten(1500); hoch(); hoch(); foto("72_video_orte")
        Thema.wahl.value = Erscheinung.HELL
        schritt.intValue = 2; warten(1500); foto("73_leiste_mehr")
        schritt.intValue = 0; warten(1500); hoch(); foto("74_bereiche_voll")

        // aufräumen: alles wieder sichtbar, Start = zuletzt benutzt, Standard-Reihenfolge
        regel.runOnUiThread {
            probe.forEach { Bereiche.loesen(it.id) }
            Bereiche.anzeigen(Reiter.MUSIK, true); Bereiche.startSetzen(null)
            Reiter.entries.forEachIndexed { i, r -> Bereiche.verschieben(r, i - Bereiche.reihenfolge.indexOf(r)) }
        }
        pruefen(Bereiche.reihenfolge.toList() == Reiter.entries, "Bereiche zurückgesetzt: ${Bereiche.reihenfolge.toList()}")
        log("Einstellungstest zu Ende")
    }
}
