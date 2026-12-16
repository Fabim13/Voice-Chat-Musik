package de.voicechatmusik;

import javax.sound.sampled.AudioInputStream;
import java.io.IOException;
import java.util.Arrays;

/** Lokale Datei (mp3/ogg/wav/aiff/au) über javax.sound. */
final class PcmSource implements AudioSource {

    static final int FRAME_BYTES = 1920;

    private final AudioInputStream stream;

    PcmSource(AudioInputStream stream) {
        this.stream = stream;
    }

    @Override
    public byte[] nextFrame() throws IOException {
        byte[] buf = new byte[FRAME_BYTES];
        int read = stream.readNBytes(buf, 0, FRAME_BYTES);
        if (read <= 0) {
            return null;
        }
        if (read < FRAME_BYTES) {
            Arrays.fill(buf, read, FRAME_BYTES, (byte) 0);
        }
        return buf;
    }

    @Override
    public void close() {
        try {
            stream.close();
        } catch (IOException ignored) {
        }
    }
}
