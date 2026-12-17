package de.voicechatmusik;

import com.sun.net.httpserver.HttpServer;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiochannel.AudioChannel;
import de.maxhenkel.voicechat.api.opus.OpusEncoder;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.ByteArrayInputStream;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Integrationstest der Sitzungslogik gegen eine simulierte Voice-Chat-API (kein echter Server nötig). */
class MusicSessionTest {

    /** Frames, die an einen (simulierten) Spieler gesendet wurden. */
    private final List<Integer> sentPeaks = new CopyOnWriteArrayList<>();
    private final AtomicInteger sent = new AtomicInteger();
    private final List<AtomicInteger> perChannel = new CopyOnWriteArrayList<>();
    private final AtomicInteger flushed = new AtomicInteger();
    private final AtomicInteger encoderClosed = new AtomicInteger();
    private final List<String> messages = new CopyOnWriteArrayList<>();
    private MusicSession session;
    private static LavaSupport lava;

    @BeforeAll
    static void setUpLava() {
        lava = new LavaSupport(null, java.util.logging.Logger.getLogger("test"));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.shutdown();
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T stub(Class<T> type, java.util.function.BiFunction<String, Object[], Object> handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            Object r = handler.apply(method.getName(), args == null ? new Object[0] : args);
            if (r == null && method.getReturnType().isPrimitive()) {
                return method.getReturnType() == boolean.class ? false : 0;
            }
            return r;
        });
    }

    private final short[][] lastSamples = new short[1][];

    private VoicechatServerApi fakeApi() {
        java.util.function.Supplier<de.maxhenkel.voicechat.api.audiochannel.StaticAudioChannel> channelFactory = () -> {
            AtomicInteger mine = new AtomicInteger();
            perChannel.add(mine);
            return stub(de.maxhenkel.voicechat.api.audiochannel.StaticAudioChannel.class, (m, a) -> {
            if (m.equals("send")) {
                mine.incrementAndGet();
                sent.incrementAndGet();
                sentPeaks.add((int) (long) lastPeak());
            } else if (m.equals("flush")) {
                flushed.incrementAndGet();
            }
            return null;
            });
        };
        OpusEncoder encoder = stub(OpusEncoder.class, (m, a) -> {
            if (m.equals("encode")) {
                lastSamples[0] = ((short[]) a[0]).clone();
                return new byte[]{1, 2, 3};
            }
            if (m.equals("close")) {
                encoderClosed.incrementAndGet();
            }
            return null;
        });
        return stub(VoicechatServerApi.class, (m, a) -> switch (m) {
            case "createEncoder" -> encoder;
            case "createStaticAudioChannel" -> channelFactory.get();
            default -> null;
        });
    }

    private long lastPeak() {
        short[] s = lastSamples[0];
        long peak = 0;
        if (s != null) {
            for (short v : s) {
                peak = Math.max(peak, Math.abs((int) v));
            }
        }
        return peak;
    }

    private MusicSession newSession(int volume) {
        session = new MusicSession((ids, msg) -> messages.add(msg.toString()), lava, fakeApi(),
                UUID.randomUUID(), "testgruppe", volume);
        session.start();
        UUID playerId = UUID.randomUUID();
        Player player = stub(Player.class, (m, a) -> m.equals("getUniqueId") ? playerId : null);
        session.addMember(player, stub(VoicechatConnection.class, (m, a) -> null));
        return session;
    }

    private static Path sine(Path dir, String name, double seconds, int rate, int channels) throws Exception {
        int frames = (int) (seconds * rate);
        byte[] pcm = new byte[frames * channels * 2];
        for (int i = 0; i < frames; i++) {
            short v = (short) (10000 * Math.sin(2 * Math.PI * 440 * i / rate));
            for (int c = 0; c < channels; c++) {
                int o = (i * channels + c) * 2;
                pcm[o] = (byte) v;
                pcm[o + 1] = (byte) (v >> 8);
            }
        }
        AudioFormat fmt = new AudioFormat(rate, 16, channels, true, false);
        Path f = dir.resolve(name);
        AudioSystem.write(new AudioInputStream(new ByteArrayInputStream(pcm), fmt, frames), AudioFileFormat.Type.WAVE, f.toFile());
        return f;
    }

    private static void waitUntil(java.util.function.BooleanSupplier c, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (!c.getAsBoolean() && System.currentTimeMillis() < end) {
            Thread.sleep(20);
        }
    }

    @Test
    void playsFileInRealtimeThenStops(@TempDir Path dir) throws Exception {
        newSession(100).enqueue(Track.ofFile(sine(dir, "a.wav", 2.0, 44100, 2)), 10);
        Thread.sleep(3500);
        // 2 s Audio = 100 Frames à 20 ms; Echtzeit-Takt, kein Vorlauf, kein Überlauf
        assertTrue(sent.get() >= 90 && sent.get() <= 110, "frames=" + sent.get());
        int after = sent.get();
        Thread.sleep(500);
        assertEquals(after, sent.get(), "nach Titelende darf nichts mehr gesendet werden");
        assertTrue(messages.stream().anyMatch(m -> m.contains("a.wav")), "Ansage fehlt: " + messages);
        assertTrue(sentPeaks.stream().anyMatch(p -> p > 5000), "Signal kommt nicht an");
    }

    @Test
    void skipPauseResume(@TempDir Path dir) throws Exception {
        MusicSession s = newSession(100);
        s.enqueue(Track.ofFile(sine(dir, "long.wav", 30, 48000, 1)), 10);
        waitUntil(() -> sent.get() > 10, 3000);
        s.setPaused(true);
        Thread.sleep(200);
        int paused = sent.get();
        Thread.sleep(500);
        assertEquals(paused, sent.get(), "pausiert: es darf nichts gesendet werden");
        s.setPaused(false);
        waitUntil(() -> sent.get() > paused + 10, 2000);
        assertTrue(sent.get() > paused + 10, "nach resume geht es weiter");

        s.enqueue(Track.ofFile(sine(dir, "next.wav", 1, 48000, 1)), 10);
        s.skip();
        waitUntil(() -> messages.stream().anyMatch(m -> m.contains("next.wav")), 3000);
        assertTrue(messages.stream().anyMatch(m -> m.contains("next.wav")), "skip springt zum nächsten: " + messages);
    }

    @Test
    void loopRepeatsTrack(@TempDir Path dir) throws Exception {
        MusicSession s = newSession(100);
        assertTrue(s.toggleLoop());
        s.enqueue(Track.ofFile(sine(dir, "short.wav", 0.5, 48000, 1)), 10);
        Thread.sleep(2200);
        assertTrue(sent.get() > 60, "mehrere Durchläufe erwartet, frames=" + sent.get());
    }

    @Test
    void volumeScalesSignal(@TempDir Path dir) throws Exception {
        MusicSession s = newSession(0);
        s.enqueue(Track.ofFile(sine(dir, "v.wav", 3, 48000, 1)), 10);
        waitUntil(() -> sent.get() > 20, 3000);
        assertEquals(0, sentPeaks.stream().mapToInt(i -> i).max().orElse(-1), "Lautstärke 0 = Stille");
        sentPeaks.clear();
        s.setVolumePercent(50);
        waitUntil(() -> sentPeaks.size() > 10, 2000);
        int peak = sentPeaks.stream().mapToInt(i -> i).max().orElse(0);
        assertTrue(peak > 4000 && peak < 6000, "50 % von 10000 erwartet, war " + peak);
    }

    @Test
    void noSendingWithoutMembers(@TempDir Path dir) throws Exception {
        MusicSession s = newSession(100);
        UUID only = s.memberIds().iterator().next();
        s.removeMember(only);
        s.enqueue(Track.ofFile(sine(dir, "x.wav", 1, 48000, 1)), 10);
        Thread.sleep(800);
        assertEquals(0, sent.get());
        assertEquals(1, flushed.get());
    }

    @Test
    void queueLimitAndShutdownCleanup(@TempDir Path dir) throws Exception {
        MusicSession s = newSession(100);
        Path f = sine(dir, "q.wav", 20, 48000, 1);
        for (int i = 0; i < 3; i++) {
            assertTrue(s.enqueue(Track.ofFile(f), 3) || i == 2);
        }
        assertFalse(s.enqueue(Track.ofFile(f), 2), "Warteschlange voll");
        s.shutdown();
        waitUntil(() -> encoderClosed.get() == 1, 2000);
        assertEquals(1, encoderClosed.get(), "Encoder muss geschlossen werden");
    }

    @Test
    void brokenFileReportsErrorAndContinues(@TempDir Path dir) throws Exception {
        MusicSession s = newSession(100);
        Path bad = dir.resolve("kaputt.mp3");
        Files.writeString(bad, "das ist keine audiodatei");
        s.enqueue(Track.ofFile(bad), 10);
        s.enqueue(Track.ofFile(sine(dir, "ok.wav", 1, 48000, 1)), 10);
        waitUntil(() -> sent.get() > 20, 4000);
        assertTrue(messages.stream().anyMatch(m -> m.contains("kaputt.mp3") && m.contains("konnte nicht geladen")), messages.toString());
        assertTrue(sent.get() > 20, "nach dem Fehler läuft der nächste Titel");
    }

    @Test
    void onlineLinkViaLavaplayer(@TempDir Path dir) throws Exception {
        Path wav = sine(dir, "net.wav", 2.0, 44100, 2);
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        byte[] body = Files.readAllBytes(wav);
        http.createContext("/net.wav", ex -> {
            ex.getResponseHeaders().add("Content-Type", "audio/wav");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        http.start();
        try {
            var tracks = lava.resolve("http://127.0.0.1:" + http.getAddress().getPort() + "/net.wav");
            assertEquals(1, tracks.size());
            MusicSession s = newSession(100);
            s.enqueue(Track.ofOnline(tracks.get(0)), 10);
            s.enqueue(Track.ofOnline(tracks.get(0)), 10); // derselbe Titel zweimal -> makeClone muss klappen
            Thread.sleep(5500);
            assertTrue(sent.get() >= 170 && sent.get() <= 215, "2 x 2 s erwartet, frames=" + sent.get());
            assertTrue(sentPeaks.stream().anyMatch(p -> p > 5000));
        } finally {
            http.stop(0);
        }
    }

    @Test
    void unknownLinkFailsCleanly() {
        Exception e = assertThrows(Exception.class, () -> lava.resolve("http://127.0.0.1:9/gibtsnicht.mp3"));
        assertNotNull(e.getMessage());
    }

    @Test
    void skipWhileIdleDoesNotSwallowNextTrack(@TempDir Path dir) throws Exception {
        MusicSession s = newSession(100);
        s.skip();
        s.stop();
        Thread.sleep(300);
        s.enqueue(Track.ofFile(sine(dir, "danach.wav", 1, 48000, 1)), 10);
        waitUntil(() -> sent.get() > 30, 3000);
        assertTrue(sent.get() > 30, "ein Skip im Leerlauf darf den nächsten Titel nicht verschlucken, frames=" + sent.get());
    }

    @Test
    void liveStreamInterruptsAndResumesQueue(@TempDir Path dir) throws Exception {
        MusicSession s = newSession(100);
        s.enqueue(Track.ofFile(sine(dir, "lang.wav", 20, 48000, 1)), 10);
        waitUntil(() -> sent.get() > 10, 3000);

        LiveStream live = new LiveStream("x".repeat(43), UUID.randomUUID(), "Streamer", UUID.randomUUID(), "G", s);
        Thread feeder = new Thread(() -> {
            try {
                byte[] block = new byte[9600]; // 100 ms eines Sinus (1 kHz Muster) in Echtzeit liefern
                for (int i = 0; i < block.length; i += 2) {
                    short v = (short) (20000 * Math.sin(2 * Math.PI * 1000 * (i / 2) / 48000.0));
                    block[i] = (byte) v;
                    block[i + 1] = (byte) (v >> 8);
                }
                for (int n = 0; n < 25 && !live.isEnded(); n++) {
                    live.push(block);
                    Thread.sleep(100);
                }
            } catch (InterruptedException ignored) {
            }
        });
        feeder.start();
        sentPeaks.clear();
        s.playNow(Track.ofLive(live));
        waitUntil(() -> messages.stream().anyMatch(m -> m.contains("Live: Streamer")), 3000);
        assertTrue(messages.stream().anyMatch(m -> m.contains("Live: Streamer")), "Ansage fehlt: " + messages);
        waitUntil(() -> sentPeaks.stream().anyMatch(p -> p > 15000), 3000);
        assertTrue(sentPeaks.stream().anyMatch(p -> p > 15000), "Live-Signal (Spitze ~20000) kommt an");

        s.skip(); // beendet die Live-Übertragung
        waitUntil(live::isEnded, 2000);
        assertTrue(live.isEnded(), "skip beendet den Livestream");
        feeder.interrupt();
        sentPeaks.clear();
        // danach läuft normal weiter: hier ist die Queue leer -> es kommt nichts mehr, aber die Sitzung lebt
        s.enqueue(Track.ofFile(sine(dir, "nachher.wav", 1, 48000, 1)), 10);
        waitUntil(() -> sentPeaks.size() > 20, 3000);
        assertTrue(sentPeaks.size() > 20, "Sitzung spielt nach dem Livestream weiter");
    }

    @Test
    void sharerDoesNotReceiveOwnLiveStream(@TempDir Path dir) throws Exception {
        MusicSession s = newSession(100);                 // Mitglied 1 = der Teilende
        UUID sharerId = s.memberIds().iterator().next();
        UUID listenerId = UUID.randomUUID();              // Mitglied 2 = Zuhörer
        s.addMember(stub(Player.class, (m, a) -> m.equals("getUniqueId") ? listenerId : null),
                stub(VoicechatConnection.class, (m, a) -> null));
        assertEquals(2, perChannel.size());

        LiveStream live = new LiveStream("y".repeat(43), sharerId, "Teiler", UUID.randomUUID(), "G", s);
        Thread feeder = new Thread(() -> {
            try {
                for (int n = 0; n < 30 && !live.isEnded(); n++) {
                    live.push(new byte[9600]);
                    Thread.sleep(100);
                }
            } catch (InterruptedException ignored) {
            }
        });
        feeder.start();
        s.playNow(Track.ofLive(live));
        waitUntil(() -> perChannel.get(1).get() > 20, 4000);
        feeder.interrupt();
        assertTrue(perChannel.get(1).get() > 20, "der Zuhörer bekommt die Übertragung, frames=" + perChannel.get(1).get());
        assertEquals(0, perChannel.get(0).get(), "der Teilende bekommt seine eigene Übertragung nicht zurück (Rückkopplung)");
    }
}
