# Remaining FS 2.7 changes implemented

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

[commits.csv](commits.csv) maps all seven source commits, including both merges.
[contracts.md](contracts.md) records the actual boundaries and fallback behavior.

## Validation and artifact

Exact code SHA: `c8d968d302d4ab3cced0257d35f0358ade67fbc4`.
On the previously authorized box, the bundled Gradle wrapper completed
`check build apiCheck jar` successfully, with all 29 existing custom test tasks
actually executed. Tests, fixtures, API snapshots, platform identity and FSR
version 0.0.11 are preserved. The first run's unconfigured-viewport failure was
fixed in production by retaining the real no-view fallback; no tests were edited.

The JAR contains `RenderStateShardMixin` and `UniformScaleDrag`, with the Mixin
registered in `bbs.client.mixins.json`. Its injection target was confirmed as the
`Util.getMillis()` invocation in Mojmap `RenderStateShard.setupGlintTexturing(float)`.

Artifact: `BBS_FSR_beta_v0.0.11.jar`, 13,129,564 bytes.
SHA-256: `f921483dac6c314da935ef92fc1f8ee7d2fcbc6b549039637e6962490c145528`.
Local artifact: `/home/fsrsrc/fs27-followup-20261210/build/libs/BBS_FSR_beta_v0.0.11.jar`.
The [build receipt](validation/build-status.json) and [log](validation/build.log)
bind these results to the tested code SHA. Later documentation-only commits do
not change the tested source tree.

Real GUI/GL, device and Iris acceptance was not performed. PR #35 and master
remain unmerged. The original 676-commit migration and independent review archive
are preserved.
