package de.herdenzentrale.cloud

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import coil.request.CachePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

// ── Fotoordner einlesen: neue Dateien finden, Aufnahmedaten lesen, Index speichern ──
// Wie Musik/Videos: nur geänderte Ordner werden durchsucht (Seafile-Ordnerkennung), nur neue Dateien gelesen.
// Je Foto lädt das Handy nur den Dateianfang (64 KB per Range-Anfrage), je Video die Metadaten (moov) über FernDatei.
object FotoEinlesen {
    private const val ANFANG = 64 * 1024
    private val UEBERSPRINGEN = setOf("@eaDir", "#recycle", "#snapshot", ".thumbnails", "\$RECYCLE.BIN", "lost+found")
    private var job: Job? = null
    val laeuft get() = job?.isActive == true
    var gelesenBytes = 0L; private set          // für Messungen im Test

    // Läuft als Android-Hintergrundarbeit (überlebt das Schließen der App, macht nach einem Abbruch beim gemerkten Stand weiter)
    fun starten(c: Context, voll: Boolean = false) = Hintergrund.einlesen(c, "fotos", voll)
    fun direkt(c: Context, voll: Boolean = false) {
        if (laeuft || Fotos.ordner.isEmpty()) return
        val app = c.applicationContext
        job = musikScope.launch {
            try {
                runCatching { nutzerAbgleichen() }
                for (o in Fotos.ordner.toList()) {
                    try { laufen(app, o, voll) }
                    catch (e: Exception) { android.util.Log.w("CloudFotos", "Einlesen ${o.pfad}", e); Meldungen.zeigen("„${o.name}“ nicht eingelesen: ${e.message}") }
                }
            } finally { Fotos.einlesen.value = null; Fotos.fortschritt.value = null }
        }
    }

    // Beim Öffnen des Bereichs: auf Neues prüfen (unveränderte Ordner erkennt Seafile an ihrer Kennung – dann ist es sofort fertig)
    fun beiBedarf(c: Context) = Pruefen.fotos(c)

    private suspend fun laufen(c: Context, o: FotoOrdner, voll: Boolean) {
        Fotos.einlesen.value = "Prüfe „${o.name}“ …"
        var alt = Fotos.kataloge[o.schluessel].takeIf { !voll }
        if (!voll) wolkeLesen(o, alt?.stand ?: 0)?.let { w -> if (alt == null || w.stand > alt!!.stand) { alt = w; Fotos.katalogSetzen(w) } }
        runCatching { datenAbgleichen(o) }.onFailure { android.util.Log.w("CloudFotos", "Angaben ${o.pfad}", it) }

        val wurzel = Api.ordnerMitKennung(o.repo, o.pfad, alt?.wurzelKennung)
        if (wurzel.eintraege == null && alt != null) { Fotos.katalogSetzen(alt!!.mit(stand = System.currentTimeMillis())); return }
        val a = alt
        val kennungen = HashMap<String, String>()
        val gefunden = ArrayList<Pair<String, Eintrag>>()
        val behalten = ArrayList<Foto>()
        wurzel.kennung?.let { kennungen[o.pfad] = it }

        fun bearbeiten(ordner: String, eintraege: List<Eintrag>, offen: MutableList<String>) {
            for (e in eintraege) {
                if (e.name.startsWith(".") || e.name in UEBERSPRINGEN) continue
                val pfad = ordner.trimEnd('/') + "/" + e.name
                if (e.ordner) {
                    if (a != null && e.dateiId.isNotEmpty() && a.ordnerKennungen[pfad] == e.dateiId) {
                        val vorne = "$pfad/"
                        a.ordnerKennungen.forEach { (p, k) -> if (p == pfad || p.startsWith(vorne)) kennungen[p] = k }
                        behalten += a.fotos.filter { it.pfad.startsWith(vorne) }
                    } else offen += pfad
                } else if (FotoArten.passt(e.name)) gefunden += pfad to e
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
            Fotos.einlesen.value = "Durchsuche „${o.name}“ … ($gezaehlt Ordner)"
        }

        val altNachPfad = a?.nachPfad ?: emptyMap()
        val fertig = java.util.Collections.synchronizedList(ArrayList<Foto>(behalten))
        val neu = ArrayList<Foto>()
        for ((pfad, e) in gefunden) {
            val vorher = altNachPfad[pfad]
            if (vorher != null && vorher.id == e.dateiId && vorher.gelesen) fertig += vorher
            else neu += grundangaben(o.repo, pfad, e)
        }
        var gesichert = 0
        val zwischen = {
            val bisher = synchronized(fertig) { fertig.toList() }
            val da = bisher.mapTo(HashSet()) { it.pfad }
            // alle 200 gelesenen auch auf dem Handy sichern: nach einem Abbruch (App geschlossen, Handy aus) geht es dort weiter
            val sichern = bisher.size - gesichert >= 200
            if (sichern) gesichert = bisher.size
            Fotos.katalogSetzen(FotoKatalog(o, bisher + neu.filter { it.pfad !in da }, kennungen.toMap(), a?.wurzelKennung, a?.stand ?: 0, wurzel.schreibbar), speichern = sichern)
        }
        if (neu.isNotEmpty()) {
            zwischen()
            Fotos.einlesen.value = "Lese Fotos · 0 von ${neu.size}"
            Fotos.fortschritt.value = 0f
            // Server schaffen 8 Anfragen gleichzeitig gut (früher 4); Handy-Ordner lesen lokal
            val sperre = Semaphore(8)
            var gelesen = 0
            coroutineScope {
                neu.map { f ->
                    async(Dispatchers.IO) {
                        sperre.withPermit {
                            val ergebnis = runCatching { lesen(f) }.getOrElse { android.util.Log.w("CloudFotos", "Lesen ${f.pfad}", it); f.copy(gelesen = true) }
                            fertig += ergebnis
                            synchronized(this@FotoEinlesen) {
                                gelesen++
                                Fotos.einlesen.value = "Lese Fotos · $gelesen von ${neu.size}"
                                Fotos.fortschritt.value = gelesen.toFloat() / neu.size
                                if (gelesen % 40 == 0) zwischen()
                            }
                        }
                    }
                }.awaitAll()
            }
        }
        var k = FotoKatalog(o, fertig.toList().distinctBy { it.pfad }, kennungen, wurzel.kennung, System.currentTimeMillis(), wurzel.schreibbar)
        k = orteErgaenzen(c, k)
        Fotos.katalogSetzen(k)
        if (k.schreibbar && (neu.isNotEmpty() || k.fotos.size != a?.fotos?.size)) {
            Fotos.einlesen.value = "Speichere „${o.name}“ …"
            runCatching { wolkeSchreiben(k) }.onFailure { android.util.Log.w("CloudFotos", "Index in die Cloud", it) }
        }
    }

    // Was ohne Lesen bekannt ist: Datum aus dem Namen, sonst Änderungsdatum
    fun grundangaben(repo: String, pfad: String, e: Eintrag): Foto {
        val name = zeitAusName(e.name)
        return Foto(repo, pfad, e.dateiId, e.groesse, e.geaendert,
            zeit = if (name > 0) name else FotoZeit.wand(e.geaendert * 1000), zeitQuelle = if (name > 0) Foto.Z_NAME else Foto.Z_DATEI)
    }

    // ── Eine Datei lesen ──
    private suspend fun lesen(f: Foto): Foto {
        val link = Api.downloadLink(f.repo, f.pfad)
        return withContext(Dispatchers.IO) { if (f.video) videoLesen(f, link) else bildLesen(f, link) }
    }

    fun bildAusKopf(f: Foto, kopf: ByteArray, holen: ((Long, Int) -> ByteArray?)?): Foto {
        val info = FotoExif.lesen(Puffer(kopf, f.groesse, holen)) ?: return f.copy(gelesen = true)
        return mitInfo(f, info)
    }

    fun mitInfo(f: Foto, info: BildInfo): Foto {
        val zeitDa = info.zeit > 0
        return f.copy(
            zeit = if (zeitDa) info.zeit else f.zeit, zeitQuelle = if (zeitDa) Foto.Z_AUFNAHME else f.zeitQuelle, zone = info.zone,
            breite = info.breite, hoehe = info.hoehe, ausrichtung = info.ausrichtung, lat = info.lat, lon = info.lon,
            kamera = kameraName(info.hersteller, info.modell), objektiv = info.objektiv,
            blende = info.blende, belichtung = info.belichtung, iso = info.iso, brennweite = info.brennweite,
            farbe = info.vorschau?.let { mittelfarbe(it) } ?: 0, bewegt = info.bewegt, gelesen = true, ortEntfernt = info.ortEntfernt)
    }

    private fun bildLesen(f: Foto, link: String): Foto {
        val kopf = bereich(link, 0, minOf(ANFANG.toLong(), f.groesse).toInt().coerceAtLeast(1))
        return bildAusKopf(f, kopf) { von, n -> runCatching { bereich(link, von, n) }.getOrNull() }
    }

    private fun videoLesen(f: Foto, link: String): Foto {
        val r = MediaMetadataRetriever()
        try {
            val quelle = FernDatei(link, f.groesse)
            r.setDataSource(quelle)
            fun t(k: Int) = r.extractMetadata(k)?.trim().orEmpty()
            val dauer = t(MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull() ?: 0L
            val breite = t(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toIntOrNull() ?: 0
            val hoehe = t(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toIntOrNull() ?: 0
            val drehung = t(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION).toIntOrNull() ?: 0
            val datum = videoDatum(t(MediaMetadataRetriever.METADATA_KEY_DATE))
            val (lat, lon) = videoOrt(t(MediaMetadataRetriever.METADATA_KEY_LOCATION))
            synchronized(this) { gelesenBytes += quelle.gelesen }
            return f.copy(dauer = dauer, breite = breite, hoehe = hoehe, ausrichtung = when (drehung) { 90 -> 6; 180 -> 3; 270 -> 8; else -> 1 },
                zeit = if (datum > 0) FotoZeit.wand(datum) else f.zeit, zeitQuelle = if (datum > 0) Foto.Z_AUFNAHME else f.zeitQuelle,
                lat = lat, lon = lon, gelesen = true)
        } finally { runCatching { r.release() } }
    }

    // Stück einer Datei per HTTP-Range (kann der Server keine Bereiche, wird nur der Anfang gelesen)
    fun bereich(link: String, von: Long, n: Int): ByteArray {
        val c = (URL(link).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 30_000
            setRequestProperty("Range", "bytes=$von-${von + n - 1}")
        }
        try {
            val ein = c.inputStream
            if (c.responseCode == 200 && von > 0) { var weg = von; while (weg > 0) { val s = ein.skip(weg); if (s <= 0) break; weg -= s } }
            val daten = ByteArray(n)
            var gelesen = 0
            while (gelesen < n) { val r = ein.read(daten, gelesen, n - gelesen); if (r < 0) break; gelesen += r }
            synchronized(this) { gelesenBytes += gelesen }
            return if (gelesen == n) daten else daten.copyOf(gelesen)
        } finally { c.disconnect() }
    }

    // Durchschnittsfarbe aus dem eingebetteten Mini-Bild (Platzhalter im Raster, solange das Vorschaubild lädt)
    fun mittelfarbe(jpeg: ByteArray): Int = runCatching {
        val b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = 4 }) ?: return 0
        var r = 0L; var g = 0L; var bl = 0L; var n = 0
        val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        for (p in px) { r += p shr 16 and 0xFF; g += p shr 8 and 0xFF; bl += p and 0xFF; n++ }
        b.recycle()
        if (n == 0) 0 else (0xFF shl 24) or ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (bl / n).toInt()
    }.getOrDefault(0)

    // Kamera-Datum der Videos: „20250712T143012.000Z“ (UTC)
    private fun videoDatum(s: String): Long {
        if (s.length < 15) return 0
        val fmt = SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val ms = runCatching { fmt.parse(s.take(15))?.time }.getOrNull() ?: return 0
        return if (ms < 946_684_800_000L) 0 else ms
    }

    private fun videoOrt(s: String): Pair<Double?, Double?> {
        val m = Regex("([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)").find(s) ?: return null to null
        val lat = m.groupValues[1].toDoubleOrNull(); val lon = m.groupValues[2].toDoubleOrNull()
        return if (lat == null || lon == null || (lat == 0.0 && lon == 0.0)) null to null else lat to lon
    }

    // Aus dem Dateinamen: IMG_20250712_143012, PXL_20250712_143012345, Screenshot_2025-07-12-14-30-12, 2025-07-12 14.30.12 …
    fun zeitAusName(name: String): Long {
        val m = Regex("((?:19|20)\\d{2})[-_.]?(\\d{2})[-_.]?(\\d{2})(?:[ _T-]?(\\d{2})[-_.:]?(\\d{2})[-_.:]?(\\d{2}))?").find(name) ?: return 0
        val j = m.groupValues[1].toInt(); val mo = m.groupValues[2].toInt(); val t = m.groupValues[3].toInt()
        if (mo !in 1..12 || t !in 1..31) return 0
        val h = m.groupValues[4].toIntOrNull() ?: 12; val mi = m.groupValues[5].toIntOrNull() ?: 0; val se = m.groupValues[6].toIntOrNull() ?: 0
        if (h > 23 || mi > 59 || se > 59) return 0
        return Calendar.getInstance(FotoZeit.UTC).apply { clear(); set(j, mo - 1, t, h, mi, se) }.timeInMillis
    }

    // ── Ortsnamen aus GPS (Ortsliste in der App oder Photon – Einstellung wie bei Videos) ──
    private suspend fun orteErgaenzen(c: Context, k: FotoKatalog): FotoKatalog {
        if (!Videos.einstellung("orte", true)) return k
        if (k.fotos.none { it.ort == null && it.lat != null && it.lon != null }) return k
        Fotos.einlesen.value = "Suche Orte …"
        val orte = HashMap<String, String?>()
        val mitOrt = k.fotos.map { f ->
            if (f.ort != null || f.lat == null || f.lon == null) f
            else {
                val key = "%.2f,%.2f".format(Locale.US, f.lat, f.lon)
                val ort = if (orte.containsKey(key)) orte[key] else Orte.suchen(c, f.lat, f.lon).also { orte[key] = it }
                f.copy(ort = ort)
            }
        }
        Orte.freigeben()
        return k.mit(fotos = mitOrt)
    }

    fun orteNeu(c: Context) {
        val app = c.applicationContext
        musikScope.launch {
            try {
                for (k in Fotos.kataloge.values.toList()) {
                    val neu = orteErgaenzen(app, k.mit(fotos = k.fotos.map { if (it.ort != null) it.copy(ort = null) else it }, stand = System.currentTimeMillis()))
                    Fotos.katalogSetzen(neu)
                    if (neu.schreibbar) runCatching { wolkeSchreiben(neu) }
                }
            } finally { Fotos.einlesen.value = null }
        }
    }

    // ── Index in der Cloud ──
    private suspend fun wolkeLesen(o: FotoOrdner, seit: Long = 0): FotoKatalog? = runCatching {
        val eintrag = Api.ordner(o.repo, o.datenPfad).firstOrNull { it.name == "index.json.gz" } ?: return null
        if (seit > 0 && eintrag.geaendert * 1000 <= seit) return null
        val bytes = Api.bytesLaden(o.repo, o.datenPfad + "/index.json.gz")
        val k = GZIPInputStream(bytes.inputStream()).use { FotoKatalog.lesen(it, o, true) }
        k.mit(stand = maxOf(k.stand, eintrag.geaendert * 1000 - 1))
    }.getOrNull()

    suspend fun wolkeSchreiben(k: FotoKatalog) {
        val o = k.ordner
        Api.ordnerAnlegen(o.repo, o.datenPfad)
        val gepackt = ByteArrayOutputStream().also { b -> GZIPOutputStream(b).use { k.schreiben(it) } }.toByteArray()
        Api.bytesSpeichern(o.repo, o.datenPfad, "index.json.gz", gepackt)
    }

    // ── Gemeinsame Angaben (Alben, Korrekturen): Cloud und Handy zusammenführen ──
    suspend fun datenAbgleichen(o: FotoOrdner) {
        val lokal = Fotos.daten[o.schluessel]
        val wolke = datenLesen(o)
        val zusammen = when {
            lokal != null && wolke != null -> FotoDaten.zusammen(lokal, wolke)
            else -> lokal ?: wolke ?: return
        }
        Fotos.datenSetzen(o, zusammen)
        if (wolke == null || zusammen.json().toString() != wolke.json().toString()) {
            if (Fotos.kataloge[o.schluessel]?.schreibbar != false) runCatching { datenSchreiben(o, zusammen) }
        }
    }

    private suspend fun datenLesen(o: FotoOrdner): FotoDaten? {
        val liste = runCatching { Api.ordner(o.repo, o.datenPfad) }.getOrNull() ?: return null
        if (liste.none { it.name == "daten.json" }) return null
        return FotoDaten.aus(JSONObject(String(Api.bytesLaden(o.repo, o.datenPfad + "/daten.json"))))
    }

    private suspend fun datenSchreiben(o: FotoOrdner, d: FotoDaten) {
        Api.ordnerAnlegen(o.repo, o.datenPfad)
        Api.datenSpeichern(o.repo, o.datenPfad, "daten.json", d.json().toString(1).toByteArray())
    }

    // Ändern: sofort auf dem Handy, dann mit dem Stand in der Cloud zusammenführen und zurückschreiben
    fun datenAendern(o: FotoOrdner, aendern: (FotoDaten) -> FotoDaten) {
        val neu = aendern(Fotos.daten[o.schluessel] ?: FotoDaten()).copy(stand = System.currentTimeMillis())
        Fotos.datenSetzen(o, neu)
        musikScope.launch {
            runCatching {
                val wolke = datenLesen(o)
                val zusammen = if (wolke != null) FotoDaten.zusammen(Fotos.daten[o.schluessel] ?: neu, wolke) else Fotos.daten[o.schluessel] ?: neu
                Fotos.datenSetzen(o, zusammen)
                datenSchreiben(o, zusammen)
            }.onFailure { android.util.Log.w("CloudFotos", "Angaben speichern", it); Meldungen.zeigen("In der Cloud nicht gespeichert: ${it.message}") }
        }
    }

    // ── Persönliches (Favoriten) in „Meine Bibliothek“ ──
    private const val NUTZER_ORDNER = "/.sortaurus"
    private const val NUTZER_DATEI = "fotos.json"

    suspend fun nutzerAbgleichen() {
        val repo = Api.standardBibliothek()
        val liste = runCatching { Api.ordner(repo, NUTZER_ORDNER) }.getOrNull()
        val wolke = if (liste?.any { it.name == NUTZER_DATEI } == true)
            runCatching { FotoNutzerDaten.aus(JSONObject(String(Api.bytesLaden(repo, "$NUTZER_ORDNER/$NUTZER_DATEI")))) }.getOrNull() else null
        val lokal = Fotos.nutzer.value
        val zusammen = if (wolke != null) FotoNutzerDaten.zusammen(lokal, wolke) else lokal
        Fotos.nutzerSetzen(zusammen)
        if (zusammen.favoriten.isNotEmpty() && (wolke == null || zusammen.json().toString() != wolke.json().toString())) {
            Api.ordnerAnlegen(repo, NUTZER_ORDNER)
            Api.datenSpeichern(repo, NUTZER_ORDNER, NUTZER_DATEI, zusammen.json().toString().toByteArray())
        }
    }

    fun favoritSetzen(schluessel: Collection<String>, an: Boolean) {
        val jetzt = System.currentTimeMillis()
        val d = Fotos.nutzer.value
        Fotos.nutzerSetzen(d.copy(favoriten = d.favoriten + schluessel.associateWith { an to jetzt }, stand = jetzt))
        musikScope.launch { runCatching { nutzerAbgleichen() }.onFailure { android.util.Log.w("CloudFotos", "Favoriten speichern", it) } }
    }

    // ── Nach dem Verschieben (Datei oder Ordner): aus dem Index nehmen und alles Gemerkte mitnehmen – liegt das Ziel in einem
    // Fotoordner, taucht das Foto dort mit Alben, Favoriten, Bearbeitungen und Gesichtern wieder auf ──
    fun umgezogen(altRepo: String, altPfad: String, neuRepo: String, neuOrdner: String, ordner: Boolean) {
        val alt = "$altRepo:${altPfad.trimEnd('/')}"
        val neu = "$neuRepo:${neuOrdner.trimEnd('/')}/${altPfad.trimEnd('/').substringAfterLast('/')}"
        val umschreiben = { k: String -> if (k == alt) neu else if (ordner && k.startsWith("$alt/")) neu + k.removePrefix(alt) else null }
        val weg = Fotos.kataloge.values.flatMap { it.fotos }.map { it.schluessel }.filter { umschreiben(it) != null }
        if (weg.isEmpty() && Fotos.daten.values.none { it.umschreiben(umschreiben) != null }) return
        entfernt(weg)
        for (o in Fotos.ordner.toList()) {
            if (Fotos.daten[o.schluessel]?.umschreiben(umschreiben) == null) continue
            datenAendern(o) { d -> d.umschreiben(umschreiben) ?: d }
        }
        val fav = Fotos.nutzer.value.favoriten.filter { it.value.first && umschreiben(it.key) != null }.keys
        if (fav.isNotEmpty()) { favoritSetzen(fav, false); favoritSetzen(fav.map { umschreiben(it)!! }, true) }
    }

    // ── Nach Löschen/Wiederherstellen: Foto aus dem Index nehmen (beim nächsten Einlesen kommt es ggf. zurück) ──
    fun entfernt(schluessel: Collection<String>) {
        val weg = schluessel.toSet()
        for (k in Fotos.kataloge.values.toList()) {
            if (k.fotos.none { it.schluessel in weg }) continue
            val neu = k.mit(fotos = k.fotos.filter { it.schluessel !in weg })
            Fotos.katalogSetzen(neu)
            if (neu.schreibbar) musikScope.launch { runCatching { wolkeSchreiben(neu) } }
        }
    }
}

// ── „Vorschaubilder vorbereiten“: nachts beim Laden im WLAN alle Rastervorschauen holen ──
// Seafile erzeugt jede Vorschau nur einmal; so wartet man beim ersten Durchblättern nicht auf den Server.
class FotoVorbereiten(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        Konto.laden(applicationContext)
        if (!Konto.verbunden) return Result.success()
        Fotos.laden(applicationContext)
        Fotos.warten()
        val lader = FotoBilder.lader(applicationContext)
        var n = 0
        for (e in Fotos.alle) {
            if (isStopped) return Result.retry()
            if (e.foto.video) continue
            val anfrage = FotoBilder.anfrage(applicationContext, e.foto, FotoBilder.RASTER).newBuilder().memoryCachePolicy(CachePolicy.DISABLED).build()
            if (lader.diskCache?.openSnapshot(FotoBilder.schluessel(e.foto, FotoBilder.RASTER))?.also { it.close() } != null) continue
            lader.execute(anfrage)
            n++
        }
        android.util.Log.i("CloudFotos", "Vorbereitet: $n Vorschaubilder")
        return Result.success()
    }

    companion object {
        fun planen(c: Context, an: Boolean) {
            val wm = WorkManager.getInstance(c)
            if (!an) { wm.cancelUniqueWork("fotos-vorbereiten"); return }
            val r = OneTimeWorkRequestBuilder<FotoVorbereiten>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresCharging(true).build())
                .build()
            wm.enqueueUniqueWork("fotos-vorbereiten", ExistingWorkPolicy.KEEP, r)
        }
    }
}
