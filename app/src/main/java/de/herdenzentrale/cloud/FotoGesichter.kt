package de.herdenzentrale.cloud

import android.content.Context
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Build
import android.util.Base64
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import coil.size.Size
import coil.transform.Transformation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.tensorflow.lite.Interpreter
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// ── Personen: Gesichter finden (YuNet, MIT) und vergleichen (SFace, Apache 2.0) – alles auf dem Handy ──
// Ergebnisse je Fotoordner in .sortaurus/fotos/gesichter.json.gz (andere Geräte rechnen nicht neu), Namen in daten.json.
// Ablauf je Foto: auf 640 px verkleinern → YuNet (Kästen + 5 Merkpunkte) → Gesicht auf 112×112 ausrichten → SFace (128 Zahlen)
// → der nächsten Person zuordnen (Kosinus ≥ 0,42) oder neue Person.

class Gesicht(val box: FloatArray, val wert: Float, val punkte: FloatArray, val merkmal: FloatArray)        // box/punkte in Anteilen (0…1) des Fotos

object GesichtErkennung {
    private var yunet: Interpreter? = null
    private var sface: Interpreter? = null
    private const val SEITE = 640
    const val GLEICH = 0.42f

    @Synchronized
    fun laden(c: Context) {
        if (yunet != null) return
        fun puffer(name: String): ByteBuffer {
            val b = c.assets.open("gesichter/$name").use { it.readBytes() }
            return ByteBuffer.allocateDirect(b.size).order(ByteOrder.nativeOrder()).put(b).also { it.rewind() }
        }
        yunet = Interpreter(puffer("yunet.tflite"), Interpreter.Options().setNumThreads(2))
        sface = Interpreter(puffer("sface.tflite"), Interpreter.Options().setNumThreads(2))
    }

    @Synchronized
    fun freigeben() { yunet?.close(); sface?.close(); yunet = null; sface = null }

    // Gesichter in einem (schon richtig gedrehten) Bild
    @Synchronized
    fun finden(c: Context, bild: Bitmap, schwelle: Float = 0.8f): List<Gesicht> {
        laden(c)
        val y = yunet!!
        val f = SEITE.toFloat() / max(bild.width, bild.height)
        val bw = (bild.width * f).toInt().coerceAtLeast(1); val bh = (bild.height * f).toInt().coerceAtLeast(1)
        val klein = Bitmap.createScaledBitmap(bild, bw, bh, true)
        val px = IntArray(bw * bh); klein.getPixels(px, 0, bw, 0, 0, bw, bh)
        if (klein !== bild) klein.recycle()
        // Eingang: 640×640, BGR 0…255, rechts/unten mit Schwarz aufgefüllt
        val ein = ByteBuffer.allocateDirect(SEITE * SEITE * 3 * 4).order(ByteOrder.nativeOrder())
        val fb = ein.asFloatBuffer()
        for (yy in 0 until SEITE) for (xx in 0 until SEITE) {
            if (xx < bw && yy < bh) { val p = px[yy * bw + xx]; fb.put((p and 0xFF).toFloat()); fb.put((p shr 8 and 0xFF).toFloat()); fb.put((p shr 16 and 0xFF).toFloat()) }
            else { fb.put(0f); fb.put(0f); fb.put(0f) }
        }
        // Ausgänge nach Form zuordnen: je Schrittweite (8/16/32) zwei mal [N,1] (Klasse, Objekt), [N,4] Kasten, [N,10] Merkpunkte
        val n = y.outputTensorCount
        val aus = HashMap<Int, ByteBuffer>()
        for (i in 0 until n) aus[i] = ByteBuffer.allocateDirect(y.getOutputTensor(i).numBytes()).order(ByteOrder.nativeOrder())
        y.runForMultipleInputsOutputs(arrayOf<Any>(ein), aus as Map<Int, Any>)
        val kandidaten = ArrayList<Pair<FloatArray, FloatArray>>()        // (x1,y1,x2,y2,wert), punkte
        for (schritt in intArrayOf(8, 16, 32)) {
            val zellen = SEITE / schritt
            val anzahl = zellen * zellen
            val passend = (0 until n).filter { y.getOutputTensor(it).shape().let { s -> s.size == 3 && s[1] == anzahl } }
            val einzeln = passend.filter { y.getOutputTensor(it).shape()[2] == 1 }
            val kasten = passend.firstOrNull { y.getOutputTensor(it).shape()[2] == 4 } ?: continue
            val merk = passend.firstOrNull { y.getOutputTensor(it).shape()[2] == 10 } ?: continue
            if (einzeln.size < 2) continue
            val cls = aus[einzeln[0]]!!.also { it.rewind() }.asFloatBuffer(); val obj = aus[einzeln[1]]!!.also { it.rewind() }.asFloatBuffer()
            val bb = aus[kasten]!!.also { it.rewind() }.asFloatBuffer(); val kp = aus[merk]!!.also { it.rewind() }.asFloatBuffer()
            for (i in 0 until anzahl) {
                val wert = sqrt(cls[i].coerceIn(0f, 1f) * obj[i].coerceIn(0f, 1f))
                if (wert < schwelle) continue
                val r = i / zellen; val s = i % zellen
                val cx = (s + bb[i * 4]) * schritt; val cy = (r + bb[i * 4 + 1]) * schritt
                val w = exp(bb[i * 4 + 2]) * schritt; val h = exp(bb[i * 4 + 3]) * schritt
                val punkte = FloatArray(10) { k -> if (k % 2 == 0) (kp[i * 10 + k] + s) * schritt else (kp[i * 10 + k] + r) * schritt }
                kandidaten += floatArrayOf(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2, wert) to punkte
            }
        }
        // Überlappende Kästen: nur den besten behalten
        val behalten = ArrayList<Pair<FloatArray, FloatArray>>()
        for (k in kandidaten.sortedByDescending { it.first[4] }) if (behalten.none { iou(it.first, k.first) > 0.3f }) behalten += k
        val ergebnis = ArrayList<Gesicht>()
        for ((b, p) in behalten.take(30)) {
            // zu kleine Gesichter taugen nicht zum Vergleichen
            if (min(b[2] - b[0], b[3] - b[1]) / f < 28f) continue
            val orig = FloatArray(10) { p[it] / f }
            val ausgerichtet = ausrichten(bild, orig)
            val m = merkmal(c, ausgerichtet)
            ausgerichtet.recycle()
            ergebnis += Gesicht(floatArrayOf(b[0] / f / bild.width, b[1] / f / bild.height, (b[2] - b[0]) / f / bild.width, (b[3] - b[1]) / f / bild.height),
                b[4], FloatArray(10) { if (it % 2 == 0) orig[it] / bild.width else orig[it] / bild.height }, m)
        }
        return ergebnis
    }

    private fun iou(a: FloatArray, b: FloatArray): Float {
        val x1 = max(a[0], b[0]); val y1 = max(a[1], b[1]); val x2 = min(a[2], b[2]); val y2 = min(a[3], b[3])
        val i = max(0f, x2 - x1) * max(0f, y2 - y1)
        val u = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - i
        return if (u <= 0f) 0f else i / u
    }

    // Ähnlichkeits-Abbildung (Drehen, Skalieren, Verschieben) der 5 Merkpunkte auf die Vorlage von SFace (112×112)
    private val VORLAGE = floatArrayOf(38.2946f, 51.6963f, 73.5318f, 51.5014f, 56.0252f, 71.7366f, 41.5493f, 92.3655f, 70.7299f, 92.2041f)

    fun abbildung(p: FloatArray): FloatArray {
        // Als komplexe Zahlen: z' = a·z + t, a = Σ conj(zs)·zd / Σ |zs|² (beide zentriert)
        var msx = 0f; var msy = 0f; var mdx = 0f; var mdy = 0f
        for (k in 0 until 5) { msx += p[k * 2]; msy += p[k * 2 + 1]; mdx += VORLAGE[k * 2]; mdy += VORLAGE[k * 2 + 1] }
        msx /= 5; msy /= 5; mdx /= 5; mdy /= 5
        var re = 0f; var im = 0f; var nn = 0f
        for (k in 0 until 5) {
            val sx = p[k * 2] - msx; val sy = p[k * 2 + 1] - msy; val dx = VORLAGE[k * 2] - mdx; val dy = VORLAGE[k * 2 + 1] - mdy
            re += sx * dx + sy * dy; im += sx * dy - sy * dx; nn += sx * sx + sy * sy
        }
        val a = if (nn > 0) re / nn else 1f; val b = if (nn > 0) im / nn else 0f
        val tx = mdx - (a * msx - b * msy); val ty = mdy - (b * msx + a * msy)
        return floatArrayOf(a, -b, tx, b, a, ty)
    }

    fun ausrichten(bild: Bitmap, punkte: FloatArray): Bitmap {
        val m = abbildung(punkte)
        val ziel = Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888)
        val matrix = Matrix().apply { setValues(floatArrayOf(m[0], m[1], m[2], m[3], m[4], m[5], 0f, 0f, 1f)) }
        Canvas(ziel).drawBitmap(bild, matrix, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        return ziel
    }

    // 128 Zahlen je Gesicht (RGB 0…255 hinein), auf Länge 1 gebracht
    @Synchronized
    fun merkmal(c: Context, b112: Bitmap): FloatArray {
        laden(c)
        val px = IntArray(112 * 112); b112.getPixels(px, 0, 112, 0, 0, 112, 112)
        val ein = ByteBuffer.allocateDirect(112 * 112 * 3 * 4).order(ByteOrder.nativeOrder())
        val fb = ein.asFloatBuffer()
        for (p in px) { fb.put((p shr 16 and 0xFF).toFloat()); fb.put((p shr 8 and 0xFF).toFloat()); fb.put((p and 0xFF).toFloat()) }
        val aus = Array(1) { FloatArray(128) }
        sface!!.run(ein, aus)
        return normiert(aus[0])
    }

    fun normiert(v: FloatArray): FloatArray { var s = 0f; for (x in v) s += x * x; val l = sqrt(s).coerceAtLeast(1e-6f); return FloatArray(v.size) { v[it] / l } }
    fun kosinus(a: FloatArray, b: FloatArray): Float { var s = 0f; for (i in a.indices) s += a[i] * b[i]; return s }

    // Platzsparend speichern: 128 × int8 → Base64
    fun packen(v: FloatArray): String = Base64.encodeToString(ByteArray(v.size) { (v[it] * 127f).toInt().coerceIn(-127, 127).toByte() }, Base64.NO_WRAP)
    fun entpacken(s: String): FloatArray = Base64.decode(s, Base64.NO_WRAP).let { b -> normiert(FloatArray(b.size) { b[it] / 127f }) }
}

// ── Gespeicherte Gesichter je Fotoordner ──
class GesichtEintrag(val box: FloatArray, val merkmal: FloatArray, val person: String)
class FotoGesichter(val id: String, val gesichter: List<GesichtEintrag>)          // id = Datei-Kennung (ändert sich die Datei, neu rechnen)

class GesichterKatalog(val fotos: Map<String, FotoGesichter>, val stand: Long) {
    fun json(): JSONObject = JSONObject().put("v", 1).put("stand", stand).put("fotos", JSONObject().apply {
        fotos.forEach { (k, g) ->
            put(k, JSONObject().put("i", g.id).put("g", JSONArray().apply {
                g.gesichter.forEach { e -> put(JSONArray().put(e.box[0].toDouble()).put(e.box[1].toDouble()).put(e.box[2].toDouble()).put(e.box[3].toDouble())
                    .put(GesichtErkennung.packen(e.merkmal)).put(e.person)) }
            }))
        }
    })
    companion object {
        fun aus(o: JSONObject): GesichterKatalog {
            val f = o.optJSONObject("fotos") ?: JSONObject()
            return GesichterKatalog(f.keys().asSequence().associateWith { k ->
                val e = f.getJSONObject(k)
                val g = e.optJSONArray("g") ?: JSONArray()
                FotoGesichter(e.optString("i"), (0 until g.length()).map { i ->
                    val a = g.getJSONArray(i)
                    GesichtEintrag(floatArrayOf(a.getDouble(0).toFloat(), a.getDouble(1).toFloat(), a.getDouble(2).toFloat(), a.getDouble(3).toFloat()),
                        GesichtErkennung.entpacken(a.getString(4)), a.getString(5))
                })
            }, o.optLong("stand"))
        }
    }
}

// Person: Name (gemeinsam in daten.json), ausgeblendet, zusammengeführt mit einer anderen
data class FotoPerson(val id: String, val name: String = "", val versteckt: Boolean = false, val zu: String? = null, val geaendert: Long = System.currentTimeMillis()) {
    fun json(): JSONObject = JSONObject().put("n", name).put("v", versteckt).put("g", geaendert).apply { zu?.let { put("z", it) } }
    companion object { fun aus(id: String, o: JSONObject) = FotoPerson(id, o.optString("n"), o.optBoolean("v"), o.optString("z").ifEmpty { null }, o.optLong("g")) }
}

object Personen {
    val kataloge = mutableStateMapOf<String, GesichterKatalog>()      // Ordnerschlüssel → Gesichter
    val stand = mutableStateOf<String?>(null)

    private fun datei(c: Context, o: FotoOrdner) = File(File(c.filesDir, "fotos").apply { mkdirs() }, "gesichter-${kurzHash(o.schluessel)}.json")
    fun an(c: Context) = c.getSharedPreferences("fotos", Context.MODE_PRIVATE).getBoolean("personen", false)

    fun laden(c: Context) {
        for (o in Fotos.ordner) if (kataloge[o.schluessel] == null) runCatching { kataloge[o.schluessel] = GesichterKatalog.aus(JSONObject(datei(c, o).readText())) }
    }

    fun speichern(c: Context, o: FotoOrdner, k: GesichterKatalog) {
        kataloge[o.schluessel] = k
        runCatching { val f = datei(c, o); val tmp = File(f.path + ".neu"); tmp.writeText(k.json().toString()); tmp.renameTo(f) }
    }

    // Personen über alle Ordner: Id → (Person, Fotos, bestes Gesicht für das Bild)
    class Gruppe(val person: FotoPerson, val fotos: List<FotoEintrag>, val titel: Pair<FotoEintrag, FloatArray>?)

    fun personAngaben(id: String): FotoPerson {
        for (o in Fotos.ordner) Fotos.daten[o.schluessel]?.personen?.get(id)?.let { return it }
        return FotoPerson(id)
    }

    // Zusammengeführte Personen auf die Ziel-Person umlenken
    fun ziel(id: String): String {
        var p = id; var n = 0
        while (n++ < 10) { val z = personAngaben(p).zu ?: return p; p = z }
        return p
    }

    // Von Hand festgelegte Gesichter (aus allen Fotoordnern)
    fun feste(): Map<String, GesichtFest> = HashMap<String, GesichtFest>().apply {
        Fotos.daten.values.forEach { d -> d.gesichter.forEach { (k, v) -> val alt = get(k); if (alt == null || v.geaendert > alt.geaendert) put(k, v) } }
    }
    // Zu welcher Person ein Gesicht gehört: Festlegung vor Automatik; null = ignorieren
    fun personVon(foto: String, g: GesichtEintrag, fest: Map<String, GesichtFest>): String? {
        val f = fest[GesichtFest.schluessel(foto, g.box)]
        val p = f?.person ?: g.person
        if (p == "-") return null
        return ziel(p)
    }

    // Ein Gesicht in einer Gruppe (für „Gesichter ordnen“)
    class GesichtImFoto(val e: FotoEintrag, val g: GesichtEintrag) { val schluessel get() = GesichtFest.schluessel(e.schluessel, g.box) }
    fun gesichterVon(person: String): List<GesichtImFoto> {
        val fest = feste(); val ziel = ziel(person)
        val l = ArrayList<GesichtImFoto>()
        for ((_, k) in kataloge) for ((schluessel, fg) in k.fotos) {
            val e = Fotos.eintrag(schluessel) ?: continue
            if (e.foto.id != fg.id) continue
            for (g in fg.gesichter) if (personVon(schluessel, g, fest) == ziel) l += GesichtImFoto(e, g)
        }
        return l.sortedByDescending { it.e.zeit }
    }

    // Gesichter einer anderen Person zuordnen (oder "-" = ignorieren); die alte Person merkt sich das Gesicht als „nicht ich“
    fun umsortieren(l: List<GesichtImFoto>, neu: String) {
        val fest = feste()
        l.groupBy { Fotos.ordnerVon(it.e.foto.repo, it.e.foto.pfad) }.forEach { (o, teil) ->
            if (o == null) return@forEach
            FotoEinlesen.datenAendern(o) { d ->
                d.copy(gesichter = d.gesichter + teil.associate { x ->
                    val alt = fest[x.schluessel]
                    val bisher = personVon(x.e.schluessel, x.g, fest)
                    x.schluessel to GesichtFest(neu, (alt?.nicht ?: emptySet()) + listOfNotNull(bisher).filter { it != neu })
                })
            }
        }
    }

    // Personen, die in diese hineingeführt wurden (zum Wieder-Trennen)
    fun zusammengefuehrtIn(id: String): List<FotoPerson> {
        val z = ziel(id)
        return Fotos.daten.values.flatMap { it.personen.values }.map { personAngaben(it.id) }.distinctBy { it.id }
            .filter { it.zu != null && it.id != z && ziel(it.id) == z }
    }

    fun gruppen(mitVersteckten: Boolean = false): List<Gruppe> {
        val nach = HashMap<String, MutableList<Pair<FotoEintrag, GesichtEintrag>>>()
        val fest = feste()
        val vonHand = fest.values.filter { it.person != "-" }.map { ziel(it.person) }.toSet()     // auch mit nur einem Foto zeigen
        for ((_, k) in kataloge) for ((schluessel, fg) in k.fotos) {
            val e = Fotos.eintrag(schluessel) ?: continue
            if (e.foto.id != fg.id) continue
            for (g in fg.gesichter) { val p = personVon(schluessel, g, fest) ?: continue; nach.getOrPut(p) { ArrayList() } += e to g }
        }
        return nach.map { (id, l) ->
            val p = personAngaben(id)
            val fotos = l.map { it.first }.distinct().sortedByDescending { it.zeit }
            val titel = l.maxByOrNull { it.second.box[2] * it.second.box[3] }?.let { it.first to it.second.box }
            Gruppe(p, fotos, titel)
        }.filter { (mitVersteckten || !it.person.versteckt) && (it.fotos.size >= 2 || it.person.name.isNotEmpty() || it.person.id in vonHand) }
            .sortedWith(compareByDescending<Gruppe> { it.person.name.isNotEmpty() }.thenByDescending { it.fotos.size })
    }

    fun fotosVon(id: String): List<FotoEintrag> = gruppen(true).firstOrNull { it.person.id == ziel(id) }?.fotos ?: emptyList()

    // Namen je Foto (für Suche und Infos)
    fun namenVon(schluessel: String): List<String> {
        val e = Fotos.eintrag(schluessel) ?: return emptyList()
        val o = Fotos.ordnerVon(e.foto.repo, e.foto.pfad) ?: return emptyList()
        val fest = feste()
        return kataloge[o.schluessel]?.fotos?.get(e.foto.schluessel)?.gesichter.orEmpty().mapNotNull { personVon(e.foto.schluessel, it, fest) }
            .map { personAngaben(it).name }.filter { it.isNotEmpty() }.distinct()
    }

    // Neues Gesicht zuordnen: mit bis zu 40 Gesichtern jeder Person vergleichen, Maß = Mittel der 3 ähnlichsten (strenger als ein
    // wandernder Durchschnitt, der ähnliche Menschen – Geschwister, Kinder – mit der Zeit verschmolz). Lieber eine Person doppelt
    // (Zusammenführen ist leicht) als zwei Menschen in einer (Trennen ist mühsam).
    const val STRENG = 0.46f
    fun zuordnen(m: FloatArray, mitglieder: MutableMap<String, MutableList<FloatArray>>): String {
        var beste: String? = null; var wert = STRENG
        for ((id, l) in mitglieder) {
            val sims = l.map { GesichtErkennung.kosinus(m, it) }.sortedDescending()
            val k = sims.take(3).average().toFloat()
            if (k > wert) { wert = k; beste = id }
        }
        val id = beste ?: java.util.UUID.randomUUID().toString().take(10)
        val l = mitglieder.getOrPut(id) { ArrayList() }
        if (l.size < 40) l += m else l[(l.size * Math.random()).toInt()] = m
        return id
    }

    // Vorbilder je Person: auch von Hand Zugeordnetes zählt (so lernt die Erkennung aus Korrekturen); Ignoriertes nicht
    fun mittelpunkte(): MutableMap<String, MutableList<FloatArray>> {
        val m = HashMap<String, MutableList<FloatArray>>()
        val fest = feste()
        for ((_, k) in kataloge) for ((schluessel, fg) in k.fotos) for (g in fg.gesichter) {
            val p = personVon(schluessel, g, fest) ?: continue
            val l = m.getOrPut(p) { ArrayList() }
            if (l.size < 40) l += g.merkmal
        }
        return m
    }

    // ── Durchsuchen: alle Fotos ohne Ergebnis (oder geänderte) ──
    suspend fun durchsuchen(c: Context, fortschritt: suspend (Int, Int) -> Unit = { _, _ -> }, bildVon: suspend (Foto) -> Bitmap? = { f -> bild(c, f) },
                            nur: String = "alle"): Int {
        laden(c)
        val mitten = mittelpunkte()
        var gesamt = 0
        for (o in Fotos.ordner.toList().filter { when (nur) { "handy" -> istHandyAblage(it.repo); "cloud" -> !istHandyAblage(it.repo); else -> true } }) {
            val k0 = Fotos.kataloge[o.schluessel] ?: continue
            var gk = (kataloge[o.schluessel] ?: wolkeLesen(o) ?: GesichterKatalog(emptyMap(), 0)).also { if (kataloge[o.schluessel] == null) kataloge[o.schluessel] = it }
            val offen = k0.fotos.filter { !it.video && gk.fotos[it.schluessel]?.id != it.id }
            if (offen.isEmpty()) continue
            val neu = HashMap(gk.fotos)
            for ((i, f) in offen.withIndex()) {
                fortschritt(i, offen.size)
                val b = runCatching { bildVon(f) }.getOrNull() ?: continue
                val gefunden = withContext(Dispatchers.Default) { runCatching { GesichtErkennung.finden(c, b) }.getOrElse { android.util.Log.w("CloudFotos", "Gesichter ${f.pfad}", it); emptyList() } }
                b.recycle()
                neu[f.schluessel] = FotoGesichter(f.id, gefunden.map { g -> GesichtEintrag(g.box, g.merkmal, zuordnen(g.merkmal, mitten)) })
                gesamt++
                if (gesamt % 40 == 0) { gk = GesichterKatalog(HashMap(neu), System.currentTimeMillis()); withContext(Dispatchers.Main) { speichern(c, o, gk) } }
            }
            // Fotos, die es nicht mehr gibt, vergessen
            val da = k0.fotos.mapTo(HashSet()) { it.schluessel }
            gk = GesichterKatalog(neu.filterKeys { it in da }, System.currentTimeMillis())
            withContext(Dispatchers.Main) { speichern(c, o, gk) }
            if (k0.schreibbar) runCatching { wolkeSchreiben(o, gk) }
        }
        GesichtErkennung.freigeben()
        return gesamt
    }

    // Bild zum Durchsuchen: vom Handy, sonst das Original (keine Rechenarbeit für den Server), auf höchstens 1280 px
    private suspend fun bild(c: Context, f: Foto): Bitmap? {
        FotoBilder.lokal(f)?.let { return FotoOriginale.dekodieren(it, 1280) }
        // Vorschau 1024 px (Server bzw. Android) reicht für die Erkennung – viel weniger Daten als das Original
        runCatching {
            val r = FotoBilder.lader(c).execute(FotoBilder.anfrage(c, f, FotoBilder.GROSS).newBuilder().allowHardware(false).build())
            ((r as? coil.request.SuccessResult)?.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                ?.takeIf { minOf(it.width, it.height) >= 480 }?.let { return it.copy(android.graphics.Bitmap.Config.ARGB_8888, false) }
        }
        val datei = FotoOriginale.datei(c, f)
        val vorhanden = datei.isFile
        val d = if (vorhanden) datei else File(c.cacheDir, "gesichter-tmp." + f.endung).also { Api.herunterladen(f.repo, f.pfad, it) }
        return try { FotoOriginale.dekodieren(d, 1280) } finally { if (!vorhanden) d.delete() }
    }

    private suspend fun wolkeLesen(o: FotoOrdner): GesichterKatalog? = runCatching {
        if (Api.ordner(o.repo, o.datenPfad).none { it.name == "gesichter.json.gz" }) return null
        val b = Api.bytesLaden(o.repo, o.datenPfad + "/gesichter.json.gz")
        GesichterKatalog.aus(JSONObject(GZIPInputStream(b.inputStream()).bufferedReader().readText()))
    }.getOrNull()

    private suspend fun wolkeSchreiben(o: FotoOrdner, k: GesichterKatalog) {
        Api.ordnerAnlegen(o.repo, o.datenPfad)
        val gz = ByteArrayOutputStream().also { s -> GZIPOutputStream(s).use { it.write(k.json().toString().toByteArray()) } }.toByteArray()
        Api.bytesSpeichern(o.repo, o.datenPfad, "gesichter.json.gz", gz)
    }

    // Namen geben, ausblenden, zusammenführen – gemeinsam für alle mit Zugriff
    fun aendern(id: String, aendern: (FotoPerson) -> FotoPerson) {
        val o = Fotos.ordner.firstOrNull { Fotos.kataloge[it.schluessel]?.schreibbar != false } ?: return
        FotoEinlesen.datenAendern(o) { d ->
            val alt = d.personen[id] ?: personAngaben(id)
            d.copy(personen = d.personen + (id to aendern(alt).copy(geaendert = System.currentTimeMillis())))
        }
    }

    // Einstellungen: Handy-Fotos jederzeit durchsuchen (kein Download nötig) · Cloud-Fotos auch über mobile Daten
    private fun p(c: Context) = c.getSharedPreferences("fotos", Context.MODE_PRIVATE)
    fun handyImmer(c: Context) = p(c).getBoolean("personen-handy-immer", true)
    fun handyImmerSetzen(c: Context, an: Boolean) { p(c).edit().putBoolean("personen-handy-immer", an).apply(); planen(c) }
    fun mobil(c: Context) = p(c).getBoolean("personen-mobil", false)
    fun mobilSetzen(c: Context, an: Boolean) { p(c).edit().putBoolean("personen-mobil", an).apply(); planen(c) }

    // Zwei Läufe: „personen-handy“ (nur Handy-Ordner, ohne Bedingungen, wenn erlaubt) und „personen“ (Cloud-Ordner: WLAN bzw. mit
    // Erlaubnis jedes Netz; sonst nur am Ladekabel – außer man startet von Hand). mobilJetzt: einmalig über mobile Daten.
    fun planen(c: Context, sofort: Boolean = false, mobilJetzt: Boolean = false) {
        val wm = WorkManager.getInstance(c)
        if (!an(c)) { wm.cancelUniqueWork("personen"); wm.cancelUniqueWork("personen-handy"); return }
        val handyOrdner = Fotos.ordner.any { istHandyAblage(it.repo) }
        val immer = handyImmer(c)
        if (handyOrdner && immer) wm.enqueueUniqueWork("personen-handy", if (sofort) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<PersonenArbeit>().setInputData(androidx.work.workDataOf("nur" to "handy")).build())
        val netz = if (mobil(c) || mobilJetzt) NetworkType.CONNECTED else NetworkType.UNMETERED
        val b = Constraints.Builder().setRequiredNetworkType(netz).apply { if (!sofort) setRequiresCharging(true) }.build()
        wm.enqueueUniqueWork("personen", if (sofort) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<PersonenArbeit>().setInputData(androidx.work.workDataOf("nur" to if (handyOrdner && immer) "cloud" else "alle"))
                .setConstraints(b).build())
    }

    // Noch offene Cloud-Fotos und grob geschätzte Datenmenge (Vorschau ≈ 0,3 MB) – für die Rückfrage „über mobile Daten?“
    fun offenCloud(): Int = Fotos.ordner.filter { !istHandyAblage(it.repo) }.sumOf { o ->
        val k0 = Fotos.kataloge[o.schluessel] ?: return@sumOf 0
        val gk = kataloge[o.schluessel]
        k0.fotos.count { !it.video && gk?.fotos?.get(it.schluessel)?.id != it.id }
    }
}

class PersonenArbeit(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        val c = applicationContext
        Konto.laden(c)
        val nur = inputData.getString("nur") ?: "alle"
        if (!Konto.verbunden || !Personen.an(c)) return Result.success()
        if (nur != "handy" && Konto.angemeldet && !Konto.serverWaehlen()) return Result.retry()
        withContext(Dispatchers.Main) { Fotos.laden(c) }
        Fotos.warten()
        return try {
            val n = Personen.durchsuchen(c, { i, alle ->
                Personen.stand.value = "Durchsuche Fotos nach Gesichtern · ${i + 1} von $alle"
                if (i % 20 == 0) runCatching { setForeground(vordergrund(c, i, alle)) }
            }, nur = nur)
            Personen.stand.value = "$n Fotos durchsucht"
            Result.success()
        } catch (e: Exception) {
            android.util.Log.w("CloudFotos", "Personen", e); Personen.stand.value = "Fehler: ${e.message}"; Result.retry()
        }
    }

    private fun vordergrund(c: Context, i: Int, alle: Int): ForegroundInfo {
        val nm = c.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel("personen", "Personen erkennen", android.app.NotificationManager.IMPORTANCE_MIN))
        val n = NotificationCompat.Builder(c, "personen").setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle("Personen erkennen").setContentText("${i + 1} von $alle Fotos").setProgress(alle, i, false).setOngoing(true).build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(4712, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(4712, n)
    }
}

// Gesicht aus einem Vorschaubild schneiden (für die runden Personenbilder)
class GesichtAusschnitt(private val box: FloatArray) : Transformation {
    override val cacheKey = "gesicht:" + box.joinToString(",") { "%.3f".format(java.util.Locale.US, it) }
    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        // etwas Rand um das Gesicht, quadratisch
        val cx = (box[0] + box[2] / 2) * input.width; val cy = (box[1] + box[3] / 2) * input.height
        val s = max(box[2] * input.width, box[3] * input.height) * 1.5f
        val x = (cx - s / 2).toInt().coerceIn(0, input.width - 1); val y = (cy - s / 2).toInt().coerceIn(0, input.height - 1)
        val w = s.toInt().coerceAtMost(input.width - x).coerceAtLeast(1); val h = s.toInt().coerceAtMost(input.height - y).coerceAtLeast(1)
        return Bitmap.createBitmap(input, x, y, min(w, h), min(w, h))
    }
}
