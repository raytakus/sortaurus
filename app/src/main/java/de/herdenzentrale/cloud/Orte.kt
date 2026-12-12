package de.herdenzentrale.cloud

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sqrt

// ── Ortsnamen aus GPS-Koordinaten, ohne Google ──
// Standard: Ortsliste in der App (GeoNames, CC BY 4.0, gebaut mit werkzeuge/orte.py) – keine Koordinate verlässt das Handy.
// Wahlweise Photon (komoot, Daten von OpenStreetMap): genauer, dafür gehen auf ~100 m gerundete Koordinaten an komoot.
object Orte {
    // Kennung der App bei offenen Diensten (MusicBrainz, Wikimedia, Photon verlangen eine Kontaktangabe)
    val AGENT = "Sortaurus/${BuildConfig.VERSION_NAME} ( ${Projekt.QUELLCODE}; ${Projekt.KONTAKT} )"

    // Orte nach 1°-Zellen sortiert; zellen[z] = erster Ort der Zelle z = (floor(Breite)+90)·360 + floor(Länge)+180
    private class Liste(val zellen: IntArray, val breite: IntArray, val laenge: IntArray, val groesse: ByteArray, val anfang: IntArray, val namen: ByteArray) {
        fun name(i: Int) = String(namen, anfang[i], anfang[i + 1] - anfang[i], Charsets.UTF_8)
    }

    @Volatile private var liste: Liste? = null

    private fun liste(c: Context): Liste = liste ?: synchronized(this) {
        liste ?: lesen(c).also { liste = it }
    }

    private fun lesen(c: Context): Liste {
        val b = ByteBuffer.wrap(c.applicationContext.assets.open("orte.bin").use { it.readBytes() })
        val kopf = ByteArray(4).also { b.get(it) }
        check(String(kopf) == "ORTE" && b.int == 2) { "Ortsliste beschädigt" }
        val n = b.int
        fun ints(anzahl: Int) = IntArray(anzahl).also { b.asIntBuffer().get(it); b.position(b.position() + anzahl * 4) }
        val zellen = ints(64801)
        val breite = ints(n)
        val laenge = ints(n)
        val groesse = ByteArray(n).also { b.get(it) }
        val anfang = ints(n + 1)
        val namen = ByteArray(b.remaining()).also { b.get(it) }
        return Liste(zellen, breite, laenge, groesse, anfang, namen)
    }

    // Nach dem Einlesen den Speicher (~5 MB) wieder freigeben
    fun freigeben() { liste = null }

    // Nächster Ort; große Städte „reichen weiter“ (wer in Berlin-Mitte filmt, ist in Berlin, nicht im Nachbardorf).
    // Gesucht wird in den 1°-Zellen rund um den Punkt (±0,4° ≈ ±44 km).
    fun ausListe(c: Context, lat: Double, lon: Double): String? {
        val l = liste(c)
        val faktorLaenge = cos(Math.toRadians(lat)).coerceAtLeast(0.05)
        val umLaenge = (0.4 / faktorLaenge).coerceAtMost(179.0)
        var beste = -1
        var besterWert = Double.MAX_VALUE
        for (zb in floor(lat - 0.4).toInt()..floor(lat + 0.4).toInt()) {
            if (zb < -90 || zb > 89) continue
            for (zl in floor(lon - umLaenge).toInt()..floor(lon + umLaenge).toInt()) {
                val z = (zb + 90) * 360 + Math.floorMod(zl + 180, 360)
                for (i in l.zellen[z] until l.zellen[z + 1]) {
                    val dBreite = (l.breite[i] / 100_000.0 - lat) * 111.2
                    if (abs(dBreite) > 44) continue
                    var dGrad = abs(l.laenge[i] / 100_000.0 - lon)
                    if (dGrad > 180) dGrad = 360 - dGrad
                    val dLaenge = dGrad * 111.2 * faktorLaenge
                    if (dLaenge > 44) continue
                    val km = sqrt(dBreite * dBreite + dLaenge * dLaenge)
                    if (km >= 40) continue
                    val wert = km / (1 + (l.groesse[i].toInt() and 0xFF) / 30.0)
                    if (wert < besterWert) { besterWert = wert; beste = i }
                }
            }
        }
        return if (beste >= 0) l.name(beste) else null
    }

    // Photon: „Kreuzberg, Berlin“ oder „Ostseestrand, Zingst“; bei Fehlern null (dann greift die Liste)
    suspend fun ausPhoton(lat: Double, lon: Double): String? = withContext(Dispatchers.IO) {
        runCatching {
            val url = URL("https://photon.komoot.io/reverse?lat=%.3f&lon=%.3f&lang=de&limit=1".format(Locale.US, lat, lon))
            val c = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000; readTimeout = 15_000
                setRequestProperty("User-Agent", AGENT); setRequestProperty("Accept", "application/json")
            }
            try {
                if (c.responseCode != 200) return@runCatching null
                val f = JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optJSONArray("features")?.optJSONObject(0) ?: return@runCatching null
                photonName(f.optJSONObject("properties") ?: return@runCatching null)
            } finally { c.disconnect() }
        }.getOrNull()
    }

    private val SEHENSWERT = mapOf(
        "natural" to setOf("beach", "peak", "bay", "cape", "glacier", "volcano"),
        "tourism" to setOf("attraction", "viewpoint", "museum", "zoo", "theme_park", "aquarium"),
        "historic" to setOf("castle", "monument", "ruins", "fort"),
    )

    internal fun photonName(p: JSONObject): String? {
        fun t(k: String) = if (p.isNull(k)) "" else p.optString(k).trim()
        val typ = t("type")
        val name = t("name")
        val stadt = when (typ) { "city", "town", "village" -> name; else -> t("city") }.ifBlank { t("county") }
        val teil = when {
            SEHENSWERT[t("osm_key")]?.contains(t("osm_value")) == true -> name
            typ == "district" || typ == "locality" -> name
            else -> t("district").ifBlank { t("locality") }
        }
        return listOf(teil, stadt).filter { it.isNotBlank() }.distinct().joinToString(", ").ifBlank { null }
    }

    // Was die Einstellungen sagen: Photon (falls an und erreichbar), sonst die Liste
    suspend fun suchen(c: Context, lat: Double, lon: Double): String? {
        if (Videos.einstellung("orte-photon", false)) ausPhoton(lat, lon)?.let { return it }
        return withContext(Dispatchers.Default) { runCatching { ausListe(c, lat, lon) }.getOrNull() }
    }
}
