package de.herdenzentrale.cloud

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

// ── Einführungen: kurze Tour beim ersten Start, ein paar Tipps beim ersten Besuch eines Bereichs ──
// Nur in den Farben der App; alles lässt sich unter Konto → „Einführungen erneut ansehen“ wieder zeigen.

class Tipp(val symbol: ImageVector, val titel: String, val text: String)

object Einfuehrung {
    private val jetzt = mutableStateMapOf<String, Boolean>()
    // In den Emulator-Tests stören Tour und Tipps (sie liegen über allem) – dort nur, wenn ein Test sie ausdrücklich will
    private val imTest by lazy { runCatching { Class.forName("androidx.test.platform.app.InstrumentationRegistry") }.isSuccess }
    var imTestZeigen = false
    fun gesehen(k: String) = (imTest && !imTestZeigen) || (jetzt[k] ?: (Merker.text("einf:$k", "") == "1"))
    fun merken(k: String) { jetzt[k] = true; Merker.setzen("einf:$k", "1") }
    // Merkmal je Einführung: "" = nie entschieden, "1" = gesehen, "0" = ausdrücklich wieder gewünscht (Konto → erneut ansehen)
    fun stand(k: String) = Merker.text("einf:$k", "")
    val tourJetzt = androidx.compose.runtime.mutableStateOf(false)
    fun alleZuruecksetzen() { (listOf("tour") + tipps.keys).forEach { jetzt[it] = false; Merker.setzen("einf:$it", "0") }; tourJetzt.value = true }

    val tour = listOf(
        Tipp(Symbole.Wolke, "Willkommen bei Sortaurus", "Alle deine Clouds an einem Ort – Seafile, Google Drive, OneDrive, Dropbox, Nextcloud und mehr."),
        Tipp(Symbole.MehrBereiche, "Bereiche für alles", "Unten wechselst du zwischen Dateien, Fotos, Musik, Videos, Sammlungen, Favoriten und Offline. Was du nicht brauchst, blendest du unter Konto aus."),
        Tipp(Symbole.Antippen, "Lange drücken", "Lange auf eine Datei oder einen Ordner drücken öffnet das Menü: teilen, anpinnen, als Favorit merken, offline halten, bearbeiten."),
        Tipp(Symbole.Hell, "Ganz wie du magst", "Hell oder dunkel schaltest du oben mit einem Tipp um. Viel Spaß!"),
    )

    val tipps = mapOf(
        "DATEIEN" to listOf(
            Tipp(Symbole.Wolke, "Deine Clouds", "Jede Cloud ist ein Eintrag. Der Pfeil klappt sie auf, ohne sie zu öffnen."),
            Tipp(Symbole.Anheften, "Angepinnt", "Häufige Ordner pinnst du an – sie liegen dann unten in Daumennähe. Nach links schieben versteckt die Leiste."),
        ),
        "FOTOS" to listOf(
            Tipp(Symbole.Foto, "Fotoordner wählen", "Sortaurus liest die Fotos aus den Ordnern, die du unter Einstellungen angibst, und sortiert sie nach Datum."),
            Tipp(Symbole.Impression, "Impressions", "Aus deinen Fotos entstehen kleine Filme mit Musik – im Takt geschnitten."),
            Tipp(Symbole.Zoom, "Mit zwei Fingern", "In der Übersicht mit zwei Fingern auf- oder zuziehen ändert die Größe der Vorschaubilder."),
        ),
        "MUSIK" to listOf(
            Tipp(Symbole.Musik, "Musikordner", "Sortaurus sammelt Alben, Interpreten und Playlists aus deinem Musikordner."),
            Tipp(Symbole.Offline, "Auch ohne Netz", "Alben und Playlists lassen sich offline halten – dann spielen sie überall."),
        ),
        "VIDEOS" to listOf(
            Tipp(Symbole.Kino, "Kino", "Filme und Serien mit Bildern und Infos. Abgebrochen? Es geht an der gleichen Stelle weiter."),
            Tipp(Symbole.Erinnerungen, "Erinnerungen", "Deine eigenen Videos nach Datum. Kino oder Erinnerungen kannst du in den Einstellungen abschalten."),
        ),
        "SAMMLUNGEN" to listOf(
            Tipp(Symbole.Sammlung, "Alles sammeln", "Rezepte, Bücher, Verträge, Screenshots oder etwas Eigenes – mit Feldern, Kategorien und Bildern."),
            Tipp(Symbole.Kategorie, "Ordnen und finden", "Oben wechselst du die Ansicht, filterst nach Kategorien und suchst über alle Sammlungen."),
        ),
        "FAVORITEN" to listOf(
            Tipp(Symbole.Stern, "Favoriten", "Was du oft brauchst, merkst du im Menü einer Datei oder eines Ordners als Favorit."),
        ),
        "OFFLINE" to listOf(
            Tipp(Symbole.OfflineFertig, "Offline", "Hier liegt alles, was auf dem Handy gespeichert ist – auch ohne Verbindung."),
        ),
    )
}

// Tour: ein paar Seiten, große Symbole, „Überspringen“ jederzeit
@Composable
fun EinfuehrungTour(fertig: () -> Unit) {
    var i by remember { mutableIntStateOf(0) }
    val seiten = Einfuehrung.tour
    fun ende() { Einfuehrung.merken("tour"); fertig() }
    BackHandler { if (i > 0) i-- else ende() }
    Box(Modifier.fillMaxSize().background(Farbe.grund).antippen(federn = false) {}) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Knopf("Überspringen", art = KnopfArt.TEXT) { ende() }
            }
            Spacer(Modifier.weight(1f))
            AnimatedContent(i, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "tour") { n ->
                val t = seiten[n]
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(120.dp).clip(RoundedCornerShape(40.dp)).background(Farbe.akzentFlaeche), contentAlignment = Alignment.Center) {
                        Icon(t.symbol, null, tint = Farbe.aufAkzentFlaeche, modifier = Modifier.size(56.dp))
                    }
                    Text(t.titel, style = Schrift.anzeige, color = Farbe.text, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 32.dp, bottom = 12.dp))
                    Text(t.text, style = Schrift.text, color = Farbe.leise, textAlign = TextAlign.Center)
                }
            }
            Spacer(Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 20.dp)) {
                seiten.indices.forEach { k ->
                    Box(Modifier.height(8.dp).width(if (k == i) 24.dp else 8.dp).clip(CircleShape).background(if (k == i) Farbe.akzent else Farbe.rand))
                }
            }
            Knopf(if (i == seiten.lastIndex) "Los geht's" else "Weiter", Modifier.fillMaxWidth(), KnopfArt.HAUPT) { if (i == seiten.lastIndex) ende() else i++ }
        }
    }
}

// Tipps beim ersten Besuch eines Bereichs: kleine Karte unten, durchblättern, „Verstanden“
@Composable
fun BereichTipps(bereich: String, modifier: Modifier = Modifier) {
    val l = Einfuehrung.tipps[bereich] ?: return
    val offen = !Einfuehrung.gesehen(bereich) && Einfuehrung.gesehen("tour")
    var i by remember(bereich) { mutableIntStateOf(0) }
    AnimatedVisibility(offen, modifier = modifier, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
        val t = l[i.coerceIn(0, l.lastIndex)]
        Column(Modifier.padding(12.dp).fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(Farbe.flaeche).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(44.dp).clip(RoundedCornerShape(15.dp)).background(Farbe.akzentFlaeche), contentAlignment = Alignment.Center) {
                    Icon(t.symbol, null, tint = Farbe.aufAkzentFlaeche, modifier = Modifier.size(22.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(t.titel, style = Schrift.zeile.copy(fontWeight = FontWeight.SemiBold), color = Farbe.text)
                    if (l.size > 1) Text("Tipp ${i + 1} von ${l.size}", style = Schrift.mini, color = Farbe.leise)
                }
            }
            Text(t.text, style = Schrift.text, color = Farbe.leise)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (i < l.lastIndex) {
                    Knopf("Später", art = KnopfArt.TEXT) { Einfuehrung.merken(bereich) }
                    Knopf("Weiter", art = KnopfArt.HAUPT) { i++ }
                } else Knopf("Verstanden", art = KnopfArt.HAUPT) { Einfuehrung.merken(bereich) }
            }
        }
    }
}
