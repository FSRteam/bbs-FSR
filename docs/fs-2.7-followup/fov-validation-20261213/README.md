# Film FOV handoff and editor exit rendering

The user reported that changing FOV in Film did not carry into Model blocks.
A second report showed a misplaced pause menu after Esc and a black world
when Model blocks was reopened. Both reports were reproduced in the existing
Box creative world, using the real client and UI.

## Changes and contracts

- `5bbba042`: when a loaded Film panel switches to Model blocks, copy the
  active preview's displayed camera FOV into the shared BBS FOV setting before
  restoring panel controls. Convert camera radians into setting degrees.
  Model-block world rendering and panning rays continue to use that same setting.
- `3d7f08ad`: close the menu before restoring vanilla GUI scale, skip resize
  callbacks on a retiring UIScreen, and let only an active Film lifecycle apply
  preview resolution. Detached panels are still resized by the dashboard.
- `d70006f2`: closing dashboard panels saves Film data after its lifecycle has
  stopped. Preserve that save, but skip cover capture in inactive `forceSave`
  and asynchronous `fill`. Cover capture changes export resolution before its
  delayed ownership predicate runs, so a later cancellation cannot prevent
  that initial mutation.

## Debugging findings

The first FOV reproduction used the old `28b8c472` client. Film's numeric FOV
dialog confirmed 45 degrees while the saved shared `appearance.fov` stayed 70.
The model-block camera ignored the Film lens and read that shared setting.

The resize/lifecycle change alone built successfully but still reproduced the
pause and reopen failure. Tracing the complete close callback order found the
base panel's save after Film shutdown, which requested another cover capture.
That consumer explains the incomplete earlier fix. Keep the failed screenshots
as evidence; a successful compile is separate from successful game operation.

## Validation

Use the bundled wrapper on the exact pushed source commit:

```text
./gradlew -Pneogradle.subsystems.decompiler.maxMemory=3072m check build apiCheck jar --no-daemon --no-parallel --max-workers=1 --console=plain
```

No test source, fixture, dependency or custom task was added. Archived tests
remain removed. The wrapper's `testJunit` has NO-SOURCE and executes no tests.
API signatures and version 0.0.11 remain unchanged.

The exact pushed source `d70006f23a7282e31516c9952cffbcbc18da608d`
completed `check build apiCheck jar` on Box with exit 0. The exported session
records `BUILD SUCCESSFUL in 9s`, with 33 actionable tasks, 3 executed and
30 up-to-date. [build-status.json](build-status.json) preserves the receipt
recovered from that session; [cover-build-tail-and-exit.txt](cover-build-tail-and-exit.txt)
contains its recorded log tail and exit status, rather than a newly run build.

Artifact: `BBS_FSR_beta_v0.0.11.jar`, 13,130,012 bytes.
SHA-256: `f37a438f654a4c9840ad51017909b86a3a4efaa25492967fc478196e728e366e`.
Local path: `/home/fsrsrc/fs27-followup-20261210/build/libs/BBS_FSR_beta_v0.0.11.jar`.
The continuation rechecked the local JAR's size/hash and the GitHub branch SHA.
It changed documentation only and did not rerun Gradle or call Box.

## Runtime status and session closure

The continuation was recovered from session
`01a26d14-2393-7e21-b4c7-f6fbc0ea91a6`. The user explicitly waived further
game testing. [runtime-status.json](runtime-status.json) separates earlier
observations from the unfinished final acceptance flow.

The earlier run confirmed that 45-degree Film FOV reached Model blocks.
The `3d7f08ad` resize/teardown fix still reproduced the pause-menu and reopen
failure, which led to `d70006f2`. The final source built and launched, but the
export ends during runtime inspection; it has no completed final acceptance
result. Several embedded screenshot outputs are truncated and cannot provide
complete image evidence. The 100-degree check and final close/reopen outcome
therefore remain unverified, with further testing skipped at the user's request.
The recorded environment used Iris/Sodium, Mesa software rendering and an
OpenAL null backend.

Implementation and artifact delivery are complete on
`codex/fs27-seven-commits-20261210`. PR #35 and master remain unmerged.
