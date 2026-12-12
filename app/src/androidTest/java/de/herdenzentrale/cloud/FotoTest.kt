package de.herdenzentrale.cloud

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

// Fotos im Emulator: nur erzeugte Farbverläufe mit künstlichen Aufnahmedaten – keine echten Fotos.
// Prüft das Lesen der Aufnahmedaten (JPEG, HEIC mit EXIF hinter 64 KB, PNG, WebP), Index, Suche, Zusammenführen,
// misst Laden/Sortieren bei 50.000 Fotos und macht Bildschirmfotos (Zeitachse, Dichte, Auswahl, Alben, Suche, Vollbild, Infos).
class FotoTest {
    @get:Rule val regel = createAndroidComposeRule<ComponentActivity>()

    private fun log(t: String) = android.util.Log.i("CloudTest", t)
    private fun pruefen(ok: Boolean, text: String) = log((if (ok) "OK " else "FALSCH ") + text)
    private fun warten(ms: Long) { val ende = System.currentTimeMillis() + ms; regel.waitUntil(ms + 5000) { System.currentTimeMillis() >= ende } }
    private fun shell(befehl: String) {
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(befehl).use { pfd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).readBytes()
        }
    }
    private fun foto(name: String) { warten(1500); shell("screencap -p /data/local/tmp/fotos/$name.png"); log("Foto $name") }

    private fun bitmap(a: Int, z: Int, w: Int = 600, h: Int = 450): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), a, z, Shader.TileMode.CLAMP) })
        cv.drawCircle(w * 0.7f, h * 0.35f, h * 0.24f, Paint().apply { color = 0x33FFFFFF })
        return bmp
    }
    private fun jpeg(b: Bitmap) = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()

    // TIFF-Block aus dem APP1-Segment eines JPEG
    private fun tiffAus(j: ByteArray): ByteArray {
        var p = 2
        while (p + 4 < j.size) {
            val marke = j[p + 1].toInt() and 0xFF
            val len = ((j[p + 2].toInt() and 0xFF) shl 8) or (j[p + 3].toInt() and 0xFF)
            if (marke == 0xE1 && String(j, p + 4, 4, Charsets.ISO_8859_1) == "Exif") return j.copyOfRange(p + 10, p + 2 + len)
            p += 2 + len
        }
        error("kein EXIF")
    }

    // Kleines HEIF von Hand: ftyp, meta (hdlr, pitm, iinf, iloc v1, iprp mit ispe + irot), mdat mit 100 KB „Bild“ und dahinter EXIF
    private fun heif(tiff: ByteArray): ByteArray {
        fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
        fun u32(v: Long) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        fun box(typ: String, inhalt: ByteArray) = u32(8L + inhalt.size) + typ.toByteArray() + inhalt
        fun voll(typ: String, v: Int, inhalt: ByteArray, flags: Int = 0) = box(typ, byteArrayOf(v.toByte(), (flags shr 16).toByte(), (flags shr 8).toByte(), flags.toByte()) + inhalt)
        val bildDaten = ByteArray(100_000) { (it % 251).toByte() }
        val exif = u32(6) + "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + tiff
        fun meta(x1: Long, x2: Long): ByteArray {
            val hdlr = voll("hdlr", 0, u32(0) + "pict".toByteArray() + ByteArray(12) + byteArrayOf(0))
            val pitm = voll("pitm", 0, u16(1))
            val iinf = voll("iinf", 0, u16(2) + voll("infe", 2, u16(1) + u16(0) + "hvc1".toByteArray() + byteArrayOf(0)) +
                voll("infe", 2, u16(2) + u16(0) + "Exif".toByteArray() + byteArrayOf(0)))
            val iloc = voll("iloc", 1, byteArrayOf(0x44, 0x00) + u16(2) +
                u16(1) + u16(0) + u16(0) + u16(1) + u32(x1) + u32(bildDaten.size.toLong()) +
                u16(2) + u16(0) + u16(0) + u16(1) + u32(x2) + u32(exif.size.toLong()))
            val ipco = box("ipco", voll("ispe", 0, u32(4032) + u32(3024)) + box("irot", byteArrayOf(1)))
            val ipma = voll("ipma", 0, u32(1) + u16(1) + byteArrayOf(2, 0x81.toByte(), 0x82.toByte()))
            return voll("meta", 0, hdlr + pitm + iinf + iloc + box("iprp", ipco + ipma))
        }
        val ftyp = box("ftyp", "heic".toByteArray() + u32(0) + "mif1heic".toByteArray())
        val start = ftyp.size + meta(0, 0).size + 8L
        return ftyp + meta(start, start + bildDaten.size) + box("mdat", bildDaten + exif)
    }

    @Test
    fun fotos() {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        shell("mkdir -p /data/local/tmp/fotos")

        // ── 1. Aufnahmedaten lesen ──
        val f0 = File(c.cacheDir, "test-exif.jpg")
        f0.writeBytes(jpeg(bitmap(0xFF3E63DD.toInt(), 0xFF8FB4EC.toInt(), 800, 600)))
        android.media.ExifInterface(f0.path).apply {
            setAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL, "2023:07:14 15:32:10")
            setAttribute("OffsetTimeOriginal", "+02:00")
            setAttribute(android.media.ExifInterface.TAG_MAKE, "Google")
            setAttribute(android.media.ExifInterface.TAG_MODEL, "Pixel 7")
            setAttribute(android.media.ExifInterface.TAG_ORIENTATION, "6")
            setAttribute(android.media.ExifInterface.TAG_GPS_LATITUDE, "54/1,26/1,2400/100")
            setAttribute(android.media.ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            setAttribute(android.media.ExifInterface.TAG_GPS_LONGITUDE, "12/1,41/1,1200/100")
            setAttribute(android.media.ExifInterface.TAG_GPS_LONGITUDE_REF, "E")
            setAttribute(android.media.ExifInterface.TAG_F_NUMBER, "1.8")
            setAttribute(android.media.ExifInterface.TAG_EXPOSURE_TIME, "0.008333")
            setAttribute(android.media.ExifInterface.TAG_ISO_SPEED_RATINGS, "100")
            setAttribute(android.media.ExifInterface.TAG_FOCAL_LENGTH, "681/100")
            saveAttributes()
        }
        val jb = f0.readBytes()
        val ji = FotoExif.lesen(Puffer(jb.copyOf(minOf(jb.size, 65536)), jb.size.toLong(), null))
        val zeitSoll = FotoExif.datum("2023:07:14 15:32:10")
        pruefen(ji != null && ji.zeit == zeitSoll && ji.zone == 120 && ji.breite == 800 && ji.hoehe == 600 && ji.ausrichtung == 6 &&
            kotlin.math.abs((ji.lat ?: 0.0) - 54.44) < 0.001 && kotlin.math.abs((ji.lon ?: 0.0) - 12.6867) < 0.001 &&
            ji.modell == "Pixel 7" && kotlin.math.abs(ji.blende - 1.8f) < 0.01 && ji.iso == 100 && kotlin.math.abs(ji.brennweite - 6.81f) < 0.01,
            "JPEG-EXIF: ${ji?.copy(vorschau = null)}")
        val jf = FotoEinlesen.mitInfo(Foto("r", "/Urlaub/IMG.jpg", "x", jb.size.toLong(), 0), ji!!)
        pruefen(jf.kamera == "Google Pixel 7" && jf.zeigeBreite == 600 && jf.zeitQuelle == Foto.Z_AUFNAHME, "Foto aus EXIF: ${jf.kamera}, angezeigt ${jf.zeigeBreite}×${jf.zeigeHoehe}")
        regel.runOnUiThread { Videos.laden(c) }
        val ort = kotlinx.coroutines.runBlocking { Orte.suchen(c, ji.lat!!, ji.lon!!) }
        pruefen(ort != null, "Ort aus GPS (Ortsliste): $ort")

        val hb = heif(tiffAus(jb))
        var nachgeladen = 0
        val hi = FotoExif.lesen(Puffer(hb.copyOf(65536), hb.size.toLong()) { von, n -> nachgeladen++; hb.copyOfRange(von.toInt(), (von + n).toInt()) })
        pruefen(hi != null && hi.breite == 4032 && hi.hoehe == 3024 && hi.ausrichtung == 8 && hi.zeit == zeitSoll && hi.lat != null && nachgeladen >= 1,
            "HEIC (EXIF hinter 64 KB, $nachgeladen× nachgeladen): ${hi?.copy(vorschau = null)}")

        // Android nullt GPS beim Weitergeben ohne „Medien-Standort“: erkennen
        val f1 = File(c.cacheDir, "test-genullt.jpg")
        f1.writeBytes(jpeg(bitmap(0xFF3E63DD.toInt(), 0xFF8FB4EC.toInt(), 400, 300)))
        android.media.ExifInterface(f1.path).apply {
            setAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL, "2026:11:26 07:35:37")
            setAttribute(android.media.ExifInterface.TAG_GPS_LATITUDE, "0/1,0/1,0/1"); setAttribute(android.media.ExifInterface.TAG_GPS_LONGITUDE, "0/1,0/1,0/1")
            setAttribute("Artist", "Alex"); saveAttributes()
        }
        val gb = f1.readBytes()
        val gi = FotoExif.lesen(Puffer(gb, gb.size.toLong(), null))
        pruefen(gi?.ortEntfernt == true && gi.lat == null && gi.autor == "Alex", "Genullte Ortsangaben erkannt: ortEntfernt=${gi?.ortEntfernt}, Autor „${gi?.autor}“")
        pruefen(ji.ortEntfernt == false, "Echte Ortsangaben nicht als entfernt markiert")

        val pb = ByteArrayOutputStream().also { bitmap(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 300, 200).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val wb = ByteArrayOutputStream().also { bitmap(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 320, 240).compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, it) }.toByteArray()
        val pi = FotoExif.lesen(Puffer(pb, pb.size.toLong(), null)); val wi = FotoExif.lesen(Puffer(wb, wb.size.toLong(), null))
        pruefen(pi?.breite == 300 && pi.hoehe == 200 && wi?.breite == 320 && wi.hoehe == 240, "PNG ${pi?.breite}×${pi?.hoehe}, WebP ${wi?.breite}×${wi?.hoehe}")
        val farbe = FotoEinlesen.mittelfarbe(jpeg(bitmap(0xFFE8743B.toInt(), 0xFFE8743B.toInt(), 160, 120)))
        pruefen((farbe shr 16 and 0xFF) in 220..240 && (farbe and 0xFF) in 50..70, "Platzhalterfarbe: #%06X".format(farbe and 0xFFFFFF))

        // Datum aus Dateinamen
        fun n(s: String) = FotoEinlesen.zeitAusName(s)
        pruefen(n("PXL_20250712_143012345.jpg") == FotoExif.datum("2025:07:12 14:30:12") && n("Screenshot_2024-12-24-18-05-33.png") == FotoExif.datum("2024:12:24 18:05:33") &&
            n("IMG-20190101-WA0001.jpg") == FotoExif.datum("2019:01:01 12:00:00") && n("DSC01234.JPG") == 0L, "Datum aus Dateinamen")

        // ── 2. Beispielbibliothek (ohne Server: direkt in den Speicher, Bilder als „schon auf dem Handy“) ──
        regel.runOnUiThread { Konto.laden(c); Offline.bereit(c); Bereiche.laden(c); Fotos.laden(c) }
        kotlinx.coroutines.runBlocking { Fotos.warten() }
        val o = FotoOrdner("0000-fotos", "Familienfotos", "/")
        regel.runOnUiThread { Fotos.ordner.toList().forEach { Fotos.ordnerEntfernen(it) }; Fotos.ordnerHinzufuegen(o) }
        val jetzt = FotoZeit.jetzt()
        val tag = 86_400_000L
        val farben = listOf(0xFFE8743B to 0xFFF5C26B, 0xFF7A3E9D to 0xFFE96F8F, 0xFF2E7D4F to 0xFFA8D672, 0xFF3E63DD to 0xFF8FB4EC,
            0xFFB5371F to 0xFFF5A623, 0xFF14141B to 0xFF8E4EC6, 0xFF0B7A75 to 0xFF7BE0D6, 0xFFC2185B to 0xFFFFB3C7)
        val orte = listOf("Zingst", "Zingst", "Berlin", "Florenz", null, "Venedig", "Lissabon", "Berlin")
        val beispiel = ArrayList<Foto>()
        fun neu(pfad: String, zeit: Long, i: Int, video: Boolean = false, b: Int = 4032, h: Int = 3024, kamera: String = "Google Pixel 7", objektiv: String = "") {
            val (a, z) = farben[i % farben.size]
            val f = Foto(o.repo, pfad, "id$i", 3_400_000, zeit / 1000, zeit = zeit, breite = b, hoehe = h, ort = orte[i % orte.size],
                lat = if (orte[i % orte.size] != null) 54.44 else null, lon = if (orte[i % orte.size] != null) 12.69 else null,
                kamera = kamera, objektiv = objektiv, blende = 1.8f, belichtung = 1 / 120f, iso = 100, brennweite = 6.8f,
                farbe = a.toInt(), dauer = if (video) 42_000 else 0, gelesen = true)
            val bild = bitmap(a.toInt(), z.toInt(), if (b > h) 600 else 450, if (b > h) 450 else 600)
            File(Fotos.bilderOrdner, kurzHash(f.schluessel + ":" + f.id) + ".jpg").writeBytes(jpeg(bild))
            beispiel += f
        }
        var i = 0
        // heute, gestern, diese Woche, letzte Monate, frühere Jahre (darunter derselbe Kalendertag → Rückblick)
        repeat(7) { neu("/Kamera/IMG_heute_$it.jpg", jetzt - it * 1_800_000L, i++) }
        neu("/Kamera/VID_heute.mp4", jetzt - 4 * 3_600_000L, i++, video = true, b = 1920, h = 1080)
        repeat(5) { neu("/Kamera/IMG_gestern_$it.jpg", jetzt - tag - it * 3_600_000L, i++, b = 3024, h = 4032) }
        neu("/Kamera/Screenshot_neu.png", jetzt - 2 * tag, i++, b = 1080, h = 2400, kamera = "")
        neu("/Kamera/PXL_selfie.jpg", jetzt - 2 * tag - 3_600_000, i++, objektiv = "Pixel 7 front camera 2.74mm f/2.2")
        for (t in 3..40 step 3) repeat(3) { neu("/Kamera/IMG_t${t}_$it.jpg", jetzt - t * tag - it * 7_200_000L, i++) }
        neu("/Urlaub/PANO_ostsee.jpg", jetzt - 45 * tag, i++, b = 9000, h = 2400)
        // frühere Jahre: 1 und 3 Jahre zurück am selben Kalendertag (Rückblick), 5 Jahre zurück einen Tag früher (kein Rückblick)
        for (j in listOf(1, 3, 5)) repeat(4) {
            val k = java.util.Calendar.getInstance(FotoZeit.UTC).apply { timeInMillis = jetzt; add(java.util.Calendar.YEAR, -j); if (j > 3) add(java.util.Calendar.DAY_OF_MONTH, -1) }
            neu("/Archiv/${FotoZeit.jahrVon(k.timeInMillis)}/IMG_$it.jpg", k.timeInMillis - it * 60_000L, i++, kamera = "Apple iPhone 12")
        }
        val k = FotoKatalog(o, beispiel, emptyMap(), null, System.currentTimeMillis(), true)
        val album = FotoAlbum("a1", "Sommer an der Ostsee", beispiel.filter { it.ort == "Zingst" }.map { it.schluessel })
        val album2 = FotoAlbum("a2", "Weihnachten", beispiel.take(3).map { it.schluessel })
        regel.runOnUiThread {
            Fotos.katalogSetzen(k)
            Fotos.datenSetzen(o, FotoDaten(mapOf(album.id to album, album2.id to album2), mapOf(beispiel[2].schluessel to Korrektur(beschreibung = "Sandburg-Wettbewerb"))))
            Fotos.nutzerSetzen(FotoNutzerDaten(beispiel.filterIndexed { n, _ -> n % 9 == 1 }.associate { it.schluessel to (true to 1L) }))
        }
        warten(500)
        pruefen(Fotos.alle.size == beispiel.size && Fotos.alle.first().zeit >= Fotos.alle.last().zeit, "Zeitachse: ${Fotos.alle.size} Einträge, neueste zuerst")
        val rb = Fotos.rueckblick()
        pruefen(rb.map { it.first }.containsAll(listOf(FotoZeit.jahrVon(jetzt) - 1, FotoZeit.jahrVon(jetzt) - 3)), "Rückblick: ${rb.map { "${it.first}: ${it.second.size}" }}")
        pruefen(FotoSuche.suchen("zingst").size == beispiel.count { it.ort == "Zingst" } && FotoSuche.suchen("ostsee").isNotEmpty() &&
            FotoSuche.suchen("iphone").size == 12 && FotoSuche.suchen("video").size == 1 && FotoSuche.suchen("sandburg").size == 1 &&
            FotoSuche.suchen("${FotoZeit.jahrVon(jetzt) - 3}").size == 4, "Suche: Zingst ${FotoSuche.suchen("zingst").size}, Album „Ostsee“ ${FotoSuche.suchen("ostsee").size}, iPhone ${FotoSuche.suchen("iphone").size}")
        pruefen(Fotos.liste("typ:selfie").size == 1 && Fotos.liste("typ:screenshot").size == 1 && Fotos.liste("typ:panorama").size == 1, "Arten: Selfie, Screenshot, Panorama")

        // Zusammenführen: jedes Gerät hat etwas anderes geändert
        val alt = System.currentTimeMillis() - 60_000L; val spaeter = System.currentTimeMillis()
        val a = FotoDaten(mapOf("x" to FotoAlbum("x", "Alt", listOf("1"), geaendert = alt), "y" to FotoAlbum("y", "Nur hier", listOf("2"), geaendert = alt)),
            mapOf("f1" to Korrektur(ort = "Rom", geaendert = spaeter)))
        val b = FotoDaten(mapOf("x" to FotoAlbum("x", "Neu", listOf("1", "3"), geaendert = spaeter), "y" to FotoAlbum("y", "Nur hier", listOf("2"), geaendert = spaeter, geloescht = true)),
            mapOf("f1" to Korrektur(ort = "Neapel", geaendert = alt), "f2" to Korrektur(beschreibung = "Hallo")))
        val z = FotoDaten.zusammen(a, b)
        pruefen(z.alben["x"]?.name == "Neu" && z.alben["x"]?.fotos?.size == 2 && z.alben["y"]?.geloescht == true && z.korrekturen["f1"]?.ort == "Rom" && z.korrekturen.size == 2,
            "Angaben zusammengeführt: ${z.alben.values.map { it.name + (if (it.geloescht) " (gelöscht)" else "") }}, Ort f1 = ${z.korrekturen["f1"]?.ort}")
        val zj = FotoDaten.aus(org.json.JSONObject(z.json().toString()))
        pruefen(zj.alben.size == z.alben.size && zj.korrekturen["f2"]?.beschreibung == "Hallo", "Angaben als JSON hin und zurück")

        // ── 3. Messung: 50.000 Fotos ──
        val viele = (0 until 50_000).map { n ->
            Foto(o.repo, "/Mess/${n / 500}/IMG_$n.jpg", "m$n", 3_000_000L + n, 1_700_000_000L + n, zeit = 1_600_000_000_000L + n * 600_000L,
                breite = 4032, hoehe = 3024, lat = 52.5, lon = 13.4, ort = if (n % 3 == 0) "Berlin" else "Zingst", kamera = "Google Pixel 7", farbe = 0xFF336699.toInt(), gelesen = true)
        }
        val mk = FotoKatalog(o, viele, emptyMap(), null, 1, true)
        var t0 = System.nanoTime()
        val roh = ByteArrayOutputStream().also { mk.schreiben(it) }.toByteArray()
        val tSchreiben = (System.nanoTime() - t0) / 1_000_000
        t0 = System.nanoTime()
        val gelesen = FotoKatalog.lesen(roh.inputStream(), o, true)
        val tLesen = (System.nanoTime() - t0) / 1_000_000
        val gz = ByteArrayOutputStream().also { s -> java.util.zip.GZIPOutputStream(s).use { it.write(roh) } }.size()
        pruefen(gelesen.fotos.size == 50_000 && gelesen.fotos[123] == viele[123], "50.000 Fotos: schreiben $tSchreiben ms, lesen $tLesen ms, ${roh.size / 1024} KB (gepackt ${gz / 1024} KB)")
        val gespeichert = Fotos.kataloge[o.schluessel]
        regel.runOnUiThread { Fotos.katalogSetzen(mk, speichern = false) }
        t0 = System.nanoTime(); val n50 = Fotos.alle.size; val tSort = (System.nanoTime() - t0) / 1_000_000
        t0 = System.nanoTime(); val treffer = FotoSuche.suchen("zingst 2021").size; val tSuche = (System.nanoTime() - t0) / 1_000_000
        log("Messung: Zeitachse aus $n50 Fotos gebaut in $tSort ms, Suche „zingst 2021“ ($treffer Treffer) in $tSuche ms")
        regel.runOnUiThread { Fotos.katalogSetzen(gespeichert!!, speichern = false) }

        // ── 4. Bildschirmfotos und Bedienung ──
        val schritt = mutableIntStateOf(0)
        val auswahl = mutableStateOf(setOf<String>())
        var geoeffnet: Seite? = null
        var zurueck = 0
        val erstes = Fotos.alle.first { !it.foto.video }
        regel.setContent {
            CloudThema {
                Box(Modifier.fillMaxSize().background(Farbe.grund).then(if (schritt.intValue == 9) Modifier else Modifier.statusBarsPadding())) {
                    when (schritt.intValue) {
                        0 -> Column(Modifier.fillMaxSize()) { Box(Modifier.weight(1f)) { FotoStart { geoeffnet = it } }; UntereLeiste(Reiter.FOTOS, Bereiche.sichtbar) {} }
                        1 -> Column(Modifier.fillMaxSize()) { AuswahlLeiste(auswahl, null); FotoRaster(Fotos.alle, "zeit", auswahl, { geoeffnet = it }) }
                        2 -> FotoListe(FotoSeite.Liste("album:a1", "Sommer an der Ostsee"), {}, {})
                        3 -> FotoOrteSeite({}, {})
                        4 -> FotoEinstellungen {}
                        5 -> FotoPapierkorb {}
                        6 -> FotoKarteSeite({}, {})
                        9 -> FotoVollbild(FotoSeite.Vollbild("zeit", erstes.schluessel), {}, { zurueck++ })
                    }
                }
            }
        }
        val m = c.resources.displayMetrics
        val sw = m.widthPixels; val sh = m.heightPixels
        fun dimen(name: String) = c.resources.getIdentifier(name, "dimen", "android").let { if (it > 0) c.resources.getDimensionPixelSize(it) else 0 }
        val oben = dimen("status_bar_height"); val unten = dimen("navigation_bar_height")
        fun dp(v: Int) = (v * m.density).toInt()
        fun hoch() = shell("input swipe ${sw / 2} ${sh * 4 / 5} ${sw / 2} ${sh / 5} 400")
        Thema.wahl.value = Erscheinung.HELL
        regel.runOnUiThread { Fotos.stufeSetzen(0) }
        warten(3500); foto("110_zeitachse")
        hoch(); foto("111_zeitachse_weiter")
        regel.runOnUiThread { Fotos.stufeSetzen(1) }; warten(2500); foto("112_monate")
        regel.runOnUiThread { Fotos.stufeSetzen(2) }; warten(2500); foto("113_jahre")
        regel.runOnUiThread { Fotos.stufeSetzen(0) }

        // Mehrfachauswahl: gedrückt halten und über fünf Kacheln ziehen
        schritt.intValue = 1; warten(2500)
        val zelle = sw / 3
        val y0 = (oben + dp(64 + 65 + 2) + zelle / 2).toFloat()      // Statusleiste + Auswahlleiste + Tageskopf, dann Mitte der ersten Reihe
        // gedrückt halten (länger als die Langdruck-Zeit), dann in Schritten zur sechsten Kachel ziehen – echte Touch-Ereignisse mit gleicher Startzeit
        val ua = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun touch(aktion: Int, x: Float, y: Float, start: Long) {
            val e = android.view.MotionEvent.obtain(start, android.os.SystemClock.uptimeMillis(), aktion, x, y, 0).apply { source = android.view.InputDevice.SOURCE_TOUCHSCREEN }
            ua.injectInputEvent(e, true); e.recycle()
        }
        val start = android.os.SystemClock.uptimeMillis()
        touch(android.view.MotionEvent.ACTION_DOWN, zelle / 2f, y0, start)
        warten(1000)
        for (s in 1..12) { touch(android.view.MotionEvent.ACTION_MOVE, zelle / 2f + (zelle * 2f) * s / 12, y0 + zelle * s / 12f, start); warten(40) }
        touch(android.view.MotionEvent.ACTION_UP, zelle * 2.5f, y0 + zelle, start)
        warten(1500)
        pruefen(auswahl.value.size in 4..6, "Ziehen wählt mehrere: ${auswahl.value.size} gewählt")
        foto("114_auswahl")
        auswahl.value = emptySet(); warten(800)
        shell("input tap ${zelle / 2} ${y0.toInt()}")
        warten(1200)
        pruefen(geoeffnet is FotoSeite.Vollbild, "Antippen öffnet das Vollbild: $geoeffnet")

        schritt.intValue = 0; warten(1500)
        // Segment „Alben“ und „Suche“ über Tippen
        val segY = oben + dp(18 + 44 + 12 + 20)
        shell("input tap ${sw / 2} $segY"); warten(2500); foto("115_alben"); hoch(); foto("116_alben_unten")
        shell("input tap ${sw * 5 / 6} $segY"); warten(2500); foto("117_suche")
        schritt.intValue = 2; warten(2500); foto("118_album")
        schritt.intValue = 3; warten(2500); foto("119_orte")
        schritt.intValue = 4; warten(2500); foto("120_einstellungen")
        hoch(); foto("120b_einstellungen_unten"); hoch(); foto("120c_einstellungen_ende")
        schritt.intValue = 6; warten(15000); foto("126_karte")
        Thema.wahl.value = Erscheinung.DUNKEL
        schritt.intValue = 0; warten(3000); shell("input tap ${sw / 6} $segY"); warten(2000); foto("121_zeitachse_dunkel")
        schritt.intValue = 9; warten(3500); foto("122_vollbild")
        shell("input swipe ${sw * 4 / 5} ${sh / 2} ${sw / 5} ${sh / 2} 250"); warten(2000); foto("124_vollbild_naechstes")
        // Infos (Knopf unten, vierter von fünf: Teilen, Bearbeiten, Favorit, Infos, Löschen)
        // über den Namen antippen: die Höhe der Systemleiste schwankt im Emulator (Tastatur-Reste nach Eingabefeldern mit Fokus)
        runCatching { regel.onAllNodesWithContentDescription("Infos").onFirst().performClick() }
            .onFailure { shell("input tap ${sw * 69 / 100} ${sh - unten - dp(8 + 22)}") }
        warten(2500); foto("125_infos")
        shell("input keyevent 4"); warten(1500)
        Thema.wahl.value = Erscheinung.HELL
        shell("input swipe ${sw / 2} ${sh / 3} ${sw / 2} ${sh * 5 / 6} 300"); warten(1500)
        pruefen(zurueck == 1, "Nach unten wischen schließt das Vollbild ($zurueck×)")
        log("Fototest zu Ende")
    }
}
