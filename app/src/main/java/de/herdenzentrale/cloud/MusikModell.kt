package de.herdenzentrale.cloud

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.Normalizer

// ── Musik: Datenmodell, Katalog, Suche ──
// Der Katalog entsteht auf dem Handy (Musikdateien lesen) und liegt zusätzlich im Musikordner unter .cloud-musik/,
// damit weitere Geräte ihn fertig übernehmen. Gespielt wird direkt aus Seafile.

data class MusikOrdner(val repo: String, val repoName: String, val pfad: String) {
    val schluessel get() = "$repo:${pfad.trimEnd('/').ifEmpty { "/" }}"
    val datenPfad get() = pfad.trimEnd('/') + "/.cloud-musik"
    val name get() = pfad.trimEnd('/').substringAfterLast('/').ifEmpty { repoName }
    fun json(): JSONObject = JSONObject().put("repo", repo).put("repoName", repoName).put("pfad", pfad)

    companion object {
        fun aus(o: JSONObject?): MusikOrdner? =
            o?.let { MusikOrdner(it.optString("repo"), it.optString("repoName"), it.optString("pfad", "/")) }?.takeIf { it.repo.isNotEmpty() }
    }
}

private val CD_ORDNER = Regex("(?i)^(cd|disc|disk|teil|part|seite|side)[ _-]*[0-9]+.*$")

// CD1/CD2-Unterordner zählen zum Elternordner
fun albumOrdner(ordner: String): String {
    val name = ordner.substringAfterLast('/')
    return if (CD_ORDNER.matches(name)) ordner.substringBeforeLast('/').ifEmpty { "/" } else ordner
}

// Vergleichsform: klein, ohne Akzente, ß → ss (reiner ASCII-Text braucht nichts davon – das ist der häufige, schnelle Fall)
private val AKZENTE = Regex("\\p{M}+")
fun norm(s: String): String {
    val k = s.lowercase().trim()
    if (k.all { it.code < 128 }) return k
    return Normalizer.normalize(k, Normalizer.Form.NFD).replace(AKZENTE, "").replace("ß", "ss")
}

fun kurzHash(s: String): String =
    MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)

// Hauptkünstler ohne „feat.“-Gäste
fun hauptKuenstler(k: String): String =
    k.split(Regex("(?i)\\s+(feat\\.?|ft\\.?|featuring)\\s+")).first().trim()

data class Stueck(
    val pfad: String, val id: String, val groesse: Long, val geaendert: Long,
    val titel: String, val kuenstler: String, val album: String, val albumKuenstler: String,
    val genre: String, val jahr: Int, val nr: Int, val cd: Int, val dauer: Long,
    val hoerbuch: Boolean,
) {
    val ordner get() = pfad.substringBeforeLast('/').ifEmpty { "/" }
    val dateiname get() = pfad.substringAfterLast('/')
    val albumSchluessel: String by lazy {
        if (album.isBlank()) "o:" + albumOrdner(ordner)
        else "a:" + norm(album) + "|" + (if (albumKuenstler.isNotBlank()) norm(albumKuenstler) else albumOrdner(ordner))
    }
    val kuenstlerName get() = hauptKuenstler(kuenstler.ifBlank { albumKuenstler }).ifBlank { "Unbekannt" }

    fun json(): JSONObject = JSONObject().put("p", pfad).put("i", id).put("g", groesse).put("m", geaendert)
        .put("t", titel).put("k", kuenstler).put("a", album).put("ak", albumKuenstler).put("ge", genre)
        .put("j", jahr).put("n", nr).put("c", cd).put("d", dauer).put("h", hoerbuch)

    companion object {
        fun aus(o: JSONObject) = Stueck(o.optString("p"), o.optString("i"), o.optLong("g"), o.optLong("m"),
            o.optString("t"), o.optString("k"), o.optString("a"), o.optString("ak"), o.optString("ge"),
            o.optInt("j"), o.optInt("n"), o.optInt("c"), o.optLong("d"), o.optBoolean("h"))
    }
}

class Album(val schluessel: String, val name: String, val kuenstler: String, val jahr: Int, val genre: String,
            val stuecke: List<Stueck>, val hoerbuch: Boolean) {
    val dauer: Long get() = stuecke.sumOf { it.dauer }
    val neu: Long get() = stuecke.maxOf { it.geaendert }
    val ordner: String get() = albumOrdner(stuecke.first().ordner)
}

class Kuenstler(val name: String, val alben: List<Album>, val stuecke: List<Stueck>)
class Genre(val name: String, val alben: List<Album>, val stuecke: List<Stueck>)
data class Playlist(val repo: String, val pfad: String, val name: String, val eintraege: List<String>)

class Suchergebnis(val stuecke: List<Stueck>, val alben: List<Album>, val kuenstler: List<Kuenstler>,
                   val genres: List<Genre>, val playlisten: List<Playlist>) {
    val leer get() = stuecke.isEmpty() && alben.isEmpty() && kuenstler.isEmpty() && genres.isEmpty() && playlisten.isEmpty()
}

// Von Hand korrigierte Album-Angaben: überlagern die Tags beim Anzeigen, die Dateien bleiben unverändert
data class AlbumKorrektur(
    val name: String = "", val kuenstler: String = "", val jahr: Int = 0, val genre: String = "",
    val cover: String? = null, val titel: Map<String, String> = emptyMap(), val mbid: String = "",
) {
    fun json(): JSONObject = JSONObject().put("n", name).put("k", kuenstler).put("j", jahr).put("g", genre)
        .apply { cover?.let { put("c", it) } }.put("t", JSONObject(titel as Map<*, *>)).put("mb", mbid)

    companion object {
        fun aus(o: JSONObject) = AlbumKorrektur(o.optString("n"), o.optString("k"), o.optInt("j"), o.optString("g"),
            o.optString("c").ifEmpty { null }, o.optJSONObject("t")?.let { t -> t.keys().asSequence().associateWith { t.optString(it) } } ?: emptyMap(),
            o.optString("mb"))
    }
}

class Katalog(
    val ordner: MusikOrdner,
    val rohStuecke: List<Stueck>,               // wie in den Dateien (Tags); angezeigt wird `stuecke` mit Korrekturen
    val ordnerKennungen: Map<String, String>,   // Ordnerpfad → Seafile-Kennung (für schnelles Neueinlesen)
    val wurzelKennung: String?,
    val stand: Long,
    val cover: Map<String, String>,             // Albumschlüssel → Cover-Kennung (Datei .cloud-musik/cover/<k>.jpg)
    val kuenstlerBilder: Map<String, String>,   // norm(Künstler) → Bild-Kennung
    val genreErgaenzt: Map<String, String>,     // Albumschlüssel → Genre aus MusicBrainz
    val versucht: Map<String, Long>,            // Netzsuche versucht: Schlüssel → Zeit (ms)
    val ordnerBilder: Map<String, String>,      // Ordner → Pfad eines Coverbilds (cover.jpg …)
    val songtexte: Set<String>,                 // Pfade von .lrc-Dateien
    val playlistDateien: List<String>,          // Pfade von .m3u/.m3u8
    val schreibbar: Boolean,
    val korrekturen: Map<String, AlbumKorrektur> = emptyMap(),   // Albumschlüssel → von Hand korrigiert
    val kuenstlerNamen: Map<String, String> = emptyMap(),         // norm(Künstler aus den Tags) → Name von Hand (Schreibweise, Zusammenführen)
) {
    // Künstler umbenannt? „Eminem feat. X“ → „<neu> feat. X“. Der Albumschlüssel bleibt (er hängt am Original), nur die Anzeige ändert sich.
    fun kuenstlerUmbenannt(n: String): String {
        if (n.isBlank() || kuenstlerNamen.isEmpty()) return n
        val h = hauptKuenstler(n)
        val neu = kuenstlerNamen[norm(h)] ?: return n
        return neu + n.trim().substring(h.length.coerceAtMost(n.trim().length))
    }

    val stuecke: List<Stueck> = if (korrekturen.isEmpty() && kuenstlerNamen.isEmpty()) rohStuecke
        else rohStuecke.map { s ->
            var x = korrekturen[s.albumSchluessel]?.titel?.get(s.pfad)?.takeIf { it.isNotBlank() }?.let { s.copy(titel = it) } ?: s
            if (kuenstlerNamen.isNotEmpty()) {
                val basis = x.kuenstler.ifBlank { x.albumKuenstler }
                val neu = kuenstlerUmbenannt(basis)
                if (neu != basis) x = x.copy(kuenstler = neu)
            }
            x
        }

    val nachPfad: Map<String, Stueck> by lazy { stuecke.associateBy { it.pfad } }

    val alben: List<Album> by lazy {
        stuecke.groupBy { it.albumSchluessel }.map { (schl, liste) ->
            val sortiert = liste.sortedWith(compareBy<Stueck>({ it.cd }, { if (it.nr > 0) it.nr else Int.MAX_VALUE }, { it.dateiname.lowercase() }))
            val erstes = sortiert.first()
            val name = erstes.album.ifBlank { albumOrdner(erstes.ordner).substringAfterLast('/').ifEmpty { ordner.name } }
            val kuenstlerListe = liste.map { it.kuenstlerName }.distinct()
            val kuenstlerName = liste.firstOrNull { it.albumKuenstler.isNotBlank() }?.albumKuenstler?.let { kuenstlerUmbenannt(it) }
                ?: if (kuenstlerListe.size == 1) kuenstlerListe[0] else "Verschiedene Interpreten"
            val genre = liste.map { genreName(it.genre) }.filter { it.isNotEmpty() }.groupingBy { it }.eachCount()
                .maxByOrNull { it.value }?.key ?: genreErgaenzt[schl] ?: ""
            val korr = korrekturen[schl]
            Album(schl, korr?.name?.ifBlank { null } ?: name, korr?.kuenstler?.ifBlank { null } ?: kuenstlerName,
                korr?.jahr?.takeIf { it > 0 } ?: liste.maxOf { it.jahr }, korr?.genre?.ifBlank { null } ?: genre, sortiert, liste.any { it.hoerbuch })
        }.sortedBy { norm(it.name) }
    }
    val albumNach: Map<String, Album> by lazy { alben.associateBy { it.schluessel } }
    fun albumVon(s: Stueck): Album? = albumNach[s.albumSchluessel]

    val musikAlben: List<Album> by lazy { alben.filter { !it.hoerbuch } }
    val hoerbuecher: List<Album> by lazy { alben.filter { it.hoerbuch } }

    val kuenstler: List<Kuenstler> by lazy {
        val musik = stuecke.filter { !it.hoerbuch }
        val nachName = musik.groupBy { norm(it.kuenstlerName) }
        val albenNach = musikAlben.groupBy { norm(it.kuenstler) }
        nachName.map { (n, liste) ->
            val name = liste.groupingBy { it.kuenstlerName }.eachCount().maxByOrNull { it.value }!!.key
            val alben = albenNach[n] ?: emptyList()
            Kuenstler(name, alben.sortedByDescending { it.jahr }, liste)
        }.sortedBy { norm(it.name) }
    }
    val kuenstlerNach: Map<String, Kuenstler> by lazy { kuenstler.associateBy { norm(it.name) } }

    val genres: List<Genre> by lazy {
        val zuGenre = HashMap<String, MutableList<Stueck>>()
        for (a in musikAlben) {
            for (s in a.stuecke) {
                val g = genreName(s.genre).ifEmpty { a.genre }
                if (g.isNotEmpty()) zuGenre.getOrPut(g) { mutableListOf() } += s
            }
        }
        zuGenre.map { (g, liste) ->
            val schluessel = liste.map { it.albumSchluessel }.toSet()
            Genre(g, musikAlben.filter { it.schluessel in schluessel }, liste)
        }.sortedByDescending { it.stuecke.size }
    }
    val genreNach: Map<String, Genre> by lazy { genres.associateBy { norm(it.name) } }

    fun coverVon(albumSchluessel: String): String? = korrekturen[albumSchluessel]?.cover ?: cover[albumSchluessel]
    fun coverVon(s: Stueck): String? = coverVon(s.albumSchluessel)
    fun bildVon(k: Kuenstler): String? = kuenstlerBilder[norm(k.name)]

    fun suchen(frage: String, playlisten: List<Playlist>): Suchergebnis {
        val woerter = norm(frage).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (woerter.isEmpty()) return Suchergebnis(emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        fun passt(text: String): Int? {
            val n = norm(text)
            val teile = n.split(Regex("[^\\p{L}\\p{N}]+"))
            if (woerter.any { w -> !n.contains(w) }) return null
            return when {
                n.startsWith(woerter.joinToString(" ")) -> 0
                woerter.all { w -> teile.any { it.startsWith(w) } } -> 1
                else -> 2
            }
        }
        val st = stuecke.mapNotNull { s -> (passt("${s.titel} ${s.kuenstler} ${s.album}") ?: return@mapNotNull null).let { r ->
            (passt(s.titel)?.let { it } ?: (r + 3)) to s } }
            .sortedWith(compareBy({ it.first }, { norm(it.second.titel) })).map { it.second }
        val al = alben.mapNotNull { a -> passt("${a.name} ${a.kuenstler}")?.let { (passt(a.name) ?: (it + 3)) to a } }
            .sortedWith(compareBy({ it.first }, { norm(it.second.name) })).map { it.second }
        val ku = kuenstler.mapNotNull { k -> passt(k.name)?.let { it to k } }.sortedBy { it.first }.map { it.second }
        val ge = genres.mapNotNull { g -> passt(g.name)?.let { it to g } }.sortedBy { it.first }.map { it.second }
        val pl = playlisten.mapNotNull { p -> passt(p.name)?.let { it to p } }.sortedBy { it.first }.map { it.second }
        return Suchergebnis(st, al, ku, ge, pl)
    }

    fun json(): JSONObject {
        val o = JSONObject().put("version", 1).put("ordner", ordner.json()).put("stand", stand).put("wurzel", wurzelKennung ?: "")
        o.put("stuecke", JSONArray().apply { rohStuecke.forEach { put(it.json()) } })
        if (korrekturen.isNotEmpty()) o.put("korrekturen", JSONObject().apply { korrekturen.forEach { (k, v) -> put(k, v.json()) } })
        if (kuenstlerNamen.isNotEmpty()) o.put("kuenstlerNamen", JSONObject(kuenstlerNamen as Map<*, *>))
        o.put("kennungen", JSONObject(ordnerKennungen as Map<*, *>))
        o.put("cover", JSONObject(cover as Map<*, *>))
        o.put("kuenstlerBilder", JSONObject(kuenstlerBilder as Map<*, *>))
        o.put("genreErgaenzt", JSONObject(genreErgaenzt as Map<*, *>))
        o.put("versucht", JSONObject(versucht as Map<*, *>))
        o.put("ordnerBilder", JSONObject(ordnerBilder as Map<*, *>))
        o.put("songtexte", JSONArray(songtexte.toList()))
        o.put("playlisten", JSONArray(playlistDateien))
        return o
    }

    fun mit(
        stuecke: List<Stueck> = this.rohStuecke, ordnerKennungen: Map<String, String> = this.ordnerKennungen,
        wurzelKennung: String? = this.wurzelKennung, stand: Long = this.stand, cover: Map<String, String> = this.cover,
        kuenstlerBilder: Map<String, String> = this.kuenstlerBilder, genreErgaenzt: Map<String, String> = this.genreErgaenzt,
        versucht: Map<String, Long> = this.versucht, ordnerBilder: Map<String, String> = this.ordnerBilder,
        songtexte: Set<String> = this.songtexte, playlistDateien: List<String> = this.playlistDateien, schreibbar: Boolean = this.schreibbar,
        korrekturen: Map<String, AlbumKorrektur> = this.korrekturen, kuenstlerNamen: Map<String, String> = this.kuenstlerNamen,
    ) = Katalog(ordner, stuecke, ordnerKennungen, wurzelKennung, stand, cover, kuenstlerBilder, genreErgaenzt, versucht,
        ordnerBilder, songtexte, playlistDateien, schreibbar, korrekturen, kuenstlerNamen)

    companion object {
        fun leer(o: MusikOrdner, schreibbar: Boolean) =
            Katalog(o, emptyList(), emptyMap(), null, 0, emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptySet(), emptyList(), schreibbar)

        private fun karte(o: JSONObject?): Map<String, String> = o?.let { j -> j.keys().asSequence().associateWith { j.optString(it) } } ?: emptyMap()

        fun aus(o: JSONObject, schreibbar: Boolean): Katalog? {
            val ordner = MusikOrdner.aus(o.optJSONObject("ordner")) ?: return null
            val a = o.optJSONArray("stuecke") ?: JSONArray()
            val v = o.optJSONObject("versucht")
            return Katalog(
                ordner, (0 until a.length()).map { Stueck.aus(a.getJSONObject(it)) }, karte(o.optJSONObject("kennungen")),
                o.optString("wurzel").ifEmpty { null }, o.optLong("stand"), karte(o.optJSONObject("cover")),
                karte(o.optJSONObject("kuenstlerBilder")), karte(o.optJSONObject("genreErgaenzt")),
                v?.let { j -> j.keys().asSequence().associateWith { j.optLong(it) } } ?: emptyMap(),
                karte(o.optJSONObject("ordnerBilder")),
                o.optJSONArray("songtexte")?.let { j -> (0 until j.length()).map { j.optString(it) }.toSet() } ?: emptySet(),
                o.optJSONArray("playlisten")?.let { j -> (0 until j.length()).map { j.optString(it) } } ?: emptyList(),
                schreibbar,
                o.optJSONObject("korrekturen")?.let { j -> j.keys().asSequence().associateWith { AlbumKorrektur.aus(j.getJSONObject(it)) } } ?: emptyMap(),
                karte(o.optJSONObject("kuenstlerNamen")),
            )
        }
    }
}

// Genre-Namen vereinheitlichen: „(17)Rock“ → „Rock“, „17“ → „Rock“, „rock; pop“ → „Rock“
fun genreName(roh: String): String {
    var g = roh.trim()
    if (g.isEmpty()) return ""
    Regex("^\\((\\d+)\\)(.*)$").find(g)?.let { m -> g = m.groupValues[2].trim().ifEmpty { ID3_GENRES.getOrNull(m.groupValues[1].toInt()) ?: "" } }
    if (g.all { it.isDigit() }) g = ID3_GENRES.getOrNull(g.toInt()) ?: ""
    g = g.split(';', '/', ',', '|').first().trim()
    return g.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
}

private val ID3_GENRES = listOf(
    "Blues", "Classic Rock", "Country", "Dance", "Disco", "Funk", "Grunge", "Hip-Hop", "Jazz", "Metal", "New Age", "Oldies",
    "Other", "Pop", "R&B", "Rap", "Reggae", "Rock", "Techno", "Industrial", "Alternative", "Ska", "Death Metal", "Pranks",
    "Soundtrack", "Euro-Techno", "Ambient", "Trip-Hop", "Vocal", "Jazz+Funk", "Fusion", "Trance", "Classical", "Instrumental",
    "Acid", "House", "Game", "Sound Clip", "Gospel", "Noise", "Alternative Rock", "Bass", "Soul", "Punk", "Space", "Meditative",
    "Instrumental Pop", "Instrumental Rock", "Ethnic", "Gothic", "Darkwave", "Techno-Industrial", "Electronic", "Pop-Folk",
    "Eurodance", "Dream", "Southern Rock", "Comedy", "Cult", "Gangsta", "Top 40", "Christian Rap", "Pop/Funk", "Jungle",
    "Native American", "Cabaret", "New Wave", "Psychedelic", "Rave", "Showtunes", "Trailer", "Lo-Fi", "Tribal", "Acid Punk",
    "Acid Jazz", "Polka", "Retro", "Musical", "Rock & Roll", "Hard Rock",
)

// ── Zustand des Musikbereichs (eine Instanz für App und Wiedergabedienst) ──
object Musik {
    val ordner = mutableStateOf<MusikOrdner?>(null)
    val katalog = mutableStateOf<Katalog?>(null)
    val einlesen = mutableStateOf<String?>(null)        // läuft: Text für die Anzeige
    val fortschritt = mutableStateOf<Float?>(null)
    val playlisten = mutableStateListOf<Playlist>()
    val version = mutableStateOf(0)                       // zählt hoch, wenn Cover/Bilder nachgeladen wurden
    private var geladen = false
    lateinit var verzeichnis: File; private set
    private lateinit var prefs: android.content.SharedPreferences

    fun laden(c: Context) {
        if (geladen) return
        geladen = true
        verzeichnis = File(c.applicationContext.filesDir, "musik").apply { mkdirs() }
        prefs = c.applicationContext.getSharedPreferences("musik", Context.MODE_PRIVATE)
        ordner.value = runCatching { MusikOrdner.aus(JSONObject(prefs.getString("ordner", "") ?: "")) }.getOrNull()
        ordner.value?.let { o -> katalog.value = lokalLesen(o) }
        playlisten.clear()
        runCatching {
            val a = JSONArray(prefs.getString("playlisten", "[]"))
            for (i in 0 until a.length()) a.getJSONObject(i).let { p ->
                val e = p.getJSONArray("e")
                playlisten += Playlist(p.getString("r"), p.getString("p"), p.getString("n"), (0 until e.length()).map { e.getString(it) })
            }
        }
    }

    fun ordnerSetzen(o: MusikOrdner?) {
        ordner.value = o
        prefs.edit().putString("ordner", o?.json()?.toString() ?: "").apply()
        katalog.value = o?.let { lokalLesen(it) }
        playlisten.clear(); playlistenMerken()
    }

    fun playlistenMerken() {
        val a = JSONArray()
        playlisten.forEach { p -> a.put(JSONObject().put("r", p.repo).put("p", p.pfad).put("n", p.name).put("e", JSONArray(p.eintraege))) }
        prefs.edit().putString("playlisten", a.toString()).apply()
    }

    fun einstellung(name: String, standard: Boolean) = prefs.getBoolean(name, standard)
    fun einstellungSetzen(name: String, wert: Boolean) = prefs.edit().putBoolean(name, wert).apply()
    fun einstellungZahl(name: String, standard: Float) = prefs.getFloat(name, standard)
    fun einstellungZahlSetzen(name: String, wert: Float) = prefs.edit().putFloat(name, wert).apply()
    fun cacheMb() = prefs.getLong("cacheMb", 1024)
    fun cacheMbSetzen(mb: Long) = prefs.edit().putLong("cacheMb", mb).apply()

    private fun katalogDatei(o: MusikOrdner) = File(verzeichnis, "katalog-${kurzHash(o.schluessel)}.json")
    val coverOrdner: File get() = File(verzeichnis, "cover").apply { mkdirs() }
    fun coverDatei(kennung: String) = File(coverOrdner, "$kennung.jpg")

    private fun lokalLesen(o: MusikOrdner): Katalog? = runCatching {
        val f = katalogDatei(o)
        if (!f.isFile) null else Katalog.aus(JSONObject(f.readText()), prefs.getBoolean("schreibbar:${o.schluessel}", true))
    }.getOrNull()

    fun katalogSetzen(k: Katalog, speichern: Boolean = true) {
        if (ordner.value?.schluessel != k.ordner.schluessel) return
        katalog.value = k
        if (speichern) {
            prefs.edit().putBoolean("schreibbar:${k.ordner.schluessel}", k.schreibbar).apply()
            val f = katalogDatei(k.ordner)
            val tmp = File(f.path + ".neu")
            tmp.writeText(k.json().toString())
            tmp.renameTo(f)
        }
    }
}
