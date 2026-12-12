package de.herdenzentrale.cloud

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

// ── Zoom: zwei Finger aufziehen, Doppeltipp schaltet zwischen ganzer Seite und 2,5-fach ──
class Zoom {
    var skala by mutableFloatStateOf(1f)
    var versatz by mutableStateOf(Offset.Zero)

    // Der Punkt unter den Fingern bleibt beim Zoomen stehen; verschieben nur bis zum Seitenrand
    fun anwenden(faktor: Float, pan: Offset, um: Offset, groesse: IntSize) {
        val neu = (skala * faktor).coerceIn(1f, 5f)
        val f = neu / skala
        val mitte = Offset(groesse.width / 2f, groesse.height / 2f)
        val o = versatz * f + (um - mitte) * (1 - f) + pan
        val maxX = groesse.width * (neu - 1) / 2
        val maxY = groesse.height * (neu - 1) / 2
        skala = neu
        versatz = if (neu == 1f) Offset.Zero else Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }

    fun zurueck() { skala = 1f; versatz = Offset.Zero }
}

// Ein Finger bei ganzer Seite gehört dem Blättern; zwei Finger oder gezoomt gehören dem Zoom
fun Modifier.zoombar(zoom: Zoom) = pointerInput(zoom) {
    var letzterTipp = 0L
    var letzterOrt = Offset.Zero
    awaitEachGesture {
        val runter = awaitFirstDown(requireUnconsumed = false)
        var bewegt = false
        var mehrere = false
        do {
            val e = awaitPointerEvent()
            if (e.changes.size > 1) mehrere = true
            if (mehrere || zoom.skala > 1f) {
                val faktor = e.calculateZoom()
                val pan = e.calculatePan()
                val um = e.calculateCentroid()
                if (um != Offset.Unspecified && um.isValid() && faktor.isFinite() && faktor > 0f && (faktor != 1f || pan != Offset.Zero)) zoom.anwenden(faktor, pan, um, size)
                e.changes.forEach { if (it.positionChanged()) it.consume() }
            }
            if ((e.changes[0].position - runter.position).getDistance() > viewConfiguration.touchSlop) bewegt = true
        } while (e.changes.any { it.pressed })
        // ungültige Werte (sollte nie passieren) nie stehen lassen – sonst ist das Bild weg
        if (!zoom.skala.isFinite() || !zoom.versatz.isValid()) zoom.zurueck()
        if (mehrere) android.util.Log.i("CloudTest", "Zoom-Ende skala=${zoom.skala} versatz=${zoom.versatz}")

        if (!bewegt && !mehrere) {
            val jetzt = runter.uptimeMillis
            if (jetzt - letzterTipp < viewConfiguration.doubleTapTimeoutMillis &&
                (runter.position - letzterOrt).getDistance() < 60.dp.toPx()) {
                if (zoom.skala > 1f) zoom.zurueck() else zoom.anwenden(2.5f, Offset.Zero, runter.position, size)
                letzterTipp = 0L
            } else {
                letzterTipp = jetzt
                letzterOrt = runter.position
            }
        }
    }
}
