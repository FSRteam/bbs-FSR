# FSR Hot Plugin Runtime

The FSR Hot Plugin Runtime is a runtime-owned extension path for trusted local
code and content. It is separate from NeoForge mod loading and from the
startup-only Addon API 2.0. A hot plugin is not a NeoForge mod and does not get
to add registrations to the NeoForge mod bus, registries, payload types,
Mixins, or access transformers.

## Install, Replace, Remove

Place one plugin JAR per plugin in:

```
config/bbs/plugins/
```

The manager creates this directory and the per-plugin data directory
`config/bbs/plugin-data/` when it starts. The watcher observes only the top
level directory and only `.jar` files.

With the default `autoApply=true` policy:

| File operation | Runtime result |
| --- | --- |
| Create a stable JAR | Validate, shadow-copy, prepare, start, and publish a new generation. |
| Replace or overwrite a JAR | Prepare the candidate generation while the incumbent remains active, then atomically switch the active route. |
| Delete the active JAR | Stop new calls, drain in-flight calls, close owned contributions and the generation loader, then mark it logically unloaded. |
| Write a partial JAR | Wait for debounce and two matching fingerprints. The incomplete file is not loaded. |

No rescan command is needed for these normal operations. The watcher emits
intents; the single lifecycle executor performs all state changes serially.
`PluginDirectoryWatcher` uses a 750 ms debounce, a 250 ms stability interval,
and periodic reconciliation. `OVERFLOW`, an invalid watch key, startup, and a
manual rescan all use full directory reconciliation.

`BBSPluginManager` serializes lifecycle changes on one executor. Its
fire-and-forget controls include `start()`, `rescan()`, `reload(String
pluginId)`, `enable(String pluginId)`, `disable(String pluginId)`,
`setAutoApply(boolean)`, `diagnostics()`, and `close()`. The transaction methods
`apply`, `setEnabled`, `setLocalWatch`, `install`, `remove`, `restore`, and
`cancelPending` return `CompletableFuture<PluginOperationResult>`. The Dashboard
handles those results asynchronously, so its client thread does not wait for
plugin preparation or teardown. Status reads return the latest immutable
snapshot.

The current Dashboard is the user-facing control surface. It supports
installation from a JAR, applying a pending candidate, reloading, enabling,
disabling, uninstalling, restoring a verified version, and cancelling a
deferred operation. There is no `/bbs plugins` command.

Runtime preferences are stored in `config/bbs/plugin-preferences.json`. The
file records the global `autoApply` setting, per-plugin enabled and local-watch
choices, and hashes of candidates that failed preparation. With
`autoApply=false`, or local watch disabled for one plugin, file changes remain
visible as `RELOAD_PENDING` until a user applies them. A failed hash is not
retried automatically on every scan. Applying it manually retries that exact
candidate.

If a client structural reload is attempted during recording or video export,
the old generation remains active and the operation enters
`RELOAD_REJECTED_BUSY`. The lifecycle executor retries every 500 ms while the
busy condition remains. The Dashboard can cancel a deferred operation. If a
manually selected file changes before the retry, the stale intent is discarded
and the candidate must be selected again.

## Artifact Layout

Every JAR must contain exactly one strict JSON manifest at
`META-INF/bbs-plugin.json`, with schema version `1`. The default validator
limits are 64 MiB per JAR, 16,384 entries, 32 MiB per entry, 256 MiB total
uncompressed data, a 64 KiB manifest, 256 characters per string, and 128
collection entries.

Plugin IDs are portable lower-case identifiers (`[a-z0-9_.-]`, at most 64
characters, no `..`, and no Windows device name). The `api` field accepts an
exact numeric version or an interval. The current hot SPI version is
`BBSPluginApiVersion.CURRENT`, currently `"1.0"`; `[1.0,2.0)` is the usual
range.

`dependencies` entries use a plugin id alone, an exact version such as
`library@1.2.0`, or a bounded interval such as `library@[1.2.0,2.0.0)`. The
runtime starts providers before their dependents, rejects missing or
incompatible providers and dependency cycles, and retries a dependent after a
provider becomes active. It refuses to remove or disable an active provider
while an active plugin depends on it. Dependencies are not downloaded or
installed automatically.

An artifact declaring `"reload": "restart"` or a restart-only capability is
reported as `RESTART_REQUIRED` before an entrypoint is loaded.

### Code plugin

`kind=code` uses one classloader per `(id, generation)`. A common plugin must
declare `commonEntrypoint`; a `side=common` plugin may also declare a client
entrypoint. Both entrypoints implement `BBSPlugin`.

```json
{
  "schema": 1,
  "kind": "code",
  "id": "example_hot",
  "displayName": "Example hot plugin",
  "version": "1.0.0",
  "api": "[1.0,2.0)",
  "commonEntrypoint": "example.ExamplePlugin",
  "clientEntrypoint": "example.client.ExampleClientPlugin",
  "side": "common",
  "capabilities": ["events", "dashboard_panels"],
  "dependencies": [],
  "reload": "hot"
}
```

`side=client` requires only `clientEntrypoint` and is rejected on a dedicated
server. `side=dedicated_server` requires only `commonEntrypoint` and is
rejected on a physical client. On an integrated server, a physical client
loads both entrypoints for a `side=common` artifact. A dedicated server never
resolves or initializes a client entrypoint.

The entrypoint contract is intentionally small:

```java
public final class ExamplePlugin implements BBSPlugin {
    @Override
    public void prepare(BBSPluginContext context) throws Exception {
        context.events().subscribe(RegisterFormCategoriesEvent.class,
            event -> context.diagnostics().info("EVENT", "callback received"));
        context.own(new AutoCloseable() {
            @Override
            public void close() {
                // Release any host-independent resource owned by this generation.
            }
        });
    }

    @Override
    public void start() throws Exception {
        // Runtime work begins only after all entrypoints have prepared.
    }

    @Override
    public void stop(BBSPluginStopReason reason) throws Exception {
        // Optional early cleanup. The host ledger still closes everything.
    }
}
```

`BBSPluginContext.events()` accepts host-owned BBS event classes and returns an
`AutoCloseable` subscription. The host also records that subscription in the
generation ledger. Registration remains open through `prepare()` and
`start()`, then is sealed before the generation becomes active.
`context.own(...)` records additional
`AutoCloseable` resources for reverse-order, idempotent cleanup.

### Dashboard panel client entrypoint

Dashboard panels are client-only. Declare `dashboard_panels` in the manifest,
resolve `BBSPluginClientContext` during `prepare`, and register through its
host-owned facade:

```java
public final class ExampleClientPlugin implements BBSPlugin {
    @Override
    public void prepare(BBSPluginContext context) {
        BBSPluginClientContext client =
            context.extension(BBSPluginClientContext.class);

        BBSRegistrationResult result = client.dashboardPanels().register(
            BBSDashboardPanelSpec.builder("tools")
                .title(IKey.raw("Hot tools"))
                .icon(Icons.GEAR)
                .build(),
            () -> {
                UIText status = new UIText("Generation is active").padding(0, 0);
                UIButton action = new UIButton(IKey.raw("Run action"),
                    button -> status.text("Action completed"));

                return BBSDashboardPanelContent.of(UI.column(8, 12,
                    new UIText("Hot plugin Dashboard panel").padding(0, 0),
                    status,
                    action
                ));
            }
        );

        if (!result.accepted()) {
            throw new IllegalStateException("Dashboard panel rejected: " + result);
        }
    }
}
```

The local id follows `[a-z0-9][a-z0-9_.-]{0,63}` and becomes
`<pluginId>:<localId>`. Registration is staged: a candidate generation is not
visible before commit. Reusing the same id in the next generation replaces the
panel at its current button position; if selected, the old content receives
`onDisappear/onClose` before the new content receives `onOpen/onAppear`.
Deleting or disabling the plugin switches a selected plugin panel to a host
fallback before releasing the old content and factory. Old-generation ledger
cleanup uses contribution identity and cannot remove the replacement.

Factories and lifecycle callbacks run on the Minecraft client thread. Keep
them short and do not retain the Dashboard, the host wrapper, or UI roots in
static fields after unload. Callback failures are diagnosed and isolated.

### Content plugin

`kind=content` has no Java entrypoint and cannot contain `.class` files. The
current host builds a host-owned `PluginContentSnapshot` and routes
`assets/**` through `PluginRoutingSourcePack`; a replacement changes the
active snapshot without retaining a content plugin classloader.

```json
{
  "schema": 1,
  "kind": "content",
  "id": "example_language",
  "version": "1.0.0",
  "api": "[1.0,2.0)",
  "side": "common",
  "capabilities": ["resources"],
  "dependencies": [],
  "reload": "hot"
}
```

For this artifact, include files such as
`assets/example_language/strings/hot.txt`. The snapshot classifies
`content/language`, `content/settings`, `content/ui`, and `content/data`, but
the current public plugin context does not expose separate registration
facades for those categories.

Replacing a content plugin compares the old and new SHA-256 values per asset
path. The client batches affected paths and invalidates the relevant texture,
sound, model, and localization caches. Removing a higher asset layer reveals
the next active provider. An unclassified resource change uses a full asset
refresh.

## Gradle Packaging

Use Java 21 and compile against the FSR API as `compileOnly`. Keep the plugin
classes in the plugin's own package and put the manifest in resources:

```groovy
plugins {
    id 'java'
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(21)
}

dependencies {
    // Use the FSR host/API artifact supplied by your build, not a second copy.
    compileOnly files('libs/bbs-fsr-api.jar')
}

tasks.named('jar') {
    archiveFileName = 'example-hot-plugin.jar'
    duplicatesStrategy = DuplicatesStrategy.FAIL
}
```

`src/main/resources/META-INF/bbs-plugin.json` is copied by the normal `jar`
task. Do not embed `java.*`, `net.minecraft.*`, `net.neoforged.*`,
`mchorse.bbs_mod.*`, `org.slf4j.*`, or `org.pf4j.*` classes. If a private
dependency must be bundled, shade it into a package owned by the plugin.
Structural entries such as `META-INF/neoforge.mods.toml`, Mixin and access
transformer files, coremod services, or native libraries are rejected before
an entrypoint is loaded.

## Capability Matrix

`BBSPluginCapability.hotSafe()` is the host's classification. A hot-safe
capability is still subject to the staged-context contract. Common structural
facades live on `BBSPluginContext`; client-only facades live on
`BBSPluginClientContext`, resolved through `context.extension(...)`.

| Manifest capability | Classification | Current boundary |
| --- | --- | --- |
| `events` | Hot-safe | `BBSPluginContext.events()` and host event proxy. |
| `network` | Hot-safe | Host-owned broker routes in `AddonPayloadBroker`; do not use a raw NeoForge payload type. |
| `resources` | Hot-safe | Content snapshots and host source-pack proxy; no plugin `ISourcePack` is accepted. |
| `settings` | Hot-safe | Host-owned declarative values only; plugin `BaseValue` objects are not a hot contract. |
| `ui_mirror`, `render_surface`, `film_collaboration` | Hot-safe | Client registries use owner and generation fences; use only a host adapter. |
| `executors` | Hot-safe | Managed resources use `PluginContributionLedger`, `ManagedPluginExecutor`, and `ManagedPluginScheduledExecutor`. |
| `forms`, `clips`, `particles` | Hot-safe | Generation-owned common registries with snapshot/rebuild or refresh. |
| `key_mappings`, `entity_renderer`, `block_entity_renderer` | Hot-safe | Client safepoint replay; renderers may only override existing Minecraft types. |
| `dashboard_panels` | Hot-safe | Staged host-owned Dashboard content with identity-safe replace/remove. |
| `minecraft_registry`, `mixin`, `access_transformer`, `coremod`, `jni`, `native_library` | Restart-only | Rejected before class loading or hot contribution publication. |

The host-owned runtime types `PluginOwner`, `PluginGenerationFence`,
`PluginContributionLedger`, and `ManagedPluginResources` are implementation
building blocks, not a substitute for a public context facade. Do not retain
them or call global registries directly from plugin code.

## Lifecycle and Ownership

Each generation has a `PluginOwner` `(pluginId, generation)`, a separate
`PluginGenerationClassLoader` for code artifacts, a generation fence, and a
`PluginContributionLedger`. The manager prepares and starts a candidate before
publishing it. An incumbent remains active until the candidate is complete.

After publication, new dispatches acquire only the new generation. The old
generation enters `DRAINING`; after the five-second drain bound, the manager
calls `stop(BBSPluginStopReason.RELOAD)` (or `REMOVED`, `DISABLED`,
`SHUTDOWN`, or `FAILURE`), closes ledger entries in reverse order, and closes
the classloader. Managed executors and schedulers fence late callbacks and
are closed with a bounded timeout. Disconnect and world close do not unload a
process-owned generation; runtime shutdown does.

Only host-owned and staged contributions are covered by candidate rollback.
An exception or `LinkageError` during `prepare` or `start` closes the
candidate and leaves the incumbent route active. A callback exception is
reported with the plugin status; a generation that has been retired is fenced
from new calls.

## Diagnostics and Rollback Limits

`BBSPluginManager.PluginStatus` reports `pluginId`, `version`, `generation`,
`sha256`, `BBSPluginState`, `lastTransitionMillis`, `lastCode`, `lastMessage`,
and `lastErrorType`. Common states include `PREPARING`, `STAGED`, `ACTIVE`,
`RELOAD_PENDING`, `RELOAD_REJECTED_BUSY`, `FAILED`, `INCOMPATIBLE`,
`DISABLED`, `DRAINING`, `UNLOADING`, `LOGICALLY_UNLOADED`, and
`RESTART_REQUIRED`. Each status also reports whether the plugin is active and
enabled, whether local watching is enabled, the candidate version and hash,
whether a verified restore is available, and whether an operation is pending.
The status API is a latest snapshot, not an unbounded history.

The artifact store keeps content-addressed copies under
`config/bbs/plugin-cache/<id>/<sha256>/plugin.jar` and rotates a bounded
`previous.json` pointer. A candidate that fails before publication leaves the
incumbent active. A failed managed installation restores the source JAR from
its transaction backup. The Dashboard's Restore action selects a verified
current or previous artifact and applies it through the normal installation
transaction. Plugin-private memory state is not migrated. Per-plugin data in
`config/bbs/plugin-data/` remains host-owned storage across generations.
If drain or deterministic teardown fails, the status is `RESTART_REQUIRED`.
A delayed classloader GC observation is not proof of logical unload and is
not exposed as a separate public state.

## Windows Replacement

The runtime never executes classes from the user-facing source JAR. It hashes
and validates that file, copies it to the content-addressed shadow store, and
loads the shadow copy. The shadow copy is closed when its generation retires,
so the source JAR can be replaced while Minecraft is running.

For reliable replacement on Windows, build outside the plugin directory, copy
to a temporary file in the same `config/bbs/plugins` directory, close the
writer, and rename the temporary file over the destination. Same-volume
atomic replacement is preferred:

```java
Files.copy(buildJar, temporary, StandardCopyOption.REPLACE_EXISTING);
try {
    Files.move(temporary, destination,
        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
} catch (AtomicMoveNotSupportedException unsupported) {
    // Use a controlled same-directory replacement, then let the watcher
    // re-fingerprint the final JAR.
    Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
}
```

The validator also fingerprints before and after scanning. If the source
changes during validation or shadow-copy, the candidate is rejected and the
last active generation remains the one serving callbacks and assets.

## Trust Boundary

Hot plugins are fully trusted JVM code, not a security sandbox. Installing a
JAR grants it the ability to execute arbitrary Java code with the Minecraft
process permissions. The validator rejects declared structural payloads and
the classloader keeps host classes parent-first, but it cannot prevent a
plugin from calling an exposed global API, creating an unmanaged thread,
retaining a static reference, opening a socket, or loading native code by
indirection. Such a plugin is outside the hot-unload guarantee and may require
a restart. Restrict write access to `config/bbs/plugins/` accordingly.

For the startup-only Addon API and its frozen v1/v2 behavior, see
[`addon-api-2.md`](addon-api-2.md).
