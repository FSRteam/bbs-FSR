package mchorse.bbs_mod.utils.manager;

import com.mojang.logging.LogUtils;
import mchorse.bbs_mod.BBSSettings;
import mchorse.bbs_mod.data.migration.IDataMigration;
import mchorse.bbs_mod.data.migration.SaveVersion;
import mchorse.bbs_mod.data.types.MapType;
import mchorse.bbs_mod.settings.values.core.ValueGroup;
import mchorse.bbs_mod.utils.StringUtils;
import mchorse.bbs_mod.utils.manager.storage.IDataStorage;
import mchorse.bbs_mod.utils.manager.storage.JSONLikeStorage;
import org.slf4j.Logger;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.function.Supplier;

/**
 * Base JSON manager which loads and saves different data
 * structures based upon Data API
 *
 * <p>This is the boundary where a document becomes a file, so it is also where the
 * {@link SaveVersion} is stamped on the way out and the migration ladder is walked on the way in.
 */
public abstract class BaseManager <T extends ValueGroup> extends FolderManager<T>
{
    private static final Logger LOGGER = LogUtils.getLogger();

    protected IDataStorage storage = new JSONLikeStorage();
    protected boolean backUps;

    public BaseManager(Supplier<File> folder)
    {
        super(folder);
    }

    @Override
    public final T create(String id, MapType data)
    {
        T object = this.createData(id, data);

        object.setId(id);

        return object;
    }

    protected abstract T createData(String id, MapType mapType);

    /**
     * The migration ladder for this kind of document, in ascending order (it gets sorted anyway).
     * Empty means the format of this kind has never changed.
     */
    protected List<IDataMigration> getMigrations()
    {
        return Collections.emptyList();
    }

    /** Saved versions stay hidden from the ordinary film list. */
    public List<String> getBackupKeys(String id)
    {
        if (!this.backUps || id == null)
        {
            return List.of();
        }

        try (RootScope scope = this.scopedResolverRoot())
        {
            Path rootPath = scope.rootPath();

            if (rootPath == null)
            {
                return List.of();
            }

            File original = this.getFile(id);

            if (original == null || original.getParentFile() == null
                || !original.getParentFile().getCanonicalFile().toPath().startsWith(rootPath)
                || !original.getCanonicalFile().toPath().startsWith(rootPath))
            {
                return List.of();
            }

            String name = StringUtils.fileName(id.replace('\\', '/'));
            List<String> prefixes = this.getBackupPrefixes(id, original, rootPath);
            File folder = this.getBackupFolder(prefixes, new File(original.getParentFile(), "_" + name), rootPath);

            if (folder == null)
            {
                return List.of();
            }

            File[] files = folder.listFiles((file) -> file.isFile()
                && file.getName().startsWith(name + ".") && this.isData(file));

            if (files == null)
            {
                return List.of();
            }

            return Arrays.stream(files)
                .map((file) -> this.getBackupKey(prefixes, file, rootPath))
                .filter((key) -> key != null)
                .sorted(Comparator.reverseOrder())
                .toList();
        }
        catch (IOException | SecurityException e)
        {
            return List.of();
        }
    }

    @Override
    public T load(String id)
    {
        try
        {
            MapType mapType = this.storage.load(this.getFile(id));

            if (!this.upgrade(id, mapType))
            {
                return null;
            }

            return this.create(id, mapType);
        }
        catch (Exception e)
        {
            LOGGER.error("Failed to load \"" + id + "\" from " + this.getFile(id) + "!", e);
        }

        return null;
    }

    /**
     * Walk a just-read document up to {@link SaveVersion#CURRENT}, in place.
     *
     * <p>A document from a <em>newer</em> build is refused rather than read: this build has no idea
     * what its unknown keys mean, and {@code fromData} would quietly drop every one of them — so
     * opening it and saving it back would silently strip the file down to what this build happens
     * to understand. Refusing keeps the file on disk intact.
     *
     * @return whether the document may be read at all
     */
    protected final boolean upgrade(String id, MapType data)
    {
        int version = SaveVersion.read(data);

        if (version > SaveVersion.CURRENT)
        {
            LOGGER.error(
                "Refusing to load \"" + id + "\": it was saved by a newer version of BBS (format " +
                version + ", this build understands " + SaveVersion.CURRENT + "). Opening it here " +
                "would drop everything this build doesn't know about. Update the mod to open it."
            );

            return false;
        }

        List<IDataMigration> migrations = this.getMigrations().stream()
            .filter((migration) -> migration.getVersion() >= version)
            .sorted(Comparator.comparingInt(IDataMigration::getVersion))
            .toList();

        if (!migrations.isEmpty())
        {
            LOGGER.info("Converting \"" + id + "\" from format " + version + " to " + SaveVersion.CURRENT + "...");

            for (IDataMigration migration : migrations)
            {
                migration.migrate(data);
            }
        }

        return true;
    }

    @Override
    public boolean save(String id, MapType data)
    {
        File file = this.getFile(id);

        SaveVersion.stamp(data);

        if (file == null || data == null)
        {
            return false;
        }

        try
        {
            File parent = file.getParentFile();

            if (parent == null || (!parent.exists() && !parent.mkdirs()))
            {
                return false;
            }

            if (this.backUps)
            {
                try (RootScope scope = this.scopedResolverRoot())
                {
                    Path rootPath = scope.rootPath();

                    if (rootPath == null)
                    {
                        throw new IOException("Backup root is unavailable");
                    }

                    File scopedFile = this.getFile(id);

                    if (scopedFile == null || !file.getCanonicalFile().equals(scopedFile.getCanonicalFile())
                        || !file.getParentFile().getCanonicalFile().toPath().startsWith(rootPath)
                        || !file.getCanonicalFile().toPath().startsWith(rootPath))
                    {
                        throw new IOException("Backup source changed before saving");
                    }
                    Date date = new Date();
                    String backupFileName = new SimpleDateFormat("yyyy_MM_dd_HH").format(date);

                    if (BBSSettings.editorMinutesBackup.get())
                    {
                        String minutes = new SimpleDateFormat("mm").format(date);
                        int m = (int) Math.floor(Integer.parseInt(minutes) / 10F);

                        backupFileName += "_" + m + "0";
                    }

                    String filename = StringUtils.fileName(id.replace('\\', '/'));
                    List<String> prefixes = this.getBackupPrefixes(id, file, rootPath);
                    File backupFolder = new File(parent, "_" + filename);
                    File validatedParent = this.getBackupFolder(prefixes, backupFolder, rootPath);
                    File backupFile = new File(backupFolder, filename + "." + backupFileName + this.getExtension());

                    if (validatedParent == null)
                    {
                        throw new IOException("Backup destination is unavailable");
                    }

                    backupFile.getParentFile().mkdirs();

                    if (file.exists())
                    {
                        Files.copy(file.toPath(), backupFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        }
        catch (Exception e)
        {
            LOGGER.error("Failed to back up \"" + id + "\" before saving!", e);
        }

        try
        {
            this.storage.save(file, data);

            return true;
        }
        catch (Exception e)
        {
            LOGGER.error("Failed to save \"" + id + "\" to " + file + "!", e);
        }

        return false;
    }

    /** Try the document's logical address first, then an address from its contained physical parent. */
    private List<String> getBackupPrefixes(String id, File original, Path rootPath) throws IOException
    {
        String normalizedId = id.replace('\\', '/');
        String name = StringUtils.fileName(normalizedId);
        String logicalParent = StringUtils.parentPath(normalizedId);
        String logicalPrefix = (logicalParent.isEmpty() ? "" : logicalParent + "/") + "_" + name + "/";
        String physicalParent = rootPath.relativize(original.getParentFile().getCanonicalFile().toPath())
            .toString().replace(File.separatorChar, '/');

        /* A physical path is only a second address candidate, never the public key by itself. */
        if (physicalParent.indexOf('\\') >= 0 || (physicalParent.length() >= 2
            && Character.isLetter(physicalParent.charAt(0)) && physicalParent.charAt(1) == ':'))
        {
            return List.of(logicalPrefix);
        }

        String physicalPrefix = (physicalParent.isEmpty() ? "" : physicalParent + "/") + "_" + name + "/";

        return logicalPrefix.equals(physicalPrefix) ? List.of(logicalPrefix) : List.of(logicalPrefix, physicalPrefix);
    }

    /** Validate a public folder address against the archive parent selected by the original file. */
    private File getBackupFolder(List<String> prefixes, File expected, Path rootPath) throws IOException
    {
        File canonicalExpected = expected.getCanonicalFile();

        if (!canonicalExpected.toPath().startsWith(rootPath))
        {
            return null;
        }

        for (String prefix : prefixes)
        {
            File folder = this.getFolder(prefix);

            if (folder != null && canonicalExpected.equals(folder.getCanonicalFile()))
            {
                return folder;
            }
        }

        return null;
    }

    /** Return only a public key whose virtual loader reaches this exact contained archive entry. */
    private String getBackupKey(List<String> prefixes, File file, Path rootPath)
    {
        String name = file.getName().substring(0, file.getName().length() - this.getExtension().length());

        for (String prefix : prefixes)
        {
            try
            {
                String key = prefix + name;
                File backup = this.getFile(key);

                if (backup != null && backup.getCanonicalFile().toPath().startsWith(rootPath)
                    && Files.isSameFile(file.toPath(), backup.toPath()))
                {
                    return key;
                }
            }
            catch (IOException | SecurityException e)
            {
                /* An unreadable address must not turn another entry into a loader key. */
            }
        }

        return null;
    }
}
