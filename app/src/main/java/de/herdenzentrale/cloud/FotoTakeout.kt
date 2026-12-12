package de.herdenzentrale.cloud

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject

// ── Google Takeout übernehmen: Angaben aus den JSON-Begleitdateien eines Google-Fotos-Exports ──
// Je Foto liegt „IMG_1234.jpg.json“ (neuer: „….supplemental-metadata.json“, bei langen Namen abgeschnitten) daneben:
// title, description, photoTakenTime.timestamp (UTC), geoData (0/0 = keiner), favorited.
// Ordner, die nicht „Photos from 2019“/„Fotos von 2019“ heißen, sind Alben (metadata.json mit dem Titel).
// Übernommen wird, ohne die Dateien zu ändern: Datum nur, wenn das Foto selbst keins hat; Ort nur ohne GPS; Beschreibung; Favorit; Alben.
object FotoTakeout {
    data class Angaben(val titel: String, val beschreibung: String, val zeit: Long, val lat: Double?, val lon: Double?, val favorit: Boolean)
    data class Ergebnis(var daten: Int = 0, var orte: Int = 0, var beschreibungen: Int = 0, var favoriten: Int = 0, var alben: Int = 0, var json: Int = 0) {
        override fun toString() = "$json Begleitdateien gelesen: $daten Datumsangaben, $orte Orte, $beschreibungen Beschreibungen, $favoriten Favoriten, $alben Alben"
    }

    private val JAHRESORDNER = Regex("^(Photos from|Fotos von|Fotos aus|Photos de|Foto dal) (19|20)\\d\\d$", RegexOption.IGNORE_CASE)

    fun angaben(json: String): Angaben? = runCatching {
        val o = JSONObject(json)
        if (!o.has("title")) return null
        val zeit = o.optJSONObject("photoTakenTime")?.optString("timestamp")?.toLongOrNull()?.times(1000) ?: 0L
        val geo = o.optJSONObject("geoData")?.takeIf { it.optDouble("latitude", 0.0) != 0.0 || it.optDouble("longitude", 0.0) != 0.0 }
            ?: o.optJSONObject("geoDataExif")?.takeIf { it.optDouble("latitude", 0.0) != 0.0 || it.optDouble("longitude", 0.0) != 0.0 }
        Angaben(o.optString("title"), o.optString("description").trim(), zeit, geo?.optDouble("latitude"), geo?.optDouble("longitude"), o.optBoolean("favorited"))
    }.getOrNull()

    // Zu welcher Datei gehört die Begleitdatei? „IMG_1234.jpg.json“, „IMG_1234.jpg.supplemental-metadata.json“, „IMG_1234.jpg(1).json“ → „IMG_1234(1).jpg“,
    // abgeschnittene Namen über den Titel aus der Datei.
    fun zuordnen(jsonName: String, titel: String, dateien: Collection<String>): String? {
        val ohne = jsonName.removeSuffix(".json")
        val dup = Regex("\\((\\d+)\\)$").find(ohne)?.groupValues?.get(1)
        val basis = ohne.replace(Regex("\\(\\d+\\)$"), "").replace(Regex("\\.(supplemental-metadata|supplemental-metad\\w*|supplemental\\w*|suppl\\w*|sup\\w*)$"), "")
        fun mitDup(n: String) = if (dup == null) n else n.substringBeforeLast('.') + "($dup)." + n.substringAfterLast('.', "")
        val kandidaten = listOf(mitDup(basis), mitDup(titel), basis, titel)
        kandidaten.firstOrNull { it in dateien }?.let { return it }
        // abgeschnittene Namen: Datei, die mit dem gekürzten Namen beginnt
        if (basis.length >= 20) dateien.firstOrNull { it.startsWith(basis.substringBeforeLast('.')) }?.let { return it }
        return null
    }

    suspend fun uebernehmen(c: Context, repo: String, wurzel: String, stand: suspend (String) -> Unit): Ergebnis {
        val erg = Ergebnis()
        // 1. Ordner durchgehen
        val ordnerListe = ArrayList<Pair<String, List<Eintrag>>>()
        val offen = ArrayDeque(listOf(wurzel))
        while (offen.isNotEmpty()) {
            val p = offen.removeFirst()
            val e = runCatching { Api.ordner(repo, p) }.getOrNull() ?: continue
            ordnerListe += p to e
            e.filter { it.ordner && !it.name.startsWith(".") }.forEach { offen += p.trimEnd('/') + "/" + it.name }
            stand("Durchsuche Takeout … (${ordnerListe.size} Ordner)")
        }
        // 2. Begleitdateien lesen und zuordnen
        val aufgaben = ArrayList<Triple<String, String, Set<String>>>()            // Ordner, JSON-Name, Dateien im Ordner
        for ((p, e) in ordnerListe) {
            val dateien = e.filter { !it.ordner && FotoArten.passt(it.name) }.map { it.name }.toSet()
            e.filter { !it.ordner && it.name.endsWith(".json") && it.name != "metadata.json" && it.groesse < 200_000 }.forEach { aufgaben += Triple(p, it.name, dateien) }
        }
        val gefunden = java.util.concurrent.ConcurrentHashMap<String, Angaben>()     // „repo:pfad“ → Angaben
        val sperre = Semaphore(6)
        var gelesen = 0
        coroutineScope {
            aufgaben.map { (p, name, dateien) ->
                async(Dispatchers.IO) {
                    sperre.withPermit {
                        val a = runCatching { angaben(String(Api.bytesLaden(repo, p.trimEnd('/') + "/" + name))) }.getOrNull()
                        if (a != null) zuordnen(name, a.titel, dateien)?.let { gefunden["$repo:${p.trimEnd('/')}/$it"] = a }
                        synchronized(erg) { gelesen++; erg.json = gelesen }
                        if (gelesen % 25 == 0) stand("Lese Angaben … $gelesen von ${aufgaben.size}")
                    }
                }
            }.awaitAll()
        }
        // 3. Anwenden (Index muss die Dateien kennen – Takeout-Ordner liegt in einem Fotoordner)
        stand("Übernehme …")
        val orte = HashMap<String, String?>()
        val korrNach = HashMap<FotoOrdner, MutableMap<String, Korrektur>>()
        val favoriten = ArrayList<String>()
        for ((schluessel, a) in gefunden) {
            val e = Fotos.eintrag(schluessel) ?: continue
            val f = e.foto
            val o = Fotos.ordnerVon(f.repo, f.pfad) ?: continue
            var k = Fotos.daten[o.schluessel]?.korrekturen?.get(f.schluessel) ?: Korrektur()
            var neu = false
            if (a.zeit > 0 && f.zeitQuelle != Foto.Z_AUFNAHME && k.zeit == null) { k = k.copy(zeit = FotoZeit.wand(a.zeit)); erg.daten++; neu = true }
            if (a.lat != null && a.lon != null && f.lat == null && k.ort == null) {
                val key = "%.2f,%.2f".format(java.util.Locale.US, a.lat, a.lon)
                val ort = if (orte.containsKey(key)) orte[key] else Orte.suchen(c, a.lat, a.lon).also { orte[key] = it }
                if (ort != null) { k = k.copy(ort = ort); erg.orte++; neu = true }
            }
            if (a.beschreibung.isNotEmpty() && k.beschreibung.isNullOrBlank()) { k = k.copy(beschreibung = a.beschreibung); erg.beschreibungen++; neu = true }
            if (neu) korrNach.getOrPut(o) { HashMap() }[f.schluessel] = k.copy(geaendert = System.currentTimeMillis())
            if (a.favorit && !Fotos.istFavorit(f.schluessel)) { favoriten += f.schluessel; erg.favoriten++ }
        }
        Orte.freigeben()
        // Alben: Ordner, die keine Jahresordner sind und Fotos enthalten
        val alben = HashMap<FotoOrdner, MutableList<FotoAlbum>>()
        for ((p, e) in ordnerListe) {
            if (p.trimEnd('/') == wurzel.trimEnd('/')) continue
            val name = p.trimEnd('/').substringAfterLast('/')
            if (JAHRESORDNER.matches(name) || name.equals("Google Fotos", true) || name.equals("Google Photos", true) || name.equals("Takeout", true)) continue
            val fotos = e.filter { !it.ordner && FotoArten.passt(it.name) }.map { "$repo:${p.trimEnd('/')}/${it.name}" }.filter { Fotos.eintrag(it) != null }
            if (fotos.isEmpty()) continue
            val titel = if (e.any { it.name == "metadata.json" }) runCatching { JSONObject(String(Api.bytesLaden(repo, p.trimEnd('/') + "/metadata.json"))).optString("title") }.getOrNull()?.ifBlank { null } ?: name else name
            val o = Fotos.ordnerVon(repo, p.trimEnd('/') + "/x") ?: continue
            if (Fotos.daten[o.schluessel]?.alben?.values?.any { it.name == titel && !it.geloescht } == true) continue
            alben.getOrPut(o) { ArrayList() } += FotoAlbum(FotoAlbum.neueId(), titel, fotos)
            erg.alben++
        }
        withContext(Dispatchers.Main) {
            (korrNach.keys + alben.keys).distinct().forEach { o ->
                FotoEinlesen.datenAendern(o) { d ->
                    d.copy(korrekturen = d.korrekturen + korrNach[o].orEmpty(), alben = d.alben + alben[o].orEmpty().associateBy { it.id })
                }
            }
            if (favoriten.isNotEmpty()) FotoEinlesen.favoritSetzen(favoriten, true)
        }
        return erg
    }
}
