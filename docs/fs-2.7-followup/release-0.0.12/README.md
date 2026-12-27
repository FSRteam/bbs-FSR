# FSR 0.0.12

Latest build and artifact: [sphere highlight fix and custom enchantment-layer removal](../sphere-glint-20261213/README.md).
The receipt below preserves the initial version-bump build before those fixes.

The user requested that the current follow-up count as an update, advancing FSR
from `0.0.11` to `0.0.12`. Commit
`d3f2d3f7eb16e36a9dc88b12976fb0f70082f7e1` updates `mod_version`, the JAR
basename, and current contributor/addon examples. NeoForge metadata expansion
and the dashboard's loader lookup both use the updated mod version.

This release includes the [Film FOV handoff and editor exit fixes](../fov-validation-20261213/README.md)
and the preceding [menu fixes](../menu-validation-20261212/README.md).

## Build and artifact

The exact pushed commit was checked out on Box and passed the bundled wrapper's
`check build apiCheck jar` command, exit 0, with 33 actionable tasks (4 executed,
29 up-to-date). The packaged `META-INF/neoforge.mods.toml` reports `bbs` version
`0.0.12`. See [build-status.json](build-status.json) and [build.log](build.log).
No tests were added or executed, and no game testing was performed.

Artifact: `BBS_FSR_beta_v0.0.12.jar`, 13,130,012 bytes.
SHA-256: `b8508e4cc04c1a13dfcf6b38b6e9f51113752c1e1657396e4f18f1a273716fed`.
Local path: `/home/fsrsrc/fs27-followup-20261210/build/libs/BBS_FSR_beta_v0.0.12.jar`.
The downloaded artifact's size/hash match the Box receipt.

Delivery branch: `codex/fs27-seven-commits-20261210`.
PR #35 and master remain unmerged; no GitHub release or tag was created.
