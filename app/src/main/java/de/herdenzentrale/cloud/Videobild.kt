package de.herdenzentrale.cloud

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.media.MediaMetadataRetriever
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.request.Options
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest

// ── Standbild aus einem Video als Vorschau ──
// Android liest dafür nur den Anfang des Videos (per HTTP-Bereichsanfragen), nicht die ganze Datei.
// Ergebnis landet als JPEG im Cache; der Schlüssel enthält die Datei-ID, also neu bei geänderter Datei.
data class VideoStandbild(val schluessel: String, val datei: File?, val repo: String?, val pfad: String?)

class VideoAbruf(private val d: VideoStandbild, private val o: Options) : Fetcher {

    override suspend fun fetch(): FetchResult {
        val ordner = File(o.context.cacheDir, "videobild").apply { mkdirs() }
        val name = MessageDigest.getInstance("SHA-1").digest(d.schluessel.toByteArray()).joinToString("") { "%02x".format(it) }
        val jpg = File(ordner, "$name.jpg")
        val fehlschlag = File(ordner, "$name.fehlt")   // nicht jedes Mal neu versuchen, wenn ein Video keins hergibt
        if (jpg.isFile) BitmapFactory.decodeFile(jpg.path)?.let { return ergebnis(it, DataSource.DISK) }
        if (fehlschlag.isFile) throw IOException("kein Standbild")

        val bild = gleichzeitig.withPermit { holen() }
        if (bild == null) { fehlschlag.createNewFile(); throw IOException("kein Standbild") }
        withContext(Dispatchers.IO) { runCatching { jpg.outputStream().use { bild.compress(Bitmap.CompressFormat.JPEG, 82, it) } } }
        return ergebnis(bild, DataSource.NETWORK)
    }

    private fun ergebnis(b: Bitmap, quelle: DataSource) =
        DrawableResult(BitmapDrawable(o.context.resources, b), isSampled = true, dataSource = quelle)

    private suspend fun holen(): Bitmap? {
        // Kein Link (z. B. gerade offline) ist kein Fehlschlag des Videos – darum Ausnahme statt null
        val repo = d.repo
        val pfad = d.pfad
        val link: String? = when {
            d.datei != null -> null
            repo != null && pfad != null -> runCatching { Api.downloadLink(repo, pfad) }.getOrElse { throw IOException("offline") }
            else -> return null
        }
        return withContext(Dispatchers.IO) {
            val m = MediaMetadataRetriever()
            try {
                if (d.datei != null) m.setDataSource(d.datei.path) else m.setDataSource(link, HashMap())
                // Bei 1 s ist meist schon etwas zu sehen; sehr kurze Videos: erstes Bild
                val roh = m.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: m.getFrameAtTime(0) ?: return@withContext null
                verkleinern(roh, 512)
            } catch (e: Exception) {
                null
            } finally {
                runCatching { m.release() }
            }
        }
    }

    private fun verkleinern(b: Bitmap, max: Int): Bitmap {
        val f = max.toFloat() / maxOf(b.width, b.height)
        if (f >= 1f) return b
        return Bitmap.createScaledBitmap(b, (b.width * f).toInt().coerceAtLeast(1), (b.height * f).toInt().coerceAtLeast(1), true)
            .also { if (it !== b) b.recycle() }
    }

    class Fabrik : Fetcher.Factory<VideoStandbild> {
        override fun create(data: VideoStandbild, options: Options, imageLoader: ImageLoader): Fetcher = VideoAbruf(data, options)
    }

    companion object {
        // Höchstens zwei Videos zugleich anzapfen – sonst stockt das Netz bei vollen Ordnern
        private val gleichzeitig = Semaphore(2)
    }
}
