# Complete the pinned FS 2.6 migration

This is a reconstructed continuation PRD. The original task documents were excluded from the handoff and have not been recovered. Sources are the 2026-11-14 handoff README, STOP-STATE.json, the 2026-11-21 recovery check and recovery prompt, existing repository contracts, preserved first-parent patches, and the user's current instruction to complete migration.

## Requirements

- Bring the preserved FSR NeoForge 1.21.1 code to the behavior and relevant refactors of the pinned FS range `8d99d77feea3ad13f7ceada78ee7679571251bd4..da84e5f8fa1dcb49faffcc310aa2b80013fab99f`.
- Review all 676 commits in the existing original order, their first-parent diffs, every hunk/binary record, and live callers. Do not substitute the 57-entry first-parent traversal.
- Preserve FSR rendering, multiple viewports, themes, audio, particles, remote content, addon extensions, version `0.0.11`, and artifact identity `BBS_FSR_beta_v0.0.11.jar`. Welcome/Tour remains excluded.
- Preserve inherited code and tests. Do not add or modify test source or fixtures. Fix production behavior and substantive compatibility contracts rather than bypassing assertions.
- Retain the current code worktree and Git history. The repository root has unrelated existing changes to AGENTS.md and .gitignore that are outside the migration code commit.
- Use at most two child agents (2026-11-27 recovery instruction); the primary agent owns all build execution.
- Compile and build exclusively on InstaBox, after local commit and push to a GitHub build branch. Verify the remote checkout SHA matches the pushed SHA; use the bundled wrapper, Java 21, one worker, no parallelism and no persistent daemon.

## Acceptance

- The complete original-record ledger has no unexplained migration gap. Original records replaced by later changes or intentional FSR/platform divergences include concrete evidence and live consumers.
- The Gate30 failures and replay drag omission are repaired without weakening tests or required migrated icons.
- Existing relevant executing checks and the complete `check build apiCheck jar` quality gate succeed on the exact frozen Git snapshot on InstaBox.
- Test/fixture content remains identical to the recovery baseline.
- Record the verified commit, commands, exit status, artifact hash, and any runtime/device acceptance that has actually been performed. Compilation alone is not game/GL/Iris/media/device acceptance.

The inherited confirmed prefix is 80/676, 4,953 original records through `1540354c2ec96a898f6591ffc7158e1683062585`. Partial work on 81–120 is not a confirmed extension of that prefix.
