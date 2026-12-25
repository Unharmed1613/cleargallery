# Was beim Teilen in der Datei bleibt

Geprüft am 25.12.2026 für Version 1.2. Bei allen geprüften Dateien fehlen Ort, Hersteller und Modell in der bereinigten Kopie, und Bild und Ton sind unverändert. 100 Fotos zu bereinigen dauert rund 10 Sekunden und liegt damit genau an der Grenze des Ziels. Was offen blieb, steht am Ende.

## Gerät und Testdateien

- Emulator `Clearapps_Dev_Pixel_9` (Pixel 9, 3072 MB Arbeitsspeicher), Debug-Build des Stands 831e47f, Deutsch, dunkles Design.
- Auf dem Emulator liefen gleichzeitig Tests anderer Apps. cleargallery lief deshalb auf einem eigenen virtuellen Bildschirm mit 1080 x 2160 Pixeln. „Gedreht“ heißt hier: Breite und Höhe dieses Bildschirms vertauscht.
- `tools/make-test-media.py --share` erzeugt zwölf Dateien, alle mit Ort am Brandenburger Tor, Hersteller „cleargallery-maker“ und Modell „cleargallery-model“. Ausnahme ist das GIF: Es trägt nur Hersteller und Modell in einem Kommentar.
- Dazu kamen ein selbst gebautes Ultra-HDR-Foto und ein zweites `share-large.jpg` mit anderen Farben in einem zweiten Ordner. Beide erzeugt das Skript nicht.

## Art der Prüfung

Alle 14 Dateien zusammen ausgewählt und geteilt, bis Android fragt, an welche App sie gehen. Dort zurück, es wurde nichts verschickt. Die Kopien mit `run-as` aus `cache/share` geholt und auf dem PC geprüft:

- Suche nach Hersteller, Modell, Koordinaten, XMP und der Jahreszahl 2026 in den Bytes der Datei, dazu EXIF und GPS mit Pillow und die Angaben aus `ffprobe`.
- Bilder: jeder Bildpunkt verglichen, aufrecht gedreht, beim GIF alle drei Bilder. HEIC mit `ffmpeg` dekodiert.
- Videos: jedes Bild und jeder Tonabschnitt mit `ffmpeg` dekodiert und die Prüfsummen verglichen.

## Bereinigt, Größe „Original“

| Datei | Angaben in der Kopie | Bild und Ton |
|---|---|---|
| JPEG mit EXIF, XMP und angehängtem Video | keine, Video ist weg | gleich |
| JPEG mit Drehung 6 | nur die Drehung | gleich |
| PNG mit `eXIf`, `tEXt` und XMP | keine | gleich |
| PNG mit Transparenz | keine | gleich |
| WebP mit EXIF und XMP | keine | gleich |
| HEIC mit EXIF und XMP | keine | gleich, Android zeigt es vorher und nachher |
| GIF mit Kommentar | keine | gleich, 3 Bilder |
| JPEG 6000 x 4000, zweimal mit gleichem Namen | keine | gleich, beide kommen an |
| Ultra HDR | keine, die Gain Map ist auch weg | sichtbares Bild gleich |
| MP4 | keine | gleich, 100 Bilder, kein Fehler |
| MOV | keine | gleich, 100 Bilder, kein Fehler |
| WebM und TIFF (als DNG benannt) | Rückfrage „2 Elemente lassen sich nicht bereinigen“ | „Ohne sie teilen“ gibt 12 Dateien weiter, „Unverändert teilen“ alle 14 |

## Größe „Verkleinert“

| Was | Bereinigt | Bereinigen ausgeschaltet |
|---|---|---|
| 6000 x 4000 | 2048 x 1365, keine Angaben | 2048 x 1365, Ort, Hersteller, Modell und Datum sind da |
| Hochkantes Foto mit Drehung 6 | 1536 x 2048, aufrecht, keine Angaben | aufrecht, Angaben sind da |
| PNG mit Transparenz, 3000 x 3000 | 2048 x 2048, durchsichtig, keine Angaben | durchsichtig, Angaben sind da |
| Ultra HDR | keine Angaben, keine Gain Map | Angaben sind da, die Gain Map bleibt |
| GIF | unverändert groß und bewegt | geht als Original hinaus |
| Schon kleine Fotos und Videos | wie bei „Original“ bereinigt | gehen als Original hinaus |
| WebM | Rückfrage | geht als Original hinaus |
| TIFF | fehlt, mit der Meldung „1 Element ließ sich nicht vorbereiten“ | fehlt ebenfalls (13 von 14 kommen an) |

Das TIFF kann Android nicht dekodieren und deshalb nicht verkleinern. Es wird dann ohne Rückfrage weggelassen.

Bei ausgeschaltetem Bereinigen und „Original“ entsteht keine Kopie, alle 14 Dateien werden angeboten.

## Unterbrechen

| Was | Ergebnis |
|---|---|
| Video mit 1,3 GB: während des Vorbereitens eine andere App nach vorn geholt, nach dem Ende zurück | Auswahl der Ziel-App erscheint nach der Rückkehr, genau einmal |
| 100 Fotos: gedreht, zurückgedreht, andere App nach vorn, zurück | Fortschritt läuft weiter, Auswahl genau einmal mit 100 Bildern |
| Abbrechen, beim Video und bei 100 Fotos | der Ordner in `cache/share` ist weg, die Auswahl der Bilder bleibt |

## Ansichten

| Was | Ergebnis |
|---|---|
| Einstellungen im Blatt nach dem Drehen | bleiben |
| Blatt neu geöffnet | wieder Bereinigen an und „Original“ |
| Blatt, Schrift 200 %, hochkant und gedreht | alles lesbar, gedreht lässt es sich bis „Teilen“ rollen |
| „Verkleinert“, Schrift 200 %, 411 dp breit | passt in eine Zeile |
| „Verkleinert“, Schrift 200 %, 360 dp breit | bricht nicht um, aber das letzte „t“ stößt an den runden Rand |
| Rückfrage, Schrift 200 %, hochkant und gedreht | die drei Knöpfe stehen untereinander, der Text darüber rollt |
| Fortschritt, Schrift 200 %, hochkant und gedreht | alles lesbar |

## Tempo

Fotos mit 4000 x 3000 Pixeln und 4,4 MB aus `tools/make-test-media.py --tempo`. Gemessen vom Beginn der Vorbereitung (die Zeit steht im Namen des Ordners in `cache/share`) bis zum Aufruf der Auswahl in `logcat`. Die kurze Zeit zwischen Antippen und Beginn fehlt darin.

| Was | Ziel | Ergebnis |
|---|---|---|
| 100 Fotos bereinigen | unter 10 s | 9,7 / 9,9 / 10,3 / 11,4 s |
| Ein Foto bereinigen | unter 500 ms | 103 bis 235 ms, Median 129 ms, fünf Läufe |
| 100 Fotos bereinigen und verkleinern | nur messen | 12,8 / 14,0 s |

- Beim einzelnen Foto war die Auswahl nach 274 bis 501 ms zu sehen.
- Von den rund 10 Sekunden rechnet die App selbst 8,5 bis 9,7 Sekunden (Prozessorzeit). Es liegt also kaum am Speicher.
- Diese Werte entstanden bei mittlerer Last durch andere Tests (Load 5 bis 10). Bei hoher Last (Load 15 bis 20, Arbeitsspeicher voll) waren es 17 und 43 Sekunden für 100 Fotos, 44 Sekunden mit Verkleinern und 0,5 bis 2,3 Sekunden für ein Foto.
- Ein Debug-Build rechnet langsamer als der veröffentlichte. Der Release-Build wurde nicht gemessen.

## Offen

- Ob Android den Ort entfernt, wenn ein unbereinigtes Bild an eine App ohne `ACCESS_MEDIA_LOCATION` geht. Von den clear-Apps auf dem Emulator bietet sich nur die Mail-App für Bilder an, und die wurde nicht benutzt.
- Die Starttaste selbst. Statt ihrer kam eine andere App nach vorn; der Emulator war mit anderen Tests belegt.
- Der Inhalt der Kopie des Videos mit 1,3 GB wurde nicht verglichen, nur die kurzen Videos.
- Echte Aufnahmen von Kameras und iPhones, ein echtes DNG, AVIF und HEIC mit Kacheln. Alle Testdateien sind erzeugt.
- Helles Design, TalkBack, 500 Elemente auf einmal und ein echtes Gerät.
