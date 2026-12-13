# Dashboard and editor cleanup for FSR 0.0.12

InstaBox built `54fadfc0495281ae3cbefb71e70ef2daa8b962cc` on
`codex/fs27-editor-cleanup-20261213`. This build keeps the previous filename.
Use the [SHA-256 and size](build-status.json) to identify the new JAR.

## Dashboard and addon compatibility

The development Sandbox and standalone Graph calculator have been removed.
`BBSDashboardPanelIds.BUILT_IN` lists eight panels in taskbar order. The
[API snapshot](../../../api/bbs-api.txt) drops `BBSDashboardPanelIds.GRAPH`
and `BBSDashboardAnchors.GRAPH_CANVAS`, `GRAPH_EXPRESSION` and `GRAPH_HELP`.
An addon with an inlined Graph id can still load but has no built-in target.
For Film timeline navigation use `BBSDashboardAnchors.FILM_REPLAY_TIMELINE`.
See the [addon migration notes](../../../ADDONS.md) for affected internal APIs.

## Editor behavior

| Operation | Expected behavior |
| --- | --- |
| Rebuild replay or animation tracks | `UIKeyframeDopeSheet.setSheets` installs the list and fold state together. Expanding a parent reveals its child sections. |
| Edit replay properties | Use `FormProperties.put(TrackId, KeyframeChannel)` and `remove(TrackId)` so the value tree stays synchronized. Direct map writes bypass registration. |
| Evaluate IK | Runtime evaluation uses the model form and bone controls. The old map-based solver adapters are gone. |
| Pick a video and extend its duration | `VideoManager.getDuration(Link)` shares a background probe. The client applies a positive duration only while the panel has a context and the clip, link, offset and previous duration still match. |

## Verification

The [wrapper build](build.log) passed `check build apiCheck jar`. Both test
tasks reported `NO-SOURCE`. The downloaded JAR matched the Box SHA-256 and
passed ZIP integrity checks. All 30 retired top-level classes and their nested
classes are absent. Film retains the numeric and three-axis curve editors.
All 19 UI language files match source and Simplified Chinese covers all 2,899
English keys. In-game behavior and performance have yet to be measured.
