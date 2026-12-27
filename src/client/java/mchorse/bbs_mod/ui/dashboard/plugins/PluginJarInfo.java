package mchorse.bbs_mod.ui.dashboard.plugins;

import mchorse.bbs_mod.api.plugin.BBSPluginManifest;
import mchorse.bbs_mod.plugin.artifact.PluginManifestDecoder;
import mchorse.bbs_mod.plugin.watch.PluginArtifactFingerprint;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Read-only presentation metadata extracted from a plugin JAR: the manifest,
 * plus optional icon and changelog entries used by the plugin detail panel.
 */
public final class PluginJarInfo
{
    public static final String ICON_PATH = "META-INF/bbs-plugin-icon.png";
    public static final String CHANGELOG_PATH = "META-INF/bbs-plugin-changelog.md";

    private static final long MAX_ICON_BYTES = 1024 * 1024;
    private static final long MAX_CHANGELOG_BYTES = 256 * 1024;

    public final Path source;
    public final BBSPluginManifest manifest;
    public final byte[] iconBytes;
    public final String changelog;
    public final PluginArtifactFingerprint fingerprint;

    private PluginJarInfo(Path source, BBSPluginManifest manifest, byte[] iconBytes, String changelog, PluginArtifactFingerprint fingerprint)
    {
        this.source = source;
        this.manifest = manifest;
        this.iconBytes = iconBytes;
        this.changelog = changelog;
        this.fingerprint = fingerprint;
    }

    /** Called off the UI thread. Only an install preview needs a full file fingerprint. */
    static PluginJarInfo read(Path jarPath, boolean preview)
    {
        PluginArtifactFingerprint fingerprint;

        try
        {
            fingerprint = preview ? PluginArtifactFingerprint.capture(jarPath) : null;
        }
        catch (IOException error)
        {
            return null;
        }

        try (JarFile jar = new JarFile(jarPath.toFile()))
        {
            JarEntry manifestEntry = jar.getJarEntry(BBSPluginManifest.PATH);

            if (manifestEntry == null)
            {
                return null;
            }

            byte[] manifestBytes = readEntry(jar, manifestEntry, 256 * 1024);
            BBSPluginManifest manifest = new PluginManifestDecoder().decode(manifestBytes);
            byte[] icon = readOptional(jar, ICON_PATH, MAX_ICON_BYTES);
            byte[] changelogBytes = readOptional(jar, CHANGELOG_PATH, MAX_CHANGELOG_BYTES);
            String changelog = changelogBytes == null ? null : new String(changelogBytes, StandardCharsets.UTF_8);

            return new PluginJarInfo(jarPath, manifest, icon, changelog, fingerprint);
        }
        catch (Exception error)
        {
            return null;
        }
    }

    private static byte[] readOptional(JarFile jar, String path, long limit)
    {
        JarEntry entry = jar.getJarEntry(path);

        if (entry == null)
        {
            return null;
        }

        try
        {
            return readEntry(jar, entry, limit);
        }
        catch (Exception error)
        {
            return null;
        }
    }

    private static byte[] readEntry(JarFile jar, JarEntry entry, long limit) throws Exception
    {
        if (entry.getSize() > limit)
        {
            throw new IllegalStateException("entry too large: " + entry.getName());
        }

        try (InputStream input = jar.getInputStream(entry))
        {
            byte[] bytes = input.readNBytes((int) limit + 1);

            if (bytes.length > limit)
            {
                throw new IllegalStateException("entry too large: " + entry.getName());
            }

            return bytes;
        }
    }
}
