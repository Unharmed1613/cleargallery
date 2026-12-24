# Tempo bei 50.000 Bildern

Alle Ziele sind erreicht. Am Tempo der App musste nichts geändert werden.

## Gerät und PC

- Wegwerf-Emulator `Cleargallery_Last` (Pixel 9, Android API 36, 3072 MB Arbeitsspeicher, 8 GB Datenbereich, ohne Google-Konto), Port 5584.
- Die Prüfungen unter „Dateien kommen laufend dazu“ und „Weitere Prüfungen“ (ab der Zeile zum laufenden Kopieren) liefen später mit nur 2048 MB (`-memory 2048`, im Emulator rund 2,4 GB sichtbar). Sie prüfen das Verhalten, keine Frame-Zeiten.
- PC: AMD Ryzen 7 9700X, 31 GB Arbeitsspeicher. Zwei weitere Emulatoren liefen mit, auf einem wurde getestet, außerdem Gradle-Läufe anderer Arbeiten.
- Freier Arbeitsspeicher während der Messungen 2,4 bis 3,8 GB, Prozessorlast 15 bis 70 %. Sank der freie Speicher länger unter 1,5 GB, wurde der Emulator beendet.

## Testbilder

`tools/make-load-test.py` erzeugt 50.000 verschiedene kleine JPGs (320 x 240) mit Aufnahmedatum über zehn Jahre und schreibt sie direkt in ein Archiv (319 MB). Befehle zum Übertragen, Entpacken und Einlesen stehen oben im Skript. Das Entpacken auf dem Emulator dauerte rund sechs Minuten, danach zählte MediaStore 50.000.

## Art der Messung

- Release-Build mit R8, nach dem Bauen mit `apksigner` und dem Debug-Schlüssel aus `keystore/` signiert. Installiert wie er ist, ohne erzwungene Vorab-Übersetzung.
- Kaltstart: `am force-stop`, zwei Sekunden Pause, `am start -W`; Zeit „Fully drawn“ aus `logcat`. Zehn Läufe.
- `reportFullyDrawn()` (über `ReportDrawnWhen`) meldet, sobald die Liste ihre ersten Zeilen angeordnet hat, mit Vorschaubildern oder Platzhaltern. Das sind zunächst die neuesten 200.
- Ganze Liste: Die App schreibt ins Log, wie lange nach dem Prozessstart die vollständige Zeitachse zum ersten Mal gezeigt wurde.
- Scrollen: `dumpsys gfxinfo` nach 20 schnellen Wischern (80 ms je Wischer) und, getrennt davon, nach 10 Sprüngen am Griff. Drei Runden. „Verspätet“ ist der Wert „Janky frames“ von Android.
- Speicher: `dumpsys meminfo`, Wert „TOTAL PSS“.

## Ziele und Ergebnisse

| Was | Ziel | Ergebnis |
|---|---|---|
| Kaltstart bis vollständig gezeichnet, Median aus 10 | unter 1000 ms | 284 ms (238 bis 379 ms) |
| Alle 50.000 geladen | notieren | Median 394 ms (345 bis 551 ms) nach dem Prozessstart |
| Verspätete Frames, Wischer | höchstens 5 % | 0,3 / 0,4 / 0,4 % |
| Verspätete Frames, Sprünge am Griff | höchstens 5 % | 3,4 / 2,9 / 4,4 % |
| Eingefrorene Frames (über 700 ms) | keine | keine, längster 34 ms |
| Speicher nach Wischern und Sprüngen | unter 400 MB | 67 bis 125 MB |
| 5.000 löschen und mit „Rückgängig“ zurückholen | alle zurück, kein ANR | 5.110 in drei Stapeln gelöscht, alle zurück, kein ANR |

Kaltstarts, „Fully drawn“ in ms: 331, 354, 284, 283, 278, 326, 379, 256, 238, 250.

Eine erste Reihe direkt nach einem Neustart des Emulators war gestört, weil Android die Bilder noch neu einlas (die App sah 33.000 bis 50.000): 696, 501, 505, 408, 411, 444, 372, 339, 332, 374 ms, Median 410 ms.

Zur Einordnung: Nach dem älteren Maß von Android („legacy“, Grenze 16 ms) waren bei den Wischern 98, 8 und 4 % der Frames verspätet, bei den Sprüngen 0 %. Die erste Runde lief sichtbar schwerfälliger (Median je Frame 21 statt 17 ms).

## Weitere Prüfungen

| Was | Ergebnis |
|---|---|
| Wischer direkt nach dem Start, während die volle Liste die ersten 200 ersetzt | Vor dem ersten Bild wird ein Wischer ignoriert. Danach bleiben rund 100 ms bis zur ganzen Liste; der eine Wischer, der sich damit überschnitt, lief normal weiter. Nach dieser Beobachtung nicht spürbar, nichts geändert. |
| Auswählen durch Wischen mit Tausenden Ausgewählten | rund 5.100 Elemente in zweieinhalb Minuten, siehe unten |
| „Alle auswählen“ bei 50.000 | 1 von 186 Frames verspätet, längster 38 ms, App danach bei 46 MB |
| Dateien kommen laufend dazu (eine je Sekunde, eine Minute lang), bei geöffneter Zeitachse | Die Liste kommt mit, siehe unten |
| Einzelansicht aus der Mitte öffnen und wischen | öffnet das angetippte Bild, Wischen zeigt das nächste |
| Ordnerbereich öffnen | beide Ordner mit richtiger Anzahl (58 und 50.060), App bei 65 MB |
| Favorit setzen | Herz gefüllt, nach Neustart der App unter „Favoriten“ (die App speichert Favoriten selbst) |
| Release-Build: Foto, Zoomen mit zwei Fingern, Video, Details, Video aus „Gelöscht“ zurückholen, Lizenzseite | alles funktioniert, kein Absturz |

## Dateien kommen laufend dazu

60 Dateien, je eine pro Sekunde auf das Gerät kopiert und direkt eingelesen (`content call … scan_file`), so wie eine Kamera- oder Messenger-App sie anmeldet.

- Jede neue Datei war rund eine Sekunde später in der Liste; nach der Minute zeigte die App alle.
- Ein vollständiges Lesen (50.000 bis 50.060 Elemente) dauerte 126 bis 290 ms, Median 153 ms, 9 von 10 unter 200 ms.
- Die Pause zwischen zwei Lesevorgängen richtet sich nach der Dauer des letzten, mindestens 500 ms, höchstens 10 Sekunden. Bei diesen Lesezeiten greift die Untergrenze: höchstens rund ein Lesen je Sekunde, das sind etwa 15 % eines Prozessorkerns, solange kopiert wird. Die 10 Sekunden kämen erst bei einem Gerät ins Spiel, das so lange zum Lesen braucht. So gelassen.
- Ein langsames Gerät wurde nicht gemessen.

Zum Nachstellen: Dateien, die nur mit `adb push` oder `cp` in den Bilderordner gelegt werden, bleiben für andere Apps unsichtbar (`is_pending`), bis sie eingelesen werden. Zwei erste Versuche ohne diesen Schritt zählten deshalb nicht.

## Auswählen und Löschen

Durch Wischen mit selbsttätigem Weiterrollen ausgewählt:

| Abschnitt | verspätete Frames | Median / 90 % / 99 % | längster |
|---|---|---|---|
| ganzer Wisch bis 5.339 | 4,98 % | 26 / 38 / 53 ms | 81 ms |
| erste 25 Sekunden (wenige ausgewählt) | 4,3 % | 25 / 36 / 48 ms | 73 ms |
| letzte 30 Sekunden (rund 4.000 bis 5.000) | 2,9 % | 24 / 34 / 48 ms | 65 ms |

Die Auswahl wird bei jeder neu erreichten Kachel kopiert. Das fällt nicht ins Gewicht: Mit Tausenden Ausgewählten ist es nicht langsamer als am Anfang. Die längeren Frames kommen vom schnellen selbsttätigen Rollen, bei dem auf dem Emulator fast jeder Frame über 16 ms braucht (altes Maß: rund 90 %). Deshalb nichts geändert. Der Wert für den ganzen Wisch liegt nur knapp unter der Grenze von 5 %.

Löschen ohne das Recht „Medienverwaltung“, Android fragt je Stapel (2.000) nach:

- Zweimal in drei Stapeln gelöscht (5.339 und 5.110). Nach „Erlauben“ dauert ein Stapel rund 9 bis 10 Sekunden, bis Android den nächsten anzeigt; solange zeigt Android seinen eigenen Dialog.
- Meldung „5110 items deleted“ mit „Rückgängig“, Zeitachse an derselben Stelle. „Rückgängig“ holt in drei Stapeln alles zurück, MediaStore zählt wieder 50.000.
- Aus „Gelöscht“ alle 5.339 ausgewählt und wiederhergestellt: alle zurück.
- Von „Alle auswählen“ (50.000) den ersten Stapel erlaubt, den zweiten abgelehnt: Meldung „2000 items deleted“, die übrigen 48.000 bleiben ausgewählt, keine weiteren Nachfragen; „Rückgängig“ holt die 2.000 zurück.
- Kein ANR, App 74 bis 96 MB.

Die Meldung mit „Rückgängig“ steht rund 10 Sekunden. Für den zweiten Lauf wurde auf dem Emulator die Anzeigedauer für Meldungen (Bedienungshilfen) verlängert und danach zurückgesetzt.

## Änderungen

Am Tempo wurde nichts geändert. Neu ist nur die Meldung `reportFullyDrawn()`.

Für die Messungen hatte die App zusätzlich zwei Zeilen im Log (Dauer und Anzahl je Lesen, Zeitpunkt der ganzen Liste), ohne Dateinamen. Sie sind wieder entfernt; der gemessene Stand unterscheidet sich darin vom veröffentlichten.

Nach den Messungen wurde noch die Videodauer auf den Kacheln geändert: Bei großer Schrift wird sie kleiner, statt in eine zweite Zeile zu brechen. Ihr Einfluss auf das Scrollen durch viele Videos wurde nicht gemessen; die 50.000 Testbilder enthalten keine Videos.

## Version 1.1

Gemessen in der Nacht zum 24.12.2026 mit derselben Methode und denselben 50.000 Bildern: Release-Build mit Debug-Schlüssel, Wegwerf-Emulator mit Android API 36 und 3072 MB, Medienverwaltung aus. Zwei weitere Emulatoren liefen mit, Prozessorlast 2 bis 53 %, nach dem Start des Emulators nie unter 4 GB freier Arbeitsspeicher. Alle Ziele sind erreicht.

| Was | Ziel | Ergebnis |
|---|---|---|
| Kaltstart, nichts ausgeblendet, Median aus 10 | unter 1000 ms | 258 ms (228 bis 292 ms) |
| Kaltstart, 20 Ordner ausgeblendet | unter 1000 ms | 256 ms (236 bis 278 ms) |
| Kaltstart, die neuesten 200 alle ausgeblendet | unter 1000 ms | 408 ms (365 bis 488 ms) |
| Verspätete Frames, Wischer bei 6 pro Zeile | höchstens 5 % | 0,9 / 0,0 / 0,0 % |
| Verspätete Frames, Wischer bei 4 pro Zeile | höchstens 5 % | 0,9 / 0,0 / 0,5 % |
| Rastergröße wechseln (10-mal mit zwei Fingern) | unter 300 ms | je Wechsel höchstens 54 bis 108 ms |
| Speicher nach dem Wischen | unter 400 MB | 67 bis 139 MB |
| 2.500 verschieben, zweite Nachfrage ablehnen | genau 2.000 verschoben, alle zurück | 2.000 verschoben und gemeldet, „Rückgängig“ holt alle zurück |

Sind die neuesten 200 Bilder alle ausgeblendet, zeigt der erste, schnelle Lesevorgang nichts, und der Start wartet auf die ganze Liste. Eine erste Reihe dazu lief bei 45 % Prozessorlast kurz nach dem Verschieben von Dateien: Median 466 ms (377 bis 578 ms).

800 Bilder zu verschieben dauert vom „Erlauben“ bis zur Meldung 12 bis 17 Sekunden (Debug-Build, drei Läufe). Vor der zusätzlichen Abfrage je Bild waren es 10 und 13,5 Sekunden; die Streuung ist zu groß, um daraus einen Unterschied abzulesen.

Mehrere Fotos mit 154 bis 217 MB nacheinander aus einer anderen App geöffnet: Der Speicher richtet sich nach dem letzten Foto (bis 320 MB) und wächst nicht mit der Anzahl. Ohne „Zurück“ dazwischen waren es bis 465 MB. Android gibt ihn erst verzögert frei.

Nicht gemessen: Sprünge am Griff, der Zeitpunkt der ganzen Liste und ein langsames Gerät.
