package de.herdenzentrale.cloud

import android.os.Handler
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.Decoder
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.VideoDecoderOutputBuffer
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.DecoderVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import java.nio.ByteBuffer

// ── Alte MPEG-4-Filme (XviD, DivX 4/5 – „MPEG-4 Advanced Simple Profile“ – und DivX 3) in Software dekodieren ──
// Der Videochip der Handys kann davon nur die einfache Grundform; mit B-Frames bricht er ab oder ruckelt (Ton versetzt).
// Darum übernimmt hier FFmpegs libavcodec (eigener Bau, LGPL 2.1, C-Teil: werkzeuge/ffmpeg-video/ffmpeg_video_jni.cc).
// Bei diesen Auflösungen (DVD und kleiner) reicht jeder Handy-Prozessor dafür aus.

class SortaurusDecoderFehler(text: String, ursache: Throwable? = null) : DecoderException(text, ursache)

@UnstableApi
class FfmpegVideoDekoder(format: Format, threads: Int) :
    SimpleDecoder<DecoderInputBuffer, VideoDecoderOutputBuffer, SortaurusDecoderFehler>(arrayOfNulls(8), arrayOfNulls(8)) {

    companion object {
        // MIME-Typ (wie ihn Media3s AVI-/MKV-Leser setzt) → Name des FFmpeg-Decoders
        fun codecName(mime: String?): String? = when (mime) {
            MimeTypes.VIDEO_MP4V -> "mpeg4"
            MimeTypes.VIDEO_MP42 -> "msmpeg4v2"
            MimeTypes.VIDEO_MP43 -> "msmpeg4v3"
            else -> null
        }
        fun kann(mime: String?): Boolean = runCatching { FfmpegLibrary.isAvailable() && codecName(mime)?.let { ffvKann(it) } == true }.getOrDefault(false)
        @JvmStatic private external fun ffvKann(name: String): Boolean
    }

    private val ctx: Long
    @Volatile var ausgabe: Int = C.VIDEO_OUTPUT_MODE_NONE
    // Zeiten der Eingangspakete: Jedes fertige Bild bekommt die kleinste noch offene. AVI liefert Zeiten in Dekodier-Reihenfolge
    // (B-Frames kommen später, aber früher dran) – die Zeiten des Decoders liefen dann rückwärts, das gab Ruckeln und versetzten Ton.
    private val offen = java.util.PriorityQueue<Long>()

    init {
        if (!FfmpegLibrary.isAvailable()) throw SortaurusDecoderFehler("FFmpeg nicht geladen")
        val extra = format.initializationData.firstOrNull()
        ctx = ffvInit(codecName(format.sampleMimeType) ?: throw SortaurusDecoderFehler("Format ${format.sampleMimeType}"),
            extra, format.width.coerceAtLeast(0), format.height.coerceAtLeast(0), threads)
        if (ctx == 0L) throw SortaurusDecoderFehler("Decoder ließ sich nicht starten")
        setInitialInputBufferSize(if (format.maxInputSize != Format.NO_VALUE) format.maxInputSize else 1024 * 1024)
    }

    override fun getName() = "sortaurus-ffmpeg-mpeg4"
    override fun createInputBuffer() = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT)
    override fun createOutputBuffer() = VideoDecoderOutputBuffer { releaseOutputBuffer(it) }
    override fun createUnexpectedDecodeException(error: Throwable) = SortaurusDecoderFehler("Unerwarteter Fehler beim Dekodieren", error)

    override fun decode(inputBuffer: DecoderInputBuffer, outputBuffer: VideoDecoderOutputBuffer, reset: Boolean): SortaurusDecoderFehler? {
        if (reset) { ffvZuruecksetzen(ctx); offen.clear() }
        val daten = inputBuffer.data ?: return null
        val r = ffvDekodieren(ctx, daten, daten.limit(), inputBuffer.timeUs)
        if (r < 0) return SortaurusDecoderFehler("FFmpeg-Fehler $r")
        offen.add(inputBuffer.timeUs)
        while (offen.size > 32) offen.poll()                          // nach kaputten Paketen nicht ins Unendliche wachsen
        outputBuffer.init(inputBuffer.timeUs, ausgabe, null)
        when (ffvBild(ctx, outputBuffer)) {
            0 -> outputBuffer.timeUs = offen.poll() ?: inputBuffer.timeUs
            1 -> outputBuffer.shouldBeSkipped = true                 // noch kein Bild (B-Frames werden umsortiert)
            else -> return SortaurusDecoderFehler("Bild ließ sich nicht übernehmen")
        }
        if (!isAtLeastOutputStartTimeUs(outputBuffer.timeUs)) outputBuffer.shouldBeSkipped = true
        outputBuffer.format = inputBuffer.format
        return null
    }

    fun zeichnen(puffer: VideoDecoderOutputBuffer, surface: Surface) {
        if (ffvZeichnen(ctx, surface, puffer) != 0) throw SortaurusDecoderFehler("Bild ließ sich nicht anzeigen")
    }

    override fun release() { super.release(); ffvSchliessen(ctx) }

    private external fun ffvInit(name: String, extra: ByteArray?, breite: Int, hoehe: Int, threads: Int): Long
    private external fun ffvDekodieren(ctx: Long, daten: ByteBuffer, laenge: Int, zeitUs: Long): Int
    private external fun ffvBild(ctx: Long, puffer: VideoDecoderOutputBuffer): Int
    private external fun ffvZeichnen(ctx: Long, surface: Surface, puffer: VideoDecoderOutputBuffer): Int
    private external fun ffvZuruecksetzen(ctx: Long)
    private external fun ffvSchliessen(ctx: Long)
}

@UnstableApi
class FfmpegVideoRenderer(erlaubtMs: Long, handler: Handler?, horcher: VideoRendererEventListener?) :
    DecoderVideoRenderer(erlaubtMs, handler, horcher, 50) {
    private var dekoder: FfmpegVideoDekoder? = null

    override fun getName() = "SortaurusFfmpegVideo"

    override fun supportsFormat(format: Format): Int =
        if (FfmpegVideoDekoder.kann(format.sampleMimeType)) RendererCapabilities.create(C.FORMAT_HANDLED, RendererCapabilities.ADAPTIVE_SEAMLESS, RendererCapabilities.TUNNELING_NOT_SUPPORTED)
        else RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE)

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): Decoder<DecoderInputBuffer, out VideoDecoderOutputBuffer, out DecoderException> =
        FfmpegVideoDekoder(format, Runtime.getRuntime().availableProcessors().coerceIn(1, 4)).also { dekoder = it }

    override fun renderOutputBufferToSurface(outputBuffer: VideoDecoderOutputBuffer, surface: Surface) {
        val d = dekoder ?: throw SortaurusDecoderFehler("Decoder nicht bereit")
        try { d.zeichnen(outputBuffer, surface) } finally { outputBuffer.release() }
    }

    override fun setDecoderOutputMode(outputMode: Int) { dekoder?.ausgabe = outputMode }
}

// Renderer-Fabrik für Videos: alte MPEG-4-Filme zuerst über FFmpeg (der Chip würde sie annehmen und dann scheitern), alles andere wie gehabt
@UnstableApi
class SortaurusRenderers(c: android.content.Context) : DefaultRenderersFactory(c) {
    override fun buildVideoRenderers(context: android.content.Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
                                     enableDecoderFallback: Boolean, eventHandler: Handler, eventListener: VideoRendererEventListener,
                                     allowedVideoJoiningTimeMs: Long, out: ArrayList<Renderer>) {
        if (FfmpegVideoDekoder.kann(MimeTypes.VIDEO_MP4V)) out.add(FfmpegVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener))
        super.buildVideoRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out)
    }
}
