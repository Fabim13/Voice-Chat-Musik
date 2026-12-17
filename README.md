# VoiceChatMusik

Paper-Plugin, mit dem eine **Simple-Voice-Chat-Gruppe** gemeinsam Musik hört.
Alle Mitglieder der Gruppe bekommen denselben Stream (synchron, nicht positionsabhängig).
Im Voice-Chat-Menü gibt es eine eigene Lautstärke-Kategorie **„Musik"**.

## Voraussetzungen
- Paper 1.21.x, Java 21
- [Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat) (Server **und** Clients)

## Installation
1. `mvn package` → `target/VoiceChatMusik-1.0.0.jar` nach `plugins/`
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
- `voicechatmusik.share` (Standard: alle) – `/music share` (nur wenn `webshare.enabled: true`)
- `voicechatmusik.admin` (Standard: OP) – `/music reload` und `/music selftest`
- `voicechatmusik.url` (Standard: OP) – Links und `ytsearch:`/`scsearch:` nutzen (YouTube, SoundCloud, Bandcamp, Vimeo, direkte Audio-Links). Playlist-Links reihen alle Titel ein (bis `max-queue-size`); ein Link mit `&list=` plus gewähltem Video (`watch?v=…&list=…`) spielt nur dieses Video.

Wenn die letzte Person die Gruppe verlässt, endet die Sitzung automatisch.

## Windows-Sound live teilen (`/music share`)
Ohne Zusatzprogramm: Der Spieler gibt `/music share` ein und bekommt einen persönlichen Link. Auf der Seite
klickt er „Ton teilen“, wählt in Chrome/Edge **Gesamter Bildschirm** (+ „Systemaudio teilen“ = kompletter Windows-Sound)
oder einen **Chrome-Tab** (+ „Tab-Audio teilen“). Der Browser schickt den Ton an den Server, das Plugin spielt ihn live
an die Voice-Chat-Gruppe (unterbricht den laufenden Titel; danach geht die Warteschlange weiter). `/music skip|stop` oder
„Beenden“ auf der Seite beendet die Übertragung. Verzögerung etwa 0,5 s.

Einrichtung (einmalig, standardmäßig **aus**):
1. `config.yml`: `webshare.enabled: true`, Port freigeben (Standard `8780`/TCP).
2. **HTTPS ist Pflicht**, weil Browser das Teilen von Ton nur über https erlauben. Zwei Wege:
   - Reverse-Proxy mit TLS davor (z. B. Caddy: `musik.example.com { reverse_proxy localhost:8780 }`) und `webshare.public-url: "https://musik.example.com"` setzen.
   - Oder eingebautes TLS: Zertifikat nach PKCS12 umwandeln
     (`openssl pkcs12 -export -in fullchain.pem -inkey privkey.pem -out share.p12 -name share`), die Datei in den Plugin-Ordner legen,
     `webshare.ssl-keystore: share.p12` und `webshare.ssl-keystore-password` setzen, `public-url` auf die https-Adresse.
3. Server neu starten (Webserver wird beim Start gestartet).

Sicherheit: Der Link enthält ein zufälliges 256-Bit-Token, ist an Spieler **und** Gruppe gebunden, gilt 10 Minuten ungenutzt,
wird beim nächsten `/music share` ersetzt und endet, wenn der Spieler die Gruppe verlässt. Wer den Link hat, kann in diese Gruppe
übertragen – nicht weitergeben. Systemaudio-Freigabe gibt es nur unter Windows (Chrome/Edge); auf macOS/Linux nur Tab-Audio.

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
