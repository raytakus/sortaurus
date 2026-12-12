package de.herdenzentrale.cloud

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

// Hintergrund-Arbeiten des Musikbereichs (Einlesen, Netz, Speichern) – unabhängig von Bildschirmen
val musikScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
// Für Aktionen, die weiterlaufen sollen, auch wenn der Bildschirm, der sie gestartet hat, verschwindet (Löschen aus der Auswahl …)
val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

// ── Musikdatei stückweise über das Netz lesen (HTTP-Range), für MediaMetadataRetriever ──
// Gelesen wird nur, was der Retriever braucht: meist der Anfang der Datei (Tags, Cover), bei manchen Formaten das Ende.
class FernDatei(private val url: String, private val groesse: Long) : MediaDataSource() {
    private val block = 256 * 1024
    private val bloecke = object : LinkedHashMap<Long, ByteArray>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?) = size > 24
    }
    var gelesen = 0L; private set

    override fun getSize(): Long = groesse

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= groesse) return -1
        var kopiert = 0
        while (kopiert < size && position + kopiert < groesse) {
            val p = position + kopiert
            val nr = p / block
            val b = bloecke[nr] ?: laden(nr).also { bloecke[nr] = it }
            val drin = (p - nr * block).toInt()
            val n = minOf(size - kopiert, b.size - drin)
            if (n <= 0) break
            System.arraycopy(b, drin, buffer, offset + kopiert, n)
            kopiert += n
        }
        return if (kopiert == 0) -1 else kopiert
    }

    private fun laden(nr: Long): ByteArray {
        val von = nr * block
        val bis = minOf(groesse, von + block) - 1
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 30_000
            setRequestProperty("Range", "bytes=$von-$bis")
        }
        try {
            val laenge = (bis - von + 1).toInt()
            val ein = c.inputStream
            // Kann der Server keine Bereiche (200 statt 206), bis zur Stelle überspringen
            if (c.responseCode == 200) { var weg = von; while (weg > 0) { val s = ein.skip(weg); if (s <= 0) break; weg -= s } }
            val daten = ByteArray(laenge)
            var n = 0
            while (n < laenge) { val r = ein.read(daten, n, laenge - n); if (r < 0) break; n += r }
            gelesen += n
            return if (n == laenge) daten else daten.copyOf(n)
        } finally { c.disconnect() }
    }

    override fun close() { bloecke.clear() }
}

object Einlesen {
    val AUDIO = setOf("mp3", "m4a", "m4b", "aac", "ogg", "oga", "opus", "flac", "wav", "wma", "mka", "aiff", "aif", "alac")
    private val BILDNAMEN = listOf("cover", "folder", "front", "albumart", "album", "albumartsmall", "thumb")
    private val HOERBUCH_ORDNER = Regex("(?i)(hörbüch|hörbuch|hoerbuch|hörspiel|hoerspiel|audiobook|audio book|podcast)")
    private val HOERBUCH_GENRE = Regex("(?i)(hörbuch|hoerbuch|hörspiel|hoerspiel|audiobook|audio book|spoken|podcast|speech)")
    private val NUMMER_VORNE = Regex("^(\\d{1,3})\\s*[-._)]?\\s+")
    private var job: Job? = null
    val laeuft get() = job?.isActive == true

    // Läuft als Android-Hintergrundarbeit (überlebt das Schließen der App, macht nach einem Abbruch beim gemerkten Stand weiter)
    fun starten(c: Context, voll: Boolean = false) = Hintergrund.einlesen(c, "musik", voll)
    fun direkt(c: Context, voll: Boolean = false) {
        val o = Musik.ordner.value ?: return
        if (laeuft) return
        val app = c.applicationContext
        job = musikScope.launch {
            try { laufen(app, o, voll) }
            catch (e: Exception) { android.util.Log.w("CloudMusik", "Einlesen", e); Musik.einlesen.value = null; Meldungen.zeigen("Musik nicht eingelesen: ${e.message}") }
            finally { Musik.einlesen.value = null; Musik.fortschritt.value = null }
        }
    }

    // Nur Neues, wenn der letzte Lauf länger her ist
    fun beiBedarf(c: Context) {
        val k = Musik.katalog.value
        if (k == null || System.currentTimeMillis() - k.stand > 6 * 3600_000L) starten(c)
        else musikScope.launch { runCatching { Playlisten.allesLaden(k) } }
    }

    private suspend fun laufen(c: Context, o: MusikOrdner, voll: Boolean) {
        Musik.einlesen.value = "Prüfe den Musikordner …"
        // 1. Katalog eines anderen Geräts übernehmen, wenn er neuer ist
        var alt = Musik.katalog.value.takeIf { !voll }
        if (!voll) wolkeLesen(o, alt?.stand ?: 0)?.let { w -> if (alt == null || w.stand > alt!!.stand) { alt = w; Musik.katalogSetzen(w) } }

        // 2. Hat sich seit dem letzten Mal etwas geändert? (Seafile-Kennung des Ordners)
        val wurzel = Api.ordnerMitKennung(o.repo, o.pfad, alt?.wurzelKennung)
        if (wurzel.eintraege == null && alt != null) {
            Musik.katalogSetzen(alt!!.mit(stand = System.currentTimeMillis()))
            Playlisten.allesLaden(Musik.katalog.value!!)
            MusikNetz.ergaenzenStarten(c)
            return
        }
        val a = alt
        val kennungen = HashMap<String, String>()
        val bilder = HashMap<String, String>()
        val texte = HashSet<String>()
        val listen = ArrayList<String>()
        val dateien = ArrayList<Pair<String, Eintrag>>()
        val behalten = ArrayList<Stueck>()
        wurzel.kennung?.let { kennungen[o.pfad] = it }

        fun bearbeiten(ordner: String, eintraege: List<Eintrag>, offen: MutableList<Pair<String, String>>) {
            for (e in eintraege) {
                if (e.name.startsWith(".")) continue
                val pfad = ordner.trimEnd('/') + "/" + e.name
                if (e.ordner) {
                    if (a != null && a.ordnerKennungen[pfad] == e.dateiId && e.dateiId.isNotEmpty()) {
                        // Unveränderter Unterbaum: alles aus dem alten Katalog übernehmen
                        val vorne = "$pfad/"
                        a.ordnerKennungen.forEach { (p, k) -> if (p == pfad || p.startsWith(vorne)) kennungen[p] = k }
                        a.ordnerBilder.forEach { (p, b) -> if (p == pfad || p.startsWith(vorne)) bilder[p] = b }
                        texte += a.songtexte.filter { it.startsWith(vorne) }
                        listen += a.playlistDateien.filter { it.startsWith(vorne) }
                        behalten += a.rohStuecke.filter { it.pfad.startsWith(vorne) }
                    } else offen += pfad to e.dateiId
                } else {
                    val endung = e.name.substringAfterLast('.', "").lowercase()
                    val stamm = e.name.substringBeforeLast('.').lowercase()
                    when {
                        endung in AUDIO -> dateien += ordner to e
                        endung in setOf("jpg", "jpeg", "png", "webp") && BILDNAMEN.any { stamm.startsWith(it) } -> {
                            val bisher = bilder[ordner]
                            val rang = { n: String -> BILDNAMEN.indexOfFirst { n.substringAfterLast('/').substringBeforeLast('.').lowercase().startsWith(it) } }
                            if (bisher == null || rang(pfad) < rang(bisher)) bilder[ordner] = pfad
                        }
                        endung == "lrc" -> texte += pfad
                        endung == "m3u" || endung == "m3u8" -> listen += pfad
                    }
                }
            }
        }

        // 3. Geänderte Ordner durchgehen (je 4 gleichzeitig)
        val offen = mutableListOf<Pair<String, String>>()
        bearbeiten(o.pfad, wurzel.eintraege ?: emptyList(), offen)
        var gezaehlt = 1
        while (offen.isNotEmpty()) {
            val stapel = offen.take(4); repeat(stapel.size) { offen.removeAt(0) }
            val ergebnisse = coroutineScope { Semaphore(8).let { s8 -> stapel.map { (p, _) -> async { s8.withPermit { p to runCatching { Api.ordnerMitKennung(o.repo, p) }.getOrNull() } } }.awaitAll() } }
            for ((p, stand) in ergebnisse) {
                val eintraege = stand?.eintraege ?: continue
                stand.kennung?.let { kennungen[p] = it }
                bearbeiten(p, eintraege, offen)
            }
            gezaehlt += stapel.size
            Musik.einlesen.value = "Durchsuche Ordner … ($gezaehlt)"
        }

        // 4. Musikdateien: Unveränderte übernehmen, neue/geänderte lesen
        val altNachPfad = a?.nachPfad ?: emptyMap()
        val fertig = java.util.Collections.synchronizedList(ArrayList<Stueck>(behalten))
        val neu = ArrayList<Pair<String, Eintrag>>()
        for ((ordner, e) in dateien) {
            val pfad = ordner.trimEnd('/') + "/" + e.name
            val s = altNachPfad[pfad]
            if (s != null && s.id == e.dateiId) fertig += s else neu += ordner to e
        }
        val cover = HashMap(a?.cover ?: emptyMap())
        val neueCover = java.util.Collections.synchronizedSet(HashSet<String>())
        // Server schaffen 8 Anfragen gleichzeitig gut (früher 4); Handy-Ordner lesen lokal
        val sperre = Semaphore(8)
        var gelesen = 0
        val zwischen = { versucht: Map<String, Long> ->
            Musik.katalogSetzen(Katalog(o, synchronized(fertig) { fertig.toList() }, kennungen.toMap(), a?.wurzelKennung, a?.stand ?: 0, synchronized(cover) { cover.toMap() },
                a?.kuenstlerBilder ?: emptyMap(), a?.genreErgaenzt ?: emptyMap(), versucht, bilder.toMap(), texte.toSet(), listen.toList(), wurzel.schreibbar,
                a?.korrekturen ?: emptyMap(), a?.kuenstlerNamen ?: emptyMap()), speichern = false)
        }
        if (neu.isNotEmpty()) {
            Musik.einlesen.value = "Lese Musikdateien · 0 von ${neu.size}"
            Musik.fortschritt.value = 0f
            coroutineScope {
                neu.map { (ordner, e) ->
                    async(Dispatchers.IO) {
                        sperre.withPermit {
                            val pfad = ordner.trimEnd('/') + "/" + e.name
                            val (s, bild) = runCatching { lesen(o, pfad, e) }.getOrElse { android.util.Log.w("CloudMusik", "Tags $pfad", it); ersatz(o, pfad, e) to null }
                            fertig += s
                            if (bild != null) synchronized(cover) {
                                if (cover[s.albumSchluessel] == null) coverSpeichern(bild, s.albumSchluessel)?.let { k -> cover[s.albumSchluessel] = k; neueCover += k }
                            }
                            synchronized(this@Einlesen) {
                                gelesen++
                                Musik.einlesen.value = "Lese Musikdateien · $gelesen von ${neu.size}"
                                Musik.fortschritt.value = gelesen.toFloat() / neu.size
                                if (gelesen % 40 == 0) zwischen(a?.versucht ?: emptyMap())
                            }
                        }
                    }
                }.awaitAll()
            }
        }

        // 5. Alben ohne eingebettetes Cover: Bild im Ordner (cover.jpg …) nehmen
        val zwischenKatalog = Katalog(o, fertig.toList(), kennungen, wurzel.kennung, System.currentTimeMillis(), cover, a?.kuenstlerBilder ?: emptyMap(),
            a?.genreErgaenzt ?: emptyMap(), a?.versucht ?: emptyMap(), bilder, texte, listen, wurzel.schreibbar, a?.korrekturen ?: emptyMap(), a?.kuenstlerNamen ?: emptyMap())
        val ohne = zwischenKatalog.alben.filter { cover[it.schluessel] == null }
        if (ohne.isNotEmpty()) Musik.einlesen.value = "Suche Cover in den Ordnern …"
        for (album in ohne) {
            val bildPfad = bilder[album.stuecke.first().ordner] ?: bilder[album.ordner] ?: continue
            runCatching { Api.bytesLaden(o.repo, bildPfad) }.getOrNull()?.let { b ->
                coverSpeichern(b, album.schluessel)?.let { k -> cover[album.schluessel] = k; neueCover += k }
            }
        }
        // Verwaiste Cover-Zuordnungen entfernen
        val alleAlben = zwischenKatalog.alben.map { it.schluessel }.toSet()
        cover.keys.retainAll(alleAlben)

        val k = zwischenKatalog.mit(cover = cover.toMap())
        Musik.katalogSetzen(k)
        Musik.einlesen.value = "Speichere den Katalog …"
        if (k.schreibbar) runCatching { wolkeSchreiben(k, neueCover) }.onFailure { android.util.Log.w("CloudMusik", "Katalog in die Cloud", it) }
        Playlisten.allesLaden(k)
        Musik.einlesen.value = null
        MusikNetz.ergaenzenStarten(c)
    }

    // Tags einer Datei lesen; liefert das Stück und ggf. das eingebettete Cover
    private suspend fun lesen(o: MusikOrdner, pfad: String, e: Eintrag): Pair<Stueck, ByteArray?> {
        val link = Api.downloadLink(o.repo, pfad)
        return withContext(Dispatchers.IO) {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(FernDatei(link, e.groesse))
                fun t(k: Int) = r.extractMetadata(k)?.trim().orEmpty()
                val basis = ersatz(o, pfad, e)
                val titel = t(MediaMetadataRetriever.METADATA_KEY_TITLE).ifEmpty { basis.titel }
                val kuenstler = t(MediaMetadataRetriever.METADATA_KEY_ARTIST).ifEmpty { basis.kuenstler }
                val album = t(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                val albumK = t(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
                val genre = genreName(t(MediaMetadataRetriever.METADATA_KEY_GENRE))
                val jahr = (t(MediaMetadataRetriever.METADATA_KEY_YEAR).ifEmpty { t(MediaMetadataRetriever.METADATA_KEY_DATE) })
                    .let { Regex("(\\d{4})").find(it)?.value?.toIntOrNull() ?: 0 }
                val nr = t(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER).substringBefore('/').trim().toIntOrNull() ?: basis.nr
                val cd = t(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER).substringBefore('/').trim().toIntOrNull() ?: 0
                val dauer = t(MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull() ?: 0L
                val hoer = basis.hoerbuch || HOERBUCH_GENRE.containsMatchIn(genre) || HOERBUCH_GENRE.containsMatchIn(t(MediaMetadataRetriever.METADATA_KEY_GENRE))
                Stueck(pfad, e.dateiId, e.groesse, e.geaendert, titel, kuenstler, album, albumK, genre, jahr, nr, cd, dauer, hoer) to r.embeddedPicture
            } finally { runCatching { r.release() } }
        }
    }

    // Ohne lesbare Tags: Angaben aus Datei- und Ordnernamen („01 - Titel.mp3“ in „Künstler/Album/“)
    private fun ersatz(o: MusikOrdner, pfad: String, e: Eintrag): Stueck {
        val stamm = e.name.substringBeforeLast('.')
        val nr = NUMMER_VORNE.find(stamm)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val titel = stamm.replace(NUMMER_VORNE, "").ifBlank { stamm }
        val ordner = pfad.substringBeforeLast('/')
        val albumOrd = albumOrdner(ordner)
        val wurzel = o.pfad.trimEnd('/')
        val eltern = albumOrd.substringBeforeLast('/')
        val kuenstler = if (albumOrd != wurzel && eltern.length > wurzel.length) eltern.substringAfterLast('/') else ""
        val relativ = pfad.removePrefix(wurzel)
        val hoer = e.name.lowercase().endsWith(".m4b") || HOERBUCH_ORDNER.containsMatchIn(relativ.substringBeforeLast('/'))
        return Stueck(pfad, e.dateiId, e.groesse, e.geaendert, titel, kuenstler, "", "", "", 0, nr, 0, 0, hoer)
    }

    // Cover verkleinern (600 px) und unter einer festen Kennung speichern – gleiche Kennung auf allen Geräten
    fun coverSpeichern(bytes: ByteArray, albumSchluessel: String): String? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0) return null
        var stufe = 1
        while (o.outWidth / (stufe * 2) >= 600 && o.outHeight / (stufe * 2) >= 600) stufe *= 2
        val bild = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = stufe }) ?: return null
        val seite = minOf(bild.width, bild.height)
        val quadrat = Bitmap.createBitmap(bild, (bild.width - seite) / 2, (bild.height - seite) / 2, seite, seite)
        val klein = if (seite > 600) Bitmap.createScaledBitmap(quadrat, 600, 600, true) else quadrat
        val k = kurzHash(albumSchluessel)
        Musik.coverDatei(k).outputStream().use { klein.compress(Bitmap.CompressFormat.JPEG, 86, it) }
        Musik.version.value++
        k
    }.getOrNull()

    // ── Katalog in der Cloud: <Musikordner>/.cloud-musik/katalog.json.gz und cover/<kennung>.jpg ──
    // nur laden, wenn die Datei in der Cloud neuer ist als der Stand auf dem Handy
    private suspend fun wolkeLesen(o: MusikOrdner, seit: Long = 0): Katalog? = runCatching {
        val liste = Api.ordner(o.repo, o.datenPfad)
        val eintrag = liste.firstOrNull { it.name == "katalog.json.gz" } ?: return null
        if (seit > 0 && eintrag.geaendert * 1000 <= seit) return null
        val bytes = Api.bytesLaden(o.repo, o.datenPfad + "/katalog.json.gz")
        val text = GZIPInputStream(bytes.inputStream()).bufferedReader().use { it.readText() }
        Katalog.aus(JSONObject(text), schreibbar = true)?.takeIf { it.ordner.schluessel == o.schluessel || it.ordner.pfad == o.pfad }
            ?.let { it.mit(stand = maxOf(it.stand, eintrag.geaendert * 1000 - 1)) }
            ?.let { Katalog(o, it.rohStuecke, it.ordnerKennungen, it.wurzelKennung, it.stand, it.cover, it.kuenstlerBilder, it.genreErgaenzt,
                it.versucht, it.ordnerBilder, it.songtexte, it.playlistDateien, it.schreibbar, it.korrekturen, it.kuenstlerNamen) }
    }.getOrNull()

    suspend fun wolkeSchreiben(k: Katalog, neueCover: Collection<String>) {
        val o = k.ordner
        Api.ordnerAnlegen(o.repo, o.datenPfad + "/cover")
        for (kennung in neueCover.toList()) {
            val f = Musik.coverDatei(kennung)
            if (f.isFile) runCatching { Api.bytesSpeichern(o.repo, o.datenPfad + "/cover", "$kennung.jpg", f.readBytes()) }
        }
        val gepackt = ByteArrayOutputStream().also { b -> GZIPOutputStream(b).use { it.write(k.json().toString().toByteArray()) } }.toByteArray()
        Api.bytesSpeichern(o.repo, o.datenPfad, "katalog.json.gz", gepackt)
    }
}
