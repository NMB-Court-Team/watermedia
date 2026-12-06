package org.watermedia.internal.ffmpeg;

import org.watermedia.api.util.SampleType;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;

/**
 * Callbacks the decoder makes into the player: the network cache, the audio format negotiation and
 * the open, duration and failure reports. Every call runs on one of the decoder's threads.
 */
public interface DecoderHost {
    /** Returns the cached copy of {@code uri}, or null to open it remotely; may block. */
    Path cached(URI uri) throws IOException;

    /** Formats the player's audio engine for a source and returns the PCM it takes, or null to drop the audio. */
    Types.Pcm audio(SampleType type, int channels, int rate);

    /** Reports the duration of the input in milliseconds (0 when unknown, as live) each time it is probed. */
    void duration(long ms);

    /** Reports the open input before anything of it is read or decoded. */
    void opened(Decoder decoder);

    /** Reports why the input could not open or keep playing; never called for an abort. */
    void failed(Throwable cause);
}
