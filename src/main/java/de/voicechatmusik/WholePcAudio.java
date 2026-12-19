package de.voicechatmusik;

import java.util.Locale;

/**
 * Was passiert, wenn jemand den GANZEN PC-Ton teilt (Bildschirm/Systemton, Stereomix)? Darin stecken auch die Stimmen der Gruppe
 * aus Minecraft, die verzögert zurückkämen, sodass sich alle doppelt hören.
 * <ul>
 *   <li>{@link #BLOCK}: nicht erlaubt. Geteilt werden darf nur ein Browser-Tab – dann hört der Teilende die Gruppe normal
 *       und niemand hört sich doppelt. (Ein einzelnes Programm wie iTunes kann ein Browser nicht allein übertragen.)</li>
 *   <li>{@link #MUTE} (Standard): erlaubt, aber der Teilende hört die Stimmen der anderen nicht, solange er so überträgt.</li>
 *   <li>{@link #ALLOW}: erlaubt, ohne Gegenmaßnahme (Stimmen kommen verzögert zurück).</li>
 * </ul>
 */
enum WholePcAudio {
    BLOCK, MUTE, ALLOW;

    static WholePcAudio parse(String value) {
        if (value == null) {
            return MUTE;
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return MUTE;
        }
    }

    String id() {
        return name().toLowerCase(Locale.ROOT);
    }
}
