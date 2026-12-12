# Complete remaining recovery archive

This supplements the earlier FS migration review archive with every file still
present in `/home/fsrsrc/fs26-migration-recovery-20261204` on 2026-12-12.
The user requested GitHub archival followed by deletion of that local directory.

`inventory.json` records all paths, modes, sizes and SHA-256 hashes, including
11 completed worktree snapshots. Identical bytes are stored once; `duplicate_of`
records the original additional paths. `archives/part-*.tar.gz` contain the unique
files. `receipt.json` records compressed hashes, progress and cleanup results.
Only status `complete` establishes a complete archive.

Download this directory with all archive parts, then run:

    python3 restore.py /path/to/this/archive /path/to/empty/restored-recovery

The restorer verifies archive and member hashes and reconstructs every original
path. Old worktree `.git` pointer files refer to the former local common Git repo;
use the recorded branch/head information when attaching worktrees elsewhere.
The main repo, the production FS26 worktree, the latest FS27 worktree and its JAR
are preserved. No branches or production source are deleted.
