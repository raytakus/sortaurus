package de.herdenzentrale.cloud

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext

// ── Fenster zu den Datei-Aktionen: Ziel wählen (Kopieren/Verschieben), Löschen bestätigen, Umbenennen ──
// Liegen im Hauptteil über allem – so funktionieren sie vom Aktionsmenü wie von der Mehrfachauswahl aus.
@Composable
fun DateiAktionenFenster() {
    val c = LocalContext.current
    DateiAktionen.zielWahl.value?.let { auftrag ->
        val erstes = auftrag.objekte.first()
        val start = Ablage(erstes.repo, erstes.repoName, erstes.pfad.trimEnd('/').substringBeforeLast('/', "").ifEmpty { "/" })
        Box(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding()) {
            OrdnerWaehler(if (auftrag.verschieben) "Verschieben nach" else "Kopieren nach", start, { DateiAktionen.zielWahl.value = null },
                verb = if (auftrag.verschieben) "verschieben" else "kopieren",
                // Verschieben: nicht in den eigenen Ordner (alle Objekte liegen im selben Ordner)
                gesperrt = start.takeIf { auftrag.verschieben && auftrag.objekte.all { o -> o.repo == start.repo && o.pfad.trimEnd('/').substringBeforeLast('/', "").ifEmpty { "/" } == start.pfad } }) { ziel ->
                DateiAktionen.zielWahl.value = null
                // nicht in sich selbst
                if (auftrag.objekte.any { it.ordner && it.repo == ziel.repo && (ziel.pfad.trimEnd('/') + "/").startsWith(it.pfad.trimEnd('/') + "/") })
                    Meldungen.zeigen("Ein Ordner lässt sich nicht in sich selbst ${if (auftrag.verschieben) "verschieben" else "kopieren"}")
                else DateiAktionen.kopieren(c, auftrag.objekte, ziel, auftrag.verschieben)
            }
        }
    }
    DateiAktionen.loeschenFrage.value?.let { l ->
        val ordner = l.count { it.ordner }
        Fenster({ DateiAktionen.loeschenFrage.value = null }, if (l.size == 1) "„${l[0].name}“ löschen?" else "${l.size} Elemente löschen?", Symbole.Loeschen,
            (if (ordner > 0) "Ordner samt Inhalt. " else "") + "Wo der Anbieter einen Papierkorb hat (Seafile, Nextcloud, Google, OneDrive, Dropbox), lässt es sich dort zurückholen.") {
            FensterKnoepfe {
                Knopf("Abbrechen", art = KnopfArt.TEXT) { DateiAktionen.loeschenFrage.value = null }
                Knopf("Löschen", art = KnopfArt.GEFAHR) { DateiAktionen.loeschenFrage.value = null; DateiAktionen.loeschen(c, l) }
            }
        }
    }
    DateiAktionen.umbenennen.value?.let { o ->
        AnlegenFenster("Umbenennen", Symbole.Bearbeiten, "Neuer Name für „${o.name}“", "Name", emptyList(), { DateiAktionen.umbenennen.value = null },
            anlegen = { n -> if (n != o.name) Api.umbenennen(o.repo, o.pfad, n) }, vorgabe = o.name, knopf = "Umbenennen") { n, _ ->
            DateiAktionen.umbenennen.value = null
            Offline.umbenannt(o.repo, o.pfad, o.pfad.trimEnd('/').substringBeforeLast('/') + "/" + n)
            Vorgaenge.fertig.intValue++
            Meldungen.zeigen("Heißt jetzt „$n“")
        }
    }
}
