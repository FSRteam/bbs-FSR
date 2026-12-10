# Remaining FS 2.7 commits

The user requested direct implementation of the remaining seven commits, without
another source audit or review. This continuation starts from PR #35's integration
commit `7bf3573af889d7ed452b24331b24f6c377c0bafa` (production `dabdc273`).
The original 676-commit migration and its archive are unchanged.

Upstream range: `da84e5f8fa1dcb49faffcc310aa2b80013fab99f` through
`d697ac7db01ef6af2dea93681f0e3e7387913f77`, Minecraft 1.21.1.

## Implementation

1. Export glint: adapt the vanilla texturing clock to Mojmap/NeoForge. Read the
   recorder's existing server ticks plus the client partial tick. Keep the anchor
   in VideoRecorder and reset it with the existing timing lifecycle, so no glint
   draw between two exports is required to reset it. Rendering only reads time.
2. Gizmo: Ctrl only snaps the selected scale axes. Use UniformScaleDrag with the
   initiating viewport's existing GizmoDrag projection; keep additive fallback
   without a usable viewport or projectable pivot. Apply the same selection to numeric input and HUD. Remove
   the screen rotation wedge while preserving public angle/sweep APIs. During an
   edit, guide lines follow the gesture instead of hover. Update EN/RU/ZH text.

Keep FSR extensions, platform/build identity, version 0.0.11, tests, fixtures and
API snapshots. Do not merge PR #35 or master. Each batch is independently
revertible; revert Gizmo before export glint to roll back this continuation.

## Validation

Commit and push to `codex/fs27-seven-commits-20261210`, verify the exact SHA on
previously authorized box `m_agraxbibu3owstzhzm4pidiite`, and run the bundled
wrapper sequentially with `check build apiCheck jar`. Preserve the existing
checks. Record the SHA, exit status and JAR identity. Live GUI/GL and device/Iris
acceptance remain separately unverified unless actually performed.

## Existing-check compatibility

The first build exposed `UIDashboardParityTest`'s uniform-scale fallback assertion:
it supplies a newly constructed GizmoDrag with zero viewport dimensions. Such a
snapshot has no screen lever. The factory now requires positive viewport dimensions
and a projectable pivot for UniformScaleDrag, retaining AdditiveDrag for that actual
no-view case. A configured displayed viewport continues to use the new strategy.
Tests and fixtures remain unchanged.
