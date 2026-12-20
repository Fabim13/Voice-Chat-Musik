package de.voicechatmusik;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import de.maxhenkel.voicechat.api.Group;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

public final class MusikPlugin extends JavaPlugin implements CommandExecutor, TabCompleter {

    private static final List<String> SUBCOMMANDS = List.of(
            "play", "skip", "stop", "pause", "resume", "loop", "volume", "queue", "list", "mute", "help", "reload", "selftest", "share");

    private MusicManager manager;
    private LavaSupport lava;
    private WebShareServer web;
    private String webPublicUrl;
    private String webScheme = "https";
    private int webPort;
    private volatile Path musicDir;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        musicDir = getDataFolder().toPath().resolve(getConfig().getString("music-folder", "music")).normalize();
        try {
            Files.createDirectories(musicDir);
        } catch (IOException e) {
            getLogger().warning("Musik-Ordner konnte nicht angelegt werden: " + e.getMessage());
        }

        lava = new LavaSupport(getConfig().getConfigurationSection("youtube"), getLogger());
        manager = new MusicManager(this);

        BukkitVoicechatService service = getServer().getServicesManager().load(BukkitVoicechatService.class);
        if (service == null) {
            getLogger().severe("Simple Voice Chat wurde nicht gefunden – Plugin wird deaktiviert.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        service.registerPlugin(new MusikVoicechatPlugin(manager));
        startWebShare();

        getServer().getScheduler().runTaskTimer(this, manager::tick, 20L, 20L);
        getCommand("music").setExecutor(this);
        getCommand("music").setTabCompleter(this);
    }

    @Override
    public void onDisable() {
        if (manager != null) {
            manager.shutdown();
        }
        if (web != null) {
            web.stop();
        }
        if (lava != null) {
            lava.shutdown();
        }
    }

    private void startWebShare() {
        if (!getConfig().getBoolean("webshare.enabled", true)) {
            return;
        }
        try {
            int port = getConfig().getInt("webshare.port", 8780);
            String keystore = getConfig().getString("webshare.ssl-keystore", "");
            String tls = getConfig().getString("webshare.tls", "auto");
            javax.net.ssl.SSLContext ssl = null;
            String mode;
            if (keystore != null && !keystore.isBlank()) {
                ssl = WebShareServer.sslContext(getDataFolder().toPath().resolve(keystore),
                        getConfig().getString("webshare.ssl-keystore-password", ""));
                mode = "https (eigenes Zertifikat)";
            } else if (tls.equalsIgnoreCase("off")) {
                mode = "http (TLS übernimmt ein Reverse-Proxy)";
            } else {
                ssl = SelfSignedCert.loadOrCreate(getDataFolder().toPath().resolve("webshare-selfsigned.p12"));
                mode = "https (automatisch erzeugtes Zertifikat)";
            }
            web = new WebShareServer(getConfig().getString("webshare.bind", "0.0.0.0"), port, ssl, this::onShareConnect);
            web.setVersion(getDescription().getVersion());
            web.start();
            String url = getConfig().getString("webshare.public-url", "");
            webPublicUrl = url == null || url.isBlank() ? null : url.replaceAll("/+$", "");
            webScheme = ssl != null ? "https" : "http";
            webPort = port;
            getLogger().info("Web-Übertragung (/music share) aktiv auf Port " + port + " als " + mode
                    + (webPublicUrl != null ? ", Links: " + webPublicUrl : ", Links aus der Server-Adresse des Spielers")
                    + ". Port " + port + "/TCP muss erreichbar sein.");
        } catch (java.net.BindException e) {
            web = null;
            getLogger().severe("Web-Übertragung: Port " + getConfig().getInt("webshare.port", 8780)
                    + " ist belegt. Ändere webshare.port in der config.yml. (" + e.getMessage() + ")");
        } catch (Exception e) {
            web = null;
            getLogger().severe("Web-Übertragung konnte nicht gestartet werden: " + e);
        }
    }

    /** Basis-Adresse für den Link: public-url, sonst die Adresse, mit der sich der Spieler verbunden hat. */
    private String shareBaseUrl(Player player) {
        if (webPublicUrl != null) {
            return webPublicUrl;
        }
        String host = null;
        java.net.InetSocketAddress virtual = player.getVirtualHost();
        if (virtual != null) {
            host = virtual.getHostString();
        }
        if (host == null || host.isBlank()) {
            host = getServer().getIp();
        }
        if (host == null || host.isBlank()) {
            host = "localhost";
        }
        if (host.contains(":") && !host.startsWith("[")) {
            host = "[" + host + "]"; // IPv6
        }
        return webScheme + "://" + host + ":" + webPort;
    }

    /** Läuft im HTTP-Thread beim ersten Audio-Block. Gibt null zurück (ok) oder eine Fehlermeldung für den Browser. */
    private String onShareConnect(LiveStream stream) {
        java.util.UUID current = manager.groupIdOf(stream.playerId());
        if (current == null || !current.equals(stream.groupId())) {
            return "Du bist nicht mehr in der Voice-Chat-Gruppe.";
        }
        if (!stream.session().isRunning()) {
            return "Die Musik-Sitzung wurde beendet. Gib im Spiel erneut /music share ein.";
        }
        stream.session().playNow(Track.ofLive(stream));
        return null;
    }

    LavaSupport lava() {
        return lava;
    }

    // ---------- Befehle ----------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("selftest")) {
            if (!sender.hasPermission("voicechatmusik.admin")) {
                sender.sendMessage(Component.text("Dazu fehlt dir die Berechtigung.", NamedTextColor.RED));
                return true;
            }
            selftest(sender, args.length > 1 ? args[1] : null);
            return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("voicechatmusik.admin")) {
                sender.sendMessage(Component.text("Dazu fehlt dir die Berechtigung.", NamedTextColor.RED));
                return true;
            }
            reloadConfig();
            musicDir = getDataFolder().toPath().resolve(getConfig().getString("music-folder", "music")).normalize();
            sender.sendMessage(Component.text("[Musik] Konfiguration neu geladen (" + listFiles().size() + " Titel im Musik-Ordner).", NamedTextColor.YELLOW));
            return true;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Dieser Befehl ist nur für Spieler.");
            return true;
        }
        if (!player.hasPermission("voicechatmusik.use")) {
            error(player, "Dazu fehlt dir die Berechtigung.");
            return true;
        }
        String sub = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);

        if (sub.equals("help")) {
            help(player);
            return true;
        }
        if (sub.equals("list")) {
            list(player, args.length > 1 ? String.join(" ", List.of(args).subList(1, args.length)) : "");
            return true;
        }
        if (sub.equals("mute")) {
            boolean muted = manager.toggleMute(player);
            info(player, muted ? "Musik für dich stummgeschaltet (/music mute zum Aufheben)." : "Du hörst die Musik wieder.");
            return true;
        }
        if (!manager.isReady()) {
            error(player, "Der Voice-Chat-Server ist noch nicht gestartet.");
            return true;
        }

        Group group = manager.groupOf(player);
        if (group == null) {
            error(player, "Du bist in keiner Voice-Chat-Gruppe. Verbinde dich mit dem Voice Chat (Taste G) und tritt einer Gruppe bei oder erstelle eine.");
            return true;
        }

        switch (sub) {
            case "play" -> {
                if (args.length < 2) {
                    error(player, "Benutzung: /music play <datei|link>");
                    return true;
                }
                String input = String.join(" ", List.of(args).subList(1, args.length));
                String lower = input.toLowerCase(Locale.ROOT);
                if (lower.startsWith("http://") || lower.startsWith("https://")
                        || lower.startsWith("ytsearch:") || lower.startsWith("scsearch:")) {
                    playOnline(player, input);
                    return true;
                }
                Track track = resolveFile(player, input);
                if (track == null) {
                    return true;
                }
                MusicSession session = manager.getOrCreate(player, group);
                if (!session.enqueue(track, getConfig().getInt("max-queue-size", 25))) {
                    error(player, "Die Warteschlange ist voll.");
                    return true;
                }
                manager.tick();
                info(player, "Zur Warteschlange hinzugefügt: " + track.title());
            }
            case "share" -> {
                if (!player.hasPermission("voicechatmusik.share")) {
                    error(player, "Dazu fehlt dir die Berechtigung.");
                    return true;
                }
                if (web == null) {
                    error(player, "Die Web-Übertragung ist auf diesem Server nicht aktiviert.");
                    return true;
                }
                LiveStream busy = web.activeSharer(group.getId(), player.getUniqueId());
                if (busy != null) {
                    error(player, "In deiner Gruppe teilt gerade " + busy.playerName() + " Musik live. Es darf immer nur eine Person gleichzeitig teilen. "
                            + "Sobald " + busy.playerName() + " fertig ist, gib /music share erneut ein.");
                    return true;
                }
                MusicSession session = manager.getOrCreate(player, group);
                manager.tick();
                LiveStream stream = web.create(player.getUniqueId(), player.getName(), group.getId(), group.getName(), session);
                String link = shareBaseUrl(player) + "/s/" + stream.token();
                info(player, "Dein persönlicher Link (nicht weitergeben, gilt " + WebShareServer.UNUSED_TTL_MINUTES + " Min.):");
                player.sendMessage(Component.text(link, NamedTextColor.AQUA)
                        .clickEvent(net.kyori.adventure.text.event.ClickEvent.openUrl(link))
                        .hoverEvent(net.kyori.adventure.text.event.HoverEvent.showText(Component.text("Im Browser öffnen"))));
                player.sendMessage(Component.text("Starte deine Musik vorher in einem Browser-Tab (z. B. YouTube, Spotify Web, music.apple.com). Auf der Seite „Ton teilen“ klicken, den Tab auswählen und „Tab-Audio teilen“ anhaken (Chrome/Edge). Nur der Ton dieses Tabs wird übertragen.", NamedTextColor.GRAY));
                if (webScheme.equals("https") && webPublicUrl == null) {
                    player.sendMessage(Component.text("Hinweis: Beim ersten Mal warnt der Browser vor dem Zertifikat – das ist normal (selbst erzeugt). "
                            + "Auf „Erweitert“ → „Weiter zu … (unsicher)“ klicken.", NamedTextColor.GRAY));
                }
            }
            case "skip", "stop", "pause", "resume", "loop", "volume", "queue" -> {
                MusicSession session = manager.get(group);
                if (session == null) {
                    error(player, "In deiner Gruppe läuft gerade keine Musik.");
                    return true;
                }
                control(player, session, sub, args);
            }
            default -> help(player);
        }
        return true;
    }

    private void control(Player player, MusicSession session, String sub, String[] args) {
        switch (sub) {
            case "skip" -> {
                session.skip();
                info(player, "Titel übersprungen.");
            }
            case "stop" -> {
                session.stop();
                info(player, "Wiedergabe gestoppt, Warteschlange geleert.");
            }
            case "pause" -> {
                session.setPaused(true);
                info(player, "Pausiert.");
            }
            case "resume" -> {
                session.setPaused(false);
                info(player, "Weiter geht's.");
            }
            case "loop" -> info(player, session.toggleLoop() ? "Wiederholung an." : "Wiederholung aus.");
            case "volume" -> {
                if (args.length < 2) {
                    info(player, "Lautstärke: " + session.volumePercent() + " %");
                    return;
                }
                try {
                    int percent = Integer.parseInt(args[1].replace("%", ""));
                    if (percent < 0 || percent > 200) {
                        throw new NumberFormatException();
                    }
                    session.setVolumePercent(percent);
                    info(player, "Lautstärke der Gruppe: " + percent + " %");
                } catch (NumberFormatException e) {
                    error(player, "Bitte eine Zahl von 0 bis 200 angeben.");
                }
            }
            case "queue" -> {
                Track current = session.current();
                info(player, "Läuft: " + (current == null ? "–" : session.currentTitle()) + (session.isPaused() ? " (pausiert)" : ""));
                List<Track> queued = session.queued();
                for (int i = 0; i < queued.size(); i++) {
                    player.sendMessage(Component.text((i + 1) + ". " + queued.get(i).title(), NamedTextColor.GRAY));
                }
            }
            default -> {
            }
        }
    }

    /** Admin-Diagnose: Opus-Encoder und (optional) Dekodierung einer URL inkl. native Bibliotheken. */
    private void selftest(CommandSender sender, String url) {
        sender.sendMessage("[Musik] Opus-Encoder: " + safe(manager::checkEncoder));
        if (url == null) {
            sender.sendMessage("[Musik] Tipp: /music selftest <url> prüft zusätzlich das Dekodieren eines Links.");
            return;
        }
        getServer().getScheduler().runTaskAsynchronously(this, () -> {
            String result;
            try {
                String blocked = blockedHost(url);
                if (blocked != null) {
                    throw new IllegalArgumentException(blocked);
                }
                List<com.sedmelluq.discord.lavaplayer.track.AudioTrack> tracks = lava.resolve(url);
                try (AudioSource src = lava.open(tracks.get(0))) {
                    int frames = 0;
                    long end = System.currentTimeMillis() + 20_000;
                    while (frames < 50 && System.currentTimeMillis() < end) {
                        byte[] f = src.nextFrame();
                        if (f == null) {
                            break;
                        }
                        if (f.length == 0) {
                            Thread.sleep(10);
                        } else {
                            frames++;
                        }
                    }
                    result = (frames >= 50 || frames > 0 ? "OK" : "FEHLER") + " – \"" + src.title() + "\", " + frames + " Frames dekodiert";
                }
            } catch (Throwable t) {
                result = "FEHLER – " + t.getClass().getSimpleName() + ": " + t.getMessage();
            }
            String msg = "[Musik] Dekodieren: " + result;
            getServer().getScheduler().runTask(this, () -> sender.sendMessage(msg));
        });
    }

    private static String safe(java.util.concurrent.Callable<String> c) {
        try {
            return c.call();
        } catch (Throwable t) {
            return "FEHLER – " + t;
        }
    }

    /** Löst einen Online-Link im Hintergrund auf und reiht danach alle Titel (Playlist) ein. */
    private void playOnline(Player player, String input) {
        if (!getConfig().getBoolean("allow-urls", true) || !player.hasPermission("voicechatmusik.url")) {
            error(player, "Links sind auf diesem Server nicht erlaubt.");
            return;
        }
        info(player, "Lade …");
        getServer().getScheduler().runTaskAsynchronously(this, () -> {
            List<Track> tracks;
            try {
                String blocked = blockedHost(input);
                if (blocked != null) {
                    throw new IllegalArgumentException(blocked);
                }
                tracks = lava.resolve(input).stream().map(Track::ofOnline).toList();
            } catch (Exception e) {
                getServer().getScheduler().runTask(this, () -> error(player,
                        "Konnte nicht geladen werden: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName())));
                return;
            }
            getServer().getScheduler().runTask(this, () -> enqueueAll(player, tracks));
        });
    }

    /** Schützt vor Zugriffen auf interne Adressen (localhost, LAN, Cloud-Metadaten). Null = erlaubt. */
    private String blockedHost(String input) {
        if (!input.regionMatches(true, 0, "http", 0, 4) || getConfig().getBoolean("allow-private-hosts", false)) {
            return null;
        }
        try {
            String host = java.net.URI.create(input).getHost();
            if (host == null) {
                return "Ungültiger Link.";
            }
            for (java.net.InetAddress a : java.net.InetAddress.getAllByName(host)) {
                boolean ula = a instanceof java.net.Inet6Address && (a.getAddress()[0] & 0xFE) == 0xFC;
                boolean cgnat = a instanceof java.net.Inet4Address && (a.getAddress()[0] & 0xFF) == 100 && (a.getAddress()[1] & 0xC0) == 64;
                if (a.isLoopbackAddress() || a.isAnyLocalAddress() || a.isSiteLocalAddress()
                        || a.isLinkLocalAddress() || a.isMulticastAddress() || ula || cgnat) {
                    return "Links auf interne Adressen sind nicht erlaubt.";
                }
            }
            return null;
        } catch (Exception e) {
            return "Ungültiger Link oder Host nicht auflösbar.";
        }
    }

    private void enqueueAll(Player player, List<Track> tracks) {
        if (!player.isOnline()) {
            return;
        }
        Group group = manager.groupOf(player);
        if (group == null) {
            error(player, "Du bist in der Zwischenzeit aus der Voice-Chat-Gruppe ausgetreten.");
            return;
        }
        MusicSession session = manager.getOrCreate(player, group);
        int max = getConfig().getInt("max-queue-size", 25);
        int added = 0;
        for (Track track : tracks) {
            if (!session.enqueue(track, max)) {
                break;
            }
            added++;
        }
        manager.tick();
        if (added == 0) {
            error(player, "Die Warteschlange ist voll.");
        } else if (tracks.size() == 1) {
            info(player, "Zur Warteschlange hinzugefügt: " + tracks.get(0).title());
        } else {
            info(player, added + " Titel zur Warteschlange hinzugefügt"
                    + (added < tracks.size() ? " (" + (tracks.size() - added) + " übersprungen, Warteschlange voll)" : "") + ".");
        }
    }

    /** Lokale Datei im Musik-Ordner; sendet selbst die Fehlermeldung und gibt dann null zurück. */
    private Track resolveFile(Player player, String input) {
        Path file = musicDir.resolve(input).normalize();
        if (!file.startsWith(musicDir) || !Files.isRegularFile(file)) {
            error(player, "Datei nicht gefunden. Mit /music list siehst du alle Titel.");
            return null;
        }
        if (!AudioSources.isSupportedFile(file.getFileName().toString())) {
            error(player, "Dateityp nicht unterstützt (mp3, ogg, wav, aiff, au).");
            return null;
        }
        return Track.ofFile(file);
    }

    /** Zwischengespeicherte Dateiliste fuer die Tab-Vervollstaendigung (kein Files.walk pro Tastendruck). */
    private volatile List<String> cachedFiles = List.of();
    private volatile long cachedFilesAt = 0L;
    private final java.util.concurrent.atomic.AtomicBoolean refreshingFiles = new java.util.concurrent.atomic.AtomicBoolean(false);

    private List<String> cachedFileList() {
        if (System.currentTimeMillis() - cachedFilesAt > 30_000L && refreshingFiles.compareAndSet(false, true)) {
            getServer().getScheduler().runTaskAsynchronously(this, () -> {
                try {
                    cachedFiles = listFiles();
                    cachedFilesAt = System.currentTimeMillis();
                } finally {
                    refreshingFiles.set(false);
                }
            });
        }
        return cachedFiles;
    }

    private List<String> listFiles() {
        try (Stream<Path> walk = Files.walk(musicDir, 4)) {
            return walk.filter(Files::isRegularFile)
                    .filter(p -> AudioSources.isSupportedFile(p.getFileName().toString()))
                    .map(p -> musicDir.relativize(p).toString().replace('\\', '/'))
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    private void list(Player player, String filter) {
        String f = filter.toLowerCase(Locale.ROOT);
        List<String> files = listFiles().stream().filter(s -> s.toLowerCase(Locale.ROOT).contains(f)).toList();
        if (files.isEmpty()) {
            info(player, "Keine Titel gefunden. Lege Dateien in plugins/VoiceChatMusik/" + getConfig().getString("music-folder", "music") + "/ ab.");
            return;
        }
        info(player, files.size() + " Titel:");
        files.stream().limit(40).forEach(s -> player.sendMessage(Component.text(" • " + s, NamedTextColor.GRAY)));
        if (files.size() > 40) {
            player.sendMessage(Component.text(" … und " + (files.size() - 40) + " weitere (Filter: /music list <text>)", NamedTextColor.DARK_GRAY));
        }
    }

    private void help(Player player) {
        info(player, "Musik in deiner Voice-Chat-Gruppe:");
        for (String line : List.of(
                "/music play <datei|link|ytsearch:begriff|scsearch:begriff> – Titel abspielen / einreihen",
                "/music skip | stop | pause | resume | loop",
                "/music volume <0-200> – Lautstärke der Gruppe",
                "/music queue | list [filter]",
                "/music share – Windows-/Browser-Ton live an die Gruppe übertragen",
                "/music mute – Musik nur für dich aus/an")) {
            player.sendMessage(Component.text(line, NamedTextColor.GRAY));
        }
    }

    private static void info(Player p, String msg) {
        p.sendMessage(Component.text("[Musik] ", NamedTextColor.GOLD).append(Component.text(msg, NamedTextColor.YELLOW)));
    }

    private static void error(Player p, String msg) {
        p.sendMessage(Component.text("[Musik] ", NamedTextColor.GOLD).append(Component.text(msg, NamedTextColor.RED)));
    }

    // ---------- Tab-Completion ----------

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return filter(SUBCOMMANDS, args[0]);
        }
        if (args.length >= 2 && args[0].equalsIgnoreCase("play")) {
            return filter(cachedFileList(), String.join(" ", List.of(args).subList(1, args.length)));
        }
        return new ArrayList<>();
    }

    private static List<String> filter(List<String> options, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        return options.stream().filter(s -> s.toLowerCase(Locale.ROOT).startsWith(p)).toList();
    }
}
