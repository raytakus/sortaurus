package de.herdenzentrale.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// ── Ausfüllhilfen für Sammlungen ──
// Rezepte: fast jede Rezeptseite beschreibt ihr Rezept maschinenlesbar (schema.org/Recipe als JSON-LD) – das lesen wir.
// Bücher: Open Library (offen, ohne Schlüssel) nach ISBN oder Titel.
object SammlungNetz {

    private fun holen(adresse: String, maxBytes: Int = 4_000_000): Pair<Int, ByteArray?> {
        var url = adresse
        repeat(5) {
            val c = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000; readTimeout = 25_000; instanceFollowRedirects = false
                setRequestProperty("User-Agent", Orte.AGENT)
                setRequestProperty("Accept", "text/html,application/json,image/*;q=0.9,*/*;q=0.8")
                setRequestProperty("Accept-Language", "de-DE,de;q=0.9,en;q=0.5")
            }
            try {
                val code = c.responseCode
                if (code in 300..399) { url = URL(URL(url), c.getHeaderField("Location") ?: return code to null).toString(); return@repeat }
                if (code !in 200..299) return code to null
                return code to c.inputStream.use { e ->
                    val aus = java.io.ByteArrayOutputStream(); val puffer = ByteArray(16 * 1024)
                    while (aus.size() < maxBytes) { val n = e.read(puffer); if (n < 0) break; aus.write(puffer, 0, n) }
                    aus.toByteArray()
                }
            } finally { c.disconnect() }
        }
        return 310 to null
    }

    // ── Rezept aus einer Webseite ──
    data class Rezept(
        val name: String, val beschreibung: String, val zutaten: List<String>, val schritte: List<String>,
        val minuten: Int, val portionen: String, val kategorie: String, val schlagworte: List<String>,
        val bildAdresse: String?, val quelle: String,
    ) {
        // als Markdown-Datei für die Cloud: lesbar ohne Sortaurus
        fun markdown(): String = buildString {
            append("# ").append(name).append("\n\n")
            if (beschreibung.isNotBlank()) append(beschreibung).append("\n\n")
            val info = listOfNotNull(minuten.takeIf { it > 0 }?.let { "Zeit: ${dauerText(it)}" }, portionen.ifBlank { null }?.let { "Portionen: $it" })
            if (info.isNotEmpty()) append(info.joinToString(" · ")).append("\n\n")
            if (zutaten.isNotEmpty()) { append("## Zutaten\n\n"); zutaten.forEach { append("- ").append(it).append('\n') }; append('\n') }
            if (schritte.isNotEmpty()) { append("## Zubereitung\n\n"); schritte.forEachIndexed { i, s -> append(i + 1).append(". ").append(s).append('\n') }; append('\n') }
            append("Quelle: ").append(quelle).append('\n')
        }
    }

    fun dauerText(min: Int) = if (min >= 60) "${min / 60} Std." + (if (min % 60 > 0) " ${min % 60} Min." else "") else "$min Min."

    suspend fun rezept(url: String): Rezept = withContext(Dispatchers.IO) {
        val (code, daten) = holen(url)
        if (daten == null) throw java.io.IOException("Seite nicht erreichbar ($code)")
        rezeptAusHtml(String(daten, Charsets.UTF_8), url) ?: throw Exception("Auf dieser Seite steht kein maschinenlesbares Rezept")
    }

    fun rezeptAusHtml(html: String, url: String): Rezept? {
        val bloecke = Regex("""<script[^>]*type\s*=\s*["']application/ld\+json["'][^>]*>(.*?)</script>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .findAll(html).map { it.groupValues[1].trim() }
        for (b in bloecke) {
            val wurzel: Any = runCatching { if (b.startsWith("[")) JSONArray(b) else JSONObject(b) }.getOrNull() ?: continue
            finden(wurzel)?.let { return lesen(it, url) }
        }
        return null
    }

    private fun istRezept(o: JSONObject): Boolean = when (val t = o.opt("@type")) {
        is String -> t.equals("Recipe", true)
        is JSONArray -> (0 until t.length()).any { t.optString(it).equals("Recipe", true) }
        else -> false
    }

    private fun finden(x: Any?): JSONObject? = when (x) {
        is JSONObject -> if (istRezept(x)) x else finden(x.opt("@graph")) ?: finden(x.opt("mainEntity"))
        is JSONArray -> (0 until x.length()).firstNotNullOfOrNull { finden(x.opt(it)) }
        else -> null
    }

    private fun text(s: String): String = android.text.Html.fromHtml(s, android.text.Html.FROM_HTML_MODE_LEGACY).toString().replace(Regex("\\s+"), " ").trim()

    private fun texte(x: Any?): List<String> = when (x) {
        is String -> listOf(text(x)).filter { it.isNotBlank() }
        is JSONArray -> (0 until x.length()).flatMap { texte(x.opt(it)) }
        is JSONObject -> when {
            x.has("itemListElement") -> texte(x.opt("itemListElement"))          // HowToSection
            x.has("text") -> texte(x.opt("text"))                                // HowToStep
            x.has("name") -> texte(x.opt("name"))
            else -> emptyList()
        }
        else -> emptyList()
    }

    private fun bild(x: Any?): String? = when (x) {
        is String -> x.takeIf { it.startsWith("http") }
        is JSONArray -> (0 until x.length()).firstNotNullOfOrNull { bild(x.opt(it)) }
        is JSONObject -> bild(x.opt("url")) ?: bild(x.opt("contentUrl"))
        else -> null
    }

    // „PT1H30M“ → 90
    fun minuten(iso: String?): Int {
        if (iso.isNullOrBlank()) return 0
        val m = Regex("""P(?:(\d+)D)?T?(?:(\d+)H)?(?:(\d+)M)?""").find(iso.trim().uppercase()) ?: return 0
        return (m.groupValues[1].toIntOrNull() ?: 0) * 1440 + (m.groupValues[2].toIntOrNull() ?: 0) * 60 + (m.groupValues[3].toIntOrNull() ?: 0)
    }

    private fun lesen(o: JSONObject, url: String): Rezept {
        val gesamt = minuten(o.optString("totalTime")).takeIf { it > 0 } ?: (minuten(o.optString("prepTime")) + minuten(o.optString("cookTime")))
        val ergibt = when (val y = o.opt("recipeYield")) { is JSONArray -> y.optString(0); null -> ""; else -> y.toString() }
        val kategorie = texte(o.opt("recipeCategory")).firstOrNull() ?: ""
        val schlagworte = when (val k = o.opt("keywords")) {
            is String -> k.split(',').map { text(it) }
            else -> texte(k)
        }.filter { it.isNotBlank() && it.length < 30 }.distinct().take(8)
        return Rezept(text(o.optString("name")).ifBlank { "Rezept" }, text(o.optString("description")).take(400),
            texte(o.opt("recipeIngredient")), texte(o.opt("recipeInstructions")), gesamt, text(ergibt), kategorie, schlagworte, bild(o.opt("image")), url)
    }

    suspend fun bytes(url: String): ByteArray? = withContext(Dispatchers.IO) { runCatching { holen(url, 8_000_000).second }.getOrNull() }

    // Rezept in die Sammlung legen: Markdown-Datei hochladen, Eintrag mit Feldern und Bild anlegen
    suspend fun rezeptAblegen(v: SammlungsVerweis, r: Rezept): SammelEintrag {
        val s = Sammlungen.inhalt[v.schluessel] ?: throw Exception("Sammlung nicht geladen")
        val name = Geteilt.sauber(r.name).take(80)
        val inhalt = r.markdown().toByteArray()
        val pfad: String
        val ordner: Boolean
        if (s.def.art == EintragArt.ORDNER) {
            Api.ordnerAnlegen(v.repo, v.absolut(name))
            Api.hochladen(v.repo, v.absolut(name), "Rezept.md", inhalt.size.toLong(), { inhalt.inputStream() }) { _, _ -> }
            pfad = "/$name"; ordner = true
        } else {
            Api.hochladen(v.repo, v.pfad.ifEmpty { "/" }, "$name.md", inhalt.size.toLong(), { inhalt.inputStream() }) { _, _ -> }
            pfad = "/$name.md"; ordner = false
        }
        val bild = r.bildAdresse?.let { bytes(it) }?.let { b -> withContext(Dispatchers.IO) { Sammlungen.bildSpeichern(b) } }
        fun id(n: String) = s.def.felder.firstOrNull { it.name.equals(n, true) }?.id
        val werte = buildMap {
            id("Kategorie")?.let { k -> passend(s, k, r.kategorie)?.let { put(k, it) } }
            id("Zeit")?.let { if (r.minuten > 0) put(it, r.minuten.toString()) }
            id("Portionen")?.let { p -> Regex("\\d+").find(r.portionen)?.value?.let { put(p, it) } }
            id("Zutaten")?.let { if (r.zutaten.isNotEmpty()) put(it, r.zutaten.joinToString("\n")) }
            id("Zubereitung")?.let { if (r.schritte.isNotEmpty()) put(it, r.schritte.mapIndexed { i, x -> "${i + 1}. $x" }.joinToString("\n")) }
            id("Quelle")?.let { put(it, r.quelle) }
            id("Schlagwörter")?.let { if (r.schlagworte.isNotEmpty()) put(it, r.schlagworte.joinToString(", ")) }
        }
        val jetzt = System.currentTimeMillis()
        val e = SammelEintrag(SammelEintrag.idFuer(pfad), pfad, ordner, r.name, werte, bild, angelegt = jetzt, geaendert = jetzt, link = r.quelle)
        Sammlungen.eintragSpeichern(v, e, listOfNotNull(bild))
        return e
    }

    // Kategorie der Webseite auf eine vorhandene Auswahl abbilden („Hauptspeise“ → „Hauptgericht“), sonst übernehmen
    private fun passend(s: Sammlung, feldId: String, wert: String): String? {
        if (wert.isBlank()) return null
        val f = s.def.feld(feldId) ?: return wert
        val n = norm(wert)
        f.auswahl.firstOrNull { norm(it) == n }?.let { return it }
        val aehnlich = mapOf("hauptspeise" to "Hauptgericht", "main course" to "Hauptgericht", "nachspeise" to "Dessert", "nachtisch" to "Dessert",
            "kuchen" to "Backen", "gebäck" to "Backen", "brot" to "Backen", "suppen" to "Suppe", "salate" to "Salat", "beilagen" to "Beilage",
            "drinks" to "Getränk", "getränke" to "Getränk", "frühstück" to "Frühstück", "vorspeisen" to "Vorspeise")
        aehnlich[n]?.let { a -> f.auswahl.firstOrNull { it == a }?.let { return it } }
        return wert
    }

    // ── Bücher: Open Library ──
    data class Buch(val titel: String, val autor: String, val jahr: Int, val reihe: String, val isbn: String, val coverId: Int) {
        val coverAdresse get() = if (coverId > 0) "https://covers.openlibrary.org/b/id/$coverId-L.jpg" else null
        val coverKlein get() = if (coverId > 0) "https://covers.openlibrary.org/b/id/$coverId-M.jpg" else null
    }

    // ISBN (10 oder 13 Ziffern) oder freier Titel
    suspend fun buecherSuchen(text: String): List<Buch> = withContext(Dispatchers.IO) {
        val ziffern = text.filter { it.isDigit() || it == 'X' || it == 'x' }
        val isbn = ziffern.length == 10 || ziffern.length == 13
        val q = if (isbn) "isbn=$ziffern" else "q=" + URLEncoder.encode(text.trim(), "UTF-8")
        val (code, daten) = holen("https://openlibrary.org/search.json?$q&fields=title,author_name,first_publish_year,cover_i,series,isbn&limit=12")
        if (daten == null) throw java.io.IOException("Open Library nicht erreichbar ($code)")
        val docs = JSONObject(String(daten)).optJSONArray("docs") ?: JSONArray()
        (0 until docs.length()).map { docs.getJSONObject(it) }.map { d ->
            Buch(d.optString("title"), d.optJSONArray("author_name")?.let { a -> (0 until a.length()).joinToString(", ") { a.getString(it) } } ?: "",
                d.optInt("first_publish_year"), d.optJSONArray("series")?.optString(0) ?: "",
                if (isbn) ziffern else d.optJSONArray("isbn")?.optString(0) ?: "", d.optInt("cover_i"))
        }
    }

    // Buch als Eintrag (ohne Datei – oder zu einem vorhandenen Eintrag ergänzen)
    suspend fun buchAblegen(v: SammlungsVerweis, b: Buch, vorhanden: SammelEintrag? = null): SammelEintrag {
        val s = Sammlungen.inhalt[v.schluessel] ?: throw Exception("Sammlung nicht geladen")
        fun id(n: String) = s.def.felder.firstOrNull { it.name.equals(n, true) }?.id
        val bild = b.coverAdresse?.let { bytes(it) }?.takeIf { it.size > 1000 }?.let { by -> withContext(Dispatchers.IO) { Sammlungen.bildSpeichern(by) } }
        val werte = HashMap(vorhanden?.werte ?: emptyMap())
        id("Autor")?.let { if (b.autor.isNotBlank()) werte[it] = b.autor }
        id("Jahr")?.let { if (b.jahr > 0) werte[it] = b.jahr.toString() }
        id("Reihe")?.let { if (b.reihe.isNotBlank()) werte[it] = b.reihe }
        id("ISBN")?.let { if (b.isbn.isNotBlank()) werte[it] = b.isbn }
        val jetzt = System.currentTimeMillis()
        val e = (vorhanden ?: SammelEintrag(SammelEintrag.neueId(), null, angelegt = jetzt)).copy(titel = b.titel, werte = werte, bild = bild ?: vorhanden?.bild)
        Sammlungen.eintragSpeichern(v, e, listOfNotNull(bild))
        return e
    }
}
