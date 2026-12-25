# Was beim Teilen in der Datei bleibt

Geprüft am 25.12.2026 für Version 1.2. Bei allen geprüften Dateien fehlen Ort, Hersteller und Modell in der bereinigten Kopie, und Bild und Ton sind unverändert. 100 Fotos zu bereinigen dauert knapp 3 bis 6 Sekunden, je nachdem, was sonst auf dem Gerät läuft, das Ziel war unter 10. Was offen blieb, steht am Ende.

## Gerät und Testdateien

- Emulator `Clearapps_Dev_Pixel_9` (Pixel 9, 3072 MB Arbeitsspeicher), Deutsch, dunkles Design, wo nichts anderes steht.
- Drei Durchgänge: der erste mit dem Stand 831e47f, der zweite mit 6aadde8, der dritte kurz mit 15f7dc9 (Version 1.2, Nummer 3). Was nur im ersten geprüft wurde, ist mit „erster Durchgang“ gekennzeichnet, was im dritten dazukam, mit „dritter Durchgang“.
- Im zweiten Durchgang lief neben dem Debug-Build auch der Release-Code, siehe unten. Mit dem Stand des dritten wurde er nicht noch einmal geprüft.
- Auf dem Emulator liefen gleichzeitig Tests anderer Apps. cleargallery lief deshalb auf einem eigenen virtuellen Bildschirm mit 1080 x 2160 Pixeln. „Gedreht“ heißt hier: Breite und Höhe dieses Bildschirms vertauscht.
- `tools/make-test-media.py --share` erzeugt zwölf Dateien, alle mit Ort am Brandenburger Tor, Hersteller „cleargallery-maker“ und Modell „cleargallery-model“. Ausnahme ist das GIF: Es trägt nur Hersteller und Modell in einem Kommentar.
- Dazu kamen ein selbst gebautes Ultra-HDR-Foto und ein zweites `share-large.jpg` mit anderen Farben in einem zweiten Ordner. Beide erzeugt das Skript nicht.
- Im dritten Durchgang waren es zwölf Dateien, darunter neu ein AVIF, ein MP4 mit der Kennung `CAEP` (Canon) im `ftyp`, ein leeres und ein abgeschnittenes JPEG. Dazu kam ein Eintrag in der Mediathek, zu dem es keine Datei gibt.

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
| AVIF mit EXIF und XMP (dritter Durchgang) | keine | gleich, auf dem PC dekodiert |
| MP4 | keine | gleich, 100 Bilder, kein Fehler |
| MP4 mit `CAEP` als erster und als weiterer Kennung (dritter Durchgang) | keine, an beiden Stellen steht jetzt `isom` | gleich, 100 Bilder, kein Fehler |
| MOV | keine | gleich, 100 Bilder, kein Fehler |
| WebM und TIFF (als DNG benannt) | Rückfrage „2 Elemente lassen sich nicht bereinigen“ | „Nur die anderen teilen“ gibt 12 Dateien weiter, „Unverändert teilen“ alle 14 (Letzteres erster Durchgang, im dritten mit anderen Dateien wiederholt) |

Nach dieser Prüfung geändert: Manche Kameras tragen ihre eigene Kennung in die Dateiart ein (`ftyp`, zum Beispiel `CAEP` oder `niko`). Die Kopie nennt dort jetzt nur noch neutrale Kennungen. Geprüft ist das mit gebauten Dateien auf dem PC, nicht auf dem Emulator.

## Größe „Verkleinert“

| Was | Bereinigt | Bereinigen ausgeschaltet |
|---|---|---|
| 6000 x 4000 | 2048 x 1365, keine Angaben | 2048 x 1365, Ort, Hersteller, Modell und Datum sind da |
| Hochkantes Foto mit Drehung 6 | 1536 x 2048, aufrecht, keine Angaben | aufrecht, Angaben sind da |
| PNG mit Transparenz, 3000 x 3000 | 2048 x 2048, durchsichtig, keine Angaben | durchsichtig, Angaben sind da |
| Ultra HDR | keine Angaben, keine Gain Map | Angaben sind da, die Gain Map bleibt |
| GIF | unverändert groß und bewegt | geht als Original hinaus |
| Schon kleine Fotos und Videos | wie bei „Original“ bereinigt | gehen als Original hinaus |
| WebM und TIFF | Rückfrage | gehen als Original hinaus |

Das TIFF kann Android nicht dekodieren und deshalb nicht verkleinern. Im ersten Durchgang fiel es ohne Rückfrage weg, das ist behoben. Allein geteilt fragt die App ebenfalls nach, dann nur mit „Abbrechen“ und „Unverändert teilen“.

Bei ausgeschaltetem Bereinigen und „Original“ entsteht keine Kopie, alle 14 Dateien werden angeboten (erster Durchgang). Mit 500 Fotos auf einmal öffnet sich die Auswahl ebenfalls, ohne Absturz.

## Kaputte Dateien (dritter Durchgang)

| Datei | „Original“ | „Verkleinert“ |
|---|---|---|
| Abgeschnittenes JPEG | Rückfrage | Rückfrage |
| Leeres JPEG (0 Byte) | Rückfrage, „Unverändert teilen“ gibt die leere Datei weiter | „1 Element ließ sich nicht vorbereiten.“ |
| Eintrag ohne Datei | „1 Element ließ sich nicht vorbereiten.“ | ebenso |

Die übrigen Fotos gehen trotzdem hinaus. Die Meldung erscheint nach der Rückkehr aus der Auswahl, einmal, und kommt nach dem Drehen nicht wieder.

## Release-Code

Ein vorübergehender Build mit denselben R8-Einstellungen wie der Release, aber mit Debug-Signatur und eigenem Paketnamen. Damit die Kopien lesbar waren, war er als debuggable gekennzeichnet; der Programmcode (`classes.dex`) ist mit und ohne diese Kennzeichnung gleich.

- Alle 14 Dateien bereinigt mit „Original“ und unbereinigt mit „Verkleinert“: Die Kopien sind Byte für Byte gleich mit denen des Debug-Builds.
- Kein Absturz. Der Build ist wieder deinstalliert.

## Unterbrechen (erster Durchgang)

Das Abbrechen bei 100 Fotos mit „Verkleinert“ wurde im dritten Durchgang wiederholt, mit demselben Ergebnis.

| Was | Ergebnis |
|---|---|
| Video mit 1,3 GB: während des Vorbereitens eine andere App nach vorn geholt, nach dem Ende zurück | Auswahl der Ziel-App erscheint nach der Rückkehr, genau einmal |
| 100 Fotos: gedreht, zurückgedreht, andere App nach vorn, zurück | Fortschritt läuft weiter, Auswahl genau einmal mit 100 Bildern |
| Abbrechen, beim Video und bei 100 Fotos | der Ordner in `cache/share` ist weg, die Auswahl der Bilder bleibt |

## Ansichten

| Was | Ergebnis |
|---|---|
| Einstellungen im Blatt nach dem Drehen (erster und dritter Durchgang) | bleiben |
| Blatt neu geöffnet | wieder Bereinigen an und „Original“ |
| Blatt, Schrift 200 %, hochkant und gedreht (gedreht: erster Durchgang) | alles lesbar, gedreht lässt es sich bis „Teilen“ rollen |
| „Verkleinert“, Schrift 200 %, 411 dp breit (erster Durchgang) | passt in eine Zeile |
| „Verkleinert“, Schrift 200 %, 360 dp breit | passt in eine Zeile, auch fett (dritter Durchgang) |
| Längerer Hinweis im Blatt, Schrift 200 %, 360 dp breit (dritter Durchgang) | ganz lesbar, das Blatt rollt bis „Teilen“ |
| Gewählte Größe (dritter Durchgang) | farbig und fett. Beim Wählen verschiebt sich nichts zur Seite. Bei „Verkleinert“ kommt eine Zeile dazu, die Knöpfe rücken in normaler Schrift um etwa 20 dp nach oben |
| Rückfrage, Schrift 200 %, hochkant und gedreht (gedreht: erster Durchgang) | die drei Knöpfe stehen untereinander, der Text darüber rollt. Bei 360 dp bricht „Nur die anderen teilen“ in zwei Zeilen um, rechtsbündig wie die anderen Knöpfe (dritter Durchgang) |
| Fortschritt, Schrift 200 %, hochkant und gedreht (erster Durchgang) | alles lesbar |
| Blatt, Rückfrage und Fortschritt auf Englisch | richtig |
| Blatt, Rückfrage und Fortschritt von rechts nach links (App-Sprache Arabisch, Texte bleiben Englisch) | richtig gespiegelt |
| Blatt und Rückfrage im hellen Design | alles lesbar |

Für TalkBack wurde der Baum der Bedienungshilfen ausgelesen, TalkBack selbst lief nicht. Die Schalterzeile ist ein einziges ankreuzbares Element mit ihrem Text, „Original“ und „Verkleinert“ sind ankreuzbar, alle Knöpfe haben Namen. Überschriften zeigt dieser Auszug nicht an, im Code sind sie gesetzt. Die Fläche über dem Blatt heißt dort „Tabelle schließen“. Der Text steht nicht in der App, er kommt vermutlich aus der Material-Bibliothek.

## Drumherum

Mit eigenen Testbildern: Löschen und Rückgängig, Verschieben in ein Album und Rückgängig, „Verwenden als“ öffnet die Auswahl. Alles in Ordnung.

## Tempo

Fotos mit 4000 x 3000 Pixeln und 4,4 MB aus `tools/make-test-media.py --tempo`. Gemessen vom Beginn der Vorbereitung (die Zeit steht im Namen des Ordners in `cache/share`) bis zum Aufruf der Auswahl in `logcat`. Die kurze Zeit zwischen Antippen und Beginn fehlt darin.

| Was | Ziel | Ergebnis |
|---|---|---|
| 100 Fotos bereinigen, Debug-Build | unter 10 s | 3,1 / 4,5 / 5,4 s, im dritten Durchgang 2,7 / 2,7 / 2,8 s |
| 100 Fotos bereinigen, Release-Code | unter 10 s | 3,9 / 4,8 / 5,4 s |
| Ein Foto bereinigen (dritter Durchgang) | unter 500 ms | 26 bis 67 ms, fünf Läufe |
| Ein Foto bereinigen und verkleinern (dritter Durchgang) | nur messen | 108 bis 118 ms, drei Läufe |
| 100 Fotos bereinigen und verkleinern (dritter Durchgang) | nur messen | 9,4 / 9,9 / 10,0 s |

- Im ersten Durchgang brauchten 100 Fotos noch 9,7 bis 11,4 Sekunden. Seitdem kopiert die App die Bilddaten in Blöcken, die Prozessorzeit fiel von rund 9 auf rund 2 Sekunden.
- Auf dem Emulator liefen gleichzeitig andere Tests, beim Debug-Build mit Load 4 bis 5, beim Release-Code mit 13 bis 15. Die beiden Zeilen lassen sich deshalb nicht direkt vergleichen. Im dritten Durchgang war der Emulator fast frei (Load 0,5 bis 3,5).
- Beim Verkleinern rechnet die App rund 10 Sekunden, fast die ganze Zeit. Die 100 kleinen Kopien haben 2048 x 1536 Pixel und keine Angaben.
- Alle 100 Kopien beider Builds in Originalgröße enthalten keine Angaben mehr und haben dieselben Bildpunkte wie die Originale.

## Offen

- Ob Android den Ort entfernt, wenn ein unbereinigtes Bild an eine App ohne `ACCESS_MEDIA_LOCATION` geht. Von den clear-Apps auf dem Emulator bietet sich nur die Mail-App für Bilder an, und die wurde nicht benutzt.
- Die Starttaste selbst. Statt ihrer kam im ersten Durchgang eine andere App nach vorn; auf dem virtuellen Bildschirm hätte die Taste andere Tests stören können.
- Android 11. Für einen weiteren Emulator fehlte der Arbeitsspeicher.
- Der Inhalt der Kopie des Videos mit 1,3 GB wurde nicht verglichen, nur die kurzen Videos.
- Echte Aufnahmen von Kameras und iPhones, ein echtes DNG, AVIF und HEIC aus einer Kamera, HEIC mit Kacheln. Alle Testdateien sind erzeugt.
- TalkBack mit Sprachausgabe, der Fortschritt im hellen Design und im Baum der Bedienungshilfen, ein echtes Gerät.
