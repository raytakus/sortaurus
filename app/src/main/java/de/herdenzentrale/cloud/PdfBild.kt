package de.herdenzentrale.cloud

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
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

// ── Vorschau der ersten PDF-Seite für Dateien auf dem Handy (Offline-Ordner) ──
// Auf dem Server erzeugt Seafile die PDF-Vorschau selbst; offline zeichnet Androids PdfRenderer die erste Seite.
data class PdfErsteSeite(val datei: File) {
    val schluessel get() = "pdf:${datei.path}:${datei.length()}:${datei.lastModified()}"
}

class PdfAbruf(private val d: PdfErsteSeite, private val o: Options) : Fetcher {
    override suspend fun fetch(): FetchResult = withContext(Dispatchers.IO) {
        val bild = try {
            ParcelFileDescriptor.open(d.datei, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { r ->
                    if (r.pageCount == 0) throw IOException("leeres PDF")
                    r.openPage(0).use { s ->
                        val breite = 512
                        val hoehe = (breite.toFloat() * s.height / s.width).toInt().coerceIn(1, 2048)
                        Bitmap.createBitmap(breite, hoehe, Bitmap.Config.ARGB_8888).also {
                            it.eraseColor(Color.WHITE)   // PDF-Seiten sind durchsichtig – Papier ist weiß
                            s.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            throw IOException("keine PDF-Vorschau", e)   // Coil zeigt dann das Symbol
        }
        DrawableResult(BitmapDrawable(o.context.resources, bild), isSampled = true, dataSource = DataSource.DISK)
    }

    class Fabrik : Fetcher.Factory<PdfErsteSeite> {
        override fun create(data: PdfErsteSeite, options: Options, imageLoader: ImageLoader): Fetcher = PdfAbruf(data, options)
    }
}
