package org.watermedia.ffmpeg;

import org.apache.logging.log4j.Marker;
import org.apache.logging.log4j.MarkerManager;
import org.bytedeco.ffmpeg.global.avcodec;
import org.bytedeco.ffmpeg.global.avformat;
import org.bytedeco.ffmpeg.global.avutil;
import org.bytedeco.ffmpeg.global.swresample;
import org.bytedeco.ffmpeg.global.swscale;
import org.bytedeco.javacpp.BytePointer;
import org.watermedia.WaterMedia;
import org.watermedia.api.codecs.Container;
import org.watermedia.api.codecs.Encoder;
import org.watermedia.api.player.Colorimetry;
import org.watermedia.api.util.HttpHeaders;
import org.watermedia.internal.ffmpeg.Backend;
import org.watermedia.internal.ffmpeg.Decoder;
import org.watermedia.internal.ffmpeg.DecoderHost;
import org.watermedia.internal.ffmpeg.Ffmpeg;
import org.watermedia.internal.ffmpeg.Pixels;
import org.watermedia.internal.ffmpeg.Scaler;
import org.watermedia.internal.ffmpeg.Types;
import org.watermedia.tools.DataTool;
import org.watermedia.tools.IOTool;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.CodeSource;
import java.util.Properties;

import static org.watermedia.WaterMedia.LOGGER;

/**
 * Root of the FFmpeg side: loads the natives, logs the build banner, reports what the build can do and
 * hands out decoders, encoders and frame scalers.
 *
 * <p>This class is defined by the loader that owns {@code org.bytedeco.*} (see {@link Backend}); it may
 * use the bindings freely, while every type it exposes to the shared side stays binding-free.
 */
public final class FFmpeg implements Ffmpeg {
    /** {@code AV_PIX_FMT_VULKAN}, the pixel format of frames decoded into a Vulkan surface. */
    public static final int VULKAN = avutil.AV_PIX_FMT_VULKAN;
    private static final Marker IT = MarkerManager.getMarker("FFmpeg");
    private static final String PRELOAD = "org.bytedeco.javacpp.platform.preloadpath";
    private static final String PATHS_FIRST = "org.bytedeco.javacpp.pathsFirst";
    private static final String LIBRARY_PATH = "java.library.path";
    // EVERY BINDING CLASS THAT LOADS A NATIVE LIBRARY; THE WINDOW THAT POINTS JAVACPP AT THE BINARIES MUST COVER ALL OF THEM
    private static final String[] GLOBALS = { "org.bytedeco.ffmpeg.global.avutil", "org.bytedeco.ffmpeg.global.avcodec",
            "org.bytedeco.ffmpeg.global.avformat", "org.bytedeco.ffmpeg.global.avfilter",
            "org.bytedeco.ffmpeg.global.avdevice", "org.bytedeco.ffmpeg.global.swscale",
            "org.bytedeco.ffmpeg.global.swresample" };
    private static final String JAVACPP = "META-INF/watermedia/javacpp/";
    private static final Object NATIVES = new Object();

    private volatile boolean attempted;
    private volatile boolean loaded;
    private volatile Throwable failure;
    private volatile boolean vulkan;

    public FFmpeg() {}

    // ==========================================================================
    // PUBLIC API
    // ==========================================================================
    @Override
    public boolean loaded() { return this.loaded; }

    @Override
    public Throwable failure() { return this.failure; }

    @Override
    public boolean vulkan() { return this.vulkan; }

    @Override
    public Decoder decoder(final String group, final URI uri, final HttpHeaders headers, final boolean video,
                           final Types.AudioChoice audio, final DecoderHost host) {
        return new FFDecoder(group, uri, headers, video, audio, host);
    }

    @Override
    public Encoder encoder(final Container container, final Path file, final OutputStream out,
                           final Encoder.Video video, final Encoder.Audio audio) throws IOException {
        return new FFEncoder(container, file, out, video, audio);
    }

    @Override
    public Scaler scaler() { return new Frames(); }

    @Override
    public Pixels pixels(final int avPixelFormat) { return FFTool.pixels(avPixelFormat); }

    @Override
    public String pixelFormatName(final int avPixelFormat) { return FFTool.string(avutil.av_get_pix_fmt_name(avPixelFormat), String.valueOf(avPixelFormat)); }

    @Override
    public Colorimetry colorimetry(final Types.VideoInfo info) {
        return Frames.colorimetry(info.format(), info.width(), info.height(), info.colorspace(), info.colorRange(),
                info.chromaLocation(), info.colorTrc(), info.colorPrimaries());
    }

    /**
     * Points JavaCPP at the verified binaries, initializes every binding that loads a native library, and
     * publishes what the build can do. Runs once; failures are published through {@link #failure()}.
     */
    @Override
    public void boot(final String nativePath, final String customPath) {
        if (this.attempted) return;
        this.attempted = true;
        LOGGER.info(IT, "Starting FFMPEG...");
        try {
            if (nativePath == null && customPath == null)
                throw new IllegalStateException(DataTool.errCode(WaterMedia.ERR_FFMPEG_BINARIES) + "Failed to start FFMPEG due to unavailable verified binaries");
            FFTool.bundled(nativePath != null);
            // THE BINARIES GO FIRST ON THE PRELOAD PATH, SO A CUSTOM DIRECTORY ONLY SERVES WHAT THEY LACK, AND JAVACPP'S
            // OWN NATIVE (jnijavacpp) COMES LAST: IT IS WHAT DEFINES Pointer, NOT AN FFMPEG LIBRARY
            final String path = FFTool.join(nativePath, customPath, javacpp());
            LOGGER.info(IT, "Configured JavaCPP bindings with: {}", path);
            synchronized (NATIVES) { this.load(path); }
        } catch (final Throwable t) {
            LOGGER.error(IT, DataTool.errCode(WaterMedia.ERR_FFMPEG_START) + "Failed to start FFMPEG", t);
            this.vulkan = false;
            this.failure = t;
        }
    }

    // ==========================================================================
    // INTERNAL API
    // ==========================================================================
    // THE PROPERTY WINDOW: JAVACPP READS THE PRELOAD PATH WHEN IT LOADS A LIBRARY, SO EVERY BINDING IS INITIALIZED INSIDE IT
    // AND THE PROPERTIES ARE RESTORED AFTERWARDS, LEAVING THE OTHER MODS' OWN FFMPEG LOOKUPS UNTOUCHED
    private void load(final String path) throws Exception {
        final String previousPreload = System.getProperty(PRELOAD);
        final String previousFirst = System.getProperty(PATHS_FIRST);
        final String previousLibrary = System.getProperty(LIBRARY_PATH);
        try {
            System.setProperty(PRELOAD, path);
            System.setProperty(PATHS_FIRST, "true");
            System.setProperty(LIBRARY_PATH, previousLibrary == null || previousLibrary.isEmpty()
                    ? path : path + File.pathSeparator + previousLibrary);
            for (final String global: GLOBALS) Class.forName(global, true, FFmpeg.class.getClassLoader());
            this.probe();
        } finally {
            restore(PRELOAD, previousPreload);
            restore(PATHS_FIRST, previousFirst);
            restore(LIBRARY_PATH, previousLibrary);
        }
    }

    private static void restore(final String key, final String value) {
        if (value == null) System.clearProperty(key);
        else System.setProperty(key, value);
    }

    // LOGS THE BUILD BANNER, PROBES HARDWARE ACCELERATION AND TLS, AND REFUSES A BUILD THAT IS NOT WATERMEDIA'S
    private void probe() throws Exception {
        LOGGER.info(IT, "=== FFMPEG Build Info ===");
        LOGGER.info(IT, "• avformat:   {}", FFTool.parseVersion(avformat.avformat_version()));
        LOGGER.info(IT, "• avcodec:    {}", FFTool.parseVersion(avcodec.avcodec_version()));
        LOGGER.info(IT, "• avutil:     {}", FFTool.parseVersion(avutil.avutil_version()));
        LOGGER.info(IT, "• swscale:    {}", FFTool.parseVersion(swscale.swscale_version()));
        LOGGER.info(IT, "• swresample: {}", FFTool.parseVersion(swresample.swresample_version()));

        // FABRIC LOADS EVERY MOD IN ONE CLASSLOADER, SO ANOTHER MOD THAT BUNDLES org.bytedeco CAN TAKE THE PLACE OF THESE
        // BINDINGS WHEN THE ISOLATED LOADER IS NOT IN PLAY; JAVAC INLINED THE MAJORS FROM THE ONES WATERMEDIA WAS BUILT WITH
        if (avformat.avformat_version() >> 16 != avformat.LIBAVFORMAT_VERSION_MAJOR || avcodec.avcodec_version() >> 16 != avcodec.LIBAVCODEC_VERSION_MAJOR
                || avutil.avutil_version() >> 16 != avutil.LIBAVUTIL_VERSION_MAJOR) {
            final CodeSource origin = avformat.class.getProtectionDomain().getCodeSource();
            throw new IllegalStateException(DataTool.errCode(WaterMedia.ERR_CODECS_FFMPEG_FOREIGN) + "Failed to start FFMPEG due to another mod replacing FFmpeg " + avutil.FFMPEG_VERSION
                    + " with its own " + FFTool.string(avutil.av_version_info(), "unknown") + ": " + (origin == null || origin.getLocation() == null ? "unknown jar" : origin.getLocation())
                    + ", remove that mod");
        }

        // FFMPEG'S OWN LINES GO TO THE WATERMEDIA LOGGER UNDER THE FFmpeg MARKER INSTEAD OF THE PROCESS STDERR
        NativeLog.install();
        try {
            final BytePointer config = avformat.avformat_configuration();
            LOGGER.info(IT, "Configuration: {}", FFTool.string(config, "unavailable"));
            IOTool.closeQuietly(config);
        } catch (final Exception e) {
            LOGGER.warn(IT, "Configuration: unavailable", e);
        }

        LOGGER.info(IT, "Hardware Acceleration:");
        int hwType = avutil.AV_HWDEVICE_TYPE_NONE;
        int hwCount = 0;
        boolean vulkanInBuild = false;
        do {
            hwType = avutil.av_hwdevice_iterate_types(hwType);
            if (hwType == avutil.AV_HWDEVICE_TYPE_NONE) break;
            final BytePointer hwName = avutil.av_hwdevice_get_type_name(hwType);
            final String name = FFTool.string(hwName, null);
            if (name != null) {
                LOGGER.info(IT, "• {}", name);
                if ("vulkan".equals(name)) vulkanInBuild = true;
                hwCount++;
            }
            IOTool.closeQuietly(hwName);
        } while (true);
        if (hwCount == 0) LOGGER.info(IT, "  (none available)");

        // THE hwcontext_vulkan BINDINGS MUST LINK: A jniavutil BUILT WITHOUT THEM (SEE binaries/tools/NATIVE_REBUILD.md) HAS NO
        // av_vk_frame_alloc SYMBOL, SO PLAYERS KEEP DECODING OFF THE ENGINE'S DEVICE
        this.vulkan = vulkanInBuild && FFTool.vulkanBindings();
        LOGGER.info(IT, "Vulkan decoding: {}", this.vulkan ? "available to Vulkan engines whose device supports video decoding" : "unavailable in these natives");

        // THE TRANSPORT PATCHES ARE THE FIRST THING A FOREIGN BUILD LACKS: THEY PROVE WHICH NATIVES ANSWER
        FFTool.startTLS();
        final BytePointer license = avformat.avformat_license();
        final String version = FFTool.string(avutil.av_version_info(), "unknown");
        LOGGER.info(IT, "FFMPEG started, running version {} under {}", version, FFTool.string(license, "unknown"));
        IOTool.closeQuietly(license);
        this.loaded = true;
    }

    // THE RELEASE JAVACPP SHIPS ITS OWN NATIVE (jnijavacpp) FOR EVERY PLATFORM; THE PACKAGE OF THIS PLATFORM IS EXTRACTED NEXT
    // TO THE OTHER PROVISIONED FILES AND PUT ON THE PRELOAD PATH, SO JAVACPP FINDS IT WITHOUT ANOTHER MOD CARRYING IT
    private static String javacpp() throws IOException {
        final ClassLoader loader = FFmpeg.class.getClassLoader();
        final InputStream stream = loader.getResourceAsStream(JAVACPP + "manifest.properties");
        if (stream == null) return null;
        final var manifest = new Properties();
        try (stream) { manifest.load(stream); }
        final String classifier = IOTool.platformClassifier();
        final String name = manifest.getProperty(classifier);
        if (name == null) return null;
        if (name.contains("/") || name.contains("\\") || name.equals(".") || name.equals(".."))
            throw new IOException(DataTool.errCode(WaterMedia.ERR_FFMPEG_JAVACPP_NAME) + "Failed to read the javacpp package due to an invalid name: " + name);
        final String expected = IOTool.requireSha256(manifest.getProperty(name + ".sha256"));
        final Path directory = Backend.directory().resolve("bytedeco").resolve("javacpp").resolve(classifier);
        Files.createDirectories(directory);
        final Path archive = directory.resolve(name);
        if (!archive.toFile().isFile() || !IOTool.sha256(archive).equals(expected)) {
            final Path stage = Files.createTempFile(directory, "javacpp-", ".tmp");
            boolean moved = false;
            try (InputStream in = loader.getResourceAsStream(JAVACPP + name); OutputStream out = Files.newOutputStream(stage)) {
                if (in == null) throw new IOException(DataTool.errCode(WaterMedia.ERR_FFMPEG_JAVACPP_COPY) + "Failed to extract the javacpp package due to a missing resource: " + name);
                in.transferTo(out);
            }
            try {
                IOTool.verifySha256(stage, expected);
                Files.move(stage, archive, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                moved = true;
            } finally {
                if (!moved) Files.deleteIfExists(stage);
            }
        }
        // THE PACKAGE LAYOUT IS org/bytedeco/javacpp/<platform>/<native>; FLATTENED, THE LOADER FINDS THE NATIVE BY NAME AND THE
        // WINDOWS RUNTIME FILES NEXT TO IT, WHICH LOAD_WITH_ALTERED_SEARCH_PATH RESOLVES FROM THE LOADING LIBRARY'S OWN DIRECTORY
        try (var packageJar = new java.util.jar.JarFile(archive.toFile())) {
            for (final var entry: packageJar.stream().toList()) {
                final String entryName = entry.getName();
                if (entry.isDirectory() || !entryName.startsWith("org/bytedeco/javacpp/")) continue;
                final int slash = entryName.lastIndexOf('/');
                if (slash < 0 || slash == entryName.length() - 1) continue;
                final String file = entryName.substring(slash + 1);
                if (file.endsWith(".class") || file.endsWith(".json")) continue;
                final Path target = directory.resolve(file);
                try (InputStream in = packageJar.getInputStream(entry)) {
                    Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        return directory.toString();
    }

    // WHERE THE BINDINGS AND THE NATIVES ACTUALLY CAME FROM, FOR THE MESSAGE A FOREIGN BUILD PRODUCES
    static String origin() {
        final URL bindings = FFmpeg.class.getClassLoader().getResource("org/bytedeco/ffmpeg/global/avformat.class");
        return bindings == null ? "an unknown location" : bindings.toString();
    }
}
