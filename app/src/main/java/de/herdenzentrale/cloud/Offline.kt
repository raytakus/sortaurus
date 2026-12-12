package de.herdenzentrale.cloud

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// ── Offline-Favoriten ──
// Dateien und ganze Ordner aufs Handy holen. Abgelegt unter files/offline/<bibliothek>/<pfad>,
// gemerkt wird je Datei die Seafile-Datei-ID: Nur was sich geändert hat, wird neu geladen.
data class Favorit(val repo: String, val repoName: String, val pfad: String, val ordner: Boolean) {
    val schluessel get() = "$repo:$pfad"
    val name get() = pfad.trimEnd('/').substringAfterLast('/').ifEmpty { repoName }
}

object Offline {
    private lateinit var wurzel: File
    private lateinit var meta: File
    val favoriten = mutableStateListOf<Favorit>()
    private val stand = mutableMapOf<String, String>()   // "repo:pfad" einer Datei → Datei-ID
    val meldung = mutableStateOf<String?>(null)
    val laeuft = mutableStateOf(false)

    fun laden(c: Context) {
        wurzel = File(c.filesDir, "offline")
        meta = File(c.filesDir, "offline.json")
        favoriten.clear(); stand.clear()
        runCatching {
            val o = JSONObject(meta.readText())
            val a = o.getJSONArray("favoriten")
            for (i in 0 until a.length()) a.getJSONObject(i).let {
                favoriten += Favorit(it.getString("repo"), it.getString("repoName"), it.getString("pfad"), it.getBoolean("ordner"))
            }
            val s = o.getJSONObject("stand")
            s.keys().forEach { stand[it] = s.getString(it) }
        }
    }

    // Für den Musikdienst: laden, falls die App (noch) nicht lief
    fun bereit(c: Context) { if (!::wurzel.isInitialized) laden(c) }

    private fun speichern() {
        val a = JSONArray()
        favoriten.forEach { a.put(JSONObject().put("repo", it.repo).put("repoName", it.repoName).put("pfad", it.pfad).put("ordner", it.ordner)) }
        meta.writeText(JSONObject().put("favoriten", a).put("stand", JSONObject(stand as Map<*, *>)).toString())
    }

    fun datei(repo: String, pfad: String) = File(File(wurzel, repo), pfad.trimStart('/'))

    // Umkehrung von datei(): zu welcher Bibliothek und welchem Pfad gehört eine Offline-Datei?
    fun herkunft(f: File): Pair<String, String>? {
        if (!::wurzel.isInitialized) return null
        val rel = runCatching { f.canonicalFile.relativeTo(wurzel.canonicalFile).invariantSeparatorsPath }.getOrNull() ?: return null
        if (rel.startsWith("..") || !rel.contains('/')) return null
        return rel.substringBefore('/') to "/" + rel.substringAfter('/')
    }
    fun ist(repo: String, pfad: String) = favoriten.any { it.repo == repo && it.pfad == pfad }

    // Liegt die Datei (auch als Teil eines Ordner-Favoriten) schon aktuell auf dem Handy?
    fun lokal(repo: String, pfad: String): File? = datei(repo, pfad).takeIf { it.isFile && stand.containsKey("$repo:$pfad") }

    fun belegt(): Long = if (::wurzel.isInitialized) wurzel.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0

    suspend fun hinzufuegen(f: Favorit) {
        if (favoriten.none { it.schluessel == f.schluessel }) { favoriten += f; speichern() }
        abgleichen(listOf(f))
    }

    fun entfernen(f: Favorit) {
        favoriten.removeAll { it.schluessel == f.schluessel }
        // Lokale Dateien nur löschen, wenn kein anderer Favorit (z. B. der Oberordner) sie noch braucht
        val ziel = datei(f.repo, f.pfad)
        val nochGebraucht = favoriten.any { it.repo == f.repo && f.pfad.startsWith(it.pfad.trimEnd('/') + "/") }
        if (!nochGebraucht) {
            ziel.deleteRecursively()
            stand.keys.removeAll { it == f.schluessel || it.startsWith("${f.repo}:${f.pfad.trimEnd('/')}/") }
        }
        speichern()
    }

    // Nach dem Umbenennen auf dem Server: Favorit, Stand und lokale Kopie mitziehen, damit nichts neu geladen werden muss
    fun umbenannt(repo: String, alt: String, neu: String) {
        if (!::wurzel.isInitialized) return
        var geaendert = false
        favoriten.indices.filter { favoriten[it].repo == repo && favoriten[it].pfad == alt }.forEach {
            favoriten[it] = favoriten[it].copy(pfad = neu); geaendert = true
        }
        stand.remove("$repo:$alt")?.let { stand["$repo:$neu"] = it; geaendert = true }
        val f = datei(repo, alt)
        if (f.isFile) f.renameTo(datei(repo, neu))
        if (geaendert) speichern()
    }

    suspend fun abgleichen(welche: List<Favorit> = favoriten.toList()) {
        if (laeuft.value) return
        laeuft.value = true
        var neu = 0; var fehler = 0
        try {
            for (f in welche) {
                val dateien = mutableListOf<Pair<String, Eintrag>>()
                if (f.ordner) sammeln(f.repo, f.pfad, dateien)
                else {
                    val eltern = f.pfad.substringBeforeLast('/').ifEmpty { "/" }
                    Api.ordner(f.repo, eltern).firstOrNull { !it.ordner && it.name == f.name }?.let { dateien += f.pfad to it }
                }
                for ((pfad, e) in dateien) {
                    val k = "${f.repo}:$pfad"
                    val ziel = datei(f.repo, pfad)
                    if (stand[k] == e.dateiId && ziel.isFile) continue
                    meldung.value = "Lade ${e.name} …"
                    try {
                        Api.herunterladen(f.repo, pfad, ziel) { s, g ->
                            if (g > 0) meldung.value = "Lade ${e.name} … ${s * 100 / g} %"
                        }
                        stand[k] = e.dateiId; neu++
                    } catch (x: Exception) { fehler++ }
                }
                // Auf dem Server gelöschte Dateien auch hier entfernen
                if (f.ordner) {
                    val behalten = dateien.map { datei(f.repo, it.first).path }.toSet()
                    datei(f.repo, f.pfad).walkBottomUp().forEach {
                        if (it.isFile && it.path !in behalten) { it.delete(); stand.remove("${f.repo}:/" + it.relativeTo(File(wurzel, f.repo)).path) }
                    }
                }
                speichern()
            }
            meldung.value = when {
                fehler > 0 -> "$neu geladen, $fehler fehlgeschlagen"
                neu > 0 -> "$neu Dateien aktualisiert"
                else -> "Alles aktuell"
            }
        } catch (x: Exception) {
            meldung.value = "Abgleich nicht möglich: ${x.message}"
        } finally {
            laeuft.value = false
        }
    }

    private suspend fun sammeln(repo: String, pfad: String, ziel: MutableList<Pair<String, Eintrag>>) {
        for (e in Api.ordner(repo, pfad)) {
            val kind = pfad.trimEnd('/') + "/" + e.name
            if (e.ordner) sammeln(repo, kind, ziel) else ziel += kind to e
        }
    }
}
