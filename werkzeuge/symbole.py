# Holt Material-Symbole (Rounded, Stärke 400) und schreibt Symbole.kt
import re, sys, urllib.request, os
ZIEL = sys.argv[1]
CACHE = sys.argv[2]
LISTE = [
 ("Plus","add",0),("Aufraeumen","auto_fix_high",0),("Links","chevron_left",0),("Rechts","chevron_right",0),
 ("Gespeichert","cloud_done",0),("Offline","cloud_off",0),("Hochladen","cloud_upload",0),("Code","code",0),
 ("Dunkel","dark_mode",0),("Bearbeiten","edit",0),("Fett","format_bold",0),("Kursiv","format_italic",0),
 ("Liste","format_list_bulleted",0),("NummernListe","format_list_numbered",0),("Unterstrichen","format_underlined",0),
 ("Bild","image",0),("Tab","keyboard_tab",0),("Hell","light_mode",0),("Link","link",0),("Mehr","more_vert",0),
 ("Wiederholen","redo",0),("Suchen","search",0),("Ueberschrift","title",0),("Rueckgaengig","undo",0),("Vorschau","visibility",0),
 ("Ordner","folder",0),("OrdnerVoll","folder",1),("OrdnerOffen","folder_open",0),("Datei","description",0),("Pdf","picture_as_pdf",0),
 ("Film","movie",0),("Musik","music_note",0),("Html","html",0),("Sonstige","draft",0),("Geteilt","group",0),("Schloss","lock",0),
 ("Zurueck","arrow_back",0),("Hoch","upload",0),("OfflineFertig","check_circle",0),("OfflineVoll","check_circle",1),
 ("Herunterladen","download",0),("Haken","check",0),("Konto","person",0),("KontoVoll","person",1),
 ("Raster","grid_view",0),("ListenAnsicht","list",0),("DetailAnsicht","table_rows",0),("MiniaturAnsicht","apps",0),
 ("Sortieren","sort",0),("Teilen","share",0),("AndereApp","open_in_new",0),("Schliessen","close",0),("Abmelden","logout",0),
 ("Heim","home",0),("Unterwegs","public",0),("Wolke","cloud",1),("Abgleichen","sync",0),("Abspielen","play_arrow",1),
 ("KastenAn","check_box",1),("KastenAus","check_box_outline_blank",0),("Speichern","save",0),("Loeschen","delete",0),
 ("Ausfuellen","edit_note",0),("Aufklappen","expand_more",0),("Zuklappen","expand_less",0),("Automatisch","contrast",0),
 ("Server","dns",0),("Fehler","error",0),("NichtsGefunden","search_off",0),("Umbrechen","wrap_text",0),("Info","info",0),
 ("Speicher","download_for_offline",0),("Antippen","touch_app",0),("Textfeld","text_fields",0),("Zeichnen","draw",0),("Unterschrift","signature",0),
 ("Zufall","shuffle",0),("WiederholenAlle","repeat",0),("WiederholenEins","repeat_one",0),("Weiter","skip_next",1),("Vorher","skip_previous",1),
 ("Pause","pause",1),("Herz","favorite",0),("HerzVoll","favorite",1),("PlaylistNeu","playlist_add",0),("Warteschlange","queue_music",0),
 ("AlsNaechstes","queue_play_next",0),("AlbumSymbol","album",0),("Timer","bedtime",0),("Tempo","speed",0),("Songtext","lyrics",0),
 ("Equalizer","equalizer",0),("Bibliothek","library_music",0),("BibliothekVoll","library_music",1),("Einstellungen","settings",0),
 ("Hoerbuch","auto_stories",0),("Ziehen","drag_handle",0),("Vor30","forward_30",0),("Zurueck10","replay_10",0),("Runter","keyboard_arrow_down",0),
 ("PlaylistEntfernen","playlist_remove",0),("Funkeln","auto_awesome",0),("Genre","style",0),("Mikrofon","mic",0),("MusikVoll","music_note",1),
 ("Neu","new_releases",0),("Verlauf","history",0),("Radio","radio",0),
 ("OrdnerNeu","create_new_folder",0),("BibliothekNeu","library_add",0),
 ("FilmVoll","movie",1),("Kino","theaters",0),("Erinnerungen","video_library",0),("Kind","child_care",0),("Ort","location_on",0),
 ("Kalender","calendar_month",0),("Stern","star",1),("Untertitel","subtitles",0),("Tonspur","record_voice_over",0),
 ("BildImBild","picture_in_picture_alt",0),("Zoom","fit_screen",0),("Helligkeit","brightness_6",0),("Lautstaerke","volume_up",0),
 ("Vor10","forward_10",0),("Fernseher","tv",0),("Cast","cast",0),("CastVerbunden","cast_connected",0),("Spiegeln","screen_share",0),
 ("Entsperrt","lock_open",0),("VonVorn","replay",0),("Ungesehen","visibility_off",0),("FilmAb","movie_filter",0),("Trailer","smart_display",0),
 ("Gesehen","check_circle",1),("Bearbeitet","edit_note",0),("Handy","smartphone",0),
 ("Sammlung","collections_bookmark",0),("SammlungVoll","collections_bookmark",1),("Rezept","restaurant",0),("Werkzeug","home_repair_service",0),
 ("Vertrag","contract",0),("Buch","menu_book",0),("Glocke","notifications",0),("Anheften","push_pin",0),("Etikett","sell",0),
 ("Uhr","schedule",0),("SternLeer","star",0),("Kategorie","category",0),("Notiz","sticky_note_2",0),("Strichcode","barcode",0),("Zahl","numbers",0),
 ("Foto","photo_library",0),("FotoVoll","photo_library",1),("Album","photo_album",0),("AlbumNeu","add_photo_alternate",0),
 ("Kamera","photo_camera",0),("Selfie","camera_front",0),("Screenshot","screenshot_monitor",0),("Panorama","panorama",0),
 ("Wiederherstellen","restore_from_trash",0),("Kreis","radio_button_unchecked",0),("Blende","camera",0),("Ereignis","event",0),
 ("Anpassen","tune",0),("Zuschneiden","crop_rotate",0),("Filter","photo_filter",0),("Drehen","rotate_90_degrees_ccw",0),
 ("Spiegeln2","flip",0),("Begradigen","straighten",0),("Pinsel","brush",0),("Textmarker","ink_highlighter",0),("Vergleichen","compare",0),
 ("Karte","map",0),("Person","face",0),("Bewegt","motion_photos_on",0),("Ausblenden","hide_image",0),("Stapel","burst_mode",0),
 ("MehrBereiche","more_horiz",0),("AlleWaehlen","select_all",0),("BildNeu","add_photo_alternate",1),
 ("Projekt","rocket_launch",0),("Scannen","document_scanner",0),("Checkliste","checklist",0),("Zitat","format_quote",0),
 ("Trennlinie","horizontal_rule",0),("NotizNeu","note_add",0),("Bildsuche","image_search",0),("DateiNeu","upload_file",0),
 ("Kopieren","content_copy",0),("Verschieben","drive_file_move",0),("Video","videocam",0),("Speicherplatz","data_usage",0),
 ("Zusammen","stacks",0),("Auswahl","check_circle",0),("Impression","slideshow",0),("ImpressionVoll","slideshow",1),("Note","music_note",0),
]
os.makedirs(CACHE, exist_ok=True)
def holen(name, voll):
    datei = f"{name}_fill1_24px.svg" if voll else f"{name}_24px.svg"
    pfad = os.path.join(CACHE, datei)
    if not os.path.exists(pfad):
        url = f"https://raw.githubusercontent.com/google/material-design-icons/master/symbols/web/{name}/materialsymbolsrounded/{datei}"
        with urllib.request.urlopen(url, timeout=20) as r: open(pfad, "wb").write(r.read())
    svg = open(pfad, encoding="utf-8").read()
    if 'viewBox="0 -960 960 960"' in svg: raster = 960
    elif 'viewBox' not in svg and 'width="24"' in svg: raster = 24   # ältere Dateien im 24er-Raster
    else: raise SystemExit(f"unerwartete viewBox: {name}")
    pfade = re.findall(r'<path[^>]*\sd="([^"]+)"', svg)
    if not pfade: raise SystemExit(f"kein Pfad: {name}")
    return raster, pfade
zeilen = []
for kt, name, voll in LISTE:
    raster, pf = holen(name, voll)
    args = ", ".join(f'"{p}"' for p in pf)
    zeilen.append(f'    val {kt} by lazy {{ symbol("{name}{"_voll" if voll else ""}", {raster}, {args}) }}')
kopf = '''package de.herdenzentrale.cloud

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

// ── Material Symbols Rounded (Google, Apache 2.0), Stärke 400 – erzeugt mit werkzeuge/symbole.py ──
// Neue Dateien: Raster 0…960 mit y von −960 bis 0 (die Gruppe schiebt sie ins Bild); einzelne ältere: Raster 24.
private fun symbol(name: String, raster: Int, vararg pfade: String): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, raster.toFloat(), raster.toFloat()).apply {
        addGroup(translationY = if (raster == 960) 960f else 0f)
        pfade.forEach { addPath(addPathNodes(it), fill = SolidColor(Color.Black)) }
        clearGroup()
    }.build()

object Symbole {
'''
open(ZIEL, "w", encoding="utf-8").write(kopf + "\n".join(zeilen) + "\n}\n")
print(len(LISTE), "Symbole geschrieben")
