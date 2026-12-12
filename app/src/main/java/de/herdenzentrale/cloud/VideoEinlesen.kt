package de.herdenzentrale.cloud

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.inspector.MetadataRetriever
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.coroutines.resume

// ── Videoordner einlesen: Dateien finden, technische Angaben und Standbilder lesen, Katalog speichern ──
// Wie bei der Musik: nur geänderte Ordner werden durchsucht (Seafile-Ordnerkennung), nur neue Dateien gelesen.
object VideoEinlesen {
    val VIDEO = setOf("mp4", "m4v", "mkv", "mov", "avi", "webm", "ts", "m2ts", "mts", "wmv", "mpg", "mpeg", "3gp", "flv", "ogv")
    val UNTERTITEL = setOf("srt", "ass", "ssa", "vtt")
    private val BILD = setOf("jpg", "jpeg", "png", "webp")
    private var job: Job? = null
    val laeuft get() = job?.isActive == true

    // Läuft als Android-Hintergrundarbeit (überlebt das Schließen der App, macht nach einem Abbruch beim gemerkten Stand weiter)
    fun starten(c: Context, voll: Boolean = false) = Hintergrund.einlesen(c, "videos", voll)
    fun direkt(c: Context, voll: Boolean = false) {
        if (laeuft || Videos.ordner.isEmpty()) return
        val app = c.applicationContext
        job = musikScope.launch {
            try {
                for (o in Videos.ordner.toList()) {
                    try { laufen(app, o, voll) }
                    catch (e: Exception) { android.util.Log.w("CloudVideo", "Einlesen ${o.pfad}", e); Meldungen.zeigen("„${o.name}“ nicht eingelesen: ${e.message}") }
                }
                Videos.einlesen.value = null; Videos.fortschritt.value = null
                VideoNetz.ergaenzen(app)
            } finally { Videos.einlesen.value = null; Videos.fortschritt.value = null }
        }
    }

    fun beiBedarf(c: Context) {
        val alt = Videos.ordner.any { o -> Videos.kataloge[o.schluessel].let { it == null || System.currentTimeMillis() - it.stand > 6 * 3600_000L } }
        if (alt) starten(c) else musikScope.launch { runCatching { VideoNetz.ergaenzen(c.applicationContext) } }
    }

    private suspend fun laufen(c: Context, o: VideoOrdner, voll: Boolean) {
        Videos.einlesen.value = "Prüfe „${o.name}“ …"
        var alt = Videos.kataloge[o.schluessel].takeIf { !voll }
        if (!voll) wolkeLesen(o, alt?.stand ?: 0)?.let { w -> if (alt == null || w.stand > alt!!.stand) { alt = w; Videos.katalogSetzen(w) } }

        val wurzel = Api.ordnerMitKennung(o.repo, o.pfad, alt?.wurzelKennung)
        if (wurzel.eintraege == null && alt != null) { Videos.katalogSetzen(alt!!.mit(stand = System.currentTimeMillis())); return }
        val a = alt
        val kennungen = HashMap<String, String>()
        val bilder = HashMap<String, MutableList<String>>()
        val untertitel = HashMap<String, MutableList<String>>()       // Ordner → Untertiteldateien
        val gefunden = ArrayList<Eintrag>()
        val pfade = ArrayList<String>()
        val behalten = ArrayList<VideoDatei>()
        wurzel.kennung?.let { kennungen[o.pfad] = it }

        fun bearbeiten(ordner: String, eintraege: List<Eintrag>, offen: MutableList<String>) {
            for (e in eintraege) {
                if (e.name.startsWith(".")) continue
                val pfad = ordner.trimEnd('/') + "/" + e.name
                if (e.ordner) {
                    if (o.bereich == Bereich.KINO && Namen.EXTRAS.matches(e.name)) continue
                    if (a != null && e.dateiId.isNotEmpty() && a.ordnerKennungen[pfad] == e.dateiId) {
                        val vorne = "$pfad/"
                        a.ordnerKennungen.forEach { (p, k) -> if (p == pfad || p.startsWith(vorne)) kennungen[p] = k }
                        a.ordnerBilder.forEach { (p, l) -> if (p == pfad || p.startsWith(vorne)) bilder[p] = l.toMutableList() }
                        behalten += a.dateien.filter { it.pfad.startsWith(vorne) }
                    } else offen += pfad
                } else {
                    val endung = e.name.substringAfterLast('.', "").lowercase()
                    when {
                        endung in VIDEO && !(o.bereich == Bereich.KINO && e.name.lowercase().contains("sample") && e.groesse < 300_000_000) -> { gefunden += e; pfade += pfad }
                        endung in UNTERTITEL -> untertitel.getOrPut(ordner) { ArrayList() } += pfad
                        endung in BILD -> bilder.getOrPut(ordner) { ArrayList() } += pfad
                    }
                }
            }
        }

        val offen = mutableListOf<String>()
        bearbeiten(o.pfad, wurzel.eintraege ?: emptyList(), offen)
        var gezaehlt = 1
        while (offen.isNotEmpty()) {
            val stapel = offen.take(4); repeat(stapel.size) { offen.removeAt(0) }
            val ergebnisse = coroutineScope { Semaphore(8).let { s8 -> stapel.map { p -> async { s8.withPermit { p to runCatching { Api.ordnerMitKennung(o.repo, p) }.getOrNull() } } }.awaitAll() } }
            for ((p, stand) in ergebnisse) {
                val eintraege = stand?.eintraege ?: continue
                stand.kennung?.let { kennungen[p] = it }
                bearbeiten(p, eintraege, offen)
            }
            gezaehlt += stapel.size
            Videos.einlesen.value = "Durchsuche „${o.name}“ … ($gezaehlt Ordner)"
        }

        // Untertitel einer Datei: gleicher Name vorne („Film.de.srt“, „Film.forced.srt“), im selben Ordner oder in „Subs/“
        fun untertitelZu(pfad: String): List<String> {
            val ordner = pfad.substringBeforeLast('/')
            val stamm = pfad.substringAfterLast('/').substringBeforeLast('.').lowercase()
            val hier = untertitel[ordner].orEmpty().filter { it.substringAfterLast('/').lowercase().startsWith(stamm) }
            val subs = untertitel.filterKeys { it.substringBeforeLast('/') == ordner && it.substringAfterLast('/').lowercase() in setOf("subs", "subtitles", "untertitel") }
                .values.flatten().filter { it.substringAfterLast('/').lowercase().let { n -> n.startsWith(stamm) || !Regex("s\\d{1,2}e\\d{1,3}").containsMatchIn(n) } }
            return (hier + subs).distinct()
        }

        val altNachPfad = a?.nachPfad ?: emptyMap()
        val fertig = java.util.Collections.synchronizedList(ArrayList<VideoDatei>())
        behalten.forEach { d -> fertig += d.copy(untertitel = if (untertitel.isEmpty()) d.untertitel else untertitelZu(d.pfad).ifEmpty { d.untertitel }) }
        val neu = ArrayList<VideoDatei>()
        for ((i, e) in gefunden.withIndex()) {
            val pfad = pfade[i]
            val vorher = altNachPfad[pfad]
            val ut = untertitelZu(pfad)
            if (vorher != null && vorher.id == e.dateiId && vorher.gelesen) fertig += vorher.copy(untertitel = ut)
            else neu += VideoDatei(o.repo, pfad, e.dateiId, e.groesse, e.geaendert, untertitel = ut, aufgenommen = datumAusName(e.name))
        }
        val zwischen = {
            Videos.katalogSetzen(VideoKatalog(o, synchronized(fertig) { fertig.toList() } + neu.filter { n -> synchronized(fertig) { fertig.none { it.pfad == n.pfad } } },
                a?.werke ?: emptyMap(), a?.ereignisse ?: emptyMap(), bilder, kennungen.toMap(), a?.wurzelKennung, a?.stand ?: 0, wurzel.schreibbar), speichern = false)
        }
        val neueBilder = java.util.Collections.synchronizedSet(HashSet<String>())
        if (neu.isNotEmpty()) {
            zwischen()
            Videos.einlesen.value = "Lese Videos · 0 von ${neu.size}"
            Videos.fortschritt.value = 0f
            val sperre = Semaphore(3)
            var gelesen = 0
            coroutineScope {
                neu.map { d ->
                    async(Dispatchers.IO) {
                        sperre.withPermit {
                            val ergebnis = runCatching { lesen(c, o, d) }.getOrElse { android.util.Log.w("CloudVideo", "Lesen ${d.pfad}", it); d.copy(gelesen = true) }
                            ergebnis.bild?.let { if (it != d.bild) neueBilder += it }
                            fertig += ergebnis
                            synchronized(this@VideoEinlesen) {
                                gelesen++
                                Videos.einlesen.value = "Lese Videos · $gelesen von ${neu.size}"
                                Videos.fortschritt.value = gelesen.toFloat() / neu.size
                                if (gelesen % 12 == 0) zwischen()
                            }
                        }
                    }
                }.awaitAll()
            }
        }
        var k = VideoKatalog(o, fertig.toList().distinctBy { it.pfad }, a?.werke ?: emptyMap(), a?.ereignisse ?: emptyMap(), bilder,
            kennungen, wurzel.kennung, System.currentTimeMillis(), wurzel.schreibbar)
        if (o.bereich == Bereich.ERINNERUNGEN) k = orteErgaenzen(c, k)
        Videos.katalogSetzen(k)
        Videos.einlesen.value = "Speichere „${o.name}“ …"
        if (k.schreibbar) runCatching { wolkeSchreiben(k, neueBilder) }.onFailure { android.util.Log.w("CloudVideo", "Katalog in die Cloud", it) }
    }

    // ── Eine Datei lesen: Spuren (über die Abspiel-Bibliothek), Maße, Datum, Ort, Standbild ──
    private suspend fun lesen(c: Context, o: VideoOrdner, d: VideoDatei): VideoDatei {
        val (spuren, video) = runCatching { spurenLesen(c, o.repo, d.pfad) }.getOrElse { android.util.Log.w("CloudVideo", "Spuren ${d.pfad}", it); emptyList<Spur>() to ("" to false) }
        val link = Api.downloadLink(o.repo, d.pfad)
        return withContext(Dispatchers.IO) {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(FernDatei(link, d.groesse))
                fun t(k: Int) = r.extractMetadata(k)?.trim().orEmpty()
                val dauer = t(MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull() ?: 0L
                val breite = t(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toIntOrNull() ?: 0
                val hoehe = t(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toIntOrNull() ?: 0
                val drehung = t(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION).toIntOrNull() ?: 0
                val datum = datumLesen(t(MediaMetadataRetriever.METADATA_KEY_DATE)).takeIf { it > 0 } ?: d.aufgenommen
                val (lat, lon) = ortLesen(t(MediaMetadataRetriever.METADATA_KEY_LOCATION))
                // Standbild: Erinnerungen zwei Kandidaten (das bessere gewinnt), Kino eines nach dem Vorspann
                val stellen = if (o.bereich == Bereich.ERINNERUNGEN) listOf(0.25, 0.55) else listOf(0.12)
                var bestes: Bitmap? = null; var wert = -1
                for (anteil in stellen) {
                    val us = (if (dauer > 0) (dauer * anteil).toLong() else 1000L) * 1000
                    val b = runCatching { standbild(r, us) }.getOrNull() ?: continue
                    val w = bildWert(b)
                    if (w > wert) { bestes = b; wert = w }
                }
                val kennung = bestes?.let { b -> kurzHash("bild:" + d.pfad + ":" + d.id).also { k -> bildSpeichern(b, k, 960) } }
                d.copy(dauer = dauer, breite = breite, hoehe = hoehe, drehung = drehung, vcodec = video.first, hdr = video.second, spuren = spuren,
                    aufgenommen = datum, breitengrad = lat, laengengrad = lon, bild = kennung, bildWert = maxOf(wert, 0), gelesen = true)
            } finally { runCatching { r.release() } }
        }
    }

    private fun standbild(r: MediaMetadataRetriever, us: Long): Bitmap? =
        if (Build.VERSION.SDK_INT >= 27) r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 960, 960)
        else r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)

    // Wie „gut“ ist ein Standbild? Kontrast zählt, zu dunkel oder zu hell (Schwarzbild, Überblendung) bestraft
    fun bildWert(b: Bitmap): Int {
        val klein = Bitmap.createScaledBitmap(b, 32, 18, true)
        val px = IntArray(32 * 18); klein.getPixels(px, 0, 32, 0, 0, 32, 18)
        val l = px.map { p -> ((p shr 16 and 0xff) * 299 + (p shr 8 and 0xff) * 587 + (p and 0xff) * 114) / 1000 }
        val mittel = l.average()
        val streuung = kotlin.math.sqrt(l.sumOf { (it - mittel) * (it - mittel) } / l.size)
        val strafe = when { mittel < 35 -> 0.2; mittel < 60 -> 0.6; mittel > 225 -> 0.3; else -> 1.0 }
        return (streuung * strafe * 10).toInt()
    }

    @OptIn(UnstableApi::class)
    private fun spurenLesen(c: Context, repo: String, pfad: String): Pair<List<Spur>, Pair<String, Boolean>> {
        val item = MediaItem.fromUri(MusikQuelle.uri(repo, pfad))
        val mr = MetadataRetriever.Builder(c, item).setMediaSourceFactory(DefaultMediaSourceFactory(c).setDataSourceFactory(MusikCache.netz(c))).build()
        try {
            val gruppen = mr.retrieveTrackGroups().get(90, TimeUnit.SECONDS)
            val spuren = ArrayList<Spur>()
            var vcodec = ""; var hdr = false
            for (i in 0 until gruppen.length) {
                val f = gruppen[i].getFormat(0)
                val mime = f.sampleMimeType ?: continue
                when {
                    MimeTypes.isVideo(mime) -> if (vcodec.isEmpty()) {
                        vcodec = codecName(mime)
                        hdr = f.colorInfo?.colorTransfer.let { it == C.COLOR_TRANSFER_ST2084 || it == C.COLOR_TRANSFER_HLG } || mime == MimeTypes.VIDEO_DOLBY_VISION
                    }
                    MimeTypes.isAudio(mime) -> spuren += Spur("a", f.language ?: "", codecName(mime), maxOf(f.channelCount, 0), f.label ?: "")
                    MimeTypes.isText(mime) || mime.startsWith("application/") -> spuren += Spur("u", f.language ?: "", codecName(mime), 0,
                        f.label ?: (if (f.selectionFlags and C.SELECTION_FLAG_FORCED != 0) "Erzwungen" else ""))
                }
            }
            return spuren to (vcodec to hdr)
        } finally { runCatching { mr.close() } }
    }

    fun codecName(mime: String): String = when (mime) {
        MimeTypes.VIDEO_H264 -> "H.264"; MimeTypes.VIDEO_H265 -> "HEVC"; MimeTypes.VIDEO_AV1 -> "AV1"; MimeTypes.VIDEO_VP9 -> "VP9"
        MimeTypes.VIDEO_VP8 -> "VP8"; MimeTypes.VIDEO_MP4V -> "MPEG-4"; MimeTypes.VIDEO_MPEG2 -> "MPEG-2"; MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision"
        MimeTypes.AUDIO_AAC -> "AAC"; MimeTypes.AUDIO_AC3 -> "Dolby Digital"; MimeTypes.AUDIO_E_AC3 -> "Dolby Digital Plus"
        MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Atmos"; MimeTypes.AUDIO_AC4 -> "Dolby AC-4"; MimeTypes.AUDIO_TRUEHD -> "Dolby TrueHD"
        MimeTypes.AUDIO_DTS -> "DTS"; MimeTypes.AUDIO_DTS_HD -> "DTS-HD"; MimeTypes.AUDIO_DTS_EXPRESS -> "DTS Express"; MimeTypes.AUDIO_DTS_X -> "DTS:X"
        MimeTypes.AUDIO_MPEG -> "MP3"; MimeTypes.AUDIO_OPUS -> "Opus"; MimeTypes.AUDIO_VORBIS -> "Vorbis"; MimeTypes.AUDIO_FLAC -> "FLAC"
        MimeTypes.AUDIO_RAW -> "PCM"; MimeTypes.AUDIO_ALAC -> "ALAC"
        MimeTypes.APPLICATION_SUBRIP -> "SRT"; MimeTypes.TEXT_SSA -> "ASS"; MimeTypes.TEXT_VTT -> "WebVTT"; MimeTypes.APPLICATION_PGS -> "PGS"
        MimeTypes.APPLICATION_VOBSUB -> "VobSub"; MimeTypes.APPLICATION_DVBSUBS -> "DVB"; MimeTypes.APPLICATION_TX3G -> "Text"
        else -> mime.substringAfter('/').substringAfterLast('.').uppercase()
    }

    // Kamera-Datum: „20250712T143012.000Z“ (UTC)
    private fun datumLesen(s: String): Long {
        if (s.length < 15) return 0
        val fmt = SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val ms = runCatching { fmt.parse(s.take(15))?.time }.getOrNull() ?: return 0
        return if (ms < 946_684_800_000L) 0 else ms     // vor 2000 = Kamera ohne Uhr
    }

    // Aus dem Dateinamen: VID_20250712_143012, PXL_20250712_143012345, 2025-07-12 14.30.12 …
    fun datumAusName(name: String): Long {
        val m = Regex("((?:19|20)\\d{2})[-_.]?(\\d{2})[-_.]?(\\d{2})[ _T-]?(\\d{2})?[-_.:]?(\\d{2})?[-_.:]?(\\d{2})?").find(name) ?: return 0
        val (j, mo, t) = Triple(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        if (mo !in 1..12 || t !in 1..31) return 0
        val h = m.groupValues[4].toIntOrNull() ?: 12; val mi = m.groupValues[5].toIntOrNull() ?: 0; val se = m.groupValues[6].toIntOrNull() ?: 0
        return java.util.Calendar.getInstance().apply { set(j, mo - 1, t, h.coerceIn(0, 23), mi.coerceIn(0, 59), se.coerceIn(0, 59)); set(java.util.Calendar.MILLISECOND, 0) }.timeInMillis
    }

    // „+52.5200+013.4050/“ (ISO 6709)
    private fun ortLesen(s: String): Pair<Double?, Double?> {
        val m = Regex("([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)").find(s) ?: return null to null
        val lat = m.groupValues[1].toDoubleOrNull(); val lon = m.groupValues[2].toDoubleOrNull()
        return if (lat == null || lon == null || (lat == 0.0 && lon == 0.0)) null to null else lat to lon
    }

    // Erinnerungen: Ortsnamen aus GPS-Daten (Ortsliste in der App oder Photon, je nach Einstellung)
    private suspend fun orteErgaenzen(c: Context, k: VideoKatalog): VideoKatalog {
        if (!Videos.einstellung("orte", true)) return k
        if (k.dateien.none { it.ort == null && it.breitengrad != null && it.laengengrad != null }) return k
        Videos.einlesen.value = "Suche Orte …"
        val orte = HashMap<String, String?>()
        val mitOrt = k.dateien.map { d ->
            if (d.ort != null || d.breitengrad == null || d.laengengrad == null) d
            else {
                val key = "%.2f,%.2f".format(Locale.US, d.breitengrad, d.laengengrad)
                val ort = if (orte.containsKey(key)) orte[key] else Orte.suchen(c, d.breitengrad, d.laengengrad).also { orte[key] = it }
                d.copy(ort = ort)
            }
        }
        Orte.freigeben()
        return k.mit(dateien = mitOrt)
    }

    // Ortsnamen neu bestimmen (nach Wechsel zwischen Ortsliste und Photon): alle vergessen und neu suchen
    fun orteNeu(c: Context) {
        val app = c.applicationContext
        musikScope.launch {
            try {
                for (k in Videos.kataloge.values.filter { it.ordner.bereich == Bereich.ERINNERUNGEN }.toList()) {
                    val neu = orteErgaenzen(app, k.mit(dateien = k.dateien.map { if (it.ort != null) it.copy(ort = null) else it }, stand = System.currentTimeMillis()))
                    Videos.katalogSetzen(neu)
                    if (neu.schreibbar) runCatching { wolkeSchreiben(neu, emptySet()) }
                }
            } finally { Videos.einlesen.value = null }
        }
    }

    // Bild verkleinern und als JPEG unter fester Kennung ablegen
    fun bildSpeichern(b: Bitmap, kennung: String, maxBreite: Int) {
        val klein = if (b.width > maxBreite) Bitmap.createScaledBitmap(b, maxBreite, (b.height.toLong() * maxBreite / b.width).toInt().coerceAtLeast(1), true) else b
        val f = Videos.bildDatei(kennung)
        val tmp = java.io.File(f.path + ".teil")
        tmp.outputStream().use { klein.compress(Bitmap.CompressFormat.JPEG, 84, it) }
        tmp.renameTo(f)
        Videos.version.intValue++
    }

    fun bildSpeichern(bytes: ByteArray, kennung: String, maxBreite: Int): Boolean = runCatching {
        val opt = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opt)
        if (opt.outWidth <= 0) return false
        var stufe = 1
        while (opt.outWidth / (stufe * 2) >= maxBreite) stufe *= 2
        val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = stufe }) ?: return false
        bildSpeichern(b, kennung, maxBreite); true
    }.getOrDefault(false)

    // ── Katalog in der Cloud: <Ordner>/.cloud-video/katalog.json.gz und bilder/<kennung>.jpg ──
    private suspend fun wolkeLesen(o: VideoOrdner, seit: Long = 0): VideoKatalog? = runCatching {
        val eintrag = Api.ordner(o.repo, o.datenPfad).firstOrNull { it.name == "katalog.json.gz" } ?: return null
        if (seit > 0 && eintrag.geaendert * 1000 <= seit) return null
        val bytes = Api.bytesLaden(o.repo, o.datenPfad + "/katalog.json.gz")
        val text = GZIPInputStream(bytes.inputStream()).bufferedReader().use { it.readText() }
        VideoKatalog.aus(JSONObject(text), schreibbar = true)?.let { k ->
            VideoKatalog(o, k.dateien.map { it.copy(repo = o.repo) }, k.werke, k.ereignisse, k.ordnerBilder, k.ordnerKennungen, k.wurzelKennung,
                maxOf(k.stand, eintrag.geaendert * 1000 - 1), true)
        }
    }.getOrNull()

    suspend fun wolkeSchreiben(k: VideoKatalog, neueBilder: Collection<String>) {
        val o = k.ordner
        if (neueBilder.isNotEmpty()) {
            Api.ordnerAnlegen(o.repo, o.datenPfad + "/bilder")
            for (kennung in neueBilder.toList()) {
                val f = Videos.bildDatei(kennung)
                if (f.isFile) runCatching { Api.bytesSpeichern(o.repo, o.datenPfad + "/bilder", "$kennung.jpg", f.readBytes()) }
            }
        } else Api.ordnerAnlegen(o.repo, o.datenPfad)
        val gepackt = ByteArrayOutputStream().also { b -> GZIPOutputStream(b).use { it.write(k.json().toString().toByteArray()) } }.toByteArray()
        Api.bytesSpeichern(o.repo, o.datenPfad, "katalog.json.gz", gepackt)
    }

    // Eigene Angaben zu einem Ereignis speichern (lokal sofort, Cloud im Hintergrund)
    fun ereignisAendern(e: Ereignis, info: EreignisInfo) {
        val k = Videos.kataloge[e.ordner.schluessel] ?: return
        val neu = k.mit(ereignisse = k.ereignisse + (e.id to info.copy(zeit = System.currentTimeMillis())))
        Videos.katalogSetzen(neu)
        if (neu.schreibbar) musikScope.launch { runCatching { wolkeSchreiben(neu, emptyList()) } }
    }
}
