package org.watermedia.internal.ffmpeg;

import org.watermedia.api.util.PixelFormat;

/** What a graphics engine accepts as an upload layout, asked by the FFmpeg side before it converts a frame. */
public interface Supports {
    /** Returns whether the engine takes frames of this layout and sample precision. */
    boolean supports(PixelFormat format, int bits);
}
