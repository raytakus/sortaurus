package de.herdenzentrale.cloud

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

// Welche Bereiche (Reiter der unteren Leiste) zu sehen sind, in welcher Reihenfolge – und womit die App startet.
// Gilt nur für dieses Handy. Höchstens 9 sichtbar: bis 5 stehen in der Leiste; ab 6 stehen 4 vorn und „Mehr“ (fest ganz rechts)
// öffnet die übrigen (bis 5). Pflicht: „Dateien“ immer, „Sammlungen“, solange es Sammlungen gibt – ihr Platz ist frei wählbar.
object Bereiche {
    private var prefs: SharedPreferences? = null
    val reihenfolge = mutableStateListOf(*Reiter.entries.toTypedArray())
    val aus = mutableStateListOf<Reiter>()
    val start = mutableStateOf<Reiter?>(null)          // null = dort weitermachen, wo man zuletzt war
    private var zuletzt = Reiter.DATEIEN

    val sichtbar: List<Reiter> get() = reihenfolge.filter { it !in aus }
    const val PLAETZE = 9                 // 4 vorn + 5 unter „Mehr“
    const val OHNE_MEHR = 5               // bis hierhin keine „Mehr“-Schaltfläche
    val voll: Boolean get() = sichtbar.size >= PLAETZE

    fun pflicht(r: Reiter): Boolean = r == Reiter.DATEIEN || (r == Reiter.SAMMLUNGEN && Sammlungen.verweise.isNotEmpty())

    // Aufteilung für die Leiste: (in der Leiste, unter „Mehr“)
    fun aufteilen(liste: List<Reiter>): Pair<List<Reiter>, List<Reiter>> =
        if (liste.size <= OHNE_MEHR) liste to emptyList() else liste.take(4) to liste.drop(4)

    // feste Bereiche über den Namen, angeheftete Sammlungen über „s:<id>“ (nur, wenn es sie noch gibt)
    private fun reiter(name: String?): Reiter? = Reiter.entries.firstOrNull { it.name == name }
        ?: name?.takeIf { it.startsWith("s:") }?.let { n -> Sammlungen.nach(n.removePrefix("s:"))?.let { Reiter.sammlung(it.id, it.name) } }

    fun laden(c: Context) {
        if (prefs != null) return
        val p = c.getSharedPreferences("bereiche", Context.MODE_PRIVATE).also { prefs = it }
        val gemerkt = p.getString("reihenfolge", "")!!.split(',').mapNotNull { reiter(it) }.distinct()
        // neue feste Bereiche (z. B. Sammlungen) an ihrer üblichen Stelle einfügen
        val liste = gemerkt.toMutableList()
        Reiter.entries.forEachIndexed { i, r -> if (r !in liste) liste.add(minOf(i, liste.size), r) }
        reihenfolge.clear(); reihenfolge += liste
        aus.clear(); aus += p.getString("aus", "")!!.split(',').mapNotNull { reiter(it) }.distinct()
        if (sichtbar.isEmpty()) aus.clear()
        pflichtPruefen()
        start.value = reiter(p.getString("start", null))
        zuletzt = reiter(p.getString("zuletzt", null)) ?: Reiter.DATEIEN
    }

    // Womit die App startet: der gewählte Bereich, sonst der zuletzt benutzte – solange er sichtbar ist
    fun startReiter(): Reiter = (start.value ?: zuletzt).takeIf { it in sichtbar } ?: sichtbar.first()

    // Wohin „Zurück“ vom Anfang eines Bereichs führt, bevor die App sich schließt
    fun heim(): Reiter = start.value?.takeIf { it in sichtbar } ?: sichtbar.first()

    fun zuletztMerken(r: Reiter) {
        if (r == zuletzt) return
        zuletzt = r; prefs?.edit()?.putString("zuletzt", r.name)?.apply()
    }

    // Ein-/ausblenden. Ergebnis false: geht nicht (Pflichtbereich oder alle 9 Plätze belegt)
    fun anzeigen(r: Reiter, an: Boolean): Boolean {
        if (an) {
            if (r !in aus) return true
            if (voll) return false
            aus.remove(r)
        } else {
            if (pflicht(r) || r in aus || sichtbar.size <= 1) return false
            aus += r
        }
        if (start.value in aus) start.value = null
        speichern()
        return true
    }

    // Pflichtbereiche sichtbar halten (z. B. „Sammlungen“, sobald es die erste Sammlung gibt); notfalls den letzten freiwilligen ausblenden
    fun pflichtPruefen() {
        if (prefs == null) return
        var geaendert = false
        for (r in reihenfolge.filter { it in aus && pflicht(it) }) { aus.remove(r); geaendert = true }
        while (sichtbar.size > PLAETZE) {
            val weg = sichtbar.lastOrNull { !pflicht(it) } ?: break
            aus += weg; geaendert = true
        }
        if (geaendert) { if (start.value in aus) start.value = null; speichern() }
    }

    fun verschieben(r: Reiter, um: Int) {
        val i = reihenfolge.indexOf(r)
        val j = (i + um).coerceIn(0, reihenfolge.lastIndex)
        if (i < 0 || i == j) return
        reihenfolge.removeAt(i); reihenfolge.add(j, r)
        speichern()
    }

    fun startSetzen(r: Reiter?) { start.value = r; speichern() }

    // Sammlungen an die Leiste heften
    fun istAngeheftet(id: String) = reihenfolge.any { it.sammlung == id }
    // Ergebnis false: alle 9 Plätze belegt – erst einen Bereich ausblenden
    fun anheften(v: SammlungsVerweis): Boolean {
        if (istAngeheftet(v.id)) return true
        if (voll) return false
        val i = reihenfolge.indexOf(Reiter.OFFLINE).takeIf { it >= 0 } ?: reihenfolge.size
        reihenfolge.add(i, Reiter.sammlung(v.id, v.name)); speichern()
        return true
    }
    fun loesen(id: String) {
        val r = reihenfolge.firstOrNull { it.sammlung == id } ?: return
        reihenfolge.remove(r); aus.remove(r)
        if (start.value == r) start.value = null
        speichern()
    }
    fun umbenennen(id: String, name: String) {
        val i = reihenfolge.indexOfFirst { it.sammlung == id }
        if (i >= 0) reihenfolge[i] = Reiter.sammlung(id, name)
    }

    private fun speichern() {
        prefs?.edit()
            ?.putString("reihenfolge", reihenfolge.joinToString(",") { it.name })
            ?.putString("aus", aus.joinToString(",") { it.name })
            ?.putString("start", start.value?.name)
            ?.apply()
    }
}

// Symbole eines Bereichs: Umriss (nicht gewählt) und gefüllt (gewählt)
fun reiterSymbole(r: Reiter): Pair<ImageVector, ImageVector> = when (r) {
    Reiter.DATEIEN -> Symbole.Ordner to Symbole.OrdnerVoll
    Reiter.FOTOS -> Symbole.Foto to Symbole.FotoVoll
    Reiter.MUSIK -> Symbole.Bibliothek to Symbole.BibliothekVoll
    Reiter.VIDEOS -> Symbole.Film to Symbole.FilmVoll
    Reiter.OFFLINE -> Symbole.OfflineFertig to Symbole.OfflineVoll
    Reiter.FAVORITEN -> Symbole.SternLeer to Symbole.Stern
    Reiter.SAMMLUNGEN -> Symbole.Sammlung to Symbole.SammlungVoll
    else -> {
        // angeheftete Sammlung: Symbol ihrer Vorlage (Rezepte, Bücher …)
        val s = r.sammlung?.let { Sammlungen.nach(it) }?.let { Sammlungen.inhalt[it.schluessel] }
        val sym = s?.let { Vorlagen.von(it.def.vorlage).symbol } ?: Symbole.Sammlung
        sym to sym
    }
}

// Karte im Konto: Bereiche ein-/ausblenden, verschieben, Startbildschirm wählen
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BereicheKarte() {
    Karte {
        Column {
            Text("Bereiche", style = Schrift.abschnitt, color = Farbe.text)
            Text("Was unten in der Leiste steht – ${Bereiche.sichtbar.size} von ${Bereiche.PLAETZE} Plätzen belegt. Ab 6 Bereichen stehen die ersten 4 in der Leiste, " +
                "die übrigen unter „Mehr“ ganz rechts.", style = Schrift.klein, color = Farbe.leise, modifier = Modifier.padding(top = 2.dp))
        }
        Column {
            val n = Bereiche.reihenfolge.size
            val mitMehr = Bereiche.sichtbar.size > Bereiche.OHNE_MEHR
            var sichtbarVorher = 0
            Bereiche.reihenfolge.forEachIndexed { i, r ->
                val an = r !in Bereiche.aus
                val pflicht = Bereiche.pflicht(r)
                val gesperrt = (an && (pflicht || Bereiche.sichtbar.size <= 1)) || (!an && Bereiche.voll)
                if (an && mitMehr && sichtbarVorher == 4) Text("Unter „Mehr“", style = Schrift.mini, color = Farbe.leise, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp, start = 4.dp))
                if (an) sichtbarVorher++
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(36.dp).clip(CircleShape).background(if (an) Farbe.akzentFlaeche else Farbe.flaeche2), contentAlignment = Alignment.Center) {
                        Icon(reiterSymbole(r).first, null, tint = if (an) Farbe.aufAkzentFlaeche else Farbe.leise, modifier = Modifier.size(20.dp))
                    }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(r.titel, style = Schrift.zeile.copy(fontWeight = FontWeight.Medium), color = if (an) Farbe.text else Farbe.leise,
                            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        when {
                            pflicht && r == Reiter.DATEIEN -> Text("Immer dabei", style = Schrift.mini, color = Farbe.leise)
                            pflicht -> Text("Dabei, solange es Sammlungen gibt", style = Schrift.mini, color = Farbe.leise)
                            !an && Bereiche.voll -> Text("Alle ${Bereiche.PLAETZE} Plätze belegt", style = Schrift.mini, color = Farbe.leise)
                        }
                    }
                    RundKnopf(Symbole.Zuklappen, "${r.titel} nach vorn", aktiv = i > 0, groesse = 36.dp, symbolGroesse = 22.dp) { Bereiche.verschieben(r, -1) }
                    RundKnopf(Symbole.Runter, "${r.titel} nach hinten", aktiv = i < n - 1, groesse = 36.dp, symbolGroesse = 22.dp) { Bereiche.verschieben(r, 1) }
                    Switch(an, { Bereiche.anzeigen(r, it) }, enabled = !gesperrt, modifier = Modifier.padding(start = 6.dp), colors = SwitchDefaults.colors(
                        checkedThumbColor = Farbe.aufAkzent, checkedTrackColor = Farbe.akzent, checkedBorderColor = Farbe.akzent,
                        uncheckedThumbColor = Farbe.leise, uncheckedTrackColor = Farbe.flaeche2, uncheckedBorderColor = Farbe.leise.copy(alpha = 0.6f),
                        disabledCheckedThumbColor = Farbe.aufAkzent, disabledCheckedTrackColor = Farbe.akzent.copy(alpha = 0.45f),
                        disabledCheckedBorderColor = Farbe.akzent.copy(alpha = 0.45f),
                        disabledUncheckedThumbColor = Farbe.leise.copy(alpha = 0.4f), disabledUncheckedTrackColor = Farbe.flaeche2,
                        disabledUncheckedBorderColor = Farbe.leise.copy(alpha = 0.3f)))
                }
            }
            // Noch nicht angeheftete Sammlungen: gleich hier einschalten (landen vor „Offline“, verschieben wie oben)
            val frei = Sammlungen.verweise.filter { !Bereiche.istAngeheftet(it.id) }
            if (frei.isNotEmpty()) Text("Sammlungen", style = Schrift.mini, color = Farbe.leise, modifier = Modifier.padding(top = 12.dp, bottom = 2.dp, start = 4.dp))
            frei.forEach { v ->
                val sym = Sammlungen.inhalt[v.schluessel]?.let { Vorlagen.von(it.def.vorlage).symbol } ?: Symbole.Sammlung
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(36.dp).clip(CircleShape).background(Farbe.flaeche2), contentAlignment = Alignment.Center) {
                        Icon(sym, null, tint = Farbe.leise, modifier = Modifier.size(20.dp))
                    }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(v.name, style = Schrift.zeile.copy(fontWeight = FontWeight.Medium), color = Farbe.leise,
                            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Text(if (Bereiche.voll) "Alle ${Bereiche.PLAETZE} Plätze belegt" else "Sammlung als eigener Bereich", style = Schrift.mini, color = Farbe.leise)
                    }
                    Switch(false, { if (!Bereiche.anheften(v)) Meldungen.zeigen("Alle ${Bereiche.PLAETZE} Plätze sind belegt – blende erst einen Bereich aus") },
                        enabled = !Bereiche.voll, modifier = Modifier.padding(start = 6.dp), colors = SwitchDefaults.colors(
                        uncheckedThumbColor = Farbe.leise, uncheckedTrackColor = Farbe.flaeche2, uncheckedBorderColor = Farbe.leise.copy(alpha = 0.6f),
                        disabledUncheckedThumbColor = Farbe.leise.copy(alpha = 0.4f), disabledUncheckedTrackColor = Farbe.flaeche2,
                        disabledUncheckedBorderColor = Farbe.leise.copy(alpha = 0.3f)))
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Beim Öffnen zeigen", style = Schrift.zeile.copy(fontWeight = FontWeight.Medium), color = Farbe.text)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Zuletzt benutzt", gewaehlt = Bereiche.start.value == null) { Bereiche.startSetzen(null) }
                Bereiche.sichtbar.forEach { r -> Chip(r.titel, gewaehlt = Bereiche.start.value == r) { Bereiche.startSetzen(r) } }
            }
        }
    }
}
