# Writing an addon for BBS FSR

FSR (the NeoForge 1.21.1 branch) keeps the addon API 2.0 that this repository has always had,
and adds the contract gate described below. The recipes live in
[`docs/addon-api-2.md`](docs/addon-api-2.md) — start there. This file is the short version: what
is a contract, how to refuse to load on the wrong BBS, and where extensions run.

## What is and isn't a contract

`mchorse.bbs_mod.api` and its sub-packages are a contract. Stable signatures do not change
without `BBSApi.VERSION` changing with them. An API marked `@Experimental` may change without
a version bump; check its documentation before depending on it.

Types named by a public API signature, including `Form`, `Clip`, `FormArchitect` and the factory
interfaces, share that contract. The signature snapshot records these references.

The signatures live in [`api/bbs-api.txt`](api/bbs-api.txt). `./gradlew apiCheck` compares the
compiled common and client API against that snapshot; `check` and `build` run it too. After an
intentional API change, run `./gradlew apiDump` and commit the snapshot with the code. Bump
`BBSApi.VERSION` when a stable contract changes in a way an existing addon cannot survive.

Other classes outside that package are BBS internals and move without notice. An addon
reaching into it is on its own, and the breakage shows up in the game rather than on the build.

## Dashboard and editor changes in the 0.0.12 cleanup build

The standalone Graph calculator and development Sandbox have been removed.
Stop referring to `BBSDashboardPanelIds.GRAPH` and the three `GRAPH_*` anchors.
Use `BBSDashboardPanelIds.BUILT_IN` to discover the current panel set. Older
compiled plugins may still contain the inlined strings. No target exists for
those strings. The Film keyframe graph remains available.

The addon loader still accepts API 2.0 descriptors. Plugins reaching into editor
internals must be rebuilt if they used the old selection panels, IK helpers,
keyframe groups or the writable string map on `FormProperties`. Use `TrackId`
with `FormProperties.get`, `put` and `remove` for track access. Iterate `tracks`
for the typed keys and use `toKey()` only when a textual key is needed.

## Building against FSR

Use a NeoForge 1.21.1 project with Java 21, matching FSR's `gradle.properties`.
Compile against the current `BBS_FSR_beta_v0.0.12.jar`; for a local dependency, copy it
into your addon's `libs` directory and add:

```groovy
dependencies {
    implementation files("libs/BBS_FSR_beta_v0.0.12.jar")
}
```

The addon's `neoforge.mods.toml` declares `bbs` as a required dependency. Install both
jars when running the addon. The common bootstrap registers the addon during mod
construction; client event subscribers belong in a client-only bootstrap.

## Getting in

An addon declares itself in its own `neoforge.mods.toml` and registers from its mod constructor
or bootstrap:

```java
BBSApi.registerAddon(DESCRIPTOR, ExampleAddon::new);
```

`BBSApi` queues the registration when it arrives before BBS's own managers are up, so an addon
does not have to guess the right moment. If the addon is client-only or server-only, say so in
the descriptor (`BBSAddonSide`) rather than guarding every registration by hand — a mismatch is
skipped with a diagnostic instead of crashing.

From there BBS drives the addon through `BBSAddonPhase`: `DISCOVER`, `REGISTER_COMMON`,
`COMMON_SETUP`, `REGISTER_CLIENT`, `CLIENT_SETUP`, `RUNTIME`, `UNLOAD`. Structural registration
is only accepted inside the registration callbacks; a retained context returns rejected
diagnostics afterwards.

## Versioning

Two different questions live on `BBSApi`, and both are answered:

- `BBSApi.currentApiVersion()` — the human-readable FSR API version (`"2.0"`). This is what the
  descriptor declares by default.
- `BBSApi.VERSION` — the same numbers as an `int`, for the contract gate.
  `BBSApi.VERSION` and `BBSApiVersion.MAJOR` are the same value, so they cannot drift apart.

An addon that needs a feature introduced in a given API version says so, once, at the top of its
entry point:

```java
BBSApi.requireVersion("my_addon", 2);
```

On an older BBS this throws with the mod id, the required version and the version actually
present, which reads as "this addon does not fit this build" instead of "the game crashed on the
first right click". `BBSApi.isAtLeast(int)` is the non-throwing form, and
`BBSApi.getModVersion()` returns BBS's own version (or `"unknown"` when no loader is installed,
which is what the headless test harnesses see).

## Extending one of BBS's forms

An addon extending a BBS form subclasses it and registers the subclass through
`context.forms()`. Renderers and editors are looked up by the form's own class first and then
along its superclass chain, so a subclass inherits the parent's renderer and editor and only
overrides what it actually changes.

## Subscribing to events

Alongside the callbacks above, BBS has the FS 2.6 event family for addons.
An addon hands over an object whose `@Subscribe` methods take exactly one event parameter, and
BBS keeps it:

```java
public final class MyAddon implements BBSAddonMod
{
    @Subscribe
    public void onSections(RegisterFormSectionsEvent event)
    {
        event.register((categories) -> new MyFormSection(categories));
    }
}
```

On NeoForge, register this marker subscriber from the addon's mod constructor or bootstrap,
before BBS common setup:

```java
EventBus.INSTANCE.register(new MyAddon());
```

Register subscribers mentioning client events from a client-only bootstrap. FSR's API2
`context.events().register(subscriber)` also registers the object on this channel, but that
callback runs after the early source-pack, keyframe-factory, form and clip events have already
been posted. Use constructor/bootstrap registration for those events. API2's resource, form and
clip facades remain available in its registration callback.

Two things are worth knowing about it:

- It is **not** `mchorse.bbs_mod.events.EventBus`. That bus carries BBS's own events and is not
  a contract; this one carries `mchorse.bbs_mod.api.events.*` and
  `mchorse.bbs_mod.api.client.events.*` to addons and is. Neither forwards into the other.
- Ordering comes from BBS's initialization, not from the channel. There is no priority, no
  lifetime and no cancellation — a subscriber is called when the phase it registered in reaches
  the point that posts the event.

Methods are collected along the class hierarchy, so shared subscriptions can live in a base
class. The most specific declaration wins: an override replaces the method it overrides, and an
override that drops `@Subscribe` unsubscribes it. A subscriber that throws is logged and the
other subscribers still run.

## Registration and assets

Common initialization posts `RegisterSourcePacksEvent`, `RegisterKeyframeFactoriesEvent`,
`RegisterFormsEvent`, `RegisterFormModifiersEvent`, both clip registration events, and
`RegisterSettingsEvent` before `BBSReadyEvent`. Client initialization posts the client
registration events before `BBSClientReadyEvent`. `RegisterDashboardPanelsEvent` is posted when
a dashboard is constructed, so its panel instances belong to that dashboard.

```java
@Subscribe
public void onSources(RegisterSourcePacksEvent event)
{
    event.registerAddon("my_addon", MyAddon.class);
}

@Subscribe
public void onSettings(RegisterSettingsEvent event)
{
    event.register(Icons.GEAR, "my_addon", builder ->
    {
        builder.category("general");
        builder.getBoolean("enabled", true);
    });
}
```

The source pack reads `assets/my_addon/assets` from the jar containing `MyAddon.class` and
exposes its files under the `my_addon:` resource namespace. Register language files through
`RegisterL10nEvent` before the first language load. `RegisterSettingsEvent` and
`RegisterClientSettingsEvent` are siblings; subscribe to `BaseRegisterSettingsEvent` when one
handler should handle both sides' settings events.

Give addon-defined IDs and added value keys a namespace, such as `my_addon:wobble`. Unclaimed
namespaced values, missing form and clip types, and unreadable tracks or property channels retain
their saved data while the addon is absent, so the data can be read when the addon returns.

## Values on existing forms

`RegisterFormModifiersEvent` adds values to forms created through `FormArchitect`:

```java
@Subscribe
public void onFormModifiers(RegisterFormModifiersEvent event)
{
    event.register(form -> form.add(new ValueFloat("my_addon:wobble", 0F)));
}
```

The catalogue discovers visible values, and their factories provide keyframes. Use
`RegisterTrackStylesEvent` for the new track's colour and icon. Known forms loaded or
copied through the factory receive the modifier; palette templates are built directly
and acquire it when copied into a scene.

## Editor extensions

- `RegisterFormPanelsEvent`: create and register a fresh panel for each editor. Factories run
  before the shared general/material panels and before a form is assigned; panels receive
  `startEdit` and `finishEdit` normally.
- `RegisterPreviewOverlaysEvent`: return a new UI element for each preview, including auxiliary
  views. The element is attached to that preview and receives its layout and input lifecycle.
- `RegisterReplayActionsEvent`: return an actor-properties control. Its replay supplier follows
  the displayed selection and returns null when no actor is selected; resolve it when acting.
- `RegisterFilmToolsEvent`: supply a `FilmEditorTool` for each scene-owning film controller.
  Tool targeting uses `FilmTarget`, including stable replay identities and nested form paths.
- `RegisterTrackCategoriesEvent`: register categories and their inclusion predicates during
  startup. Registration finishes before keybind settings load, so category shortcuts are
  configurable and restored from disk. Late registrations and duplicate ids are rejected.

Form renderers and editors use superclass fallback. Clip panels use the actual runtime clip
class. Keyframe editors can be registered by factory or by property; widgets and track styles
are registered through their corresponding events before editors are opened.

## Runtime hooks

`FilmEvents` dispatches after scene creation, before and after entity ticks, after each scene
render, and on controller shutdown. The render callback receives the current FSR
`BBSWorldRenderContext`, with camera, pose stack, consumers, tick delta, matrices and per-pass
frustum. Different viewports have different pass contexts; retain no frustum across renders.

`FilmEditEvents` reports committed, undone and redone edit batches. `FormPoseEvents` participates
in the pose/matrix pipeline, including typed `FormBone` chain ownership through `CLAIM_CHAIN`.
`FormRenderEvents` surrounds real form draws; `FormPreviewEvents` runs after preview rendering.
`FilmGizmoEvents` extends actor gizmos, and `TimelineEvents` extends clip and replay timelines.
`StructureRenderEvents` lets the first listener accepting a render own it; structure parts own
copies of their positions and block-entity NBT. Frame overlays run on the finished frame in
registration order.

Register Film listeners once from `BBSReadyEvent` or `BBSClientReadyEvent`. Release
controller-owned resources in `FilmEvents.SHUTDOWN` that were allocated in `CREATED`.
`BBSModClient.getFilms().getControllers()` returns the currently playing controllers.

Functional runtime events expose `register` and `unregister`. Remove listeners when their owner
is unloaded. The annotation event bus keeps FSR's existing shared subscriber table, so
`EventBus.INSTANCE` and another `EventBus` instance reach the same subscriptions. FSR's internal
event bus remains a separate channel with its own lifecycle rules.

The external fixture in `src/replayKeyframeTest/java/sample/fs26addon` exercises public addon
consumers, lifecycle ordering, render-context forwarding, editor factories, aliases and
category shortcuts. Minecraft mixin access and visible rendering still require client smoke
checks.

## Vanilla access and clip types

`mchorse.bbs_mod.api.compat.VanillaAccess` exposes active-item, item-use and riptide
state. `mchorse.bbs_mod.api.client.compat.ClientVanillaAccess` exposes the current
framebuffer through the existing Minecraft accessor. Keep the latter in client code.

Sound-playing Film clips extend `AudioClip`, as `VideoClip` does; the waveform and
export paths consume that class. `TrackKind` is the built-in enum of track kinds;
addon values use their factories and the property tracks described above.

## API 2 recipes: evaluated scenes and editor extensions

These recipes extend the FSR registration and lifecycle rules above. Call
`BBSApi.requireVersion("my_addon", 2)` before using them. Register subscribers for client events
from a NeoForge client bootstrap, before BBS client initialization. A bootstrap subscriber can
register the runtime listeners from `BBSClientReadyEvent`; the early registration events must
be subscribed before they are posted. The callbacks described here run on the client thread.
Matrices and UI/render contexts are borrowed: copy the data needed elsewhere and release
controller-owned resources on shutdown.

### Editor controls and display

`RegisterFormPanelsEvent` accepts a consumer of each `UIForm<?>`. Add a fresh panel with the
editor's `registerPanel` method. The consumer runs before the shared Material/General panels
and before a form is assigned, so filter by editor type rather than `editor.form`. The panel
receives the usual `startEdit` and `finishEdit` calls.

`RegisterReplayActionsEvent` accepts a factory given the film panel and a supplier of the
currently displayed replay. Multiple selection supplies the first replay; no selection
supplies null. Resolve the supplier when a control is activated, then capture that replay if a
dialog should continue editing the same actor after selection changes.

`RegisterTrackStylesEvent.registerLabel(property, IKey)` and the four-argument `register`
overload add a live localized display label. They do not rename a saved `TrackId` or replace a
user's configured track style.

`TimelineEvents.OVERLAY` runs over clip and keyframe timelines. Its `toX` function accepts
absolute film ticks, including fractions; the host includes the clip offset, zoom and scroll.
`FormPreviewEvents.OVERLAY` runs after the form in both plain and pickable previews. Picking has
finished, but the preview has not returned to 2D. Restore any GL state changed by the callback.

### Transactions and lifecycle

`FilmEditEvents.CHANGED` receives `(film, values, cause)` once per film in a completed editor
batch. `cause` is `EDIT`, `UNDO` or `REDO`; undo/redo listeners see the restored values. The list
is immutable, while its values remain live. Filter by value paths and owners before
invalidating an addon cache. Intermediate drag samples, loading and playback do not post
committed edits.

`Films.reset()` detaches and shuts down its controllers, including a recorder. Duplicate
controller references are shut down once. Pair resources allocated for a controller in
`FilmEvents.CREATED` with cleanup in `FilmEvents.SHUTDOWN`. Resources owned elsewhere still
need their own teardown.

### Evaluated transforms, bones and temporary state

`FormPoseEvents` exposes these stages:

| Event | Contribution or observation |
| --- | --- |
| `TRANSFORM` | Modify the temporary local `Transform` after saved animation and overlays, before stack or matrix application. The listener's resulting scale is retained. |
| `PARENT_FRAME` | Observe the parent frame before the form's own transform, with entity, body-part path and transition; model forms participate too. Treat the supplied matrix as read-only. |
| `MODEL_POSE` | Modify evaluated bones after animation and IK. `RENDER` runs before built-in chain physics; `MATRICES` runs before bone capture and receives a null world-base argument. A walk can reuse a prepared pose, so this is not a once-per-frame notification. |
| `CLAIM_CHAIN` | Return true to exclude a typed `FormBone` chain from built-in physics. Any claimant wins. Base ownership on the form's current bone settings, which participate in physics-cache invalidation. |
| `PIVOT_OFFSETS` | Request external offsets in the default pivot-frame walk. Callers choosing an explicit `applyStretch` value keep that choice. |
| `ANCHOR` | Return a non-null temporary resolved anchor without mutating the saved anchor. Each listener receives the previous listener's result. |
| `ACTOR_BEFORE` | Prepare state for the actor before its anchors and form matrices are resolved. |

`FormRenderer.createTransform()` returns the animation/overlay result without addon
`TRANSFORM` contributions. Use `createEvaluatedTransform(transition)` when those contributions
are required. Edit the temporary transform or evaluated model pose, never saved keys from a
pose callback.

The same form may be evaluated repeatedly during a displayed frame, for different views or
matrix walks. Do not advance a simulation in these callbacks. An addon evaluating animation
targets for its own solver must suppress its own contributions during that evaluation while
retaining the ancestors it needs. The addon owns that scope and its simulation cache. Restore
the scope even when evaluation fails, for example:

```java
boolean previous = evaluatingTargets;
evaluatingTargets = true;
try
{
    evaluateAnimationTargets();
}
finally
{
    evaluatingTargets = previous;
}
```

The corresponding pose listener checks `evaluatingTargets` before contributing. Scope state to
the solver that owns the evaluation; an unrelated addon or ancestor must not be disabled by
that guard. Listeners compose in registration order, and multiple solvers must agree which
bones they own.

### Viewport tools

A form panel implements `FormEditorTool` to expose its selected `UIPropTransform` and origin
for LOCAL/PARENT/WORLD space. Null relinquishes control. The animation-state editor takes
priority, followed by FSR's body-part attachment gizmo mode. Otherwise, an active panel with a
non-null `getGizmoTransform()` supplies the editable transform and transform hotkeys; a
non-null `getGizmoOrigin(...)` supplies its origin, while null uses the host's fallback origin.
The transform's gesture callbacks provide edit/undo boundaries.

`RegisterFilmToolsEvent` registers a factory for a `FilmEditorTool` attached to each scene-owning
film controller. A tool can supply a `FilmTarget`, answer `startGizmo`, consume click/release/key
input, update a HUD, draw in the world, and clean up through `stopTool`. Null target/start
answers leave the built-in tool in control. Target overrides are not queried when the
controller has no editable target. Input is offered in registration order; tools must honor
the controller's current editing state and clean up their gestures on stop or removal.

On FSR, `renderTool` receives
`mchorse.bbs_mod.client.rendering.context.IBbsWorldRenderContext`. Each viewport has its own
camera, matrices and pass state. `FilmGizmoEvents.DRAW` runs for visual placement and stencil
picking; use identical placement in both, handle a null stencil in the visual callback, and
balance `PoseStack` pushes. The first listener returning true owns that draw.

### Structure fragments and renderer attachments

`StructureRenderEvents.RENDER` runs after structure data is loaded, including during picking.
Return true after drawing a replacement to suppress the original draw. Create a
`StructureRenderPart` for each independently cached fragment. Its `render(context, matrix)`
applies a local matrix and uses the structure renderer's block, transparency, shader and block
entity paths without re-entering `StructureRenderEvents`.

`StructureRenderPart.createData` copies size, block positions and block-entity NBT. Treat shared
source data as read-only. Recreate a part when its data or biome changes; resource rebakes are
handled by its renderer.

Use a static typed key for transient renderer-owned state:

```java
private static final RenderAttachment<Map<String, Object>> CACHE = new RenderAttachment<>();

private static Map<String, Object> cacheFor(FormRenderer<?> renderer)
{
    Map<String, Object> cache = CACHE.get(renderer);
    if (cache == null)
    {
        cache = new HashMap<>();
        CACHE.set(renderer, cache);
    }
    return cache;
}
```

Here `RenderAttachment` is in `mchorse.bbs_mod.api.client.render`; the other types are
`java.util.Map`, `java.util.HashMap` and `mchorse.bbs_mod.forms.renderers.FormRenderer`. State
lives on the renderer and may refer back to its owner without a global owner map. It is not
saved or copied with a form. `CACHE.remove(renderer)` detaches a value; it does not dispose any
native resources inside it. Release those resources explicitly at scene/owner teardown before
removing the attachment. Attachments do not add automatic disposal or saved fields to direct
`new Form()` templates; those still require the addon's own value/storage design.

### Migrating addon property names

Register read aliases during common addon initialization on both sides, before loading
documents:

```java
FormPropertyAliases.register("old_addon_mass", "my_addon:mass");
```

`FormPropertyAliases` is in `mchorse.bbs_mod.api`. This is a direct old-property-to-namespaced-
property mapping; neither name may contain a form-path slash. Register consistently before any
saved forms or tracks are read, and register the new value through the form modifier/factory
as usual.

Form values, disabled-track names, legacy track maps and structured property tracks read the
old spelling and write the canonical spelling. Bone and material names are not renamed. When
both spellings occur, the canonical value/track wins regardless of input order. Unknown value
factories remain preserved as raw tracks with the migrated address.

Open and save a legacy document once with the updated addon installed. Its namespaced values
then survive saving while the addon is absent. Without the addon that declares an alias, BBS
cannot infer ownership of an arbitrary old unnamespaced key.

### Track categories and numeric shortcuts

Subscribe from a NeoForge client bootstrap before BBS posts `RegisterTrackCategoriesEvent`:

```java
@Subscribe
public void onTrackCategories(RegisterTrackCategoriesEvent event)
{
    event.register(new TrackCategory("my_addon:effects", Icons.PARTICLE,
        IKey.constant("Effects"), IKey.constant("Effect tracks")),
        (track, owned) -> owned && track.kind() == TrackKind.PROPERTY
            && track.subject().startsWith("my_addon:"));
}
```

`TrackCategory` and `TrackCategories` live in `mchorse.bbs_mod.api.client.editor`. Register the
subscriber itself using the `EventBus.INSTANCE.register(...)` bootstrap route described
above. Category registration finishes before keybind settings load; an API2 runtime callback
is too late for this event. IDs must be namespaced and unique, and late or duplicate
registrations are rejected.

Rules receive a `TrackId`, including the owning form path, and whether the track belongs to a
form. Addon rules run before built-in classification; the first matching rule wins. Addon
categories follow the built-in categories in registration order. Film and animation-state
editors both use the registry. An addon button appears only when the selected part has matching
tracks; animation states still exclude solver tracks. All Tracks includes matching addon
tracks too, and an active category that becomes empty falls back to Form.

Shortcuts address visible category positions, excluding All Tracks. The first ten defaults
are `1` through `9`, then `0`; later slots start unbound. BBS creates as many configurable
slots as registered categories, under the existing replay-editor keybind settings. Existing
`tab_1` through `tab_5` overrides remain. Visible buttons keep registry order when categories
disappear and reappear, including when the bar wraps, so the slot sequence follows that visible
order. No addon key handler is needed. `RegisterKeybindsEvent.register(KeyCombo)` also accepts
individual dynamically created combos for other addon actions.
