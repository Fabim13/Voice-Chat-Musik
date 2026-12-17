package de.voicechatmusik;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.text.SimpleDateFormat;
import java.time.Duration;
import java.util.Date;
import java.util.TimeZone;

/**
 * Erzeugt beim ersten Start automatisch ein selbstsigniertes TLS-Zertifikat (EC P-256, 10 Jahre) und legt es im Plugin-Ordner ab.
 * Reine JDK-Funktionen, keine Zusatzprogramme oder Bibliotheken nötig. Das Zertifikat bleibt stabil, damit Browser
 * die einmal bestätigte Ausnahme behalten.
 */
final class SelfSignedCert {

    private static final String PASSWORD = "voicechatmusik";
    private static final String ALIAS = "webshare";

    private SelfSignedCert() {
    }

    static SSLContext loadOrCreate(Path file) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        boolean valid = false;
        if (Files.isRegularFile(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                ks.load(in, PASSWORD.toCharArray());
                X509Certificate cert = (X509Certificate) ks.getCertificate(ALIAS);
                valid = cert != null && cert.getNotAfter().getTime() - System.currentTimeMillis() > Duration.ofDays(30).toMillis();
            } catch (Exception broken) {
                valid = false;
            }
        }
        if (!valid) {
            ks = create();
            Files.createDirectories(file.toAbsolutePath().getParent());
            try (OutputStream out = Files.newOutputStream(file)) {
                ks.store(out, PASSWORD.toCharArray());
            }
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, PASSWORD.toCharArray());
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        return ctx;
    }

    static KeyStore create() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair pair = gen.generateKeyPair();

        byte[] tbs = tbsCertificate(pair);
        Signature sig = Signature.getInstance("SHA256withECDSA");
        sig.initSign(pair.getPrivate());
        sig.update(tbs);
        byte[] signature = sig.sign();

        byte[] bitString = new byte[signature.length + 1]; // führendes 0x00 = keine ungenutzten Bits
        System.arraycopy(signature, 0, bitString, 1, signature.length);
        byte[] certDer = seq(tbs, ecdsaSha256(), der(0x03, bitString));

        X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new java.io.ByteArrayInputStream(certDer));
        cert.verify(pair.getPublic()); // Selbsttest: Signatur muss stimmen

        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        ks.setKeyEntry(ALIAS, pair.getPrivate(), PASSWORD.toCharArray(), new java.security.cert.Certificate[]{cert});
        return ks;
    }

    private static byte[] tbsCertificate(KeyPair pair) throws Exception {
        SimpleDateFormat utc = new SimpleDateFormat("yyMMddHHmmss'Z'");
        utc.setTimeZone(TimeZone.getTimeZone("UTC"));
        long now = System.currentTimeMillis();
        byte[] notBefore = der(0x17, utc.format(new Date(now - Duration.ofDays(1).toMillis())).getBytes(StandardCharsets.US_ASCII));
        byte[] notAfter = der(0x17, utc.format(new Date(now + Duration.ofDays(3650).toMillis())).getBytes(StandardCharsets.US_ASCII));

        BigInteger serial = new BigInteger(120, new SecureRandom()).add(BigInteger.ONE);
        byte[] name = seq(der(0x31, seq(oid(0x55, 0x04, 0x03), der(0x0C, "VoiceChatMusik".getBytes(StandardCharsets.UTF_8)))));

        byte[] san = seq(
                oid(0x55, 0x1D, 0x11),
                der(0x04, seq(der(0x82, "localhost".getBytes(StandardCharsets.US_ASCII)), der(0x87, new byte[]{127, 0, 0, 1}))));
        byte[] basicConstraints = seq(oid(0x55, 0x1D, 0x13), der(0x01, new byte[]{(byte) 0xFF}), der(0x04, seq()));
        byte[] extKeyUsage = seq(oid(0x55, 0x1D, 0x25),
                der(0x04, seq(oid(0x2B, 0x06, 0x01, 0x05, 0x05, 0x07, 0x03, 0x01))));
        byte[] extensions = der(0xA3, seq(basicConstraints, extKeyUsage, san));

        return seq(
                der(0xA0, der(0x02, new byte[]{2})),           // version v3
                der(0x02, serial.toByteArray()),
                ecdsaSha256(),
                name,
                seq(notBefore, notAfter),
                name,
                pair.getPublic().getEncoded(),                  // SubjectPublicKeyInfo (bereits DER)
                extensions);
    }

    // ---------- minimaler DER-Encoder ----------

    private static byte[] ecdsaSha256() {
        return seq(oid(0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x04, 0x03, 0x02));
    }

    private static byte[] oid(int... bytes) {
        byte[] b = new byte[bytes.length];
        for (int i = 0; i < bytes.length; i++) {
            b[i] = (byte) bytes[i];
        }
        return der(0x06, b);
    }

    private static byte[] seq(byte[]... parts) {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            content.writeBytes(p);
        }
        return der(0x30, content.toByteArray());
    }

    private static byte[] der(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        int len = content.length;
        if (len < 128) {
            out.write(len);
        } else if (len < 256) {
            out.write(0x81);
            out.write(len);
        } else {
            out.write(0x82);
            out.write(len >> 8);
            out.write(len & 0xFF);
        }
        out.writeBytes(content);
        return out.toByteArray();
    }
}
