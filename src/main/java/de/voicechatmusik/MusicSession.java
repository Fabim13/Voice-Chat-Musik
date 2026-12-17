package de.voicechatmusik;

import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiochannel.AudioChannel;
import de.maxhenkel.voicechat.api.opus.OpusEncoder;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.locks.LockSupport;

/**
 * Eine laufende Musik-Sitzung für genau eine Voice-Chat-Gruppe.
 * Ein eigener Thread dekodiert im 20-ms-Takt einen Frame, kodiert ihn mit Opus
 * und sendet ihn an alle Mitglieder der Gruppe (alle hören dieselbe Stelle).
 */
final class MusicSession implements Runnable {

    private static final int FRAME_SAMPLES = 960;            // 20 ms bei 48 kHz
    private static final int FRAME_BYTES = FRAME_SAMPLES * 2; // 16 Bit mono
    private static final long FRAME_NANOS = 20_000_000L;

    private final java.util.function.BiConsumer<java.util.Collection<UUID>, Component> notifier;
    private final LavaSupport lava;
    private final VoicechatServerApi api;
    private final UUID groupId;
    private final String groupName;
    private final Thread thread;
    private final OpusEncoder encoder;

    private final LinkedBlockingDeque<Track> queue = new LinkedBlockingDeque<>();
    private final Map<UUID, AudioChannel> channels = new ConcurrentHashMap<>();
    private final Map<UUID, VoicechatConnection> connections = new ConcurrentHashMap<>();

    private volatile Track current;
    private volatile AudioSource source;
    private volatile String currentTitle;
    private volatile boolean running = true;
    private volatile boolean paused;
    private volatile boolean loop;
    private volatile boolean skipRequested;
    private volatile float volume;

    MusicSession(java.util.function.BiConsumer<java.util.Collection<UUID>, Component> notifier, LavaSupport lava, VoicechatServerApi api, UUID groupId, String groupName, int volumePercent) {
        this.notifier = notifier;
        this.lava = lava;
        this.api = api;
        this.groupId = groupId;
        this.groupName = groupName;
        this.volume = volumePercent / 100f;
        this.encoder = api.createEncoder();
        this.thread = new Thread(this, "VoiceChatMusik-" + groupName);
        this.thread.setDaemon(true);
    }

    void start() {
        thread.start();
    }

    UUID groupId() {
        return groupId;
    }

    String groupName() {
        return groupName;
    }

    // ---------- Steuerung (Hauptthread) ----------

    boolean enqueue(Track track, int maxSize) {
        if (queue.size() >= maxSize) {
            return false;
        }
        queue.addLast(track);
        return true;
    }

    void skip() {
        if (source != null) {
            skipRequested = true;
        }
    }

    /** Spielt den Titel sofort (z. B. Live-Übertragung); der laufende Titel wird übersprungen, die Warteschlange bleibt. */
    void playNow(Track track) {
        queue.addFirst(track);
        paused = false;
        if (source != null) {
            skipRequested = true;
        }
    }

    boolean isRunning() {
        return running;
    }

    void stop() {
        queue.clear();
        loop = false;
        if (source != null) {
            skipRequested = true;
        }
    }

    void setPaused(boolean paused) {
        this.paused = paused;
    }

    boolean isPaused() {
        return paused;
    }

    boolean toggleLoop() {
        loop = !loop;
        return loop;
    }

    void setVolumePercent(int percent) {
        this.volume = percent / 100f;
    }

    int volumePercent() {
        return Math.round(volume * 100f);
    }

    Track current() {
        return current;
    }

    String currentTitle() {
        String t = currentTitle;
        return t != null ? t : current != null ? current.title() : null;
    }

    List<Track> queued() {
        return new ArrayList<>(queue);
    }

    /** Legt für den Spieler einen Audiokanal an, falls er noch keinen hat. */
    void addMember(Player player, VoicechatConnection connection) {
        UUID id = player.getUniqueId();
        VoicechatConnection old = connections.get(id);
        if (old != null && old != connection) {
            removeMember(id); // Voice-Chat-Verbindung wurde neu aufgebaut -> neuen Kanal anlegen
        }
        channels.computeIfAbsent(id, key -> {
            AudioChannel channel = api.createStaticAudioChannel(
                    UUID.randomUUID(), api.fromServerLevel(player.getWorld()), connection);
            if (channel != null) {
                channel.setCategory(MusikVoicechatPlugin.CATEGORY_ID);
                connections.put(key, connection);
            }
            return channel;
        });
    }

    void removeMember(UUID playerId) {
        connections.remove(playerId);
        AudioChannel channel = channels.remove(playerId);
        if (channel != null) {
            channel.flush();
        }
    }

    Set<UUID> memberIds() {
        return channels.keySet();
    }

    void shutdown() {
        running = false;
        thread.interrupt();
    }

    // ---------- Audio-Thread ----------

    @Override
    public void run() {
        short[] samples = new short[FRAME_SAMPLES];
        long next = System.nanoTime();

        try {
            while (running) {
                if (source == null && !openNext()) {
                    sleepMillis(100);
                    next = System.nanoTime();
                    continue;
                }
                if (paused) {
                    sleepMillis(50);
                    next = System.nanoTime();
                    continue;
                }
                if (skipRequested) {
                    skipRequested = false;
                    closeSource();
                    current = null;
                    continue;
                }

                byte[] frame;
                try {
                    frame = source.nextFrame();
                } catch (Exception e) {
                    notifyMembers(Component.text("Fehler bei „" + currentTitle() + "“: " + e.getMessage(),
                            NamedTextColor.RED));
                    closeSource();
                    current = null;
                    continue;
                }
                if (currentTitle == null) {
                    currentTitle = source.title();
                }
                if (frame == null) {
                    Track finished = current;
                    closeSource();
                    current = null;
                    if (loop && finished != null && finished.live() == null) {
                        queue.addLast(finished);
                    }
                    continue;
                }

                if (frame.length >= 2) {
                    int n = Math.min(FRAME_SAMPLES, frame.length / 2);
                    ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples, 0, n);
                    java.util.Arrays.fill(samples, n, FRAME_SAMPLES, (short) 0);
                    float vol = volume;
                    if (vol != 1f) {
                        for (int i = 0; i < samples.length; i++) {
                            int v = Math.round(samples[i] * vol);
                            samples[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, v));
                        }
                    }
                    if (!channels.isEmpty()) {
                        byte[] opus = encoder.encode(samples);
                        // Wer live überträgt, bekommt den Stream nicht zurück: sein PC würde ihn sonst wieder
                        // aufnehmen (Systemton) und erneut senden -> Rückkopplung (Piepton).
                        Track now = current;
                        UUID sharer = now != null && now.live() != null ? now.live().playerId() : null;
                        for (Map.Entry<UUID, AudioChannel> entry : channels.entrySet()) {
                            if (!entry.getKey().equals(sharer)) {
                                entry.getValue().send(opus);
                            }
                        }
                    }
                }
                next += FRAME_NANOS;
                long wait = next - System.nanoTime();
                if (wait > 0) {
                    LockSupport.parkNanos(wait);
                } else if (wait < -200_000_000L) {
                    next = System.nanoTime(); // zu weit hinten (z. B. Netzwerk-Hänger): neu synchronisieren
                }
            }
        } finally {
            closeSource();
            encoder.close();
            for (AudioChannel channel : channels.values()) {
                channel.flush();
            }
            channels.clear();
        }
    }

    private boolean openNext() {
        Track track = queue.pollFirst();
        if (track == null) {
            current = null;
            return false;
        }
        current = track;
        currentTitle = null;
        skipRequested = false; // ein altes Skip darf den neuen Titel nicht treffen
        try {
            source = track.live() != null ? track.live().source()
                    : track.file() != null ? AudioSources.openFile(track) : lava.open(track.online());
            currentTitle = source.title();
            notifyMembers(Component.text("♪ Spielt jetzt: ", NamedTextColor.GREEN)
                    .append(Component.text(currentTitle(), NamedTextColor.WHITE)));
            return true;
        } catch (Exception e) {
            current = null;
            notifyMembers(Component.text("„" + track.title() + "“ konnte nicht geladen werden: "
                    + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()),
                    NamedTextColor.RED));
            return false;
        }
    }

    private void closeSource() {
        AudioSource s = source;
        source = null;
        currentTitle = null;
        if (s != null) {
            s.close();
        }
    }

    private void notifyMembers(Component message) {
        notifier.accept(new ArrayList<>(channels.keySet()), message);
    }

    private static void sleepMillis(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            // wird über running geprüft
        }
    }
}
