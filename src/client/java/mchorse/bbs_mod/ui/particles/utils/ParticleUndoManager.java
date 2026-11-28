package mchorse.bbs_mod.ui.particles.utils;

import mchorse.bbs_mod.data.types.MapType;
import mchorse.bbs_mod.particles.ParticleScheme;
import mchorse.bbs_mod.utils.Timer;
import mchorse.bbs_mod.utils.undo.IUndo;
import mchorse.bbs_mod.utils.undo.UndoManager;

/** Retained particle API over the shared whole-scheme history. */
public class ParticleUndoManager
{
    private UndoManager<MapType> undoManager;
    private ParticleScheme scheme;
    private MapType undoSnapshot;
    private final Timer undoCheckTimer = new Timer(400);

    public ParticleUndoManager(ParticleScheme scheme)
    {
        this.reset(scheme);
    }

    public void reset(ParticleScheme scheme)
    {
        this.scheme = scheme;
        this.undoManager = new UndoManager<>(100);
        this.undoSnapshot = scheme == null ? null : ParticleScheme.toData(scheme);
        this.undoCheckTimer.reset();
    }

    /** Bind a fresh undo/redo result while keeping the shared history and cursor. */
    public void rebind(ParticleScheme scheme)
    {
        this.scheme = scheme;
        this.undoSnapshot = scheme == null ? null : ParticleScheme.toData(scheme);
        this.undoCheckTimer.reset();
    }

    public void pushSnapshot(ParticleScheme scheme)
    {
        if (scheme != null)
        {
            this.scheme = scheme;
        }

        this.markBoundary();
    }

    /** Wake the first sampling interval without postponing an active interval. */
    public void markBoundary()
    {
        if (this.scheme != null && !this.undoCheckTimer.enabled)
        {
            this.undoCheckTimer.mark();
        }
    }

    public void trySubmit()
    {
        if (this.scheme != null && this.undoCheckTimer.checkRepeat())
        {
            this.commitCurrentSnapshot();
        }
    }

    private void flush()
    {
        this.commitCurrentSnapshot();
        this.undoCheckTimer.reset();
    }

    private void commitCurrentSnapshot()
    {
        if (this.scheme == null)
        {
            return;
        }

        MapType current = ParticleScheme.toData(this.scheme);

        if (this.undoSnapshot == null)
        {
            this.undoSnapshot = current;

            return;
        }

        if (!current.equals(this.undoSnapshot))
        {
            this.undoManager.pushUndo(new SchemeSnapshotUndo(this.undoSnapshot, current));
            this.undoSnapshot = current;
        }
    }

    public MapType undo()
    {
        this.flush();

        return this.undoSnapshot != null && this.undoManager.undo(this.undoSnapshot)
            ? this.undoSnapshot.copy().asMap()
            : null;
    }

    public MapType redo()
    {
        this.flush();

        return this.undoSnapshot != null && this.undoManager.redo(this.undoSnapshot)
            ? this.undoSnapshot.copy().asMap()
            : null;
    }

    /** Timer sampling groups the edits; the shared manager owns navigation and pruning. */
    private static class SchemeSnapshotUndo implements IUndo<MapType>
    {
        private final MapType before;
        private final MapType after;

        public SchemeSnapshotUndo(MapType before, MapType after)
        {
            this.before = before.copy().asMap();
            this.after = after.copy().asMap();
        }

        @Override
        public IUndo<MapType> noMerging()
        {
            return this;
        }

        @Override
        public boolean isMergeable(IUndo<MapType> undo)
        {
            return false;
        }

        @Override
        public void merge(IUndo<MapType> undo)
        {}

        @Override
        public void undo(MapType context)
        {
            context.elements.clear();
            context.combine(this.before);
        }

        @Override
        public void redo(MapType context)
        {
            context.elements.clear();
            context.combine(this.after);
        }
    }
}
