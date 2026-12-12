package de.herdenzentrale.cloud

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.EnumSet
import java.util.concurrent.TimeUnit

// ── Netzlaufwerk (SMB 2/3): NAS (Synology, QNAP), FritzBox-Speicher, Windows-Freigabe ──
// Ein Konto = eine Freigabe (optional mit Unterordner). Adresse „Server[:Port]/Freigabe[/Unterordner]“, dazu Benutzer, Passwort,
// wahlweise Domäne. Bibliothek: smbj (Apache 2.0). Lesen für Player und Bilder über die Durchreiche (mit Bereichen).
class SmbSpeicher(private val k: FremdKonto, private val passwort: () -> String?) : Speicher {
    override val anbieter = Anbieter.SMB
    override val kann = Faehigkeiten(vorschau = false, papierkorb = false, freigabe = false, suche = false, ordnerKennung = false,
        bibliothekNeu = false, verlauf = false, bereich = true)
    private val repo = "${k.id}${Speicherorte.TRENNER}root"

    // „nas.local:445/Daten/Familie“ → Server, Port, Freigabe, Unterordner
    private val teile = k.adresse.removePrefix("smb://").trim('/').split('/')
    private val hostPort = teile.first()
    private val host = hostPort.substringBefore(':')
    private val port = hostPort.substringAfter(':', "").toIntOrNull() ?: 445
    private val freigabe = teile.getOrElse(1) { "" }
    private val basis = teile.drop(2).joinToString("\\")

    private val client by lazy { SMBClient(SmbConfig.builder().withTimeout(20, TimeUnit.SECONDS).withSoTimeout(30, TimeUnit.SECONDS).build()) }
    @Volatile private var verbindung: Connection? = null
    @Volatile private var sitzung: Session? = null
    @Volatile private var share: DiskShare? = null

    @Synchronized private fun freigabe(): DiskShare {
        share?.takeIf { it.isConnected && verbindung?.isConnected == true }?.let { return it }
        runCatching { share?.close() }; runCatching { sitzung?.close() }; runCatching { verbindung?.close() }
        val v = client.connect(host, port)
        val s = v.authenticate(AuthenticationContext(k.benutzer, (passwort() ?: "").toCharArray(), k.extra["domaene"]?.ifBlank { null }))
        val d = s.connectShare(freigabe) as? DiskShare ?: throw NichtMoeglich("„$freigabe“ ist keine Datei-Freigabe")
        verbindung = v; sitzung = s; share = d
        return d
    }
    // eine Wiederholung nach abgerissener Verbindung (NAS schläft ein, WLAN gewechselt)
    private fun <T> mit(was: (DiskShare) -> T): T = try { was(freigabe()) } catch (e: Exception) {
        if (e is NichtMoeglich || e is FileNotFoundException) throw e
        synchronized(this) { runCatching { share?.close() }; share = null }
        was(freigabe())
    }

    // „/Fotos/2026“ → „Basis\Fotos\2026“ (SMB nimmt Backslashes, ohne führenden)
    private fun p(pfad: String): String = (listOf(basis) + pfad.trim('/').split('/')).filter { it.isNotEmpty() }.joinToString("\\")
    private fun istOrdner(attr: Long) = attr and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L

    override suspend fun bibliotheken(): List<Bibliothek> = withContext(Dispatchers.IO) {
        mit { } ; listOf(Bibliothek(repo, k.name, false, 0, 0, false, false))
    }

    override suspend fun ordner(repo: String, pfad: String): List<Eintrag> = withContext(Dispatchers.IO) {
        mit { d ->
            if (p(pfad).isNotEmpty() && !d.folderExists(p(pfad))) throw FileNotFoundException("${pfad.trimEnd('/').substringAfterLast('/')} nicht gefunden")
            d.list(p(pfad)).filter { it.fileName != "." && it.fileName != ".." }.map { e ->
                val ordner = istOrdner(e.fileAttributes)
                val zeit = e.lastWriteTime.toEpochMillis()
                Eintrag(e.fileName, ordner, if (ordner) 0 else e.endOfFile, zeit / 1000, if (ordner) "" else "$zeit-${e.endOfFile}")
            }
        }
    }

    override suspend fun loeschen(repo: String, pfad: String) = withContext(Dispatchers.IO) {
        mit { d -> if (d.folderExists(p(pfad))) d.rmdir(p(pfad), true) else d.rm(p(pfad)) }
    }

    override suspend fun ordnerAnlegen(repo: String, pfad: String) = withContext(Dispatchers.IO) {
        mit { d ->
            var weg = ""
            for (t in pfad.trim('/').split('/').filter { it.isNotEmpty() }) {
                weg += "/$t"
                if (!d.folderExists(p(weg))) d.mkdir(p(weg))
            }
        }
    }
    override suspend fun ordnerNeu(repo: String, pfad: String) = withContext(Dispatchers.IO) {
        mit { d -> if (d.folderExists(p(pfad)) || d.fileExists(p(pfad))) throw NichtMoeglich("Gibt es schon") else d.mkdir(p(pfad)) }
    }

    override suspend fun bytesLaden(repo: String, pfad: String): ByteArray = withContext(Dispatchers.IO) { lesen(pfad, 0).use { it.readBytes() } }

    private fun oeffnen(d: DiskShare, pfad: String, schreiben: Boolean) = d.openFile(p(pfad),
        EnumSet.of(if (schreiben) AccessMask.GENERIC_WRITE else AccessMask.GENERIC_READ), null,
        if (schreiben) EnumSet.noneOf(SMB2ShareAccess::class.java) else SMB2ShareAccess.ALL,
        if (schreiben) SMB2CreateDisposition.FILE_OVERWRITE_IF else SMB2CreateDisposition.FILE_OPEN,
        EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE))

    // Lesestrom ab einer Stelle (für Bereichsanfragen: Spulen im Video, EXIF lesen)
    private fun lesen(pfad: String, ab: Long): InputStream {
        val f = mit { d -> oeffnen(d, pfad, false) }
        return object : InputStream() {
            var pos = ab
            override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) <= 0) -1 else b[0].toInt() and 0xff }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                val n = f.read(b, pos, off, minOf(len, 1 shl 20))
                if (n <= 0) return -1
                pos += n; return n
            }
            override fun close() { runCatching { f.close() } }
        }
    }

    private fun groesse(pfad: String): Long = mit { d -> d.getFileInformation(p(pfad)).standardInformation.endOfFile }

    override suspend fun umbenennen(repo: String, pfad: String, neuerName: String) = withContext(Dispatchers.IO) {
        bewegen(pfad, pfad.trimEnd('/').substringBeforeLast('/') + "/" + neuerName)
    }
    override suspend fun verschieben(repo: String, pfad: String, zielRepo: String, zielOrdner: String) = withContext(Dispatchers.IO) {
        bewegen(pfad, zielOrdner.trimEnd('/') + "/" + pfad.trimEnd('/').substringAfterLast('/'))
    }
    private fun bewegen(von: String, nach: String) {
        mit { d ->
            val ordner = d.folderExists(p(von))
            val e = if (ordner) d.openDirectory(p(von), EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN, null)
            else d.openFile(p(von), EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null)
            e.use { it.rename(p(nach), false) }
        }
    }

    override suspend fun speicherplatz(): Platz? = withContext(Dispatchers.IO) {
        runCatching { mit { d -> d.shareInformation.let { Platz(it.totalSpace - it.freeSpace, it.totalSpace) } } }.getOrNull()
    }
    override suspend fun kontoName(): String = "$host/$freigabe"

    override suspend fun downloadLink(repo: String, pfad: String): String = Durchreiche.adresse(repo, pfad)

    override fun strom(repo: String, pfad: String, von: Long, bis: Long?): Strom {
        val gesamt = groesse(pfad)
        val ende = if (bis != null) minOf(bis, gesamt - 1) else gesamt - 1
        val ein = lesen(pfad, von)
        val laenge = (ende - von + 1).coerceAtLeast(0)
        // nicht über das gewünschte Ende hinaus lesen
        val begrenzt = object : java.io.FilterInputStream(ein) {
            var rest = laenge
            override fun read(): Int = if (rest <= 0) -1 else super.read().also { if (it >= 0) rest-- }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (rest <= 0) return -1
                val n = super.read(b, off, minOf(len.toLong(), rest).toInt()); if (n > 0) rest -= n; return n
            }
        }
        return Strom(begrenzt, von, laenge, gesamt, null)
    }

    override suspend fun herunterladen(repo: String, pfad: String, ziel: File, fortschritt: (Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        val g = groesse(pfad)
        ziel.parentFile?.mkdirs()
        val teil = File(ziel.path + ".teil")
        lesen(pfad, 0).use { ein -> teil.outputStream().use { aus ->
            val puf = ByteArray(256 * 1024); var s = 0L
            while (true) { val n = ein.read(puf); if (n < 0) break; aus.write(puf, 0, n); s += n; fortschritt(s, g) }
        } }
        if (!teil.renameTo(ziel)) { teil.copyTo(ziel, true); teil.delete() }
        Unit
    }

    override suspend fun hochladen(repo: String, ordner: String, name: String, groesse: Long, daten: () -> InputStream,
                                   ersetzen: Boolean, ueberschreiben: Boolean, fortschritt: (Long, Long) -> Unit): String = withContext(Dispatchers.IO) {
        ordnerAnlegen(repo, ordner)
        val o = ordner.trimEnd('/')
        // Gleichnamiges nicht still überschreiben: „Name (1).ext“
        var ziel = name
        if (!ersetzen && !ueberschreiben) mit { d ->
            var n = 1
            while (d.fileExists(p("$o/$ziel"))) { ziel = name.substringBeforeLast('.', name) + " ($n)" + (if ('.' in name) "." + name.substringAfterLast('.') else ""); n++ }
        }
        val f = mit { d -> oeffnen(d, "$o/$ziel", true) }
        f.use { datei ->
            datei.outputStream.use { aus -> daten().use { ein ->
                val puf = ByteArray(256 * 1024); var s = 0L
                while (true) { val n = ein.read(puf); if (n < 0) break; aus.write(puf, 0, n); s += n; fortschritt(s, groesse) }
            } }
        }
        ziel
    }
}
