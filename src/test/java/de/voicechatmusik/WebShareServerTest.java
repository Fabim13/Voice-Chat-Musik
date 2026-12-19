package de.voicechatmusik;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class WebShareServerTest {

    private WebShareServer server;
    private final AtomicInteger connects = new AtomicInteger();
    private volatile String rejectWith;
    private HttpClient client = HttpClient.newHttpClient();
    private String base;

    @BeforeEach
    void start() throws Exception {
        server = new WebShareServer("127.0.0.1", 0, null, s -> {
            connects.incrementAndGet();
            return rejectWith;
        });
        server.start();
        base = "http://127.0.0.1:" + server.port();
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    private LiveStream create(String player, String group) {
        return server.create(UUID.randomUUID(), player, UUID.randomUUID(), group, null);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(base + path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, byte[] body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(base + path))
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void pageContainsEscapedNamesAndSecurityHeaders() throws Exception {
        LiveStream s = create("<b>Mallory</b>", "Gruppe \"X\" <script>alert(1)</script>");
        HttpResponse<String> r = get("/s/" + s.token());
        assertEquals(200, r.statusCode());
        assertFalse(r.body().contains("<script>alert(1)</script>"), "Gruppenname muss escaped sein");
        assertTrue(r.body().contains("&lt;script&gt;alert(1)&lt;/script&gt;"));
        assertFalse(r.body().contains("<b>Mallory</b>"));
        assertFalse(r.body().contains("{{"), "Platzhalter ersetzt");
        assertEquals("no-store", r.headers().firstValue("Cache-Control").orElse(""));
        assertEquals("no-referrer", r.headers().firstValue("Referrer-Policy").orElse(""));
        assertTrue(r.headers().firstValue("Content-Security-Policy").orElse("").contains("connect-src 'self'"));
    }

    @Test
    void unknownOrMalformedTokensGet404() throws Exception {
        assertEquals(404, get("/s/" + "a".repeat(43)).statusCode());
        assertEquals(404, get("/s/zu-kurz").statusCode());
        assertEquals(404, get("/s/").statusCode());
        assertEquals(404, get("/s/../../etc/passwd").statusCode());
        assertEquals(404, post("/s/" + "a".repeat(43) + "/audio", new byte[2]).statusCode());
    }

    @Test
    void audioFlowAndValidation() throws Exception {
        LiveStream s = create("A", "G");
        String audio = "/s/" + s.token() + "/audio";
        assertEquals(400, post(audio, new byte[0]).statusCode());
        assertEquals(400, post(audio, new byte[3]).statusCode(), "ungerade Länge");
        assertEquals(413, post(audio, new byte[WebShareServer.MAX_BODY + 2]).statusCode());
        assertEquals(0, connects.get(), "ungültige Blöcke lösen keinen Connect aus");

        assertEquals(204, post(audio, new byte[9600]).statusCode());
        assertEquals(204, post(audio, new byte[9600]).statusCode());
        assertEquals(1, connects.get(), "Connect nur beim ersten Block");
        assertEquals(19200, s.bufferedBytes());
        assertEquals(405, get(audio).statusCode());
    }

    @Test
    void rejectedConnectEndsStream() throws Exception {
        rejectWith = "Du bist nicht mehr in der Voice-Chat-Gruppe.";
        LiveStream s = create("A", "G");
        HttpResponse<String> r = post("/s/" + s.token() + "/audio", new byte[9600]);
        assertEquals(403, r.statusCode());
        assertTrue(r.body().contains("Voice-Chat-Gruppe"));
        assertTrue(s.isEnded());
        assertEquals(404, post("/s/" + s.token() + "/audio", new byte[9600]).statusCode());
    }

    @Test
    void stopEndsStreamAndLaterBlocksAreGone() throws Exception {
        LiveStream s = create("A", "G");
        assertEquals(204, post("/s/" + s.token() + "/audio", new byte[9600]).statusCode());
        assertEquals(204, post("/s/" + s.token() + "/stop", new byte[0]).statusCode());
        assertTrue(s.isEnded());
        assertEquals(404, post("/s/" + s.token() + "/audio", new byte[9600]).statusCode());
    }

    @Test
    void endedByGameSideReturns410() throws Exception {
        LiveStream s = create("A", "G");
        assertEquals(204, post("/s/" + s.token() + "/audio", new byte[9600]).statusCode());
        s.end(); // z. B. /music skip
        assertEquals(410, post("/s/" + s.token() + "/audio", new byte[9600]).statusCode());
        assertEquals(404, get("/s/" + s.token()).statusCode(), "Seite eines beendeten Links ist abgelaufen");
    }

    @Test
    void newShareRevokesOldLinkOfSamePlayer() throws Exception {
        UUID player = UUID.randomUUID();
        LiveStream a = server.create(player, "A", UUID.randomUUID(), "G", null);
        LiveStream b = server.create(player, "A", UUID.randomUUID(), "G", null);
        assertTrue(a.isEnded());
        assertNotEquals(a.token(), b.token());
        assertEquals(404, get("/s/" + a.token()).statusCode());
        assertEquals(200, get("/s/" + b.token()).statusCode());
        assertTrue(b.token().length() >= 43, "256 Bit Token");
    }

    @Test
    void worksOverTls(@TempDir Path dir) throws Exception {
        Path ks = dir.resolve("ks.p12");
        Process p = new ProcessBuilder("keytool", "-genkeypair", "-alias", "t", "-keyalg", "RSA", "-keysize", "2048",
                "-storetype", "PKCS12", "-keystore", ks.toString(), "-storepass", "changeit", "-dname", "CN=localhost",
                "-validity", "2", "-ext", "san=dns:localhost,ip:127.0.0.1").redirectErrorStream(true).start();
        assertEquals(0, p.waitFor(), new String(p.getInputStream().readAllBytes()));

        WebShareServer tls = new WebShareServer("127.0.0.1", 0, WebShareServer.sslContext(ks, "changeit"), s -> null);
        tls.start();
        try {
            SSLContext trustAll = SSLContext.getInstance("TLS");
            trustAll.init(null, new TrustManager[]{new X509TrustManager() {
                public void checkClientTrusted(X509Certificate[] c, String a) { }
                public void checkServerTrusted(X509Certificate[] c, String a) { }
                public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }}, null);
            HttpClient https = HttpClient.newBuilder().sslContext(trustAll).build();
            LiveStream s = tls.create(UUID.randomUUID(), "A", UUID.randomUUID(), "G", null);
            HttpResponse<String> r = https.send(HttpRequest.newBuilder(URI.create("https://127.0.0.1:" + tls.port() + "/s/" + s.token())).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, r.statusCode());
        } finally {
            tls.stop();
        }
    }

    @Test
    void selfSignedCertIsGeneratedReusedAndServesTls(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("webshare-selfsigned.p12");
        SSLContext first = SelfSignedCert.loadOrCreate(file);
        assertTrue(Files.size(file) > 0);
        byte[] bytes = Files.readAllBytes(file);
        SelfSignedCert.loadOrCreate(file);
        assertArrayEquals(bytes, Files.readAllBytes(file), "bestehendes Zertifikat wird wiederverwendet (stabile Browser-Ausnahme)");

        java.security.KeyStore ks = java.security.KeyStore.getInstance("PKCS12");
        try (var in = Files.newInputStream(file)) {
            ks.load(in, "voicechatmusik".toCharArray());
        }
        X509Certificate cert = (X509Certificate) ks.getCertificate("webshare");
        cert.checkValidity();
        assertTrue(cert.getNotAfter().getTime() - System.currentTimeMillis() > 3000L * 24 * 3600 * 1000);
        assertEquals(3, cert.getVersion());
        assertEquals("SHA256withECDSA", cert.getSigAlgName());
        assertTrue(cert.getSubjectAlternativeNames().stream().anyMatch(e -> "localhost".equals(e.get(1))));
        assertEquals(-1, cert.getBasicConstraints(), "kein CA-Zertifikat");
        assertTrue(cert.getExtendedKeyUsage().contains("1.3.6.1.5.5.7.3.1"));

        WebShareServer tls = new WebShareServer("127.0.0.1", 0, first, s -> null);
        tls.start();
        try {
            SSLContext trustAll = SSLContext.getInstance("TLS");
            trustAll.init(null, new TrustManager[]{new X509TrustManager() {
                public void checkClientTrusted(X509Certificate[] c, String a) { }
                public void checkServerTrusted(X509Certificate[] c, String a) { }
                public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }}, null);
            LiveStream s = tls.create(UUID.randomUUID(), "A", UUID.randomUUID(), "G", null);
            for (String host : new String[]{"127.0.0.1", "localhost"}) { // mit und ohne SNI
                HttpClient https = HttpClient.newBuilder().sslContext(trustAll).build();
                HttpResponse<String> r = https.send(HttpRequest.newBuilder(URI.create("https://" + host + ":" + tls.port() + "/s/" + s.token())).build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(200, r.statusCode(), host);
            }
        } finally {
            tls.stop();
        }
    }

    @Test
    void numberedBlocksAreAcceptedInAnyOrder() throws Exception {
        LiveStream s = create("A", "G");
        String audio = "/s/" + s.token() + "/audio";
        assertEquals(204, post(audio + "?seq=1", new byte[9600]).statusCode());
        assertEquals(204, post(audio + "?seq=0", new byte[9600]).statusCode());
        assertEquals(19200, s.bufferedBytes(), "beide Blöcke sind angekommen und eingereiht");
        assertEquals(400, post(audio + "?seq=abc", new byte[9600]).statusCode());
        assertEquals(1, connects.get());
    }

    @Test
    void pageExplainsStepsAndOffersVolumeControl() throws Exception {
        LiveStream s = create("Anna", "Bandraum");
        String body = get("/s/" + s.token()).body();
        for (String must : new String[]{
                "Hallo <b>Anna</b>", "„Bandraum“", "Du musst nichts installieren",
                "Tab-Audio teilen", "Systemaudio teilen", "Chrome-Tab", "Ton teilen",   // Anleitung + Bild
                "id=\"volume\"", "type=\"range\"", "max=\"200\"",                    // Lautstärkeregler
                "Firefox", "Handy", "Häufige Fragen", "Link kopieren", "iTunes", "music.apple.com", "doppelt hören", "Gesamter Bildschirm", "nur iTunes"}) {
            assertTrue(body.contains(must), "Seite enthält nicht: " + must);
        }
    }

    @Test
    void sourceParameterDecidesWhetherWholePcSoundIsShared() throws Exception {
        LiveStream tab = create("A", "G");
        assertEquals(204, post("/s/" + tab.token() + "/audio?seq=0&src=tab", new byte[9600]).statusCode());
        assertFalse(tab.systemAudio(), "Browser-Tab enthält keine Minecraft-Stimmen");

        LiveStream pc = create("B", "G");
        assertEquals(204, post("/s/" + pc.token() + "/audio?seq=0&src=system", new byte[9600]).statusCode());
        assertTrue(pc.systemAudio());

        LiveStream unknown = create("C", "G");
        assertEquals(204, post("/s/" + unknown.token() + "/audio?seq=0", new byte[9600]).statusCode());
        assertTrue(unknown.systemAudio(), "ohne Angabe sicherheitshalber wie ganzer PC-Ton behandeln");

        // später kann die Quelle nicht mehr umgestellt werden
        assertEquals(204, post("/s/" + pc.token() + "/audio?seq=1&src=tab", new byte[9600]).statusCode());
        assertTrue(pc.systemAudio());
    }

    private WebShareServer serverWith(WholePcAudio mode) throws Exception {
        WebShareServer srv = new WebShareServer("127.0.0.1", 0, null, x -> null, () -> mode);
        srv.start();
        return srv;
    }

    private HttpResponse<String> postTo(WebShareServer srv, String path, byte[] body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + srv.port() + path))
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void wholePcAudioIsRejectedInBlockModeButTabIsFine() throws Exception {
        WebShareServer srv = serverWith(WholePcAudio.BLOCK);
        try {
            LiveStream ok = srv.create(UUID.randomUUID(), "A", UUID.randomUUID(), "G", null);
            assertEquals(204, postTo(srv, "/s/" + ok.token() + "/audio?seq=0&src=tab", new byte[9600]).statusCode());
            assertFalse(ok.systemAudio(), "ein Browser-Tab enthält keine Minecraft-Stimmen");
            // Ein Fenster liefert in Browsern keinen sauberen Einzel-Ton (windowAudio ist nur ein Hinweis) -> wie ganzer PC-Ton behandeln
            for (String query : new String[]{"?seq=0&src=window", "?seq=0&src=system", "?seq=0&src=device", "?seq=0"}) {
                LiveStream bad = srv.create(UUID.randomUUID(), "B", UUID.randomUUID(), "G", null);
                HttpResponse<String> r = postTo(srv, "/s/" + bad.token() + "/audio" + query, new byte[9600]);
                assertEquals(403, r.statusCode(), query);
                assertTrue(r.body().contains("doppelt"), "Erklärung für den Nutzer: " + r.body());
                assertFalse(bad.isEnded(), "Link bleibt gültig, damit der Nutzer es gleich mit einem Browser-Tab versuchen kann");
                assertEquals(0, bad.bufferedBytes(), "abgelehnter Ton wird nicht eingereiht");
            }
        } finally {
            srv.stop();
        }
    }

    @Test
    void muteAndAllowModesAcceptWholePcAudio() throws Exception {
        for (WholePcAudio mode : new WholePcAudio[]{WholePcAudio.MUTE, WholePcAudio.ALLOW}) {
            WebShareServer srv = serverWith(mode);
            try {
                LiveStream s = srv.create(UUID.randomUUID(), "A", UUID.randomUUID(), "G", null);
                assertEquals(204, postTo(srv, "/s/" + s.token() + "/audio?seq=0&src=system", new byte[9600]).statusCode(), mode.name());
                assertTrue(s.systemAudio());
            } finally {
                srv.stop();
            }
        }
    }

    @Test
    void pageKnowsTheConfiguredModeAndAsksOnlyForTabAndWindowAudioWhenBlocked() throws Exception {
        for (WholePcAudio mode : WholePcAudio.values()) {
            WebShareServer srv = serverWith(mode);
            try {
                LiveStream s = srv.create(UUID.randomUUID(), "A", UUID.randomUUID(), "G", null);
                String page = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + srv.port() + "/s/" + s.token())).build(),
                        HttpResponse.BodyHandlers.ofString()).body();
                assertTrue(page.contains("const WHOLE_PC = '" + mode.id() + "'"), mode.name());
                assertFalse(page.contains("{{"), "alle Platzhalter ersetzt");
                assertFalse(page.contains("windowAudio"), "windowAudio ist nur ein Hinweis und wird von Browsern nicht zuverlässig umgesetzt");
            } finally {
                srv.stop();
            }
        }
    }

    @Test
    void wholePcAudioConfigParsing() {
        assertEquals(WholePcAudio.MUTE, WholePcAudio.parse(null), "Standard: erlaubt, aber ohne Doppelstimmen");
        assertEquals(WholePcAudio.MUTE, WholePcAudio.parse("quatsch"));
        assertEquals(WholePcAudio.MUTE, WholePcAudio.parse(" Mute "));
        assertEquals(WholePcAudio.ALLOW, WholePcAudio.parse("ALLOW"));
        assertEquals(WholePcAudio.BLOCK, WholePcAudio.parse("block"));
    }

    @Test
    void onlyOnePersonPerGroupCanShareAtATime() throws Exception {
        UUID group = UUID.randomUUID();
        LiveStream anna = server.create(UUID.randomUUID(), "Anna", group, "Band", null);
        LiveStream ben = server.create(UUID.randomUUID(), "Ben", group, "Band", null);
        LiveStream other = server.create(UUID.randomUUID(), "Carla", UUID.randomUUID(), "Andere Gruppe", null);

        assertEquals(204, post("/s/" + anna.token() + "/audio?seq=0&src=tab", new byte[9600]).statusCode());
        assertNotNull(server.activeSharer(group, ben.playerId()), "Anna teilt jetzt");
        assertNull(server.activeSharer(group, anna.playerId()), "für Anna selbst gibt es keinen anderen Teilenden");

        HttpResponse<String> denied = post("/s/" + ben.token() + "/audio?seq=0&src=tab", new byte[9600]);
        assertEquals(403, denied.statusCode());
        assertTrue(denied.body().contains("Anna"), "Meldung nennt den aktuellen Teilenden: " + denied.body());
        assertTrue(denied.body().contains("nur eine Person gleichzeitig"));
        assertEquals(0, ben.bufferedBytes(), "abgelehnter Ton wird nicht eingereiht");
        assertFalse(ben.isEnded(), "Link bleibt gültig, Ben kann es später noch einmal versuchen");

        // eine andere Gruppe ist nicht betroffen
        assertEquals(204, post("/s/" + other.token() + "/audio?seq=0&src=tab", new byte[9600]).statusCode());

        // Anna beendet -> Ben darf mit demselben Link
        assertEquals(204, post("/s/" + anna.token() + "/stop", new byte[0]).statusCode());
        assertEquals(204, post("/s/" + ben.token() + "/audio?seq=0&src=tab", new byte[9600]).statusCode());
    }

    @Test
    void unusedLinksOfOthersDoNotBlockTheGroup() throws Exception {
        UUID group = UUID.randomUUID();
        server.create(UUID.randomUUID(), "Nur-Link", group, "G", null);   // Link erzeugt, aber nie benutzt
        LiveStream ben = server.create(UUID.randomUUID(), "Ben", group, "G", null);
        assertEquals(204, post("/s/" + ben.token() + "/audio?seq=0&src=tab", new byte[9600]).statusCode());
    }

    @Test
    void simultaneousFirstBlocksInTheSameGroupLetExactlyOneWin() throws Exception {
        UUID group = UUID.randomUUID();
        int n = 6;
        java.util.List<LiveStream> streams = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) {
            streams.add(server.create(UUID.randomUUID(), "P" + i, group, "G", null));
        }
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(n);
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        java.util.List<java.util.concurrent.Future<Integer>> results = new java.util.ArrayList<>();
        for (LiveStream s : streams) {
            results.add(pool.submit(() -> {
                go.await();
                return post("/s/" + s.token() + "/audio?seq=0&src=tab", new byte[9600]).statusCode();
            }));
        }
        go.countDown();
        int ok = 0, denied = 0;
        for (java.util.concurrent.Future<Integer> f : results) {
            int code = f.get(20, java.util.concurrent.TimeUnit.SECONDS);
            if (code == 204) {
                ok++;
            } else if (code == 403) {
                denied++;
            }
        }
        pool.shutdownNow();
        assertEquals(1, ok, "genau eine Übertragung pro Gruppe");
        assertEquals(n - 1, denied);
        assertEquals(1, connects.get(), "nur der Gewinner schaltet sich in die Sitzung");
    }
}
