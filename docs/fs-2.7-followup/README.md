# Remaining FS 2.7 changes implemented

Current release (2026-12-13): [FSR 0.0.12](release-0.0.12/README.md).
The user counted this follow-up as a new update and requested the version bump.
The latest follow-up is [Chinese localization from BBS 2.7](zh-cn-2.7-20261213/README.md),
following [Color Overlay track folding](color-overlay-fold-20261213/README.md) and
the [shader scrubbing, Film Gizmo, PBR and replay placement fixes](render-gizmo-pbr-20261213/README.md).
The user chose to retain the existing replay-root rotation channels.
The latest built code is `f1ae33ec3ccb45333a3d913bc3c25bf53abafcd9`, which
passed the Box `check build apiCheck jar` gate. It carries Film preview FOV into
Model blocks, retires Film sizing before screen removal, and skips cover capture
after Film shutdown while preserving saves. Further game testing was waived by
the user; final pause/reopen acceptance is not claimed.

Latest JAR: `BBS_FSR_beta_v0.0.12.jar`, 13,136,528 bytes,
SHA-256 `c644faa3709f752d1c8f662c21f66016a650e862d45bd404f293f84cd7e3ed3a`.
See the [latest build receipt](zh-cn-2.7-20261213/build-status.json).
The [initial 0.0.12 build receipt](release-0.0.12/build-status.json) retains the
artifact before the subsequent bug fixes.
The [Film FOV and editor exit record](fov-validation-20261213/README.md) and
[runtime status](fov-validation-20261213/runtime-status.json) retain the original
0.0.11 build identity and runtime findings before this version bump.

Previous follow-up: [menu fixes and runtime evidence](menu-validation-20261212/README.md).
Tests and fixtures
were archived to GitHub and removed by explicit user instruction; [archive receipts](../test-archive-20261212/README.md)
and AGENTS.md supersede the historical preservation statements below.


The seven upstream commits after `da84e5f8f`, through `d697ac7db`, are implemented
on `codex/fs27-seven-commits-20261210`, based on PR #35's `7bf3573a` integration.
The user requested direct implementation without another source review.

- Vanilla item/armor glint follows the recording's scene clock. The recorder owns
  and resets its anchor, including consecutive exports without an intervening draw.
- Ctrl only snaps the selected scale axes. Uniform scaling uses the initiating
  viewport's projected pivot, retaining base proportions, a stable near-center lever
  and wrap/numeric-reset behavior. Unusable viewports keep additive fallback.
- Screen rotation no longer draws a filled wedge. Existing public sweep APIs remain
  meaningful. Active gestures own constraint guides, so uniform scaling cannot show
  an unrelated hovered axis. English, Russian and Chinese settings text match.

## Delivered commits

| Commit | Change |
| --- | --- |
| `24381220` | Export glint and recorder clock |
| `cc9987d0` | Final Gizmo scale and guide behavior |
| `c8d968d3` | Additive fallback for an unusable viewport |
| `95611c5e` | Pixel-text shader compatibility found during world validation |

[commits.csv](commits.csv) maps all seven source commits, including both merges.
[contracts.md](contracts.md) records the actual boundaries and fallback behavior.

## Historical validation and artifact (2026-12-10)

Latest validated code SHA: `95611c5e87e830d5946abecd6b1d0ab5b718b4d8`.
On the previously authorized box, the bundled Gradle wrapper completed
`check build apiCheck jar` successfully, with all 29 existing custom test tasks
actually executed. Tests, fixtures, API snapshots, platform identity and FSR
version 0.0.11 are preserved. The first run's unconfigured-viewport failure was
fixed in production by retaining the real no-view fallback; no tests were edited.

The JAR contains `RenderStateShardMixin` and `UniformScaleDrag`, with the Mixin
registered in `bbs.client.mixins.json`. Its injection target was confirmed as the
`Util.getMillis()` invocation in Mojmap `RenderStateShard.setupGlintTexturing(float)`.

Artifact: `BBS_FSR_beta_v0.0.11.jar`, 13,129,481 bytes.
SHA-256: `b833ca26027543f5f1b41bd20635db4d15b74a168799a24a4c45eca6fc7e17fd`.
Local artifact: `/home/fsrsrc/fs27-followup-20261210/build/libs/BBS_FSR_beta_v0.0.11.jar`.
The [build receipt](validation/build-status.json) and [log](validation/build.log)
bind these results to the tested code SHA. Later documentation-only commits do
not change the tested source tree.

[Client/world smoke validation](runtime-validation.md) now confirms real client
startup, saved-world entry, an equipped enchanted sword, FSR dashboard opening and
normal save/quit on box. The run found and fixed two pixel-text shader fog signatures;
relaunch no longer reported shader compiler errors. See the [world](runtime/verified-world.png),
[F3](runtime/verified-world-f3.png), [dashboard](runtime/verified-dashboard.png), and
[runtime receipt](runtime/runtime-status.json). This used Mesa software rendering,
Iris/Sodium loaded, with no shaderpack selected. Full export/Gizmo/multiview and
physical-device/shaderpack acceptance remain separate. PR #35 and master remain
unmerged; the original migration and independent review archive are preserved.
