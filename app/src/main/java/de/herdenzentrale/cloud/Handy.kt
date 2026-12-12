package de.herdenzentrale.cloud

import kotlinx.coroutines.sync.withLock
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

// ── „Dieses Handy“ als eigene Cloud ──
// Ohne Vollzugriff auf den Speicher (kein MANAGE_EXTERNAL_STORAGE – das lässt Google im Play Store kaum zu): Der Nutzer gibt
// einzelne Ordner frei (Android-Ordnerauswahl, „Speicherzugriffs-Framework“). Jeder freigegebene Ordner ist eine Ablage wie eine
// Seafile-Bibliothek. Lesen für Player und Bilder läuft über die Durchreiche (gleiche Wege wie bei WebDAV), Kopieren und
// Verschieben in andere Clouds über die Vorgänge. Gelöschte Fotos/Videos landen im Papierkorb von Android (30 Tage).
// Getrennt von „Offline“: Offline sind Kopien aus der Cloud, hier sind es die eigenen Dateien des Handys.

data class HandyOrdner(val id: String, val uri: String, val name: String)

object HandyOrdnerListe {
    private var prefs: android.content.SharedPreferences? = null
    val liste = mutableStateListOf<HandyOrdner>()
    fun laden(c: Context) {
        if (prefs != null) return
        val p = c.applicationContext.getSharedPreferences("handy", Context.MODE_PRIVATE).also { prefs = it }
        runCatching {
            val a = JSONArray(p.getString("ordner", "[]"))
            for (i in 0 until a.length()) a.getJSONObject(i).let { liste += HandyOrdner(it.getString("i"), it.getString("u"), it.getString("n")) }
        }
    }
    private fun merken() = prefs?.edit()?.putString("ordner", JSONArray().apply { liste.forEach { put(JSONObject().put("i", it.id).put("u", it.uri).put("n", it.name)) } }.toString())?.apply()

    // Freigabe aus der Android-Ordnerauswahl übernehmen (bleibt über Neustarts erhalten)
    fun hinzufuegen(c: Context, konto: String, baum: Uri): HandyOrdner {
        runCatching { c.contentResolver.takePersistableUriPermission(baum, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        liste.firstOrNull { it.uri == baum.toString() }?.let { return it }
        val docId = DocumentsContract.getTreeDocumentId(baum)
        val name = docId.substringAfterLast(':').substringAfterLast('/').ifBlank { if (docId.startsWith("primary")) "Interner Speicher" else docId.substringBefore(':') }
        val h = HandyOrdner("$konto${Speicherorte.TRENNER}" + Integer.toHexString(baum.toString().hashCode()), baum.toString(), name)
        liste += h; merken(); return h
    }
    fun entfernen(c: Context, id: String) {
        liste.firstOrNull { it.id == id }?.let { runCatching { c.contentResolver.releasePersistableUriPermission(Uri.parse(it.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } }
        liste.removeAll { it.id == id }; merken()
    }
    fun vonKonto(konto: String) = liste.filter { Speicherorte.kontoVon(it.id) == konto }
    fun alleVergessen(c: Context, konto: String) = vonKonto(konto).forEach { entfernen(c, it.id) }
}

// Papierkorb von Android: braucht eine Bestätigung des Nutzers (Systemfenster) – die Activity startet sie und meldet das Ergebnis
// Eine Anfrage für alle Dateien eines Vorgangs (nicht eine je Foto); nur mit sichtbarer App, sonst Fehler statt ewig warten.
object HandyPapierkorb {
    @Volatile var starter: ((IntentSender) -> Unit)? = null      // gesetzt, solange die App sichtbar ist (MainActivity onStart/onStop)
    private var warten: CompletableDeferred<Boolean>? = null
    private val reihe = kotlinx.coroutines.sync.Mutex()
    suspend fun bestaetigen(s: IntentSender): Boolean = reihe.withLock {
        val st = starter ?: throw NichtMoeglich("Fotos auf dem Handy lassen sich nur bei geöffneter App löschen")
        val d = CompletableDeferred<Boolean>(); warten = d
        withContext(Dispatchers.Main) { st(s) }
        kotlinx.coroutines.withTimeoutOrNull(3 * 60_000L) { d.await() } ?: false.also { warten = null }
    }
    fun ergebnis(ok: Boolean) { warten?.complete(ok); warten = null }
}

class HandySpeicher(private val k: FremdKonto, private val c: Context) : Speicher {
    override val anbieter = Anbieter.HANDY
    override val kann = Faehigkeiten(vorschau = false, papierkorb = false, freigabe = false, suche = false, ordnerKennung = false,
        bibliothekNeu = false, verlauf = false, bereich = true)
    private val cr get() = c.contentResolver
    private val ids = ConcurrentHashMap<String, String>()          // "<repo>:<pfad>" → Dokument-Kennung

    private fun baum(repo: String): Uri = HandyOrdnerListe.liste.firstOrNull { it.id == repo }?.let { Uri.parse(it.uri) }
        ?: throw NichtMoeglich("Dieser Ordner ist nicht mehr freigegeben")
    private fun norm(p: String) = "/" + p.trim('/')

    // Pfad → Dokument-Kennung: Stück für Stück durch die Kinder (gemerkt)
    private fun docId(repo: String, pfad: String): String {
        val p = norm(pfad); val b = baum(repo)
        if (p == "/") return DocumentsContract.getTreeDocumentId(b)
        ids["$repo:$p"]?.let { return it }
        // Interner Speicher / SD-Karte: die Kennung IST der Pfad („primary:DCIM/Camera/x.jpg“) – direkt bilden, eine kleine Abfrage prüft
        if (b.authority == "com.android.externalstorage.documents") {
            val wurzel = DocumentsContract.getTreeDocumentId(b)
            val kandidat = wurzel + (if (wurzel.endsWith(":")) "" else "/") + p.trimStart('/')
            if (vorhanden(b, kandidat)) { ids["$repo:$p"] = kandidat; return kandidat }
        }
        val elternPfad = p.substringBeforeLast('/').ifEmpty { "/" }
        val eltern = docId(repo, elternPfad)
        // je Ordner nur EINE Abfrage gleichzeitig (viele Vorschaubilder fragten sonst parallel denselben großen Ordner ab);
        // alle Geschwister auf einmal merken
        synchronized(sperren.getOrPut("$repo:$elternPfad") { Any() }) {
            ids["$repo:$p"]?.let { return it }
            val vor = if (elternPfad == "/") "" else elternPfad
            kinder(b, eltern).forEach { (id, e) -> ids["$repo:$vor/${e.name}"] = id }
        }
        ids["$repo:$p"]?.let { return it }
        throw FileNotFoundException("${p.substringAfterLast('/')} nicht gefunden")
    }
    private val sperren = ConcurrentHashMap<String, Any>()
    private fun vorhanden(b: Uri, id: String): Boolean = runCatching {
        cr.query(DocumentsContract.buildDocumentUriUsingTree(b, id), arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { it.moveToFirst() } == true
    }.getOrDefault(false)
    // Für Vorschaubilder direkt über Android (ohne Durchreiche)
    fun uri(repo: String, pfad: String): Uri = docUri(repo, pfad)
    private fun docUri(repo: String, pfad: String): Uri = DocumentsContract.buildDocumentUriUsingTree(baum(repo), docId(repo, pfad))

    private fun kinder(b: Uri, eltern: String): List<Pair<String, Eintrag>> {
        val u = DocumentsContract.buildChildDocumentsUriUsingTree(b, eltern)
        val l = ArrayList<Pair<String, Eintrag>>()
        cr.query(u, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED),
            null, null, null)?.use { z ->
            while (z.moveToNext()) {
                val id = z.getString(0); val name = z.getString(1) ?: continue
                val ordner = z.getString(2) == Document.MIME_TYPE_DIR
                // dateiId: bei Dateien Änderungszeit+Größe (ändert sich mit dem Inhalt), bei Ordnern leer – die Dokument-Kennung bliebe
                // immer gleich, dann würden Fotos/Musik/Videos neue Dateien in Unterordnern nie einlesen
                val groesse = if (ordner) 0 else z.getLong(3); val zeit = z.getLong(4)
                l += id to Eintrag(name, ordner, groesse, zeit / 1000, if (ordner) "" else "$zeit-$groesse")
            }
        }
        return l
    }

    override suspend fun bibliotheken(): List<Bibliothek> = HandyOrdnerListe.vonKonto(k.id).map { Bibliothek(it.id, it.name, false, 0, 0, false, false) }

    override suspend fun ordner(repo: String, pfad: String): List<Eintrag> = withContext(Dispatchers.IO) {
        val p = norm(pfad)
        kinder(baum(repo), docId(repo, p)).map { (id, e) -> ids["$repo:${if (p == "/") "" else p}/${e.name}"] = id; e }
    }

    override suspend fun loeschen(repo: String, pfad: String) = loeschenMehrere(listOf(repo to pfad))

    // Fotos, Videos und Musik: zusammen EINE Anfrage an den Papierkorb von Android (30 Tage in der Galerie zurückholbar);
    // alles andere direkt (die Rückfrage hat Sortaurus schon gestellt)
    suspend fun loeschenMehrere(l: List<Pair<String, String>>) = withContext(Dispatchers.IO) {
        val medien = ArrayList<Uri>(); val vergessen = ArrayList<Pair<String, String>>()
        for ((repo, pfad) in l) {
            val u = docUri(repo, pfad)
            val medium = if (Build.VERSION.SDK_INT >= 30 && Art.von(pfad) in setOf(Art.BILD, Art.VIDEO, Art.AUDIO))
                runCatching { MediaStore.getMediaUri(c, u) }.getOrNull() else null
            if (medium != null) medien += medium
            else if (!DocumentsContract.deleteDocument(cr, u)) throw NichtMoeglich("„${pfad.substringAfterLast('/')}“ ließ sich nicht löschen")
            vergessen += repo to pfad
        }
        if (medien.isNotEmpty() && Build.VERSION.SDK_INT >= 30) {
            val anfrage = MediaStore.createTrashRequest(cr, medien, true)
            if (!HandyPapierkorb.bestaetigen(anfrage.intentSender)) throw NichtMoeglich("Löschen abgebrochen")
        }
        vergessen.forEach { (repo, pfad) -> ids.keys.removeAll { it == "$repo:${norm(pfad)}" || it.startsWith("$repo:${norm(pfad)}/") } }
    }

    // Nach dem Verschieben in eine andere Cloud: Original einfach entfernen (kein Papierkorb, keine Rückfrage – es liegt ja woanders)
    suspend fun entfernen(repo: String, pfad: String) = withContext(Dispatchers.IO) {
        if (!DocumentsContract.deleteDocument(cr, docUri(repo, pfad))) throw NichtMoeglich("Kopiert, aber das Original ließ sich nicht löschen")
        ids.keys.removeAll { it.startsWith("$repo:${norm(pfad)}") }
    }

    override suspend fun ordnerAnlegen(repo: String, pfad: String) = withContext(Dispatchers.IO) {
        var p = ""
        for (teil in norm(pfad).trim('/').split('/').filter { it.isNotEmpty() }) {
            val eltern = docId(repo, p.ifEmpty { "/" })
            p += "/$teil"
            if (runCatching { docId(repo, p) }.isFailure) {
                val neu = DocumentsContract.createDocument(cr, DocumentsContract.buildDocumentUriUsingTree(baum(repo), eltern), Document.MIME_TYPE_DIR, teil)
                    ?: throw NichtMoeglich("Ordner „$teil“ ließ sich nicht anlegen")
                ids["$repo:$p"] = DocumentsContract.getDocumentId(neu)
            }
        }
    }
    override suspend fun ordnerNeu(repo: String, pfad: String) {
        if (withContext(Dispatchers.IO) { runCatching { docId(repo, pfad) }.isSuccess }) throw NichtMoeglich("Gibt es schon")
        ordnerAnlegen(repo, pfad)
    }

    override suspend fun bytesLaden(repo: String, pfad: String): ByteArray = withContext(Dispatchers.IO) {
        cr.openInputStream(docUri(repo, pfad))?.use { it.readBytes() } ?: throw FileNotFoundException(pfad)
    }

    override suspend fun umbenennen(repo: String, pfad: String, neuerName: String) = withContext(Dispatchers.IO) {
        DocumentsContract.renameDocument(cr, docUri(repo, pfad), neuerName) ?: throw NichtMoeglich("Ließ sich nicht umbenennen")
        ids.keys.removeAll { it == "$repo:${norm(pfad)}" || it.startsWith("$repo:${norm(pfad)}/") }
        Unit
    }

    override suspend fun verschieben(repo: String, pfad: String, zielRepo: String, zielOrdner: String) = withContext(Dispatchers.IO) {
        if (repo == zielRepo) {
            val quelle = docUri(repo, pfad)
            val eltern = docUri(repo, norm(pfad).substringBeforeLast('/').ifEmpty { "/" })
            DocumentsContract.moveDocument(cr, quelle, eltern, docUri(zielRepo, zielOrdner)) ?: throw NichtMoeglich("Ließ sich nicht verschieben")
        } else {
            // zwischen zwei freigegebenen Ordnern: kopieren, dann löschen
            kopieren(repo, pfad, zielRepo, zielOrdner)
            entfernen(repo, pfad)
        }
        ids.keys.removeAll { it.startsWith("$repo:${norm(pfad)}") }
        Unit
    }

    override suspend fun kopieren(repo: String, pfad: String, zielRepo: String, zielOrdner: String): Unit = withContext(Dispatchers.IO) {
        val name = norm(pfad).substringAfterLast('/')
        val ordner = cr.getType(docUri(repo, pfad)) == Document.MIME_TYPE_DIR
        if (ordner) {
            val neu = zielOrdner.trimEnd('/') + "/" + name
            ordnerAnlegen(zielRepo, neu)
            ordner(repo, pfad).forEach { kopieren(repo, norm(pfad) + "/" + it.name, zielRepo, neu) }
        } else {
            val g = groesse(repo, pfad)
            hochladen(zielRepo, zielOrdner, name, g, { cr.openInputStream(docUri(repo, pfad))!! }, false, false) { _, _ -> }
        }
    }

    private fun groesse(repo: String, pfad: String): Long =
        cr.query(docUri(repo, pfad), arrayOf(Document.COLUMN_SIZE), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) else -1L } ?: -1L

    // Belegt/gesamt des internen Speichers – für den Füllstand der Kachel. Den „fast voll“-Hinweis gibt der Wachdienst fürs Handy
    // schon selbst; er überspringt diese Cloud.
    override suspend fun speicherplatz(): Platz = withContext(Dispatchers.IO) {
        val s = StatFs(android.os.Environment.getDataDirectory().path)
        Platz(s.totalBytes - s.availableBytes, s.totalBytes)
    }
    override suspend fun kontoName(): String = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"

    override suspend fun downloadLink(repo: String, pfad: String): String = Durchreiche.adresse(repo, pfad)

    override fun strom(repo: String, pfad: String, von: Long, bis: Long?): Strom {
        val u = docUri(repo, pfad)
        val fd = cr.openFileDescriptor(u, "r") ?: throw FileNotFoundException(pfad)
        val gesamt = fd.statSize
        val ein = FileInputStream(fd.fileDescriptor)
        if (von > 0) ein.channel.position(von)
        val laenge = (if (bis != null) minOf(gesamt - 1, bis) else gesamt - 1) - von + 1
        // Der Dateideskriptor muss so lange offen bleiben wie der Strom
        val strom = object : java.io.FilterInputStream(ein) { override fun close() { runCatching { super.close() }; runCatching { fd.close() } } }
        return Strom(strom, von, laenge, gesamt, cr.getType(u))
    }

    override suspend fun herunterladen(repo: String, pfad: String, ziel: File, fortschritt: (Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        val g = groesse(repo, pfad)
        ziel.parentFile?.mkdirs()
        val teil = File(ziel.path + ".teil")
        (cr.openInputStream(docUri(repo, pfad)) ?: throw FileNotFoundException(pfad)).use { ein -> teil.outputStream().use { aus ->
            val p = ByteArray(64 * 1024); var s = 0L
            while (true) { val n = ein.read(p); if (n < 0) break; aus.write(p, 0, n); s += n; fortschritt(s, g) }
        } }
        if (!teil.renameTo(ziel)) { teil.copyTo(ziel, true); teil.delete() }
        Unit
    }

    override suspend fun hochladen(repo: String, ordner: String, name: String, groesse: Long, daten: () -> InputStream,
                                   ersetzen: Boolean, ueberschreiben: Boolean, fortschritt: (Long, Long) -> Unit): String = withContext(Dispatchers.IO) {
        ordnerAnlegen(repo, ordner)
        val o = norm(ordner)
        val pfad = (if (o == "/") "" else o) + "/" + name
        val vorhanden = runCatching { docUri(repo, pfad) }.getOrNull()
        val ziel = if (vorhanden != null && (ersetzen || ueberschreiben)) vorhanden else {
            val typ = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
            DocumentsContract.createDocument(cr, docUri(repo, o), typ, name) ?: throw NichtMoeglich("Datei ließ sich nicht anlegen")
        }
        (cr.openOutputStream(ziel, "wt") ?: throw NichtMoeglich("Nicht beschreibbar")).use { aus -> daten().use { ein ->
            val p = ByteArray(64 * 1024); var s = 0L
            while (true) { val n = ein.read(p); if (n < 0) break; aus.write(p, 0, n); s += n; fortschritt(s, groesse) }
        } }
        // Der tatsächliche Name (Android hängt bei Doppelten „ (1)“ an)
        val echt = cr.query(ziel, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else name } ?: name
        ids["$repo:${(if (o == "/") "" else o)}/$echt"] = DocumentsContract.getDocumentId(ziel)
        echt
    }
}

// ── Vorschaubilder von „Dieses Handy“: Android hält für Fotos und Videos fertige Vorschaubilder bereit (wie jede Galerie-App) –
// die holt Sortaurus direkt, statt jede Datei zu kopieren und selbst zu verkleinern. Große Ansichten: direkt aus der Datei dekodiert. ──
data class HandyBild(val repo: String, val pfad: String, val groesse: Int, val video: Boolean)

class HandyBildAbruf(private val d: HandyBild, private val o: coil.request.Options) : coil.fetch.Fetcher {
    override suspend fun fetch(): coil.fetch.FetchResult = withContext(Dispatchers.IO) {
        val s = Speicherorte.fuer(d.repo) as HandySpeicher
        val u = s.uri(d.repo, d.pfad)
        val cr = o.context.contentResolver
        val g = d.groesse
        val bild: android.graphics.Bitmap = (if (g <= 512 || d.video) {
            (if (Build.VERSION.SDK_INT >= 29) runCatching { cr.loadThumbnail(u, android.util.Size(g, g), null) }.getOrNull() else null)
                ?: runCatching { DocumentsContract.getDocumentThumbnail(cr, u, android.graphics.Point(g, g), null) }.getOrNull()
                // über die Medien-Kennung (Androids Galerie-Vorschau – klappt bei Videos, wo die Ordnerfreigabe nichts liefert)
                ?: (if (Build.VERSION.SDK_INT >= 30) runCatching { cr.loadThumbnail(MediaStore.getMediaUri(o.context, u)!!, android.util.Size(g, g), null) }.getOrNull() else null)
        } else null) ?: (if (d.video) standbild(u, g) else dekodieren(cr, u, g)) ?: throw java.io.IOException("Kein Bild: ${d.pfad}")
        coil.fetch.DrawableResult(android.graphics.drawable.BitmapDrawable(o.context.resources, bild), isSampled = true, dataSource = coil.decode.DataSource.DISK)
    }

    // Video: ein Bild aus der ersten Sekunde, verkleinert
    private fun standbild(u: Uri, g: Int): android.graphics.Bitmap? = runCatching {
        val r = android.media.MediaMetadataRetriever()
        try {
            r.setDataSource(o.context, u)
            val b = (if (Build.VERSION.SDK_INT >= 27) r.getScaledFrameAtTime(1_000_000, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, g, g) else null)
                ?: r.getFrameAtTime(1_000_000, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            b
        } finally { runCatching { r.release() } }
    }.getOrNull()

    // direkt vom Speicher, passend verkleinert und richtig gedreht (ImageDecoder beachtet die EXIF-Drehung)
    private fun dekodieren(cr: android.content.ContentResolver, u: Uri, g: Int): android.graphics.Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT >= 28) android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(cr, u)) { dec, info, _ ->
            val k = minOf(info.size.width, info.size.height)
            if (k > g) { val f = g.toFloat() / k; dec.setTargetSize((info.size.width * f).toInt().coerceAtLeast(1), (info.size.height * f).toInt().coerceAtLeast(1)) }
            dec.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
        } else {
            val grenzen = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            cr.openInputStream(u)?.use { android.graphics.BitmapFactory.decodeStream(it, null, grenzen) }
            var stufe = 1
            while (minOf(grenzen.outWidth, grenzen.outHeight) / (stufe * 2) >= g) stufe *= 2
            val roh = cr.openInputStream(u)?.use { android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = stufe }) }
            val kopf = cr.openInputStream(u)?.use { ein -> ByteArray(65_536).let { b -> b.copyOf(ein.read(b).coerceAtLeast(0)) } } ?: ByteArray(0)
            roh?.let { FotoOriginale.drehen(it, FotoExif.lesen(Puffer(kopf, kopf.size.toLong(), null))?.ausrichtung ?: 1) }
        }
    }.getOrNull()

    class Fabrik : coil.fetch.Fetcher.Factory<HandyBild> {
        override fun create(data: HandyBild, options: coil.request.Options, imageLoader: coil.ImageLoader): coil.fetch.Fetcher = HandyBildAbruf(data, options)
    }
}

fun istHandyAblage(repo: String) = runCatching { Speicherorte.fuer(repo) is HandySpeicher }.getOrDefault(false)
