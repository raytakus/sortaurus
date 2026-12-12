package de.herdenzentrale.cloud

import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

// ── Durchreiche: kleiner Webserver nur auf dem Handy (127.0.0.1) ──
// Player (ExoPlayer, MediaMetadataRetriever), Coil und die EXIF-/Tag-Leser wollen eine einfache Adresse, die man mit GET und
// Range lesen kann. Seafile, OneDrive und Dropbox liefern so eine (vorab angemeldet). WebDAV, Nextcloud, S3 und Google Drive
// brauchen bei jeder Anfrage eine Anmeldung – und Tresore müssen beim Lesen entschlüsseln. Für diese reicht die Durchreiche
// jede Anfrage an den Speicher weiter (Speicher.strom).
// Sicherheit: nur 127.0.0.1; jede Adresse enthält ein Zufallsgeheimnis (andere Apps auf dem Handy könnten den Port sonst abfragen).

class Strom(val daten: InputStream, val von: Long, val laenge: Long, val gesamt: Long, val typ: String? = null)

object Durchreiche {
    private var server: ServerSocket? = null
    private val geheim = ByteArray(18).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val ziele = ConcurrentHashMap<String, Pair<String, String>>()      // Kennung → (Bibliothek, Pfad)
    private val arbeiter = Executors.newCachedThreadPool { r -> Thread(r, "Durchreiche").apply { isDaemon = true } }
    @Volatile var port = 0; private set

    @Synchronized private fun starten() {
        if (server?.isClosed == false) return
        val s = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        server = s; port = s.localPort
        Thread({
            while (!s.isClosed) {
                val k = runCatching { s.accept() }.getOrNull() ?: continue
                arbeiter.execute { runCatching { bedienen(k) }; runCatching { k.close() } }
            }
        }, "Durchreiche-Tür").apply { isDaemon = true }.start()
    }

    // Adresse für ein Vorschaubild, das der Speicher selbst holt (mit Anmeldung im Hintergrund statt im Bildaufbau)
    fun vorschau(repo: String, pfad: String, groesse: Int): String {
        starten()
        val kennung = kurzHash("$repo:$pfad")
        ziele[kennung] = repo to pfad
        return "http://127.0.0.1:$port/$geheim/v/$kennung/$groesse"
    }

    // Adresse für eine Datei – bleibt für dieselbe Datei gleich (wichtig für Zwischenspeicher der Player)
    fun adresse(repo: String, pfad: String): String {
        starten()
        val kennung = kurzHash("$repo:$pfad")
        ziele[kennung] = repo to pfad
        val name = java.net.URLEncoder.encode(pfad.substringAfterLast('/'), "UTF-8").replace("+", "%20")
        return "http://127.0.0.1:$port/$geheim/$kennung/$name"
    }

    private fun bedienen(k: Socket) {
        k.soTimeout = 60_000
        val ein = BufferedInputStream(k.getInputStream())
        val zeile = kopfzeile(ein) ?: return
        val kopf = HashMap<String, String>()
        while (true) { val z = kopfzeile(ein) ?: break; if (z.isEmpty()) break; z.indexOf(':').takeIf { it > 0 }?.let { kopf[z.substring(0, it).trim().lowercase()] = z.substring(it + 1).trim() } }
        val (methode, pfad) = zeile.split(' ').let { (it.getOrNull(0) ?: "") to (it.getOrNull(1) ?: "") }
        val aus = k.getOutputStream()
        val teile = pfad.trimStart('/').split('/')
        if (teile.size < 2 || teile[0] != geheim) return antwort(aus, 403, "Verboten")
        if (teile[1] == "v" && teile.size >= 4) {
            val (r, d) = ziele[teile[2]] ?: return antwort(aus, 404, "Unbekannt")
            val b = runCatching { Speicherorte.fuer(r).vorschauLaden(r, d, teile[3].toIntOrNull() ?: 256) }.getOrNull() ?: return antwort(aus, 404, "Keine Vorschau")
            aus.write("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: ${b.size}\r\nCache-Control: max-age=86400\r\nConnection: close\r\n\r\n".toByteArray())
            aus.write(b); aus.flush(); return
        }
        val (repo, datei) = ziele[teile[1]] ?: return antwort(aus, 404, "Unbekannt")
        if (methode != "GET" && methode != "HEAD") return antwort(aus, 405, "Nur GET")
        // Range: „bytes=100-“ oder „bytes=100-199“ (mehrere Bereiche brauchen Player nicht)
        val bereich = kopf["range"]?.let { Regex("bytes=(\\d*)-(\\d*)").find(it) }
        val von = bereich?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val bis = bereich?.groupValues?.get(2)?.toLongOrNull()
        val s = try { Speicherorte.fuer(repo).strom(repo, datei, von, bis) }
                catch (e: java.io.FileNotFoundException) { return antwort(aus, 404, "Nicht gefunden") }
                catch (e: Exception) { android.util.Log.w("CloudDurchreiche", "$datei: ${e.message}"); return antwort(aus, 502, e.message ?: "Fehler") }
        s.daten.use { daten ->
            val typ = s.typ ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(Art.endung(datei)) ?: "application/octet-stream"
            val bekannt = s.laenge >= 0                  // Länge unbekannt (z. B. Export eines Google-Dokuments): bis zum Ende streamen
            val teil = bereich != null && bekannt
            val h = StringBuilder()
            h.append(if (teil) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            h.append("Content-Type: $typ\r\nConnection: close\r\n")
            if (bekannt) h.append("Accept-Ranges: bytes\r\nContent-Length: ${s.laenge}\r\n")
            if (teil) h.append("Content-Range: bytes ${s.von}-${s.von + s.laenge - 1}/${s.gesamt}\r\n")
            h.append("\r\n")
            aus.write(h.toString().toByteArray())
            if (methode == "GET") try {
                val puffer = ByteArray(64 * 1024)
                var rest = if (bekannt) s.laenge else Long.MAX_VALUE
                while (rest > 0) { val n = daten.read(puffer, 0, minOf(puffer.size.toLong(), rest).toInt()); if (n < 0) break; aus.write(puffer, 0, n); rest -= n }
            } catch (_: SocketException) { /* Player hat abgebrochen (Spulen) – normal */ }
            aus.flush()
        }
    }

    private fun antwort(aus: OutputStream, code: Int, text: String) {
        val b = text.toByteArray()
        aus.write("HTTP/1.1 $code $text\r\nContent-Type: text/plain\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); aus.write(b); aus.flush()
    }

    private fun kopfzeile(ein: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = ein.read(); if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar()); if (sb.length > 8192) return null
        }
    }
}
