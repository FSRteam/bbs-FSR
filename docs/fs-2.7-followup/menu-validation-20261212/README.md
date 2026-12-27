# Context-menu fixes and runtime verification

The reported menus displayed their rows but did not execute clicks: UIItems
consumed the action list's release before UISimpleContextMenu could finish its
pending action. The menu now runs its owned action after child cleanup. The
initiating-button and cancellation rules remain intact.

Live verification uncovered two further failures. Showing a hidden secondary
preview cleared its flag, then Film's normalizer immediately hid the absent slot
again; UIDockLayout now restores that slot before normalization. The menu opener
could also retain its pressed state when the new menu consumed its release;
UIClickable now retires that state when its physical/remote button is up, using
the same lost-release rule as lists. Options reopen on the first click.

MobFormRenderer's native entity ticks emitted EnderDragon and Warden ambient
sounds even though those entities were never registered in the world. Cached
model entities are now silent after NBT loading. Vanilla 1.21.1 guards dragon
flap/growl and warden heartbeat playback with isSilent(). Native animation still
ticks and real world entities/global audio are unchanged.

## Exact build and artifact

Code 28b8c47280255c2cdf84822446f201c559728ad1 passed the bundled box wrapper's
check/build/apiCheck/jar. The [receipt](final-menu-opener-status.json) and
[log](final-menu-opener.log) bind that result to the source SHA. After the user's
[test archive/removal request](../../test-archive-20261212/README.md), zero custom
test tasks execute; production compilation, packaging and API comparison pass.
No new test source, fixture or test runner was added.

BBS_FSR_beta_v0.0.11.jar: 13,129,723 bytes.
SHA256: a2a28fae0b0d232c456e32228ed53f693c846b114ded84e81f577568df435a0b.
The local copy is at /home/fsrsrc/fs27-followup-20261210/build/libs/BBS_FSR_beta_v0.0.11.jar.

## Live results

All three runs entered the saved superflat creative world FS27 Ru, operated the
real UI, saved normally and exited runClient with BUILD SUCCESSFUL. The
[runtime receipt](runtime-status.json) lists their exact commits and hashes every
log and screenshot. Earlier stages include failed attempts and the screenshots
that exposed the additional fixes; they are retained as raw evidence.

- Cursor add-clip: chooser opened; [Dolly added](menu-runtime/dolly-added.png).
- Unrelated release: [middle release kept left action pending](menu-runtime/foreign-release-held.png); left release opened the chooser.
- Film actions: [presets](menu-runtime/layout-presets-opened.png), [history](menu-runtime/history-opened.png), [move](menu-runtime/move-film-opened.png), and [insert space](opener-runtime/insert-space-opened.png) opened their panels.
- Hidden previews: [Preview 2 visible](final-runtime/preview2-visible.png), then [all secondary previews restored](opener-runtime/all-previews-restored.png); hidden entries disappear.
- Opener: [first click reopened options after a history action](opener-runtime/menu-reopened-first-click.png).
- Current-tick add: [Idle added at tick 0](opener-runtime/current-tick-idle-added.png).
- From player recording: [chooser](opener-runtime/from-recording-chooser.png) opened and [Keyframe clip](opener-runtime/from-recording-keyframe-added.png) was added.
- Mob previews: [warden](opener-runtime/warden-preview.png) and [dragon](opener-runtime/dragon-preview.png) rendered; the dragon form was added as a replay.

Box uses Mesa software rendering, Iris/Sodium and an OpenAL null backend. These
checks do not verify physical speakers, queue export execution or shaderpacks.
The first stage logged an OpenAL Stop Invalid name diagnostic at world exit;
later runs did not reproduce it. No fatal client/render exception occurred.
