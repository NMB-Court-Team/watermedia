package org.watermedia.internal.ffmpeg;

/**
 * Reader side of a decoder frame queue: exactly one writer (the decode thread) and one reader (the
 * playback thread), following the ffplay ring of pre-allocated slots with explicit ownership.
 */
public interface FrameSource {
    /** Returns the oldest frame without consuming it, or null at once when the queue is empty or aborted. */
    Frame peek();

    /** Returns the frame after the current one (for its inter-frame duration), or null when fewer than two are queued. */
    Frame peekNext();

    /** Consumes the current frame, handing its buffers back to FFmpeg. */
    void next();

    /** Returns whether the queue is empty. */
    boolean empty();

    /** Frames available for reading. */
    int remaining();
}
