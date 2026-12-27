# Ambient TV – Funktionskompendium

**Sprachen:** [English](DOCUMENTATION.md) · **Deutsch**

**App:** Ambient TV (`com.ambient.tv`) · Version `1.0` (versionCode siehe `version.properties`) · minSdk 29, targetSdk 37, compileSdk 37.1 · Backup-Schema 87
**Lizenz:** [CC0 1.0 Universal](../LICENSE)

Dieses Kompendium beschreibt, was die App heute kann: jede Einstellungsseite, die Video- und Audio-Panels im Player und die Medienquellen. Die Bezeichnungen sind die echten Oberflächentexte aus `app/src/main/res/values*/`. Standardwerte stammen aus dem Code (`AppPreferences`, `AudioOptions`, `VideoImageOptions`, `SettingsUiState`). Geplante Funktionen stehen hier nicht.

**So liest du die Tabellen**

| Spalte | Bedeutung |
| --- | --- |
| Optionen / Werte | Auswahl der Einstellung. Bereiche einschließlich der Grenzen. |
| Standard | Wert nach der Neuinstallation. „—“ heißt: kein gespeicherter Wert (Aktion oder anfangs leeres Feld). |
| Engines | **M3** = Media3 (ExoPlayer), **MPV**, **VLC**. „Alle“ = alle drei. |
| Geräte | **TV** = Android-TV-/Leanback-Oberfläche, **Handy** = Handy und Tablet (Touch-Oberfläche). „Alle“ = beide. |
| Sichtbar wenn | Bedingung, unter der die Einstellung erscheint. Ohne Hinweis ist sie auf ihrer Seite immer sichtbar. |

---

## Inhaltsverzeichnis

1. [Überblick](#1-überblick)
2. [Aufbau der Einstellungen und Speichern](#2-aufbau-der-einstellungen-und-speichern)
3. [Oberfläche & Bedienung](#3-oberfläche--bedienung)
4. [Medienquellen & Konten](#4-medienquellen--konten)
5. [Geräte & Netzwerk](#5-geräte--netzwerk)
6. [Wiedergabe-Einstellungen](#6-wiedergabe-einstellungen)
7. [Player-Panel (während der Wiedergabe)](#7-player-panel-während-der-wiedergabe)
8. [Leistungsmodi](#8-leistungsmodi)
9. [App & Daten](#9-app--daten)
10. [Einrichtung](#10-einrichtung)
11. [Navigation und Bedienung](#11-navigation-und-bedienung)
12. [Handy, Tablet und TV zusammen](#12-handy-tablet-und-tv-zusammen)
13. [Sicherung und Wiederherstellung](#13-sicherung-und-wiederherstellung)
14. [Entwicklung und Build](#14-entwicklung-und-build)
15. [Grenzen und Hinweise](#15-grenzen-und-hinweise)

---

- [16. Aktuelle Wiedergabe- und Spielefunktionen](#16-aktuelle-wiedergabe--und-spielefunktionen)

## 1. Überblick

Ambient TV ist eine APK mit zwei Oberflächen: eine D-Pad-Oberfläche mit Seitenleiste für Android TV und eine Touch-Oberfläche mit unterer Leiste für Handys und Tablets. Der UI-Modus von Android entscheidet, welche startet.

| System | Was es bringt | Geräte |
| --- | --- | --- |
| Plex | Bibliotheken, Startseiten-Reihen, Suche, Wiedergabe, Anmeldung über plex.tv/link, Titelmusik | Alle |
| Jellyfin | Bibliotheken, Startseiten-Reihen, Suche, Wiedergabe, Anmeldung mit Benutzer/Passwort, Titelmusik | Alle |
| Emby | Gleicher Funktionsumfang wie Jellyfin | Alle |
| TVHeadend | Live-TV, Programmführer, Aufnahmen, Timer, eigene Player-Wahl, Deinterlacing | Alle |
| IPTV | M3U-Wiedergabelisten, XMLTV-Programmführer, Sendergruppen, Live-Player | Alle |
| SmartTube | YouTube-Bereiche, Anmeldung per Gerätecode, SponsorBlock, „Auf dem Fernseher ansehen“ | Alle |
| Radio (Radio Browser) | Internetradio, Genres/Länder/Sprachen, Favoriten, Verlauf und Suche, gemeinsamer Audioplayer | Alle |
| Monogram (Telegram; GPL-3.0-only) | Telegram-Kanalmedien, vollständige Beitragstexte, sechs Home-Reihen, YouTube-Links via SmartTube, Anmeldung per TV-QR oder Telefoncode/2FA | Alle |
| Trailer | TMDB-Trailer und Reihe „Jetzt im Kino“; braucht einen eigenen TMDB-Schlüssel | Alle |
| DLNA | UPnP-/DLNA-Medienserver im LAN durchsuchen | Alle |
| Dateien | Lokale/USB-Ordner, SMB-1/2/3- und NFSv3/v4-Freigaben, Favoriten, zuletzt geöffnet, Weiterschauen | Alle |
| Fotos | Alben, Zeitleiste, Ordner, Diashow, Foto-Bildschirmschoner | Alle |
| UPnP-Receiver | Andere Apps (BubbleUPnP, VLC, …) senden Medien an dieses Gerät | Alle |
| Companion | Handy mit TV koppeln: Fernbedienung, Wiedergabe senden, Konten übertragen | Handy ↔ TV |
| WireGuard | Eingebauter Tunnel, je Mediensystem schaltbar | Alle |

Gemeinsame Bausteine: globale Suche über alle aktiven Systeme, Miniplayer, Hintergrundwiedergabe, Bildschirmschoner, Benachrichtigungskarten mit Verlauf, Einstellungs-Backup, Oberfläche auf Deutsch oder Englisch.

**Spotify ist derzeit deaktiviert:** Spotify stellt dem von Ambient TV verwendeten librespot-Wiedergabekern keine funktionierenden Audioschlüssel mehr bereit. Die Wiedergabe funktioniert deshalb nicht; in regulären Builds wird Spotify ausgeblendet. Android Auto bietet stattdessen die unterstützten Audioquellen.

---

## 2. Aufbau der Einstellungen und Speichern

Die Einstellungen haben fünf Bereiche. Jeder Bereich listet seine Seiten; die Suche findet Seiten und Optionen bereichsübergreifend.

| Bereich | Seiten |
| --- | --- |
| **Oberfläche & Bedienung** | Startseiten-Reihen · Beim Auswählen eines Mediums · Sprache · Mediathek · Aussehen · Hintergrundvideo · Bildschirmschoner · Menütöne · Uhr · Wetter |
| **Medienquellen & Konten** | Plex · Jellyfin · Emby · TVHeadend · IPTV · SmartTube · Radio · Monogram · Trailer · DLNA · Dateien (eingerichtete Systeme zuerst, dann „hinzufügen“) |
| **Geräte & Netzwerk** | Handy & Geräte · UPnP-Receiver · WireGuard / VPN · Server & Wake-on-LAN |
| **Wiedergabe** | Standard-Player · Untertitel · Intros, Abspann und nächste Folge · Spulen & Fortsetzen · Bildprofile · Audioprofile · Audio-Visualisierung · Fotos |
| **App & Daten** | Benachrichtigungen · Accounts und Einstellungen übertragen · Einstellungen sichern · Diagnose · Über die App |

**Speichern.** Normale Werte sind ein Entwurf und gelten erst mit **Speichern**. Beim Verlassen mit offenen Änderungen fragt die App nach Speichern oder Verwerfen. Sofort wirken: Anmeldung, Abmeldung, Serverwechsel, Verbindungstests und Import („Anmeldung, Serverwechsel, Tests und Import gelten sofort; alles andere mit Speichern übernehmen.“). Kopplungen und TV-Erreichbarkeit auf *Handy & Geräte* wirken ebenfalls sofort. Der Export schreibt die gespeicherten Werte, nicht den Entwurf.

Jede Seite eines Mediensystems hat zusätzlich:

| Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- |
| Anzeigename | Freitext | Leer (Anbietername) | Ersetzt den Systemnamen im Menü, auf der Startseite, in der Suche und in den Einstellungen. |
| Untermenü-Einträge | Einträge je System | Alle an | Welche Einträge das Untermenü der Seitenleiste zeigt. Mit Verknüpfung „Einstellungen“ am Ende. |
| Startseite dieses Systems | Weiterschauen, Kürzlich hinzugefügt, Sammlungen, Bibliotheken, Zuletzt gesehen, Top-Auswahl ungesehen, Top nach Genre, Weil du … gesehen hast, Empfehlungen des Servers | Alle an außer Plex „Empfehlungen des Servers“ | Reihen auf der eigenen Seite des Systems. Die Startseite der App hat ihr eigenes Layout. |
| Netzwerkeinstellungen | Verknüpfung | — | Springt zu Server & Wake-on-LAN und WireGuard. |

---

## 3. Oberfläche & Bedienung

### 3.1 Startseiten-Reihen

| Einstellung | Optionen / Werte | Standard | Geräte | Beschreibung |
| --- | --- | --- | --- | --- |
| Startseite gestalten | Reihen anzeigen, verschieben, entfernen | Plex: Weiterschauen, Kürzlich hinzugefügt, Sammlungen; TVHeadend: Live-TV | Alle | Reihen-Editor für die Startseite der App. |
| Reihe hinzufügen | Weiterschauen · Alle Systeme; je System: Weiterschauen, Kürzlich hinzugefügt, Sammlungen, Bibliotheken; Zuletzt gesehene TV-Sender; TVHeadend Live-TV / Programm / Aufnahmen / Timer; SmartTube Startseite / Abos / Verlauf / Playlists / Shorts / Musik / News / Gaming / Live / Kids; Monogram Neue Medien / Kanäle / Videos / YouTube-Links / Musik und Audio / Fotos; Radio-Verknüpfung; Trailer / Jetzt im Kino; Zuletzt hinzugefügte Fotos; Top im Genre; Direktzugänge zu Systembereichen | — | Alle | Inhaltsreihen oder Direktzugänge zu einem Bereich eines Systems. |
| Systeme in „Weiterschauen · Alle Systeme“ | Plex, Jellyfin, Emby | Alle an | Alle | Welche Server die gemeinsame Reihe füllen. Sichtbar, wenn diese Reihe auf der Startseite liegt. |
| Auf dem Startbildschirm zeigen | An / Aus | An | TV | Watch Next sowie die Kanäle „Weiterschauen“ und „Kürzlich hinzugefügt“ im Android-TV-Launcher. Sichtbar, wenn der Launcher es unterstützt. |
| TV-Senderverlauf löschen | Aktion | — | Alle | Die Reihe der zuletzt gesehenen Sender speichert bis zu 12 Sender auf dem Gerät; nicht im Backup. |

**Ansicht am TV:** Der Hero füllt den oberen Bildschirmteil; darunter steht eine Reihe bündig am unteren Rand, die anderen sind ausgeblendet, bis man zu ihnen wechselt (wie bei Plex). Die Kacheln dieser Reihen wachsen mit dem Bildschirm, unabhängig von der UI-Skalierung, sodass auch in 4K eine Reihe den Platz unter dem Hero füllt. Ab aus der letzten Reihe geht es oben weiter; Hoch aus der ersten Reihe führt zur Kopfzeile oder zu dem, was darüber liegt (z. B. dem Update-Hinweis), sonst zur letzten Reihe. Dasselbe gilt für die Empfehlungsseiten der Mediatheken. Titel, Kontextzeile und Beschreibung nutzen den verfügbaren Platz im Hero und dürfen bei ausreichender Höhe mehrzeilig werden, auch in der Kino-Ansicht. Metadaten und Fortschrittsanzeige behalten ihren Platz; gekürzt wird erst am tatsächlichen Höhenlimit.

**Gespeicherte Inhalte bei Offline-Servern:** Home, die Übersichten von Plex, Jellyfin und Emby sowie bereits geladene Kategorien behalten den letzten gespeicherten Stand. Der Status verschiebt keine Inhalte: Auf Home trägt der Hero ein **Offline**-Badge und betroffene Reihen tragen „· Offline“ im Titel; auf Mediathek-, Such-, Live-TV-, Datei- (NAS) und DLNA-Seiten steht der Status neben den Kopfzeilen-Aktionen, und **Neu laden** verbindet erneut. Die Verbindung wird außerdem automatisch erneut geprüft. Fällt ein Server aus, gelten alle Dienste darauf (Mediaserver, TVHeadend, Freigaben, DLNA) gemeinsam als offline. Ohne gespeicherte Inhalte erscheint eine Erklärung mit Verbindungsmöglichkeit. Ein fehlgeschlagener Abruf bedeutet nicht, dass die Mediathek leer ist. Vorhandene Poster und Senderlogos kommen aus dem begrenzten lokalen Bildcache; nicht gespeicherte oder vom Betriebssystem entfernte Bilder erhalten eine Titel- bzw. Namenskarte.

Offline-Server werden nicht ständig abgefragt: Ihre Seiten laden neu, sobald der Rechner wieder antwortet. Eine Quelle, die auf einem erreichbaren Server fehlschlägt, wird nach 15 s, 30 s, 1, 2 und 5 Minuten erneut gelesen. Während der Wiedergabe erscheinen Verbindungshinweise nur für den laufenden Server (und die anderen Dienste auf seinem Rechner), und „Verbunden“ nach einem Ausfall unterbricht die Wiedergabe nicht. Online-Dienste (SmartTube, Radio Browser, Wetter, Monogram, TMDB) bleiben bei fehlendem Internet im Menü, und ein Internetausfall markiert Server im Heimnetz nicht als offline. WireGuard startet ohne Internet keinen Tunnel, außer die Gegenstelle liegt im lokalen Netz.

**Ansehen und Abspielen sind getrennt:** Eine nicht bestätigte Quelle zeigt eine reduzierte Detailvorschau mit Poster, Titel, Basisdaten und Beschreibung. Wiedergabe, Episoden-, Personen-, Empfehlungs- und Bearbeitungsaktionen sind erst nach einem aktuellen erfolgreichen Datenabruf verfügbar. Fehlende Personenbilder auf einer freigegebenen Detailseite erscheinen als gleich große Namens-/Rollenkarten. Auch beim direkten Abspielen ohne Detailseite, über Fortsetzen, externe Startbefehle oder die nächste Folge muss die passende Quelle bestätigt sein. Ein Verbindungsdialog bleibt über der ursprünglichen Ansicht; erfolgreiches Wiederholen setzt genau diesen Start fort. Abbrechen, Seiten- oder Kontowechsel verwerfen den ausstehenden Start. Das Wiederholen in einer normalen Detailvorschau lädt dagegen nur die Details und spielt nichts automatisch ab.

**Erneut versuchen** prüft zuerst den konkreten Dienst und das aktuelle Konto. Antwortet der Dienst bereits, werden die Daten neu geladen. Wake-on-LAN kommt nur bei weiterhin nicht erreichbarer Maschine und vorhandener MAC infrage; ein Anmeldefehler führt zur Anmeldung. Plex, Jellyfin, Emby und TVHeadend bestätigen ihren Zugriff unabhängig voneinander, auch auf demselben NAS. Andere Quellen bleiben benutzbar. TVHeadend und die Live-TV-Ansichten behalten Sender, Logos, Programm- und Aufnahmelisten als gespeicherte Vorschau; abgelaufene Programmdaten werden nicht als laufende Sendung ausgegeben.

**Ausfall während der Bedienung:** Ein Ausfall wird durch einen fehlgeschlagenen Abruf, einen Netzwerkwechsel oder einen Streamfehler erkannt. Die eingestellte automatische Aktualisierung von Home und Mediatheken hilft ebenfalls; es gibt keine sofortige Dauerprüfung aller erreichbaren Server. Nach einem erkannten Dienstfehler bleiben gespeicherte Inhalte stehen, auch wenn ein anderer Dienst desselben NAS weiterhin antwortet. Serveraktionen werden bis zu einem neuen erfolgreichen Datenabruf gesperrt. Bereits offene TV-Timereditoren behalten ihren Entwurf und bieten **Erneut versuchen** und **Zurück**. Ist die Antwort auf eine Aufnahme- oder Timeränderung ausgeblieben, liest Retry den Zustand neu ein; die möglicherweise bereits ausgeführte Änderung wird nicht automatisch nochmals gesendet.

**Ausfall während der Wiedergabe:** Ein noch funktionierender, gepufferter Stream läuft weiter. Meldet der Player einen Verbindungsfehler, bleibt die zuletzt bekannte lokale Position für diesen Titel und dieses Konto erhalten. Ein automatischer Wiederverbindungsversuch berücksichtigt die WOL-Einstellung der betroffenen Quelle. **Erneut versuchen** prüft den Zugriff frisch und löst danach den Stream neu auf; Filme und Aufnahmen verwenden den lokalen Fortschritt vor einem älteren Serverstand. Live-TV verbindet mit einem neuen gültigen Live-Stream; ein verlorener Timeshift-Puffer lässt sich nicht versprechen. Zurück, ein anderer Titel, Sender oder ein Kontowechsel verwerfen alte Wiederverbindungsversuche. Im Hintergrund gestartete Auto-Audiowiedergaben werden über ihren Katalog neu aufgelöst. Bei einem fehlgeschlagenen minimierten Player führt **Player öffnen** in der Benachrichtigung zur geschützten Wiedergabeansicht, damit auch Version, Warteschlange und Stream neu aufgelöst werden.

**Aktualisieren beim Öffnen und nach Neuverbindung:** Inhaltsansichten holen ihre Daten bei jedem Betreten asynchron neu, auch beim Zurückkehren aus einer Detailseite oder aus dem Hintergrund. Eine erfolgreiche Server-Neuverbindung oder die Rückkehr des Netzwerks aktualisiert die gerade offene Ansicht ebenfalls. Das umfasst Startseiten, Mediatheken, Details und abgeschickte Suchen sowie Live-TV mit Sendern, Programm, Aufnahmen und Timern; auch YouTube, Dateien/NAS, DLNA, Fotos und Trailer sind eingebunden. Quelle, Bereich, Suchanfrage und vorhandene Inhalte bleiben während des Nachladens erhalten; bereits geladene Seiten und der Fokus werden soweit möglich beibehalten. Erfolgreich geladene leere Listen entfernen veraltete Einträge, während eine fehlgeschlagene Teilabfrage ihre bisherigen Daten behält. Bei IPTV werden auch M3U und XMLTV frisch angefordert. Gleichzeitiges Betreten und eine bereits anstehende Neuverbindung werden zusammengefasst. Laufende Änderungen, etwa an Aufnahmen oder am Gesehen-Status, werden zuerst abgeschlossen und anschließend aktualisiert.

**Offline-Anzeige im Menü:** Plex, Jellyfin, Emby und TVHeadend sowie einzelne NAS- und DLNA-Quellen verwenden am TV und auf Mobilgeräten denselben bestätigten Hoststatus. Die Einträge bleiben anwählbar. Ein Loginfehler oder gespeicherte Programmführer-Daten setzen für sich allein dieses Hostlabel nicht. Innerhalb der Ansicht wird ein nicht bestätigter Dienstzugriff gesondert behandelt; der Fehler eines Kontos wird nicht auf ein anderes erreichbares Live-TV-Profil übertragen. Für die Offline-Anzeige von Live-TV aus einem gespeicherten Serverprofil zählt dessen eigener Host, auch wenn für die Mediathek gerade ein anderer Server ausgewählt ist.

### 3.2 Beim Auswählen eines Mediums

| Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- |
| Beim Auswählen eines Mediums | Detailseite anzeigen · Sofort abspielen · Wiedergabeoptionen anzeigen | Detailseite anzeigen | Für Plex, Jellyfin und Emby. SmartTube hat eine eigene Wahl im SmartTube-Modul (Standard: abspielen). |

### 3.3 Sprache

| Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- |
| App-Sprache | Automatisch · Deutsch · English · 22 weitere Sprachen | Automatisch | Automatisch folgt der Android-Sprache. Ein Wechsel lädt die Oberfläche neu. Deutsch und Englisch sind eingebaut; andere Sprachen lädt die App bei Auswahl als Sprachpaket von GitHub (oder *Sprachpaket aus Datei installieren*). |
| Metadatensprache | Automatisch + Sprachliste | Automatisch | Titel und Beschreibungen von Plex, Jellyfin und SmartTube. |

Die **bevorzugte Audiosprache** liegt unter *Wiedergabe › Audioprofile*, die Untertitelsprachen unter *Wiedergabe › Untertitel*.

### 3.4 Mediathek

| Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- |
| Hochauflösende Bilder | An / Aus | Aus | Schärfere Cover und Hintergründe; mehr Netz und Speicher. |
| Poster pro Reihe | 4–12 | 8 | Rasterdichte. |
| Listenzeilen auf dem Bildschirm | 4–10 | 7 | Listendichte. |
| Filterleiste | An / Aus (Ansicht-Menü) | An | Filter und Sortierung als Leiste direkt über dem Inhalt in Mediathek, Personen-/Sammlungsergebnissen, Fotoalben, Live-TV/Programmführer, Trailern und SmartTube: Jeder Filter öffnet seine Werte am Platz, zweiwertige Filter sind Schalter, Zurücksetzen erscheint nur bei aktiven Filtern. Aus verschiebt Filter und Sortierung zurück ins Ansicht-Panel. |

**Ansicht** steht als letzte Aktion rechts in der Kopfzeile, auch in Live-TV, Guide, DLNA, Suche, Personen-/Sammlungsergebnissen und Fotoalben. Die Position bleibt beim Ein- und Ausblenden der Filterleiste erhalten. Der Button öffnet ein gemeinsames Panel mit den für die jeweilige Seite verfügbaren Darstellungs-, Filter- oder Sortieroptionen. Suche bietet Reihen/Liste, Personen-/Sammlungsergebnisse Raster/Liste; ein Modus wird erst durch Auswahl übernommen. Live-TV behält A–Z als Schnellzugriff neben der Sendernavigation und zeigt die Senderanzahl im Titelkontext. Bei Fotos bleibt Timeline/Ordner eine eigene Bereichsauswahl; Datum/Name und Sortierrichtung stehen zusammen in der Filterleiste oder im Panel. Die fest chronologische Foto-Timeline besitzt keine zusätzlichen Ansichtsoptionen. Beim Schließen des Panels kehrt der Fokus zum Ansichtsbutton zurück.

**Aktualisieren** steht bei aktualisierbaren Übersichten vor **Ansicht**: in Mediatheken und Plex-/Jellyfin-/Emby-Übersichten, Personen-/Sammlungslisten, SmartTube, dem Trailer-Katalog und Fotos. Live-TV, Guide, Aufnahmen/Timer, Dateien und DLNA behalten ihre vorhandene Aktualisierung. Die Aktion zeigt den laufenden Abruf an und erhält vorhandene Inhalte sowie den aktuellen Bereich, Filter und Sortierung. Bei DLNA wird auch der bereits geladene Seitenumfang erneut eingelesen. Der manuell betätigte Headerbutton behält den Fokus; entfernte Inhalte können bei der nächsten Inhaltsauswahl einen benachbarten Eintrag erhalten. Die globale Suche wird über **Suchen** erneut ausgeführt.

Beim Ändern von Filtern, Sortierung oder Ansicht bleibt der Fokus auf dem bearbeiteten Bedienelement, während die Ergebnisse aktualisiert werden. Liefert ein Filter keine Treffer, führt **Filter zurücksetzen** zum zuletzt bearbeiteten Filter zurück. Bei ausgeblendeter Filterleiste öffnet sich dafür das Ansicht-Panel an diesem Filter. Beim normalen Betreten des Inhalts und bei der Rückkehr von einer Detailseite wird weiterhin das ausgewählte Element fokussiert.

### 3.5 Aussehen

| Einstellung | Optionen / Werte | Standard | Geräte | Sichtbar wenn / Beschreibung |
| --- | --- | --- | --- | --- |
| Design | Dunkel · OLED Schwarz · Gedimmt | Dunkel | Alle | Theme. Live-Vorschau oben. |
| Oberflächengröße | Regler 50–150 % | 100 %; am TV 90 % bei 1440p und 70 % bei 4K | Alle | Größe von Texten, Karten und Bedienelementen. Der TV-Standard wird einmal anhand der Display-Auflösung gesetzt. |
| Auflösung der Oberfläche | Systemvorgabe · 1080p · Display-Auflösung | Systemvorgabe | TV (ab Android 12) | Steuert die UI-Auflösung **unabhängig von der Videoauflösung**. Gilt ab dem nächsten App-Start. HDR-Oberfläche benötigt die Systemvorgabe. |
| Accent-Darstellung | Eloxal · Facette · Filigran · Flach · Glas · Glow · Guilloché · Keramik · Lack · Metall · Perlmutt · Rauchglas · Samt · Satin (alphabetisch) | Satin | Alle | Materialwirkung für Fokusrahmen, Chips, Buttons, Artwork-Badges, Poster-Overlays, Wiedergabefortschritt und Scrollbars. Jeder Stil hat ein eigenes Material: Satin weicher Glanz, Glas heller Rand oben, Metall harte Glanzlinie, Glow Lichthof, Perlmutt Schimmer aus der eigenen Accent-Farbe, Keramik satte matte Glasur, Facette feste Kristallflächen, Rauchglas getöntes, abgedunkeltes Glas mit klarer Kante, Lack tiefer Klavierlack mit schmalem Glanzstreifen, Guilloché feine gravierte Wellen, Samt innen tief und an allen Rändern vom Licht gestreift, Filigran feiner doppelter Rand, Eloxal mattes Aluminium mit Haarlinien. Flach bleibt einfarbig; Sparsam lässt zusätzliche Glow-Lagen weg. Strukturen sind winzige wiederholte Kacheln (keine Offscreen-Ebenen). Die Vorschau enthält eine Beispielkarte und beide Akzentfarben. |
| Accent-Animationen | Aus · Bei Fokus · Ambient | Aus | Alle | Optionale, dezente Bewegung mit eigener Geste je Stil auf Rahmen und Fläche: Flach atmet, Satin schimmert durch, Glas glänzt an der Oberkante, Metall blitzt kurz, Glow lässt den Lichthof atmen, Perlmutt lässt Farbtöne um den Rahmen wandern, Keramik zeigt eine wandernde Lichtspiegelung, Facette funkelt an Ecken und Flächen. Nur bei ausdrücklich maximaler Oberflächenleistung aktiv. Bei Fokus startet die Geste einmal, wenn der Fokus 600 ms ruht (nicht bei jedem Schritt); Ambient wiederholt sie etwa alle 12 Sekunden, solange keine Eingabe erfolgt. Die Live-Vorschau berücksichtigt dieselbe Leistungsgrenze. |
| Lichtbewegung | Passend zum Material · Atmen · Farbspiel · Funkeln · Glanzlauf · Gravurlicht · Kantenreflex · Lampenspiegelung · Lichtband · Lichtblitz · Lichthof · Randfunke · Rauchschleier · Samtstrich · Schimmer (alphabetisch nach „Passend zum Material“) | Passend zum Material | Alle | Sichtbar, solange Accent-Animationen an sind. Wählt die Geste unabhängig vom Material; „Passend zum Material“ behält die eigene Geste jedes Materials. Rahmen zeigen die volle Geste; auf Bedienflächen wird eine stärkere Geste in die Helligkeitsreserve des Materials eingepasst, damit der Textkontrast gleich bleibt. Lichthof ergänzt bei jedem Material einen atmenden Lichthof; Glow behält bei anderen Gesten seinen ruhenden Lichthof. |
| Akzentfarbe | Gold, Orange, Blau, Türkis, Grün, Violett, Pink, Rot, Artwork, Benutzerdefiniert | Gold | Alle | Artwork färbt Detailseiten nach dem Cover, sonst Gold. Benutzerdefiniert öffnet einen Farbwähler (Standard `#E5A00D`). |
| Eigene Wiedergabefarbe | An / Aus | Aus | Alle | Zweite Farbe für Wiedergabestatus und Fortschritt. |
| Haupt- und Wiedergabefarbe tauschen | Aktion | — | Alle | Sichtbar mit eigener Wiedergabefarbe. |
| Wiedergabefarbe | Farbwähler | `#1A5FF2` | Alle | Sichtbar mit eigener Wiedergabefarbe. |
| HDR-Oberfläche | Automatisch (sicher) · Immer HDR · Immer SDR | Automatisch (sicher) | Alle | Sichtbar ab Android 15 (API 35) mit HDR-Display und erweitertem Farbraum. Automatisch hebt die Oberfläche nur während HDR-Wiedergabe an. |
| SDR-Video zu HDR | An / Aus | Aus | Alle | Siehe [3.5.1](#351-sdr-video-zu-hdr). Wirkt nur mit HDR-Oberfläche „Automatisch“. |
| View-Übergänge | Aus · Weiches Überblenden · Überblenden + sanftes Gleiten · Cinematische Überblendung | Aus | Alle | Optional (180/210/270 ms); Aus behält das bisherige Verhalten bei. Nur die aktive View wird gezeichnet; Cinematic nutzt einen abgestuften Blend statt eines zweiten 4K-Rasters. Native Videoflächen, Vollbildseiten und Player-OSD sind ausgenommen; sichtbares Hintergrundvideo verwendet einen günstigeren Fade. Im sparsamen Oberflächenmodus deaktiviert. In Datei-Backups und Companion-Einstellungs-/Präferenzübertragung enthalten; ältere Backups überschreiben die Auswahl nicht. |
| Oberflächenleistung | Auto · Ausgewogen · Maximale Leistung · Sparsam | Auto | Alle | Animationen, Schimmer, schwere Flächen. Siehe [§8](#8-leistungsmodi). |
| Oberfläche prüfen | Aktion | — | Alle | Misst die Zeichenlast und schlägt einen Modus vor. |
| Start-Animation | Aus · Lichtfeld · Morgenlicht | Lichtfeld | Alle | Einmal beim Kaltstart, in den Akzentfarben. Während ein Server aufwacht, atmet das Licht weiter. Jede Taste fährt fort. Sparsam zeigt die stehende Wortmarke. |
| Wiedergabeleistung | Auto · Ausgewogen · Maximale Leistung · Sparsam | Auto | Alle | Bewegungsglättung, schwere Hochskalierer, Deinterlace mit doppelter Rate. |
| Prüfdauer für Bildaussetzer | Automatisch, 2, 5, 6, 10, 15, 30, 60 s | Automatisch (2–6 s) | Alle | Messfenster des Filtertests (MPV, VLC, Media3). |
| Wiedergabe prüfen | Aktion | — | Alle | Misst die Filterlast ohne Bild. |
| Lichtstimmung über der Startseite | Ruhig · Lichtstreifen · Bildfarbe · Tiefenbewegung · Aurora · Kinolicht · Prisma · Dämmerung · Glut · Gezeiten · Fokus · Mondlicht · Nebel · Kerzenschein · Sternstaub · Lichtspiel · Farbatem | Tiefenbewegung | Alle | Bewegter Look des Startseiten-Heros. Sparsam und reduzierte Effekte zeigen „Ruhig“. |
| Stärke der Lichtstimmung | 0–100 % | 60 % | Alle | Stärke des Effekts. |
| Ausbreitung des Lichtscheins | Sanft · Fokussiert · Breit | Sanft | Alle | Größe des Lichts. |
| Home-Hintergrund auf allen Ansichten | An / Aus | Aus | Alle | Startseiten-Effekt auch hinter anderen Ansichten. Im Modus Sparsam aus. |

#### 3.5.1 SDR-Video zu HDR

Standardmäßig aus. Zeigt geeignetes SDR-Video auf einem HDR-Display als HDR10. Erzeugt kein Dolby Vision.

| Voraussetzung | Wert |
| --- | --- |
| Android | ab 14 (API 34) |
| Display | HDR10 im aktuellen Modus, erweiterter Farbraum, HDR/SDR-Verhältnis ≥ 1, Spitzenhelligkeit ≥ 300 Nits |
| HDR-Oberfläche | Automatisch (sicher); „Immer SDR“ schaltet es ab |
| Leistung | Nicht bei reduzierten Effekten |
| MPV | Vulkan-Videoausgabe muss bereits gewählt sein |
| VLC / Media3 | VLC mit Android-Ausgabe oder Media3; bestätigtes BT.709- oder BT.601-SDR bis 1920×1080 bei bis zu 60 fps (das Fenster darf größer sein, bis UHD), ohne zusätzliche GPU-Effektkette, SVP oder Software-Filter. VLC mit Vulkan wird nicht unterstützt. Wie bei MPV fällt die Konvertierung auf SDR zurück, wenn das Display während der Wiedergabe weiter SDR meldet. |
| Statuszeile | aus · nicht verfügbar · angefordert (wartet auf Renderer) · vom Renderer bestätigt · nach einem Fehler deaktiviert. „Vom Renderer bestätigt“ prüft nicht die TV-Ausgabe. |

### 3.6 Hintergrundvideo

| Einstellung | Optionen / Werte | Standard | Engines | Beschreibung |
| --- | --- | --- | --- | --- |
| Video hinter der Oberfläche anzeigen | An / Aus | Aus | Alle | Das laufende Video bleibt beim Stöbern sichtbar. Aus: nur der Ton läuft weiter. |
| Sichtbarkeit des Hintergrundvideos | 90 %, 75 %, 60 % sichtbar | 75 % | Alle | Sichtbar, wenn die Option darüber an ist. |

### 3.7 Bildschirmschoner

| Einstellung | Optionen / Werte | Standard | Sichtbar wenn / Beschreibung |
| --- | --- | --- | --- |
| Bildschirmschoner aktivieren | An / Aus | An | Startet nach Leerlauf; unterbricht nie die Wiedergabe. |
| Starten nach | Minuten (1–120) | 10 Min. | Bildschirmschoner an. |
| Darstellung | Ambient · Nordlicht · Fluid · Sterne · Seide · Medien · OLED · Fotos | Ambient | Bildschirmschoner an. |
| Animationsqualität | Sparsam · Ausgewogen · Hoch | Ausgewogen | Shader-Darstellungen (Nordlicht, Fluid, Sterne, Seide). |
| Foto-Quelle | Album / Bibliothek oder „Zuletzt hinzugefügte Fotos (alle Bibliotheken)“ | Zuletzt hinzugefügt | Darstellung „Fotos“. |
| Uhr anzeigen | An / Aus | An | OLED zeigt eine kleine, gedimmte, wandernde Uhr. |
| Datum anzeigen | An / Aus | An | Uhr an. Zeitformat und Datumsstil folgen der [Uhr](#39-uhr). |
| Medien-Artwork verwenden | An / Aus | An | Darstellung „Medien“. Nutzt in dieser Sitzung bereits angezeigte Bilder. |
| Artwork-Wechsel | Sekunden (10–300) | 30 s | Darstellung „Medien“ mit Artwork. |
| Helligkeit | Prozent (20–100) | 70 % | Dimmt nur den Bildschirmschoner. |
| Bildschirmschoner testen | Aktion | — | Vorschau bis zur nächsten Taste, ohne Speichern. |

### 3.8 Menütöne

| Einstellung | Optionen / Werte | Standard | Geräte | Beschreibung |
| --- | --- | --- | --- | --- |
| Menütöne | An / Aus | Aus | Alle | Leise Klicks bei Fokus und Aktivierung. Während der Wiedergabe stumm. Am TV bei Oberflächenleistung Sparsam stumm. Handys nutzen die Medienlautstärke. |
| Lautstärke Menütöne | Regler 0–100 % | 30 % | Alle | Lautstärke der Klicks. |
| Klangpakete | Schaltflächen oben auf der Seite | Warm (Standard) | Alle | Verweilen auf einem Paket spielt seinen Fokus- und Auswahlton; OK übernimmt das Paket für alle Ereignisse und lässt, welche Ereignisse eingeschaltet sind. Das aktive Paket ist hervorgehoben, ein gemischtes Set heißt „Eigener Klang“. Die **Testfolge** steht direkt unter den Paketen und wird beim Abspielen zu **Stoppen**. **Rückgängig** erscheint nach einem Paketwechsel und stellt die vorherigen Töne wieder her. |
| Feinabstimmung (Sound-Editor) | Je Ereignis: Fokuswechsel, Bestätigen / Öffnen, Zurück / Schließen, Einschalten, Ausschalten, Wert ändern, Erfolgsmeldung, Fehlermeldung | Eingebautes Set | Alle | Vorlagen, alphabetisch: Alu, Celesta, Deep Ambient, Filz, Holzklang, Kalimba, Kristall, Minimal, Rauch, Schwebend, Soft Glass, Sonar, Tape-Echo, Uhrwerk, Warm. Jede Vorlage hat eigene Ereignisregeln: Fokus und Wert bleiben kurz, Zurück und Aus fallen, Ein steigt, Erfolg antwortet mit einem Zwei-Ton-Intervall und ein Fehler fällt um eine sanfte Sekunde. Eigener Klang in sieben Gruppen — Klang: weicher Sinus, sanfte Glocke, Klangpolster, gezupfte Zunge (Karplus-Strong), Filzklavier, Marimba, Tick, FM-Ton (Verhältnis, Tiefe), Verstimmung, Luft; Hüllkurve: Anschwellen, Abklingen, Haltepegel, Tonlänge, Ausklingen; Tonhöhe: Tonhöhe, Gleiten je nach Ereignis oder in Cent, Vibrato (Tiefe, Tempo), zweiter Ton (fallende Sekunde, Terzen, Quarte, Quinte, Oktave; Versatz, Pegel); Filter: resonanter Tiefpass (Frequenz, Resonanz, Hüllkurve und Dauer), Tiefenfilter, Wärme; Hall: Anteil, Raumgröße, Nachhallzeit, Vorverzögerung, Dämpfung (folgt der Wärme oder eigene); Echo: Anteil, Abstand, Wiederholung, Ping-Pong; Ausgabe: Ereignislautstärke, Stereobreite, Sättigung. Klänge werden in Stereo berechnet; Sets aus früheren Versionen klingen unverändert. Export / Import als Datei. |

### 3.9 Uhr

Uhrzeit und Datum in den Seiten-Kopfzeilen einschließlich Detailseiten, auf der Startseite und im Player, auf TV und Handy. Am TV schwebt die Startseiten-Uhr über dem Hero; am Handy bekommt sie eine eigene Zeile. Farbe, Deckkraft, Schrift, Größe und Schatten gelten auch für die Player-Uhr. Auf schmalen Handy-Kopfzeilen wird die Uhrzeit bei Bedarf verkleinert und ein zu langes Datum gekürzt, damit die Bedienelemente erreichbar bleiben. Ein gemeinsamer Takt springt zur vollen Minute bzw. Sekunde und folgt Zeit- und Zeitzonenwechseln sofort; die Player-Uhr läuft auch bei offenem OSD weiter. Die Seite hat eine Live-Vorschau.

| Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- |
| Anzeigen | Aus · Nur Startseite · Überall (Kopfzeilen) · Überall + Player | Überall + Player | Wo die Uhr erscheint. |
| Format | 24 Stunden · 12 Stunden (AM/PM) · Wie System | 24 Stunden | Gilt auch für den Bildschirmschoner. |
| Sekunden | An / Aus | Aus | Aktualisiert jede Sekunde; kostet auf langsamen Fernsehern etwas Leistung. |
| Datum | Aus · Kurz (Di., 27. Okt.) · Lang (Dienstag, 27. Oktober) · Numerisch (27.10.) | Kurz | Gilt auch für den Bildschirmschoner. |
| Datum neben der Uhr | An / Aus | Aus | Eine Zeile statt Datum unter der Uhrzeit. |
| Größe | Klein · Mittel · Groß | Mittel | |
| Schrift | Wie Oberfläche · Leicht · Kräftig · Monospace | Wie Oberfläche | |
| Farbe | Weiß · Akzentfarbe · Gedimmt | Weiß | |
| Deckkraft | 40–100 % | 92 % | |
| Schatten | Aus · Weich · Kräftig | Weich | |
| Endzeit im Player | An / Aus | An | Zeigt „Endet um …“ neben der Restzeit. |

Auf Home bilden Uhr und optionales Wetter eine gemeinsam ausgerichtete Kopfzeilengruppe. Bei ausgeschaltetem Wetter oder einem vorübergehend nicht erreichbaren Wetterdienst bleibt die Uhr sichtbar und korrekt positioniert, ohne Wetter-Platzhalter.

Die Uhr-Einstellungen sind Teil der Einstellungssicherung; ältere Sicherungen übernehmen ihren bisherigen 24-Stunden-Schalter.

„Überall (Kopfzeilen)“ zeigt die Uhr außerhalb des Players; für die Wiedergabe ist „Überall + Player“ vorgesehen. Der Bildschirmschoner übernimmt Zeitformat und Datumsstil, behält aber seine eigene Helligkeit und OLED-Abdunklung.

**Netzwerk-Symbol** (Einstellungen › Uhr): Immer · Nur bei Abweichung · Aus. Ein kleines Zeichen neben Uhr und Wetter in Seitenköpfen, Detail-Leiste, Home und Einstellungen zeigt die Verbindungsart, ein Schloss bei aktivem VPN und einen Punkt bei Abweichung (grau offline, orange Aktion nötig, pulsierend beim Wecken). Auswählen öffnet das **Netzwerk-Panel**: Netz, VPN, jeder Server mit seinen Diensten und Internet, jeweils mit der passenden Aktion (Wecken, Erneut versuchen, Einstellungen); der Sitzungsverlauf bleibt darunter eingeklappt.

### 3.10 Wetter

Unter **Einstellungen › Darstellung › Wetter**, auch im Einstellungsumfang Einfach. Wetter ist zunächst deaktiviert. Die Einstellungen bleiben erreichbar, wenn der Menüeintrag ausgeblendet ist.

| Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- |
| Wetter aktivieren | An / Aus | Aus | Vorhersagen für selbst gespeicherte Orte; keine Standortberechtigung nötig. |
| Orte | Bis zu fünf Orte suchen und speichern | Keine | Aktiven Ort auswählen; die Vorhersage verwendet dessen Zeitzone. |
| Wetter im linken Menü anzeigen | An / Aus | An, sobald Wetter aktiviert ist | Öffnet die Wetterseite über die TV-Seitenleiste; am Handy steht sie in der Quellenauswahl. |
| Wetter im Seitenkopf | An / Aus | An, sobald Wetter aktiviert ist | Symbol und Temperatur auf der Startseite und in Kopfzeilen, unabhängig von Uhr und Menüeintrag. |
| Wetter im Bildschirmschoner | An / Aus | Aus | Wandert mit dem gedimmten Uhrblock; funktioniert auch bei ausgeblendeter Uhr. |
| Temperatur / Wind | °C oder °F; km/h, m/s, mph oder Knoten | °C / km/h | Die Einheit wird mit gespeicherten Werten gesichert, damit alte Daten nicht falsch beschriftet werden. |
| Radardienst | RainViewer oder DWD | Keine Auswahl | Muss ausdrücklich gewählt werden. DWD ist regional; RainViewer hängt von verfügbaren Radaranlagen ab. |
| Satellitendienst | NASA GIBS oder EUMETSAT | Keine Auswahl | NASA liefert tägliche Farbbilder; EUMETSAT bietet ein eigenes Infrarotprodukt. |

Die Wetterseite zeigt aktuelle Werte, die nächsten 24 Stunden und sieben Tagesvorhersagen von [Open-Meteo](https://open-meteo.com/en/docs) sowie eigene Reiter für Radar und Satellit. Ein Ortswechsel lässt die Anbieterwahl bestehen. Kopfzeile und Bildschirmschoner verwenden denselben Vorhersage-Cache. Bei normaler sichtbarer Nutzung werden Vorhersagen nach 30 Minuten erneuert; auch ein manueller Neuversuch beachtet die Abrufbegrenzungen.

Auf Karten stehen Anbieter, Produkt und Bildzeit. Radar- und Satellitenkarten bleiben auf den ausgewählten Ort zentriert. „Vergrößern“ und „Verkleinern“ ändern den Ausschnitt um diesen Ort; Zoom und verfügbare Kartenanimationen lassen sich per Fernbedienung oder Touch bedienen. **Kein automatischer Anbieterwechsel:** Bei einem Ausfall selbst erneut versuchen oder einen anderen Dienst wählen. Ein Dienstfehler, fehlende Abdeckung und eine leere Niederschlagsebene bedeuten nicht alle „kein Regen“. Bereits geladene Bilder können mit ihrem Speicherstatus sichtbar bleiben; offline stehen nur zuvor geladene Ausschnitte und Bilder zur Verfügung. Android kann Cachedateien löschen. Ortssuche, Vorhersagen und Karten verwenden bei aktiviertem Wetter das Internet. „Nur lokales Netzwerk“ beschränkt Medienserver-Verbindungen und kann dabei eingeschaltet bleiben. Wetter deaktivieren beendet laufende Abrufe und verhindert neue.

Anbieterdokumentation: [RainViewer](https://www.rainviewer.com/api/weather-maps-api.html), [DWD](https://geoportal.dwd.de/), [NASA GIBS](https://nasa-gibs.github.io/gibs-api-docs/), [EUMETView](https://user.eumetsat.int/data-access/eumetview/resources). Radar ist regional unterschiedlich verfügbar. Satellitenbilder und Modellvorhersagen sind unterschiedliche Produkte mit eigenen Zeitständen. Die App zeigt die jeweilige Quelle an.

Wetter-Einstellungen, Orte, Menü-/Anzeigeschalter und beide ausdrücklich gewählten Kartendienste sind in Sicherungen und Einstellungsübertragungen enthalten. Ältere Sicherungen ohne Wetter-Feld erhalten die Auswahl auf dem empfangenden Gerät. Vorhersagen und Kartenbilder werden als Cache nicht übertragen.

Fehler bei Wetter, Karten und Ortssuche verwenden die gemeinsamen Hinweis-Komponenten der App. Gespeicherte Daten bleiben mit einem kompakten Statushinweis sichtbar; fehlende Abdeckung wird als Information angezeigt. Wiederholen-Schaltflächen bleiben beim Laden erhalten, und die Kartenansicht lässt sich scrollen, damit alle Bedienelemente erreichbar bleiben. Automatische Aktualisierungsfehler bleiben in ihrer Ansicht. Ein ausdrücklich wiederholter Abruf kann einmal über das normale Benachrichtigungssystem auf einen Fehler hinweisen, wenn seine Ansicht inzwischen ausgeblendet ist. Abgebrochene oder überholte Versuche melden nichts; Wetterhinweise unterbrechen keine Wiedergabe.

---

## 4. Medienquellen & Konten

### 4.1 Plex

| Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- |
| Plex aktivieren | An / Aus | An | Blendet Plex aus; Server und Zugangsdaten bleiben erhalten. |
| Anmelden / Abmelden | Code über plex.tv/link mit QR | — | Kontoverknüpfung. |
| Gespeicherte Server | Liste; entfernen | — | Aktiver Server mit ●; WOL-Kennzeichen bei gesetzter MAC. |
| Server suchen | Aktion | — | Suche im LAN („Im LAN gefunden“). |
| Server-IP · Port · Zugriffstoken (optional) | Text | Port 32400 | Manuelle Verbindung. |
| HTTPS verwenden | An / Aus | Aus | Für Reverse Proxy oder TLS. |
| Sichere Adresse verwenden | Aktion | — | Nach der Anmeldung angeboten, wenn der Server eine plex.direct-HTTPS-Adresse hat. |
| Verbindung testen | Aktion | — | Prüft Adresse und Token. |
| Server beim Start wählen | An / Aus | An | Nur bei mehreren gespeicherten Servern. |
| Nur lokales Netzwerk | An / Aus | An | Beschränkt Medienverbindungen auf das LAN. Aus zeigt eine Klartext-Warnung, wenn HTTPS aus ist. |
| Automatisch aktualisieren | Aus, 30, 60, 120 s | 60 s | Lädt Plex-Startseite und sichtbare Mediathek neu. |
| Titelmusik | An / Aus | Aus | Spielt die Titelmusik auf Detailseiten. |
| Titelmusik-Lautstärke | 20, 40, 60, 80 % | 40 % | Gilt für Plex, Jellyfin und Emby. Sichtbar bei eingeschalteter Titelmusik. |
| Bibliotheken | Je Bibliothek ein-/ausblenden | Alle sichtbar | Bibliotheken in Menü und Startseite. |

### 4.2 Jellyfin und Emby

Beide Seiten haben dieselben Einstellungen.

| Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- |
| Jellyfin aktivieren / Emby aktivieren | An / Aus | Aus | Bindet Bibliotheken, Suche, Startseite und Wiedergabe ein. |
| Gespeicherte Server / Server suchen | Liste, LAN-Suche | — | Server wechseln oder entfernen. |
| Server-IP · Port | Text | 8096 | Manuelle Verbindung. |
| Basispfad (optional) | Text, z. B. `/jellyfin`, `/emby` | Leer | Für Reverse Proxys. |
| HTTPS verwenden | An / Aus | Aus | Reverse Proxy oder TLS. |
| Benutzername · Passwort | Text | — | Anmelden / Abmelden. |
| Verbindung testen | Aktion | — | |
| Titelmusik | An / Aus | Aus | Wie bei Plex. |
| Bibliotheken | Ein-/ausblenden | Alle sichtbar | |

### 4.3 TVHeadend

| Einstellung | Optionen / Werte | Standard | Engines | Beschreibung |
| --- | --- | --- | --- | --- |
| TVHeadend aktivieren | An / Aus | Aus | — | Live-TV, Programmführer, Aufnahmen und Timer. |
| Serveradresse · Port | Text | Port 9981 | — | |
| Benutzername · Passwort | Text | — | — | Das Konto braucht Rechte für Programmführer, Live-TV und Aufnahmen. |
| Stream-Profil (optional) | Text | Leer | — | Name des TVHeadend-Streamprofils. |
| HTTPS verwenden | An / Aus | Aus | — | |
| Verbindung testen | Aktion | — | — | |
| Untermenü-Einträge | Live · Programm · Aufnahmen · Timer | Alle | — | |
| Live-TV auf der Startseite anzeigen | An / Aus | An | — | |
| TVHeadend-Player | Media3 · VLC · MPV | Wie der globale Player, bis geändert | — | Standard-Renderer für Live-TV und Aufnahmen; auch im Player wechselbar. |
| Deinterlacing | Aus · Automatisch · An | Aus | VLC, MPV | Media3 zeigt nur einen Hinweis. |
| Verfahren | Siehe [7.5](#75-deinterlacing) | Automatisch | VLC, MPV | Für VLC und MPV getrennt gespeichert. |
| Live-TV · Audio und Video nach Breite | Editor | — | Alle | Eigene Audio-/Video-Presets für Live-Sender je Quellbreite (geöffnet über *Standard-Player*). |

**Aufnahmen und Timer** (TVHeadend, Jellyfin, Emby): Jede Zeile hat daneben eigene Buttons **Info**, **Bearbeiten** und **Löschen**; der Detaildialog bietet dasselbe. Löschen einer Aufnahme und Abbrechen eines Timers fragen nach (Fokus zuerst auf Zurück). Fehlgeschlagene Aufnahmen werden gelöscht, nicht abgebrochen. **Bearbeiten** setzt Vor- und Nachlauf; bei TVHeadend außerdem Priorität und bei Serien-Timern Aktiv/Pausiert (TVHeadend: 0 Minuten heißt Vorlauf des DVR-Profils). Plex-Timer sind nicht bearbeitbar.

**Bilder:** Zeilen und Dialoge zeigen das eigene Bild der Aufnahme, sonst Fanart, die EPG-Sendung, aus der sie stammt, ein per exaktem Titel auf TMDb gefundenes Bild (nur mit TMDb-Schlüssel; ohne Server-Zugangsdaten geladen) und zuletzt das Senderlogo. Jellyfin/Emby nutzen zusätzlich Thumb- und Serienbilder.

### 4.4 SmartTube (YouTube)

| Einstellung | Optionen / Werte | Standard | Geräte | Beschreibung |
| --- | --- | --- | --- | --- |
| SmartTube aktivieren | An / Aus | An | Alle | Modul in Navigation und Suche. |
| SmartTube anmelden | Gerätecode über yt.be/activate, QR-Code | — | Alle | QR-Code und Browser-Link öffnen youtube.com/activate mit bereits eingetragenem Code; der Code bleibt zum Abtippen bei yt.be/activate sichtbar. Am TV erscheint der QR-Dialog hier und auf der YouTube-Seite. Am Handy kopiert der Link den Code zusätzlich. Ohne Anmeldung als Gast nutzbar. |
| SponsorBlock | An / Aus | An | Alle | Überspringt erkannte Sponsorabschnitte. |
| Nächstes Video automatisch abspielen | An / Aus | Aus | Alle | Spielt am Ende den ersten Vorschlag. |
| Angezeigte Bereiche | Start, Abos, Verlauf, Playlists, Shorts, Musik, News, Gaming, Live, Kids | Alle | Alle | Bereiche im Modul. |
| Maximale Videoauflösung (Media3) | Auto, 720p, 1080p, 1440p, 2160p | Auto | Alle | Qualität und Codec wählst du im Player aus den verfügbaren Spuren. |
| Verbindung (Media3) | Klassisch (OkHttp) · Play-Dienste (Cronet) · Android (eingebaut) | Klassisch | Alle | Netzwerk-Engine des Media3-Players. Auch im Player unter Video › Stream; ein Wechsel dort öffnet das Video an der aktuellen Stelle neu und bleibt gespeichert. |
| Puffergröße (Media3) | Klein (30 s) · Mittel (50 s) · Groß (3 min) | Mittel | Alle | Wie im Original-Client; auch im Player unter Video › Stream. |
| Verknüpfen mit der YouTube-App erlauben | An / Aus | Aus | TV | „Auf dem Fernseher ansehen“: Handys öffnen, pausieren, spulen und stoppen Videos hier. Danach „TV-Code anzeigen“ / „Alle Handys trennen“. |

Reine Kanallisten bieten passende Sortierungen (Anbieterreihenfolge oder Titel), aber keine Videofilter oder Sortierung nach Dauer. In gemischten Ergebnissen wirken Videofilter nur auf Videos; Kanalkacheln bleiben sichtbar. Videos innerhalb eines Kanals behalten ihre üblichen Filter und Sortierungen. Gespeicherte Videoeinstellungen bleiben beim Besuch einer Kanalliste erhalten.

Die Kennzeichnung **Neue Videos** auf einer Kanalkarte zeigt an, dass YouTube/SmartTube für dieses Abo neue Inhalte meldet. Sie ist kein Online- oder Live-Status des Kanals. Laufende und geplante Live-Videos haben ihre eigene Kennzeichnung am jeweiligen Video.


### 4.5 Radio (Radio Browser)

**Radio** ist das eingebaute Internetradiosystem von Ambient TV auf Basis von [Radio Browser](https://www.radio-browser.info/). Unter *Medienquellen & Konten* lässt es sich ohne Server, Benutzerkonto oder API-Schlüssel aktivieren – auch als einziges Mediensystem.

- **Beliebt**, **Favoriten**, **Zuletzt gehört**, **Genres**, **Länder** und **Sprachen** bieten durchsuchbare Senderlisten mit Seitenabruf, A–Z-Leiste und Fernbedienungs-/Touch-Navigation.
- Sender sind über die Radio-Ansicht und die globale Suche auffindbar. Name, Logo, Land, Codec und Bitrate erscheinen, soweit verfügbar. Favoriten verwenden stabile Senderkennungen; der Hörverlauf bleibt lokal.
- Die Wiedergabe nutzt den gemeinsamen **Audio-Player und das OSD** mit Hintergrundwiedergabe, Live-Metadaten, Vor/Zurück für die aktuelle Liste und begrenzten Wiederverbindungsversuchen. Live-Radio bietet keine spulbare Zeitleiste.
- Sender- und Kategorienlisten werden zwischengespeichert. Gespeicherte Favoriten bleiben bei Katalogausfall sichtbar; für den Ton wird weiterhin ein erreichbarer Stream benötigt.
- Aktivierung und Favoriten werden gesichert. Android Auto bietet Radiofavoriten, Verlauf, beliebte Sender und Kategorien. Siehe [technische Radio-Notizen](RADIO_BROWSER_INTEGRATION.md).

### 4.6 Trailer

| Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- |
| TMDB-Schlüssel oder Lesetoken | Text; Prüfen und speichern / API-Key entfernen | — | Schlüssel von themoviedb.org; keine Anmeldung. |
| Trailer aktivieren | An / Aus | An | Trailer auf Detailseiten und in Trailer-Reihen. |
| Bevorzugte Trailer-Sprache | Gerätesprache · Deutsch · English | Gerätesprache | |

### 4.7 DLNA

| Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- |
| Server | Suchen und hinzufügen | — | UPnP-/DLNA-Medienserver im LAN. Optional Wake-on-LAN pro Server (MAC, automatisch vor dem Durchsuchen wecken, jetzt wecken). |

### 4.8 Dateien

| Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- |
| Dateien im Menü anzeigen | An / Aus | Aus | Lokale Ordner, SMB, NFS, WebDAV und SFTP ohne Medienserver. |
| Quellen und Dateien öffnen | Ordner hinzufügen · NAS hinzufügen | — | Lokal: Android-Ordnerauswahl mit dauerhaftem Lesezugriff. NAS: SMB (Freigabe, Domäne/Arbeitsgruppe, Benutzer, Passwort) (SMB 2/3 oder ausdrücklich das alte SMB1) oder NFSv3/NFSv4.0 über TCP (UID/GID). WebDAV über HTTP/HTTPS mit Basic- oder Digest-Anmeldung sowie SFTP mit Passwort oder SSH-Schlüssel sind ebenfalls verfügbar. Optional Wake-on-LAN je Quelle. |
| Untermenü-Einträge | Einträge von Dateien (Durchsuchen, Favoriten, Zuletzt geöffnet, Weiterschauen) | Alle | Sichtbar, wenn Dateien an ist. |

Dateien laufen über den gemeinsamen Player (Media3/VLC/MPV) mit einer lokalen HTTP-Brücke. Nicht unterstützt: NFS-Kerberos, NFSv4.1+-Sessions.

#### Musik in Dateien/NAS
In Ordnern mit Musik liest die App im Hintergrund die Tags (MP3/ID3v2, FLAC, M4A/ALAC/AAC; bis 300 Dateien je Ordner) und zeigt Titel mit Tracknummer und Interpret. Tragen die meisten Dateien eine Tracknummer, wird der Ordner als Album nach CD und Track sortiert – in dieser Reihenfolge läuft auch die Wiedergabe. Ein Cover (`cover.jpg`, `folder.jpg`, `front.jpg`, `AlbumArt…`) erscheint mit Album und Interpret über der Liste sowie im Player. Ogg/Opus, WMA und APE zeigen weiter den Dateinamen; eingebettete Cover werden nicht gelesen.

### 4.9 WireGuard / VPN

| Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- |
| wg-quick-Konfiguration einfügen / Konfiguration laden | Text oder Datei | — | Importiert einen Tunnel. Übliche Exporte (wg-quick, FRITZ!Box, Mullvad, ProtonVPN, WARP, …) werden erkannt. IPv4-Tunnel. |
| Konfiguration speichern · Verbindung testen · Verbinden · Trennen · Konfiguration entfernen | Aktionen | — | Status: inaktiv, verbindet, aktiv, fehlgeschlagen. Details zeigen Endpoint, Adresse, DNS, erlaubte IPs, Keepalive, MTU. |
| Plex / Jellyfin / Emby / TVHeadend über WireGuard | Je An / Aus | Aus | Sichtbar mit importiertem Tunnel (auf *Server & Wake-on-LAN* und den Systemseiten). Wake-on-LAN dieses Systems läuft ebenfalls durch den Tunnel. |

### 4.10 IPTV (M3U/XMLTV)

Einstellungen › Systeme & Konten › **IPTV**: beliebig viele M3U-Wiedergabelisten (http/https) mit optionalem XMLTV-Programmführer (`.xml` oder `.xml.gz`; leer = `url-tvg` aus der Liste) und optionalem User-Agent. Sender, Gruppen, Logos, `tvg-chno` und `#EXTVLCOPT`-User-Agent/Referer werden übernommen. Jede Liste erscheint im Menü unter **IPTV** mit Live und Programm und nutzt die Live-TV-Ansichten und den Live-Player. Die Liste wird 6 h, der Programmführer 12 h zwischengespeichert (offline gilt die letzte geladene Liste). Adressen werden verschlüsselt gespeichert und sind nur in Backups mit Zugangsdaten enthalten. Keine Aufnahmen/Timer.

---

### 4.11 Monogram (Telegram-Medien)

**Verfügbarkeit:** Full-Releases liefern Monogram mit. Bei Modular installierst du zuerst die Monogram-Systembibliothek. Monogram muss mit eigenen Telegram-API-Zugangsdaten aktiviert werden. Entwickler-/Debug-Builds können es auslassen. Die Integration steht unter GPL-3.0-only; siehe [Einrichtung](../README.de.md#monogram-einrichten-telegram-medien) und [technische Integrationsdoku](monogram-integration.md). Die Wiedergabekompatibilität hängt vom Renderer, Medienformat und Gerät ab.

| Einstellung | Optionen / Werte | Standard | Geräte | Beschreibung |
| --- | --- | --- | --- | --- |
| Monogram aktivieren (interner Systemschlüssel: Telegram) | An / Aus | Aus | Alle | Zeigt private Kanalmedien nach der Telegram-Anmeldung an. |
| API-ID + API-Hash | Zahl + verdeckter 32-stelliger Hex-Hash | Leer | Alle | Telegram-API-Anwendung auf [my.telegram.org/apps](https://my.telegram.org/apps) erstellen. Beide Felder sind auch bei deaktiviertem System sichtbar; gemeinsame verschlüsselte Speicherung (nicht in der APK). |
| API-Zugangsdaten speichern | Aktion | — | Alle | Prüft ID/Hash und initialisiert den abgemeldeten Native-Client neu; zum Ändern zuvor abmelden. |
| Monogram-Konto: QR-Anmeldung | Mit Telegram unter Geräte scannen und bestätigen | — | TV | Telegram-`tg://login`-Token; ein zweites, bereits angemeldetes Gerät ist nötig. |
| Monogram-Konto: Telefoncode | Telefonnummer mit Ländervorwahl; Code anfordern/bestätigen/erneut senden | — | TV, Handy | Anmeldung auch auf dem Handy ohne eigenen QR-Scan; bei Bedarf Passwort für Zwei-Schritt-Verifizierung. |
| Kontostatus / Abmelden | Verbundenes Konto · Abmelden | Abgemeldet | Alle | Katalog, Menüs und Home-Reihen nach Autorisierung; Abmelden sperrt private Daten und leert Caches. |
| Untermenü-/TV-Chips und Home-Reihen | Neue Medien · Kanäle · Videos · YouTube-Links · Musik und Audio · Fotos | Alle sechs wählbar | Alle | Kategorien getrennt im Home-Editor und Systemmenü konfigurierbar. |
| Ansichten und Cards | Reihen · Raster · Liste · Info-Liste | Reihen | Alle | 16:9-Cards wie SmartTube, Kanal-Avatar/-Name, Datum und Laufzeit; Lazy Paging (Reihen seitwärts; auf Start werden weitere Abschnitte beim Scrollen nachgeladen) und Fokuswiederherstellung. |
| Beitragsdetails / YouTube | Vollständiger Beitragstext und YouTube-Vorschaubilder | — | Alle | Auch gemischte Foto-/Videobeiträge mit YouTube-Links; Übergabe an SmartTubes Wiedergabeauswahl. |
| Player und Kanal-OSD | Media3 · VLC · MPV; Kanalbild, Beitreten/Verlassen | Globale Playerwahl | Alle | MTProto-Bytebereiche und gemeinsames Player-OSD. Die Kompatibilität hängt vom Renderer und Gerät ab. |

**Backup:** Normale Sicherung enthält Monogram-Ansicht, Anzeigename, TV-Chips und Home-Reihen. Nur *Export mit Zugangsdaten* enthält API-ID/Hash in einer passwortverschlüsselten Sicherung. Native Telegram-Sitzungen, Codes, Passwörter, private Medien und Thumbnails sind nicht auf andere Geräte übertragbar. Vor einer Veröffentlichung sind Monogram-GPL und Telegram-API-Bedingungen zu prüfen.

---

### 4.12 RomM (Spieleserver)

Einstellungen › Medienserver › **RomM** (auch im Katalog „System hinzufügen“ und bei der Ersteinrichtung): die Spiele des eigenen [RomM](https://romm.app)-Servers, mit eigenem Menüpunkt mit **Alle Spiele**, **Favoriten**, **Zuletzt gespielt** und den Plattformen von RomM unter den Namen, die sie dort haben. Aufgeführt werden nur Plattformen, die ein Core dieser App spielt (dieselben Konsolen wie bei lokalen Spielen); Einträge ohne Datei auf dem Server (RomMs reine Sammlungseinträge physischer Spiele) fehlen.

| Einstellung | Optionen / Werte | Standard | Geräte | Beschreibung |
| --- | --- | --- | --- | --- |
| RomM verwenden | An / Aus | Aus | Alle | Zeigt die Spiele des Servers im Menü und spielt sie im Spiele-Player. |
| Adresse | Wie im Browser (`http://nas:8080`, `https://spiele.example.com/romm`) | Leer | Alle | Ein eingefügtes `/api` wird entfernt. Anfragen folgen *Nur lokales Netzwerk* und den WireGuard-Routen wie bei jedem Server. Angemeldet wird die Adresse angezeigt, lässt sich aber nicht ändern: Eine Anmeldung geht nie an eine andere Adresse; nach dem Abmelden ist das Feld wieder frei. |
| Mit Code anmelden | QR-Code + Code | — | TV, Handy | RomM 5: Ein angemeldetes Handy bestätigt dieses Gerät (Geräte-Autorisierung). Die App bekommt ein eigenes Geräte-Token; kein Passwort wird gespeichert. |
| Andere Anmeldung | Kopplungscode oder Client-Token (RomM 4.8+); Benutzername und Passwort (jede Version) | — | Alle | Token und Passwort liegen verschlüsselt und werden nie exportiert. |
| Verbindung prüfen / Bibliothek neu laden / Abmelden | Aktionen | — | Alle | Abmelden entfernt die Bibliotheksliste dieses Servers vom Gerät. |

**Bibliothek:** die Bausteine der Spielebibliothek: Kopfzeile, Bereichs-Chips, Sortierleiste, Ansichtsoptionen und Raster/Liste/Reihen. Ansicht, Spalten, Zeilen, Titelart und Sortierung sind dieselben Einstellungen wie bei lokalen Spielen. Die Bibliotheksliste bleibt je Server auf dem Gerät, Menü und Bibliothek öffnen sofort und bleiben offline nutzbar; beim Öffnen von RomM wird der Server erneut gelesen, wenn die Kopie älter als 10 Minuten ist (und mit **Neu laden**). Detailseite mit Cover, Screenshot, Beschreibung, Genres, Spielerzahl, Entwickler und Publisher aus RomM.

**Spielen:** RomM-Spiele starten im selben Spiele-Player mit demselben OSD, denselben Panels, Tastenbelegungen, Cores, Core-Optionen und Bildeinstellungen (die gehören zum System und Core, nicht zur Quelle). Das Spiel (eine Datei oder RomMs ZIP eines Spiels aus mehreren Dateien/Discs) wird in den Spiele-Cache geladen (4 GB, älteste zuerst entfernt) und beim nächsten Mal ohne Server von dort geöffnet.

**Vom Server verwaltete Daten:** Bei RomM-Spielen gehören Firmware, Speicherstände im Spiel und Spielstände dem Server; lokale Spiele behalten ihre wie bisher auf dem Gerät. Vor dem Start wird die Kopie auf dem Gerät mit dem Server abgeglichen: die Firmware der Plattform aus RomM (per MD5 geprüft; auf dem Server entfernte Firmware verschwindet auch hier; Hilfsordner der Cores wie Schriften kommen aus dem gemeinsamen Systemordner, Firmware nie), der neueste Speicherstand im Spiel (`.srm`) und alle Spielstände. Jedes Speichern, Umbenennen, Löschen und der automatische Stand beim Verlassen gehen zurück an den Server. Spielstände tragen Art, Nummer, Namen und Core-Build im Dateinamen auf dem Server, so behält sie jede RomM-Version und Stände eines anderen Core-Builds bleiben gekennzeichnet; Stände anderer Programme bleiben unberührt. Das Info-Panel des Spiels zeigt den Stand (auf dem Server, wird gesendet, wartet auf den Server). Ohne Verbindung wird der letzte Stand gespielt und die Änderungen gehen an den Server, sobald er wieder antwortet. Fehlt eine nötige Firmware in RomM, nennt der Spielstart sie.

**Core-Daten:** Was ein Core selbst in den Speicherordner schreibt (Memory Cards, NAND einer Konsole, PSP-SAVEDATA, Backup-RAM), gehört zu dem Spiel, das beim Ändern lief. Es geht als `ambient-data.zip` zu den Speicherständen dieses Spiels in RomM, mit dem Datum jeder Datei; vor dem Start ersetzen Dateien aus seinem Archiv die Kopie auf dem Gerät nur dort, wo die Kopie im Archiv neuer ist. Caches, Logs und Core-Einstellungen bleiben auf dem Gerät; ein Archiv über 64 MB wird nicht gesendet.

**Favoriten:** Ein RomM-Spiel als Favorit zu markieren wirkt sofort und geht in die eigene **Favorites**-Sammlung des Benutzers auf dem Server (fehlt sie, wird sie wie in RomMs Weboberfläche angelegt); beim Öffnen von RomM kommt diese Sammlung zurück, so erscheinen auch in RomM oder auf einem anderen Gerät markierte Favoriten hier. Ohne Verbindung wartet die Änderung auf den Server. Ein gespieltes Spiel setzt außerdem sein *Zuletzt gespielt* in RomM, so folgt „Zuletzt gespielt“ auch über Geräte und andere RomM-Programme hinweg.

**Startseite und Suche:** Der Startseiten-Editor bietet RomMs **Zuletzt gespielte Spiele**, **Lieblingsspiele** und **Alle Spiele** als Reihen mit denselben Karten wie lokale Spiele; die globale Suche listet passende RomM-Spiele. Beide lesen die Bibliotheksliste auf dem Gerät und warten nie auf den Server.

**Offline:** RomM zählt als Server wie Plex, Jellyfin oder TVHeadend: Ist sein Rechner offline, werden alle Dienste darauf als offline angezeigt.

---

### 4.13 Moonlight (PC-Spiele streamen)

Spiele von einem PC mit Sunshine (oder einem kompatiblen Host) über die eingebaute Moonlight-Engine streamen.

| Punkt | Beschreibung |
| --- | --- |
| PC suchen | Sucht im Heimnetz; bereits eingetragene PCs erscheinen als gefunden. Fehlende Freigabe „Lokales Netzwerk“ oder fehlendes WLAN wird genannt, „Kein PC gefunden“ bei null Treffern. Manuelle Eingabe per Adresse. |
| Koppeln | Die angezeigte PIN am Host eingeben. Außerhalb des Heimnetzes sagt die App das sofort, statt zu warten; Zeitüberschreitung und TLS-Abbruch haben eigene Meldungen. |
| Bibliothek | Apps und Spiele je Host als Karten in der Form der Host-Artwork (quadratische Icons, 16:9-Banner oder 2:3-Box-Art). |
| Streaming-Qualität | Auflösung, Bildwiederholrate, Video-Codec, Bitrate und Audiokanäle je Host. |
| Touch-Steuerung (Handy) | Maus am Finger (Standard): Tippen klickt, Ziehen hält die linke Taste, langes Drücken klickt rechts · Trackpad: relative Bewegung auf die Stream-Auflösung skaliert, Tap-and-a-half zieht, Doppeltippen ist ein Doppelklick · beide: Zwei-Finger-Tippen klickt rechts, zwei Finger scrollen · Nativer Touchscreen: braucht einen virtuellen Touchscreen am PC. Je Host im Player-Menü und in den Qualitätseinstellungen. |
| Ausrichtung | Handys folgen der Drehung (auch Hochformat), um das Bild liegt der Ambient-Hintergrund; der TV bleibt quer. |
| Startfehler | Ein abgelehnter Start (etwa kein Display oder Encoder am Host) oder ein verlorener Host wird erklärt statt mit einem nackten Fehlercode. |

Controller, Tastatur und Maus werden an den Host weitergegeben. Technische Hinweise: [MOONLIGHT_INTEGRATION.md](MOONLIGHT_INTEGRATION.md).

### 4.14 X

X zeigt Videos, GIFs und Fotos aus dem eigenen Konto im Lesemodus. Die Medien können in Startseitenreihen und der Suche erscheinen. Vor der Anmeldung zeigt die App einen Hinweis zum inoffiziellen Zugriff und möglichen Kontoeinschränkungen. Siehe [Einrichtung und Funktionsumfang](x-integration.md).

## 5. Geräte & Netzwerk

### 5.1 Handy & Geräte

| Einstellung | Optionen / Werte | Standard | Geräte | Beschreibung |
| --- | --- | --- | --- | --- |
| Verbindungen auf diesem TV erlauben | An / Aus | Aus bis zur Kopplung | TV | Gekoppelte Geräte verbinden sich, solange die App offen ist. Erreichbarkeit im Hintergrund braucht „Über anderen Apps einblenden“. |
| Handy koppeln / Mit TV verbinden | Aktion | — | TV / Handy | QR-Code oder achtstelliger Code. Siehe [§12](#12-handy-tablet-und-tv-zusammen). |
| Fernbedienung · Wiedergabe öffnen · Fernsteuerung trennen | Aktionen | — | Handy | Sichtbar während der Verbindung. |
| Steuerung beenden | Aktion | — | TV | Beendet die laufende Fernsteuerung. |
| Letzten Stand dieses Geräts wiederherstellen | Aktion | — | TV | Sichtbar, wenn eine Übertragung ein Wiederherstellungs-Backup angelegt hat. |

### 5.2 UPnP-Receiver

| Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- |
| Im Netzwerk als Abspielgerät anbieten | An / Aus | Aus | Apps wie BubbleUPnP, Web Video Caster oder VLC senden Videos und Musik. Braucht den lokalen Netzwerkzugriff. |
| Sichtbarer Name im Netzwerk | Text | Gerätename | |
| Vor dem Abspielen fragen | An / Aus | An | Fragt am TV, wenn ein Gerät zum ersten Mal abspielt. Sichtbar bei eingeschaltetem Receiver. |
| Freigegebene Geräte vergessen | Aktion | — | Sichtbar bei eingeschaltetem Receiver. |

### 5.3 Server & Wake-on-LAN

Dienste auf demselben Rechner werden anhand von Host bzw. MAC-Adresse zusammengefasst: Plex, Jellyfin, Emby, TVHeadend, NAS und DLNA. Eine gemeinsame MAC-Adresse kann auf die Dienste der Gruppe übernommen werden; Verbindungsdaten bleiben je Dienst erhalten.

| Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- |
| MAC-Adresse für automatisches Wecken | Text; MAC-Adresse finden / MAC prüfen | Leer | |
| Beim Start automatisch wecken | An / Aus | An | TVHeadend: weckt bei Nichterreichbarkeit und wartet. |
| Verbindung testen · Jetzt wecken | Aktionen | — | |

Für alle Systeme gemeinsam, am Ende der Seite:

| Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- |
| Wake-on-LAN-Wiederholungen | Aus · 1× · 2× · 3× · 5× | 2× | Antwortet der Server nach Ablauf der Wartezeit nicht, werden neue Pakete gesendet und erneut gewartet, höchstens so oft. Gilt für Plex, Jellyfin, Emby, TVHeadend, NAS-Quellen (SMB, NFS, WebDAV, SFTP; jeder Durchgang nutzt die Wartezeit der Quelle) und DLNA; die kurze Prüfung beim Zurückkehren in die App wird nie wiederholt. |

**Je Server (Rechner):** Jeder Rechner hat einen Einstellungsblock für alle seine Dienste: **Name** (leer: der Name, den der Medienserver meldet), **Wecken** — Beim App-Start · Wenn ich etwas davon öffne · Nur von Hand (braucht eine MAC-Adresse) — ein gemeinsamer Weckvorgang für alle Dienste darauf, **Über VPN erreichen** und die **Wartezeit** nach dem Wecken (Weckpakete werden darin wiederholt). Ein von einem Dienst gestarteter Weckvorgang gilt für alle; Dienste ohne eigenes Auto-Wecken warten darauf, statt „offline“ zu melden. Beim Einrichten von Plex, Jellyfin, Emby, TVHeadend oder einem NAS übernimmt **Vorhandenen Server verwenden** einen bekannten Rechner, neben LAN-Suche und manueller Eingabe. Auf der Detailseite eines schlafenden Servers weckt **Abspielen, sobald bereit** ihn und startet die Wiedergabe, sobald er antwortet.

### 5.4 Android Auto (Audio)

Auf unterstützten Android-Auto-Geräten erscheint Ambient TV als **Audiobrowser** in der normalen, fahrergerechten Bedienoberfläche. Verfügbar sind Radio Browser (Favoriten, Verlauf und Kategorien), konfigurierte **Radiosender** aus IPTV/TVHeadend, Musikbibliotheken aus Plex/Jellyfin/Emby, DLNA-Audio und lokale/SMB-/NAS-Audiodateien. Durchsuchen und Sprachsuche hängen von der Unterstützung des Auto-Hosts ab. Titelinformationen, Vor/Zurück und Benachrichtigungen nutzen die gemeinsame Mediensitzung.

**Videos und reine TV-Sender werden in Android Auto nicht angeboten.** Eine eigene Videooberfläche für die Fahrt gibt es nicht. Siehe [Android-Auto-Integration](ANDROID_AUTO_AUDIO.md).

---

## 6. Wiedergabe-Einstellungen

### 6.1 Standard-Player

| Einstellung | Optionen / Werte | Standard | Sichtbar wenn / Beschreibung |
| --- | --- | --- | --- |
| Bei Zurück im Hintergrund weiterspielen | An / Aus | Aus | An: Zurück verlässt das Vollbild und die Wiedergabe läuft weiter (Media3, MPV und VLC, auch SmartTube, Monogram und Live-TV; am Handy läuft Audio weiter). Aus: Zurück beendet das Video, auch Livestreams. Offene Player-Menüs schließen zuerst. |
| Standard-Player | Media3 · VLC · MPV | Media3 | Standard-Player für Videoquellen einschließlich Plex, Jellyfin, Emby, SmartTube und Monogram. „Automatisch“ startet mit Media3. Gespeicherte Titel- und Auflösungsvorgaben haben Vorrang, wo die Quelle sie unterstützt. TVHeadend kann die globale Einstellung überschreiben. |
| Gespeicherte Wiedergabeeinstellungen | Übersicht | — | Zeigt gespeicherte Audio-/Video-Presets je Titel und je Breite. |
| Live-TV · Audio und Video nach Breite | Editor | — | Nur-Live-Presets je Quellbreite. |
| Automatische Displayumschaltung | Aus · Immer · Bei Start und Ende · Bei Start | Bei Start und Ende | Sichtbar, wenn das Display mehr als einen Modus meldet. Zwischen zwei Titeln (nächste Folge, Autoplay, Playlist, Senderwechsel) geht das Display nicht zurück in den Menü-Modus: Ein gleicher Modus bleibt, ebenso einer, der den nächsten Titel schon ruckelfrei zeigt (gleiche Auflösung, 1× oder erlaubtes 2× seiner Bildrate, z. B. 25 fps auf 50 Hz); sonst wird direkt umgeschaltet. |
| Displaywechsel anzeigen | An / Aus | Aus | Kurze Meldung bei Wechsel von Auflösung oder Bildrate. |
| Doppelte Bildraten erlauben (24→48, 30→60, 50→100, 60→120 Hz) | An / Aus | An | Nimmt 2×, wenn das Display den Modus anbietet, auch 100 und 120 Hz. 25 fps bleibt bei 50 Hz, wenn 50 und 100 Hz beide vorhanden sind. |
| Doppelte Bildrate bevorzugen (30→60 Hz auch bei nativem 30-Hz-Modus) | An / Aus | An | Flüssigere Menüs während der Wiedergabe; aus nimmt zuerst die native Rate. 100/120 Hz brauchen weiter „100/120 Hz erlauben“. |
| 3:2-Pulldown erlauben (24→60 Hz) | An / Aus | An | |
| Bildschirmmodus | Auto · Videoauflösung + Hz · Auto · volle Displayauflösung + Hz · Systemvorgabe · feste Modi | Systemvorgabe | Ein Auto-Modus schaltet die Umschaltung (Start und Ende) ein, wenn sie aus war. |
| Erlaubte Bildschirmmodi | Modusliste | Alle unterstützten Modi | Begrenzt die automatische Umschaltung. |

### 6.2 Untertitel

Gilt für alle Player.

| Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- |
| Untertitelmodus | Untertitel aus · Nur erzwungene · Vollständige Untertitel | Untertitel aus | |
| Untertitelsprache | Automatisch, de, en, fr, es, it, pt, nl, pl, tr, ru, … | Automatisch | Automatisch folgt der bevorzugten Audiosprache bzw. der App-Sprache. |
| Ersatzsprache | Keine – Untertitel aus, oder eine Sprache | Keine | |
| Vollständige Untertitel bei fremdsprachigem Audio | An / Aus | Aus | Volle Untertitel, wenn der Ton nicht deine bevorzugte Sprache ist. |
| Erzwungene Untertitel in App-Sprache | An / Aus | Aus | Forced-Untertitel in der App-Sprache, auch bei Modus Aus. |

Je Wiedergabe im Player: Untertitelspur und **Untertitel-Verzögerung** (Schritte ±100 / ±500 ms, je Titel gemerkt).

**Untertitel online (OpenSubtitles.com):** Mit eigenem API-Schlüssel (Einstellungen › Wiedergabe › Untertitel, optional mit Konto für mehr Downloads) bietet das Untertitel-Panel bei Filmen und Folgen in Direktwiedergabe **Untertitel online suchen**. Gesucht wird nach IMDb-ID, Titel/Staffel/Folge und bei Dateien zusätzlich per Datei-Hash (exakte Treffer zuerst), in den eigenen Untertitelsprachen oder allen. Der gewählte Untertitel wird geladen und sofort ausgewählt.

**Untertitel neben der Videodatei** (Dateien/NAS und DLNA): `.srt`, `.ass`, `.ssa` und `.vtt` mit gleichem Namensanfang wie das Video werden als Untertitelspuren angeboten – im selben Ordner, in einem Ordner `Subs`/`Subtitles` oder in `Subs/<Videoname>/`. Sprache, „forced“ und „SDH“ werden aus dem Namen gelesen (z. B. `Film.de.forced.srt`, `Film.German.srt`, `Film.pt-BR.vtt`). DLNA-Server liefern Untertitel über Untertitel-Ressourcen oder `sec:CaptionInfoEx`.

**Aussehen** (Einstellungen › Wiedergabe › Untertitel › Aussehen): Größe, Farbe, Rand (Kontur, Schatten, keiner), Hintergrund, Fett und Position, mit Vorschau. Gilt für Text-Untertitel (SRT, WebVTT, Textspuren) in jedem Player. ASS/SSA-Untertitel behalten immer ihre eigenen Schriften, Farben und Positionen.

**Automatisch synchronisieren** (Untertitel-Panel): Eine geladene Untertitel-Datei, z. B. von OpenSubtitles, wird an einen Text-Untertitel des Servers für denselben Titel angelegt. Die Zeitachsen werden abgeglichen (Versatz bis ±90 s und Bildraten 23,976/24/25), die Datei mit den gefundenen Zeiten neu geschrieben und neu geladen – damit auch in Media3. Ohne eindeutigen Treffer bleibt alles, wie es war.

### 6.3 Intros, Abspann und nächste Folge

| Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- |
| Serien-Intros überspringen | Aus · Schaltfläche anzeigen · Automatisch | Schaltfläche anzeigen | Nutzt die Intro-Markierung des Servers. |
| Abspann überspringen | Aus · Schaltfläche anzeigen · Automatisch | Schaltfläche anzeigen | Nutzt die Abspann-Markierung des Servers. |
| „Als Nächstes“ anzeigen | An / Aus | An | Folgen und Sammlungstitel von Plex, Jellyfin und Emby. |
| Anzeigen vor dem Ende | 10, 20, 30, 60 s | 30 s | Sichtbar bei „Als Nächstes“ an. |
| Minimalistischer NextUp-Dialog | An / Aus | Aus | Eine kompakte Karte mit dem nächsten Titel, Countdown und Abspielen/Schließen statt der Vorschau mit Bild. Autoplay und „Noch dabei?“ wirken wie bisher; die Karte wartet, solange Bedienleiste, ein Panel oder das Spulen genutzt werden. |
| Serienfolgen automatisch abspielen | An / Aus | Aus | |
| Sammlungen automatisch fortsetzen | An / Aus | Aus | Nächster Film in der Reihenfolge der Sammlung. |
| „Noch dabei?“ fragen nach | Aus, 2, 3, 5 Wechsel | 3 | Sichtbar, wenn ein Autoplay an ist. |
| Bestätigungsfrist | 10, 30, 60, 120 s oder unbegrenzt | 60 s | Nur bei aktiver „Noch dabei?“-Abfrage. |

**Getrennte NextUp-Einstellungen:** Die Tabelle betrifft Plex, Jellyfin und Emby gemeinsam. SmartTube und Monogram haben jeweils in ihren Systemeinstellungen eine eigene NextUp-Gruppe mit Ein/Aus, Overlay, minimalem Dialog, Vorlaufzeit, Autoplay, „Noch dabei?“ und Bestätigungsfrist. SmartTube fragt standardmäßig nicht nach; Monogram standardmäßig nach drei Wechseln. Bestehende gemeinsame Werte werden beim App-Update einmalig übernommen und danach unabhängig gespeichert. Backups und TV-Sync transportieren die neuen Gruppen separat.

Im „Als Nächstes“-Dialog steht der Schalter für automatische Wiedergabe unten links neben Schließen. Jetzt abspielen / Weiterschauen bleibt rechts und erhält den Startfokus. Lange Beschriftungen und die optionale Aktion Abspann überspringen werden bei Bedarf in eine weitere Zeile umgebrochen; im Header stehen nur Titel und Countdown/Status. **Schließen** blendet den Dialog nur aus: Ist die automatische Wiedergabe an (auch erst im Dialog eingeschaltet), startet das nächste Element am Ende trotzdem; um das zu verhindern, die automatische Wiedergabe ausschalten. Hat der Dialog beim Start eines sehr kurzen Videos keinen Fokus, holt ihn die erste Richtungs- oder OK-Taste in den Dialog.

### 6.4 Spulen & Fortsetzen

| Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- |
| Beste Version fürs Display | An / Aus | An | Wählt die Version, deren Auflösung zum TV passt. |
| Hoch/Runter-Sprung | 15, 30, 60, 90, 120 s | 60 s | Sprungtasten und Hoch/Runter während der Wiedergabe. |
| Nach Pause zurückspringen | Aus · 3 · 5 · 10 · 15 · 30 s | Aus | Wiederholt beim Aufheben einer Benutzerpause die letzten Sekunden. |
| Mindestdauer der Pause | Immer · 5 · 10 · 30 s · 1 Minute | 10 s | Sichtbar, wenn der Rücksprung nach Pause aktiviert ist. Kürzere Pausen setzen an derselben Position fort. |
| Beim Fortsetzen zurückspringen | Aus · 5 · 10 · 15 · 30 · 60 s | Aus | Startet ein begonnenes Video vor dem gespeicherten Spielstand, frühestens am Anfang. |
| Als gesehen markieren ab | 70 · 75 · 80 · 85 · 90 · 95 · 100 % | 90 % | Ein Video gilt als gesehen, sobald die Wiedergabe diesen Punkt erreicht (an Plex, Jellyfin, Emby und DLNA sowie an den Android-TV-Launcher gemeldet). |
| Resume am Ende verwerfen | Aus · 2 · 5 · 8 · 10 · 15 · 20 % | 8 % | Im letzten Prozentanteil eines Videos wird kein Fortsetzungspunkt gespeichert. Beide Vorgaben folgen Kodi: Dazwischen (90–92 %) ist ein Titel gesehen, lässt sich aber noch fortsetzen. SmartTube behält die eigenen YouTube-Regeln. |
| Anzeigedauer der Player-Steuerung | 3, 5, 8, 15 s | 5 s | Wie lange das OSD ohne Tastendruck sichtbar bleibt (alle Player, auch nach einem Senderwechsel). |
| Netzwerk-Puffer | Klein · Mittel · Groß | Mittel | Vorausladen für Media3 (15–30 s / Standard / 60 s–3 min), MPV (32 MiB·10 s / 64 MiB·20 s / 160 MiB·60 s, 96 MiB auf Geräten mit wenig RAM; nur außerhalb des Heimnetzes) und VLC (0,8 / 1,2 / 3 s). Live-Timeshift behält eigene Werte; SmartTube hat eine eigene Puffergröße. Gilt ab der nächsten Wiedergabe. |

**Links/Rechts** im Player: Ein kurzer Druck springt 5 Sekunden; gehalten läuft die Vorschau umso schneller, je länger die Taste gedrückt bleibt, und gespult wird einmal beim Loslassen (alle Player, auch SmartTube und Aufnahmen). Hoch/Runter behalten Kapitel und festen Sprung.

**Spulen & Fortsetzen** ist unter *Einstellungen → Wiedergabe* und bei spulbaren Videos im Playback-Settings-Panel erreichbar. Die Werte gelten global für alle Renderer. Im Panel nennt die Beschreibung die Sprungweite und nur aktive, verfügbare Rücksprünge; nach Pause und gespeicherter Spielstand lassen sich unabhängig einstellen. Ein gespeicherter Punkt bei 24:30 mit 10 Sekunden Rücksprung startet bei 24:20. „Von vorne“ und ausdrücklich gewählte Kapitel oder Zeitmarken behalten ihr Startziel.

Der Rücksprung nach Pause gilt einmal beim bewussten Weiterlaufen. Wer während einer Pause spult, setzt an der selbst gewählten Position fort. OSD öffnen, Mini-Player/Vollbild wechseln, Reconnect, Rendererwechsel, Puffern und technische Pausen lösen keinen zusätzlichen Rücksprung aus. Musik bleibt ausgenommen. Bei Live-TV ist nur der Rücksprung nach Pause verfügbar, sobald Timeshift tatsächlich spulbar ist; er bleibt innerhalb des vorhandenen Puffers. Aufnahmen können zusätzlich den gespeicherten Spielstand mit Rücksprung fortsetzen.

Live-TV: Nach jedem Senderwechsel erscheint das OSD mit dem neuen Sender; solange es nur deshalb offen ist, schalten Hoch/Runter weiter. Aus Live-TV oder dem Programmführer gestartet, bleibt Sender weiter/zurück in der dort gefilterten und sortierten Liste.

### 6.5 Bildprofile

Bildfilter (Skalierung, Schärfe, Entrauschen, HDR, Farbe) stellst du während der Wiedergabe im Player-Panel ein ([§7](#7-player-panel-während-der-wiedergabe)). Diese Seite enthält die Vorgaben für die Renderer-Ausgabe.

| Einstellung | Optionen / Werte | Standard | Engines | Sichtbar wenn / Beschreibung |
| --- | --- | --- | --- | --- |
| Profil für Player | Media3 · VLC · MPV | Aktueller Standard-Player (Media3 bei Automatisch) | — | Welche Engine-Vorgaben bearbeitet werden. Ändert nicht den Standard-Player. |
| Bewegungsglättung (SVP) verfügbar | An / Aus | Aus | MPV, VLC | Aus blendet SVP im Player aus. SVP braucht zusätzlich Wiedergabeleistung „Maximale Leistung“. |
| MPV-Videoausgabe | Automatisch · Android Surface (direkt) · OpenGL (Bildfilter) · Vulkan | Android Surface (direkt) | MPV | Direkt ohne Filter; OpenGL und Vulkan erlauben Bildbearbeitung. Vulkan nur nach bestandener Geräteprüfung. |
| MPV-Videodecoder | Automatisch (Hardware) · MediaCodec (Hardware) · Vulkan Video (Hardware) · CPU (Software) | Automatisch (Hardware) | MPV | Vulkan Video braucht Ausgabe Automatisch oder Vulkan und Geräteunterstützung. |
| VLC-Videoausgabe | Automatisch · Android-Ausgabe (Surface / OpenGL ES) · Vulkan | Automatisch | VLC | Vulkan braucht Vulkan 1.1+, Timeline-Semaphoren und Android-Ausgabeunterstützung. |
| Vulkan-Prüfung · ausgewählter Player | Status + „Gerät und Module erneut prüfen“ | — | MPV, VLC | GPU, Module, Ausgabe, Decodier-Profile, letzter Versuch in dieser Sitzung. |

Media3 nutzt den normalen Android-Weg und hat keine Vulkan-Ausgabe.

### 6.6 Audioprofile

Audio-Einstellungen werden je Ausgabeprofil gespeichert: **TV**, **HDMI / AVR** und **Kopfhörer**. „Automatisch (aktuelle Ausgabe)“ wählt das Profil nach dem aktiven Ausgang. Die Werte gelten ab der nächsten Wiedergabe; das Player-Panel bearbeitet dasselbe Profil.

| Einstellung | Optionen / Werte | Standard | Engines | Sichtbar wenn / Beschreibung |
| --- | --- | --- | --- | --- |
| Passthrough für Bibliothek & Live-Wiedergabe | An / Aus | Aus | Alle | Gibt Dolby und DTS direkt an TV oder Verstärker, wenn das Gerät es kann. Das ist die „Quellvorgabe“ für die Audio-Ausgabe. |
| Profil für Player | Media3 · VLC · MPV | Aktueller Standard-Player | — | Zeigt nur Optionen, die die Engine kann. |
| Audio-Profil | Automatisch (aktuelle Ausgabe) · TV · HDMI / AVR · Kopfhörer | Automatisch | Alle | |
| Audio-Ausgabe | Quellvorgabe · Automatisch · PCM · Passthrough bevorzugen | Quellvorgabe | Alle | Automatisch nutzt Passthrough nur ohne aktiven PCM-Effekt. Vom Ausgang nicht bestätigte Formate bleiben auf dem Gerät (DTS-Kern, lokales AC3 oder PCM). |
| Bitstream-Format → Passthrough erlauben | AC3, E-AC3, DTS, DTS-HD, TrueHD: je an/aus | Alle an | M3, MPV | Sichtbar, wenn Passthrough möglich ist und der Ausgang ein Format bestätigt. DTS-HD an schaltet auch DTS an. VLC schaltet Passthrough für alle Formate gemeinsam. |
| Audio-Umwandlung | Lokal auf diesem Gerät · Durch den Medienserver | Lokal | Alle | Wo nicht unterstützter Ton umgewandelt wird. Quellen ohne Transcoder wandeln immer lokal. |
| Audio-Fallback | Automatisch · Nur PCM · Aus | Automatisch | Alle | Automatisch wandelt in AC3 (bis 5.1, ohne Atmos). Nur PCM vermeidet AC3; bei Server-Umwandlung wird dann AAC angefordert. |
| Audioverzögerung | −2000 … +2000 ms; Auf 0 ms setzen | 0 ms | Alle | Positiv: Ton später. |
| Kanal-Ausgabe | Automatisch · Stereo · Mono · Links auf beiden Lautsprechern · Rechts auf beiden Lautsprechern · 5.1 · 7.1 | Automatisch | M3, MPV | Bei VLC ausgeblendet. |
| Synthetischer Upmix | An / Aus | Aus | M3, MPV | Stereo zu künstlichem 5.1. Sichtbar, wenn der Ausgang ≥ 6 PCM-Kanäle meldet. |
| Downmix-Lautstärke halten | An / Aus | Aus | M3, MPV | |
| Nachtmodus | An / Aus | Aus | Alle | VLC braucht Android DynamicsProcessing, sonst ausgeblendet. |
| Dialogverstärkung | 0–6 | 0 | Alle | Hebt den Sprachbereich an. |
| Lautstärke angleichen | An / Aus | Aus | M3, MPV | Über VLC nicht verfügbar. |
| ReplayGain | Aus · Titel · Album | Aus | MPV | Braucht ReplayGain-Metadaten. |
| Equalizer · Klangvorlage anwenden | Neutral · Sprache · TV · Kopfhörer | Neutral | Alle | Vorlage setzt Vorverstärkung und 10 Bänder. |
| Vorverstärkung | −12 … 0 dB | 0 dB | Alle | Sichtbar bei eingeschaltetem EQ. |
| Frequenzband / Anhebung / Absenkung | 60 Hz … 16 kHz (10 Bänder), −12 … +12 dB | 0 dB | Alle | Sichtbar bei eingeschaltetem EQ. |
| Bevorzugte Spurart | Automatisch · Hauptton ohne Kommentar · Originalton · Kommentar · Audiodeskription | Automatisch | Alle | Ab dem nächsten Streamstart; manuelle Wahl bleibt. |
| Bevorzugte Kanalzahl | Automatisch · Stereo · Surround | Automatisch | Alle | |
| Dieses Audio-Profil zurücksetzen | Aktion | — | Alle | |
| Bevorzugte Audiosprache | Automatisch + Sprachen | Automatisch | Alle | |

Klang- und EQ-Effekte sind reines PCM. Sie bleiben gespeichert, sind bei Passthrough und DTS-Kern ausgesetzt und bei PCM und lokalem AC3 aktiv.

**Ausweichkette:** Startet ein Ausgang nicht, schaltet der Player selbst zurück, jede Stufe nach höchstens etwa 5 s: Passthrough → AC-3-Umwandlung (Ausgänge, die nur Stereo-PCM annehmen, bei eingeschalteter AC-3-Umwandlung) oder PCM (mehrkanalig, wo der Ausgang es annimmt) → Stereo-PCM → Ausweichweg der Quelle (Plex/Jellyfin/Emby: Tonumwandlung am Server oder ein anderer Player wie Media3; YouTube: Media3; Live-TV: dessen Wiederherstellung). Ein Bitstream, der an einem Ausgang gescheitert ist, wird für diesen Ausgang 14 Tage lang gemerkt, auch über Neustarts, sodass der nächste Titel direkt auf dem funktionierenden Weg startet; ein Soundbar oder Receiver, der andere Formate meldet, zählt als neuer Ausgang. Ein kurzer Hinweis nennt jede Ausweichstufe.

**Nachtmodus nach Uhrzeit** (Einstellungen › Audio): In einem Zeitfenster (auch über Mitternacht, Standard 22:00–07:00) schaltet jeder Player den Nachtmodus ein und hebt die Dialoganhebung auf mindestens die gewählte Stufe. Das Profil selbst bleibt unverändert. Im Player ausgeschaltet bleibt er bis zum Ende des Fensters aus. Wechselt live während der Wiedergabe und ist Teil von Backups und Companion-Abgleich.

### 6.7 Audio-Visualisierung

| Einstellung | Optionen / Werte | Standard | Sichtbar wenn / Beschreibung |
| --- | --- | --- | --- |
| Audio-Visualisierung | MilkDrop / projectM · Spektrum · Aus | MilkDrop / projectM | Für Radio, Musik und andere reine Audio-Wiedergabe. Bleibt an, solange der Ton nicht als Bitstream läuft. |
| Preset-Wechsel | 15, 30, 60, 120, 300 s | 60 s | projectM. |
| Übergang | 0, 1, 2, 5 s | 2 s | projectM. |
| Detailstufe | Sparsam · Ausgewogen · Hoch | Ausgewogen | projectM. |
| Render-Auflösung | Auto, 720p, 1080p, 1440p, 2160p | Auto (1080p) | projectM. 4K nur auf 4K-Displays; Sparsam begrenzt auf 720p. |
| 4K-HDR erlauben (experimentell) | An / Aus | Aus | projectM mit HDR-Unterstützung; HDR-Oberfläche Automatisch und Auflösung über 1080p. |
| Presets | Alle Presets · Nur Favoriten | Alle Presets | projectM. |

### 6.8 Fotos

| Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- |
| Diashow-Intervall | Sekunden (3–60) | 6 s | |
| Übergang | Überblenden · Schieben · Keiner | Überblenden | |
| Ken-Burns-Effekt | An / Aus | Aus | Langsames Schwenken und Zoomen. |
| Zufällige Reihenfolge | An / Aus | Aus | |
| Unterordner einbeziehen | An / Aus | Aus | Diashow und Blättern mit Unteralben. |
| Foto-Infos anzeigen | An / Aus | Aus | Datum, Kamera und Belichtung. |
| Sortierung | Neueste zuerst · Älteste zuerst · Name | Neueste zuerst | |

### 6.9 Live-TV: Timeshift, Direktaufnahme und Erinnerungen

Im Playback-Einstellungs-Panel steht **Live-TV** direkt unter **Untertitel**. Dort sind Videotext, HbbTV, Timeshift und Aufnahme zusammengefasst; die angebotenen Funktionen richten sich nach Sender, Quelle und Berechtigungen. Zurück führt zum Einstellungs-Panel und fokussiert wieder Live-TV. Videotext-Untertitel bleiben in der gemeinsamen Untertitelauswahl.

**Timeshift** ist standardmäßig ausgeschaltet. Der Schalter steht in den TVHeadend-/IPTV-Einstellungen, unter Wiedergabe und im Player unter **Live-TV** zur Verfügung; Änderungen gelten sofort. Bei eingeschaltetem Timeshift steht dort auch die Puffergröße. Eine Größenänderung startet den lokalen Puffer neu. Beim Senderwechsel und während der Aufnahmewiedergabe sind Änderungen gesperrt. Die Puffergröße lässt sich auf 512 MB, 1 GB, 2 GB oder 4 GB setzen. Die Anfangsgröße wird aus dem freien Gerätespeicher gewählt; vorhandene Einstellungen bleiben erhalten.

**Videotext** dekodiert die App selbst, er funktioniert also gleich mit Media3, MPV und VLC. Im Einstellungs-Panel des Live-Players öffnet *Live-TV → Videotext* die Seiten. Videotext-Untertitel stehen unter *Untertitel* in derselben Auswahl wie die normalen Untertitelspuren: *Videotext · Automatisch* wählt möglichst eine Tafel in deiner Untertitelsprache, daneben stehen verfügbare Tafeln wie 150 oder 777 mit Sprache und gegebenenfalls Hörgeschädigten-Kennung. Die Wahl bleibt gespeichert und wird in der Zusammenfassung des Einstellungs-Panels angezeigt. Eine Videotextwahl schaltet normale Untertitel aus, eine normale Spur schaltet Videotext-Untertitel aus; *Aus* beendet beide. Solange die Untertitelauswahl offen ist, sucht die App auch nach weiteren Untertitelseiten. Optionale OSD-Buttons (ab Werk aus): *Videotext* und *Videotext-Untertitel* (an/aus).

Die Videotext-Bedienleiste nutzt dieselben neutralen Buttons, Icons und Fokusrahmen wie der Player. Verfügbare Seitenverweise tragen kleine rote, grüne, gelbe oder blaue Markierungen. Die Seitennavigation bietet vorherige/nächste Seite und ein anklickbares Feld **Seite 100**: Es öffnet eine Zifferntastatur, mit der auch eine Fernbedienung ohne Zahlentasten jede Seite von 100 bis 899 wählen kann. Unterseiten-Steuerung erscheint nur bei mehreren Unterseiten. Eigene Werkzeuge bieten **Startseite 100**, die Liste empfangener Seiten, **Transparent: An/Aus** und **Schließen**. Auf schmalen Bildschirmen brechen die Gruppen um; die Seite nutzt den verbleibenden Platz.

In der Bedienleiste bewegen die Pfeiltasten den Fokus. Im Lesebereich wechseln ▲/▼ die Seite; OK führt zurück zu den Bedienelementen. Ziffern-, Farb-, Kanal- und Seitentasten bleiben direkt nutzbar. Seitenwechsel und Transparenz-Umschalten lassen den Fokus am verwendeten Control; nach dem Schließen von Zifferntastatur oder Seitenliste kehrt er zum auslösenden Button zurück.

Mit Timeshift liest die App den Stream mit, den der Player bekommt (kein zusätzlicher Netzverkehr, Untertitel folgen auch einem pausierten Bild); sonst öffnet sie nur, solange Videotext oder seine Untertitel an sind, eine eigene Verbindung zum Sender (TVHeadend nutzt denselben Tuner). Braucht einen MPEG-TS-Stream (TVHeadend-Profil „pass“, IPTV-TS). Jeder Sender wird beim Start kurz geprüft: Videotext-Einträge und -Buttons erscheinen nur, wenn der Stream Videotext mitbringt. IPTV ohne Timeshift wird nicht geprüft (Anbieter erlauben oft nur eine Verbindung). Untertitel ohne Timeshift können um den Puffer des Players (etwa 1–3 s) zu früh erscheinen.

**Rote Taste (HbbTV, experimentell):** Kündigt der Sender eine HbbTV-Anwendung an, zeigt das Untermenü *Live-TV* den Eintrag *Rote Taste (HbbTV)*; auch die rote Taste der Fernbedienung öffnet sie. Der zusätzliche OSD-Button lässt sich einschalten und ist ab Werk aus. Die Erkennung ist unabhängig von Videotext und liest die vollständigen Programm- und Anwendungstabellen (PMT/AIT), auch wenn diese über mehrere MPEG-TS-Pakete verteilt sind. Ohne erkannte Anwendung erscheinen der Eintrag und der Button nicht. Die TEXT-Taste öffnet den Videotext.

Die HbbTV-Anwendung öffnet sich im Vollbild über dem Live-Bild, mit HbbTV-Browserkennung, Farb-, Medien- und Zurück-Tasten und den grundlegenden OIPF-Objekten; spielt die Anwendung ein eigenes Video ab (oder stoppt das Sendebild), pausiert das Live-Programm und läuft weiter, wenn die Anwendung zurückkehrt oder geschlossen wird; zeigt die Anwendung das Live-Bild in einem kleinen Fenster ihrer Menüs, wird es dorthin verkleinert (alle Player). Senderdaten fehlen, daher läuft nicht jedes Angebot genau wie am Fernseher. Beim ersten Mal erklärt ein Hinweis, dass HbbTV-Inhalte und Nutzungsmessung vom Sender aus dem Internet kommen.

**HbbTV bedienen:** Zurück kurz drücken führt innerhalb des Senderangebots zurück; etwa 0,7 Sekunden halten öffnet die Bedienleiste. Der sichtbare Bedienungs-Button öffnet auf Touchgeräten dieselbe Leiste. Sie bietet **Zurück im Angebot**, **Startseite**, **Neu laden**, **Zum Angebot** und **HbbTV schließen** sowie die von der aktuellen Anwendung angeforderten Farbtasten. Die Farbtasten haben neutrale Flächen mit kleinen Farbmarkierungen. Pfeiltasten und OK bedienen das Senderangebot, solange es den Fokus hat; bei geöffneter Leiste bedienen sie deren Buttons. Zurück aus der Leiste führt wieder zum Angebot. Zweimaliges kurzes Zurück navigiert zweimal innerhalb des Angebots.

Während des Ladens erscheint eine Statusanzeige. Bei einem Fehler stehen **Erneut versuchen** und **HbbTV schließen** bereit. Die Seitenaufbereitung verwendet eine beim Erstellen der WebView gespeicherte Browserkennung; dadurch kann sie HbbTV-Dokumente im Hintergrund in HTML umwandeln und die Kompatibilitätsfunktionen vor den Senderskripten einfügen. Ein Senderwechsel schließt das bisherige Angebot; ein Renderer- oder Timeshift-URL-Wechsel desselben Senders tut das nicht. Verspätete Rückmeldungen alter Seiten können keine neue Sitzung steuern.

Bei aktiviertem Timeshift puffert die App den laufenden Sender lokal. Pause, Zurückspulen, Vorspulen und **Zurück zu Live** funktionieren mit Media3, VLC und MPV; auch die Rücklauf-/Vorlauftasten der Fernbedienung nutzen die eingestellte Sprungweite. Der Player zeigt den Abstand zu Live und die Wiedergabezeit im Verhältnis zur aktuellen Sendung. Zurückspulen ist nur innerhalb des bereits gepufferten Zeitraums möglich.

Das gilt für TVHeadend und IPTV mit fortlaufenden MPEG-TS-Streams; HLS (`.m3u8`) läuft ohne Timeshift. Der Puffer hält 512 MB Speicher frei und wird beim Beenden gelöscht. TVHeadends HTSP-Timeshift wird nicht verwendet.

**Direktaufnahme:** **Direktaufnahme aktivieren** schaltet die Aufnahmeaktionen im Player frei und ist standardmäßig aus. Im Untermenü **Live-TV** startet **Aktuelle Sendung aufnehmen** die Aufnahme; bei einer vorhandenen Aufnahme heißt die Aktion **Aufnahme stoppen**. Der Freischalter ist bei entsprechenden Serverrechten auch ohne aktuelle EPG-Informationen erreichbar. Die Aufnahmeaktion benötigt eine laufende Sendung mit Ereignis-ID. Geplante Aufnahmen und vom Server bestätigte laufende Aufnahmen werden getrennt angezeigt; **Wird aufgenommen** erscheint nur bei bestätigtem Aufnahmestatus. IPTV bietet keine Aufnahmen/Timer; der lokale Timeshift-Puffer ist keine dauerhafte Aufnahme.

**Erinnerungen:** Künftige Sendungen im Programmführer bieten **Erinnern**, auch ohne Aufnahmerechte. Zum Beginn oder 1, 2, 5 bzw. 10 Minuten vorher erscheinen ein Hinweis mit **Umschalten** und eine Systembenachrichtigung. Der Vorlauf gilt sofort; Erinnerungen überstehen App-Neustarts.

---

## 7. Player-Panel (während der Wiedergabe)

Das Panel öffnet über die Einstellungstaste im Player. Änderungen werden für das aktuelle Video automatisch gemerkt; „Konfiguration speichern / laden“ speichert sie für alle Videos oder alle Videos derselben Breite. Zeilen, die die laufende Engine nicht anwenden kann, sind ausgeblendet.

**Kompaktes OSD auf dem Fernseher:** Beim Wiedergabestart und beim ersten OK erscheint die gemeinsame Anzeige mit Titel/Cover, Zeiten und Seekbar, zunächst ohne Buttonleiste. Spulen nutzt dieselbe Anzeige mit der kurzen Positionsvorschau. Die Uhr und technischen Informationen folgen ihren vorhandenen Einstellungen.

| Eingabe | Verhalten |
| --- | --- |
| OK bei ausgeblendetem OSD | Kompakte Anzeige öffnen, ohne gleichzeitig zu pausieren. |
| OK auf der Seekbar | Play/Pause; eine aktive Spulvorschau zuerst bestätigen und fortsetzen. |
| Links/Rechts auf der Seekbar | Spulen mit Vorschau und Beschleunigung beim Gedrückthalten. |
| Runter von der Seekbar oder Senderinfo | Buttonleiste ausfahren; zum zuletzt benutzten Button, anfangs Play/Pause. |
| Hoch aus der Buttonleiste | Zur kompakten Anzeige zurück. Hoch auf der Seekbar lässt den Fokus dort. |
| Zurück | OSD schließen; ein weiterer Druck während der Animation beendet nur das Ausblenden. Bei ganz ausgeblendetem OSD entscheidet *Bei Zurück im Hintergrund weiterspielen*. |

Beim Schließen der ausgefahrenen Leiste gleitet sie rund 250 ms nach unten. Der Infoblock bleibt an der kompakten Position kurz stehen und blendet danach aus; eine bereits kompakte Anzeige wird direkt ausgeblendet. Neue Eingaben können das Schließen unterbrechen. Die eingestellte OSD-Anzeigedauer gilt gemeinsam für die Anzeige und Spulrückmeldungen; bei Pause bleibt das OSD stehen. Einstellungs-Panels kehren zur ausgefahrenen Leiste und ihrem ursprünglichen Button zurück.

Live-TV ohne spulbare Timeline nutzt die Senderinfo als Fokusziel. Automatische Senderinfos lassen Hoch/Runter weiter zappen, bis OK die OSD-Bedienung übernimmt. Die Touch-Bedienung behält direkt erreichbare Buttons; ein Tippen auf die Zeitleiste springt weiterhin zur gewählten Position.

### 7.1 Menü Wiedergabeeinstellungen

| Eintrag | Optionen / Werte | Sichtbar wenn |
| --- | --- | --- |
| Video | Öffnet [7.2](#72-video) | Video läuft. |
| Player | Automatisch · Media3 · VLC · MPV | Reine Audio-Titel (bei Video unter „Video“). MPV nur, wenn verfügbar. |
| Qualität | Qualitäten des Servers/Streams | Mehr als eine Qualität. |
| Audio | Audiospur + [7.6](#76-audio) | |
| Untertitel | Spur, Untertitel-Verzögerung | |
| Spulen & Fortsetzen | Sprungweite · Rücksprung nach Pause · Rücksprung beim Fortsetzen | Spulbare Videos; Live-TV bietet nur Pause mit nutzbarem Timeshift. |
| Konfiguration speichern / laden | Für alle Videos / diese Breite speichern, laden, zurücksetzen | Video läuft. |
| Serien-Intros überspringen · Abspann überspringen | Aus · Schaltfläche anzeigen · Automatisch | Folgen mit Markierungen. |
| Visualisierung | MilkDrop-Presets | Reine Audio-Wiedergabe. |
| Sleep-Timer | Aus · 15–90 Min. · Am Ende des aktuellen Titels · nach 5–120 Min. Pause · nach 30–120 Min. ohne Eingabe | Beendet die Wiedergabe; schaltet den TV nicht aus. |
| Werkzeuge | A-B-Wiederholung · Einzelbild zurück/vor · Lesezeichen · Bildschirmfoto · Songtexte · lückenlos | Video: A-B, Einzelbild, Lesezeichen, Bildschirmfoto. Musik: A-B, Lesezeichen, Songtexte, lückenlos. |
| OSD & Infos | Bedienleiste · Informationen | Die Beschreibung nennt nur die aktuell angebotenen Einträge. |

**OSD & Infos:** Das gemeinsame Untermenü steht direkt unter *Werkzeuge*. **Bedienleiste** öffnet die Liste der *OSD-Buttons* und bietet die Anzeigedauer der Steuerung mit 3, 5, 8 oder 15 Sekunden (Standard 5). Die Dauer gilt sofort und wird global für alle Player gespeichert. **Informationen** enthält den Schalter *Renderer- und Codec-Leiste* (Standard an). *FPS / Bildwiederholrate / Auflösung* und *Stats für Nerds* erscheinen, wenn der aktuelle Player Diagnosedaten bereitstellt; beide Anzeigen gelten für die laufende Sitzung. Den Wiedergabe-Renderer wählst du unter *Video*. **Titel & Bild** (auch unter Einstellungen › Wiedergabe) blendet die Kopfzeile über der Zeitleiste in jedem Player aus; die Zeitleiste behält ihre Position. Am TV hat **Bedienleiste** außerdem **Navigationssymbol** (Standard an): Ein rundes Symbol vor Position und Dauer zeigt, was die Tasten der Fernbedienung gerade tun (Pause, Kapitel, Schaltflächen oder Spulen); aus lässt nur das Pausensymbol.

**Werkzeuge:** Die Beschreibung im Einstellungs-Panel nennt nur die aktuell angebotenen Funktionen und folgt derselben Verfügbarkeitsprüfung wie das Untermenü. Bei Live-TV mit Bild steht dort beispielsweise nur *Bildschirmfoto*; Lesezeichen erscheinen nur bei einem passenden Titel. Wenn keine Werkzeuge angeboten werden, entfällt der Eintrag. Eine aktive A-B-Wiederholung wird innerhalb der Liste gekennzeichnet. *A-B-Wiederholung* spielt in jedem Player zwischen zwei Punkten in Schleife. *Einzelbild* pausiert und zeigt das vorige/nächste Bild. *Lesezeichen* werden je Titel gemerkt (bis zu 30); anspringen, einzeln oder alle löschen. *Bildschirmfoto* speichert das Bild als PNG unter Bilder/Ambient TV (nicht bei geschützten Inhalten). *Songtexte* erscheinen über dem Visualizer: synchronisierte folgen dem Lied mit hervorgehobener Zeile, andere laufen mit. Sie kommen aus Plex-Lyric-Streams oder Jellyfin; *Online suchen (LRCLIB)* ist standardmäßig aus und schickt dann Interpret, Titel, Album und Länge an lrclib.net. *Lückenlose Wiedergabe* (Standard an) reiht in Media3 den nächsten Titel ein, wenn beide direkt abgespielt werden; sonst wechseln Titel wie bisher. Lesezeichen erscheinen als helle Striche in der Seekbar, neben den Kapitelmarken.

**Werkzeug-Buttons:** In den Player-Einstellungen (Zahnrad) › OSD & Infos › OSD-Buttons kann jeder Player die Werkzeuge direkt in der Aktionsleiste zeigen (ab Werk aus, wie Stats für Nerds und FPS): *Bildschirmfoto*, *Lesezeichen* (setzt eins an der aktuellen Stelle), *A-B* (erster Druck A, zweiter B, dritter aus), *Einzelbild* (zurück/vor), *Songtexte* (Musik) und *Werkzeuge* (öffnet das Panel). Ein Button erscheint nur, wo sein Werkzeug passt. Die Liste gruppiert die für den aktuellen Player angebotenen Buttons unter *Wiedergabe*, *Bild & Ton*, *Live-TV*, *YouTube*, *Werkzeuge* und *Informationen*; leere Bereiche entfallen. Jede Zeile behält links das Icon des Buttons, zeigt rechts ein Auge oder durchgestrichenes Auge und nennt den Status *Sichtbar* oder *Ausgeblendet*. Die ganze Zeile dient zum Umschalten.

**Bildaussetzer-Wächter:** Solange Bildbearbeitung läuft (Shader, Filter, SVP, Media3-Effekte, CPU-Deinterlacing), misst jeder Player nach kurzer Anlaufzeit die verworfenen Frames. Über 10 % im Messfenster pausiert die Wiedergabe und fragt: *Einstellungen*, *Reduzieren und weiter* (eine leichtere Stufe, gemerkt wie eine eigene Bildänderung für den Titel: SVP, dann Schärfen, Entrauschen, Deblocking, Filmkorn, Debanding, schwerer Upscaler; VLC schaltet zuletzt die Softwarebearbeitung oder einen CPU-Deinterlacer ab) oder *Trotzdem weiterschauen* (für diesen Titel und diese Filter gemerkt).

**Frame-Drop-Overlay:** Im Videopanel bleibt der schmale, weich animierte Balken erhalten. Daneben steht die Abweichung zur Ziel-Bildrate, etwa **Δ −2,2 FPS · Ziel 50**: Es werden 2,2 Bilder pro Sekunde weniger als erwartet ausgegeben. **Δ 0,0 FPS** bedeutet, dass die Zielrate erreicht wird; ein Plus kennzeichnet eine Ausgabe oberhalb des Ziels im Messfenster. Der Balken ist bei erreichter Zielrate voll und grün, bei 10 % darunter halbvoll und rot. Media3 und VLC messen die Renderer-Ausgabe über die tatsächlich verstrichene Zeit; MPV schätzt die Abweichung anhand verworfener Ausgabe-Frames und kennzeichnet sie mit **≈**. Das Ziel folgt der Videoausgabe einschließlich aktiver Zwischenbildberechnung, bekannter Deinterlacing-Kadenz und Wiedergabegeschwindigkeit. Ein 24-FPS-Video hat deshalb auf einem 60-Hz-Display weiterhin 24 FPS als Ziel. Bei fehlenden Daten, Pause, Pufferung oder einem erkannten Seek zeigt die Anzeige **—** mit neutralem Balken und beginnt anschließend neu zu messen. Unbekannte Filter-Zielraten bleiben ebenfalls **—**.

### 7.2 Video

| Gruppe | Einstellung | Optionen / Werte | Engines | Sichtbar wenn / Beschreibung |
| --- | --- | --- | --- | --- |
| Player | Player wählen | Automatisch · Media3 · VLC · MPV | — | Zeigt, warum die Engine gewählt wurde (globale Vorgabe, Sender, Preset, Ersatz nach Fehler, Dolby-Vision-Schutz). |
| Skalierung | Bildanpassung | Einpassen · Ausfüllen · Strecken | Alle | |
| Skalierung | Seitenverhältnis | Auto · 16:9 · 4:3 · 21:9 | Alle | |
| Skalierung | Zoom-Stufe | 100 %, 110 %, 125 %, 150 % sowie aktueller Pinch-Wert | Alle | Der tatsächliche Zoomwert ist ausgewählt; 100 % setzt ihn zurück. |
| Bewegung | Wiedergabegeschwindigkeit | 0,5×, 0,75×, 1×, 1,25×, 1,5×, 2× | Alle | Nicht bei Live-TV. |
| Bewegung | Bewegungsglättung | Aus · Automatisch · Überlastschutz · Ausgewogen · Hohe Qualität | MPV, VLC | SVP verfügbar an, Wiedergabeleistung Maximal, progressives SDR, nicht MPV-Direktausgabe. |
| Bewegung | Rechenauflösung | Automatisch · Voll · Halb (schneller, weicher) | MPV, VLC | Automatisch rechnet auf schwachen GPUs (ARM Mali) mit halber Auflösung: etwa viermal schneller, weichere Bewegung. |
| Ausgabe | Bildschirmmodus | Auto · Videoauflösung + Hz · Auto · volle Displayauflösung + Hz · Systemvorgabe · feste Modi | Alle | Mehr als ein Bildschirmmodus. |
| Ausgabe | MPV-Videoausgabe / MPV-Videodecoder · VLC-Videoausgabe | Wie in [6.5](#65-bildprofile) | MPV, VLC | Gilt für diese Wiedergabe (Live: diesen Sender); Neustart behält die Position. Natives HDR erzwingt die direkte Fläche. |
| Filter / Skalierung / Bildkorrektur / Ausgabe | Engine-Optionen | Siehe 7.3 und 7.4 | je Engine | |

### 7.3 Bildoptionen MPV

Brauchen eine GPU-Ausgabe (OpenGL oder Vulkan). Mit „Android Surface (direkt)“ sind die Filterzeilen ausgeblendet. Shader, CPU-Filter und Bildkorrekturen warten auf bestätigtes SDR.

| Einstellung | Optionen / Werte | Standard | Sichtbar wenn |
| --- | --- | --- | --- |
| Hochskalierung | Integriert: Bilinear, Bicubic, Catmull-Rom, Mitchell, Hermite, Robidoux, RobidouxSharp, Spline16/36/64, Lanczos, Sinc, Ginseng, Gaussian, EWA Lanczos/LanczosSharp/Lanczos4Sharpest/LanczosSoft/Robidoux/RobidouxSharp, Nearest, Oversample. GPU-Shader: NNEDI3-Stufen, RAVU Lite r2/r3/r4, RAVU Zoom r3, FSRCNNX 8/16, ArtCNN C4F16/C4F32 (+DS/DN), Anime4K S/M (+Denoise), CuNNy Fast DS, NVIDIA NIS, FSR (EASU + RCAS) | Lanczos | Video wird hochskaliert (oder Größe unbekannt). Shader nur bei SDR. |
| Chroma-Skalierung | Integrierte außer Oversample, KrigBilateral | Lanczos | Hochskalierung. |
| Verkleinerung | Integrierte außer Oversample / EWA Lanczos4Sharpest, SSimDownscaler | Mitchell | Video wird verkleinert. |
| Anti-Ringing | 0–100 | 0 | Hoch- oder Herunterskalierung. |
| Sigmoid-Skalierung | An / Aus | An | Hoch- oder Herunterskalierung. |
| Farbbänder glätten | Aus · Leicht · Mittel · Stark | Mittel | GPU-Ausgabe. |
| Schärfung | Aus · Standardschärfung: Leicht, Mittel · Shader-Schärfung: AMD CAS, Adaptive Sharpen | Aus | SDR; bei NIS/FSR ersetzt ein Hinweis auf deren integrierte Schärfung die Zeile. |
| Entrauschen · HQDN3D | Aus · Leicht · Mittel | Aus | SDR. |
| Entblocken (GPU / CPU-Fallback) | Aus · Leicht · Mittel · Stark | Aus | SDR; MPV verwendet bei GPU-Ausgabe einen RGB-Shader vor dem Skalieren (Zero-Copy bleibt nach Möglichkeit erhalten), bei Ladefehlern FFmpeg per CPU. Media3 nutzt seinen bestehenden OpenGL-ES-Effekt. VLC bietet keinen separat einstellbaren GPU-Deblocking-Hook. |
| SSimSuperRes | An / Aus | Aus | SDR; nicht mit NIS/FSR. |
| Helligkeit · Kontrast · Sättigung · Gamma | −20 … +20 | 0 | SDR. |
| HDR-Tonemapping | Auto · BT.2390 · Reinhard · Hable · Möbius · Clip | Auto | HDR-Quelle auf SDR-Ausgabe. |
| Dithering-Bittiefe | Automatisch · Aus · 8-bit · 10-bit | Automatisch | GPU-Ausgabe. |
| Farbmatrix-Korrektur | Aus · BT.601 → BT.709 · BT.709 → BT.601 | Aus | MPV-GPU-Ausgabe, nur SDR. Korrigiert ein Bild, das Decoder oder Treiber mit der falschen Matrix umgerechnet haben (z. B. rotstichiges 4K-VP9/AV1 von YouTube); jederzeit während der Wiedergabe umschaltbar. |
| Bewegungsglättung (SVP) | Aus · Automatisch · Ausgewogen · Hohe Qualität | Aus | Siehe 7.2. |

### 7.4 Bildoptionen VLC und Media3

| Engine | Einstellung | Optionen / Werte | Standard | Sichtbar wenn |
| --- | --- | --- | --- | --- |
| VLC | Hochskalierung | Fast bilinear, Bilinear, Bicubic, Nearest, Area, Bicublin, Gaussian, Sinc, Lanczos, Spline | Bilinear | SDR, Hochskalierung. Gilt bei FFmpeg-Skalierung; die Android-Surface kann ihn umgehen. |
| VLC | Bildverarbeitung | Hardware · Standard · Software-Filter · SDR | Hardware | SDR. Software startet die Wiedergabe neu. |
| VLC | Farbbänder glätten · Entrauschen · HQDN3D | Aus · Leicht · Mittel | Aus | Software-Filter. |
| VLC | Helligkeit · Kontrast · Sättigung · Gamma | −20 … +20 | 0 | Software-Filter. |
| VLC | Bewegungsglättung (SVP) | Aus · Automatisch · Ausgewogen · Hohe Qualität | Aus | Siehe 7.2. |
| Media3 | Bildverarbeitung | An / Aus | Aus | Bestätigtes SDR (auch H.264 und 8-Bit-HEVC/VP9/AV1 ohne Farbangaben); nicht bei HDR, Dolby Vision oder DRM. Einschalten startet den Decoder an der Position neu. |
| Media3 | Hochskalierung | Bilinear · Bicubic · Catmull-Rom · Lanczos 3 · FSR (EASU + RCAS) · MPV-Kernel (Mitchell, Hermite, Robidoux, RobidouxSharp, Spline16/36/64, Sinc, Ginseng, Gaussian, EWA Lanczos/Sharp/4Sharpest/Soft, EWA Robidoux/Sharp, Nearest, Oversample) · RAVU Lite r2/r3/r4 · RAVU Zoom r3 · NVIDIA NIS | Bilinear | Bildverarbeitung an, Hochskalierung. Bei Renderauflösung Panel/Auto rendert die Kette in der physischen HDMI-Auflösung, 1080p auf einem 4K-Panel wird also mit dem gewählten Scaler hochskaliert. MPV-Kernel folgen MPVs Definitionen (Blur, Fenster, Sigmoid-Upscaling); RAVU und NIS sind MPVs Shader, für Media3 übersetzt. Schwere Scaler fallen über 4K30-Ausgabe auf Catmull-Rom zurück. |
| Media3 | Schärfen | Aus · Leicht · Mittel · Stark · CAS · Adaptiv | Aus | Unscharf-Maske, AMD CAS oder Adaptive Sharpen. NIS schärft selbst. |
| Media3 | Debanding · Entrauschen · Filmkorn | Aus · Leicht · Mittel · Stark | Aus | Entrauschen läuft auf den Quellpixeln vor dem Debanding; Korn kommt nach dem Schärfen. |
| Media3 | Helligkeit · Kontrast · Sättigung · Gamma | −20 … +20 | 0 | Bildverarbeitung an. |

**Media3-Filter öffnen:** Im Videopanel bleibt **Filter** auch bei ausgeschalteter Bildverarbeitung erreichbar. **Bildverarbeitung → An** lässt sich dort direkt wählen; danach erscheinen Schärfen, Entrauschen, Debanding und Filmkorn. Ausschalten lässt den Bereich offen. Bei einer Gerätebeschränkung, Sparsam oder einer ungeeigneten Videospur zeigt der Bereich stattdessen den Grund an. Dazu gehören weiterhin der Schutz vor GPU-Problemen auf NVIDIA-Geräten mit Android 11 oder älter sowie HDR-, Dolby-Vision- und DRM-Spuren.

**Media3-Filterleistung:** Schärfen und Filmkorn werden gegen die Auflösung geprüft, die ihre Shader tatsächlich verarbeiten. Bei Bilinear skaliert erst der Displaypfad: 1080p auf einem 4K-Display belastet diese Filter deshalb wie 1080p. Bei einem aktiven GPU-Upscaler zählt die Ausgabeauflösung. Der bestehende Grenzwert entspricht Full HD bei 60 FPS; bei überschrittenem Budget zeigt der Filterbereich einen Hinweis. Gleiche Video- und Displayauflösung blendet nur den Upscaler aus, nicht die Schärfe- und Filterregler.

Kann die GPU die gewählten Media3-Effekte nicht ausführen (z. B. ohne highp-Präzision), startet die Wiedergabe einmal ohne sie neu, statt abzubrechen.

### 7.5 Deinterlacing

| Einstellung | Optionen / Werte | Standard | Engines | Beschreibung |
| --- | --- | --- | --- | --- |
| Deinterlacing | Aus · Automatisch · An | Aus | VLC, MPV (GPU-Ausgabe) | Bei Media3 und bei HDR unter VLC ausgeblendet. |
| Verfahren (MPV) | Auto · BWDIF · YADIF · W3FDIF · BWDIF 2× · YADIF 2× · W3FDIF 2× · ESTDIF (2×) · NNEDI (2×) · KernelDeint · MCDeint 2× TFF/BFF · IVTC 3:2 | Auto | MPV | CPU-Filter brauchen Copy-back, auch mit Vulkan. |
| Verfahren (VLC) | Auto · Discard · Mean · Blend · X · YADIF · Bob 2× · Linear 2× · YADIF 2× · Phosphor 2× · IVTC 3:2 | Auto | VLC | |

Die Verfahren sind nach Aufwand gruppiert: automatisch, gering, ausgewogen, doppelte Bildrate, Spezialverfahren, Film. Im Modus Sparsam ersetzt die App ein leichteres Verfahren, ohne das gespeicherte zu ändern.

Auf der NVIDIA SHIELD öffnet MPV Interlaced-Sender (1080i H.264, 576i MPEG-2) bei OpenGL- und Vulkan-Ausgabe einmal mit Software-Dekodierung neu: Der MediaCodec-Kopierpfad des Herstellers zeigt solche Streams schwarz oder mit nicht verwobenen Halbbildern und liefert dem automatischen Deinterlacing kein Interlace-Kennzeichen. Renderer und Filter bleiben.

### 7.6 Audio

| Einstellung | Optionen / Werte | Engines | Sichtbar wenn |
| --- | --- | --- | --- |
| Audiospur | Spuren des Titels | Alle | |
| Nachtmodus | An / Aus | Alle | DSP aktiv (nicht bei Passthrough oder DTS-Kern); VLC nur mit DynamicsProcessing. |
| Passthrough bevorzugen | An / Aus | M3, MPV | Nur, wenn der aktuelle Ausgang ein kodiertes Format bestätigt. Ausgeblendet bei Ausgängen ohne Bestätigung, z. B. Handy-Lautsprecher. |
| Komplettes Profil | Alle Zeilen aus [6.6](#66-audioprofile) (Audio-Ausgabe, Klang, Equalizer, Spurvorlieben) | je Engine | Gleiche Sichtbarkeitsregeln wie in den Einstellungen. Live-TV zeigt eine flache Liste. |
| Geplante Ausgabe | Passthrough · DTS-Kern · lokales AC3 · PCM | Alle | Infozeile. |

### 7.7 Konfiguration speichern / laden

| Aktion | Geltungsbereich |
| --- | --- |
| Änderungen werden für dieses Video automatisch gespeichert | Aktueller Titel |
| Für alle Videos mit dieser Breite speichern | Quellbreite, jede Höhe; auch Live-TV, sofern es kein eigenes Preset hat |
| Live-TV-Audio/Video für Breite speichern | Nur Live-Sender; Vorrang vor dem Breiten-Preset |
| Für alle Videos speichern | Globale Vorgaben |
| Konfiguration laden / Dieses Breiten-Preset zurücksetzen / Änderungen für dieses Video zurücksetzen / Vorgaben für alle Videos zurücksetzen | Gewählter Bereich |

Live-TV, Trailer und geteilte Links: Änderungen gelten nur für diese Wiedergabe, außer sie werden ausdrücklich gespeichert.

---

## 8. Leistungsmodi

Oberfläche und Wiedergabe haben getrennte Modi (*Aussehen*). Solange eine Seite nicht eigens gespeichert ist, liest sie die gemeinsame Einstellung, und die ist **Auto**.

| Modus | Oberfläche (reduzierte Effekte?) | Wiedergabe (reduzierte Wiedergabe?) |
| --- | --- | --- |
| Auto | Nur auf schwachen Geräten reduziert (Low-RAM-Kennung, App-Heap ≤ 192 MB oder < 2 GiB RAM). | Nur auf schwachen Geräten reduziert. |
| Ausgewogen | Voll. | Voll. Keine Bewegungsglättung (SVP). |
| Maximale Leistung | Voll. | Voll, und Bewegungsglättung (SVP) ist erlaubt. |
| Sparsam | Immer reduziert. | Immer reduziert. |

**Reduzierte Oberfläche:** View-Übergänge deaktiviert (gespeicherte Auswahl bleibt erhalten); kein Blur, keine weichen Schatten und kein Feder-Fokus; ruhiger Startseiten-Hero; kein Home-Hintergrund auf anderen Ansichten; hochauflösende Bilder aus; kleinere Bilddekodierung; Bildschirmschoner auf Sparsam; projectM gedrosselt; Menütöne am TV stumm.

**Reduzierte Wiedergabe:** aufwendige Videopfade nutzen leichtere Ersatzwerte (GPU-Shader, CPU-Entrauschen/-Deblocking-Fallback, VLC-Software-Filter, Media3-Effektkette, 2×-Deinterlacing, Spektrum). Gespeicherte Bildeinstellungen bleiben erhalten und gelten wieder, sobald Sparsam verlassen wird. Audio-DSP bleibt verfügbar.

„Oberfläche prüfen“ und „Wiedergabe prüfen“ messen kurz im Hintergrund und speichern das Ergebnis für die jeweilige Seite.

---

## 9. App & Daten

| Seite | Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- | --- |
| Benachrichtigungen | Anzeigedauer | Aus · Kurz · Normal · Lang | Normal | Der Verlauf zeigt die letzten 20 Ergebnisse dieser Sitzung. |
| Accounts und Einstellungen übertragen | Geräte synchronisieren | Accounts / Accounts mit Einstellungen / Menütöne | — | Sendet an ein gekoppeltes Gerät; das Zielgerät bestätigt. |
| Einstellungen sichern | Ohne Zugangsdaten exportieren · Mit Zugangsdaten exportieren · Importieren | — | — | Export nutzt die gespeicherten Werte. Verschlüsselte Backups fragen nach einer Passphrase. |
| Menüsteuerung | Controller · Fernbedienung · Tastatur: Aktion je Taste, kurz oder gehalten; bei Controllern zusätzlich Controller verwenden · Bestätigen mit · Sticks · Totzone · Wiederholtempo | An/Aus · Untere/Rechte Taste · Klein/Mittel/Groß · Langsam/Normal/Schnell | Nichts belegt · An · Untere Taste · Mittel · Normal | Siehe unten. |
| Wiedergabesteuerung | Controller · Fernbedienung · Tastatur: Aktion je Taste im Player, kurz oder gehalten | — | Nichts belegt | Siehe unten. |
| Spielsteuerung | Spieler · Belegung je Gerät · Belegung für | Standard (alle Systeme) · System · Emulator · Spiel | Spieler automatisch | Siehe *Steuerung in Spielen* unten. |
| Diagnose | Fehlerprotokoll schreiben | An / Aus | Aus | Bis etwa 3 MB. Der lokale Log-Viewer bietet Suche, Schweregrad- und Quellenfilter, Details und Kopieren; ZIP-Export und Löschen bleiben erhalten. Geheimnisse werden entfernt. |
| Über die App | Player, Mediendienste, Lizenzen | — | — | App beenden (TV). |

**Menüsteuerung und Wiedergabesteuerung:** Jede Seite zeigt das Gerät als Bild (Controller nur, solange einer verbunden ist, Fernbedienung, Tastatur): Taste wählen, **Kurz drücken** oder **Gedrückt halten**, dann die Aktion. **Weitere Aktionen** behält die Zeilen zum Anlernen für Tasten, die das Bild nicht zeigt. Controller von Xbox, PlayStation und Nintendo werden am Modell erkannt; das Bild lässt sich je Gerät ändern.

**Mauszeiger:** Unter **Einstellungen → App → Menüsteuerung → Mauszeiger ausblenden nach** stehen Aus, 1, 2, 3 oder 5 Sekunden zur Auswahl (Standard: 2 Sekunden). Das gilt für den Systemzeiger von Maus/Touchpad und den Zeiger der Handy-Fernbedienung in Menüs, Playern, Spielen und Panels. Bewegen, Klicken oder Scrollen zeigt ihn sofort; beim Halten einer Maustaste bleibt er bis zum Loslassen sichtbar. Bei aktiver Automatik blendet die Navigation mit Tastatur, Fernbedienung oder Controller den ruhenden Zeiger sofort aus und behält den aktuellen Fokus. Ein Panelwechsel oder ein unverändert stehender Zeiger startet die Wartezeit nicht neu. Die Einstellung wird gesichert und mit den Einstellungen übertragen. Im Spielbild gezeichnete Cursor steuert weiterhin das Spiel beziehungsweise der Core.

**Tasten & Fernbedienung:** Eigene Aktionen lassen sich auf Tasten von Fernbedienung oder Tastatur legen, etwa Farbtasten, Kanal +/−, Info, Guide, Menü, Ziffern, Media- oder Funktionstasten. Aktion wählen, dann die Taste kurz drücken oder gedrückt halten (ab 0,6 s gilt sie als „gehalten“). OK entfernt die Belegung, Zurück bricht ab. Steuerkreuz, OK, Zurück, Home, Lautstärke und Power bleiben unverändert. **Überall** (Menüsteuerung): Aktualisieren, Ansicht, Suchen (die Aktionen des Seitenkopfs, auf jeder Seite gleich; ohne seitenbezogene Suche die globale Suche), Startseite, Seitenleiste öffnen, Laufende Wiedergabe öffnen, Live-TV, Wetter, Einstellungen, Bildschirmschoner starten. **Im Player** (Wiedergabesteuerung; vor den allgemeinen Tasten): Wiedergabe/Pause, Bedienleiste einblenden, Zurück-/Vorspringen (Sprungweite aus Spulen & Fortsetzen), Vorheriges/Nächstes, Kapitel, Untertitel, Tonspur, Wiedergabeeinstellungen, Details. Die Player-Tasten wirken unabhängig davon, welche Buttons in der Bedienleiste eingeblendet sind. Eine bereits belegte Taste wird im selben Bereich ersetzt; der Hinweis nennt die vorige Aktion. Ist eine Aktion auf der aktuellen Seite nicht möglich, erscheint ein kurzer Hinweis. Ist nur das Halten belegt, wirkt ein kurzer Druck wie bisher. Texteingaben behalten ihre Tasten. Die Belegung ist Teil von Sicherungen und Einstellungsübertragungen.

**Controller:** Spielecontroller (Xbox, PlayStation, Nintendo-Stil und andere) bedienen die ganze App. Steuerkreuz und linker Stick bewegen die Auswahl wie die Pfeiltasten; gehalten läuft die Auswahl weiter und wird schneller. Der rechte Stick blättert seitenweise, im Player spult er links/rechts. Standardbelegung in Menüs: A Bestätigen, B Zurück, X Kontextmenü, Y Suchen, LB/RB Seite hoch/runter, Start Seitenleiste (gehalten: Einstellungen), Select Ansicht, Home Startseite. Im Player: X Wiedergabe/Pause, Y Untertitel (gehalten: Tonspur), LB/RB Zurück/Weiter, LT/RT Zurück-/Vorspulen, Start Bedienleiste, Select Wiedergabeeinstellungen, L3 Details, R3 Kapitel; A und B wie in Menüs. Jede Taste lässt sich für Menüs und Player getrennt belegen, kurz und gehalten; „Wie in Menüs“ übernimmt im Player die Menü-Funktion. Zur Wahl stehen Bestätigen, Zurück, Kontextmenü, Seite hoch/runter, Kanal +/−, Media-Tasten, Lautstärke und alle Aktionen von Tasten & Fernbedienung. „Bestätigen mit: Rechte Taste“ tauscht A und B (Nintendo-Stil). Die Beschriftung folgt dem verbundenen Controller (✕ ○ □ △ bei PlayStation). Controller-Tasten, die früher unter Tasten & Fernbedienung belegt waren, werden übernommen. Die Belegung ist Teil von Sicherungen und Einstellungsübertragungen.

**Steuerung in Spielen:** Controller, Tastaturen und Fernbedienungen spielen gleichermaßen als Spiele-Pad (A rechts, B unten, X oben, Y links). Controller bekommen automatisch Spieler 1–4 in der Reihenfolge ihrer ersten Eingabe, Tastatur und Fernbedienung spielen als Spieler 1 mit; jedes Gerät lässt sich fest einem Spieler zuordnen oder ausschließen. Jede Geräteart hat eine eigene Belegung: Controller nach Tastenposition (auch PlayStation, Xbox und Switch Pro), Tastatur wie in RetroArch (Pfeile, X/Z/S/A, Q/W, Enter, rechte Umschalttaste), Fernbedienung mit Pfeilen, OK = A, Zurück = B, Farbtasten, Kanal ± als L/R. Spielmenü: Home-Taste bzw. Start + Select am Controller, Esc/F1 an der Tastatur, Menü oder Zurück halten an der Fernbedienung. Optional bewegt das Steuerkreuz auch den linken Analogstick. Kurzbefehle: Zurückspulen (halten; Rücklauf-Taste der Fernbedienung, Rücktaste der Tastatur) und Vorspulen an/aus (Vorlauf-Taste, Leertaste); am Controller frei belegbar. Belegungen werden durch Drücken der Taste aufgenommen. **Einstellungen → Spielsteuerung** zeigt den Controller der Konsole (jedes der 31 Systeme hat sein Bild; Varianten wie Mega Drive mit 3 oder 6 Tasten ändern nur das Bild) neben dem Gerät, die aktuelle Belegung steht als Liste unter jedem Bild. **Belegung für** legt fest, ob eine Änderung für alle Systeme, das System, den Emulator (Core) oder das aktuelle Spiel gilt; gespeichert werden nur geänderte Tasten, jede Ebene übernimmt die darüber (**Vom übergeordneten Profil übernehmen**, **Dieses Profil zurücksetzen**). **Alle nacheinander zuweisen** geht die Tasten der Konsole durch: für jede hervorgehobene Taste eine Taste drücken; Warten überspringt eine, zweimal Warten hintereinander beendet. Controller-Einstellungen erscheinen nur, solange ein Controller verbunden ist; gekoppelte Handys erscheinen als **Handy-Controller**.

**Spiele-Menü und Bibliothek:** Unter **Einstellungen → Spiele → Spieleordner und Quellen verwalten** einen lokalen/USB-Ordner oder einen Ordner einer vorhandenen Dateiquelle (SMB, NFS, WebDAV, SFTP; Wecken, WireGuard und Anmeldung teilt er mit ihr) hinzufügen, eine Konsole zuweisen oder erkennen lassen und wählen, ob der Ordner auch unter Dateien sichtbar bleibt (**Dateien + Spiele**) oder nur bei Spielen (**Nur Spiele**). Der Menüpunkt **Spiele** erscheint, sobald ein Ordner zugewiesen ist: Alle Spiele, Favoriten, Zuletzt gespielt und ein Eintrag je Konsole, jeweils mit eigenem Konsolensymbol. Raster, Liste oder Reihen je Konsole, A–Z-Leiste, Sortierung nach Spieletitel, Retro-System oder Zuletzt gespielt, angezeigte Titel (Automatisch, Interner ROM-Titel oder Dateiname), Umbenennen und genaue Namen über die Prüfsumme: **Spielenamen von Libretro laden** holt die Namensdatenbanken, die auch RetroArch nutzt (libretro-database), für alle Konsolen der Bibliothek oder für einzelne (jede Zeile zeigt, wie viele Namen ihr Katalog enthält), und liest die betroffenen Ordner neu ein; alternativ lässt sich eine No-Intro/Redump-DAT-Datei (XML oder RetroArchs clrmamepro-Format) selbst importieren. So benannte Spiele bekommen ihr Libretro-Cover automatisch. Disc-Spiele behalten ihren Dateinamen, da Disc-Images nie gehasht werden. Spiele mit mehreren Discs (M3U/CUE/GDI) erscheinen einmal. Die Karten sehen aus wie die SmartTube-Karten; ein Spiel ohne Cover zeigt seinen Titel mit dem Konsolen-Emblem. Die Startseite bietet **Zuletzt gespielte Spiele**, **Lieblingsspiele** und **Alle Spiele** als Reihen aus dem Katalog auf dem Gerät, ohne Netzwerkzugriff.

**Touch-Steuerung am Handy:** Spiele zeigen Bedienelemente auf dem Bildschirm: Steuerkreuz, linker Stick, Steuerkreuz plus Analog oder zwei Sticks, die Aktionstasten, Start/Select und die Schultertasten, als Anordnung der Konsole oder als volles RetroPad. Größe, Deckkraft, Position (hoch und quer), Totzone der Sticks und Diagonalen des Steuerkreuzes sind einstellbar; sie verschwinden, solange ein Controller genutzt wird (die Gamepad-Schaltfläche zeigt sie wieder), und lassen sich je System im Panel Spieler ausschalten. DS/3DS und zeigerbasierte Systeme unterstützen Touch- bzw. Zeigereingaben; die verfügbare konsolenspezifische Steuerung hängt vom Core und Layout ab. Touch und Controller funktionieren gleichzeitig.

**Spielebibliothek, Metadaten und Cover:** Die Auswahl eines Spiels auf der Startseite oder in der Bibliothek öffnet seine Detailseite mit Cover/Hintergrund, Beschreibung und bekannten Spieldaten. Unter Bearbeiten lassen sich das Spiel zuordnen, alternative oder lokale Bilder wählen und einzelne Felder gegen automatische Änderungen sperren. Spiele-Metadatenanbieter bietet Libretro ohne Schlüssel, optional ScreenScraper und TheGamesDB sowie Aus. Anwendungsschlüssel können zur Laufzeit eingegeben oder über den vorhandenen `PRIVATE_KEYS`-Buildweg eingebaut werden. Jeder zugeordnete ROM-Ordner lässt sich einzeln einlesen, mit Metadaten ergänzen, abbrechen und entfernen. Das Entfernen löscht nicht mehr verwendete Bibliotheks-/Metadateneinträge und verwaltete Bildkopien; ROMs und Originalbilder bleiben erhalten, überlappende Zuordnungen behalten gemeinsam verwendete Spiele. Das Blättern liest SQLite, ohne die ROM-Quelle aufzulisten oder aufzuwecken; die reine Metadatenaktualisierung verwendet bereits erfasste Spiele. Siehe [Anbieter, lokale Begleitdateien und Speicherverhalten](game-metadata.md).

**Spiele (libretro):** Spieldateien erscheinen im Dateibrowser (Gerätespeicher, USB, NAS) mit Controller-Symbol: NES, SNES, Game Boy/Color/Advance, Mega Drive/Master System/Game Gear, Sega 32X, PC Engine, Neo Geo Pocket, WonderSwan, Lynx, Atari 2600/5200/7800, Virtual Boy, Nintendo 64, DS/DSi, 3DS, GameCube, Wii, Wii U (experimentell), PlayStation (CUE/CHD/PBP/M3U), PlayStation 2 (experimentell), PSP, Dreamcast, Saturn sowie Commodore 64/128, VIC-20, Plus/4, PET und CBM-II, auch in ZIP-Archiven. Beim ersten Spiel eines Systems bietet die App einen kompatiblen Core aus der eingestellten signierten Ambient-TV- oder originalen Libretro-Quelle an (Lizenz wird angezeigt; Cores mit nur nicht-kommerzieller Lizenz sind gekennzeichnet). Der Core wird geprüft (auch auf 16-KB-Speicherseiten) und schreibgeschützt gespeichert. Ein einzelnes unkomprimiertes Disc-Abbild (ISO, RVZ, WBFS, CHD, CSO und ähnliche oder ein GDI mit seinen Tracks) für einen Core, der die Datei selbst liest (Dolphin, PPSSPP, Cemu, ARMSX2, Flycast), wird ohne Kopie direkt vom Gerät oder NAS gelesen; klappt das nicht, bietet die App eine lokale Kopie an. Andere Spiele werden in den App-Cache kopiert (bis 4 GB, älteste zuerst entfernt). Gespielt wird im Spiele-Player: Das Spielmenü (Home/Start + Select am Controller, Esc an der Tastatur, Menü oder Zurück halten an der Fernbedienung) pausiert das Spiel und zeigt die Bedienleiste der anderen Player: Weiterspielen, Schnell speichern, Schnellspeicherstand laden, Neu starten (fragt nach; der Stand davor bleibt als „Vor Laden/Neustart“ erhalten) sowie die Panels Bild, Core, Spieler und Info. **Bild:** Filter in fünf Gruppen (Skalierung, Röhre, Handheld, Signal, Effekte; die zum System passenden stehen vorn und sind markiert; Handheld-Filter erscheinen nur bei Handhelds) oder installierte Shader-Pakete, Stärke als Regler, ein Zusatzeffekt vor dem Filter (Farbsignal, VHS, Farbe verstärken oder Körnung auf dem Originalbild; nicht mit Shader-Paketen oder HDR-Umwandlung), Bildform (wie vom Spiel, 4:3, 8:7, 1:1, 3:2, 16:10, 16:9), ganzzahlige Skalierung (Aus, Immer oder Automatisch: nur ganzzahlig, wenn der Rand klein bleibt, etwa auf 4K) und bei GPU-Cores die Grafikschnittstelle. Ohne eigene Wahl starten Handhelds mit LCD-Filter und ganzzahliger Skalierung, 3D-Konsolen geglättet und 2D-Konsolen scharf. Oben wählt ein Schalter, ob das Bild für das System oder nur für dieses Spiel gilt; er gilt für Filter, Stärke, Effekt, Bildform und Skalierung gemeinsam. Native HDR-Optionen hängen vom ausgehandelten Transfer des Cores und der unterstützten Ausgabe ab; PQ stellt gegebenenfalls die passende Core-Option ein. **SDR als HDR:** Auf HDR10-Fernsehern gibt „Spiele als HDR10 ausgeben“ alle anderen Spiele als HDR10 aus (10-Bit-Oberfläche mit BT.2020/PQ, letzte Filterstufe in PQ kodiert); SDR-Weiß bekommt die gewählte SDR-Helligkeit wie bei Videos (Auto 203 nits). Das Umschalten startet das Spiel neu; bietet das Gerät keine solche Oberfläche, bleibt das Bild SDR und das Panel sagt es. **Core:** oben die Wahl des Cores für dieses Spiel, darunter die Core-Optionen und unten „Core entfernen“ (fragt nach). **Spieler:** Gerätezuordnung und Gerätetyp je Spieler als Auswahl, dazu die Touch- bzw. Handy-Controller-Einstellungen. **Info:** System, Core, Datei, BIOS und Core-Quelle; HDR- und Vulkan-Details unter „Renderer- und HDR-Details“. **Core-Optionen** zeigen alles, was der jeweilige Core anbietet, mit seinen Kategorien, Beschreibungen und Wertenamen in Gerätesprache (sofern der Core sie übersetzt); Optionen, die der Core gerade ausblendet, fehlen. Oben wird gewählt, ob Änderungen nur für dieses Spiel oder für alle Spiele mit dem Core gelten; Optionen, die die Grafikschnittstelle festlegt, erscheinen nicht; jede Option zeigt, woher ihr Wert stammt (Standard, alle Spiele, nur dieses Spiel). Eigene Werte des Spiels und die Werte für alle Spiele lassen sich getrennt zurücksetzen; Änderungen wirken sofort. Beim Verlassen und beim Wechsel in den Hintergrund werden Spielstand und Speicher automatisch gesichert; der nächste Start macht dort weiter. Laufende Film- oder Musikwiedergabe wird beim Spielstart beendet. Detailseite und Auswahl-Dialog bieten bei bereits gespielten Spielen zusätzlich „Neu starten“: Das Spiel beginnt von vorn, der automatische Stand bleibt als „Vor Laden/Neustart“ erhalten. **Spielstände** erscheinen wie Kapitel als Karten mit Vorschaubild unter der Bedienleiste und öffnen sich mit Nach-unten: „Automatisch“ (beim Verlassen), „Vor Laden/Neustart“ (macht das letzte Laden oder Neustarten rückgängig) und nummerierte eigene Spielstände (bis 50); OK lädt, zweimal Halten (oder Menü/Info) löscht; Stände einer anderen Core-Version sind gekennzeichnet. Dazu Vorspulen (2×) und bei Mehr-Disc-Spielen „Disc wechseln“. **BIOS-Dateien** (z. B. scph5501.bin für PlayStation, lynxboot.img für Lynx, disksys.rom für Famicom Disk System) werden im Dateibrowser mit ihrem üblichen Namen angezeigt; Öffnen übernimmt sie und prüft die MD5-Summe. Fehlt eine erforderliche Datei, nennt der Spielstart sie. **Zurückspulen** hält die letzten 20 Sekunden bereit (abschaltbar). **RetroAchievements:** Mit Konto (Einstellungen → Spiele; gespeichert wird nur das Token) erkennt der Spielstart das Spiel an seiner Datei, meldet freigeschaltete Erfolge (Einblendung über dem Spiel) und zeigt sie im Panel „Erfolge“; Hardcore startet frisch und sperrt Laden, Zurückspulen und Cheats. **Cheats** je Spiel aus der libretro-Cheat-Datenbank (nach Dateiname) oder selbst eingegeben, einzeln schaltbar. **Zu zweit spielen** mit einem zweiten Ambient-TV-Gerät im selben Netzwerk: Gastgeber werden automatisch gefunden (gleiche Spieldatei und Core-Version), der Gast übernimmt den Spielstand des Gastgebers und spielt als Spieler 2 (Tasten und beide Analogsticks; Laden, Vorspulen und Cheats sind dabei aus). Controller vibrieren, wenn das Spiel es verlangt (abschaltbar); im Panel Spieler lässt sich je Spieler der Gerätetyp des Cores wählen (z. B. Analog-Pad). **Archive:** ZIP, 7z, RAR (bis Version 4) und GZ werden vollständig entpackt (auch Discs mit CUE/M3U und Spuren); der Dateibrowser zeigt bei Spielen das System, bei ZIP und 7z nach einem kurzen Blick ins Archiv. **Mehrere Cores je System:** z. B. NES (Nestopia, FCEUmm, Mesen), SNES (Snes9x, Snes9x 2010, bsnes), Game Boy (Gambatte, SameBoy, mGBA), GBA (mGBA, gpSP), Mega Drive (Genesis Plus GX, PicoDrive), N64 (Mupen64Plus-Next, ParaLLEl N64), PlayStation (PCSX ReARMed, SwanStation, Beetle PSX HW), DS (melonDS DS, NooDS), 3DS (Citra 2018, Panda3DS), Saturn (Beetle Saturn, Yaba Sanshiro, Yabause, Ymir), C64 (VICE x64sc, x64, SuperCPU64); bevorzugter Core je System in Einstellungen → Spiele, je Spiel im Panel Core. **Vulkan:** Für GPU-Cores (Mupen64Plus-Next, ParaLLEl N64, Beetle PSX HW) wählt das Bild-Panel OpenGL ES oder Vulkan; mit Vulkan rendern sie über ParaLLEl-RDP bzw. den Vulkan-Renderer. Klappt Vulkan auf dem Gerät nicht, startet das Spiel automatisch mit OpenGL ES. **Core-Quelle:** Der signierte Ambient-TV-Katalog sieht drei öffentliche Profile vor (Default, Optimized, A57 auf ARM64), automatische Auswahl oder die separat gekennzeichnete originale Libretro-Buildbot-Herkunft. Core-Versionen sind in cores/cores.json festgelegt, signierte Manifeste und SHA-256 werden geprüft; die Verfügbarkeit hängt von Core, ABI und qualifizierten Release-Artefakten ab. Der Katalog registriert 60 Cores in 41 Systemen; die verfügbaren Binärdateien hängen vom veröffentlichten Release und der Architektur ab. Unsignierte Buildbot-Downloads erfordern eine ausdrückliche Bestätigung; manuelle Core-Importe werden vom Nutzer angestoßen und sind keine signierten Ambient-TV-Releases. Manche Cores gibt es nur für 64-Bit-Geräte: GameCube, Wii, Wii U und 3DS brauchen arm64 oder x86_64, PlayStation 2 und Panda3DS arm64, Ymir arm64 oder x86_64; auf 32-Bit-TVs (armeabi-v7a) lassen sich diese Systeme nicht spielen, der Spielstart sagt das. Für CBM-II bietet der Buildserver nur einen älteren Build (Februar 2025). **Einstellungen → Spiele** führt alle Cores mit Herkunft und Datum: vom libretro-Buildserver laden oder neu laden, entfernen und ihre Optionen für alle Spiele einstellen (sobald ein Spiel mit dem Core lief; eigene Werte einzelner Spiele bleiben). **Vorherigen Core wiederherstellen** holt die Version vor dem letzten Update zurück; ein neuer Core, der nicht lädt, fällt von selbst darauf zurück. **Shader-Pakete:** optionale, signierte Pakete mit weiteren Bildfiltern, nur auf Wunsch geladen (Signatur und Prüfsummen werden geprüft) und entfernbar; ohne Paket gilt der eingebaute Filter. Dazu der BIOS-Status je System („Firmware hinzufügen“ und fehlende Dateien öffnen den Dateibrowser, Entfernen fragt nach), weitere Systemdateien (entfernbar nach Rückfrage), der Spiele-Cache und der Schalter für Zurückspulen. Im Dateibrowser installiert das Öffnen einer Core-Datei (<core>_libretro_android.so, auch gezippt) den Core; in einem Ordner mit BIOS- oder Core-Dateien kopiert „Spieldaten übernehmen“ den Ordner samt Unterordnern fest in den App-Speicher: Cores werden geprüft und installiert, BIOS-Dateien per MD5 geprüft, weitere Dateien (etwa aus einem RetroArch-Ordner „system“) landen im Systemordner der Cores; Spiele und Medien bleiben, wo sie sind. Alles liegt lokal; ein RomM-Server ist nicht nötig (RomM-Spiele, siehe 4.12, behalten ihre Daten stattdessen auf dem Server). Frontend: LibretroDroid in der Fassung des Argosy-Launchers (GPL-3.0), festgelegt auf einen geprüften Stand und um Core-Optionen v2 ergänzt.

**Verbindungszustand:** VPN, Wecken und Dienststart zeigen keine fokusstehlende Statuskarte mehr. Der Fortschritt erscheint im **Netzwerk-Symbol** und im **Netzwerk-Panel** (siehe 3.9); nur ein gescheiterter Versuch wird eine normale Meldung, und **Erneut versuchen** verbindet nur die betroffenen Dienste neu. Die technischen Details im Panel zeigen Paketanzahl und verbleibende Wartezeit.

---

### 9.1 Speicherort

**Einstellungen › Speicherort** lagert große, wiederherstellbare Daten auf ein externes Laufwerk aus (USB-Stick, USB-Platte, SD-Karte), wenn der interne Speicher knapp wird.

| Einstellung | Optionen / Werte | Standard | Beschreibung |
| --- | --- | --- | --- |
| Laufwerk | Interner Speicher · angeschlossene Laufwerke (mit freiem Platz) | Intern | Ohne Laufwerk sagt die Seite das. |
| Was ausgelagert wird | Caches und Datenbanken (Bilder, Programmführer, Browse-Cache, Audio-Tags, IPTV) · Spiele-Bibliothek und ROM-Cache | — | Die Spiele-Bibliothek enthält die gescrapten Metadaten; liegt sie auf dem Laufwerk, müssen Spiele nach einer Neuinstallation nicht neu eingelesen werden. |
| Daten auf dem Laufwerk | Vorhandene Daten verwenden · Mit den aktuellen Daten überschreiben | — | Erscheint, wenn das Laufwerk schon Ambient-TV-Daten enthält. |
| Übernehmen und neu starten | Aktion | — | Die App startet neu und verschiebt die Daten, bevor etwas sie öffnet. |

Mit der Berechtigung **Zugriff auf alle Dateien** liegen die Daten in einem Ordner `AmbientTV`, der eine Neuinstallation übersteht und an einem anderen Gerät weiterverwendet werden kann; ohne sie im App-Ordner des Laufwerks (wird beim Deinstallieren gelöscht). Cover, Cores, Spielstände, Fortschritt, Einstellungen und Anmeldungen bleiben intern. Fehlt das Laufwerk, startet die App vom internen Speicher und lässt die Daten auf dem Laufwerk unberührt; wird es im Betrieb entfernt, erscheint eine Warnung.

## 10. Einrichtung

| Voraussetzung | Wert |
| --- | --- |
| Android | minSdk 29, targetSdk 37, compileSdk 37.1 |
| Gerät | Android TV / Leanback und/oder Handy/Tablet |
| Netzwerk | LAN zu den Medienservern; Internet für SmartTube, Plex-Link, TMDB |
| Lokaler Netzwerkzugriff | Android fragt ggf. für lokale Server, SMB/NFS, WOL, UPnP-Receiver |
| Kamera | Nur für „QR-Code scannen“ beim Koppeln des Handys |

Beim ersten Start bietet ein Einrichtungsbildschirm Plex, Jellyfin, Emby, TVHeadend, SmartTube (mit oder ohne Anmeldung) und Dateien an. Weitere Systeme fügst du später unter *Medienquellen & Konten* hinzu. Plex, Jellyfin, Emby und TVHeadend erscheinen in Menü, Startseite und Suche erst, wenn der Server Adresse und Anmeldung akzeptiert hat; ein späteres HTTP 401 blendet das System aus, bis eine Anmeldung wieder gelingt.

---

## 11. Navigation und Bedienung

### 11.1 Android TV

- Sidebar mit Systemreihenfolge (einstellbar), Home, Suche, Einstellungen
- Android-TV-Systemsuche und Sprachsuche („Suche nach … in Ambient TV“) finden Filme und Serien aus Plex, Jellyfin und Emby; ein Treffer verbindet (und weckt) zuerst den Server und öffnet den Titel. Als offline bekannte Server werden übersprungen
- Ein offline Server bleibt im Menü und trägt einen roten Punkt am Symbol; Übersicht und Mediatheken behalten gespeicherte Inhalte mit **Erneut versuchen**. Abspielen erfordert eine bestätigte Verbindung zum jeweiligen Dienst.
- D-Pad: Fokusgruppen, Scrollpositionen in Einstellungs-Unterseiten
- Fokus- und Scrollpositionen der Inhaltsübersichten gelten nur für die laufende App-Sitzung. Nach einem Kaltstart beginnt jede Übersicht beim ersten Element der ersten belegten Zeile, einschließlich SmartTube-Abos, Home, Mediatheken, Live-TV, Dateien, DLNA und Fotos. Das gilt auch für eine neu gestartete Oberfläche, wenn ein Hintergrunddienst den Prozess am Leben gehalten hat. Bildschirmdrehung, Rückkehr aus der Wiedergabe und normales Zurückkehren in die noch offene App behalten die Position. Für Detailseiten gelten die unten beschriebenen Einstiegsregeln.
- Senkrechter Umlauf in Panels, Dialogen und langen Listen: Ab unten geht es oben weiter, ab oben unten. Der Umlauf greift nur, wenn in der Richtung sonst nichts erreichbar ist — liegt etwas über der Liste (Kopfzeile, Filterchips), führt Ab-nach-oben wie bisher dorthin
- Einstellungen-Zurück: Unterseite → Übersicht/Suche → Bereich → Hub verlassen
- Miniplayer und Hintergrundwiedergabe bleiben beim Stöbern erhalten (sichtbares Hintergrundvideo optional)
- Zurück führt zur laufenden Wiedergabe zurück: Nach Verlassen des Vollbilds mit Zurück öffnet das nächste Zurück auf der Seite das Menü, und Zurück in diesem Menü (oder Auswahl des Miniplayers) öffnet den Player wieder in der Ansicht, aus der er kam. Navigieren mit dem Steuerkreuz oder eine andere Seite beendet das.
- Verlässt du die App (Home, andere App, TV aus, Bildschirm aus): Ein Video pausiert sofort und wird nach 30 Sekunden beendet, die Position ist gespeichert. Bist du vorher zurück, steht es pausiert da. Live-TV und Timeshift enden sofort. Musik und Hörbücher laufen am Handy weiter, am TV bis zum Standby. Schließen über „Zuletzt verwendet“ beendet alles. Dateiauswahl, Installation und Anmeldung, die die App selbst öffnet, beenden nichts.

### 11.1a Android-TV-Startbildschirm

Angefangene Filme und Folgen aus Plex, Jellyfin und Emby erscheinen in der **Weiterschauen**-Reihe des Launchers (Watch Next) und werden beim Stoppen aktualisiert; fertig geschaute Titel verschwinden wieder. Beim Laden der Startseite gleicht die App die Reihe mit der Weiterschauen-Liste jedes Servers ab, sodass auf einem anderen Gerät beendete oder begonnene Titel folgen (nur bei aktiver Weiterschauen-Reihe und erreichbarem Server; gerade hier gestoppte Titel haben eine Minute Vorrang). Zusätzlich veröffentlicht die App die Kanäle **Weiterschauen**, **Kürzlich hinzugefügt** und **Live-TV** (zuletzt gesehene Sender, dann die Live-Reihe mit laufender Sendung; nur aus aktiven Live-TV-Reihen der Startseite), aktualisiert beim Laden der Startseite. Der erste Kanal mit Inhalt wird automatisch angeboten, weitere fügt man im Launcher über „Kanäle anpassen“ hinzu. Ist ein Server offline, schläft er oder lädt Live-TV noch, bleibt der letzte Stand der Kanäle stehen. Ein Klick prüft zuerst den Zugriff und öffnet dann den Titel (Weiterschauen startet die Wiedergabe) bzw. spielt den Sender ab. Bei fehlender Verbindung bleibt ein Dialog über der aktuellen Ansicht. **Erneut versuchen** prüft den Dienst erneut und weckt nur bei Bedarf; danach wird der angeforderte Start fortgesetzt. Abbrechen verwirft ihn. Die Kanäle übernehmen die Reihen-Einstellungen: nur aktive Reihen, deren eigener Titel (bei genau einer Reihe) und Poster- bzw. Querformat. Poster liefert die App selbst aus, ohne Server-Zugangsdaten an den Launcher zu geben. Abschaltbar unter Einstellungen › Startseite › **Auf dem Startbildschirm zeigen**. Welche Reihen sichtbar sind, entscheidet der Launcher; Google TV zeigt Kanäle fremder Apps nicht mehr an.

### 11.1b Von anderen Apps empfangen (DLNA-Renderer)

Unter Einstellungen › Geräte & Netzwerk › UPnP-Receiver › **Im Netzwerk als Abspielgerät anbieten** (standardmäßig aus) meldet sich die App im Heimnetz als UPnP/DLNA-Abspielgerät („Media Renderer“). Apps wie BubbleUPnP, Web Video Caster, LocalCast oder VLC finden sie dann als Ziel und senden Videos oder Musik; die App spielt sie mit dem eingestellten Player (MPV/VLC/Media3) samt Bild- und Audio-Einstellungen ab. Der Sender steuert Wiedergabe, Pause, Spulen, Stopp und Lautstärke; Position und Status sieht er live. Unterstützt werden direkte HTTP(S)-Medien-URLs (MP4, MKV, WebM, TS, HLS/m3u8, DASH, MP3, FLAC u. a.), auch ohne Dateiendung, wenn der Sender den Typ angibt; DRM-Inhalte und Bilder nicht.

Bei HLS- und DASH-Proxy-URLs ohne passende Dateiendung erhält Media3 das Format aus den Metadaten des Senders. Scheitert Media3 beim Initialisieren einer empfangenen Quelle, wird der teilweise erstellte Player freigegeben. Die gewohnte Fehlerbehandlung bleibt erreichbar: Erneut versuchen/Zurück oder der bestehende Renderer-Fallback bei ausgewähltem Automatikmodus.

Sicherheit: Der Dienst antwortet nur Geräten im selben lokalen Subnetz (nicht über VPN-Tunnel oder Mobilfunk), Ereignisse gehen nur an den anfragenden Sender zurück (höchstens vier Abos pro Gerät), Anfragen sind in Größe und Dauer begrenzt. Pause, Spulen, Stopp und Lautstärke darf nur das Gerät, das die Wiedergabe gestartet hat (oder ein freigegebenes); die Lautstärke nur, während dessen Wiedergabe läuft. Im Hintergrund startet oder wechselt nichts Neues, die laufende Wiedergabe bleibt steuerbar. Vor dem ersten Abspielen fragt der TV nach („Abspielen“, „Immer von diesem Absender“, „Ablehnen“; ohne Antwort nach einer Minute abgelehnt). Eine Freigabe gilt für die sendende App unter ihrer Adresse: Bekommt später ein anderes Gerät dieselbe IP-Adresse, fragt der TV erneut. Freigegebene Geräte lassen sich in den Einstellungen vergessen; beim Ausschalten werden sie gelöscht. Der Renderer ist erreichbar, solange die App geöffnet ist oder etwas Empfangenes abspielt; im Hintergrund meldet er sich ab. Empfangene Inhalte erscheinen nicht im Verlauf und nicht in „Weiterschauen“.

Der Cast-Button von Chrome/Google Cast kann diese App nicht ansprechen (Google Cast ist an zertifizierte Geräte und die Empfänger-App der jeweiligen Webseite gebunden); dafür sind Sender-Apps mit DLNA-Unterstützung der Weg.

### 11.2 Handy

- Untere Navigation: Home, Systeme, Suche, Einstellungen
- Systeme → **Menü verwalten**: gleiche Reihenfolge und Namen wie am TV (im Hochformat einspaltig)
- Einstellungen: Bereichs-Tabs statt linker Spalte
- Video: Querformat Vollbild; Hochformat mit Navigation; optionaler Vollbild-Schalter bei gesperrter Rotation
- Touch-Zeitleiste: Ziehen = Vorschau, Loslassen = Seek
- Video mit zwei Fingern zoomen: Einrasten, sobald die Bildbreite oder Bildhöhe die verfügbare Player-Fläche ausfüllt. Weiteres Spreizen oder Zusammenziehen löst die Rastung. Gilt für Media3, VLC und MPV, einschließlich SmartTube und TVHeadend.

Pinch-Zoom reicht von 50 bis 800 Prozent und erhält das ursprüngliche Seitenverhältnis. Eine erkannte Zoomgeste wechselt deshalb von einem erzwungenen Bildformat auf Auto und von Strecken/Zuschneiden auf Einpassen mit dem passenden Zoomwert. Beim Füllen einer Dimension kann die andere über den Bildschirm hinausragen und wird abgeschnitten. Maßgeblich ist die tatsächliche Player-Fläche, auch im Hochformat oder geteilten Fenster. Bei einer Größenänderung wird ein zuvor eingerasteter bildschirmfüllender Zoom neu berechnet; freier Zoom bleibt erhalten und der Ausschnitt wird begrenzt. Der Zoom folgt dem Mittelpunkt der Finger, ein vergrößertes Bild kann mit einem oder zwei Fingern verschoben werden. Die Zoomanzeige blendet sich automatisch aus. Das Video-Panel zeigt auch frei gewählte Prozentwerte. Musik und offene Einstellungs-Panels reagieren nicht auf Pinch-Zoom; Tippen und Doppeltippen behalten ihre bisherigen Funktionen. Bei nicht verschiebbarem Bild startet Wischen nach links über das Bild das nächste, Wischen nach rechts das vorherige Video, aber nur, wenn es ein solches gibt (nicht bei Live-TV).

### 11.3 Medienauswahl

Beim Auswählen in Plex/Jellyfin/Emby: Detailseite, sofort abspielen oder Auswahlfenster. SmartTube hat eine eigene Einstellung in der Ansichtsanpassung.

**Detailansicht mit dem D-Pad:** Nach unten aus dem Hero führt in die Inhaltszeile. Bei Serien und Staffeln ist das die nächste fortzusetzende beziehungsweise ungesehene Folge; zeigt die Serie mehrere Staffeln, wird die dazugehörige Staffel gewählt. Sammlungen beginnen beim nächsten ungesehenen Film, angefangene Titel haben Vorrang. Weitere Zeilen beginnen beim ersten erreichbaren Element (Item 0). Jede bereits besuchte Zeile merkt ihr eigenes Element: Beim erneuten Betreten hat diese Position Vorrang vor dem vorgeschlagenen Einstieg. Die Positionen bleiben auch nach dem Verlassen und erneuten Öffnen einer Detailseite bis zum App-Neustart erhalten und sind nach Medienquelle und Anmeldung getrennt. Asynchrones Nachladen zieht den Fokus nicht aus einer bereits bedienten Zeile weg. Die zusätzliche Staffelleiste bleibt aus der Episodenzeile nach oben erreichbar.

Rechts vom letzten Element springt der Fokus zum ersten erreichbaren Element derselben Zeile (Item 0). Das gilt für Poster, Episoden, Sammlungen, die Staffelleiste, Darsteller und die Filmzeilen zu einzelnen Schauspielern. Die Darstellerzeile beginnt beim ersten Einstieg ebenfalls bei Actor 0; danach gilt ihre gemerkte Position. Nicht auswählbare Einträge werden übersprungen. Der Sprung bleibt auch bei langen Zeilen innerhalb der Zeile und führt nicht zur oberen Buttonleiste.

Serien mit nur einer Staffel zeigen direkt deren Episoden. Solange noch nicht feststeht, welche Inhaltszeile geladen wird, bleibt der Ladezustand neutral; eine vorläufige Staffelzeile erscheint auch aus dem Cache nicht. Serien, Staffeln und Sammlungen ohne eigene abspielbare Datei zeigen keine irreführende Meldung „Keine Wiedergabequelle gefunden“. Bei einem einzelnen Film oder einer Folge ohne Quelle bleibt die Meldung erhalten.

### 11.3a Bildeinstellungen pro Titel

Bild- und Filtereinstellungen (Upscaler, Schärfe, Deband, Entrauschen, SVP, Deinterlacing, Videoausgabe/Decoder) werden pro Titel gemerkt, wenn sie vom Standard abweichen, und beim nächsten Abspielen desselben Titels sofort angewendet (MPV, VLC, Media3). Gemerkt werden die letzten 200 Titel; Live-TV und Trailer nicht. **Als Standard speichern** gilt weiterhin für alle Titel ohne eigene Werte.
Auch die im Player eingestellte **Audioverzögerung** und der **Untertitel-Verzögerung** (Untertitel-Panel, MPV und VLC) gelten pro Titel; die Standard-Verzögerung steht unter Einstellungen › Audio. Im Video-Panel zeigt eine Zeile, ob für den Titel Werte gespeichert sind, und **Diesen Titel auf Standard zurücksetzen** löscht sie.

### 11.4 Sleep-Timer

Bestehende Sleep-Timer sind eine **Player-Sitzungsfunktion**, keine dauerhafte Einstellungsseite.

Läuft ein Timer mit fester Dauer oder „ohne Eingabe“ ab, wird zuerst **pausiert** und gefragt: **Weiterschauen** (Timer aus), **Timer neu starten** oder **Jetzt beenden**. Ohne Antwort stoppt die Wiedergabe nach 60 Sekunden. Play außerhalb des Dialogs zählt als Weiterschauen. „Pausiert“ und „Ende des Titels“ stoppen ohne Nachfrage.

---

## 12. Handy, Tablet und TV zusammen

**Handy-Controller in den Spieleinstellungen:** Auf dem TV erscheinen gekoppelte Smartphones unter **Einstellungen → Spielsteuerung** als eigenständige Eingabegeräte – auch offline. Unter **Spieler** lassen sie sich automatisch, fest Spieler 1–4 oder **Spielt nicht mit** zuordnen. Im visuellen Belegungseditor **Handy-Controller** wählen, anschließend das gewünschte Ziel (Taste oder Menüaktion) und die Taste auf der Handy-Abbildung antippen. Die globalen Belegungen können je Gerät, System, Core und Spiel überschrieben werden. Änderungen wirken im laufenden Spiel, die Eingabekonfiguration wird mit dem bisherigen Backup und der TV-Synchronisierung gespeichert. Die eigentliche Verbindung erfordert weiterhin eine gültige Companion-Kopplung; das Handy bleibt eine eigene bildschirmfüllende Steuerungsseite, kein Dialog.

**Gamepad am Handy:** Über die Fernbedienungsseite eines gekoppelten TVs öffnet der Tab **Gamepad** eine eigenständige bildschirmfüllende Handy-Seite, keinen Dialog. Die untere Navigation und der Miniplayer verschwinden. Steuerkreuz, Aktionstasten, Schultertasten und auf Wunsch zwei Analogsticks senden ihre Zustände über die verschlüsselte Companion-Verbindung direkt an den laufenden Libretro-Player auf dem TV. Das Spielsystem legt das Anfangslayout fest, weitere Layouts lassen sich direkt auf dem Handy durchschalten. Bis zu vier Handys bekommen eigene Spielerports; belegte Ports physischer Controller werden nach Möglichkeit übersprungen. Über **Spielmenü** öffnet oder schließt man die Spiele-Bedienleiste am TV. Beim Pausieren, Verlassen oder Verbindungsabbruch werden gehaltene Eingaben freigegeben, zusätzlich schützt ein Timeout vor hängenden Tasten. **Spezialsteuerungen:** Auf derselben eigenständigen Gamepad-Seite lassen sich Stift/Touch, Maus oder Lightgun anstelle des normalen Gamepads auswählen. Die Touchfläche unterstützt bis zu vier Kontakte und eine umschaltbare Zuordnung auf das ganze Core-Bild oder oben/unten/links/rechts (DS/3DS/Wii U zunächst untere Bildhälfte). Die Maus bewegt sich relativ, Tippen klickt; die Lightgun besitzt Abzug und Nachladen außerhalb des Bildes. **Bewegung** erfasst optional bei aktiver Handy-Seite Beschleunigung (in g) und Gyroskopwerte (rad/s) und übermittelt sie an den jeweiligen Libretro-Spielerport. Der verwendete Core muss diesen Libretro-Gerätetyp bzw. die Sensor-API tatsächlich unterstützen. Das ersetzt nicht alle proprietären Wiimote-/Nunchuk-Funktionen und überträgt keine DS- oder Wii-U-Zweitbildschirm-Videos auf das Handy. Beim Wechsel von Touch/Maus/Lightgun schaltet der TV nur auf einen passenden Libretro-Gerätetyp, wenn der laufende Core diesen tatsächlich anbietet; danach wird die gewählte Core-Belegung wiederhergestellt. Das Handy speichert Layout, Eingabemodus, Bildschirmregion und Bewegungsschalter pro gekoppeltem TV und Spielsystem in den vorhandenen Backup-/Sync-Einstellungen. Gyro- und Beschleunigungssensoren werden beim Hintergrundwechsel der Handy-App abgemeldet. Die kleine **RTT-P95-Anzeige** im Controller beschreibt die Netzwerk-/Verarbeitungszeit bis zur TV-Antwort, **nicht** die tatsächliche Touch-zu-Bildschirm-Latenz.

**Fernbedienung und Import:** Im verbundenen Gerätefenster stehen D-Pad, Touchpad und Texteingabe sowie **Accounts und Einstellungen senden** bereit. Die Fernbedienung steuert ausschließlich Fenster dieser App; nur ein Sender kann gleichzeitig steuern. Der TV zeigt den aktiven Controller an und kann ihn jederzeit trennen. Sicherheits- und Importbestätigungen lassen sich nicht vom Sender bedienen.

Beim Senden wählt man **Nur Accounts** oder **Accounts und Einstellungen**, optional aus einer vorhandenen Backup-Datei. Zugangsdaten werden nur nach ausdrücklicher Auswahl mitgesendet. Der TV zeigt eine eigene Bestätigung: Accounts können ohne Überschreiben ergänzt werden; Einstellungen benötigen eine ausdrückliche Überschreib-Zustimmung. Gerätespezifische Bild-/Ton-/Player-Einstellungen sind separat abwählbar und standardmäßig ausgeschlossen. Lokale Dateien, VPN, Kopplungen und Verlauf werden nicht übertragen. Vor dem Anwenden müssen Wiedergabe beendet und offene Einstellungsänderungen gespeichert sein. Eine verschlüsselte lokale Sicherung ermöglicht die Wiederherstellung des vorherigen Zustands. Übertragung, Annahme, Ablehnung und Fehler erscheinen als App-Benachrichtigungen. Maximal 512 KiB pro Übertragung, Bestätigung innerhalb von zwei Minuten; keine automatische dauerhafte Synchronisierung. Beide Geräte benötigen die aktualisierte App.

Am TV öffnet **Einstellungen → Geräte & Netzwerk → Handy koppeln → Handy koppeln** eine Einladung für zwei Minuten mit QR-Code, achtstelligem Code und Restzeit; **Neuen Code erzeugen** startet sie neu. Am Handy führt **TV koppeln** (Tab **Fernbedienung** oder Einstellungen → Handy & TV) in drei Schritten durch die Kopplung: 1. Kopplung am TV starten (ein gefundener TV wird angezeigt), 2. QR-Code scannen – oder über **Scannen nicht möglich? Code eingeben** den gefundenen TV wählen und den Code eintippen; ein Einladungslink steht unter **Weitere Möglichkeiten**, 3. Vergleichscode auf beiden Geräten prüfen und bestätigen. Danach schließt der TV seinen Kopplungsdialog, beide Geräte melden „Gekoppelt mit …“, und das Handy bietet Fernbedienung oder Einstellungen übertragen an. Bricht jemand den Vergleich ab, erzeugt der TV automatisch einen neuen Code. Fünf falsche Codes beenden das Kopplungsfenster. Ein alter Eintrag desselben TVs (gleicher Name und gleiche Adresse, z. B. nach Neuinstallation) wird beim erneuten Koppeln ersetzt. Die Übersicht **Handy & TV** am Handy zeigt den Verbindungsstatus und je gekoppeltem TV eine Karte mit **Verbinden**/**Fernbedienung** und **Daten übertragen**; die Karte öffnet die Detailseite mit Aktionen, Verbindung (VPN, Port, Wake-on-LAN) und **Entkoppeln**. Die Ausgabezeile unten erscheint nur, solange dieser TV gekoppelt und verbunden ist.

Die Apps müssen im selben IPv4-LAN (WLAN oder Ethernet, gleiches Subnetz) geöffnet bleiben. Der Empfänger ist zunächst ausgeschaltet und wird mit der ersten Einladung aktiviert. Er läuft nur bei geöffneter TV-App. Es gibt kein Aufwecken einer geschlossenen App, keinen Companion-Zugriff über Internet oder VPN und keine automatische Wiedergabe auf dem Handy bei Verbindungsverlust.

Bibliothekseinträge von Plex/Jellyfin/Emby, YouTube/Trailer, Live-TV, DLNA und SMB/NFS werden als Inhaltsreferenz übergeben. Medienserver, Netzwerkfreigaben beziehungsweise DLNA-Server müssen auch am TV eingerichtet sein. Für Bibliotheken muss derselbe Server aktiv sein; eine abweichende TV-Konfiguration wird nicht automatisch umgeschaltet. Bei Bibliothekseinträgen werden keine Zugangsdaten oder aufgelösten Stream-URLs übertragen. Der TV bestimmt seine passende Medienversion und meldet den Fortschritt an seine Quelle. Lokale Handydateien sind nicht übertragbar.

Android **Teilen → Ambient TV → An [Gerätename] senden** akzeptiert genau einen YouTube-Link oder direkten HTTP(S)-Medienlink. Unterstützte Endungen: MP4/M4V, MKV, WebM, MOV, AVI, TS/M2TS, MPG/MPEG, OGV, HLS/M3U8, DASH/MPD sowie MP3, M4A, AAC, FLAC, OGG/OGA, Opus, WAV und WebA. Tatsächliche Wiedergabe hängt von Erreichbarkeit, Codec und Renderer ab; DRM, Webseiten-Extraktion, Links ohne Medienendung sowie lokale `content://`-/`file://`-Dateien werden nicht unterstützt. Der ausdrücklich geteilte Link wird einschließlich vorhandener Query-Parameter über die verschlüsselte Verbindung übertragen. Der TV fügt keine Zugangsdaten seiner eingerichteten Medienserver hinzu. Geteilte Links liegen nur in einem begrenzten Speicher im laufenden Prozess; sie werden nicht als Bibliothek oder Verlauf gespeichert. HTTP-Medien selbst sind unverschlüsselt; HTTPS bevorzugen.

Für gekoppelte TVs veröffentlicht das Handy zusätzlich Android-**Direct-Share**-Ziele **An [Gerätename] senden**. Diese Auswahl verbindet den konkreten gespeicherten TV und startet den Inhalt ohne erneute Zielauswahl. Android bzw. der Launcher bestimmt Sichtbarkeit, Reihenfolge und Anzahl dieser Vorschläge; der normale App-Eintrag bleibt der Ausweichweg. Die App prüft die gespeicherte Kopplung und den Zertifikats-Fingerabdruck erneut, löst die aktuelle LAN-Adresse auf und sendet den Startbefehl einmal. Kein Ausweichen auf andere Geräte, kein automatisches Wiederholen bei Fehlern. Beim Schließen der Handy-App wird ein noch laufender Sendevorgang abgebrochen. **Entfernen** am Handy entfernt auch den Shortcut; alte Shortcut-Aufrufe können keine entfernte Kopplung ersetzen. Ein Launcher-Shortcut ohne geteilten Link öffnet nur das Gerätefenster.

Der QR-Code enthält eine einmalige Einladung und den vollständigen Zertifikats-Fingerabdruck. TLS 1.2/1.3 prüft diesen Fingerabdruck; das Handy authentifiziert sich mit einer signierten, frischen Herausforderung und einem nicht exportierbaren Android-Keystore-Schlüssel. Erst nach beidseitiger Bestätigung wird die Geräteidentität gespeichert. Sitzungskennung und fortlaufende Befehlsnummern verhindern die Wiederholung alter Befehle. Kopplungen werden nicht im Settings-Backup exportiert. **Entfernen** am TV widerruft den Zugriff und trennt aktive Verbindungen sofort.

Verbindung, Trennung, Wiedergabeanforderung und Widerruf erscheinen in den bestehenden nicht fokussierbaren App-Benachrichtigungen und deren Verlauf; abgewiesene Zugriffe werden zusammengefasst. Die gewählte Anzeigedauer gilt auch hier. Die Ausgabezeile bleibt ausgeblendet, solange kein TV gekoppelt oder die Verbindung getrennt ist. Wiedergabe/Pause, Stoppen und die Zeitleiste steuern den gewählten TV. Ungespeicherte Einstellungen am TV verhindern einen Fernstart.

Entwicklertests: `:app:testDebugUnitTest --tests 'com.ambient.tv.companion.*'`; der Geräte-Audit verwendet eine separate Debug-App mit `-PAUDIT_APP_SUFFIX=.companionaudit`, `:app:assembleDebugAndroidTest` und Instrumentation-Argument `-e companion true`. Er prüft echte Keystore/TLS-Kopplung zwischen zwei isolierten Instanzen, Einwilligung, Widerruf und die Zuordnung von Medienquellen. Das ersetzt keinen Wiedergabetest zwischen einem Handy und einem separaten TV.

---

## 13. Sicherung und Wiederherstellung

Unter **App & Daten › Sicherung**:

- **Ohne Zugangsdaten exportieren** (Standard): keine Plex-Tokens, kein TVHeadend-Passwort; Dateiquellen-Passwörter nur bei Export mit Zugangsdaten. Vor dem Speichern kann optional ein Passwort gesetzt werden (zweimal einzugeben, Anzeigen/Verbergen); leer lassen ergibt wie bisher eine unverschlüsselte JSON-Datei
- **Mit Zugangsdaten exportieren:** nur bei Bedarf; die Datei wird mit einer Passphrase (mindestens 8 Zeichen, AES-256-GCM, PBKDF2) verschlüsselt, die beim Import abgefragt wird. Ohne Passphrase ist das Backup nicht wiederherstellbar. Die Übertragung per Companion bleibt TLS-geschützt.
- Verschlüsselte Dateien sind ein kleiner JSON-Umschlag (`"format":"ambient-tv-encrypted-backup"`, Version 1, PBKDF2-HMAC-SHA256 mit 310 000 Iterationen, zufälliges 16-Byte-Salt und 12-Byte-IV, AES-256-GCM). Der Import erkennt unverschlüsselte und verschlüsselte Dateien automatisch und fragt nach dem Passwort; bei falschem Passwort oder beschädigter Datei erscheint ein Hinweis und der Dialog bleibt für einen neuen Versuch offen.
- Import stellt Einstellungen und Serverprofile wieder her (Schema bis aktuell **87**), einschließlich Wetter-Orten, Anzeigeschaltern und getrennt gewählten Radar-/Satellitendiensten
- Monogram-Aktivierung, sechs Menü-/TV-Chips, Home-Reihen und Ansichtsmodi sind im normalen Backup enthalten; Telegram-API-ID/Hash nur im passwortverschlüsselten Export **mit Zugangsdaten**. Native Telegram-Anmeldung/2FA, Sitzungen und private Medien bleiben auf dem Gerät; auf neuen Geräten neu anmelden.
- IPTV-Wiedergabelisten sowie OpenSubtitles-Schlüssel und -Konto sind nur in Backups **mit Zugangsdaten** enthalten (Listen-Adressen enthalten oft das Anbieterkonto); ein Backup ohne Zugangsdaten lässt die vorhandenen auf dem Gerät unverändert. Timeshift-Größe, Timeshift-/Direktaufnahme-Schalter (ab Schema 59), Erinnerungs-Vorlauf und automatisches Umschalten bei Erinnerungen werden gesichert; geplante Erinnerungen bleiben auf dem Gerät.
- Dateiquellen und WOL werden gesichert; **lokale Ordner-Berechtigungen (SAF) sind nicht übertragbar** und müssen auf dem neuen Gerät erneut erteilt werden
- OAuth-Sitzungen und Gerätekennungen sind nicht als „übertragbare Anmeldung“ gedacht – Konten ggf. neu anmelden

### Umfang der Einstellungssicherung

Dateisicherung und Companion-Übertragung verwenden dieselben gespeicherten Einstellungen. Der Übertragungsmodus und die gesonderte Auswahl der Geräteeinstellungen bestimmen, welche Teile der Empfänger übernimmt.

| Einstellungen | Dateisicherung | Einstellungen teilen |
|---|---|---|
| Wetter-Orte, Einheiten, Radar-/Satellitendienste und Anzeige in Menü, Kopfzeile und Bildschirmschoner | Enthalten | Im Modus Einstellungen bzw. Konten und Einstellungen |
| Radio-Aktivierung und Favoriten (Hörverlauf bleibt auf dem Gerät) | Enthalten | Im Modus Einstellungen bzw. Konten und Einstellungen |
| Akzentstile und Bewegung, Uhr, Untertiteldarstellung, OSD, Home-Layout, Einstellungsstufe und Filterleiste | Enthalten | Im Modus Einstellungen bzw. Konten und Einstellungen |
| Quellen der gemeinsamen Fortsetzen-Reihe, Gesehen-/Fortsetzen-Grenzen, lückenlose Musikwiedergabe, Liedtexte, Handy-PiP und Launcher-Integration | Enthalten | Im Modus Einstellungen bzw. Konten und Einstellungen |
| ProjectM-Presetnamen, Zufallsauswahl und Favoriten eingebauter Presets | Enthalten | Im Modus Einstellungen bzw. Konten und Einstellungen |
| Automatisches Umschalten bei TV-Erinnerungen und automatische Update-Prüfung | Enthalten | Im Modus Einstellungen bzw. Konten und Einstellungen |
| UI-Auflösung, Bildcache-Größe und 1080p-Bildbegrenzung; gerätespezifische Bild-/Ton-/Player-Werte | Enthalten | Nur bei ausgewählten Geräteeinstellungen |
| Gesonderter HTSP-Port von TVHeadend | Enthalten | Mit dem ausgewählten TVHeadend-Konto |
| Gespeicherte Videoeinstellungen je Titel, Staffel, Serie und Sammlung | Enthalten | Konten und Einstellungen mit ausgewählten Geräteeinstellungen; Serverkennungen werden zugeordnet, Profile nicht ausgewählter Konten bleiben erhalten |
| Sortierung, Filter und Ansichten je Bibliotheks-/EPG-Quelle; versteckte Serverbibliotheken und Fotoquelle des Bildschirmschoners | Enthalten | Bleiben wegen des Bezugs zu den eingerichteten Quellen auf dem Empfänger |

Ältere Sicherungen ohne die neuen Einstellungen aus Schema 80 erhalten die Auswahl des Empfängers. Fehlende Werte unterscheiden sich von ausdrücklich ausgeschalteten Optionen, Automatik/Null und leeren Auswahlen. Importierte Einstellungsstufen und Bildcache-Größen aktualisieren die laufende Oberfläche bzw. den Cache; die automatische Update-Prüfung startet beim Import keine Anfrage. Zwischengespeicherte Bilder und Wetterdaten, heruntergeladene Medien, Kopplungen, Empfangsberechtigungen, vertraute Sender und HbbTV-Einwilligungen bleiben lokal.

Neue Einstellungen benötigen eine Backup-Zuordnung oder eine begründete Ausnahme für lokalen Zustand. `SettingsPreferenceCoverageTest` prüft veränderliche Preferences unabhängig vom Exportmodell; der Companion-Klassifikationstest erfasst auch die verschachtelten Gruppen aus Schema 80. Roundtrip-Tests vergleichen die tatsächlich wiederhergestellten Einstellungen, damit ein in beiden Exporten fehlendes Feld auffällt.

Unter **App & Daten › Diagnose** (Fehlerprotokoll für Release-Builds):

- **Fehlerprotokoll schreiben** (standardmäßig aus): Warnungen und Fehler der App, fehlgeschlagene Server-Aufrufe (HTTP ≥ 400 und Verbindungsfehler mit Methode, Host, Pfad, Dauer – ohne Query-String), Wiedergabefehler von Media3/VLC/MPV, Fehler-Benachrichtigungen und Abstürze. Rotierende Dateien im App-Speicher, höchstens ca. 3 MB.
- **Protokoll ansehen:** Direkt in der App auf TV und Handy. Bis zu 2.000 neueste Einträge werden aus denselben rotierenden Dateien gelesen, mit Suche, Fehler-/Warnungs-/Infofilter und dynamischen Quellentags. Einträge öffnen Zeitstempel, Thread und vollständigen (begrenzt langen) Fehlertext zum Kopieren. Im geöffneten Viewer wird höchstens alle 2,5 Sekunden nach Dateiänderungen gesucht; Dateizugriffe und Parsing laufen nur auf einem IO-Thread. Beim Scrollen/Fokussieren bleiben neue Daten zurückgestellt, bis „Aktualisieren“ gedrückt wird. Auch nach dem Deaktivieren der Aufzeichnung bleiben vorhandene Einträge lesbar; der Inhalt wird nicht synchronisiert oder gesichert.
- **Protokoll herunterladen (ZIP):** `device.txt` (App-/Android-Version, Gerät), `app.log` und `logcat.txt` (die eigenen Systemprotokoll-Zeilen der App, inkl. Player-Ausgaben). Ohne Dokumentauswahl (häufig auf Android TV) landet die ZIP unter `Android/data/<App>/files/Download/`.
- Tokens, Passwörter, API-Schlüssel, Authorization-Header, Cookies und `user:passwort@` in URLs werden vor dem Schreiben entfernt; Serveradressen und Pfade bleiben für die Fehlersuche erhalten. **Protokoll löschen** entfernt alle Dateien.

---

## 14. Entwicklung und Build

### 14.1 Projektstruktur (kurz)

- `app/` – Android-App (Kotlin, Jetpack Compose, Hilt)
- `native/` / `scripts/build_mpv_android.sh` – MPV-JNI
- `scripts/build_projectm_android.sh` – projectM
- `scripts/fetch_smarttube_engine.sh` – YouTube/SmartTube-Pins
- `smarttube_wrappers/` – Host-Wrapper für SmartTube-Module
- `gradle/external-versions.properties` – gepinnte externe Engines
- `build.sh` – Haupt-Entrypoint für APK und Native

### 14.2 Anforderungen zum Bauen

- JDK **17**
- Android SDK / NDK (für native Engines)
- Netzwerkzugriff für Abhängigkeiten und ggf. Engine-Fetches
- Optional: `keystore.properties` für signierte Release-Artefakte (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`)

### 14.3 `./build.sh` (Auswahl)

```bash
./build.sh debug          # MPV (falls nötig) + Debug-APK
./build.sh release        # Release-APK
./build.sh release-arm    # arm64-v8a + armeabi-v7a
./build.sh universal      # universal Release-APK (alle ABIs)
./build.sh arm64          # arm64-v8a
./build.sh armv7          # armeabi-v7a
./build.sh x86            # x86 (Emulator)
./build.sh x86_64         # x86_64 (Emulator)
./build.sh all            # alle Android-Artefakte
./build.sh mpv            # nur native MPV-Bibliotheken
./build.sh deps-check     # Gradle-Maven-Pins prüfen (stabile Releases)
./build.sh deps-update    # nur Maven-Pins aktualisieren
./build.sh deps-update media3 # optional nur Media3
./build.sh libs-check     # Updates gepinnter Engines prüfen
./build.sh libs-update    # Bibliotheks-Pins aktualisieren (ohne Build)
./build.sh cores-check    # alle Emulator-Core-Pins prüfen
./build.sh cores-update   # nur Core-Pins aktualisieren
./build.sh cores-update ppsspp # optionale Core-Auswahl
./build.sh cores-update --full # alle ABIs/Profile bauen, nicht nur arm64/optimized
./build.sh gen-keystore   # keystore/release.jks anlegen
```

Native Engines werden für `arm64-v8a`, `armeabi-v7a`, `x86` und `x86_64` gebaut.  
Ausgabe typischerweise unter `dist/` (z. B. `ambient-tv-full-arm64-<version>.apk`, `ambient-tv-full-x86_64-<version>.apk`). Vorab-Suffixe wie `beta`, `alpha` oder `rc` bleiben am Ende, die Build-Nummer steht davor (`ambient-tv-full-arm64-1.0.270-beta.apk`).

Umgebungsvariablen u. a.: `SKIP_MPV_NATIVE=1`, `REBUILD_MPV=1`, `MPV_ANDROID_REF`, `ADB_DEVICE` für `*-adb`-Modi.

Eine Änderung am MPV-JNI-Shim (`native/ambientmpv/ambientmpv.c`) löst beim nächsten Build einen Neubau der nativen MPV-Bibliotheken aus. libmpv schreibt mit Stufe `warn` und geschwärzten Zugangsdaten ins Logcat (`AmbientMPV`); für ausführliche Diagnose vor dem Abspielen `adb shell setprop debug.ambienttv.mpv.log v` setzen (Stufen: `no`, `fatal`, `error`, `warn`, `info`, `status`, `v`, `debug`, `trace`). Der MPV-Wiedergabestatus ist ereignisbasiert: Der JNI-Shim stellt eine Wakeup-Pipe und beobachtete Properties bereit (Pause, Puffern, Seek, Ende, Dauer, Codecs, Decoder, Spuranzahl); ein Warte-Thread weckt den UI-Thread nur, wenn mpv Ereignisse hat.

Externe Bibliotheken: siehe [`EXTERNAL_LIBRARIES.md`](../EXTERNAL_LIBRARIES.md).

### 14.4 Tests

Unit-Tests liegen unter `app/src/test/`. Technische Testverfahren sind in der [Entwicklerdokumentation zur Validierung](ENGINEERING_VALIDATION.md) beschrieben.

**Baseline-Profil:** `scripts/capture_baseline_profile.sh SERIAL` zeichnet auf einem Gerät ab Android 13 auf, welcher App-Code beim Navigieren läuft, und ergänzt `app/src/main/baseline-prof.txt`. Es nutzt den Build-Typ `profileCapture` (Release-Code ohne Verschleierung, nicht debuggable, installiert neben der App). Mit `audit` statt manueller Bedienung fährt der UI-Performance-Audit die Startseiten- und Bibliotheks-Layouts ab. Das Profil wird beim Installieren vorkompiliert, auch bei In-App-Updates.

---

### 14.5 Releases und Versionierung

Full und Modular haben eigene APK-Dateinamen und Update-Manifeste. Bibliotheken für Modular werden unter **Einstellungen → Systeme → Systembibliotheken** installiert und nach einem Neustart geladen. Der Bereich **Updates** im Netzwerk-Panel bündelt die verfügbaren Aktualisierungen. Siehe [APK-Updates](app-updates.md) und [Systembibliotheken](system-modules.md#updates-all-downloadable-parts).

Ein gepushter `v*`-Tag startet `.github/workflows/release.yml`: MPV wird nativ über `build.sh` gebaut, dazu die vier signierten Release-APKs (`arm64`, `armv7`, `x86`, `x86_64`) und die Debug-APKs (`…-debug.apk`); alle landen zusammen mit `SHA256SUMS.txt` in einem GitHub-Release. Tags mit `alpha`, `beta` oder `rc` werden als Vorabversion markiert.

Benötigte Repository-Secrets: `AMBIENT_TV_KEYSTORE_BASE64` (Release-Keystore als Base64), `AMBIENT_TV_KEYSTORE_PASSWORD`, `AMBIENT_TV_KEY_ALIAS`, `AMBIENT_TV_KEY_PASSWORD`.

Die Versionierung steht in `version.properties`:
- Lokale APK-Builds mit `./build.sh` reservieren einen `VERSION_CODE` pro Aufruf und speichern ihn (einschließlich beider README-Versionsanzeigen) erst nach erfolgreicher Fertigstellung aller angeforderten APKs und des Release-Packagings. Direkte Gradle-/Android-Studio-Artefaktbuilds behalten das bisherige Hochzählen während der Konfiguration. Sync, reine Tests, `clean` und CI (`CI` gesetzt) ändern ihn nicht; `-PversionCode=N` überschreibt. Die Datei wird nicht automatisch committet.
- `VERSION_NAME` gilt für lokale Builds. Release-Builds nehmen den Tag ohne führendes `v` (`v1.0.0-beta` → `1.0.0-beta`) über `-PversionName` / `ORG_GRADLE_PROJECT_versionName`. Die APK-Dateinamen nutzen denselben Wert; ein Vorab-Suffix (`beta`, `alpha`, `rc`, …) bleibt am Ende, die aktuelle Build-Nummer steht davor (`1.0-beta` → `1.0.270-beta`).
- Bei jedem gezählten Build wird die Version zwischen den Markern `<!-- version:start/end -->` und `<!-- version-badge:start/end -->` in beiden READMEs aktualisiert.

## 15. Grenzen und Hinweise

- **Fehlergründe in Hinweisen:** Verbindungstests, Anmeldungen (Plex, Jellyfin, Emby, YouTube), Verbindungs-Hinweise der Server und Teilfehler beim Laden der Startseite nennen den konkreten Grund, z. B. „Anmeldung abgelehnt (HTTP 401)“, „keine Verbindung zu 192.168.1.5:32400“, „HTTPS-/Zertifikatsfehler“, „Adresse nicht gefunden“, „Zugriff auf das lokale Netzwerk nicht erlaubt“. Tokens, Passwörter und URL-Parameter werden aus Fehlertexten entfernt; Details stehen zusätzlich im Logcat.

- Keine Garantie für jedes Codec-/Bitstream-/Filter-Szenario auf jedem Gerät
- Dateien: kein NFS-Kerberos, kein NFSv4.1+, keine NetBIOS-Suche; Coverdatenbank für Dateilisten ist bewusst schlicht (Symbole)
- Performance-Sparsam ändert effektive Video/Visual-Pfade, löscht aber nicht dauerhaft gespeicherte Bildprofile
- Drittanbieter-Logos und Upstream-Komponenten unterliegen eigenen Lizenzen (`third_party_licenses/`, About-Seite)
- Marken: Plex, Jellyfin, Emby, YouTube, SmartTube, usw. gehören den jeweiligen Rechteinhabern; der App-Anzeigename steht in `branding.properties`

---

## 16. Aktuelle Wiedergabe- und Spielefunktionen

### Statistik-OSD und Wiedergabesteuerung
- Unter **Wiedergabe-Einstellungen → OSD & Infos** sowie im jeweiligen Wiedergabepanel lassen sich Statistik-Karten einzeln konfigurieren. Dazu gehören FPS/Bildwiederholrate/Auflösung, Frame-Drops, Nerd-Statistiken, Hardware/CPU, Threads, Spiele-Core, Frame-Pacing und Bildtransport. Angezeigt werden nur tatsächlich vom Renderer oder System gelieferte Messwerte.
- Aktivierung, Detailstufe, einzelne Messwerte, Randposition und Priorität sind wählbar. Automatisch liegen Wiedergabe-/Spiele-Karten links, Hardware-/Transport-Karten rechts; sechs Randpositionen, keine Bildschirmmitte. Zusammengefasste Darstellung, gemessene Kartengrößen, Ausweichen vor dem Panel und Seitenwechsel helfen bei knappem Platz.
- Diagrammmodi: Aus, Einzeln, Mehrere, Automatisch und Bei Problemen; Messwerte, Zeitfenster, Höhe, Glättung und Skalierung sind einstellbar. Fehlende Messwerte bleiben Lücken. Abweichung von der Zielbildrate und tatsächlich verlorene Frames sind getrennt. Drei nummerierte Konfigurationsprofile stehen zur Verfügung; nicht jeder temporäre Sitzungszustand wird gespeichert.
- Änderungen an der Wiedergabeausgabe erhalten nach Möglichkeit Untertitelauswahl und Wiedergabe-/Pausenzustand. Nicht verfügbare Aktionen werden deaktiviert. Bei Spielen sind Vor-/Zurückspulen im Verlauf und das optionale Beschleunigen während des Spiels getrennt; Vorspulen im Verlauf setzt vorheriges Zurückspulen voraus.
- SmartTube bietet erweiterte Bildraten- und Wunschqualitätsauswahl; verfügbare Formate hängen von Stream, Renderer und Gerät ab. Planen ist für unterstützte künftige SmartTube-/Monogram-Livestreams, Plex-/Jellyfin-/Emby-Filme und -Folgen sowie lokale/RomM-Spiele möglich (gegebenenfalls experimentelle Optionen aktivieren). Eine Erinnerung garantiert keine Verfügbarkeit der Quelle.

### Spielebibliothek, Cores und Bildverarbeitung
- Beim schrittweisen ROM-Einlesen erscheinen Spiele bereits während des Scans, auch bei NAS-Ordnern mit gemeinsamem Wake-on-LAN. Metadaten, Abbruch, bereinigte Titelsuche und Systemzuordnung sind von den Quelldateien getrennt. Die A–Z-Leiste enthält #; das Raster bietet Cover- und Querformatansichten. Spiele-Einstellungen zeigen Kataloge und installierte Ressourcen zur Verwaltung an.
- Emulator und Build lassen sich in der Spiel-Detailseite bzw. den Core-Einstellungen wählen. Die einzigen öffentlichen signierten Ambient-TV-Profile sind Default (`baseline`), Optimized (`optimized`) und A57 (`optimized-a57`, nur ARM64). Der originale Libretro-Buildbot ist eine separate Herkunft, kein viertes Performance-Profil. Automatische Auswahl und Vorgabe sind von der individuellen Spielauswahl getrennt; der automatische A57-Fallback führt über Optimized zu Default. JIT, PGO, LTO und Renderer-Experimente sind interne Qualifikationsmechanismen, keine weiteren öffentlichen Profile. Spielstände werden über Build-Varianten hinweg gemeinsam genutzt; Kompatibilität ist nicht garantiert, daher vor dem Wechsel separat sichern.
- Optionale signierte Shader-Pakete erweitern RetroArch-Upscaler und native Slang-Ketten einschließlich unterstützter Multipass- und LUT-Abhängigkeiten. In den Spiele-Wiedergabeeinstellungen prüfen, herunterladen, aktualisieren oder entfernen. Fehlt ein Paket, greift ein sicherer Ersatz; der gewünschte Effekt wird nicht fälschlich als aktiv angezeigt. Unterstützte Transfer-Varianten umfassen SDR, PQ (HDR10), HLG und lineares scRGB, jedoch nicht für jeden Shader oder Core.
- Bildtransport: Automatisch / Direkt bevorzugen / Kompatibel sowie experimentelle gemeinsam genutzte Software-Framebuffer. Geeignete Vulkan-Quellen können direkt nativ bzw. mit Slang ausgegeben werden; GLES-Bridge-Allokation und Kopie erfolgen nach Bedarf. Pause, Bildschirmfotos, Zweitausgabe oder inkompatible Quellen können weiterhin eine Kopie benötigen. Die Diagnose zeigt den tatsächlichen Transport und Bridge-Kopien; das ist keine Zusicherung einer komplett kopierfreien Pipeline.
- Native HDR-/FP16-Verarbeitung umfasst ausgehandelte PQ- und lineare scRGB-Pfade, HLG-Ausgabe bei Unterstützung sowie OpenEXR-HALF-Export endlicher linearer scRGB-Werte. Entscheidend sind tatsächliches Core-Bildformat, Renderer, Swapchain und Display; SDR-zu-HDR ist eine getrennte Umwandlung. Siehe [Bildtransport-Audit](audits/2026-11-29-libretro-zero-copy.md) und [Shader-Pakete](OPTIONAL_RETROARCH_UPSCALERS.md).

### Video-GPU-Pfade und Kompatibilität
- Experimenteller Vulkan-Hardwarebuffer-Transport für MPV/VLC und GPU-Verarbeitung erweitern geeignete YUV-Eingaben, Zwischenbildberechnung (SVP), Deinterlacing (BWDIF) und HDR-Verarbeitung. HDR10+-Metadaten, Dolby-Vision-Basis-/Erweiterungsschicht (FEL soweit unterstützt), AV1-Profil-10-RPU-Verarbeitung und lokale Wiedergabe-Wiederherstellung wurden erweitert. Das bedeutet weder eine Dolby-Vision-Zertifizierung noch Unterstützung jedes Profils, Streams, Decoders oder Fernsehers.
- Nicht unterstützte Kombinationen verwenden einen geeigneten Ersatzpfad oder melden einen Fehler. Kompatibilität und Leistung hängen von Decoder, GPU, Stream-Metadaten und Firmware ab. Siehe [MPV-Bildtransport](mpv-frame-transport.md) und [experimentelle VLC-Integration](../native/vlc-aar/experimental/README.md).

### Einstellungen, Downloads und Releases
- Aktuelles Backup-Schema: **87**. Statistik-Kartenpositionen, Aktivierung, Detailstufen, Messwerte, Optionen und Profile besitzen eigene Backup-Felder. Ältere Importe lassen fehlende Werte unverändert. Heruntergeladene Shader-/Core-Dateien und Caches sind lokale Ressourcen und keine Einstellungssicherung; nach Wiederherstellung Verfügbarkeit prüfen. Die Anforderungen an Entwickler-Tests stehen in der [Entwicklerdokumentation zur Validierung](ENGINEERING_VALIDATION.md).
- Öffentliche signierte Core-Releases folgen dem Drei-Profil-Vertrag (Default, Optimized, A57); interne experimentelle Artefakte sind keine öffentlichen Profil-Releases. Workflows planen den unterstützten Katalog und prüfen die Profile, mit inkrementellen Builds und Wiederverwendung unveränderter Artefakte. Release-Titel enthalten ein Datum; die tatsächliche Verfügbarkeit setzt eine erfolgreiche Release-Qualifikation voraus. Der Shader-Workflow veröffentlicht nur bei geänderten Inhalten ein datiertes Release mit einem vollständigen V4-Archiv (`shader-pack.zip`) und dessen signiertem Manifest zur schlanken Aktualisierungsprüfung; frühere Versionen bleiben als Releases erhalten. Installation nur ausdrücklich, nicht beim Spielstart.
- Moonlight/Sunshine-Spielestreaming ist Teil der App (siehe 4.13).

## Siehe auch

- [DOCUMENTATION.md](DOCUMENTATION.md) – English (Standard)
- [docs/README.md](README.md) – Index
- [README.md](../README.md) · [README.de.md](../README.de.md) – Kurzübersicht für GitHub

**Wake-on-LAN beim Öffnen:** In **Einstellungen → Netzwerk → Wake-on-LAN** lässt sich für Plex, Jellyfin, Emby und TVHeadend unabhängig vom automatischen WOL die Option **Beim Öffnen wecken** einschalten. Standardmäßig ist sie aus. Bei einem offline angezeigten System bleibt **Erneut versuchen** auch ohne automatisches WOL verfügbar, sowohl in Home als auch in der Systemansicht. Es prüft zuerst den Dienst und die Maschine; nur eine weiterhin nicht erreichbare Maschine wird mit gültiger MAC geweckt. Die gemeinsame physische Maschine wird anhand von Host und MAC erkannt (auch wenn nur ein anderer Dienst auf demselben Server die MAC besitzt); danach werden die Dienste dieser Maschine erneut geprüft. Andere Server werden nicht geweckt. Dateien und DLNA behalten ihre eigenen Optionen zum Wecken beim Öffnen.
