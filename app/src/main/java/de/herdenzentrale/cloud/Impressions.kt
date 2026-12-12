package de.herdenzentrale.cloud

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.mutableStateListOf
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

// ── Impressions: kleine Diashows aus Fotos und Videos, mit Musik unterlegt ──
// Sortaurus stellt sie selbst zusammen (im Hintergrund: Reisen und Ausflüge, „Heute vor … Jahren“) – oder von Hand aus
// gewählten Fotos, einem Album oder einem Zeitraum. Gespeichert wird nur die Auswahl (welche Fotos, welche Musik, Titel);
// abgespielt wird in der App (ImpressionSeiten.kt). Als MP4 entsteht eine Impression nur auf Wunsch (ImpressionExport).
//
// Musik: sieben gemeinfreie Aufnahmen (CC0 / Public Domain, Wikimedia Commons, meist Musopen) in assets/impressions –
// oder ein Stück aus dem eigenen Musikbereich.

// bpm/versatzMs: Takt und erster Schlag (selbst gemessen) – darauf liegen die Schnitte
data class MusikStueck(val id: String, val titel: String, val werk: String, val stimmung: String, val takt: Long, val bpm: Int, val versatzMs: Long, val stil: String)

object ImpressionMusik {
    // takt: wie lange ein Foto steht (ms) – ruhige Stücke länger, Ragtime kürzer
    val stuecke = listOf(
        MusikStueck("satie", "Gymnopédie Nr. 1", "Erik Satie", "Ruhig", 4600, 88, 372, "NOSTALGISCH"),
        MusikStueck("chopin", "Nocturne op. 72 Nr. 1", "Frédéric Chopin", "Nachdenklich", 4400, 87, 488, "NOSTALGISCH"),
        MusikStueck("bach", "Goldberg-Variationen: Aria", "J. S. Bach", "Feierlich", 4400, 108, 418, "RUHIG"),
        MusikStueck("schubert", "Sonate D 664: Andante", "Franz Schubert", "Warm", 4000, 94, 70, "RUHIG"),
        MusikStueck("mozart", "Klavierkonzert Nr. 1: Rondo", "W. A. Mozart", "Lebhaft", 3300, 136, 255, "LEBHAFT"),
    )
    // Die Ragtimes sind raus (klangen zu sehr nach Kirmes) – alte Impressions bekommen Schubert
    fun von(id: String) = stuecke.firstOrNull { it.id == id } ?: if (id == "peacherine" || id == "pineapple") stuecke.first { it.id == "schubert" } else null
    fun asset(id: String) = "asset:///impressions/${von(id)?.id ?: id}.ogg"
}

// musik: "cc0:<id>" · "eigen:<repo>|<pfad>|<titel>" · "" (ohne Musik)
data class Impression(
    val id: String, val titel: String, val unter: String,
    val fotos: List<String>,                  // Foto-Schlüssel (repo:pfad), in der Reihenfolge der Diashow
    val musik: String,
    val erstellt: Long, val auto: Boolean,
    val art: String,                          // reise · rueckblick · album · zeitraum · auswahl
    val quelle: String,                       // woraus sie entstand (gegen Doppelte): „reise:20250712-20250715“, „album:<id>“ …
    val gesehen: Boolean = false,
    val stil: String = "",                    // LEBHAFT · RUHIG · NOSTALGISCH; leer = passend zur Musik
) {
    val musikTitel: String get() = when {
        musik.startsWith("cc0:") -> ImpressionMusik.von(musik.removePrefix("cc0:"))?.let { "${it.titel} · ${it.werk}" } ?: "Musik"
        musik.startsWith("eigen:") -> musik.removePrefix("eigen:").split('|').getOrNull(2)?.ifBlank { null } ?: "Eigene Musik"
        else -> "Ohne Musik"
    }
    val takt: Long get() = ImpressionMusik.von(musik.removePrefix("cc0:"))?.takt ?: 4000

    fun json(): JSONObject = JSONObject().put("id", id).put("t", titel).put("u", unter).put("f", JSONArray(fotos)).put("m", musik)
        .put("e", erstellt).put("a", auto).put("art", art).put("q", quelle).put("g", gesehen).put("s", stil)
    companion object {
        fun aus(o: JSONObject) = Impression(o.getString("id"), o.optString("t"), o.optString("u"),
            o.optJSONArray("f")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            o.optString("m"), o.optLong("e"), o.optBoolean("a"), o.optString("art"), o.optString("q"), o.optBoolean("g"), o.optString("s"))
    }
}

object Impressions {
    val liste = mutableStateListOf<Impression>()
    private var datei: File? = null
    private const val AUTO_MAX = 40

    fun laden(c: Context) {
        if (datei != null) return
        val d = File(c.applicationContext.filesDir, "impressions.json").also { datei = it }
        runCatching { val a = JSONArray(d.readText()); for (i in 0 until a.length()) liste += Impression.aus(a.getJSONObject(i)) }
    }

    @Synchronized private fun merken() {
        val d = datei ?: return
        val tmp = File(d.path + ".neu")
        tmp.writeText(JSONArray().apply { liste.forEach { put(it.json()) } }.toString())
        tmp.renameTo(d)
    }

    fun nach(id: String) = liste.firstOrNull { it.id == id }
    fun hinzufuegen(i: Impression) {
        liste.add(0, i)
        // Automatisch erstellte nicht ins Unendliche: die ältesten (schon gesehenen) fliegen raus
        val auto = liste.filter { it.auto }
        if (auto.size > AUTO_MAX) auto.sortedBy { it.erstellt }.take(auto.size - AUTO_MAX).forEach { alt -> liste.removeAll { it.id == alt.id } }
        merken()
    }
    fun aendern(i: Impression) { val n = liste.indexOfFirst { it.id == i.id }; if (n >= 0) { liste[n] = i; merken() } }
    fun loeschen(id: String) { liste.removeAll { it.id == id }; merken() }
    fun gesehen(id: String) { nach(id)?.takeIf { !it.gesehen }?.let { aendern(it.copy(gesehen = true)) } }

    // ── Auswahl: ohne Screenshots, Serienbilder zusammengefasst, Favoriten bevorzugt, gleichmäßig über die Zeit ──
    fun auswaehlen(l: List<FotoEintrag>, max: Int = 28): List<String> {
        val fav = Fotos.nutzer.value.an
        val ohneSerien = ArrayList<FotoEintrag>()
        for (e in l.filter { !it.foto.screenshot }.sortedBy { it.zeit }) {
            val letzter = ohneSerien.lastOrNull()
            if (letzter != null && e.zeit - letzter.zeit < 5_000) {
                if (e.schluessel in fav && letzter.schluessel !in fav) ohneSerien[ohneSerien.lastIndex] = e
            } else ohneSerien += e
        }
        // höchstens 3 Videos, und nur kurze (lange Filme gehören nicht in eine Diashow)
        var videos = 0
        val kandidaten = ohneSerien.filter { !it.foto.video || (it.foto.dauer in 1..90_000 && videos++ < 3) }
        if (kandidaten.size <= max) return kandidaten.map { it.schluessel }
        val favs = kandidaten.filter { it.schluessel in fav }.let { if (it.size > max / 2) gleichmaessig(it, max / 2) else it }
        val rest = gleichmaessig(kandidaten.filter { it !in favs }, max - favs.size)
        return (favs + rest).sortedBy { it.zeit }.map { it.schluessel }
    }

    private fun <T> gleichmaessig(l: List<T>, n: Int): List<T> = if (l.size <= n) l else (0 until n).map { l[(it.toLong() * l.size / n).toInt()] }

    private fun datum(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()   // zeit ist Wanduhrzeit
    private val TAG_MONAT_JAHR = DateTimeFormatter.ofPattern("d. MMMM yyyy", Locale.GERMANY)
    private val MONAT_JAHR = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.GERMANY)
    private val WOCHENTAG = DateTimeFormatter.ofPattern("EEEE, d. MMMM yyyy", Locale.GERMANY)

    // „Samstag, 12. Juli 2025“ · „12.–14. Juli 2025“ · „Juli bis September 2025“ · „2019 bis 2024“
    fun zeitraumText(von: Long, bis: Long): String {
        val a = datum(von); val b = datum(bis)
        return when {
            a == b -> a.format(WOCHENTAG)
            a.year == b.year && a.month == b.month -> "${a.dayOfMonth}.–" + b.format(TAG_MONAT_JAHR)
            a.year == b.year && b.monthValue - a.monthValue <= 1 -> "${a.dayOfMonth}. ${a.format(DateTimeFormatter.ofPattern("MMMM", Locale.GERMANY))} – " + b.format(TAG_MONAT_JAHR)
            a.year == b.year -> a.format(DateTimeFormatter.ofPattern("MMMM", Locale.GERMANY)) + " bis " + b.format(MONAT_JAHR)
            b.isBefore(a.plusMonths(12)) -> a.format(MONAT_JAHR) + " bis " + b.format(MONAT_JAHR)
            else -> "${a.year} bis ${b.year}"
        }
    }

    // Titel: der Ort, an dem mindestens ein Drittel entstand – sonst der Zeitraum; darunter das jeweils andere
    fun titelVorschlag(l: List<FotoEintrag>): Pair<String, String> {
        if (l.isEmpty()) return "Impression" to ""
        val orte = l.mapNotNull { it.ort?.substringBefore(',')?.trim()?.ifBlank { null } }
        val ort = orte.groupingBy { it }.eachCount().maxByOrNull { it.value }?.takeIf { it.value * 3 >= l.size }?.key
        val zeitraum = zeitraumText(l.minOf { it.zeit }, l.maxOf { it.zeit })
        return if (ort != null) ort to zeitraum else zeitraum to "${l.size} ${if (l.size == 1) "Foto" else "Fotos"}"
    }

    // Musik passend zur Art und Jahreszeit; sonst reihum, damit nicht alles gleich klingt
    fun musikVorschlag(l: List<FotoEintrag>, art: String): String {
        val monat = l.map { datum(it.zeit).monthValue }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: 1
        val reihum = ImpressionMusik.stuecke[(liste.size + l.size) % ImpressionMusik.stuecke.size].id
        return "cc0:" + when {
            art == "rueckblick" -> listOf("chopin", "satie", "schubert")[liste.size % 3]
            monat in 6..8 -> listOf("mozart", "schubert", "bach")[liste.size % 3]
            monat == 12 -> "bach"
            else -> reihum
        }
    }

    fun erstellen(l: List<FotoEintrag>, art: String, quelle: String, auto: Boolean, titel: String? = null, unter: String? = null, musik: String? = null): Impression? {
        val fotos = auswaehlen(l)
        if (fotos.size < 3) return null
        val gewaehlt = fotos.mapNotNull { Fotos.eintrag(it) }
        val (t, u) = titelVorschlag(gewaehlt)
        return Impression(UUID.randomUUID().toString().take(12), titel ?: t, unter ?: u, fotos, musik ?: musikVorschlag(gewaehlt, art),
            System.currentTimeMillis(), auto, art, quelle).also { hinzufuegen(it) }
    }

    // ── Von selbst (einmal am Tag im Hintergrund): „Heute vor … Jahren“ und Reisen/Ausflüge ──
    // Beim allerersten Mal bis zu drei, danach höchstens eine am Tag.
    suspend fun automatisch(c: Context): List<Impression> {
        Fotos.laden(c); Fotos.warten()
        val alle = Fotos.alle
        if (alle.size < 20) return emptyList()
        val schon = liste.map { it.quelle }.toMutableSet()
        val max = if (liste.none { it.auto }) 3 else 1
        val neu = ArrayList<Impression>()
        val jetzt = FotoZeit.jetzt()
        // Heute vor … Jahren (ab 8 Fotos an diesem Tag)
        for ((jahr, l) in Fotos.rueckblick()) {
            if (neu.size >= max) break
            val q = "rb:$jahr${FotoZeit.monatTag(jetzt).toString().padStart(4, '0')}"
            if (q in schon || l.size < 8) continue
            val vor = FotoZeit.jahrVon(jetzt) - jahr
            erstellen(l, "rueckblick", q, true, titel = if (vor == 1) "Heute vor einem Jahr" else "Heute vor $vor Jahren",
                unter = zeitraumText(l.minOf { it.zeit }, l.maxOf { it.zeit }))?.let { neu += it; schon += q }
        }
        // Reisen und Ausflüge: Fotos ohne Lücke über 36 h, mindestens 15, 4 Stunden bis 14 Tage lang, seit 2 Tagen vorbei
        val sortiert = alle.sortedBy { it.zeit }
        val gruppen = ArrayList<List<FotoEintrag>>()
        var akt = ArrayList<FotoEintrag>()
        for (e in sortiert) {
            if (akt.isNotEmpty() && e.zeit - akt.last().zeit > 36 * 3_600_000L) { gruppen += akt; akt = ArrayList() }
            akt += e
        }
        if (akt.isNotEmpty()) gruppen += akt
        val reisen = gruppen.filter { g -> g.size >= 15 && (g.last().zeit - g.first().zeit) in 4 * 3_600_000L..14 * 86_400_000L && jetzt - g.last().zeit > 2 * 86_400_000L }
        for (g in reisen.asReversed()) {
            if (neu.size >= max) break
            val q = "reise:${g.first().tag}-${g.last().tag}"
            if (q in schon) continue
            erstellen(g, "reise", q, true)?.let { neu += it; schon += q }
        }
        return neu
    }
}

// ── Hintergrund: einmal am Tag nachsehen, ob es eine neue Impression gibt; höchstens eine Benachrichtigung am Tag ──
class ImpressionWerk(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    companion object {
        const val KANAL = "impressions"
        fun planen(c: Context) {
            WorkManager.getInstance(c).enqueueUniquePeriodicWork("impressions", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<ImpressionWerk>(24, TimeUnit.HOURS)
                    .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build()).build())
        }
    }

    override suspend fun doWork(): Result {
        val c = applicationContext
        Konto.laden(c)
        Impressions.laden(c)
        if (Fotos.ordner.isEmpty()) Fotos.laden(c)
        val neu = runCatching { Impressions.automatisch(c) }.getOrDefault(emptyList())
        val p = c.getSharedPreferences("impressions", Context.MODE_PRIVATE)
        val heute = System.currentTimeMillis() / 86_400_000L
        if (neu.isNotEmpty() && p.getLong("gemeldet", -1) != heute) {
            p.edit().putLong("gemeldet", heute).apply()
            val i = neu.first()
            Hinweise.zeigen(c, KANAL, 7300, "Neue Impression: ${i.titel}",
                "${i.fotos.size} Fotos mit Musik – ${i.unter}. Antippen zum Abspielen.",
                intent = Intent(c, MainActivity::class.java).putExtra("impression", i.id).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        return Result.success()
    }
}
