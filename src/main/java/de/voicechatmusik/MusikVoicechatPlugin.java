package de.voicechatmusik;

import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.events.EntitySoundPacketEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.LocationalSoundPacketEvent;
import de.maxhenkel.voicechat.api.events.StaticSoundPacketEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStoppedEvent;
import de.maxhenkel.voicechat.api.VolumeCategory;

/** Einstiegspunkt für die Simple-Voice-Chat-API. */
public final class MusikVoicechatPlugin implements VoicechatPlugin {

    static final String CATEGORY_ID = "music";

    private final MusicManager manager;

    MusikVoicechatPlugin(MusicManager manager) {
        this.manager = manager;
    }

    @Override
    public String getPluginId() {
        return "voicechat_musik";
    }

    @Override
    public void initialize(VoicechatApi api) {
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        registration.registerEvent(VoicechatServerStartedEvent.class, this::onStarted);
        registration.registerEvent(VoicechatServerStoppedEvent.class, e -> manager.setApi(null));
        // Gruppen-Stimmen laufen als Static-, Nähe-Stimmen als Entity-/Locational-Pakete; pro Empfänger abbrechbar
        registration.registerEvent(StaticSoundPacketEvent.class, e -> manager.voiceMute().filter(e));
        registration.registerEvent(EntitySoundPacketEvent.class, e -> manager.voiceMute().filter(e));
        registration.registerEvent(LocationalSoundPacketEvent.class, e -> manager.voiceMute().filter(e));
    }

    private void onStarted(VoicechatServerStartedEvent event) {
        VoicechatServerApi api = event.getVoicechat();
        // Eigene Lautstärke-Kategorie: Spieler können "Musik" im Voice-Chat-Menü separat regeln.
        VolumeCategory category = api.volumeCategoryBuilder()
                .setId(CATEGORY_ID)
                .setName("Musik")
                .setDescription("Musik aus VoiceChatMusik")
                .build();
        api.registerVolumeCategory(category);
        manager.setApi(api);
        manager.logStartup();
    }
}
