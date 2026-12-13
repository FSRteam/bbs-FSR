# Color Overlay folds under Color

The user reported that Color Overlay was a separate row in the replay editor
instead of folding under Color. `TrackCatalog` already assigned parents for
pose/transform overlays, but omitted the equivalent color relationship.

The form-level `color_overlay` track now has the same form's `color` parent.
A material's Color Overlay likewise has that material's Color track as parent.
`TrackCatalog.ordered` and `UIReplaysEditorUtils.buildSheets` use those parent
IDs to order the rows and attach the existing fold tree. Channel IDs, keyframe
values and the overlay's opaque seed stay unchanged. The shared catalog also
keeps the animation-state editor consistent.

FSR remains `0.0.12`. Validate the exact pushed source with the existing Box
`check build apiCheck jar` gate and inspect the artifact metadata/hash. No test
source or fixture is added, and no game testing is performed.

Built source: `6857409a8a8d3e67b1a8a477e909a7e9d7209880`.
The exact pushed SHA passed the Box gate with exit 0; `apiCheck` executed.
See [build-status.json](build-status.json) and [build.log](build.log).
The downloaded artifact's metadata, byte count and hash match the receipt.

Artifact: `BBS_FSR_beta_v0.0.12.jar`, 13,131,074 bytes.
SHA-256: `82ed2fa7dd573624b1f8b6a5c90c488c438e650d147fb239881fd87c68accb38`.
Local path: `/home/fsrsrc/fs27-followup-20261210/build/libs/BBS_FSR_beta_v0.0.12.jar`.
