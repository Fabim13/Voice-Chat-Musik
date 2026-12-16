package de.voicechatmusik;

import com.sedmelluq.discord.lavaplayer.format.Pcm16AudioDataFormat;
import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.event.AudioEventAdapter;
import com.sedmelluq.discord.lavaplayer.source.bandcamp.BandcampAudioSourceManager;
import com.sedmelluq.discord.lavaplayer.source.http.HttpAudioSourceManager;
import com.sedmelluq.discord.lavaplayer.source.soundcloud.SoundCloudAudioSourceManager;
import com.sedmelluq.discord.lavaplayer.source.vimeo.VimeoAudioSourceManager;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackEndReason;
import com.sedmelluq.discord.lavaplayer.track.playback.AudioFrame;
import dev.lavalink.youtube.YoutubeAudioSourceManager;
import org.bukkit.configuration.ConfigurationSection;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/** YouTube, SoundCloud und direkte Links über Lavaplayer. Ausgabe direkt als PCM 48 kHz mono. */
final class LavaSupport {

    private final AudioPlayerManager manager = new DefaultAudioPlayerManager();

    LavaSupport(ConfigurationSection youtubeConfig, Logger log) {
        manager.getConfiguration().setOutputFormat(new Pcm16AudioDataFormat(2, 48000, 960, false));

        YoutubeAudioSourceManager youtube = new YoutubeAudioSourceManager();
        if (youtubeConfig != null && youtubeConfig.getBoolean("oauth", false)) {
            String token = youtubeConfig.getString("oauth-refresh-token", "");
            if (token == null || token.isBlank()) {
                log.warning("YouTube-OAuth aktiv: Folge den Anweisungen (Google-Login-Code) in dieser Konsole, danach den refresh token in die config.yml eintragen.");
                youtube.useOauth2(null, false);
            } else {
                youtube.useOauth2(token, true);
            }
        }
        manager.registerSourceManager(youtube);
        // Nur die Quellen, die wir brauchen. (Twitch & Co. würden beim Start blockierend ins Netz gehen.)
        manager.registerSourceManager(SoundCloudAudioSourceManager.createDefault());
        manager.registerSourceManager(new BandcampAudioSourceManager());
        manager.registerSourceManager(new VimeoAudioSourceManager());
        manager.registerSourceManager(new HttpAudioSourceManager());
    }

    /**
     * Löst einen Link oder ytsearch:/scsearch: auf (blockierend, nicht im Hauptthread aufrufen).
     * Suche -> erster Treffer; Link mit gewähltem Titel -> nur dieser Titel; reine Playlist -> alle Titel.
     */
    List<AudioTrack> resolve(String identifier) throws Exception {
        CompletableFuture<List<AudioTrack>> result = new CompletableFuture<>();
        manager.loadItem(identifier, new AudioLoadResultHandler() {
            @Override
            public void trackLoaded(AudioTrack track) {
                result.complete(List.of(track));
            }

            @Override
            public void playlistLoaded(AudioPlaylist playlist) {
                List<AudioTrack> tracks = playlist.getTracks();
                if (tracks.isEmpty()) {
                    result.completeExceptionally(new IllegalStateException("Die Playlist ist leer."));
                } else if (playlist.isSearchResult()) {
                    result.complete(List.of(tracks.get(0)));
                } else if (playlist.getSelectedTrack() != null) {
                    result.complete(List.of(playlist.getSelectedTrack()));
                } else {
                    result.complete(List.copyOf(tracks));
                }
            }

            @Override
            public void noMatches() {
                result.completeExceptionally(new IllegalStateException("Nichts gefunden."));
            }

            @Override
            public void loadFailed(FriendlyException e) {
                result.completeExceptionally(e);
            }
        });

        try {
            return result.get(60, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new Exception(cause.getMessage() != null ? cause.getMessage() : cause.toString(), cause);
        }
    }

    AudioSource open(AudioTrack track) {
        // makeClone: derselbe Titel kann mehrfach gespielt werden (loop, erneutes Einreihen)
        return new LavaSource(manager.createPlayer(), track.makeClone());
    }

    void shutdown() {
        manager.shutdown();
    }

    private static final class LavaSource implements AudioSource {

        private final AudioPlayer player;
        private final AudioTrack track;
        private volatile boolean ended;
        private volatile Throwable error;

        LavaSource(AudioPlayer player, AudioTrack track) {
            this.player = player;
            this.track = track;
            player.addListener(new AudioEventAdapter() {
                @Override
                public void onTrackException(AudioPlayer p, AudioTrack t, FriendlyException exception) {
                    error = exception;
                }

                @Override
                public void onTrackEnd(AudioPlayer p, AudioTrack t, AudioTrackEndReason reason) {
                    ended = true;
                }
            });
            player.playTrack(track);
        }

        @Override
        public byte[] nextFrame() throws Exception {
            AudioFrame frame = player.provide();
            if (frame != null) {
                return downmix(frame.getData());
            }
            if (ended) {
                if (error != null) {
                    throw new Exception(error.getMessage() != null ? error.getMessage() : error.toString());
                }
                return null;
            }
            return EMPTY;
        }

        /** Stereo (L/R interleaved, 16 Bit LE) -> Mono, wie es der Voice Chat braucht. */
        private static byte[] downmix(byte[] stereo) {
            int frames = stereo.length / 4;
            byte[] mono = new byte[frames * 2];
            for (int i = 0; i < frames; i++) {
                int l = (short) ((stereo[i * 4] & 0xFF) | (stereo[i * 4 + 1] << 8));
                int r = (short) ((stereo[i * 4 + 2] & 0xFF) | (stereo[i * 4 + 3] << 8));
                int m = (l + r) / 2;
                mono[i * 2] = (byte) m;
                mono[i * 2 + 1] = (byte) (m >> 8);
            }
            return mono;
        }

        @Override
        public String title() {
            return Track.ofOnline(track).title();
        }

        @Override
        public void close() {
            player.destroy();
        }
    }
}
