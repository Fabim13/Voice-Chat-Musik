package de.voicechatmusik;

import com.sedmelluq.discord.lavaplayer.track.AudioTrack;

import java.nio.file.Path;

/** Ein abspielbarer Titel: lokale Datei oder ein von Lavaplayer aufgelöster Online-Titel. */
public record Track(String title, Path file, AudioTrack online) {

    public static Track ofFile(Path file) {
        return new Track(file.getFileName().toString(), file, null);
    }

    public static Track ofOnline(AudioTrack track) {
        String author = track.getInfo().author;
        String title = track.getInfo().title;
        boolean noAuthor = author == null || author.isBlank() || "Unknown artist".equalsIgnoreCase(author);
        return new Track(noAuthor ? title : author + " – " + title, null, track);
    }
}
