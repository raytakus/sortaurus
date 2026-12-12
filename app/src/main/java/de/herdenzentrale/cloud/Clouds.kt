package de.herdenzentrale.cloud

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

// ── Clouds: ein Eintrag je Konto (Seafile-Hauptkonto, weitere Seafile-Konten, Dropbox, Google Drive …) ──
// Darin liegen Ablagen („Bibliotheken“): bei Seafile mehrere – die zeigt die App wie Ordner –, bei Dropbox, Google, OneDrive,
// WebDAV genau eine – dann geht es gleich in deren Hauptverzeichnis. Jede Cloud hat ihren eigenen Zustand (lädt / da / Fehler
// mit Grund) und behält den zuletzt bekannten Stand: Keine Cloud verschwindet still, ein Fehler ist nie ein „leerer Ordner“.

data class Cloud(val id: String, val anbieter: Anbieter, val name: String, val konto: String) {
    val haupt get() = id == Clouds.HAUPT
    // Kleine Zeile unter dem Namen: Anbieter und Konto („Dropbox · ray@…“)
    val unter get() = listOf(anbieter.titel, konto).filter { it.isNotBlank() }.distinct().joinToString(" · ")
}

data class CloudStand(
    val bibs: List<Bibliothek>?,           // null = noch nie geladen
    val wurzel: List<Eintrag>?,            // Hauptverzeichnis, wenn die Cloud nur eine Ablage hat
    val platz: Platz?,
    val fehler: String?,                   // Grund, warum der letzte Versuch scheiterte (null = ok)
    val laedt: Boolean,
    val zeit: Long,                        // wann zuletzt erfolgreich geladen (ms), 0 = nie
    val vorladen: String? = null,          // „Lese Ordner … 12“ nach dem Verbinden
) {
    // Eine Ablage und kein Seafile → direkt hinein (sonst Ablagen wie Ordner)
    // „Dieses Handy“ zeigt immer seine freigegebenen Ordner (dort gibt man weitere frei)
    fun einzeln(a: Anbieter): Bibliothek? = bibs?.singleOrNull()?.takeIf { a != Anbieter.SEAFILE && a != Anbieter.HANDY }
}

object Clouds {
    const val HAUPT = "haupt"
    private var prefs: SharedPreferences? = null
    val stand = mutableStateMapOf<String, CloudStand>()
    private val hauptName = mutableStateOf("Seafile")
    // Auf der Startseite aufgeklappte Clouds (zeigen ihre oberste Ebene direkt darunter) – gemerkt
    val aufgeklappt = androidx.compose.runtime.mutableStateListOf<String>()
    fun aufklappen(id: String, an: Boolean) {
        if (an) { if (id !in aufgeklappt) aufgeklappt += id } else aufgeklappt -= id
        prefs?.edit()?.putStringSet("aufgeklappt", aufgeklappt.toSet())?.apply()
    }
    // Nach dem Verbinden: diese Cloud in „Dateien“ öffnen (Hauptteil springt hin)
    val oeffnen = mutableStateOf<String?>(null)

    fun laden(c: Context) {
        if (prefs != null) return
        val p = c.applicationContext.getSharedPreferences("clouds", Context.MODE_PRIVATE).also { prefs = it }
        hauptName.value = p.getString("name:$HAUPT", null) ?: "Seafile"
        aufgeklappt.clear(); aufgeklappt.addAll(p.getStringSet("aufgeklappt", emptySet()) ?: emptySet())
        p.all.keys.filter { it.startsWith("stand:") }.forEach { k ->
            runCatching { stand[k.removePrefix("stand:")] = standAus(JSONObject(p.getString(k, "{}")!!)) }
        }
    }

    // Alle verbundenen Clouds: das Seafile-Hauptkonto (falls angemeldet) zuerst, dann die weiteren in ihrer Reihenfolge
    fun liste(): List<Cloud> = buildList {
        if (Konto.angemeldet) add(Cloud(HAUPT, Anbieter.SEAFILE, hauptName.value, Konto.benutzer))
        Konten.liste.forEach { k ->
            val host = k.adresse.substringAfter("://").substringBefore('/')
            add(Cloud(k.id, k.anbieter, k.name, when (k.anbieter) {
                Anbieter.S3 -> listOf(k.extra["bucket"].orEmpty(), host).filter { it.isNotBlank() }.joinToString(" · ")
                Anbieter.WEBDAV, Anbieter.NEXTCLOUD, Anbieter.OWNCLOUD, Anbieter.SEAFILE, Anbieter.SMB -> listOf(k.benutzer, host).filter { it.isNotBlank() }.joinToString(" @ ")
                else -> k.benutzer
            }))
        }
    }

    fun nach(id: String) = liste().firstOrNull { it.id == id }
    fun von(repo: String): String = Speicherorte.kontoVon(repo) ?: HAUPT
    fun speicher(id: String): Speicher = if (id == HAUPT) Seafile else Speicherorte.fuer("$id${Speicherorte.TRENNER}x")
    fun name(id: String) = nach(id)?.name ?: if (id == HAUPT) hauptName.value else id

    fun umbenennen(id: String, neu: String) {
        val n = neu.trim().ifEmpty { return }
        if (id == HAUPT) { hauptName.value = n; prefs?.edit()?.putString("name:$HAUPT", n)?.apply() }
        else Konten.nach(id)?.let { Konten.aendern(it.copy(name = n)) }
        // Ablagen von Dropbox & Co. heißen wie ihre Cloud
        stand[id]?.let { s -> s.bibs?.let { b -> if (b.size == 1 && id != HAUPT) stand[id] = s.copy(bibs = listOf(b[0].copy(name = n))) } }
        Zwischenspeicher.bibliotheken = null
    }

    fun vergessen(id: String) { stand.remove(id); prefs?.edit()?.remove("stand:$id")?.apply() }

    // Eine Cloud neu laden: Ablagen, bei nur einer Ablage auch das Hauptverzeichnis (prüft zugleich, ob der Zugang wirklich geht)
    suspend fun laden(id: String): CloudStand {
        val alt = stand[id] ?: CloudStand(null, null, null, null, false, 0)
        stand[id] = alt.copy(laedt = true)
        val s = runCatching { speicher(id) }.getOrElse { e -> return alt.copy(laedt = false, fehler = grund(e)).also { stand[id] = it } }
        return try {
            val bibs = withContext(Dispatchers.IO) {
                try { s.bibliotheken() } catch (e: java.io.IOException) {
                    // Seafile: vielleicht hat das Netz gewechselt (Heimnetz ↔ Tailscale) – einmal neu wählen
                    if (id == HAUPT && Konto.serverWaehlen()) s.bibliotheken() else throw e
                }
            }
            val eine = bibs.singleOrNull()?.takeIf { s.anbieter != Anbieter.SEAFILE && s.anbieter != Anbieter.HANDY }
            val wurzel = eine?.let { b -> withContext(Dispatchers.IO) { s.ordner(b.id, "/") }.also { Zwischenspeicher.ordner["${b.id}:/"] = it } }
            val platz = withContext(Dispatchers.IO) { runCatching { s.speicherplatz() }.getOrNull() } ?: alt.platz
            kontoNameNachholen(id, s)
            CloudStand(bibs, wurzel, platz, null, false, System.currentTimeMillis(), alt.vorladen).also { stand[id] = it; merken(id, it) }
        } catch (e: CancellationException) {
            stand[id] = alt.copy(laedt = false); throw e
        } catch (e: Throwable) {
            val g = if (id == HAUPT && e is java.io.IOException && !Konto.serverWaehlen()) "Seafile-Server nicht erreichbar" else grund(e)
            alt.copy(laedt = false, fehler = g).also { stand[id] = it }
        }
    }

    // Alle gleichzeitig – eine langsame Cloud hält die anderen nicht auf. frisch > 0: was vor kurzem ohne Fehler kam, bleibt.
    suspend fun alleLaden(frisch: Long = 0) = coroutineScope {
        val jetzt = System.currentTimeMillis()
        liste().filter { c -> stand[c.id].let { s -> s == null || s.fehler != null || s.bibs == null || jetzt - s.zeit > frisch } }
            .map { c -> async { laden(c.id) } }.awaitAll()
    }

    // Alle Ablagen in einer Liste (für Zwischenspeicher, Suche …): was zuletzt bekannt ist
    fun alleAblagen(): List<Bibliothek> = liste().flatMap { stand[it.id]?.bibs ?: emptyList() }

    // Dropbox/OneDrive kennen ihr Konto erst nach der Anmeldung – einmal nachfragen und merken
    private suspend fun kontoNameNachholen(id: String, s: Speicher) {
        val k = Konten.nach(id) ?: return
        if (k.benutzer.isNotBlank()) return
        withContext(Dispatchers.IO) { runCatching { s.kontoName() }.getOrNull() }?.takeIf { it.isNotBlank() }?.let { Konten.aendern(k.copy(benutzer = it)) }
    }

    // Nach dem Verbinden: die ersten zwei Ebenen im Hintergrund lesen – ein leeres Konto ist dann sichtbar leer, nicht kaputt
    fun vorladen(id: String) {
        appScope.launch {
            val st = laden(id)
            val s = runCatching { speicher(id) }.getOrNull() ?: return@launch
            var n = 0
            fun zeigen(t: String?) { stand[id]?.let { stand[id] = it.copy(vorladen = t) } }
            runCatching {
                for (b in (st.bibs ?: emptyList()).filter { !it.verschluesselt }.take(12)) {
                    val oben = if (st.einzeln(s.anbieter) != null) st.wurzel ?: emptyList()
                               else withContext(Dispatchers.IO) { s.ordner(b.id, "/") }.also { Zwischenspeicher.ordner["${b.id}:/"] = it }
                    n++; zeigen("Lese Ordner … $n")
                    for (o in oben.filter { it.ordner }.take(40)) {
                        val pfad = "/" + o.name
                        runCatching { withContext(Dispatchers.IO) { s.ordner(b.id, pfad) } }.onSuccess { Zwischenspeicher.ordner["${b.id}:$pfad"] = it }
                        n++; zeigen("Lese Ordner … $n")
                    }
                }
            }
            zeigen(null)
        }
    }

    // Verständlicher Grund auf Deutsch
    fun grund(e: Throwable): String = when {
        e is java.net.UnknownHostException -> "Server nicht gefunden – Internet aus oder VPN (z. B. Tailscale) nicht verbunden?"
        Api.unerreichbar(e) || e is java.net.ConnectException -> "Server nicht erreichbar – im richtigen Netz? VPN (z. B. Tailscale) an?"
        e is java.net.SocketTimeoutException -> "Der Server antwortet nicht (Zeitüberschreitung)"
        e is javax.net.ssl.SSLException -> "Sichere Verbindung fehlgeschlagen"
        e is SeafileFehler && e.code == 401 -> e.message?.takeIf { it.startsWith("Google kennt") } ?: "Nicht mehr angemeldet – bitte neu anmelden"
        e is SeafileFehler && e.code == 403 -> "Keine Berechtigung"
        e is NichtMoeglich -> e.message ?: "Nicht verbunden"
        else -> e.message?.takeIf { it.isNotBlank() } ?: (e::class.simpleName ?: "Fehler")
    }

    // ── Standard-Cloud ──
    fun standard(): Cloud? = liste().let { l -> l.firstOrNull { it.id == Konten.standard.value } ?: l.singleOrNull() }
    // Ordner für Neues ohne Rückfrage: bei Dropbox & Co. das Hauptverzeichnis; bei Seafile gibt es keins (dort wird gefragt)
    fun standardAblage(): Ablage? {
        val c = standard() ?: return null
        val b = stand[c.id]?.einzeln(c.anbieter)?.takeIf { !it.nurLesen } ?: return null
        return Ablage(b.id, b.name, "/")
    }

    // ── Letzten Stand merken (Ablagen + Hauptverzeichnis), damit er beim nächsten Start sofort da ist ──
    private fun merken(id: String, s: CloudStand) {
        val o = JSONObject().put("z", s.zeit)
            .put("b", JSONArray().apply { s.bibs?.forEach { b -> put(JSONObject().put("i", b.id).put("n", b.name).put("v", b.verschluesselt).put("g", b.groesse).put("a", b.geaendert).put("l", b.nurLesen).put("t", b.geteilt)) } })
        s.wurzel?.let { w -> o.put("w", JSONArray().apply { w.take(400).forEach { e -> put(JSONObject().put("n", e.name).put("o", e.ordner).put("g", e.groesse).put("a", e.geaendert).put("i", e.dateiId)) } }) }
        s.platz?.let { o.put("pb", it.belegt); it.gesamt?.let { g -> o.put("pg", g) } }
        prefs?.edit()?.putString("stand:$id", o.toString())?.apply()
    }

    private fun standAus(o: JSONObject): CloudStand {
        val b = o.optJSONArray("b") ?: JSONArray()
        val bibs = (0 until b.length()).map { i -> b.getJSONObject(i).let { Bibliothek(it.getString("i"), it.optString("n"), it.optBoolean("v"), it.optLong("g"), it.optLong("a"), it.optBoolean("l"), it.optBoolean("t")) } }
        val w = o.optJSONArray("w")?.let { a -> (0 until a.length()).map { i -> a.getJSONObject(i).let { Eintrag(it.getString("n"), it.optBoolean("o"), it.optLong("g"), it.optLong("a"), it.optString("i")) } } }
        val platz = if (o.has("pb")) Platz(o.getLong("pb"), if (o.has("pg")) o.getLong("pg") else null) else null
        return CloudStand(bibs, w, platz, null, false, o.optLong("z"))
    }
}
