package de.herdenzentrale.cloud

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performScrollToNode
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

// Runde 12: SMB (Testfreigabe auf dem Lauf-Rechner, Port 4450), WebDAV-Vorlagen, Willkommen ohne Seafile-Vorrang, Neu-Blatt mit Ziel,
// Sicherung/Versionsschutz der gemeinsamen Daten, Wiederholen bei Netzaussetzern, Sammlungs-Schnellfilter, vorübergehende Seiten,
// Einlesen als Hintergrundarbeit, Personensuche-Optionen.
class Runde12Test {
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

    @Test
    fun runde12() = runBlocking<Unit> {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        shell("mkdir -p /data/local/tmp/fotos"); shell("cmd statusbar collapse")
        regel.runOnUiThread { Konto.laden(c); Offline.bereit(c); Bereiche.laden(c); Fotos.laden(c); Ansichten.laden(c); MedienAnsichten.laden(c); Sammlungen.laden(c) }
        Konten.liste.toList().forEach { Konten.entfernen(it.id) }

        // ── 1. SMB: Freigabe „TEST“ des Lauf-Rechners ──
        val smb = FremdKonto(FremdKonto.neueId(Anbieter.SMB), Anbieter.SMB, "NAS", "10.0.2.2:4450/TEST", "probe")
        Konten.hinzufuegen(smb, "probe-Passwort-123")
        val st = Clouds.laden(smb.id)
        val repo = st.bibs?.firstOrNull()?.id
        pruefen(st.fehler == null && repo != null, "SMB verbunden: ${st.fehler ?: "ok"}")
        if (repo != null) {
            val liste = runCatching { Api.ordner(repo, "/") }
            pruefen(liste.getOrNull()?.any { it.name == "hallo.txt" } == true, "SMB: Ordner gelesen ${liste.getOrNull()?.map { it.name } ?: liste.exceptionOrNull()}")
            val gelesen = runCatching { String(Api.bytesLaden(repo, "/hallo.txt")).trim() }
            pruefen(gelesen.getOrNull() == "Hallo SMB", "SMB: Datei gelesen ${gelesen.exceptionOrNull() ?: ""}")
            val r = runCatching {
                Api.ordnerAnlegen(repo, "/Neu/Tief")
                Api.bytesSpeichern(repo, "/Neu/Tief", "probe.txt", "Sortaurus".toByteArray())
                Api.umbenennen(repo, "/Neu/Tief/probe.txt", "umbenannt.txt")
                String(Api.bytesLaden(repo, "/Neu/Tief/umbenannt.txt"))
            }
            pruefen(r.getOrNull() == "Sortaurus", "SMB: anlegen, hochladen, umbenennen, lesen ${r.exceptionOrNull() ?: ""}")
            // Bereich lesen (Durchreiche/Player): Bytes 2–5
            val teil = runCatching { Speicherorte.fuer(repo).strom(repo, "/Neu/Tief/umbenannt.txt", 2, 5).daten.use { String(it.readBytes()) } }
            pruefen(teil.getOrNull() == "rtau", "SMB: Bereich lesen ${teil.getOrNull() ?: teil.exceptionOrNull()}")
            pruefen(runCatching { Api.loeschen(repo, "/Neu") }.isSuccess && Api.ordner(repo, "/").none { it.name == "Neu" }, "SMB: Ordner samt Inhalt gelöscht")
            // ── 2. Gemeinsame Daten: Sicherung (.bak) und Schutz vor neuerem Format ──
            runCatching {
            Api.bytesSpeichern(repo, "/", "daten.json", """{"v":1,"a":1}""".toByteArray())
            Api.datenSpeichern(repo, "/", "daten.json", """{"v":1,"a":2}""".toByteArray())
            pruefen(String(Api.bytesLaden(repo, "/daten.json.bak")).contains("\"a\":1") && String(Api.bytesLaden(repo, "/daten.json")).contains("\"format\""),
                "Vor dem Überschreiben bleibt daten.json.bak; neue Fassung trägt das Format")
            Api.bytesSpeichern(repo, "/", "daten.json", """{"format":99,"a":3}""".toByteArray())
            val geschuetzt = runCatching { Api.datenSpeichern(repo, "/", "daten.json", """{"a":4}""".toByteArray()) }
            pruefen(geschuetzt.isFailure && String(Api.bytesLaden(repo, "/daten.json")).contains("\"a\":3"), "Neueres Format wird nicht überschrieben")
            }.onFailure { log("FALSCH Gemeinsame Daten auf SMB: $it") }
            runCatching { Api.loeschen(repo, "/daten.json") }; runCatching { Api.loeschen(repo, "/daten.json.bak") }
        }

        // ── 3. Sammlung: Schnellfilter „Zuletzt hinzugefügt“ (über die Oberfläche unten) ──
        // ── 4. vorübergehende Seiten ──
        pruefen(voruebergehend(MusikSeite.Einstellungen) && voruebergehend(SammlungSeite.Neu) && !voruebergehend(MusikSeite.Start),
            "Einstellungen/Neu gelten als vorübergehend, Start nicht")
        // ── 5. WebDAV-Vorlagen ──
        pruefen(DavVorlage.alle.size >= 8 && DavVorlage.alle.all { it.adresse.startsWith("https://") }, "WebDAV-Vorlagen: ${DavVorlage.alle.map { it.name }}")

        // ── 6. Oberfläche ──
        val schritt = mutableIntStateOf(0)
        val bib = repo?.let { Clouds.stand[smb.id]?.bibs?.firstOrNull() }
        regel.setContent {
            CloudThema {
                Box(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding()) {
                    when (schritt.intValue) {
                        0 -> Anmeldung {}
                        1 -> if (bib != null) OrdnerSeite(Seite.Ordner(bib, "/"), {}, {}, {}, {}, {})
                        2 -> androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                            SpeicherVerbinden("Cloud verbinden", {}, eingebettet = true)
                        }
                        3 -> SpeicherVerbinden("Cloud verbinden", {})
                        4 -> FotoKarteSeite({}, {})
                        else -> {}
                    }
                }
            }
        }
        warten(1500)
        pruefen(da("Willkommen") && da("Seafile") && da("Nextcloud") && da("Netzlaufwerk (SMB)") && !da("Melde dich mit deinem Seafile-Konto"),
            "Willkommen: alle Anbieter gleichrangig")
        foto("r12-willkommen")
        if (bib != null) {
            schritt.intValue = 1; warten(3000)
            pruefen(da("hallo.txt"), "SMB-Ordner in „Dateien“")
            runCatching { regel.onAllNodesWithText("Neu").onFirst().performClick() }; warten(1500)
            pruefen(da("Neu in") && da("Ändern") && da("Hochladen"), "Neu-Blatt mit Zielzeile und Kacheln")
            foto("r12-neu")
        }
        schritt.intValue = 2; warten(1200)
        runCatching { regel.onAllNodes(androidx.compose.ui.test.hasScrollAction()).onFirst().performScrollToNode(androidx.compose.ui.test.hasText("Online-Speicher")) }
        runCatching { regel.onAllNodesWithText("Online-Speicher").onFirst().performClick() }; warten(800)
        pruefen(da("GMX Cloud") && da("Hetzner Storage Box"), "Vorlagen (eingebettet, aufgeklappt)")
        // wie auf dem Handy: echtes Blatt von unten – muss scrollen, sonst ist alles unter dem Bildschirmrand unerreichbar
        schritt.intValue = 3; warten(1000)
        runCatching { regel.onAllNodesWithText("Cloud verbinden").onFirst().performClick() }; warten(1500)
        val gescrollt = runCatching { regel.onAllNodes(androidx.compose.ui.test.hasScrollAction()).onFirst()
            .performScrollToNode(androidx.compose.ui.test.hasText("Online-Speicher")) }
        warten(600)
        runCatching { regel.onAllNodesWithText("Online-Speicher").onFirst().performClick() }; warten(800)
        runCatching { regel.onAllNodes(androidx.compose.ui.test.hasScrollAction()).onFirst()
            .performScrollToNode(androidx.compose.ui.test.hasText("Hetzner Storage Box")) }; warten(600)
        val sichtbar = runCatching { regel.onAllNodesWithText("Hetzner Storage Box").onFirst().assertIsDisplayed(); true }.getOrDefault(false)
        pruefen(gescrollt.isSuccess && sichtbar, "Blatt „Cloud verbinden“ scrollt bis zu den Vorlagen (${gescrollt.exceptionOrNull() ?: "ok"})")
        foto("r12-vorlagen-blatt")

        // ── Karte: Ausschnitt bleibt nach Verlassen und Zurückkommen (Zingst, Zoom 13 statt ganzer Welt) ──
        FotoKarte.kamera = org.maplibre.android.camera.CameraPosition.Builder().target(org.maplibre.android.geometry.LatLng(54.44, 12.69)).zoom(13.0).build()
        schritt.intValue = 4; warten(9000)
        val z1 = FotoKarte.kamera?.zoom ?: 0.0
        foto("r12-karte-1")
        schritt.intValue = 3; warten(2500)
        val z2 = FotoKarte.kamera?.zoom ?: 0.0
        schritt.intValue = 4; warten(9000)
        val z3 = FotoKarte.kamera?.zoom ?: 0.0
        foto("r12-karte-2")
        pruefen(z1 > 12 && z2 > 12 && z3 > 12, "Karte behält den Zoom: geöffnet ${"%.1f".format(z1)}, nach Verlassen ${"%.1f".format(z2)}, wieder da ${"%.1f".format(z3)}")
        Konten.entfernen(smb.id)
    }
}
