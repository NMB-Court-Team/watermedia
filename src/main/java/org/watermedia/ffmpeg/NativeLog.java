package org.watermedia.ffmpeg;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.Marker;
import org.apache.logging.log4j.MarkerManager;
import org.bytedeco.ffmpeg.avutil.LogCallback;
import org.bytedeco.ffmpeg.global.avutil;
import org.bytedeco.javacpp.BytePointer;
import org.watermedia.tools.ThreadTool;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

import static org.watermedia.WaterMedia.LOGGER;

/**
 * FFmpeg's log, in the WaterMedia logger under the {@code FFmpeg} marker.
 *
 * <p>The preset's C trampoline formats every line and filters by level natively (no {@code va_list} ever
 * crosses into Java), and the callback only queues it: log4j and the redaction run on one Java thread,
 * never on a native FFmpeg thread with a small stack.
 */
final class NativeLog extends LogCallback {
    private static final Marker FFMPEG = MarkerManager.getMarker("FFmpeg");
    private static final int CAPACITY = 4_096; // LINES WAITING FOR THE LOG THREAD; PAST IT A LINE IS DROPPED, NEVER WAITED FOR
    private static final BlockingQueue<Line> LINES = new ArrayBlockingQueue<>(CAPACITY);
    private static final AtomicLong DROPPED = new AtomicLong();
    private static volatile NativeLog installed; // KEEPS THE NATIVE THUNK REACHABLE WHILE FFMPEG MAY CALL IT
    private static volatile boolean droppedWarned;

    // FFMPEG BUILDS A LINE IN FRAGMENTS, EACH THREAD ITS OWN, AND IT GOES OUT ONCE ITS NEWLINE ARRIVES
    private final ThreadLocal<StringBuilder> pending = ThreadLocal.withInitial(StringBuilder::new);

    private NativeLog() {}

    // INSTALLED ONCE, BY THE THREAD THAT STARTS FFMPEG
    static void install() {
        if (installed != null) return;
        installed = new NativeLog();
        // setLogCallback INSTALLS THE TRAMPOLINE BEFORE IT STORES THE CALLBACK: SILENT MEANWHILE, A LINE IN BETWEEN WOULD CALL NULL
        final int level = avutil.av_log_get_level();
        avutil.av_log_set_level(avutil.AV_LOG_QUIET);
        avutil.setLogCallback(installed);
        avutil.av_log_set_level(level);
        ThreadTool.thread("FFmpeg-Log", NativeLog::drain);
        // A DECODER THREAD THAT LOGS WHILE THE JVM SHUTS DOWN WOULD ENTER A DYING VM: FROM THERE ON THE TRAMPOLINE CALLS NOTHING
        Runtime.getRuntime().addShutdownHook(new Thread(() -> avutil.av_log_set_level(avutil.AV_LOG_QUIET), "FFmpeg-Log-Quiet"));
    }

    @Override
    public void call(final int level, final BytePointer message) {
        // NOTHING MAY THROW BACK INTO THE NATIVE FFMPEG FRAMES THAT CALLED THIS
        try {
            final StringBuilder line = this.pending.get().append(message.getString(StandardCharsets.UTF_8));
            if (line.isEmpty() || line.charAt(line.length() - 1) != '\n') return;
            final String text = line.toString().strip();
            line.setLength(0);
            if (!text.isEmpty() && !LINES.offer(new Line(level & 0xFF, text))) DROPPED.incrementAndGet();
        } catch (final Throwable ignored) {}
    }

    // THE LOG THREAD: FFMPEG ERRORS AS ERROR, WARNINGS AS WARN AND EVERYTHING ELSE AS DEBUG, BECAUSE ITS INFO LINES NAME EVERY URL IT
    // OPENS (AN HLS PLAYLIST OPENS ONE PER SEGMENT, WITH THE VIEWER'S ADDRESS IN IT ON YOUTUBE)
    private static void drain() {
        try {
            while (true) {
                final Line line = LINES.take();
                final Level level = line.level() <= avutil.AV_LOG_ERROR ? Level.ERROR : line.level() <= avutil.AV_LOG_WARNING ? Level.WARN : Level.DEBUG;
                LOGGER.log(level, FFMPEG, "{}", line.text());
                final long dropped = DROPPED.getAndSet(0);
                if (dropped > 0 && !droppedWarned) LOGGER.warn(FFMPEG, "Dropped {} FFmpeg log lines, they came faster than the log could take them", dropped);
                droppedWarned |= dropped > 0;
            }
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private record Line(int level, String text) {}
}
