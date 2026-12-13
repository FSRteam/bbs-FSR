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
