package org.watermedia.internal.ffmpeg;

import org.watermedia.api.player.Colorimetry;
import org.watermedia.api.codecs.Container;
import org.watermedia.api.codecs.Encoder;
import org.watermedia.api.util.HttpHeaders;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Path;

/**
 * The FFmpeg side of WaterMedia, as the shared class loader sees it.
 *
 * <p>Every implementation of this interface is defined by the loader that also defines
 * {@code org.bytedeco.*} (see {@link Backend}), so none of its methods may expose an FFmpeg type.
 * The shared side hands over plain values and JDK buffers and gets plain values back.
 */
public interface Ffmpeg {
    /**
     * Loads the natives and probes the build, logging the banner.
     *
     * @param nativePath the verified directory WaterMedia Binaries extracted, or null
     * @param customPath a user-provided directory served after the verified one, or null
     */
    void boot(String nativePath, String customPath);

    /** Whether the natives initialized. */
    boolean loaded();

    /** The failure that kept the natives from initializing, or null. */
    Throwable failure();

    /** Whether the build decodes with Vulkan Video and its bindings link. */
    boolean vulkan();

    /** Opens a decoder for an input; the caller owns it and must close it. */
    Decoder decoder(String group, URI uri, HttpHeaders headers, boolean video, Types.AudioChoice audio, DecoderHost host);

    /** Opens an FFmpeg container encoder. */
    Encoder encoder(Container container, Path file, OutputStream out, Encoder.Video video, Encoder.Audio audio) throws IOException;

    /** Creates the frame preparation state of one player; the caller owns it and must close it. */
    Scaler scaler();

    /** Maps an FFmpeg pixel format to the engine layout of an upload, or null when no layout matches. */
    Pixels pixels(int avPixelFormat);

    /** Name of an FFmpeg pixel format, for logs. */
    String pixelFormatName(int avPixelFormat);

    /** Colorimetry of an opened video stream. */
    Colorimetry colorimetry(Types.VideoInfo info);
}
