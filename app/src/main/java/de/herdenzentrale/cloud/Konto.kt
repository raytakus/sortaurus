package de.herdenzentrale.cloud

import kotlinx.coroutines.async
import android.content.Context
import android.content.SharedPreferences

// ── Anmeldung und Serverwahl ──
// Bis zu zwei Adressen: die Server-Adresse (Internet, z. B. https://cloud.example.org) und optional eine schnellere im Heimnetz.
// Beim Start wird kurz geprüft, ob das Heimnetz antwortet – sonst die Server-Adresse. Keine Vorgaben: die trägt jeder selbst ein.
object Konto {
    const val HEIM_STANDARD = ""
    const val FERN_STANDARD = ""

    private lateinit var p: SharedPreferences

    var heim = HEIM_STANDARD; private set
    var fern = FERN_STANDARD; private set
    var benutzer = ""; private set
    var token: String? = null; private set
    var basis = FERN_STANDARD; private set
    val imHeimnetz get() = basis == heim

    fun laden(c: Context) {
        p = c.getSharedPreferences("konto", Context.MODE_PRIVATE)
        heim = p.getString("heim", HEIM_STANDARD)!!
        fern = p.getString("fern", FERN_STANDARD)!!
        benutzer = p.getString("benutzer", "")!!
        token = p.getString("token", null)
        basis = p.getString("basis", fern)!!
        Konten.laden(c)                       // weitere Anbieter (Google, OneDrive …) gleich mit – auch in Hintergrund-Aufgaben
        Clouds.laden(c)                       // letzter bekannter Stand je Cloud
    }

    val angemeldet get() = token != null
    // Irgendein Speicher verbunden – Seafile oder ein weiterer (Nextcloud, Google …). Ohne Seafile geht die App auch.
    val verbunden get() = angemeldet || Konten.liste.isNotEmpty()

    // Wie ist die App verbunden? „Heimnetz“/„Tailscale“ (Seafile), „Internet“ (nur weitere Speicher), „offline“
    suspend fun verbindungPruefen(): String = when {
        angemeldet && serverWaehlen() -> if (imHeimnetz) "Heimnetz" else "Tailscale"
        Konten.liste.isNotEmpty() -> "Internet"
        else -> "offline"
    }

    // Heimnetz zuerst (kurzer Versuch), dann Tailscale. Ergebnis: ob überhaupt etwas antwortet.
    suspend fun serverWaehlen(): Boolean {
        // beide gleichzeitig fragen (früher nacheinander: unterwegs immer erst 1,5 s aufs Heimnetz warten); das Heimnetz gewinnt,
        // wenn es antwortet – sonst die erste Antwort
        basis = kotlinx.coroutines.coroutineScope {
            val h = async { heim.isNotBlank() && Api.erreichbar(heim, 1500) }
            val f = async { fern.isNotBlank() && Api.erreichbar(fern, 6000) }
            when {
                h.await() -> { f.cancel(); heim }
                f.await() -> fern
                else -> return@coroutineScope null
            }
        } ?: return false
        p.edit().putString("basis", basis).apply()
        return true
    }

    fun adressenSetzen(heimNeu: String, fernNeu: String) {
        heim = heimNeu.trim().trimEnd('/'); fern = fernNeu.trim().trimEnd('/')
        p.edit().putString("heim", heim).putString("fern", fern).apply()
    }

    fun angemeldet(name: String, neuesToken: String) {
        benutzer = name; token = neuesToken
        p.edit().putString("benutzer", name).putString("token", neuesToken).apply()
    }

    fun abmelden() {
        token = null
        p.edit().remove("token").apply()
        Clouds.vergessen(Clouds.HAUPT)
        if (Konten.standard.value == Clouds.HAUPT) Konten.standardSetzen(null)
    }
}

// ── Dateiarten: bestimmt, welcher Betrachter öffnet ──
enum class Art(val symbol: String) {
    ORDNER("📁"), BILD("🖼"), TEXT("📄"), PDF("📕"), AUDIO("🎵"), VIDEO("🎬"), HTML("🌐"), SONSTIGE("📦");

    companion object {
        private val BILDER = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif")
        private val TEXTE = setOf("txt", "md", "markdown", "log", "csv", "tsv", "json", "xml", "yml", "yaml", "ini", "conf",
            "cfg", "toml", "properties", "sh", "bat", "ps1", "py", "js", "ts", "kt", "kts", "java", "c", "h", "cpp", "cs",
            "go", "rs", "php", "rb", "css", "sql", "srt", "vtt", "env", "gitignore", "tex")
        private val AUDIOS = setOf("mp3", "m4a", "aac", "ogg", "oga", "opus", "flac", "wav", "wma")
        private val VIDEOS = setOf("mp4", "m4v", "mkv", "webm", "mov", "3gp", "avi", "ts")

        fun endung(name: String) = name.substringAfterLast('.', "").lowercase()

        fun von(name: String): Art = when (endung(name)) {
            in BILDER -> BILD
            "pdf" -> PDF
            in AUDIOS -> AUDIO
            in VIDEOS -> VIDEO
            "html", "htm", "xhtml" -> HTML
            in TEXTE -> TEXT
            else -> SONSTIGE
        }
    }
}

fun groesseText(b: Long): String = when {
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> "${b / 1024} KB"
    b < 1024L * 1024 * 1024 -> String.format("%.1f MB", b / 1048576.0)
    else -> String.format("%.1f GB", b / 1073741824.0)
}.replace('.', ',')

// Datum zum Lesen: „heute, 14:32“, „gestern, 09:10“, „22. Nov.“ (dieses Jahr), sonst „22.11.2025“
fun datumText(sekunden: Long): String {
    if (sekunden <= 0) return ""
    val d = java.util.Calendar.getInstance().apply { timeInMillis = sekunden * 1000 }
    val jetzt = java.util.Calendar.getInstance()
    val tage = run {
        val a = java.util.Calendar.getInstance().apply { timeInMillis = d.timeInMillis; set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0) }
        val b = java.util.Calendar.getInstance().apply { set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0) }
        Math.round((b.timeInMillis - a.timeInMillis) / 86_400_000.0).toInt()
    }
    val de = java.util.Locale.GERMANY
    val uhr = java.text.SimpleDateFormat("HH:mm", de).format(d.time)
    return when {
        tage == 0 -> "heute, $uhr"
        tage == 1 -> "gestern, $uhr"
        d.get(java.util.Calendar.YEAR) == jetzt.get(java.util.Calendar.YEAR) -> java.text.SimpleDateFormat("d. MMM", de).format(d.time)
        else -> java.text.SimpleDateFormat("dd.MM.yyyy", de).format(d.time)
    }
}

// Ort einer Datei zum Lesen: „Familie › Reisen › Ostsee“
fun ortText(bibName: String, ordnerPfad: String): String =
    (listOf(bibName) + ordnerPfad.trim('/').split('/').filter { it.isNotEmpty() }).joinToString(" › ")
