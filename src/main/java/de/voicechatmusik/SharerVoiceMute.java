package de.voicechatmusik;

import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.events.SoundPacketEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Verhindert doppelte Stimmen: Wer den ganzen PC-Ton (Systemton, Stereomix) teilt, nimmt mit dem Ton auch die Stimmen der
 * Gruppe auf, die er in Minecraft hört. Sie kämen verzögert zurück, und alle würden sich doppelt hören.
 * Deshalb bekommt der Teilende, solange er so überträgt, keine Stimmen anderer Spieler (Gruppe und Nähe) zugestellt.
 * Beim Teilen nur eines Browser-Tabs ist das nicht nötig und es wird nichts stummgeschaltet.
 */
final class SharerVoiceMute {

    private final Map<UUID, LiveStream> sharers = new ConcurrentHashMap<>();
    private final long staleMillis;
    private volatile boolean enabled = true;

    SharerVoiceMute() {
        this(10_000);
    }

    SharerVoiceMute(long staleMillis) {
        this.staleMillis = staleMillis;
    }

    void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    boolean isEnabled() {
        return enabled;
    }

    void register(LiveStream stream) {
        if (stream.systemAudio()) {
            sharers.put(stream.playerId(), stream);
        }
    }

    /** Läuft pro Sprachpaket und Empfänger – muss billig sein. */
    boolean shouldMute(UUID receiver) {
        if (!enabled) {
            return false;
        }
        LiveStream s = sharers.get(receiver);
        return s != null && isActive(s);
    }

    private boolean isActive(LiveStream s) {
        // Sicherheitsnetz: eine tote Übertragung (Browser weg) darf den Spieler nicht dauerhaft taub lassen
        return !s.isEnded() && s.millisSinceData() < staleMillis;
    }

    /** Entfernt beendete Übertragungen und liefert sie zurück (damit der Spieler informiert werden kann). */
    List<LiveStream> removeFinished() {
        List<LiveStream> done = new ArrayList<>();
        sharers.values().removeIf(s -> {
            if (!isActive(s)) {
                done.add(s);
                return true;
            }
            return false;
        });
        return done;
    }

    void clear() {
        sharers.clear();
    }

    /** Ereignis-Filter: bricht fremde Stimmen (Gruppe/Nähe/Zuschauer) für den Teilenden ab; Plugin-Audio (unsere Musik) bleibt. */
    void filter(SoundPacketEvent<?> event) {
        if (SoundPacketEvent.SOURCE_PLUGIN.equals(event.getSource())) {
            return;
        }
        VoicechatConnection receiver = event.getReceiverConnection();
        if (receiver == null || receiver.getPlayer() == null) {
            return;
        }
        if (shouldMute(receiver.getPlayer().getUuid())) {
            event.cancel();
        }
    }
}
