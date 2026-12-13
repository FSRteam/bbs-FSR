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
