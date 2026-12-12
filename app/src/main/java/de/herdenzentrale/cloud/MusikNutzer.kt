package de.herdenzentrale.cloud

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// ── Eigene Musikdaten: Favoriten, Hörverlauf, zuletzt gespielt, Hörbuch-Stellen ──
// Liegen als Datei in „Meine Bibliothek“ unter /.cloud-musik/ (pro Musikordner eine Datei) und auf dem Handy.
// Abgleich zwischen Geräten: je Eintrag gewinnt der neueste Zeitstempel; Entfernte Favoriten bleiben als negative Zeit stehen.
object MusikNutzer {
    data class Gehoert(val pfad: String, val zeit: Long)
    data class Kontext(val typ: String, val id: String, val name: String, val zeit: Long)
    data class Position(val pfad: String, val ms: Long, val zeit: Long)

    val favoriten = mutableStateMapOf<String, Long>()     // "t:<pfad>" Titel, "a:<albumschlüssel>" Album
    val verlauf = mutableStateListOf<Gehoert>()            // neueste zuerst
    val zuletzt = mutableStateListOf<Kontext>()            // neueste zuerst
    val positionen = mutableStateMapOf<String, Position>() // Hörbuch (Albumschlüssel) → Stelle

    private const val ORDNER = "/.cloud-musik"
    private var geladenFuer: String? = null
    private var speichernJob: Job? = null
    private var eigeneBibliothek: String? = null

    private fun name(o: MusikOrdner) = "nutzer-${kurzHash(o.schluessel)}.json"
    private fun lokal(o: MusikOrdner) = File(Musik.verzeichnis, name(o))

    fun istFavorit(schluessel: String) = (favoriten[schluessel] ?: 0L) > 0
    fun favoritUmschalten(schluessel: String) {
        favoriten[schluessel] = if (istFavorit(schluessel)) -System.currentTimeMillis() else System.currentTimeMillis()
        geaendert()
    }
    fun favoritenTitel(k: Katalog): List<Stueck> = favoriten.entries.filter { it.value > 0 && it.key.startsWith("t:") }
        .sortedByDescending { it.value }.mapNotNull { k.nachPfad[it.key.removePrefix("t:")] }
    fun favoritenAlben(k: Katalog): List<Album> = favoriten.entries.filter { it.value > 0 && it.key.startsWith("a:") }
        .sortedByDescending { it.value }.mapNotNull { k.albumNach[it.key.removePrefix("a:")] }

    fun gehoert(s: Stueck) {
        verlauf.add(0, Gehoert(s.pfad, System.currentTimeMillis()))
        while (verlauf.size > 1500) verlauf.removeAt(verlauf.lastIndex)
        geaendert()
    }

    fun kontext(typ: String, id: String, name: String) {
        zuletzt.removeAll { it.typ == typ && it.id == id }
        zuletzt.add(0, Kontext(typ, id, name, System.currentTimeMillis()))
        while (zuletzt.size > 30) zuletzt.removeAt(zuletzt.lastIndex)
        geaendert()
    }

    fun position(albumSchluessel: String, pfad: String, ms: Long) {
        positionen[albumSchluessel] = Position(pfad, ms, System.currentTimeMillis())
        geaendert(lange = true)
    }

    // Wie oft gehört (für Vorschläge)
    fun zaehlen(seitMs: Long = 0): Map<String, Int> = verlauf.filter { it.zeit >= seitMs }.groupingBy { it.pfad }.eachCount()

    fun laden(o: MusikOrdner) {
        if (geladenFuer == o.schluessel) return
        geladenFuer = o.schluessel
        favoriten.clear(); verlauf.clear(); zuletzt.clear(); positionen.clear()
        runCatching { einlesen(JSONObject(lokal(o).readText())) }
        musikScope.launch { runCatching { abgleichen(o) } }
    }

    private fun einlesen(j: JSONObject) {
        j.optJSONObject("favoriten")?.let { f -> f.keys().forEach { key -> val z = f.optLong(key); if (kotlin.math.abs(z) > kotlin.math.abs(favoriten[key] ?: 0L)) favoriten[key] = z } }
        val v = j.optJSONArray("verlauf")
        if (v != null) {
            val alle = (verlauf + (0 until v.length()).map { v.getJSONObject(it) }.map { Gehoert(it.optString("p"), it.optLong("z")) })
                .distinctBy { it.pfad to it.zeit }.sortedByDescending { it.zeit }.take(1500)
            verlauf.clear(); verlauf.addAll(alle)
        }
        val z = j.optJSONArray("zuletzt")
        if (z != null) {
            val alle = (zuletzt + (0 until z.length()).map { z.getJSONObject(it) }.map { Kontext(it.optString("typ"), it.optString("id"), it.optString("name"), it.optLong("z")) })
                .sortedByDescending { it.zeit }.distinctBy { it.typ to it.id }.take(30)
            zuletzt.clear(); zuletzt.addAll(alle)
        }
        j.optJSONObject("positionen")?.let { p -> p.keys().forEach { key ->
            val x = p.getJSONObject(key)
            val neu = Position(x.optString("p"), x.optLong("ms"), x.optLong("z"))
            if (neu.zeit > (positionen[key]?.zeit ?: 0L)) positionen[key] = neu
        } }
    }

    private fun json(): JSONObject = JSONObject()
        .put("favoriten", JSONObject(favoriten.toMap() as Map<*, *>))
        .put("verlauf", JSONArray().apply { verlauf.forEach { put(JSONObject().put("p", it.pfad).put("z", it.zeit)) } })
        .put("zuletzt", JSONArray().apply { zuletzt.forEach { put(JSONObject().put("typ", it.typ).put("id", it.id).put("name", it.name).put("z", it.zeit)) } })
        .put("positionen", JSONObject().apply { positionen.forEach { (k, p) -> put(k, JSONObject().put("p", p.pfad).put("ms", p.ms).put("z", p.zeit)) } })

    // Änderungen erst nach einer Weile in die Cloud schreiben (viele Änderungen hintereinander → ein Schreibvorgang)
    fun geaendert(lange: Boolean = false) {
        val o = Musik.ordner.value ?: return
        runCatching { lokal(o).writeText(json().toString()) }
        speichernJob?.cancel()
        speichernJob = musikScope.launch { delay(if (lange) 60_000 else 15_000); runCatching { abgleichen(o) } }
    }

    fun jetztSichern() {
        val o = Musik.ordner.value ?: return
        speichernJob?.cancel()
        speichernJob = musikScope.launch { runCatching { abgleichen(o) } }
    }

    suspend fun eigeneBibliothek(): String = eigeneBibliothek ?: Api.standardBibliothek().also { eigeneBibliothek = it }

    // Cloud-Fassung lesen, zusammenführen, beide Seiten schreiben
    private suspend fun abgleichen(o: MusikOrdner) {
        val repo = eigeneBibliothek()
        val datei = name(o)
        runCatching { Api.bytesLaden(repo, "$ORDNER/$datei") }.getOrNull()?.let { b ->
            runCatching { einlesen(JSONObject(String(b))) }
        }
        val text = json().toString()
        lokal(o).writeText(text)
        Api.ordnerAnlegen(repo, ORDNER)
        Api.datenSpeichern(repo, ORDNER, datei, text.toByteArray())
    }
}

// ── Playlists als .m3u8-Dateien: im Musikordner unter „Playlists/“ (lesbar für VLC & Co.) ──
// Ist der Musikordner nur lesbar, liegen eigene Playlists in „Meine Bibliothek“ unter /.cloud-musik/Playlists.
object Playlisten {
    private const val ERSATZ = "/.cloud-musik/Playlists"

    private suspend fun ziel(k: Katalog): Pair<String, String> =
        if (k.schreibbar) k.ordner.repo to k.ordner.pfad.trimEnd('/') + "/Playlists" else MusikNutzer.eigeneBibliothek() to ERSATZ

    suspend fun allesLaden(k: Katalog) {
        val gefunden = mutableListOf<Playlist>()
        for (pfad in k.playlistDateien) runCatching {
            val text = String(Api.bytesLaden(k.ordner.repo, pfad), Charsets.UTF_8)
            gefunden += Playlist(k.ordner.repo, pfad, pfad.substringAfterLast('/').substringBeforeLast('.'), parsen(text, pfad.substringBeforeLast('/'), k))
        }
        if (!k.schreibbar) runCatching {
            val repo = MusikNutzer.eigeneBibliothek()
            for (e in Api.ordner(repo, ERSATZ).filter { !it.ordner && it.name.lowercase().let { n -> n.endsWith(".m3u8") || n.endsWith(".m3u") } }) {
                val pfad = "$ERSATZ/${e.name}"
                val text = String(Api.bytesLaden(repo, pfad), Charsets.UTF_8)
                gefunden += Playlist(repo, pfad, e.name.substringBeforeLast('.'), parsen(text, k.ordner.pfad, k))
            }
        }
        if (Musik.ordner.value?.schluessel != k.ordner.schluessel) return
        Musik.playlisten.clear(); Musik.playlisten.addAll(gefunden.sortedBy { norm(it.name) }); Musik.playlistenMerken()
    }

    // Zeilen einer .m3u in Stück-Pfade übersetzen: relativ zur Playlist, absolut im Musikordner oder – bei fremden
    // Pfaden (C:\Musik\…) – über die letzten Pfadteile gesucht
    fun parsen(text: String, basis: String, k: Katalog): List<String> {
        val nachName = HashMap<String, String>()
        val nachZweien = HashMap<String, String>()
        for (s in k.stuecke) {
            nachName.putIfAbsent(s.dateiname.lowercase(), s.pfad)
            nachZweien[(s.ordner.substringAfterLast('/') + "/" + s.dateiname).lowercase()] = s.pfad
        }
        return text.lines().map { it.trim().removePrefix("\uFEFF") }.filter { it.isNotEmpty() && !it.startsWith("#") }.mapNotNull { roh ->
            var z = roh.replace('\\', '/')
            if (z.startsWith("file://")) z = java.net.URLDecoder.decode(z.removePrefix("file://"), "UTF-8")
            val kandidaten = listOf(z, k.ordner.pfad.trimEnd('/') + "/" + z.trimStart('/'), normal(basis.trimEnd('/') + "/" + z))
            kandidaten.firstOrNull { k.nachPfad.containsKey(it) }
                ?: z.split('/').takeLast(2).joinToString("/").lowercase().let { nachZweien[it] }
                ?: nachName[z.substringAfterLast('/').lowercase()]
        }
    }

    private fun normal(p: String): String {
        val teile = ArrayList<String>()
        for (t in p.split('/')) {
            if (t == "" || t == ".") continue
            if (t == "..") { if (teile.isNotEmpty()) teile.removeAt(teile.lastIndex) } else teile += t
        }
        return "/" + teile.joinToString("/")
    }

    private fun relativ(vonOrdner: String, ziel: String): String {
        val a = vonOrdner.trim('/').split('/').filter { it.isNotEmpty() }
        val b = ziel.trim('/').split('/').filter { it.isNotEmpty() }
        var i = 0
        while (i < a.size && i < b.size - 1 && a[i] == b[i]) i++
        return "../".repeat(a.size - i) + b.drop(i).joinToString("/")
    }

    private fun text(name: String, eintraege: List<String>, ordnerDerListe: String, k: Katalog, gleicheBibliothek: Boolean) = buildString {
        append("#EXTM3U\n#PLAYLIST:").append(name).append('\n')
        for (p in eintraege) {
            val s = k.nachPfad[p]
            if (s != null) append("#EXTINF:").append(s.dauer / 1000).append(',').append(s.kuenstlerName).append(" - ").append(s.titel).append('\n')
            append(if (gleicheBibliothek) relativ(ordnerDerListe, p) else p.removePrefix(k.ordner.pfad.trimEnd('/')).trimStart('/')).append('\n')
        }
    }

    private fun dateiname(name: String) = name.replace(Regex("[/\\\\:*?\"<>|]"), "_").trim().ifEmpty { "Playlist" }

    suspend fun speichern(p: Playlist) {
        val k = Musik.katalog.value ?: return
        val ordner = p.pfad.substringBeforeLast('/')
        Api.ordnerAnlegen(p.repo, ordner)
        Api.bytesSpeichern(p.repo, ordner, p.pfad.substringAfterLast('/'), text(p.name, p.eintraege, ordner, k, p.repo == k.ordner.repo).toByteArray())
        val i = Musik.playlisten.indexOfFirst { it.repo == p.repo && it.pfad == p.pfad }
        if (i >= 0) Musik.playlisten[i] = p else Musik.playlisten.add(p)
        Musik.playlistenMerken()
    }

    suspend fun neu(name: String, stuecke: List<Stueck>): Playlist {
        val k = Musik.katalog.value ?: throw IllegalStateException("Kein Musikordner")
        val (repo, ordner) = ziel(k)
        var datei = dateiname(name) + ".m3u8"
        var n = 2
        while (Musik.playlisten.any { it.repo == repo && it.pfad.equals("$ordner/$datei", ignoreCase = true) }) datei = dateiname(name) + " ($n).m3u8".also { n++ }
        val p = Playlist(repo, "$ordner/$datei", name.trim().ifEmpty { "Playlist" }, stuecke.map { it.pfad })
        speichern(p)
        if (repo == k.ordner.repo && p.pfad !in k.playlistDateien) Musik.katalogSetzen(k.mit(playlistDateien = k.playlistDateien + p.pfad))
        Musik.playlisten.sortBy { norm(it.name) }
        return p
    }

    suspend fun loeschen(p: Playlist) {
        Api.loeschen(p.repo, p.pfad)
        Musik.playlisten.removeAll { it.repo == p.repo && it.pfad == p.pfad }
        Musik.playlistenMerken()
        Musik.katalog.value?.let { k -> if (p.pfad in k.playlistDateien) Musik.katalogSetzen(k.mit(playlistDateien = k.playlistDateien - p.pfad)) }
    }

    suspend fun umbenennen(p: Playlist, name: String): Playlist {
        val neuerDatei = dateiname(name) + "." + p.pfad.substringAfterLast('.', "m3u8")
        Api.umbenennen(p.repo, p.pfad, neuerDatei)
        val neu = p.copy(pfad = p.pfad.substringBeforeLast('/') + "/" + neuerDatei, name = name.trim())
        Musik.playlisten.removeAll { it.repo == p.repo && it.pfad == p.pfad }
        speichern(neu)
        Musik.katalog.value?.let { k -> if (p.pfad in k.playlistDateien) Musik.katalogSetzen(k.mit(playlistDateien = k.playlistDateien - p.pfad + neu.pfad)) }
        Musik.playlisten.sortBy { norm(it.name) }
        return neu
    }

    suspend fun hinzufuegen(p: Playlist, stuecke: List<Stueck>) = speichern(p.copy(eintraege = p.eintraege + stuecke.map { it.pfad }))
}
