package de.herdenzentrale.cloud

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// ── Filminfos aus TMDB (The Movie Database): Poster, Hintergründe, Inhalt, Besetzung, FSK, Folgen ──
// „This product uses the TMDB API but is not endorsed or certified by TMDB.“ (Hinweis steht im Konto unter „Über“)
// Der Schlüssel kommt beim Bauen aus dem GitHub-Secret TMDB_SCHLUESSEL; ohne ihn bleibt es bei Dateinamen und Standbildern.
// TMDB liefert fehlende Werte als JSON-null; optString machte daraus den Text „null“
private fun JSONObject.text(name: String): String = if (isNull(name)) "" else optString(name)

object VideoNetz {
    private val SCHLUESSEL = BuildConfig.TMDB_SCHLUESSEL
    val aktiv get() = SCHLUESSEL.isNotBlank() && Videos.einstellung("tmdb", true)
    private const val API = "https://api.themoviedb.org/3"
    private const val BILD = "https://image.tmdb.org/t/p/"
    @Volatile private var laeuft = false

    private suspend fun holen(pfad: String, parameter: Map<String, String> = emptyMap()): JSONObject = withContext(Dispatchers.IO) {
        val v4 = SCHLUESSEL.length > 40                 // Lese-Token (v4) statt API-Schlüssel (v3)
        val q = (mapOf("language" to "de-DE") + parameter + (if (v4) emptyMap() else mapOf("api_key" to SCHLUESSEL)))
            .entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
        var versuch = 0
        while (true) {
            val c = (URL("$API$pfad?$q").openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000; readTimeout = 20_000
                setRequestProperty("Accept", "application/json")
                if (v4) setRequestProperty("Authorization", "Bearer $SCHLUESSEL")
            }
            try {
                val code = c.responseCode
                if (code == 429 && versuch++ < 3) { delay(1500L * versuch); continue }   // zu viele Anfragen: kurz warten
                if (code !in 200..299) throw SeafileFehler(code, "TMDB $code")
                return@withContext JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            } finally { c.disconnect() }
        }
        @Suppress("UNREACHABLE_CODE") JSONObject()
    }

    // Bild laden und verkleinert ablegen; Kennung hängt nur vom TMDB-Pfad ab (gleich auf allen Geräten)
    private suspend fun bild(pfad: String?, groesse: String, maxBreite: Int, neu: MutableSet<String>): String? {
        if (pfad.isNullOrBlank()) return null
        val kennung = kurzHash("tmdb:$groesse$pfad")
        if (Videos.bildDatei(kennung).isFile) return kennung
        val bytes = withContext(Dispatchers.IO) {
            runCatching {
                val c = (URL("$BILD$groesse$pfad").openConnection() as HttpURLConnection).apply { connectTimeout = 15_000; readTimeout = 30_000 }
                try { if (c.responseCode == 200) c.inputStream.use { it.readBytes() } else null } finally { c.disconnect() }
            }.getOrNull()
        } ?: return null
        return if (VideoEinlesen.bildSpeichern(bytes, kennung, maxBreite)) kennung.also { neu += it } else null
    }

    // Alle Kino-Ordner durchgehen: fehlende Werke suchen, Serien um neue Staffeln ergänzen
    suspend fun ergaenzen(c: Context) {
        if (!aktiv || laeuft) return
        laeuft = true
        try {
            for (o in Videos.ordner.toList().filter { it.bereich == Bereich.KINO }) {
                val k = Videos.kataloge[o.schluessel] ?: continue
                runCatching { katalogErgaenzen(k) }.onFailure { android.util.Log.w("CloudVideo", "TMDB ${o.pfad}", it) }
            }
        } finally { laeuft = false; Videos.einlesen.value = null }
    }

    private suspend fun katalogErgaenzen(start: VideoKatalog) {
        val erkannt = start.dateien.map { Namen.erkennen(start.relativ(it.pfad)) }
        val gruppen = erkannt.groupBy { it.werkSchluessel }
        val werke = HashMap(start.werke)
        val neueBilder = HashSet<String>()
        val woche = 7L * 86_400_000
        val offen = gruppen.filter { (key, liste) ->
            val w = werke[key]
            when {
                w == null -> true
                w.fest && (!w.serie || w.tmdb == 0) -> false          // von Hand festgelegt
                w.tmdb == 0 -> System.currentTimeMillis() - w.versucht > woche
                w.serie -> liste.map { it.staffel }.distinct().any { it !in w.staffeln.keys } && System.currentTimeMillis() - w.versucht > 3_600_000
                else -> false
            }
        }
        if (offen.isEmpty()) return
        var n = 0
        for ((key, liste) in offen) {
            n++
            Videos.einlesen.value = "Hole Filminfos · $n von ${offen.size}"
            val e = liste.first()
            val alt = werke[key]
            val neu = runCatching {
                if (e.serie) serie(key, e, liste.map { it.staffel }.distinct(), alt, neueBilder) else film(key, e, neueBilder)
            }.getOrElse { android.util.Log.w("CloudVideo", "TMDB ${e.titel}", it); null }
            werke[key] = when {
                // von Hand festgelegte Serie: nur die neuen Staffeln übernehmen, alles andere bleibt
                alt?.fest == true && neu != null -> alt.copy(staffeln = alt.staffeln + neu.staffeln.filterKeys { it !in alt.staffeln }, versucht = System.currentTimeMillis())
                neu != null -> neu
                else -> (alt ?: Werk(key, e.serie, e.titel, e.jahr)).copy(versucht = System.currentTimeMillis())
            }
            if (n % 8 == 0) Videos.kataloge[start.ordner.schluessel]?.let { Videos.katalogSetzen(it.mit(werke = werke.toMap()), speichern = false) }
        }
        val k = (Videos.kataloge[start.ordner.schluessel] ?: start).mit(werke = werke.toMap())
        Videos.katalogSetzen(k)
        if (k.schreibbar) runCatching { VideoEinlesen.wolkeSchreiben(k, neueBilder) }
    }

    // Bester Treffer: gleicher Titel (und Jahr ±1) vor Beliebtheit
    private fun waehlen(ergebnisse: JSONArray, titel: String, jahr: Int, titelFeld: String, originalFeld: String, datumFeld: String): JSONObject? {
        val liste = (0 until ergebnisse.length()).map { ergebnisse.getJSONObject(it) }
        if (liste.isEmpty()) return null
        val n = norm(titel)
        fun punkte(o: JSONObject): Double {
            val j = o.text(datumFeld).take(4).toIntOrNull() ?: 0
            var p = o.optDouble("popularity", 0.0).coerceAtMost(100.0) / 100
            if (norm(o.text(titelFeld)) == n || norm(o.text(originalFeld)) == n) p += 3
            if (jahr > 0 && j > 0) p += when (kotlin.math.abs(j - jahr)) { 0 -> 4.0; 1 -> 2.0; else -> -2.0 }
            return p
        }
        return liste.maxByOrNull { punkte(it) }
    }

    internal suspend fun film(key: String, e: Erkennung, neu: MutableSet<String>): Werk? {
        var r = holen("/search/movie", buildMap { put("query", e.titel); if (e.jahr > 0) put("year", e.jahr.toString()) }).optJSONArray("results")
        if ((r == null || r.length() == 0) && e.jahr > 0) r = holen("/search/movie", mapOf("query" to e.titel)).optJSONArray("results")
        val treffer = r?.let { waehlen(it, e.titel, e.jahr, "title", "original_title", "release_date") } ?: return null
        return filmDetails(key, treffer.getInt("id"), e, neu)
    }

    private suspend fun filmDetails(key: String, id: Int, e: Erkennung, neu: MutableSet<String>): Werk {
        val d = holen("/movie/$id", mapOf("append_to_response" to "credits,release_dates,videos", "include_video_language" to "de,en"))
        var inhalt = d.text("overview")
        if (inhalt.isBlank()) inhalt = runCatching { holen("/movie/$id", mapOf("language" to "en-US")).text("overview") }.getOrDefault("")
        val fsk = d.optJSONObject("release_dates")?.optJSONArray("results")?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.text("iso_3166_1") == "DE" }
                ?.optJSONArray("release_dates")?.let { rd -> (0 until rd.length()).mapNotNull { rd.getJSONObject(it).text("certification").toIntOrNull() }.minOrNull() }
        } ?: -1
        val sammlung = d.optJSONObject("belongs_to_collection")
        return Werk(key, false, d.text("title").ifBlank { e.titel }, d.text("release_date").take(4).toIntOrNull() ?: e.jahr,
            tmdb = id, originalTitel = d.text("original_title"), inhalt = inhalt, slogan = d.text("tagline"),
            poster = bild(d.text("poster_path"), "w500", 500, neu), hintergrund = bild(d.text("backdrop_path"), "w1280", 1280, neu),
            genres = genres(d), fsk = fsk, bewertung = d.optDouble("vote_average", 0.0), laufzeit = d.optInt("runtime"),
            besetzung = besetzung(d, neu), regie = d.optJSONObject("credits")?.optJSONArray("crew")?.let { a ->
                (0 until a.length()).map { a.getJSONObject(it) }.filter { it.text("job") == "Director" }.joinToString(", ") { it.text("name") }
            } ?: "",
            reihe = sammlung?.text("name")?.removeSuffix(" - Filmreihe")?.removeSuffix(" Filmreihe")?.removeSuffix(" Collection") ?: "",
            reiheId = sammlung?.optInt("id") ?: 0, trailer = trailer(d), versucht = System.currentTimeMillis())
    }

    internal suspend fun serie(key: String, e: Erkennung, staffeln: List<Int>, alt: Werk?, neu: MutableSet<String>): Werk? {
        val id = alt?.tmdb?.takeIf { it > 0 } ?: run {
            var r = holen("/search/tv", buildMap { put("query", e.titel); if (e.jahr > 0) put("first_air_date_year", e.jahr.toString()) }).optJSONArray("results")
            if ((r == null || r.length() == 0) && e.jahr > 0) r = holen("/search/tv", mapOf("query" to e.titel)).optJSONArray("results")
            r?.let { waehlen(it, e.titel, e.jahr, "name", "original_name", "first_air_date") }?.getInt("id")
        } ?: return null
        val d = holen("/tv/$id", mapOf("append_to_response" to "credits,content_ratings,videos", "include_video_language" to "de,en"))
        var inhalt = d.text("overview")
        if (inhalt.isBlank()) inhalt = runCatching { holen("/tv/$id", mapOf("language" to "en-US")).text("overview") }.getOrDefault("")
        val fsk = d.optJSONObject("content_ratings")?.optJSONArray("results")?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.text("iso_3166_1") == "DE" }?.text("rating")?.toIntOrNull()
        } ?: -1
        val infos = HashMap(alt?.staffeln ?: emptyMap())
        for (nr in staffeln.distinct().sorted()) {
            if (infos.containsKey(nr)) continue
            runCatching {
                val s = holen("/tv/$id/season/$nr")
                val folgen = s.optJSONArray("episodes")?.let { a ->
                    (0 until a.length()).map { a.getJSONObject(it) }.associate { f ->
                        f.optInt("episode_number") to FolgeInfo(f.text("name"), f.text("overview"),
                            bild(f.text("still_path"), "w300", 480, neu), f.optInt("runtime"))
                    }
                } ?: emptyMap()
                infos[nr] = StaffelInfo(s.text("name"), bild(s.text("poster_path"), "w342", 342, neu), folgen)
            }
        }
        val laufzeit = d.optJSONArray("episode_run_time")?.let { a -> if (a.length() > 0) a.optInt(0) else 0 } ?: 0
        return Werk(key, true, d.text("name").ifBlank { e.titel }, d.text("first_air_date").take(4).toIntOrNull() ?: e.jahr,
            tmdb = id, originalTitel = d.text("original_name"), inhalt = inhalt, slogan = d.text("tagline"),
            poster = bild(d.text("poster_path"), "w500", 500, neu), hintergrund = bild(d.text("backdrop_path"), "w1280", 1280, neu),
            genres = genres(d), fsk = fsk, bewertung = d.optDouble("vote_average", 0.0), laufzeit = laufzeit,
            besetzung = besetzung(d, neu), regie = d.optJSONArray("created_by")?.let { a -> (0 until a.length()).joinToString(", ") { a.getJSONObject(it).text("name") } } ?: "",
            trailer = trailer(d), staffeln = infos, versucht = System.currentTimeMillis())
    }

    // ── Von Hand: suchen, Treffer übernehmen, selbst Eingetragenes speichern ──
    data class Treffer(val id: Int, val serie: Boolean, val titel: String, val original: String, val jahr: Int, val inhalt: String, val poster: String?) {
        val posterAdresse get() = poster?.let { BILD + "w154" + it }
    }

    val schluesselDa get() = SCHLUESSEL.isNotBlank()

    // „Dune 2021“ → Suche nach „Dune“ im Jahr 2021
    suspend fun suchen(text: String, serie: Boolean): List<Treffer> {
        val jahr = Regex("""\b(19|20)\d{2}\s*$""").find(text.trim())?.value?.trim()?.toIntOrNull() ?: 0
        val titel = if (jahr > 0) text.trim().dropLast(4).trim() else text.trim()
        if (titel.isBlank()) return emptyList()
        val pfad = if (serie) "/search/tv" else "/search/movie"
        val r = holen(pfad, buildMap { put("query", titel); if (jahr > 0) put(if (serie) "first_air_date_year" else "year", jahr.toString()) })
            .optJSONArray("results") ?: JSONArray()
        return (0 until minOf(r.length(), 20)).map { r.getJSONObject(it) }.map { o ->
            Treffer(o.getInt("id"), serie, o.text(if (serie) "name" else "title"), o.text(if (serie) "original_name" else "original_title"),
                o.text(if (serie) "first_air_date" else "release_date").take(4).toIntOrNull() ?: 0, o.text("overview"),
                o.text("poster_path").ifBlank { null })
        }
    }

    // Gewählten Treffer holen und festschreiben (die Automatik sucht danach nicht mehr)
    suspend fun uebernehmen(ordner: VideoOrdner, alt: Werk, t: Treffer, staffeln: List<Int>): Werk {
        val neu = HashSet<String>()
        val e = Erkennung(t.serie, t.titel, t.jahr)
        val w = if (t.serie) serie(alt.schluessel, e, staffeln, Werk(alt.schluessel, true, t.titel, t.jahr, tmdb = t.id), neu) ?: throw Exception("Serie nicht geladen")
                else filmDetails(alt.schluessel, t.id, e, neu)
        val fest = w.copy(fest = true)
        speichern(ordner, fest, neu)
        return fest
    }

    // Werk im Katalog ersetzen und den Katalog (samt neuer Bilder) in die Cloud schreiben
    suspend fun speichern(ordner: VideoOrdner, w: Werk, neueBilder: Collection<String>) {
        val k = Videos.kataloge[ordner.schluessel] ?: throw Exception("Ordner nicht eingelesen")
        val neu = k.mit(werke = k.werke + (w.schluessel to w))
        Videos.katalogSetzen(neu)
        if (neu.schreibbar) VideoEinlesen.wolkeSchreiben(neu, neueBilder)
    }

    // Festlegung aufheben: beim nächsten Ergänzen sucht die App wieder selbst
    suspend fun automatisch(c: Context, ordner: VideoOrdner, w: Werk) {
        val k = Videos.kataloge[ordner.schluessel] ?: return
        val neu = k.mit(werke = k.werke - w.schluessel)
        Videos.katalogSetzen(neu)
        if (neu.schreibbar) VideoEinlesen.wolkeSchreiben(neu, emptySet())
        ergaenzen(c)
    }

    private fun genres(d: JSONObject) = d.optJSONArray("genres")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).text("name") }.filter { it.isNotBlank() } } ?: emptyList()

    private suspend fun besetzung(d: JSONObject, neu: MutableSet<String>): List<Person> {
        val a = d.optJSONObject("credits")?.optJSONArray("cast") ?: return emptyList()
        return (0 until minOf(a.length(), 12)).map { a.getJSONObject(it) }.map { p ->
            Person(p.text("name"), p.text("character"), bild(p.text("profile_path"), "w185", 185, neu))
        }
    }

    // YouTube-Trailer: deutscher zuerst
    private fun trailer(d: JSONObject): String {
        val a = d.optJSONObject("videos")?.optJSONArray("results") ?: return ""
        val liste = (0 until a.length()).map { a.getJSONObject(it) }.filter { it.text("site") == "YouTube" && it.text("type") in setOf("Trailer", "Teaser") }
        return (liste.firstOrNull { it.text("iso_639_1") == "de" && it.text("type") == "Trailer" } ?: liste.firstOrNull { it.text("type") == "Trailer" } ?: liste.firstOrNull())
            ?.text("key") ?: ""
    }
}
