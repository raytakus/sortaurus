package de.herdenzentrale.cloud

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// ── Fehlende Angaben aus freien Musikdatenbanken ergänzen ──
// MusicBrainz (Album finden, Genre), Cover Art Archive (Cover), Wikidata/Wikimedia Commons (Künstlerbild), LRCLIB (Songtexte).
// Gesendet werden nur Künstler-, Album- und Titelnamen. Abschaltbar in den Musik-Einstellungen.
object MusikNetz {
    // MusicBrainz und Wikimedia verlangen eine eindeutige Kennung der App mit Kontaktangabe
    val AGENT get() = Orte.AGENT
    private const val MONAT = 30L * 24 * 3600_000
    private var job: Job? = null
    private var letzteMb = 0L

    val erlaubt get() = Musik.einstellung("netz", true)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    // Einfacher GET mit Weiterleitungen; liefert (Status, Daten)
    fun holen(url: String): Pair<Int, ByteArray?> {
        var adresse = url
        repeat(5) {
            val c = (URL(adresse).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000; readTimeout = 30_000; instanceFollowRedirects = false
                setRequestProperty("User-Agent", AGENT); setRequestProperty("Accept", "application/json, image/*")
            }
            try {
                val code = c.responseCode
                if (code in 300..399) { adresse = URL(URL(adresse), c.getHeaderField("Location") ?: return code to null).toString(); return@repeat }
                return code to (if (code in 200..299) c.inputStream.use { it.readBytes() } else null)
            } finally { c.disconnect() }
        }
        return 310 to null
    }

    // MusicBrainz: höchstens eine Anfrage pro Sekunde
    private suspend fun mb(pfad: String): JSONObject? {
        val trenner = if ('?' in pfad) "&" else "?"
        repeat(3) { versuch ->
            val warten = 1100 - (System.currentTimeMillis() - letzteMb)
            if (warten > 0) delay(warten)
            letzteMb = System.currentTimeMillis()
            val (code, daten) = withContext(Dispatchers.IO) { runCatching { holen("https://musicbrainz.org/ws/2/$pfad${trenner}fmt=json") }.getOrDefault(0 to null) }
            // 503 = zu viele Anfragen (geteilte Adressen, mehrere Geräte): kurz warten und noch einmal
            if (code == 503) { delay(2000L * (versuch + 1)); return@repeat }
            return daten?.let { runCatching { JSONObject(String(it)) }.getOrNull() }
        }
        return null
    }

    private fun lucene(s: String) = s.replace(Regex("[\\\\+\\-!(){}\\[\\]^\"~*?:/]|&&|\\|\\|"), " ").trim()

    fun ergaenzenStarten(c: Context) {
        if (!erlaubt || job?.isActive == true) return
        job = musikScope.launch { runCatching { ergaenzen() }.onFailure { android.util.Log.w("CloudMusik", "Netz", it) } }
    }

    private suspend fun ergaenzen() {
        val start = Musik.katalog.value ?: return
        val jetzt = System.currentTimeMillis()
        val versucht = HashMap(start.versucht)
        // Bis 1.0.46 wurden auch fehlgeschlagene Abrufe (Netz, „zu viele Anfragen“) für 30 Tage gemerkt – einmal vergessen
        if (!Musik.einstellung("versucht-neu-1", false)) {
            versucht.keys.removeAll { it.startsWith("k:") || (it.startsWith("a:") && start.cover[it.removePrefix("a:")] == null) }
            Musik.einstellungSetzen("versucht-neu-1", true)
        }
        val cover = HashMap<String, String>()
        val genres = HashMap<String, String>()
        val bilder = HashMap<String, String>()
        val neueCover = HashSet<String>()
        var geaendert = false

        fun uebernehmen(speichern: Boolean) {
            val k = Musik.katalog.value ?: return
            if (k.ordner.schluessel != start.ordner.schluessel) return
            Musik.katalogSetzen(k.mit(cover = k.cover + cover, genreErgaenzt = k.genreErgaenzt + genres,
                kuenstlerBilder = k.kuenstlerBilder + bilder, versucht = k.versucht + versucht), speichern)
        }

        val alben = start.musikAlben.filter {
            it.schluessel !in start.korrekturen &&
            (start.cover[it.schluessel] == null || it.genre.isEmpty()) && it.name.isNotBlank() &&
                jetzt - (versucht["a:" + it.schluessel] ?: 0L) > MONAT
        }
        for ((i, a) in alben.withIndex()) {
            if (!erlaubt || Musik.ordner.value?.schluessel != start.ordner.schluessel) return
            // Netzfehler zählen nicht als „gibt es nicht“ – dann beim nächsten Mal wieder versuchen
            val gefunden = runCatching { releaseSuchen(a) }.getOrElse { android.util.Log.w("CloudMusik", "Album ${a.name}", it); continue }
            versucht["a:" + a.schluessel] = jetzt; geaendert = true
            val (release, gruppe) = gefunden ?: continue
            if (start.cover[a.schluessel] == null) coverHolen(release, gruppe)?.let { b ->
                Einlesen.coverSpeichern(b, a.schluessel)?.let { k -> cover[a.schluessel] = k; neueCover += k }
            }
            if (a.genre.isEmpty() && gruppe != null) genreHolen(gruppe)?.let { genres[a.schluessel] = it }
            if (i % 5 == 4) uebernehmen(false)
        }

        // Auch Künstler ohne eigenes Album (z. B. nur ein Titel auf einem Soundtrack – so fehlte Eminem bis 1.0.48)
        val kuenstler = start.kuenstler.filter {
            start.kuenstlerBilder[norm(it.name)] == null && it.stuecke.isNotEmpty() && echterKuenstler(it.name) &&
                jetzt - (versucht["k:" + norm(it.name)] ?: 0L) > MONAT
        }
        for ((i, ku) in kuenstler.withIndex()) {
            if (!erlaubt || Musik.ordner.value?.schluessel != start.ordner.schluessel) return
            val bild = runCatching { kuenstlerBild(ku.name) }.getOrElse { android.util.Log.w("CloudMusik", "Künstlerbild ${ku.name}", it); continue }
            versucht["k:" + norm(ku.name)] = jetzt; geaendert = true
            bild?.let { b -> Einlesen.coverSpeichern(b, "k:" + norm(ku.name))?.let { k -> bilder[norm(ku.name)] = k; neueCover += k } }
            if (i % 5 == 4) uebernehmen(false)
        }

        if (geaendert) {
            uebernehmen(true)
            val k = Musik.katalog.value ?: return
            if (k.schreibbar) runCatching { Einlesen.wolkeSchreiben(k, neueCover) }
        }
    }

    // Sammelnamen sind keine Künstler – dafür gibt es kein Bild
    private val KEIN_KUENSTLER = setOf("unbekannt", "verschiedene interpreten", "various artists", "various", "va", "v a", "soundtrack",
        "original soundtrack", "ost", "diverse", "diverse interpreten", "unknown", "unknown artist", "sampler")
    fun echterKuenstler(name: String) = norm(name).replace(Regex("[^\\p{L}\\p{N} ]"), " ").trim().replace(Regex("\\s+"), " ") !in KEIN_KUENSTLER

    // ── Von Hand: Künstlerbild suchen (Wikidata + Wikimedia Commons), eigenes Bild, Name ändern ──
    data class BildTreffer(val datei: String, val vorschau: String, val titel: String, val quelle: String)

    suspend fun kuenstlerBilderSuchen(name: String): List<BildTreffer> = withContext(Dispatchers.IO) {
        val treffer = ArrayList<BildTreffer>()
        // 1. Wikidata: Einträge mit diesem Namen (Personen, Bands …) und ihr Bild (Eigenschaft P18)
        val (c1, d1) = holen("https://www.wikidata.org/w/api.php?action=wbsearchentities&search=${enc(name)}&language=de&uselang=de&type=item&limit=8&format=json")
        if (c1 != 200 || d1 == null) throw java.io.IOException("Wikidata antwortet mit $c1")
        val such = JSONObject(String(d1)).optJSONArray("search")
        val gefunden = (0 until (such?.length() ?: 0)).map { such!!.getJSONObject(it) }
        if (gefunden.isNotEmpty()) {
            val (c2, d2) = holen("https://www.wikidata.org/w/api.php?action=wbgetentities&ids=${gefunden.joinToString("|") { it.optString("id") }}&props=claims&format=json")
            val ent = if (c2 == 200 && d2 != null) JSONObject(String(d2)).optJSONObject("entities") else null
            for (o in gefunden) {
                val p18 = ent?.optJSONObject(o.optString("id"))?.optJSONObject("claims")?.optJSONArray("P18") ?: continue
                val titel = listOf(o.optString("label"), o.optString("description")).filter { it.isNotBlank() }.joinToString(" – ")
                for (i in 0 until minOf(p18.length(), 3)) {
                    val datei = p18.optJSONObject(i)?.optJSONObject("mainsnak")?.optJSONObject("datavalue")?.optString("value") ?: continue
                    treffer += BildTreffer(datei, "", titel.ifBlank { name }, "Wikidata")
                }
            }
        }
        // 2. Wikimedia Commons: Fotos, deren Name oder Beschreibung passt
        val vorschau = HashMap<String, String>()
        fun seiten(d: ByteArray?, mitNehmen: Boolean) {
            val pages = d?.let { runCatching { JSONObject(String(it)).optJSONObject("query")?.optJSONObject("pages") }.getOrNull() } ?: return
            val liste = pages.keys().asSequence().map { pages.getJSONObject(it) }.sortedBy { it.optInt("index", 0) }
            for (pg in liste) {
                val datei = pg.optString("title").removePrefix("File:").removePrefix("Datei:")
                val thumb = pg.optJSONArray("imageinfo")?.optJSONObject(0)?.optString("thumburl").orEmpty()
                if (datei.isEmpty() || thumb.isEmpty()) continue
                vorschau[datei.replace('_', ' ')] = thumb
                if (mitNehmen && Regex("\\.(jpe?g|png|webp)$", RegexOption.IGNORE_CASE).containsMatchIn(datei)) treffer += BildTreffer(datei, thumb, datei.substringBeforeLast('.'), "Commons")
            }
        }
        val (c3, d3) = holen("https://commons.wikimedia.org/w/api.php?action=query&generator=search&gsrsearch=${enc("filetype:bitmap $name")}" +
            "&gsrnamespace=6&gsrlimit=24&prop=imageinfo&iiprop=url&iiurlwidth=330&format=json")
        if (c3 == 200) seiten(d3, true)
        // Vorschauen der Wikidata-Bilder in einem Rutsch
        val offen = treffer.filter { it.vorschau.isEmpty() && it.datei.replace('_', ' ') !in vorschau }.map { it.datei }.distinct().take(40)
        if (offen.isNotEmpty()) {
            val (c4, d4) = holen("https://commons.wikimedia.org/w/api.php?action=query&titles=${enc(offen.joinToString("|") { "File:$it" })}" +
                "&prop=imageinfo&iiprop=url&iiurlwidth=330&format=json")
            if (c4 == 200) seiten(d4, false)
        }
        treffer.map { t -> if (t.vorschau.isEmpty()) t.copy(vorschau = vorschau[t.datei.replace('_', ' ')].orEmpty()) else t }
            .filter { it.vorschau.isNotEmpty() }.distinctBy { it.datei.replace('_', ' ') }
    }

    // Gewähltes Bild in brauchbarer Größe holen (960 px ist eine Standardgröße von Wikimedia)
    suspend fun commonsBild(datei: String): ByteArray = withContext(Dispatchers.IO) {
        val (code, b) = holen("https://commons.wikimedia.org/wiki/Special:FilePath/${enc(datei.replace(' ', '_'))}?width=960")
        if (code != 200 || b == null) throw java.io.IOException("Wikimedia Commons antwortet mit $code")
        b
    }

    fun kuenstlerBildAblegen(name: String, bytes: ByteArray): String? = Einlesen.coverSpeichern(bytes, "k:${norm(name)}:${System.currentTimeMillis()}")

    // kennung = schon auf dem Handy abgelegtes Bild (kuenstlerBildAblegen); null = Bild entfernen.
    // Von Hand gesetzt: Die automatische Suche fasst diesen Künstler danach nicht mehr an.
    suspend fun kuenstlerBildSetzen(name: String, kennung: String?) {
        val k = Musik.katalog.value ?: throw Exception("Keine Musik eingelesen")
        val schl = norm(name)
        val neu = k.mit(kuenstlerBilder = if (kennung == null) k.kuenstlerBilder - schl else k.kuenstlerBilder + (schl to kennung),
            versucht = k.versucht + ("k:$schl" to Long.MAX_VALUE / 4))
        withContext(Dispatchers.Main) { Musik.katalogSetzen(neu) }
        if (neu.schreibbar) Einlesen.wolkeSchreiben(neu, listOfNotNull(kennung))
    }

    // Künstler umbenennen (Schreibweise, oder zwei zusammenführen: gleicher Name = ein Künstler). neu = null: wieder wie in den Dateien.
    // alt = Name, wie er gerade angezeigt wird – alle Originalnamen, die darauf zeigen, gehen mit.
    suspend fun kuenstlerNameSetzen(alt: String, neu: String?) {
        val k = Musik.katalog.value ?: throw Exception("Keine Musik eingelesen")
        val schl = norm(alt)
        val quellen = k.kuenstlerNamen.filterValues { norm(it) == schl }.keys + schl
        var namen = k.kuenstlerNamen - quellen
        val ziel = neu?.trim()?.ifEmpty { null }
        if (ziel != null) namen = namen + quellen.associateWith { ziel }
        // Bild geht mit, wenn der neue Name noch keins hat
        val bild = k.kuenstlerBilder[schl]
        val bilder = if (ziel != null && bild != null && k.kuenstlerBilder[norm(ziel)] == null) k.kuenstlerBilder + (norm(ziel) to bild) else k.kuenstlerBilder
        val n = k.mit(kuenstlerNamen = namen, kuenstlerBilder = bilder)
        withContext(Dispatchers.Main) { Musik.katalogSetzen(n) }
        if (n.schreibbar) Einlesen.wolkeSchreiben(n, emptyList())
    }

    // ── Von Hand: Album in MusicBrainz suchen und übernehmen, oder selbst eintragen ──
    data class MbTreffer(val id: String, val titel: String, val kuenstler: String, val jahr: Int, val land: String,
                         val titelAnzahl: Int, val gruppe: String?, val art: String) {
        val coverAdresse get() = "https://coverartarchive.org/release/$id/front-250"
    }

    private fun kuenstlerText(o: JSONObject): String = o.optJSONArray("artist-credit")?.let { a ->
        (0 until a.length()).joinToString("") { i -> a.getJSONObject(i).let { c -> c.optString("name") + c.optString("joinphrase") } }
    } ?: ""

    suspend fun releasesSuchen(album: String, kuenstler: String): List<MbTreffer> {
        val q = buildString {
            append("release:\"").append(lucene(album)).append('"')
            if (kuenstler.isNotBlank() && kuenstler != "Verschiedene Interpreten" && kuenstler != "Unbekannt") append(" AND artist:\"").append(lucene(kuenstler)).append('"')
        }
        val o = mb("release/?query=${enc(q)}&limit=20") ?: throw java.io.IOException("MusicBrainz antwortet nicht")
        val liste = o.optJSONArray("releases") ?: return emptyList()
        return (0 until liste.length()).map { liste.getJSONObject(it) }.map { r ->
            MbTreffer(r.getString("id"), r.optString("title"), kuenstlerText(r), r.optString("date").take(4).toIntOrNull() ?: 0,
                r.optString("country"), r.optInt("track-count"), r.optJSONObject("release-group")?.optString("id")?.ifEmpty { null },
                r.optJSONObject("release-group")?.optString("primary-type") ?: "")
        }
    }

    // Release übernehmen: Name, Künstler, Jahr, Genre, Cover; Titelnamen nur, wenn die Anzahl der Titel passt
    suspend fun releaseUebernehmen(a: Album, t: MbTreffer): AlbumKorrektur {
        val r = mb("release/${t.id}?inc=recordings+artist-credits+release-groups") ?: throw java.io.IOException("MusicBrainz antwortet nicht")
        val titel = ArrayList<String>()
        r.optJSONArray("media")?.let { m -> for (i in 0 until m.length()) m.getJSONObject(i).optJSONArray("tracks")?.let { tr ->
            for (j in 0 until tr.length()) titel += tr.getJSONObject(j).optString("title") } }
        val zuordnung = if (titel.size == a.stuecke.size) a.stuecke.mapIndexed { i, s -> s.pfad to titel[i] }.toMap() else emptyMap()
        val genre = t.gruppe?.let { genreHolen(it) } ?: ""
        val neueCover = HashSet<String>()
        val cover = withContext(Dispatchers.IO) {
            coverHolen(t.id, t.gruppe)?.let { b -> Einlesen.coverSpeichern(b, "mb:" + a.schluessel + ":" + t.id)?.also { neueCover += it } }
        }
        val korr = AlbumKorrektur(r.optString("title").ifBlank { t.titel }, kuenstlerText(r).ifBlank { t.kuenstler },
            r.optString("date").take(4).toIntOrNull() ?: t.jahr, genre, cover, zuordnung, t.id)
        korrekturSpeichern(a.schluessel, korr, neueCover)
        return korr
    }

    suspend fun korrekturSpeichern(albumSchluessel: String, korr: AlbumKorrektur?, neueCover: Collection<String>) {
        val k = Musik.katalog.value ?: throw Exception("Keine Musik eingelesen")
        val neu = k.mit(korrekturen = if (korr == null) k.korrekturen - albumSchluessel else k.korrekturen + (albumSchluessel to korr))
        Musik.katalogSetzen(neu)
        if (neu.schreibbar) Einlesen.wolkeSchreiben(neu, neueCover)
    }

    // Album bei MusicBrainz finden → (Release-ID, Release-Group-ID)
    private suspend fun releaseSuchen(a: Album): Pair<String, String?>? {
        val q = buildString {
            append("release:\"").append(lucene(a.name)).append('"')
            if (a.kuenstler != "Verschiedene Interpreten" && a.kuenstler != "Unbekannt") append(" AND artist:\"").append(lucene(a.kuenstler)).append('"')
        }
        val o = mb("release/?query=${enc(q)}&limit=5") ?: throw java.io.IOException("MusicBrainz antwortet nicht")
        val liste = o.optJSONArray("releases") ?: return null
        for (i in 0 until liste.length()) {
            val r = liste.getJSONObject(i)
            if (r.optInt("score") < 90) continue
            return r.getString("id") to r.optJSONObject("release-group")?.optString("id")?.ifEmpty { null }
        }
        return null
    }

    private suspend fun coverHolen(release: String, gruppe: String?): ByteArray? = withContext(Dispatchers.IO) {
        val (code, daten) = runCatching { holen("https://coverartarchive.org/release/$release/front-500") }.getOrDefault(0 to null)
        if (code == 200 && daten != null) return@withContext daten
        gruppe?.let { g -> runCatching { holen("https://coverartarchive.org/release-group/$g/front-500") }.getOrNull()?.second }
    }

    private suspend fun genreHolen(gruppe: String): String? {
        val o = mb("release-group/$gruppe?inc=genres") ?: return null
        val g = o.optJSONArray("genres") ?: return null
        var best: JSONObject? = null
        for (i in 0 until g.length()) { val x = g.getJSONObject(i); if (best == null || x.optInt("count") > best.optInt("count")) best = x }
        return best?.optString("name")?.let { genreName(it) }?.ifEmpty { null }
    }

    // Künstlerbild: MusicBrainz → Wikidata (Eigenschaft P18 „Bild“) → Wikimedia Commons; sonst der Bildverweis bei MusicBrainz (meist Commons).
    // null = gibt es nicht (wird für 30 Tage gemerkt); Ausnahme = Netzfehler (nächstes Mal wieder versuchen)
    private suspend fun kuenstlerBild(name: String): ByteArray? {
        val such = mb("artist/?query=${enc("artist:\"" + lucene(name) + "\"")}&limit=1") ?: throw java.io.IOException("MusicBrainz antwortet nicht")
        val a = such.optJSONArray("artists")?.optJSONObject(0) ?: return null
        if (a.optInt("score") < 95) return null
        val details = mb("artist/${a.getString("id")}?inc=url-rels") ?: throw java.io.IOException("MusicBrainz antwortet nicht")
        val rel = details.optJSONArray("relations") ?: return null
        var q: String? = null
        var bildSeite: String? = null
        for (i in 0 until rel.length()) {
            val r = rel.getJSONObject(i)
            val ziel = r.optJSONObject("url")?.optString("resource").orEmpty()
            if (r.optString("type") == "wikidata") q = ziel.substringAfterLast('/')
            if (r.optString("type") == "image" && ziel.contains("commons.wikimedia.org/wiki/File:")) bildSeite = ziel.substringAfter("File:")
        }
        return withContext(Dispatchers.IO) {
            val datei = q?.let { qid ->
                val (code, d) = holen("https://www.wikidata.org/w/api.php?action=wbgetclaims&entity=$qid&property=P18&format=json")
                if (code != 200) throw java.io.IOException("Wikidata antwortet mit $code")
                d?.let { runCatching {
                    JSONObject(String(it)).getJSONObject("claims").getJSONArray("P18").getJSONObject(0)
                        .getJSONObject("mainsnak").getJSONObject("datavalue").getString("value")
                }.getOrNull() }
            } ?: bildSeite?.let { java.net.URLDecoder.decode(it, "UTF-8") } ?: return@withContext null
            val (code, bytes) = holen("https://commons.wikimedia.org/wiki/Special:FilePath/${enc(datei.replace(' ', '_'))}?width=600")
            when (code) {
                200 -> bytes
                404, 410 -> null
                else -> throw java.io.IOException("Wikimedia Commons antwortet mit $code")
            }
        }
    }
}

// ── Songtexte: .lrc neben der Datei, eingebettet (MP3/ID3, FLAC) oder LRCLIB ──
object Songtexte {
    data class Zeile(val ms: Long, val text: String)
    class Text(val zeilen: List<Zeile>, val synchron: Boolean, val quelle: String)

    private fun cacheDatei(s: Stueck) = File(File(Musik.verzeichnis, "texte").apply { mkdirs() }, kurzHash(s.pfad + s.id) + ".lrc")

    suspend fun laden(s: Stueck): Text? = withContext(Dispatchers.IO) {
        val k = Musik.katalog.value ?: return@withContext null
        val cache = cacheDatei(s)
        if (cache.isFile) {
            val roh = cache.readText()
            if (roh.startsWith("#keine")) {
                if (System.currentTimeMillis() - cache.lastModified() < 7 * 24 * 3600_000L) return@withContext null
            } else return@withContext parsen(roh.substringAfter('\n'), roh.substringBefore('\n').removePrefix("#quelle:"))
        }
        val o = k.ordner
        // 1. .lrc mit gleichem Namen im selben Ordner
        val stamm = s.pfad.substringBeforeLast('.').lowercase()
        val lrc = k.songtexte.firstOrNull { it.substringBeforeLast('.').lowercase() == stamm }
        var quelle = ""; var text: String? = null
        if (lrc != null) runCatching { text = String(Api.bytesLaden(o.repo, lrc)); quelle = "Datei" }
        // 2. In den Tags
        if (text.isNullOrBlank()) runCatching {
            val link = Api.downloadLink(o.repo, s.pfad)
            text = eingebettet(FernDatei(link, s.groesse), s.dateiname.substringAfterLast('.').lowercase()); quelle = "Tags"
        }
        // 3. LRCLIB (freie Songtext-Datenbank)
        if (text.isNullOrBlank() && MusikNetz.erlaubt && !s.hoerbuch) runCatching { text = lrclib(s); quelle = "LRCLIB" }
        val t = text
        if (t.isNullOrBlank()) { cache.writeText("#keine\n"); null }
        else { cache.writeText("#quelle:$quelle\n$t"); parsen(t, quelle) }
    }

    private val ZEIT = Regex("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]")

    fun parsen(roh: String, quelle: String): Text {
        var versatz = 0L
        val zeilen = mutableListOf<Zeile>()
        val ohneZeit = mutableListOf<String>()
        for (zeile in roh.lines()) {
            val verschiebung = Regex("^\\[offset:\\s*([+-]?\\d+)]", RegexOption.IGNORE_CASE).find(zeile)
            if (verschiebung != null) { versatz = verschiebung.groupValues[1].toLong(); continue }
            if (Regex("^\\[[a-z]+:.*]$", RegexOption.IGNORE_CASE).matches(zeile.trim())) continue   // [ar:…] [ti:…]
            val zeiten = ZEIT.findAll(zeile).toList()
            if (zeiten.isEmpty()) { ohneZeit += zeile; continue }
            val text = zeile.replace(ZEIT, "").replace(Regex("<\\d+:\\d+[.:]\\d+>"), "").trim()
            for (z in zeiten) {
                val bruch = z.groupValues[3].let { if (it.isEmpty()) 0L else (it + "00").take(3).toLong() }
                zeilen += Zeile(z.groupValues[1].toLong() * 60_000 + z.groupValues[2].toLong() * 1000 + bruch - versatz, text)
            }
        }
        return if (zeilen.size >= 3) Text(zeilen.sortedBy { it.ms }, true, quelle)
        else Text(ohneZeit.map { Zeile(-1, it.trim()) }.dropWhile { it.text.isEmpty() }, false, quelle)
    }

    private fun lrclib(s: Stueck): String? {
        val k = s.kuenstlerName; val t = s.titel
        fun enc(x: String) = URLEncoder.encode(x, "UTF-8")
        val genau = "https://lrclib.net/api/get?artist_name=${enc(k)}&track_name=${enc(t)}" +
            (if (s.album.isNotBlank()) "&album_name=${enc(s.album)}" else "") + (if (s.dauer > 0) "&duration=${s.dauer / 1000}" else "")
        val (code, d) = MusikNetz.holen(genau)
        val o = if (code == 200 && d != null) JSONObject(String(d)) else {
            val (c2, d2) = MusikNetz.holen("https://lrclib.net/api/search?artist_name=${enc(k)}&track_name=${enc(t)}")
            if (c2 != 200 || d2 == null) return null
            val a = org.json.JSONArray(String(d2)); if (a.length() == 0) return null
            a.getJSONObject(0)
        }
        if (o.optBoolean("instrumental")) return "[00:00.00] ♪ Instrumental ♪\n[00:01.00] \n[00:02.00] "
        return o.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" } ?: o.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
    }

    // ID3v2 (USLT) bei MP3, Vorbis-Kommentar (LYRICS) bei FLAC
    private fun eingebettet(d: FernDatei, endung: String): String? {
        val kopf = ByteArray(10)
        if (d.readAt(0, kopf, 0, 10) < 10) return null
        if (kopf[0] == 'I'.code.toByte() && kopf[1] == 'D'.code.toByte() && kopf[2] == '3'.code.toByte()) {
            val version = kopf[3].toInt()
            val groesse = syncsafe(kopf, 6)
            if (groesse <= 0 || groesse > 16 * 1024 * 1024) return null
            val tag = ByteArray(groesse)
            if (d.readAt(10, tag, 0, groesse) < groesse) return null
            var p = 0
            while (p + 10 <= groesse) {
                val id = String(tag, p, 4, Charsets.ISO_8859_1)
                if (id[0] == '\u0000') break
                val len = if (version >= 4) syncsafe(tag, p + 4) else int32(tag, p + 4)
                if (len <= 0 || p + 10 + len > groesse) break
                if (id == "USLT" && len > 5) {
                    val enc = tag[p + 10].toInt()
                    var q = p + 10 + 4
                    val ende = p + 10 + len
                    q = textEnde(tag, q, ende, enc)   // Beschreibung überspringen
                    return String(tag, q, ende - q, zeichensatz(enc)).trim('\u0000', ' ', '﻿')
                }
                p += 10 + len
            }
            return null
        }
        if (endung == "flac" && String(kopf, 0, 4, Charsets.ISO_8859_1) == "fLaC") {
            var p = 4L
            repeat(32) {
                val k = ByteArray(4); if (d.readAt(p, k, 0, 4) < 4) return null
                val letzter = k[0].toInt() and 0x80 != 0
                val typ = k[0].toInt() and 0x7F
                val len = ((k[1].toInt() and 0xFF) shl 16) or ((k[2].toInt() and 0xFF) shl 8) or (k[3].toInt() and 0xFF)
                if (typ == 4 && len < 16 * 1024 * 1024) {
                    val b = ByteArray(len); if (d.readAt(p + 4, b, 0, len) < len) return null
                    var q = 0
                    val vendor = le32(b, q); q += 4 + vendor
                    val anzahl = le32(b, q); q += 4
                    repeat(anzahl) {
                        if (q + 4 > len) return null
                        val l = le32(b, q); q += 4
                        if (l < 0 || q + l > len) return null
                        val eintrag = String(b, q, l, Charsets.UTF_8); q += l
                        val key = eintrag.substringBefore('=').uppercase()
                        if (key == "LYRICS" || key == "UNSYNCEDLYRICS" || key == "SYNCEDLYRICS") return eintrag.substringAfter('=')
                    }
                    return null
                }
                if (letzter) return null
                p += 4 + len
            }
        }
        return null
    }

    private fun syncsafe(b: ByteArray, i: Int) = ((b[i].toInt() and 0x7F) shl 21) or ((b[i + 1].toInt() and 0x7F) shl 14) or ((b[i + 2].toInt() and 0x7F) shl 7) or (b[i + 3].toInt() and 0x7F)
    private fun int32(b: ByteArray, i: Int) = ((b[i].toInt() and 0xFF) shl 24) or ((b[i + 1].toInt() and 0xFF) shl 16) or ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
    private fun le32(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) or ((b[i + 2].toInt() and 0xFF) shl 16) or ((b[i + 3].toInt() and 0xFF) shl 24)
    private fun zeichensatz(enc: Int) = when (enc) { 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; 3 -> Charsets.UTF_8; else -> Charsets.ISO_8859_1 }
    private fun textEnde(b: ByteArray, start: Int, ende: Int, enc: Int): Int {
        var i = start
        if (enc == 1 || enc == 2) { while (i + 1 < ende) { if (b[i].toInt() == 0 && b[i + 1].toInt() == 0) return i + 2; i += 2 } }
        else { while (i < ende) { if (b[i].toInt() == 0) return i + 1; i++ } }
        return ende
    }
}
