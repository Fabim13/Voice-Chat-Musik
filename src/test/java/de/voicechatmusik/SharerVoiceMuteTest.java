package de.voicechatmusik;

import de.maxhenkel.voicechat.api.ServerPlayer;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.events.EntitySoundPacketEvent;
import de.maxhenkel.voicechat.api.events.LocationalSoundPacketEvent;
import de.maxhenkel.voicechat.api.events.SoundPacketEvent;
import de.maxhenkel.voicechat.api.events.StaticSoundPacketEvent;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class SharerVoiceMuteTest {

    private static LiveStream stream(UUID player, boolean system) {
        LiveStream s = new LiveStream("t".repeat(43), player, "P", UUID.randomUUID(), "G", null);
        s.setSystemAudio(system);
        s.push(new byte[9600]);   // frisch gesendet = aktiv
        return s;
    }

    @SuppressWarnings("unchecked")
    private static <T> T stub(Class<T> type, BiFunction<String, Object[], Object> h) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, m, a) -> {
            Object r = h.apply(m.getName(), a == null ? new Object[0] : a);
            if (r == null && m.getReturnType().isPrimitive()) {
                return m.getReturnType() == boolean.class ? false : 0;
            }
            return r;
        });
    }

    /** Simuliertes Sprachpaket-Ereignis für einen Empfänger. */
    private static <E extends SoundPacketEvent<?>> E event(Class<E> type, String source, UUID receiver, AtomicBoolean cancelled) {
        ServerPlayer player = stub(ServerPlayer.class, (m, a) -> m.equals("getUuid") ? receiver : null);
        VoicechatConnection conn = stub(VoicechatConnection.class, (m, a) -> m.equals("getPlayer") ? player : null);
        return stub(type, (m, a) -> switch (m) {
            case "getSource" -> source;
            case "getReceiverConnection" -> conn;
            case "cancel" -> { cancelled.set(true); yield true; }
            case "isCancelled" -> cancelled.get();
            default -> null;
        });
    }

    @Test
    void mutesVoicesOnlyForSharerOfWholePcSound() {
        UUID sharer = UUID.randomUUID(), other = UUID.randomUUID();
        SharerVoiceMute mute = new SharerVoiceMute();
        mute.register(stream(sharer, true));

        assertTrue(mute.shouldMute(sharer));
        assertFalse(mute.shouldMute(other), "andere Spieler hören weiter alles");
    }

    @Test
    void browserTabSharingMutesNobody() {
        UUID sharer = UUID.randomUUID();
        SharerVoiceMute mute = new SharerVoiceMute();
        mute.register(stream(sharer, false));
        assertFalse(mute.shouldMute(sharer), "bei einem Tab sind keine Stimmen im Ton: nichts stummschalten");
    }

    @Test
    void cancelsGroupAndProximityVoicesButKeepsPluginAudio() {
        UUID sharer = UUID.randomUUID(), other = UUID.randomUUID();
        SharerVoiceMute mute = new SharerVoiceMute();
        mute.register(stream(sharer, true));

        for (String source : new String[]{SoundPacketEvent.SOURCE_GROUP, SoundPacketEvent.SOURCE_PROXIMITY, SoundPacketEvent.SOURCE_SPECTATOR}) {
            AtomicBoolean c1 = new AtomicBoolean(), c2 = new AtomicBoolean(), c3 = new AtomicBoolean();
            mute.filter(event(StaticSoundPacketEvent.class, source, sharer, c1));
            mute.filter(event(EntitySoundPacketEvent.class, source, sharer, c2));
            mute.filter(event(LocationalSoundPacketEvent.class, source, sharer, c3));
            assertTrue(c1.get() && c2.get() && c3.get(), "Stimmen (" + source + ") für den Teilenden werden abgebrochen");
        }
        AtomicBoolean music = new AtomicBoolean();
        mute.filter(event(StaticSoundPacketEvent.class, SoundPacketEvent.SOURCE_PLUGIN, sharer, music));
        assertFalse(music.get(), "Plugin-Audio (unsere Musik) wird nie abgebrochen");

        AtomicBoolean forOther = new AtomicBoolean();
        mute.filter(event(StaticSoundPacketEvent.class, SoundPacketEvent.SOURCE_GROUP, other, forOther));
        assertFalse(forOther.get(), "andere Empfänger sind nicht betroffen");
    }

    @Test
    void unmutesWhenStreamEndsAndReportsIt() {
        UUID sharer = UUID.randomUUID();
        SharerVoiceMute mute = new SharerVoiceMute();
        LiveStream s = stream(sharer, true);
        mute.register(s);
        assertTrue(mute.removeFinished().isEmpty(), "laufende Übertragung wird nicht gemeldet");

        s.end();
        assertFalse(mute.shouldMute(sharer), "nach dem Ende hört der Spieler sofort wieder alles");
        assertEquals(1, mute.removeFinished().size(), "Ende wird einmal gemeldet, damit der Spieler informiert werden kann");
        assertTrue(mute.removeFinished().isEmpty());
    }

    @Test
    void deadBrowserNeverLeavesPlayerDeaf() throws Exception {
        UUID sharer = UUID.randomUUID();
        SharerVoiceMute mute = new SharerVoiceMute(200);   // „veraltet“ nach 200 ms ohne Daten
        mute.register(stream(sharer, true));
        assertTrue(mute.shouldMute(sharer));
        Thread.sleep(350);
        assertFalse(mute.shouldMute(sharer), "Browser sendet nichts mehr -> Stummschaltung endet von selbst");
    }

    @Test
    void canBeSwitchedOffInConfig() {
        UUID sharer = UUID.randomUUID();
        SharerVoiceMute mute = new SharerVoiceMute();
        mute.register(stream(sharer, true));
        mute.setEnabled(false);
        assertFalse(mute.shouldMute(sharer));
        AtomicBoolean c = new AtomicBoolean();
        mute.filter(event(StaticSoundPacketEvent.class, SoundPacketEvent.SOURCE_GROUP, sharer, c));
        assertFalse(c.get());
    }
}
