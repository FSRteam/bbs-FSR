package mchorse.bbs_mod.plugin.manager;

import mchorse.bbs_mod.plugin.manager.PluginStructuralRegistrationWindow.Kind;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/** Executes one complete structural generation replacement at a host safepoint. */
final class PluginStructuralReloadCoordinator
{
    @FunctionalInterface
    interface Safepoint
    {
        void run(Runnable operation, Set<Kind> changes);
    }

    private final Safepoint safepoint;
    private final BooleanSupplier busy;

    PluginStructuralReloadCoordinator(Safepoint safepoint, BooleanSupplier busy)
    {
        this.safepoint = Objects.requireNonNull(safepoint, "safepoint");
        this.busy = Objects.requireNonNull(busy, "busy");
    }

    void replace(
        PluginStructuralRegistrationWindow incumbent,
        PluginStructuralRegistrationWindow candidate,
        BiConsumer<String, Throwable> rebuildFailure
    )
    {
        EnumSet<Kind> changes = EnumSet.noneOf(Kind.class);

        if (incumbent != null)
        {
            changes.addAll(incumbent.kinds());
        }
        if (candidate != null)
        {
            changes.addAll(candidate.kinds());
        }

        /* A recording can have started during preparation, even for a content-only update. */
        this.safepoint.run(() ->
        {
            if (this.busy.getAsBoolean())
            {
                throw new ReloadBusyException();
            }

            if (changes.isEmpty())
            {
                return;
            }

            Set<Class<?>> forms = incumbent == null ? Set.of() : incumbent.formTypes();
            Set<Class<?>> clips = incumbent == null ? Set.of() : incumbent.clipTypes();
            PluginStructuralInstanceTracker.Snapshot snapshot = forms.isEmpty() && clips.isEmpty()
                ? null : PluginStructuralInstanceTracker.snapshot(forms, clips);

            if (incumbent != null)
            {
                incumbent.deactivate();
            }

            try
            {
                if (candidate != null)
                {
                    candidate.activate();
                }
            }
            catch (Throwable error)
            {
                if (incumbent != null)
                {
                    try
                    {
                        incumbent.activate();
                    }
                    catch (Throwable restoreError)
                    {
                        error.addSuppressed(restoreError);
                    }
                }

                throw error;
            }
            finally
            {
                if (snapshot != null)
                {
                    snapshot.rebuild(rebuildFailure);
                }
            }
        }, changes);
    }

    static final class ReloadBusyException extends IllegalStateException
    {
        ReloadBusyException()
        {
            super("plugin reload is unavailable while recording or export is active");
        }
    }
}
