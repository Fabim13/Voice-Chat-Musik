# VoiceChatMusik

Paper-Plugin, mit dem eine **Simple-Voice-Chat-Gruppe** gemeinsam Musik hört.
Alle Mitglieder der Gruppe bekommen denselben Stream (synchron, nicht positionsabhängig).
Im Voice-Chat-Menü gibt es eine eigene Lautstärke-Kategorie **„Musik"**.

## Voraussetzungen
- Paper 1.21.x, Java 21
- [Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat) (Server **und** Clients)

## Installation
1. Fertiges Jar aus den [Releases](../../releases) nach `plugins/` kopieren (oder selbst bauen: `mvn package` → `target/VoiceChatMusik-<Version>.jar`)
2. Musik (mp3, ogg, wav, aiff, au) nach `plugins/VoiceChatMusik/music/` legen
3. Im Spiel: Voice Chat verbinden (Taste `G`), einer Gruppe beitreten, dann `/music play <datei>`

## Befehle (`/music`, `/musik`, `/vcm`)
| Befehl | Wirkung |
|---|---|
| `play <datei\|link>` | Datei oder Link (YouTube, SoundCloud, direkte Audio-URL) abspielen / einreihen |
| `play ytsearch:<text>` / `scsearch:<text>` | Auf YouTube bzw. SoundCloud suchen und den ersten Treffer spielen |
| `skip`, `stop`, `pause`, `resume`, `loop` | Steuerung (für die ganze Gruppe) |
| `volume <0-200>` | Lautstärke der Gruppe |
| `queue`, `list [filter]` | Warteschlange / verfügbare Dateien |
| `share` | Windows-/Browser-Ton live an die Gruppe übertragen (siehe unten) |
| `mute` | Musik nur für dich aus-/einschalten |
| `reload` *(Admin)* | `config.yml` neu laden |
| `selftest [url]` *(Admin)* | Diagnose: Opus-Encoder prüfen und optional einen Link dekodieren (auch von der Konsole) |

## Permissions
- `voicechatmusik.use` (Standard: alle) – Befehle nutzen
- `voicechatmusik.share` (Standard: alle) – `/music share` (Browser-Tab live teilen)
- `voicechatmusik.admin` (Standard: OP) – `/music reload` und `/music selftest`
- `voicechatmusik.url` (Standard: OP) – Links und `ytsearch:`/`scsearch:` nutzen (YouTube, SoundCloud, Bandcamp, Vimeo, direkte Audio-Links). Playlist-Links reihen alle Titel ein (bis `max-queue-size`); ein Link mit `&list=` plus gewähltem Video (`watch?v=…&list=…`) spielt nur dieses Video.

Wenn die letzte Person die Gruppe verlässt, endet die Sitzung automatisch.

## Musik aus dem Browser live teilen (`/music share`)
Ohne Zusatzprogramm: Der Spieler startet seine Musik in einem **Browser-Tab** (YouTube, Spotify Web, SoundCloud, `music.apple.com` …), gibt `/music share` ein
und bekommt einen persönlichen Link. Auf der Seite klickt er „Ton teilen“, wählt in Chrome/Edge den **Chrome-Tab** mit der Musik und setzt den Haken bei
**„Tab-Audio teilen“**. Der Browser schickt den Ton des Tabs an den Server, das Plugin spielt ihn live an die Voice-Chat-Gruppe (unterbricht den laufenden
Titel; danach geht die Warteschlange weiter). `/music skip|stop` oder „Beenden“ auf der Seite beendet die Übertragung. Verzögerung etwa 0,5 s.

**Nur Browser-Tabs.** Programme wie iTunes oder die Spotify-App, der ganze Bildschirm und Fenster werden bewusst nicht unterstützt: Ein Browser kann den Ton
eines einzelnen Programms nicht abtrennen, und im ganzen PC-Ton wären auch die Stimmen der Gruppe aus Minecraft, die verzögert zurückkämen – alle würden sich
doppelt hören. Mit einem Browser-Tab hört der Teilende die Gruppe ganz normal, und niemand hört sich doppelt. Statt iTunes also `music.apple.com`, statt der
Spotify-App `open.spotify.com`. Die Seite fragt nur Tabs an, prüft die Auswahl und der Server lehnt alles andere ab.

**Lautstärke:** Die Seite hat einen Regler (0–200 %). Dazu gibt es den Haken **„Lautstärke automatisch angleichen“** (standardmäßig an): Ein Browser teilt den
Ton so, wie der Tab ihn abspielt – stellt jemand bei YouTube/Spotify leiser, würde es auch für die Gruppe leiser. Mit dem Haken gleicht die Seite das aus
(Zielpegel etwa −16 dBFS), und **nur der Regler auf der Seite** bestimmt die Lautstärke. Zwei Stufen:
- **Schnell** (Standard): ein um 20 oder 40 dB leiser gestellter Tab ist nach etwa 1–2 Sekunden wieder auf Pegel; die Musik klingt dabei gleichmäßiger
  (Lautstärkeschwankungen von einigen Sekunden werden stark eingeebnet).
- **Sanft:** schont die Dynamik der Musik, braucht nach einer Änderung aber einige Sekunden (etwa 5 s für 20 dB).
Kurze laute Ausreißer werden in beiden Stufen sofort abgefangen, bei Stille bleibt die Verstärkung stehen (maximal +40 dB). Ohne den Haken gilt die Lautstärke aus dem Tab.
Unten auf der Seite steht die Plugin-Version („VoiceChatMusik x.y.z“) – so sieht man sofort, welche Version auf dem Server läuft (die Seite kommt aus dem Plugin-Jar).

**Direkt zum Anklicken:** Oben auf der Seite stehen die gängigen Musikdienste als Knöpfe (YouTube, YouTube Music, Spotify, Apple Music, SoundCloud,
Amazon Music, Deezer, TIDAL). Sie öffnen sich in einem **neuen Tab** (ohne Zugriff auf die Share-Seite). Die ausführliche Anleitung mit Bild ist
**aufklappbar** (standardmäßig zu) und klappt von selbst auf, wenn etwas nicht geklappt hat (z. B. Haken vergessen).

**Eine Person pro Gruppe:** In jeder Voice-Chat-Gruppe darf immer nur **eine** Person gleichzeitig live teilen. Wer es trotzdem versucht (`/music share` oder
„Ton teilen“), bekommt gesagt, wer gerade teilt; sobald der andere fertig ist, kann der Nächste (mit demselben Link).

**Die Seite erklärt alles Schritt für Schritt** in einfacher Sprache, mit nachgebautem Browser-Fenster, eigenen Hinweisen für Firefox/Safari/Handy (dort geht es nicht,
„Link kopieren“ für Chrome/Edge) und einer Hilfe-Rubrik. Sie hat einen **Lautstärkeregler** (0–200 %, auch während der Übertragung verstellbar, Pegelanzeige,
„Zu laut“-Warnung); er wirkt zusätzlich zu `/music volume`. Wer überträgt, bekommt den Live-Stream nicht zurückgespielt (er hört die Musik an seinem PC).

Einrichtung: **keine.** Die Funktion ist standardmäßig an. Das Plugin erzeugt beim ersten Start selbst ein HTTPS-Zertifikat
(`plugins/VoiceChatMusik/webshare-selfsigned.p12`) und baut den Link automatisch aus der Adresse, mit der sich der Spieler
verbunden hat. Du musst nur den **TCP-Port 8780** (`webshare.port`) in Firewall/Hosting-Panel freigeben.

Beim allerersten Öffnen des Links zeigt der Browser einmal eine Zertifikatswarnung (selbst erzeugtes Zertifikat):
**„Erweitert“ → „Weiter zu … (unsicher)“**. Danach funktioniert alles. Wer die Warnung nicht möchte, kann optional
`webshare.public-url` auf eine Adresse mit echtem Zertifikat setzen (z. B. Reverse-Proxy wie Caddy mit `webshare.tls: off`)
oder ein eigenes Zertifikat per `webshare.ssl-keystore` eintragen – das ist nicht nötig.

Sicherheit: Der Link enthält ein zufälliges 256-Bit-Token, ist an Spieler **und** Gruppe gebunden, gilt 10 Minuten ungenutzt,
wird beim nächsten `/music share` ersetzt und endet, wenn der Spieler die Gruppe verlässt. Wer den Link hat, kann in diese Gruppe
übertragen – nicht weitergeben. Der Browser-Tab-Ton geht nur in Chrome/Edge am Computer (nicht Firefox, Safari, Handy).

## YouTube-Hinweis
YouTube sperrt Rechenzentrums-IPs häufig („Sign in to confirm you're not a bot"). Hilft das nicht,
in `config.yml` `youtube.oauth: true` setzen, Server starten, den Google-Login-Code aus der Konsole
bestätigen (am besten mit einem Wegwerf-Konto) und den ausgegebenen refresh token in
`youtube.oauth-refresh-token` eintragen. Wiedergabe läuft über [Lavaplayer](https://github.com/lavalink-devs/lavaplayer)
und das [youtube-source](https://github.com/lavalink-devs/youtube-source)-Modul; bei YouTube-Änderungen hilft ein Update der Version in der `pom.xml`.

## Betrieb / Sicherheit
- Links auf interne Adressen (localhost, LAN, Link-Local, Cloud-Metadaten) werden abgelehnt (`allow-private-hosts: false`).
- Dateinamen sind auf den Musik-Ordner beschränkt (kein `../`).
- Nach der Installation einmal `/music selftest` in der Konsole ausführen: prüft den Opus-Encoder des Voice-Chat-Servers.
  Mit `/music selftest <url-zu-mp3>` prüft man zusätzlich, dass die nativen Lavaplayer-Bibliotheken auf dem Server laufen.
- Direkte **Vorbis-OGG-Links** werden von Lavaplayer 2.2.7 nicht abgespielt (Opus-OGG, MP3, AAC, WebM, WAV, FLAC schon). OGG-Dateien im Musik-Ordner gehen.

## Entwicklung
`mvn package` führt Integrationstests aus (`MusicSessionTest`, `LiveStreamTest`, `WebShareServerTest` inkl. TLS): Echtzeit-Takt, Skip/Pause/Loop, Lautstärke,
kaputte Dateien, Online-Link über Lavaplayer, Warteschlangenlimit und Aufräumen – gegen eine simulierte Voice-Chat-API.
Getestet auf Paper 1.21.4 mit Simple Voice Chat 2.6.28.

## Releases
Jede Änderung bekommt eine neue Versionsnummer in der `pom.xml`. Sobald sie auf `main` landet, baut GitHub Actions
(`.github/workflows/release.yml`) das Plugin, führt die Tests aus und veröffentlicht ein Release mit dem Jar.
