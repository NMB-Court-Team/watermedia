package org.watermedia.internal.ffmpeg;

import org.watermedia.api.player.Colorimetry;
import java.nio.ByteBuffer;

/**
 * One decoded frame or audio buffer, as the FFmpeg side hands it over.
 *
 * <p>Instances belong to their producer and are recycled: a frame stays valid between
 * {@link FrameSource#peek()} and {@link FrameSource#next()}, and a frame returned by
 * {@link Ffmpeg#prepare} stays valid until that same call releases it. The planes are direct
 * buffers over the native memory FFmpeg owns, never copies, so they must be read (or copied)
 * before the frame is consumed.
 *
 * <p>No FFmpeg type appears here on purpose: the shared class loader must be able to name every
 * frame member without linking the bindings, which live in the isolated loader.
 */
public interface Frame {
    /** Visible width in pixels. */
    int width();

    /** Visible height in pixels. */
    int height();

    /** FFmpeg pixel format of the planes (or of the audio samples). */
    int format();

    /** Number of readable planes; audio frames carry one. */
    int planes();

    /** Direct buffer view of a plane, starting at its first byte and bounded by its stride times its rows. */
    ByteBuffer plane(int plane);

    /** Bytes per line of a plane, padding included. */
    int lineSize(int plane);

    /** Presentation timestamp in milliseconds. */
    long ptsMs();

    /** Estimated duration in milliseconds. */
    long durationMs();

    /** Decoder generation the frame was produced for; stale frames are dropped by the reader. */
    int generation();

    /** Whether the frame lives in a hardware surface that must be downloaded before sampling (see {@link Ffmpeg#prepare}). */
    boolean hardware();

    /** Underlying software format of a hardware surface, or {@link #format()} when it is already in memory. */
    int swFormat();

    /** Bytes of interleaved PCM this audio frame carries, zero for a video frame. */
    int sampleBytes();

    /** Channel count of this audio frame, zero for a video frame. */
    int channels();

    /** Direct buffer view of the interleaved PCM, bounded to {@link #sampleBytes()}. */
    ByteBuffer samples();

    /** FFmpeg color space code, or {@code 2} (unspecified) when the frame carries none. */
    int colorspace();

    /** FFmpeg color range code. */
    int colorRange();

    /** FFmpeg chroma location code. */
    int chromaLocation();

    /** FFmpeg transfer characteristic code. */
    int colorTrc();

    /** FFmpeg color primaries code. */
    int colorPrimaries();

    /** Colorimetry of this frame, computed once per distinct tag set by the FFmpeg side. */
    Colorimetry colorimetry();

    /** Opaque handle the FFmpeg side gave this frame; never interpreted elsewhere. */
    long handle();
}
