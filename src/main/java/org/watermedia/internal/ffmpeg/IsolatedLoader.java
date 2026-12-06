package org.watermedia.internal.ffmpeg;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * Class loader of the FFmpeg side: parent-last for the binding packages, parent-first for everything
 * else.
 *
 * <p>Parent-last is what keeps WaterMedia on its own FFmpeg: it defines {@code org.bytedeco.*} and
 * the implementation classes from the jars WaterMedia ships, no matter what another mod put on the
 * shared class path first. Parent-first for the rest keeps one identity for the API types both sides
 * share, which is what lets the shared loader cast an implementation to its interface.
 */
final class IsolatedLoader extends URLClassLoader {
    // PACKAGES THIS LOADER OWNS; EVERYTHING ELSE COMES FROM THE PARENT
    private static final String[] OWN = { "org.bytedeco.", "org.watermedia.ffmpeg." };

    static { registerAsParallelCapable(); }

    IsolatedLoader(final URL[] urls, final ClassLoader parent) {
        super("watermedia-ffmpeg", urls, parent);
    }

    private static boolean own(final String name) {
        for (final String prefix: OWN) if (name.startsWith(prefix)) return true;
        return false;
    }

    @Override
    protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
        if (own(name)) {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    try {
                        loaded = findClass(name);
                    } catch (final ClassNotFoundException ignored) {
                        // NOT OURS AFTER ALL (A DEVELOPMENT CLASS PATH); THE PARENT MAY STILL HAVE IT
                    }
                }
                if (loaded != null) {
                    if (resolve) resolveClass(loaded);
                    return loaded;
                }
            }
        }
        return super.loadClass(name, resolve);
    }

    // OWN RESOURCES WIN OVER THE PARENT'S: A FOREIGN JAR MUST NEVER ANSWER FOR THE BINDINGS' OWN
    // pom.properties, WHICH JAVACPP READS TO CHECK THE PRESET VERSION
    @Override
    public URL getResource(final String name) {
        final URL ownResource = findResource(name);
        return ownResource != null ? ownResource : super.getResource(name);
    }

    @Override
    public Enumeration<URL> getResources(final String name) throws IOException {
        final List<URL> all = new ArrayList<>();
        all.addAll(Collections.list(findResources(name)));
        all.addAll(Collections.list(getParent().getResources(name)));
        return Collections.enumeration(all);
    }
}
