package de.voicechatmusik;

/** Liefert 20-ms-Frames (960 Samples, 48 kHz, mono, 16 Bit little endian = 1920 Bytes). */
interface AudioSource extends AutoCloseable {

    byte[] EMPTY = new byte[0];

    /** Nächster Frame; {@link #EMPTY} wenn gerade nichts bereit ist (Puffern); null am Ende des Titels. */
    byte[] nextFrame() throws Exception;

    /** Anzeigename, sobald bekannt (sonst null). */
    default String title() {
        return null;
    }

    @Override
    void close();
}
