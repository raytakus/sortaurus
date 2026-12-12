package de.herdenzentrale.cloud

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

// ── Sammlungen: eigene, schön aufbereitete Ansichten auf Cloud-Ordner (Rezepte, Anleitungen, Verträge, Bücher …) ──
// Die Dateien bleiben, wo sie sind. Sortaurus legt nur <Ordner>/.sortaurus/sammlung.json und .sortaurus/bilder/ daneben –
// so sehen alle mit Zugriff auf den Ordner dieselbe Sammlung, und sie wird mit dem Ordner gesichert.

enum class FeldTyp(val titel: String) {
    TEXT("Text"), LANGTEXT("Langer Text"), ZAHL("Zahl"), DATUM("Datum"), DAUER("Dauer in Minuten"), STERNE("Sterne"),
    KATEGORIE("Kategorie"), SCHLAGWORTE("Schlagwörter"), JANEIN("Ja/Nein"), LINK("Link");
    // Mehrere Werte je Eintrag (mit Komma getrennt): Schlagwörter – und seit Runde 8 auch Kategorien
    val mehrfach get() = this == SCHLAGWORTE || this == KATEGORIE

    val symbol: ImageVector get() = when (this) {
        TEXT -> Symbole.Textfeld; LANGTEXT -> Symbole.Notiz; ZAHL -> Symbole.Zahl; DATUM -> Symbole.Kalender
        DAUER -> Symbole.Uhr; STERNE -> Symbole.Stern; KATEGORIE -> Symbole.Kategorie; SCHLAGWORTE -> Symbole.Etikett
        JANEIN -> Symbole.OfflineFertig; LINK -> Symbole.Link
    }
}

data class FeldDef(
    val id: String, val name: String, val typ: FeldTyp,
    val auswahl: List<String> = emptyList(),   // Kategorie/Schlagwörter: Vorschläge
    val erinnern: Boolean = false,             // Datum: rechtzeitig Bescheid geben
    val einheit: String = "",                  // Zahl: „€“, „€/Monat“ …
    val aufKarte: Boolean = false,             // in der Übersicht unter dem Titel zeigen
) {
    fun json(): JSONObject = JSONObject().put("id", id).put("n", name).put("t", typ.name).put("a", JSONArray(auswahl))
        .put("e", erinnern).put("ei", einheit).put("k", aufKarte)

    companion object {
        fun aus(o: JSONObject) = FeldDef(o.getString("id"), o.optString("n"), runCatching { FeldTyp.valueOf(o.optString("t")) }.getOrDefault(FeldTyp.TEXT),
            o.optJSONArray("a")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            o.optBoolean("e"), o.optString("ei"), o.optBoolean("k"))
        fun neueId() = "f" + UUID.randomUUID().toString().take(8)
    }
}

enum class EintragArt(val titel: String, val unter: String) {
    DATEIEN("Jede Datei ein Eintrag", "Rezepte als PDF oder Foto, E-Books …"),
    ORDNER("Jeder Unterordner ein Eintrag", "Gerät mit Anleitung, Rechnung und Garantieschein …"),
}

enum class SammlungsAnsicht { KACHELN, LISTE }

// Ansicht auf dem Handy (gemerkt je Sammlung; Vorgabe aus der Sammlung selbst): Galerie, Miniatur, Liste, Details
enum class SammelSicht(val titel: String) { GALERIE("Galerie"), MINIATUR("Miniatur"), LISTE("Liste"), DETAILS("Details") }

data class SammlungDef(
    val name: String, val vorlage: String, val art: EintragArt, val felder: List<FeldDef>,
    val ansicht: SammlungsAnsicht = SammlungsAnsicht.KACHELN,
    val bildFormat: Float = 1f,                // Breite/Höhe der Kachelbilder: 1 = quadratisch, 0.68 = Buch, 1.5 = quer
    val gruppe: String? = null,                // Feld-ID, nach der gruppiert wird; "ordner" = Unterordner; null = keine Gruppen
    val sortierung: String = "titel",          // "titel", "neu" oder Feld-ID
    val absteigend: Boolean = false,
    val cover: String? = null,                 // eigenes Titelbild der ganzen Sammlung (.sortaurus/bilder/<kennung>.jpg); null = Collage aus den Einträgen
) {
    fun json(): JSONObject = JSONObject().put("name", name).put("vorlage", vorlage).put("art", art.name)
        .put("felder", JSONArray().apply { felder.forEach { put(it.json()) } }).put("ansicht", ansicht.name).put("format", bildFormat.toDouble())
        .put("gruppe", gruppe ?: "").put("sort", sortierung).put("ab", absteigend).apply { cover?.let { put("cover", it) } }

    fun feld(id: String?) = felder.firstOrNull { it.id == id }

    companion object {
        fun aus(o: JSONObject) = SammlungDef(o.optString("name"), o.optString("vorlage"),
            runCatching { EintragArt.valueOf(o.optString("art")) }.getOrDefault(EintragArt.DATEIEN),
            o.optJSONArray("felder")?.let { a -> (0 until a.length()).map { FeldDef.aus(a.getJSONObject(it)) } } ?: emptyList(),
            runCatching { SammlungsAnsicht.valueOf(o.optString("ansicht")) }.getOrDefault(SammlungsAnsicht.KACHELN),
            o.optDouble("format", 1.0).toFloat(), o.optString("gruppe").ifEmpty { null }, o.optString("sort", "titel"), o.optBoolean("ab"),
            o.optString("cover").ifEmpty { null })
    }
}

data class SammelEintrag(
    val id: String,
    val pfad: String?,                 // relativ zum Sammlungsordner („/Suppen/Kürbis.pdf“); null = Eintrag ohne Datei
    val ordner: Boolean = false,
    val titel: String = "",            // leer = aus dem Dateinamen
    val werte: Map<String, String> = emptyMap(),   // Feld-ID → Wert (Datum „2027-03-15“, Schlagwörter durch Komma getrennt)
    val bild: String? = null,          // eigenes Bild (.sortaurus/bilder/<kennung>.jpg)
    val vorschau: String? = null,      // automatisches Bild: relativer Pfad einer Bild-/PDF-Datei (bei Ordnern die erste)
    val vorschauId: String = "",       // Datei-ID dazu (Seafile), damit die Vorschau neu geholt wird, wenn sich die Datei ändert
    val notiz: String = "",
    val link: String = "",
    val angelegt: Long = 0, val geaendert: Long = 0,
    val dateiStand: String = "",       // Datei-/Ordner-ID beim letzten Abgleich
    val geloescht: Boolean = false,    // nur bei Einträgen ohne Datei: gelöscht (bleibt kurz als Vermerk für andere Geräte)
) {
    val anzeigeTitel: String get() = titel.ifBlank {
        pfad?.trimEnd('/')?.substringAfterLast('/')?.let { n -> if (ordner) n else n.substringBeforeLast('.').ifEmpty { n } }
            ?.replace('_', ' ')?.trim() ?: "Ohne Titel"
    }
    val unterordner: String get() = pfad?.trimEnd('/')?.substringBeforeLast('/', "")?.trim('/') ?: ""
    fun wert(f: FeldDef): String = werte[f.id].orEmpty()
    fun liste(f: FeldDef): List<String> = wert(f).split(',').map { it.trim() }.filter { it.isNotEmpty() }

    fun json(): JSONObject = JSONObject().put("id", id).apply { pfad?.let { put("p", it) } }.put("o", ordner).put("t", titel)
        .put("w", JSONObject(werte as Map<*, *>)).apply { bild?.let { put("b", it) }; vorschau?.let { put("v", it) } }
        .put("vi", vorschauId).put("no", notiz).put("l", link).put("an", angelegt).put("ge", geaendert).put("ds", dateiStand)
        .apply { if (geloescht) put("x", true) }

    companion object {
        fun aus(o: JSONObject) = SammelEintrag(o.getString("id"), o.optString("p").ifEmpty { null }, o.optBoolean("o"), o.optString("t"),
            o.optJSONObject("w")?.let { w -> w.keys().asSequence().associateWith { w.optString(it) } } ?: emptyMap(),
            o.optString("b").ifEmpty { null }, o.optString("v").ifEmpty { null }, o.optString("vi"), o.optString("no"), o.optString("l"),
            o.optLong("an"), o.optLong("ge"), o.optString("ds"), o.optBoolean("x"))
        fun neueId() = "e" + UUID.randomUUID().toString().take(12)
        fun idFuer(pfad: String) = "p" + kurzHash(pfad)
    }
}

// Wo eine Sammlung liegt (auf diesem Handy gemerkt)
data class SammlungsVerweis(val repo: String, val repoName: String, val pfad: String, val name: String, val nurLesen: Boolean = false) {
    val schluessel get() = "$repo:${pfad.trimEnd('/').ifEmpty { "/" }}"
    val id get() = kurzHash(schluessel)
    val datenPfad get() = pfad.trimEnd('/') + "/.sortaurus"
    val bib get() = Bibliothek(repo, repoName, false, 0, 0, nurLesen, false)
    fun absolut(rel: String) = pfad.trimEnd('/') + "/" + rel.trimStart('/')
    fun json(): JSONObject = JSONObject().put("r", repo).put("rn", repoName).put("p", pfad).put("n", name).put("nl", nurLesen)
    companion object { fun aus(o: JSONObject) = SammlungsVerweis(o.getString("r"), o.optString("rn"), o.getString("p"), o.optString("n"), o.optBoolean("nl")) }
}

class Sammlung(val verweis: SammlungsVerweis, val def: SammlungDef, val eintraege: List<SammelEintrag>, val stand: Long, val defStand: Long) {
    val sichtbar: List<SammelEintrag> by lazy { eintraege.filter { !it.geloescht } }
    fun eintrag(id: String) = eintraege.firstOrNull { it.id == id && !it.geloescht }

    fun json(): JSONObject = JSONObject().put("version", 1).put("def", def.json()).put("defStand", defStand).put("stand", stand)
        .put("eintraege", JSONArray().apply { eintraege.forEach { put(it.json()) } })

    fun mit(def: SammlungDef = this.def, eintraege: List<SammelEintrag> = this.eintraege, stand: Long = this.stand, defStand: Long = this.defStand) =
        Sammlung(verweis, def, eintraege, stand, defStand)

    // Wert eines Felds über alle Einträge (für Filter-Chips und Vorschläge)
    fun werteVon(f: FeldDef): List<String> = (f.auswahl + sichtbar.flatMap { if (f.typ.mehrfach) it.liste(f) else listOfNotNull(it.wert(f).ifBlank { null }) })
        .map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { norm(it) }

    companion object {
        fun aus(v: SammlungsVerweis, o: JSONObject) = Sammlung(v, SammlungDef.aus(o.getJSONObject("def")),
            o.optJSONArray("eintraege")?.let { a -> (0 until a.length()).map { SammelEintrag.aus(a.getJSONObject(it)) } } ?: emptyList(),
            o.optLong("stand"), o.optLong("defStand"))

        // Zwei Stände zusammenführen (anderes Gerät hat inzwischen etwas geändert): je Eintrag gewinnt der neuere
        fun zusammen(a: Sammlung, b: Sammlung): Sammlung {
            val def = if (b.defStand > a.defStand) b.def else a.def
            val alle = (a.eintraege + b.eintraege).groupBy { it.id }.map { (_, l) -> l.maxByOrNull { it.geaendert }!! }
            return Sammlung(a.verweis, def, alle, maxOf(a.stand, b.stand), maxOf(a.defStand, b.defStand))
        }
    }
}

// ── Vorlagen: fertige Felder zum Start, alles änderbar ──
class Vorlage(val id: String, val name: String, val unter: String, val symbol: ImageVector, val farbe: Long, val def: () -> SammlungDef)

object Vorlagen {
    private fun f(name: String, typ: FeldTyp, auswahl: List<String> = emptyList(), erinnern: Boolean = false, einheit: String = "", aufKarte: Boolean = false) =
        FeldDef(FeldDef.neueId(), name, typ, auswahl, erinnern, einheit, aufKarte)

    val alle = listOf(
        Vorlage("rezepte", "Rezepte", "Kategorie, Zeit, Portionen, Zutaten – Rezepte auch direkt aus einem Link", Symbole.Rezept, 0xFFE8743B) {
            val kat = f("Kategorie", FeldTyp.KATEGORIE, listOf("Frühstück", "Vorspeise", "Suppe", "Hauptgericht", "Beilage", "Salat", "Dessert", "Backen", "Getränk"))
            SammlungDef("Rezepte", "rezepte", EintragArt.DATEIEN, listOf(
                kat, f("Zeit", FeldTyp.DAUER, aufKarte = true), f("Portionen", FeldTyp.ZAHL),
                f("Schwierigkeit", FeldTyp.KATEGORIE, listOf("leicht", "mittel", "schwer")), f("Bewertung", FeldTyp.STERNE, aufKarte = true),
                f("Schlagwörter", FeldTyp.SCHLAGWORTE, listOf("vegetarisch", "vegan", "schnell", "Kinder mögen's", "für Gäste")),
                f("Zutaten", FeldTyp.LANGTEXT), f("Zubereitung", FeldTyp.LANGTEXT), f("Quelle", FeldTyp.LINK)),
                bildFormat = 1.25f, gruppe = kat.id)
        },
        Vorlage("geraete", "Anleitungen & Geräte", "Hersteller, Kaufdatum, Garantie – mit Erinnerung, bevor sie abläuft", Symbole.Werkzeug, 0xFF3E8ED0) {
            val raum = f("Raum", FeldTyp.KATEGORIE, listOf("Küche", "Bad", "Wohnzimmer", "Schlafzimmer", "Kinderzimmer", "Büro", "Keller", "Garten", "Auto"))
            SammlungDef("Anleitungen & Geräte", "geraete", EintragArt.ORDNER, listOf(
                raum, f("Hersteller", FeldTyp.TEXT, aufKarte = true), f("Modell", FeldTyp.TEXT), f("Kaufdatum", FeldTyp.DATUM),
                f("Preis", FeldTyp.ZAHL, einheit = "€"), f("Garantie bis", FeldTyp.DATUM, erinnern = true, aufKarte = true),
                f("Händler", FeldTyp.TEXT), f("Seriennummer", FeldTyp.TEXT)),
                bildFormat = 1f, gruppe = raum.id)
        },
        Vorlage("vertraege", "Verträge & Dokumente", "Anbieter, Laufzeit, Kündigungsfrist – mit Erinnerung vor Fristende", Symbole.Vertrag, 0xFF2E9E6B) {
            val art = f("Art", FeldTyp.KATEGORIE, listOf("Versicherung", "Strom & Gas", "Telefon & Internet", "Wohnen", "Auto", "Bank", "Abo", "Arbeit", "Gesundheit", "Sonstiges"))
            SammlungDef("Verträge & Dokumente", "vertraege", EintragArt.ORDNER, listOf(
                art, f("Anbieter", FeldTyp.TEXT, aufKarte = true), f("Vertragsnummer", FeldTyp.TEXT), f("Beginn", FeldTyp.DATUM),
                f("Kündbar bis", FeldTyp.DATUM, erinnern = true, aufKarte = true), f("Kündigungsfrist", FeldTyp.TEXT),
                f("Kosten", FeldTyp.ZAHL, einheit = "€ im Monat"), f("Kontakt", FeldTyp.TEXT)),
                ansicht = SammlungsAnsicht.LISTE, gruppe = art.id)
        },
        Vorlage("buecher", "Bücher", "Autor, Reihe, gelesen – Angaben per ISBN aus Open Library", Symbole.Buch, 0xFF8E5CD9) {
            val genre = f("Genre", FeldTyp.KATEGORIE, listOf("Roman", "Krimi", "Fantasy", "Sachbuch", "Kinderbuch", "Biografie", "Kochbuch", "Comic"))
            SammlungDef("Bücher", "buecher", EintragArt.DATEIEN, listOf(
                f("Autor", FeldTyp.TEXT, aufKarte = true), genre, f("Reihe", FeldTyp.TEXT), f("Band", FeldTyp.ZAHL), f("Jahr", FeldTyp.ZAHL),
                f("ISBN", FeldTyp.TEXT), f("Gelesen", FeldTyp.JANEIN), f("Bewertung", FeldTyp.STERNE), f("Verliehen an", FeldTyp.TEXT)),
                bildFormat = 0.68f, gruppe = genre.id, sortierung = "titel")
        },
        Vorlage("projekte", "Projekte", "Status, Frist, Beteiligte – je Projekt ein Ordner mit Notizen, Dokumenten, Scans und Fotos", Symbole.Projekt, 0xFFD9465F) {
            val status = f("Status", FeldTyp.KATEGORIE, listOf("Idee", "Geplant", "Läuft", "Wartet", "Erledigt"), aufKarte = true)
            SammlungDef("Projekte", "projekte", EintragArt.ORDNER, listOf(
                status, f("Frist", FeldTyp.DATUM, erinnern = true, aufKarte = true), f("Beteiligte", FeldTyp.SCHLAGWORTE)),
                ansicht = SammlungsAnsicht.LISTE, gruppe = status.id, sortierung = "neu")
        },
        Vorlage("screenshots", "Screenshots", "Wofür, aus welcher App, erledigt? – auf Wunsch kommen neue Screenshots von selbst hinein", Symbole.Bild, 0xFF6A5CE0) {
            val kat = f("Kategorie", FeldTyp.KATEGORIE, listOf("Merken", "Einkaufen", "Rezept", "Reise", "Arbeit", "Wohnen", "Lustig", "Sonstiges"))
            SammlungDef("Screenshots", "screenshots", EintragArt.DATEIEN, listOf(
                kat, f("App", FeldTyp.TEXT, aufKarte = true), f("Datum", FeldTyp.DATUM, aufKarte = true), f("Erledigt", FeldTyp.JANEIN)),
                bildFormat = 0.6f, gruppe = kat.id, sortierung = "neu")
        },
        Vorlage("leer", "Eigene Sammlung", "Kinderzeichnungen, Zeugnisse, Spiele, Sammelkarten – Felder selbst festlegen", Symbole.Sammlung, 0xFF5B4CF5) {
            val kat = f("Kategorie", FeldTyp.KATEGORIE)
            SammlungDef("Sammlung", "leer", EintragArt.DATEIEN, listOf(kat, f("Schlagwörter", FeldTyp.SCHLAGWORTE), f("Datum", FeldTyp.DATUM, aufKarte = true)),
                gruppe = kat.id)
        },
    )

    fun von(id: String) = alle.firstOrNull { it.id == id } ?: alle.last()
}

// ── Alle Sammlungen dieses Handys ──
object Sammlungen {
    private var prefs: SharedPreferences? = null
    private lateinit var ablage: File
    val verweise = mutableStateListOf<SammlungsVerweis>()
    val inhalt = mutableStateMapOf<String, Sammlung>()                       // Schlüssel → zuletzt bekannter Stand
    val dateien = mutableStateMapOf<String, Map<String, Eintrag>>()          // Schlüssel → gefundene Dateien (relativer Pfad → Seafile-Eintrag)
    val laedt = mutableStateMapOf<String, Boolean>()
    val version = mutableIntStateOf(0)

    fun laden(c: Context) {
        if (prefs != null) return
        val app = c.applicationContext
        val p = app.getSharedPreferences("sammlungen", Context.MODE_PRIVATE).also { prefs = it }
        ablage = File(app.filesDir, "sammlungen").apply { mkdirs() }
        File(ablage, "bilder").mkdirs()
        verweise.clear()
        runCatching { val a = JSONArray(p.getString("verweise", "[]")); for (i in 0 until a.length()) verweise += SammlungsVerweis.aus(a.getJSONObject(i)) }
        verweise.forEach { v -> runCatching { inhalt[v.schluessel] = Sammlung.aus(v, JSONObject(cache(v).readText())) } }
    }

    fun nach(id: String): SammlungsVerweis? = verweise.firstOrNull { it.id == id }
    private fun cache(v: SammlungsVerweis) = File(ablage, "${v.id}.json")
    fun bildDatei(kennung: String) = File(File(ablage, "bilder"), "$kennung.jpg")

    private fun verweiseSpeichern() = prefs?.edit()?.putString("verweise", JSONArray().apply { verweise.forEach { put(it.json()) } }.toString())?.apply()

    private fun merken(s: Sammlung) {
        inhalt[s.verweis.schluessel] = s
        runCatching { cache(s.verweis).writeText(s.json().toString()) }
        version.intValue++
    }

    // Sammlung anlegen – liegt im Ordner schon eine (z. B. von einem anderen Familienmitglied), wird sie übernommen
    suspend fun anlegen(ort: Ablage, nurLesen: Boolean, def: SammlungDef): SammlungsVerweis {
        val v0 = SammlungsVerweis(ort.repo, ort.repoName, ort.pfad, def.name, nurLesen)
        verweise.firstOrNull { it.schluessel == v0.schluessel }?.let { return it }
        val vorhanden = runCatching { wolkeLesen(v0) }.getOrNull()
        val s = vorhanden ?: Sammlung(v0, def, emptyList(), System.currentTimeMillis(), System.currentTimeMillis())
        val v = v0.copy(name = s.def.name)
        if (vorhanden == null && !nurLesen) wolkeSchreiben(s, emptyList())
        verweise += v; verweiseSpeichern()
        merken(Sammlung(v, s.def, s.eintraege, s.stand, s.defStand))
        withContext(Dispatchers.Main) { Bereiche.pflichtPruefen() }       // „Sammlungen“ ist ab jetzt Pflicht
        return v
    }

    fun entfernen(v: SammlungsVerweis) {
        verweise.removeAll { it.schluessel == v.schluessel }; verweiseSpeichern()
        inhalt.remove(v.schluessel); dateien.remove(v.schluessel)
        cache(v).delete()
        Bereiche.loesen(v.id)
    }

    fun umbenannt(v: SammlungsVerweis, name: String) {
        val i = verweise.indexOfFirst { it.schluessel == v.schluessel }
        if (i >= 0) { verweise[i] = verweise[i].copy(name = name); verweiseSpeichern() }
        Bereiche.umbenennen(v.id, name)
    }

    // Stand aus der Cloud holen, Ordner durchgehen, neue/entfernte Dateien abgleichen
    suspend fun aktualisieren(v: SammlungsVerweis) {
        if (laedt[v.schluessel] == true) return
        laedt[v.schluessel] = true
        try {
            val alt = inhalt[v.schluessel]
            val wolke = runCatching { wolkeLesen(v) }.getOrNull()
            var s = when {
                alt != null && wolke != null -> Sammlung.zusammen(alt, wolke)
                else -> alt ?: wolke ?: return
            }
            val gefunden = finden(v, s.def.art)
            dateien[v.schluessel] = gefunden
            val neu = abgleichen(s, gefunden)
            val geaendert = neu !== s.eintraege
            s = s.mit(eintraege = neu)
            if ((geaendert || (wolke != null && alt != null && s.stand > wolke.stand)) && !v.nurLesen) {
                s = s.mit(stand = System.currentTimeMillis())
                runCatching { wolkeSchreiben(s, emptyList()) }
            }
            merken(s)
        } finally { laedt[v.schluessel] = false }
    }

    // Einträge ändern (ein Gerät schreibt, die anderen holen sich den Stand beim nächsten Öffnen)
    suspend fun speichern(v: SammlungsVerweis, aendern: (Sammlung) -> Sammlung, neueBilder: Collection<String> = emptyList()) {
        val alt = inhalt[v.schluessel] ?: throw Exception("Sammlung nicht geladen")
        val s = aendern(alt).mit(stand = System.currentTimeMillis())
        merken(s)
        if (!v.nurLesen) wolkeSchreiben(s, neueBilder)
    }

    // Eintrag löschen – samt Datei bzw. Ordner (Papierkorb der Cloud, wo es einen gibt) und eigenem Vorschaubild
    suspend fun eintragLoeschen(v: SammlungsVerweis, e: SammelEintrag) {
        e.pfad?.let { rel -> Api.loeschen(v.repo, v.absolut(rel)) }
        e.bild?.let { k -> runCatching { Api.loeschen(v.repo, v.datenPfad + "/bilder/$k.jpg") }; runCatching { bildDatei(k).delete() } }
        // als Vermerk behalten (andere Geräte räumen ihn so auch weg); fällt nach 30 Tagen von selbst raus
        speichern(v, { s -> s.mit(eintraege = s.eintraege.filter { it.id != e.id } + e.copy(geloescht = true, geaendert = System.currentTimeMillis())) })
        dateien[v.schluessel]?.let { d -> e.pfad?.let { p -> dateien[v.schluessel] = d - p } }
    }

    suspend fun eintragSpeichern(v: SammlungsVerweis, e: SammelEintrag, neueBilder: Collection<String> = emptyList()) =
        speichern(v, { s -> s.mit(eintraege = s.eintraege.filter { it.id != e.id } + e.copy(geaendert = System.currentTimeMillis())) }, neueBilder)

    suspend fun defSpeichern(v: SammlungsVerweis, def: SammlungDef, neueBilder: Collection<String> = emptyList()) {
        speichern(v, { s -> s.mit(def = def, defStand = System.currentTimeMillis()) }, neueBilder)
        if (def.name != v.name) umbenannt(v, def.name)
    }

    // ── Dateien finden ──
    private suspend fun finden(v: SammlungsVerweis, art: EintragArt): Map<String, Eintrag> = coroutineScope {
        val ergebnis = java.util.concurrent.ConcurrentHashMap<String, Eintrag>()
        val sperre = Semaphore(4)
        suspend fun gehen(rel: String, tiefe: Int) {
            val liste = Api.ordner(v.repo, v.absolut(rel).ifEmpty { "/" })
            val unter = ArrayList<String>()
            for (e in liste) {
                if (e.name.startsWith(".")) continue
                val p = rel.trimEnd('/') + "/" + e.name
                when {
                    art == EintragArt.ORDNER && tiefe == 0 -> if (e.ordner) ergebnis[p] = e
                    e.ordner -> if (art == EintragArt.DATEIEN && tiefe < 5) unter += p
                    else -> ergebnis[p] = e
                }
                if (ergebnis.size > 3000) return
            }
            unter.map { p -> async { sperre.withPermit { runCatching { gehen(p, tiefe + 1) } } } }.awaitAll()
        }
        gehen("", 0)
        ergebnis.toMap()
    }

    // Gefundene Dateien mit den Einträgen zusammenführen: neue dazu, verschwundene raus, Vorschaubild bestimmen
    private suspend fun abgleichen(s: Sammlung, gefunden: Map<String, Eintrag>): List<SammelEintrag> {
        val nachPfad = s.eintraege.filter { it.pfad != null }.associateBy { it.pfad!! }
        var geaendert = false
        val jetzt = System.currentTimeMillis()
        val neu = ArrayList<SammelEintrag>()
        // Einträge ohne Datei bleiben (gelöschte nach 30 Tagen vergessen)
        s.eintraege.filter { it.pfad == null }.forEach { e ->
            if (e.geloescht && jetzt - e.geaendert > 30L * 86_400_000) geaendert = true else neu += e
        }
        // Ordner-Einträge: erstes Bild oder PDF im Ordner als Vorschau (nur neu suchen, wenn sich der Ordner geändert hat)
        val ordnerVorschau = HashMap<String, Pair<String, String>?>()
        if (s.def.art == EintragArt.ORDNER) coroutineScope {
            val sperre = Semaphore(4)
            gefunden.filter { (p, e) -> nachPfad[p]?.dateiStand != e.dateiId }.map { (p, _) ->
                async {
                    sperre.withPermit {
                        val inhalt = runCatching { Api.ordner(s.verweis.repo, s.verweis.absolut(p)) }.getOrNull() ?: return@withPermit
                        val bild = inhalt.filter { !it.ordner && !it.name.startsWith(".") }.sortedBy { it.name.lowercase() }
                            .let { l -> l.firstOrNull { it.art == Art.BILD } ?: l.firstOrNull { it.art == Art.PDF } }
                        synchronized(ordnerVorschau) { ordnerVorschau[p] = bild?.let { (p + "/" + it.name) to it.dateiId } }
                    }
                }
            }.awaitAll()
        }
        for ((p, d) in gefunden) {
            val alt = nachPfad[p]
            val vorschau: Pair<String, String>? = when {
                s.def.art == EintragArt.ORDNER -> if (ordnerVorschau.containsKey(p)) ordnerVorschau[p] else alt?.let { a -> a.vorschau?.let { it to a.vorschauId } }
                d.art == Art.BILD || d.art == Art.PDF || d.art == Art.VIDEO -> p to d.dateiId
                else -> null
            }
            if (alt == null) {
                geaendert = true
                neu += SammelEintrag(SammelEintrag.idFuer(p), p, d.ordner, angelegt = d.geaendert * 1000, geaendert = jetzt,
                    vorschau = vorschau?.first, vorschauId = vorschau?.second ?: "", dateiStand = d.dateiId)
            } else if (alt.dateiStand != d.dateiId || alt.vorschau != vorschau?.first) {
                geaendert = true
                neu += alt.copy(dateiStand = d.dateiId, vorschau = vorschau?.first, vorschauId = vorschau?.second ?: "")
            } else neu += alt
        }
        if (nachPfad.keys.any { it !in gefunden }) geaendert = true
        return if (geaendert) neu else s.eintraege
    }

    // ── Cloud: <Ordner>/.sortaurus/sammlung.json und bilder/<kennung>.jpg ──
    private suspend fun wolkeLesen(v: SammlungsVerweis): Sammlung? {
        val liste = runCatching { Api.ordner(v.repo, v.datenPfad) }.getOrNull() ?: return null
        if (liste.none { it.name == "sammlung.json" }) return null
        val text = String(Api.bytesLaden(v.repo, v.datenPfad + "/sammlung.json"))
        return Sammlung.aus(v, JSONObject(text))
    }

    private suspend fun wolkeSchreiben(s: Sammlung, neueBilder: Collection<String>) {
        val v = s.verweis
        Api.ordnerAnlegen(v.repo, v.datenPfad + "/bilder")
        for (k in neueBilder) {
            val f = bildDatei(k)
            if (f.isFile) Api.bytesSpeichern(v.repo, v.datenPfad + "/bilder", "$k.jpg", f.readBytes())
        }
        Api.datenSpeichern(v.repo, v.datenPfad, "sammlung.json", s.json().toString(1).toByteArray())
    }

    // Eigenes Bild: liegt es noch nicht auf dem Handy, aus der Cloud holen
    suspend fun bildHolen(v: SammlungsVerweis, kennung: String): File? = withContext(Dispatchers.IO) {
        val f = bildDatei(kennung)
        if (!f.isFile) runCatching { f.writeBytes(Api.bytesLaden(v.repo, v.datenPfad + "/bilder/$kennung.jpg")) }
        f.takeIf { it.isFile }
    }

    // Bild verkleinert ablegen (lange Seite höchstens 1200 px)
    // Eigenes Vorschaubild: richtig gedreht (EXIF), höchstens 800 px an der langen Seite, JPEG – lädt schnell in der Galerie
    const val BILD_MAX = 800
    const val COVER_MAX = 1400           // Titelbild der Sammlung: wird als breites Band gezeigt
    fun bildSpeichern(bytes: ByteArray, max: Int = BILD_MAX): String? = runCatching {
        val BILD_MAX = max
        val b: android.graphics.Bitmap = if (android.os.Build.VERSION.SDK_INT >= 28) {
            android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))) { d, info, _ ->
                val f = maxOf(info.size.width, info.size.height).toFloat() / BILD_MAX
                if (f > 1f) d.setTargetSize((info.size.width / f).toInt().coerceAtLeast(1), (info.size.height / f).toInt().coerceAtLeast(1))
                d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            if (o.outWidth <= 0) return null
            var stufe = 1
            while (maxOf(o.outWidth, o.outHeight) / (stufe * 2) >= BILD_MAX) stufe *= 2
            val roh = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = stufe }) ?: return null
            FotoOriginale.drehen(roh, FotoExif.lesen(Puffer(bytes, bytes.size.toLong(), null))?.ausrichtung ?: 1)
        }
        val gross = maxOf(b.width, b.height)
        val klein = if (gross > BILD_MAX) android.graphics.Bitmap.createScaledBitmap(b, b.width * BILD_MAX / gross, b.height * BILD_MAX / gross, true) else b
        val k = kurzHash("bild:" + UUID.randomUUID())
        bildDatei(k).outputStream().use { klein.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, it) }
        k
    }.getOrNull()
}
