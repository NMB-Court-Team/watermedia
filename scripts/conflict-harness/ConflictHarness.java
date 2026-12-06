import org.watermedia.WaterMedia;
import org.watermedia.api.codecs.CodecsAPI;
import org.watermedia.api.player.HeadlessGFXEngine;
import org.watermedia.api.player.HeadlessSFXEngine;
import org.watermedia.api.player.MRL;
import org.watermedia.api.player.MediaPlayer;
import org.watermedia.api.player.PlayerAPI;
import org.watermedia.internal.ffmpeg.Backend;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;

/**
 * Reproduces the reported conflict and records the acceptance evidence:
 *
 * <ol>
 *   <li>the game's class loader first resolves {@code org.bytedeco.*} to a foreign FFmpeg 8.1.2 (the
 *       jar this run puts first, exactly what Flashback ships),</li>
 *   <li>WaterMedia still boots its own FFmpeg 9.0.2 from its embedded bindings, in its own loader,</li>
 *   <li>a player decodes and uploads video and audio through the public API,</li>
 *   <li>the foreign 8.1.2 keeps working in the same JVM: it exports the same media into a new MP4.</li>
 * </ol>
 */
public final class ConflictHarness {
    public static void main(final String[] args) throws Exception {
        final Path fixture = Path.of(args.length > 0 && !args[0].isBlank() ? args[0] : "fixture.mp4").toAbsolutePath();
        final String remote = args.length > 1 ? args[1] : null;
        final Path root = Path.of("run").toAbsolutePath();
        Files.createDirectories(root);
        final StringBuilder report = new StringBuilder();

        final boolean foreignPresent = !"0".equals(System.getProperty("harness.foreign", "1"));
        // ---- 1. the game's own FFmpeg, before WaterMedia touches anything ----
        if (foreignPresent) {
            final String foreign = Flashback812.version();
            report.append("1. classpath FFmpeg (foreign jar): ").append(foreign).append('\n');
            if (!foreign.startsWith("62.")) throw new IllegalStateException("The foreign bindings did not resolve first: " + foreign);
        } else {
            report.append("1. classpath FFmpeg: none, WaterMedia runs alone\n");
        }

        // ---- 2. WaterMedia boots its isolated FFmpeg ----
        WaterMedia.start("CONFLICT_HARNESS", root.resolve("tmp"), root, true);
        report.append("2. WaterMedia loaded: ").append(WaterMedia.loaded()).append(", isolated FFmpeg: ").append(Backend.isolated())
                .append(", FFmpeg loaded: ").append(CodecsAPI.ffmpegLoaded())
                .append(", failure: ").append(CodecsAPI.ffmpegError() ? "yes" : "no").append('\n');
        if (!Backend.isolated()) throw new IllegalStateException("WaterMedia did not isolate its bindings");
        if (!CodecsAPI.ffmpegLoaded()) throw new IllegalStateException("WaterMedia's FFmpeg did not load next to the foreign one");

        // ---- 3. playback through the public API: video frames and audio PCM ----
        final HeadlessGFXEngine gfx = PlayerAPI.headlessEngine();
        final HeadlessSFXEngine sfx = PlayerAPI.headlessSfxEngine();
        final boolean played = play(fixture.toUri().toString(), gfx, sfx, report, "local file");
        report.append("3. local playback: ").append(played ? "video frames and audio PCM reached the engines" : "FAILED").append('\n');
        if (!played) {
            System.out.println(report);
            throw new IllegalStateException("The local file did not play");
        }

        // ---- 4. the foreign 8.1.2 still exports in this same JVM ----
        if (foreignPresent) exportExternally(fixture, root, report);
        else report.append("4. foreign export: skipped, no foreign FFmpeg on the class path\n");

        // ---- 5. an HTTPS source, when one was given: the patched TLS must carry it ----
        if (remote != null && !remote.isBlank()) {
            final HeadlessGFXEngine remoteGfx = PlayerAPI.headlessEngine();
            final HeadlessSFXEngine remoteSfx = PlayerAPI.headlessSfxEngine();
            final boolean streamed = play(remote, remoteGfx, remoteSfx, report, "remote source");
            report.append("5. remote playback (").append(remote).append("): ").append(streamed ? "video frames and audio PCM reached the engines" : "unavailable").append('\n');
        } else {
            report.append("5. remote playback: skipped, no URL was given\n");
        }

        System.out.println("=== CONFLICT HARNESS REPORT ===");
        System.out.println(report);
        System.out.println("HARNESS_OK");
    }

    // THE FOREIGN FFMPEG WRITES A NEW CONTAINER FROM THE SAME MEDIA AND READS IT BACK
    private static void exportExternally(final Path fixture, final Path root, final StringBuilder report) throws Exception {
        final Path export = root.resolve("export-812.mp4");
        Files.deleteIfExists(export);
        final String remux = Flashback812.remux(fixture, export);
        report.append("4. foreign export: ").append(remux).append('\n');
        if (!Files.isRegularFile(export) || Files.size(export) < 1_024L) throw new IllegalStateException("The foreign export produced no file");
        // AND THE EXPORT READS BACK THROUGH THE SAME FOREIGN FFMPEG
        final Path roundTrip = root.resolve("export-812-roundtrip.mp4");
        Files.deleteIfExists(roundTrip);
        Flashback812.remux(export, roundTrip);
        report.append("   the export reads back: ").append(Files.size(roundTrip)).append(" bytes\n");
    }

    // OPENS A SOURCE THROUGH THE PUBLIC PLAYER API AND WAITS FOR THE ENGINES TO RECEIVE MEDIA
    private static boolean play(final String uri, final HeadlessGFXEngine gfx, final HeadlessSFXEngine sfx,
                                final StringBuilder report, final String what) throws Exception {
        final MRL mrl = PlayerAPI.mrl(uri);
        if (!mrl.await(30_000L)) {
            report.append("   ").append(what).append(": the MRL did not resolve (").append(mrl.status()).append(")\n");
            return false;
        }
        if (!mrl.status().loaded()) {
            report.append("   ").append(what).append(": the MRL ended in ").append(mrl.status()).append('\n');
            return false;
        }
        final MediaPlayer player = PlayerAPI.player(mrl, () -> gfx, () -> sfx);
        if (player == null) {
            report.append("   ").append(what).append(": no player was built\n");
            return false;
        }
        try {
            if (!player.start()) {
                report.append("   ").append(what).append(": the player refused to start\n");
                return false;
            }
            final boolean frames = waitFor(() -> gfx.uploadCount() >= 5L, 45_000L);
            final boolean audio = waitFor(() -> sfx.uploadedBytes() > 0L, 20_000L);
            report.append("   ").append(what).append(": status=").append(player.status())
                    .append(", time=").append(player.time()).append("ms")
                    .append(", duration=").append(player.duration()).append("ms")
                    .append(", fps=").append(player.fps())
                    .append(", hwAccel=").append(player instanceof org.watermedia.api.player.FFMediaPlayer ff ? ff.hwAccel() : false)
                    .append(", frames=").append(gfx.uploadCount())
                    .append(", audioBytes=").append(sfx.uploadedBytes())
                    .append(", audioFormat=").append(sfx.sampleType()).append('/').append(sfx.channels()).append("ch/").append(sfx.sampleRate()).append("Hz")
                    .append(", format=").append(gfx.format()).append(' ').append(gfx.width()).append('x').append(gfx.height())
                    .append('\n');
            return frames && audio;
        } finally {
            player.release();
        }
    }

    private static boolean waitFor(final BooleanSupplier condition, final long timeoutMs) throws InterruptedException {
        final long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(25L);
        }
        return condition.getAsBoolean();
    }
}
