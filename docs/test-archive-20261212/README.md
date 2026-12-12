# Test-source archive and removal

On 2026-12-12 the user explicitly requested archiving all existing test source
code to GitHub and removing it from the project. Tests and fixtures may only be
added or retained with explicit user permission. AGENTS.md is the current rule;
historical migration/spec requirements to preserve tests do not authorize their
restoration.

- Development snapshot: [archive/tests-20261212](https://github.com/FSRteam/bbs-FSR/tree/archive/tests-20261212), commit ca2a8837557f64454971df7ea912473e9427b68b; 236 files, 3,538,750 bytes.
- Workspace snapshot: [archive/tests-workspace-20261212](https://github.com/FSRteam/bbs-FSR/tree/archive/tests-workspace-20261212), commit 6d6d291e0203c8e74170f478044fa40351901c33; 190 files. This sparse archive preserves the workspace's original test sources and build.gradle without copying unrelated local changes.

The CSV inventories record each original path, byte count, SHA256 and Git blob.
The receipts bind these inventories to their source/archive commits. Every
archived blob and size was verified against the GitHub recursive tree API before
removal. Overlap between the two snapshots is intentional.

The development and primary workspace checkouts no longer contain these source
sets or fixture manifests. Their custom Gradle source sets, dependency wiring,
executing test tasks, fixture packaging tasks, failure scanners and forceBuild
test bypass were removed together. API signature comparison, production
compilation, packaging and live game verification remain available. A class
named UIFormCategoryHitTest in production is UI hit-testing code, not a test.

The last pre-removal build at ca2a8837557f64454971df7ea912473e9427b68b passed
check/build/apiCheck/jar and executed all 29 custom checks. Builds after removal
must report zero custom test tasks; this is the requested state, not test coverage.

The legacy migration worktree originally at dabdc2730220b570d195fddfaa35ed8e27fb2ee9
held the same 236 files as the development inventory. All SHA256 values matched
before those local copies and their test build wiring were removed too. The three
local project worktrees now contain production source sets only. The main
workspace cleanup is committed locally as 0b621adb01867ad1878f1d641282d1a81e929169;
its unrelated Trellis/hook changes and the legacy session file remain untouched.

All build receipts, client logs and screenshots from this fix are archived in
[menu-validation-20261212](../fs-2.7-followup/menu-validation-20261212/README.md).
