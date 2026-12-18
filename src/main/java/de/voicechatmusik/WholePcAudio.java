package de.voicechatmusik;

import java.util.Locale;

/**
 * Was passiert, wenn jemand den GANZEN PC-Ton teilt (Bildschirm/Systemton, Stereomix)? Darin stecken auch die Stimmen der Gruppe
 * aus Minecraft, die verzögert zurückkämen, sodass sich alle doppelt hören.
 * <ul>
 *   <li>{@link #BLOCK} (Standard): nicht erlaubt. Geteilt werden dürfen nur ein Browser-Tab oder ein einzelnes Fenster –
 *       dann hört der Teilende die Gruppe normal und niemand hört sich doppelt.</li>
 *   <li>{@link #MUTE}: erlaubt, aber der Teilende hört die Stimmen der anderen nicht, solange er so überträgt.</li>
 *   <li>{@link #ALLOW}: erlaubt, ohne Gegenmaßnahme (Stimmen kommen verzögert zurück).</li>
 * </ul>
 */
enum WholePcAudio {
    BLOCK, MUTE, ALLOW;

    static WholePcAudio parse(String value) {
        if (value == null) {
            return BLOCK;
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return BLOCK;
        }
    }

    String id() {
        return name().toLowerCase(Locale.ROOT);
    }
}
