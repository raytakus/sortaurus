package de.herdenzentrale.cloud

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

// ── Kalender im eigenen Fenster ──
// Ersetzt den Standard-Kalender von Android: der ist fest 360 dp breit und ragt auf schmalen Handys (oder mit großer Anzeige)
// über den Rand – „Übernehmen“ war dann abgeschnitten. Dieser passt sich der Breite an. Tipp auf den Monat → Jahre.

private val MONAT = DateTimeFormatter.ofPattern("LLLL yyyy", Locale.GERMANY)
private val LANG = DateTimeFormatter.ofPattern("EEEE, d. MMMM yyyy", Locale.GERMANY)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KalenderFenster(start: LocalDate?, titel: String, schliessen: () -> Unit,
                    links: (@Composable RowScope.() -> Unit)? = null, gewaehlt: (LocalDate) -> Unit) {
    val heute = remember { LocalDate.now() }
    var tag by remember { mutableStateOf(start ?: heute) }
    var monat by remember { mutableStateOf(YearMonth.from(start ?: heute)) }
    var jahre by remember { mutableStateOf(false) }
    Fenster(schliessen, titel, Symbole.Kalender) {
        Text(tag.format(LANG), style = Schrift.zeile, color = Farbe.akzent)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            RundKnopf(Symbole.Links, "Monat zurück", groesse = 40.dp, symbolGroesse = 22.dp) { monat = monat.minusMonths(1); jahre = false }
            Text(monat.format(MONAT).replaceFirstChar { it.uppercase() }, style = Schrift.zeile.copy(fontWeight = FontWeight.SemiBold), color = Farbe.text,
                textAlign = TextAlign.Center, modifier = Modifier.weight(1f).antippen(form = CircleShape, federn = false) { jahre = !jahre }.padding(vertical = 8.dp))
            RundKnopf(Symbole.Rechts, "Monat vor", groesse = 40.dp, symbolGroesse = 22.dp) { monat = monat.plusMonths(1); jahre = false }
        }
        if (jahre) {
            FlowRow(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                (heute.year + 5 downTo 1950).forEach { j -> Chip("$j", gewaehlt = j == monat.year) { monat = monat.withYear(j); jahre = false } }
            }
        } else Column {
            Row(Modifier.fillMaxWidth()) {
                listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So").forEach {
                    Text(it, style = Schrift.mini, color = Farbe.leise, textAlign = TextAlign.Center, modifier = Modifier.weight(1f).padding(vertical = 4.dp))
                }
            }
            val versatz = monat.atDay(1).dayOfWeek.value - 1
            val tage = monat.lengthOfMonth()
            for (woche in 0 until (versatz + tage + 6) / 7) Row(Modifier.fillMaxWidth()) {
                for (wt in 0..6) {
                    val n = woche * 7 + wt - versatz + 1
                    Box(Modifier.weight(1f).aspectRatio(1f).padding(2.dp), contentAlignment = Alignment.Center) {
                        if (n in 1..tage) {
                            val d = monat.atDay(n)
                            val an = d == tag
                            Box(Modifier.fillMaxSize().clip(CircleShape).background(if (an) Farbe.akzent else Color.Transparent)
                                .then(if (d == heute && !an) Modifier.border(1.dp, Farbe.akzent, CircleShape) else Modifier)
                                .antippen(form = CircleShape, federn = false) { tag = d }, contentAlignment = Alignment.Center) {
                                Text("$n", style = Schrift.klein.copy(fontWeight = if (an) FontWeight.Bold else FontWeight.Medium),
                                    color = if (an) Farbe.aufAkzent else Farbe.text)
                            }
                        }
                    }
                }
            }
        }
        FensterKnoepfe {
            links?.invoke(this)
            Knopf("Abbrechen", art = KnopfArt.TEXT, onClick = schliessen)
            Knopf("Fertig", art = KnopfArt.HAUPT) { gewaehlt(tag) }
        }
    }
}
