package de.voicechatmusik;

import javazoom.spi.mpeg.sampled.convert.MpegFormatConversionProvider;
import javazoom.spi.mpeg.sampled.file.MpegAudioFileReader;
import javazoom.spi.vorbis.sampled.convert.VorbisFormatConversionProvider;
import javazoom.spi.vorbis.sampled.file.VorbisAudioFileReader;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLConnection;
import java.nio.file.Files;
import java.util.Locale;

/**
 * Öffnet einen {@link Track} und liefert PCM im Format, das Simple Voice Chat erwartet:
 * 48 kHz, mono, 16 Bit signed, little endian.
 * <p>
 * Die Decoder werden direkt instanziiert statt über den Java-SPI zu laufen, weil der SPI
 * den Plugin-ClassLoader nicht zuverlässig sieht.
 */
final class AudioSources {

    static final AudioFormat TARGET = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED, 48000f, 16, 1, 2, 48000f, false);

    private AudioSources() {
    }

    static AudioInputStream open(Track track) throws Exception {
        InputStream in;
        String name;
        if (track.file() != null) {
            in = new BufferedInputStream(Files.newInputStream(track.file()), 1 << 16);
            name = track.file().getFileName().toString();
        } else {
            URLConnection con = track.url().toURL().openConnection();
            con.setConnectTimeout(10_000);
            con.setReadTimeout(15_000);
            con.setRequestProperty("User-Agent", "VoiceChatMusik");
            in = new BufferedInputStream(con.getInputStream(), 1 << 18);
            name = track.url().getPath() == null ? "" : track.url().getPath();
        }
        String ext = extension(name);
        try {
            return decode(in, ext);
        } catch (Exception | Error e) {
            try {
                in.close();
            } catch (IOException ignored) {
            }
            throw e;
        }
    }

    private static AudioInputStream decode(InputStream in, String ext) throws Exception {
        boolean mp3 = ext.equals("mp3") || ext.isEmpty();
        boolean ogg = ext.equals("ogg") || ext.equals("oga");

        AudioInputStream raw;
        if (mp3) {
            raw = new MpegAudioFileReader().getAudioInputStream(in);
        } else if (ogg) {
            raw = new VorbisAudioFileReader().getAudioInputStream(in);
        } else {
            raw = AudioSystem.getAudioInputStream(in);
        }

        AudioFormat base = raw.getFormat();
        boolean isPcm16 = base.getEncoding() == AudioFormat.Encoding.PCM_SIGNED
                && base.getSampleSizeInBits() == 16 && !base.isBigEndian();
        if (!isPcm16) {
            AudioFormat pcm = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED, base.getSampleRate(), 16,
                    base.getChannels(), base.getChannels() * 2, base.getSampleRate(), false);
            if (mp3) {
                raw = new MpegFormatConversionProvider().getAudioInputStream(pcm, raw);
            } else if (ogg) {
                raw = new VorbisFormatConversionProvider().getAudioInputStream(pcm, raw);
            } else {
                raw = AudioSystem.getAudioInputStream(pcm, raw);
            }
        }

        AudioFormat now = raw.getFormat();
        if (now.getSampleRate() != TARGET.getSampleRate() || now.getChannels() != TARGET.getChannels()) {
            raw = AudioSystem.getAudioInputStream(TARGET, raw);
        }
        return raw;
    }

    static String extension(String name) {
        int q = name.indexOf('?');
        if (q >= 0) {
            name = name.substring(0, q);
        }
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    static boolean isSupportedFile(String name) {
        return switch (extension(name)) {
            case "mp3", "ogg", "oga", "wav", "aif", "aiff", "au" -> true;
            default -> false;
        };
    }
}
