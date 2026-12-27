# Export glint and scale gesture contracts

## 1. Scope

Remaining FS 2.7 changes after the pinned migration, for NeoForge/Mojmap 1.21.1.
Use the shared VideoRecorder and the initiating editor viewport's GizmoDrag.

## 2. Signatures

- `VideoRecorder.getGlintTimeMillis(long realtimeMillis, float partialTick): long`
- `RenderStateShardMixin.bbs$recordingGlintTime(long): long` modifies the
  `Util.getMillis()` expression in `RenderStateShard.setupGlintTexturing(float)`.
- `UniformScaleDrag(DragContext)` implements the existing DragStrategy lifecycle.
- `DragStrategyFactory.create(...)` preserves both existing overloads.

## 3. Contracts

Glint samples `serverTicks + partialTick`, at 50 ms per tick. The first read anchors
to the current realtime value. `resetTiming()` clears that anchor at the existing
export start/finish/cancel boundaries. Reads never advance time. Held frames and
secondary views therefore consume the same scene time, while ordinary play retains
vanilla realtime. Iris keeps its existing independent integration.

Uniform scaling uses the pivot-to-grab screen projection and the original cached
scale proportions. A grab within 8 pixels of the pivot uses a 64-pixel horizontal
lever. Cursor wrapping reanchors the offset without dividing by live scale. Clearing
numeric input restores the cached transform and factor 1 before mouse resumption.
Ctrl snaps the multiplier; axis/plane scale only snaps its selected components.

The factory selects the projection strategy only for positive viewport dimensions
and a projectable pivot. Otherwise it returns the existing additive uniform fallback.
Do not use the retired hotkey switch to disable ordinary ray gestures.

Only axis rotation draws a wedge. Existing public screen angle/sweep APIs remain
implemented. An active gesture owns guide lines; idle hover retains ordinary guides.

## 4. Boundary matrix

| Condition | Result |
| --- | --- |
| Recording inactive | Return vanilla realtime |
| First glint read in an export | Anchor to supplied realtime |
| Two exports without a glint draw between them | Reset with recorder timing |
| Held frame or another view | Read existing time without advancing |
| Valid viewport and projectable pivot | Use UniformScaleDrag |
| Missing/empty viewport or unprojectable pivot | Use additive uniform fallback |
| Ctrl with axis/plane scale | Snap selected axes only |
| Uniform scale at zero or negative multiplier | Preserve base proportions |
| Active screen translate/uniform scale | No hovered axis guide |
| Screen rotation | Rotation remains active; no filled wedge |

## 5. Cases

Good: a rotated/scaled viewport supplies its own projection and original scale.
Base: no-view hotkey operations retain additive behavior. Bad: selecting a screen
lever from a newly constructed GizmoDrag with zero viewport width/height.

## 6. Validation

Run the existing `check build apiCheck jar` via the bundled wrapper on the exact
pushed box SHA. Existing tests and fixtures were archived and removed at the
user's request on 2026-12-12; see ../test-archive-20261212/README.md and AGENTS.md.
Preserve API snapshots. Live GUI/GL, slow exports, device and Iris checks remain
separate from this build's result.

## 7. Wrong and correct

Wrong: infer a usable screen lever solely from `ctx.drag() != null`.
Correct: require a positive viewport and a projectable pivot, then use the shared
projection strategy; otherwise retain the real additive fallback.

## Context-menu child release routing

`UIItems.subMouseReleased` consumes a matching list press, including an ordinary
row click. `UIElement.mouseReleased` then skips the parent's own release handler.
`UISimpleContextMenu.childrenMouseReleased` must first dispatch child cleanup and
then finish its pending action when the current button owns its generation.
Return the menu as handled after executing the action so it runs exactly once.
Unrelated releases retain the child's result; cancellation clears the pending
action without executing it. Keep list/scroll gesture cleanup and the existing
public menu API intact. Direct calls to `subMouseReleased` alone cannot verify
this child-to-parent dispatch boundary. Live acceptance must click action rows
through the real screen, including the timeline add-clip and Film options menus.

## Restoring hidden dock panels

`UIDockLayout.showPanel` must put the unhidden registered slot back into the tree
before calling the host's layout normalizer. Film intentionally marks absent
secondary previews as hidden during normalization. Clearing the hidden flag alone
therefore immediately hides the requested preview again. Reuse the dock's existing
registered-panel insertion and preserve the pre-change undo snapshot. A successful
Show panel action removes that entry from the hidden menu and creates a visible
preview slot; closing it and restoring it again must work without a window resize.

## Render-only mob sound isolation

MobFormRenderer's cached native entity drives model animation and is never a
world entity. Mark it silent after loading the form NBT, including NBT explicitly
containing Silent:false. Minecraft 1.21.1 guards both EnderDragon flap/growl and
Warden heartbeat playback with isSilent(). Keep native animation ticks running;
do not mute the client/world audio system or touch real entities. The former
assumption that an unregistered entity tick has no side effects was incorrect.

## Menu opener press cleanup

A UIClickable invokes click() on press. If that callback opens a context menu,
the menu may consume the opener's matching release and leave its gesture active.
Track the initiating button and retire its visual press in render when Window's
physical/remote held-state resolver reports it up, matching UIItems' existing
lost-release cleanup. Do not replay the callback or end a different button's
press. Programmatic presses retain their existing try/finally lifecycle. Live
acceptance must reopen the Film options menu with the first click after selecting
an action, rather than silently accepting a second-click recovery.
