package de.herdenzentrale.cloud

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.avi.AviExtractor
import androidx.media3.extractor.ts.Ac3Reader
import androidx.media3.extractor.ts.ElementaryStreamReader
import androidx.media3.extractor.ts.MpegAudioReader
import androidx.media3.extractor.ts.TsPayloadReader
import java.io.ByteArrayOutputStream

// ── Ton aus AVI-Dateien sauber in Rahmen zerlegen ──
// Media3s AVI-Leser gibt AC3- und MP3-Ton so weiter, wie er in der Datei in Stücken liegt – bei vielen Filmen (AC3 mit
// „samplesize 1“, MP3 mit krummer Blockgröße) nicht an Tonrahmen ausgerichtet. Daran scheitert der Decoder („Format kann
// nicht abgespielt werden“), oder der Film endet sofort bzw. bleibt stumm; bei MP3 mit wechselnder Bitrate laufen Bild und
// Ton auseinander. Hier läuft der Ton erst durch die Rahmen-Leser von Media3 (die für Fernsehströme): ganze Rahmen,
// Zeiten aus der Rahmenzahl ab dem ersten Stück.

@UnstableApi
private class TonZerleger(private val echt: TrackOutput) : TrackOutput {
    private var leser: ElementaryStreamReader? = null
    private val puffer = ByteArrayOutputStream()
    private var gestartet = false
    private val tmp = ByteArray(64 * 1024)

    override fun format(format: Format) {
        val neu = when (format.sampleMimeType) {
            MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3 -> Ac3Reader(format.language, 0, MimeTypes.VIDEO_AVI)
            MimeTypes.AUDIO_MPEG, MimeTypes.AUDIO_MPEG_L2, MimeTypes.AUDIO_MPEG_L1 -> MpegAudioReader(format.language, 0, MimeTypes.VIDEO_AVI)
            else -> null
        }
        // Format aus der AVI-Datei sofort weitergeben: Name/Sprache der Spur bleiben erhalten (Tonspur-Menü), und die
        // Wiedergabe wird bereit, auch wenn eine Spur leer ist. Der Leser schickt später das genaue Format – mit denselben Namen.
        echt.format(format)
        if (neu == null) return
        if (leser == null) {
            leser = neu
            val behaelter = format
            val mitNamen = object : TrackOutput by echt {
                override fun format(f: Format) = echt.format(f.buildUpon().setId(behaelter.id).setLabel(behaelter.label).setLabels(behaelter.labels)
                    .setLanguage(behaelter.language ?: f.language).setSelectionFlags(behaelter.selectionFlags).setRoleFlags(behaelter.roleFlags).build())
            }
            neu.createTracks(object : ExtractorOutput {
                override fun track(id: Int, type: Int) = mitNamen
                override fun endTracks() {}
                override fun seekMap(seekMap: SeekMap) {}
            }, TsPayloadReader.TrackIdGenerator(0, 1))
        }
    }

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
        if (leser == null) return echt.sampleData(input, length, allowEndOfInput, sampleDataPart)
        val n = input.read(tmp, 0, minOf(length, tmp.size))
        if (n == C.RESULT_END_OF_INPUT) { if (allowEndOfInput) return C.RESULT_END_OF_INPUT; throw java.io.EOFException() }
        puffer.write(tmp, 0, n)
        return n
    }

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        if (leser == null) { echt.sampleData(data, length, sampleDataPart); return }
        puffer.write(data.data, data.position, length)
        data.skipBytes(length)
    }

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        val l = leser ?: return echt.sampleMetadata(timeUs, flags, size, offset, cryptoData)
        // Zeit nur am Anfang (und nach dem Springen) setzen – danach zählt der Leser selbst Rahmen für Rahmen weiter
        if (!gestartet) { l.packetStarted(timeUs, TsPayloadReader.FLAG_DATA_ALIGNMENT_INDICATOR); gestartet = true }
        val bytes = puffer.toByteArray(); puffer.reset()
        runCatching { l.consume(ParsableByteArray(bytes)) }
    }

    fun zuruecksetzen() { leser?.seek(); gestartet = false; puffer.reset() }
}

@UnstableApi
class SortaurusAviExtractor : Extractor {
    private val avi = AviExtractor()
    private val ton = ArrayList<TonZerleger>()

    override fun sniff(input: ExtractorInput) = avi.sniff(input)
    override fun init(output: ExtractorOutput) {
        avi.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput {
                val t = output.track(id, type)
                return if (type == C.TRACK_TYPE_AUDIO) TonZerleger(t).also { ton += it } else t
            }
            override fun endTracks() = output.endTracks()
            override fun seekMap(seekMap: SeekMap) = output.seekMap(seekMap)
        })
    }
    override fun read(input: ExtractorInput, seekPosition: PositionHolder) = avi.read(input, seekPosition)
    override fun seek(position: Long, timeUs: Long) { avi.seek(position, timeUs); ton.forEach { it.zuruecksetzen() } }
    override fun release() = avi.release()
}

// Alle üblichen Formate wie bisher, AVI aber mit sauberem Ton
@UnstableApi
class SortaurusExtraktoren : ExtractorsFactory {
    private val standard = DefaultExtractorsFactory()
    override fun createExtractors(): Array<Extractor> = arrayOf<Extractor>(SortaurusAviExtractor()) + standard.createExtractors()
    override fun createExtractors(uri: android.net.Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        arrayOf<Extractor>(SortaurusAviExtractor()) + standard.createExtractors(uri, responseHeaders)
}
