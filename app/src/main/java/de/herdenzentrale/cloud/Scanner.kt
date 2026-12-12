package de.herdenzentrale.cloud

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ── Dokumente scannen mit dem Scanner von Google (ML Kit, läuft über die Google-Play-Dienste) ──
// Kanten finden, gerade ziehen, Schatten weg, mehrere Seiten → eine PDF. Die Erkennung läuft auf dem Handy;
// das Scanner-Modul lädt Google beim ersten Mal nach. Ohne Play-Dienste (z. B. Custom-ROM) gibt es den Knopf nicht.
object Scanner {
    fun verfuegbar(c: Context) = runCatching {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(c) == ConnectionResult.SUCCESS
    }.getOrDefault(false)

    fun dateiname(titel: String? = null): String =
        Geteilt.sauber(titel?.trim()?.ifEmpty { null } ?: ("Scan " + SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.GERMANY).format(Date()))) + ".pdf"

    private val optionen = GmsDocumentScannerOptions.Builder()
        .setGalleryImportAllowed(true)
        .setPageLimit(50)
        .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
        .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
        .build()

    internal fun starten(a: Activity, weiter: (IntentSenderRequest) -> Unit) {
        GmsDocumentScanning.getClient(optionen).getStartScanIntent(a)
            .addOnSuccessListener { weiter(IntentSenderRequest.Builder(it).build()) }
            .addOnFailureListener { Meldungen.zeigen("Scanner nicht verfügbar: ${it.message ?: "Google-Play-Dienste fehlen"}") }
    }

    // Gescannte PDF in einen Cloud-Ordner hochladen; Ergebnis: tatsächlicher Dateiname
    suspend fun hochladen(c: Context, uri: Uri, repo: String, ordner: String, name: String = dateiname()): String {
        var groesse = -1L
        runCatching { c.contentResolver.openFileDescriptor(uri, "r")?.use { groesse = it.statSize } }
        Api.hochladen(repo, ordner, name, groesse, { c.contentResolver.openInputStream(uri)!! }) { _, _ -> }
        return name
    }
}

fun Context.aktivitaet(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) { if (c is Activity) return c; c = c.baseContext }
    return null
}

// Gibt eine Funktion zurück, die den Scanner öffnet – oder null, wenn es ihn hier nicht gibt.
// fertig bekommt die PDF (Adresse auf dem Handy) und die Seitenzahl.
@Composable
fun scannerMerken(fertig: (Uri, Int) -> Unit): (() -> Unit)? {
    val c = LocalContext.current
    val a = remember(c) { c.aktivitaet() }
    val da = remember(c) { a != null && Scanner.verfuegbar(c) }
    val starter = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK)
            GmsDocumentScanningResult.fromActivityResultIntent(r.data)?.pdf?.let { fertig(it.uri, it.pageCount) }
    }
    if (!da || a == null) return null
    return { Scanner.starten(a) { starter.launch(it) } }
}

// Nach dem Scannen: Namen geben, bevor gespeichert wird (vorbelegt mit Datum und Uhrzeit, gleich markiert zum Überschreiben)
@androidx.compose.runtime.Composable
fun ScanBenennen(seiten: Int, wohin: String, abbrechen: () -> Unit, speichern: (String) -> Unit) {
    val vorschlag = androidx.compose.runtime.remember { Scanner.dateiname().removeSuffix(".pdf") }
    val name = androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(vorschlag, androidx.compose.ui.text.TextRange(0, vorschlag.length)))
    }
    Fenster(abbrechen, "Scan speichern", Symbole.Scannen, "${if (seiten == 1) "1 Seite" else "$seiten Seiten"} · als PDF in „$wohin“") {
        FeldMitAuswahl(name.value, { name.value = it }, "Name")
        FensterKnoepfe {
            Knopf("Verwerfen", art = KnopfArt.TEXT) { abbrechen() }
            Knopf("Speichern", art = KnopfArt.HAUPT, aktiv = name.value.text.isNotBlank()) { speichern(Scanner.dateiname(name.value.text)) }
        }
    }
}
