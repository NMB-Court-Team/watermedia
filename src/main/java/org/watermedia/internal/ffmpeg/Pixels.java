package org.watermedia.internal.ffmpeg;

import org.watermedia.api.util.PixelFormat;

/** Engine pixel layout and sample precision of an FFmpeg pixel format. */
public record Pixels(PixelFormat format, int bits) {
    /** 8-bit packed BGRA, the layout every scaler conversion produces. */
    public static final Pixels BGRA = new Pixels(PixelFormat.BGRA, 8);
}
