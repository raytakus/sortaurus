package de.herdenzentrale.cloud

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

// ── Über Sortaurus: Version, Lizenz (GPLv3), Quellcode, Kontakt, Datenschutz – und alle fremden Bestandteile mit ihren Lizenzen ──
object Projekt {
    const val QUELLCODE = "https://github.com/raytakus/sortaurus"
    const val DATENSCHUTZ = "https://raytakus.github.io/sortaurus/datenschutz"
    const val KONTAKT = "sortaurus@web.de"
}

// Bestandteil: Name, wofür, Lizenz, Adresse; text = Lizenztext in assets/lizenzen (falls mitgeliefert)
private class Bestandteil(val name: String, val wofuer: String, val lizenz: String, val adresse: String, val text: String? = null)

private val bestandteile = listOf(
    Bestandteil("AndroidX, Jetpack Compose, Media3", "Oberfläche, Player, Hintergrundarbeit", "Apache 2.0", "https://developer.android.com/jetpack/androidx"),
    Bestandteil("FFmpeg (libavcodec)", "Ton (AC3, DTS …) und alte MPEG-4-Filme", "LGPL 2.1", "https://ffmpeg.org", "lizenzen/ffmpeg-LGPL-2.1.txt"),
    Bestandteil("Coil", "Bilder laden", "Apache 2.0", "https://coil-kt.github.io/coil/"),
    Bestandteil("OkHttp", "Netzwerk", "Apache 2.0", "https://square.github.io/okhttp/"),
    Bestandteil("smbj, Bouncy Castle", "Netzlaufwerke (SMB)", "Apache 2.0 · MIT", "https://github.com/hierynomus/smbj"),
    Bestandteil("PdfBox-Android", "Dokumente zu einem PDF zusammenfügen, PDF-Passwort", "Apache 2.0", "https://github.com/TomRoush/PdfBox-Android"),
    Bestandteil("zip4j", "ZIP-Archive mit Passwort", "Apache 2.0", "https://github.com/srikanth-lingala/zip4j"),
    Bestandteil("MapLibre Native", "Karte", "BSD-2-Clause", "https://maplibre.org"),
    Bestandteil("OpenFreeMap / OpenStreetMap", "Kartendaten und -bilder", "© OpenStreetMap-Mitwirkende, ODbL", "https://openfreemap.org"),
    Bestandteil("GeoNames", "Ortsnamen ohne Netz", "CC BY 4.0", "https://www.geonames.org"),
    Bestandteil("LiteRT (TensorFlow Lite)", "Gesichtserkennung auf dem Handy", "Apache 2.0", "https://ai.google.dev/edge/litert"),
    Bestandteil("YuNet", "Gesichter finden", "MIT", "https://github.com/opencv/opencv_zoo", "gesichter/LICENSE-yunet"),
    Bestandteil("SFace", "Gesichter vergleichen", "Apache 2.0", "https://github.com/opencv/opencv_zoo", "gesichter/LICENSE-sface"),
    Bestandteil("ML Kit Document Scanner", "Dokumente scannen (Google-Play-Dienste)", "Google-Nutzungsbedingungen", "https://developers.google.com/ml-kit"),
    Bestandteil("PDF.js", "PDFs anzeigen und ausfüllen", "Apache 2.0", "https://mozilla.github.io/pdf.js/", "pdfjs/LICENSE"),
    Bestandteil("CodeMirror 6, js-beautify", "HTML-Editor", "MIT", "https://codemirror.net"),
    Bestandteil("Plus Jakarta Sans", "Schrift", "SIL Open Font License 1.1", "https://github.com/tokotype/PlusJakartaSans", "lizenzen/plus-jakarta-sans-OFL.txt"),
    Bestandteil("Material Symbols", "Symbole", "Apache 2.0", "https://fonts.google.com/icons"),
    Bestandteil("Musik für Impressions", "Satie, Chopin, Bach, Schubert, Mozart (Musopen, Wikimedia Commons)", "CC0 / gemeinfrei", "https://musopen.org", "impressions/QUELLEN.txt"),
    Bestandteil("The Movie Database (TMDB)", "Film- und Serieninfos", "Diese App nutzt die TMDB-API, ist aber nicht von TMDB unterstützt oder zertifiziert.", "https://www.themoviedb.org"),
    Bestandteil("MusicBrainz, Cover Art Archive", "Musikinfos und Cover", "CC0 / je Cover eigene Rechte", "https://musicbrainz.org"),
    Bestandteil("Wikidata, Wikimedia Commons", "Künstlerbilder", "CC0 / je Bild eigene Lizenz", "https://commons.wikimedia.org"),
    Bestandteil("LRCLIB", "Liedtexte", "frei nutzbare API", "https://lrclib.net"),
    Bestandteil("Open Library", "Buchinfos", "CC0 / je Cover eigene Rechte", "https://openlibrary.org"),
    Bestandteil("Photon (komoot)", "Genauere Ortsnamen (wahlweise)", "Apache 2.0, Daten © OpenStreetMap", "https://photon.komoot.io"),
)

@Composable
fun UeberSeite(zurueck: () -> Unit) {
    val c = LocalContext.current
    var lizenz by remember { mutableStateOf<Pair<String, String>?>(null) }
    fun oeffnen(adresse: String) { runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(adresse))) } }
    lizenz?.let { (titel, datei) ->
        val text = remember(datei) { runCatching { c.assets.open(datei).bufferedReader().use { it.readText() } }.getOrDefault("Nicht gefunden") }
        Column(Modifier.fillMaxSize()) {
            Kopfzeile(titel, "Lizenztext", { lizenz = null })
            LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 40.dp)) {
                item { Text(text, style = Schrift.mini, color = Farbe.text) }
            }
        }
        androidx.activity.compose.BackHandler { lizenz = null }
        return
    }
    Column(Modifier.fillMaxSize()) {
        Kopfzeile("Über Sortaurus", "Version ${BuildConfig.VERSION_NAME}", zurueck)
        LazyColumn(contentPadding = PaddingValues(bottom = 48.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Karte {
                    Text("Sortaurus", style = Schrift.abschnitt, color = Farbe.text)
                    Text("Alle deine Clouds an einem Ort. Kostenlos, ohne Werbung, ohne Tracking – und ohne Sortaurus-Server: " +
                        "Was die App sich merkt, liegt auf deinem Handy oder in deiner eigenen Cloud.", style = Schrift.text, color = Farbe.leise)
                    Text("Freie Software unter der GNU General Public License v3. Unentgeltlich und ohne Gewähr – wichtige Daten bitte zusätzlich sichern.",
                        style = Schrift.klein, color = Farbe.leise)
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Zeile("Quellcode", Projekt.QUELLCODE.removePrefix("https://"), gruppenForm(0, 4), onClick = { oeffnen(Projekt.QUELLCODE) }) { NeuKachel(Symbole.Code) }
                    Zeile("Datenschutzerklärung", "Was die App mit wem austauscht", gruppenForm(1, 4), onClick = { oeffnen(Projekt.DATENSCHUTZ) }) { NeuKachel(Symbole.Schloss) }
                    Zeile("Kontakt", Projekt.KONTAKT, gruppenForm(2, 4), onClick = { oeffnen("mailto:${Projekt.KONTAKT}?subject=Sortaurus%20${BuildConfig.VERSION_NAME}") }) { NeuKachel(Symbole.Info) }
                    Zeile("GNU GPL v3", "Lizenz von Sortaurus", gruppenForm(3, 4), onClick = { oeffnen("https://www.gnu.org/licenses/gpl-3.0.html") }) { NeuKachel(Symbole.Vertrag) }
                }
            }
            item { AbschnittTitel("Verwendete Bestandteile") }
            itemsIndexed(bestandteile) { i, b ->
                Zeile(b.name, "${b.wofuer} · ${b.lizenz}", gruppenForm(i, bestandteile.size),
                    onClick = { if (b.text != null) lizenz = b.name to b.text else oeffnen(b.adresse) }, onLang = { oeffnen(b.adresse) }) { TypKachel(Art.SONSTIGE) }
            }
        }
    }
}
