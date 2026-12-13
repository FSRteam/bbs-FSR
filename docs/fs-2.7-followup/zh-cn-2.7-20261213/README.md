# Supplement Chinese localization from BBS 2.7

The user supplied `bbs-2.7-1.20.1-zh_CN-20261213-052853-ef57000e.jar`
and requested its 2.7 Chinese translations be unpacked and added to FSR.
Only its UI strings and Minecraft language JSON entries were read and merged;
the JAR and its code are not added to the repository.

Translations whose English text matches the current FSR English are imported.
FSR-specific meanings remain preserved. Seven manually reviewed UI entries cover
the missing frustum-culling/duplicate strings, blur names, the incomplete search
focus description and the current Esc microphone instruction.

This fills all 160 missing UI keys and four missing structure-wand language keys,
and translates the previously English material/PBR UI. Existing Chinese strings
with matching English also receive the supplied 2.7 wording. The import manifest
records the source JAR/entry hashes and exact changed keys in
[import-status.json](import-status.json). Changed format arguments match the
current English; all 2,912 UI and 29 Minecraft English keys now have Chinese.

FSR remains `0.0.12`. Build with the existing Box wrapper `check build apiCheck
jar` on the exact pushed SHA and verify that the packaged language bytes match
the edited resources. No tests or fixtures are added, and game testing remains
waived.
