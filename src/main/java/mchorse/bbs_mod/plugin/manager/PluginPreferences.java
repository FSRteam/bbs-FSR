package mchorse.bbs_mod.plugin.manager;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** The client may read the last committed preferences while the lifecycle thread saves a change. */
final class PluginPreferences
{
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Snapshot DEFAULTS = new Snapshot(true, Set.of(), Set.of(), Map.of());

    private final Path file;
    private volatile Snapshot current = DEFAULTS;

    PluginPreferences(Path file)
    {
        this.file = file.toAbsolutePath().normalize();
    }

    synchronized void load() throws IOException
    {
        if (Files.notExists(this.file))
        {
            this.current = DEFAULTS;
            return;
        }

        try
        {
            Snapshot loaded = GSON.fromJson(Files.readString(this.file), Snapshot.class);

            if (loaded == null)
            {
                throw new IOException("Empty plugin preferences file " + this.file);
            }

            this.current = loaded;
        }
        catch (JsonParseException error)
        {
            throw new IOException("Invalid plugin preferences in " + this.file, error);
        }
    }

    boolean autoApply()
    {
        return this.current.autoApply();
    }

    boolean enabled(String id)
    {
        return !this.current.disabled().contains(id);
    }

    boolean localWatch(String id)
    {
        return !this.current.watchDisabled().contains(id);
    }

    String failedHash(String id)
    {
        return this.current.failedHashes().getOrDefault(id, "");
    }

    synchronized void setAutoApply(boolean value) throws IOException
    {
        Snapshot old = this.current;
        this.save(new Snapshot(value, old.disabled(), old.watchDisabled(), old.failedHashes()));
    }

    synchronized void setEnabled(String id, boolean enabled) throws IOException
    {
        Snapshot old = this.current;
        this.save(new Snapshot(old.autoApply(), toggle(old.disabled(), id, enabled), old.watchDisabled(), old.failedHashes()));
    }

    synchronized void setLocalWatch(String id, boolean watch) throws IOException
    {
        Snapshot old = this.current;
        this.save(new Snapshot(old.autoApply(), old.disabled(), toggle(old.watchDisabled(), id, watch), old.failedHashes()));
    }

    synchronized void setFailedHash(String id, String hash) throws IOException
    {
        Snapshot old = this.current;
        Map<String, String> hashes = new HashMap<>(old.failedHashes());

        if (hash.isEmpty())
        {
            hashes.remove(id);
        }
        else
        {
            hashes.put(id, hash);
        }

        this.save(new Snapshot(old.autoApply(), old.disabled(), old.watchDisabled(), hashes));
    }

    private static Set<String> toggle(Set<String> disabled, String id, boolean enabled)
    {
        Set<String> next = new HashSet<>(disabled);

        if (enabled)
        {
            next.remove(id);
        }
        else
        {
            next.add(id);
        }

        return next;
    }

    private void save(Snapshot next) throws IOException
    {
        if (next.equals(this.current))
        {
            return;
        }

        Path directory = Files.createDirectories(this.file.getParent());
        Path temporary = Files.createTempFile(directory, ".plugin-preferences-", ".tmp");

        try
        {
            Files.writeString(temporary, GSON.toJson(next), StandardOpenOption.TRUNCATE_EXISTING);

            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE))
            {
                channel.force(true);
            }

            Files.move(temporary, this.file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            this.current = next;
        }
        finally
        {
            Files.deleteIfExists(temporary);
        }
    }

    private record Snapshot(Boolean autoApply, Set<String> disabled, Set<String> watchDisabled, Map<String, String> failedHashes)
    {
        private Snapshot
        {
            autoApply = autoApply == null || autoApply;
            disabled = disabled == null ? Set.of() : Set.copyOf(disabled);
            watchDisabled = watchDisabled == null ? Set.of() : Set.copyOf(watchDisabled);
            failedHashes = failedHashes == null ? Map.of() : Map.copyOf(failedHashes);
        }
    }
}
