package de.herdenzentrale.cloud

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

// ── Beobachtete Ordner: „Beobachten“ im Aktionsmenü eines Ordners → Benachrichtigung bei neuen Dateien ──
object Beobachtet {
    private fun p(c: Context) = c.applicationContext.getSharedPreferences("beobachtet", Context.MODE_PRIVATE)
    val version = mutableIntStateOf(0)
    @Volatile private var liste: List<JSONObject>? = null
    private var kontext: Context? = null

    private fun laden(c: Context): List<JSONObject> {
        kontext = c.applicationContext
        return liste ?: runCatching { JSONArray(p(c).getString("liste", "[]")).let { a -> (0 until a.length()).map { a.getJSONObject(it) } } }
            .getOrDefault(emptyList()).also { liste = it }
    }
    private fun speichern(c: Context, l: List<JSONObject>) { liste = l; p(c).edit().putString("liste", JSONArray(l).toString()).apply(); version.intValue++ }

    fun ist(repo: String, pfad: String): Boolean { version.intValue; return kontext?.let { c -> laden(c).any { it.optString("r") == repo && it.optString("p") == pfad } } ?: false }
    fun alle(c: Context) = laden(c)

    // true = jetzt beobachtet. Die aktuellen Namen werden gemerkt, damit nur wirklich Neues meldet.
    fun umschalten(c: Context, o: Objekt): Boolean {
        val l = laden(c)
        if (l.any { it.optString("r") == o.repo && it.optString("p") == o.pfad }) { speichern(c, l.filter { !(it.optString("r") == o.repo && it.optString("p") == o.pfad) }); return false }
        speichern(c, l + JSONObject().put("r", o.repo).put("n", o.repoName).put("p", o.pfad).put("namen", JSONArray()).put("neu", true))
        return true
    }

    fun aktualisieren(c: Context, eintrag: JSONObject, namen: List<String>) {
        speichern(c, laden(c).map { if (it.optString("r") == eintrag.optString("r") && it.optString("p") == eintrag.optString("p"))
            JSONObject(it.toString()).put("namen", JSONArray(namen)).put("neu", false) else it })
    }
    fun init(c: Context) { laden(c) }
}

// ── Wachdienst: alle 6 Stunden (mit Netz) – beobachtete Ordner, Speicher fast voll, Kamera-Upload ──
class Wachdienst(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    companion object {
        fun planen(c: Context) {
            Beobachtet.init(c)
            WorkManager.getInstance(c).enqueueUniquePeriodicWork("wachdienst", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<Wachdienst>(6, TimeUnit.HOURS)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
        }
        private fun p(c: Context) = c.applicationContext.getSharedPreferences("wachdienst", Context.MODE_PRIVATE)
    }

    override suspend fun doWork(): Result {
        val c = applicationContext
        Konto.laden(c)
        if (!Konto.verbunden) return Result.success()
        if (Konto.angemeldet) runCatching { Konto.serverWaehlen() }
        runCatching { neueDateien(c) }.onFailure { android.util.Log.w("CloudWache", "Ordner", it) }
        runCatching { speicher(c) }.onFailure { android.util.Log.w("CloudWache", "Speicher", it) }
        runCatching { kamera(c) }.onFailure { android.util.Log.w("CloudWache", "Kamera", it) }
        return Result.success()
    }

    private suspend fun neueDateien(c: Context) {
        for (b in Beobachtet.alle(c)) {
            val repo = b.optString("r"); val pfad = b.optString("p")
            val jetzt = runCatching { Api.ordner(repo, pfad) }.getOrNull()?.filter { !it.name.startsWith(".") } ?: continue
            val bekannt = b.optJSONArray("namen")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet()
            val neu = jetzt.filter { it.name !in bekannt }
            if (!b.optBoolean("neu") && neu.isNotEmpty()) {
                val ordner = pfad.trimEnd('/').substringAfterLast('/').ifEmpty { b.optString("n") }
                Hinweise.zeigen(c, Hinweise.NEUES, 6000 + kurzHash("$repo:$pfad").hashCode() % 1000,
                    if (neu.size == 1) "Neu in „$ordner“" else "${neu.size} neue Dateien in „$ordner“",
                    neu.take(5).joinToString(", ") { it.name } + if (neu.size > 5) " …" else "")
            }
            Beobachtet.aktualisieren(c, b, jetzt.map { it.name })
        }
    }

    // Über 90 % belegt → einmal melden (dann erst wieder, wenn es unter 85 % war)
    private suspend fun speicher(c: Context) {
        val p = p(c)
        for (s in Speicherorte.alle()) {
            if (s === Seafile && !Konto.angemeldet) continue
            if (s.anbieter == Anbieter.HANDY) continue          // das Handy meldet unten der eigene Hinweis
            val platz = runCatching { s.speicherplatz() }.getOrNull() ?: continue
            val gesamt = platz.gesamt ?: continue
            val anteil = platz.belegt.toDouble() / gesamt
            val name = if (s === Seafile) "Seafile" else Konten.liste.firstOrNull { Speicherorte.fuer("${it.id}${Speicherorte.TRENNER}root") === s }?.name ?: s.anbieter.titel
            val schluessel = "voll:$name"
            if (anteil >= 0.9 && !p.getBoolean(schluessel, false)) {
                Hinweise.zeigen(c, Hinweise.SPEICHER, 7000 + (name.hashCode() and 0xff), "$name ist fast voll",
                    "${(anteil * 100).toInt()} % belegt – ${groesseText(gesamt - platz.belegt)} frei von ${groesseText(gesamt)}.")
                p.edit().putBoolean(schluessel, true).apply()
            } else if (anteil < 0.85) p.edit().putBoolean(schluessel, false).apply()
        }
        // Handy selbst
        val frei = android.os.Environment.getDataDirectory().usableSpace; val gesamt = android.os.Environment.getDataDirectory().totalSpace
        if (gesamt > 0 && frei < gesamt * 0.1 && !p.getBoolean("voll:handy", false)) {
            Hinweise.zeigen(c, Hinweise.SPEICHER, 7999, "Das Handy ist fast voll", "Nur noch ${groesseText(frei)} frei. Offline-Dateien lassen sich in Sortaurus unter „Offline“ freigeben.")
            p.edit().putBoolean("voll:handy", true).apply()
        } else if (gesamt > 0 && frei > gesamt * 0.15) p.edit().putBoolean("voll:handy", false).apply()
    }

    // Abends eine Zusammenfassung; Warnung, wenn der Upload seit 3 Tagen nicht geklappt hat
    private fun kamera(c: Context) {
        if (!KameraUpload.an(c)) return
        val p = p(c)
        val heute = java.time.LocalDate.now().toString()
        val stunde = java.time.LocalTime.now().hour
        val n = KameraUpload.heuteGesichert(c)
        if (stunde >= 18 && n > 0 && p.getString("kameraTag", "") != heute) {
            Hinweise.zeigen(c, Hinweise.KAMERA, 7100, "Kamera-Upload", if (n == 1) "Heute 1 Foto gesichert" else "Heute $n Fotos und Videos gesichert")
            p.edit().putString("kameraTag", heute).apply()
        }
        val ok = KameraUpload.zuletztOk(c)
        val tage = 3 * 86_400_000L
        if (ok > 0 && System.currentTimeMillis() - ok > tage && System.currentTimeMillis() - p.getLong("kameraWarnung", 0) > tage) {
            Hinweise.zeigen(c, Hinweise.FERTIG, 7101, "Kamera-Upload klappt nicht",
                "Seit ${(System.currentTimeMillis() - ok) / 86_400_000L} Tagen wurde nichts gesichert. Bitte in Sortaurus unter Fotos → Einstellungen nachsehen.")
            p.edit().putLong("kameraWarnung", System.currentTimeMillis()).apply()
        }
    }
}
