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
    private volatile VoicechatServerApi api;

    MusicManager(MusikPlugin plugin) {
        this.plugin = plugin;
    }

    void setApi(VoicechatServerApi api) {
        this.api = api;
        if (api == null) {
            shutdown();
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

    MusicSession get(Group group) {
        return sessions.get(group.getId());
    }

    MusicSession getOrCreate(Player player, Group group) {
        return sessions.computeIfAbsent(group.getId(), id -> {
            MusicSession session = new MusicSession(plugin, plugin.lava(), api, id, group.getName(),
                    plugin.getConfig().getInt("default-volume", 100));
            session.start();
            return session;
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
        for (MusicSession session : sessions.values()) {
            session.shutdown();
        }
        sessions.clear();
    }
}
