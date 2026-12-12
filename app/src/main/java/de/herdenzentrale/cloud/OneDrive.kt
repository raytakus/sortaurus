package de.herdenzentrale.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream

// ── Microsoft OneDrive (Microsoft Graph) ──
// Privat- und Arbeitskonten. Lesen über die vorab angemeldeten Download-Adressen von Graph (mit Range) – ohne Durchreiche.
// Vorschaubilder von OneDrive; Gelöschtes landet im OneDrive-Papierkorb (Wiederherstellen dort im Web).

object OneDriveKonto {
    fun anbieter() = OAuthAnbieter("Microsoft", "https://login.microsoftonline.com/common/oauth2/v2.0/authorize",
        "https://login.microsoftonline.com/common/oauth2/v2.0/token", BuildConfig.MICROSOFT_CLIENT_ID, "Files.ReadWrite offline_access User.Read",
        mapOf("prompt" to "select_account"))
    val verfuegbar get() = BuildConfig.MICROSOFT_CLIENT_ID.isNotBlank()
}

class OneDriveSpeicher(private val k: FremdKonto) : Speicher {
    override val anbieter = Anbieter.ONEDRIVE
    override val kann = Faehigkeiten(vorschau = true, freigabe = true, verlauf = true, bereich = true)
    private val zugang = Zugang(k, OneDriveKonto.anbieter())
    private val repo = "${k.id}${Speicherorte.TRENNER}root"
    private val G = "https://graph.microsoft.com/v1.0/me/drive"
    private val json = "application/json".toMediaType()

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    // Element per Pfad: /root:/Ordner/Datei.jpg:  (Wurzel: /root)
    private fun element(pfad: String, nach: String = ""): String {
        val p = pfad.trim('/')
        return if (p.isEmpty()) "$G/root$nach" else "$G/root:/" + p.split('/').joinToString("/") { enc(it) } + ":" + nach
    }
    private fun anfrage(url: String) = Request.Builder().url(url).header("Authorization", "Bearer ${zugang.jetzt()}")
    private fun pruefen(r: Response, was: String): Response {
        if (r.code == 409) { r.close(); throw SeafileFehler(409, "„$was“ gibt es schon") }
        if (r.code == 507) { r.close(); throw java.io.IOException("OneDrive ist voll") }
        return Netz.pruefen(r, was)
    }
    private fun ausfuehren(r: Request, was: String) = pruefen(Netz.client.newCall(r).execute(), was)
    private fun jsonVon(r: Request, was: String) = ausfuehren(r, was).use { JSONObject(it.body!!.string().ifBlank { "{}" }) }

    override suspend fun kontoName(): String? = withContext(Dispatchers.IO) {
        jsonVon(anfrage("https://graph.microsoft.com/v1.0/me?\$select=mail,userPrincipalName").get().build(), "Konto")
            .let { it.optString("mail").ifBlank { it.optString("userPrincipalName") }.ifBlank { null } }
    }

    override suspend fun bibliotheken(): List<Bibliothek> = withContext(Dispatchers.IO) {
        val d = runCatching { jsonVon(anfrage(G).get().build(), "OneDrive") }.getOrNull()
        listOf(Bibliothek(repo, k.name, false, d?.optJSONObject("quota")?.optLong("used") ?: 0, 0, false, false))
    }

    private val ISO = ThreadLocal.withInitial { java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") } }

    override suspend fun ordner(repo: String, pfad: String): List<Eintrag> = withContext(Dispatchers.IO) {
        val aus = ArrayList<Eintrag>()
        var url: String? = element(pfad, "/children") + "?\$top=999&\$select=name,size,lastModifiedDateTime,folder,file,eTag,cTag,id"
        while (url != null) {
            val o = jsonVon(anfrage(url).get().build(), pfad.substringAfterLast('/').ifEmpty { "Ordner" })
            val a = o.optJSONArray("value")
            for (i in 0 until (a?.length() ?: 0)) {
                val e = a!!.getJSONObject(i)
                val ordner = e.has("folder")
                aus += Eintrag(e.optString("name"), ordner, if (ordner) 0 else e.optLong("size"),
                    runCatching { ISO.get()!!.parse(e.optString("lastModifiedDateTime").take(19))!!.time / 1000 }.getOrDefault(0),
                    e.optString("cTag").ifEmpty { e.optString("eTag") })
            }
            url = o.optString("@odata.nextLink").ifEmpty { null }
        }
        aus.sortedWith(compareBy<Eintrag>({ !it.ordner }, { it.name.lowercase() }))
    }

    override suspend fun loeschen(repo: String, pfad: String) = withContext(Dispatchers.IO) { ausfuehren(anfrage(element(pfad)).delete().build(), pfad.substringAfterLast('/')).close() }

    private fun neuerOrdner(pfad: String, scheitern: Boolean) {
        val eltern = pfad.trim('/').substringBeforeLast('/', "")
        val body = JSONObject().put("name", pfad.trim('/').substringAfterLast('/')).put("folder", JSONObject())
            .put("@microsoft.graph.conflictBehavior", if (scheitern) "fail" else "replace")
        ausfuehren(anfrage(element(eltern, "/children")).post(body.toString().toRequestBody(json)).build(), pfad.substringAfterLast('/')).close()
    }

    override suspend fun ordnerAnlegen(repo: String, pfad: String) = withContext(Dispatchers.IO) {
        var p = ""
        for (teil in pfad.split('/').filter { it.isNotEmpty() }) {
            p += "/$teil"
            val da = Netz.client.newCall(anfrage(element(p)).get().build()).execute().use { it.isSuccessful }
            if (!da) neuerOrdner(p, false)
        }
    }

    override suspend fun ordnerNeu(repo: String, pfad: String) = withContext(Dispatchers.IO) { neuerOrdner(pfad, true) }

    override suspend fun bytesLaden(repo: String, pfad: String): ByteArray = withContext(Dispatchers.IO) {
        ausfuehren(anfrage(element(pfad, "/content")).get().build(), pfad.substringAfterLast('/')).use { it.body!!.bytes() }
    }

    private fun aendern(pfad: String, body: JSONObject, was: String) =
        ausfuehren(anfrage(element(pfad)).patch(body.put("@microsoft.graph.conflictBehavior", "fail").toString().toRequestBody(json)).build(), was).close()

    override suspend fun umbenennen(repo: String, pfad: String, neuerName: String) = withContext(Dispatchers.IO) { aendern(pfad, JSONObject().put("name", neuerName), neuerName) }

    override suspend fun verschieben(repo: String, pfad: String, zielRepo: String, zielOrdner: String) = withContext(Dispatchers.IO) {
        aendern(pfad, JSONObject().put("parentReference", JSONObject().put("path", "/drive/root:" + "/" + zielOrdner.trim('/'))), pfad.substringAfterLast('/'))
    }

    override suspend fun speicherplatz(): Platz? = withContext(Dispatchers.IO) {
        runCatching { jsonVon(anfrage(G).get().build(), "OneDrive") }.getOrNull()?.optJSONObject("quota")?.let { q ->
            Platz(q.optLong("used"), q.optLong("total").takeIf { it > 0 })
        }
    }

    // Vorab angemeldete Adresse (gilt etwa eine Stunde) – merken 45 Minuten
    private val links = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()
    override suspend fun downloadLink(repo: String, pfad: String): String = withContext(Dispatchers.IO) {
        links[pfad]?.takeIf { System.currentTimeMillis() < it.second }?.first
            ?: jsonVon(anfrage(element(pfad) + "?select=id,@microsoft.graph.downloadUrl").get().build(), pfad.substringAfterLast('/'))
                .getString("@microsoft.graph.downloadUrl").also { links[pfad] = it to System.currentTimeMillis() + 45 * 60_000L }
    }

    override fun strom(repo: String, pfad: String, von: Long, bis: Long?): Strom {
        val adresse = kotlinx.coroutines.runBlocking { downloadLink(repo, pfad) }
        val b = Request.Builder().url(adresse).get()
        if (von > 0 || bis != null) b.header("Range", "bytes=$von-${bis ?: ""}")
        val r = Netz.pruefen(Netz.client.newCall(b.build()).execute(), pfad.substringAfterLast('/'))
        val laenge = r.body!!.contentLength()
        return Strom(r.body!!.byteStream(), von, laenge, r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: laenge, r.header("Content-Type"))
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

    // Bis 4 MB direkt, sonst Upload-Sitzung in Stücken zu 10 MB (Vielfaches von 320 KiB, wie Graph es will)
    override suspend fun hochladen(repo: String, ordner: String, name: String, groesse: Long, daten: () -> InputStream,
                                   ersetzen: Boolean, ueberschreiben: Boolean, fortschritt: (Long, Long) -> Unit): String = withContext(Dispatchers.IO) {
        val ziel = ordner.trimEnd('/') + "/" + name
        val konflikt = if (ersetzen || ueberschreiben) "replace" else "rename"
        val o: JSONObject = if (groesse in 0..4L * 1024 * 1024) {
            val b = daten().use { it.readBytes() }; fortschritt(b.size.toLong(), b.size.toLong())
            jsonVon(anfrage(element(ziel, "/content") + "?@microsoft.graph.conflictBehavior=$konflikt").put(b.toRequestBody("application/octet-stream".toMediaType())).build(), name)
        } else {
            val sitzung = jsonVon(anfrage(element(ziel, "/createUploadSession")).post(JSONObject().put("item", JSONObject().put("@microsoft.graph.conflictBehavior", konflikt))
                .toString().toRequestBody(json)).build(), name).getString("uploadUrl")
            val stueck = 32 * 320 * 1024
            val puffer = ByteArray(stueck)
            var summe = 0L; var letzte = JSONObject()
            daten().use { ein ->
                while (true) {
                    var n = 0; while (n < stueck) { val r = ein.read(puffer, n, stueck - n); if (r < 0) break; n += r }
                    if (n == 0) break
                    val gesamt = if (groesse >= 0) groesse else "*"
                    val r = Netz.client.newCall(Request.Builder().url(sitzung).put(puffer.copyOf(n).toRequestBody("application/octet-stream".toMediaType()))
                        .header("Content-Range", "bytes $summe-${summe + n - 1}/$gesamt").build()).execute()
                    letzte = pruefen(r, name).use { JSONObject(it.body!!.string().ifBlank { "{}" }) }
                    summe += n; fortschritt(summe, groesse)
                    if (n < stueck) break
                }
            }
            letzte
        }
        o.optString("name").ifEmpty { name }
    }

    override fun vorschauAnfrage(repo: String, pfad: String, groesse: Int): Pair<String, Map<String, String>>? = Durchreiche.vorschau(repo, pfad, groesse) to emptyMap()

    override fun vorschauLaden(repo: String, pfad: String, groesse: Int): ByteArray? =
        Netz.client.newCall(anfrage(element(pfad, "/thumbnails/0/c${groesse}x$groesse/content")).get().build()).execute().use { if (it.isSuccessful) it.body!!.bytes() else null }

    override suspend fun freigabeLink(repo: String, pfad: String): String = withContext(Dispatchers.IO) {
        jsonVon(anfrage(element(pfad, "/createLink")).post(JSONObject().put("type", "view").put("scope", "anonymous").toString().toRequestBody(json)).build(), "Freigabe")
            .getJSONObject("link").getString("webUrl")
    }
}
