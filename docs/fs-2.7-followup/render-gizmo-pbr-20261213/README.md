# Rendering, Film Gizmo and replay placement follow-up

The user reported shaderpack flicker while scrubbing, Film Gizmo axes responding
to horizontal dragging and an unresponsive view ring, unwanted PBR on Model
blocks that ignores material edits, and ordinary replay creation at world zero.
FSR remains `0.0.12`. Further game testing was previously waived; no new test
source, fixture, dependency or task is authorized.

## Confirmed source findings

- Every moved playhead calls `ViewDescriptor.invalidateHistory`, causing Iris to
  full-clear persistent color/shadow textures and restart the per-view sample
  counter. This discards exposure and temporal accumulation repeatedly while
  scrubbing. Ordinary scrubs should request refreshed images; real camera-source
  cuts and explicit view/resource changes retain their separate invalidation.
- BBS `Texture.bind/unbind` uses raw `glBindTexture`, bypassing Minecraft's cached
  texture binding. Iris 1.8.8 `PBRTextureManager.loadHolder` saves that cache and
  restores through `_bindTexture`, which can skip the real GL call if the cache
  still holds the saved ID. Use the same cached binding path for 2D textures.
- Generated LabPBR height is unscaled by relief and can encode zero. The official
  [normal-map specification](https://github.com/rre36/lab-pbr/wiki/Normal-Texture-Details)
  warns that zero height causes POM issues and recommends a minimum byte value of
  one. Scale depth with relief and retain that minimum.
- Ordinary upstream BBS `UIReplayList.addReplay` raycasts 64 blocks from its
  active camera and places the replay at the hit; a miss uses camera position
  plus five blocks along its look direction. FSR needs its active preview's
  displayed camera in this multi-view architecture. The explicit context-menu
  hit-position route already obtains that camera and stays unchanged.

The early suspicion that rotation-ring drawing leaks its color was rejected
after reading its restoration calls. No change is justified by that suspicion.
Film HUD/world drawing restores the shared Gizmo after each view. The common
Film drag builder and the direct controller entry now restore the initiating
view's displayed placement before building a ray snapshot. A missing snapshot
otherwise selects `AdditiveDrag`, whose horizontal lever cannot drive a
view-ring operation with no axis. Main `clickViewport` already restored the
snapshot; the fix covers the direct and supplier entry points as well.

Axis rings also used only `atan2` around the projected pivot. A ring viewed
edge-on is a line on screen, so dragging along that line barely changes its
screen angle. When the axis/view dot product is below 0.15, the strategy now
uses the projected tangent and a pixel radius to accumulate rotation; normal
views retain the existing angular sweep. Cursor wraps re-anchor the pointer
without discarding the accumulated angle. Rotation constraints and the replay
root's existing two-axis capability mask remain respected.

The view ring previously refused to begin near an Euler pitch pole because
`parentInverse` tried to invert the singular X/Y/Z response matrix. Euler X and
Y remain independent there. Build orthonormal X/Y/cross bases in the measured
world and source frames, and recover `sourceFrame * worldFrame.transpose()`.
This retains the measured model flips without requiring the coincident Z axis.
Only an unusable independent pair still rejects the gesture.

## Execution and boundaries

1. Keep ordinary seeks as image refresh requests, preserving the shader clock
   and exposure. Camera identity/projection/resource changes retain existing
   history invalidation; seek notification and action-restart policy stay intact.
2. Restore Film Gizmo placement at input construction and handle edge-on ring
   motion, retaining numeric input, snapping and gesture ownership.
3. Use Minecraft's binding cache for BBS 2D textures so Iris can restore the
   albedo after loading normal/specular maps. Keep neutral maps and explicit
   file/slider PBR routes; do not disable PBR globally. Scale generated POM depth
   with relief, keeping the documented nonzero minimum.
4. Ordinary replay creation uses the active displayed camera and upstream's
   hit/five-block policy. Explicit clicked positions remain unchanged.
5. Review these source paths, commit/push, verify the exact Box checkout, run
   the bundled wrapper, then inspect/download the packaged artifact.

## Validation

Use source/caller review and the exact pushed Box wrapper `check build apiCheck
jar` gate. Bind the final JAR and metadata to the source SHA and record API
checks separately from game behavior. This source review does not claim live
shaderpack or Gizmo acceptance.

Final built source: `d90cd36fcfd89a7109c46edce4e157c77595c689`.
The Box checkout matched that pushed SHA and completed `check build apiCheck jar`
with exit 0. `apiCheck` executed; test tasks had NO-SOURCE.
See [build-status.json](build-status.json), [build.log](build.log) and
[review-status.json](review-status.json).

Artifact: `BBS_FSR_beta_v0.0.12.jar`, 13,131,078 bytes.
SHA-256: `ea4305f825231b591c0a26a4834d264ed1740819bd5aec721ac422bf2b700cd9`.
Local path: `/home/fsrsrc/fs27-followup-20261210/build/libs/BBS_FSR_beta_v0.0.12.jar`.
The downloaded artifact and packaged `bbs` version match the build receipt.

The replay-root outer view ring is currently excluded by
`UIReplayPropTransform.MASK`; the adapter edits yaw/pitch, not full orientation.
`ReplayKeyframes.roll` is an elytra timing counter, not a third rotation angle.
The user explicitly chose to retain the existing replay-root rotation channels
and limit fixes to translation, axis rotation and bone/form view rings. Routing
the root ring into the form-transform track is outside the chosen scope.
The fixes above keep that existing capability mask intact.
