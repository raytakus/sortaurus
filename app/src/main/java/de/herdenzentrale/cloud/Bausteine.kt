package de.herdenzentrale.cloud

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.focus.focusRequester
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Shapes
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.widthIn
import kotlinx.coroutines.delay
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.BoxScope

// ── Erscheinungsbild „Cloud“ (seit 25.11.2026): eigene Marke in Violett, Schrift Plus Jakarta Sans, hell und dunkel ──
// Farben tragen Bedeutung: Violett = Marke/Hauptaktion/gewählt, Grün = offline/fertig, Orange = läuft, Rot = Fehler/Gefahr.
// Dateitypen haben je eine eigene, ruhige Farbe (Symbol auf getönter Fläche) – Fotos und Vorschaubilder bleiben unverändert.

enum class Erscheinung(val titel: String) { AUTO("Automatisch"), HELL("Hell"), DUNKEL("Dunkel") }

object Thema {
    private var prefs: SharedPreferences? = null
    val wahl = mutableStateOf(Erscheinung.AUTO)
    val system = mutableStateOf(true)   // Handy steht auf dunkel
    val dunkel: Boolean get() = when (wahl.value) { Erscheinung.AUTO -> system.value; Erscheinung.HELL -> false; Erscheinung.DUNKEL -> true }

    fun laden(c: Context) {
        prefs = c.getSharedPreferences("thema", Context.MODE_PRIVATE)
        wahl.value = runCatching { Erscheinung.valueOf(prefs!!.getString("wahl", "AUTO")!!) }.getOrDefault(Erscheinung.AUTO)
        systemLesen(c.resources.configuration)
    }
    fun systemLesen(k: Configuration) {
        system.value = (k.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }
    fun setzen(e: Erscheinung) { wahl.value = e; prefs?.edit()?.putString("wahl", e.name)?.apply() }
}

object Farbe {
    private val d get() = Thema.dunkel
    val grund get() = if (d) Color(0xFF0E0E13) else Color(0xFFF4F4F8)
    val flaeche get() = if (d) Color(0xFF191920) else Color(0xFFFFFFFF)
    val flaeche2 get() = if (d) Color(0xFF23232C) else Color(0xFFECECF3)
    val rand get() = if (d) Color(0xFF2E2E3A) else Color(0xFFE2E2EA)
    val text get() = if (d) Color(0xFFF1F1F6) else Color(0xFF14141B)
    val leise get() = if (d) Color(0xFFA3A3B5) else Color(0xFF5E5E70)
    val akzent get() = if (d) Color(0xFF8A7DFF) else Color(0xFF5B4CF5)
    val aufAkzent get() = if (d) Color(0xFF0B0B12) else Color.White
    val akzentFlaeche get() = if (d) Color(0xFF2C2766) else Color(0xFFE9E6FF)
    val aufAkzentFlaeche get() = if (d) Color(0xFFD9D4FF) else Color(0xFF3A2DC4)
    val gruen get() = if (d) Color(0xFF3DD68C) else Color(0xFF0B7A5C)
    val gruenFlaeche get() = if (d) Color(0xFF14382A) else Color(0xFFD9F3EA)
    val orange get() = if (d) Color(0xFFF5A623) else Color(0xFFB25E00)
    val orangeFlaeche get() = if (d) Color(0xFF3A2A14) else Color(0xFFFFEBD6)
    val rot get() = if (d) Color(0xFFFF6B6B) else Color(0xFFD4342C)
    val rotFlaeche get() = if (d) Color(0xFF3D1A1A) else Color(0xFFFDE4E1)
    val umgekehrt get() = if (d) Color(0xFFECECF3) else Color(0xFF23232C)
    val aufUmgekehrt get() = if (d) Color(0xFF14141B) else Color(0xFFF1F1F6)
    val akzentUmgekehrt get() = if (d) Color(0xFF5B4CF5) else Color(0xFFB3AAFF)
    // Hintergrund dunkler Webseiten/PDFs – fest, unabhängig vom App-Thema (wie dunkel.js: rgb 27,27,31)
    val webDunkel = Color(0xFF1B1B1F)
    val blau get() = akzent
}

// Dateityp → (getönte Fläche, Symbolfarbe)
fun typFarben(a: Art): Pair<Color, Color> {
    val d = Thema.dunkel
    return when (a) {
        Art.ORDNER -> Farbe.akzentFlaeche to (if (d) Color(0xFFB3AAFF) else Color(0xFF5B4CF5))
        Art.BILD -> if (d) Color(0xFF143A30) to Color(0xFF5FD4B0) else Color(0xFFD9F3EA) to Color(0xFF0B7A5C)
        Art.PDF -> if (d) Color(0xFF3D1D1B) to Color(0xFFFF8A7A) else Color(0xFFFDE4E1) to Color(0xFFC8322A)
        Art.VIDEO -> if (d) Color(0xFF35203D) to Color(0xFFE39AF5) else Color(0xFFF6E3FA) to Color(0xFF9B32B5)
        Art.AUDIO -> if (d) Color(0xFF3A2A14) to Color(0xFFFFB860) else Color(0xFFFFEBD6) to Color(0xFFB25E00)
        Art.TEXT -> if (d) Color(0xFF1B2638) to Color(0xFF8FB4EC) else Color(0xFFDFE9F7) to Color(0xFF2F5F9E)
        Art.HTML -> if (d) Color(0xFF13303A) to Color(0xFF6CCBEA) else Color(0xFFDDF0F7) to Color(0xFF0E6E8C)
        Art.SONSTIGE -> Farbe.flaeche2 to Farbe.leise
    }
}

fun typSymbol(a: Art): ImageVector = when (a) {
    Art.ORDNER -> Symbole.Ordner; Art.BILD -> Symbole.Bild; Art.PDF -> Symbole.Pdf; Art.VIDEO -> Symbole.Film
    Art.AUDIO -> Symbole.Musik; Art.TEXT -> Symbole.Datei; Art.HTML -> Symbole.Html; Art.SONSTIGE -> Symbole.Sonstige
}

// ── Schrift ──
@OptIn(ExperimentalTextApi::class)
val Jakarta = FontFamily(listOf(400, 500, 600, 700, 800).map { w ->
    Font(R.font.plus_jakarta_sans, weight = FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
})

object Schrift {
    val anzeige = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.ExtraBold, fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = (-0.8).sp)
    val titel = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 26.sp, letterSpacing = (-0.2).sp)
    val abschnitt = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.Bold, fontSize = 17.sp, lineHeight = 22.sp, letterSpacing = (-0.1).sp)
    val zeile = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 21.sp)
    val text = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp)
    val klein = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp)
    val mini = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, lineHeight = 16.sp)
    val knopf = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp)
}

// Material-Grundlage: Menüs, Blätter, Schalter und die Welle beim Tippen nehmen die App-Farben und -Schrift
@Composable
fun CloudThema(inhalt: @Composable () -> Unit) {
    val d = Thema.dunkel
    val schema = if (d) darkColorScheme(
        primary = Farbe.akzent, onPrimary = Farbe.aufAkzent, primaryContainer = Farbe.akzentFlaeche, onPrimaryContainer = Farbe.aufAkzentFlaeche,
        secondary = Farbe.akzent, onSecondary = Farbe.aufAkzent, secondaryContainer = Farbe.akzentFlaeche, onSecondaryContainer = Farbe.aufAkzentFlaeche,
        background = Farbe.grund, onBackground = Farbe.text, surface = Farbe.flaeche, onSurface = Farbe.text,
        surfaceVariant = Farbe.flaeche2, onSurfaceVariant = Farbe.leise, outline = Farbe.rand, outlineVariant = Farbe.rand,
        error = Farbe.rot, onError = Farbe.aufAkzent, errorContainer = Farbe.rotFlaeche, onErrorContainer = Farbe.rot,
        inverseSurface = Farbe.umgekehrt, inverseOnSurface = Farbe.aufUmgekehrt, inversePrimary = Farbe.akzentUmgekehrt,
        surfaceTint = Color.Transparent, surfaceContainerLowest = Farbe.grund, surfaceContainerLow = Farbe.flaeche,
        surfaceContainer = Farbe.flaeche, surfaceContainerHigh = Farbe.flaeche2, surfaceContainerHighest = Farbe.flaeche2,
    ) else lightColorScheme(
        primary = Farbe.akzent, onPrimary = Farbe.aufAkzent, primaryContainer = Farbe.akzentFlaeche, onPrimaryContainer = Farbe.aufAkzentFlaeche,
        secondary = Farbe.akzent, onSecondary = Farbe.aufAkzent, secondaryContainer = Farbe.akzentFlaeche, onSecondaryContainer = Farbe.aufAkzentFlaeche,
        background = Farbe.grund, onBackground = Farbe.text, surface = Farbe.flaeche, onSurface = Farbe.text,
        surfaceVariant = Farbe.flaeche2, onSurfaceVariant = Farbe.leise, outline = Farbe.rand, outlineVariant = Farbe.rand,
        error = Farbe.rot, onError = Farbe.aufAkzent, errorContainer = Farbe.rotFlaeche, onErrorContainer = Farbe.rot,
        inverseSurface = Farbe.umgekehrt, inverseOnSurface = Farbe.aufUmgekehrt, inversePrimary = Farbe.akzentUmgekehrt,
        surfaceTint = Color.Transparent, surfaceContainerLowest = Farbe.flaeche, surfaceContainerLow = Farbe.flaeche,
        surfaceContainer = Farbe.flaeche, surfaceContainerHigh = Farbe.flaeche, surfaceContainerHighest = Farbe.flaeche2,
    )
    val t = Typography()
    val typo = Typography(
        displayLarge = t.displayLarge.copy(fontFamily = Jakarta), displayMedium = t.displayMedium.copy(fontFamily = Jakarta),
        displaySmall = t.displaySmall.copy(fontFamily = Jakarta), headlineLarge = t.headlineLarge.copy(fontFamily = Jakarta),
        headlineMedium = t.headlineMedium.copy(fontFamily = Jakarta), headlineSmall = t.headlineSmall.copy(fontFamily = Jakarta),
        titleLarge = t.titleLarge.copy(fontFamily = Jakarta), titleMedium = t.titleMedium.copy(fontFamily = Jakarta),
        titleSmall = t.titleSmall.copy(fontFamily = Jakarta), bodyLarge = t.bodyLarge.copy(fontFamily = Jakarta),
        bodyMedium = t.bodyMedium.copy(fontFamily = Jakarta), bodySmall = t.bodySmall.copy(fontFamily = Jakarta),
        labelLarge = t.labelLarge.copy(fontFamily = Jakarta), labelMedium = t.labelMedium.copy(fontFamily = Jakarta),
        labelSmall = t.labelSmall.copy(fontFamily = Jakarta),
    )
    // extraSmall: Form der Ausklappmenüs
    MaterialTheme(colorScheme = schema, typography = typo, shapes = Shapes(extraSmall = RoundedCornerShape(16.dp))) {
        CompositionLocalProvider(LocalTextStyle provides Schrift.text, LocalContentColor provides Farbe.text) { inhalt() }
    }
}

// ── Antippen: Welle in der Form des Elements, beim Drücken federt es kurz ein ──
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.antippen(
    aktiv: Boolean = true, form: Shape = RectangleShape, federn: Boolean = true,
    lang: (() -> Unit)? = null, onClick: () -> Unit,
): Modifier = composed {
    val quelle = remember { MutableInteractionSource() }
    val gedrueckt by quelle.collectIsPressedAsState()
    val s by animateFloatAsState(if (gedrueckt && federn) 0.96f else 1f, spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMedium), label = "drücken")
    this.graphicsLayer { scaleX = s; scaleY = s; shape = form; clip = true }
        .combinedClickable(interactionSource = quelle, indication = LocalIndication.current, enabled = aktiv, onLongClick = lang, onClick = onClick)
}

// ── Knöpfe ──
// NORMAL getönt, HAUPT violett gefüllt (höchstens einer pro Bildschirm), GEFAHR rot getönt, TEXT nur Schrift
enum class KnopfArt { NORMAL, HAUPT, GEFAHR, TEXT }

@Composable
fun Knopf(text: String, modifier: Modifier = Modifier, art: KnopfArt = KnopfArt.NORMAL, aktiv: Boolean = true,
          symbol: ImageVector? = null, onClick: () -> Unit) {
    val (hg, vg) = when (art) {
        KnopfArt.HAUPT -> if (aktiv) Farbe.akzent to Farbe.aufAkzent else Farbe.flaeche2 to Farbe.leise.copy(alpha = 0.7f)
        KnopfArt.GEFAHR -> Farbe.rotFlaeche to Farbe.rot.copy(alpha = if (aktiv) 1f else 0.45f)
        KnopfArt.TEXT -> Color.Transparent to Farbe.akzent.copy(alpha = if (aktiv) 1f else 0.45f)
        KnopfArt.NORMAL -> Farbe.flaeche2 to Farbe.text.copy(alpha = if (aktiv) 1f else 0.45f)
    }
    val hgAnimiert by animateColorAsState(hg, tween(180), label = "knopf")
    Row(
        modifier.heightIn(min = 48.dp).antippen(aktiv, CircleShape, onClick = onClick).background(hgAnimiert)
            .padding(horizontal = if (art == KnopfArt.TEXT) 14.dp else 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center
    ) {
        symbol?.let { Icon(it, null, tint = vg, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)) }
        Text(text, style = Schrift.knopf, color = vg, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// Runder Symbolknopf; langes Drücken zeigt, was er tut
@Composable
fun RundKnopf(symbol: ImageVector, beschreibung: String, modifier: Modifier = Modifier, aktiv: Boolean = true,
              hintergrund: Color = Color.Transparent, farbe: Color = Farbe.text, groesse: Dp = 44.dp, symbolGroesse: Dp = 24.dp,
              onClick: () -> Unit) {
    val c = LocalContext.current
    Box(
        modifier.size(groesse).antippen(aktiv, CircleShape, lang = { Toast.makeText(c, beschreibung, Toast.LENGTH_SHORT).show() }, onClick = onClick)
            .background(hintergrund),
        contentAlignment = Alignment.Center
    ) { Icon(symbol, beschreibung, tint = if (aktiv) farbe else farbe.copy(alpha = 0.35f), modifier = Modifier.size(symbolGroesse)) }
}

// Verbundene Knopfgruppe (Liste | Raster …): der gewählte Teil wird violett und ganz rund
class Segment(val text: String?, val symbol: ImageVector?, val beschreibung: String = text ?: "")

@Composable
fun Segmente(segmente: List<Segment>, gewaehlt: Int, modifier: Modifier = Modifier, breit: Boolean = false, onWahl: (Int) -> Unit) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        segmente.forEachIndexed { i, s ->
            val an = i == gewaehlt
            val aussen = 20.dp; val innen = 6.dp
            val erstes = i == 0; val letztes = i == segmente.lastIndex
            val form = if (an) RoundedCornerShape(50) else RoundedCornerShape(
                topStart = if (erstes) aussen else innen, bottomStart = if (erstes) aussen else innen,
                topEnd = if (letztes) aussen else innen, bottomEnd = if (letztes) aussen else innen)
            val hg by animateColorAsState(if (an) Farbe.akzent else Farbe.flaeche2, tween(200), label = "segment")
            val vg = if (an) Farbe.aufAkzent else Farbe.text
            Row(
                (if (breit) Modifier.weight(1f) else Modifier).height(40.dp).antippen(form = form) { onWahl(i) }.background(hg)
                    .padding(horizontal = if (breit) 10.dp else if (s.text != null) 14.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center
            ) {
                s.symbol?.let { Icon(it, s.beschreibung, tint = if (an) vg else Farbe.leise, modifier = Modifier.size(20.dp)) }
                if (s.symbol != null && s.text != null) Spacer(Modifier.width(6.dp))
                s.text?.let { Text(it, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = vg, maxLines = 1) }
            }
        }
    }
}

// Kleine runde Marke: Status, Sortierung, Werkzeug
@Composable
fun Chip(text: String, modifier: Modifier = Modifier, symbol: ImageVector? = null, gewaehlt: Boolean = false,
         punkt: Color? = null, hintergrund: Color = Farbe.flaeche2, farbe: Color = Farbe.text, onClick: (() -> Unit)? = null) {
    val hg = if (gewaehlt) Farbe.akzentFlaeche else hintergrund
    val vg = if (gewaehlt) Farbe.aufAkzentFlaeche else farbe
    Row(
        modifier.height(36.dp).then(if (onClick != null) Modifier.antippen(form = CircleShape, onClick = onClick) else Modifier.clip(CircleShape))
            .background(hg).padding(start = if (symbol != null || punkt != null) 12.dp else 14.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        punkt?.let { Box(Modifier.size(8.dp).clip(CircleShape).background(it)) }
        symbol?.let { Icon(it, null, tint = vg, modifier = Modifier.size(18.dp)) }
        Text(text, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = vg, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// Alte Auswahl (gewählt = violett getönt) – für Werkzeug-Leisten
@Composable
fun Auswahl(text: String, gewaehlt: Boolean, modifier: Modifier = Modifier, symbol: ImageVector? = null, onClick: () -> Unit) =
    Chip(text, modifier, symbol = symbol, gewaehlt = gewaehlt, onClick = onClick)

// Feld mit vorbelegtem, markiertem Text (z. B. Name eines Scans): gleich Fokus, Tippen ersetzt den Vorschlag
@Composable
fun FeldMitAuswahl(wert: androidx.compose.ui.text.input.TextFieldValue, onChange: (androidx.compose.ui.text.input.TextFieldValue) -> Unit, platzhalter: String) {
    val fokus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(200); runCatching { fokus.requestFocus() } }
    BasicTextField(wert, onChange, singleLine = true, textStyle = Schrift.text.copy(color = Farbe.text, fontSize = 16.sp), cursorBrush = SolidColor(Farbe.akzent),
        modifier = Modifier.focusRequester(fokus).fillMaxWidth().heightIn(min = 54.dp).clip(RoundedCornerShape(16.dp)).background(Farbe.flaeche2),
        decorationBox = { inner ->
            Box(Modifier.padding(horizontal = 16.dp, vertical = 15.dp)) {
                if (wert.text.isEmpty()) Text(platzhalter, style = Schrift.text.copy(fontSize = 16.sp), color = Farbe.leise)
                inner()
            }
        })
}

@Composable
fun Feld(wert: String, onChange: (String) -> Unit, platzhalter: String, modifier: Modifier = Modifier,
         geheim: Boolean = false, tastatur: KeyboardType = KeyboardType.Text, symbol: ImageVector? = null,
         hintergrund: Color = Farbe.flaeche2, aktion: ImeAction = ImeAction.Default, onAktion: (() -> Unit)? = null,
         form: Shape = RoundedCornerShape(16.dp), mehrzeilig: Boolean = false, autofokus: Boolean = false) {
    // autofokus: Fenster mit einer Eingabe – gleich hinein, Tastatur kommt (wie beim Anlegen)
    val fokus = remember { androidx.compose.ui.focus.FocusRequester() }
    if (autofokus) LaunchedEffect(Unit) { kotlinx.coroutines.delay(200); runCatching { fokus.requestFocus() } }
    BasicTextField(
        wert, onChange, singleLine = !mehrzeilig, minLines = if (mehrzeilig) 4 else 1,
        textStyle = Schrift.text.copy(color = Farbe.text, fontSize = 16.sp),
        cursorBrush = SolidColor(Farbe.akzent),
        visualTransformation = if (geheim) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = tastatur, imeAction = aktion),
        keyboardActions = KeyboardActions(onAny = { onAktion?.invoke() }),
        modifier = modifier.then(if (autofokus) Modifier.focusRequester(fokus) else Modifier).fillMaxWidth().heightIn(min = 54.dp).clip(form).background(hintergrund),
        decorationBox = { inner ->
            Row(Modifier.padding(horizontal = 16.dp, vertical = 15.dp), verticalAlignment = if (mehrzeilig) Alignment.Top else Alignment.CenterVertically) {
                symbol?.let { Icon(it, null, tint = Farbe.leise, modifier = Modifier.size(22.dp)); Spacer(Modifier.width(12.dp)) }
                Box(Modifier.weight(1f)) {
                    if (wert.isEmpty()) Text(platzhalter, style = Schrift.text.copy(fontSize = 16.sp), color = Farbe.leise, maxLines = if (mehrzeilig) 3 else 1, overflow = TextOverflow.Ellipsis)
                    inner()
                }
            }
        }
    )
}

// ── Köpfe ──
// Schmale Kopfleiste, die beim Scrollen oben stehen bleibt: Zurück · Titel · Ort · rechts
@Composable
fun SchmaleLeiste(titel: String, unter: String?, zurueck: (() -> Unit)?, rechts: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (zurueck != null) RundKnopf(Symbole.Zurueck, "Zurück", onClick = zurueck) else Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(titel, style = Schrift.zeile.copy(fontWeight = FontWeight.SemiBold), color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            unter?.takeIf { it.isNotBlank() }?.let { Text(it, style = Schrift.mini, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        rechts()
    }
}

// Schmal: zurück · Titel/Untertitel · Symbolknöpfe (Betrachter, Editor, Werkzeuge)
@Composable
fun Kopfzeile(titel: String, unter: String? = null, zurueck: (() -> Unit)?, thema: Boolean = true, rechts: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (zurueck != null) RundKnopf(Symbole.Zurueck, "Zurück", Modifier.padding(start = 4.dp, end = 4.dp), onClick = zurueck)
        else Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f).padding(end = 4.dp)) {
            Text(titel, style = Schrift.titel.copy(fontSize = 18.sp, lineHeight = 23.sp), color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            unter?.let { Text(it, style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        // Hell/Dunkel auch auf Unterseiten (nicht in geöffneten Dateien – die schalten nur ihren Inhalt)
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) { if (thema && zurueck != null) ThemaKnopf(); rechts() }
    }
}

// Groß: Knopfzeile oben, darunter Pfad und großer Titel (Ordner, Offline, Konto)
@Composable
fun GrossKopf(titel: String, ueber: String? = null, unter: String? = null, zurueck: (() -> Unit)? = null,
              obenLeiste: Boolean = true, rechts: @Composable RowScope.() -> Unit = {}) {
    Column(Modifier.fillMaxWidth()) {
        if (!obenLeiste) Spacer(Modifier.height(28.dp))
        else Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (zurueck != null) RundKnopf(Symbole.Zurueck, "Zurück", hintergrund = Farbe.flaeche, onClick = zurueck)
            Spacer(Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) { if (zurueck != null) ThemaKnopf(); rechts() }
        }
        Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 4.dp)) {
            ueber?.let { Text(it, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            Text(titel, style = Schrift.anzeige, color = Farbe.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            unter?.let { Text(it, style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp)) }
        }
    }
}

@Composable
fun AbschnittTitel(text: String, modifier: Modifier = Modifier, rechts: (@Composable () -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(start = 22.dp, end = 16.dp, top = 22.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = Schrift.abschnitt, color = Farbe.text, modifier = Modifier.weight(1f))
        rechts?.invoke()
    }
}

// ── Listen in Gruppen: außen groß gerundet, innen fast eckig, 3 dp Abstand ──
fun gruppenForm(i: Int, n: Int): Shape {
    val gross = 24.dp; val klein = 6.dp
    val oben = if (i == 0) gross else klein
    val unten = if (i == n - 1) gross else klein
    return RoundedCornerShape(topStart = oben, topEnd = oben, bottomStart = unten, bottomEnd = unten)
}

@Composable
fun Zeile(titel: String, unter: String, form: Shape, onClick: () -> Unit, onLang: (() -> Unit)? = null, markiert: Boolean = false,
          fuehrend: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).antippen(form = form, federn = false, lang = onLang, onClick = onClick)
            .background(Farbe.flaeche).padding(start = 12.dp, end = if (onLang != null) 4.dp else 16.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        fuehrend()
        Column(Modifier.weight(1f)) {
            Text(titel, style = Schrift.zeile, color = Farbe.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (unter.isNotBlank()) Text(unter, style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp))
        }
        if (markiert) OfflineZeichen()
        onLang?.let { RundKnopf(Symbole.Mehr, "Aktionen", farbe = Farbe.leise, onClick = it) }
    }
}

@Composable
fun OfflineZeichen(modifier: Modifier = Modifier) =
    Icon(Symbole.OfflineVoll, "offline verfügbar", tint = Farbe.gruen, modifier = modifier.size(20.dp))

// Symbol des Dateityps auf getönter Fläche
@Composable
fun TypKachel(art: Art, groesse: Dp = 48.dp, symbolGroesse: Dp = 24.dp, form: Shape = RoundedCornerShape(groesse * 0.33f)) {
    val (fl, sy) = typFarben(art)
    Box(Modifier.size(groesse).clip(form).background(fl), contentAlignment = Alignment.Center) {
        Icon(typSymbol(art), null, tint = sy, modifier = Modifier.size(symbolGroesse))
    }
}

@Composable
fun BibKachel(b: Bibliothek, groesse: Dp = 48.dp) {
    val (fl, sy) = when {
        b.verschluesselt -> typFarben(Art.SONSTIGE)
        b.geteilt -> typFarben(Art.BILD)
        else -> typFarben(Art.ORDNER)
    }
    Box(Modifier.size(groesse).clip(RoundedCornerShape(groesse * 0.33f)).background(fl), contentAlignment = Alignment.Center) {
        Icon(if (b.verschluesselt) Symbole.Schloss else if (b.geteilt) Symbole.Geteilt else Symbole.Ordner, null, tint = sy, modifier = Modifier.size(24.dp))
    }
}

// ── Zustände ──
// Leer oder Fehler: großes Symbol im getönten Kreis, Titel, Erklärung, ggf. ein Knopf
@Composable
fun Leer(symbol: ImageVector, titel: String, text: String? = null, farbe: Color = Farbe.akzent, flaeche: Color = Farbe.akzentFlaeche,
         aktion: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 24.dp), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(88.dp).clip(CircleShape).background(flaeche), contentAlignment = Alignment.Center) {
            Icon(symbol, null, tint = farbe, modifier = Modifier.size(40.dp))
        }
        Text(titel, style = Schrift.abschnitt, color = Farbe.text, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 20.dp))
        text?.let { Text(it, style = Schrift.text, color = Farbe.leise, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp)) }
        aktion?.let { Box(Modifier.padding(top = 20.dp)) { it() } }
    }
}

@Composable
fun FehlerAnzeige(text: String, titel: String = "Nicht geladen") =
    Leer(Symbole.Fehler, titel, text, Farbe.rot, Farbe.rotFlaeche)

@Composable
fun Hinweis(text: String, farbe: Color = Farbe.leise) {
    Text(text, style = Schrift.klein, color = farbe, modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp))
}

// Hinweisband oben im Inhalt (Hochladen läuft, umbenannt + Rückgängig …)
@Composable
fun Band(text: String, symbol: ImageVector, farbe: Color, flaeche: Color, fortschritt: Float? = null, aktion: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(20.dp)).background(flaeche)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(symbol, null, tint = farbe, modifier = Modifier.size(22.dp))
            Text(text, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = Farbe.text, modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            aktion?.invoke()
        }
        fortschritt?.let { f ->
            Box(Modifier.fillMaxWidth().height(4.dp).background(farbe.copy(alpha = 0.2f))) {
                Box(Modifier.fillMaxWidth(f.coerceIn(0f, 1f)).height(4.dp).background(farbe))
            }
        }
    }
}

// Lädt: pulsierende Platzhalterzeilen in der Form der echten Liste – nichts springt beim Laden
@Composable
fun LadeZeilen(anzahl: Int = 6) {
    val t = rememberInfiniteTransition(label = "laden")
    val a by t.animateFloat(0.45f, 0.9f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "puls")
    Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        repeat(anzahl) { i ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(gruppenForm(i, anzahl)).background(Farbe.flaeche)
                .padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).background(Farbe.flaeche2.copy(alpha = a)))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.width((120 + (i * 37) % 90).dp).height(12.dp).clip(CircleShape).background(Farbe.flaeche2.copy(alpha = a)))
                    Box(Modifier.width(80.dp).height(10.dp).clip(CircleShape).background(Farbe.flaeche2.copy(alpha = a * 0.8f)))
                }
            }
        }
    }
}

@Composable
fun Kreisel(groesse: Dp = 40.dp, farbe: Color = Farbe.akzent) =
    CircularProgressIndicator(Modifier.size(groesse), color = farbe, strokeWidth = 3.5.dp, trackColor = farbe.copy(alpha = 0.18f),
        strokeCap = androidx.compose.ui.graphics.StrokeCap.Round)

// ── Meldungen: dunkle Leiste unten, verschwindet nach 4 s; optional mit Aktion ──
data class Meldung(val text: String, val aktion: String? = null, val tun: (() -> Unit)? = null, val id: Long = System.nanoTime())

object Meldungen {
    val aktuell = mutableStateOf<Meldung?>(null)
    fun zeigen(text: String, aktion: String? = null, tun: (() -> Unit)? = null) { aktuell.value = Meldung(text, aktion, tun) }
}

@Composable
fun MeldungsLeiste(modifier: Modifier = Modifier) {
    val m = Meldungen.aktuell.value
    m?.let { LaunchedEffect(it.id) { delay(if (it.aktion != null) 6000 else 4000); if (Meldungen.aktuell.value?.id == it.id) Meldungen.aktuell.value = null } }
    // Beim Ausblenden die letzte Meldung weiter zeigen, sonst verschwindet sie ohne Bewegung
    val letzte = remember { mutableStateOf<Meldung?>(null) }
    if (m != null && letzte.value?.id != m.id) letzte.value = m
    AnimatedVisibility(m != null, modifier, enter = slideInVertically { it / 2 } + fadeIn(), exit = slideOutVertically { it / 2 } + fadeOut()) {
        val z = letzte.value ?: return@AnimatedVisibility
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).clip(RoundedCornerShape(16.dp)).background(Farbe.umgekehrt)
            .antippen(form = RoundedCornerShape(16.dp), federn = false) { Meldungen.aktuell.value = null }
            .padding(start = 18.dp, end = 6.dp).heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(z.text, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = Farbe.aufUmgekehrt, modifier = Modifier.weight(1f).padding(vertical = 12.dp))
            if (z.aktion != null) Text(z.aktion, style = Schrift.knopf, color = Farbe.akzentUmgekehrt,
                modifier = Modifier.antippen(form = CircleShape) { Meldungen.aktuell.value = null; z.tun?.invoke() }.padding(horizontal = 14.dp, vertical = 12.dp))
            else Spacer(Modifier.width(12.dp))
        }
    }
}

// ── Blatt von unten (Aktionen, Ordnermenü) ──
@OptIn(ExperimentalMaterial3Api::class)
@Composable
// scrollen = false für Blätter, die selbst eine scrollende Liste enthalten (sonst Scrollen im Scrollen → Absturz)
fun Blatt(schliessen: () -> Unit, scrollen: Boolean = true, inhalt: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = schliessen, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Farbe.flaeche, contentColor = Farbe.text, shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = { BottomSheetDefaults.DragHandle(color = Farbe.leise.copy(alpha = 0.4f)) },
        scrimColor = Color.Black.copy(alpha = 0.45f), tonalElevation = 0.dp,
    // scrollbar: lange Blätter (z. B. „Cloud verbinden“) wurden sonst am unteren Rand abgeschnitten
    ) { Column(Modifier.fillMaxWidth().then(if (scrollen) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(bottom = 16.dp)) { inhalt() } }
}

@Composable
fun BlattKopf(titel: String, unter: String?, fuehrend: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        fuehrend()
        Column(Modifier.weight(1f)) {
            Text(titel, style = Schrift.zeile.copy(fontSize = 17.sp), color = Farbe.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            unter?.let { Text(it, style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
fun BlattPunkt(symbol: ImageVector, titel: String, farbe: Color = Farbe.text, aktiv: Boolean = true, unter: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().antippen(aktiv, federn = false, onClick = onClick).padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        val f = if (aktiv) farbe else farbe.copy(alpha = 0.4f)
        Icon(symbol, null, tint = if (farbe == Farbe.text) Farbe.leise.copy(alpha = if (aktiv) 1f else 0.4f) else f, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f)) {
            Text(titel, style = Schrift.zeile.copy(fontWeight = FontWeight.Medium), color = f)
            unter?.let { Text(it, style = Schrift.klein, color = Farbe.leise) }
        }
    }
}

// ── Fenster in der Mitte (Rückfragen, Kennwort) ──
@Composable
fun Fenster(schliessen: () -> Unit, titel: String, symbol: ImageVector? = null, text: String? = null,
            inhalt: @Composable ColumnScope.() -> Unit) {
    // eigene Breite statt der des Systems: auf schmalen Handys sonst am Rand abgeschnitten
    Dialog(onDismissRequest = schliessen, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.padding(horizontal = 24.dp).widthIn(max = 440.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Farbe.flaeche).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            symbol?.let { Icon(it, null, tint = Farbe.akzent, modifier = Modifier.size(28.dp)) }
            Text(titel, style = Schrift.titel, color = Farbe.text)
            text?.let { Text(it, style = Schrift.text, color = Farbe.leise) }
            inhalt()
        }
    }
}

@Composable
// Knöpfe unten im Fenster: rechtsbündig; reicht die Breite nicht (schmale Handys), brechen sie um statt abgeschnitten zu werden
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
fun FensterKnoepfe(inhalt: @Composable RowScope.() -> Unit) {
    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) { inhalt() }
}

// Eingabefeld mit Namen darüber – in Formularen, damit man auch ausgefüllt noch sieht, was wohin gehört
@Composable
fun FeldMitName(name: String, wert: String, onChange: (String) -> Unit, platzhalter: String = name, tastatur: KeyboardType = KeyboardType.Text,
                mehrzeilig: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(name, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = Farbe.leise, modifier = Modifier.padding(start = 4.dp))
        Feld(wert, onChange, platzhalter, tastatur = tastatur, mehrzeilig = mehrzeilig)
    }
}

// Schalter mit Beschriftung (ganze Zeile antippbar)
@Composable
fun Schalter(titel: String, an: Boolean, modifier: Modifier = Modifier, unter: String? = null, setzen: (Boolean) -> Unit) {
    Row(modifier.fillMaxWidth().antippen(form = RoundedCornerShape(16.dp), federn = false) { setzen(!an) }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(titel, style = Schrift.zeile, color = Farbe.text)
            unter?.let { Text(it, style = Schrift.klein, color = Farbe.leise, modifier = Modifier.padding(top = 2.dp)) }
        }
        Switch(an, setzen, colors = SwitchDefaults.colors(
            checkedThumbColor = Farbe.aufAkzent, checkedTrackColor = Farbe.akzent, checkedBorderColor = Farbe.akzent,
            uncheckedThumbColor = Farbe.leise, uncheckedTrackColor = Farbe.flaeche2, uncheckedBorderColor = Farbe.leise.copy(alpha = 0.6f)))
    }
}

// Karte: weiße/dunkle Fläche mit großen Ecken, für Abschnitte in Werkzeugen und im Konto
@Composable
fun Karte(modifier: Modifier = Modifier, inhalt: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(24.dp)).background(Farbe.flaeche).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) { inhalt() }
}

// Platz unter Listen für den schwebenden Knopf
val innen = PaddingValues(top = 4.dp, bottom = 112.dp)

// ── Herunterziehen zum Aktualisieren: fragt den Server neu ab. Der Kreisel zeigt höchstens ein paar Sekunden;
// längere Arbeit (Einlesen) zeigt danach ihr eigenes Band.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Aktualisieren(aktion: suspend () -> Unit, modifier: Modifier = Modifier, inhalt: @Composable BoxScope.() -> Unit) {
    val scope = rememberCoroutineScope()
    var laeuft by remember { mutableStateOf(false) }
    val zustand = androidx.compose.material3.pulltorefresh.rememberPullToRefreshState()
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(laeuft, {
        laeuft = true
        scope.launch {
            val anfang = System.currentTimeMillis()
            kotlinx.coroutines.withTimeoutOrNull(4000) { runCatching { aktion() }.onFailure { Meldungen.zeigen("Nicht aktualisiert: ${if (it is java.io.IOException) "keine Verbindung zur Cloud" else it.message}") } }
            val rest = 500 - (System.currentTimeMillis() - anfang)
            if (rest > 0) delay(rest)
            laeuft = false
        }
    }, modifier.fillMaxSize(), state = zustand, indicator = {
        androidx.compose.material3.pulltorefresh.PullToRefreshDefaults.Indicator(state = zustand, isRefreshing = laeuft,
            modifier = Modifier.align(Alignment.TopCenter), containerColor = Farbe.flaeche, color = Farbe.akzent)
    }, content = inhalt)
}
