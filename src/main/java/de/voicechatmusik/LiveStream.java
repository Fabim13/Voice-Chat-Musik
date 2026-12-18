package de.voicechatmusik;

import java.util.UUID;

/**
 * Eine Live-Übertragung aus dem Browser eines Spielers (z. B. Windows-Systemsound).
 * Der Webserver schreibt PCM (48 kHz, mono, 16 Bit LE) hinein, die Musik-Sitzung liest 20-ms-Frames heraus.
 * Ein kleiner Jitter-Puffer gleicht Netzwerkschwankungen aus und hält die Verzögerung niedrig.
 */
final class LiveStream {

    private static final int FRAME_BYTES = 1920;                 // 20 ms
    private static final int RING_BYTES = 48000 * 2 * 3;         // 3 s Kapazität
    private static final int PREBUFFER_BYTES = 48000 * 2 / 5;    // 200 ms sammeln, bevor es losgeht
    private static final int MAX_LATENCY_BYTES = 48000 * 2 * 4 / 5; // > 800 ms Rückstand -> aufholen
    private static final int TARGET_LATENCY_BYTES = 48000 * 2 * 3 / 10; // ... auf 300 ms
    private static final long IDLE_TIMEOUT_NANOS = 5_000_000_000L;

    private final String token;
    private final UUID playerId;
    private final String playerName;
    private final UUID groupId;
    private final String groupName;
    private final MusicSession session;
    private final long createdNanos = System.nanoTime();

    private final byte[] ring = new byte[RING_BYTES];
    private int head;
    private int size;
    private boolean primed;
    private long lastDataNanos;
    private boolean connected;
    private volatile boolean systemAudio = true;                 // true = ganzer PC-Ton/Gerät (kann Stimmen enthalten), false = nur ein Browser-Tab
    private boolean ended;
    private long droppedBytes;
    private long nextSeq = 0;                                    // nächster erwarteter Block (die Seite zählt ab 0)
    private final java.util.TreeMap<Long, byte[]> pending = new java.util.TreeMap<>();
    private static final int MAX_PENDING = 8;                    // so viele Lücken-Blöcke abwarten, dann Lücke überspringen

    LiveStream(String token, UUID playerId, String playerName, UUID groupId, String groupName, MusicSession session) {
        this.token = token;
        this.playerId = playerId;
        this.playerName = playerName;
        this.groupId = groupId;
        this.groupName = groupName;
        this.session = session;
    }

    String token() {
        return token;
    }

    UUID playerId() {
        return playerId;
    }

    String playerName() {
        return playerName;
    }

    UUID groupId() {
        return groupId;
    }

    String groupName() {
        return groupName;
    }

    MusicSession session() {
        return session;
    }

    long ageNanos() {
        return System.nanoTime() - createdNanos;
    }

    boolean systemAudio() {
        return systemAudio;
    }

    void setSystemAudio(boolean systemAudio) {
        this.systemAudio = systemAudio;
    }

    synchronized boolean isEnded() {
        return ended;
    }

    synchronized boolean isConnected() {
        return connected;
    }

    /** True nur für den allerersten Aufruf (dann wird die Übertragung in die Sitzung geschaltet). */
    synchronized boolean markConnected() {
        if (connected || ended) {
            return false;
        }
        connected = true;
        return true;
    }

    synchronized long millisSinceData() {
        return lastDataNanos == 0 ? Long.MAX_VALUE : (System.nanoTime() - lastDataNanos) / 1_000_000L;
    }

    synchronized void end() {
        ended = true;
    }

    synchronized long droppedBytes() {
        return droppedBytes;
    }

    synchronized int bufferedBytes() {
        return size;
    }

    /**
     * Nimmt einen nummerierten Block entgegen. Der Browser sendet mehrere Blöcke parallel, deshalb können sie
     * vertauscht ankommen; hier werden sie in die richtige Reihenfolge gebracht. Verspätete Blöcke einer
     * übersprungenen Lücke werden verworfen.
     */
    synchronized void push(long seq, byte[] data) {
        if (ended) {
            return;
        }
        if (seq < nextSeq) {
            return; // zu spät (Lücke wurde schon übersprungen)
        }
        pending.put(seq, data);
        while (!pending.isEmpty()) {
            byte[] next = pending.remove(nextSeq);
            if (next != null) {
                push(next);
                nextSeq++;
            } else if (pending.size() > MAX_PENDING) {
                nextSeq = pending.firstKey(); // Block ging verloren: weitermachen statt ewig zu warten
            } else {
                break;
            }
        }
    }

    /** Schreibt PCM in den Puffer; bei Überlauf werden die ältesten Daten verworfen (geringe Latenz vor Vollständigkeit). */
    synchronized void push(byte[] data) {
        if (ended) {
            return;
        }
        int off = 0;
        int len = data.length & ~1;
        if (len > ring.length) {
            off = len - ring.length;
            droppedBytes += off;
            len = ring.length;
        }
        int overflow = size + len - ring.length;
        if (overflow > 0) {
            head = (head + overflow) % ring.length;
            size -= overflow;
            droppedBytes += overflow;
        }
        int tail = (head + size) % ring.length;
        int first = Math.min(len, ring.length - tail);
        System.arraycopy(data, off, ring, tail, first);
        System.arraycopy(data, off + first, ring, 0, len - first);
        size += len;
        lastDataNanos = System.nanoTime();
    }

    private void drop(int bytes) {
        bytes &= ~1;
        head = (head + bytes) % ring.length;
        size -= bytes;
        droppedBytes += bytes;
    }

    /** Nächster Frame für die Sitzung; {@link AudioSource#EMPTY} = noch nichts bereit; null = Übertragung beendet. */
    synchronized byte[] nextFrame() {
        if (ended) {
            return null;
        }
        if (lastDataNanos != 0 && System.nanoTime() - lastDataNanos > IDLE_TIMEOUT_NANOS) {
            ended = true; // Browser hat aufgehört zu senden (Tab zu, Verbindung weg)
            return null;
        }
        if (!primed) {
            if (size < PREBUFFER_BYTES) {
                return AudioSource.EMPTY;
            }
            primed = true;
        }
        if (size > MAX_LATENCY_BYTES) {
            drop(size - TARGET_LATENCY_BYTES);
        }
        if (size < FRAME_BYTES) {
            primed = false; // Unterlauf: erst wieder auffüllen
            return AudioSource.EMPTY;
        }
        byte[] frame = new byte[FRAME_BYTES];
        int first = Math.min(FRAME_BYTES, ring.length - head);
        System.arraycopy(ring, head, frame, 0, first);
        System.arraycopy(ring, 0, frame, first, FRAME_BYTES - first);
        head = (head + FRAME_BYTES) % ring.length;
        size -= FRAME_BYTES;
        return frame;
    }

    AudioSource source() {
        return new AudioSource() {
            @Override
            public byte[] nextFrame() {
                return LiveStream.this.nextFrame();
            }

            @Override
            public String title() {
                return "Live: " + playerName;
            }

            @Override
            public void close() {
                end();
            }
        };
    }
}
