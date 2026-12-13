# Hot Plugin Runtime Contract

## 1. Scope / Trigger

Apply this contract when changing FSR hot-plugin discovery, artifact validation,
generation routing, contribution ownership, file watching, client projection
refresh, or runtime shutdown. It does not apply to NeoForge mod loading or the
startup-only Addon API 2.0.

## 2. Signatures

- Public entrypoint: `BBSPlugin.prepare(BBSPluginContext)`, `start()`, and
  `stop(BBSPluginStopReason)`.
- Runtime control: `BBSPluginManager.start()`, `rescan()`, `reload(id)`,
  `enable(id)`, `disable(id)`, `diagnostics()`, and `close()`.
- Lifecycle transactions return `CompletableFuture<PluginOperationResult>`:
  `BBSPluginManager.apply(id, expectedSha256)`, `setEnabled(id, enabled)`,
  `setLocalWatch(id, watch)`, `install(path, id, version, sha256, size)`,
  `remove(id)`, `restore(id)`, and `cancelPending(id)`.
- `BBSMod` exposes those transactions as `installPlugin`, `applyPlugin`,
  `removePlugin`, `setPluginEnabled`, `setPluginLocalWatch`, `restorePlugin`,
  and `cancelPendingPlugin`. `setPluginAutoApply(boolean)` is fire-and-forget.
- `BBSMod.getPluginDiagnostics()` and `BBSPluginManager.diagnostics()` return
  the latest immutable status snapshots. Each `PluginStatus` contains active
  and enabled flags, local-watch state, candidate version/hash, restore
  availability, pending state, and the display source path.
- Active route identity: `PluginOwner(pluginId, generation)`.
- Structural registration facades (additive, `prepare`-phase only): `BBSPluginContext.forms()/clips()/particles()`;
  client-only `BBSPluginClientContext.keyMappings()/renderers()/dashboardPanels()`. Shape aligns with the
  corresponding Addon API 2.0 registries; see §8 for the generation contract these facades feed.
- Artifact manifest: `META-INF/bbs-plugin.json`, schema `1`, one plugin per JAR.
- Default source directory: `config/bbs/plugins/`; verified shadow artifacts:
  `config/bbs/plugin-cache/<id>/<sha256>/plugin.jar`.

## 3. Contracts

- `autoApply` defaults to `true`. A stable create/replace/delete is applied by
  the serial lifecycle controller without a normal rescan command.
- User-facing installation uses the host transaction: validate expected identity,
  version, size and hash; stage and verify candidate plus incumbent backups;
  write the journal before retiring sources; publish one stable JAR and activate.
  Failed activation restores the known previous bytes. Recovery preserves later
  external changes and disables an uncertain plugin for explicit recovery.
  Watcher reconciliation is serialized with the transaction.
- Global auto-apply, per-plugin enabled/local-watch choices, and failed candidate
  hashes are persisted in `config/bbs/plugin-preferences.json`. Local watch is
  not provider online update. A failed hash is skipped during automatic scans
  until a user explicitly applies it again.
- A client structural reload attempted during recording or video export stays
  pending as `RELOAD_REJECTED_BUSY`. The lifecycle executor retries every 500 ms
  until the busy guard clears. A stale manually selected file is not applied
  after the wait and requires a new selection.
- Dependency entries are `id`, `id@exactVersion`, or
  `id@[lowerBound,upperBound)`. Startup applies providers before dependents.
  Missing/mismatched providers and cycles are rejected. Removing or disabling
  an active provider is rejected while an active dependent uses it. The runtime
  does not install dependencies or cascade reloads.
- Never block the Minecraft thread on a lifecycle future. Structural changes
  must still run inside the client safepoint. Futures carry success and a
  message, while `PluginStatus` carries the lifecycle state.
- Keep versioned build artifacts outside `config/bbs/plugins/`. Publish each
  generation through one stable source path such as `weather.jar`; temporary
  and backup names must not end in `.jar`. Two JAR paths declaring one id are
  competing owners and produce `DUPLICATE_ID`.
- The watcher emits immutable intents only. It never mutates active routes or
  invokes plugin code.
- Validate and shadow-copy before class loading. Immediately before publication,
  recapture the source fingerprint and require the same SHA-256 used to build
  the candidate.
- Prepare and start a candidate while the incumbent remains routable. All
  contract-compliant installation effects must be staged or ledger-owned.
- Publish one immutable active root. Under the same commit monitor, stop new
  incumbent acquires before exposing the candidate root.
- After publication, drain admitted incumbent leases, call `stop`, close ledger
  entries in reverse order, then close the generation classloader.
- Candidate failure before publication preserves the incumbent. Deterministic
  drain or cleanup failure marks `RESTART_REQUIRED`; delayed classloader GC is
  telemetry only.
- Content plugins create immutable host-owned snapshots and do not create a
  plugin classloader. Client refresh occurs only after the active root changes.
  Compare content paths by SHA-256 and invalidate affected texture, sound, model,
  and localization caches on the client thread. Removing a higher asset layer
  must reveal the next active provider. Unclassified paths use the full refresh.
- Dashboard operations use futures and must not wait on the client thread.
  Preference changes and install/remove transactions run through the serial
  lifecycle executor. Installation rollback restores the source bytes if
  activation fails. Explicit Restore applies a verified current or previous
  artifact through that same transaction.
- Dedicated servers never resolve client entrypoint classes. Code and content
  artifacts both obey their declared physical side.
- Existing Addon API `2.0` descriptors and frozen payload IDs remain unchanged.

## 4. Validation & Error Matrix

| Condition | Required result |
| --- | --- |
| Partial or changing source JAR | Do not publish; wait/retry or report `FAILED` while retaining the incumbent. |
| Source hash changes during candidate preparation | Reject as stale before active-root replacement. |
| Invalid manifest/API/side/dependency | Reject before entrypoint class loading. |
| NeoForge metadata, Mixin, AT, coremod, native, or protected host classes | Reject before publication; structural capability reports `RESTART_REQUIRED`. |
| Candidate constructor/prepare/start failure | Close staged resources and loader; incumbent stays active. |
| Callback throws `Throwable` | Contain at the plugin boundary and record bounded diagnostics. |
| Drain or deterministic teardown timeout | Mark `RESTART_REQUIRED` and block further automatic reload for that plugin. |
| WatchService overflow or invalid key | Perform full reconciliation; uncertain files must not cause false unload. |
| Manifest declares `reload=restart`, a non-hot-safe capability, or a restart-only JAR entry | Reject before entrypoint loading with `RESTART_REQUIRED`; this runtime does not queue it for startup. |
| Recording or export blocks a structural change | Keep the incumbent active, report `RELOAD_REJECTED_BUSY`, and retry the queued intent. |
| Manually selected source changes while waiting | Discard the stale intent and require selecting the current candidate again. |
| Automatic preparation fails for a candidate hash | Record the hash and skip repeated automatic preparation until explicit apply. |
| Managed installation fails before publication | Restore the previous source bytes and leave the incumbent active. |

## 5. Good / Base / Bad Cases

- Good: copy a build to a same-directory temporary file and atomically replace
  the final JAR; the watcher observes a stable hash and publishes one new
  generation.
- Good: keep `weather-1.0.jar` and `weather-2.0.jar` in the build output, then
  copy the desired version to `config/bbs/plugins/weather.jar.tmp` and atomically
  replace the sole `config/bbs/plugins/weather.jar` source.
- Good: Dashboard install/update verifies the complete candidate and rollback
  backups before retiring any incumbent source, then atomically publishes.
- Good: v3 fails during `prepare`; v2 continues serving events and assets.
- Base: deleting the only active source drains and unloads its generation.
- Bad: publish the candidate before fencing incumbent acquisition; callers can
  enter two generations for the same plugin.
- Bad: load classes directly from the source JAR; Windows builds cannot replace
  the file reliably and validation no longer identifies executed bytes.
- Bad: copy a new version under a versioned `.jar` name while the old stable
  `.jar` remains in the plugin directory; the watcher must reject the second
  artifact as `DUPLICATE_ID` rather than guess which path owns the plugin.
- Bad: register plugin objects directly in permanent global collections; the
  classloader remains strongly reachable after unload.

## 6. Verification Boundary

- Do not add or retain test source, test fixtures, test-only dependencies, or
  test build tasks without explicit user authorization. This project rule
  overrides older task artifacts that list tests as acceptance criteria.
- With no test authorization, verify through the existing Box build and
  checks, API signature comparison, and actual game operation. Keep only
  verification results, logs, screenshots, and archive inventories.
- Do not create temporary test code or fixtures and leave them in production
  sources or documentation. Remove temporary verification artifacts before
  completing the task.

## 7. Wrong vs Correct

### Wrong

```java
activeRoot.set(candidate);
incumbent.beginDrain();
```

This exposes the candidate before preventing a reader that captured the old
root from acquiring the incumbent.

### Correct

```java
synchronized (commitMonitor)
{
    incumbent.beginDrain();
    activeRoot.set(candidateRoot);
}
```

`acquire(...)` uses the same monitor, so every new call linearizes entirely
before or after the generation switch.

### Wrong

```java
map.remove(clazz);
```

Removing a structural registration by key alone during teardown can delete a
same-named replacement that a newer generation already committed for that key.

### Correct

```java
if (map.get(clazz) == registeredValue)
{
    map.remove(clazz);
}
```

Teardown compares the live entry's identity (the exact `Class`/value reference
captured at registration time) before removing it. A `Class` object is scoped
to the classloader that defined it, so a same-named type from a different
generation's classloader never satisfies this check — teardown of an old
generation cannot remove a newly committed one. See §8.2.

## 8. Structural Capability Contract (Generation 2)

Applies to the six capabilities that previously flipped `hotSafe=true` plus
the additive `dashboard_panels` capability: `forms`, `clips`, `particles`,
`key_mappings`, `entity_renderer`, `block_entity_renderer`, and
`dashboard_panels`. Everything in §§1–7 still holds; this section only adds
the contract for these capabilities.

### 8.1 Capability matrix

| Capability | Status |
| --- | --- |
| `forms`, `clips`, `particles`, `key_mappings`, `entity_renderer`, `block_entity_renderer` | `hotSafe = true`; validator no longer rejects on these alone. |
| `dashboard_panels` | `hotSafe = true`; available only through the client extension facade and staged before publication. |
| `minecraft_registry`, `mixin`, `access_transformer`, `coremod`, `jni`, `native_library` | Unchanged hard boundary: `RESTART_REQUIRED`. These are not reachable through the FSR/Addon channel even at startup, only as a NeoForge mod. |
| Manifest declares `reload=restart` | Still forces a restart regardless of capability declarations. |
| Structural jar entries (mixin json, AT cfg, coremod, native, NeoForge metadata) | Still rejected before entrypoint class loading, independent of capability flags. |

### 8.2 Generation-scoped registration surfaces

- Each of the six host registration surfaces (`FormArchitect`, the camera and
  action clip `MapFactory`s, the particle component table, and the client-only
  form-renderer/editor/category caches, keymapping table, and the two entity /
  block-entity renderer provider maps) now binds every plugin contribution to
  `(pluginId, generation)` and records it in that generation's
  `PluginContributionLedger`. Host-builtin registrations do not carry an owner
  and are never touched by ledger teardown.
- Teardown walks the ledger in reverse and removes only entries whose live map
  value still matches the one captured at registration time (identity
  comparison, not just key lookup) — see the Wrong/Correct pair above. This is
  what makes it safe for an old generation's teardown to run after a new
  generation has already published replacements under the same key.
- Facades are only open during `prepare` and seal afterward (same seal
  pattern as the existing event registration facade); every registration
  handle they hand back is ledger-owned and revocable.
- Dashboard panel contributions additionally retain an immutable
  `(pluginId, generation)` owner and the exact contribution identity. Removing
  an old ledger entry only detaches the panel when that identity is still
  current, so late old-generation cleanup cannot remove its replacement.

### 8.3 Main-thread safepoint and what "atomic publish" means

- Guard → snapshot → teardown → publish → commit → rebuild → replay →
  client-projection refresh all execute inside one `Minecraft.execute()`
  closure. No render frame is interleaved between any of these steps.
- Dedicated servers and headless/bare-JVM callers have no client main thread;
  the safepoint entry point short-circuits to a direct synchronous call in
  that case. This is an explicit branch, not a missing lock — it does not
  deadlock and does not skip the guard/snapshot/teardown/rebuild sequence.
- Design note `design.md` §2.6 draws "atomic publish (root swap)" as a box
  between teardown and commit. Read that box as the **host-visible structural
  registration surface switch** — the surfaces in §8.2 flipping from the
  old generation's entries to the new generation's entries — which does
  complete inside the single safepoint closure above and is therefore atomic
  with respect to any reader on the main thread during that window.
  It is a distinct thing from the `ActivePluginIndex` `pluginId → generation`
  bookkeeping swap (root-generation routing for leases/events, per §3), which
  happens afterward on the lifecycle thread once the safepoint call returns
  successfully. Nothing observes structural state between those two swaps, so
  ordering them this way is not a defect: it only means "which generation is
  the current lease/event owner" is settled slightly after "which generation's
  forms/clips/renderers are live", not before.

### 8.4 Snapshot / rebuild

- Instances affected by a generation change (those whose form/clip type
  belongs to the old generation's ledger) are captured as a `MapType` deep
  copy before teardown, using the existing serialization path (the same one
  used to save/load a world), and rebuilt from that copy once the new
  generation's types are committed. This is why the model is data-driven
  "teardown + rebuild from data" rather than instance-level migration.
- Particles are the one exception: a particle scheme is file-backed, not
  captured into a `MapType` snapshot. Teardown discards the cached emitter,
  and rebuild is simply "read the file again" — forced on the next tick via
  `ParticleFormRenderer.lastUpdate`, not part of the snapshot/rebuild pipeline
  above.

### 8.5 Degradation matrix

| Condition | Required result |
| --- | --- |
| Type no longer registered (plugin removed, or new version dropped the capability) | Silent degradation to a missing-type placeholder (`MissingForm`/missing clip); the original `MapType` is retained unchanged; **no** `REBUILD_FAILED` diagnostic — this is an expected path, not a failure. |
| Type is registered but deserialization throws | Placeholder **plus** a `REBUILD_FAILED` diagnostic — this is a real failure. |
| Distinguishing the two | Both sides check registration first (`FormArchitect.has()` / the clip factory's `hasType()`) before attempting to deserialize, so "not registered" never falls through into the exception branch. |

Saved data for a missing type is never stripped; it round-trips unchanged
until the type is registered again.

### 8.6 Keymapping replay

- Replay is a native-array operation: the world-safe registry updates
  `KeyMapping.ALL`, replaces the live `Options.keyMappings` array entry, and
  calls `KeyMapping.resetMapping()` to rebuild NeoForge's lookup.
- The user's chosen key binding is kept in a name-keyed table that survives
  across generations, so reinstalling a plugin at a different generation
  restores the same binding.
- Known limitation: that table is process-memory only. It is not persisted to
  `options.txt`. If the plugin is removed and the game is restarted before it
  is reinstalled, the custom binding for that key mapping is lost.

### 8.7 Renderer replay

- Host-owned Mixin accessors expose the private provider maps behind
  `EntityRenderDispatcher` / `BlockEntityRenderDispatcher`. At the safepoint,
  provider entries are installed or restored using the identity check from
  §8.2, then both dispatchers' `onResourceManagerReload` are invoked once per
  structural transaction.
- Renderer capability can only override an **already-registered**
  `EntityType`/`BlockEntityType`; it cannot introduce a new one (Minecraft
  registries are frozen at this point in the lifecycle).

### 8.8 Export/recording guard

- A structural reload attempted while a video export or recording is active
  is rejected as `RELOAD_REJECTED_BUSY`. The old generation keeps running;
  the watcher's pending intent is retried, not dropped.
- The busy check queries the recorder, the world video export session, and
  the Film panel fetched **by type** from the dashboard — not whichever panel
  is currently selected — so a panel-level export that keeps running in the
  background overlay still blocks a reload even after the user navigates
  away from the Film panel.
- The lifecycle executor retries the queued intent every 500 ms while the busy
  condition remains. Periodic directory reconciliation remains a separate
  recovery path for filesystem events that were missed.

### 8.9 Particle component classloader

- The particle component registry records the `ClassLoader` in effect at
  registration time alongside the component class name.
- Hot-plugin entries resolve their class with the three-argument
  `Class.forName(name, true, loader)` against that recorded generation
  classloader, because the host's own loader cannot see a class defined only
  inside a plugin generation's isolated classloader.
- Addon API 2.0 entries carry no recorded loader and keep the original
  single-argument `Class.forName(name)` call, resolving against the caller's
  own loader — this pre-existing semantic is unchanged.

### 8.10 Dashboard panel projection

- A plugin must declare `dashboard_panels`; otherwise facade registration
  fails during candidate preparation. The facade accepts a local id, title,
  icon, and content factory and composes the public id as
  `<pluginId>:<localId>`.
- Registration is staged in `PluginStructuralRegistrationWindow`. Candidate
  preparation does not mutate the active Dashboard. Apply and reverse-ledger
  cleanup run inside the client structural safepoint and one Dashboard
  projection batch.
- Projection-batch teardown rechecks contribution identity before applying
  every queued removal. If candidate activation fails and the coordinator
  reactivates the incumbent in the same batch, the incumbent's earlier queued
  removal is stale and must be skipped.
- The host registry stores contributions without retaining a Dashboard.
  Dashboard construction projects the current snapshot; an existing Dashboard
  receives install, in-place replacement, or removal only on the client
  thread.
- Replacing a selected panel calls old `disappear/close`, preserves the button
  position, then calls new `open/appear`. Removing a selected panel first
  switches to Film or another host fallback, then closes and detaches the
  plugin content.
- Content callbacks follow `open -> appear -> update* -> disappear -> close`
  per screen session. Factory and callback failures are diagnosed per owner
  and isolated from the Dashboard and other panels.
- Candidate preparation keeps a new Dashboard contribution invisible until
  commit. Replacement preserves the selected slot and closes the old content
  before opening its replacement. Removal switches a selected plugin panel to
  a host panel before releasing the plugin content. Callback failures remain
  isolated and are reported against the owning generation.
