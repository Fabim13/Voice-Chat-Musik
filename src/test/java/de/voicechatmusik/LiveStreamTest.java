package de.voicechatmusik;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LiveStreamTest {

    private static LiveStream stream() {
        return new LiveStream("t".repeat(43), UUID.randomUUID(), "Spieler", UUID.randomUUID(), "Gruppe", null);
    }

    private static byte[] pcm(int millis, int fill) {
        byte[] b = new byte[48 * 2 * millis];
        java.util.Arrays.fill(b, (byte) fill);
        return b;
    }

    @Test
    void waitsForPrebufferThenDeliversFrames() {
        LiveStream s = stream();
        s.push(pcm(100, 1));
        assertSame(AudioSource.EMPTY, s.nextFrame(), "unter 200 ms wird noch gesammelt");
        s.push(pcm(120, 1));
        byte[] f = s.nextFrame();
        assertNotNull(f);
        assertEquals(1920, f.length);
    }

    @Test
    void underrunRebuffersInsteadOfStuttering() {
        LiveStream s = stream();
        s.push(pcm(220, 2));
        int frames = 0;
        byte[] f;
        while ((f = s.nextFrame()) != null && f != AudioSource.EMPTY) {
            frames++;
        }
        assertEquals(11, frames, "220 ms = 11 Frames");
        s.push(pcm(60, 2));
        assertSame(AudioSource.EMPTY, s.nextFrame(), "nach Unterlauf erst wieder auf 200 ms auffüllen");
    }

    @Test
    void keepsOrderAcrossRingWrapAround() {
        LiveStream s = stream();
        // fortlaufender Zähler als Nutzdaten; weit über die Ringgröße (3 s) hinaus schieben und lesen
        int written = 0, read = 0;
        for (int round = 0; round < 400; round++) {
            byte[] chunk = new byte[4800];
            for (int i = 0; i < chunk.length; i += 2) {
                int v = written++ & 0x7FFF;
                chunk[i] = (byte) v;
                chunk[i + 1] = (byte) (v >> 8);
            }
            s.push(chunk);
            byte[] f;
            while ((f = s.nextFrame()) != null && f != AudioSource.EMPTY) {
                for (int i = 0; i < f.length; i += 2) {
                    int v = (f[i] & 0xFF) | ((f[i + 1] & 0xFF) << 8);
                    assertEquals(read++ & 0x7FFF, v, "Reihenfolge verletzt bei Sample " + read);
                }
            }
        }
        assertTrue(read > 100_000);
        assertEquals(0, s.droppedBytes(), "bei Echtzeit-Zufuhr darf nichts verworfen werden");
    }

    @Test
    void catchesUpWhenBufferGrowsTooLarge() {
        LiveStream s = stream();
        s.push(pcm(2000, 3)); // 2 s Rückstand (z. B. Browser-Tab war eingefroren)
        assertNotNull(s.nextFrame());
        assertTrue(s.bufferedBytes() <= 48000 * 2 * 3 / 10, "auf ca. 300 ms zurückgeholt, war " + s.bufferedBytes());
        assertTrue(s.droppedBytes() > 0);
    }

    @Test
    void endStopsDelivery() {
        LiveStream s = stream();
        s.push(pcm(300, 1));
        s.end();
        assertNull(s.nextFrame());
        s.push(pcm(300, 1));
        assertEquals(0, s.droppedBytes());
    }

    @Test
    void endsAfterBrowserStopsSending() throws Exception {
        LiveStream s = stream();
        s.push(pcm(300, 1));
        while (s.nextFrame() != AudioSource.EMPTY) {
            // leer lesen
        }
        Thread.sleep(5300);
        assertNull(s.nextFrame(), "5 s ohne Daten = Übertragung beendet");
        assertTrue(s.isEnded());
    }

    @Test
    void connectedMarkerFiresOnce() {
        LiveStream s = stream();
        assertTrue(s.markConnected());
        assertFalse(s.markConnected());
    }
}
