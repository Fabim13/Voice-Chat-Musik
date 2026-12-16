package de.voicechatmusik;

import java.net.URI;
import java.nio.file.Path;

/** Ein abspielbarer Titel: entweder eine lokale Datei oder ein http(s)-Link. */
public record Track(String title, Path file, URI url) {

    public static Track ofFile(Path file) {
        return new Track(file.getFileName().toString(), file, null);
    }

    public static Track ofUrl(URI url) {
        return new Track(url.toString(), null, url);
    }
}
