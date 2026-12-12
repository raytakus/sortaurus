package de.herdenzentrale.cloud

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ── Seiten des Musikbereichs ──
sealed class MusikSeite : Seite() {
    object Start : MusikSeite() { override val schluessel = "m:start" }
    data class Liste(val art: String) : MusikSeite() { override val schluessel get() = "m:liste:$art" }
    data class AlbumS(val id: String) : MusikSeite() { override val schluessel get() = "m:al:${kurzHash(id)}" }
    data class KuenstlerS(val name: String) : MusikSeite() { override val schluessel get() = "m:ku:${kurzHash(name)}" }
    data class GenreS(val name: String) : MusikSeite() { override val schluessel get() = "m:ge:${kurzHash(name)}" }
    data class PlaylistS(val repo: String, val pfad: String) : MusikSeite() { override val schluessel get() = "m:pl:${kurzHash(repo + pfad)}" }
    data class MixS(val id: String) : MusikSeite() { override val schluessel get() = "m:mix:${kurzHash(id)}" }
    object Suche : MusikSeite() { override val schluessel = "m:suche" }
    data class KuenstlerBildS(val name: String) : MusikSeite() { override val schluessel get() = "m:kb:${kurzHash(name)}" }
    data class InfoSuche(val id: String) : MusikSeite() { override val schluessel get() = "m:is:${kurzHash(id)}" }
    data class InfoBearbeiten(val id: String) : MusikSeite() { override val schluessel get() = "m:ib:${kurzHash(id)}" }
    object Einstellungen : MusikSeite() { override val schluessel = "m:einstellungen" }
    data class OrdnerWahl(val repo: String?, val repoName: String, val pfad: String, val nurLesen: Boolean = false) : MusikSeite() { override val schluessel get() = "m:wahl:${repo}:$pfad" }
}

@Composable
fun MusikSeiteZeigen(s: MusikSeite, oeffnen: (Seite) -> Unit, zurueck: () -> Unit, zumAnfang: () -> Unit) {
    when (s) {
        is MusikSeite.Start -> if (Kinder.aktiv) KinderMusik() else MusikStart(oeffnen)
        is MusikSeite.Liste -> MusikListe(s.art, oeffnen, zurueck)
        is MusikSeite.AlbumS -> AlbumSeite(s.id, oeffnen, zurueck)
        is MusikSeite.KuenstlerS -> KuenstlerSeite(s.name, oeffnen, zurueck)
        is MusikSeite.KuenstlerBildS -> KuenstlerBildSucheSeite(s.name, zurueck)
        is MusikSeite.GenreS -> GenreSeite(s.name, oeffnen, zurueck)
        is MusikSeite.PlaylistS -> PlaylistSeite(s.repo, s.pfad, oeffnen, zurueck)
        is MusikSeite.MixS -> MixSeite(s.id, oeffnen, zurueck)
        is MusikSeite.Suche -> MusikSuche(oeffnen, zurueck)
        is MusikSeite.InfoSuche -> AlbumInfoSucheSeite(s.id, zurueck)
        is MusikSeite.InfoBearbeiten -> AlbumInfoBearbeitenSeite(s.id, zurueck)
        is MusikSeite.Einstellungen -> MusikEinstellungen(oeffnen, zurueck)
        is MusikSeite.OrdnerWahl -> OrdnerWahl(s, oeffnen, zurueck, zumAnfang)
    }
}

// ── Bausteine ──

// Karte in einer waagrechten Reihe: Cover, Titel, Untertitel
@Composable
fun KachelKarte(kennung: String?, titel: String, unter: String?, breite: Dp = 148.dp, kreis: Boolean = false,
                collage: List<String>? = null, fortschritt: Float? = null, onClick: () -> Unit) {
    // unten kleine Ecken: die große Rundung würde den Anfang der Schrift abschneiden
    Column(Modifier.width(breite).antippen(form = RoundedCornerShape(16.dp, 16.dp, 6.dp, 6.dp), onClick = onClick)) {
        Box {
            if (collage != null) Collage(collage, titel, Modifier.size(breite), 16.dp)
            else Cover(kennung, titel, Modifier.size(breite), 16.dp, kreis)
            fortschritt?.let { f ->
                Box(Modifier.align(Alignment.BottomCenter).padding(10.dp).fillMaxWidth().height(4.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f))) {
                    Box(Modifier.fillMaxWidth(f.coerceIn(0f, 1f)).fillMaxHeight().background(Color.White))
                }
            }
        }
        Text(titel, style = Schrift.zeile.copy(fontSize = 14.sp, lineHeight = 18.sp), color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = if (kreis) TextAlign.Center else TextAlign.Start, modifier = Modifier.fillMaxWidth().padding(top = 8.dp, start = 2.dp, end = 2.dp))
        unter?.let {
            Text(it, style = Schrift.mini.copy(fontWeight = FontWeight.Medium), color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis,
                textAlign = if (kreis) TextAlign.Center else TextAlign.Start, modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp))
        }
    }
}

@Composable
private fun Reihe(titel: String, mehr: (() -> Unit)? = null, inhalt: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    Column {
        AbschnittTitel(titel, Modifier.padding(top = 8.dp)) { mehr?.let { Knopf("Alle", art = KnopfArt.TEXT, onClick = it) } }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), content = inhalt)
    }
}

// Drei hüpfende Balken neben dem Titel, der gerade läuft
@Composable
fun SpieltZeichen(farbe: Color = Farbe.akzent, groesse: Dp = 18.dp) {
    val t = rememberInfiniteTransition(label = "balken")
    val laeuft = Spieler.spielt.value
    Row(Modifier.size(groesse), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
        listOf(0, 180, 90).forEach { v ->
            val h by t.animateFloat(0.3f, 1f, infiniteRepeatable(tween(420, delayMillis = v), RepeatMode.Reverse), label = "b$v")
            Box(Modifier.weight(1f).fillMaxHeight(if (laeuft) h else 0.35f).clip(RoundedCornerShape(1.dp)).background(farbe))
        }
    }
}

// Eine Titelzeile: Nummer oder Cover, Titel, Künstler · Dauer, Menü
@Composable
fun StueckZeile(s: Stueck, k: Katalog, nummer: Int? = null, mitCover: Boolean = nummer == null, griff: Modifier? = null,
                onClick: () -> Unit, onMenue: () -> Unit) {
    val aktiv = Spieler.stueck?.pfad == s.pfad
    Row(Modifier.fillMaxWidth().antippen(federn = false, lang = onMenue, onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        if (mitCover) Box(contentAlignment = Alignment.Center) {
            Cover(k.coverVon(s), s.album.ifBlank { s.titel }, Modifier.size(48.dp), 10.dp)
            if (aktiv) Box(Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) { SpieltZeichen(Color.White) }
        } else Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) {
            if (aktiv) SpieltZeichen() else Text(if ((nummer ?: 0) > 0) "$nummer" else "–", style = Schrift.klein, color = Farbe.leise)
        }
        Column(Modifier.weight(1f)) {
            Text(s.titel, style = Schrift.zeile.copy(fontWeight = FontWeight.Medium), color = if (aktiv) Farbe.akzent else Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (MusikLaden.istGeladen(k, s)) Icon(Symbole.OfflineVoll, "heruntergeladen", tint = Farbe.gruen, modifier = Modifier.size(14.dp))
                if (MusikNutzer.istFavorit("t:" + s.pfad)) Icon(Symbole.HerzVoll, "Favorit", tint = Farbe.akzent, modifier = Modifier.size(14.dp))
                Text(listOfNotNull(s.kuenstlerName.takeIf { mitCover || it != k.albumVon(s)?.kuenstler }, s.dauer.takeIf { it > 0 }?.let { zeitText(it) })
                    .joinToString(" · "), style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (griff != null) Icon(Symbole.Ziehen, "Ziehen zum Verschieben", tint = Farbe.leise, modifier = griff.size(44.dp).padding(10.dp))
        else RundKnopf(Symbole.Mehr, "Mehr", farbe = Farbe.leise, onClick = onMenue)
    }
}

// Großer runder Abspielknopf + Zufall
@Composable
private fun AbspielLeiste(abspielen: () -> Unit, zufall: (() -> Unit)?, links: @Composable () -> Unit = {}, abspielText: String? = null) {
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        links()
        Spacer(Modifier.weight(1f))
        zufall?.let { RundKnopf(Symbole.Zufall, "Zufällig abspielen", hintergrund = Farbe.flaeche2, groesse = 48.dp, onClick = it) }
        Spacer(Modifier.width(12.dp))
        if (abspielText != null) Knopf(abspielText, art = KnopfArt.HAUPT, symbol = Symbole.Abspielen, onClick = abspielen)
        else Box(Modifier.size(60.dp).antippen(form = CircleShape, onClick = abspielen).background(Farbe.akzent), contentAlignment = Alignment.Center) {
            Icon(Symbole.Abspielen, "Abspielen", tint = Farbe.aufAkzent, modifier = Modifier.size(32.dp))
        }
    }
}

// Herunterladen-Knopf für eine Liste von Titeln
@Composable
private fun LadenKnopf(liste: List<Stueck>, k: Katalog) {
    val c = LocalContext.current
    val alle = MusikLaden.alleGeladen(k, liste)
    val laeuft = liste.any { it.pfad in MusikLaden.warteschlange }
    when {
        laeuft -> Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { Kreisel(22.dp) }
        alle -> RundKnopf(Symbole.OfflineVoll, "Heruntergeladen – tippen zum Entfernen", farbe = Farbe.gruen) { MusikLaden.entfernen(c, liste) }
        else -> RundKnopf(Symbole.Herunterladen, "Herunterladen", farbe = Farbe.leise) { MusikLaden.herunterladen(c, liste) }
    }
}

// Kopf der Detailseiten: Zurück, Menü, großes Cover, Titel, Untertitel
@Composable
private fun DetailKopf(zurueck: () -> Unit, menue: (() -> Unit)?, cover: @Composable () -> Unit, titel: String, unter: String?, unterKlick: (() -> Unit)?, info: String) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            RundKnopf(Symbole.Zurueck, "Zurück", hintergrund = Farbe.flaeche, onClick = zurueck)
            Spacer(Modifier.weight(1f))
            menue?.let { RundKnopf(Symbole.Mehr, "Mehr", onClick = it) }
        }
        Box(Modifier.padding(top = 4.dp).shadow(18.dp, RoundedCornerShape(20.dp))) { cover() }
        Text(titel, style = Schrift.anzeige.copy(fontSize = 24.sp, lineHeight = 30.sp), color = Farbe.text, textAlign = TextAlign.Center,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp))
        unter?.let {
            Text(it, style = Schrift.zeile.copy(fontWeight = FontWeight.SemiBold), color = if (unterKlick != null) Farbe.akzent else Farbe.leise, textAlign = TextAlign.Center,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp).then(if (unterKlick != null) Modifier.antippen(form = CircleShape, onClick = unterKlick) else Modifier).padding(horizontal = 10.dp, vertical = 2.dp))
        }
        Text(info, style = Schrift.klein, color = Farbe.leise, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun KeinKatalog(zurueck: (() -> Unit)?) {
    Column(Modifier.fillMaxSize()) {
        if (zurueck != null) Kopfzeile("Musik", null, zurueck)
        Leer(Symbole.Bibliothek, "Nicht gefunden", "Der Musikkatalog hat sich geändert. Bitte zurückgehen.")
    }
}

// ── Menüs ──
@Composable
fun TitelBlatt(s: Stueck, oeffnen: (Seite) -> Unit, schliessen: () -> Unit, playlist: Playlist? = null, index: Int = -1) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val k = Musik.katalog.value ?: return
    var zuPlaylist by remember { mutableStateOf(false) }
    if (zuPlaylist) { ZuPlaylistBlatt(listOf(s)) { zuPlaylist = false; schliessen() }; return }
    Blatt(schliessen) {
        BlattKopf(s.titel, s.kuenstlerName + (k.albumVon(s)?.let { " · ${it.name}" } ?: "")) { Cover(k.coverVon(s), s.album, Modifier.size(52.dp), 10.dp) }
        val fav = MusikNutzer.istFavorit("t:" + s.pfad)
        BlattPunkt(if (fav) Symbole.HerzVoll else Symbole.Herz, if (fav) "Aus Lieblingssongs entfernen" else "Zu Lieblingssongs", if (fav) Farbe.akzent else Farbe.text) {
            MusikNutzer.favoritUmschalten("t:" + s.pfad); schliessen()
        }
        BlattPunkt(Symbole.AlsNaechstes, "Als Nächstes spielen") { Spieler.alsNaechstes(listOf(s)); schliessen() }
        BlattPunkt(Symbole.Warteschlange, "Zur Warteschlange") { Spieler.anhaengen(listOf(s)); schliessen() }
        BlattPunkt(Symbole.PlaylistNeu, "Zu Playlist hinzufügen") { zuPlaylist = true }
        if (playlist != null && index >= 0) BlattPunkt(Symbole.PlaylistEntfernen, "Aus dieser Playlist entfernen", Farbe.rot) {
            scope.launch { runCatching { Playlisten.speichern(playlist.copy(eintraege = playlist.eintraege.filterIndexed { i, _ -> i != index })) }.onFailure { Meldungen.zeigen("Nicht gespeichert: ${it.message}") } }
            schliessen()
        }
        if (MusikLaden.istGeladen(k, s)) BlattPunkt(Symbole.Offline, "Download entfernen") { MusikLaden.entfernen(c, listOf(s)); schliessen() }
        else BlattPunkt(Symbole.Herunterladen, "Herunterladen") { MusikLaden.herunterladen(c, listOf(s)); schliessen() }
        k.albumVon(s)?.let { a -> BlattPunkt(Symbole.AlbumSymbol, "Zum Album", unter = a.name) { schliessen(); oeffnen(MusikSeite.AlbumS(a.schluessel)) } }
        if (!s.hoerbuch) BlattPunkt(Symbole.Mikrofon, "Zum Künstler", unter = s.kuenstlerName) { schliessen(); oeffnen(MusikSeite.KuenstlerS(s.kuenstlerName)) }
        val obj = Objekt(k.ordner.repo, k.ordner.repoName, s.pfad, false)
        BlattPunkt(Symbole.Verschieben, "Verschieben nach …") { schliessen(); DateiAktionen.zielWahl.value = DateiAktionen.ZielAuftrag(listOf(obj), true) }
        BlattPunkt(Symbole.Kopieren, "Kopieren nach …") { schliessen(); DateiAktionen.zielWahl.value = DateiAktionen.ZielAuftrag(listOf(obj), false) }
        BlattPunkt(Symbole.OrdnerOffen, "Im Ordner zeigen", unter = ortText(k.ordner.repoName, s.ordner)) { schliessen(); Auftraege.imOrdnerZeigen(k.ordner.repo, s.pfad) }
        BlattPunkt(Symbole.Teilen, "Datei senden", unter = "Mail, Messenger …") { schliessen(); DateiAktionen.teilen(c, listOf(obj)) }
    }
}

@Composable
fun ZuPlaylistBlatt(stuecke: List<Stueck>, schliessen: () -> Unit) {
    val scope = rememberCoroutineScope()
    var neu by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    val k = Musik.katalog.value
    if (neu) {
        Fenster({ neu = false; schliessen() }, "Neue Playlist", Symbole.PlaylistNeu) {
            Feld(name, { name = it }, "Name der Playlist", aktion = ImeAction.Done, autofokus = true)
            FensterKnoepfe {
                Knopf("Abbrechen", art = KnopfArt.TEXT) { neu = false; schliessen() }
                Knopf("Anlegen", art = KnopfArt.HAUPT, aktiv = name.isNotBlank()) {
                    scope.launch {
                        runCatching { Playlisten.neu(name, stuecke) }
                            .onSuccess { Meldungen.zeigen("Playlist „${it.name}“ angelegt") }.onFailure { Meldungen.zeigen("Nicht angelegt: ${it.message}") }
                    }
                    neu = false; schliessen()
                }
            }
        }
        return
    }
    Blatt(schliessen) {
        Text("Zu Playlist hinzufügen", style = Schrift.titel, color = Farbe.text, modifier = Modifier.padding(start = 24.dp, bottom = 8.dp))
        BlattPunkt(Symbole.Plus, "Neue Playlist", Farbe.akzent) { neu = true }
        Musik.playlisten.forEach { p ->
            Row(Modifier.fillMaxWidth().antippen(federn = false) {
                scope.launch {
                    runCatching { Playlisten.hinzufuegen(p, stuecke) }
                        .onSuccess { Meldungen.zeigen("Zu „${p.name}“ hinzugefügt") }.onFailure { Meldungen.zeigen("Nicht gespeichert: ${it.message}") }
                }
                schliessen()
            }.padding(horizontal = 24.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Collage(k?.let { kk -> p.eintraege.mapNotNull { kk.nachPfad[it]?.let { s -> kk.coverVon(s) } } } ?: emptyList(), p.name, Modifier.size(44.dp), 8.dp)
                Column(Modifier.weight(1f)) {
                    Text(p.name, style = Schrift.zeile, color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${p.eintraege.size} Titel", style = Schrift.klein, color = Farbe.leise)
                }
            }
        }
    }
}

@Composable
private fun ListenBlatt(titel: String, stuecke: List<Stueck>, kennung: String?, oeffnen: (Seite) -> Unit, schliessen: () -> Unit,
                        zusatz: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {}) {
    var zuPlaylist by remember { mutableStateOf(false) }
    if (zuPlaylist) { ZuPlaylistBlatt(stuecke) { zuPlaylist = false; schliessen() }; return }
    Blatt(schliessen) {
        BlattKopf(titel, "${stuecke.size} Titel") { Cover(kennung, titel, Modifier.size(52.dp), 10.dp) }
        BlattPunkt(Symbole.AlsNaechstes, "Als Nächstes spielen") { Spieler.alsNaechstes(stuecke); schliessen() }
        BlattPunkt(Symbole.Warteschlange, "Zur Warteschlange") { Spieler.anhaengen(stuecke); schliessen() }
        BlattPunkt(Symbole.PlaylistNeu, "Zu Playlist hinzufügen") { zuPlaylist = true }
        zusatz()
    }
}

// ── Musik-Start ──
@Composable
fun MusikStart(oeffnen: (Seite) -> Unit) {
    val c = LocalContext.current
    val o = Musik.ordner.value
    val k = Musik.katalog.value
    LaunchedEffect(o?.schluessel) { if (o != null) { MusikNutzer.laden(o); Einlesen.beiBedarf(c) } }
    if (o == null) {
        Column(Modifier.fillMaxSize()) {
            GrossKopf("Musik", obenLeiste = false)
            Leer(Symbole.Bibliothek, "Deine Musik, wie ein Streamingdienst",
                "Wähle den Ordner in deiner Cloud, in dem Musik, Hörbücher und Hörspiele liegen. Die App liest Titel, Alben und Cover daraus.") {
                Knopf("Musikordner wählen", art = KnopfArt.HAUPT, symbol = Symbole.OrdnerOffen) { oeffnen(MusikSeite.OrdnerWahl(null, "", "/")) }
            }
        }
        return
    }
    val mixe by produceState(emptyList<Mix>(), k, MusikNutzer.verlauf.size / 10, MusikNutzer.favoriten.size) {
        value = k?.let { kk -> withContext(Dispatchers.Default) { Vorschlaege.mixe(kk) } } ?: emptyList()
    }
    Aktualisieren({ Pruefen.musik(c, sofort = true); Pruefen.warten { Einlesen.laeuft } }) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "kopf") {
            Column {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Musik", style = Schrift.anzeige.copy(fontSize = 32.sp), color = Farbe.text, modifier = Modifier.weight(1f))
                    RundKnopf(Symbole.Einstellungen, "Musik-Einstellungen") { oeffnen(MusikSeite.Einstellungen) }
                    Spacer(Modifier.width(4.dp))
                    KontoKnopf(oeffnen)
                }
                Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp).fillMaxWidth().height(54.dp)
                    .then(if (Thema.dunkel) Modifier else Modifier.shadow(10.dp, CircleShape, ambientColor = Color(0x22141420), spotColor = Color(0x22141420)))
                    .antippen(form = CircleShape, federn = false) { oeffnen(MusikSeite.Suche) }.background(Farbe.flaeche).padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Symbole.Suchen, null, tint = Farbe.leise)
                    Text("Titel, Künstler, Alben …", style = Schrift.text.copy(fontSize = 16.sp), color = Farbe.leise)
                }
                Musik.einlesen.value?.let { t -> Box(Modifier.padding(top = 6.dp)) { HintergrundZeile(t, Musik.fortschritt.value) } }
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Chip("Playlists", symbol = Symbole.Warteschlange, hintergrund = Farbe.flaeche) { oeffnen(MusikSeite.Liste("playlists")) } }
                    item { Chip("Lieblingssongs", symbol = Symbole.Herz, hintergrund = Farbe.flaeche) { oeffnen(MusikSeite.Liste("favoriten")) } }
                    item { Chip("Alben", symbol = Symbole.AlbumSymbol, hintergrund = Farbe.flaeche) { oeffnen(MusikSeite.Liste("alben")) } }
                    item { Chip("Künstler", symbol = Symbole.Mikrofon, hintergrund = Farbe.flaeche) { oeffnen(MusikSeite.Liste("kuenstler")) } }
                    item { Chip("Genres", symbol = Symbole.Genre, hintergrund = Farbe.flaeche) { oeffnen(MusikSeite.Liste("genres")) } }
                    if (k?.hoerbuecher?.isNotEmpty() == true) item { Chip("Hörbücher", symbol = Symbole.Hoerbuch, hintergrund = Farbe.flaeche) { oeffnen(MusikSeite.Liste("hoerbuecher")) } }
                    item { Chip("Alle Titel", symbol = Symbole.MusikVoll, hintergrund = Farbe.flaeche) { oeffnen(MusikSeite.Liste("titel")) } }
                    if (MusikLaden.geladen.isNotEmpty()) item { Chip("Downloads", symbol = Symbole.OfflineFertig, hintergrund = Farbe.flaeche) { oeffnen(MusikSeite.Liste("downloads")) } }
                }
            }
        }
        if (k == null || k.stuecke.isEmpty()) {
            item(key = "leer") {
                if (Musik.einlesen.value != null || Einlesen.laeuft) LadeZeilen(4)
                else Box(Modifier.padding(top = 24.dp)) {
                    Leer(Symbole.MusikVoll, "Noch keine Musik gefunden", "Im Ordner „${o.name}“ liegen keine Musikdateien (mp3, m4a, flac, ogg …).") {
                        Knopf("Neu einlesen", symbol = Symbole.Abgleichen) { Einlesen.starten(c) }
                    }
                }
            }
            return@LazyColumn
        }
        // Weiterhören
        val zuletzt = MusikNutzer.zuletzt.toList()
        if (zuletzt.isNotEmpty()) item(key = "weiter") {
            Reihe("Weiterhören") {
                items(zuletzt.take(12), key = { it.typ + it.id }) { z ->
                    when (z.typ) {
                        "album" -> k.albumNach[z.id]?.let { a ->
                            val pos = if (a.hoerbuch) MusikNutzer.positionen[a.schluessel] else null
                            val anteil = pos?.let { p -> (a.stuecke.indexOfFirst { it.pfad == p.pfad } + 1f) / a.stuecke.size }
                            KachelKarte(k.coverVon(a.schluessel), a.name, a.kuenstler, fortschritt = anteil) { oeffnen(MusikSeite.AlbumS(a.schluessel)) }
                        }
                        "playlist" -> Musik.playlisten.firstOrNull { "${it.repo}|${it.pfad}" == z.id }?.let { p ->
                            KachelKarte(null, p.name, "Playlist", collage = p.eintraege.mapNotNull { k.nachPfad[it]?.let { s -> k.coverVon(s) } }) { oeffnen(MusikSeite.PlaylistS(p.repo, p.pfad)) }
                        }
                        "kuenstler" -> k.kuenstlerNach[norm(z.id)]?.let { ku -> KachelKarte(k.bildVon(ku), ku.name, "Künstler", kreis = true) { oeffnen(MusikSeite.KuenstlerS(ku.name)) } }
                        "genre" -> KachelKarte(null, z.name, "Genre") { oeffnen(MusikSeite.GenreS(z.id)) }
                        "mix" -> KachelKarte(null, z.name, "Für dich", collage = mixe.firstOrNull { it.id == z.id }?.cover(k)) { oeffnen(MusikSeite.MixS(z.id)) }
                        "favoriten" -> KachelKarte(null, "Lieblingssongs", "Playlist") { oeffnen(MusikSeite.Liste("favoriten")) }
                    }
                }
            }
        }
        // Für dich
        if (mixe.isNotEmpty()) item(key = "mixe") {
            Reihe("Für dich") {
                items(mixe, key = { it.id }) { m -> MixKarte(m, k) { oeffnen(MusikSeite.MixS(m.id)) } }
            }
        }
        // Hörbücher mit gemerkter Stelle
        val angefangen = k.hoerbuecher.filter { MusikNutzer.positionen.containsKey(it.schluessel) }
            .sortedByDescending { MusikNutzer.positionen[it.schluessel]?.zeit ?: 0 }
        if (angefangen.isNotEmpty()) item(key = "hoer") {
            Reihe("Hörbücher & Hörspiele", mehr = { oeffnen(MusikSeite.Liste("hoerbuecher")) }) {
                items(angefangen.take(10), key = { it.schluessel }) { a ->
                    val p = MusikNutzer.positionen[a.schluessel]
                    val i = a.stuecke.indexOfFirst { it.pfad == p?.pfad }
                    KachelKarte(k.coverVon(a.schluessel), a.name, if (i >= 0) "Kapitel ${i + 1} von ${a.stuecke.size}" else a.kuenstler,
                        fortschritt = (i + 1f) / a.stuecke.size) { oeffnen(MusikSeite.AlbumS(a.schluessel)) }
                }
            }
        }
        // Neu hinzugefügt
        item(key = "neu") {
            Reihe("Neu hinzugefügt", mehr = { oeffnen(MusikSeite.Liste("neu")) }) {
                items(k.musikAlben.sortedByDescending { it.neu }.take(12), key = { it.schluessel }) { a ->
                    KachelKarte(k.coverVon(a.schluessel), a.name, a.kuenstler) { oeffnen(MusikSeite.AlbumS(a.schluessel)) }
                }
            }
        }
        // Künstler
        if (k.kuenstler.size > 1) item(key = "kuenstler") {
            val zaehler = remember(k, MusikNutzer.verlauf.size / 10) { MusikNutzer.zaehlen() }
            val top = remember(k, zaehler) {
                k.kuenstler.sortedByDescending { ku -> ku.stuecke.sumOf { zaehler[it.pfad] ?: 0 } * 1000 + ku.stuecke.size }.take(12)
            }
            Reihe("Deine Künstler", mehr = { oeffnen(MusikSeite.Liste("kuenstler")) }) {
                items(top, key = { it.name }) { ku -> KachelKarte(k.bildVon(ku), ku.name, "${ku.stuecke.size} Titel", breite = 120.dp, kreis = true) { oeffnen(MusikSeite.KuenstlerS(ku.name)) } }
            }
        }
        // Genres
        if (k.genres.isNotEmpty()) item(key = "genres") {
            Column {
                AbschnittTitel("Genres", Modifier.padding(top = 8.dp)) { Knopf("Alle", art = KnopfArt.TEXT) { oeffnen(MusikSeite.Liste("genres")) } }
                k.genres.take(6).chunked(2).forEach { paar ->
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        paar.forEach { g -> GenreKachel(g, k, Modifier.weight(1f)) { oeffnen(MusikSeite.GenreS(g.name)) } }
                        if (paar.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun MixKarte(m: Mix, k: Katalog, onClick: () -> Unit) {
    val (a, b) = namensFarben(m.titel)
    Column(Modifier.width(160.dp).antippen(form = RoundedCornerShape(18.dp, 18.dp, 6.dp, 6.dp), onClick = onClick)) {
        Box(Modifier.size(160.dp).clip(RoundedCornerShape(18.dp)).background(Brush.linearGradient(listOf(a, b)))) {
            Collage(m.cover(k), m.titel, Modifier.size(110.dp).align(Alignment.Center).shadow(10.dp, RoundedCornerShape(10.dp)), 10.dp)
            Text(m.titel, style = Schrift.zeile.copy(fontWeight = FontWeight.ExtraBold, fontSize = 14.sp), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f))))
                    .padding(start = 10.dp, end = 10.dp, top = 14.dp, bottom = 8.dp))
        }
        Text(m.unter, style = Schrift.mini.copy(fontWeight = FontWeight.Medium), color = Farbe.leise, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp, start = 2.dp, end = 2.dp))
    }
}

@Composable
private fun GenreKachel(g: Genre, k: Katalog, modifier: Modifier, onClick: () -> Unit) {
    val (a, b) = namensFarben(g.name)
    Box(modifier.height(96.dp).antippen(form = RoundedCornerShape(16.dp), onClick = onClick).background(Brush.linearGradient(listOf(a, b)))) {
        Text(g.name, style = Schrift.zeile.copy(fontWeight = FontWeight.ExtraBold, fontSize = 17.sp), color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(14.dp).fillMaxWidth(0.7f))
        val cover = g.alben.firstNotNullOfOrNull { k.coverVon(it.schluessel) }
        if (cover != null) Cover(cover, g.name, Modifier.align(Alignment.BottomEnd).padding(end = 0.dp).size(64.dp).rotate(22f).shadow(8.dp, RoundedCornerShape(8.dp)), 8.dp)
    }
}

// ── Listen (Bibliothek) ──
@Composable
fun MusikListe(art: String, oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val c = LocalContext.current
    val k = Musik.katalog.value ?: return KeinKatalog(zurueck)
    var menue by remember { mutableStateOf<Stueck?>(null) }
    var neuePlaylist by remember { mutableStateOf(false) }
    var sortierung by remember { mutableStateOf("name") }
    when (art) {
        "alben", "neu", "hoerbuecher" -> {
            val alben = when (art) {
                "hoerbuecher" -> k.hoerbuecher
                "neu" -> k.musikAlben.sortedByDescending { it.neu }
                else -> when (sortierung) {
                    "kuenstler" -> k.musikAlben.sortedWith(compareBy({ norm(it.kuenstler) }, { -it.jahr }))
                    "jahr" -> k.musikAlben.sortedByDescending { it.jahr }
                    "neu" -> k.musikAlben.sortedByDescending { it.neu }
                    else -> k.musikAlben
                }
            }
            val ansicht = MedienAnsichten.von("musik-$art", MedienAnsicht.GALERIE)
            val schmal = ansicht != MedienAnsicht.GALERIE
            LazyVerticalGrid(if (schmal) GridCells.Fixed(1) else GridCells.Adaptive(130.dp),
                contentPadding = PaddingValues(start = if (schmal) 0.dp else 16.dp, end = if (schmal) 0.dp else 16.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(if (schmal) 0.dp else 18.dp)) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.padding(horizontal = if (schmal) 16.dp else 0.dp)) {
                        GrossKopf(when (art) { "hoerbuecher" -> "Hörbücher & Hörspiele"; "neu" -> "Neu hinzugefügt"; else -> "Alben" }, unter = "${alben.size}", zurueck = zurueck) {
                            AnsichtKnoepfe("musik-$art", MedienAnsicht.entries, MedienAnsicht.GALERIE)
                        }
                        if (art == "alben") Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("name" to "Name", "kuenstler" to "Künstler", "jahr" to "Jahr", "neu" to "Neu").forEach { (id, t) ->
                                Chip(t, gewaehlt = sortierung == id, hintergrund = Farbe.flaeche) { sortierung = id }
                            }
                        }
                    }
                }
                items(alben, key = { it.schluessel }) { a ->
                    val pos = if (a.hoerbuch) MusikNutzer.positionen[a.schluessel] else null
                    val anteil = pos?.let { p -> (a.stuecke.indexOfFirst { it.pfad == p.pfad } + 1f) / a.stuecke.size }
                    when (ansicht) {
                        MedienAnsicht.GALERIE -> BoxMitBreite { b -> KachelKarte(k.coverVon(a.schluessel), a.name, if (a.jahr > 0 && !a.hoerbuch) "${a.kuenstler} · ${a.jahr}" else a.kuenstler, breite = b, fortschritt = anteil) { oeffnen(MusikSeite.AlbumS(a.schluessel)) } }
                        MedienAnsicht.LISTE -> ListenMedienZeile({ Cover(k.coverVon(a.schluessel), a.name, Modifier.fillMaxSize(), 10.dp) }, a.name,
                            listOfNotNull(a.kuenstler, a.jahr.takeIf { it > 0 }?.toString(), "${a.stuecke.size} Titel").joinToString(" · ")) { oeffnen(MusikSeite.AlbumS(a.schluessel)) }
                        MedienAnsicht.DETAILS -> DetailMedienZeile({ Cover(k.coverVon(a.schluessel), a.name, Modifier.fillMaxSize(), 8.dp) }, a.name, a.kuenstler,
                            listOf((a.jahr.takeIf { it > 0 }?.toString() ?: "–") to 40, "${a.stuecke.size}" to 28, dauerText(a.dauer) to 56)) { oeffnen(MusikSeite.AlbumS(a.schluessel)) }
                    }
                }
            }
        }
        "kuenstler" -> if (MedienAnsichten.von("musik-kuenstler", MedienAnsicht.LISTE) == MedienAnsicht.GALERIE)
            LazyVerticalGrid(GridCells.Adaptive(110.dp), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    GrossKopf("Künstler", unter = "${k.kuenstler.size}", zurueck = zurueck) { AnsichtKnoepfe("musik-kuenstler", listOf(MedienAnsicht.GALERIE, MedienAnsicht.LISTE), MedienAnsicht.LISTE) }
                }
                items(k.kuenstler, key = { it.name }) { ku ->
                    Column(Modifier.antippen(form = RoundedCornerShape(20.dp), federn = false) { oeffnen(MusikSeite.KuenstlerS(ku.name)) },
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Cover(k.bildVon(ku), ku.name, Modifier.fillMaxWidth().aspectRatio(1f), kreis = true)
                        Text(ku.name, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
        else LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            item { GrossKopf("Künstler", unter = "${k.kuenstler.size}", zurueck = zurueck) { AnsichtKnoepfe("musik-kuenstler", listOf(MedienAnsicht.GALERIE, MedienAnsicht.LISTE), MedienAnsicht.LISTE) } }
            items(k.kuenstler, key = { it.name }) { ku ->
                Row(Modifier.fillMaxWidth().antippen(federn = false) { oeffnen(MusikSeite.KuenstlerS(ku.name)) }.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Cover(k.bildVon(ku), ku.name, Modifier.size(56.dp), kreis = true)
                    Column(Modifier.weight(1f)) {
                        Text(ku.name, style = Schrift.zeile, color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(ku.alben.size.takeIf { it > 0 }?.let { if (it == 1) "1 Album" else "$it Alben" }, "${ku.stuecke.size} Titel").joinToString(" · "),
                            style = Schrift.klein, color = Farbe.leise)
                    }
                }
            }
        }
        "genres" -> LazyVerticalGrid(GridCells.Adaptive(160.dp), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) { GrossKopf("Genres", unter = "${k.genres.size}", zurueck = zurueck) }
            items(k.genres, key = { it.name }) { g -> GenreKachel(g, k, Modifier.fillMaxWidth()) { oeffnen(MusikSeite.GenreS(g.name)) } }
        }
        "playlists" -> LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            item { GrossKopf("Playlists", unter = "${Musik.playlisten.size}", zurueck = zurueck) }
            item {
                Row(Modifier.fillMaxWidth().antippen(federn = false) { neuePlaylist = true }.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(Farbe.akzentFlaeche), contentAlignment = Alignment.Center) {
                        Icon(Symbole.Plus, null, tint = Farbe.aufAkzentFlaeche, modifier = Modifier.size(28.dp))
                    }
                    Text("Neue Playlist", style = Schrift.zeile, color = Farbe.text)
                }
            }
            item {
                Row(Modifier.fillMaxWidth().antippen(federn = false) { oeffnen(MusikSeite.Liste("favoriten")) }.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(Brush.linearGradient(listOf(Color(0xFF6E5FFF), Color(0xFFD6409F)))), contentAlignment = Alignment.Center) {
                        Icon(Symbole.HerzVoll, null, tint = Color.White, modifier = Modifier.size(26.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text("Lieblingssongs", style = Schrift.zeile, color = Farbe.text)
                        Text("${MusikNutzer.favoritenTitel(k).size} Titel", style = Schrift.klein, color = Farbe.leise)
                    }
                }
            }
            items(Musik.playlisten.toList(), key = { it.repo + it.pfad }) { p ->
                Row(Modifier.fillMaxWidth().antippen(federn = false) { oeffnen(MusikSeite.PlaylistS(p.repo, p.pfad)) }.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Collage(p.eintraege.mapNotNull { k.nachPfad[it]?.let { s -> k.coverVon(s) } }, p.name, Modifier.size(56.dp), 12.dp)
                    Column(Modifier.weight(1f)) {
                        Text(p.name, style = Schrift.zeile, color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${p.eintraege.size} Titel", style = Schrift.klein, color = Farbe.leise)
                    }
                }
            }
        }
        else -> {
            // Titel-Listen: favoriten, titel, downloads
            val liste = when (art) {
                "favoriten" -> MusikNutzer.favoritenTitel(k)
                "downloads" -> k.stuecke.filter { MusikLaden.istGeladen(k, it) }
                else -> k.stuecke.filter { !it.hoerbuch }.sortedBy { norm(it.titel) }
            }
            val titel = when (art) { "favoriten" -> "Lieblingssongs"; "downloads" -> "Downloads"; else -> "Alle Titel" }
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                item { GrossKopf(titel, unter = "${liste.size} Titel · ${dauerText(liste.sumOf { it.dauer })}", zurueck = zurueck) {
                    AnsichtKnoepfe("musik-titel", listOf(MedienAnsicht.LISTE, MedienAnsicht.DETAILS), MedienAnsicht.LISTE)
                } }
                if (liste.isEmpty()) item {
                    Box(Modifier.padding(top = 24.dp)) {
                        if (art == "favoriten") Leer(Symbole.Herz, "Noch keine Lieblingssongs", "Tippe beim Hören auf das Herz – hier sammeln sich deine Lieblingssongs.")
                        else Leer(Symbole.MusikVoll, "Hier ist noch nichts")
                    }
                } else {
                    item { AbspielLeiste({ Spieler.abspielen(liste, 0, false, kontext = if (art == "favoriten") Triple("favoriten", "favoriten", "Lieblingssongs") else null) },
                        { Spieler.abspielen(liste, 0, true) }, { LadenKnopf(liste, k) }) }
                    val details = MedienAnsichten.von("musik-titel", MedienAnsicht.LISTE) == MedienAnsicht.DETAILS
                    itemsIndexed(liste, key = { _, s -> s.pfad }) { i, s ->
                        val abspielen = { Spieler.abspielen(liste, i, kontext = if (art == "favoriten") Triple("favoriten", "favoriten", "Lieblingssongs") else null) }
                        if (details) DetailMedienZeile({ Cover(k.coverVon(s), s.titel, Modifier.fillMaxSize(), 8.dp) }, s.titel, "${s.kuenstlerName} · ${k.albumVon(s)?.name ?: s.album}",
                            listOf((s.jahr.takeIf { it > 0 }?.toString() ?: "–") to 40, dauerText(s.dauer) to 48)) { abspielen() }
                        else StueckZeile(s, k, onClick = { abspielen() }, onMenue = { menue = s })
                    }
                }
            }
        }
    }
    menue?.let { TitelBlatt(it, oeffnen, { menue = null }) }
    if (neuePlaylist) ZuPlaylistBlatt(emptyList()) { neuePlaylist = false }
}

// Breite der Rasterzelle an die Karte weitergeben
@Composable
private fun BoxMitBreite(inhalt: @Composable (Dp) -> Unit) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) { inhalt(maxWidth) }
}

// ── Album ──
@Composable
fun AlbumSeite(id: String, oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val c = LocalContext.current
    val k = Musik.katalog.value ?: return KeinKatalog(zurueck)
    val a = k.albumNach[id] ?: return KeinKatalog(zurueck)
    var menue by remember { mutableStateOf<Stueck?>(null) }
    var albumMenue by remember { mutableStateOf(false) }
    val kontext = Triple("album", a.schluessel, a.name)
    val pos = if (a.hoerbuch) MusikNutzer.positionen[a.schluessel] else null
    val posIndex = pos?.let { p -> a.stuecke.indexOfFirst { it.pfad == p.pfad } } ?: -1
    val mehrereCds = a.stuecke.map { it.cd }.distinct().size > 1
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            DetailKopf(zurueck, { albumMenue = true }, { Cover(k.coverVon(a.schluessel), a.name, Modifier.size(232.dp), 20.dp) }, a.name,
                a.kuenstler, if (a.hoerbuch || a.kuenstler == "Verschiedene Interpreten") null else ({ oeffnen(MusikSeite.KuenstlerS(a.kuenstler)) }),
                listOfNotNull(if (a.hoerbuch) "Hörbuch" else "Album", a.jahr.takeIf { it > 0 }?.toString(), a.genre.ifEmpty { null },
                    if (a.hoerbuch) "${a.stuecke.size} Kapitel" else "${a.stuecke.size} Titel", dauerText(a.dauer)).joinToString(" · "))
        }
        item {
            AbspielLeiste(
                abspielen = { if (a.hoerbuch) Spieler.hoerbuch(a) else Spieler.abspielen(a.stuecke, 0, false, kontext = kontext) },
                zufall = if (a.hoerbuch) null else ({ Spieler.abspielen(a.stuecke, 0, true, kontext = kontext) }),
                links = {
                    val fav = MusikNutzer.istFavorit("a:" + a.schluessel)
                    RundKnopf(if (fav) Symbole.HerzVoll else Symbole.Herz, if (fav) "Aus Favoriten" else "Album merken", farbe = if (fav) Farbe.akzent else Farbe.leise) {
                        MusikNutzer.favoritUmschalten("a:" + a.schluessel)
                    }
                    LadenKnopf(a.stuecke, k)
                },
                abspielText = if (a.hoerbuch) (if (posIndex >= 0) "Weiterhören" else "Anhören") else null,
            )
        }
        if (posIndex >= 0 && pos != null) item {
            Text("Weiter bei Kapitel ${posIndex + 1}, ${zeitText(pos.ms)}", style = Schrift.klein, color = Farbe.akzent, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        }
        itemsIndexed(a.stuecke, key = { _, s -> s.pfad }) { i, s ->
            if (mehrereCds && (i == 0 || a.stuecke[i - 1].cd != s.cd)) Text("CD ${s.cd.coerceAtLeast(1)}", style = Schrift.mini, color = Farbe.leise,
                modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 4.dp))
            StueckZeile(s, k, nummer = if (a.hoerbuch) i + 1 else s.nr.takeIf { it > 0 } ?: (i + 1), mitCover = false,
                onClick = { if (a.hoerbuch) Spieler.abspielen(a.stuecke, i, false, if (i == posIndex) pos?.ms ?: 0 else 0, kontext) else Spieler.abspielen(a.stuecke, i, false, kontext = kontext) },
                onMenue = { menue = s })
        }
        item(key = "infos") { AlbumInfosKnopf(a, oeffnen) }
    }
    var infos by remember { mutableStateOf(false) }
    menue?.let { TitelBlatt(it, oeffnen, { menue = null }) }
    if (infos) AlbumInfosBlatt(a, oeffnen) { infos = false }
    if (albumMenue) ListenBlatt(a.name, a.stuecke, k.coverVon(a.schluessel), oeffnen, { albumMenue = false }) {
        BlattPunkt(Symbole.Bearbeiten, "Infos bearbeiten", unter = "Suchen in MusicBrainz oder selbst eintragen") { albumMenue = false; infos = true }
        if (!a.hoerbuch && a.kuenstler != "Verschiedene Interpreten") BlattPunkt(Symbole.Mikrofon, "Zum Künstler", unter = a.kuenstler) {
            albumMenue = false; oeffnen(MusikSeite.KuenstlerS(a.kuenstler))
        }
        if (MusikLaden.alleGeladen(k, a.stuecke)) BlattPunkt(Symbole.Offline, "Downloads entfernen") { MusikLaden.entfernen(c, a.stuecke); albumMenue = false }
        else BlattPunkt(Symbole.Herunterladen, "Album herunterladen") { MusikLaden.herunterladen(c, a.stuecke); albumMenue = false }
        // Album verschieben/kopieren: eigener Albumordner als Ganzes (mit Cover), sonst die einzelnen Titel
        val eigenerOrdner = a.ordner.trimEnd('/') != k.ordner.pfad.trimEnd('/') && a.stuecke.all { it.ordner.startsWith(a.ordner.trimEnd('/')) }
        val objekte = if (eigenerOrdner) listOf(Objekt(k.ordner.repo, k.ordner.repoName, a.ordner, true)) else a.stuecke.map { Objekt(k.ordner.repo, k.ordner.repoName, it.pfad, false) }
        BlattPunkt(Symbole.Verschieben, "Album verschieben nach …", unter = if (eigenerOrdner) "Der ganze Albumordner" else "${a.stuecke.size} Titel") {
            albumMenue = false; DateiAktionen.zielWahl.value = DateiAktionen.ZielAuftrag(objekte, true)
        }
        BlattPunkt(Symbole.Kopieren, "Album kopieren nach …") { albumMenue = false; DateiAktionen.zielWahl.value = DateiAktionen.ZielAuftrag(objekte, false) }
        BlattPunkt(Symbole.OrdnerOffen, "Im Ordner zeigen", unter = ortText(k.ordner.repoName, a.ordner)) {
            albumMenue = false
            if (eigenerOrdner) Auftraege.imOrdnerZeigen(k.ordner.repo, a.ordner) else Auftraege.imOrdnerZeigen(k.ordner.repo, a.stuecke.first().pfad)
        }
    }
}

// ── Künstler ──
@Composable
fun KuenstlerSeite(name: String, oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val k = Musik.katalog.value ?: return KeinKatalog(zurueck)
    val ku = k.kuenstlerNach[norm(name)] ?: return KeinKatalog(zurueck)
    var menue by remember { mutableStateOf<Stueck?>(null) }
    val zaehler = remember(k) { MusikNutzer.zaehlen() }
    val beliebt = remember(ku, zaehler) {
        val gehoert = ku.stuecke.filter { (zaehler[it.pfad] ?: 0) > 0 }.sortedByDescending { zaehler[it.pfad] ?: 0 }
        (gehoert + ku.stuecke.filter { it !in gehoert }).take(5)
    }
    val kontext = Triple("kuenstler", ku.name, ku.name)
    var infos by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            DetailKopf(zurueck, { infos = true }, {
                Box(Modifier.antippen(form = CircleShape, federn = false) { infos = true }) { Cover(k.bildVon(ku), ku.name, Modifier.size(200.dp), kreis = true) }
            }, ku.name, null, null,
                listOfNotNull(ku.alben.size.takeIf { it > 0 }?.let { if (it == 1) "1 Album" else "$it Alben" }, "${ku.stuecke.size} Titel").joinToString(" · "))
        }
        item { AbspielLeiste({ Spieler.abspielen(ku.stuecke, 0, false, kontext = kontext) }, { Spieler.abspielen(ku.stuecke, 0, true, kontext = kontext) }, { LadenKnopf(ku.stuecke, k) }) }
        item { AbschnittTitel("Beliebt") }
        itemsIndexed(beliebt, key = { _, s -> "b" + s.pfad }) { i, s ->
            StueckZeile(s, k, onClick = { Spieler.abspielen(beliebt, i, kontext = kontext) }, onMenue = { menue = s })
        }
        if (ku.alben.isNotEmpty()) item {
            Reihe("Alben") {
                items(ku.alben, key = { it.schluessel }) { a -> KachelKarte(k.coverVon(a.schluessel), a.name, a.jahr.takeIf { it > 0 }?.toString() ?: "Album") { oeffnen(MusikSeite.AlbumS(a.schluessel)) } }
            }
        }
        val weitere = ku.stuecke.filter { s -> ku.alben.none { a -> a.schluessel == s.albumSchluessel } }
        if (weitere.isNotEmpty()) {
            item { AbschnittTitel("Auch dabei") }
            itemsIndexed(weitere, key = { _, s -> "w" + s.pfad }) { i, s -> StueckZeile(s, k, onClick = { Spieler.abspielen(weitere, i, kontext = kontext) }, onMenue = { menue = s }) }
        }
    }
    menue?.let { TitelBlatt(it, oeffnen, { menue = null }) }
    if (infos) KuenstlerInfosBlatt(ku, oeffnen, umbenannt = { neu -> zurueck(); if (neu.isNotEmpty()) oeffnen(MusikSeite.KuenstlerS(neu)) }) { infos = false }
}

// ── Genre ──
@Composable
fun GenreSeite(name: String, oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val k = Musik.katalog.value ?: return KeinKatalog(zurueck)
    val g = k.genreNach[norm(name)] ?: return KeinKatalog(zurueck)
    var menue by remember { mutableStateOf<Stueck?>(null) }
    val (fa, fb) = namensFarben(g.name)
    val kontext = Triple("genre", g.name, g.name)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Box(Modifier.fillMaxWidth().height(200.dp).background(Brush.verticalGradient(listOf(fa, fb.dunkler(0.2f), Farbe.grund)))) {
                RundKnopf(Symbole.Zurueck, "Zurück", Modifier.padding(8.dp), hintergrund = Color.Black.copy(alpha = 0.25f), farbe = Color.White, onClick = zurueck)
                Column(Modifier.align(Alignment.BottomStart).padding(20.dp)) {
                    Text("Genre", style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = Color.White.copy(alpha = 0.85f))
                    Text(g.name, style = Schrift.anzeige.copy(fontSize = 36.sp, lineHeight = 40.sp), color = Color.White)
                    Text("${g.alben.size} Alben · ${g.stuecke.size} Titel", style = Schrift.klein, color = Color.White.copy(alpha = 0.85f))
                }
            }
        }
        item { AbspielLeiste({ Spieler.abspielen(g.stuecke, 0, true, kontext = kontext) }, null, abspielText = "Zufällig abspielen") }
        if (g.alben.isNotEmpty()) item {
            Reihe("Alben") { items(g.alben, key = { it.schluessel }) { a -> KachelKarte(k.coverVon(a.schluessel), a.name, a.kuenstler) { oeffnen(MusikSeite.AlbumS(a.schluessel)) } } }
        }
        item { AbschnittTitel("Titel") }
        val titel = g.stuecke.take(100)
        itemsIndexed(titel, key = { _, s -> s.pfad }) { i, s -> StueckZeile(s, k, onClick = { Spieler.abspielen(titel, i, kontext = kontext) }, onMenue = { menue = s }) }
    }
    menue?.let { TitelBlatt(it, oeffnen, { menue = null }) }
}

// ── Playlist ──
@Composable
fun PlaylistSeite(repo: String, pfad: String, oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val scope = rememberCoroutineScope()
    val k = Musik.katalog.value ?: return KeinKatalog(zurueck)
    val p = Musik.playlisten.firstOrNull { it.repo == repo && it.pfad == pfad } ?: return KeinKatalog(zurueck)
    var menue by remember { mutableStateOf<Pair<Stueck, Int>?>(null) }
    var listenMenue by remember { mutableStateOf(false) }
    var umbenennen by remember { mutableStateOf(false) }
    var loeschen by remember { mutableStateOf(false) }
    var neuerName by remember(p.name) { mutableStateOf(p.name) }
    val reihe = remember(p) { androidx.compose.runtime.mutableStateListOf<String>().apply { addAll(p.eintraege) } }
    val stuecke = reihe.mapNotNull { k.nachPfad[it] }
    val kontext = Triple("playlist", "${p.repo}|${p.pfad}", p.name)
    val zustand = rememberLazyListState()
    val vorne = 2   // Kopf + Leiste stehen vor den Titeln
    val zieh = remember(zustand) {
        ZiehZustand(zustand, { von, nach ->
            val a = von - vorne; val b = nach - vorne
            if (a in reihe.indices && b in reihe.indices) reihe.add(b, reihe.removeAt(a))
        }) { _, _ -> scope.launch { runCatching { Playlisten.speichern(p.copy(eintraege = reihe.toList())) }.onFailure { Meldungen.zeigen("Nicht gespeichert: ${it.message}") } } }
    }
    LazyColumn(Modifier.fillMaxSize(), state = zustand, contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            DetailKopf(zurueck, { listenMenue = true }, { Collage(stuecke.mapNotNull { k.coverVon(it) }, p.name, Modifier.size(220.dp), 20.dp) }, p.name, "Playlist", null,
                "${stuecke.size} Titel · ${dauerText(stuecke.sumOf { it.dauer })}")
        }
        item { AbspielLeiste({ Spieler.abspielen(stuecke, 0, false, kontext = kontext) }, { Spieler.abspielen(stuecke, 0, true, kontext = kontext) }, { LadenKnopf(stuecke, k) }) }
        if (stuecke.isEmpty()) item { Hinweis("Noch leer. Füge Titel über ⋮ → „Zu Playlist hinzufügen“ hinzu.") }
        itemsIndexed(reihe.toList(), key = { i, x -> "$i:$x" }) { i, x ->
            val s = k.nachPfad[x] ?: return@itemsIndexed
            Box(Modifier.ziehZeile(zieh, i + vorne).background(if (zieh.gezogen == i + vorne) Farbe.flaeche else Color.Transparent)) {
                StueckZeile(s, k, griff = Modifier.ziehGriff(zieh, i + vorne),
                    onClick = { Spieler.abspielen(stuecke, stuecke.indexOf(s).coerceAtLeast(0), kontext = kontext) }, onMenue = { menue = s to i })
            }
        }
    }
    menue?.let { (s, i) -> TitelBlatt(s, oeffnen, { menue = null }, p.copy(eintraege = reihe.toList()), i) }
    if (listenMenue) ListenBlatt(p.name, stuecke, null, oeffnen, { listenMenue = false }) {
        BlattPunkt(Symbole.Bearbeiten, "Umbenennen") { listenMenue = false; umbenennen = true }
        BlattPunkt(Symbole.Loeschen, "Playlist löschen", Farbe.rot) { listenMenue = false; loeschen = true }
    }
    if (umbenennen) Fenster({ umbenennen = false }, "Playlist umbenennen", Symbole.Bearbeiten) {
        Feld(neuerName, { neuerName = it }, "Name", aktion = ImeAction.Done, autofokus = true)
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT) { umbenennen = false }
            Knopf("Speichern", art = KnopfArt.HAUPT, aktiv = neuerName.isNotBlank() && neuerName != p.name) {
                umbenennen = false
                scope.launch {
                    runCatching { Playlisten.umbenennen(p, neuerName) }.onSuccess { zurueck(); oeffnen(MusikSeite.PlaylistS(it.repo, it.pfad)) }
                        .onFailure { Meldungen.zeigen("Nicht umbenannt: ${it.message}") }
                }
            }
        }
    }
    if (loeschen) Fenster({ loeschen = false }, "Playlist löschen?", Symbole.Loeschen, "„${p.name}“ wird gelöscht. Die Musik selbst bleibt erhalten.") {
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT) { loeschen = false }
            Knopf("Löschen", art = KnopfArt.GEFAHR) {
                loeschen = false
                scope.launch { runCatching { Playlisten.loeschen(p) }.onSuccess { zurueck() }.onFailure { Meldungen.zeigen("Nicht gelöscht: ${it.message}") } }
            }
        }
    }
}

// ── Mix (Für dich) ──
@Composable
fun MixSeite(id: String, oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val k = Musik.katalog.value ?: return KeinKatalog(zurueck)
    val m = remember(k, id) { Vorschlaege.mix(k, id) } ?: return KeinKatalog(zurueck)
    var menue by remember { mutableStateOf<Stueck?>(null) }
    val kontext = Triple("mix", m.id, m.titel)
    val (fa, fb) = namensFarben(m.titel)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            DetailKopf(zurueck, null, {
                Box(Modifier.size(220.dp).clip(RoundedCornerShape(20.dp)).background(Brush.linearGradient(listOf(fa, fb))), contentAlignment = Alignment.Center) {
                    Collage(m.cover(k), m.titel, Modifier.size(150.dp), 12.dp)
                }
            }, m.titel, "Für dich", null, "${m.stuecke.size} Titel · ${m.unter}")
        }
        item { AbspielLeiste({ Spieler.abspielen(m.stuecke, 0, false, kontext = kontext) }, { Spieler.abspielen(m.stuecke, 0, true, kontext = kontext) }) }
        itemsIndexed(m.stuecke, key = { _, s -> s.pfad }) { i, s -> StueckZeile(s, k, onClick = { Spieler.abspielen(m.stuecke, i, kontext = kontext) }, onMenue = { menue = s }) }
    }
    menue?.let { TitelBlatt(it, oeffnen, { menue = null }) }
}

// ── Suche ──
@Composable
fun MusikSuche(oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val k = Musik.katalog.value ?: return KeinKatalog(zurueck)
    var frage by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var menue by remember { mutableStateOf<Stueck?>(null) }
    val fokus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { fokus.requestFocus() } }
    val ergebnis by produceState<Suchergebnis?>(null, frage, k, Musik.playlisten.size) {
        value = if (frage.isBlank()) null else withContext(Dispatchers.Default) { k.suchen(frage, Musik.playlisten.toList()) }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            RundKnopf(Symbole.Zurueck, "Zurück", onClick = zurueck)
            Feld(frage, { frage = it }, "Titel, Künstler, Alben …", Modifier.padding(start = 4.dp).focusRequester(fokus), symbol = Symbole.Suchen,
                hintergrund = Farbe.flaeche, form = CircleShape, aktion = ImeAction.Search)
        }
        val e = ergebnis
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (frage.isBlank()) {
                item { AbschnittTitel("Genres entdecken") }
                k.genres.chunked(2).forEach { paar ->
                    item(key = "g" + paar.first().name) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            paar.forEach { g -> GenreKachel(g, k, Modifier.weight(1f)) { oeffnen(MusikSeite.GenreS(g.name)) } }
                            if (paar.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            } else if (e == null) {
                item { LadeZeilen(3) }
            } else if (e.leer) {
                item { Box(Modifier.padding(top = 32.dp)) { Leer(Symbole.NichtsGefunden, "Nichts gefunden", "Für „$frage“ gibt es keine Titel, Alben oder Künstler.") } }
            } else {
                if (e.kuenstler.isNotEmpty()) item {
                    Reihe("Künstler") { items(e.kuenstler.take(12), key = { it.name }) { ku -> KachelKarte(k.bildVon(ku), ku.name, "Künstler", breite = 110.dp, kreis = true) { oeffnen(MusikSeite.KuenstlerS(ku.name)) } } }
                }
                if (e.stuecke.isNotEmpty()) {
                    item { AbschnittTitel("Titel") }
                    val titel = e.stuecke.take(10)
                    itemsIndexed(titel, key = { _, s -> "t" + s.pfad }) { i, s -> StueckZeile(s, k, onClick = { Spieler.abspielen(titel, i) }, onMenue = { menue = s }) }
                }
                if (e.alben.isNotEmpty()) item {
                    Reihe("Alben") { items(e.alben.take(12), key = { it.schluessel }) { a -> KachelKarte(k.coverVon(a.schluessel), a.name, a.kuenstler) { oeffnen(MusikSeite.AlbumS(a.schluessel)) } } }
                }
                if (e.playlisten.isNotEmpty()) item {
                    Reihe("Playlists") {
                        items(e.playlisten, key = { it.repo + it.pfad }) { p ->
                            KachelKarte(null, p.name, "${p.eintraege.size} Titel", collage = p.eintraege.mapNotNull { k.nachPfad[it]?.let { s -> k.coverVon(s) } }) { oeffnen(MusikSeite.PlaylistS(p.repo, p.pfad)) }
                        }
                    }
                }
                if (e.genres.isNotEmpty()) item {
                    Column {
                        AbschnittTitel("Genres")
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(e.genres) { g -> Chip(g.name, symbol = Symbole.Genre, hintergrund = Farbe.flaeche) { oeffnen(MusikSeite.GenreS(g.name)) } }
                        }
                    }
                }
            }
        }
    }
    menue?.let { TitelBlatt(it, oeffnen, { menue = null }) }
}

// ── Einstellungen ──
@Composable
fun MusikEinstellungen(oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val c = LocalContext.current
    val o = Musik.ordner.value
    val k = Musik.katalog.value
    var netz by remember { mutableStateOf(MusikNetz.erlaubt) }
    var cacheMb by remember { mutableStateOf(Musik.cacheMb()) }
    var eq by remember { mutableStateOf(false) }
    var neuZaehlen by remember { mutableStateOf(0) }
    val zwischen by produceState(-1L, neuZaehlen) { value = withContext(Dispatchers.IO) { MusikCache.belegtZwischen(c) } }
    val dauerhaft by produceState(-1L, neuZaehlen, MusikLaden.geladen.size) { value = withContext(Dispatchers.IO) { MusikCache.belegtDauerhaft(c) } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { GrossKopf("Musik-Einstellungen", zurueck = zurueck) }
        // Kindermodus: welche Ordner (oberste Ebene im Musikordner) Kinder hören dürfen
        if (k != null && o != null) item {
            val teile = remember(k) { k.alben.map { kinderTeil(it.ordner, o.pfad) }.filter { it.isNotEmpty() }.distinct().sorted() }
            Karte {
                Text("Musik im Kindermodus", style = Schrift.abschnitt, color = Farbe.text)
                Text("Diese Ordner erscheinen, wenn der Kindermodus an ist (einschalten unter Videos → Einstellungen → Kinderbereich).", style = Schrift.klein, color = Farbe.leise)
                teile.forEach { t -> Schalter(t, t in Kinder.musikOrdner()) { Kinder.musikOrdnerUmschalten(t) } }
                if (teile.isEmpty()) Text("Keine Unterordner im Musikordner.", style = Schrift.klein, color = Farbe.leise)
            }
        }
        item {
            Karte {
                Text("Musikordner", style = Schrift.abschnitt, color = Farbe.text)
                if (o != null) Text(ortText(o.repoName, o.pfad), style = Schrift.text, color = Farbe.leise)
                else Text("Noch keiner gewählt", style = Schrift.text, color = Farbe.leise)
                Knopf(if (o == null) "Musikordner wählen" else "Anderen Ordner wählen", Modifier.fillMaxWidth(), symbol = Symbole.OrdnerOffen) {
                    oeffnen(MusikSeite.OrdnerWahl(null, "", "/"))
                }
            }
        }
        if (o != null) item {
            Karte {
                Text("Katalog", style = Schrift.abschnitt, color = Farbe.text)
                Text(if (k == null) "Noch nicht eingelesen" else "${k.stuecke.size} Titel · ${k.alben.size} Alben · ${k.kuenstler.size} Künstler" +
                    (if (k.stand > 0) "\nZuletzt eingelesen: ${datumText(k.stand / 1000)}" else ""), style = Schrift.text, color = Farbe.leise)
                Musik.einlesen.value?.let { Text(it, style = Schrift.klein, color = Farbe.akzent) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Knopf("Jetzt einlesen", Modifier.weight(1f), aktiv = !Einlesen.laeuft, symbol = Symbole.Abgleichen) { Einlesen.starten(c) }
                    Knopf("Alles neu", art = KnopfArt.TEXT, aktiv = !Einlesen.laeuft) { Einlesen.starten(c, voll = true) }
                }
                Text("Der Katalog liegt auch im Musikordner unter „.cloud-musik“ – weitere Geräte übernehmen ihn fertig.", style = Schrift.klein, color = Farbe.leise)
            }
        }
        item {
            Karte {
                Text("Aus dem Internet ergänzen", style = Schrift.abschnitt, color = Farbe.text)
                Schalter("Cover, Genres, Künstlerbilder, Songtexte", netz,
                    unter = "Fehlende Angaben aus MusicBrainz, Cover Art Archive, Wikidata und LRCLIB. Gesendet werden nur Künstler-, Album- und Titelnamen.") {
                    netz = it; Musik.einstellungSetzen("netz", it); if (it) MusikNetz.ergaenzenStarten(c)
                }
            }
        }
        item {
            Karte {
                Text("Klang", style = Schrift.abschnitt, color = Farbe.text)
                Knopf("Equalizer", Modifier.fillMaxWidth(), symbol = Symbole.Equalizer) { eq = true }
            }
        }
        item {
            Karte {
                Text("Speicher auf dem Handy", style = Schrift.abschnitt, color = Farbe.text)
                Text("Zwischenspeicher für gehörte Titel: ${if (zwischen >= 0) groesseText(zwischen) else "–"} von ${groesseText(cacheMb * 1024 * 1024)}",
                    style = Schrift.text, color = Farbe.leise)
                Segmente(listOf(512L, 1024L, 2048L, 5120L).map { Segment(if (it < 1024) "$it MB" else "${it / 1024} GB", null) },
                    listOf(512L, 1024L, 2048L, 5120L).indexOf(cacheMb).coerceAtLeast(0), breit = true) { i ->
                    cacheMb = listOf(512L, 1024L, 2048L, 5120L)[i]; Musik.cacheMbSetzen(cacheMb)
                    Meldungen.zeigen("Gilt ab dem nächsten Start der App")
                }
                Knopf("Zwischenspeicher leeren", Modifier.fillMaxWidth(), art = KnopfArt.TEXT) {
                    musikScope.launch { MusikCache.zwischenLeeren(c); neuZaehlen++ }
                }
                Text("Heruntergeladen: ${MusikLaden.geladen.size} Titel · ${if (dauerhaft >= 0) groesseText(dauerhaft) else "–"}", style = Schrift.text, color = Farbe.leise)
                MusikLaden.stand.value?.let { Text(it, style = Schrift.klein, color = Farbe.akzent) }
            }
        }
        item {
            Text("Cover: Cover Art Archive · Daten: MusicBrainz (CC0) · Bilder: Wikimedia Commons · Songtexte: LRCLIB",
                style = Schrift.mini.copy(fontWeight = FontWeight.Medium), color = Farbe.leise, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp))
        }
    }
    if (eq) EqualizerBlatt { eq = false }
}

// ── Musikordner wählen ──
@Composable
fun OrdnerWahl(s: MusikSeite.OrdnerWahl, oeffnen: (Seite) -> Unit, zurueck: () -> Unit, zumAnfang: () -> Unit) {
    val c = LocalContext.current
    // dieselbe Ordnerauswahl wie überall: Clouds → (Bibliotheken) → Ordner – keine gemischte Liste mehr
    val start = s.repo?.let { Ablage(it, s.repoName, s.pfad) } ?: Musik.ordner.value?.let { Ablage(it.repo, it.repoName, it.pfad) } ?: Standardordner.von("musik")
    OrdnerWaehler("Musikordner wählen", start, zurueck, verb = "nehmen") { a ->
        Musik.ordnerSetzen(MusikOrdner(a.repo, a.repoName, a.pfad))
        MusikNutzer.laden(Musik.ordner.value!!)
        Einlesen.starten(c)
        zumAnfang()
    }
}


// Erster Ordner unter dem Musikordner („/Musik/Kinder/Bibi/…“ → „Kinder“)
fun kinderTeil(albumOrdner: String, wurzel: String): String =
    albumOrdner.removePrefix(wurzel.trimEnd('/')).trim('/').substringBefore('/')

// ── Musik im Kindermodus: nur Alben aus den freigegebenen Ordnern; antippen spielt (keine Menüs, keine Einstellungen) ──
@Composable
fun KinderMusik() {
    val k = Musik.katalog.value
    val o = Musik.ordner.value
    val frei = Kinder.musikOrdner()
    val alben = remember(k, frei) { if (k == null || o == null) emptyList() else k.alben.filter { kinderTeil(it.ordner, o.pfad) in frei }.sortedBy { it.name.lowercase() } }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Musik", style = Schrift.anzeige.copy(fontSize = 32.sp), color = Farbe.text, modifier = Modifier.weight(1f))
            KinderSchloss()
        }
        if (alben.isEmpty()) Leer(Symbole.Kind, "Noch keine Musik für Kinder", "Nach dem Beenden des Kindermodus: Musik → Einstellungen → „Musik im Kindermodus“.")
        else androidx.compose.foundation.lazy.grid.LazyVerticalGrid(androidx.compose.foundation.lazy.grid.GridCells.Adaptive(150.dp), Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            items(alben.size) { i ->
                val a = alben[i]
                KachelKarte(k?.coverVon(a.schluessel), a.name, a.kuenstler.takeIf { it.isNotBlank() }, breite = 150.dp) {
                    Spieler.abspielen(a.stuecke, kontext = Triple("album", a.schluessel, a.name)); Spieler.offen.value = true
                }
            }
        }
    }
}
