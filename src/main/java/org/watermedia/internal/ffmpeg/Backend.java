package org.watermedia.internal.ffmpeg;

import org.apache.logging.log4j.Marker;
import org.apache.logging.log4j.MarkerManager;
import org.watermedia.WaterMedia;
import org.watermedia.tools.DataTool;
import org.watermedia.tools.IOTool;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import static org.watermedia.WaterMedia.LOGGER;

/**
 * Entry point of the isolated FFmpeg side: extracts the JavaCPP and FFmpeg bindings embedded in this
 * jar as plain resources and loads them, with the FFmpeg implementation classes, in a class loader of
 * their own.
 *
 * <p>The bindings cannot live on the shared class path: another mod may ship its own unrelocated
 * {@code org.bytedeco.*} classes, and a single class loader resolves that name to whichever jar comes
 * first, binding WaterMedia to a foreign FFmpeg build. The isolated loader is parent-last for
 * {@code org.bytedeco.*} and {@code org.watermedia.ffmpeg.*} and parent-first for everything else, so
 * the API types stay identical on both sides while the bindings stay private.
 *
 * <p>Two situations keep the ordinary class loader, and both are safe by construction: a development
 * class path has no embedded resources, and the standalone application puts those bindings on its own
 * class path, so either way {@code org.bytedeco.*} there can only be WaterMedia's own.
 */
public final class Backend {
    private static final Marker IT = MarkerManager.getMarker("FFmpegBackend");
    /** Resource directory every release jar carries its bindings in; deliberately not META-INF/jars, so no loader nests them. */
    private static final String JARS = "META-INF/watermedia/bytedeco/";
    private static final String MANIFEST = JARS + "manifest.properties";
    /** The implementation root the isolated loader defines. */
    public static final String IMPL = "org.watermedia.ffmpeg.FFmpeg";
    /** A class every FFmpeg binding stack must provide, used to tell whose bindings the shared class path holds. */
    private static final String PROBE = "org/bytedeco/javacpp/Loader.class";
    private static final Object LOCK = new Object();
    private static volatile Ffmpeg instance;
    private static volatile boolean attempted;
    private static volatile boolean isolated;

    private Backend() {}

    /**
     * Returns the FFmpeg side, loading it on first use; null when it cannot be loaded at all, which
     * leaves the pure-Java codecs working and reports the failure through the log.
     */
    public static Ffmpeg get() {
        if (attempted) return instance;
        synchronized (LOCK) {
            if (attempted) return instance;
            attempted = true;
            try {
                final List<Path> jars = extract();
                final ClassLoader loader;
                if (jars.isEmpty() || owns(PROBE, jars)) {
                    // DEVELOPMENT CLASS PATH OR THE STANDALONE APPLICATION: THE BINDINGS ON THE CLASS PATH ARE OURS
                    loader = Backend.class.getClassLoader();
                    isolated = false;
                } else {
                    final List<URL> urls = new ArrayList<>(jars.size() + 1);
                    urls.add(self());
                    for (final Path jar: jars) urls.add(jar.toUri().toURL());
                    loader = new IsolatedLoader(urls.toArray(URL[]::new), Backend.class.getClassLoader());
                    isolated = true;
                    LOGGER.debug(IT, "FFmpeg bindings isolated in their own class loader: {}", jars);
                }
                instance = (Ffmpeg) Class.forName(IMPL, true, loader).getDeclaredConstructor().newInstance();
            } catch (final Throwable failure) {
                LOGGER.error(IT, DataTool.errCode(WaterMedia.ERR_BACKEND_LOAD) + "Failed to load the FFmpeg bindings", failure);
                instance = null;
            }
            return instance;
        }
    }

    /** Returns whether the bindings run in their own loader, away from the shared class path. */
    public static boolean isolated() { return isolated; }

    // ==========================================================================
    // INTERNAL API
    // ==========================================================================
    // WHETHER THE SHARED CLASS PATH RESOLVES A BINDING CLASS TO ONE OF THE JARS THIS INSTALLATION SHIPPED
    private static boolean owns(final String resource, final List<Path> jars) {
        final URL url = Backend.class.getClassLoader().getResource(resource);
        if (url == null) return false;
        try {
            final Path owner = Path.of(url.toURI()).toAbsolutePath().normalize();
            for (final Path jar: jars) if (jar.toAbsolutePath().normalize().equals(owner)) return true;
            return false;
        } catch (final Exception unreadable) {
            return false;
        }
    }

    // THE RELEASE JAR'S OWN LOCATION: THE ISOLATED LOADER READS THE IMPLEMENTATION CLASSES FROM IT. A LOADER THAT HIDES THE
    // PROTECTION DOMAIN STILL ANSWERS FOR THE CLASS RESOURCE, WHOSE jar: URL NAMES THE SAME FILE
    private static URL self() throws IOException {
        final var source = Backend.class.getProtectionDomain().getCodeSource();
        if (source != null && source.getLocation() != null) return source.getLocation();
        final URL resource = Backend.class.getResource("Backend.class");
        final String text = resource == null ? null : resource.toString();
        if (text != null && text.startsWith("jar:") && text.contains("!/")) {
            return new URL(text.substring("jar:".length(), text.indexOf("!/")));
        }
        if (resource != null && "file".equals(resource.getProtocol())) {
            // A CLASSES DIRECTORY: THE ISOLATED LOADER READS THE IMPLEMENTATION FROM ITS ROOT
            String path = resource.getPath();
            final int nested = path.lastIndexOf("/org/watermedia/");
            if (nested > 0) return new URL("file", null, path.substring(0, nested + 1));
        }
        throw new IOException(DataTool.errCode(WaterMedia.ERR_BACKEND_SOURCE) + "Failed to isolate the FFmpeg bindings due to a missing code source");
    }

    // EXTRACTS EVERY EMBEDDED BINDING JAR NEXT TO THE OTHER PROVISIONED FILES, VERIFYING ITS SHA-256, AND
    // RETURNS THOSE JARS; AN ABSENT MANIFEST MEANS A DEVELOPMENT CLASS PATH
    private static List<Path> extract() throws IOException {
        final InputStream manifestStream = Backend.class.getClassLoader().getResourceAsStream(MANIFEST);
        if (manifestStream == null) return List.of();
        final Properties manifest = new Properties();
        try (manifestStream) { manifest.load(manifestStream); }
        final String version = manifest.getProperty("version");
        if (version == null || version.isBlank()) throw new IOException(DataTool.errCode(WaterMedia.ERR_BACKEND_VERSION) + "Failed to read the FFmpeg bindings manifest due to a missing version");
        final Path root = directory().resolve("bytedeco").resolve(version);
        Files.createDirectories(root);
        final List<Path> jars = new ArrayList<>();
        for (final String key: manifest.stringPropertyNames()) {
            if (!key.endsWith(".sha256")) continue;
            final String name = key.substring(0, key.length() - ".sha256".length());
            if (name.isEmpty() || name.contains("/") || name.contains("\\") || name.equals(".") || name.equals(".."))
                throw new IOException(DataTool.errCode(WaterMedia.ERR_BACKEND_BINDING) + "Failed to read the FFmpeg bindings due to an invalid name: " + name);
            final String expected = IOTool.requireSha256(manifest.getProperty(key));
            final Path target = root.resolve(name);
            if (!valid(target, expected)) copy(name, target, expected);
            jars.add(target);
        }
        if (jars.isEmpty()) throw new IOException(DataTool.errCode(WaterMedia.ERR_BACKEND_MANIFEST) + "Failed to read the FFmpeg bindings manifest due to no jars");
        return jars;
    }

    /** Directory the bindings and the javacpp natives are provisioned under; a temporary one before the host published its own. */
    public static Path directory() {
        final Path tmp = WaterMedia.tmp();
        return tmp != null ? tmp : Path.of(System.getProperty("java.io.tmpdir"), "watermedia");
    }

    private static boolean valid(final Path file, final String expected) {
        try {
            if (!Files.isRegularFile(file)) return false;
            return IOTool.sha256(file).equals(expected);
        } catch (final IOException e) {
            return false;
        }
    }

    // COPIES A RESOURCE OUT ATOMICALLY, SO A HALF-WRITTEN JAR NEVER REACHES THE CLASS LOADER
    private static void copy(final String name, final Path target, final String expected) throws IOException {
        final Path stage = Files.createTempFile(target.getParent(), "binding-", ".tmp");
        boolean moved = false;
        try (InputStream in = Backend.class.getClassLoader().getResourceAsStream(JARS + name); OutputStream out = Files.newOutputStream(stage)) {
            if (in == null) throw new IOException(DataTool.errCode(WaterMedia.ERR_BACKEND_COPY) + "Failed to extract the FFmpeg binding due to a missing resource: " + name);
            in.transferTo(out);
        }
        try {
            IOTool.verifySha256(stage, expected);
            Files.move(stage, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            moved = true;
        } finally {
            if (!moved) Files.deleteIfExists(stage);
        }
    }
}
