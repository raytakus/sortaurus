package de.herdenzentrale.cloud

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ── Ansichten in Musik und Videos (Galerie · Liste · Details), je Liste gemerkt ──
enum class MedienAnsicht(val titel: String, val symbol: ImageVector) {
    GALERIE("Galerie", Symbole.Raster), LISTE("Liste", Symbole.ListenAnsicht), DETAILS("Details", Symbole.DetailAnsicht)
}

// Kleine Merker für die Oberfläche: Text- und Mengenwerte (Ansicht einer Sammlung, zugeklappte Kategorien, Laschen …)
object Merker {
    internal var p: SharedPreferences? = null
    private val texte = mutableStateMapOf<String, String>()
    private val mengen = mutableStateMapOf<String, Set<String>>()
    fun text(k: String, standard: String): String = texte[k] ?: p?.getString("t:$k", null) ?: standard
    fun setzen(k: String, w: String) { texte[k] = w; p?.edit()?.putString("t:$k", w)?.apply() }
    fun menge(k: String): Set<String> = mengen[k] ?: p?.getStringSet("m:$k", emptySet())?.toSet() ?: emptySet()
    fun mengeSetzen(k: String, w: Set<String>) { mengen[k] = w; p?.edit()?.putStringSet("m:$k", w)?.apply() }
    fun umschalten(k: String, x: String) = mengeSetzen(k, menge(k).let { if (x in it) it - x else it + x })
}

object MedienAnsichten {
    private var p: SharedPreferences? = null
    private val stand = mutableStateMapOf<String, MedienAnsicht>()
    fun laden(c: Context) { if (p == null) p = c.applicationContext.getSharedPreferences("medienansicht", Context.MODE_PRIVATE); if (Merker.p == null) Merker.p = p }
    fun von(schluessel: String, standard: MedienAnsicht): MedienAnsicht =
        stand[schluessel] ?: p?.getString(schluessel, null)?.let { runCatching { MedienAnsicht.valueOf(it) }.getOrNull() } ?: standard
    fun setzen(schluessel: String, a: MedienAnsicht) { stand[schluessel] = a; p?.edit()?.putString(schluessel, a.name)?.apply() }
}

// Umschalter oben rechts (im Kopf neben Zurück): nur Symbole, wie bei den Ordnern
@Composable
fun AnsichtKnoepfe(schluessel: String, erlaubt: List<MedienAnsicht>, standard: MedienAnsicht) {
    val jetzt = MedienAnsichten.von(schluessel, standard)
    Segmente(erlaubt.map { Segment(null, it.symbol, it.titel) }, erlaubt.indexOf(jetzt).coerceAtLeast(0)) { MedienAnsichten.setzen(schluessel, erlaubt[it]) }
}

// Dichte Zeile für die Details-Ansicht: Bild, Titel + Untertitel, rechts kurze Spalten
@Composable
fun DetailMedienZeile(bild: @Composable () -> Unit, titel: String, unter: String?, spalten: List<Pair<String, Int>>, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().antippen(federn = false, onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(Farbe.flaeche2)) { bild() }
        Column(Modifier.weight(1f)) {
            Text(titel, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold, fontSize = 14.sp), color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            unter?.let { Text(it, style = Schrift.mini.copy(fontWeight = FontWeight.Medium), color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        spalten.forEach { (t, breite) ->
            Text(t, style = Schrift.mini.copy(fontWeight = FontWeight.Medium), color = Farbe.leise, maxLines = 1, textAlign = TextAlign.End, modifier = Modifier.width(breite.dp))
        }
    }
}

// Listenzeile: großes Bild, Titel, Untertitel
@Composable
fun ListenMedienZeile(bild: @Composable () -> Unit, titel: String, unter: String?, bildBreite: Int = 56, bildHoehe: Int = 56, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().antippen(federn = false, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(bildBreite.dp, bildHoehe.dp).clip(RoundedCornerShape(10.dp)).background(Farbe.flaeche2)) { bild() }
        Column(Modifier.weight(1f)) {
            Text(titel, style = Schrift.zeile, color = Farbe.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            unter?.let { Text(it, style = Schrift.klein, color = Farbe.leise, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}
