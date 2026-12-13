package mchorse.bbs_mod.plugin.client;

import mchorse.bbs_mod.BBSModClient;
import mchorse.bbs_mod.cubic.model.ModelManager;
import mchorse.bbs_mod.l10n.L10n;
import mchorse.bbs_mod.plugin.content.PluginContentSnapshot;
import mchorse.bbs_mod.resources.Link;
import mchorse.bbs_mod.utils.StringUtils;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Computes changes on the lifecycle thread and invalidates only affected client caches. */
public final class BBSPluginClientRefresh
{
    private static final Logger LOGGER = LoggerFactory.getLogger("bbs-plugin-runtime");
    private static final PluginAssetLayers LAYERS = new PluginAssetLayers();

    /* Only paths cross the queue. A true value indicates an addition or removal which can
     * also change a model loader's choice of default texture or material. */
    private static final Map<Link, Boolean> PENDING = new HashMap<>();

    private BBSPluginClientRefresh() {}

    public static void refresh(PluginContentSnapshot before, PluginContentSnapshot after)
    {
        Minecraft minecraft = Minecraft.getInstance();

        if (minecraft == null || before == null && after == null)
        {
            return;
        }

        Map<Link, Boolean> changed = LAYERS.replace(before, after);

        if (changed.isEmpty())
        {
            return;
        }

        synchronized (PENDING)
        {
            boolean scheduled = !PENDING.isEmpty();
            changed.forEach((link, membership) -> PENDING.merge(link, membership, Boolean::logicalOr));

            if (scheduled)
            {
                return;
            }
        }

        minecraft.execute(BBSPluginClientRefresh::flush);
    }

    private static void flush()
    {
        Map<Link, Boolean> changes;

        synchronized (PENDING)
        {
            changes = new HashMap<>(PENDING);
            PENDING.clear();
        }

        try
        {
            invalidate(changes);
        }
        catch (RuntimeException | LinkageError error)
        {
            LOGGER.warn("[bbs-plugin] client refresh failed for {} changed assets including {}",
                changes.size(), changes.keySet().iterator().next(), error);
        }
    }

    private static void invalidate(Map<Link, Boolean> changes)
    {
        Set<Link> textures = new HashSet<>();
        Set<Link> sounds = new HashSet<>();
        Set<Link> models = new HashSet<>();
        Set<String> modelFolders = new HashSet<>();
        Set<Link> languages = new HashSet<>();
        L10n l10n = BBSModClient.getL10n();
        String language = BBSModClient.getLanguageKey();

        if (l10n != null)
        {
            languages.addAll(l10n.getAllLinks(L10n.DEFAULT_LANGUAGE));
            if (!L10n.DEFAULT_LANGUAGE.equals(language))
            {
                languages.addAll(l10n.getAllLinks(language));
            }
        }

        Link unknown = null;
        boolean languageList = false;

        for (Link link : changes.keySet())
        {
            String path = link.path.toLowerCase(Locale.ROOT);

            if (languages.contains(link) || path.startsWith("strings/") || path.contains("/strings/"))
            {
                continue;
            }
            if (path.equals("languages.json") || path.equals("extra_languages.json"))
            {
                languageList = true;
            }
            else if (path.endsWith(".ogg") || path.endsWith(".wav"))
            {
                sounds.add(link);
            }
            else if (path.endsWith(".mcmeta"))
            {
                textures.add(Link.assets(StringUtils.removeExtension(link.path)));
            }
            else if (path.endsWith(".png") || path.endsWith(".gif") || path.endsWith(".jpg") || path.endsWith(".jpeg"))
            {
                textures.add(link);

                if (changes.get(link) && path.startsWith(ModelManager.MODELS_PREFIX))
                {
                    models.add(link);
                }
            }
            else if (path.startsWith(ModelManager.MODELS_PREFIX))
            {
                models.add(link);

                if (changes.get(link) && BBSModClient.getModels() != null && BBSModClient.getModels().isRelodable(link))
                {
                    modelFolders.add(StringUtils.parentPath(link.path.substring(ModelManager.MODELS_PREFIX.length())));
                }
            }
            else
            {
                unknown = link;
            }
        }

        if (languageList && l10n != null)
        {
            l10n.reloadSupportedLanguages();
        }

        if (unknown != null)
        {
            LOGGER.info("[bbs-plugin] full asset refresh for unclassified resource {}", unknown);
            if (BBSModClient.getModels() != null)
            {
                BBSModClient.getModels().reload();
            }
            if (BBSModClient.getTextures() != null)
            {
                BBSModClient.getTextures().delete();
            }
            if (BBSModClient.getSounds() != null)
            {
                BBSModClient.getSounds().deleteSounds();
            }
        }
        else
        {
            if (!models.isEmpty() && BBSModClient.getModels() != null)
            {
                BBSModClient.getModels().invalidateAssets(models);
            }

            if (BBSModClient.getTextures() != null)
            {
                for (Link link : textures)
                {
                    BBSModClient.getTextures().delete(link);
                    BBSModClient.getTextures().getExtruder().delete(link);
                }
            }
            if (BBSModClient.getSounds() != null)
            {
                sounds.forEach(BBSModClient.getSounds()::deleteSound);
            }
        }

        /* Resolve through the live provider so removing a pack reveals the layer below it. */
        if (!modelFolders.isEmpty() && BBSModClient.getFormCategories() != null)
        {
            BBSModClient.getFormCategories().refreshModels(modelFolders);
        }

        languages.retainAll(changes.keySet());

        if (l10n != null && (!languages.isEmpty() || unknown != null))
        {
            l10n.reloadChanged(languages);
        }
    }
}
