package de.herdenzentrale.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream

// ── Dropbox (API v2) ──
// Eine Ablage je Konto („<Konto>~root“). Lesen über vorab angemeldete Kurzzeit-Links (4 Stunden, mit Range) – ohne Durchreiche.
// Vorschaubilder kommen von Dropbox. Große Dateien (über 140 MB) in Stücken (Upload-Sitzung).

object DropboxKonto {
    fun anbieter() = OAuthAnbieter("Dropbox", "https://www.dropbox.com/oauth2/authorize", "https://api.dropboxapi.com/oauth2/token",
        BuildConfig.DROPBOX_APP_KEY, "", mapOf("token_access_type" to "offline", "force_reauthentication" to "true"))
    val verfuegbar get() = BuildConfig.DROPBOX_APP_KEY.isNotBlank()
}

class DropboxSpeicher(private val k: FremdKonto) : Speicher {
    override val anbieter = Anbieter.DROPBOX
    override val kann = Faehigkeiten(vorschau = true, freigabe = true, verlauf = true, bereich = true)
    private val zugang = Zugang(k, DropboxKonto.anbieter())
    private val repo = "${k.id}${Speicherorte.TRENNER}root"
    private val API = "https://api.dropboxapi.com/2"
    private val INHALT = "https://content.dropboxapi.com/2"
    private val json = "application/json".toMediaType()

    private fun p(pfad: String) = pfad.trim('/').let { if (it.isEmpty()) "" else "/$it" }

    // arg = null: Endpunkt ohne Angaben (Dropbox will dann wörtlich „null“)
    private fun rpc(endpunkt: String, arg: JSONObject?, was: String): JSONObject {
        val r = Netz.client.newCall(Request.Builder().url("$API/$endpunkt").header("Authorization", "Bearer ${zugang.jetzt()}")
            .post((arg?.toString() ?: "null").toRequestBody(json)).build()).execute()
        return r.use { pruefen(it, was); JSONObject(it.body!!.string().ifBlank { "{}" }) }
    }

    // Dropbox meldet „gibt es nicht“ als 409 mit „…not_found…“
    private fun pruefen(r: Response, was: String) {
        if (r.code == 409) {
            val text = r.peekBody(4096).string()
            if (text.contains("not_found")) throw FileNotFoundException("$was nicht gefunden")
            if (text.contains("conflict")) throw SeafileFehler(409, "„$was“ gibt es schon")
            throw SeafileFehler(409, "$was: ${runCatching { JSONObject(text).optString("error_summary") }.getOrDefault("Fehler")}")
        }
        if (r.code == 507 || r.peekBody(4096).string().contains("insufficient_space")) throw java.io.IOException("Dropbox ist voll")
        if (!r.isSuccessful) Netz.pruefen(r, was)
    }

    override suspend fun kontoName(): String? = withContext(Dispatchers.IO) { rpc("users/get_current_account", null, "Konto").optString("email").ifBlank { null } }

    override suspend fun bibliotheken(): List<Bibliothek> = withContext(Dispatchers.IO) {
        val belegt = runCatching { rpc("users/get_space_usage", null, "Speicher").optLong("used") }.getOrDefault(0)
        listOf(Bibliothek(repo, k.name, false, belegt, 0, false, false))
    }

    private val ISO = ThreadLocal.withInitial { java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") } }

    override suspend fun ordner(repo: String, pfad: String): List<Eintrag> = withContext(Dispatchers.IO) {
        val aus = ArrayList<Eintrag>()
        var o = rpc("files/list_folder", JSONObject().put("path", p(pfad)).put("limit", 2000), pfad.substringAfterLast('/').ifEmpty { "Ordner" })
        while (true) {
            val a = o.optJSONArray("entries") ?: JSONArray()
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i)
                val ordner = e.optString(".tag") == "folder"
                aus += Eintrag(e.optString("name"), ordner, e.optLong("size"),
                    runCatching { ISO.get()!!.parse(e.optString("server_modified").take(19))!!.time / 1000 }.getOrDefault(0), e.optString("rev").ifEmpty { e.optString("id") })
            }
            if (!o.optBoolean("has_more")) break
            o = rpc("files/list_folder/continue", JSONObject().put("cursor", o.getString("cursor")), "Ordner")
        }
        aus.sortedWith(compareBy<Eintrag>({ !it.ordner }, { it.name.lowercase() }))
    }

    override suspend fun loeschen(repo: String, pfad: String) = withContext(Dispatchers.IO) { rpc("files/delete_v2", JSONObject().put("path", p(pfad)), pfad.substringAfterLast('/')); Unit }

    override suspend fun ordnerAnlegen(repo: String, pfad: String) = withContext(Dispatchers.IO) {
        if (p(pfad).isEmpty()) return@withContext
        runCatching { rpc("files/create_folder_v2", JSONObject().put("path", p(pfad)).put("autorename", false), pfad.substringAfterLast('/')) }   // gibt es schon: gut
        Unit
    }

    override suspend fun ordnerNeu(repo: String, pfad: String) = withContext(Dispatchers.IO) {
        rpc("files/create_folder_v2", JSONObject().put("path", p(pfad)).put("autorename", false), pfad.substringAfterLast('/')); Unit
    }

    private fun inhaltAnfrage(endpunkt: String, arg: JSONObject) = Request.Builder().url("$INHALT/$endpunkt")
        .header("Authorization", "Bearer ${zugang.jetzt()}").header("Dropbox-API-Arg", arg.toString().replace(Regex("[\\u007f-\\uffff]")) { "\\u%04x".format(it.value[0].code) })

    override suspend fun bytesLaden(repo: String, pfad: String): ByteArray = withContext(Dispatchers.IO) {
        Netz.client.newCall(inhaltAnfrage("files/download", JSONObject().put("path", p(pfad))).post(ByteArray(0).toRequestBody(null)).build()).execute()
            .use { pruefen(it, pfad.substringAfterLast('/')); it.body!!.bytes() }
    }

    override suspend fun umbenennen(repo: String, pfad: String, neuerName: String) = withContext(Dispatchers.IO) {
        rpc("files/move_v2", JSONObject().put("from_path", p(pfad)).put("to_path", p(pfad).substringBeforeLast('/') + "/" + neuerName).put("autorename", false), neuerName); Unit
    }

    override suspend fun verschieben(repo: String, pfad: String, zielRepo: String, zielOrdner: String) = withContext(Dispatchers.IO) {
        rpc("files/move_v2", JSONObject().put("from_path", p(pfad)).put("to_path", p(zielOrdner) + "/" + pfad.substringAfterLast('/')).put("autorename", false),
            pfad.substringAfterLast('/')); Unit
    }

    override suspend fun kopieren(repo: String, pfad: String, zielRepo: String, zielOrdner: String) = withContext(Dispatchers.IO) {
        rpc("files/copy_v2", JSONObject().put("from_path", p(pfad)).put("to_path", p(zielOrdner) + "/" + pfad.substringAfterLast('/')).put("autorename", true),
            pfad.substringAfterLast('/')); Unit
    }

    override suspend fun speicherplatz(): Platz? = withContext(Dispatchers.IO) {
        runCatching { rpc("users/get_space_usage", null, "Speicher") }.getOrNull()?.let { o ->
            Platz(o.optLong("used"), o.optJSONObject("allocation")?.optLong("allocated")?.takeIf { it > 0 })
        }
    }

    // Kurzzeit-Link (4 h) – Player und Bilder lesen direkt; wir merken ihn 3 h
    private val links = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()
    override suspend fun downloadLink(repo: String, pfad: String): String = withContext(Dispatchers.IO) {
        links[pfad]?.takeIf { System.currentTimeMillis() < it.second }?.first
            ?: rpc("files/get_temporary_link", JSONObject().put("path", p(pfad)), pfad.substringAfterLast('/')).getString("link")
                .also { links[pfad] = it to System.currentTimeMillis() + 3 * 3600_000L }
    }

    override fun strom(repo: String, pfad: String, von: Long, bis: Long?): Strom {
        val b = inhaltAnfrage("files/download", JSONObject().put("path", p(pfad))).post(ByteArray(0).toRequestBody(null))
        if (von > 0 || bis != null) b.header("Range", "bytes=$von-${bis ?: ""}")
        val r = Netz.client.newCall(b.build()).execute()
        pruefen(r, pfad.substringAfterLast('/'))
        val laenge = r.body!!.contentLength()
        return Strom(r.body!!.byteStream(), von, laenge, r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: laenge, null)
    }

    override suspend fun herunterladen(repo: String, pfad: String, ziel: File, fortschritt: (Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        val s = strom(repo, pfad, 0, null)
        ziel.parentFile?.mkdirs()
        val teil = File(ziel.path + ".teil")
        s.daten.use { ein -> teil.outputStream().use { aus ->
            val puffer = ByteArray(64 * 1024); var summe = 0L
            while (true) { val n = ein.read(puffer); if (n < 0) break; aus.write(puffer, 0, n); summe += n; fortschritt(summe, s.gesamt) }
        } }
        if (!teil.renameTo(ziel)) { teil.copyTo(ziel, overwrite = true); teil.delete() }
    }

    // Bis 140 MB in einem Stück, sonst Upload-Sitzung mit 64-MB-Stücken. „add“ + autorename = freier Name wie bei Seafile.
    override suspend fun hochladen(repo: String, ordner: String, name: String, groesse: Long, daten: () -> InputStream,
                                   ersetzen: Boolean, ueberschreiben: Boolean, fortschritt: (Long, Long) -> Unit): String = withContext(Dispatchers.IO) {
        val ziel = p(ordner) + "/" + name
        val commit = JSONObject().put("path", ziel).put("mode", if (ersetzen || ueberschreiben) "overwrite" else "add").put("autorename", !(ersetzen || ueberschreiben)).put("mute", true)
        val oktett = "application/octet-stream".toMediaType()
        val antwort: JSONObject = if (groesse in 0..140L * 1024 * 1024) {
            Netz.client.newCall(inhaltAnfrage("files/upload", commit).post(Netz.strom(daten, groesse, fortschritt = fortschritt)).build()).execute()
                .use { pruefen(it, name); JSONObject(it.body!!.string()) }
        } else daten().use { ein ->
            val stueck = 64 * 1024 * 1024
            val puffer = ByteArray(stueck)
            fun lies(): Int { var n = 0; while (n < stueck) { val r = ein.read(puffer, n, stueck - n); if (r < 0) break; n += r }; return n }
            var n = lies(); var summe = 0L
            val sitzung = Netz.client.newCall(inhaltAnfrage("files/upload_session/start", JSONObject().put("close", false)).post(puffer.copyOf(n).toRequestBody(oktett)).build())
                .execute().use { pruefen(it, name); JSONObject(it.body!!.string()).getString("session_id") }
            summe += n; fortschritt(summe, groesse)
            while (true) {
                n = lies(); if (n == 0) break
                Netz.client.newCall(inhaltAnfrage("files/upload_session/append_v2", JSONObject().put("cursor", JSONObject().put("session_id", sitzung).put("offset", summe)))
                    .post(puffer.copyOf(n).toRequestBody(oktett)).build()).execute().use { pruefen(it, name) }
                summe += n; fortschritt(summe, groesse)
            }
            Netz.client.newCall(inhaltAnfrage("files/upload_session/finish", JSONObject().put("cursor", JSONObject().put("session_id", sitzung).put("offset", summe)).put("commit", commit))
                .post(ByteArray(0).toRequestBody(oktett)).build()).execute().use { pruefen(it, name); JSONObject(it.body!!.string()) }
        }
        antwort.optString("name").ifEmpty { name }
    }

    override fun vorschauAnfrage(repo: String, pfad: String, groesse: Int): Pair<String, Map<String, String>>? {
        return Durchreiche.vorschau(repo, pfad, groesse) to emptyMap()
    }

    override fun vorschauLaden(repo: String, pfad: String, groesse: Int): ByteArray? {
        val stufe = listOf(64 to "w64h64", 128 to "w128h128", 256 to "w256h256", 480 to "w480h320", 640 to "w640h480", 960 to "w960h640", 1024 to "w1024h768", 2048 to "w2048h1536")
            .firstOrNull { it.first >= groesse }?.second ?: "w2048h1536"
        val arg = JSONObject().put("resource", JSONObject().put(".tag", "path").put("path", p(pfad))).put("format", "jpeg").put("size", stufe).put("mode", "fitone_bestfit")
        return Netz.client.newCall(inhaltAnfrage("files/get_thumbnail_v2", arg).post(ByteArray(0).toRequestBody(null)).build()).execute()
            .use { if (it.isSuccessful) it.body!!.bytes() else null }
    }

    override suspend fun freigabeLink(repo: String, pfad: String): String = withContext(Dispatchers.IO) {
        runCatching { rpc("sharing/create_shared_link_with_settings", JSONObject().put("path", p(pfad)), "Freigabe").getString("url") }.getOrElse {
            rpc("sharing/list_shared_links", JSONObject().put("path", p(pfad)).put("direct_only", true), "Freigabe").getJSONArray("links").getJSONObject(0).getString("url")
        }
    }
}
