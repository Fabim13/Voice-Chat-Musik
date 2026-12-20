package de.voicechatmusik;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Kleiner eingebauter Webserver: liefert die Freigabe-Seite aus und nimmt den Ton aus dem Browser entgegen.
 * <ul>
 *   <li>GET  /s/{token}        – Seite „Ton teilen"</li>
 *   <li>POST /s/{token}/audio  – PCM-Block (48 kHz, mono, 16 Bit LE, max. 64 KB)</li>
 *   <li>POST /s/{token}/stop   – Übertragung beenden</li>
 * </ul>
 * Das Token ist der einzige Schutz: 256 Bit zufällig, an Spieler und Gruppe gebunden, verfällt nach {@link #UNUSED_TTL_MINUTES} Minuten
 * ohne Nutzung und wird beim nächsten {@code /music share} desselben Spielers ersetzt.
 */
final class WebShareServer {

    static final int MAX_BODY = 65536;
    static final long UNUSED_TTL_MINUTES = 10;
    private static final long ACTIVE_MILLIS = 10_000;   // so lange gilt eine Übertragung ohne neue Daten noch als aktiv
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{32,64}");

    private final HttpServer server;
    private final String page;
    private final Map<String, LiveStream> streams = new ConcurrentHashMap<>();
    private final Function<LiveStream, String> onConnect;
    private volatile String version = "dev";
    private final ScheduledExecutorService cleaner = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "VoiceChatMusik-WebShare-Cleaner");
        t.setDaemon(true);
        return t;
    });
    private final SecureRandom random = new SecureRandom();
    private final Object connectLock = new Object();   // macht „erster Block = Übertragung beginnt“ atomar (nur einer pro Gruppe)

    /**
     * @param onConnect wird beim ersten Audio-Block aufgerufen; gibt null zurück (ok) oder eine Fehlermeldung (Ablehnung).
     */
    WebShareServer(String bind, int port, SSLContext ssl, Function<LiveStream, String> onConnect) throws IOException {
        this.onConnect = onConnect;
        try (InputStream in = WebShareServer.class.getResourceAsStream("/share.html")) {
            this.page = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        // Langsame Verbindungen (Slowloris) duerfen die Worker-Threads nicht dauerhaft blockieren:
        // Zeitlimit fuer das Einlesen einer Anfrage und fuer Leerlauf. Gilt fuer den JDK-HttpServer,
        // wird nur gesetzt, wenn nicht schon jemand anderes einen Wert vorgegeben hat.
        if (System.getProperty("sun.net.httpserver.maxReqTime") == null) {
            System.setProperty("sun.net.httpserver.maxReqTime", "20");
        }
        if (System.getProperty("sun.net.httpserver.idleInterval") == null) {
            System.setProperty("sun.net.httpserver.idleInterval", "30");
        }
        InetSocketAddress address = bind == null || bind.isBlank() ? new InetSocketAddress(port) : new InetSocketAddress(bind, port);
        if (ssl != null) {
            HttpsServer https = HttpsServer.create(address, 0);
            https.setHttpsConfigurator(new HttpsConfigurator(ssl));
            server = https;
        } else {
            server = HttpServer.create(address, 0);
        }
        server.createContext("/s/", this::handle);
        server.setExecutor(Executors.newFixedThreadPool(16, r -> {
            Thread t = new Thread(r, "VoiceChatMusik-WebShare");
            t.setDaemon(true);
            return t;
        }));
    }

    static SSLContext sslContext(Path keystore, String password) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(keystore)) {
            ks.load(in, password.toCharArray());
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, password.toCharArray());
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        return ctx;
    }

    /** Plugin-Version, die unten auf der Seite angezeigt wird (hilft zu erkennen, welche Version läuft). */
    void setVersion(String version) {
        this.version = version == null ? "dev" : version;
    }

    void start() {
        server.start();
        cleaner.scheduleWithFixedDelay(this::cleanup, 30, 30, TimeUnit.SECONDS);
    }

    int port() {
        return server.getAddress().getPort();
    }

    void stop() {
        cleaner.shutdownNow();
        streams.values().forEach(LiveStream::end);
        streams.clear();
        server.stop(0);
        ((java.util.concurrent.ExecutorService) server.getExecutor()).shutdownNow();
    }

    /** Neues Token für einen Spieler; ein früheres Token desselben Spielers wird ungültig. */
    LiveStream create(UUID playerId, String playerName, UUID groupId, String groupName, MusicSession session) {
        streams.values().removeIf(s -> {
            if (s.playerId().equals(playerId)) {
                s.end();
                return true;
            }
            return false;
        });
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        LiveStream stream = new LiveStream(token, playerId, playerName, groupId, groupName, session);
        streams.put(token, stream);
        return stream;
    }

    /** Beendet die Übertragung eines Spielers (z. B. wenn er die Gruppe verlässt). */
    void revokePlayer(UUID playerId) {
        streams.values().removeIf(s -> {
            if (s.playerId().equals(playerId)) {
                s.end();
                return true;
            }
            return false;
        });
    }

    private void cleanup() {
        streams.values().removeIf(s -> {
            boolean unused = !s.isConnected() && s.ageNanos() > TimeUnit.MINUTES.toNanos(UNUSED_TTL_MINUTES);
            boolean dead = s.isConnected() && s.millisSinceData() > 60_000;
            if (s.isEnded() || unused || dead) {
                s.end();
                return true;
            }
            return false;
        });
    }

    // ---------- HTTP ----------

    private void handle(HttpExchange ex) throws IOException {
        try {
            String[] parts = ex.getRequestURI().getPath().split("/");
            // ["", "s", token, (audio|stop)?]
            if (parts.length < 3 || parts.length > 4 || !TOKEN.matcher(parts[2]).matches()) {
                text(ex, 404, "Nicht gefunden");
                return;
            }
            LiveStream stream = streams.get(parts[2]);
            String action = parts.length == 4 ? parts[3] : "";
            String method = ex.getRequestMethod();

            if (action.isEmpty()) {
                if (!method.equals("GET")) {
                    text(ex, 405, "Methode nicht erlaubt");
                } else if (stream == null || stream.isEnded()) {
                    html(ex, 404, "<!doctype html><meta charset=utf-8><title>Abgelaufen</title><body style=\"font-family:sans-serif;padding:2rem\">"
                            + "<h2>Dieser Link ist abgelaufen.</h2><p>Gib im Spiel erneut <code>/music share</code> ein.</p>");
                } else {
                    html(ex, 200, page.replace("{{GROUP}}", escape(stream.groupName())).replace("{{PLAYER}}", escape(stream.playerName())).replace("{{VERSION}}", escape(version)));
                }
                return;
            }
            if (!method.equals("POST")) {
                text(ex, 405, "Methode nicht erlaubt");
                return;
            }
            if (stream == null) {
                text(ex, 404, "Nicht gefunden");
                return;
            }
            if (stream.isEnded()) {
                drain(ex);
                text(ex, 410, "Die Übertragung wurde beendet.");
                return;
            }
            switch (action) {
                case "audio" -> audio(ex, stream);
                case "stop" -> {
                    drain(ex);
                    stream.end();
                    streams.remove(stream.token());
                    ex.sendResponseHeaders(204, -1);
                }
                default -> text(ex, 404, "Nicht gefunden");
            }
        } catch (Exception e) {
            try {
                text(ex, 500, "Interner Fehler");
            } catch (IOException ignored) {
            }
        } finally {
            ex.close();
        }
    }

    private void audio(HttpExchange ex, LiveStream stream) throws IOException {
        byte[] body = readLimited(ex.getRequestBody(), MAX_BODY);
        if (body == null) {
            text(ex, 413, "Zu groß");
            return;
        }
        if (body.length == 0 || (body.length & 1) != 0) {
            text(ex, 400, "Ungültiger Audio-Block");
            return;
        }
        long seq = -1;
        String query = ex.getRequestURI().getRawQuery();
        String seqText = queryParam(query, "seq");
        if (seqText != null) {
            try {
                seq = Long.parseLong(seqText);
            } catch (NumberFormatException e) {
                text(ex, 400, "Ungültige Blocknummer");
                return;
            }
        }
        if (!stream.isConnected()) {
            synchronized (connectLock) {
                if (!stream.isConnected()) {
                    // Erlaubt ist nur der Ton eines Browser-Tabs. Alles andere (Bildschirm/PC-Ton, Fenster, Gerät) enthielte auch die
                    // Stimmen der Gruppe aus Minecraft, die verzögert zurückkämen, sodass sich alle doppelt hören würden.
                    String src = queryParam(query, "src");
                    if (src != null && !"tab".equals(src)) {
                        // Link bleibt gültig: der Nutzer kann es gleich noch einmal mit einem Browser-Tab versuchen
                        text(ex, 403, "Es darf nur der Ton eines Browser-Tabs geteilt werden (z. B. YouTube, Spotify Web oder music.apple.com im Browser). "
                                + "Programme wie iTunes oder der ganze Bildschirm gehen nicht, weil sich sonst alle in der Gruppe doppelt hören würden.");
                        return;
                    }
                    // Pro Gruppe darf immer nur eine Person gleichzeitig live teilen
                    LiveStream other = activeSharer(stream.groupId(), stream.playerId());
                    if (other != null) {
                        text(ex, 403, "In deiner Gruppe teilt gerade " + other.playerName() + " Musik live. Es darf immer nur eine Person gleichzeitig teilen. "
                                + "Sobald " + other.playerName() + " fertig ist, kannst du es mit „Ton teilen“ noch einmal versuchen.");
                        return;
                    }
                    push(stream, seq, body);
                    if (stream.markConnected()) {
                        String error = onConnect.apply(stream);
                        if (error != null) {
                            stream.end();
                            streams.remove(stream.token());
                            text(ex, 403, error);
                            return;
                        }
                    }
                    ex.sendResponseHeaders(204, -1);
                    return;
                }
            }
        }
        push(stream, seq, body);
        ex.sendResponseHeaders(204, -1);
    }

    private static void push(LiveStream stream, long seq, byte[] body) {
        if (seq >= 0) {
            stream.push(seq, body);
        } else {
            stream.push(body);
        }
    }

    /** Die Person, die in dieser Gruppe gerade live teilt (außer {@code except}), sonst null. */
    LiveStream activeSharer(UUID groupId, UUID except) {
        for (LiveStream s : streams.values()) {
            if (s.groupId().equals(groupId) && !s.playerId().equals(except)
                    && s.isConnected() && !s.isEnded() && s.millisSinceData() < ACTIVE_MILLIS) {
                return s;
            }
        }
        return null;
    }

    static String queryParam(String query, String name) {
        if (query == null) {
            return null;
        }
        for (String part : query.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).equals(name)) {
                return part.substring(eq + 1);
            }
        }
        return null;
    }

    private static byte[] readLimited(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (out.size() + n > max) {
                return null;
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static void drain(HttpExchange ex) {
        try {
            readLimited(ex.getRequestBody(), MAX_BODY);
        } catch (IOException ignored) {
        }
    }

    private static void security(Headers h) {
        h.set("Cache-Control", "no-store");
        h.set("X-Content-Type-Options", "nosniff");
        h.set("Referrer-Policy", "no-referrer");
        h.set("X-Frame-Options", "DENY");
        h.set("Content-Security-Policy",
                "default-src 'none'; script-src 'self' 'unsafe-inline' blob:; style-src 'unsafe-inline'; connect-src 'self'; worker-src blob:; base-uri 'none'; form-action 'none'");
    }

    private static void html(HttpExchange ex, int status, String body) throws IOException {
        send(ex, status, "text/html; charset=utf-8", body);
    }

    private static void text(HttpExchange ex, int status, String body) throws IOException {
        send(ex, status, "text/plain; charset=utf-8", body);
    }

    private static void send(HttpExchange ex, int status, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        security(ex.getResponseHeaders());
        ex.getResponseHeaders().set("Content-Type", type);
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
    }

    static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }
}
