package de.herdenzentrale.cloud

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

// ── Google Drive (Drive API v3) ──
// Anmeldung über die Google-Kontoauswahl auf dem Handy (Play-Dienste, „Authorization API“) – kein Browser, kein Passwort in der App.
// Drive kennt keine Pfade, nur Kennungen: Sortaurus löst „/Fotos/2026“ Schritt für Schritt auf und merkt sich die Kennungen.
// Google-Dokumente (Docs, Tabellen, Präsentationen) haben keinen Dateiinhalt – sie erscheinen als PDF (Export beim Öffnen).
// Gelöscht wird in den Drive-Papierkorb (wiederherstellbar).
// Zugriff nur „drive.file“: Sortaurus sieht in Drive ausschließlich, was es selbst angelegt hat – alles liegt im Ordner „Sortaurus“
// (wird beim ersten Mal angelegt). Voller Drive-Zugriff hieße für Google „eingeschränkter Bereich“ mit jährlicher, kostenpflichtiger
// Sicherheitsprüfung. Vorhandene Drive-Dateien holt man über „Neu → Hochladen“ (die Android-Dateiauswahl zeigt auch Drive).

object GoogleKonto {
    const val SCOPE = "https://www.googleapis.com/auth/drive.file"
    const val ORDNER_NAME = "Sortaurus"
    val verfuegbar: Boolean get() { val c = appKontext ?: return false; return BuildConfig.GOOGLE_DRIVE && Scanner.verfuegbar(c) }
    var appKontext: Context? = null

    // Ergebnis mit „Auflösung“ (Kontoauswahl/Zustimmung) zeigt die Oberfläche; danach erneut aufrufen
    @Volatile var auswahl: ((AuthorizationResult?) -> Unit)? = null      // null = abgebrochen

    private suspend fun <T> Task<T>.warten(): T = suspendCancellableCoroutine { f ->
        addOnSuccessListener { f.resume(it) }; addOnFailureListener { f.resumeWithException(it) }
    }

    fun anfrage(email: String?) = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE)))
        .apply { if (!email.isNullOrBlank()) setAccount(Account(email, "com.google")) }.build()

    suspend fun autorisieren(c: Context, email: String?): AuthorizationResult = Identity.getAuthorizationClient(c).authorize(anfrage(email)).warten()

    // Beim Verbinden: Kontoauswahl + Zustimmung (über die Oberfläche), Ergebnis: E-Mail des gewählten Kontos
    suspend fun anmelden(c: Context, email: String? = null): String {
        var r = try { autorisieren(c, email) } catch (e: com.google.android.gms.common.api.ApiException) {
            // 10 = DEVELOPER_ERROR: Google kennt diese App (Paket + Signatur) noch nicht
            if (e.statusCode == 10) throw SeafileFehler(401, "Google kennt diese App noch nicht: In der Google Cloud Console fehlt der Android-Zugang für „app.sortaurus“ (mit SHA-1 der Signatur).")
            throw e
        }
        if (r.hasResolution()) r = suspendCancellableCoroutine<AuthorizationResult?> { f ->
            auswahl = { erg -> auswahl = null; if (f.isActive) f.resume(erg) }
            f.invokeOnCancellation { auswahl = null }
            KontoAuswahl.zeigen(r)
        } ?: throw SeafileFehler(401, "Anmeldung bei Google abgebrochen")
        if (r.accessToken == null) throw SeafileFehler(401, "Google hat keinen Zugriff auf Drive erteilt")
        return runCatching { r.toGoogleSignInAccount()?.email }.getOrNull().orEmpty()
    }
}

// Brücke zur Oberfläche: die Kontoauswahl von Google braucht eine Activity
object KontoAuswahl {
    val offen = androidx.compose.runtime.mutableStateOf<AuthorizationResult?>(null)
    fun zeigen(r: AuthorizationResult) { offen.value = r }
}

class GoogleSpeicher(private val k: FremdKonto, private val c: Context) : Speicher {
    override val anbieter = Anbieter.GOOGLE
    override val kann = Faehigkeiten(vorschau = true, papierkorb = true, freigabe = true, verlauf = true, bereich = true)
    private val repo = "${k.id}${Speicherorte.TRENNER}root"
    private val D = "https://www.googleapis.com/drive/v3"
    private val U = "https://www.googleapis.com/upload/drive/v3"
    private val json = "application/json".toMediaType()
    private val ORDNER = "application/vnd.google-apps.folder"
    @Volatile private var token: String? = null
    @Volatile private var bis = 0L

    private fun zugang(): String {
        token?.takeIf { System.currentTimeMillis() < bis }?.let { return it }
        val r = kotlinx.coroutines.runBlocking { GoogleKonto.autorisieren(c, k.benutzer) }
        val t = r.accessToken ?: throw SeafileFehler(401, "Google: bitte neu verbinden")
        token = t; bis = System.currentTimeMillis() + 45 * 60_000L
        return t
    }
    private fun anfrage(url: String) = Request.Builder().url(url).header("Authorization", "Bearer ${zugang()}")
    private fun jsonVon(r: Request, was: String) = Netz.pruefen(Netz.client.newCall(r).execute(), was).use { JSONObject(it.body!!.string().ifBlank { "{}" }) }
    private fun q(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    // ── Pfad → Kennung ──
    private class Knoten(val id: String, val name: String, val mime: String, val groesse: Long, val geaendert: Long, val version: String, val vorschau: String?)
    private val ids = ConcurrentHashMap<String, Knoten>()          // „/Fotos/2026“ → Knoten
    private val FELDER = "id,name,mimeType,size,modifiedTime,version,thumbnailLink"

    private fun export(mime: String) = mime.startsWith("application/vnd.google-apps.") && mime != ORDNER
    // Google-Dokumente bekommen „.pdf“ hinten dran – so öffnet der PDF-Betrachter sie
    private fun anzeigeName(n: String, mime: String) = if (export(mime)) "$n.pdf" else n

    private val ISO = ThreadLocal.withInitial { java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") } }
    private fun knoten(o: JSONObject) = Knoten(o.getString("id"), anzeigeName(o.optString("name"), o.optString("mimeType")), o.optString("mimeType"),
        o.optLong("size"), runCatching { ISO.get()!!.parse(o.optString("modifiedTime").take(19))!!.time / 1000 }.getOrDefault(0), o.optString("version"),
        o.optString("thumbnailLink").ifEmpty { null })

    private fun kinder(id: String): List<Knoten> {
        val aus = ArrayList<Knoten>(); var seite: String? = null
        do {
            val url = "$D/files?q=${q("'$id' in parents and trashed=false")}&fields=${q("nextPageToken,files($FELDER)")}&pageSize=1000" +
                "&supportsAllDrives=true&includeItemsFromAllDrives=true" + (seite?.let { "&pageToken=${q(it)}" } ?: "")
            val o = jsonVon(anfrage(url).get().build(), "Ordner")
            val a = o.optJSONArray("files")
            for (i in 0 until (a?.length() ?: 0)) aus += knoten(a!!.getJSONObject(i))
            seite = o.optString("nextPageToken").ifEmpty { null }
        } while (seite != null)
        return aus
    }

    // Wurzel = Ordner „Sortaurus“ in „Meine Ablage“ (mit drive.file nur die eigenen Dateien sichtbar)
    @Volatile private var wurzelId: String? = null
    @Synchronized private fun wurzel(): String {
        wurzelId?.let { return it }
        val such = "$D/files?q=${q("name='${GoogleKonto.ORDNER_NAME}' and mimeType='$ORDNER' and 'root' in parents and trashed=false")}&fields=${q("files(id)")}"
        val a = jsonVon(anfrage(such).get().build(), "Drive").optJSONArray("files")
        val id = if (a != null && a.length() > 0) a.getJSONObject(0).getString("id")
            else jsonVon(anfrage("$D/files?fields=id").post(JSONObject().put("name", GoogleKonto.ORDNER_NAME).put("mimeType", ORDNER)
                .put("parents", org.json.JSONArray().put("root")).toString().toRequestBody(json)).build(), "Ordner anlegen").getString("id")
        wurzelId = id; return id
    }

    private fun norm(p: String) = "/" + p.trim('/')
    private fun aufloesen(pfad: String): Knoten {
        val p = norm(pfad)
        if (p == "/") return Knoten(wurzel(), "", ORDNER, 0, 0, "", null)
        ids[p]?.let { return it }
        val eltern = aufloesen(p.substringBeforeLast('/'))
        kinder(eltern.id).forEach { ids[norm(p.substringBeforeLast('/')) .trimEnd('/') + "/" + it.name] = it }
        return ids[p] ?: throw FileNotFoundException("${p.substringAfterLast('/')} nicht gefunden")
    }

    override suspend fun bibliotheken(): List<Bibliothek> = withContext(Dispatchers.IO) {
        val belegt = runCatching { jsonVon(anfrage("$D/about?fields=storageQuota").get().build(), "Drive").getJSONObject("storageQuota").optLong("usage") }.getOrDefault(0)
        listOf(Bibliothek(repo, k.name, false, belegt, 0, false, false))
    }

    override suspend fun ordner(repo: String, pfad: String): List<Eintrag> = withContext(Dispatchers.IO) {
        val o = aufloesen(pfad)
        // Gleiche Namen im selben Ordner gibt es bei Google – dann bekommt der zweite „(2)“ dazu, damit Pfade eindeutig bleiben
        val gesehen = HashMap<String, Int>()
        kinder(o.id).map { kn ->
            val n = gesehen.merge(kn.name.lowercase(), 1, Int::plus)!!
            val name = if (n == 1) kn.name else kn.name.substringBeforeLast('.', kn.name) + " ($n)" + (if ('.' in kn.name) "." + kn.name.substringAfterLast('.') else "")
            ids[norm(pfad).trimEnd('/') + "/" + name] = kn
            Eintrag(name, kn.mime == ORDNER, if (kn.mime == ORDNER) 0 else kn.groesse, kn.geaendert, kn.id + ":" + kn.version)
        }.sortedWith(compareBy<Eintrag>({ !it.ordner }, { it.name.lowercase() }))
    }

    // In den Papierkorb (wiederherstellbar)
    override suspend fun loeschen(repo: String, pfad: String) = withContext(Dispatchers.IO) {
        val kn = aufloesen(pfad)
        jsonVon(anfrage("$D/files/${kn.id}?supportsAllDrives=true").patch(JSONObject().put("trashed", true).toString().toRequestBody(json)).build(), kn.name)
        ids.keys.removeAll { it == norm(pfad) || it.startsWith(norm(pfad) + "/") }; Unit
    }

    private fun neu(eltern: String, name: String): Knoten =
        knoten(jsonVon(anfrage("$D/files?supportsAllDrives=true&fields=${q(FELDER)}").post(JSONObject().put("name", name).put("mimeType", ORDNER)
            .put("parents", org.json.JSONArray().put(eltern)).toString().toRequestBody(json)).build(), name))

    override suspend fun ordnerAnlegen(repo: String, pfad: String) = withContext(Dispatchers.IO) {
        var p = ""
        for (teil in pfad.split('/').filter { it.isNotEmpty() }) {
            val eltern = aufloesen(p.ifEmpty { "/" })
            p += "/$teil"
            if (runCatching { aufloesen(p) }.isFailure) ids[p] = neu(eltern.id, teil)
        }
    }

    override suspend fun ordnerNeu(repo: String, pfad: String) = withContext(Dispatchers.IO) {
        if (runCatching { aufloesen(pfad) }.isSuccess) throw SeafileFehler(400, "„${pfad.substringAfterLast('/')}“ gibt es schon")
        ids[norm(pfad)] = neu(aufloesen(pfad.substringBeforeLast('/', "/").ifEmpty { "/" }).id, pfad.substringAfterLast('/')); Unit
    }

    private fun inhalt(kn: Knoten) = if (export(kn.mime)) "$D/files/${kn.id}/export?mimeType=application/pdf" else "$D/files/${kn.id}?alt=media&supportsAllDrives=true"

    override suspend fun bytesLaden(repo: String, pfad: String): ByteArray = withContext(Dispatchers.IO) {
        val kn = aufloesen(pfad)
        Netz.pruefen(Netz.client.newCall(anfrage(inhalt(kn)).get().build()).execute(), kn.name).use { it.body!!.bytes() }
    }

    private fun aendern(kn: Knoten, url: String, body: JSONObject) =
        jsonVon(anfrage("$D/files/${kn.id}$url").patch(body.toString().toRequestBody(json)).build(), kn.name)

    override suspend fun umbenennen(repo: String, pfad: String, neuerName: String) = withContext(Dispatchers.IO) {
        val kn = aufloesen(pfad)
        if (export(kn.mime)) throw NichtMoeglich("Google-Dokumente bitte bei Google umbenennen")
        aendern(kn, "?supportsAllDrives=true", JSONObject().put("name", neuerName))
        ids.keys.removeAll { it == norm(pfad) || it.startsWith(norm(pfad) + "/") }; Unit
    }

    override suspend fun verschieben(repo: String, pfad: String, zielRepo: String, zielOrdner: String) = withContext(Dispatchers.IO) {
        val kn = aufloesen(pfad); val von = aufloesen(pfad.substringBeforeLast('/', "/").ifEmpty { "/" }); val nach = aufloesen(zielOrdner)
        aendern(kn, "?supportsAllDrives=true&addParents=${nach.id}&removeParents=${von.id}", JSONObject())
        ids.keys.removeAll { it == norm(pfad) || it.startsWith(norm(pfad) + "/") }; Unit
    }

    override suspend fun downloadLink(repo: String, pfad: String): String = Durchreiche.adresse(repo, pfad)

    // E-Mail des Google-Kontos (die Kontoauswahl der Play-Dienste liefert sie nicht immer mit)
    override suspend fun kontoName(): String? = withContext(Dispatchers.IO) {
        runCatching { jsonVon(anfrage("$D/about?fields=user(emailAddress)").get().build(), "Drive").getJSONObject("user").optString("emailAddress") }
            .getOrNull()?.ifBlank { null }
    }

    override suspend fun speicherplatz(): Platz? = withContext(Dispatchers.IO) {
        runCatching { jsonVon(anfrage("$D/about?fields=storageQuota").get().build(), "Drive").getJSONObject("storageQuota") }.getOrNull()?.let { q ->
            Platz(q.optLong("usage"), q.optString("limit").toLongOrNull()?.takeIf { it > 0 })
        }
    }

    override fun strom(repo: String, pfad: String, von: Long, bis: Long?): Strom {
        val kn = aufloesen(pfad)
        val b = anfrage(inhalt(kn)).get()
        if (!export(kn.mime) && (von > 0 || bis != null)) b.header("Range", "bytes=$von-${bis ?: ""}")
        val r = Netz.pruefen(Netz.client.newCall(b.build()).execute(), kn.name)
        val laenge = r.body!!.contentLength()
        return Strom(r.body!!.byteStream(), if (r.code == 206) von else 0, laenge, r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: laenge, r.header("Content-Type"))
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

    // Hochladen in einem Rutsch („resumable“-Sitzung, Inhalt per PUT). Vorhandene Datei ersetzen = neue Fassung derselben Datei.
    override suspend fun hochladen(repo: String, ordner: String, name: String, groesse: Long, daten: () -> InputStream,
                                   ersetzen: Boolean, ueberschreiben: Boolean, fortschritt: (Long, Long) -> Unit): String = withContext(Dispatchers.IO) {
        val eltern = runCatching { aufloesen(ordner) }.getOrElse { ordnerAnlegen(repo, ordner); aufloesen(ordner) }
        val vorhanden = kinder(eltern.id).filter { it.mime != ORDNER }
        var ziel = name
        val alt = vorhanden.firstOrNull { it.name.equals(name, ignoreCase = true) }
        val start = if (alt != null && (ersetzen || ueberschreiben)) {
            anfrage("$U/files/${alt.id}?uploadType=resumable&supportsAllDrives=true").patch("{}".toRequestBody(json))
        } else {
            if (alt != null) {
                val stamm = name.substringBeforeLast('.', name); val end = if ('.' in name) "." + name.substringAfterLast('.') else ""
                var n = 1; while (vorhanden.any { it.name.equals("$stamm ($n)$end", true) }) n++
                ziel = "$stamm ($n)$end"
            }
            anfrage("$U/files?uploadType=resumable&supportsAllDrives=true")
                .post(JSONObject().put("name", ziel).put("parents", org.json.JSONArray().put(eltern.id)).toString().toRequestBody(json))
        }
        val sitzung = Netz.pruefen(Netz.client.newCall(start.build()).execute(), ziel).use { it.header("Location") } ?: throw java.io.IOException("Google: keine Upload-Adresse")
        val body = if (groesse >= 0) Netz.strom(daten, groesse, fortschritt = fortschritt)
                   else daten().use { it.readBytes() }.toRequestBody("application/octet-stream".toMediaType())
        Netz.pruefen(Netz.client.newCall(Request.Builder().url(sitzung).put(body).build()).execute(), ziel).close()
        ids.remove(norm(ordner).trimEnd('/') + "/" + ziel)
        ziel
    }

    override fun vorschauAnfrage(repo: String, pfad: String, groesse: Int): Pair<String, Map<String, String>>? = Durchreiche.vorschau(repo, pfad, groesse) to emptyMap()

    override fun vorschauLaden(repo: String, pfad: String, groesse: Int): ByteArray? {
        val link = runCatching { aufloesen(pfad) }.getOrNull()?.vorschau ?: return null
        return Netz.client.newCall(anfrage(link.replace(Regex("=s\\d+$"), "=s$groesse")).get().build()).execute().use { if (it.isSuccessful) it.body!!.bytes() else null }
    }

    override suspend fun freigabeLink(repo: String, pfad: String): String = withContext(Dispatchers.IO) {
        val kn = aufloesen(pfad)
        runCatching { jsonVon(anfrage("$D/files/${kn.id}/permissions?supportsAllDrives=true").post(JSONObject().put("role", "reader").put("type", "anyone").toString().toRequestBody(json)).build(), kn.name) }
        jsonVon(anfrage("$D/files/${kn.id}?fields=webViewLink&supportsAllDrives=true").get().build(), kn.name).getString("webViewLink")
    }

    // Papierkorb: alles, was in den letzten Wochen gelöscht wurde (Drive kennt den alten Ordner nicht mehr als Pfad – er steht als „Drive“)
    override suspend fun papierkorb(repo: String): List<Geloescht> = withContext(Dispatchers.IO) {
        val o = jsonVon(anfrage("$D/files?q=${q("trashed=true")}&fields=${q("files(id,name,mimeType,size,modifiedTime)")}&pageSize=500").get().build(), "Papierkorb")
        val a = o.optJSONArray("files")
        (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }.map { f ->
            Geloescht(repo, "/", f.optString("name"), f.optString("modifiedTime"), f.getString("id"), f.optString("mimeType") == ORDNER, f.optLong("size"))
        }
    }

    // „commit“ ist hier die Kennung der Datei bei Google
    override suspend fun wiederherstellen(repo: String, commit: String, pfade: List<String>) = withContext(Dispatchers.IO) {
        jsonVon(anfrage("$D/files/$commit?supportsAllDrives=true").patch(JSONObject().put("trashed", false).toString().toRequestBody(json)).build(), "Wiederherstellen"); Unit
    }
}
