package de.herdenzentrale.cloud

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// ── Bearbeitung als Rezept: was mit dem Original passieren soll. Bleibt gespeichert → später weiter bearbeiten oder zurück zum Original ──
// Regler laufen von −100 bis +100 (0 = unverändert). Ausschnitt in Anteilen (0…1) des gedrehten Bildes.

enum class Regler(val titel: String, val nurPositiv: Boolean = false) {
    HELLIGKEIT("Helligkeit"), KONTRAST("Kontrast"), WEISSPUNKT("Weißpunkt"), LICHTER("Lichter"), SCHATTEN("Schatten"),
    SCHWARZPUNKT("Schwarzpunkt"), SAETTIGUNG("Sättigung"), DYNAMIK("Dynamik"), WAERME("Wärme"), TOENUNG("Tönung"),
    HAUTTON("Hautton"), BLAUTON("Blauton"), POP("Pop"), SCHAERFEN("Schärfen", true), ENTRAUSCHEN("Entrauschen", true), VIGNETTE("Vignette"),
}

data class Strich(val punkte: List<Pair<Float, Float>>, val farbe: Int, val breite: Float, val marker: Boolean) {
    fun json(): JSONObject = JSONObject().put("f", farbe).put("b", breite.toDouble()).put("m", marker)
        .put("p", JSONArray().apply { punkte.forEach { put(it.first.toDouble()); put(it.second.toDouble()) } })
    companion object {
        fun aus(o: JSONObject): Strich {
            val a = o.optJSONArray("p") ?: JSONArray()
            return Strich((0 until a.length() / 2).map { a.optDouble(it * 2).toFloat() to a.optDouble(it * 2 + 1).toFloat() },
                o.optInt("f"), o.optDouble("b", 0.01).toFloat(), o.optBoolean("m"))
        }
    }
}

data class Beschriftung(val text: String, val x: Float, val y: Float, val groesse: Float, val farbe: Int) {
    fun json(): JSONObject = JSONObject().put("t", text).put("x", x.toDouble()).put("y", y.toDouble()).put("g", groesse.toDouble()).put("f", farbe)
    companion object { fun aus(o: JSONObject) = Beschriftung(o.optString("t"), o.optDouble("x").toFloat(), o.optDouble("y").toFloat(), o.optDouble("g", 0.06).toFloat(), o.optInt("f")) }
}

data class FotoRezept(
    val drehung: Int = 0,                         // Vierteldrehungen im Uhrzeigersinn
    val spiegeln: Boolean = false,
    val begradigen: Float = 0f,                   // Grad, −45…45
    val perspektiveH: Float = 0f, val perspektiveV: Float = 0f,   // −1…1
    val ausschnitt: List<Float> = listOf(0f, 0f, 1f, 1f),        // links, oben, rechts, unten (0…1)
    val werte: Map<Regler, Float> = emptyMap(),
    val filter: String? = null, val filterStaerke: Float = 1f,
    val striche: List<Strich> = emptyList(),
    val texte: List<Beschriftung> = emptyList(),
) {
    fun wert(r: Regler) = werte[r] ?: 0f
    fun mit(r: Regler, v: Float) = copy(werte = if (abs(v) < 0.5f) werte - r else werte + (r to v.coerceIn(if (r.nurPositiv) 0f else -100f, 100f)))
    val unveraendert get() = this == FotoRezept()
    val geometrie get() = drehung % 4 != 0 || spiegeln || begradigen != 0f || perspektiveH != 0f || perspektiveV != 0f || ausschnitt != listOf(0f, 0f, 1f, 1f)

    fun json(): JSONObject = JSONObject().put("v", 1).put("d", drehung).put("s", spiegeln).put("b", begradigen.toDouble())
        .put("ph", perspektiveH.toDouble()).put("pv", perspektiveV.toDouble())
        .put("a", JSONArray(ausschnitt.map { it.toDouble() }))
        .put("w", JSONObject().apply { werte.forEach { (k, v) -> put(k.name, v.toDouble()) } })
        .apply { filter?.let { put("f", it); put("fs", filterStaerke.toDouble()) } }
        .put("st", JSONArray().apply { striche.forEach { put(it.json()) } })
        .put("tx", JSONArray().apply { texte.forEach { put(it.json()) } })

    companion object {
        fun aus(o: JSONObject?): FotoRezept {
            if (o == null) return FotoRezept()
            val w = o.optJSONObject("w") ?: JSONObject()
            val a = o.optJSONArray("a")
            val st = o.optJSONArray("st") ?: JSONArray(); val tx = o.optJSONArray("tx") ?: JSONArray()
            return FotoRezept(o.optInt("d"), o.optBoolean("s"), o.optDouble("b").toFloat(), o.optDouble("ph").toFloat(), o.optDouble("pv").toFloat(),
                if (a != null && a.length() == 4) (0 until 4).map { a.optDouble(it).toFloat() } else listOf(0f, 0f, 1f, 1f),
                Regler.entries.filter { w.has(it.name) }.associateWith { w.optDouble(it.name).toFloat() },
                o.optString("f").ifEmpty { null }, o.optDouble("fs", 1.0).toFloat(),
                (0 until st.length()).map { Strich.aus(st.getJSONObject(it)) }, (0 until tx.length()).map { Beschriftung.aus(tx.getJSONObject(it)) })
        }

        // Begradigen: wie stark der Ausschnitt schrumpfen muss, damit keine leeren Ecken entstehen (Bild b×h um winkel gedreht)
        fun begradigenSkala(b: Float, h: Float, winkelGrad: Float): Float {
            val t = Math.toRadians(abs(winkelGrad).toDouble())
            val c = cos(t).toFloat(); val s = sin(t).toFloat()
            return min(b / (b * c + h * s), h / (b * s + h * c)).coerceIn(0.2f, 1f)
        }
    }
}

// ── Filter: Gradationskurven je Kanal + Sättigung + Tönung von Schatten/Lichtern (selbst definiert, keine fremden Farbtabellen) ──
class FotoFilter(val id: String, val name: String,
                 val rot: List<Pair<Float, Float>> = GERADE, val gruen: List<Pair<Float, Float>> = GERADE, val blau: List<Pair<Float, Float>> = GERADE,
                 val alle: List<Pair<Float, Float>> = GERADE,
                 val saettigung: Float = 0f, val schatten: Int = 0, val lichter: Int = 0, val tonStaerke: Float = 0f, val grau: Boolean = false) {

    // 256 Werte je Kanal (R, G, B) als Bytes – wird als 256×1-Textur in den Grafikprozessor geladen
    fun kurven(): ByteArray {
        val r = tabelle(rot); val g = tabelle(gruen); val b = tabelle(blau); val m = tabelle(alle)
        val aus = ByteArray(256 * 4)
        for (i in 0 until 256) {
            aus[i * 4] = (m[r[i]]).toByte(); aus[i * 4 + 1] = (m[g[i]]).toByte(); aus[i * 4 + 2] = (m[b[i]]).toByte(); aus[i * 4 + 3] = 255.toByte()
        }
        return aus
    }

    companion object {
        val GERADE = listOf(0f to 0f, 1f to 1f)

        // Kurve durch die Punkte (monoton, kubisch nach Fritsch–Carlson) → 256 Stufen
        fun tabelle(p: List<Pair<Float, Float>>): IntArray {
            val n = p.size
            val x = FloatArray(n) { p[it].first }; val y = FloatArray(n) { p[it].second }
            val d = FloatArray(n - 1) { (y[it + 1] - y[it]) / max(1e-6f, x[it + 1] - x[it]) }
            val m = FloatArray(n) { i -> when (i) { 0 -> d[0]; n - 1 -> d[n - 2]; else -> if (d[i - 1] * d[i] <= 0) 0f else (d[i - 1] + d[i]) / 2 } }
            for (i in 0 until n - 1) {
                if (d[i] == 0f) { m[i] = 0f; m[i + 1] = 0f; continue }
                val a = m[i] / d[i]; val b = m[i + 1] / d[i]
                val s = a * a + b * b
                if (s > 9) { val t = 3 / kotlin.math.sqrt(s); m[i] = t * a * d[i]; m[i + 1] = t * b * d[i] }
            }
            return IntArray(256) { k ->
                val t = k / 255f
                var i = 0
                while (i < n - 2 && t > x[i + 1]) i++
                val h = max(1e-6f, x[i + 1] - x[i]); val u = ((t - x[i]) / h).coerceIn(0f, 1f)
                val h00 = 2 * u * u * u - 3 * u * u + 1; val h10 = u * u * u - 2 * u * u + u; val h01 = -2 * u * u * u + 3 * u * u; val h11 = u * u * u - u * u
                ((h00 * y[i] + h10 * h * m[i] + h01 * y[i + 1] + h11 * h * m[i + 1]) * 255f).toInt().coerceIn(0, 255)
            }
        }

        val alleFilter = listOf(
            FotoFilter("lebendig", "Lebendig", alle = listOf(0f to 0f, 0.25f to 0.22f, 0.75f to 0.8f, 1f to 1f), saettigung = 0.3f),
            FotoFilter("warm", "Warm", rot = listOf(0f to 0.02f, 0.5f to 0.55f, 1f to 1f), blau = listOf(0f to 0f, 0.5f to 0.45f, 1f to 0.94f), saettigung = 0.08f),
            FotoFilter("kuehl", "Kühl", rot = listOf(0f to 0f, 0.5f to 0.46f, 1f to 0.96f), blau = listOf(0f to 0.04f, 0.5f to 0.55f, 1f to 1f)),
            FotoFilter("sommer", "Sommer", alle = listOf(0f to 0.03f, 0.5f to 0.56f, 1f to 1f), rot = listOf(0f to 0f, 0.6f to 0.64f, 1f to 1f), saettigung = 0.18f,
                lichter = 0xFFE7B5, tonStaerke = 0.12f),
            FotoFilter("film", "Film", alle = listOf(0f to 0.06f, 0.25f to 0.24f, 0.75f to 0.78f, 1f to 0.95f), saettigung = -0.12f,
                schatten = 0x1F4F5F, lichter = 0xFFD9A0, tonStaerke = 0.16f),
            FotoFilter("verblasst", "Verblasst", alle = listOf(0f to 0.12f, 0.5f to 0.52f, 1f to 0.92f), saettigung = -0.3f),
            FotoFilter("kontrast", "Kräftig", alle = listOf(0f to 0f, 0.25f to 0.17f, 0.75f to 0.86f, 1f to 1f), saettigung = 0.12f),
            FotoFilter("abend", "Abend", rot = listOf(0f to 0.03f, 0.5f to 0.56f, 1f to 1f), gruen = listOf(0f to 0f, 0.5f to 0.47f, 1f to 0.95f),
                blau = listOf(0f to 0.06f, 0.5f to 0.44f, 1f to 0.86f), schatten = 0x3B2A5C, lichter = 0xFFB070, tonStaerke = 0.14f),
            FotoFilter("retro", "Retro", alle = listOf(0f to 0.08f, 0.5f to 0.5f, 1f to 0.9f), gruen = listOf(0f to 0.02f, 0.5f to 0.53f, 1f to 1f), saettigung = -0.2f,
                schatten = 0x2E4A3A, lichter = 0xF5D8A8, tonStaerke = 0.2f),
            FotoFilter("sw", "Schwarzweiß", grau = true, alle = listOf(0f to 0.02f, 0.5f to 0.5f, 1f to 0.98f)),
            FotoFilter("swkontrast", "SW Kräftig", grau = true, alle = listOf(0f to 0f, 0.25f to 0.14f, 0.75f to 0.88f, 1f to 1f)),
            FotoFilter("sepia", "Sepia", grau = true, schatten = 0x3A2614, lichter = 0xF2D9B0, tonStaerke = 0.55f, alle = listOf(0f to 0.04f, 0.5f to 0.52f, 1f to 0.96f)),
        )
        fun von(id: String?) = alleFilter.firstOrNull { it.id == id }
    }
}
