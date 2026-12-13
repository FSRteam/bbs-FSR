# Sphere highlight rendering and retired custom enchantment layer

The supplied screenshot reports intermittent editor flicker, temporarily missing panels,
and a misplaced free-rotation sphere highlight. Source review found that the private mask
allocation unbinds its framebuffer before any incoming state is saved, and redraw restores
the main framebuffer instead of the actual editor target. The pass now captures state before
allocation/resize, restores the incoming read/draw targets, viewport, clipping, depth, blend,
textures and shader, and restores shader color in finally. Mask IDs use a zero clear color
and disabled blending. Viewport changes use RenderSystem; framebuffer restoration uses
GlStateManager so Iris sees the same bindings. Sphere hover is refreshed from the restored
view at click time. The crop and per-view visual matrices remain authoritative.

The picker-preview textured draw is immediate in Batcher2D; no deferred-uniform race was
found. Film already calls sphere update/highlight. Replay-root trackball/view rotation remains
excluded by the user's confirmed decision to retain its existing rotation channels; bone/form
sphere and view-ring interaction remains supported.

At the user's request, all custom enchantment-layer UI, pose/form values, generated tracks,
keyframe factory, extra mesh/VAO passes, and their English/Chinese strings are removed.
Old typed glint channels are ignored rather than treated as an absent addon. Existing form
color-overlay migration still recognizes legacy glint fields as an FSR-era save marker.
Vanilla enchanted items/armor and their deterministic export clock remain supported.
The model base batch flush formerly called renderGlint is retained as finishRendering;
texture resolution, PBR, Color Overlay and ordinary transparency remain active.

FSR stays 0.0.12. No new tests, fixtures, dependencies or tasks are introduced.
Game testing is waived; these are source fixes awaiting user runtime acceptance.
Build verification uses the exact pushed source SHA on Box with the existing wrapper:
`check build apiCheck jar --no-daemon --no-parallel --max-workers=1 --console=plain`.

Built source: `37312ed13eff7b495feea66c7c39a829b97006eb`. The exact Box checkout
passed `check build apiCheck jar`, exit 0. Test tasks reported NO-SOURCE.
Packaged checks confirm all ten retired class families are absent, vanilla foil/export
classes remain, and English/Chinese language bytes match source. All 2,901 current UI
English keys have Chinese. See [build-status.json](build-status.json) and [build.log](build.log).

Artifact: `BBS_FSR_beta_v0.0.12.jar`, 13,086,733 bytes.
SHA-256: `e40322daee6a8958e27607777c012f1b13b5c5b6e72697ca900ff6d2b5d05673`.
Local path: `/home/fsrsrc/fs27-followup-20261210/build/libs/BBS_FSR_beta_v0.0.12.jar`.
