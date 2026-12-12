package de.herdenzentrale.cloud

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.Locale

// ── Videos: Datenmodell ──
// Zwei Bereiche: KINO (Filme & Serien, Infos aus TMDB) und ERINNERUNGEN (eigene Videos, zu Ereignissen gebündelt).
// Pro gewähltem Ordner entsteht auf dem Handy ein Katalog; er liegt zusätzlich unter <Ordner>/.cloud-video/
// (katalog.json.gz, bilder/<kennung>.jpg), damit weitere Geräte nichts neu lesen müssen.
// Diese Datei kennt keine Oberfläche – die Logik soll auch eine spätere Google-TV-App tragen.

enum class Bereich(val titel: String) { KINO("Kino"), ERINNERUNGEN("Erinnerungen") }

data class VideoOrdner(val repo: String, val repoName: String, val pfad: String, val bereich: Bereich) {
    val schluessel get() = "$repo:${pfad.trimEnd('/').ifEmpty { "/" }}"
    val datenPfad get() = pfad.trimEnd('/') + "/.cloud-video"
    val name get() = pfad.trimEnd('/').substringAfterLast('/').ifEmpty { repoName }
    fun json(): JSONObject = JSONObject().put("repo", repo).put("repoName", repoName).put("pfad", pfad).put("bereich", bereich.name)

    companion object {
        fun aus(o: JSONObject?): VideoOrdner? = o?.let {
            VideoOrdner(it.optString("repo"), it.optString("repoName"), it.optString("pfad", "/"),
                runCatching { Bereich.valueOf(it.optString("bereich")) }.getOrDefault(Bereich.KINO))
        }?.takeIf { it.repo.isNotEmpty() }
    }
}

// Ton- oder Untertitelspur in der Datei
data class Spur(val typ: String, val sprache: String, val codec: String, val kanaele: Int = 0, val titel: String = "") {
    fun json(): JSONObject = JSONObject().put("t", typ).put("s", sprache).put("c", codec).put("k", kanaele).put("n", titel)
    companion object {
        fun aus(o: JSONObject) = Spur(o.optString("t"), o.optString("s"), o.optString("c"), o.optInt("k"), o.optString("n"))
    }
}

data class VideoDatei(
    val repo: String, val pfad: String, val id: String, val groesse: Long, val geaendert: Long,
    val dauer: Long = 0, val breite: Int = 0, val hoehe: Int = 0, val drehung: Int = 0,
    val vcodec: String = "", val hdr: Boolean = false, val spuren: List<Spur> = emptyList(),
    val untertitel: List<String> = emptyList(),          // .srt/.ass/.vtt neben der Datei
    val aufgenommen: Long = 0,                            // ms; aus den Metadaten der Kamera
    val breitengrad: Double? = null, val laengengrad: Double? = null, val ort: String? = null,
    val bild: String? = null, val bildWert: Int = 0,      // Standbild (Kennung) und wie „gut“ es ist
    val gelesen: Boolean = false,
) {
    val schluessel get() = "$repo:$pfad"
    val name get() = pfad.substringAfterLast('/')
    val stamm get() = name.substringBeforeLast('.')
    val ordner get() = pfad.substringBeforeLast('/').ifEmpty { "/" }
    val endung get() = name.substringAfterLast('.', "").lowercase()
    val zeit get() = if (aufgenommen > 0) aufgenommen else geaendert * 1000
    // Breite/Höhe wie angezeigt (Handyvideos sind oft gedreht gespeichert)
    val zeigeBreite get() = if (drehung % 180 != 0) hoehe else breite
    val zeigeHoehe get() = if (drehung % 180 != 0) breite else hoehe
    val hochkant get() = zeigeHoehe > zeigeBreite && zeigeBreite > 0
    val bitrate: Long get() = if (dauer > 0) groesse * 8 * 1000 / dauer else 0     // bit/s
    val aufloesung: String get() {
        val h = minOf(zeigeBreite, zeigeHoehe).takeIf { it > 0 } ?: return ""
        val b = maxOf(zeigeBreite, zeigeHoehe)
        return when { b >= 3200 || h >= 1800 -> "4K"; b >= 1900 || h >= 1000 -> "HD"; b >= 1200 || h >= 700 -> "720p"; else -> "SD" }
    }
    val tonspuren get() = spuren.filter { it.typ == "a" }
    val untertitelSpuren get() = spuren.filter { it.typ == "u" }

    fun json(): JSONObject = JSONObject().put("p", pfad).put("i", id).put("g", groesse).put("m", geaendert)
        .put("d", dauer).put("b", breite).put("h", hoehe).put("r", drehung).put("v", vcodec).put("hdr", hdr)
        .put("sp", JSONArray().apply { spuren.forEach { put(it.json()) } })
        .put("ut", JSONArray(untertitel)).put("auf", aufgenommen)
        .apply { breitengrad?.let { put("lat", it) }; laengengrad?.let { put("lon", it) }; ort?.let { put("ort", it) }; bild?.let { put("bi", it) } }
        .put("bw", bildWert).put("ok", gelesen)

    companion object {
        fun aus(o: JSONObject, repo: String) = VideoDatei(
            repo, o.optString("p"), o.optString("i"), o.optLong("g"), o.optLong("m"),
            o.optLong("d"), o.optInt("b"), o.optInt("h"), o.optInt("r"), o.optString("v"), o.optBoolean("hdr"),
            o.optJSONArray("sp")?.let { a -> (0 until a.length()).map { Spur.aus(a.getJSONObject(it)) } } ?: emptyList(),
            o.optJSONArray("ut")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            o.optLong("auf"),
            if (o.has("lat")) o.optDouble("lat") else null, if (o.has("lon")) o.optDouble("lon") else null,
            o.optString("ort").ifEmpty { null }, o.optString("bi").ifEmpty { null }, o.optInt("bw"), o.optBoolean("ok"))
    }
}

// ── Infos zu Filmen und Serien (TMDB oder nur aus dem Dateinamen) ──
data class Person(val name: String, val rolle: String, val bild: String?) {
    fun json(): JSONObject = JSONObject().put("n", name).put("r", rolle).apply { bild?.let { put("b", it) } }
    companion object { fun aus(o: JSONObject) = Person(o.optString("n"), o.optString("r"), o.optString("b").ifEmpty { null }) }
}

data class FolgeInfo(val titel: String, val inhalt: String, val bild: String?, val laufzeit: Int) {
    fun json(): JSONObject = JSONObject().put("t", titel).put("i", inhalt).put("l", laufzeit).apply { bild?.let { put("b", it) } }
    companion object { fun aus(o: JSONObject) = FolgeInfo(o.optString("t"), o.optString("i"), o.optString("b").ifEmpty { null }, o.optInt("l")) }
}

data class StaffelInfo(val name: String, val poster: String?, val folgen: Map<Int, FolgeInfo>) {
    fun json(): JSONObject = JSONObject().put("n", name).apply { poster?.let { put("p", it) } }
        .put("f", JSONObject().apply { folgen.forEach { (nr, f) -> put(nr.toString(), f.json()) } })
    companion object {
        fun aus(o: JSONObject) = StaffelInfo(o.optString("n"), o.optString("p").ifEmpty { null },
            o.optJSONObject("f")?.let { f -> f.keys().asSequence().associate { it.toInt() to FolgeInfo.aus(f.getJSONObject(it)) } } ?: emptyMap())
    }
}

data class Werk(
    val schluessel: String, val serie: Boolean, val titel: String, val jahr: Int,
    val tmdb: Int = 0, val originalTitel: String = "", val inhalt: String = "", val slogan: String = "",
    val poster: String? = null, val hintergrund: String? = null,
    val genres: List<String> = emptyList(), val fsk: Int = -1, val bewertung: Double = 0.0, val laufzeit: Int = 0,
    val besetzung: List<Person> = emptyList(), val regie: String = "",
    val reihe: String = "", val reiheId: Int = 0, val trailer: String = "",
    val staffeln: Map<Int, StaffelInfo> = emptyMap(), val versucht: Long = 0,
    val fest: Boolean = false,          // von Hand gewählt oder eingetragen: die Automatik ändert nichts mehr (außer neuen Staffeln)
) {
    fun json(): JSONObject = JSONObject().put("k", schluessel).put("s", serie).put("t", titel).put("j", jahr)
        .put("tmdb", tmdb).put("ot", originalTitel).put("i", inhalt).put("sl", slogan)
        .apply { poster?.let { put("po", it) }; hintergrund?.let { put("hg", it) } }
        .put("ge", JSONArray(genres)).put("fsk", fsk).put("bew", bewertung).put("lz", laufzeit)
        .put("be", JSONArray().apply { besetzung.forEach { put(it.json()) } }).put("re", regie)
        .put("rh", reihe).put("rhi", reiheId).put("tr", trailer)
        .put("st", JSONObject().apply { staffeln.forEach { (nr, s) -> put(nr.toString(), s.json()) } }).put("ve", versucht)
        .apply { if (fest) put("fe", true) }

    companion object {
        fun aus(o: JSONObject) = Werk(
            o.optString("k"), o.optBoolean("s"), o.optString("t"), o.optInt("j"),
            o.optInt("tmdb"), o.optString("ot"), o.optString("i"), o.optString("sl"),
            o.optString("po").ifEmpty { null }, o.optString("hg").ifEmpty { null },
            o.optJSONArray("ge")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            o.optInt("fsk", -1), o.optDouble("bew", 0.0), o.optInt("lz"),
            o.optJSONArray("be")?.let { a -> (0 until a.length()).map { Person.aus(a.getJSONObject(it)) } } ?: emptyList(),
            o.optString("re"), o.optString("rh"), o.optInt("rhi"), o.optString("tr"),
            o.optJSONObject("st")?.let { st -> st.keys().asSequence().associate { it.toInt() to StaffelInfo.aus(st.getJSONObject(it)) } } ?: emptyMap(),
            o.optLong("ve"), o.optBoolean("fe"))
    }
}

// Eigene Angaben zu einem Ereignis (Erinnerungen): Titel, Text, Titelbild – gelten auf allen Geräten
data class EreignisInfo(val titel: String = "", val text: String = "", val titelbild: String = "", val zeit: Long = 0) {
    fun json(): JSONObject = JSONObject().put("t", titel).put("x", text).put("b", titelbild).put("z", zeit)
    companion object { fun aus(o: JSONObject) = EreignisInfo(o.optString("t"), o.optString("x"), o.optString("b"), o.optLong("z")) }
}

// ── Was ein Dateiname über Film oder Folge verrät (Plex/Jellyfin-Schreibweise) ──
data class Erkennung(val serie: Boolean, val titel: String, val jahr: Int, val staffel: Int = 0, val folge: Int = 0,
                     val folgeBis: Int = 0, val folgenTitel: String = "") {
    val werkSchluessel get() = if (serie) "s:" + norm(titel) else "f:" + norm(titel) + "|" + jahr
}

object Namen {
    private val SXE = Regex("(?i)(?:^|[ ._\\-\\[(])s(\\d{1,2})[ ._-]?e(\\d{1,3})(?:[ ._-]?(?:e|-)(\\d{1,3}))?")
    private val XFORM = Regex("(?i)(?:^|[ ._\\-])(\\d{1,2})x(\\d{2,3})(?=[ ._\\-]|$)")
    private val FOLGE_WORT = Regex("(?i)(?:^|[ ._\\-])(?:folge|episode|ep|teil)[ ._-]?(\\d{1,3})")
    private val NUMMER_VORNE = Regex("^(\\d{1,3})(?:[ ._\\-]+|$)")
    private val STAFFEL_ORDNER = Regex("(?i)^(?:staffel|season|series|serie|s)[ ._-]*(\\d{1,2})(?:\\D.*)?$")
    private val JAHR = Regex("(?:^|[ ._(\\[\\-])((?:19|20)\\d{2})(?=[)\\] ._\\-]|$)")
    private val MUELL = Regex("(?i)(?:^|[ ._\\-\\[(])(?:2160p|1080p|1080i|720p|576p|480p|4k|uhd|hdr10\\+?|hdr|dolby[ .]?vision|dovi|bluray|blu-ray|bdrip|brrip|bdremux|webrip|web-dl|webdl|hdtv|dvdrip|dvd9|dvd5|remux|x264|x265|h\\.?264|h\\.?265|hevc|avc|av1|aac|ac3|eac3|dd\\+?|ddp|dts(?:-hd|-x)?|truehd|atmos|german|deutsch|english|dubbed|dl|multi|ml|extended|unrated|uncut|directors[ .]?cut|remastered|proper|repack|internal|imax|complete|komplett)(?=[ ._\\-\\])]|$).*$")
    val EXTRAS = Regex("(?i)^(extras?|featurettes?|behind the scenes|deleted scenes|interviews?|scenes|shorts|trailers?|other|samples?|bonus)$")

    // „Der.Name.der.Rose“ → „Der Name der Rose“ (Punkte nur ersetzen, wenn es keine Leerzeichen gibt)
    fun aufraeumen(s: String): String {
        var t = s.replace('_', ' ')
        if (!t.contains(' ')) t = t.replace('.', ' ')
        t = t.replace(MUELL, "").replace(Regex("\\s*[\\[(][^\\])]*[\\])]\\s*$"), "")
        return t.replace(Regex("\\s{2,}"), " ").trim(' ', '-', '.', '_')
    }

    private fun ohneJahr(s: String): Pair<String, Int> {
        val m = JAHR.findAll(s).lastOrNull { it.range.first > 0 } ?: return aufraeumen(s) to 0
        return aufraeumen(s.substring(0, m.range.first)) to m.groupValues[1].toInt()
    }

    // relativ: Pfad unterhalb des gewählten Ordners, z. B. „/Breaking Bad/Staffel 1/S01E02 - Katzen.mkv“
    fun erkennen(relativ: String): Erkennung {
        val teile = relativ.trim('/').split('/')
        val datei = teile.last()
        val stamm = datei.substringBeforeLast('.')
        val ordner = teile.dropLast(1)
        val serienOrdner = ordner.lastOrNull { !STAFFEL_ORDNER.matches(it) }
        val staffelOrdner = ordner.lastOrNull()?.let { STAFFEL_ORDNER.find(it) }?.groupValues?.get(1)?.toIntOrNull()

        val sxe = SXE.find(stamm) ?: XFORM.find(stamm)
        if (sxe != null) {
            val staffel = sxe.groupValues[1].toInt()
            val folge = sxe.groupValues[2].toInt()
            val bis = sxe.groupValues.getOrNull(3)?.toIntOrNull() ?: 0
            val vorne = aufraeumen(stamm.substring(0, sxe.range.first))
            val hinten = aufraeumen(stamm.substring(sxe.range.last + 1)).trim(' ', '-')
            // Serienname: lieber der Ordner („Breaking Bad/Staffel 1/…“), sonst was vor S01E02 steht
            val ordnerName = serienOrdner?.let { ohneJahr(it).first }?.takeIf { it.isNotBlank() }
            val name = when {
                ordnerName == null -> vorne.ifBlank { stamm }
                vorne.isBlank() || staffelOrdner != null -> ordnerName
                norm(vorne).replace(" ", "").startsWith(norm(ordnerName).replace(" ", "").take(4)) -> ordnerName
                else -> vorne
            }
            val (titel, jahr) = ohneJahr(name)
            return Erkennung(true, titel.ifBlank { name }, jahr, staffel, folge, bis, hinten)
        }
        // „Staffel 2/03 - Titel.mkv“ oder „Folge 3“
        if (staffelOrdner != null && serienOrdner != null) {
            val nr = (FOLGE_WORT.find(stamm) ?: NUMMER_VORNE.find(stamm))?.groupValues?.get(1)?.toIntOrNull()
            if (nr != null) {
                val rest = aufraeumen(stamm.replace(FOLGE_WORT, " ").replace(NUMMER_VORNE, "")).trim(' ', '-')
                val (name, jahr) = ohneJahr(serienOrdner)
                return Erkennung(true, name, jahr, staffelOrdner, nr, 0, rest)
            }
        }
        // Film: „Titel (Jahr)“ – sonst der Ordnername, wenn die Datei nichtssagend heißt
        var (titel, jahr) = ohneJahr(stamm)
        val elternOrdner = ordner.lastOrNull()
        if (elternOrdner != null) {
            val (oTitel, oJahr) = ohneJahr(elternOrdner)
            val nichtssagend = titel.length < 3 || Regex("(?i)^(movie|film|video|main|feature|title ?\\d*|vts.*|bdmv)$").matches(titel)
            if ((jahr == 0 && oJahr > 0 && (nichtssagend || norm(oTitel).replace(" ", "").contains(norm(titel).replace(" ", "").take(6)))) || nichtssagend) {
                titel = oTitel; jahr = oJahr
            }
        }
        return Erkennung(false, titel.ifBlank { stamm }, jahr)
    }
}

// ── Katalog eines gewählten Ordners ──
class VideoKatalog(
    val ordner: VideoOrdner,
    val dateien: List<VideoDatei>,
    val werke: Map<String, Werk>,
    val ereignisse: Map<String, EreignisInfo>,
    val ordnerBilder: Map<String, List<String>>,       // Ordner → poster.jpg, fanart.jpg …
    val ordnerKennungen: Map<String, String>,
    val wurzelKennung: String?,
    val stand: Long,
    val schreibbar: Boolean,
) {
    val nachPfad: Map<String, VideoDatei> by lazy { dateien.associateBy { it.pfad } }

    fun relativ(pfad: String) = pfad.removePrefix(ordner.pfad.trimEnd('/'))

    fun mit(dateien: List<VideoDatei> = this.dateien, werke: Map<String, Werk> = this.werke, ereignisse: Map<String, EreignisInfo> = this.ereignisse,
            stand: Long = this.stand) =
        VideoKatalog(ordner, dateien, werke, ereignisse, ordnerBilder, ordnerKennungen, wurzelKennung, stand, schreibbar)

    fun json(): JSONObject = JSONObject().put("v", 1).put("ordner", ordner.json())
        .put("dateien", JSONArray().apply { dateien.forEach { put(it.json()) } })
        .put("werke", JSONArray().apply { werke.values.forEach { put(it.json()) } })
        .put("ereignisse", JSONObject().apply { ereignisse.forEach { (k, e) -> put(k, e.json()) } })
        .put("bilder", JSONObject().apply { ordnerBilder.forEach { (k, l) -> put(k, JSONArray(l)) } })
        .put("kennungen", JSONObject(ordnerKennungen as Map<*, *>))
        .put("wurzel", wurzelKennung ?: "").put("stand", stand)

    companion object {
        fun aus(o: JSONObject, schreibbar: Boolean): VideoKatalog? {
            val ordner = VideoOrdner.aus(o.optJSONObject("ordner")) ?: return null
            val d = o.optJSONArray("dateien") ?: JSONArray()
            val w = o.optJSONArray("werke") ?: JSONArray()
            val e = o.optJSONObject("ereignisse") ?: JSONObject()
            val b = o.optJSONObject("bilder") ?: JSONObject()
            val k = o.optJSONObject("kennungen") ?: JSONObject()
            return VideoKatalog(ordner,
                (0 until d.length()).map { VideoDatei.aus(d.getJSONObject(it), ordner.repo) },
                (0 until w.length()).map { Werk.aus(w.getJSONObject(it)) }.associateBy { it.schluessel },
                e.keys().asSequence().associateWith { EreignisInfo.aus(e.getJSONObject(it)) },
                b.keys().asSequence().associateWith { key -> b.getJSONArray(key).let { a -> (0 until a.length()).map { a.getString(it) } } },
                k.keys().asSequence().associateWith { k.getString(it) },
                o.optString("wurzel").ifEmpty { null }, o.optLong("stand"), schreibbar)
        }
    }
}

// ── Zusammengesetzte Sicht über alle Kataloge ──
class Film(val werk: Werk, val versionen: List<VideoDatei>, val ordner: VideoOrdner) {
    val datei get() = versionen.first()
    val hinzugefuegt get() = versionen.maxOf { it.geaendert }
}

class Folge(val staffel: Int, val nr: Int, val bis: Int, val datei: VideoDatei, val info: FolgeInfo?, val ersatzTitel: String) {
    val titel get() = info?.titel?.takeIf { it.isNotBlank() } ?: ersatzTitel.ifBlank { "Folge $nr" }
    val kurz get() = "S$staffel F$nr" + (if (bis > nr) "–$bis" else "")
}

class Serie(val werk: Werk, val folgen: List<Folge>, val ordner: VideoOrdner) {
    val staffeln: Map<Int, List<Folge>> by lazy { folgen.groupBy { it.staffel }.toSortedMap() }
    val hinzugefuegt get() = folgen.maxOf { it.datei.geaendert }
}

class Ereignis(val id: String, val titel: String, val text: String, val clips: List<VideoDatei>, val ort: String?,
               val titelbild: VideoDatei?, val ordner: VideoOrdner, val ordnerPfad: String, val eigenerTitel: Boolean) {
    val von get() = clips.first().zeit
    val bis get() = clips.last().zeit
    val dauer get() = clips.sumOf { it.dauer }
    val jahr: Int get() = Calendar.getInstance().apply { timeInMillis = von }.get(Calendar.YEAR)
}

class VideoBibliothek(val kataloge: List<VideoKatalog>) {
    val filme: List<Film>
    val serien: List<Serie>
    val ereignisse: List<Ereignis>
    private val werkNach = HashMap<String, Werk>()
    private val nachDatei = HashMap<String, Any>()     // Dateischlüssel → Film | Serie | Ereignis

    init {
        val filmDateien = LinkedHashMap<String, MutableList<Pair<VideoDatei, VideoKatalog>>>()
        val folgenNach = LinkedHashMap<String, MutableList<Triple<VideoDatei, Erkennung, VideoKatalog>>>()
        val fallback = HashMap<String, Erkennung>()
        for (k in kataloge) {
            k.werke.values.forEach { w -> val alt = werkNach[w.schluessel]; if (alt == null || (alt.tmdb == 0 && w.tmdb != 0)) werkNach[w.schluessel] = w }
            if (k.ordner.bereich != Bereich.KINO) continue
            for (d in k.dateien) {
                val e = Namen.erkennen(k.relativ(d.pfad))
                fallback.putIfAbsent(e.werkSchluessel, e)
                if (e.serie) folgenNach.getOrPut(e.werkSchluessel) { ArrayList() } += Triple(d, e, k)
                else filmDateien.getOrPut(e.werkSchluessel) { ArrayList() } += d to k
            }
        }
        fun werk(schluessel: String): Werk = werkNach[schluessel] ?: fallback.getValue(schluessel).let { Werk(schluessel, it.serie, it.titel, it.jahr) }
        filme = filmDateien.map { (key, liste) ->
            // Beste Fassung zuerst: Auflösung, dann Größe
            val versionen = liste.map { it.first }.sortedWith(compareByDescending<VideoDatei> { maxOf(it.zeigeBreite, it.zeigeHoehe) }.thenByDescending { it.groesse })
            Film(werk(key), versionen, liste.first().second.ordner)
        }.sortedBy { norm(it.werk.titel) }
        serien = folgenNach.map { (key, liste) ->
            val w = werk(key)
            val folgen = liste.map { (d, e, _) -> Folge(e.staffel, e.folge, e.folgeBis, d, w.staffeln[e.staffel]?.folgen?.get(e.folge), e.folgenTitel) }
                .distinctBy { it.staffel to it.nr }.sortedWith(compareBy({ it.staffel }, { it.nr }))
            Serie(w, folgen, liste.first().third.ordner)
        }.sortedBy { norm(it.werk.titel) }
        ereignisse = kataloge.filter { it.ordner.bereich == Bereich.ERINNERUNGEN }.flatMap { ereignisseBilden(it) }.sortedByDescending { it.von }
        filme.forEach { f -> f.versionen.forEach { nachDatei[it.schluessel] = f } }
        serien.forEach { s -> s.folgen.forEach { nachDatei[it.datei.schluessel] = s } }
        ereignisse.forEach { e -> e.clips.forEach { nachDatei[it.schluessel] = e } }
    }

    val filmNach: Map<String, Film> by lazy { filme.associateBy { it.werk.schluessel } }
    val serieNach: Map<String, Serie> by lazy { serien.associateBy { it.werk.schluessel } }
    val ereignisNach: Map<String, Ereignis> by lazy { ereignisse.associateBy { it.id } }
    fun zuDatei(schluessel: String): Any? = nachDatei[schluessel]

    val genres: List<String> by lazy {
        (filme.flatMap { it.werk.genres } + serien.flatMap { it.werk.genres }).groupingBy { it }.eachCount()
            .entries.sortedByDescending { it.value }.map { it.key }
    }
    val reihen: Map<String, List<Film>> by lazy {
        filme.filter { it.werk.reihe.isNotBlank() }.groupBy { it.werk.reihe }.filter { it.value.size > 1 }
            .mapValues { (_, l) -> l.sortedBy { it.werk.jahr } }
    }

    data class Treffer(val filme: List<Film>, val serien: List<Serie>, val folgen: List<Pair<Serie, Folge>>, val ereignisse: List<Ereignis>,
                       val personen: List<String>)

    fun suchen(q: String): Treffer {
        val n = norm(q).trim()
        if (n.isEmpty()) return Treffer(emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        fun passt(s: String) = norm(s).contains(n)
        val personen = (filme.flatMap { it.werk.besetzung } + serien.flatMap { it.werk.besetzung }).map { it.name }.filter { passt(it) }.distinct().take(8)
        return Treffer(
            filme.filter { passt(it.werk.titel) || passt(it.werk.originalTitel) || it.werk.besetzung.any { p -> passt(p.name) } || passt(it.werk.regie) },
            serien.filter { passt(it.werk.titel) || passt(it.werk.originalTitel) || it.werk.besetzung.any { p -> passt(p.name) } },
            serien.flatMap { s -> s.folgen.filter { passt(it.titel) }.map { s to it } }.take(20),
            ereignisse.filter { passt(it.titel) || passt(it.text) || (it.ort?.let(::passt) ?: false) },
            personen)
    }

    companion object {
        private val GENERISCH = Regex("(?i)^(camera|kamera|dcim|100andro|\\d{3}apple|videos?|movies|filme|clips|kamera-?uploads|camera ?uploads|" +
            "whatsapp ?video|whatsapp|telegram ?video|signal|screen ?recordings?|bildschirmaufnahmen|aufnahmen|downloads?|handy|smartphone|pixel|iphone)$")

        // Clips eines Ordners zu Ereignissen bündeln: benannte Ordner bleiben zusammen, Sammelordner (Kamera …)
        // werden an Lücken von mehr als 3 Tagen geteilt
        fun ereignisseBilden(k: VideoKatalog): List<Ereignis> {
            val ergebnis = ArrayList<Ereignis>()
            for ((ordnerPfad, clips) in k.dateien.groupBy { it.ordner }) {
                val sortiert = clips.sortedBy { it.zeit }
                val name = ordnerPfad.trimEnd('/').substringAfterLast('/')
                val sammel = ordnerPfad.trimEnd('/') == k.ordner.pfad.trimEnd('/') || GENERISCH.matches(name)
                val gruppen = ArrayList<MutableList<VideoDatei>>()
                for (c in sortiert) {
                    val letzte = gruppen.lastOrNull()
                    val luecke = sammel || (sortiert.last().zeit - sortiert.first().zeit > 60L * 86_400_000)
                    if (letzte == null || (luecke && c.zeit - letzte.last().zeit > 3L * 86_400_000)) gruppen += mutableListOf(c) else letzte += c
                }
                for (g in gruppen) {
                    val id = "e:" + kurzHash(k.ordner.repo + ordnerPfad + "|" + (if (gruppen.size > 1) tagSchluessel(g.first().zeit) else ""))
                    val info = k.ereignisse[id]
                    val ort = g.mapNotNull { it.ort }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
                    val eigener = info?.titel?.isNotBlank() == true
                    val titel = when {
                        eigener -> info!!.titel
                        !sammel -> name.replace(Regex("^\\d{4}[-_.]\\d{2}(?:[-_.]\\d{2})?[ _-]+"), "").ifBlank { name }
                        ort != null -> ort
                        else -> zeitraumText(g.first().zeit, g.last().zeit)
                    }
                    val bild = info?.titelbild?.takeIf { it.isNotBlank() }?.let { p -> g.firstOrNull { it.pfad == p } }
                        ?: g.filter { it.bild != null }.maxByOrNull { it.bildWert }
                    ergebnis += Ereignis(id, titel, info?.text ?: "", g, ort, bild, k.ordner, ordnerPfad, eigener)
                }
            }
            return ergebnis
        }

        private fun tagSchluessel(ms: Long) = Calendar.getInstance().apply { timeInMillis = ms }.let { "${it.get(Calendar.YEAR)}-${it.get(Calendar.DAY_OF_YEAR)}" }

        private val MONATE = listOf("Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober", "November", "Dezember")

        // „12.–19. Juli 2025“, „Juli 2025“, „30. Juli – 2. August 2025“
        fun zeitraumText(von: Long, bis: Long): String {
            val a = Calendar.getInstance().apply { timeInMillis = von }
            val b = Calendar.getInstance().apply { timeInMillis = bis }
            val ta = a.get(Calendar.DAY_OF_MONTH); val ma = a.get(Calendar.MONTH); val ja = a.get(Calendar.YEAR)
            val tb = b.get(Calendar.DAY_OF_MONTH); val mb = b.get(Calendar.MONTH); val jb = b.get(Calendar.YEAR)
            return when {
                ja == jb && ma == mb && ta == tb -> "$ta. ${MONATE[ma]} $ja"
                ja == jb && ma == mb -> "$ta.–$tb. ${MONATE[ma]} $ja"
                ja == jb -> "$ta. ${MONATE[ma]} – $tb. ${MONATE[mb]} $ja"
                else -> "${MONATE[ma]} $ja – ${MONATE[mb]} $jb"
            }
        }

        fun monatJahr(ms: Long): String = Calendar.getInstance().apply { timeInMillis = ms }.let { "${MONATE[it.get(Calendar.MONTH)]} ${it.get(Calendar.YEAR)}" }
    }
}

// ── Zustand des Videobereichs ──
object Videos {
    val ordner = mutableStateListOf<VideoOrdner>()
    val kataloge = mutableStateMapOf<String, VideoKatalog>()     // Ordnerschlüssel → Katalog
    val einlesen = mutableStateOf<String?>(null)
    val fortschritt = mutableStateOf<Float?>(null)
    val version = mutableIntStateOf(0)                            // zählt hoch, wenn Bilder nachgeladen wurden
    val bereich = mutableStateOf(Bereich.KINO)
    val kinder = mutableStateOf(false)
    val kinderFsk = mutableIntStateOf(6)
    private var geladen = false
    lateinit var verzeichnis: File; private set
    private lateinit var prefs: android.content.SharedPreferences
    private var bibCache: Pair<List<VideoKatalog>, VideoBibliothek>? = null

    fun laden(c: Context) {
        if (geladen) return
        geladen = true
        verzeichnis = File(c.applicationContext.filesDir, "video").apply { mkdirs() }
        prefs = c.applicationContext.getSharedPreferences("video", Context.MODE_PRIVATE)
        ordner.clear()
        runCatching { JSONArray(prefs.getString("ordner", "[]")).let { a -> for (i in 0 until a.length()) VideoOrdner.aus(a.getJSONObject(i))?.let { ordner += it } } }
        ordner.forEach { o -> lokalLesen(o)?.let { kataloge[o.schluessel] = it } }
        bereich.value = runCatching { Bereich.valueOf(prefs.getString("bereich", "KINO")!!) }.getOrDefault(Bereich.KINO)
        kinder.value = prefs.getBoolean("kinder", false)
        kinderFsk.intValue = prefs.getInt("kinderFsk", 6)
    }

    val geladenFertig get() = geladen

    // Sicht über alle Kataloge (wird nur neu gebaut, wenn sich ein Katalog geändert hat)
    val bib: VideoBibliothek get() {
        val liste = ordner.mapNotNull { kataloge[it.schluessel] }
        bibCache?.let { (alt, b) -> if (alt.size == liste.size && alt.indices.all { alt[it] === liste[it] }) return b }
        return VideoBibliothek(liste).also { bibCache = liste to it }
    }

    fun ordnerHinzufuegen(o: VideoOrdner) {
        if (ordner.any { it.schluessel == o.schluessel }) { ordner.removeAll { it.schluessel == o.schluessel } }
        ordner += o; ordnerMerken()
        lokalLesen(o)?.let { kataloge[o.schluessel] = it }
    }

    fun ordnerEntfernen(o: VideoOrdner) {
        ordner.removeAll { it.schluessel == o.schluessel }; kataloge.remove(o.schluessel); ordnerMerken()
        runCatching { katalogDatei(o).delete() }
    }

    private fun ordnerMerken() = prefs.edit().putString("ordner", JSONArray().apply { ordner.forEach { put(it.json()) } }.toString()).apply()

    fun bereichSetzen(b: Bereich) { bereich.value = b; prefs.edit().putString("bereich", b.name).apply() }
    fun kinderSetzen(an: Boolean) { kinder.value = an; prefs.edit().putBoolean("kinder", an).apply() }
    fun kinderFskSetzen(fsk: Int) { kinderFsk.intValue = fsk; prefs.edit().putInt("kinderFsk", fsk).apply() }
    fun einstellung(name: String, standard: Boolean) = prefs.getBoolean(name, standard)
    fun einstellungSetzen(name: String, wert: Boolean) = prefs.edit().putBoolean(name, wert).apply()
    fun cacheMb() = prefs.getLong("cacheMb", 3072)
    fun cacheMbSetzen(mb: Long) = prefs.edit().putLong("cacheMb", mb).apply()

    // Im Kinderbereich nur Freigegebenes (ohne bekannte Freigabe: ausgeblendet)
    fun erlaubt(w: Werk) = !kinder.value || (w.fsk in 0..kinderFsk.intValue)

    private fun katalogDatei(o: VideoOrdner) = File(verzeichnis, "katalog-${kurzHash(o.schluessel)}.json")
    val bilderOrdner: File get() = File(verzeichnis, "bilder").apply { mkdirs() }
    fun bildDatei(kennung: String) = File(bilderOrdner, "$kennung.jpg")

    private fun lokalLesen(o: VideoOrdner): VideoKatalog? = runCatching {
        val f = katalogDatei(o)
        if (!f.isFile) null else VideoKatalog.aus(JSONObject(f.readText()), prefs.getBoolean("schreibbar:${o.schluessel}", true))
    }.getOrNull()

    fun katalogSetzen(k: VideoKatalog, speichern: Boolean = true) {
        if (ordner.none { it.schluessel == k.ordner.schluessel }) return
        kataloge[k.ordner.schluessel] = k
        if (speichern) {
            prefs.edit().putBoolean("schreibbar:${k.ordner.schluessel}", k.schreibbar).apply()
            val f = katalogDatei(k.ordner)
            val tmp = File(f.path + ".neu")
            tmp.writeText(k.json().toString())
            tmp.renameTo(f)
        }
    }

    // In welchem Ordner liegt ein Bild in der Cloud? (für Geräte, die es noch nicht haben)
    fun ordnerFuerBild(kennung: String): VideoOrdner? = kataloge.values.firstOrNull { k ->
        k.werke.values.any { w -> w.poster == kennung || w.hintergrund == kennung || w.besetzung.any { it.bild == kennung } ||
            w.staffeln.values.any { s -> s.poster == kennung || s.folgen.values.any { it.bild == kennung } } } ||
            k.dateien.any { it.bild == kennung }
    }?.ordner

    fun dauerText(ms: Long): String {
        val min = (ms / 60_000).toInt()
        return when { min >= 60 -> "${min / 60} Std. ${min % 60} Min."; min > 0 -> "$min Min."; else -> "${ms / 1000} Sek." }
    }

    fun sprachName(code: String): String = when (code.lowercase().take(3)) {
        "de", "deu", "ger" -> "Deutsch"; "en", "eng" -> "Englisch"; "fr", "fra", "fre" -> "Französisch"; "es", "spa" -> "Spanisch"
        "it", "ita" -> "Italienisch"; "ja", "jpn" -> "Japanisch"; "nl", "nld", "dut" -> "Niederländisch"; "pl", "pol" -> "Polnisch"
        "tr", "tur" -> "Türkisch"; "ru", "rus" -> "Russisch"; "", "und" -> "Unbekannt"
        else -> runCatching { Locale(code).getDisplayLanguage(Locale.GERMAN) }.getOrNull()?.ifBlank { null } ?: code
    }
}

// ── Eigene Videodaten: Stelle, gesehen, zuletzt ──
// Liegen in „Meine Bibliothek“ unter /.cloud-video/nutzer.json und auf dem Handy; Abgleich: neuester Zeitstempel gewinnt.
object VideoNutzer {
    data class Stand(val ms: Long, val dauer: Long, val zeit: Long)

    val staende = mutableStateMapOf<String, Stand>()     // Dateischlüssel → Stelle
    val gesehen = mutableStateMapOf<String, Long>()     // Dateischlüssel → Zeit (negativ = wieder als ungesehen markiert)
    val zuletzt = mutableStateMapOf<String, Long>()     // Werk-/Ereignis-Schlüssel → zuletzt geschaut

    private const val ORDNER = "/.cloud-video"
    private const val DATEI = "nutzer.json"
    private var geladenFlag = false
    private var speichernJob: kotlinx.coroutines.Job? = null
    private fun lokal() = File(Videos.verzeichnis, DATEI)

    fun istGesehen(d: VideoDatei) = (gesehen[d.schluessel] ?: 0L) > 0
    fun fortschritt(d: VideoDatei): Float {
        val s = staende[d.schluessel] ?: return 0f
        val dauer = if (s.dauer > 0) s.dauer else d.dauer
        return if (dauer > 0) (s.ms.toFloat() / dauer).coerceIn(0f, 1f) else 0f
    }
    // Weiter an der Stelle, wenn mehr als 1 Minute und noch nicht fast am Ende
    fun startStelle(d: VideoDatei): Long {
        val s = staende[d.schluessel] ?: return 0
        val dauer = if (s.dauer > 0) s.dauer else d.dauer
        return if (s.ms > 60_000 && (dauer <= 0 || s.ms < dauer - 120_000)) s.ms else 0
    }

    fun stelle(d: VideoDatei, werk: String?, ms: Long, dauer: Long) {
        val jetzt = System.currentTimeMillis()
        staende[d.schluessel] = Stand(ms, dauer, jetzt)
        werk?.let { zuletzt[it] = jetzt }
        // Fast am Ende (oder im Abspann) = gesehen
        if (dauer > 0 && (ms > dauer * 0.92 || dauer - ms < 180_000) && !istGesehen(d)) gesehen[d.schluessel] = jetzt
        geaendert(lange = true)
    }

    fun gesehenSetzen(liste: List<VideoDatei>, an: Boolean) {
        val jetzt = System.currentTimeMillis()
        liste.forEach { d -> gesehen[d.schluessel] = if (an) jetzt else -jetzt; if (!an) staende.remove(d.schluessel) }
        geaendert()
    }

    fun laden() {
        if (geladenFlag) return
        geladenFlag = true
        runCatching { einlesen(JSONObject(lokal().readText())) }
        musikScope.launch { runCatching { abgleichen() } }
    }

    private fun einlesen(j: JSONObject) {
        j.optJSONObject("staende")?.let { s -> s.keys().forEach { k ->
            val x = s.getJSONObject(k); val neu = Stand(x.optLong("ms"), x.optLong("d"), x.optLong("z"))
            if (neu.zeit > (staende[k]?.zeit ?: 0L)) staende[k] = neu
        } }
        j.optJSONObject("gesehen")?.let { g -> g.keys().forEach { k -> val z = g.optLong(k); if (kotlin.math.abs(z) > kotlin.math.abs(gesehen[k] ?: 0L)) gesehen[k] = z } }
        j.optJSONObject("zuletzt")?.let { g -> g.keys().forEach { k -> val z = g.optLong(k); if (z > (zuletzt[k] ?: 0L)) zuletzt[k] = z } }
    }

    private fun json(): JSONObject = JSONObject()
        .put("staende", JSONObject().apply { staende.forEach { (k, s) -> put(k, JSONObject().put("ms", s.ms).put("d", s.dauer).put("z", s.zeit)) } })
        .put("gesehen", JSONObject(gesehen.toMap() as Map<*, *>))
        .put("zuletzt", JSONObject(zuletzt.toMap() as Map<*, *>))

    fun geaendert(lange: Boolean = false) {
        runCatching { lokal().writeText(json().toString()) }
        speichernJob?.cancel()
        speichernJob = musikScope.launch { kotlinx.coroutines.delay(if (lange) 60_000 else 10_000); runCatching { abgleichen() } }
    }

    fun jetztSichern() {
        if (!geladenFlag) return
        speichernJob?.cancel()
        speichernJob = musikScope.launch { runCatching { abgleichen() } }
    }

    private suspend fun abgleichen() {
        val repo = MusikNutzer.eigeneBibliothek()
        runCatching { Api.bytesLaden(repo, "$ORDNER/$DATEI") }.getOrNull()?.let { b -> runCatching { einlesen(JSONObject(String(b))) } }
        val text = json().toString()
        lokal().writeText(text)
        Api.ordnerAnlegen(repo, ORDNER)
        Api.datenSpeichern(repo, ORDNER, DATEI, text.toByteArray())
    }

    // „Weiterschauen“: angefangene Filme, bei Serien die nächste Folge; neueste zuerst
    fun weiterschauen(b: VideoBibliothek): List<Pair<Any, VideoDatei>> {
        val liste = ArrayList<Triple<Long, Any, VideoDatei>>()
        for ((werk, zeit) in zuletzt) {
            b.filmNach[werk]?.let { f ->
                if (!Videos.erlaubt(f.werk)) return@let
                val d = f.versionen.firstOrNull { startStelle(it) > 0 } ?: return@let
                liste += Triple(zeit, f, d)
            }
            b.serieNach[werk]?.let { s ->
                if (!Videos.erlaubt(s.werk)) return@let
                val angefangen = s.folgen.lastOrNull { startStelle(it.datei) > 0 }
                val naechste = angefangen ?: s.folgen.indexOfLast { istGesehen(it.datei) }.let { i -> s.folgen.getOrNull(i + 1) }
                naechste?.let { liste += Triple(zeit, s, it.datei) }
            }
        }
        return liste.sortedByDescending { it.first }.map { it.second to it.third }
    }

    // Nächste Folge einer Serie (für „Weiter mit …“)
    fun naechsteFolge(s: Serie): Folge? =
        s.folgen.lastOrNull { startStelle(it.datei) > 0 }
            ?: s.folgen.indexOfLast { istGesehen(it.datei) }.let { i -> s.folgen.getOrNull(i + 1) }
            ?: s.folgen.firstOrNull()
}
