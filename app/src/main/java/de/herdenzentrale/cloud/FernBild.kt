package de.herdenzentrale.cloud

import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.request.Options
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

// ── Vorschaubild ohne Hilfe des Servers: das Bild selbst holen und auf dem Handy verkleinern ──
// Für Anbieter ohne Vorschau-Schnittstelle (WebDAV, S3) und später für Tresore (der Server sieht dort nur Zeichensalat).
// Ergebnis landet in Coils Plattenspeicher – jedes Bild wird also nur einmal geholt.
data class FernBild(val repo: String, val pfad: String, val kennung: String, val groesse: Int)

class FernBildAbruf(private val d: FernBild, private val o: Options) : Fetcher {
    override suspend fun fetch(): FetchResult = withContext(Dispatchers.IO) {
        // Kleine Vorschau: Kamera-JPEGs tragen meist ein eingebettetes Vorschaubild (EXIF) in den ersten KB – das reicht für das Raster
        if (d.groesse <= 320 && d.pfad.lowercase().let { it.endsWith(".jpg") || it.endsWith(".jpeg") }) runCatching {
            val st = Speicherorte.fuer(d.repo).strom(d.repo, d.pfad, 0, 65_535)
            val kopf = st.daten.use { it.readBytes() }
            val exif = android.media.ExifInterface(kopf.inputStream())
            val klein = exif.thumbnailBitmap
            if (klein != null && minOf(klein.width, klein.height) >= d.groesse / 2) {
                val dreh = exif.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)
                return@withContext DrawableResult(BitmapDrawable(o.context.resources, FotoOriginale.drehen(klein, dreh)), isSampled = true, dataSource = DataSource.NETWORK)
            }
        }
        val zwischen = File.createTempFile("vorschau", null, o.context.cacheDir)
        try {
            Api.herunterladen(d.repo, d.pfad, zwischen)
            val grenzen = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(zwischen.path, grenzen)
            if (grenzen.outWidth <= 0) throw IOException("Kein Bild: ${d.pfad}")
            var stufe = 1
            while (minOf(grenzen.outWidth, grenzen.outHeight) / (stufe * 2) >= d.groesse) stufe *= 2
            val roh = BitmapFactory.decodeFile(zwischen.path, BitmapFactory.Options().apply { inSampleSize = stufe }) ?: throw IOException("Nicht lesbar: ${d.pfad}")
            val kopf = zwischen.inputStream().use { ein -> ByteArray(65_536).let { b -> b.copyOf(ein.read(b).coerceAtLeast(0)) } }
            val bild = FotoOriginale.drehen(roh, FotoExif.lesen(Puffer(kopf, zwischen.length(), null))?.ausrichtung ?: 1)
            DrawableResult(BitmapDrawable(o.context.resources, bild), isSampled = stufe > 1, dataSource = DataSource.NETWORK)
        } finally { zwischen.delete() }
    }

    class Fabrik : Fetcher.Factory<FernBild> {
        override fun create(data: FernBild, options: Options, imageLoader: ImageLoader): Fetcher = FernBildAbruf(data, options)
    }
}
