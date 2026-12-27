package mchorse.bbs_mod.plugin.client;

import mchorse.bbs_mod.plugin.content.PluginContentEntry;
import mchorse.bbs_mod.plugin.content.PluginContentSnapshot;
import mchorse.bbs_mod.resources.Link;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Mirrors registerFirstCloseable ordering on the serial lifecycle thread. A replacement
 * keeps its source pack's position. Only the active runtime owns the snapshot bytes. */
final class PluginAssetLayers
{
    private static final String ASSETS = "assets/";
    private final LinkedHashMap<String, WeakReference<PluginContentSnapshot>> layers = new LinkedHashMap<>();

    Map<Link, Boolean> replace(PluginContentSnapshot before, PluginContentSnapshot after)
    {
        Map<String, PluginContentEntry> oldEntries = before == null ? Map.of() : before.entries();
        Map<String, PluginContentEntry> newEntries = after == null ? Map.of() : after.entries();
        Set<String> paths = new HashSet<>(oldEntries.keySet());
        paths.addAll(newEntries.keySet());
        this.layers.values().removeIf(reference -> reference.get() == null);

        if (before == null)
        {
            this.layers.putFirst(after.pluginId(), new WeakReference<>(after));
        }
        else if (after != null)
        {
            this.layers.put(after.pluginId(), new WeakReference<>(after));
        }

        String id = before == null ? after.pluginId() : before.pluginId();
        Map<Link, Boolean> changed = new HashMap<>();

        for (String path : paths)
        {
            if (!path.startsWith(ASSETS))
            {
                continue;
            }

            PluginContentEntry old = oldEntries.get(path);
            PluginContentEntry current = newEntries.get(path);

            if (old != null && current != null && old.sha256().equals(current.sha256()))
            {
                continue;
            }

            /* A higher layer masks this update. A lower layer may provide the same asset
             * on installation/removal, so it need not interrupt a playing sound. */
            boolean reached = false;
            for (var layer : this.layers.entrySet())
            {
                if (id.equals(layer.getKey()))
                {
                    reached = true;
                    if (old != null && current != null)
                    {
                        break;
                    }
                    continue;
                }

                PluginContentSnapshot snapshot = layer.getValue().get();
                PluginContentEntry entry = snapshot == null ? null : snapshot.entries().get(path);

                if (entry != null)
                {
                    if (!reached || old == null)
                    {
                        old = entry;
                    }
                    if (!reached || current == null)
                    {
                        current = entry;
                    }
                    break;
                }
            }

            boolean membershipChanged = old == null || current == null;

            if (membershipChanged || !old.sha256().equals(current.sha256()))
            {
                changed.put(Link.assets(path.substring(ASSETS.length())), membershipChanged);
            }
        }

        if (after == null)
        {
            this.layers.remove(id);
        }

        return changed;
    }
}
