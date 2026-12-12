package de.herdenzentrale.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

// ── S3-Speicher (Backblaze B2, Hetzner Object Storage, Wasabi, AWS, MinIO …) ──
// Konto: Adresse (Endpunkt), Zugriffsschlüssel (benutzer), geheimer Schlüssel (verschlüsselt in Konten), Region und
// optional ein fester Bucket (extra). Ohne Bucket wird jeder Bucket eine Bibliothek („<Konto>~<Bucket>“).
// Ordner gibt es in S3 nicht: Sie sind Namens-Vorsilben („Fotos/2026/“); leere Ordner bekommen ein leeres „Fotos/“-Objekt.
// Lesen über vorab signierte Adressen (gelten 12 Stunden) – Player und Bilder brauchen keine Durchreiche.

class S3Speicher(private val k: FremdKonto, private val geheim: () -> String?) : Speicher {
    override val anbieter = Anbieter.S3
    override val kann = Faehigkeiten(bereich = true)
    private val endpunkt = k.adresse.trimEnd('/').let { if (it.startsWith("http")) it else "https://$it" }
    private val region = k.extra["region"]?.ifBlank { null } ?: "us-east-1"
    private val festerBucket = k.extra["bucket"]?.ifBlank { null }
    private val host = java.net.URI(endpunkt).let { u -> u.host + (if (u.port > 0) ":${u.port}" else "") }

    private fun bucket(repo: String) = repo.substringAfter(Speicherorte.TRENNER)
    private fun schluessel(pfad: String) = pfad.trim('/')
    private fun ordnerSchluessel(pfad: String) = pfad.trim('/').let { if (it.isEmpty()) "" else "$it/" }

    // ── Signatur (AWS Signature Version 4) ──
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
    private fun hmac(key: ByteArray, text: String) = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(text.toByteArray())
    private fun kodieren(s: String, schraegstrich: Boolean): String = buildString {
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt().toChar()
            if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_' || c == '.' || c == '~' || (c == '/' && schraegstrich)) append(c)
            else append("%%%02X".format(b.toInt() and 0xFF))
        }
    }
    private fun jetzt(): Pair<String, String> {
        val f = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val z = f.format(Date()); return z to z.take(8)
    }
    private fun signierSchluessel(tag: String) =
        hmac(hmac(hmac(hmac(("AWS4" + (geheim() ?: "")).toByteArray(), tag), region), "s3"), "aws4_request")

    private fun pfadVon(bucket: String, key: String) = "/" + kodieren(bucket, false) + (if (key.isEmpty()) "/" else "/" + kodieren(key, true))
    private fun abfrage(q: Map<String, String>) = q.toSortedMap().entries.joinToString("&") { "${kodieren(it.key, false)}=${kodieren(it.value, false)}" }

    // Anfrage mit Kopfzeilen-Signatur. Der Inhalt wird nicht mitsigniert (UNSIGNED-PAYLOAD) – geht über HTTPS und spart das Doppelt-Lesen.
    private fun anfrage(methode: String, bucket: String, key: String, q: Map<String, String> = emptyMap(), extra: Map<String, String> = emptyMap()): Request.Builder {
        val (zeit, tag) = jetzt()
        val pfad = if (bucket.isEmpty()) "/" else pfadVon(bucket, key)
        val qs = abfrage(q)
        val kopf = (extra.mapKeys { it.key.lowercase() } + mapOf("host" to host, "x-amz-content-sha256" to "UNSIGNED-PAYLOAD", "x-amz-date" to zeit)).toSortedMap()
        val signiert = kopf.keys.joinToString(";")
        val kanonisch = listOf(methode, pfad, qs, kopf.entries.joinToString("") { "${it.key}:${it.value.trim()}\n" }, signiert, "UNSIGNED-PAYLOAD").joinToString("\n")
        val bereich = "$tag/$region/s3/aws4_request"
        val signatur = hex(hmac(signierSchluessel(tag), "AWS4-HMAC-SHA256\n$zeit\n$bereich\n${hex(sha256(kanonisch.toByteArray()))}"))
        val b = Request.Builder().url(endpunkt + pfad + (if (qs.isNotEmpty()) "?$qs" else ""))
            .header("Authorization", "AWS4-HMAC-SHA256 Credential=${k.benutzer}/$bereich, SignedHeaders=$signiert, Signature=$signatur")
        kopf.forEach { (n, w) -> if (n != "host") b.header(n, w) }
        return b
    }

    // Vorab signierte Adresse zum Lesen (GET), gültig `sekunden`
    fun signierteAdresse(bucket: String, key: String, sekunden: Int = 12 * 3600): String {
        val (zeit, tag) = jetzt()
        val bereich = "$tag/$region/s3/aws4_request"
        val q = mapOf("X-Amz-Algorithm" to "AWS4-HMAC-SHA256", "X-Amz-Credential" to "${k.benutzer}/$bereich", "X-Amz-Date" to zeit,
            "X-Amz-Expires" to "$sekunden", "X-Amz-SignedHeaders" to "host")
        val pfad = pfadVon(bucket, key)
        val kanonisch = listOf("GET", pfad, abfrage(q), "host:$host\n", "host", "UNSIGNED-PAYLOAD").joinToString("\n")
        val signatur = hex(hmac(signierSchluessel(tag), "AWS4-HMAC-SHA256\n$zeit\n$bereich\n${hex(sha256(kanonisch.toByteArray()))}"))
        return "$endpunkt$pfad?${abfrage(q)}&X-Amz-Signature=$signatur"
    }

    private fun ausfuehren(r: Request, was: String): Response = Netz.pruefen(Netz.client.newCall(r).execute(), was)

    // ── XML-Antworten ──
    private class Objekt(val key: String, val groesse: Long, val geaendert: Long, val etag: String)
    private class Liste(val ordner: List<String>, val objekte: List<Objekt>, val weiter: String?)
    private val ISO = ThreadLocal.withInitial { SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") } }

    private fun liste(ein: InputStream): Liste {
        val p = android.util.Xml.newPullParser().apply { setInput(ein, null) }
        val ordner = ArrayList<String>(); val obj = ArrayList<Objekt>(); var weiter: String? = null
        var key = ""; var groesse = 0L; var zeit = 0L; var etag = ""; var inPrefixe = false; var inInhalt = false
        val text = StringBuilder()
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> { text.clear(); when (p.name) { "CommonPrefixes" -> inPrefixe = true; "Contents" -> { inInhalt = true; key = ""; groesse = 0; zeit = 0; etag = "" } } }
                XmlPullParser.TEXT -> text.append(p.text)
                XmlPullParser.END_TAG -> {
                    val t = text.toString().trim()
                    when (p.name) {
                        "Prefix" -> if (inPrefixe) ordner += t
                        "Key" -> if (inInhalt) key = t
                        "Size" -> if (inInhalt) groesse = t.toLongOrNull() ?: 0
                        "LastModified" -> if (inInhalt) zeit = runCatching { ISO.get()!!.parse(t.take(19))!!.time / 1000 }.getOrDefault(0)
                        "ETag" -> if (inInhalt) etag = t.trim('"')
                        "NextContinuationToken" -> weiter = t
                        "CommonPrefixes" -> inPrefixe = false
                        "Contents" -> { inInhalt = false; obj += Objekt(key, groesse, zeit, etag) }
                    }
                    text.clear()
                }
            }
        }
        return Liste(ordner, obj, weiter)
    }

    private fun alleUnter(bucket: String, vorsilbe: String, trenner: Boolean): Pair<List<String>, List<Objekt>> {
        val o = ArrayList<String>(); val d = ArrayList<Objekt>(); var weiter: String? = null
        do {
            val q = HashMap(mapOf("list-type" to "2", "prefix" to vorsilbe, "max-keys" to "1000"))
            if (trenner) q["delimiter"] = "/"
            weiter?.let { q["continuation-token"] = it }
            val l = ausfuehren(anfrage("GET", bucket, "", q).get().build(), "Ordner").use { liste(it.body!!.byteStream()) }
            o += l.ordner; d += l.objekte; weiter = l.weiter
        } while (weiter != null)
        return o to d
    }

    override suspend fun bibliotheken(): List<Bibliothek> = withContext(Dispatchers.IO) {
        val namen = festerBucket?.let { listOf(it) } ?: ausfuehren(anfrage("GET", "", "").get().build(), "Buckets").use { r ->
            val p = android.util.Xml.newPullParser().apply { setInput(r.body!!.byteStream(), null) }
            val n = ArrayList<String>(); var name = false
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                if (p.eventType == XmlPullParser.START_TAG && p.name == "Name") name = true
                else if (p.eventType == XmlPullParser.TEXT && name) { n += p.text.trim(); name = false }
            }
            n
        }
        namen.map { Bibliothek("${k.id}${Speicherorte.TRENNER}$it", if (namen.size == 1) k.name else "${k.name} · $it", false, 0, 0, false, false) }
    }

    override suspend fun ordner(repo: String, pfad: String): List<Eintrag> = withContext(Dispatchers.IO) {
        val vorsilbe = ordnerSchluessel(pfad)
        val (o, d) = alleUnter(bucket(repo), vorsilbe, true)
        (o.map { Eintrag(it.removePrefix(vorsilbe).trimEnd('/'), true, 0, 0, "") } +
            d.filter { it.key != vorsilbe && !it.key.endsWith("/") }.map { Eintrag(it.key.removePrefix(vorsilbe), false, it.groesse, it.geaendert, it.etag) })
            .filter { it.name.isNotEmpty() }.sortedWith(compareBy<Eintrag>({ !it.ordner }, { it.name.lowercase() }))
    }

    private fun gibt(bucket: String, key: String) = Netz.client.newCall(anfrage("HEAD", bucket, key).head().build()).execute().use { it.isSuccessful }

    override suspend fun loeschen(repo: String, pfad: String) = withContext(Dispatchers.IO) {
        val b = bucket(repo); val key = schluessel(pfad)
        if (gibt(b, key)) { ausfuehren(anfrage("DELETE", b, key).delete().build(), pfad).close(); return@withContext }
        // Ordner: alles darunter löschen
        val (_, d) = alleUnter(b, "$key/", false)
        if (d.isEmpty()) throw FileNotFoundException("${pfad.substringAfterLast('/')} nicht gefunden")
        d.forEach { ausfuehren(anfrage("DELETE", b, it.key).delete().build(), it.key).close() }
    }

    private val leer = ByteArray(0).toRequestBody(null)

    override suspend fun ordnerAnlegen(repo: String, pfad: String) = withContext(Dispatchers.IO) {
        val key = ordnerSchluessel(pfad)
        if (key.isNotEmpty()) ausfuehren(anfrage("PUT", bucket(repo), key).put(leer).build(), "Ordner").close()
    }

    override suspend fun ordnerNeu(repo: String, pfad: String) = withContext(Dispatchers.IO) {
        val (o, d) = alleUnter(bucket(repo), ordnerSchluessel(pfad), false).let { it.first to it.second }
        if (o.isNotEmpty() || d.isNotEmpty()) throw SeafileFehler(400, "„${pfad.substringAfterLast('/')}“ gibt es schon")
        ausfuehren(anfrage("PUT", bucket(repo), ordnerSchluessel(pfad)).put(leer).build(), "Ordner").close()
    }

    override suspend fun bytesLaden(repo: String, pfad: String): ByteArray = withContext(Dispatchers.IO) {
        ausfuehren(anfrage("GET", bucket(repo), schluessel(pfad)).get().build(), pfad.substringAfterLast('/')).use { it.body!!.bytes() }
    }

    // Umbenennen/Verschieben = kopieren + löschen (Ordner: jedes Objekt darunter)
    private fun bewegen(b: String, von: String, nach: String, loeschen: Boolean = true) {
        // Erst serverseitig kopieren; können das manche S3-Nachbauten nicht, über das Handy (laden → hochladen) – erst danach löschen
        val kopieren = { quelle: String, ziel: String ->
            val ok = runCatching {
                ausfuehren(anfrage("PUT", b, ziel, extra = mapOf("x-amz-copy-source" to "/" + kodieren(b, false) + "/" + kodieren(quelle, true))).put(leer).build(), "Kopieren").close()
            }
            if (ok.isFailure) {
                if (ok.exceptionOrNull() is FileNotFoundException) throw ok.exceptionOrNull()!!
                val daten = ausfuehren(anfrage("GET", b, quelle).get().build(), "Kopieren").use { it.body!!.bytes() }
                ausfuehren(anfrage("PUT", b, ziel).put(daten.toRequestBody("application/octet-stream".toMediaType())).build(), "Kopieren").close()
            }
            if (loeschen) ausfuehren(anfrage("DELETE", b, quelle).delete().build(), "Löschen").close()
        }
        if (gibt(b, von)) { kopieren(von, nach); return }
        val (_, d) = alleUnter(b, "$von/", false)
        if (d.isEmpty()) throw FileNotFoundException("${von.substringAfterLast('/')} nicht gefunden")
        d.forEach { kopieren(it.key, nach + "/" + it.key.removePrefix("$von/")) }
    }

    override suspend fun umbenennen(repo: String, pfad: String, neuerName: String) = withContext(Dispatchers.IO) {
        val von = schluessel(pfad); bewegen(bucket(repo), von, (von.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }) + neuerName)
    }

    override suspend fun verschieben(repo: String, pfad: String, zielRepo: String, zielOrdner: String) = withContext(Dispatchers.IO) {
        if (bucket(repo) != bucket(zielRepo)) throw NichtMoeglich("Zwischen zwei Buckets bitte über Kopieren")
        bewegen(bucket(repo), schluessel(pfad), ordnerSchluessel(zielOrdner) + pfad.substringAfterLast('/'))
    }

    override suspend fun kopieren(repo: String, pfad: String, zielRepo: String, zielOrdner: String) = withContext(Dispatchers.IO) {
        if (bucket(repo) != bucket(zielRepo)) throw NichtMoeglich("Zwischen zwei Buckets über das Handy")
        bewegen(bucket(repo), schluessel(pfad), ordnerSchluessel(zielOrdner) + pfad.substringAfterLast('/'), loeschen = false)
    }

    override suspend fun downloadLink(repo: String, pfad: String): String = signierteAdresse(bucket(repo), schluessel(pfad))

    override fun strom(repo: String, pfad: String, von: Long, bis: Long?): Strom {
        val b = anfrage("GET", bucket(repo), schluessel(pfad), extra = if (von > 0 || bis != null) mapOf("range" to "bytes=$von-${bis ?: ""}") else emptyMap()).get()
        val r = ausfuehren(b.build(), pfad.substringAfterLast('/'))
        val laenge = r.body!!.contentLength()
        val gesamt = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: laenge
        return Strom(r.body!!.byteStream(), von, laenge, gesamt, r.header("Content-Type"))
    }

    override suspend fun herunterladen(repo: String, pfad: String, ziel: File, fortschritt: (Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        ausfuehren(anfrage("GET", bucket(repo), schluessel(pfad)).get().build(), pfad.substringAfterLast('/')).use { r ->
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

    override suspend fun hochladen(repo: String, ordner: String, name: String, groesse: Long, daten: () -> InputStream,
                                   ersetzen: Boolean, ueberschreiben: Boolean, fortschritt: (Long, Long) -> Unit): String = withContext(Dispatchers.IO) {
        val b = bucket(repo); val vorn = ordnerSchluessel(ordner)
        var ziel = name
        if (!ersetzen && !ueberschreiben && gibt(b, vorn + name)) {
            val stamm = name.substringBeforeLast('.', name); val end = if ('.' in name) "." + name.substringAfterLast('.') else ""
            var n = 1; while (gibt(b, "$vorn$stamm ($n)$end")) n++
            ziel = "$stamm ($n)$end"
        }
        if (groesse > 5L * 1024 * 1024 * 1024) throw NichtMoeglich("Dateien über 5 GB gehen bei S3 noch nicht")
        val body = if (groesse >= 0) Netz.strom(daten, groesse, fortschritt = fortschritt)
                   else daten().use { it.readBytes() }.let { bytes -> fortschritt(bytes.size.toLong(), bytes.size.toLong()); bytes.toRequestBody("application/octet-stream".toMediaType()) }
        ausfuehren(anfrage("PUT", b, vorn + ziel).put(body).build(), ziel).close()
        ziel
    }
}
