package mchorse.bbs_mod.plugin.manager;

import mchorse.bbs_mod.api.plugin.BBSPluginDescriptor;
import mchorse.bbs_mod.plugin.artifact.PluginArtifactValidation;
import mchorse.bbs_mod.plugin.artifact.PluginArtifactValidator;
import mchorse.bbs_mod.plugin.artifact.PluginValidatedArtifact;
import mchorse.bbs_mod.plugin.watch.PluginArtifactFingerprint;
import mchorse.bbs_mod.plugin.watch.PluginDirectorySnapshot;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Disk state is independent of the live routes, including while automatic apply is off. */
final class PluginInventory
{
    record Source(Path path, String sha256, PluginArtifactValidation validation)
    {
        Source at(Path target)
        {
            var old = this.validation;
            var artifact = new PluginValidatedArtifact(target, old.manifest(), this.descriptor(), this.sha256,
                old.sizeBytes(), old.entryCount());
            return new Source(target, this.sha256, new PluginArtifactValidation(target, old.status(), old.manifest(),
                this.sha256, old.sizeBytes(), old.entryCount(), old.issues(), artifact));
        }

        BBSPluginDescriptor descriptor()
        {
            return this.validation.manifest() == null ? null : this.validation.manifest().descriptor();
        }
    }

    private final Map<Path, Source> files = new LinkedHashMap<>();
    private final Map<String, Source> byId = new LinkedHashMap<>();
    private final Set<String> duplicates = new LinkedHashSet<>();
    private final Map<Path, String> owners = new HashMap<>();
    private final PluginArtifactValidator validator = new PluginArtifactValidator();

    /** Reuse the manifest and validation only for the same path and identical bytes. */
    Source inspect(Path path, String hash) throws IOException
    {
        Source existing = this.files.get(path);

        if (existing != null && existing.sha256().equals(hash))
        {
            return existing;
        }

        PluginArtifactValidation result = this.validator.validate(path.getParent(), path);

        if (!hash.equals(result.sha256()) && (!result.sha256().isEmpty()
            || !hash.equals(PluginArtifactFingerprint.capture(path).sha256())))
        {
            throw new IOException("Plugin changed during inspection: " + path.getFileName());
        }

        return new Source(path, hash, result);
    }

    void replace(Path path, Source source)
    {
        if (source == null)
        {
            this.files.remove(path);
            this.owners.remove(path);
        }
        else
        {
            this.files.put(path, source);
        }

        this.index();
    }

    void reconcile(PluginDirectorySnapshot snapshot) throws IOException
    {
        Map<Path, Source> next = new LinkedHashMap<>();

        for (var entry : snapshot.artifacts().entrySet())
        {
            Path path = snapshot.resolve(entry.getKey());
            next.put(path, this.inspect(path, entry.getValue().sha256()));
        }

        for (Path uncertain : snapshot.uncertainArtifacts())
        {
            Path path = snapshot.resolve(uncertain);

            if (this.files.containsKey(path))
            {
                next.put(path, this.files.get(path));
            }
        }

        this.files.clear();
        this.files.putAll(next);
        this.owners.keySet().retainAll(next.keySet());
        this.index();
    }

    private void index()
    {
        this.byId.clear();
        this.duplicates.clear();

        for (Source source : this.files.values())
        {
            Path path = source.path();
            BBSPluginDescriptor descriptor = source.descriptor();
            String id = descriptor == null ? this.owners.getOrDefault(path, "<" + path.getFileName() + ">") : descriptor.id();

            if (source.validation().accepted())
            {
                this.owners.put(path, id);
            }

            if (this.byId.putIfAbsent(id, source) != null)
            {
                this.duplicates.add(id);
            }
        }
    }

    Source get(String id)
    {
        return this.byId.get(id);
    }

    boolean duplicate(String id)
    {
        return this.duplicates.contains(id);
    }

    Set<String> ids()
    {
        return new LinkedHashSet<>(this.byId.keySet());
    }

    Map<String, BBSPluginDescriptor> descriptors()
    {
        Map<String, BBSPluginDescriptor> result = new LinkedHashMap<>();

        this.byId.forEach((id, source) ->
        {
            if (source.validation().accepted() && !this.duplicate(id))
            {
                result.put(id, source.descriptor());
            }
        });

        return result;
    }
}
