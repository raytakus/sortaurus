package de.herdenzentrale.cloud

import android.graphics.Color as AColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import java.util.Locale

// ── Karte: Fotos mit GPS-Angaben als Punkte (gebündelt mit Anzahl). Offene Kartendaten: OpenFreeMap (OpenStreetMap), MapLibre ──
// Kein Google, kein Schlüssel. Ausschnitt antippen → Fotos in diesem Gebiet.
object FotoKarte {
    const val HELL = "https://tiles.openfreemap.org/styles/positron"
    const val DUNKEL = "https://tiles.openfreemap.org/styles/dark"
    // letzter Ausschnitt (solange die App läuft) – Zurück aus den Fotos landet wieder dort
    @Volatile var kamera: org.maplibre.android.camera.CameraPosition? = null
    @Volatile var aktiv = false
    var merken: () -> Unit = {}
}

@Composable
fun FotoKarteSeite(oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val c = LocalContext.current
    val lebenszyklus = LocalLifecycleOwner.current.lifecycle
    val mitOrt = remember(Fotos.alle) { Fotos.alle.filter { it.foto.lat != null && it.foto.lon != null } }
    var gebiet by remember { mutableStateOf<LatLngBounds?>(null) }
    var fehler by remember { mutableStateOf(false) }
    val imGebiet = remember(gebiet, mitOrt) { gebiet?.let { g -> mitOrt.count { g.contains(LatLng(it.foto.lat!!, it.foto.lon!!)) } } ?: mitOrt.size }
    val dunkel = Thema.dunkel
    val akzent = if (dunkel) 0xFF8A7DFF.toInt() else 0xFF5B4CF5.toInt()
    val karte = remember {
        MapLibre.getInstance(c.applicationContext)
        MapView(c).apply { onCreate(null) }
    }
    DisposableEffect(lebenszyklus) {
        val beobachter = LifecycleEventObserver { _, ereignis ->
            when (ereignis) {
                Lifecycle.Event.ON_START -> karte.onStart(); Lifecycle.Event.ON_RESUME -> karte.onResume()
                Lifecycle.Event.ON_PAUSE -> karte.onPause(); Lifecycle.Event.ON_STOP -> karte.onStop()
                else -> {}
            }
        }
        lebenszyklus.addObserver(beobachter)
        if (lebenszyklus.currentState.isAtLeast(Lifecycle.State.STARTED)) karte.onStart()
        if (lebenszyklus.currentState.isAtLeast(Lifecycle.State.RESUMED)) karte.onResume()
        // beim Abbauen meldet die Karte womöglich noch eine Position (ganze Welt) – die darf den gemerkten Ausschnitt nicht überschreiben
        onDispose { FotoKarte.aktiv = false; lebenszyklus.removeObserver(beobachter); karte.onPause(); karte.onStop(); karte.onDestroy() }
    }
    DisposableEffect(karte, dunkel) {
        karte.addOnDidFailLoadingMapListener { fehler = true }
        karte.addOnDidFinishLoadingStyleListener { fehler = false }
        karte.getMapAsync { map ->
            map.uiSettings.isRotateGesturesEnabled = false
            map.uiSettings.isTiltGesturesEnabled = false
            map.setStyle(Style.Builder().fromUri(if (dunkel) FotoKarte.DUNKEL else FotoKarte.HELL)) { style ->
                val punkte = FeatureCollection.fromFeatures(mitOrt.map { e ->
                    Feature.fromGeometry(Point.fromLngLat(e.foto.lon!!, e.foto.lat!!)).apply { addStringProperty("k", e.schluessel) }
                })
                style.addSource(GeoJsonSource("fotos", punkte, GeoJsonOptions().withCluster(true).withClusterMaxZoom(15).withClusterRadius(48)))
                style.addLayer(CircleLayer("buendel", "fotos").withFilter(Expression.has("point_count")).withProperties(
                    PropertyFactory.circleColor(akzent), PropertyFactory.circleOpacity(0.9f),
                    PropertyFactory.circleStrokeColor(AColor.WHITE), PropertyFactory.circleStrokeWidth(2f),
                    PropertyFactory.circleRadius(Expression.step(Expression.get("point_count"), Expression.literal(16f),
                        Expression.stop(10, 20f), Expression.stop(100, 26f), Expression.stop(1000, 32f)))))
                style.addLayer(SymbolLayer("anzahl", "fotos").withFilter(Expression.has("point_count")).withProperties(
                    PropertyFactory.textField(Expression.toString(Expression.get("point_count_abbreviated"))),
                    PropertyFactory.textFont(arrayOf("Noto Sans Regular")), PropertyFactory.textSize(13f), PropertyFactory.textColor(AColor.WHITE),
                    PropertyFactory.textAllowOverlap(true), PropertyFactory.textIgnorePlacement(true)))
                style.addLayer(CircleLayer("punkt", "fotos").withFilter(Expression.not(Expression.has("point_count"))).withProperties(
                    PropertyFactory.circleColor(akzent), PropertyFactory.circleRadius(8f),
                    PropertyFactory.circleStrokeColor(AColor.WHITE), PropertyFactory.circleStrokeWidth(2f)))
                // Zurück von den Fotos: genau dort weiter, wo man war (Ausschnitt und Zoom); nur beim ersten Öffnen auf alle Fotos einpassen
                val zuletzt = FotoKarte.kamera
                FotoKarte.aktiv = true
                if (zuletzt != null) {
                    map.moveCamera(CameraUpdateFactory.newCameraPosition(zuletzt))
                    // falls der Kartenstil danach noch seinen eigenen Startausschnitt setzt: kurz darauf noch einmal
                    karte.postDelayed({ if (FotoKarte.aktiv) runCatching { map.moveCamera(CameraUpdateFactory.newCameraPosition(zuletzt)) } }, 250)
                }
                else if (mitOrt.size > 1) {
                    val b = LatLngBounds.Builder(); mitOrt.forEach { b.include(LatLng(it.foto.lat!!, it.foto.lon!!)) }
                    runCatching { map.moveCamera(CameraUpdateFactory.newLatLngBounds(b.build(), 80)) }
                } else mitOrt.firstOrNull()?.let { map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(it.foto.lat!!, it.foto.lon!!), 12.0)) }
                gebiet = map.projection.visibleRegion.latLngBounds
            }
            map.addOnCameraIdleListener {
                gebiet = map.projection.visibleRegion.latLngBounds
                if (FotoKarte.aktiv && karte.width > 0 && karte.height > 0) FotoKarte.kamera = map.cameraPosition
            }
            FotoKarte.merken = { if (karte.width > 0) FotoKarte.kamera = map.cameraPosition }
            map.addOnMapClickListener { ort ->
                val stelle = map.projection.toScreenLocation(ort)
                val treffer = map.queryRenderedFeatures(stelle, "buendel", "punkt").firstOrNull() ?: return@addOnMapClickListener false
                if (treffer.hasProperty("point_count")) {
                    val quelle = map.style?.getSourceAs<GeoJsonSource>("fotos")
                    val zoom = runCatching { quelle?.getClusterExpansionZoom(treffer) }.getOrNull()?.toDouble() ?: (map.cameraPosition.zoom + 2)
                    val p = treffer.geometry() as? Point
                    if (p != null) map.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(p.latitude(), p.longitude()), zoom))
                } else treffer.getStringProperty("k")?.let { FotoKarte.kamera = map.cameraPosition; oeffnen(FotoSeite.Vollbild("zeit", it)) }
                true
            }
        }
        onDispose { }
    }
    Column(Modifier.fillMaxSize()) {
        Kopfzeile("Karte", if (mitOrt.isEmpty()) "Keine Fotos mit Ortsangaben" else "${mitOrt.size} Fotos mit Ortsangaben", zurueck)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView({ karte }, Modifier.fillMaxSize())
            if (fehler) Text("Die Karte braucht eine Internetverbindung (Kartendaten von OpenFreeMap).", style = Schrift.klein, color = Farbe.rot,
                modifier = Modifier.align(Alignment.TopCenter).padding(16.dp).clip(RoundedCornerShape(16.dp)).background(Farbe.flaeche).padding(14.dp))
            if (mitOrt.isNotEmpty()) Row(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp).fillMaxWidth()
                .clip(RoundedCornerShape(24.dp)).background(Farbe.flaeche).padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Im Ausschnitt", style = Schrift.klein, color = Farbe.leise)
                    Text("$imGebiet ${if (imGebiet == 1) "Foto" else "Fotos"}", style = Schrift.zeile, color = Farbe.text)
                }
                Knopf("Ansehen", art = KnopfArt.HAUPT, aktiv = imGebiet > 0) {
                    FotoKarte.merken()
                    val g = gebiet
                    if (g == null) oeffnen(FotoSeite.Liste("gps", "Fotos mit Ort"))
                    else oeffnen(FotoSeite.Liste("gebiet:" + listOf(g.latitudeSouth, g.longitudeWest, g.latitudeNorth, g.longitudeEast).joinToString(",") { "%.5f".format(Locale.US, it) }, "Kartenausschnitt"))
                }
            }
        }
    }
}
