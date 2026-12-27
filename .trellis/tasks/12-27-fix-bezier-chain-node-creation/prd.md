# Fix Bezier Chain Node Creation

## Goal

Make the Bezier chain curve editor support adding control nodes with a plain click and allow the node's left and right handles to continue being edited independently.

## Confirmed facts

- Bezier chain nodes are stored as time-keyed anchors with independent left and right values and slopes.
- The editor already renders and hit-tests the two handles independently.
- Empty-space node creation currently requires Ctrl+left-click.
- A plain click in empty graph space currently only clears the selected node.
- Bezier chain evaluation feeds the particle curve variable used by particle components.

## Requirements

- A plain left-click in empty graph space adds a Bezier chain node at the clicked curve-space time and value.
- Clicking an existing anchor or either handle continues to select and drag that item.
- Left and right handles remain independently editable.
- Ctrl+click removal of an eligible existing node remains available.
- Do not add test source, test fixtures, dependencies, or test tasks.

## Acceptance criteria

- [ ] Plain-clicking empty space in Bezier chain mode adds an anchor at the corresponding graph position.
- [ ] The new anchor's left and right handles can be edited independently.
- [ ] Existing anchor movement, handle movement, and Ctrl+click removal remain intact.
- [ ] Other curve types keep their existing click behavior.
- [ ] Production sources compile and API check passes.

## Out of scope

- Changing the default name or variable binding of newly added curves.
- Changing particle size expressions or the behavior of deleting a curve referenced by particle components.
- Redesigning standard Bezier interpolation.
- Adding automated test sources.
