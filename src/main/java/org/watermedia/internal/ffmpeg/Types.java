package org.watermedia.internal.ffmpeg;

import org.watermedia.api.util.SampleType;
import org.watermedia.api.util.Track;

import java.util.List;

/**
 * The records the FFmpeg side and the shared side exchange: no FFmpeg type appears in any of them,
 * so the shared class loader can build and read them without linking the bindings.
 */
public final class Types {
    private Types() {}

    /** A Vulkan device reference handed to the decoder and whether libplacebo runs on it. */
    public record Device(Object ref, boolean filters) {}

    /** Interleaved PCM layout an audio engine takes. */
    public record Pcm(SampleType type, int channels) {}

    /** Video stream geometry, pixel format and color tags of an opened input. */
    public record VideoInfo(int format, int width, int height, int colorspace, int colorRange,
                            int chromaLocation, int colorTrc, int colorPrimaries) {}

    /**
     * The audio a player wants from a run: the source's separate {@code tracks}, the origin to play,
     * the {@code stream} inside it (-1 for the best one) and the {@code language} the pick matches.
     */
    public record AudioChoice(List<Track> tracks, int track, int stream, String language) {
        /** Origin of the main input's own audio. */
        public static final int MAIN = -1;
        /** Origin left to the decoder: the separate track of the language, else the first one, else the main input. */
        public static final int AUTO = -2;

        public AudioChoice {
            tracks = tracks == null ? List.of() : List.copyOf(tracks);
        }
    }

    /** An audio stream of an opened input: its origin, its index there, its name and its language tag, or null. */
    public record AudioStream(int track, int stream, String name, String lang) {}
}
