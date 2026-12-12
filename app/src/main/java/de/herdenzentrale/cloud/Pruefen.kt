package de.herdenzentrale.cloud

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ── Auf Neues prüfen: beim Wechsel in einen Bereich, beim Herunterziehen und nach dem Hochladen ──
// Musik, Videos und Fotos fragen Seafile nach der Kennung ihrer Ordner – ist nichts geändert, ist die Prüfung sofort fertig.
// Damit schnelles Hin- und Herwechseln den Server nicht beschäftigt: je Bereich höchstens alle 20 Sekunden (Herunterziehen immer).
object Pruefen {
    private val zuletzt = HashMap<String, Long>()
    private fun darf(k: String, sofort: Boolean): Boolean {
        val jetzt = System.currentTimeMillis()
        if (!sofort && jetzt - (zuletzt[k] ?: 0L) < 20_000) return false
        zuletzt[k] = jetzt; return true
    }

    fun bereich(c: Context, r: Reiter) {
        when {
            r == Reiter.FOTOS -> fotos(c)
            r == Reiter.MUSIK -> musik(c)
            r == Reiter.VIDEOS -> videos(c)
            r == Reiter.SAMMLUNGEN -> sammlungen()
            r.sammlung != null -> sammlungen(r.sammlung)
        }
    }

    fun fotos(c: Context, sofort: Boolean = false) { if (Fotos.ordner.isNotEmpty() && darf("fotos", sofort)) FotoEinlesen.starten(c) }
    fun musik(c: Context, sofort: Boolean = false) { if (Musik.ordner.value != null && darf("musik", sofort)) Einlesen.starten(c) }
    fun videos(c: Context, sofort: Boolean = false) { Videos.laden(c); if (Videos.ordner.isNotEmpty() && darf("videos", sofort)) VideoEinlesen.starten(c) }
    fun sammlungen(id: String? = null, sofort: Boolean = false) {
        if (!darf("sammlungen:${id ?: ""}", sofort)) return
        val liste = Sammlungen.verweise.toList().filter { id == null || it.id == id }
        musikScope.launch { liste.forEach { v -> runCatching { Sammlungen.aktualisieren(v) } } }
    }

    // Für den Kreisel beim Herunterziehen: warten, bis die angestoßene Arbeit fertig ist
    suspend fun warten(laeuft: () -> Boolean) { delay(250); while (laeuft()) delay(150) }

    // Nach dem Hochladen (Teilen, Kamera): Bereiche, deren Ordner die Datei enthält, gleich neu einlesen
    suspend fun nachHochladen(c: Context, repo: String, ordner: String) = withContext(Dispatchers.Main) {
        val probe = ordner.trimEnd('/') + "/x"
        runCatching {
            Fotos.laden(c)
            if (Fotos.ordnerVon(repo, probe) != null) FotoEinlesen.starten(c)
            Musik.ordner.value?.let { o -> if (o.repo == repo && probe.startsWith(o.pfad.trimEnd('/') + "/")) Einlesen.starten(c) }
            Videos.laden(c)
            if (Videos.ordner.any { o -> o.repo == repo && probe.startsWith(o.pfad.trimEnd('/') + "/") }) VideoEinlesen.starten(c)
        }
        Unit
    }
}
