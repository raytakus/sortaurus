package de.herdenzentrale.cloud

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Test

// Echte Abfrage bei TMDB mit dem eingebauten Schlüssel (GitHub-Secret TMDB_SCHLUESSEL).
// Prüft, ob Suche, Auswahl des Treffers und das Auslesen von FSK, Besetzung, Reihe, Staffeln und Bildern stimmen.
// Ergebnisse im Log (Tag CloudTest); der Schlüssel selbst wird nie ausgegeben. Bilder werden nur gespeichert, nicht angesehen.
class TmdbTest {
    private fun log(t: String) = android.util.Log.i("CloudTest", t)
    private fun pruefen(ok: Boolean, text: String) = log((if (ok) "OK " else "FALSCH ") + text)

    @Test
    fun tmdb(): Unit = runBlocking {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        Videos.laden(c)
        val schluessel = BuildConfig.TMDB_SCHLUESSEL
        pruefen(schluessel.isNotBlank(), "TMDB-Schlüssel eingebaut (${if (schluessel.length > 40) "Lese-Token" else "API-Schlüssel"}, ${schluessel.length} Zeichen)")
        if (schluessel.isBlank()) return@runBlocking
        val neu = HashSet<String>()

        suspend fun film(pfad: String): Werk? = try { VideoNetz.film("test:$pfad", Namen.erkennen(pfad), neu) }
            catch (e: Exception) { log("FALSCH Film $pfad: $e"); null }

        val rose = film("/Der Name der Rose (1986)/Der.Name.der.Rose.1986.German.1080p.BluRay.x264.mkv")
        log("Film: ${rose?.titel} (${rose?.jahr}) · TMDB ${rose?.tmdb} · FSK ${rose?.fsk} · ${rose?.laufzeit} Min. · ★${rose?.bewertung} · ${rose?.genres?.joinToString()} · Regie ${rose?.regie}")
        log("  Inhalt: ${rose?.inhalt?.take(90)}… · Slogan „${rose?.slogan}“ · Besetzung ${rose?.besetzung?.take(3)?.joinToString { "${it.name} als ${it.rolle}" }}")
        pruefen(rose != null && rose.titel == "Der Name der Rose" && rose.jahr == 1986, "Film richtig gefunden")
        pruefen(rose != null && rose.fsk in 0..18, "FSK gelesen (${rose?.fsk})")
        pruefen(rose?.poster != null && Videos.bildDatei(rose.poster!!).isFile, "Poster gespeichert")
        pruefen(rose?.hintergrund != null, "Hintergrundbild gespeichert")
        pruefen((rose?.besetzung?.size ?: 0) >= 3 && rose!!.besetzung.none { it.rolle == "null" || it.name == "null" }, "Besetzung ohne „null“")
        pruefen(rose?.inhalt?.isNotBlank() == true, "Inhaltsangabe vorhanden")

        val ringe = film("/Filme/Der Herr der Ringe - Die Gefährten (2001)/Der.Herr.der.Ringe.Die.Gefaehrten.2001.German.DL.mkv")
        log("Film: ${ringe?.titel} (${ringe?.jahr}) · Reihe „${ringe?.reihe}“ (${ringe?.reiheId}) · Trailer ${if (ringe?.trailer.isNullOrBlank()) "keiner" else "ja"}")
        pruefen(ringe != null && ringe.jahr == 2001 && ringe.reihe.isNotBlank(), "Filmreihe erkannt")

        val serie = try { VideoNetz.serie("test:dark", Namen.erkennen("/Serien/Dark/S02E05 - Verloren.mkv"), listOf(1, 2), null, neu) }
            catch (e: Exception) { log("FALSCH Serie: $e"); null }
        val st2 = serie?.staffeln?.get(2)
        log("Serie: ${serie?.titel} (${serie?.jahr}) · TMDB ${serie?.tmdb} · FSK ${serie?.fsk} · Staffeln ${serie?.staffeln?.keys?.sorted()} · S2: „${st2?.name}“ ${st2?.folgen?.size} Folgen, F5 „${st2?.folgen?.get(5)?.titel}“")
        pruefen(serie != null && serie.titel == "Dark" && serie.jahr == 2017, "Serie richtig gefunden")
        pruefen((st2?.folgen?.size ?: 0) >= 8 && st2?.folgen?.get(5)?.titel?.isNotBlank() == true, "Staffel 2 mit Folgentiteln")
        pruefen(serie != null && serie.fsk in 0..18, "FSK Serie gelesen (${serie?.fsk})")

        log("Bilder neu gespeichert: ${neu.size}")
        log("TMDB-Test zu Ende")
    }
}
