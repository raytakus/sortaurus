package de.herdenzentrale.cloud

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

// Runde 13: Sammlungs-Eintrag samt Datei löschen (Eintragsseite und Bearbeiten), Rückfrage nennt die Datei, danach zurück zur Sammlung.
class Runde13Test {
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
    fun runde13() = runBlocking<Unit> {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        shell("mkdir -p /data/local/tmp/fotos"); shell("cmd statusbar collapse")
        regel.runOnUiThread { Konto.laden(c); Offline.bereit(c); Bereiche.laden(c); Fotos.laden(c); Ansichten.laden(c); MedienAnsichten.laden(c); Sammlungen.laden(c) }
        Konten.liste.toList().forEach { Konten.entfernen(it.id) }
        if (!erreichbar("http://10.0.2.2:8090/")) { log("FALSCH WebDAV-Testserver nicht erreichbar"); return@runBlocking }
        val dav = FremdKonto(FremdKonto.neueId(Anbieter.WEBDAV), Anbieter.WEBDAV, "Box", "http://10.0.2.2:8090", "probe")
        Konten.hinzufuegen(dav, "probe-Passwort-123")
        Clouds.alleLaden()
        val bib = Clouds.stand[dav.id]?.bibs?.firstOrNull() ?: run { log("FALSCH WebDAV ohne Ablage"); return@runBlocking }

        // Sammlung mit drei Dateien
        val ordner = "/Rezepte-${System.currentTimeMillis() % 100000}"
        Api.ordnerAnlegen(bib.id, ordner)
        listOf("Kuerbissuppe.pdf", "Linsen.pdf", "Waffeln.pdf").forEach { Api.bytesSpeichern(bib.id, ordner, it, "%PDF-1.4 Probe".toByteArray()) }
        val v = Sammlungen.anlegen(Ablage(bib.id, bib.name, ordner), false, Vorlagen.von("rezepte").def())
        Sammlungen.aktualisieren(v)
        val s = Sammlungen.inhalt[v.schluessel]!!
        pruefen(s.sichtbar.size == 3, "Sammlung mit 3 Einträgen: ${s.sichtbar.map { it.pfad }}")

        // ── 1. Löschen über das Modell: Datei weg, Eintrag weg ──
        val e1 = s.sichtbar.first { it.pfad?.endsWith("Linsen.pdf") == true }
        Sammlungen.eintragLoeschen(v, e1)
        pruefen(Api.ordner(bib.id, ordner).none { it.name == "Linsen.pdf" }, "Datei „Linsen.pdf“ gelöscht")
        pruefen(Sammlungen.inhalt[v.schluessel]!!.sichtbar.none { it.id == e1.id }, "Eintrag aus der Sammlung verschwunden")
        Sammlungen.aktualisieren(v)
        pruefen(Sammlungen.inhalt[v.schluessel]!!.sichtbar.size == 2, "Nach dem Abgleich: 2 Einträge")

        // ── 2. Löschen über die Oberfläche (Eintragsseite und Bearbeiten) ──
        val e2 = Sammlungen.inhalt[v.schluessel]!!.sichtbar.first { it.pfad?.endsWith("Waffeln.pdf") == true }
        val e3 = Sammlungen.inhalt[v.schluessel]!!.sichtbar.first { it.pfad?.endsWith("Kuerbissuppe.pdf") == true }
        Auftraege.zurSammlung.value = null
        val schritt = mutableIntStateOf(0)
        regel.setContent {
            CloudThema {
                Box(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding()) {
                    when (schritt.intValue) {
                        0 -> EintragSeite(v.id, e2.id, {}, {})
                        else -> EintragBearbeiten(v.id, e3.id, {}, {})
                    }
                }
            }
        }
        warten(2000)
        runCatching { regel.onAllNodes(androidx.compose.ui.test.hasScrollAction()).onFirst().performScrollToNode(androidx.compose.ui.test.hasText("Eintrag löschen")) }
        runCatching { regel.onAllNodesWithText("Eintrag löschen").onFirst().performClick() }; warten(1000)
        pruefen(da("Waffeln.pdf") && da("Papierkorb"), "Rückfrage nennt die Datei")
        foto("r13-rueckfrage")
        val n1 = runCatching { regel.onAllNodesWithText("Löschen").fetchSemanticsNodes().size }.getOrDefault(-1)
        val k1 = runCatching { regel.onAllNodesWithText("Löschen").onFirst().performClick() }
        var weg1 = false
        for (i in 0 until 20) { warten(500); if (Api.ordner(bib.id, ordner).none { it.name == "Waffeln.pdf" }) { weg1 = true; break } }
        warten(500)
        log("Löschen-Knöpfe: $n1, Klick: ${k1.exceptionOrNull() ?: "ok"}, Datei weg: $weg1, Rücksprung: ${Auftraege.zurSammlung.value}")
        pruefen(weg1 && Auftraege.zurSammlung.value == v.id, "Eintragsseite: gelöscht und zurück zur Sammlung angefordert")
        Auftraege.zurSammlung.value = null
        schritt.intValue = 1; warten(2000)
        runCatching { regel.onAllNodesWithContentDescription("Eintrag löschen").onFirst().performClick() }; warten(1000)
        pruefen(da("Kuerbissuppe.pdf"), "Bearbeiten: Löschen-Knopf öffnet die Rückfrage")
        foto("r13-bearbeiten")
        runCatching { regel.onAllNodesWithText("Löschen").onFirst().performClick() }
        var weg2 = false
        for (i in 0 until 20) { warten(500); if (Api.ordner(bib.id, ordner).none { it.name == "Kuerbissuppe.pdf" }) { weg2 = true; break } }
        warten(500)
        log("Bearbeiten: Datei weg: $weg2, Rücksprung: ${Auftraege.zurSammlung.value}")
        pruefen(weg2 && Auftraege.zurSammlung.value == v.id, "Bearbeiten: gelöscht und zurück zur Sammlung angefordert")
        Auftraege.zurSammlung.value = null
        Sammlungen.verweise.remove(v)
        Konten.entfernen(dav.id)
    }
}
