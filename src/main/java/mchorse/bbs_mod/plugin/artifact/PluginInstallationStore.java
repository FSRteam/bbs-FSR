package mchorse.bbs_mod.plugin.artifact;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import mchorse.bbs_mod.plugin.watch.PluginArtifactFingerprint;
import mchorse.bbs_mod.plugin.watch.PluginDirectoryReconciler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.jar.JarFile;
import java.util.zip.ZipException;

/**
 * Managed source changes run serially on the plugin lifecycle thread. The journal exists
 * from just before the filesystem change until the manager accepts the new generation.
 * A missing source is represented by the empty hash on either side of the operation.
 */
public final class PluginInstallationStore
{
    private static final Logger LOGGER = LoggerFactory.getLogger("bbs-plugin-runtime");
    private static final Gson GSON = new Gson();

    private final PluginArtifactValidator validator = new PluginArtifactValidator();
    private final PluginManifestDecoder decoder = new PluginManifestDecoder();
    private final Path directory;
    private final Path journal;
    private final Path backup;
    private final Path candidate;

    public PluginInstallationStore(Path pluginDirectory)
    {
        this.directory = pluginDirectory.toAbsolutePath().normalize();
        this.journal = this.directory.resolve(".bbs-install.json");
        this.backup = this.directory.resolve(".bbs-install.bak");
        this.candidate = this.directory.resolve(".bbs-install.tmp");
    }

    /** Called before the first scan, with no watcher or operation in progress. */
    public void recover() throws IOException
    {
        this.recover(null);
    }

    /** Persist a disabled state before retiring a journal that cannot be safely rolled back. */
    public void recover(RecoveryConflict conflict) throws IOException
    {
        this.ensureDirectory();

        if (Files.exists(this.journal, LinkOption.NOFOLLOW_LINKS))
        {
            Change change;

            try
            {
                change = GSON.fromJson(Files.readString(this.journal), Change.class);
            }
            catch (JsonParseException error)
            {
                throw new IOException("Unreadable plugin installation journal", error);
            }

            if (change == null || !PluginArtifactNames.isPluginId(change.id) || change.file == null
                || !validHash(change.before) || !validHash(change.after))
            {
                throw new IOException("Invalid plugin installation journal");
            }

            this.rollback(change, conflict);
        }

        this.cleanStaging();
    }

    public Transaction install(Path source, String id, String version, String sha256, long size) throws IOException
    {
        return this.install(source, id, version, sha256, size, null, null);
    }

    /** A null expectedHash discovers the installed version. An empty hash requires a new install. */
    public Transaction install(Path source, String id, String version, String sha256, long size,
                               Path knownTarget, String expectedHash) throws IOException
    {
        Path file = source.toAbsolutePath().normalize();
        PluginArtifactValidation result = this.validator.validate(file.getParent(), file);

        if (!result.accepted())
        {
            throw new IOException(result.issues().isEmpty() ? result.status().name() : result.issues().getFirst().message());
        }

        if (!result.manifest().id().equals(id) || !result.manifest().version().equals(version)
            || !result.sha256().equals(sha256) || result.sizeBytes() != size)
        {
            throw new IOException("Selected plugin changed since it was inspected");
        }

        return this.publish(file, id, sha256, knownTarget, expectedHash);
    }

    public Transaction remove(String id) throws IOException
    {
        return this.remove(id, null, null);
    }

    public Transaction remove(String id, Path knownTarget, String expectedHash) throws IOException
    {
        return this.publish(null, id, "", knownTarget, expectedHash);
    }

    private Transaction publish(Path source, String id, String after, Path knownTarget, String expectedHash) throws IOException
    {
        this.ensureDirectory();

        if (Files.exists(this.journal, LinkOption.NOFOLLOW_LINKS))
        {
            throw new IOException("Previous plugin installation has not finished");
        }

        Path target = this.findTarget(id, knownTarget, expectedHash);
        String before = hash(target);

        if (expectedHash != null && !expectedHash.equals(before))
        {
            throw new IOException("Installed plugin changed while the operation was pending");
        }

        if (source == null && before.isEmpty())
        {
            throw new IOException("No installed JAR for plugin " + id);
        }

        Change change = new Change(id, target.getFileName().toString(), before, after);

        try
        {
            if (source != null)
            {
                copyVerified(source, this.candidate, after);
            }

            if (!before.isEmpty())
            {
                copyVerified(target, this.backup, before);
                String owner = this.owner(this.backup);

                if (!id.equals(owner) && !(owner == null && knownTarget != null && before.equals(expectedHash)))
                {
                    throw new IOException("Installed plugin no longer belongs to " + id);
                }
            }

            this.writeJournal(change);

            if (!before.equals(hash(target)))
            {
                throw new IOException("Installed plugin changed during staging");
            }

            if (source == null)
            {
                Files.delete(target);
            }
            else
            {
                Files.move(this.candidate, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            }

            return new Transaction(target, change);
        }
        catch (IOException | RuntimeException error)
        {
            /* No operation after a successful atomic move or delete can fail here. */
            try
            {
                Files.deleteIfExists(this.journal);
                this.cleanStaging();
            }
            catch (IOException cleanup)
            {
                error.addSuppressed(cleanup);
            }

            throw error;
        }
    }

    private Path findTarget(String id, Path knownTarget, String expectedHash) throws IOException
    {
        if (!PluginArtifactNames.isPluginId(id))
        {
            throw new IOException("Invalid plugin id");
        }

        Path known = knownTarget == null ? null : knownTarget.toAbsolutePath().normalize();

        if (known != null)
        {
            this.checkTarget(known);
        }

        Path found = null;

        try (var jars = Files.newDirectoryStream(this.directory, PluginDirectoryReconciler::isPluginArtifact))
        {
            for (Path jar : jars)
            {
                if (!Files.isRegularFile(jar, LinkOption.NOFOLLOW_LINKS))
                {
                    continue;
                }

                String owner = this.owner(jar);

                /* An explicit restore may replace a damaged, previously identified source. */
                if (!id.equals(owner) && !(owner == null && jar.equals(known) && PluginArtifactNames.isSha256(expectedHash)))
                {
                    continue;
                }

                if (found != null)
                {
                    throw new IOException("Duplicate installed JARs for plugin " + id);
                }

                found = jar;
            }
        }

        if (known != null && found != null && !known.equals(found))
        {
            throw new IOException("Installed plugin path changed while the operation was pending");
        }

        if (found != null)
        {
            return found;
        }

        Path target = known == null ? this.directory.resolve(id + ".jar") : known;

        if (!Files.notExists(target, LinkOption.NOFOLLOW_LINKS))
        {
            throw new IOException("Plugin target is occupied by another file: " + target);
        }

        return target;
    }

    /** Read only the bounded descriptor when looking for an existing owner. */
    private String owner(Path path) throws IOException
    {
        try (JarFile jar = new JarFile(path.toFile(), false))
        {
            var entry = jar.getJarEntry(PluginManifestDecoder.MANIFEST_PATH);

            if (entry != null)
            {
                try (InputStream input = jar.getInputStream(entry))
                {
                    return this.decoder.decode(input).id();
                }
            }
        }
        catch (ZipException | PluginArtifactException ignored)
        {
            /* An unrelated unreadable archive cannot establish ownership. */
        }

        return null;
    }

    private void writeJournal(Change change) throws IOException
    {
        Path temporary = this.journal.resolveSibling(".bbs-install.json.tmp");

        try
        {
            Files.writeString(temporary, GSON.toJson(change), StandardOpenOption.CREATE_NEW);
            sync(temporary);
            Files.move(temporary, this.journal, StandardCopyOption.ATOMIC_MOVE);
        }
        finally
        {
            Files.deleteIfExists(temporary);
        }
    }

    private void rollback(Change change, RecoveryConflict conflict) throws IOException
    {
        Path target = this.directory.resolve(change.file).normalize();
        this.checkTarget(target);
        String current = hash(target);

        if (current.equals(change.after) && !current.equals(change.before))
        {
            if (change.before.isEmpty())
            {
                Files.delete(target);
                current = "";
            }
            else if (change.before.equals(hash(this.backup)))
            {
                /* The user may have replaced the target while we were hashing the backup. */
                current = hash(target);

                if (change.after.equals(current))
                {
                    Files.move(this.backup, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    current = change.before;
                }
            }
            else if (conflict == null)
            {
                throw new IOException("Missing or damaged plugin backup for " + target);
            }
        }

        if (!current.equals(change.before))
        {
            LOGGER.warn("[bbs-plugin] preserving unresolved plugin source during recovery: {}", target);

            if (conflict != null)
            {
                conflict.disable(change.id);
            }
        }

        Files.delete(this.journal);
    }

    private void ensureDirectory() throws IOException
    {
        Files.createDirectories(this.directory);

        if (!Files.isDirectory(this.directory, LinkOption.NOFOLLOW_LINKS))
        {
            throw new IOException("Plugin installation requires a real plugin directory");
        }
    }

    private void checkTarget(Path target) throws IOException
    {
        if (!this.directory.equals(target.getParent()) || !PluginDirectoryReconciler.isPluginArtifact(target))
        {
            throw new IOException("Plugin installation target must be a top-level JAR");
        }
    }

    private void cleanStaging() throws IOException
    {
        Files.deleteIfExists(this.candidate);
        Files.deleteIfExists(this.backup);
        Files.deleteIfExists(this.journal.resolveSibling(".bbs-install.json.tmp"));
    }

    private static String hash(Path file) throws IOException
    {
        return Files.notExists(file, LinkOption.NOFOLLOW_LINKS) ? "" : PluginArtifactFingerprint.capture(file).sha256();
    }

    private static boolean validHash(String value)
    {
        return "".equals(value) || PluginArtifactNames.isSha256(value);
    }

    private static void copyVerified(Path source, Path copy, String expected) throws IOException
    {
        try (InputStream input = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS))
        {
            Files.copy(input, copy);
        }

        if (!expected.equals(hash(copy)))
        {
            throw new IOException("Plugin file changed while being copied: " + source);
        }

        sync(copy);
    }

    private static void sync(Path path) throws IOException
    {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE))
        {
            channel.force(true);
        }
    }

    private record Change(String id, String file, String before, String after) {}

    @FunctionalInterface
    public interface RecoveryConflict
    {
        void disable(String id) throws IOException;
    }

    public final class Transaction implements AutoCloseable
    {
        private final Path target;
        private final Change change;
        private boolean finished;

        private Transaction(Path target, Change change)
        {
            this.target = target;
            this.change = change;
        }

        public Path target()
        {
            return this.target;
        }

        /** Called once the new route has been published or the old one removed. */
        public void commit() throws IOException
        {
            if (!this.finished)
            {
                this.finished = true;
                Files.delete(PluginInstallationStore.this.journal);
                PluginInstallationStore.this.cleanStaging();
            }
        }

        @Override
        public void close() throws IOException
        {
            if (!this.finished)
            {
                this.finished = true;
                PluginInstallationStore.this.rollback(this.change, null);
                PluginInstallationStore.this.cleanStaging();
            }
        }
    }
}
