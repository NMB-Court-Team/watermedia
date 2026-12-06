package org.watermedia.ffmpeg;

import org.bytedeco.ffmpeg.avutil.AVPixFmtDescriptor;
import org.bytedeco.ffmpeg.avutil.AVFrame;
import org.bytedeco.ffmpeg.global.avutil;
import org.bytedeco.ffmpeg.global.swscale;
import org.bytedeco.ffmpeg.swscale.SwsContext;
import org.bytedeco.javacpp.IntPointer;
import org.lwjgl.system.MemoryUtil;
import org.watermedia.api.player.Colorimetry;
import org.watermedia.api.util.PixelFormat;
import org.watermedia.internal.ffmpeg.Frame;
import org.watermedia.internal.ffmpeg.Pixels;
import org.watermedia.internal.ffmpeg.Scaler;
import org.watermedia.internal.ffmpeg.Supports;

import java.nio.ByteBuffer;

import static org.bytedeco.ffmpeg.global.avutil.*;

/** Turns a decoded frame into one the graphics engine can upload: downloads hardware surfaces, scales and converts. */
public final class Frames implements Scaler {
    // SWS CONTEXT AND ITS DESTINATION FRAME, REBUILT WHEN THE SOURCE OR TARGET CHANGES
    private SwsContext sws;
    private AVFrame scaled;
    private int swsSrcFormat = AV_PIX_FMT_NONE;
    private int swsSrcWidth;
    private int swsSrcHeight;
    private int swsDstFormat = AV_PIX_FMT_NONE;
    private Colorimetry swsColor;

    // A FRAME DECODED IN A HARDWARE SURFACE, BROUGHT DOWN TO RAM (LAZY-INIT)
    private AVFrame downloaded;
    // THE WRAPPER THE SCALED AND THE DOWNLOADED FRAMES ARE HANDED OVER IN
    private Layout upload;

    /**
     * Returns a frame the engine can upload: downloaded to memory when it lives in a hardware surface, scaled or
     * converted when the engine refuses its layout or the target size differs. The returned frame may be
     * {@code source} itself.
     */
    @Override
    public synchronized Frame prepare(final Frame source, final int width, final int height, final Supports supports) {
        AVFrame frame = frameOf(source);
        if (frame == null) return null;
        // A HARDWARE SURFACE IS NEVER SAMPLED HERE: IT COMES DOWN TO RAM WITH ITS COLOR TAGS
        if (source.hardware()) {
            if (this.downloaded == null) this.downloaded = avutil.av_frame_alloc();
            if (FFTool.isNull(this.downloaded) || avutil.av_hwframe_transfer_data(this.downloaded, frame, 0) < 0) return null;
            this.downloaded.colorspace(frame.colorspace()).color_range(frame.color_range())
                    .chroma_location(frame.chroma_location()).color_trc(frame.color_trc())
                    .color_primaries(frame.color_primaries());
            frame = this.downloaded;
        }
        final int layout = frame.format();
        Pixels mapping = FFTool.pixels(layout);
        // ENGINE CAN'T TAKE THIS LAYOUT DIRECTLY: DROP TO null SO IT IS CONVERTED TO BGRA BELOW
        if (mapping != null && !supports.supports(mapping.format(), mapping.bits())) mapping = null;
        // NOTHING TO DO: THE FRAME ALREADY CARRIES A LAYOUT THE ENGINE TAKES AT THE TARGET SIZE
        if (mapping != null && frame.width() == width && frame.height() == height) return source;
        // SWS PATH: DOWNSCALE AND/OR CONVERT, KEEPING THE NATIVE FORMAT WHEN SWS CAN WRITE IT (NO BGRA EXPANSION, FEWER
        // UPLOADED BYTES); UNSUPPORTED OUTPUTS CONVERT TO BGRA INSTEAD
        final int dstFormat = mapping != null && swscale.sws_isSupportedOutput(layout) != 0 ? layout : AV_PIX_FMT_BGRA;
        if (!this.prepareSws(frame.width(), frame.height(), layout, width, height, dstFormat)) return null;
        // BGRA OUTPUT NEEDS THE SOURCE MATRIX AND RANGE, OR SWS CONVERTS EVERY YUV FRAME AS BT.601
        if (dstFormat == AV_PIX_FMT_BGRA && !source.colorimetry().equals(this.swsColor)) {
            final IntPointer coefficients = swscale.sws_getCoefficients(switch (source.colorimetry().matrix()) {
                case BT601 -> swscale.SWS_CS_ITU601;
                case BT709 -> swscale.SWS_CS_ITU709;
                case BT2020 -> swscale.SWS_CS_BT2020;
            });
            swscale.sws_setColorspaceDetails(this.sws, coefficients, source.colorimetry().full() ? 1 : 0,
                    coefficients, 1, 0, 1 << 16, 1 << 16);
            this.swsColor = source.colorimetry();
        }
        final int result = swscale.sws_scale(this.sws, frame.data(), frame.linesize(), 0, frame.height(), this.scaled.data(), this.scaled.linesize());
        if (result <= 0) return null;
        return this.layout(this.scaled, width, height, dstFormat, source);
    }

    /** Releases the conversion state; not reusable afterwards. */
    @Override
    public synchronized void close() {
        if (this.sws != null) swscale.sws_freeContext(this.sws);
        this.sws = null;
        if (this.scaled != null) avutil.av_frame_free(this.scaled);
        this.scaled = null;
        if (this.downloaded != null) avutil.av_frame_free(this.downloaded);
        this.downloaded = null;
        this.swsSrcFormat = AV_PIX_FMT_NONE;
        this.swsDstFormat = AV_PIX_FMT_NONE;
        this.swsColor = null;
        this.upload = null;
    }

    // ==========================================================================
    // INTERNAL API
    // ==========================================================================
    // (RE)ALLOCATES THE DESTINATION FRAME AND THE CONTEXT ON A SOURCE OR TARGET CHANGE; FALSE WHEN THE CONTEXT IS REFUSED
    private boolean prepareSws(final int srcWidth, final int srcHeight, final int srcFormat,
                               final int dstWidth, final int dstHeight, final int dstFormat) {
        boolean recreated = false;
        if (this.scaled == null || this.scaled.width() != dstWidth || this.scaled.height() != dstHeight || this.scaled.format() != dstFormat) {
            if (this.scaled != null) avutil.av_frame_free(this.scaled);
            this.scaled = avutil.av_frame_alloc();
            if (FFTool.isNull(this.scaled)) return false;
            this.scaled.format(dstFormat).width(dstWidth).height(dstHeight);
            if (avutil.av_frame_get_buffer(this.scaled, 32) < 0) {
                avutil.av_frame_free(this.scaled);
                this.scaled = null;
                return false;
            }
            recreated = true;
        }
        if (this.sws == null || this.swsSrcFormat != srcFormat || this.swsSrcWidth != srcWidth
                || this.swsSrcHeight != srcHeight || this.swsDstFormat != dstFormat || recreated) {
            if (this.sws != null) swscale.sws_freeContext(this.sws);
            this.swsColor = null;
            // SWS_AREA AVERAGES THE WHOLE SOURCE BLOCK PER OUTPUT PIXEL, THE RIGHT QUALITY/COST TRADE FOR STRONG LOD
            // DOWNSCALES; PURE FORMAT CONVERSIONS KEEP THE CHEAPER FAST BILINEAR
            final int flags = dstWidth != srcWidth || dstHeight != srcHeight ? swscale.SWS_AREA : swscale.SWS_FAST_BILINEAR;
            this.sws = swscale.sws_getContext(srcWidth, srcHeight, srcFormat, dstWidth, dstHeight, dstFormat, flags, null, null, (double[]) null);
            if (this.sws == null) return false;
            this.swsSrcFormat = srcFormat;
            this.swsSrcWidth = srcWidth;
            this.swsSrcHeight = srcHeight;
            this.swsDstFormat = dstFormat;
        }
        return true;
    }

    // WRAPS A NATIVE FRAME THE SHARED SIDE MAY READ; THE WRAPPER IS REUSED, SO IT IS VALID UNTIL THE NEXT CALL
    private Frame layout(final AVFrame frame, final int width, final int height, final int format, final Frame source) {
        if (this.upload == null) this.upload = new Layout();
        return this.upload.bind(frame, width, height, format, source);
    }

    // THE AVFRAME BEHIND A SHARED FRAME: THIS PACKAGE OWNS EVERY IMPLEMENTATION OF THE INTERFACE
    private static AVFrame frameOf(final Frame frame) {
        if (frame instanceof final FrameQueue.Slot slot) return slot.frame;
        if (frame instanceof final Layout layout) return layout.frame;
        return null;
    }

    // ==========================================================================
    // HELPERS
    // ==========================================================================
    /** Maps the color tags of a frame or stream; what it leaves unspecified falls back to {@link Colorimetry#guess}. */
    public static Colorimetry colorimetry(final int avFormat, final int width, final int height, final int space,
                                          final int range, final int location, final int transfer, final int primaries) {
        final AVPixFmtDescriptor desc = avutil.av_pix_fmt_desc_get(avFormat);
        // GRAY OF ANY DEPTH (ALPHA INCLUDED) AND THE LEGACY YUVJ LAYOUTS DEFAULT TO FULL RANGE, AS SWSCALE TREATS THEM
        final boolean gray = !FFTool.isNull(desc) && desc.nb_components() > 0 && desc.nb_components() <= 2
                && (desc.flags() & (AV_PIX_FMT_FLAG_RGB | AV_PIX_FMT_FLAG_PAL | AV_PIX_FMT_FLAG_HWACCEL)) == 0;
        final Colorimetry guess = Colorimetry.guess(gray ? PixelFormat.GRAY : null, width, height);
        final Colorimetry.Matrix matrix = switch (space) {
            case AVCOL_SPC_BT709, AVCOL_SPC_SMPTE240M -> Colorimetry.Matrix.BT709;
            case AVCOL_SPC_BT470BG, AVCOL_SPC_SMPTE170M, AVCOL_SPC_FCC -> Colorimetry.Matrix.BT601;
            case AVCOL_SPC_BT2020_NCL, AVCOL_SPC_BT2020_CL -> Colorimetry.Matrix.BT2020;
            default -> guess.matrix();
        };
        final boolean jpeg = avFormat == AV_PIX_FMT_YUVJ420P || avFormat == AV_PIX_FMT_YUVJ422P || avFormat == AV_PIX_FMT_YUVJ444P
                || avFormat == AV_PIX_FMT_YUVJ411P || avFormat == AV_PIX_FMT_YUVJ440P;
        final boolean full = range == AVCOL_RANGE_JPEG || range != AVCOL_RANGE_MPEG && (jpeg || guess.full());
        final boolean tagged = location != AVCHROMA_LOC_UNSPECIFIED;
        final boolean cositedX = tagged
                ? location == AVCHROMA_LOC_LEFT || location == AVCHROMA_LOC_TOPLEFT || location == AVCHROMA_LOC_BOTTOMLEFT
                : guess.cositedX();
        final boolean cositedY = tagged ? location == AVCHROMA_LOC_TOPLEFT || location == AVCHROMA_LOC_TOP : guess.cositedY();
        final Colorimetry.Transfer curve = transfer == AVCOL_TRC_SMPTE2084 ? Colorimetry.Transfer.PQ
                : transfer == AVCOL_TRC_ARIB_STD_B67 ? Colorimetry.Transfer.HLG : Colorimetry.Transfer.SDR;
        final boolean wide = primaries == AVCOL_PRI_BT2020 || primaries == AVCOL_PRI_UNSPECIFIED && matrix == Colorimetry.Matrix.BT2020;
        return new Colorimetry(matrix, full, cositedX, cositedY, curve, wide);
    }

    /** Number of planes an FFmpeg pixel format carries, or 1 for the audio sample formats. */
    public static int planes(final int avFormat) {
        final Pixels pixels = FFTool.pixels(avFormat);
        return pixels == null ? 1 : pixels.format().planes();
    }

    // ==========================================================================
    // NESTED TYPES
    // ==========================================================================
    // A FRAME THIS CLASS PRODUCED: ITS OWN AVFRAME, GEOMETRY AND THE COLORIMETRY OF THE FRAME IT CAME FROM
    private static final class Layout implements Frame {
        private AVFrame frame;
        private int width;
        private int height;
        private int format;
        private Colorimetry color;
        private long ptsMs;
        private long durationMs;
        private int generation;

        private Frame bind(final AVFrame frame, final int width, final int height, final int format, final Frame source) {
            this.frame = frame;
            this.width = width;
            this.height = height;
            this.format = format;
            this.color = source.colorimetry();
            this.ptsMs = source.ptsMs();
            this.durationMs = source.durationMs();
            this.generation = source.generation();
            return this;
        }

        @Override public int width() { return this.width; }
        @Override public int height() { return this.height; }
        @Override public int format() { return this.format; }
        @Override public int planes() { return Frames.planes(this.format); }

        @Override
        public ByteBuffer plane(final int plane) {
            return MemoryUtil.memByteBuffer(this.frame.data(plane).address(), this.frame.linesize(plane) * this.height);
        }

        @Override public int lineSize(final int plane) { return this.frame.linesize(plane); }
        @Override public long ptsMs() { return this.ptsMs; }
        @Override public long durationMs() { return this.durationMs; }
        @Override public int generation() { return this.generation; }
        @Override public boolean hardware() { return false; }
        @Override public int swFormat() { return this.format; }
        @Override public int sampleBytes() { return 0; }
        @Override public int channels() { return 0; }
        @Override public ByteBuffer samples() { return null; }
        @Override public int colorspace() { return this.frame.colorspace(); }
        @Override public int colorRange() { return this.frame.color_range(); }
        @Override public int chromaLocation() { return this.frame.chroma_location(); }
        @Override public int colorTrc() { return this.frame.color_trc(); }
        @Override public int colorPrimaries() { return this.frame.color_primaries(); }
        @Override public Colorimetry colorimetry() { return this.color; }
        @Override public long handle() { return this.frame.address(); }
    }
}
