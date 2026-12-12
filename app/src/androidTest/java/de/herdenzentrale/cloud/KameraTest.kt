package de.herdenzentrale.cloud

import android.content.ContentValues
import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Test

// Kamera-Upload ohne Server: erzeugte Bilder in DCIM/Camera und Pictures/Screenshots ablegen, Abfrage, Zielordner,
// eine Runde mit Ersatz-Hochlader (zählt nur) – und dass nichts doppelt hochgeladen wird.
class KameraTest {
    private fun log(t: String) = android.util.Log.i("CloudTest", t)
    private fun pruefen(ok: Boolean, text: String) = log((if (ok) "OK " else "FALSCH ") + text)

    @Test
    fun kamera() = runBlocking<Unit> {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        Konto.laden(c)
        val p = c.getSharedPreferences("kamera", android.content.Context.MODE_PRIVATE)
        p.edit().clear().putString("repo", "0000-meine").putString("repoName", "Meine Bibliothek").putString("pfad", "/Kamera").putLong("stand", System.currentTimeMillis() / 1000 - 5).apply()
        val angelegt = ArrayList<android.net.Uri>()
        fun ablegen(name: String, ordner: String) {
            val werte = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name); put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, ordner)
            }
            val uri = c.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, werte)!!
            c.contentResolver.openOutputStream(uri)!!.use { Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF3366AA.toInt()) }.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            angelegt += uri
        }
        try {
            Thread.sleep(1500)
            ablegen("PXL_test_1.jpg", "DCIM/Camera/"); ablegen("PXL_test_2.jpg", "DCIM/Camera/"); ablegen("Screenshot_test.png.jpg", "Pictures/Screenshots/")
            Thread.sleep(500)
            pruefen(KameraUpload.vollZugriff(c), "Zugriff auf Fotos erteilt")
            val neu = KameraUpload.neue(c)
            pruefen(neu.map { it.name }.containsAll(listOf("PXL_test_1.jpg", "PXL_test_2.jpg")) && neu.none { it.name.startsWith("Screenshot") }, "Neue Kamerabilder: ${neu.map { it.name }}")
            p.edit().putBoolean("screenshots", true).apply()
            pruefen(KameraUpload.neue(c).any { it.name.startsWith("Screenshot") }, "Mit Screenshots: ${KameraUpload.neue(c).map { it.name }}")
            p.edit().putBoolean("screenshots", false).apply()
            val m = neu.first()
            val ordner = KameraUpload.zielOrdner(c, m, "/Kamera")
            pruefen(Regex("/Kamera/20\\d\\d/\\d\\d").matches(ordner), "Zielordner: $ordner")
            val bytes = KameraUpload.oeffnen(c, m).use { it.readBytes() }
            pruefen(bytes.size.toLong() == m.groesse, "Datei lesbar mit Ortsangaben-Zugriff: ${bytes.size} Bytes")
            val hoch = ArrayList<String>()
            val n = KameraUpload.runde(c, hoch = { med, o -> hoch += "$o/${med.name}" })
            pruefen(n == neu.size && hoch.size == neu.size, "Runde: $n hochgeladen → $hoch")
            val nochmal = KameraUpload.runde(c, hoch = { med, _ -> hoch += med.name })
            pruefen(nochmal == 0, "Zweite Runde lädt nichts doppelt ($nochmal)")
        } finally {
            angelegt.forEach { runCatching { c.contentResolver.delete(it, null, null) } }
            p.edit().clear().apply()
        }
        log("Kameratest zu Ende")
    }
}
