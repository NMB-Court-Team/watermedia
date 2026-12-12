package org.watermedia.api.player;

import org.watermedia.api.util.SampleType;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Observes the decoded PCM a media player hands to the sound engine.
 * <p>
 * The sound engine calls the tap once for every chunk it queues, on the thread that feeds the engine,
 * after the chunk has been queued on every source and before the engine counts it towards
 * {@link ALEngine#pendingMillis()}: read inside the call, that value still excludes this chunk.
 * The buffer is a read-only duplicate of live engine memory:
 * read it during the call, copy whatever must outlive the call, and never keep the reference.
 * <p>
 * Every chunk comes with the position of its first sample on the media timeline, so an observer can tell
 * where the queued audio sits in the media instead of guessing it from the order of the chunks.
 * <p>
 * Install it on one engine with {@link ALEngine#pcmTap(PcmTap)}. A tap that throws is logged and then
 * ignored so a faulty observer can never break audio playback.
 */
@FunctionalInterface
public interface PcmTap {

    /**
     * Position reported for a chunk whose caller does not know where it sits on a media timeline, such as a
     * host feeding PCM of its own.
     */
    long UNKNOWN_POSITION = Long.MIN_VALUE;

    /**
     * Receives one decoded chunk.
     *
     * @param pcm            interleaved samples in {@code type}, duplicate positioned at the start of the chunk
     * @param channels       channel count of the chunk (1 for mono, 2 for stereo)
     * @param sampleRate     sample rate of the chunk in hertz
     * @param type           component type of one single-channel sample
     * @param positionMillis position of the chunk's first sample on the media timeline, in milliseconds, or
     *                       {@link #UNKNOWN_POSITION} when the caller does not know it
     */
    void onPcm(ByteBuffer pcm, int channels, int sampleRate, SampleType type, long positionMillis);

    /**
     * Returns a native-order read-only duplicate of {@code pcm} positioned at the start of the chunk,
     * which is the layout the engine uploads to OpenAL.
     */
    static ByteBuffer view(final ByteBuffer pcm) {
        return pcm.duplicate().order(ByteOrder.nativeOrder()).asReadOnlyBuffer();
    }
}
