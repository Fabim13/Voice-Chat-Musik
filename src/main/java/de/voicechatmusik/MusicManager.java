package de.voicechatmusik;

import de.maxhenkel.voicechat.api.Group;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import org.bukkit.entity.Player;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Verwaltet die Musik-Sitzungen (eine pro Voice-Chat-Gruppe) und hält die Mitglieder aktuell. */
final class MusicManager {

    private final MusikPlugin plugin;
    private final Map<UUID, MusicSession> sessions = new ConcurrentHashMap<>();
    private final Set<UUID> muted = ConcurrentHashMap.newKeySet();
    private final SharerVoiceMute voiceMute = new SharerVoiceMute();
    private volatile VoicechatServerApi api;

    MusicManager(MusikPlugin plugin) {
        this.plugin = plugin;
    }

    SharerVoiceMute voiceMute() {
        return voiceMute;
    }

    void setApi(VoicechatServerApi api) {
        this.api = api;
        if (api == null) {
            shutdown();
        }
    }

    /** Prüft den echten Opus-Encoder des Voice-Chat-Servers. */
    String checkEncoder() {
        VoicechatServerApi a = api;
        if (a == null) {
            return "Voice-Chat-Server noch nicht gestartet";
        }
        de.maxhenkel.voicechat.api.opus.OpusEncoder encoder = a.createEncoder();
        try {
            short[] pcm = new short[960];
            for (int i = 0; i < pcm.length; i++) {
                pcm[i] = (short) (8000 * Math.sin(2 * Math.PI * 440 * i / 48000.0));
            }
            byte[] out = encoder.encode(pcm);
            return "OK (" + out.length + " Bytes pro 20-ms-Frame)";
        } finally {
            encoder.close();
        }
    }

    void logStartup() {
        try {
            plugin.getLogger().info("Opus-Encoder: " + checkEncoder());
        } catch (Throwable t) {
            plugin.getLogger().severe("Opus-Encoder nicht nutzbar: " + t);
        }
    }

    boolean isReady() {
        return api != null;
    }

    /** Die Voice-Chat-Gruppe des Spielers oder null (nicht verbunden / in keiner Gruppe). */
    Group groupOf(Player player) {
        VoicechatServerApi a = api;
        if (a == null) {
            return null;
        }
        VoicechatConnection connection = a.getConnectionOf(player.getUniqueId());
        if (connection == null || !connection.isConnected()) {
            return null;
        }
        return connection.getGroup();
    }

    /** ID der Voice-Chat-Gruppe, in der der Spieler gerade ist (thread-sicher), sonst null. */
    UUID groupIdOf(UUID playerId) {
        VoicechatServerApi a = api;
        if (a == null) {
            return null;
        }
        VoicechatConnection c = a.getConnectionOf(playerId);
        if (c == null || !c.isConnected() || c.getGroup() == null) {
            return null;
        }
        return c.getGroup().getId();
    }

    MusicSession get(Group group) {
        return sessions.get(group.getId());
    }

    MusicSession getOrCreate(Player player, Group group) {
        return sessions.computeIfAbsent(group.getId(), id -> {
            MusicSession session = new MusicSession(this::notifyPlayers, plugin.lava(), api, id, group.getName(),
                    plugin.getConfig().getInt("default-volume", 100));
            session.start();
            return session;
        });
    }

    private void notifyPlayers(java.util.Collection<UUID> ids, net.kyori.adventure.text.Component message) {
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            for (UUID id : ids) {
                Player p = plugin.getServer().getPlayer(id);
                if (p != null) {
                    p.sendMessage(message);
                }
            }
        });
    }

    boolean toggleMute(Player player) {
        UUID id = player.getUniqueId();
        if (!muted.remove(id)) {
            muted.add(id);
            return true;
        }
        return false;
    }

    /** Läuft jede Sekunde im Hauptthread: Mitglieder aller Sitzungen abgleichen. */
    void tick() {
        for (LiveStream finished : voiceMute.removeFinished()) {
            Player p = plugin.getServer().getPlayer(finished.playerId());
            if (p != null && voiceMute.isEnabled()) {
                p.sendMessage(net.kyori.adventure.text.Component.text("[Musik] Deine Übertragung ist beendet – du hörst die Gruppe wieder.",
                        net.kyori.adventure.text.format.NamedTextColor.YELLOW));
            }
        }
        VoicechatServerApi a = api;
        if (a == null || sessions.isEmpty()) {
            return;
        }
        Map<UUID, Set<UUID>> present = new ConcurrentHashMap<>();
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            VoicechatConnection connection = a.getConnectionOf(player.getUniqueId());
            if (connection == null || !connection.isConnected()) {
                continue;
            }
            Group group = connection.getGroup();
            if (group == null) {
                continue;
            }
            MusicSession session = sessions.get(group.getId());
            if (session == null) {
                continue;
            }
            if (muted.contains(player.getUniqueId())) {
                continue;
            }
            session.addMember(player, connection);
            present.computeIfAbsent(group.getId(), k -> new HashSet<>()).add(player.getUniqueId());
        }

        for (MusicSession session : sessions.values()) {
            Set<UUID> here = present.getOrDefault(session.groupId(), Set.of());
            for (UUID id : new HashSet<>(session.memberIds())) {
                if (!here.contains(id)) {
                    session.removeMember(id);
                }
            }
            if (here.isEmpty() && !isAnyoneInGroup(session)) {
                // Niemand mehr in der Gruppe -> Sitzung beenden
                sessions.remove(session.groupId());
                session.shutdown();
            }
        }
    }

    private boolean isAnyoneInGroup(MusicSession session) {
        VoicechatServerApi a = api;
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            VoicechatConnection c = a.getConnectionOf(player.getUniqueId());
            if (c != null && c.isConnected() && c.getGroup() != null
                    && c.getGroup().getId().equals(session.groupId())) {
                return true; // z. B. alle haben /music mute aktiv
            }
        }
        return false;
    }

    void shutdown() {
        voiceMute.clear();
        for (MusicSession session : sessions.values()) {
            session.shutdown();
        }
        sessions.clear();
    }
}
