package de.herdenzentrale.cloud

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

// ── Fotos: Index der gewählten Fotoordner (wie Musik/Videos auf dem Handy erzeugt, zusätzlich in der Cloud abgelegt) ──
// Index:        <Fotoordner>/.sortaurus/fotos/index.json.gz   (Aufnahmedaten aller Fotos und Videos – andere Geräte lesen nicht neu)
// Gemeinsames:  <Fotoordner>/.sortaurus/fotos/daten.json      (Alben, korrigierte Daten/Orte, Beschreibungen – für alle mit Zugriff)
// Persönliches: Meine Bibliothek /.sortaurus/fotos.json        (Favoriten – jede Person ihre eigenen)
// Die Fotodateien selbst bleiben unverändert.

data class FotoOrdner(val repo: String, val repoName: String, val pfad: String) {
    val schluessel get() = "$repo:$pfad"
    val name get() = pfad.trimEnd('/').substringAfterLast('/').ifEmpty { repoName }
    val datenPfad get() = pfad.trimEnd('/') + "/.sortaurus/fotos"
    fun json(): JSONObject = JSONObject().put("repo", repo).put("repoName", repoName).put("pfad", pfad)
    fun enthaelt(repo: String, pfad: String) = repo == this.repo && (this.pfad.trimEnd('/').isEmpty() || pfad.startsWith(this.pfad.trimEnd('/') + "/"))

    companion object {
        fun aus(o: JSONObject?): FotoOrdner? = o?.let { FotoOrdner(it.optString("repo"), it.optString("repoName"), it.optString("pfad", "/")) }?.takeIf { it.repo.isNotEmpty() }
    }
}

// Ein Foto oder Video im Index. zeit = Wanduhrzeit der Aufnahme als UTC-Millisekunden (so wie die Kamera sie zeigte).
data class Foto(
    val repo: String, val pfad: String, val id: String, val groesse: Long, val geaendert: Long,   // geaendert: Sekunden (Seafile)
    val zeit: Long = 0, val zeitQuelle: Int = Z_DATEI, val zone: Int? = null,
    val breite: Int = 0, val hoehe: Int = 0, val ausrichtung: Int = 1,
    val lat: Double? = null, val lon: Double? = null, val ort: String? = null,
    val kamera: String = "", val objektiv: String = "",
    val blende: Float = 0f, val belichtung: Float = 0f, val iso: Int = 0, val brennweite: Float = 0f,
    val farbe: Int = 0, val dauer: Long = 0, val bewegt: Boolean = false,
    val gelesen: Boolean = false,
    val ortEntfernt: Boolean = false,      // GPS-Block genullt (beim Hochladen von Android entfernt)
) {
    val schluessel get() = "$repo:$pfad"
    val name get() = pfad.substringAfterLast('/')
    val endung get() = name.substringAfterLast('.', "").lowercase()
    val ordnerPfad get() = pfad.substringBeforeLast('/').ifEmpty { "/" }
    val video get() = endung in FotoArten.VIDEO
    val gedreht get() = ausrichtung in 5..8
    val zeigeBreite get() = if (gedreht) hoehe else breite
    val zeigeHoehe get() = if (gedreht) breite else hoehe
    val seitenverhaeltnis: Float get() = if (zeigeBreite > 0 && zeigeHoehe > 0) zeigeBreite.toFloat() / zeigeHoehe else 1f
    val screenshot get() = name.startsWith("Screenshot", true) || name.startsWith("Bildschirmfoto", true) ||
        ordnerPfad.substringAfterLast('/').let { it.equals("Screenshots", true) || it.equals("Bildschirmfotos", true) }
    val selfie get() = objektiv.contains("front", true) || name.contains("selfie", true)
    val panorama get() = name.startsWith("PANO", true) || (zeigeHoehe > 0 && zeigeBreite.toFloat() / zeigeHoehe >= 2.3f)

    companion object {
        const val Z_AUFNAHME = 0; const val Z_NAME = 1; const val Z_DATEI = 2

        fun schreiben(sb: StringBuilder, f: Foto) {
            sb.append("{\"p\":"); jsonText(sb, f.pfad); sb.append(",\"i\":"); jsonText(sb, f.id)
            sb.append(",\"g\":").append(f.groesse).append(",\"m\":").append(f.geaendert).append(",\"z\":").append(f.zeit)
            if (f.zeitQuelle != Z_AUFNAHME) sb.append(",\"zq\":").append(f.zeitQuelle); f.zone?.let { sb.append(",\"tz\":").append(it) }
            if (f.breite > 0) sb.append(",\"b\":").append(f.breite).append(",\"h\":").append(f.hoehe)
            if (f.ausrichtung != 1) sb.append(",\"a\":").append(f.ausrichtung)
            f.lat?.let { sb.append(",\"la\":").append(it) }; f.lon?.let { sb.append(",\"lo\":").append(it) }; f.ort?.let { sb.append(",\"o\":"); jsonText(sb, it) }
            if (f.kamera.isNotEmpty()) { sb.append(",\"k\":"); jsonText(sb, f.kamera) }; if (f.objektiv.isNotEmpty()) { sb.append(",\"ob\":"); jsonText(sb, f.objektiv) }
            if (f.blende > 0) sb.append(",\"f\":").append(f.blende); if (f.belichtung > 0) sb.append(",\"t\":").append(f.belichtung)
            if (f.iso > 0) sb.append(",\"iso\":").append(f.iso); if (f.brennweite > 0) sb.append(",\"bw\":").append(f.brennweite)
            if (f.farbe != 0) sb.append(",\"c\":").append(f.farbe); if (f.dauer > 0) sb.append(",\"d\":").append(f.dauer)
            if (f.bewegt) sb.append(",\"mv\":true"); if (f.gelesen) sb.append(",\"ok\":true"); if (f.ortEntfernt) sb.append(",\"oe\":true")
            sb.append('}')
        }

        fun lesen(r: JsonReader, repo: String): Foto {
            var p = ""; var i = ""; var g = 0L; var m = 0L; var z = 0L; var zq = Z_AUFNAHME; var tz: Int? = null
            var b = 0; var h = 0; var a = 1; var la: Double? = null; var lo: Double? = null; var o: String? = null
            var k = ""; var ob = ""; var f = 0f; var t = 0f; var iso = 0; var bw = 0f; var c = 0; var d = 0L; var mv = false; var ok = false; var oe = false
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "p" -> p = r.nextString(); "i" -> i = r.nextString(); "g" -> g = r.nextLong(); "m" -> m = r.nextLong()
                    "z" -> z = r.nextLong(); "zq" -> zq = r.nextInt(); "tz" -> tz = r.nextInt()
                    "b" -> b = r.nextInt(); "h" -> h = r.nextInt(); "a" -> a = r.nextInt()
                    "la" -> la = r.nextDouble(); "lo" -> lo = r.nextDouble(); "o" -> o = r.nextString()
                    "k" -> k = r.nextString(); "ob" -> ob = r.nextString(); "f" -> f = r.nextDouble().toFloat(); "t" -> t = r.nextDouble().toFloat()
                    "iso" -> iso = r.nextInt(); "bw" -> bw = r.nextDouble().toFloat(); "c" -> c = r.nextLong().toInt(); "d" -> d = r.nextLong()
                    "mv" -> mv = r.nextBoolean(); "ok" -> ok = r.nextBoolean(); "oe" -> oe = r.nextBoolean()
                    else -> r.skipValue()
                }
            }
            r.endObject()
            return Foto(repo, p, i, g, m, z, zq, tz, b, h, a, la, lo, o, k, ob, f, t, iso, bw, c, d, mv, ok, oe)
        }
    }
}

// Text als JSON-Zeichenkette anhängen (mit Maskierung)
fun jsonText(sb: StringBuilder, s: String) {
    sb.append('"')
    for (ch in s) when {
        ch == '"' -> sb.append("\\\""); ch == '\\' -> sb.append("\\\\")
        ch == '\n' -> sb.append("\\n"); ch == '\r' -> sb.append("\\r"); ch == '\t' -> sb.append("\\t")
        ch < ' ' -> sb.append("\\u%04x".format(ch.code))
        else -> sb.append(ch)
    }
    sb.append('"')
}

object FotoArten {
    val BILD = setOf("jpg", "jpeg", "jpe", "jfif", "heic", "heif", "avif", "png", "webp", "gif", "dng")
    val VIDEO = setOf("mp4", "m4v", "mov", "3gp", "mkv", "webm", "avi", "mts", "m2ts")
    fun passt(name: String): Boolean {
        val e = name.substringAfterLast('.', "").lowercase()
        return e in BILD || e in VIDEO
    }
}

// Index eines Fotoordners
class FotoKatalog(
    val ordner: FotoOrdner,
    val fotos: List<Foto>,
    val ordnerKennungen: Map<String, String>,
    val wurzelKennung: String?,
    val stand: Long,
    val schreibbar: Boolean,
) {
    val nachPfad: Map<String, Foto> by lazy { fotos.associateBy { it.pfad } }

    fun mit(fotos: List<Foto> = this.fotos, stand: Long = this.stand) = FotoKatalog(ordner, fotos, ordnerKennungen, wurzelKennung, stand, schreibbar)

    // Von Hand geschrieben: JsonWriter brauchte für 50.000 Fotos über 10 s
    fun schreiben(aus: OutputStream) {
        val w = aus.bufferedWriter()
        val sb = StringBuilder(256)
        sb.append("{\"v\":1,\"stand\":").append(stand).append(",\"wurzel\":"); jsonText(sb, wurzelKennung ?: "")
        sb.append(",\"kennungen\":{")
        ordnerKennungen.entries.forEachIndexed { i, (k, v) -> if (i > 0) sb.append(','); jsonText(sb, k); sb.append(':'); jsonText(sb, v) }
        sb.append("},\"fotos\":[")
        w.write(sb.toString())
        fotos.forEachIndexed { i, f -> sb.setLength(0); if (i > 0) sb.append(','); Foto.schreiben(sb, f); w.write(sb.toString()) }
        w.write("]}")
        w.flush()
    }

    companion object {
        fun lesen(ein: InputStream, ordner: FotoOrdner, schreibbar: Boolean): FotoKatalog {
            var stand = 0L; var wurzel: String? = null
            val kennungen = HashMap<String, String>()
            val fotos = ArrayList<Foto>()
            JsonReader(ein.bufferedReader()).use { r ->
                r.beginObject()
                while (r.hasNext()) {
                    when (r.nextName()) {
                        "stand" -> stand = r.nextLong()
                        "wurzel" -> wurzel = r.nextString().ifEmpty { null }
                        "kennungen" -> { r.beginObject(); while (r.hasNext()) kennungen[r.nextName()] = r.nextString(); r.endObject() }
                        "fotos" -> { r.beginArray(); while (r.hasNext()) fotos += Foto.lesen(r, ordner.repo); r.endArray() }
                        else -> r.skipValue()
                    }
                }
                r.endObject()
            }
            return FotoKatalog(ordner, fotos, kennungen, wurzel, stand, schreibbar)
        }
    }
}

// ── Gemeinsame Angaben je Fotoordner: Alben und Korrekturen. Zusammenführen je Eintrag – der neuere gewinnt ──
data class FotoAlbum(val id: String, val name: String, val fotos: List<String>, val titel: String? = null,
                 val geaendert: Long = System.currentTimeMillis(), val geloescht: Boolean = false) {
    fun json(): JSONObject = JSONObject().put("id", id).put("n", name).put("f", JSONArray(fotos)).put("g", geaendert)
        .apply { titel?.let { put("t", it) }; if (geloescht) put("x", true) }
    companion object {
        fun aus(o: JSONObject) = FotoAlbum(o.optString("id"), o.optString("n"),
            o.optJSONArray("f")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            o.optString("t").ifEmpty { null }, o.optLong("g"), o.optBoolean("x"))
        fun neueId() = java.util.UUID.randomUUID().toString().take(12)
    }
}

data class Korrektur(val zeit: Long? = null, val ort: String? = null, val beschreibung: String? = null, val geaendert: Long = System.currentTimeMillis()) {
    val leer get() = zeit == null && ort == null && beschreibung.isNullOrBlank()
    fun json(): JSONObject = JSONObject().put("g", geaendert).apply { zeit?.let { put("z", it) }; ort?.let { put("o", it) }; beschreibung?.let { put("b", it) } }
    companion object {
        fun aus(o: JSONObject) = Korrektur(if (o.has("z")) o.optLong("z") else null, if (o.has("o")) o.optString("o") else null,
            if (o.has("b")) o.optString("b") else null, o.optLong("g"))
    }
}

// Bearbeitetes Foto: wo das Original liegt (versteckt in .sortaurus/fotos/originale/ oder – bei Kopien – an seinem Platz) und das Rezept
data class FotoBearbeitung(val original: String, val originalName: String, val rezept: JSONObject, val versteckt: Boolean,
                           val geaendert: Long = System.currentTimeMillis(), val geloescht: Boolean = false) {
    fun json(): JSONObject = JSONObject().put("o", original).put("n", originalName).put("r", rezept).put("v", versteckt).put("g", geaendert)
        .apply { if (geloescht) put("x", true) }
    companion object {
        fun aus(o: JSONObject) = FotoBearbeitung(o.optString("o"), o.optString("n"), o.optJSONObject("r") ?: JSONObject(), o.optBoolean("v"), o.optLong("g"), o.optBoolean("x"))
    }
}

// Gesicht von Hand zugeordnet (gilt auf allen Geräten, das Durchsuchen überschreibt es nie): person = Kennung oder "-" (ignorieren);
// nicht = Personen, zu denen dieses Gesicht nie gehört
data class GesichtFest(val person: String, val nicht: Set<String> = emptySet(), val geaendert: Long = System.currentTimeMillis()) {
    fun json(): JSONObject = JSONObject().put("p", person).put("g", geaendert).apply { if (nicht.isNotEmpty()) put("n", JSONArray(nicht.toList())) }
    companion object {
        fun aus(o: JSONObject) = GesichtFest(o.optString("p"), o.optJSONArray("n")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet(), o.optLong("g"))
        // Schlüssel eines Gesichts: Foto + Lage des Kastens (die Erkennung findet es bei derselben Datei an derselben Stelle)
        fun schluessel(foto: String, box: FloatArray) = "$foto|${(box[0] * 100).toInt()},${(box[1] * 100).toInt()},${(box[2] * 100).toInt()}"
    }
}

data class FotoDaten(val alben: Map<String, FotoAlbum> = emptyMap(), val korrekturen: Map<String, Korrektur> = emptyMap(), val stand: Long = 0,
                     val bearbeitungen: Map<String, FotoBearbeitung> = emptyMap(), val personen: Map<String, FotoPerson> = emptyMap(),
                     val gesichter: Map<String, GesichtFest> = emptyMap(),
                     val ausgeblendet: Map<String, Pair<Boolean, Long>> = emptyMap()) {      // Foto-Schlüssel → (aus Fotos ausgeblendet, geändert)
    fun json(): JSONObject = JSONObject().put("v", 1).put("stand", stand)
        .put("alben", JSONArray().apply { alben.values.forEach { put(it.json()) } })
        .put("korrekturen", JSONObject().apply { korrekturen.forEach { (k, v) -> put(k, v.json()) } })
        .put("bearbeitungen", JSONObject().apply { bearbeitungen.forEach { (k, v) -> put(k, v.json()) } })
        .put("personen", JSONObject().apply { personen.forEach { (k, v) -> put(k, v.json()) } })
        .put("gesichter", JSONObject().apply { gesichter.forEach { (k, v) -> put(k, v.json()) } })
        .put("ausgeblendet", JSONObject().apply { ausgeblendet.forEach { (k, v) -> put(k, JSONArray().put(v.first).put(v.second)) } })

    // Nach dem Verschieben: alte Foto-Schlüssel auf neue umschreiben (Alben, Titelbilder, Korrekturen, Bearbeitungen, Gesichter, Ausgeblendetes)
    fun umschreiben(neu: (String) -> String?): FotoDaten? {
        fun k(x: String) = neu(x) ?: x
        fun gk(x: String) = x.substringBefore('|').let { f -> neu(f)?.let { it + "|" + x.substringAfter('|') } } ?: x
        val betroffen = alben.values.any { a -> a.fotos.any { neu(it) != null } || a.titel?.let(neu) != null } || korrekturen.keys.any { neu(it) != null } ||
            bearbeitungen.keys.any { neu(it) != null } || gesichter.keys.any { neu(it.substringBefore('|')) != null } || ausgeblendet.keys.any { neu(it) != null }
        if (!betroffen) return null
        val jetzt = System.currentTimeMillis()
        return copy(alben = alben.mapValues { (_, a) -> if (a.fotos.any { neu(it) != null } || a.titel?.let(neu) != null) a.copy(fotos = a.fotos.map(::k), titel = a.titel?.let(::k), geaendert = jetzt) else a },
            korrekturen = korrekturen.mapKeys { k(it.key) }, bearbeitungen = bearbeitungen.mapKeys { k(it.key) },
            gesichter = gesichter.mapKeys { gk(it.key) }.mapValues { it.value.copy(geaendert = jetzt) }, ausgeblendet = ausgeblendet.mapKeys { k(it.key) })
    }

    companion object {
        fun aus(o: JSONObject): FotoDaten {
            val a = o.optJSONArray("alben") ?: JSONArray()
            val k = o.optJSONObject("korrekturen") ?: JSONObject()
            val b = o.optJSONObject("bearbeitungen") ?: JSONObject()
            val pe = o.optJSONObject("personen") ?: JSONObject()
            val ge = o.optJSONObject("gesichter") ?: JSONObject()
            val au = o.optJSONObject("ausgeblendet") ?: JSONObject()
            return FotoDaten((0 until a.length()).map { FotoAlbum.aus(a.getJSONObject(it)) }.associateBy { it.id },
                k.keys().asSequence().associateWith { Korrektur.aus(k.getJSONObject(it)) }, o.optLong("stand"),
                b.keys().asSequence().associateWith { FotoBearbeitung.aus(b.getJSONObject(it)) },
                pe.keys().asSequence().associateWith { FotoPerson.aus(it, pe.getJSONObject(it)) },
                ge.keys().asSequence().associateWith { GesichtFest.aus(ge.getJSONObject(it)) },
                au.keys().asSequence().associateWith { k -> au.getJSONArray(k).let { it.optBoolean(0) to it.optLong(1) } })
        }

        // Alben: der neuere Stand gewinnt; gelöschte bleiben 30 Tage als Vermerk. Korrekturen ebenso je Foto.
        fun zusammen(a: FotoDaten, b: FotoDaten): FotoDaten {
            val jetzt = System.currentTimeMillis()
            val alben = (a.alben.values + b.alben.values).groupBy { it.id }.mapValues { (_, l) -> l.maxBy { it.geaendert } }
                .filterValues { !it.geloescht || jetzt - it.geaendert < 30L * 86_400_000 }
            val korr = (a.korrekturen.keys + b.korrekturen.keys).associateWith { k ->
                listOfNotNull(a.korrekturen[k], b.korrekturen[k]).maxBy { it.geaendert }
            }
            val bea = (a.bearbeitungen.keys + b.bearbeitungen.keys).associateWith { k ->
                listOfNotNull(a.bearbeitungen[k], b.bearbeitungen[k]).maxBy { it.geaendert }
            }.filterValues { !it.geloescht || jetzt - it.geaendert < 30L * 86_400_000 }
            val per = (a.personen.keys + b.personen.keys).associateWith { k -> listOfNotNull(a.personen[k], b.personen[k]).maxBy { it.geaendert } }
            val ges = (a.gesichter.keys + b.gesichter.keys).associateWith { k -> listOfNotNull(a.gesichter[k], b.gesichter[k]).maxBy { it.geaendert } }
            val aus = (a.ausgeblendet.keys + b.ausgeblendet.keys).associateWith { k -> listOfNotNull(a.ausgeblendet[k], b.ausgeblendet[k]).maxBy { it.second } }
            return FotoDaten(alben, korr, maxOf(a.stand, b.stand), bea, per, ges, aus)
        }
    }
}

// Persönliche Favoriten (Schlüssel → (an, geändert)); aus bleibt als Vermerk, damit ein anderes Gerät es nicht wieder einschaltet
data class FotoNutzerDaten(val favoriten: Map<String, Pair<Boolean, Long>> = emptyMap(), val stand: Long = 0) {
    val an: Set<String> by lazy { favoriten.filterValues { it.first }.keys }
    fun json(): JSONObject = JSONObject().put("v", 1).put("stand", stand)
        .put("favoriten", JSONObject().apply { favoriten.forEach { (k, v) -> put(k, JSONArray().put(v.first).put(v.second)) } })
    companion object {
        fun aus(o: JSONObject): FotoNutzerDaten {
            val f = o.optJSONObject("favoriten") ?: JSONObject()
            return FotoNutzerDaten(f.keys().asSequence().associateWith { k -> f.getJSONArray(k).let { it.optBoolean(0) to it.optLong(1) } }, o.optLong("stand"))
        }
        fun zusammen(a: FotoNutzerDaten, b: FotoNutzerDaten) = FotoNutzerDaten(
            (a.favoriten.keys + b.favoriten.keys).associateWith { k -> listOfNotNull(a.favoriten[k], b.favoriten[k]).maxBy { it.second } },
            maxOf(a.stand, b.stand))
    }
}

// ── Was die Oberfläche zeigt: Foto mit angewandten Korrekturen ──
class FotoEintrag(val foto: Foto, val zeit: Long, val ort: String?, val beschreibung: String?, val korrigiert: Boolean) {
    val schluessel get() = foto.schluessel
    // Tag/Monat/Jahr als Zahl (für Gruppen) – zeit ist schon Wanduhrzeit, darum in UTC rechnen
    val tag: Int = FotoZeit.tag(zeit)                // jjjjmmtt
    val monat: Int get() = tag / 100                 // jjjjmm
    val jahr: Int get() = tag / 10000
    // Suchtext (normalisiert, einmal gebildet): Ort, Kamera, Objektiv, Name, Ordner, Beschreibung
    val suchText: String by lazy {
        listOfNotNull(ort, foto.kamera, foto.objektiv, foto.name, foto.ordnerPfad, beschreibung).joinToString("\u0001") { FotoSuche.normGemerkt(it) }
    }
}

object FotoZeit {
    val UTC: TimeZone = TimeZone.getTimeZone("UTC")
    private val MONATE = listOf("Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober", "November", "Dezember")
    private val KURZ = listOf("Jan.", "Feb.", "März", "Apr.", "Mai", "Juni", "Juli", "Aug.", "Sept.", "Okt.", "Nov.", "Dez.")
    private val TAGE = listOf("Sonntag", "Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag")
    private val TAGE_KURZ = listOf("So.", "Mo.", "Di.", "Mi.", "Do.", "Fr.", "Sa.")
    private val kal = ThreadLocal.withInitial { Calendar.getInstance(UTC) }

    private fun k(ms: Long): Calendar = kal.get()!!.apply { timeInMillis = ms }
    // jjjjmmtt ohne Calendar (schnell genug für zehntausende Fotos): Tage seit 1970 → Datum (Verfahren nach H. Hinnant)
    fun tag(ms: Long): Int {
        val z = Math.floorDiv(ms, 86_400_000L) + 719_468
        val era = Math.floorDiv(z, 146_097L)
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = doy - (153 * mp + 2) / 5 + 1
        val m = if (mp < 10) mp + 3 else mp - 9
        val y = yoe + era * 400 + if (m <= 2) 1 else 0
        return (y * 10000 + m * 100 + d).toInt()
    }
    fun monat(ms: Long): Int = tag(ms) / 100
    fun monatName(m: Int) = MONATE[(m - 1).coerceIn(0, 11)]

    // Jetzt als Wanduhrzeit (für „Heute“, „Gestern“, „Heute vor X Jahren“)
    fun jetzt(): Long = System.currentTimeMillis().let { it + TimeZone.getDefault().getOffset(it) }
    // Zeitpunkt (z. B. Änderungsdatum, Video-Metadaten in UTC) → Wanduhrzeit dieses Handys
    fun wand(utcMs: Long): Long = utcMs + TimeZone.getDefault().getOffset(utcMs)

    // „Heute“, „Gestern“, „Mi., 12. Nov.“, „Sa., 14. Juli 2023“
    fun tagKopf(ms: Long): String {
        val t = tag(ms); val heute = tag(jetzt()); val gestern = tag(jetzt() - 86_400_000)
        if (t == heute) return "Heute"
        if (t == gestern) return "Gestern"
        val c = k(ms)
        val jahr = c.get(Calendar.YEAR)
        val s = "${TAGE_KURZ[c.get(Calendar.DAY_OF_WEEK) - 1]}, ${c.get(Calendar.DAY_OF_MONTH)}. ${KURZ[c.get(Calendar.MONTH)]}"
        return if (jahr == k(jetzt()).get(Calendar.YEAR)) s else "$s $jahr"
    }
    fun monatKopf(ms: Long): String = k(ms).let { "${MONATE[it.get(Calendar.MONTH)]} ${it.get(Calendar.YEAR)}" }
    fun jahrKopf(ms: Long): String = k(ms).get(Calendar.YEAR).toString()
    // „Samstag, 14. Juli 2023 · 15:32“
    fun lang(ms: Long, mitUhr: Boolean = true): String {
        val c = k(ms)
        val d = "${TAGE[c.get(Calendar.DAY_OF_WEEK) - 1]}, ${c.get(Calendar.DAY_OF_MONTH)}. ${MONATE[c.get(Calendar.MONTH)]} ${c.get(Calendar.YEAR)}"
        return if (mitUhr) "$d · %02d:%02d".format(c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE)) else d
    }
    fun kurz(ms: Long): String = k(ms).let { "${it.get(Calendar.DAY_OF_MONTH)}. ${KURZ[it.get(Calendar.MONTH)]} ${it.get(Calendar.YEAR)}" }
    fun zeitraum(von: Long, bis: Long): String {
        val a = k(von); val ja = a.get(Calendar.YEAR); val ma = a.get(Calendar.MONTH); val ta = a.get(Calendar.DAY_OF_MONTH)
        val b = k(bis); val jb = b.get(Calendar.YEAR); val mb = b.get(Calendar.MONTH); val tb = b.get(Calendar.DAY_OF_MONTH)
        return when {
            ja == jb && ma == mb && ta == tb -> "$ta. ${MONATE[ma]} $ja"
            ja == jb && ma == mb -> "$ta.–$tb. ${MONATE[ma]} $ja"
            ja == jb -> "$ta. ${KURZ[ma]} – $tb. ${KURZ[mb]} $ja"
            else -> "${KURZ[ma]} $ja – ${KURZ[mb]} $jb"
        }
    }
    fun jahrVon(ms: Long) = tag(ms) / 10000
    fun monatTag(ms: Long) = tag(ms) % 10000
}

// ── Zentrale: Ordner, Kataloge, gemeinsame und persönliche Angaben ──
object Fotos {
    val ordner = mutableStateListOf<FotoOrdner>()
    val kataloge = mutableStateMapOf<String, FotoKatalog>()
    val daten = mutableStateMapOf<String, FotoDaten>()          // Ordnerschlüssel → Alben/Korrekturen
    val nutzer = mutableStateOf(FotoNutzerDaten())
    val einlesen = mutableStateOf<String?>(null)
    val fortschritt = mutableStateOf<Float?>(null)
    val version = mutableIntStateOf(0)
    val stufe = mutableIntStateOf(0)                             // Rasterdichte: 0 Tage, 1 Monate, 2 Jahre
    val indexLaedt = mutableStateOf(false)                       // Indexdateien werden noch vom Handy gelesen
    private var geladen = false
    lateinit var verzeichnis: File; private set
    private lateinit var prefs: android.content.SharedPreferences
    private var alleCache: Pair<List<Any>, List<FotoEintrag>>? = null

    val bereit get() = geladen

    fun laden(c: Context) {
        if (geladen) return
        geladen = true
        verzeichnis = File(c.applicationContext.filesDir, "fotos").apply { mkdirs() }
        prefs = c.applicationContext.getSharedPreferences("fotos", Context.MODE_PRIVATE)
        ordner.clear()
        runCatching { JSONArray(prefs.getString("ordner", "[]")).let { a -> for (i in 0 until a.length()) FotoOrdner.aus(a.getJSONObject(i))?.let { ordner += it } } }
        stufe.intValue = prefs.getInt("stufe", 0)
        Videos.laden(c)                                          // Einstellungen zu Ortsnamen liegen dort
        ordner.forEach { o -> runCatching { FotoDaten.aus(JSONObject(datenDatei(o).readText())) }.getOrNull()?.let { daten[o.schluessel] = it } }
        runCatching { FotoNutzerDaten.aus(JSONObject(nutzerDatei().readText())) }.getOrNull()?.let { nutzer.value = it }
        // Der Index kann groß sein (zehntausende Fotos) – im Hintergrund lesen
        indexLaedt.value = true
        val liste = ordner.toList()
        musikScope.launch {
            val gelesen = liste.mapNotNull { o -> lokalLesen(o)?.let { o.schluessel to it } }
            withContext(Dispatchers.Main) {
                gelesen.forEach { (k, v) -> if (kataloge[k] == null) kataloge[k] = v }
                indexLaedt.value = false
            }
        }
    }

    suspend fun warten() { while (indexLaedt.value) delay(30) }

    // Für Tests: alles vergessen und neu laden
    fun zuruecksetzen() { geladen = false; kataloge.clear(); daten.clear(); ordner.clear(); nutzer.value = FotoNutzerDaten(); alleCache = null }

    // ── Einstellungen ──
    fun einstellung(name: String, standard: Boolean) = prefs.getBoolean(name, standard)
    fun einstellungSetzen(name: String, wert: Boolean) = prefs.edit().putBoolean(name, wert).apply()
    fun cacheMb() = prefs.getLong("cacheMb", 1024)
    fun cacheMbSetzen(mb: Long) = prefs.edit().putLong("cacheMb", mb).apply()
    fun stufeSetzen(s: Int) { stufe.intValue = s.coerceIn(0, 2); prefs.edit().putInt("stufe", stufe.intValue).apply() }

    fun ordnerHinzufuegen(o: FotoOrdner) {
        ordner.removeAll { it.schluessel == o.schluessel }
        ordner += o; ordnerMerken()
        lokalLesen(o)?.let { kataloge[o.schluessel] = it }
    }

    fun ordnerEntfernen(o: FotoOrdner) {
        ordner.removeAll { it.schluessel == o.schluessel }; kataloge.remove(o.schluessel); daten.remove(o.schluessel); ordnerMerken()
        runCatching { katalogDatei(o).delete(); datenDatei(o).delete() }
    }

    private fun ordnerMerken() = prefs.edit().putString("ordner", JSONArray().apply { ordner.forEach { put(it.json()) } }.toString()).apply()

    // ── Dateien auf dem Handy ──
    private fun katalogDatei(o: FotoOrdner) = File(verzeichnis, "index-${kurzHash(o.schluessel)}.json")
    private fun datenDatei(o: FotoOrdner) = File(verzeichnis, "daten-${kurzHash(o.schluessel)}.json")
    private fun nutzerDatei() = File(verzeichnis, "nutzer-${kurzHash(Konto.benutzer)}.json")
    val bilderOrdner: File get() = File(verzeichnis, "bilder").apply { mkdirs() }       // Bilder, die auf dem Handy schon da sind (bearbeitet, hochgeladen, Tests)

    private fun lokalLesen(o: FotoOrdner): FotoKatalog? = runCatching {
        val f = katalogDatei(o)
        if (!f.isFile) null else f.inputStream().use { FotoKatalog.lesen(it, o, prefs.getBoolean("schreibbar:${o.schluessel}", true)) }
    }.onFailure { android.util.Log.w("CloudFotos", "Index lesen", it) }.getOrNull()

    fun katalogSetzen(k: FotoKatalog, speichern: Boolean = true) {
        if (ordner.none { it.schluessel == k.ordner.schluessel }) return
        kataloge[k.ordner.schluessel] = k
        if (speichern) {
            prefs.edit().putBoolean("schreibbar:${k.ordner.schluessel}", k.schreibbar).apply()
            val f = katalogDatei(k.ordner)
            val tmp = File(f.path + ".neu")
            tmp.outputStream().use { k.schreiben(it) }
            tmp.renameTo(f)
        }
    }

    fun datenSetzen(o: FotoOrdner, d: FotoDaten) {
        daten[o.schluessel] = d
        runCatching { val f = datenDatei(o); val tmp = File(f.path + ".neu"); tmp.writeText(d.json().toString()); tmp.renameTo(f) }
    }

    fun nutzerSetzen(d: FotoNutzerDaten) {
        nutzer.value = d
        runCatching { val f = nutzerDatei(); val tmp = File(f.path + ".neu"); tmp.writeText(d.json().toString()); tmp.renameTo(f) }
    }

    // ── Sichten ──
    // Alle Fotos und Videos, neueste zuerst, mit Korrekturen (wird nur neu gebaut, wenn sich Kataloge oder Angaben ändern)
    val alle: List<FotoEintrag> get() {
        // Handy-Ordner zuletzt: was dort liegt und schon per Kamera-Upload in der Cloud ist, zeigt die App nur einmal (die Cloud-Fassung)
        val ks = ordner.sortedBy { istHandy(it.repo) }.mapNotNull { kataloge[it.schluessel] }
        val ds = ordner.mapNotNull { daten[it.schluessel] }
        // nur Kataloge und Korrekturen ändern die Zeitachse – Alben, Bearbeitungen, Favoriten nicht
        val merkmal: List<Any> = ks + ds.map { it.korrekturen } + ds.map { it.ausgeblendet }
        alleCache?.let { (m, l) -> if (m.size == merkmal.size && m.indices.all { m[it] === merkmal[it] }) return l }
        val korr = HashMap<String, Korrektur>()
        ds.forEach { korr.putAll(it.korrekturen) }
        // „Aus Fotos ausblenden“: bleibt im Ordner liegen, fehlt aber in Zeitachse, Alben, Erinnerungen und Impressions
        val aus = HashSet<String>().apply { ds.forEach { d -> d.ausgeblendet.forEach { (k, v) -> if (v.first) add(k) } } }
        val nach = HashMap<String, FotoEintrag>()
        val nachInhalt = HashMap<String, FotoEintrag>()
        val nachName = HashMap<String, FotoEintrag>()              // Name + Größe + Tag (Kamera-Upload behält Name und Inhalt)
        fun namensKey(f: Foto) = "${f.name.lowercase()}|${f.groesse}|${FotoZeit.tag(f.zeit)}"
        val liste = ArrayList<FotoEintrag>()
        for (k in ks) for (f in k.fotos) {
            if (f.schluessel in nach) continue                    // verschachtelte Fotoordner: jedes Foto nur einmal
            if (f.schluessel in aus) continue
            // gleicher Inhalt an zwei Stellen (z. B. Google Takeout legt Fotos in Album-Ordnern doppelt ab): nur einmal zeigen
            val doppelt = f.id.takeIf { it.isNotEmpty() }?.let { nachInhalt[it] }
            if (doppelt != null) { nach[f.schluessel] = doppelt; continue }
            if (istHandy(f.repo)) nachName[namensKey(f)]?.let { nach[f.schluessel] = it; continue }
            val kk = korr[f.schluessel]?.takeIf { !it.leer }
            val e = FotoEintrag(f, kk?.zeit ?: f.zeit, kk?.ort ?: f.ort, kk?.beschreibung?.ifBlank { null }, kk != null)
            liste += e; nach[f.schluessel] = e
            if (f.id.isNotEmpty()) nachInhalt[f.id] = e
            if (!istHandy(f.repo)) nachName[namensKey(f)] = e
        }
        liste.sortWith { a, b -> if (a.zeit != b.zeit) b.zeit.compareTo(a.zeit) else b.foto.name.compareTo(a.foto.name) }
        nachSchluessel = nach
        return liste.also { alleCache = merkmal to it }
    }
    private var nachSchluessel: Map<String, FotoEintrag> = emptyMap()
    // Ausgeblendete Fotos (für die Einstellungen: wieder einblenden)
    fun ausgeblendete(): List<Foto> {
        val aus = HashSet<String>().apply { daten.values.forEach { d -> d.ausgeblendet.forEach { (k, v) -> if (v.first) add(k) } } }
        return ordner.mapNotNull { kataloge[it.schluessel] }.flatMap { it.fotos }.filter { it.schluessel in aus }.distinctBy { it.schluessel }
    }
    fun ausblenden(fotos: List<Foto>, an: Boolean) {
        fotos.groupBy { ordnerVon(it.repo, it.pfad) }.forEach { (o, l) ->
            if (o != null) FotoEinlesen.datenAendern(o) { d -> d.copy(ausgeblendet = d.ausgeblendet + l.associate { it.schluessel to (an to System.currentTimeMillis()) }) }
        }
    }
    private fun istHandy(repo: String) = Speicherorte.kontoVon(repo)?.let { k -> Konten.nach(k)?.anbieter == Anbieter.HANDY } == true

    // Foto über seinen Schlüssel – auch über die Stelle eines Doppels
    fun eintrag(schluessel: String): FotoEintrag? { alle; return nachSchluessel[schluessel] }

    // Alben aus allen Fotoordnern (nicht gelöschte), mit Ordner, in dem sie liegen
    fun alben(): List<Pair<FotoOrdner, FotoAlbum>> = ordner.flatMap { o -> daten[o.schluessel]?.alben?.values.orEmpty().filter { !it.geloescht }.map { o to it } }
        .sortedByDescending { it.second.geaendert }

    fun album(id: String): Pair<FotoOrdner, FotoAlbum>? = alben().firstOrNull { it.second.id == id }

    // Der Fotoordner, zu dem ein Foto gehört (der genaueste)
    fun ordnerVon(repo: String, pfad: String): FotoOrdner? = ordner.filter { it.enthaelt(repo, pfad) }.maxByOrNull { it.pfad.length }

    fun istFavorit(schluessel: String) = schluessel in nutzer.value.an

    fun bearbeitung(f: Foto): Pair<FotoOrdner, FotoBearbeitung>? = ordnerVon(f.repo, f.pfad)?.let { o ->
        daten[o.schluessel]?.bearbeitungen?.get(f.schluessel)?.takeIf { !it.geloescht }?.let { o to it }
    }
    fun speichernArt(): String = prefs.getString("speichern", "fragen") ?: "fragen"
    fun speichernArtSetzen(a: String) = prefs.edit().putString("speichern", a).apply()

    // ── Listen für Raster und Vollbild (über eine Kennung, damit Seiten klein bleiben) ──
    // zeit · fav · album:<id> · ort:<name> · ordner:<repo>:<pfad> · typ:video|screenshot|selfie|panorama|bewegt · tag:<yyyymmdd> · suche:<text> · neu
    fun liste(quelle: String): List<FotoEintrag> {
        val a = alle
        return when {
            quelle == "zeit" -> a
            quelle == "fav" -> nutzer.value.an.let { fav -> a.filter { it.schluessel in fav } }
            quelle == "neu" -> a.sortedByDescending { it.foto.geaendert }.take(500)
            quelle.startsWith("album:") -> album(quelle.removePrefix("album:"))?.second?.let { al ->
                al.fotos.mapNotNull { eintrag(it) }.distinct().sortedByDescending { it.zeit }
            } ?: emptyList()
            quelle.startsWith("ort:") -> quelle.removePrefix("ort:").let { o -> a.filter { it.ort == o } }
            quelle.startsWith("ordner:") -> quelle.removePrefix("ordner:").let { k ->
                val repo = k.substringBefore(':'); val pfad = k.substringAfter(':')
                a.filter { it.foto.repo == repo && it.foto.ordnerPfad == pfad }
            }
            quelle.startsWith("typ:") -> when (quelle.removePrefix("typ:")) {
                "video" -> a.filter { it.foto.video }
                "screenshot" -> a.filter { it.foto.screenshot }
                "selfie" -> a.filter { it.foto.selfie }
                "panorama" -> a.filter { it.foto.panorama }
                "bewegt" -> a.filter { it.foto.bewegt }
                // bearbeitet: ersetzte Fotos und Kopien (Rezept in den Daten des Fotoordners)
                "bearbeitet" -> { val k = daten.values.flatMap { d -> d.bearbeitungen.filterValues { !it.geloescht }.keys }.toHashSet(); a.filter { it.schluessel in k } }
                else -> emptyList()
            }
            quelle == "gps" -> a.filter { it.foto.lat != null }
            quelle.startsWith("person:") -> Personen.fotosVon(quelle.removePrefix("person:"))
            quelle.startsWith("gebiet:") -> quelle.removePrefix("gebiet:").split(',').mapNotNull { it.toDoubleOrNull() }.takeIf { it.size == 4 }?.let { (s, w, n, o) ->
                a.filter { e -> val la = e.foto.lat; val lo = e.foto.lon; la != null && lo != null && la in s..n && (if (w <= o) lo in w..o else lo >= w || lo <= o) }
            } ?: emptyList()
            quelle.startsWith("tag:") -> quelle.removePrefix("tag:").toIntOrNull()?.let { t -> a.filter { it.tag == t } } ?: emptyList()
            quelle.startsWith("rueckblick:") -> quelle.removePrefix("rueckblick:").toIntOrNull()?.let { j -> rueckblick().firstOrNull { it.first == j }?.second } ?: emptyList()
            quelle.startsWith("suche:") -> FotoSuche.suchen(quelle.removePrefix("suche:"))
            else -> emptyList()
        }
    }

    // „Heute vor X Jahren“: Fotos vom heutigen Kalendertag aus früheren Jahren (Jahr → Fotos), jüngstes Jahr zuerst
    fun rueckblick(): List<Pair<Int, List<FotoEintrag>>> {
        val jetzt = FotoZeit.jetzt()
        val heute = FotoZeit.monatTag(jetzt); val jahr = FotoZeit.jahrVon(jetzt)
        return alle.filter { it.tag % 10000 == heute && it.jahr < jahr }
            .groupBy { it.jahr }.toSortedMap(compareByDescending { it }).map { (j, l) -> j to l }
    }

    // Titelbild einer Gruppe: Favorit, sonst ein Foto (kein Video, kein Screenshot) aus der Mitte
    fun titelbild(l: List<FotoEintrag>): FotoEintrag? {
        val fav = nutzer.value.an
        return l.firstOrNull { it.schluessel in fav && !it.foto.video } ?: l.filter { !it.foto.video && !it.foto.screenshot }.let { it.getOrNull(it.size / 2) } ?: l.firstOrNull()
    }
}

// ── Suche ohne KI: Orte, Monate/Jahre, Kamera, Ordner, Alben, Beschreibung, Dateiname, Arten ──
object FotoSuche {
    private val MONATE = listOf("januar", "februar", "märz", "april", "mai", "juni", "juli", "august", "september", "oktober", "november", "dezember")
    private val ARTEN = mapOf("video" to "video", "videos" to "video", "screenshot" to "screenshot", "screenshots" to "screenshot",
        "selfie" to "selfie", "selfies" to "selfie", "panorama" to "panorama", "panoramen" to "panorama", "favorit" to "fav", "favoriten" to "fav",
        "bewegt" to "bewegt")

    private val gemerkt = java.util.concurrent.ConcurrentHashMap<String, String>()
    fun normGemerkt(s: String): String = if (s.length > 60) norm(s) else gemerkt.getOrPut(s) { norm(s) }

    fun suchen(text: String): List<FotoEintrag> {
        val woerter = norm(text).split(' ', ',').map { it.trim() }.filter { it.isNotEmpty() }
        if (woerter.isEmpty()) return emptyList()
        val fav = Fotos.nutzer.value.an
        val albenVon = HashMap<String, String>()
        Fotos.alben().forEach { (_, a) -> val n = norm(a.name); a.fotos.forEach { albenVon[it] = (albenVon[it]?.let { x -> "$x\u0001" } ?: "") + n } }
        Personen.gruppen().filter { it.person.name.isNotEmpty() }.forEach { g -> val n = norm(g.person.name); g.fotos.forEach { albenVon[it.schluessel] = (albenVon[it.schluessel]?.let { x -> "$x\u0001" } ?: "") + n } }
        // pro Wort einmal: Jahr, Monat, Art
        val jahre = woerter.map { w -> w.toIntOrNull()?.takeIf { it in 1900..2100 } }
        val monate = woerter.map { w -> MONATE.indexOfFirst { it.startsWith(w) && w.length >= 3 } }
        return Fotos.alle.filter { e ->
            val f = e.foto
            val alben = albenVon[e.schluessel]
            fun enthaelt(w: String) = e.suchText.contains(w) || (alben != null && alben.contains(w))
            woerter.indices.all { i ->
                val w = woerter[i]
                val jahr = jahre[i]
                val monat = monate[i]
                when {
                    jahr != null -> e.jahr == jahr
                    monat >= 0 && !enthaelt(w) -> e.monat % 100 == monat + 1
                    ARTEN[w] != null -> when (ARTEN[w]) {
                        "video" -> f.video; "screenshot" -> f.screenshot; "selfie" -> f.selfie; "panorama" -> f.panorama
                        "fav" -> e.schluessel in fav; "bewegt" -> f.bewegt; else -> false
                    }
                    else -> enthaelt(w)
                }
            }
        }
    }

    // Vorschläge für die Suchseite: Orte und Kameras mit Anzahl, Jahre
    fun orte(): List<Pair<String, List<FotoEintrag>>> = Fotos.alle.filter { it.ort != null }.groupBy { it.ort!! }
        .map { it.key to it.value }.sortedByDescending { it.second.size }

    fun jahre(): List<Pair<Int, List<FotoEintrag>>> = Fotos.alle.groupBy { it.jahr }.toSortedMap(compareByDescending { it }).map { it.key to it.value }

    fun ordner(): List<Pair<String, List<FotoEintrag>>> = Fotos.alle.groupBy { it.foto.repo + ":" + it.foto.ordnerPfad }
        .map { it.key to it.value }.sortedByDescending { it.second.first().zeit }

    fun kameras(): List<Pair<String, Int>> = Fotos.alle.filter { it.foto.kamera.isNotBlank() }.groupingBy { it.foto.kamera }.eachCount()
        .entries.sortedByDescending { it.value }.map { it.key to it.value }
}

// Kamera-Name lesbar: „Google Pixel 7“, „Apple iPhone 13“ (Hersteller nicht doppelt)
fun kameraName(hersteller: String, modell: String): String {
    val h = hersteller.trim().replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.GERMANY) else it.toString() }
    val m = modell.trim()
    return when {
        m.isEmpty() -> h
        h.isEmpty() || m.startsWith(h, true) -> m
        h.equals("samsung", true) && m.startsWith("SM-") -> "Samsung $m"
        else -> "$h $m"
    }
}
