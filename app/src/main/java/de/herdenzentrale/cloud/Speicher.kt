package de.herdenzentrale.cloud

import java.io.File
import java.io.InputStream

// ── Speicher: was Sortaurus von einem Cloud-Anbieter braucht ──
// Jeder Anbieter (Seafile, Google Drive, OneDrive, Dropbox, WebDAV/Nextcloud/ownCloud, S3) setzt diese Schnittstelle um.
// Dateien heißen überall (Bibliothek, Pfad). „Bibliothek“ ist bei Seafile eine Bibliothek, bei den anderen die Ablage eines
// Kontos (Google: „Meine Ablage“, OneDrive/Dropbox/WebDAV: das Hauptverzeichnis, S3: ein Bucket).
//
// Kennungen: Seafile-Bibliotheken behalten ihre bisherige Kennung (eine UUID) – so bleiben alle gespeicherten Schlüssel
// („Bibliothek:Pfad“ in Fotos, Musik, Videos, Sammlungen, Offline) ohne Umzug gültig. Bibliotheken anderer Konten heißen
// „<Konto>~<Ablage>“, z. B. „g3f9a1~root“. Kein „:“ und kein „/“ darin – beides trennt in Schlüsseln und Pfaden.

enum class Anbieter(val titel: String, val kurz: String) {
    SEAFILE("Seafile", "sf"), GOOGLE("Google Drive", "g"), ONEDRIVE("OneDrive", "o"), DROPBOX("Dropbox", "d"),
    WEBDAV("WebDAV", "w"), NEXTCLOUD("Nextcloud", "n"), OWNCLOUD("ownCloud", "oc"), S3("S3-Speicher", "s3"), HANDY("Dieses Handy", "h"), SMB("Netzlaufwerk (SMB)", "smb");

    companion object { fun von(name: String?) = entries.firstOrNull { it.name == name } }
}

// Was ein Anbieter kann – fehlt etwas, springt die App ein (eigene Vorschaubilder, Papierkorb-Ordner …) oder blendet es aus
data class Faehigkeiten(
    val vorschau: Boolean = false,        // Vorschaubilder vom Server
    val papierkorb: Boolean = false,      // Gelöschtes zurückholen
    val freigabe: Boolean = false,        // Freigabelinks
    val suche: Boolean = false,           // Namenssuche auf dem Server
    val ordnerKennung: Boolean = false,   // Kennung je Ordner, die sich ändert, sobald sich darunter etwas ändert (schnelles Neueinlesen)
    val bibliothekNeu: Boolean = false,   // neue Bibliothek anlegen
    val verlauf: Boolean = false,         // alte Fassungen beim Überschreiben
    val bereich: Boolean = true,          // Teile einer Datei lesen (Range) – für EXIF, Musik-Tags, Streaming
)

class NichtMoeglich(was: String) : Exception(was)

// Belegter und gesamter Platz eines Kontos (gesamt null = unbekannt/unbegrenzt)
data class Platz(val belegt: Long, val gesamt: Long?)

interface Speicher {
    val anbieter: Anbieter
    val kann: Faehigkeiten

    suspend fun bibliotheken(): List<Bibliothek>
    suspend fun ordner(repo: String, pfad: String): List<Eintrag>
    // Ohne echte Ordnerkennung: immer die volle Liste (Kennung null) – sonst würden Änderungen in Unterordnern übersehen
    suspend fun ordnerMitKennung(repo: String, pfad: String, alteKennung: String?): OrdnerStand =
        OrdnerStand(null, bibliotheken().firstOrNull { it.id == repo }?.nurLesen != true, ordner(repo, pfad))
    suspend fun loeschen(repo: String, pfad: String)
    suspend fun ordnerAnlegen(repo: String, pfad: String)      // samt Elternordnern; gibt es ihn schon, ist das kein Fehler
    suspend fun ordnerNeu(repo: String, pfad: String)          // aus der Oberfläche: Fehler werden gemeldet
    suspend fun bytesLaden(repo: String, pfad: String): ByteArray
    suspend fun umbenennen(repo: String, pfad: String, neuerName: String)
    suspend fun verschieben(repo: String, pfad: String, zielRepo: String, zielOrdner: String)
    // Kopieren im selben Speicher (Datei oder Ordner). Kann es der Anbieter nicht, kopiert die Tür über das Handy.
    suspend fun kopieren(repo: String, pfad: String, zielRepo: String, zielOrdner: String): Unit = throw NichtMoeglich("Kopieren direkt beim Anbieter geht nicht")
    // Belegter/freier Platz für die Speicher-Übersicht; null = weiß der Anbieter nicht
    suspend fun speicherplatz(): Platz? = null
    // Name des Kontos beim Anbieter (E-Mail), für die kleine Zeile unter dem Cloud-Namen; null = unbekannt
    suspend fun kontoName(): String? = null
    // Adresse, die ohne weitere Kopfzeilen mit GET und Range lesbar ist (Player, Bilder, Bereichsanfragen)
    suspend fun downloadLink(repo: String, pfad: String): String
    suspend fun herunterladen(repo: String, pfad: String, ziel: File, fortschritt: (Long, Long) -> Unit)
    suspend fun hochladen(repo: String, ordner: String, name: String, groesse: Long, daten: () -> InputStream,
                          ersetzen: Boolean, ueberschreiben: Boolean, fortschritt: (Long, Long) -> Unit): String

    suspend fun suchen(b: Bibliothek, wort: String): List<Treffer> = throw NichtMoeglich("Suche gibt es bei ${anbieter.titel} nicht")
    suspend fun papierkorb(repo: String): List<Geloescht> = emptyList()
    suspend fun wiederherstellen(repo: String, commit: String, pfade: List<String>): Unit = throw NichtMoeglich("Kein Papierkorb bei ${anbieter.titel}")
    suspend fun freigabeLink(repo: String, pfad: String): String = throw NichtMoeglich("Freigabelinks gibt es bei ${anbieter.titel} nicht")
    suspend fun bibliothekNeu(name: String): String = throw NichtMoeglich("Neue Bibliotheken gibt es bei ${anbieter.titel} nicht")
    // Vorschaubild vom Server als Coil-Anfrage (Adresse + Kopfzeilen); null = selbst erzeugen
    fun vorschauAnfrage(repo: String, pfad: String, groesse: Int): Pair<String, Map<String, String>>? = null
    // Vorschaubild selbst holen (blockierend, für die Durchreiche) – für Anbieter, deren Vorschau eine frische Anmeldung braucht
    fun vorschauLaden(repo: String, pfad: String, groesse: Int): ByteArray? = null
    // Teil einer Datei lesen (blockierend, für die Durchreiche): ab `von`, bis `bis` einschließlich (null = bis zum Ende)
    fun strom(repo: String, pfad: String, von: Long, bis: Long?): Strom = throw NichtMoeglich("Direktes Lesen gibt es bei ${anbieter.titel} nicht")
}

// ── Welcher Speicher gehört zu einer Bibliothek? ──
object Speicherorte {
    const val TRENNER = '~'
    private val weitere = HashMap<String, Speicher>()          // Konto-Kennung → Speicher (Etappe 2: Google, OneDrive …)

    fun kontoVon(repo: String): String? = repo.substringBefore(TRENNER, "").ifEmpty { null }

    fun fuer(repo: String): Speicher {
        val k = kontoVon(repo) ?: return Seafile
        return synchronized(weitere) { weitere[k] } ?: throw NichtMoeglich("Das Konto zu dieser Ablage ist nicht mehr verbunden")
    }

    fun alle(): List<Speicher> = listOf<Speicher>(Seafile) + synchronized(weitere) { weitere.values.toList() }
    fun anmelden(konto: String, s: Speicher) { synchronized(weitere) { weitere[konto] = s } }
    fun abmelden(konto: String) { synchronized(weitere) { weitere.remove(konto) } }
}
