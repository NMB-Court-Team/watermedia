package org.watermedia.internal.ffmpeg;

/**
 * Per-player frame preparation state: the scaler context, the destination frame and the download
 * buffer. One instance serves one player, on its playback thread, and must be closed with it.
 */
public interface Scaler extends AutoCloseable {
    /**
     * Returns a frame the engine can upload: downloaded to memory when it lives in a hardware
     * surface, scaled or converted when the engine refuses its layout or the target size differs.
     * The returned frame may be {@code source} itself; it stays valid until the next call.
     *
     * @return the uploadable frame, or null when it can neither be kept nor converted
     */
    Frame prepare(Frame source, int width, int height, Supports supports);

    /** Releases the native conversion state; not reusable afterwards. */
    @Override
    void close();
}
