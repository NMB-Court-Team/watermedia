import org.bytedeco.ffmpeg.avcodec.AVPacket;
import org.bytedeco.ffmpeg.avformat.AVFormatContext;
import org.bytedeco.ffmpeg.avformat.AVIOContext;
import org.bytedeco.ffmpeg.avformat.AVStream;
import org.bytedeco.ffmpeg.global.avcodec;
import org.bytedeco.ffmpeg.global.avformat;
import org.bytedeco.ffmpeg.global.avutil;
import org.bytedeco.javacpp.BytePointer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/**
 * The Flashback side of the reproducer: the FFmpeg 8.1.2 bindings the game's class loader owns, used
 * exactly the way an exporting mod uses them — open an input, write a new container, copy the
 * streams, read and write packets.
 */
public final class Flashback812 {
    private Flashback812() {}

    /** Copies every stream of {@code input} into {@code output} with the app-loader FFmpeg (8.1.2). */
    public static String remux(final Path input, final Path output) throws Exception {
        final AVFormatContext in = new AVFormatContext(null);
        try {
            if (avformat.avformat_open_input(in, input.toString(), null, null) < 0)
                throw new IllegalStateException("8.1.2 could not open " + input);
            if (avformat.avformat_find_stream_info(in, (org.bytedeco.javacpp.PointerPointer<?>) null) < 0)
                throw new IllegalStateException("8.1.2 could not read the streams of " + input);

            final AVFormatContext out = new AVFormatContext(null);
            try (final BytePointer format = new BytePointer("mp4", StandardCharsets.US_ASCII);
                 final BytePointer path = new BytePointer(output.toString(), StandardCharsets.UTF_8)) {
                if (avformat.avformat_alloc_output_context2(out, null, format, path) < 0 || out.isNull())
                    throw new IllegalStateException("8.1.2 could not allocate the MP4 muxer");
                final int[] mapping = new int[in.nb_streams()];
                java.util.Arrays.fill(mapping, -1);
                for (int i = 0; i < in.nb_streams(); i++) {
                    final AVStream source = in.streams(i);
                    final AVStream target = avformat.avformat_new_stream(out, null);
                    if (target == null || target.isNull()) throw new IllegalStateException("8.1.2 could not add a stream");
                    if (avcodec.avcodec_parameters_copy(target.codecpar(), source.codecpar()) < 0)
                        throw new IllegalStateException("8.1.2 could not copy the codec parameters");
                    target.codecpar().codec_tag(0);
                    mapping[i] = target.index();
                }
                final AVIOContext io = new AVIOContext(null);
                if (avformat.avio_open(io, path, avformat.AVIO_FLAG_WRITE) < 0)
                    throw new IllegalStateException("8.1.2 could not open " + output);
                out.pb(io);
                if (avformat.avformat_write_header(out, (org.bytedeco.javacpp.PointerPointer<?>) null) < 0)
                    throw new IllegalStateException("8.1.2 could not write the header");
                final AVPacket packet = avcodec.av_packet_alloc();
                if (packet == null || packet.isNull()) throw new IllegalStateException("8.1.2 could not allocate a packet");
                long packets = 0;
                try {
                    while (avformat.av_read_frame(in, packet) >= 0) {
                        final int target = mapping[packet.stream_index()];
                        if (target >= 0) {
                            packet.stream_index(target);
                            if (avformat.av_interleaved_write_frame(out, packet) < 0)
                                throw new IllegalStateException("8.1.2 could not write a packet");
                            packets++;
                        } else {
                            avcodec.av_packet_unref(packet);
                        }
                    }
                    if (avformat.av_write_trailer(out) < 0) throw new IllegalStateException("8.1.2 could not write the trailer");
                } finally {
                    avcodec.av_packet_free(packet);
                }
                avformat.avio_closep(out.pb());
                return "8.1.2 remuxed " + packets + " packets from " + input.getFileName() + " into " + output.getFileName()
                        + " (" + java.nio.file.Files.size(output) + " bytes)";
            } finally {
                avformat.avformat_close_input(in);
                avformat.avformat_free_context(out);
            }
        } catch (final Throwable failure) {
            throw new IllegalStateException("8.1.2 export failed: " + failure, failure);
        }
    }

    /** Returns the version of the FFmpeg the game's class loader owns. */
    public static String version() {
        final int version = avformat.avformat_version();
        return (version >> 16) + "." + ((version >> 8) & 0xFF) + "." + (version & 0xFF) + " (" + avutil.av_version_info().getString() + ")";
    }
}
