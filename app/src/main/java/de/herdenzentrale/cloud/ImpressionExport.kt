package de.herdenzentrale.cloud

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbMatrix
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.coroutines.resume

// ── Impression als MP4 (nur auf Wunsch): Media3 Transformer setzt Titelbild, Fotos (mit Kamerafahrt und Abblenden) und kurze
// Videoausschnitte zu einem Film zusammen; die Musik läuft in einer zweiten Spur (wiederholt, am Ende ausgeblendet).
// Hochformat oder Querformat – je nachdem, wie die meisten Fotos aufgenommen sind. Läuft als Vorgang im Hintergrund.
@androidx.annotation.OptIn(UnstableApi::class)
object ImpressionExport {
    private const val BILDRATE = 30
    private const val BLENDE_US = 350_000L

    // ziel == null: danach teilen; sonst in diesen Cloud-Ordner hochladen
    fun starten(c: Context, imp: Impression, ziel: Ablage?) {
        val app = c.applicationContext
        Vorgaenge.starten(app, "Rechne „${imp.titel}“ als Video") { v ->
            val datei = rechnen(app, imp) { anteil, text -> v.anteil.value = anteil; v.stand.value = text }
            val name = Geteilt.sauber(imp.titel).ifBlank { "Impression" } + ".mp4"
            if (ziel == null) {
                Meldungen.zeigen("„${imp.titel}“ ist fertig", "Teilen") { teilen(app, datei, name) }
                "„${imp.titel}“ als Video fertig – in der App auf „Teilen“ tippen"
            } else {
                v.stand.value = "Lade hoch …"
                Api.hochladen(ziel.repo, ziel.pfad, name, datei.length(), { datei.inputStream() }) { s, g -> v.anteil.value = if (g > 0) s.toFloat() / g else null }
                datei.delete()
                "„$name“ in „${ziel.name}“ gespeichert"
            }
        }
    }

    private fun teilen(c: Context, datei: File, name: String) {
        val ziel = File(datei.parentFile, name).also { if (it != datei) datei.renameTo(it) }
        val uri = androidx.core.content.FileProvider.getUriForFile(c, c.packageName + ".dateien", ziel)
        val senden = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri(name, uri) }
        c.startActivity(Intent.createChooser(senden, "Impression teilen").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    suspend fun rechnenFuerTest(c: Context, imp: Impression): File = rechnen(c, imp) { _, _ -> }

    private suspend fun rechnen(c: Context, imp: Impression, stand: (Float?, String) -> Unit): File {
        Fotos.laden(c); Fotos.warten()
        val medien = imp.fotos.mapNotNull { Fotos.eintrag(it) }
        if (medien.isEmpty()) throw NichtMoeglich("Die Fotos dieser Impression sind nicht mehr da")
        val ordner = File(c.cacheDir, "kamera/impression-${imp.id}").apply { deleteRecursively(); mkdirs() }
        // Format: wie die Mehrheit der Fotos
        val quer = medien.count { e -> val f = e.foto; val d = f.ausrichtung in 5..8; (if (d) f.hoehe else f.breite) > (if (d) f.breite else f.hoehe) } * 2 > medien.size
        val (b, h) = if (quer) 1920 to 1080 else 1080 to 1920

        // 1) Originale holen (Fotos verkleinert und richtig gedreht, Videos ganz)
        val dateien = ArrayList<Pair<FotoEintrag, File>>()
        for ((i, e) in medien.withIndex()) {
            stand(i.toFloat() / medien.size * 0.4f, "Hole ${i + 1} von ${medien.size}")
            runCatching {
                if (e.foto.video) {
                    val z = File(ordner, "v$i.${e.foto.endung.ifEmpty { "mp4" }}")
                    Api.herunterladen(e.foto.repo, e.foto.pfad, z); dateien += e to z
                } else {
                    val bild = FotoOriginale.dekodieren(FotoOriginale.holen(c, e.foto), 2160) ?: return@runCatching
                    val z = File(ordner, "f$i.jpg")
                    withContext(Dispatchers.IO) { z.outputStream().use { bild.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
                    bild.recycle(); dateien += e to z
                }
            }
        }
        if (dateien.isEmpty()) throw NichtMoeglich("Keine Fotos geladen – ist die Cloud erreichbar?")

        // 2) Titelbild
        val titel = File(ordner, "titel.jpg")
        withContext(Dispatchers.IO) { titelBild(dateien.firstOrNull { !it.first.foto.video }?.second, imp, b, h, titel) }

        // 3) Videospur: Titel, dann Fotos/Videos
        val takt = imp.takt
        val teile = ArrayList<EditedMediaItem>()
        teile += bildTeil(titel, 3200, b, h, 0, ersteBlende = true)
        var gesamtUs = 3_200_000L
        dateien.forEachIndexed { i, (e, f) ->
            if (e.foto.video) {
                val ms = e.foto.dauer.coerceIn(2500, 6000)
                val item = MediaItem.Builder().setUri(Uri.fromFile(f))
                    .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setEndPositionMs(ms).build()).build()
                teile += EditedMediaItem.Builder(item).setRemoveAudio(true)
                    .setEffects(Effects(emptyList(), listOf(Presentation.createForWidthAndHeight(b, h, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP), Blende(ms * 1000)))).build()
                gesamtUs += ms * 1000
            } else {
                teile += bildTeil(f, takt, b, h, i + 1, ersteBlende = false)
                gesamtUs += takt * 1000
            }
        }
        val video = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO)).addItems(teile).build()
        val folgen = arrayListOf(video)

        // 4) Musikspur (wiederholt sich bis zum Ende; ausgeblendet über die ganze Komposition)
        impressionMusikUri(imp.musik)?.let { m ->
            val quelle = if (m.startsWith("asset:")) m else {
                val t = imp.musik.removePrefix("eigen:").split('|')
                val z = File(ordner, "musik." + t[1].substringAfterLast('.', "mp3"))
                Api.herunterladen(t[0], t[1], z); Uri.fromFile(z).toString()
            }
            folgen += EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO)).addItem(EditedMediaItem.Builder(MediaItem.fromUri(quelle)).build())
                .setIsLooping(true).build()
        }
        val komposition = Composition.Builder(folgen)
            .setEffects(Effects(if (folgen.size > 1) listOf<AudioProcessor>(Ausblenden(gesamtUs)) else emptyList(), emptyList())).build()

        // 5) Rechnen (Transformer will einen Looper – darum auf dem Hauptfaden starten)
        val aus = File(ordner, "impression.mp4")
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<Unit> { k ->
                val t = Transformer.Builder(c)
                    .setEncoderFactory(DefaultEncoderFactory.Builder(c).setEnableFallback(true).build())
                    .setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) { if (k.isActive) k.resume(Unit) }
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            if (k.isActive) k.resumeWith(Result.failure(exportException))
                        }
                    }).build()
                t.start(komposition, aus.path)
                k.invokeOnCancellation { runCatching { t.cancel() } }
                appScope.launch {
                    val p = ProgressHolder()
                    while (k.isActive) {
                        if (t.getProgress(p) == Transformer.PROGRESS_STATE_AVAILABLE) stand(0.4f + p.progress / 100f * 0.6f, "Rechne … ${p.progress} %")
                        delay(700)
                    }
                }
            }
        }
        dateien.forEach { it.second.delete() }; titel.delete()
        return aus
    }

    // Standbild als Teil des Films: zuschneiden auf das Format, langsame Kamerafahrt, Ab- und Aufblenden
    private fun bildTeil(f: File, ms: Long, b: Int, h: Int, i: Int, ersteBlende: Boolean): EditedMediaItem {
        val item = MediaItem.Builder().setUri(Uri.fromFile(f)).setImageDurationMs(ms).build()
        return EditedMediaItem.Builder(item).setFrameRate(BILDRATE)
            .setEffects(Effects(emptyList(), listOf(Presentation.createForWidthAndHeight(b, h, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP),
                KenBurns(ms * 1000, i), Blende(ms * 1000)))).build()
    }

    // Kamerafahrt: langsam heran- oder herauszoomen, leicht seitlich. Zeit ab dem ersten Bild des Teils gerechnet.
    private class KenBurns(private val dauerUs: Long, private val i: Int) : MatrixTransformation {
        private var start = -1L
        override fun getMatrix(presentationTimeUs: Long): Matrix {
            if (start < 0 || presentationTimeUs < start) start = presentationTimeUs
            val p = ((presentationTimeUs - start).toFloat() / dauerUs).coerceIn(0f, 1f)
            val s = if (i % 2 == 0) 1.03f + 0.08f * p else 1.11f - 0.08f * p
            val dx = 0.03f * (if (i % 4 < 2) p - 0.5f else 0.5f - p)
            return Matrix().apply { postScale(s, s); postTranslate(dx, 0f) }
        }
    }

    // Ab- und Aufblenden über Schwarz (Helligkeit als Farbmatrix über die Zeit)
    private class Blende(private val dauerUs: Long) : RgbMatrix {
        private var start = -1L
        override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray {
            if (start < 0 || presentationTimeUs < start) start = presentationTimeUs
            val t = presentationTimeUs - start
            val k = minOf(t.toFloat() / BLENDE_US, (dauerUs - t).toFloat() / BLENDE_US, 1f).coerceIn(0f, 1f)
            return floatArrayOf(k, 0f, 0f, 0f, 0f, k, 0f, 0f, 0f, 0f, k, 0f, 0f, 0f, 0f, 1f)
        }
    }

    // Musik: 1,5 s einblenden, die letzten 3 s ausblenden (16-Bit-PCM)
    private class Ausblenden(private val gesamtUs: Long) : BaseAudioProcessor() {
        private var frames = 0L
        override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
            if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
            return inputAudioFormat
        }
        override fun queueInput(inputBuffer: ByteBuffer) {
            val f = inputAudioFormat
            val aus = replaceOutputBuffer(inputBuffer.remaining())
            while (inputBuffer.remaining() >= 2 * f.channelCount) {
                val us = frames * 1_000_000L / f.sampleRate
                val g = (us / 1_500_000f).coerceIn(0f, 1f) * ((gesamtUs - us) / 3_000_000f).coerceIn(0f, 1f)
                repeat(f.channelCount) { aus.putShort((inputBuffer.short * g).toInt().coerceIn(-32768, 32767).toShort()) }
                frames++
            }
            inputBuffer.position(inputBuffer.limit())
            aus.flip()
        }
        @Deprecated("Media3")
        override fun onFlush() { frames = 0 }
        override fun onReset() { frames = 0 }
    }

    // Titelbild: erstes Foto abgedunkelt, darauf Titel und Zeitraum
    private fun titelBild(foto: File?, imp: Impression, b: Int, h: Int, ziel: File) {
        val bmp = Bitmap.createBitmap(b, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        cv.drawColor(android.graphics.Color.rgb(18, 16, 28))
        foto?.let { android.graphics.BitmapFactory.decodeFile(it.path) }?.let { q ->
            val s = maxOf(b.toFloat() / q.width, h.toFloat() / q.height)
            val w = (b / s).toInt(); val hh = (h / s).toInt()
            val x = (q.width - w) / 2; val y = (q.height - hh) / 2
            cv.drawBitmap(q, Rect(x, y, x + w, y + hh), Rect(0, 0, b, h), Paint(Paint.FILTER_BITMAP_FLAG))
            q.recycle()
        }
        cv.drawRect(0f, 0f, b.toFloat(), h.toFloat(), Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, h.toFloat(), intArrayOf(0x22000000, 0x66000000, 0xDD000000.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        })
        val rand = b * 0.08f
        val gross = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE; textSize = minOf(b, h) * 0.085f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
        val klein = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FFFFFF.toInt(); textSize = minOf(b, h) * 0.04f }
        val zeilen = umbrechen(imp.titel, gross, b - 2 * rand).take(3)
        var y = h - rand - klein.textSize * 1.6f - (zeilen.size - 1) * gross.textSize * 1.1f
        zeilen.forEach { cv.drawText(it, rand, y, gross); y += gross.textSize * 1.1f }
        cv.drawText(imp.unter, rand, y + klein.textSize * 0.6f, klein)
        ziel.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        bmp.recycle()
    }

    private fun umbrechen(text: String, p: Paint, breite: Float): List<String> {
        val aus = ArrayList<String>(); var zeile = ""
        for (w in text.split(' ')) {
            val probe = if (zeile.isEmpty()) w else "$zeile $w"
            if (p.measureText(probe) <= breite || zeile.isEmpty()) zeile = probe else { aus += zeile; zeile = w }
        }
        if (zeile.isNotEmpty()) aus += zeile
        return aus
    }
}
