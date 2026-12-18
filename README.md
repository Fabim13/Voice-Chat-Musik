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
- `voicechatmusik.share` (Standard: alle) – `/music share`
- `voicechatmusik.admin` (Standard: OP) – `/music reload` und `/music selftest`
- `voicechatmusik.url` (Standard: OP) – Links und `ytsearch:`/`scsearch:` nutzen (YouTube, SoundCloud, Bandcamp, Vimeo, direkte Audio-Links). Playlist-Links reihen alle Titel ein (bis `max-queue-size`); ein Link mit `&list=` plus gewähltem Video (`watch?v=…&list=…`) spielt nur dieses Video.

Wenn die letzte Person die Gruppe verlässt, endet die Sitzung automatisch.

## Windows-Sound live teilen (`/music share`)
Ohne Zusatzprogramm: Der Spieler gibt `/music share` ein und bekommt einen persönlichen Link. Auf der Seite
klickt er „Ton teilen“, wählt in Chrome/Edge einen **Chrome-Tab** (+ „Tab-Audio teilen“) oder das **Fenster** eines Programms
wie iTunes (+ „Audio teilen“). Der Browser schickt den Ton an den Server, das Plugin spielt ihn live
an die Voice-Chat-Gruppe (unterbricht den laufenden Titel; danach geht die Warteschlange weiter). `/music skip|stop` oder
„Beenden“ auf der Seite beendet die Übertragung. Verzögerung etwa 0,5 s.

Einrichtung: **keine.** Die Funktion ist standardmäßig an. Das Plugin erzeugt beim ersten Start selbst ein HTTPS-Zertifikat
(`plugins/VoiceChatMusik/webshare-selfsigned.p12`) und baut den Link automatisch aus der Adresse, mit der sich der Spieler
verbunden hat. Du musst nur den **TCP-Port 8780** (`webshare.port`) in Firewall/Hosting-Panel freigeben.

Beim allerersten Öffnen des Links zeigt der Browser einmal eine Zertifikatswarnung (selbst erzeugtes Zertifikat):
**„Erweitert“ → „Weiter zu … (unsicher)“**. Danach funktioniert alles. Wer die Warnung nicht möchte, kann optional
`webshare.public-url` auf eine Adresse mit echtem Zertifikat setzen (z. B. Reverse-Proxy wie Caddy mit `webshare.tls: off`)
oder ein eigenes Zertifikat per `webshare.ssl-keystore` eintragen – das ist nicht nötig.

Sicherheit: Der Link enthält ein zufälliges 256-Bit-Token, ist an Spieler **und** Gruppe gebunden, gilt 10 Minuten ungenutzt,
wird beim nächsten `/music share` ersetzt und endet, wenn der Spieler die Gruppe verlässt. Wer den Link hat, kann in diese Gruppe
übertragen – nicht weitergeben. Fenster-Ton gibt es nur unter Windows (Chrome/Edge ab 141); auf macOS/Linux nur Tab-Audio.

**Die Seite erklärt alles Schritt für Schritt** (in einfacher Sprache, mit nachgebautem Browser-Fenster, eigenen Hinweisen für Firefox/Safari/Handy
und einer Hilfe-Rubrik) und hat einen **Lautstärkeregler** (0–200 %, auch während der Übertragung verstellbar, mit Pegelanzeige und „Zu laut“-Warnung).
Der Regler wirkt zusätzlich zu `/music volume` der Gruppe.

**Der Teilende hört die Gruppe weiter – und niemand hört sich doppelt:** Beim Teilen des *ganzen* PC-Tons (Bildschirm/Systemton, Stereomix) würden
die Stimmen der Gruppe aus Minecraft mit aufgenommen und verzögert zurückkommen. Darum bietet die Seite nur **Browser-Tab** und **einzelnes Fenster**
(z. B. das iTunes-Fenster; nur Ton dieses Programms, Windows, Chrome/Edge ab 141) an. Bei „Gesamter Bildschirm“ gibt es keinen Ton-Haken, und der Server
lehnt den ganzen PC-Ton ab. Mit `webshare.whole-pc-audio` lässt sich das ändern: `block` (Standard), `mute` (erlaubt, aber der Teilende hört die anderen
im Voice Chat nicht, solange er so überträgt) oder `allow` (erlaubt, ohne Gegenmaßnahme). Firefox/Stereomix funktionieren nur mit `mute` oder `allow`.

**Piepton/Rückkopplung vermeiden:** Wer überträgt, bekommt den Live-Stream selbst nicht zurückgespielt (sonst würde sein PC ihn über den
Systemton wieder aufnehmen).

**Firefox** kann den Ton von Bildschirm/Tab technisch nicht teilen. Die Seite erkennt das und bietet unter „Firefox oder kein Ton?“ einen
zweiten Weg an: ein Audio-Eingabegerät übertragen, das den Windows-Sound enthält – z. B. das in Windows eingebaute **„Stereo Mix“**
(Soundeinstellungen → Aufnahme → Rechtsklick → „Deaktivierte Geräte anzeigen“ → aktivieren). Das geht auch in Chrome/Edge.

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
