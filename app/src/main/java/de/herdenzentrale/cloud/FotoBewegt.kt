package de.herdenzentrale.cloud

import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import java.io.File
import java.io.RandomAccessFile

// ── Bewegte Fotos (Google „Motion Photo“, Samsung „Bewegtes Foto“): hinter dem JPEG steckt ein kurzes MP4 ──
// Wo es beginnt, steht im XMP (Container:Directory → Item:Length bzw. älter GCamera:MicroVideoOffset).
// Fehlt das, wird von hinten nach dem MP4-Anfang („ftyp“) gesucht.
object FotoBewegt {
    private val MARKEN = setOf("mp42", "isom", "iso6", "mp41", "avc1", "qt  ", "MSNV", "3gp4", "3gp5", "heic").map { it.toByteArray(Charsets.ISO_8859_1) }

    // Lage des Videos in der Datei: (Anfang, Länge) oder null
    fun lage(d: File): Pair<Long, Long>? = runCatching {
        val groesse = d.length()
        RandomAccessFile(d, "r").use { f ->
            // XMP steckt vorne (APP1) – die ersten 128 KB reichen
            val kopf = ByteArray(minOf(groesse, 131_072L).toInt()); f.readFully(kopf)
            val xmp = String(kopf, Charsets.ISO_8859_1)
            Regex("MicroVideoOffset=\"(\\d+)\"").find(xmp)?.groupValues?.get(1)?.toLongOrNull()?.let { off ->
                if (off in 1 until groesse) return groesse - off to off
            }
            // Container:Directory: das Element mit Semantic="MotionPhoto" und seine Länge
            Regex("Item:Semantic=\"MotionPhoto\"[^>]*?Item:Length=\"(\\d+)\"|Item:Length=\"(\\d+)\"[^>]*?Item:Semantic=\"MotionPhoto\"").find(xmp)?.let { m ->
                val len = (m.groupValues[1].ifEmpty { m.groupValues[2] }).toLongOrNull()
                if (len != null && len in 1 until groesse) return groesse - len to len
            }
            // von hinten suchen: „....ftyp<Marke>“ mit sinnvoller Kastengröße
            val fenster = minOf(groesse, 40L * 1024 * 1024)
            val start = groesse - fenster
            val puffer = ByteArray(1 shl 20)
            var pos = start
            var gefunden = -1L
            while (pos < groesse) {
                f.seek(pos)
                val n = f.read(puffer, 0, minOf(puffer.size.toLong(), groesse - pos).toInt())
                if (n <= 12) break
                for (i in 4 until n - 8) {
                    if (puffer[i] == 'f'.code.toByte() && puffer[i + 1] == 't'.code.toByte() && puffer[i + 2] == 'y'.code.toByte() && puffer[i + 3] == 'p'.code.toByte()) {
                        val box = ((puffer[i - 4].toInt() and 0xFF) shl 24) or ((puffer[i - 3].toInt() and 0xFF) shl 16) or ((puffer[i - 2].toInt() and 0xFF) shl 8) or (puffer[i - 1].toInt() and 0xFF)
                        val marke = puffer.copyOfRange(i + 4, i + 8)
                        if (box in 12..64 && MARKEN.any { it.contentEquals(marke) } && pos + i - 4 > 1024) { gefunden = pos + i - 4; break }
                    }
                }
                if (gefunden >= 0) break
                pos += n - 12
            }
            if (gefunden > 0) gefunden to (groesse - gefunden) else null
        }
    }.getOrNull()

    // Video als eigene Datei daneben (zwischengespeichert)
    fun video(d: File): File? {
        val ziel = File(d.parentFile, d.nameWithoutExtension + ".bewegt.mp4")
        if (ziel.isFile && ziel.length() > 0) return ziel
        val (von, len) = lage(d) ?: return null
        RandomAccessFile(d, "r").use { f ->
            f.seek(von)
            ziel.outputStream().use { aus ->
                val puffer = ByteArray(256 * 1024); var rest = len
                while (rest > 0) { val n = f.read(puffer, 0, minOf(rest, puffer.size.toLong()).toInt()); if (n <= 0) break; aus.write(puffer, 0, n); rest -= n }
            }
        }
        return ziel
    }
}

// Kurzes Video stumm über dem Foto abspielen; danach bleibt wieder das Foto
@OptIn(UnstableApi::class)
@Composable
fun BewegtVideo(datei: File, modifier: Modifier, fertig: () -> Unit) {
    val c = LocalContext.current
    val spieler = remember(datei) {
        ExoPlayer.Builder(c).build().apply {
            volume = 0f
            setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(datei)))
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(s: Int) { if (s == Player.STATE_ENDED) fertig() }
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) { android.util.Log.w("CloudFotos", "Bewegtes Foto", error); fertig() }
            })
            prepare(); play()
        }
    }
    DisposableEffect(spieler) { onDispose { spieler.release() } }
    AndroidView({ ctx ->
        PlayerView(ctx).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            player = spieler
        }
    }, modifier)
}
