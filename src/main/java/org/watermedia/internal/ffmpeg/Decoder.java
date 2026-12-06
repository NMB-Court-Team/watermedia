package org.watermedia.internal.ffmpeg;

import java.net.URI;
import java.util.List;

/**
 * One opened input of the FFmpeg side: its demuxer, its decode threads and the frame queues the
 * playback loop drains.
 *
 * <p>The decoder owns native state from {@link #start()} to {@link #close()}, on threads it starts
 * itself; every method may be called from the playback thread, and {@link #abort()} from any thread
 * to cut a blocked native read short.
 */
public interface Decoder extends AutoCloseable {
    /** Starts the demux and decode threads; the input opens on them. */
    void start();

    /** Requests a seek and returns the generation the frames read from now on carry. */
    int seek(long targetMs, boolean precise);

    /** Drops every frame ending before {@code ms} of {@code generation}. */
    void floor(int generation, long ms);

    /** Holds the readers while the playback waits (buffering), resuming them at {@code false}. */
    void hold(boolean held);

    /** Cuts blocking native I/O short; any thread. */
    void abort();

    /** Asks the threads to finish and joins them. */
    void stop();

    /** Releases every native resource; the decoder is not reusable. */
    @Override
    void close();

    /** Video frame queue. */
    FrameSource videoFrames();

    /** Audio frame queue. */
    FrameSource audioFrames();

    /** Whether the input carries a video stream. */
    boolean video();

    /** Whether the input carries an audio stream. */
    boolean audio();

    /** Whether the input is an HLS playlist. */
    boolean hls();

    /** Whether frames decode on a hardware device. */
    boolean hardware();

    /** Whether frames decode straight into a Vulkan surface. */
    boolean vulkan();

    /** Whether a filter graph runs on the decoded frames. */
    boolean filters();

    /** Separate audio tracks of the input, in list order. */
    List<Types.AudioStream> audioStreams();

    /** Audio stream the current run decodes, or null. */
    Types.AudioStream audioStream();

    /** Generation of the current seek. */
    int generation();

    /** Milliseconds of media buffered across both streams. */
    long buffered();

    /** Milliseconds of video buffered. */
    long videoBuffered();

    /** Milliseconds of audio buffered. */
    long audioBuffered();

    /** Whether the video stream holds at least {@code ms} of readable media. */
    boolean videoHolds(long ms);

    /** Whether the audio stream holds at least {@code ms} of readable media. */
    boolean audioHolds(long ms);

    /** Whether more video frames are still coming. */
    boolean videoComing();

    /** Whether more audio frames are still coming. */
    boolean audioComing();

    /** Whether the input reached its end. */
    boolean ended();

    /** Whether the demux thread died on a failure. */
    boolean demuxDied();

    /** Whether the buffered video already covers {@code targetMs}. */
    boolean covers(long targetMs);

    /** Frames the video decoder emitted so far. */
    long videoDecoded();

    /** Whether {@code thread} is one of the decoder's own threads. */
    boolean owns(Thread thread);

    /** URI of the opened input. */
    URI uri();

    /** Frame rate the stream reports, or 0 when it reports none. */
    float fps();

    /** Video stream geometry and pixel format of the opened input, or null for audio-only. */
    Types.VideoInfo videoInfo();
}
