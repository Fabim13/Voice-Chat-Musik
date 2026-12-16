package de.voicechatmusik;

import java.nio.file.Path;

/** Ein abspielbarer Titel: lokale Datei oder Lavaplayer-Bezeichner (Link bzw. ytsearch:/scsearch:). */
public record Track(String title, Path file, String identifier) {

    public static Track ofFile(Path file) {
        return new Track(file.getFileName().toString(), file, null);
    }

    public static Track ofIdentifier(String identifier) {
        return new Track(identifier, null, identifier);
    }
}
