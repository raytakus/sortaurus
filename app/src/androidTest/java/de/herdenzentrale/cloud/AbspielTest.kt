package de.herdenzentrale.cloud

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

// Echte Wiedergabe im Emulator: Dienst starten, einen erzeugten Testton abspielen (Weg über MediaController → MusikDienst → ExoPlayer),
// danach eine Cloud-Datei ohne erreichbaren Server – das muss als Meldung enden, nicht als Absturz.
// Ergebnis im Log (Tag CloudTest); ein Absturz zeigt sich dort als FATAL EXCEPTION.
class AbspielTest {
    @get:Rule val regel = createAndroidComposeRule<ComponentActivity>()

    private fun log(t: String) = android.util.Log.i("CloudTest", t)

    private fun warten(ms: Long, bis: () -> Boolean = { false }): Boolean {
        val ende = System.currentTimeMillis() + ms
        var ok = false
        regel.waitUntil(ms + 5000) { ok = bis(); ok || System.currentTimeMillis() >= ende }
        return ok
    }

    private fun shell(befehl: String) {
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(befehl).use { pfd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).readBytes()
        }
    }

    // Sinuston als WAV (16 bit, mono)
    private fun ton(sekunden: Int, hz: Double = 440.0): ByteArray {
        val rate = 44_100; val n = rate * sekunden
        val daten = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) daten.putShort((sin(2 * PI * hz * i / rate) * 8000).toInt().toShort())
        val kopf = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + n * 2); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(n * 2)
        }
        return ByteArrayOutputStream().apply { write(kopf.array()); write(daten.array()) }.toByteArray()
    }

    @Test
    fun abspielen() {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        shell("mkdir -p /data/local/tmp/fotos")
        val f = File(c.filesDir, "test-ton/Testton 440 Hz.wav").apply { parentFile?.mkdirs(); writeBytes(ton(8)) }
        regel.runOnUiThread {
            Konto.laden(c); Offline.bereit(c); Musik.laden(c); MusikLaden.laden(c)
            Thema.wahl.value = Erscheinung.DUNKEL
            Spieler.verbinden(c)
        }
        val hinweis = androidx.compose.runtime.mutableStateOf(false)
        regel.setContent {
            CloudThema {
                Box(Modifier.fillMaxSize().background(Farbe.grund)) {
                    if (Spieler.offen.value) VollSpieler { Spieler.offen.value = false }
                    else Column(Modifier.align(Alignment.BottomCenter)) { MiniSpieler(); UntereLeiste(Reiter.MUSIK) {} }
                    if (hinweis.value) AbsturzHinweis()
                }
            }
        }
        val verbunden = warten(15_000) { MusikDienst.spieler != null }
        log("Dienst gestartet: $verbunden")
        warten(2000)

        log("Spiele Testton …")
        regel.runOnUiThread { Spieler.lokalAbspielen(listOf(f), f) }
        val spielt = warten(15_000) { Spieler.spielt.value }
        warten(3000)
        regel.runOnUiThread { Spieler.ticken() }
        log((if (spielt && Spieler.position.longValue > 1000) "OK " else "FALSCH ") +
            "Testton: spielt=${Spieler.spielt.value}, Position ${Spieler.position.longValue} ms von ${Spieler.dauer.longValue} ms, Titel „${Spieler.aktuell.value?.mediaMetadata?.title}“")
        shell("screencap -p /data/local/tmp/fotos/40_player_testton.png")
        shell("dumpsys activity services de.herdenzentrale.cloud/.MusikDienst > /data/local/tmp/fotos/dienst.txt")
        regel.runOnUiThread { Spieler.umschalten() }
        warten(1500)
        log("Nach Pause: spielt=${Spieler.spielt.value}")
        // Mini-Player angehalten: ✕ sichtbar; Schließen leert die Warteschlange
        regel.runOnUiThread { Spieler.offen.value = false }
        warten(1500)
        shell("screencap -p /data/local/tmp/fotos/43_mini_angehalten.png")
        regel.runOnUiThread { Spieler.schliessen() }
        val zu = warten(5000) { Spieler.aktuell.value == null }
        warten(500)
        var anzahl = -1
        regel.runOnUiThread { anzahl = MusikDienst.spieler?.mediaItemCount ?: -1 }   // der Player will nur vom Hauptfaden gefragt werden
        log((if (zu && anzahl == 0) "OK " else "FALSCH ") + "Mini-Player geschlossen: aktuell=${Spieler.aktuell.value?.mediaMetadata?.title}, Warteschlange $anzahl")
        // Nach dem Schließen schickt die Systemoberfläche (Mediensteuerung) etwa 1 s später noch „Stopp“ – wie ein Mensch kurz warten
        warten(3000)

        log("Spiele Cloud-Datei ohne Server …")
        Meldungen.aktuell.value = null
        regel.runOnUiThread { Spieler.itemsAbspielen(listOf(MusikItems.datei("0000-test", "/Musik/Gibt es nicht.mp3", null))) }
        val gemeldet = warten(45_000) { Meldungen.aktuell.value != null }
        log((if (gemeldet) "OK " else "FALSCH ") + "Cloud-Datei ohne Server: Meldung „${Meldungen.aktuell.value?.text}“")
        shell("screencap -p /data/local/tmp/fotos/41_player_fehler.png")

        // Absturzbericht: App-Klasse aktiv? Hinweis-Fenster ansehen (Bericht hier nur nachgestellt)
        log("App-Klasse: ${c.applicationContext.javaClass.simpleName}")
        File(c.filesDir, "absturz.txt").writeText("Cloud test · Android\n\njava.lang.IllegalStateException: Beispiel")
        File(c.filesDir, "absturz.neu").writeText("1")
        regel.runOnUiThread { Spieler.offen.value = false; hinweis.value = true }
        warten(2500)
        shell("screencap -p /data/local/tmp/fotos/42_absturz_hinweis.png")
        Absturz.verwerfen(c)
        log("Abspieltest zu Ende")
    }
}
