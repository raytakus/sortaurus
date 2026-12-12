package de.herdenzentrale.cloud

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Test

// Server nicht erreichbar (z. B. VPN aus): schnelle, verständliche Meldung statt endlosem „Lädt“
class ErreichbarTest {
    private fun log(t: String) = android.util.Log.i("CloudTest", t)
    private fun pruefen(ok: Boolean, text: String) = log((if (ok) "OK " else "FALSCH ") + text)

    @Test
    fun unerreichbar() = runBlocking<Unit> {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        InstrumentationRegistry.getInstrumentation().runOnMainSync { Konto.laden(c); Offline.bereit(c) }
        Konten.liste.toList().forEach { Konten.entfernen(it.id) }
        // nicht routbare Adresse: Pakete verschwinden, wie bei einer Tailscale-Adresse ohne VPN
        val weg = FremdKonto(FremdKonto.neueId(Anbieter.WEBDAV), Anbieter.WEBDAV, "Weg", "http://10.255.255.1:8090", "probe")
        Konten.hinzufuegen(weg, "x")
        val t0 = System.currentTimeMillis()
        Clouds.laden(weg.id)
        val dauer = System.currentTimeMillis() - t0
        pruefen(dauer < 20_000, "Ablagen laden kommt nach ${dauer / 1000} s zurück (Fehler: ${Clouds.stand[weg.id]?.fehler})")
        pruefen(Clouds.stand[weg.id]?.fehler?.contains("nicht erreichbar") == true, "Ablagen: Fehler statt Laden")
        val repo = "${weg.id}${Speicherorte.TRENNER}root"
        val t1 = System.currentTimeMillis()
        val r = runCatching { Api.ordner(repo, "/") }
        val d2 = System.currentTimeMillis() - t1
        pruefen(r.isFailure && d2 < 20_000, "Ordner laden scheitert nach ${d2 / 1000} s ohne Wiederholungen: ${r.exceptionOrNull()?.let { Clouds.grund(it) }}")
        val text = r.exceptionOrNull()?.let { Clouds.grund(it) } ?: ""
        pruefen("nicht erreichbar" in text || "nicht gefunden" in text, "Meldung nennt die Ursache: $text")
        Konten.entfernen(weg.id)
    }
}
