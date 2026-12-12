package de.herdenzentrale.cloud

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ── Neuer Ordner, neue Bibliothek: Name abfragen, prüfen, anlegen ──

// Warum ein Name nicht geht (null = passt). Leer ist kein Fehler – dann ist nur der Knopf aus.
// Regeln wie im Server (seahub is_valid_dirent_name), dazu: kein zweites Element gleichen Namens.
fun namensProblem(name: String, vorhanden: Collection<String>): String? {
    val n = name.trim()
    return when {
        n.isEmpty() -> null
        n == "." || n == ".." -> "Dieser Name geht nicht."
        '/' in n || '\\' in n -> "Bitte ohne „/“ und „\\“."
        n.codePoints().anyMatch { it in 0x1F300..0x1FAD6 } -> "Emojis gehen in Namen leider nicht."
        n.toByteArray().size > 255 -> "Der Name ist zu lang."
        vorhanden.any { it.equals(n, ignoreCase = true) } -> "„$n“ gibt es hier schon."
        else -> null
    }
}

fun anlegenFehler(e: Throwable): String = when {
    e is SeafileFehler && e.code == 403 -> "Dein Konto darf hier nichts anlegen."
    e is SeafileFehler && e.code == 400 -> "Diesen Namen nimmt der Server nicht an."
    e is SeafileFehler && e.code == 404 -> "Diesen Ordner gibt es nicht mehr."
    e is java.io.IOException -> "Keine Verbindung zum Server."
    else -> e.message ?: "Hat nicht geklappt."
}

// Fenster mit einem Namensfeld; anlegen läuft im Hintergrund, fertig bekommt Name und Ergebnis (z. B. die neue Kennung)
@Composable
fun <T> AnlegenFenster(titel: String, symbol: ImageVector, text: String?, platzhalter: String, vorhanden: Collection<String>,
                       schliessen: () -> Unit, anlegen: suspend (String) -> T, vorgabe: String = "", knopf: String = "Anlegen", fertig: (String, T) -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(vorgabe) }
    var laeuft by remember { mutableStateOf(false) }
    var fehler by remember { mutableStateOf<String?>(null) }
    val fokus = remember { FocusRequester() }
    val problem = namensProblem(name, vorhanden)
    val geht = name.isNotBlank() && problem == null && !laeuft
    fun los() {
        if (!geht) return
        val n = name.trim()
        laeuft = true; fehler = null
        scope.launch {
            runCatching { anlegen(n) }
                .onSuccess { fertig(n, it) }
                .onFailure { laeuft = false; fehler = anlegenFehler(it) }
        }
    }
    // Tastatur gleich offen: das Fenster braucht einen Moment, bis das Feld Fokus annehmen kann
    LaunchedEffect(Unit) { delay(200); runCatching { fokus.requestFocus() } }
    Fenster({ if (!laeuft) schliessen() }, titel, symbol, text) {
        Feld(name, { name = it; fehler = null }, platzhalter, Modifier.focusRequester(fokus), aktion = ImeAction.Done, onAktion = { los() })
        (problem ?: fehler)?.let { Text(it, style = Schrift.klein, color = Farbe.rot) }
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT, aktiv = !laeuft, onClick = schliessen)
            Knopf(if (laeuft) "Einen Moment …" else knopf, art = KnopfArt.HAUPT, aktiv = geht) { los() }
        }
    }
}

// „Neu“ im Ordner: Ordner anlegen oder Dateien hochladen
@Composable
fun NeuBlatt(ordnerName: String, ort: String?, schliessen: () -> Unit, ordner: () -> Unit, hochladen: () -> Unit,
             notiz: (() -> Unit)? = null, scannen: (() -> Unit)? = null, foto: (() -> Unit)? = null, video: (() -> Unit)? = null,
             bibliothek: (() -> Unit)? = null, aendern: (() -> Unit)? = null) {
    Blatt(schliessen) {
        // Ziel deutlich oben – mit „Ändern“ (Ordnerauswahl)
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            TypKachel(Art.ORDNER)
            androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                Text("Neu in „$ordnerName“", style = Schrift.zeile.copy(fontSize = 17.sp), color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                ort?.let { Text(it, style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            aendern?.let { Knopf("Ändern", art = KnopfArt.TEXT) { it() } }
        }
        // große Kacheln, zwei je Reihe
        val kacheln = buildList<Triple<ImageVector, String, () -> Unit>> {
            add(Triple(Symbole.Hoch, "Hochladen", hochladen))
            add(Triple(Symbole.OrdnerNeu, "Ordner", ordner))
            foto?.let { add(Triple(Symbole.Kamera, "Foto", it)) }
            video?.let { add(Triple(Symbole.Video, "Video", it)) }
            scannen?.let { add(Triple(Symbole.Scannen, "Scannen", it)) }
            notiz?.let { add(Triple(Symbole.NotizNeu, "Notiz", it)) }
            bibliothek?.let { add(Triple(Symbole.BibliothekNeu, "Bibliothek", it)) }
        }
        kacheln.chunked(2).forEach { reihe ->
            androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                reihe.forEach { (sym, t, tun) ->
                    androidx.compose.foundation.layout.Row(Modifier.weight(1f).clip(RoundedCornerShape(20.dp)).background(Farbe.flaeche2)
                        .antippen(form = RoundedCornerShape(20.dp)) { schliessen(); tun() }.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        NeuKachel(sym, 44.dp)
                        Text(t, style = Schrift.zeile.copy(fontWeight = FontWeight.Medium), color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (reihe.size == 1) Box(Modifier.weight(1f))
            }
        }
    }
}

// Kachel vor einer „… anlegen“-Zeile: violett getönt mit Symbol
@Composable
fun NeuKachel(symbol: ImageVector, groesse: Dp = 48.dp) {
    Box(Modifier.size(groesse).clip(RoundedCornerShape(groesse * 0.33f)).background(Farbe.akzentFlaeche), contentAlignment = Alignment.Center) {
        Icon(symbol, null, tint = Farbe.aufAkzentFlaeche, modifier = Modifier.size(24.dp))
    }
}
