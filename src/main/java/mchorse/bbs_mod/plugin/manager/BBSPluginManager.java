package mchorse.bbs_mod.plugin.manager;

import mchorse.bbs_mod.BBSMod;
import mchorse.bbs_mod.api.plugin.BBSPlugin;
import mchorse.bbs_mod.api.plugin.BBSPluginDescriptor;
import mchorse.bbs_mod.api.plugin.BBSPluginDiagnostic;
import mchorse.bbs_mod.api.plugin.BBSPluginDiagnosticSeverity;
import mchorse.bbs_mod.api.plugin.BBSPluginDiagnosticSink;
import mchorse.bbs_mod.api.plugin.BBSPluginKind;
import mchorse.bbs_mod.api.plugin.BBSPluginManifest;
import mchorse.bbs_mod.api.plugin.BBSPluginSide;
import mchorse.bbs_mod.api.plugin.BBSPluginState;
import mchorse.bbs_mod.api.plugin.BBSPluginStopReason;
import mchorse.bbs_mod.events.EventBus;
import mchorse.bbs_mod.events.EventSubscription;
import mchorse.bbs_mod.plugin.artifact.PluginArtifactStore;
import mchorse.bbs_mod.plugin.artifact.PluginArtifactStoreException;
import mchorse.bbs_mod.plugin.artifact.PluginArtifactRetention;
import mchorse.bbs_mod.plugin.artifact.PluginInstallationStore;
import mchorse.bbs_mod.plugin.manager.PluginInventory.Source;
import mchorse.bbs_mod.plugin.watch.PluginDirectoryReconciler;
import mchorse.bbs_mod.plugin.watch.PluginDirectorySnapshot;
import mchorse.bbs_mod.plugin.artifact.PluginShadowArtifact;
import mchorse.bbs_mod.plugin.artifact.PluginValidatedArtifact;
import mchorse.bbs_mod.plugin.content.PluginContentKind;
import mchorse.bbs_mod.plugin.content.PluginContentSnapshot;
import mchorse.bbs_mod.plugin.host.PluginRoutingSourcePack;
import mchorse.bbs_mod.plugin.loader.PluginGenerationClassLoader;
import mchorse.bbs_mod.plugin.runtime.ActivePluginGeneration;
import mchorse.bbs_mod.plugin.runtime.ActivePluginIndex;
import mchorse.bbs_mod.plugin.runtime.PluginContributionLedger;
import mchorse.bbs_mod.plugin.runtime.PluginOwner;
import mchorse.bbs_mod.plugin.watch.PluginApplyMode;
import mchorse.bbs_mod.plugin.watch.PluginArtifactFingerprint;
import mchorse.bbs_mod.plugin.watch.PluginDirectoryWatcher;
import mchorse.bbs_mod.plugin.watch.PluginWatchIntent;
import mchorse.bbs_mod.resources.AssetProvider;
import mchorse.bbs_mod.resources.ISourcePack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.lang.reflect.InvocationTargetException;
import java.util.function.Predicate;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * FSR-owned hot plugin lifecycle. It is deliberately independent from the
 * NeoForge mod/addon lifecycle and serializes every filesystem intent.
 */
public final class BBSPluginManager implements AutoCloseable
{
    private static final Logger LOGGER = LoggerFactory.getLogger("bbs-plugin-runtime");
    private static final Duration DRAIN_TIMEOUT = Duration.ofSeconds(5);
    private static final String PLUGIN_MANIFEST = "META-INF/bbs-plugin.json";

    private final Path gameDirectory;
    private final Path pluginDirectory;
    private final Path dataDirectory;
    private final boolean physicalClient;
    private final Predicate<String> legacyAddonConflict;
    private final EventBus eventBus;
    private final AssetProvider assetProvider;
    private final PluginInventory inventory = new PluginInventory();
    private final PluginInstallationStore installations;
    private final PluginPreferences preferences;
    private final PluginArtifactStore artifactStore;
    private final ActivePluginIndex<PluginRuntimeGeneration> active = new ActivePluginIndex<>();
    private final ScheduledExecutorService lifecycle = Executors.newSingleThreadScheduledExecutor((runnable) ->
    {
        Thread thread = new Thread(runnable, "BBS plugin lifecycle");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<String, Long> nextGenerations = new HashMap<>();
    private final Map<String, PluginStatus> statuses = new LinkedHashMap<>();
    private volatile List<PluginStatus> publishedStatuses = List.of();
    private final Map<String, Request> deferred = new LinkedHashMap<>();
    private final Map<String, String> cancelled = new HashMap<>();
    private final Map<String, PluginArtifactRetention> backups = new HashMap<>();
    private final Set<String> requireManual = new HashSet<>();
    private boolean retryScheduled;
    private boolean startupScan;
    private boolean manualScan;
    private long scanTicket;
    private final Map<String, Path> activeSources = new HashMap<>();
    private final Set<String> restartRequired = new HashSet<>();
    private final Map<PluginEventProxyKey, EventSubscription> eventProxies = new HashMap<>();
    private final Map<String, AutoCloseable> sourcePacks = new HashMap<>();
    private final PluginParticleComponents particleComponents = new PluginParticleComponents();
    private final PluginStructuralReloadCoordinator structuralReload = new PluginStructuralReloadCoordinator(
        this::runStructuralSafepoint,
        this::isStructuralReloadBusy
    );
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean started = new AtomicBoolean();
    private volatile PluginDirectoryWatcher watcher;

    public BBSPluginManager(
        Path gameDirectory,
        boolean physicalClient,
        Predicate<String> legacyAddonConflict,
        EventBus eventBus,
        AssetProvider assetProvider
    )
    {
        this.gameDirectory = requireDirectory(gameDirectory, "gameDirectory");
        this.pluginDirectory = this.gameDirectory.resolve("config/bbs/plugins").normalize();
        this.dataDirectory = this.gameDirectory.resolve("config/bbs/plugin-data").normalize();
        this.physicalClient = physicalClient;
        this.legacyAddonConflict = legacyAddonConflict == null ? (id) -> false : legacyAddonConflict;
        this.eventBus = eventBus;
        this.assetProvider = assetProvider;
        this.installations = new PluginInstallationStore(this.pluginDirectory);
        this.preferences = new PluginPreferences(this.pluginDirectory.resolveSibling("plugin-preferences.json"));
        this.artifactStore = new PluginArtifactStore(this.gameDirectory.resolve("config/bbs/plugin-cache"));
    }

    public BBSPluginManager(Path gameDirectory, boolean physicalClient, EventBus eventBus, AssetProvider assetProvider)
    {
        this(gameDirectory, physicalClient, (id) -> false, eventBus, assetProvider);
    }

    public Path pluginDirectory()
    {
        return this.pluginDirectory;
    }

    public Map<String, PluginParticleComponentClass> particleComponents()
    {
        return this.particleComponents.snapshot();
    }

    public boolean autoApply()
    {
        return this.preferences.autoApply();
    }

    public void setAutoApply(boolean autoApply)
    {
        this.submit("<runtime>", () ->
        {
            this.preferences.setAutoApply(autoApply);
            PluginDirectoryWatcher current = this.watcher;

            if (current != null)
            {
                current.setAutoApply(autoApply);
            }

            this.applyInventory(false, false);
            return OK;
        });
    }

    /** The client must never wait on the thread that may itself be waiting for a client safepoint. */
    public List<PluginStatus> diagnostics()
    {
        return this.publishedStatuses;
    }

    public void start()
    {
        if (this.closed.get() || !this.started.compareAndSet(false, true))
        {
            return;
        }

        this.submit("<runtime>", () ->
        {
            Files.createDirectories(this.pluginDirectory);
            Files.createDirectories(this.dataDirectory);
            this.preferences.load();
            this.installations.recover(id -> this.preferences.setEnabled(id, false));
            this.watcher = new PluginDirectoryWatcher(this.pluginDirectory, this.autoApply(),
                this::enqueueIntent, this::recordWatcherError);
            /* Registration precedes the single startup scan, closing the discovery gap. */
            this.watcher.start();
            return OK;
        });
    }

    public void rescan()
    {
        PluginDirectoryWatcher current = this.watcher;

        if (current != null)
        {
            current.requestRescan(true);
        }
    }

    public void reload(String id)
    {
        this.apply(id, null);
    }

    public void disable(String id)
    {
        this.setEnabled(id, false);
    }

    public void enable(String id)
    {
        this.setEnabled(id, true);
    }

    public CompletableFuture<PluginOperationResult> apply(String id, String expected)
    {
        return this.submit(id, () ->
        {
            Source source = this.inventory.get(id);
            var active = this.active.active(id);
            String hash = source != null ? source.sha256() : active == null ? "" : active.contributions().artifactHash();

            if (hash.isEmpty() || expected != null && !hash.equals(expected))
            {
                throw new IOException("Selected plugin has changed. Refresh the plugin list.");
            }

            return this.run(new Request(id, Action.APPLY, source, null, true));
        });
    }

    public CompletableFuture<PluginOperationResult> setEnabled(String id, boolean enabled)
    {
        return this.submit(id, () -> this.run(new Request(id, enabled ? Action.ENABLE : Action.DISABLE,
            this.inventory.get(id), null, true)));
    }

    public CompletableFuture<PluginOperationResult> setLocalWatch(String id, boolean watch)
    {
        return this.submit(id, () ->
        {
            this.preferences.setLocalWatch(id, watch);
            this.updatePreferences(id);
            this.applyInventory(false, false);
            return OK;
        });
    }

    public CompletableFuture<PluginOperationResult> install(Path path, String id, String version, String hash, long size)
    {
        return this.submit(id, () ->
        {
            Source candidate = this.inventory.inspect(path.toAbsolutePath().normalize(), hash);

            if (!candidate.validation().accepted())
            {
                return this.invalid(id, candidate);
            }
            if (!candidate.descriptor().id().equals(id) || !candidate.descriptor().version().equals(version)
                || candidate.validation().sizeBytes() != size)
            {
                throw new IOException("Plugin identity or size changed after selection");
            }

            return this.run(new Request(id, Action.INSTALL, this.inventory.get(id), candidate, true));
        });
    }

    public CompletableFuture<PluginOperationResult> remove(String id)
    {
        return this.submit(id, () -> this.run(new Request(id, Action.REMOVE, this.inventory.get(id), null, true)));
    }

    public CompletableFuture<PluginOperationResult> restore(String id)
    {
        return this.submit(id, () ->
        {
            Source installed = this.inventory.get(id);
            var current = this.artifactStore.current(id);
            var ref = current.isPresent() && (installed == null || !installed.sha256().equals(current.get().sha256()))
                ? current.get() : this.artifactStore.previous(id).orElseThrow(() -> new IOException("No verified backup"));
            Source backup = this.inventory.inspect(ref.path(), ref.sha256());

            if (!backup.validation().accepted() || !id.equals(backup.descriptor().id()))
            {
                throw new IOException("Backup is no longer compatible");
            }

            return this.run(new Request(id, Action.INSTALL, installed, backup, true));
        });
    }

    public CompletableFuture<PluginOperationResult> cancelPending(String id)
    {
        return this.submit(id, () ->
        {
            Request request = this.deferred.remove(id);

            if (request == null || request.action() == Action.APPLY)
            {
                this.cancelled.put(id, this.diskHash(id));
            }

            this.recordStatus(id, null, this.idleState(id), "CANCELLED", null);
            return OK;
        });
    }

    private BBSPluginState idleState(String id)
    {
        return this.active.active(id) != null ? BBSPluginState.ACTIVE
            : !this.preferences.enabled(id) ? BBSPluginState.DISABLED : BBSPluginState.LOGICALLY_UNLOADED;
    }

    private String diskHash(String id)
    {
        Source source = this.inventory.get(id);
        return source == null ? "" : source.sha256();
    }

    private CompletableFuture<PluginOperationResult> submit(String id, Operation operation)
    {
        if (this.closed.get())
        {
            return CompletableFuture.completedFuture(new PluginOperationResult(false, "Plugin runtime is closed"));
        }

        return CompletableFuture.supplyAsync(() ->
        {
            try
            {
                return operation.execute();
            }
            catch (Exception | LinkageError error)
            {
                return this.reject(id, "OPERATION", error);
            }
        }, this.lifecycle);
    }

    @FunctionalInterface
    private interface Operation
    {
        PluginOperationResult execute() throws Exception;
    }

    private enum Action { APPLY, INSTALL, REMOVE, ENABLE, DISABLE }

    private record Request(String id, Action action, Source installed, Source candidate, boolean manual) {}

    public record PluginOperationResult(boolean success, String message) {}

    private static final PluginOperationResult OK = new PluginOperationResult(true, "Applied");

    @Override
    public void close()
    {
        if (!this.closed.compareAndSet(false, true))
        {
            return;
        }

        PluginDirectoryWatcher current = this.watcher;

        if (current != null)
        {
            current.close();
        }

        Future<?> completion = this.lifecycle.submit(this::shutdownOnLifecycleThread);

        try
        {
            completion.get(15, TimeUnit.SECONDS);
        }
        catch (Exception error)
        {
            LOGGER.error("[bbs-plugin] hot plugin shutdown did not complete cleanly", error);
        }
        finally
        {
            this.lifecycle.shutdownNow();
        }
    }

    private void enqueueIntent(PluginWatchIntent intent)
    {
        this.submit("<directory>", () ->
        {
            if (intent.action() == PluginWatchIntent.Action.UPSERT)
            {
                Path path = intent.artifactPath().orElseThrow();
                String hash = intent.fingerprint().orElseThrow().sha256();

                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                {
                    Source source = this.inventory.inspect(path, hash);
                    this.inventory.replace(path, source);
                    this.applyInventory(false, false);
                }
            }
            else
            {
                /* A rename can arrive as DELETE followed by CREATE. Inspect both sides together. */
                this.scan(intent.trigger() == PluginWatchIntent.Trigger.STARTUP,
                    intent.applyMode() == PluginApplyMode.MANUAL_APPLY);
            }

            return OK;
        });
    }

    private void scan(boolean startup, boolean manual) throws IOException
    {
        this.startupScan |= startup;
        this.manualScan |= manual;
        long ticket = ++this.scanTicket;
        PluginDirectorySnapshot first = PluginDirectoryReconciler.scan(this.pluginDirectory);

        this.lifecycle.schedule(() -> this.submit("<directory>", () ->
        {
            if (ticket != this.scanTicket)
            {
                return OK;
            }

            PluginDirectorySnapshot next = PluginDirectoryReconciler.scan(this.pluginDirectory);

            if (!next.artifacts().equals(first.artifacts()))
            {
                this.scan(false, false);
                return OK;
            }

            this.inventory.reconcile(next);
            boolean initial = this.startupScan;
            boolean force = this.manualScan;
            this.startupScan = this.manualScan = false;
            this.applyInventory(initial, force);
            return OK;
        }), PluginDirectoryWatcher.DEFAULT_CONFIG.stabilityInterval().toMillis(), TimeUnit.MILLISECONDS);
    }

    private Map<String, BBSPluginDescriptor> activeDescriptors()
    {
        Map<String, BBSPluginDescriptor> descriptors = new LinkedHashMap<>();
        this.active.snapshot().generations().forEach((id, live) -> descriptors.put(id, live.contributions().descriptor()));
        return descriptors;
    }

    private void applyInventory(boolean startup, boolean manual)
    {
        long revision = this.active.snapshot().revision();
        Map<String, BBSPluginDescriptor> candidates = this.inventory.descriptors();
        Set<String> ordered = new LinkedHashSet<>(PluginDependencies.order(candidates));
        ordered.addAll(this.inventory.ids());
        List<String> activeIds = PluginDependencies.order(this.activeDescriptors());
        ordered.addAll(activeIds.reversed());
        ordered.addAll(new ArrayList<>(this.statuses.keySet()));

        for (String id : ordered)
        {
            Source source = this.inventory.get(id);
            var live = this.active.active(id);
            PluginStatus previous = this.statuses.get(id);
            Request deferredRequest = this.deferred.get(id);

            if (deferredRequest != null && deferredRequest.manual())
            {
                continue;
            }

            if (deferredRequest != null && (source != deferredRequest.installed() || this.inventory.duplicate(id)))
            {
                this.deferred.remove(id);
            }
            if (source == null && live == null)
            {
                if (previous != null && previous.displaySource() != null)
                {
                    this.deferred.remove(id);
                    this.recordStatus(id, null, BBSPluginState.LOGICALLY_UNLOADED, "REMOVED", null);
                }
                continue;
            }

            if (this.inventory.duplicate(id))
            {
                this.reject(id, "DUPLICATE_ID", new IllegalStateException("Multiple files declare plugin " + id));
                continue;
            }

            if (source != null && live != null && source.sha256().equals(live.contributions().artifactHash()))
            {
                this.activeSources.put(id, source.path());
                this.cancelled.remove(id);
                this.deferred.remove(id);
                if (previous != null && (previous.pending() || !previous.candidateSha256().isEmpty()
                    || previous.lastCode().equals("DUPLICATE_ID")))
                {
                    this.recordStatus(id, null, BBSPluginState.ACTIVE, "UNCHANGED", null);
                }
                continue;
            }

            if (!this.preferences.enabled(id))
            {
                this.recordStatus(id, null, BBSPluginState.DISABLED, "DISABLED", null);
                continue;
            }

            String hash = this.diskHash(id);

            if (!manual && hash.equals(this.cancelled.get(id)))
            {
                continue;
            }
            this.cancelled.remove(id);

            if (!manual && (this.requireManual.contains(id) || !startup && (!this.autoApply() || !this.preferences.localWatch(id))))
            {
                this.deferred.remove(id);
                this.recordStatus(id, null, BBSPluginState.RELOAD_PENDING, "WATCH_PENDING", null);
                continue;
            }

            if (source != null)
            {
                if (!source.validation().accepted())
                {
                    this.invalid(id, source);
                    continue;
                }
                if (!manual && hash.equals(this.preferences.failedHash(id)))
                {
                    if (previous == null || !hash.equals(previous.candidateSha256()))
                    {
                        this.recordStatus(id, null, BBSPluginState.FAILED, "RETRY_MANUALLY", null);
                    }
                    continue;
                }
                String cycle = PluginDependencies.cycleProblem(id, candidates);
                if (cycle != null)
                {
                    this.reject(id, "DEPENDENCY", new IllegalStateException(cycle));
                    continue;
                }
            }

            this.run(new Request(id, Action.APPLY, source, null, manual));
        }

        if (revision != this.active.snapshot().revision())
        {
            this.retryDependencies();
        }
    }

    private PluginOperationResult invalid(String id, Source source)
    {
        var validation = source.validation();
        BBSPluginState state = switch (validation.status())
        {
            case INCOMPATIBLE -> BBSPluginState.INCOMPATIBLE;
            case RESTART_REQUIRED -> BBSPluginState.RESTART_REQUIRED;
            default -> BBSPluginState.FAILED;
        };
        String message = validation.issues().isEmpty() ? validation.status().name() : validation.issues().getFirst().message();
        this.recordStatus(id, source.descriptor(), state, "VALIDATE", new IllegalArgumentException(message));
        return new PluginOperationResult(false, message);
    }

    private PluginOperationResult reject(String id, String code, Throwable error)
    {
        this.recordStatus(id, null, BBSPluginState.FAILED, code, error);
        return new PluginOperationResult(false, safeMessage(error));
    }

    private void checkBusy()
    {
        if (this.physicalClient)
        {
            this.runStructuralSafepoint(() ->
            {
                if (this.isStructuralReloadBusy())
                {
                    throw new PluginStructuralReloadCoordinator.ReloadBusyException();
                }
            }, Set.of());
        }
    }

    private PluginOperationResult run(Request request)
    {
        String id = request.id();
        this.deferred.remove(id);
        this.cancelled.remove(id);
        this.requireManual.remove(id);

        try
        {
            if (this.restartRequired.contains(id))
            {
                this.recordStatus(id, null, BBSPluginState.RESTART_REQUIRED, "RESTART_REQUIRED", null);
                return new PluginOperationResult(false, "Restart required");
            }
            if (this.inventory.duplicate(id))
            {
                throw new IOException("Multiple files declare plugin " + id);
            }

            Source source = request.installed();
            boolean removing = request.action() == Action.DISABLE || request.action() == Action.REMOVE
                || request.action() == Action.APPLY && source == null;
            Source candidate = request.action() == Action.INSTALL ? request.candidate() : source;

            if (!removing)
            {
                if (candidate == null)
                {
                    throw new IOException("No installed file for " + id);
                }
                for (var owner : this.activeSources.entrySet())
                {
                    if (!owner.getKey().equals(id) && owner.getValue().equals(candidate.path()))
                    {
                        throw new IOException("Source is still owned by " + owner.getKey() + ". Use a separate JAR for " + id);
                    }
                }
                if (!candidate.validation().accepted())
                {
                    return this.invalid(id, candidate);
                }
                if (this.legacyAddonConflict.test(id))
                {
                    throw new IOException("Plugin id conflicts with a startup addon");
                }
                if (request.action() == Action.APPLY && !this.preferences.enabled(id))
                {
                    throw new IOException("Enable this plugin before reloading");
                }
            }

            String problem = removing ? PluginDependencies.removalProblem(id, this.activeDescriptors())
                : PluginDependencies.problem(candidate.descriptor(), this.activeDescriptors());

            if (problem != null)
            {
                return this.reject(id, "DEPENDENCY", new IllegalStateException(problem));
            }

            this.checkBusy();
            if (request.action() == Action.APPLY && source == null)
            {
                Path path = this.activeSources.get(id);
                if (path == null || !Files.notExists(path, LinkOption.NOFOLLOW_LINKS))
                {
                    throw new IOException("Deletion is no longer current");
                }
            }

            if (removing)
            {
                this.removeOrDisable(request);
            }
            else
            {
                this.activate(request, candidate.validation().artifact());
            }

            if (this.restartRequired.contains(id))
            {
                return new PluginOperationResult(false, this.statuses.get(id).lastMessage());
            }

            if (request.manual())
            {
                this.retryDependencies();
            }
            return OK;
        }
        catch (PluginStructuralReloadCoordinator.ReloadBusyException busy)
        {
            this.deferred.put(id, request);
            this.recordStatus(id, request.candidate() == null ? null : request.candidate().descriptor(),
                BBSPluginState.RELOAD_REJECTED_BUSY, "DEFERRED_BUSY", busy);
            this.scheduleRetry();
            return new PluginOperationResult(true, "Waiting for recording or export to finish");
        }
        catch (Exception | LinkageError error)
        {
            if (request.candidate() != null)
            {
                return this.reject(id, "INSTALL", new IOException(request.candidate().descriptor().version() + " · " + safeMessage(error), error));
            }
            return this.reject(id, "OPERATION", error);
        }
    }

    private void retryDependencies()
    {
        if (this.statuses.values().stream().anyMatch(status -> "DEPENDENCY".equals(status.lastCode())))
        {
            this.submit("<dependencies>", () ->
            {
                this.applyInventory(false, false);
                return OK;
            });
        }
    }

    private static boolean stillCurrent(Source source)
    {
        try
        {
            return source == null || PluginArtifactFingerprint.capture(source.path()).sha256().equals(source.sha256());
        }
        catch (IOException error)
        {
            return false;
        }
    }

    private void scheduleRetry()
    {
        if (this.retryScheduled || this.closed.get())
        {
            return;
        }

        this.retryScheduled = true;
        this.lifecycle.schedule(() ->
        {
            this.retryScheduled = false;
            if (this.closed.get() || this.deferred.isEmpty())
            {
                return;
            }

            try
            {
                this.checkBusy();

                for (Request request : List.copyOf(this.deferred.values()))
                {
                    String id = request.id();
                    if (!this.deferred.remove(id, request))
                    {
                        continue;
                    }
                    if (request.installed() != this.inventory.get(id) || !stillCurrent(request.installed())
                        || !stillCurrent(request.candidate()))
                    {
                        if (request.manual())
                        {
                            this.requireManual.add(id);
                            this.recordStatus(id, null, BBSPluginState.RELOAD_PENDING, "STALE_INTENT",
                                new IOException("Selected file changed during export. Select it again."));
                        }
                        this.submit(id, () ->
                        {
                            this.scan(false, false);
                            return OK;
                        });
                        continue;
                    }
                    this.run(request);
                }
                this.retryDependencies();
            }
            catch (PluginStructuralReloadCoordinator.ReloadBusyException busy)
            {
                this.scheduleRetry();
            }
            catch (RuntimeException error)
            {
                this.recordWatcherError(error);
                this.scheduleRetry();
            }
        }, 500, TimeUnit.MILLISECONDS);
    }

    private void removeOrDisable(Request request) throws IOException
    {
        String id = request.id();
        boolean disable = request.action() == Action.DISABLE;
        Source installed = request.installed();

        try (var change = request.action() == Action.REMOVE
            ? this.installations.remove(id, installed == null ? null : installed.path(), this.diskHash(id)) : null)
        {
            if (disable)
            {
                this.preferences.setEnabled(id, false);
            }
            try
            {
                this.unload(id, disable ? BBSPluginStopReason.DISABLED : BBSPluginStopReason.REMOVED);
            }
            catch (RuntimeException error)
            {
                if (disable)
                {
                    this.preferences.setEnabled(id, true);
                }
                throw error;
            }

            if (change != null)
            {
                this.inventory.replace(change.target(), null);
                change.commit();
            }
            if (!this.restartRequired.contains(id))
            {
                this.recordStatus(id, null, this.idleState(id), disable ? "DISABLED" : "REMOVED", null);
            }
        }
    }

    private void activate(Request request, PluginValidatedArtifact validated) throws Exception
    {
        String pluginId = request.id();
        Path normalized = validated.source();
        ActivePluginGeneration<PluginRuntimeGeneration> incumbent = this.active.active(pluginId);
        PluginInstallationStore.Transaction change = null;
        boolean enabling = !this.preferences.enabled(pluginId);
        boolean preparing = false;
        PluginOwner owner = new PluginOwner(pluginId, this.nextGenerations.merge(pluginId, 1L, Long::sum));
        PluginRuntimeGeneration candidate = null;
        PluginShadowArtifact shadow = null;
        boolean published = false;
        boolean structuralCommitted = false;

        try
        {
            shadow = this.artifactStore.stage(validated);
            Set<String> replaceableStructuralKeys = incumbent == null
                ? Set.of()
                : incumbent.contributions().structuralRegistrations().keys();
            preparing = true;
            candidate = this.prepare(shadow, owner, replaceableStructuralKeys);
            preparing = false;
            this.recordStatus(pluginId, validated.descriptor(), BBSPluginState.STAGED, "PREPARE", null);

            if (request.action() == Action.INSTALL)
            {
                Source previous = request.installed();
                change = this.installations.install(normalized, pluginId, validated.descriptor().version(),
                    validated.sha256(), validated.sizeBytes(), previous == null ? null : previous.path(),
                    previous == null ? "" : previous.sha256());
                normalized = change.target();
            }
            if (enabling)
            {
                this.preferences.setEnabled(pluginId, true);
            }

            PluginArtifactFingerprint commitFingerprint = PluginArtifactFingerprint.capture(normalized);

            if (!commitFingerprint.sha256().equals(validated.sha256()))
            {
                throw new IllegalStateException("plugin source changed while the candidate was being prepared");
            }

            this.installEventProxies(pluginId, candidate.eventRoutes().keySet());
            this.ensureSourcePack(pluginId, candidate.content() != null);
            PluginRuntimeGeneration committedCandidate = candidate;
            this.structuralReload.replace(
                incumbent == null ? null : incumbent.contributions().structuralRegistrations(),
                committedCandidate.structuralRegistrations(),
                (type, error) -> this.recordDiagnostic(
                    pluginId,
                    owner.generation(),
                    BBSPluginDiagnosticSeverity.ERROR,
                    "REBUILD_FAILED",
                    "failed to rebuild structural instance '" + type + "': " + safeMessage(error),
                    error.getClass().getName()
                )
            );
            structuralCommitted = true;
            ActivePluginGeneration<PluginRuntimeGeneration> publishedGeneration =
                new ActivePluginGeneration<>(owner, candidate);

            /* No fallible host operation belongs between the root swap and
             * capturing the incumbent that must be retired. */
            ActivePluginGeneration<PluginRuntimeGeneration> retired = this.active.replace(
                incumbent == null ? null : incumbent.owner(),
                publishedGeneration
            );
            published = true;

            this.activeSources.put(pluginId, normalized);
            if (change != null)
            {
                this.inventory.replace(normalized, request.candidate().at(normalized));
            }

            if (candidate.content() == null)
            {
                this.closeSourcePack(pluginId);
            }

            this.refreshClientProjection(incumbent == null ? null : incumbent.contributions().content(), candidate.content());

            if (retired != null)
            {
                this.retire(pluginId, retired, BBSPluginStopReason.RELOAD);
            }

            this.pruneEventProxies(pluginId, candidate.eventRoutes().keySet());
            if (change != null)
            {
                change.commit();
            }
            this.backups.put(pluginId, this.artifactStore.commit(shadow));
            this.preferences.setFailedHash(pluginId, "");

            if (!this.restartRequired.contains(pluginId))
            {
                this.recordStatus(pluginId, validated.descriptor(), BBSPluginState.ACTIVE, "COMMIT", null);
            }
        }
        catch (Throwable error)
        {
            if (published)
            {
                this.restartRequired.add(pluginId);
                this.recordStatus(pluginId, validated.descriptor(), BBSPluginState.RESTART_REQUIRED, "POST_COMMIT", error);
                return;
            }
            else if (candidate != null)
            {
                if (structuralCommitted)
                {
                    try
                    {
                        this.structuralReload.replace(
                            candidate.structuralRegistrations(),
                            incumbent == null ? null : incumbent.contributions().structuralRegistrations(),
                            (type, rebuildError) -> LOGGER.warn("[bbs-plugin] rollback rebuild failed for {}", type, rebuildError)
                        );
                    }
                    catch (Throwable rollbackError)
                    {
                        error.addSuppressed(rollbackError);
                    }
                }

                this.closeCandidate(candidate);
            }

            if (!published && incumbent == null)
            {
                this.closeProxyRoutes(pluginId);
                this.closeSourcePack(pluginId);
            }
            else if (!published)
            {
                PluginRuntimeGeneration activeRuntime = incumbent.contributions();
                this.pruneEventProxies(pluginId, activeRuntime.eventRoutes().keySet());

                if (activeRuntime.content() == null)
                {
                    this.closeSourcePack(pluginId);
                }
            }

            if (preparing)
            {
                this.preferences.setFailedHash(pluginId, validated.sha256());
            }
            throw error;
        }
        finally
        {
            try
            {
                if (change != null)
                {
                    if (published)
                    {
                        change.commit();
                    }
                    change.close();
                }
            }
            finally
            {
                if (!published && enabling && this.preferences.enabled(pluginId))
                {
                    this.preferences.setEnabled(pluginId, false);
                }
            }
        }
    }

    private PluginRuntimeGeneration prepare(PluginShadowArtifact shadow, PluginOwner owner, Set<String> replaceableStructuralKeys) throws Exception
    {
        BBSPluginManifest manifest = shadow.manifest();
        BBSPluginDescriptor descriptor = shadow.descriptor();

        if (manifest.side() == BBSPluginSide.CLIENT && !this.physicalClient)
        {
            throw new IllegalStateException("client-only plugin cannot load on dedicated server");
        }

        if (manifest.side() == BBSPluginSide.DEDICATED_SERVER && this.physicalClient)
        {
            throw new IllegalStateException("dedicated-server-only plugin cannot load on client");
        }

        PluginContentSnapshot content = manifest.kind() == BBSPluginKind.CONTENT
            ? this.readContent(shadow, owner)
            : null;
        PluginGenerationClassLoader loader = null;
        List<BBSPlugin> entrypoints = new ArrayList<>();

        if (manifest.kind() == BBSPluginKind.CODE)
        {
            loader = new PluginGenerationClassLoader(shadow.path().toUri().toURL(), BBSPlugin.class.getClassLoader());

            try
            {
                this.instantiateEntrypoint(loader, manifest.commonEntrypoint(), entrypoints);

                if (this.physicalClient)
                {
                    this.instantiateEntrypoint(loader, manifest.clientEntrypoint(), entrypoints);
                }
            }
            catch (Throwable error)
            {
                try
                {
                    loader.close();
                }
                catch (Throwable closeError)
                {
                    error.addSuppressed(closeError);
                }

                throw error;
            }
        }

        PluginContributionLedger ledger = new PluginContributionLedger(owner);
        PluginRuntimeGeneration generation = null;

        try
        {
            Path pluginData = this.dataDirectory.resolve(owner.pluginId()).normalize();

            Files.createDirectories(pluginData);
            BBSPluginDiagnosticSink sink = this.diagnosticSink(owner);
            PluginStructuralRegistrationWindow structuralRegistrations = new PluginStructuralRegistrationWindow(owner, replaceableStructuralKeys);
            PluginGenerationContext context = new PluginGenerationContext(
                descriptor,
                owner,
                pluginData,
                sink,
                ledger,
                loader,
                structuralRegistrations,
                PluginStructuralRegistryAdapters.forms(
                    structuralRegistrations,
                    descriptor,
                    owner,
                    ledger,
                    BBSMod::getForms
                ),
                PluginStructuralRegistryAdapters.clips(
                    structuralRegistrations,
                    descriptor,
                    owner,
                    ledger,
                    BBSMod::getFactoryCameraClips,
                    BBSMod::getFactoryActionClips
                ),
                PluginStructuralRegistryAdapters.particles(
                    structuralRegistrations,
                    descriptor,
                    owner,
                    ledger,
                    this.particleComponents,
                    loader,
                    BBSMod::getAddonParticleComponentClasses
                ),
                (extensionType) -> this.createClientExtension(
                    extensionType,
                    descriptor,
                    owner,
                    ledger,
                    structuralRegistrations,
                    sink
                )
            );
            generation = new PluginRuntimeGeneration(
                owner,
                descriptor,
                shadow.sha256(),
                content,
                ledger,
                context,
                entrypoints,
                loader
            );
            generation.prepareAndStart();
            return generation;
        }
        catch (Throwable error)
        {
            try
            {
                if (generation != null)
                {
                    generation.close();
                }
                else
                {
                    ledger.close();

                    if (loader != null)
                    {
                        loader.close();
                    }
                }
            }
            catch (Throwable closeError)
            {
                error.addSuppressed(closeError);
            }

            if (error instanceof Exception exception)
            {
                throw exception;
            }

            if (error instanceof Error fatal)
            {
                throw fatal;
            }

            throw new RuntimeException(error);
        }
    }

    private void instantiateEntrypoint(ClassLoader loader, String className, List<BBSPlugin> target) throws Exception
    {
        if (className == null || className.isBlank())
        {
            return;
        }

        Class<?> type = Class.forName(className, true, loader);

        if (!BBSPlugin.class.isAssignableFrom(type))
        {
            throw new IllegalArgumentException("entrypoint does not implement BBSPlugin: " + className);
        }

        @SuppressWarnings("unchecked")
        Class<? extends BBSPlugin> pluginType = (Class<? extends BBSPlugin>) type;
        target.add(pluginType.getDeclaredConstructor().newInstance());
    }

    private PluginContentSnapshot readContent(PluginShadowArtifact shadow, PluginOwner owner) throws IOException
    {
        PluginContentSnapshot.Builder builder = PluginContentSnapshot.builder(
            owner.pluginId(),
            shadow.descriptor().version(),
            owner.generation(),
            shadow.sha256()
        );

        try (JarFile jar = new JarFile(shadow.path().toFile(), true))
        {
            var entries = jar.entries();

            while (entries.hasMoreElements())
            {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();

                if (entry.isDirectory() || name.equals(PLUGIN_MANIFEST) || !name.startsWith("assets/") && !name.startsWith("content/"))
                {
                    continue;
                }

                try (InputStream input = jar.getInputStream(entry))
                {
                    byte[] bytes = input.readAllBytes();
                    PluginContentKind kind = contentKind(name);
                    builder.put(kind, name, bytes);
                }
            }
        }

        return builder.build();
    }

    private static PluginContentKind contentKind(String name)
    {
        if (name.startsWith("assets/strings/") || name.startsWith("content/language/"))
        {
            return PluginContentKind.LANGUAGE;
        }

        if (name.startsWith("content/settings/"))
        {
            return PluginContentKind.SETTINGS;
        }

        if (name.startsWith("content/ui/"))
        {
            return PluginContentKind.UI;
        }

        if (name.startsWith("content/data/"))
        {
            return PluginContentKind.DATA;
        }

        return PluginContentKind.RESOURCE;
    }

    private void installEventProxies(String pluginId, Set<PluginEventRoute> routes)
    {
        if (this.eventBus == null)
        {
            if (!routes.isEmpty())
            {
                throw new IllegalStateException("hot event routes are unavailable before EventBus initialization");
            }

            return;
        }

        for (PluginEventRoute route : routes)
        {
            PluginEventProxyKey key = new PluginEventProxyKey(pluginId, route);

            if (this.eventProxies.containsKey(key))
            {
                continue;
            }

            EventSubscription subscription = this.subscribeProxy(pluginId, route);
            this.eventProxies.put(key, subscription);
        }
    }

    private EventSubscription subscribeProxy(String pluginId, PluginEventRoute route)
    {
        return this.subscribeProxyTyped(pluginId, route, route.eventType());
    }

    private <E> EventSubscription subscribeProxyTyped(String pluginId, PluginEventRoute route, Class<E> eventType)
    {
        return this.eventBus.subscribe(eventType, (event) ->
        {
            var lease = this.active.acquire(pluginId);

            if (lease == null)
            {
                return;
            }

            PluginRuntimeGeneration runtime = lease.contributions();

            try (lease)
            {
                if (runtime != null)
                {
                    runtime.dispatch(route, event);
                }
            }
            catch (PluginRuntimeGeneration.PluginCallbackException error)
            {
                this.recordDiagnostic(pluginId, runtime.owner().generation(), BBSPluginDiagnosticSeverity.ERROR,
                    "CALLBACK", safeMessage(error), error.getClass().getName());
            }
        });
    }

    private void ensureSourcePack(String pluginId, boolean required)
    {
        if (!required || this.assetProvider == null || this.sourcePacks.containsKey(pluginId))
        {
            return;
        }

        ISourcePack sourcePack = new PluginRoutingSourcePack(() ->
        {
            var lease = this.active.acquire(pluginId);

            if (lease == null)
            {
                return null;
            }

            try (lease)
            {
                return lease.contributions().content();
            }
        });
        this.sourcePacks.put(pluginId, this.assetProvider.registerFirstCloseable(sourcePack));
    }

    private void unload(String pluginId, BBSPluginStopReason reason)
    {
        ActivePluginGeneration<PluginRuntimeGeneration> current = this.active.active(pluginId);
        boolean structuralRemoved = false;

        if (current != null)
        {
            try
            {
                PluginRuntimeGeneration runtime = current.contributions();
                this.structuralReload.replace(
                    runtime.structuralRegistrations(),
                    null,
                    (type, error) -> this.recordDiagnostic(
                        pluginId,
                        current.owner().generation(),
                        BBSPluginDiagnosticSeverity.ERROR,
                        "REBUILD_FAILED",
                        "failed to degrade structural instance '" + type + "': " + safeMessage(error),
                        error.getClass().getName()
                    )
                );
                structuralRemoved = true;
            }
            catch (PluginStructuralReloadCoordinator.ReloadBusyException error)
            {
                throw error;
            }
        }

        ActivePluginGeneration<PluginRuntimeGeneration> removed;

        try
        {
            removed = this.active.remove(pluginId);
        }
        catch (Throwable error)
        {
            if (structuralRemoved && current != null)
            {
                try
                {
                    this.structuralReload.replace(null, current.contributions().structuralRegistrations(),
                        (type, rebuildError) -> LOGGER.warn("[bbs-plugin] unload rollback rebuild failed for {}", type, rebuildError));
                }
                catch (Throwable rollbackError)
                {
                    error.addSuppressed(rollbackError);
                }
            }

            throw error;
        }

        this.activeSources.remove(pluginId);

        if (removed == null)
        {
            this.closeProxyRoutes(pluginId);
            this.closeSourcePack(pluginId);
            this.recordStatus(pluginId, null, reason == BBSPluginStopReason.DISABLED ? BBSPluginState.DISABLED : BBSPluginState.LOGICALLY_UNLOADED, "UNLOAD", null);
            return;
        }

        PluginContentSnapshot previousContent = removed.contributions().content();
        this.retire(pluginId, removed, reason);
        this.closeProxyRoutes(pluginId);
        this.closeSourcePack(pluginId);
        this.refreshClientProjection(previousContent, null);
    }

    private void retire(String pluginId, ActivePluginGeneration<PluginRuntimeGeneration> generation, BBSPluginStopReason reason)
    {
        PluginRuntimeGeneration runtime = generation.contributions();

        if (reason != BBSPluginStopReason.RELOAD)
        {
            this.recordStatus(pluginId, runtime.descriptor(), BBSPluginState.DRAINING, "DRAIN", null);
        }

        try
        {
            if (!generation.awaitDrained(DRAIN_TIMEOUT))
            {
                this.restartRequired.add(pluginId);
                this.recordStatus(pluginId, runtime.descriptor(), BBSPluginState.RESTART_REQUIRED, "DRAIN_TIMEOUT", null);
                return;
            }

            runtime.stop(reason);
            generation.retire();

            if (reason != BBSPluginStopReason.RELOAD)
            {
                this.recordStatus(pluginId, runtime.descriptor(), BBSPluginState.LOGICALLY_UNLOADED, "UNLOAD", null);
            }
        }
        catch (Throwable error)
        {
            this.restartRequired.add(pluginId);
            this.recordStatus(pluginId, runtime.descriptor(), BBSPluginState.RESTART_REQUIRED, "TEARDOWN", error);
        }
    }

    private void closeCandidate(PluginRuntimeGeneration candidate)
    {
        try
        {
            candidate.close();
        }
        catch (Throwable error)
        {
            LOGGER.warn("[bbs-plugin] failed to close rejected candidate {}", candidate.owner(), error);
        }
    }

    private void closeProxyRoutes(String pluginId)
    {
        List<PluginEventProxyKey> keys = new ArrayList<>();

        for (PluginEventProxyKey key : this.eventProxies.keySet())
        {
            if (pluginId.equals("<all>") || key.pluginId().equals(pluginId))
            {
                keys.add(key);
            }
        }

        for (PluginEventProxyKey key : keys)
        {
            EventSubscription subscription = this.eventProxies.remove(key);

            if (subscription != null)
            {
                subscription.close();
            }
        }
    }

    private void pruneEventProxies(String pluginId, Set<PluginEventRoute> retained)
    {
        List<PluginEventProxyKey> obsolete = new ArrayList<>();

        for (PluginEventProxyKey key : this.eventProxies.keySet())
        {
            if (key.pluginId().equals(pluginId) && !retained.contains(key.route()))
            {
                obsolete.add(key);
            }
        }

        for (PluginEventProxyKey key : obsolete)
        {
            EventSubscription subscription = this.eventProxies.remove(key);

            if (subscription != null)
            {
                subscription.close();
            }
        }
    }

    private void closeSourcePack(String pluginId)
    {
        AutoCloseable sourcePack = this.sourcePacks.remove(pluginId);

        if (sourcePack != null)
        {
            try
            {
                sourcePack.close();
            }
            catch (Exception error)
            {
                LOGGER.warn("[bbs-plugin] failed to remove source pack for {}", pluginId, error);
            }
        }
    }

    private void shutdownOnLifecycleThread()
    {
        PluginDirectoryWatcher current = this.watcher;

        if (current != null)
        {
            current.close();
            this.watcher = null;
        }

        List<String> ids = PluginDependencies.order(this.activeDescriptors()).reversed();

        for (String pluginId : ids)
        {
            this.unload(pluginId, BBSPluginStopReason.SHUTDOWN);
        }

        for (String pluginId : new ArrayList<>(this.sourcePacks.keySet()))
        {
            this.closeSourcePack(pluginId);
        }

        this.closeProxyRoutes("<all>");
        try
        {
            this.active.close();
        }
        catch (Throwable error)
        {
            LOGGER.error("[bbs-plugin] active generation index close failed", error);
        }
    }

    private BBSPluginDiagnosticSink diagnosticSink(PluginOwner owner)
    {
        return (severity, code, message) ->
            this.recordDiagnostic(owner.pluginId(), owner.generation(), severity, code, message, "");
    }

    private void recordWatcherError(Throwable error)
    {
        LOGGER.warn("[bbs-plugin] plugin directory watcher error; reconciliation will retry", error);
    }

    private void updatePreferences(String id)
    {
        PluginStatus status = this.statuses.get(id);

        if (status != null)
        {
            this.publish(new PluginStatus(id, status.version(), status.generation(), status.sha256(), status.state(),
                status.lastTransitionMillis(), status.lastCode(), status.lastMessage(), status.lastErrorType(),
                status.descriptor(), status.active(), this.preferences.enabled(id), this.preferences.localWatch(id),
                status.candidateVersion(), status.candidateSha256(), status.canRestore(), status.pending(), status.displaySource()));
        }
    }

    private void recordStatus(String id, BBSPluginDescriptor descriptor, BBSPluginState state, String code, Throwable error)
    {
        Source source = this.inventory.get(id);
        var live = this.active.active(id);
        String hash = live == null ? "" : live.contributions().artifactHash();
        long generation = live == null ? 0 : live.owner().generation();
        Request waiting = this.deferred.get(id);
        Source candidate = waiting != null && waiting.candidate() != null ? waiting.candidate() : source;
        String nextHash = candidate != null && !candidate.sha256().equals(hash) ? candidate.sha256() : "";
        String nextVersion = nextHash.isEmpty() || candidate.descriptor() == null ? "" : candidate.descriptor().version();

        if (live != null)
        {
            descriptor = live.contributions().descriptor();
        }
        else if (descriptor == null && source != null)
        {
            descriptor = source.descriptor();
        }

        Path display = live != null ? this.artifactStore.root().resolve(id).resolve(hash).resolve("plugin.jar")
            : source == null ? null : source.path();
        String message = error == null ? code : safeMessage(error);
        String errorType = error == null ? "" : error.getClass().getName();
        PluginArtifactRetention backup = this.backups.get(id);
        if (backup == null && source != null && source.validation().accepted())
        {
            try
            {
                backup = this.artifactStore.readRetention(id);
                this.backups.put(id, backup);
            }
            catch (PluginArtifactStoreException unavailable)
            {
                LOGGER.warn("[bbs-plugin] failed to look up backups for {}", id, unavailable);
            }
        }
        boolean restore = backup != null && (backup.previousHash() != null
            || backup.currentHash() != null && !backup.currentHash().equals(this.diskHash(id)));
        PluginStatus last = this.statuses.get(id);

        if (last != null && last.state() == state && last.lastCode().equals(code) && last.lastMessage().equals(message)
            && last.generation() == generation && last.candidateSha256().equals(nextHash)
            && last.enabled() == this.preferences.enabled(id) && java.util.Objects.equals(last.displaySource(), display))
        {
            return;
        }
        this.publish(new PluginStatus(id, descriptor == null ? "" : descriptor.version(), generation, hash, state,
            System.currentTimeMillis(), code, message, errorType, descriptor, live != null, this.preferences.enabled(id),
            this.preferences.localWatch(id), nextVersion, nextHash, restore, state == BBSPluginState.RELOAD_PENDING
                || state == BBSPluginState.RELOAD_REJECTED_BUSY, display));
        LOGGER.info("[bbs-plugin] id={} generation={} state={} code={} message={}", id, generation, state, code, message);
    }

    private void publish(PluginStatus status)
    {
        this.statuses.put(status.pluginId(), status);
        this.publishedStatuses = List.copyOf(this.statuses.values());
    }

    private void recordDiagnostic(String id, long generation, BBSPluginDiagnosticSeverity severity, String code, String message, String errorType)
    {
        this.submit(id, () ->
        {
            PluginStatus previous = this.statuses.get(id);
            if (previous != null && previous.generation() == generation)
            {
                this.publish(previous.withDiagnostic(new BBSPluginDiagnostic(
                    System.currentTimeMillis(), severity, code, message, errorType)));
            }
            return OK;
        });
    }

    private void refreshClientProjection(PluginContentSnapshot before, PluginContentSnapshot after)
    {
        if (!this.physicalClient || before == null && after == null)
        {
            return;
        }

        try
        {
            Class<?> bridge = Class.forName("mchorse.bbs_mod.plugin.client.BBSPluginClientRefresh", false, BBSPluginManager.class.getClassLoader());
            bridge.getMethod("refresh", PluginContentSnapshot.class, PluginContentSnapshot.class).invoke(null, before, after);
        }
        catch (ClassNotFoundException ignored)
        {
            /* The common source set is also used by dedicated servers. */
        }
        catch (Throwable error)
        {
            LOGGER.warn("[bbs-plugin] client content refresh failed", error);
        }
    }

    private void runStructuralSafepoint(Runnable operation, Set<PluginStructuralRegistrationWindow.Kind> changes)
    {
        if (!this.physicalClient)
        {
            operation.run();
            return;
        }

        try
        {
            Class<?> bridge = Class.forName(
                "mchorse.bbs_mod.plugin.client.BBSPluginClientStructuralBridge",
                false,
                BBSPluginManager.class.getClassLoader()
            );
            bridge.getMethod("runSafepoint", Runnable.class, Set.class).invoke(null, operation, changes);
        }
        catch (ClassNotFoundException ignored)
        {
            /* Common-only regression launchers do not include the client source set. */
            operation.run();
        }
        catch (InvocationTargetException error)
        {
            Throwable cause = error.getCause();

            if (cause instanceof RuntimeException runtime)
            {
                throw runtime;
            }
            if (cause instanceof Error fatal)
            {
                throw fatal;
            }

            throw new IllegalStateException("client structural safepoint failed", cause);
        }
        catch (ReflectiveOperationException error)
        {
            throw new IllegalStateException("client structural safepoint bridge is unavailable", error);
        }
    }

    private boolean isStructuralReloadBusy()
    {
        if (!this.physicalClient)
        {
            return false;
        }

        try
        {
            Class<?> bridge = Class.forName(
                "mchorse.bbs_mod.plugin.client.BBSPluginClientStructuralBridge",
                false,
                BBSPluginManager.class.getClassLoader()
            );

            return (boolean) bridge.getMethod("isBusy").invoke(null);
        }
        catch (ClassNotFoundException ignored)
        {
            return false;
        }
        catch (ReflectiveOperationException error)
        {
            throw new IllegalStateException("client structural busy guard failed", error);
        }
    }

    private Object createClientExtension(
        Class<?> extensionType,
        BBSPluginDescriptor descriptor,
        PluginOwner owner,
        PluginContributionLedger ledger,
        PluginStructuralRegistrationWindow structuralRegistrations,
        BBSPluginDiagnosticSink diagnostics
    )
    {
        if (!this.physicalClient)
        {
            return null;
        }

        try
        {
            Class<?> bridge = Class.forName(
                "mchorse.bbs_mod.plugin.client.BBSPluginClientStructuralBridge",
                false,
                BBSPluginManager.class.getClassLoader()
            );

            return bridge.getMethod(
                "createExtension",
                Class.class,
                BBSPluginDescriptor.class,
                PluginOwner.class,
                PluginContributionLedger.class,
                PluginStructuralRegistrationWindow.class,
                BBSPluginDiagnosticSink.class
            ).invoke(null, extensionType, descriptor, owner, ledger, structuralRegistrations, diagnostics);
        }
        catch (ClassNotFoundException ignored)
        {
            return null;
        }
        catch (InvocationTargetException error)
        {
            Throwable cause = error.getCause();

            if (cause instanceof RuntimeException runtime)
            {
                throw runtime;
            }

            throw new IllegalStateException("client plugin context extension failed", cause);
        }
        catch (ReflectiveOperationException error)
        {
            throw new IllegalStateException("client plugin context extension bridge is unavailable", error);
        }
    }

    private static Path requireDirectory(Path path, String name)
    {
        if (path == null)
        {
            throw new IllegalArgumentException(name + " is null");
        }

        return path.toAbsolutePath().normalize();
    }

    private static String safeMessage(Throwable error)
    {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    public record PluginStatus(String pluginId, String version, long generation, String sha256,
                               BBSPluginState state, long lastTransitionMillis, String lastCode,
                               String lastMessage, String lastErrorType, BBSPluginDescriptor descriptor,
                               boolean active, boolean enabled, boolean localWatch, String candidateVersion,
                               String candidateSha256, boolean canRestore, boolean pending, Path displaySource)
    {
        private PluginStatus withDiagnostic(BBSPluginDiagnostic diagnostic)
        {
            return new PluginStatus(this.pluginId, this.version, this.generation, this.sha256,
                this.state, diagnostic.timestampMillis(), diagnostic.code(), diagnostic.message(), diagnostic.errorType(), this.descriptor,
                this.active, this.enabled, this.localWatch, this.candidateVersion, this.candidateSha256,
                this.canRestore, this.pending, this.displaySource);
        }
    }

    private record PluginEventProxyKey(String pluginId, PluginEventRoute route) {}

}
