package de.herdenzentrale.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// ── Seafile-Web-API (api2 und api/v2.1) – der erste Speicher (siehe Speicher.kt); die App ruft ihn über `Api` ──
// Bewusst ohne Zusatzbibliothek: HttpURLConnection und org.json reichen.

data class Bibliothek(val id: String, val name: String, val verschluesselt: Boolean, val groesse: Long,
                      val geaendert: Long, val nurLesen: Boolean, val geteilt: Boolean)

data class Eintrag(val name: String, val ordner: Boolean, val groesse: Long, val geaendert: Long, val dateiId: String) {
    val art: Art get() = if (ordner) Art.ORDNER else Art.von(name)
}

data class Treffer(val bibliothek: Bibliothek, val pfad: String, val ordner: Boolean, val groesse: Long)

class SeafileFehler(val code: Int, text: String) : Exception(text)

// Eintrag im Papierkorb einer Bibliothek
data class Geloescht(val repo: String, val ordner: String, val name: String, val zeit: String, val commit: String, val istOrdner: Boolean, val groesse: Long) {
    val pfad get() = ordner.trimEnd('/') + "/" + name
}

// Ordnerinhalt mit Kennung: Die Kennung (oid) ändert sich nur, wenn sich im Ordner oder darunter etwas ändert.
// eintraege = null heißt „unverändert seit alteKennung“.
data class OrdnerStand(val kennung: String?, val schreibbar: Boolean, val eintraege: List<Eintrag>?)
class ZweiterFaktorNoetig : Exception("Bestätigungscode nötig")

// Ein Seafile-Konto. Das Hauptkonto (Konto.kt) behält seine Bibliothekskennungen (UUIDs); weitere Seafile-Konten
// bekommen die Konto-Kennung vorn dran („sf3a9c1~<uuid>“) – die wird vor jeder Anfrage an den Server wieder abgeschnitten.
class SeafileSpeicher(private val z: SeafileZugang, private val vorsilbe: String? = null) : Speicher {
    private fun r(repo: String) = if (vorsilbe == null) repo else repo.substringAfter(Speicherorte.TRENNER)
    private fun aussen(id: String) = if (vorsilbe == null) id else "$vorsilbe${Speicherorte.TRENNER}$id"
    val kontoName get() = z.name
    // kurz: ist der Server gar nicht erreichbar (z. B. VPN aus), soll die Meldung schnell kommen statt minutenlang „Lädt“
    private val ZEIT = 8_000
    override val anbieter = Anbieter.SEAFILE
    override val kann = Faehigkeiten(vorschau = true, papierkorb = true, freigabe = true, suche = true, ordnerKennung = true,
        bibliothekNeu = true, verlauf = true, bereich = true)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun verbinden(url: String, methode: String = "GET", token: String? = z.token): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = methode
            connectTimeout = ZEIT
            readTimeout = 60_000
            setRequestProperty("Accept", "application/json")
            token?.let { setRequestProperty("Authorization", "Token $it") }
        }

    private fun lesen(c: HttpURLConnection): String {
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        if (code == 401 || code == 403) throw SeafileFehler(code, if (code == 401) "Nicht (mehr) angemeldet" else "Keine Berechtigung")
        if (code !in 200..299) throw SeafileFehler(code, fehlerText(text, code))
        return text
    }

    private fun fehlerText(text: String, code: Int): String = runCatching {
        val o = JSONObject(text)
        o.optString("error_msg").ifBlank { o.optJSONArray("non_field_errors")?.optString(0) ?: "" }.ifBlank { "Fehler $code" }
    }.getOrDefault("Fehler $code")

    private fun formular(werte: Map<String, String>) = werte.entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }

    private suspend fun get(pfad: String): String = withContext(Dispatchers.IO) { lesen(verbinden(z.basis + pfad)) }

    private suspend fun post(pfad: String, werte: Map<String, String>): String = withContext(Dispatchers.IO) {
        val c = verbinden(z.basis + pfad, "POST")
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        c.outputStream.use { it.write(formular(werte).toByteArray()) }
        lesen(c)
    }

    private suspend fun postJson(pfad: String, json: JSONObject): String = withContext(Dispatchers.IO) {
        val c = verbinden(z.basis + pfad, "POST")
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(json.toString().toByteArray()) }
        lesen(c)
    }

    // Ist der Server unter dieser Adresse erreichbar? (für die Wahl Heimnetz/Tailscale)
    suspend fun erreichbar(basis: String, msTimeout: Int): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val c = (URL("$basis/api2/ping/").openConnection() as HttpURLConnection).apply {
                connectTimeout = msTimeout; readTimeout = msTimeout
            }
            c.responseCode == 200 && c.inputStream.bufferedReader().use { it.readText() }.contains("pong")
        }.getOrDefault(false)
    }

    // Anmelden: liefert das API-Token. Mit 2FA fragt Seafile per Kopfzeile nach dem Code.
    suspend fun anmelden(basis: String, benutzer: String, kennwort: String, code: String?): String = withContext(Dispatchers.IO) {
        val c = verbinden("$basis/api2/auth-token/", "POST", token = null)
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        code?.takeIf { it.isNotBlank() }?.let { c.setRequestProperty("X-Seafile-OTP", it.trim()) }
        c.outputStream.use { it.write(formular(mapOf("username" to benutzer, "password" to kennwort)).toByteArray()) }
        if (c.responseCode == 400 && c.getHeaderField("X-Seafile-OTP") == "required") throw ZweiterFaktorNoetig()
        JSONObject(lesen(c)).getString("token")
    }

    override suspend fun bibliotheken(): List<Bibliothek> {
        val a = JSONArray(get("/api2/repos/"))
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            Bibliothek(aussen(it.getString("id")), it.optString("name"), it.optBoolean("encrypted"), it.optLong("size"),
                it.optLong("mtime"), it.optString("permission") == "r", it.optString("type") != "repo")
        }.sortedBy { it.name.lowercase() }
    }

    override suspend fun ordner(repo: String, pfad: String): List<Eintrag> {
        val a = JSONArray(get("/api2/repos/${r(repo)}/dir/?p=${enc(pfad)}"))
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            Eintrag(it.optString("name"), it.optString("type") == "dir", it.optLong("size"), it.optLong("mtime"), it.optString("id"))
        }.sortedWith(compareBy<Eintrag>({ !it.ordner }, { it.name.lowercase() }))
    }

    override suspend fun ordnerMitKennung(repo: String, pfad: String, alteKennung: String?): OrdnerStand = withContext(Dispatchers.IO) {
        val c = verbinden(z.basis + "/api2/repos/${r(repo)}/dir/?p=${enc(pfad)}" + (alteKennung?.let { "&oid=$it" } ?: ""))
        val text = lesen(c)
        val kennung = c.getHeaderField("oid")
        val recht = c.getHeaderField("dir_perm") ?: "r"
        if (text.trim() == "\"uptodate\"") return@withContext OrdnerStand(kennung ?: alteKennung, recht == "rw", null)
        val a = JSONArray(text)
        OrdnerStand(kennung, recht == "rw", (0 until a.length()).map { a.getJSONObject(it) }.map {
            Eintrag(it.optString("name"), it.optString("type") == "dir", it.optLong("size"), it.optLong("mtime"), it.optString("id"))
        })
    }

    // „Meine Bibliothek“ des Kontos (wird angelegt, falls es sie nicht gibt) – dort liegen eigene Musikdaten
    suspend fun standardBibliothek(): String {
        val o = JSONObject(get("/api2/default-repo/"))
        if (o.optBoolean("exists")) return aussen(o.getString("repo_id"))
        return aussen(JSONObject(post("/api2/default-repo/", emptyMap())).getString("repo_id"))
    }

    override suspend fun loeschen(repo: String, pfad: String): Unit = withContext(Dispatchers.IO) {
        lesen(verbinden(z.basis + "/api2/repos/${r(repo)}/file/?p=${enc(pfad)}", "DELETE")); Unit
    }

    // Ordner samt fehlender Elternordner anlegen; gibt es ihn schon, ist das kein Fehler
    override suspend fun ordnerAnlegen(repo: String, pfad: String) {
        runCatching { post("/api2/repos/${r(repo)}/dir/?p=${enc(pfad)}", mapOf("operation" to "mkdir", "create_parents" to "true")) }
    }

    // Neuer Ordner aus der Oberfläche: Fehler werden gemeldet. Den Namen prüft die App vorher selbst,
    // sonst hängt Seafile bei Gleichnamigem still „(1)“ an.
    override suspend fun ordnerNeu(repo: String, pfad: String) {
        post("/api2/repos/${r(repo)}/dir/?p=${enc(pfad)}", mapOf("operation" to "mkdir"))
    }

    // Neue Bibliothek (unverschlüsselt); from=web: kein Sync-Token für einen Desktop-Client erzeugen
    override suspend fun bibliothekNeu(name: String): String =
        aussen(JSONObject(post("/api2/repos/?from=web", mapOf("name" to name))).optString("repo_id"))

    // Kleine Datei ganz lesen (Katalog, Playlist, Songtext, Cover)
    override suspend fun bytesLaden(repo: String, pfad: String): ByteArray {
        val link = downloadLink(repo, pfad)
        return withContext(Dispatchers.IO) {
            val c = verbinden(link, token = null)
            if (c.responseCode !in 200..299) throw SeafileFehler(c.responseCode, "Download fehlgeschlagen (${c.responseCode})")
            c.inputStream.use { it.readBytes() }
        }
    }


    // Datei umbenennen (bleibt im selben Ordner). Achtung: Gibt es den Namen schon, hängt Seafile selbst „(1)“ an –
    // darum prüft das Umbenennen-Werkzeug Doppelte vorher.
    override suspend fun umbenennen(repo: String, pfad: String, neuerName: String) {
        post("/api2/repos/${r(repo)}/file/?p=${enc(pfad)}", mapOf("operation" to "rename", "newname" to neuerName))
    }

    // Vorschaubild vom Seafile-Server (erzeugt ihn einmal und hebt ihn auf)
    override fun vorschauAnfrage(repo: String, pfad: String, groesse: Int): Pair<String, Map<String, String>> =
        "${z.basis}/api2/repos/${r(repo)}/thumbnail/?p=${enc(pfad)}&size=$groesse" to mapOf("Authorization" to "Token ${z.token}")

    // Verschlüsselte Bibliothek für diese Sitzung auf dem Server öffnen
    suspend fun entsperren(repo: String, kennwort: String) { post("/api2/repos/${r(repo)}/?op=setpassword", mapOf("password" to kennwort)) }

    // Seafile baut Links mit seiner SERVICE_URL (Tailscale-Adresse). Im Heimnetz ohne Tailscale
    // wäre die nicht erreichbar – darum auf die gerade benutzte Adresse umbiegen.
    fun umbiegen(link: String): String {
        val i = link.indexOf("/seafhttp/")
        return if (i < 0) link else z.basis + link.substring(i)
    }

    private fun jsonText(s: String) = s.trim().removeSurrounding("\"")

    // Direkter Download-Link (ohne Token nutzbar, für Player und Bilder)
    override suspend fun downloadLink(repo: String, pfad: String): String =
        umbiegen(jsonText(get("/api2/repos/${r(repo)}/file/?p=${enc(pfad)}&reuse=1")))

    override suspend fun herunterladen(repo: String, pfad: String, ziel: File, fortschritt: (Long, Long) -> Unit) {
        val link = downloadLink(repo, pfad)
        withContext(Dispatchers.IO) {
            val c = verbinden(link, token = null)
            if (c.responseCode !in 200..299) throw SeafileFehler(c.responseCode, "Download fehlgeschlagen (${c.responseCode})")
            val gesamt = c.contentLengthLong
            ziel.parentFile?.mkdirs()
            val teil = File(ziel.path + ".teil")
            c.inputStream.use { ein ->
                teil.outputStream().use { aus ->
                    val puffer = ByteArray(64 * 1024)
                    var summe = 0L
                    while (true) {
                        val n = ein.read(puffer); if (n < 0) break
                        aus.write(puffer, 0, n); summe += n
                        fortschritt(summe, gesamt)
                    }
                }
            }
            if (!teil.renameTo(ziel)) { teil.copyTo(ziel, overwrite = true); teil.delete() }
        }
    }

    // Hochladen: erst Upload-Link holen, dann multipart an den Dateiserver
    // Mit ersetzen = true wird die vorhandene Datei überschrieben (Update-Link; Seafile behält die alte im Verlauf)
    override suspend fun hochladen(repo: String, ordner: String, name: String, groesse: Long, daten: () -> InputStream,
                          ersetzen: Boolean, ueberschreiben: Boolean, fortschritt: (Long, Long) -> Unit): String {
        val art = if (ersetzen) "update-link" else "upload-link"
        val link = umbiegen(jsonText(get("/api2/repos/${r(repo)}/$art/?p=${enc(ordner)}")))
        return withContext(Dispatchers.IO) {
            val grenze = "----cloud" + System.currentTimeMillis()
            val c = verbinden("$link?ret-json=1", "POST", token = null)
            c.doOutput = true
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$grenze")
            val kopf = buildString {
                if (ersetzen) append("--$grenze\r\nContent-Disposition: form-data; name=\"target_file\"\r\n\r\n${ordner.trimEnd('/')}/$name\r\n")
                else append("--$grenze\r\nContent-Disposition: form-data; name=\"parent_dir\"\r\n\r\n$ordner\r\n")
                // replace=1: gleichnamige Datei überschreiben statt „name (1)“ anzulegen
                if (!ersetzen && ueberschreiben) append("--$grenze\r\nContent-Disposition: form-data; name=\"replace\"\r\n\r\n1\r\n")
                append("--$grenze\r\nContent-Disposition: form-data; name=\"file\"; filename=\"${name.replace("\"", "_")}\"\r\n")
                append("Content-Type: application/octet-stream\r\n\r\n")
            }.toByteArray()
            val fuss = "\r\n--$grenze--\r\n".toByteArray()
            if (groesse >= 0) c.setFixedLengthStreamingMode(kopf.size + groesse + fuss.size) else c.setChunkedStreamingMode(64 * 1024)
            c.outputStream.use { aus ->
                aus.write(kopf)
                daten().use { ein ->
                    val puffer = ByteArray(64 * 1024)
                    var summe = 0L
                    while (true) {
                        val n = ein.read(puffer); if (n < 0) break
                        aus.write(puffer, 0, n); summe += n
                        fortschritt(summe, groesse)
                    }
                }
                aus.write(fuss)
            }
            lesen(c)
        }
    }

    // Dateinamen in einer Bibliothek suchen (Seafile CE: Namenssuche, keine Volltextsuche)
    override suspend fun suchen(b: Bibliothek, wort: String): List<Treffer> {
        val o = JSONObject(get("/api/v2.1/search-file/?repo_id=${r(b.id)}&q=${enc(wort)}"))
        val a = o.optJSONArray("data") ?: JSONArray()
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            val pfad = it.optString("path")
            Treffer(b, pfad.trimEnd('/').ifEmpty { "/" }, it.optString("type") == "folder" || pfad.endsWith("/"), it.optLong("size"))
        }
    }

    // Papierkorb einer Bibliothek (Seafile 12+: trash2 mit Seiten; ältere Server: trash)
    override suspend fun papierkorb(repo: String): List<Geloescht> {
        fun eintrag(o: JSONObject) = Geloescht(repo, o.optString("parent_dir").ifEmpty { "/" }, o.optString("obj_name"),
            o.optString("deleted_time"), o.optString("commit_id"), o.optBoolean("is_dir"), o.optLong("size"))
        return runCatching {
            val liste = ArrayList<Geloescht>()
            var seite = 1
            while (seite <= 20) {
                val o = JSONObject(get("/api/v2.1/repos/${r(repo)}/trash2/?page=$seite&per_page=100"))
                val a = o.optJSONArray("items") ?: JSONArray()
                for (i in 0 until a.length()) liste += eintrag(a.getJSONObject(i))
                if (a.length() < 100 || liste.size >= o.optInt("total_count")) break
                seite++
            }
            liste.toList()
        }.getOrElse {
            if (it is SeafileFehler && it.code != 404) throw it
            val o = JSONObject(get("/api/v2.1/repos/${r(repo)}/trash/?path=%2F&show_days=0"))
            val a = o.optJSONArray("data") ?: JSONArray()
            (0 until a.length()).map { i -> eintrag(a.getJSONObject(i)) }
        }
    }

    // Gelöschte Dateien zurückholen (alle aus demselben Löschvorgang = derselben Fassung)
    override suspend fun wiederherstellen(repo: String, commit: String, pfade: List<String>): Unit = withContext(Dispatchers.IO) {
        val c = verbinden(z.basis + "/api/v2.1/repos/${r(repo)}/trash/revert-dirents/", "POST")
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        val werte = (pfade.map { "path=${enc(it)}" } + "commit_id=${enc(commit)}").joinToString("&")
        c.outputStream.use { it.write(werte.toByteArray()) }
        val o = JSONObject(lesen(c))
        val fehler = o.optJSONArray("failed")
        if (fehler != null && fehler.length() > 0) throw SeafileFehler(500, "${fehler.length()} nicht wiederhergestellt")
    }

    // Freigabelink: vorhandenen nehmen, sonst neu anlegen
    // Datei verschieben (anderer Ordner, auch andere Bibliothek)
    // Verschieben/Kopieren von Dateien UND Ordnern, auch in eine andere Bibliothek (Seafile hängt bei Gleichnamigem „(1)“ an)
    private suspend fun sammelAuftrag(art: String, repo: String, pfad: String, zielRepo: String, zielOrdner: String) {
        val p = pfad.trimEnd('/')
        postJson("/api/v2.1/repos/sync-batch-$art-item/", JSONObject().put("src_repo_id", r(repo)).put("src_parent_dir", p.substringBeforeLast('/').ifEmpty { "/" })
            .put("src_dirents", JSONArray().put(p.substringAfterLast('/'))).put("dst_repo_id", r(zielRepo)).put("dst_parent_dir", zielOrdner.ifEmpty { "/" }))
    }
    // Mehrere Einträge eines Ordners in EINER Anfrage (statt einer je Datei)
    suspend fun sammelMehrere(art: String, repo: String, eltern: String, namen: List<String>, zielRepo: String, zielOrdner: String) {
        postJson("/api/v2.1/repos/sync-batch-$art-item/", JSONObject().put("src_repo_id", r(repo)).put("src_parent_dir", eltern.ifEmpty { "/" })
            .put("src_dirents", JSONArray(namen)).put("dst_repo_id", r(zielRepo)).put("dst_parent_dir", zielOrdner.ifEmpty { "/" }))
    }
    suspend fun loeschenMehrere(repo: String, eltern: String, namen: List<String>) {
        post("/api2/repos/${r(repo)}/fileops/delete/?p=${enc(eltern.ifEmpty { "/" })}", mapOf("file_names" to namen.joinToString(":")))
    }
    override suspend fun verschieben(repo: String, pfad: String, zielRepo: String, zielOrdner: String) = sammelAuftrag("move", repo, pfad, zielRepo, zielOrdner)
    override suspend fun kopieren(repo: String, pfad: String, zielRepo: String, zielOrdner: String) = sammelAuftrag("copy", repo, pfad, zielRepo, zielOrdner)

    override suspend fun speicherplatz(): Platz? = runCatching {
        val o = JSONObject(get("/api2/account/info/"))
        Platz(o.optLong("usage"), o.optLong("total").takeIf { it > 0 })
    }.getOrNull()

    override suspend fun freigabeLink(repo: String, pfad: String): String {
        val vorhanden = runCatching { JSONArray(get("/api/v2.1/share-links/?repo_id=${r(repo)}&path=${enc(pfad)}")) }.getOrNull()
        vorhanden?.takeIf { it.length() > 0 }?.optJSONObject(0)?.optString("link")?.takeIf { it.isNotBlank() }?.let { return it }
        return JSONObject(postJson("/api/v2.1/share-links/", JSONObject().put("repo_id", repo).put("path", pfad))).getString("link")
    }
}

// Wo ein Seafile-Konto erreichbar ist und womit es sich anmeldet
interface SeafileZugang {
    val name: String
    val basis: String
    val token: String?
}

// Hauptkonto: Konto.kt (Heimnetz/Tailscale-Wahl beim Start)
object HauptZugang : SeafileZugang {
    override val name get() = "Seafile"
    override val basis get() = Konto.basis
    override val token get() = Konto.token
}

// Weiteres Seafile-Konto: Heimnetz-Adresse (adresse) und Unterwegs-Adresse (extra „fern“); die erreichbare wird gemerkt (5 Minuten)
class FremdSeafileZugang(private val k: FremdKonto) : SeafileZugang {
    override val name get() = k.name
    override val token get() = Konten.geheim(k.id)
    @Volatile private var gewaehlt: String? = null
    @Volatile private var bis = 0L
    override val basis: String get() {
        gewaehlt?.takeIf { System.currentTimeMillis() < bis }?.let { return it }
        val kandidaten = listOfNotNull(k.adresse.ifBlank { null }, k.extra["fern"]?.ifBlank { null }).map { it.trimEnd('/') }
        // Auf dem Hauptfaden (Vorschau-Adressen beim Zeichnen) nicht ins Netz – dann die zuletzt gewählte oder die Unterwegs-Adresse
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return gewaehlt ?: kandidaten.lastOrNull() ?: ""
        val ok = kandidaten.firstOrNull { pingen(it, if (it == kandidaten.first()) 1500 else 6000) } ?: kandidaten.lastOrNull() ?: ""
        gewaehlt = ok; bis = System.currentTimeMillis() + 5 * 60_000
        return ok
    }
    private fun pingen(adresse: String, ms: Int) = runCatching {
        (java.net.URL("$adresse/api2/ping/").openConnection() as HttpURLConnection).run {
            connectTimeout = ms; readTimeout = ms
            responseCode == 200 && inputStream.bufferedReader().use { it.readText() }.contains("pong")
        }
    }.getOrDefault(false)
}

val Seafile = SeafileSpeicher(HauptZugang)


// ── Api: eine Tür für alle Anbieter – die Bibliothek entscheidet, welcher Speicher antwortet ──
// Die Aufrufer (Dateien, Fotos, Musik, Videos, Sammlungen, Offline …) bleiben dadurch unverändert.
object Api {
    private fun s(repo: String) = Speicherorte.fuer(repo)
    fun kann(repo: String): Faehigkeiten = runCatching { s(repo).kann }.getOrDefault(Faehigkeiten())
    fun anbieter(repo: String): Anbieter? = runCatching { s(repo).anbieter }.getOrNull()

    // Seafile-Eigenes: Anmeldung am Hauptkonto, Netzwahl, „Meine Bibliothek“, verschlüsselte Bibliotheken
    suspend fun erreichbar(basis: String, msTimeout: Int) = Seafile.erreichbar(basis, msTimeout)
    suspend fun anmelden(basis: String, benutzer: String, kennwort: String, code: String?) = Seafile.anmelden(basis, benutzer, kennwort, code)
    // „Heimat“ für eigene Daten (Musik-Nutzerdaten, Foto-Favoriten …): Seafiles „Meine Bibliothek“, ohne Seafile die erste weitere Ablage
    // Einmal gewählt bleibt die Heimat fest (sonst „verschwänden“ Favoriten & Co. beim Wechsel der Standard-Cloud).
    // Neu: zuerst die Standard-Cloud des Nutzers – Seafile nur noch, wenn sie Standard ist oder keine andere passt.
    suspend fun standardBibliothek(): String {
        Merker.text("heimat-repo", "").takeIf { it.isNotBlank() && runCatching { s(it) }.isSuccess }?.let { return it }
        val std = Clouds.standard()
        // wer die App schon vor Runde 12 hatte, behält die bisherige Heimat (dort liegen seine Favoriten, Playlists …)
        val repo = if (Merker.text("heimat-wie-bisher", "") != "1" && std != null && !std.haupt && std.anbieter != Anbieter.HANDY)
            runCatching { Clouds.speicher(std.id).bibliotheken().firstOrNull { !it.nurLesen }?.id }.getOrNull() ?: alteHeimat()
        else alteHeimat()
        Merker.setzen("heimat-repo", repo)
        return repo
    }
    private suspend fun alteHeimat(): String =
        if (Konto.angemeldet) Seafile.standardBibliothek()
        else Speicherorte.alle().filter { it !== Seafile && it.anbieter != Anbieter.HANDY }.sortedBy { it.anbieter.ordinal }
            .firstNotNullOfOrNull { s -> runCatching { s.bibliotheken().firstOrNull() }.getOrNull()?.id } ?: throw NichtMoeglich("Kein Speicher verbunden")
    suspend fun entsperren(repo: String, kennwort: String) =
        (s(repo) as? SeafileSpeicher ?: throw NichtMoeglich("Nur Seafile kennt verschlüsselte Bibliotheken")).entsperren(repo, kennwort)
    // Neue Bibliothek in einer Seafile-Cloud (Vorgabe: Hauptkonto)
    suspend fun bibliothekNeu(name: String, cloud: String = Clouds.HAUPT): String = Clouds.speicher(cloud).bibliothekNeu(name)

    // Alle Ablagen aller verbundenen Clouds (für Auswahllisten in Fotos, Musik, Suche …), gleichzeitig geladen.
    // Fällt eine Cloud aus, fehlen nur ihre Ablagen; ein Fehler geht nur an den Aufrufer, wenn gar nichts kam.
    // Die Startseite zeigt die Zustände je Cloud selbst (Clouds.stand) – dort verschwindet nichts still.
    suspend fun bibliotheken(): List<Bibliothek> = kotlinx.coroutines.coroutineScope {
        val ergebnisse = Clouds.liste().map { c -> async { runCatching { Clouds.speicher(c.id).bibliotheken() } } }.awaitAll()
        val ok = ergebnisse.mapNotNull { it.getOrNull() }.flatten()
        if (ok.isEmpty()) ergebnisse.firstNotNullOfOrNull { it.exceptionOrNull() }?.let { throw it }
        ok.sortedBy { it.name.lowercase() }.also { Zwischenspeicher.bibliotheken = it }
    }

    // Lesen darf bei kurzen Aussetzern (Zeitüberschreitung, Verbindung weg, 429/5xx) still zweimal wiederholen
    // Kein Verbindungsaufbau binnen der Frist = Server weg (VPN aus, falsches Netz) – Wiederholen kostet nur Zeit
    fun unerreichbar(e: Throwable): Boolean = generateSequence(e) { it.cause }.any { x ->
        x is java.net.NoRouteToHostException || x is java.net.UnknownHostException ||
            (x is java.net.SocketTimeoutException && x.message?.contains("connect", ignoreCase = true) == true)
    }
    private fun voruebergehend(e: Throwable): Boolean = !unerreichbar(e) && generateSequence(e) { it.cause }.any { x ->
        x is java.net.SocketTimeoutException || x is java.net.ConnectException ||
            x is javax.net.ssl.SSLException || x is java.io.EOFException || (x is SeafileFehler && (x.code == 429 || x.code in 500..599))
    }
    private suspend fun <T> nochmal(was: suspend () -> T): T {
        var warte = 600L
        repeat(2) { try { return was() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { if (!voruebergehend(e)) throw e }
            kotlinx.coroutines.delay(warte); warte *= 2 }
        return was()
    }

    suspend fun ordner(repo: String, pfad: String): List<Eintrag> = nochmal { s(repo).ordner(repo, pfad) }
    suspend fun ordnerMitKennung(repo: String, pfad: String, alteKennung: String? = null): OrdnerStand = nochmal { s(repo).ordnerMitKennung(repo, pfad, alteKennung) }
    suspend fun loeschen(repo: String, pfad: String) = s(repo).loeschen(repo, pfad)
    suspend fun ordnerAnlegen(repo: String, pfad: String) = s(repo).ordnerAnlegen(repo, pfad)
    suspend fun ordnerNeu(repo: String, pfad: String) = s(repo).ordnerNeu(repo, pfad)
    suspend fun bytesLaden(repo: String, pfad: String): ByteArray = nochmal { s(repo).bytesLaden(repo, pfad) }
    suspend fun umbenennen(repo: String, pfad: String, neuerName: String) = s(repo).umbenennen(repo, pfad, neuerName)
    suspend fun downloadLink(repo: String, pfad: String): String = nochmal { s(repo).downloadLink(repo, pfad) }
    suspend fun herunterladen(repo: String, pfad: String, ziel: File, fortschritt: (Long, Long) -> Unit = { _, _ -> }) =
        s(repo).herunterladen(repo, pfad, ziel, fortschritt)
    suspend fun hochladen(repo: String, ordner: String, name: String, groesse: Long, daten: () -> InputStream,
                          ersetzen: Boolean = false, ueberschreiben: Boolean = false, fortschritt: (Long, Long) -> Unit): String =
        s(repo).hochladen(repo, ordner, name, groesse, daten, ersetzen, ueberschreiben, fortschritt)

    // ── Gemeinsame Daten in .sortaurus (Alben, Sammlungen, Favoriten, Playlists …) ──
    // Vor dem Überschreiben bleibt die vorige Fassung als <name>.bak liegen. Trägt die Datei ein neueres Format, als diese App kennt
    // (eine neuere Sortaurus-Fassung hat sie geschrieben), wird NICHT überschrieben – sonst gingen deren Angaben verloren.
    const val FORMAT = 1
    suspend fun datenSpeichern(repo: String, ordner: String, name: String, inhalt: ByteArray) {
        val neu = runCatching { JSONObject(String(inhalt)).apply { if (!has("format")) put("format", FORMAT) }.toString(1).toByteArray() }.getOrDefault(inhalt)
        val alt = runCatching { bytesLaden(repo, ordner.trimEnd('/') + "/" + name) }.getOrNull()
        if (alt != null) {
            val format = runCatching { JSONObject(String(alt)).optInt("format", 0) }.getOrDefault(0)
            if (format > FORMAT) throw NichtMoeglich("„$name“ stammt von einer neueren Sortaurus-Fassung – bitte die App aktualisieren")
            if (!alt.contentEquals(neu)) runCatching { bytesSpeichern(repo, ordner, "$name.bak", alt) }
        }
        bytesSpeichern(repo, ordner, name, neu)
    }

    // Kleine Datei schreiben – vorhandene wird ersetzt (wo es einen Verlauf gibt, bleibt die alte Fassung dort)
    suspend fun bytesSpeichern(repo: String, ordner: String, name: String, daten: ByteArray) {
        hochladen(repo, ordner, name, daten.size.toLong(), { daten.inputStream() }, ueberschreiben = true) { _, _ -> }
    }

    suspend fun suchen(b: Bibliothek, wort: String): List<Treffer> = s(b.id).suchen(b, wort)
    suspend fun papierkorb(repo: String): List<Geloescht> = s(repo).papierkorb(repo)
    suspend fun wiederherstellen(repo: String, commit: String, pfade: List<String>) = s(repo).wiederherstellen(repo, commit, pfade)
    suspend fun freigabeLink(repo: String, pfad: String): String = s(repo).freigabeLink(repo, pfad)
    fun vorschauAnfrage(repo: String, pfad: String, groesse: Int): Pair<String, Map<String, String>>? =
        runCatching { s(repo).vorschauAnfrage(repo, pfad, groesse) }.getOrNull()

    suspend fun speicherplatz(repo: String): Platz? = runCatching { s(repo).speicherplatz() }.getOrNull()

    // Verschieben: im selben Speicher direkt; zwischen zwei Anbietern über das Handy (kopieren → erst danach löschen)
    suspend fun verschieben(repo: String, pfad: String, zielRepo: String, zielOrdner: String, ordner: Boolean = false, stand: (String) -> Unit = {}) {
        val a = s(repo); val b = s(zielRepo)
        if (a === b) return a.verschieben(repo, pfad, zielRepo, zielOrdner)
        ueberHandy(repo, pfad, zielRepo, zielOrdner, ordner, stand)
        if (a is HandySpeicher) a.entfernen(repo, pfad) else a.loeschen(repo, pfad)
    }

    // Mehrere löschen: Handy-Dateien gebündelt (eine Rückfrage von Android), alles andere einzeln. Gibt die gelöschten zurück.
    suspend fun loeschenMehrere(l: List<Pair<String, String>>, je: (Int) -> Unit = {}): List<Pair<String, String>> {
        val ok = ArrayList<Pair<String, String>>()
        val (handy, rest) = l.partition { s(it.first) is HandySpeicher }
        handy.groupBy { s(it.first) as HandySpeicher }.forEach { (h, teil) -> h.loeschenMehrere(teil); ok += teil }
        // Seafile: je Ordner eine Sammelanfrage (Namen mit „:“ gehen einzeln – das ist dort das Trennzeichen)
        val (sf, einzeln) = rest.partition { s(it.first) is SeafileSpeicher && !it.second.substringAfterLast('/').contains(':') }
        sf.groupBy { it.first to it.second.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" } }.forEach { (k, teil) ->
            val sp = s(k.first) as SeafileSpeicher
            if (teil.size == 1) sp.loeschen(teil[0].first, teil[0].second)
            else runCatching { sp.loeschenMehrere(k.first, k.second, teil.map { it.second.trimEnd('/').substringAfterLast('/') }) }
                .getOrElse { teil.forEach { x -> sp.loeschen(x.first, x.second) } }
            ok += teil; je(ok.size)
        }
        for (x in einzeln) { s(x.first).loeschen(x.first, x.second); ok += x; je(ok.size) }
        return ok
    }

    // Kopieren: beim Anbieter selbst, wenn er es kann; sonst (oder zwischen zwei Anbietern) über das Handy
    suspend fun kopieren(repo: String, pfad: String, zielRepo: String, zielOrdner: String, ordner: Boolean = false, stand: (String) -> Unit = {}) {
        val a = s(repo); val b = s(zielRepo)
        if (a === b) {
            try { return a.kopieren(repo, pfad, zielRepo, zielOrdner) } catch (_: NichtMoeglich) { }
        }
        ueberHandy(repo, pfad, zielRepo, zielOrdner, ordner, stand)
    }

    // Datei: laden → hochladen. Ordner: anlegen und Inhalt einzeln, rekursiv.
    private suspend fun ueberHandy(repo: String, pfad: String, zielRepo: String, zielOrdner: String, istOrdner: Boolean, stand: (String) -> Unit) {
        val name = pfad.trimEnd('/').substringAfterLast('/')
        if (istOrdner) {
            val neu = zielOrdner.trimEnd('/') + "/" + name
            s(zielRepo).ordnerAnlegen(zielRepo, neu)
            for (e in this.ordner(repo, pfad)) ueberHandy(repo, pfad.trimEnd('/') + "/" + e.name, zielRepo, neu, e.ordner, stand)
            return
        }
        stand(name)
        val zwischen = File.createTempFile("umzug", null)
        try {
            s(repo).herunterladen(repo, pfad, zwischen) { _, _ -> }
            s(zielRepo).hochladen(zielRepo, zielOrdner, name, zwischen.length(), { zwischen.inputStream() }, false, false) { _, _ -> }
        } finally { zwischen.delete() }
    }
}
