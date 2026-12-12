package de.herdenzentrale.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.source
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit

// ── WebDAV – und darauf aufbauend Nextcloud und ownCloud ──
// Reines WebDAV: Adresse, Benutzer, Passwort. Nextcloud/ownCloud: Server-Adresse; die Dateien liegen unter
// /remote.php/dav/files/<Benutzer>. Dazu deren Extras: Vorschaubilder, Freigabelinks (OCS), Papierkorb (Nextcloud),
// Ordner-ETag (ändert sich, sobald sich darunter etwas ändert → schnelles Neueinlesen wie bei Seafile).
// Lesen mit Anmeldung geht über die Durchreiche (Player und Bilder bekommen eine einfache Adresse).

// Kurz prüfen, ob ein Rechner antwortet (TCP-Verbindung zu Host:Port) – für die Wahl Heimnetz ↔ Server-Adresse
object Adresse {
    fun erreichbar(adresse: String, ms: Int): Boolean = runCatching {
        val u = java.net.URL(adresse)
        java.net.Socket().use { it.connect(java.net.InetSocketAddress(u.host, if (u.port > 0) u.port else u.defaultPort), ms) }
        true
    }.getOrDefault(false)
}

object Netz {
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).writeTimeout(120, TimeUnit.SECONDS)
            .followRedirects(true).build()
    }

    // Daten aus einer Quelle hochladen, ohne sie ganz in den Speicher zu holen
    fun strom(daten: () -> InputStream, groesse: Long, typ: String = "application/octet-stream", fortschritt: (Long, Long) -> Unit): RequestBody =
        object : RequestBody() {
            override fun contentType() = typ.toMediaType()
            override fun contentLength() = groesse
            override fun writeTo(sink: BufferedSink) {
                daten().use { ein ->
                    val puffer = ByteArray(64 * 1024); var summe = 0L
                    while (true) { val n = ein.read(puffer); if (n < 0) break; sink.write(puffer, 0, n); summe += n; fortschritt(summe, groesse) }
                }
            }
        }

    fun pruefen(r: Response, was: String): Response {
        if (r.isSuccessful) return r
        val code = r.code; r.close()
        throw when (code) {
            401 -> SeafileFehler(401, "Anmeldung abgelehnt – Passwort prüfen")
            403 -> SeafileFehler(403, "Keine Berechtigung")
            404 -> FileNotFoundException("$was nicht gefunden")
            507 -> IOException("Kein Platz mehr beim Anbieter")
            else -> SeafileFehler(code, "$was: Fehler $code")
        }
    }
}

class WebDavSpeicher(private val k: FremdKonto, private val passwort: () -> String?) : Speicher {
    override val anbieter = k.anbieter
    private val nextcloud = anbieter == Anbieter.NEXTCLOUD
    private val owncloud = anbieter == Anbieter.OWNCLOUD
    private val nc = nextcloud || owncloud
    override val kann = Faehigkeiten(vorschau = nc, papierkorb = nextcloud, freigabe = nc, suche = false, ordnerKennung = nc,
        bibliothekNeu = false, verlauf = nc, bereich = true)
    private val repo = "${k.id}${Speicherorte.TRENNER}root"
    // Server-Adresse – oder, wenn eingetragen und erreichbar, die schnellere im Heimnetz (5 Minuten gemerkt)
    @Volatile private var gewaehlt: String? = null
    @Volatile private var bis = 0L
    private val server: String get() {
        val fern = k.adresse.trimEnd('/')
        val heim = k.extra["heim"]?.trim()?.trimEnd('/')?.ifBlank { null } ?: return fern
        gewaehlt?.takeIf { System.currentTimeMillis() < bis }?.let { return it }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return gewaehlt ?: fern
        val ok = if (Adresse.erreichbar(heim, 1200)) heim else fern
        gewaehlt = ok; bis = System.currentTimeMillis() + 5 * 60_000
        return ok
    }
    // Wurzel der Dateien
    private val dav get() = if (nc) "$server/remote.php/dav/files/${enc(k.benutzer)}" else server

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private fun pfadAdresse(pfad: String) = pfad.split('/').filter { it.isNotEmpty() }.joinToString("/") { enc(it) }
    private fun url(pfad: String, ordner: Boolean = false) = "$dav/" + pfadAdresse(pfad) + (if (ordner && pfad.trim('/').isNotEmpty()) "/" else "")
    private fun anmeldung() = Credentials.basic(k.benutzer, passwort() ?: "", Charsets.UTF_8)
    private fun anfrage(adresse: String) = Request.Builder().url(adresse).header("Authorization", anmeldung()).header("User-Agent", Orte.AGENT)
    private fun ausfuehren(r: Request, was: String): Response = Netz.pruefen(Netz.client.newCall(r).execute(), was)

    // ── PROPFIND ──
    private class Element(val href: String, val ordner: Boolean, val groesse: Long, val geaendert: Long, val etag: String, val fileid: String,
                          val rechte: String, val belegt: Long, val frei: Long, val extra: Map<String, String>)

    private val PROPS = """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns" xmlns:nc="http://nextcloud.org/ns">
        <d:prop><d:getlastmodified/><d:getcontentlength/><d:resourcetype/><d:getetag/><oc:fileid/><oc:permissions/><oc:size/>
        <d:quota-used-bytes/><d:quota-available-bytes/></d:prop></d:propfind>"""

    private fun propfind(adresse: String, tiefe: String, body: String = PROPS): List<Element> {
        val r = ausfuehren(anfrage(adresse).header("Depth", tiefe).method("PROPFIND", body.toRequestBody("application/xml; charset=utf-8".toMediaType())).build(), "Ordner")
        return r.use { lesenXml(it.body!!.byteStream()) }
    }

    private val DATUM = ThreadLocal.withInitial { SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US) }

    private fun lesenXml(ein: InputStream): List<Element> {
        val p = android.util.Xml.newPullParser().apply { setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true); setInput(ein, null) }
        val aus = ArrayList<Element>()
        var href = ""; var ordner = false; var groesse = 0L; var geaendert = 0L; var etag = ""; var fileid = ""; var rechte = ""; var belegt = -1L; var frei = -1L
        var ok = true; var extra = HashMap<String, String>()
        var text = StringBuilder()
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> {
                    text = StringBuilder()
                    when (p.name) {
                        "response" -> { href = ""; ordner = false; groesse = 0; geaendert = 0; etag = ""; fileid = ""; rechte = ""; belegt = -1; frei = -1; extra = HashMap() }
                        "propstat" -> ok = true
                        "collection" -> ordner = true
                    }
                }
                XmlPullParser.TEXT -> text.append(p.text)
                XmlPullParser.END_TAG -> {
                    val t = text.toString().trim()
                    when (p.name) {
                        "href" -> href = t
                        "status" -> ok = t.contains(" 200 ")
                        "getcontentlength" -> if (ok) groesse = t.toLongOrNull() ?: groesse
                        "size" -> if (ok && groesse == 0L) groesse = t.toLongOrNull() ?: 0L
                        "getlastmodified" -> if (ok) geaendert = runCatching { DATUM.get()!!.parse(t)!!.time / 1000 }.getOrDefault(0L)
                        "getetag" -> if (ok) etag = t.trim('"')
                        "fileid" -> if (ok) fileid = t
                        "permissions" -> if (ok) rechte = t
                        "quota-used-bytes" -> if (ok) belegt = t.toLongOrNull() ?: -1
                        "quota-available-bytes" -> if (ok) frei = t.toLongOrNull() ?: -1
                        "trashbin-filename", "trashbin-original-location", "trashbin-deletion-time" -> if (ok) extra[p.name] = t
                        "response" -> aus += Element(href, ordner, groesse, geaendert, etag, fileid, rechte, belegt, frei, extra)
                    }
                    text = StringBuilder()
                }
            }
        }
        return aus
    }

    private fun name(href: String) = URLDecoder.decode(href.trimEnd('/').substringAfterLast('/').replace("+", "%2B"), "UTF-8")

    // Ohne den Ordner selbst (steht meist, aber nicht immer, an erster Stelle). href ist ein Pfad („/remote.php/…“) oder eine volle Adresse.
    private fun hrefPfad(h: String): String {
        val roh = if (h.startsWith("http")) java.net.URI(h).rawPath ?: h else h
        return URLDecoder.decode(roh.replace("+", "%2B"), "UTF-8").trimEnd('/')
    }
    private fun eintraege(liste: List<Element>, adresse: String): List<Eintrag> = liste.filter { hrefPfad(it.href) != hrefPfad(adresse)     }.map {
        Eintrag(name(it.href), it.ordner, if (it.ordner) 0 else it.groesse, it.geaendert, it.etag.ifEmpty { it.fileid })
    }.filter { it.name.isNotEmpty() }.sortedWith(compareBy<Eintrag>({ !it.ordner }, { it.name.lowercase() }))

    override suspend fun bibliotheken(): List<Bibliothek> = withContext(Dispatchers.IO) {
        val wurzel = runCatching { propfind(url("/", true), "0").firstOrNull() }.getOrNull()
        listOf(Bibliothek(repo, k.name, false, wurzel?.belegt?.takeIf { it >= 0 } ?: 0, wurzel?.geaendert ?: 0, false, false))
    }

    override suspend fun ordner(repo: String, pfad: String): List<Eintrag> = withContext(Dispatchers.IO) { url(pfad, true).let { eintraege(propfind(it, "1"), it) } }

    // Nextcloud/ownCloud: Die ETag eines Ordners ändert sich, sobald sich darin oder darunter etwas ändert
    override suspend fun ordnerMitKennung(repo: String, pfad: String, alteKennung: String?): OrdnerStand = withContext(Dispatchers.IO) {
        if (!nc) return@withContext OrdnerStand(null, true, url(pfad, true).let { eintraege(propfind(it, "1"), it) })
        val selbst = propfind(url(pfad, true), "0").firstOrNull()
        val schreibbar = selbst?.rechte?.let { it.isEmpty() || it.contains('C') || it.contains('K') || it.contains('W') } ?: true
        if (selbst != null && alteKennung != null && selbst.etag.isNotEmpty() && selbst.etag == alteKennung) return@withContext OrdnerStand(alteKennung, schreibbar, null)
        val liste = propfind(url(pfad, true), "1")
        OrdnerStand(selbst?.etag?.ifEmpty { null }, schreibbar, eintraege(liste, url(pfad, true)))
    }

    override suspend fun loeschen(repo: String, pfad: String) = withContext(Dispatchers.IO) {
        ausfuehren(anfrage(url(pfad)).delete().build(), pfad.substringAfterLast('/')).close()
    }

    override suspend fun ordnerAnlegen(repo: String, pfad: String) = withContext(Dispatchers.IO) {
        var p = ""
        for (teil in pfad.split('/').filter { it.isNotEmpty() }) {
            p += "/$teil"
            Netz.client.newCall(anfrage(url(p, true)).method("MKCOL", null).build()).execute().close()   // 405 = gibt es schon
        }
    }

    override suspend fun ordnerNeu(repo: String, pfad: String) = withContext(Dispatchers.IO) {
        val r = Netz.client.newCall(anfrage(url(pfad, true)).method("MKCOL", null).build()).execute()
        r.use { if (it.code == 405) throw SeafileFehler(400, "„${pfad.substringAfterLast('/')}“ gibt es schon"); Netz.pruefen(it, "Ordner") }
        Unit
    }

    override suspend fun bytesLaden(repo: String, pfad: String): ByteArray = withContext(Dispatchers.IO) {
        ausfuehren(anfrage(url(pfad)).get().build(), pfad.substringAfterLast('/')).use { it.body!!.bytes() }
    }

    private fun bewegen(von: String, nach: String, ueberschreiben: Boolean) {
        ausfuehren(anfrage(url(von)).method("MOVE", null).header("Destination", url(nach)).header("Overwrite", if (ueberschreiben) "T" else "F").build(),
            von.substringAfterLast('/')).close()
    }

    override suspend fun kopieren(repo: String, pfad: String, zielRepo: String, zielOrdner: String) = withContext(Dispatchers.IO) {
        ausfuehren(anfrage(url(pfad)).method("COPY", null).header("Destination", url(zielOrdner.trimEnd('/') + "/" + pfad.substringAfterLast('/')))
            .header("Overwrite", "F").build(), pfad.substringAfterLast('/')).close()
    }

    override suspend fun speicherplatz(): Platz? = withContext(Dispatchers.IO) {
        val w = runCatching { propfind(url("/", true), "0").firstOrNull() }.getOrNull() ?: return@withContext null
        if (w.belegt < 0) null else Platz(w.belegt, if (w.frei >= 0) w.belegt + w.frei else null)
    }

    override suspend fun umbenennen(repo: String, pfad: String, neuerName: String) = withContext(Dispatchers.IO) {
        bewegen(pfad, pfad.substringBeforeLast('/') + "/" + neuerName, false)
    }

    override suspend fun verschieben(repo: String, pfad: String, zielRepo: String, zielOrdner: String) = withContext(Dispatchers.IO) {
        bewegen(pfad, zielOrdner.trimEnd('/') + "/" + pfad.substringAfterLast('/'), false)
    }

    override suspend fun downloadLink(repo: String, pfad: String): String = Durchreiche.adresse(repo, pfad)

    override fun strom(repo: String, pfad: String, von: Long, bis: Long?): Strom {
        val b = anfrage(url(pfad)).get()
        if (von > 0 || bis != null) b.header("Range", "bytes=$von-${bis ?: ""}")
        val r = ausfuehren(b.build(), pfad.substringAfterLast('/'))
        val laenge = r.body!!.contentLength()
        val gesamt = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: (if (r.code == 200) laenge else -1)
        // Server ohne Range (200 statt 206): bis zum Anfang selbst überspringen
        val ein = r.body!!.byteStream()
        if (r.code == 200 && von > 0) { var rest = von; while (rest > 0) { val n = ein.skip(rest); if (n <= 0) break; rest -= n } }
        val len = if (r.code == 206) laenge else (laenge - von).let { if (bis != null) minOf(it, bis - von + 1) else it }
        return Strom(ein, von, len, gesamt, r.header("Content-Type"))
    }

    override suspend fun herunterladen(repo: String, pfad: String, ziel: File, fortschritt: (Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        ausfuehren(anfrage(url(pfad)).get().build(), pfad.substringAfterLast('/')).use { r ->
            val gesamt = r.body!!.contentLength()
            ziel.parentFile?.mkdirs()
            val teil = File(ziel.path + ".teil")
            r.body!!.byteStream().use { ein -> teil.outputStream().use { aus ->
                val puffer = ByteArray(64 * 1024); var summe = 0L
                while (true) { val n = ein.read(puffer); if (n < 0) break; aus.write(puffer, 0, n); summe += n; fortschritt(summe, gesamt) }
            } }
            if (!teil.renameTo(ziel)) { teil.copyTo(ziel, overwrite = true); teil.delete() }
        }
    }

    private fun gibt(pfad: String) = Netz.client.newCall(anfrage(url(pfad)).method("PROPFIND", PROPS.toRequestBody("application/xml".toMediaType())).header("Depth", "0").build())
        .execute().use { it.code == 207 || it.isSuccessful }

    // Hochladen: ohne „ersetzen/überschreiben“ wie Seafile ein freier Name („Bild (1).jpg“)
    override suspend fun hochladen(repo: String, ordner: String, name: String, groesse: Long, daten: () -> InputStream,
                                   ersetzen: Boolean, ueberschreiben: Boolean, fortschritt: (Long, Long) -> Unit): String = withContext(Dispatchers.IO) {
        var ziel = name
        if (!ersetzen && !ueberschreiben && gibt(ordner.trimEnd('/') + "/" + name)) {
            val stamm = name.substringBeforeLast('.', name); val end = if ('.' in name) "." + name.substringAfterLast('.') else ""
            var n = 1
            while (gibt("${ordner.trimEnd('/')}/$stamm ($n)$end")) n++
            ziel = "$stamm ($n)$end"
        }
        val body = if (groesse >= 0) Netz.strom(daten, groesse, fortschritt = fortschritt)
                   else daten().use { it.readBytes() }.let { b -> fortschritt(b.size.toLong(), b.size.toLong()); b.toRequestBody("application/octet-stream".toMediaType()) }
        ausfuehren(anfrage(url(ordner.trimEnd('/') + "/" + ziel)).put(body).build(), ziel).close()
        ziel
    }

    // ── Nextcloud/ownCloud-Extras ──
    override fun vorschauAnfrage(repo: String, pfad: String, groesse: Int): Pair<String, Map<String, String>>? {
        if (!nc) return null
        return "$server/index.php/core/preview.png?file=${enc(pfad)}&x=$groesse&y=$groesse&a=1&mode=cover&forceIcon=0" to
            mapOf("Authorization" to anmeldung(), "User-Agent" to Orte.AGENT)
    }

    private fun ocs(methode: String, pfad: String, form: Map<String, String> = emptyMap()): JSONObject {
        val b = anfrage("$server/ocs/v2.php/apps/files_sharing/api/v1/shares$pfad").header("OCS-APIRequest", "true").header("Accept", "application/json")
        if (methode == "POST") b.post(okhttp3.FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build()) else b.get()
        return ausfuehren(b.build(), "Freigabe").use { JSONObject(it.body!!.string()) }
    }

    override suspend fun freigabeLink(repo: String, pfad: String): String = withContext(Dispatchers.IO) {
        if (!nc) throw NichtMoeglich("Freigabelinks gibt es bei reinem WebDAV nicht")
        val alt = runCatching { ocs("GET", "?format=json&reshares=false&path=${enc(pfad)}").getJSONObject("ocs").optJSONArray("data") }.getOrNull()
        if (alt != null) for (i in 0 until alt.length()) { val o = alt.getJSONObject(i); if (o.optInt("share_type") == 3 && o.optString("url").isNotBlank()) return@withContext o.getString("url") }
        ocs("POST", "?format=json", mapOf("path" to pfad, "shareType" to "3")).getJSONObject("ocs").getJSONObject("data").getString("url")
    }

    // Nextcloud-Papierkorb: /remote.php/dav/trashbin/<Benutzer>/trash/
    override suspend fun papierkorb(repo: String): List<Geloescht> = withContext(Dispatchers.IO) {
        if (!nextcloud) return@withContext emptyList()
        val body = """<?xml version="1.0"?><d:propfind xmlns:d="DAV:" xmlns:nc="http://nextcloud.org/ns" xmlns:oc="http://owncloud.org/ns"><d:prop>
            <nc:trashbin-filename/><nc:trashbin-original-location/><nc:trashbin-deletion-time/><d:getcontentlength/><oc:size/><d:resourcetype/></d:prop></d:propfind>"""
        propfind("$server/remote.php/dav/trashbin/${enc(k.benutzer)}/trash/", "1", body).drop(1).map { e ->
            val ort = "/" + (e.extra["trashbin-original-location"] ?: name(e.href)).trimStart('/')
            val zeit = e.extra["trashbin-deletion-time"]?.toLongOrNull()?.let { java.time.Instant.ofEpochSecond(it).toString() } ?: ""
            Geloescht(repo, ort.substringBeforeLast('/').ifEmpty { "/" }, e.extra["trashbin-filename"] ?: ort.substringAfterLast('/'), zeit, e.href, e.ordner, e.groesse)
        }
    }

    // „commit“ ist hier die Adresse des Eintrags im Papierkorb
    override suspend fun wiederherstellen(repo: String, commit: String, pfade: List<String>) = withContext(Dispatchers.IO) {
        val ziel = "$server/remote.php/dav/trashbin/${enc(k.benutzer)}/restore/${commit.trimEnd('/').substringAfterLast('/')}"
        val quelle = if (commit.startsWith("http")) commit else java.net.URL(server).let { "${it.protocol}://${it.authority}" } + commit
        ausfuehren(anfrage(quelle).method("MOVE", null).header("Destination", ziel).build(), "Wiederherstellen").close()
    }
}
