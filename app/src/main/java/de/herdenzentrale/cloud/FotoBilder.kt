package de.herdenzentrale.cloud

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.ConnectivityManager
import android.os.Build
import androidx.core.content.FileProvider
import coil.ImageLoader
import coil.disk.DiskCache
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLEncoder

// ── Bilder für den Fotobereich ──
// Raster: Seafile-Vorschau 256 px (Seafile erzeugt sie einmal und hebt sie auf), auf dem Handy in einem eigenen Zwischenspeicher.
// Vollbild: im WLAN gleich das Original, im Mobilnetz die 1024er-Vorschau. Videos: Standbild über die vorhandene Videovorschau.
object FotoBilder {
    const val RASTER = 256
    const val GROSS = 1024
    @Volatile private var loader: ImageLoader? = null

    fun lader(c: Context): ImageLoader = loader ?: synchronized(this) {
        loader ?: ImageLoader.Builder(c.applicationContext)
            .respectCacheHeaders(false)
            .crossfade(180)
            .diskCache { DiskCache.Builder().directory(File(c.cacheDir, "fotos")).maxSizeBytes(Fotos.cacheMb().coerceAtLeast(100) * 1024 * 1024).build() }
            .components { add(VideoAbruf.Fabrik()); add(FernBildAbruf.Fabrik()); add(HandyBildAbruf.Fabrik()) }
            .build().also { loader = it }
    }

    fun schluessel(f: Foto, groesse: Int) = "${f.repo}:${f.pfad}:${f.id}:$groesse"

    // Bild, das schon auf dem Handy liegt (eben bearbeitet oder hochgeladen – und in Tests)
    fun lokal(f: Foto): File? = File(Fotos.bilderOrdner, kurzHash(f.schluessel + ":" + f.id) + ".jpg").takeIf { it.isFile }

    fun anfrage(c: Context, f: Foto, groesse: Int): ImageRequest {
        val k = schluessel(f, groesse)
        val b = ImageRequest.Builder(c).memoryCacheKey(k)
        lokal(f)?.let { return b.data(it).size(groesse * 2).build() }
        // Handy: Androids eigene Vorschaubilder (sofort da), kein Umweg über Kopie und Durchreiche
        if (istHandyAblage(f.repo)) return b.data(HandyBild(f.repo, f.pfad, groesse, f.video)).build()
        if (f.video) return b.data(VideoStandbild("${f.repo}:${f.pfad}:${f.id}", null, f.repo, f.pfad)).build()
        val (adresse, kopf) = Api.vorschauAnfrage(f.repo, f.pfad, groesse) ?: (FernBild(f.repo, f.pfad, f.id, groesse) to emptyMap())
        return b.data(adresse).apply { kopf.forEach { (n, w) -> addHeader(n, w) } }
            .diskCacheKey(k)
            .build()
    }

    fun mobilnetz(c: Context): Boolean = (c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered
}

// ── Originale fürs Vollbild und zum Teilen (eigener Zwischenspeicher, älteste fliegen raus) ──
object FotoOriginale {
    private const val GRENZE = 600L * 1024 * 1024

    private fun ordner(c: Context) = File(c.cacheDir, "fotos-original").apply { mkdirs() }

    fun datei(c: Context, f: Foto): File = File(ordner(c), kurzHash(f.schluessel + ":" + f.id) + "." + f.endung.ifEmpty { "bin" })

    suspend fun holen(c: Context, f: Foto): File {
        FotoBilder.lokal(f)?.let { return it }
        val ziel = datei(c, f)
        if (ziel.isFile && ziel.length() > 0) { ziel.setLastModified(System.currentTimeMillis()); return ziel }
        Api.herunterladen(f.repo, f.pfad, ziel)
        withContext(Dispatchers.IO) { aufraeumen(c) }
        return ziel
    }

    private fun aufraeumen(c: Context) {
        val dateien = ordner(c).listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
        var summe = dateien.sumOf { it.length() }
        for (d in dateien) { if (summe <= GRENZE) break; summe -= d.length(); d.delete() }
    }

    // Für die Anzeige dekodieren: höchstens `max` Pixel an der langen Seite, richtig gedreht
    // Zu wenig Speicher (sehr große Panoramen, alte Handys): statt abzustürzen kleiner versuchen
    suspend fun dekodieren(datei: File, max: Int): Bitmap? {
        var m = max
        repeat(3) {
            try { return dekodierenEinmal(datei, m) } catch (e: OutOfMemoryError) { System.gc(); m /= 2 }
        }
        return null
    }
    private suspend fun dekodierenEinmal(datei: File, max: Int): Bitmap? = withContext(Dispatchers.IO) {
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(datei)) { d, info, _ ->
                    val w = info.size.width; val h = info.size.height
                    val faktor = maxOf(w, h).toFloat() / max
                    if (faktor > 1f) d.setTargetSize((w / faktor).toInt().coerceAtLeast(1), (h / faktor).toInt().coerceAtLeast(1))
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } else {
                val opt = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(datei.path, opt)
                var stufe = 1
                while (maxOf(opt.outWidth, opt.outHeight) / (stufe * 2) >= max) stufe *= 2
                val b = BitmapFactory.decodeFile(datei.path, BitmapFactory.Options().apply { inSampleSize = stufe }) ?: return@withContext null
                val kopf = datei.inputStream().use { s ->
                    val puffer = ByteArray(64 * 1024); var n = 0
                    while (n < puffer.size) { val r = s.read(puffer, n, puffer.size - n); if (r < 0) break; n += r }
                    puffer.copyOf(n)
                }
                val ausr = FotoExif.lesen(Puffer(kopf, datei.length(), null))?.ausrichtung ?: 1
                drehen(b, ausr)
            }
        } catch (e: OutOfMemoryError) { throw e }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { android.util.Log.w("CloudFotos", "Dekodieren ${datei.name}", e); null }
    }

    fun drehen(b: Bitmap, ausrichtung: Int): Bitmap {
        if (ausrichtung <= 1) return b
        val m = Matrix()
        when (ausrichtung) {
            2 -> m.setScale(-1f, 1f); 3 -> m.setRotate(180f); 4 -> m.setScale(1f, -1f)
            5 -> { m.setRotate(90f); m.postScale(-1f, 1f) }; 6 -> m.setRotate(90f)
            7 -> { m.setRotate(-90f); m.postScale(-1f, 1f) }; 8 -> m.setRotate(-90f)
        }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }
}

// ── Aktionen für mehrere Fotos ──
object FotoAktionen {
    // Als Dateien teilen (Originale werden geholt)
    suspend fun teilen(c: Context, fotos: List<Foto>, fortschritt: (String) -> Unit) {
        val uris = ArrayList<android.net.Uri>()
        val ziel = File(c.cacheDir, "teilen").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        for ((i, f) in fotos.withIndex()) {
            fortschritt(if (fotos.size == 1) "Wird geholt …" else "Wird geholt … ${i + 1} von ${fotos.size}")
            val original = FotoOriginale.holen(c, f)
            val kopie = File(ziel, f.name)
            original.copyTo(kopie, overwrite = true)
            uris += FileProvider.getUriForFile(c, c.packageName + ".dateien", kopie)
        }
        val mime = when {
            fotos.all { it.video } -> "video/*"
            fotos.none { it.video } -> "image/*"
            else -> "*/*"
        }
        val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
                else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        i.type = mime
        i.clipData = android.content.ClipData.newRawUri("", uris[0]).apply { uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) } }
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        c.startActivity(Intent.createChooser(i, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // In den Papierkorb der Bibliothek (in Seafile wiederherstellbar)
    suspend fun loeschen(fotos: List<Foto>): Int {
        var ok = 0
        val weg = ArrayList<String>()
        // Handy-Fotos gebündelt (eine Rückfrage von Android für alle), der Rest einzeln
        val (handy, rest) = fotos.partition { runCatching { Speicherorte.fuer(it.repo) is HandySpeicher }.getOrDefault(false) }
        if (handy.isNotEmpty()) try { Api.loeschenMehrere(handy.map { it.repo to it.pfad }); ok += handy.size; weg += handy.map { it.schluessel } }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { android.util.Log.w("CloudFotos", "Löschen auf dem Handy", e); withContext(Dispatchers.Main) { Meldungen.zeigen(e.message ?: "Nicht gelöscht") } }
        for (f in rest) {
            try { Api.loeschen(f.repo, f.pfad); ok++; weg += f.schluessel }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { android.util.Log.w("CloudFotos", "Löschen ${f.pfad}", e) }
        }
        withContext(Dispatchers.Main) { FotoEinlesen.entfernt(weg) }
        return ok
    }

    // Offline verfügbar (über den vorhandenen Offline-Bereich)
    suspend fun offline(fotos: List<Foto>) {
        val namen = runCatching { Api.bibliotheken().associate { it.id to it.name } }.getOrDefault(emptyMap())
        for (f in fotos) Offline.hinzufuegen(Favorit(f.repo, namen[f.repo] ?: "", f.pfad, false))
    }
}
