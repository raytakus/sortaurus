package de.herdenzentrale.cloud

import java.nio.charset.Charset
import java.util.Calendar
import java.util.TimeZone

// ── Aufnahmedaten aus dem Anfang einer Bilddatei lesen: JPEG (EXIF, XMP), HEIC/AVIF (Kästen), PNG, WebP, GIF, TIFF/DNG ──
// Das Handy lädt nur die ersten 64 KB einer Datei. Liegt etwas weiter hinten (bei HEIC steckt der EXIF-Block im mdat),
// holt `holen(von, laenge)` genau dieses Stück nach (eine weitere Range-Anfrage).

data class BildInfo(
    val zeit: Long = 0,                 // Aufnahmezeit als Ortszeit („Wanduhr“), kodiert als UTC-Millisekunden; 0 = unbekannt
    val zone: Int? = null,              // Zeitzone der Aufnahme in Minuten (EXIF OffsetTimeOriginal), wenn bekannt
    val breite: Int = 0, val hoehe: Int = 0,
    val ausrichtung: Int = 1,           // EXIF-Orientation 1…8
    val lat: Double? = null, val lon: Double? = null,
    val hersteller: String = "", val modell: String = "", val objektiv: String = "",
    val blende: Float = 0f, val belichtung: Float = 0f, val iso: Int = 0, val brennweite: Float = 0f,
    val vorschau: ByteArray? = null,    // eingebettetes Mini-JPEG (EXIF-Thumbnail), für die Platzhalterfarbe
    val bewegt: Boolean = false,        // Motion Photo: hinter dem Bild steckt ein kurzes Video
    val ortEntfernt: Boolean = false,   // GPS-Block da, aber genullt (Android beim Weitergeben ohne Medien-Standort-Berechtigung)
    val autor: String = "",             // EXIF Artist
)

class Puffer(private val anfang: ByteArray, val gesamt: Long, private val holen: ((Long, Int) -> ByteArray?)?) {
    // Stück der Datei: aus dem schon geladenen Anfang oder nachgeladen (höchstens 2 MB am Stück)
    fun stueck(von: Long, n: Int): ByteArray? {
        if (von < 0 || n < 0 || n > 2_000_000) return null
        if (von + n <= anfang.size) return anfang.copyOfRange(von.toInt(), (von + n).toInt())
        if (gesamt in 1 until von + n) return null
        return holen?.invoke(von, n)?.takeIf { it.size == n }
    }
    val kopf get() = anfang
}

object FotoExif {
    private val ASCII: Charset = Charsets.ISO_8859_1

    fun lesen(p: Puffer): BildInfo? = runCatching {
        val b = p.kopf
        when {
            b.size >= 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() -> jpeg(p)
            b.size >= 12 && text(b, 4, 4) == "ftyp" -> heif(p)
            b.size >= 24 && b[0] == 0x89.toByte() && text(b, 1, 3) == "PNG" -> png(b)
            b.size >= 16 && text(b, 0, 4) == "RIFF" && text(b, 8, 4) == "WEBP" -> webp(b)
            b.size >= 10 && text(b, 0, 4) == "GIF8" -> BildInfo(breite = u16le(b, 6), hoehe = u16le(b, 8))
            b.size >= 8 && (text(b, 0, 4) == "II*\u0000" || text(b, 0, 4) == "MM\u0000*") -> tiff(b, 0, b.size, p, 0)
            else -> null
        }
    }.getOrNull()

    // ── JPEG: Segmente bis zum Bildanfang (SOS) durchgehen ──
    private fun jpeg(p: Puffer): BildInfo {
        var info = BildInfo()
        var pos = 2L
        var exifGefunden = false
        for (runde in 0 until 64) {
            val k = p.stueck(pos, 4) ?: break
            if (k[0] != 0xFF.toByte()) break
            val marke = k[1].toInt() and 0xFF
            if (marke == 0xD8 || marke in 0xD0..0xD7 || marke == 0x01) { pos += 2; continue }
            if (marke == 0xDA || marke == 0xD9) break
            val laenge = u16be(k, 2)
            if (laenge < 2) break
            val inhaltVon = pos + 4
            val inhaltN = laenge - 2
            when {
                marke == 0xE1 && !exifGefunden -> {
                    val anfang = p.stueck(inhaltVon, minOf(inhaltN, 40)) ?: ByteArray(0)
                    if (anfang.size >= 6 && text(anfang, 0, 4) == "Exif") {
                        p.stueck(inhaltVon + 6, inhaltN - 6)?.let { t -> info = tiff(t, 0, t.size, null, 0, info.copy()); exifGefunden = true }
                    } else if (text(anfang, 0, minOf(anfang.size, 28)).startsWith("http://ns.adobe.com/xap/1.0/")) {
                        p.stueck(inhaltVon, inhaltN)?.let { x -> if (bewegtXmp(String(x, Charsets.UTF_8))) info = info.copy(bewegt = true) }
                    }
                }
                marke in 0xC0..0xCF && marke != 0xC4 && marke != 0xC8 && marke != 0xCC -> {
                    p.stueck(inhaltVon, 5)?.let { s -> info = info.copy(hoehe = u16be(s, 1), breite = u16be(s, 3)) }
                    break
                }
            }
            pos += 2 + laenge
        }
        return info
    }

    // Google/Samsung „Bewegte Fotos“: Kennzeichen im XMP
    private fun bewegtXmp(x: String) = x.contains("MotionPhoto=\"1\"") || x.contains("MicroVideo=\"1\"") ||
        x.contains("<GCamera:MotionPhoto>1") || x.contains("<GCamera:MicroVideo>1")

    // ── TIFF-Block (EXIF): IFD0, EXIF-IFD, GPS-IFD, IFD1 (Vorschaubild) ──
    private fun tiff(t: ByteArray, basis: Int, ende: Int, p: Puffer?, dateiBasis: Long, start: BildInfo = BildInfo()): BildInfo {
        if (ende - basis < 8) return start
        val le = t[basis] == 'I'.code.toByte()
        fun u16(o: Int) = if (o + 2 > ende) 0 else if (le) (t[o].toInt() and 0xFF) or ((t[o + 1].toInt() and 0xFF) shl 8) else ((t[o].toInt() and 0xFF) shl 8) or (t[o + 1].toInt() and 0xFF)
        fun u32(o: Int): Long = if (o + 4 > ende) 0 else if (le) (u16(o).toLong() or (u16(o + 2).toLong() shl 16)) else ((u16(o).toLong() shl 16) or u16(o + 2).toLong())
        val werte = HashMap<Int, Any>()
        val groessen = intArrayOf(0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8)

        fun ifd(off: Long, merkeVorsatz: Int, tiefe: Int): Long {
            val o = basis + off.toInt()
            if (off <= 0 || o + 2 > ende || tiefe > 4) return 0
            val n = u16(o)
            if (n > 500) return 0
            for (i in 0 until n) {
                val e = o + 2 + i * 12
                if (e + 12 > ende) break
                val tag = u16(e); val typ = u16(e + 2); val anzahl = u32(e + 4)
                if (typ !in 1..12 || anzahl > 100_000) continue
                val bytes = groessen[typ] * anzahl
                val wo = if (bytes <= 4) e + 8 else basis + u32(e + 8).toInt()
                if (wo < 0 || wo + bytes > ende) continue
                val schluessel = merkeVorsatz + tag
                when (typ) {
                    2 -> werte[schluessel] = String(t, wo, bytes.toInt(), ASCII).trimEnd('\u0000', ' ')
                    3 -> werte[schluessel] = u16(wo)
                    4, 9 -> werte[schluessel] = u32(wo)
                    5, 10 -> werte[schluessel] = DoubleArray(anzahl.toInt().coerceAtMost(4)) { k ->
                        val z = u32(wo + k * 8); val nn = u32(wo + k * 8 + 4)
                        if (typ == 10) (z.toInt().toDouble() / nn.toInt().toDouble().takeIf { it != 0.0 }.let { it ?: 1.0 })
                        else if (nn == 0L) 0.0 else z.toDouble() / nn.toDouble()
                    }
                    1, 7 -> werte[schluessel] = if (anzahl <= 4) (t[wo].toInt() and 0xFF) else String(t, wo, bytes.toInt().coerceAtMost(256), ASCII)
                }
            }
            return u32(o + 2 + n * 12)
        }

        val ifd0 = u32(basis + 4)
        val ifd1 = ifd(ifd0, 0, 0)
        (werte[0x8769] as? Long)?.let { ifd(it, 0x10000, 1) }
        (werte[0x8825] as? Long)?.let { ifd(it, 0x20000, 1) }
        if (ifd1 > 0) ifd(ifd1, 0x30000, 1)

        fun s(k: Int) = (werte[k] as? String).orEmpty().trim()
        fun r(k: Int) = (werte[k] as? DoubleArray)?.firstOrNull() ?: 0.0
        fun z(k: Int) = when (val v = werte[k]) { is Int -> v; is Long -> v.toInt(); else -> 0 }

        var info = start
        val datum = datum(s(0x19003)).takeIf { it > 0 } ?: datum(s(0x19004)).takeIf { it > 0 } ?: datum(s(0x0132))
        if (datum > 0) info = info.copy(zeit = datum, zone = zone(s(0x19011)) ?: zone(s(0x19010)))
        val ausr = z(0x0112)
        if (ausr in 1..8) info = info.copy(ausrichtung = ausr)
        if (info.breite == 0) { val w = z(0x1A002); val h = z(0x1A003); if (w > 0 && h > 0) info = info.copy(breite = w, hoehe = h) }
        info = info.copy(hersteller = s(0x010F), modell = s(0x0110), objektiv = s(0x1A434),
            blende = r(0x1829D).toFloat(), belichtung = r(0x1829A).toFloat(), iso = z(0x18827), brennweite = r(0x1920A).toFloat())
        val lat = grad(werte[0x20002] as? DoubleArray, s(0x20001)); val lon = grad(werte[0x20004] as? DoubleArray, s(0x20003))
        if (lat != null && lon != null && !(lat == 0.0 && lon == 0.0) && lat in -90.0..90.0 && lon in -180.0..180.0) info = info.copy(lat = lat, lon = lon)
        else if (werte.containsKey(0x8825) && (lat ?: 0.0) == 0.0 && (lon ?: 0.0) == 0.0) info = info.copy(ortEntfernt = true)
        s(0x013B).takeIf { it.isNotEmpty() }?.let { info = info.copy(autor = it) }
        // Vorschaubild im IFD1 (Versatz relativ zum TIFF-Anfang)
        val vOff = (werte[0x30201] as? Long)?.toInt() ?: 0; val vLen = (werte[0x30202] as? Long)?.toInt() ?: 0
        if (vOff > 0 && vLen in 100..200_000) {
            info = if (basis + vOff + vLen <= ende) info.copy(vorschau = t.copyOfRange(basis + vOff, basis + vOff + vLen))
            else info.copy(vorschau = p?.stueck(dateiBasis + vOff, vLen))
        }
        return info
    }

    private fun grad(d: DoubleArray?, ref: String): Double? {
        if (d == null || d.isEmpty()) return null
        val g = d[0] + (d.getOrElse(1) { 0.0 }) / 60 + (d.getOrElse(2) { 0.0 }) / 3600
        return if (ref.startsWith("S") || ref.startsWith("W")) -g else g
    }

    // „2023:07:14 15:32:10“ → Wanduhrzeit als UTC-Millisekunden
    fun datum(s: String): Long {
        val m = Regex("^(\\d{4})[:-](\\d{2})[:-](\\d{2})[ T](\\d{2}):(\\d{2}):?(\\d{2})?").find(s.trim()) ?: return 0
        val j = m.groupValues[1].toInt(); val mo = m.groupValues[2].toInt(); val t = m.groupValues[3].toInt()
        if (j < 1900 || mo !in 1..12 || t !in 1..31) return 0
        return Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear(); set(j, mo - 1, t, m.groupValues[4].toInt().coerceIn(0, 23), m.groupValues[5].toInt().coerceIn(0, 59), (m.groupValues[6].toIntOrNull() ?: 0).coerceIn(0, 59))
        }.timeInMillis
    }

    // „+02:00“ → 120
    private fun zone(s: String): Int? {
        val m = Regex("^([+-])(\\d{2}):?(\\d{2})").find(s.trim()) ?: return null
        val min = m.groupValues[2].toInt() * 60 + m.groupValues[3].toInt()
        return if (m.groupValues[1] == "-") -min else min
    }

    // ── HEIF/HEIC/AVIF: meta-Kasten lesen (pitm, iinf, iloc, iprp) ──
    private class Kasten(val typ: String, val von: Long, val inhalt: Long, val ende: Long)

    private fun kaesten(p: Puffer, von: Long, bis: Long): List<Kasten> {
        val liste = ArrayList<Kasten>()
        var pos = von
        while (pos + 8 <= bis && liste.size < 200) {
            val k = p.stueck(pos, 16) ?: p.stueck(pos, 8) ?: break
            var groesse = u32be(k, 0)
            val typ = text(k, 4, 4)
            var inhalt = pos + 8
            if (groesse == 1L && k.size >= 16) { groesse = (u32be(k, 8) shl 32) or u32be(k, 12); inhalt = pos + 16 }
            if (groesse == 0L) groesse = (if (p.gesamt > 0) p.gesamt else bis) - pos
            if (groesse < 8) break
            liste += Kasten(typ, pos, inhalt, pos + groesse)
            pos += groesse
        }
        return liste
    }

    private fun heif(p: Puffer): BildInfo? {
        val oben = kaesten(p, 0, if (p.gesamt > 0) p.gesamt else Long.MAX_VALUE / 4)
        val meta = oben.firstOrNull { it.typ == "meta" } ?: return null
        val m = p.stueck(meta.inhalt, (meta.ende - meta.inhalt).toInt().coerceAtMost(1_500_000)) ?: return null
        val mp = Puffer(m, m.size.toLong(), null)
        val kinder = kaesten(mp, 4, m.size.toLong())          // FullBox: 4 Bytes Version/Flags
        fun inh(k: Kasten) = m.copyOfRange(k.inhalt.toInt(), k.ende.toInt().coerceAtMost(m.size))

        var primaer = 0L
        kinder.firstOrNull { it.typ == "pitm" }?.let { val d = inh(it); primaer = if (d[0].toInt() == 0) u16be(d, 4).toLong() else u32be(d, 4) }

        // Elemente: Nummer → Typ (hvc1, av01, grid, Exif, mime …)
        val typen = HashMap<Long, String>()
        kinder.firstOrNull { it.typ == "iinf" }?.let { k ->
            val d = inh(k); val v = d[0].toInt()
            val start = if (v == 0) 6 else 8
            for (infe in kaesten(Puffer(d, d.size.toLong(), null), start.toLong(), d.size.toLong()).filter { it.typ == "infe" }) {
                val e = d.copyOfRange(infe.inhalt.toInt(), infe.ende.toInt())
                val ev = e[0].toInt()
                if (ev < 2) continue
                val id = if (ev == 2) u16be(e, 4).toLong() else u32be(e, 4)
                val typOff = if (ev == 2) 8 else 10
                if (e.size >= typOff + 4) typen[id] = text(e, typOff, 4)
            }
        }

        // Ort der Daten: Element → Liste (Versatz, Länge)
        class Ausmass(val methode: Int, val stuecke: List<Pair<Long, Long>>)
        val orte = HashMap<Long, Ausmass>()
        kinder.firstOrNull { it.typ == "iloc" }?.let { k ->
            val d = inh(k); val v = d[0].toInt()
            var o = 4
            val offGr = (d[o].toInt() shr 4) and 0xF; val lenGr = d[o].toInt() and 0xF
            val basisGr = (d[o + 1].toInt() shr 4) and 0xF; val indexGr = if (v == 1 || v == 2) d[o + 1].toInt() and 0xF else 0
            o += 2
            fun zahl(gr: Int): Long { var x = 0L; repeat(gr) { x = (x shl 8) or (d[o].toLong() and 0xFF); o++ }; return x }
            val anzahl = if (v < 2) zahl(2) else zahl(4)
            repeat(anzahl.toInt().coerceAtMost(2000)) {
                val id = if (v < 2) zahl(2) else zahl(4)
                val methode = if (v == 1 || v == 2) (zahl(2).toInt() and 0xF) else 0
                zahl(2)                                         // data_reference_index
                val basisOff = zahl(basisGr)
                val n = zahl(2).toInt()
                val stuecke = ArrayList<Pair<Long, Long>>()
                repeat(n.coerceAtMost(64)) {
                    if (indexGr > 0) zahl(indexGr)
                    val off = zahl(offGr); val len = zahl(lenGr)
                    stuecke += (basisOff + off) to len
                }
                orte[id] = Ausmass(methode, stuecke)
            }
        }

        // Eigenschaften: Maße (ispe) und Drehung (irot) des Hauptbilds
        var breite = 0; var hoehe = 0; var drehung = 0
        kinder.firstOrNull { it.typ == "iprp" }?.let { k ->
            val d = inh(k); val dp = Puffer(d, d.size.toLong(), null)
            val teile = kaesten(dp, 0, d.size.toLong())
            val ipco = teile.firstOrNull { it.typ == "ipco" } ?: return@let
            val eigenschaften = kaesten(dp, ipco.inhalt, ipco.ende)
            val zuordnung = HashMap<Long, List<Int>>()
            teile.filter { it.typ == "ipma" }.forEach { ipma ->
                val e = d.copyOfRange(ipma.inhalt.toInt(), ipma.ende.toInt())
                val v = e[0].toInt(); val gross = (e[3].toInt() and 1) == 1
                var o = 4
                val n = u32be(e, o); o += 4
                repeat(n.toInt().coerceAtMost(5000)) {
                    val id = if (v < 1) u16be(e, o).toLong().also { o += 2 } else u32be(e, o).also { o += 4 }
                    val z = e[o].toInt() and 0xFF; o++
                    val liste = ArrayList<Int>()
                    repeat(z) { liste += if (gross) (u16be(e, o) and 0x7FFF).also { o += 2 } else (e[o].toInt() and 0x7F).also { o++ } }
                    zuordnung[id] = liste
                }
            }
            for (i in zuordnung[primaer].orEmpty()) {
                val prop = eigenschaften.getOrNull(i - 1) ?: continue
                val e = d.copyOfRange(prop.inhalt.toInt(), prop.ende.toInt())
                when (prop.typ) {
                    "ispe" -> if (e.size >= 12) { breite = u32be(e, 4).toInt(); hoehe = u32be(e, 8).toInt() }
                    "irot" -> if (e.isNotEmpty()) drehung = (e[0].toInt() and 3) * 90
                }
            }
        }

        var info = BildInfo(breite = breite, hoehe = hoehe)
        // EXIF-Element: die ersten 4 Bytes sagen, wo der TIFF-Kopf beginnt
        val exifId = typen.entries.firstOrNull { it.value == "Exif" }?.key
        val ausmass = exifId?.let { orte[it] }
        if (ausmass != null && ausmass.methode == 0 && ausmass.stuecke.size == 1) {
            val (off, len) = ausmass.stuecke[0]
            val roh = p.stueck(off, len.toInt().coerceAtMost(256_000))
            if (roh != null && roh.size > 8) {
                val vor = u32be(roh, 0).toInt() + 4
                if (vor in 4 until roh.size - 8) info = tiff(roh, vor, roh.size, p, off + vor, info)
            }
        }
        // Drehung steckt bei HEIF in irot (EXIF-Orientation ist dann meist 1); als EXIF-Wert ausdrücken
        if (drehung != 0) info = info.copy(ausrichtung = when (drehung) { 90 -> 8; 180 -> 3; 270 -> 6; else -> 1 })
        return info
    }

    // ── PNG: IHDR (Maße), eXIf (selten) ──
    private fun png(b: ByteArray): BildInfo {
        var info = BildInfo(breite = u32be(b, 16).toInt(), hoehe = u32be(b, 20).toInt())
        var pos = 8
        while (pos + 12 <= b.size) {
            val len = u32be(b, pos).toInt(); val typ = text(b, pos + 4, 4)
            if (len < 0 || pos + 12 + len > b.size) break
            if (typ == "eXIf") info = tiff(b, pos + 8, pos + 8 + len, null, 0, info)
            if (typ == "IDAT") break
            pos += 12 + len
        }
        return info
    }

    // ── WebP: VP8X/VP8/VP8L (Maße), EXIF-Abschnitt ──
    private fun webp(b: ByteArray): BildInfo {
        var info = BildInfo()
        var pos = 12
        while (pos + 8 <= b.size) {
            val typ = text(b, pos, 4); val len = u32le(b, pos + 4).toInt()
            val d = pos + 8
            if (len < 0) break
            when (typ) {
                "VP8X" -> if (d + 10 <= b.size) info = info.copy(breite = u24le(b, d + 4) + 1, hoehe = u24le(b, d + 7) + 1)
                "VP8 " -> if (info.breite == 0 && d + 10 <= b.size) info = info.copy(breite = u16le(b, d + 6) and 0x3FFF, hoehe = u16le(b, d + 8) and 0x3FFF)
                "VP8L" -> if (info.breite == 0 && d + 5 <= b.size) {
                    val bits = u32le(b, d + 1)
                    info = info.copy(breite = (bits and 0x3FFF).toInt() + 1, hoehe = ((bits shr 14) and 0x3FFF).toInt() + 1)
                }
                "EXIF" -> if (d + len <= b.size) {
                    val start = if (text(b, d, 4) == "Exif") d + 6 else d
                    info = tiff(b, start, d + len, null, 0, info)
                }
            }
            pos = d + len + (len and 1)
        }
        return info
    }

    // ── kleine Helfer ──
    private fun text(b: ByteArray, o: Int, n: Int) = if (o + n <= b.size && o >= 0) String(b, o, n, ASCII) else ""
    private fun u16be(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
    private fun u16le(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun u24le(b: ByteArray, o: Int) = u16le(b, o) or ((b[o + 2].toInt() and 0xFF) shl 16)
    private fun u32be(b: ByteArray, o: Int): Long = (u16be(b, o).toLong() shl 16) or u16be(b, o + 2).toLong()
    private fun u32le(b: ByteArray, o: Int): Long = u16le(b, o).toLong() or (u16le(b, o + 2).toLong() shl 16)
}
