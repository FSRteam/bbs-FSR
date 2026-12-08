package mchorse.bbs_mod.forms.structure;

import mchorse.bbs_mod.network.ClientNetwork;
import mchorse.bbs_mod.ui.UIKeys;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Turning a build into a form: the wand's region is saved as a structure and then emptied out of
 * the world, so the film holds the build as something it can move and animate instead of blocks
 * standing in the shot.
 *
 * <p>The file goes into BBS's structures folder, like everything else BBS saves, so a film's cut
 * builds travel with the film rather than with the save they were taken from.</p>
 *
 * <p>The world is only touched after the file is written, and the caller is only told to make its
 * replay after the server says so — the structure form would otherwise be pointed at a file that
 * does not exist yet, and {@link StructureManager} would remember that id as broken for good.</p>
 */
public class StructureCut
{
    private static Pending pending;
    private static final Map<Connection, Set<String>> reservedNames = new IdentityHashMap<>();

    private record Pending(UUID id, boolean correlated, String name, BlockPos min, BlockPos max,
        long selectionRevision, Consumer<Boolean> callback, ClientNetwork.StructureCutScope scope)
    {}

    /**
     * A free path for a film's next cut, under a folder of the film's own — the picker shows them
     * grouped, and nothing a film cuts ends up loose among the hand-saved ones.
     *
     * @return the path under the structures folder; the id is {@link StructureManager#assetId}
     */
    public static String nextPath(String filmId)
    {
        String folder = sanitize(filmId) + "/";
        String prefix = StructureManager.assetId(folder);
        List<String> ids = new ArrayList<>(StructureManager.getStructureIds());
        Set<String> sent = reservedNames.get(currentTransport());

        if (sent != null)
        {
            for (String name : sent)
            {
                ids.add(StructureManager.assetId(name));
            }
        }

        int last = 0;

        for (String id : ids)
        {
            if (!id.startsWith(prefix))
            {
                continue;
            }

            try
            {
                last = Math.max(last, Integer.parseInt(id.substring(prefix.length())));
            }
            catch (NumberFormatException ignored)
            {
                /* Someone's own name under the same folder — it just isn't in the running */
            }
        }

        return folder + (last + 1);
    }

    /** Film ids are free-form, structure paths are not. */
    private static String sanitize(String id)
    {
        String path = id.trim().toLowerCase(Locale.ROOT).replace(' ', '_').replaceAll("[^a-z0-9/._-]", "");

        return path.isEmpty() ? "film" : path;
    }

    /**
     * @param name     path under the structures folder, without the extension
     * @param callback told whether the region really went, on the client thread — the replay is
     *                 its to make; a refused request reports false
     */
    public static void request(String name, BlockPos min, BlockPos max, Consumer<Boolean> callback)
    {
        Minecraft client = Minecraft.getInstance();

        if (!client.isSameThread())
        {
            BlockPos from = min == null ? null : min.immutable();
            BlockPos to = max == null ? null : max.immutable();
            client.execute(() -> request(name, from, to, callback));
            return;
        }

        if (!tryRequest(name, min, max, callback) && callback != null)
        {
            callback.accept(false);
        }
    }

    public static boolean tryRequest(String name, BlockPos min, BlockPos max, Consumer<Boolean> callback)
    {
        if (!Minecraft.getInstance().isSameThread())
        {
            return false;
        }

        return tryRequest(name, min, max, StructureSelection.getRevision(), callback);
    }

    /** The dialog passes the revision captured with its corners, before confirmation. */
    public static boolean tryRequest(String name, BlockPos min, BlockPos max, long selectionRevision, Consumer<Boolean> callback)
    {
        if (!Minecraft.getInstance().isSameThread())
        {
            return false;
        }

        releaseRetired();

        if (pending != null)
        {
            return false;
        }

        ClientNetwork.StructureCutScope scope = ClientNetwork.captureStructureCutScope();

        if (scope == null || !scope.acceptsPath(Objects.requireNonNull(name)))
        {
            return false;
        }

        Pending accepted = new Pending(UUID.randomUUID(), scope.supportsRequestIds(), name,
            Objects.requireNonNull(min).immutable(), Objects.requireNonNull(max).immutable(), selectionRevision, callback, scope);

        if (!reservedNames.computeIfAbsent(scope.connection(), (connection) -> new HashSet<>()).add(name))
        {
            return false;
        }

        pending = accepted;

        try
        {
            ClientNetwork.sendCutStructure(name, accepted.min(), accepted.max(), accepted.correlated() ? accepted.id() : null);
        }
        catch (RuntimeException | Error failure)
        {
            if (pending == accepted)
            {
                pending = null;
            }

            /* A send can fail after handing bytes off; keep its name reserved on this transport. */
            throw failure;
        }

        return true;
    }

    /** Trusted/manual compatibility entry point; core network replies use the correlated overload. */
    public static void onCut(boolean ok, String name)
    {
        Minecraft client = Minecraft.getInstance();

        if (!client.isSameThread())
        {
            client.execute(() -> onCut(ok, name));
            return;
        }

        finish(ok, name, null, null, false);
    }

    public static void onCut(boolean ok, String name, UUID id, ClientNetwork.StructureCutScope source)
    {
        Minecraft client = Minecraft.getInstance();

        if (!client.isSameThread())
        {
            client.execute(() -> onCut(ok, name, id, source));
            return;
        }

        finish(ok, name, id, source, true);
    }

    private static void finish(boolean ok, String name, UUID id, ClientNetwork.StructureCutScope source, boolean networkReply)
    {
        Pending completed = pending;

        if (completed == null || !completed.name().equals(name) || !completed.scope().isCurrent())
        {
            return;
        }

        if (networkReply && (!completed.scope().matches(source)
            || (completed.correlated() ? !completed.id().equals(id) : id != null)))
        {
            return;
        }

        pending = null;
        Minecraft mc = Minecraft.getInstance();
        StructureManager.invalidate();

        if (mc.player != null)
        {
            mc.player.displayClientMessage(Component.literal((ok ? UIKeys.STRUCTURE_CUT_DONE : UIKeys.STRUCTURE_CUT_FAILED)
                .format(StructureManager.assetId(name)).get()), true);
        }

        if (ok && StructureSelection.isReady() && StructureSelection.getRevision() == completed.selectionRevision()
            && completed.min().equals(StructureSelection.getMin()) && completed.max().equals(StructureSelection.getMax()))
        {
            StructureSelection.clear();
        }

        if (completed.callback() != null)
        {
            completed.callback().accept(ok);
        }
    }

    /** Retired callbacks are dropped; accepted names outlive a player/level scope on the same transport. */
    public static void releaseRetired()
    {
        Minecraft client = Minecraft.getInstance();

        if (!client.isSameThread())
        {
            client.execute(StructureCut::releaseRetired);
            return;
        }

        if (pending != null && !pending.scope().isCurrent())
        {
            pending = null;
        }

        reservedNames.keySet().removeIf((connection) -> !connection.isConnected());
    }

    private static Connection currentTransport()
    {
        ClientPacketListener listener = Minecraft.getInstance().getConnection();

        return listener == null ? null : listener.getConnection();
    }
}
