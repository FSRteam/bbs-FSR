package mchorse.bbs_mod.ui.framework.elements.input.keyframes;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.lwjgl.glfw.GLFW;

import mchorse.bbs_mod.BBSSettings;
import mchorse.bbs_mod.data.types.BaseType;
import mchorse.bbs_mod.data.types.ListType;
import mchorse.bbs_mod.data.types.MapType;
import mchorse.bbs_mod.graphics.window.Window;
import mchorse.bbs_mod.l10n.keys.IKey;
import mchorse.bbs_mod.math.Operation;
import mchorse.bbs_mod.settings.values.IValueListener;
import mchorse.bbs_mod.ui.Keys;
import mchorse.bbs_mod.ui.UIKeys;
import mchorse.bbs_mod.ui.framework.UIContext;
import mchorse.bbs_mod.ui.framework.elements.UIElement;
import mchorse.bbs_mod.ui.framework.elements.utils.UITimelineCanvas;
import mchorse.bbs_mod.utils.profiler.BBSProfiler;
import mchorse.bbs_mod.ui.framework.elements.input.keyframes.graphs.IUIKeyframeGraph;
import mchorse.bbs_mod.ui.framework.elements.input.keyframes.graphs.KeyframeType;
import mchorse.bbs_mod.ui.framework.elements.input.keyframes.graphs.UIKeyframeDopeSheet;
import mchorse.bbs_mod.ui.framework.elements.input.keyframes.graphs.UIKeyframeGraph;
import mchorse.bbs_mod.ui.framework.elements.input.keyframes.graphs.UIVector3KeyframeGraph;
import mchorse.bbs_mod.ui.framework.elements.input.keyframes.overlays.UITrackStyleOverlayPanel;
import mchorse.bbs_mod.ui.framework.elements.overlay.UIOverlay;
import mchorse.bbs_mod.ui.framework.elements.utils.MouseGestureOwnership;
import mchorse.bbs_mod.ui.framework.elements.utils.UIDraggable;
import mchorse.bbs_mod.ui.utils.Area;
import mchorse.bbs_mod.ui.utils.Scroll;
import mchorse.bbs_mod.ui.utils.UIUtils;
import mchorse.bbs_mod.ui.utils.context.MenuVerb;
import mchorse.bbs_mod.ui.utils.icons.Icons;
import mchorse.bbs_mod.ui.utils.presets.UICopyPasteController;
import mchorse.bbs_mod.ui.utils.renderers.TimelineRulerRenderer;
import mchorse.bbs_mod.utils.CollectionUtils;
import mchorse.bbs_mod.utils.MathUtils;
import mchorse.bbs_mod.utils.Pair;
import mchorse.bbs_mod.utils.keyframes.Keyframe;
import mchorse.bbs_mod.utils.keyframes.KeyframeStyle;
import mchorse.bbs_mod.ui.framework.elements.input.keyframes.overlays.UIKeyframeStyleOverlayPanel;
import mchorse.bbs_mod.utils.keyframes.KeyframeChannel;
import mchorse.bbs_mod.utils.keyframes.KeyframeSegment;
import mchorse.bbs_mod.utils.keyframes.factories.IKeyframeFactory;
import mchorse.bbs_mod.utils.keyframes.factories.KeyframeFactories;
import mchorse.bbs_mod.utils.keyframes.factories.Vector3fKeyframeFactory;
import mchorse.bbs_mod.utils.presets.PresetManager;

public class UIKeyframes extends UITimelineCanvas
{
    /* Editing states */

    private int dragging = -1;
    private boolean scrubbing;
    private boolean controlFirst;
    private Pair<Keyframe, KeyframeType> draggingData;
    private final MouseGestureOwnership editingOwnership = new MouseGestureOwnership();
    private long editingGeneration;
    private boolean scaling;
    private float scalingAnchor;
    private Map<Keyframe, Float> scaleTicks = new HashMap<>();
    private boolean single;

    private boolean stacking;
    private float stackOffset;

    private float originalT;
    private Object originalV;

    private Runnable changeCallback;

    /* Fields */

    public final Area graphArea = new Area();

    private final UIKeyframeDopeSheet dopeSheet = new UIKeyframeDopeSheet(this);
    private IUIKeyframeGraph currentGraph = this.dopeSheet;


    private final Consumer<Keyframe> callback;
    private Consumer<UIContext> backgroundRender;
    private Consumer<UIContext> rulerRender;
    private Supplier<Integer> duration;

    private SheetCache cache;
    private Map<UIKeyframeSheet, List<Integer>> gestureSelection;
    private Keyframe gestureSelected;
    private boolean deferPickCallback;
    private boolean hasDeferredPick;
    private Keyframe deferredPick;

    private UICopyPasteController copyPasteController;
    private final UIKeyframeLoops loops = new UIKeyframeLoops(this);
    private final UIKeyframeMotionShift motionShift = new UIKeyframeMotionShift(this);

    private UIDraggable labelResizer;

    /** Default width of the names column when no layout setting is available. */
    public static final int LABEL_WIDTH_DEFAULT = 120;

    public UIKeyframes(Consumer<Keyframe> callback)
    {
        this.xAxis.area = this.graphArea;
        this.callback = callback;
        this.tooltip = new UIKeyframePreviewTooltip(this);

        this.labelResizer = new UIDraggable((context) ->
        {
            int w = context.mouseX - this.area.x;
            BBSSettings.editorLayoutSettings.setKeyframeLabelWidth(w);
            this.resize();
            /* Notify parents so e.g. replay editor can sync its category bar width */
            for (UIElement p = this.getParent(); p != null; p = p.getParent())
            {
                p.resize();
            }
        });
        this.labelResizer.hoverOnly().cursors(GLFW.GLFW_HRESIZE_CURSOR, GLFW.GLFW_HRESIZE_CURSOR);
        this.add(this.labelResizer);

        this.copyPasteController = new UICopyPasteController(PresetManager.KEYFRAMES, "_CopyKeyframes")
            .supplier(this::serializeKeyframes)
            .consumer((data, mouseX, mouseY) ->
            {
                double offset = this.isSnappingToTicks() ? Math.round(this.fromGraphX(mouseX)) : this.fromGraphX(mouseX);

                this.pasteKeyframes(parseKeyframes(data), (float) offset, mouseY);
            })
            .canCopy(() -> this.currentGraph.getSelected() != null)
            .labels(UIKeys.KEYFRAMES_CONTEXT_COPY, UIKeys.KEYFRAMES_CONTEXT_PASTE);

        /* Context menu items */
        this.context((menu) ->
        {
            UIContext context = this.getContext();
            int mouseX = context.mouseX;
            int mouseY = context.mouseY;
            boolean hasSelected = this.currentGraph.getSelected() != null;
            UIKeyframeSheet hovered = this.currentGraph.getSheet(mouseY);

            this.loops.menu(menu, context);
            if (this.currentGraph.getSelected() != null)
            {
                menu.action(Icons.SHAPES, UIKeys.KEYFRAMES_CONTEXT_KEYFRAME_STYLE, this::openStyleEditor);
            }

            this.copyPasteController.install(menu, context, mouseX, mouseY);
            menu.icon(MenuVerb.REMOVE, () -> this.currentGraph.removeSelected()).label(UIKeys.KEYFRAMES_CONTEXT_REMOVE).enabled(hasSelected);

            if (!this.single)
            {
                if (this.isEditing())
                {
                    menu.action(Icons.CLOSE, UIKeys.KEYFRAMES_CONTEXT_EXIT_TRACK, () -> this.editSheet(null));
                }
                else
                {
                    if (hovered != null && KeyframeFactories.isNumeric(hovered.channel.getFactory()))
                    {
                        menu.action(Icons.EDIT, UIKeys.KEYFRAMES_CONTEXT_EDIT_TRACK.format(hovered.id), () -> this.editSheet(hovered));
                    }
                }
            }

            if (hovered != null)
            {
                menu.action(Icons.BUCKET, UIKeys.KEYFRAMES_CONTEXT_TRACK_STYLE, () -> UIOverlay.addOverlay(
                    this.getContext(), new UITrackStyleOverlayPanel(hovered, this::refreshTrackStyles), 220, 160));
            }

            menu.action(Icons.SEARCH, UIKeys.KEYFRAMES_CONTEXT_ADJUST_VALUES, () -> this.adjustValues());
            menu.action(Icons.ARROW_LEFT, UIKeys.KEYFRAMES_KEYS_SELECT_LEFT, () -> this.selectAfter(mouseX, mouseY, -1));
            menu.action(Icons.ARROW_RIGHT, UIKeys.KEYFRAMES_KEYS_SELECT_RIGHT, () -> this.selectAfter(mouseX, mouseY, 1));

            menu.action(Icons.MAXIMIZE, UIKeys.KEYFRAMES_CONTEXT_MAXIMIZE, this::resetView);
            menu.action(Icons.FULLSCREEN, UIKeys.KEYFRAMES_CONTEXT_SELECT_ALL, () -> this.currentGraph.selectAll());

            if (hasSelected)
            {
                menu.action(Icons.EXCHANGE, UIKeys.KEYFRAMES_CONTEXT_FLIP, this::flipKeyframes);
                menu.action(Icons.CONVERT, UIKeys.KEYFRAMES_CONTEXT_SPREAD, this::spreadKeyframes);
                menu.action(Icons.OUTLINE_SPHERE, UIKeys.KEYFRAMES_CONTEXT_ROUND, () ->
                {
                    for (UIKeyframeSheet sheet : this.getGraph().getSheets())
                    {
                        List<Keyframe> selected = sheet.selection.getSelected();

                        if (selected.isEmpty())
                        {
                            continue;
                        }

                        sheet.channel.preNotify();

                        for (Keyframe kf : selected)
                        {
                            kf.setTick(sheet.channel.constrainKeyframeTick(kf, Math.round(kf.getTick())), false);
                        }

                        sheet.channel.postNotify();
                    }
                });
            }
        });

        /* Keys */
        IKey category = UIKeys.KEYFRAMES_KEYS_CATEGORY;
        Supplier<Boolean> canModify = () -> !this.scaling;
        Supplier<Boolean> canModifyGraph = () -> canModify.get() && this.isCursorInsideGraph();
        Supplier<Boolean> canModifyTrack = () -> canModify.get() && this.getSheetUnderCursor() != null;
        Supplier<Boolean> canNavigate = () -> canModify.get() && this.hasKeyframeNavigationContext();

        this.keys().register(Keys.KEYFRAMES_MAXIMIZE, this::resetView).inside().category(category);
        this.keys().register(Keys.KEYFRAMES_SELECT_ALL, () -> this.currentGraph.selectAll()).inside().category(category).active(canModify);
        this.keys().register(Keys.KEYFRAMES_SELECT_TRACK, this::selectAllOnTrackUnderCursor).inside().category(category).active(canModifyTrack);
        this.keys().register(Keys.KEYFRAMES_SELECT_TRACK_LEFT, () -> this.selectTrackSideUnderCursor(-1)).inside().category(category).active(canModifyTrack);
        this.keys().register(Keys.KEYFRAMES_SELECT_TRACK_RIGHT, () -> this.selectTrackSideUnderCursor(1)).inside().category(category).active(canModifyTrack);
        this.keys().register(Keys.COPY, () ->
        {
            if (this.copyPasteController.copy()) UIUtils.playClick();
        }).inside().category(category);
        this.keys().register(Keys.PASTE, () ->
        {
            UIContext context = this.getContext();

            if (this.copyPasteController.paste(context.mouseX, context.mouseY)) UIUtils.playClick();
        }).inside().category(category).active(canModify);
        this.keys().register(Keys.PRESETS, () ->
        {
            UIContext context = this.getContext();

            if (this.copyPasteController.canPreviewPresets())
            {
                this.copyPasteController.openPresets(context, context.mouseX, context.mouseY);
                UIUtils.playClick();
            }
        }).inside().category(category).active(canModify);
        this.keys().register(Keys.DELETE, () -> this.currentGraph.removeSelected()).inside().category(category).active(canModify);
        this.keys().register(Keys.KEYFRAMES_SELECT_LEFT, () ->
        {
            UIContext context = this.getContext();

            this.selectAfter(context.mouseX, context.mouseY, -1);
        }).inside().strict().category(category).active(canModifyGraph);
        this.keys().register(Keys.KEYFRAMES_SELECT_RIGHT, () ->
        {
            UIContext context = this.getContext();

            this.selectAfter(context.mouseX, context.mouseY, 1);
        }).inside().strict().category(category).active(canModifyGraph);
        this.keys().register(Keys.KEYFRAMES_SELECT_SAME, this::selectSame).category(category).active(canModify);
        this.keys().register(Keys.KEYFRAMES_SCALE_TIME, this::scaleTime).inside().category(category);
        this.keys().register(Keys.KEYFRAMES_STACK_KEYFRAMES, () -> this.stackKeyframes(false)).inside().category(category);
        this.keys().register(Keys.KEYFRAMES_SELECT_PREV, () -> this.selectNextKeyframe(-1)).inside().strict().category(category).active(canNavigate);
        this.keys().register(Keys.KEYFRAMES_SELECT_NEXT, () -> this.selectNextKeyframe(1)).inside().strict().category(category).active(canNavigate);
        this.keys().register(Keys.KEYFRAMES_SPREAD, this::spreadKeyframes).category(category);
        this.keys().register(Keys.KEYFRAMES_FLIP, this::flipKeyframes).category(category).active(canModify);
        this.keys().register(Keys.KEYFRAMES_ADJUST_VALUES, this::adjustValues).category(category);
    }

    public int getLabelWidth()
    {
        return BBSSettings.editorLayoutSettings.getKeyframeLabelWidth();
    }

    public UIKeyframes single()
    {
        this.single = true;

        return this;
    }

    private void adjustValues()
    {
        this.getContext().replaceContextMenu((menu2) ->
        {
            menu2.autoKeys();
            menu2.action(Icons.ARROW_LEFT, UIKeys.KEYFRAMES_CONTEXT_ADJUST_VALUES_LEFT, () -> this.adjustValues(false));
            menu2.action(Icons.ARROW_RIGHT, UIKeys.KEYFRAMES_CONTEXT_ADJUST_VALUES_RIGHT, () -> this.adjustValues(true));
        });
    }

    private void adjustValues(boolean last)
    {
        for (UIKeyframeSheet sheet : this.getGraph().getSheets())
        {
            List<Keyframe> selected = sheet.selection.getSelected();
            IKeyframeFactory factory = sheet.channel.getFactory();

            if (selected.size() < 2 || !KeyframeFactories.isNumeric(factory))
            {
                continue;
            }

            sheet.channel.preNotify();

            int index = last ? selected.size() - 1 : 0;
            int previous = last ? selected.size() - 2 : 1;

            Keyframe kf = selected.get(index);
            Keyframe prevKf = selected.get(previous);

            if (factory instanceof Vector3fKeyframeFactory)
            {
                org.joml.Vector3f v1 = (org.joml.Vector3f) kf.getValue();
                org.joml.Vector3f v2 = (org.joml.Vector3f) prevKf.getValue();
                org.joml.Vector3f diff = new org.joml.Vector3f(v1).sub(v2);

                selected.remove(index);

                for (Keyframe keyframe : selected)
                {
                    keyframe.setValue(new org.joml.Vector3f((org.joml.Vector3f) keyframe.getValue()).add(diff));
                }
            }
            else
            {
                double difference = factory.getY(kf.getValue()) - factory.getY(prevKf.getValue());

                selected.remove(index);

                for (Keyframe keyframe : selected)
                {
                    keyframe.setValue(factory.yToValue(factory.getY(keyframe.getValue()) + difference));
                }
            }

            sheet.channel.postNotify();
        }
    }

    public UIKeyframes changed(Runnable runnable)
    {
        this.changeCallback = runnable;

        return this;
    }

    public void triggerChange()
    {
        if (this.changeCallback != null)
        {
            this.changeCallback.run();

        }
    }

    public UIKeyframeDopeSheet getDopeSheet()
    {
        return this.dopeSheet;
    }

    private void selectAllOnTrackUnderCursor()
    {
        UIKeyframeSheet sheet = this.getSheetUnderCursor();

        if (sheet != null)
        {
            this.currentGraph.clearSelection();
            sheet.selection.all();
            this.currentGraph.pickSelected();
        }
    }

    /**
     * Like {@link #selectAllOnTrackUnderCursor()} but only keyframes on one side of the cursor time
     * (same behavior as Ctrl+, / Ctrl+. but scoped to the track under the mouse).
     */
    private void selectTrackSideUnderCursor(int direction)
    {
        UIContext context = this.getContext();
        UIKeyframeSheet sheet = this.getSheetAtGraphPosition(context.mouseX, context.mouseY);

        if (sheet != null)
        {
            float tick = (float) this.fromGraphX(context.mouseX);

            this.currentGraph.clearSelection();
            sheet.selection.after(tick, direction);
            this.currentGraph.pickSelected();
        }
    }

    protected void selectNextKeyframe(int direction)
    {
        IUIKeyframeGraph graph = this.getGraph();
        UIContext context = this.getContext();

        if (!this.graphArea.isInside(context.mouseX, context.mouseY))
        {
            return;
        }

        Keyframe selected = graph.getSelected();
        UIKeyframeSheet sheet = this.getSheetAtGraphPosition(context.mouseX, context.mouseY);
        Keyframe keyframe = resolveNavigationTarget(
            selected,
            sheet == null ? null : sheet.channel,
            (float) this.fromGraphX(context.mouseX),
            direction
        );

        if (keyframe != null)
        {
            graph.clearSelection();
            graph.selectKeyframe(keyframe);
        }
    }

    static Keyframe resolveNavigationTarget(Keyframe selected, KeyframeChannel hoveredChannel, float tick, int direction)
    {
        if (direction == 0)
        {
            return null;
        }

        if (selected == null)
        {
            if (hoveredChannel == null)
            {
                return null;
            }

            KeyframeSegment segment = hoveredChannel.find(tick);

            return segment == null ? null : (direction < 0 ? segment.a : segment.b);
        }

        if (!(selected.getParent() instanceof KeyframeChannel channel))
        {
            return null;
        }

        int existingIndex = channel.getKeyframes().indexOf(selected);

        if (existingIndex < 0 || channel.getAll().isEmpty())
        {
            return null;
        }

        int index = MathUtils.cycler(existingIndex + Integer.signum(direction), channel.getAll());

        return channel.get(index);
    }

    private void selectAfter(int mouseX, int mouseY, int direction)
    {
        if (!this.graphArea.isInside(mouseX, mouseY))
        {
            return;
        }

        float tick = (float) this.fromGraphX(mouseX);

        if (!Window.isShiftPressed())
        {
            this.currentGraph.selectAfter(tick, direction);
        }
        else
        {
            UIKeyframeSheet sheet = this.getSheetAtGraphPosition(mouseX, mouseY);

            if (sheet == null)
            {
                return;
            }

            sheet.selection.after(tick, direction);
            this.currentGraph.pickSelected();
        }
    }

    private boolean isCursorInsideGraph()
    {
        UIContext context = this.getContext();

        return this.graphArea.isInside(context.mouseX, context.mouseY);
    }

    private UIKeyframeSheet getSheetUnderCursor()
    {
        UIContext context = this.getContext();

        return this.getSheetAtGraphPosition(context.mouseX, context.mouseY);
    }

    private UIKeyframeSheet getSheetAtGraphPosition(int mouseX, int mouseY)
    {
        return this.graphArea.isInside(mouseX, mouseY) ? this.currentGraph.getSheet(mouseY) : null;
    }

    private boolean hasKeyframeNavigationContext()
    {
        UIContext context = this.getContext();
        boolean inside = this.graphArea.isInside(context.mouseX, context.mouseY);
        UIKeyframeSheet sheet = inside ? this.currentGraph.getSheet(context.mouseY) : null;

        return hasNavigationContext(
            inside,
            this.currentGraph.getSelected(),
            sheet == null ? null : sheet.channel
        );
    }

    static boolean hasNavigationContext(boolean cursorInsideGraph, Keyframe selected, KeyframeChannel hoveredChannel)
    {
        return cursorInsideGraph && (selected != null || hoveredChannel != null);
    }

    private void selectSame()
    {
        UIContext context = this.getContext();
        Pair<Keyframe, KeyframeType> keyframe = this.currentGraph.findKeyframe(context.mouseX, context.mouseY);

        if (keyframe != null)
        {
            if (!Window.isShiftPressed())
            {
                this.currentGraph.clearSelection();
            }

            for (UIKeyframeSheet sheet : this.currentGraph.getSheets())
            {
                List<Keyframe> list = sheet.channel.getList();

                for (int i = 0; i < list.size(); i++)
                {
                    Keyframe kf = list.get(i);

                    if (kf.getFactory().compare(keyframe.a.getValue(), kf.getValue()))
                    {
                        sheet.selection.add(i);
                    }
                }
            }

            this.currentGraph.pickSelected();
        }
    }

    private void scaleTime()
    {
        if (this.scaling)
        {
            this.scaling = false;

            return;
        }

        UIContext context = this.getContext();

        this.scaling = true;
        this.scaleTicks.clear();
        this.scalingAnchor = Integer.MAX_VALUE;
        this.initialX = context.mouseX;
        this.initialY = context.mouseY;

        for (UIKeyframeSheet sheet : this.currentGraph.getSheets())
        {
            for (Keyframe keyframe : sheet.selection.getSelected())
            {
                this.scaleTicks.put(keyframe, keyframe.getTick());
                this.scalingAnchor = Math.min(this.scalingAnchor, keyframe.getTick());
            }
        }
    }

    private void stackKeyframes(boolean cancel)
    {
        if (this.stacking)
        {
            this.stacking = false;

            if (!cancel)
            {
                UIContext context = this.getContext();
                List<UIKeyframeSheet> sheets = new ArrayList<>();
                float currentTick = (float) this.fromGraphX(context.mouseX);

                for (UIKeyframeSheet sheet : this.getGraph().getSheets())
                {
                    if (sheet.selection.hasAny())
                    {
                        sheets.add(sheet);
                    }
                }

                for (UIKeyframeSheet current : sheets)
                {
                    List<Keyframe> selected = current.selection.getSelected();
                    float mMin = Integer.MAX_VALUE;
                    float mMax = Integer.MIN_VALUE;

                    for (Keyframe keyframe : selected)
                    {
                        mMin = Math.min(keyframe.getTick(), mMin);
                        mMax = Math.max(keyframe.getTick(), mMax);
                    }

                    float length = mMax - mMin + this.getStackOffset();
                    int times = (int) Math.max(1, Math.ceil((currentTick - mMax) / length));
                    float x = 0;

                    current.selection.clear();

                    for (int i = 0; i < times; i++)
                    {
                        for (Keyframe keyframe : selected)
                        {
                            float tick = mMax + this.getStackOffset() + (keyframe.getTick() - mMin) + x;
                            int index = current.channel.insert(tick, keyframe.getFactory().copy(keyframe.getValue()));
                            Keyframe kf = current.channel.get(index);

                            kf.copy(keyframe);
                            kf.setTick(current.channel.getSourceTick(tick));
                            current.selection.add(index);
                        }

                        x += length;
                    }
                }
            }

            return;
        }

        this.stacking = true;
        this.stackOffset = 1;
    }

    public boolean isStacking()
    {
        return this.stacking;
    }

    public float getStackOffset()
    {
        return this.stackOffset;
    }

    private void flipKeyframes()
    {
        float min = Float.MAX_VALUE;
        float max = -Float.MAX_VALUE;

        for (UIKeyframeSheet sheet : this.getGraph().getSheets())
        {
            for (Keyframe keyframe : sheet.selection.getSelected())
            {
                min = Math.min(min, keyframe.getTick());
                max = Math.max(max, keyframe.getTick());
            }
        }

        if (min > max)
        {
            return;
        }

        float pivot = min + max;

        for (UIKeyframeSheet sheet : this.getGraph().getSheets())
        {
            if (!sheet.selection.hasAny())
            {
                continue;
            }

            sheet.channel.preNotify();

            for (Keyframe keyframe : sheet.selection.getSelected())
            {
                keyframe.setTick(sheet.channel.constrainKeyframeTick(keyframe, pivot - keyframe.getTick()), false);
            }

            sheet.channel.postNotify();
            sheet.sort();
        }

        this.getGraph().pickSelected();
    }

    private void spreadKeyframes()
    {
        for (UIKeyframeSheet sheet : this.getGraph().getSheets())
        {
            List<Keyframe> selected = sheet.selection.getSelected();

            if (selected.isEmpty())
            {
                continue;
            }

            int min = Integer.MAX_VALUE;
            int max = Integer.MIN_VALUE;

            for (Keyframe keyframe : selected)
            {
                int index = sheet.channel.getKeyframes().indexOf(keyframe);

                min = Math.min(min, index);
                max = Math.max(max, index);
            }

            Keyframe minKf = sheet.channel.get(min);
            Keyframe maxKf = sheet.channel.get(max);
            int count = max - min;
            float distance = (maxKf.getTick() - minKf.getTick()) / count;

            sheet.channel.preNotify();

            for (int i = 1; i < count; i++)
            {
                int index = i + min;
                Keyframe kf = sheet.channel.get(index);

                kf.setTick(sheet.channel.constrainKeyframeTick(kf, minKf.getTick() + i * distance));
            }

            sheet.channel.postNotify();

            sheet.selection.clear();

            for (int i = min; i <= max; i++)
            {
                sheet.selection.add(i);
            }
        }

        this.getGraph().pickSelected();
    }

    /* Sheet editing */

    public boolean isEditing()
    {
        return this.currentGraph != this.dopeSheet;
    }

    public void editSheet(UIKeyframeSheet sheet)
    {
        this.motionShift.release(false);
        if (sheet == null)
        {
            this.currentGraph = this.dopeSheet;
        }
        else
        {
            this.dopeSheet.clearSelection();
            this.dopeSheet.pickSelected();

            if (sheet.channel.getFactory() instanceof Vector3fKeyframeFactory)
            {
                this.currentGraph = new UIVector3KeyframeGraph(this, sheet);
            }
            else
            {
                this.currentGraph = new UIKeyframeGraph(this, sheet);
            }

            this.resetView();
        }

        this.resize();
    }

    /* Caching keyframes */

    public void openStyleEditor()
    {
        Keyframe selected = this.currentGraph.getSelected();
        if (selected == null) return;
        Map<UIKeyframeSheet, List<Float>> targets = new java.util.IdentityHashMap<>();
        for (UIKeyframeSheet sheet : this.currentGraph.getSheets())
        {
            List<Float> ticks = new ArrayList<>();
            for (Keyframe frame : sheet.selection.getSelected()) ticks.add(frame.getTick());
            if (!ticks.isEmpty()) targets.put(sheet, ticks);
        }
        UIOverlay.addOverlay(this.getContext(), new UIKeyframeStyleOverlayPanel(selected.getStyle(), (style) ->
        {
            boolean valid = targets.keySet().stream().allMatch(sheet -> this.currentGraph.getSheets().stream().anyMatch(current -> current == sheet));
            if (!valid || targets.isEmpty()) return;
            this.cacheKeyframes();
            targets.forEach((sheet, ticks) ->
            {
                for (Object entry : sheet.channel.getList())
                {
                    Keyframe frame = (Keyframe) entry;
                    if (ticks.contains(frame.getTick())) frame.getStyle().copy(style);
                }
            });
            this.submitKeyframes();
        }));
    }

    public void cacheKeyframes()
    {
        this.cache = new SheetCache(this.currentGraph.getSheets());
    }

    /**
     * Restore the keyframe data captured at the start of the current editing
     * gesture.  Dragging deliberately mutates channels without notifications;
     * cancellation must put those transient mutations back without creating an
     * undo entry or broadcasting a second edit.
     */
    private void restoreKeyframes()
    {
        if (this.cache == null)
        {
            return;
        }

        for (Pair<BaseType, UIKeyframeSheet> pair : this.cache.data)
        {
            UIKeyframeSheet sheet = pair.b;

            this.restoreSheetKeyframes(sheet, pair.a);
            sheet.selection.clear();

            List<Integer> selected = this.cache.selection.get(sheet);

            if (selected != null)
            {
                for (Integer index : selected)
                {
                    if (index != null && index >= 0 && index < sheet.channel.getKeyframes().size())
                    {
                        sheet.selection.add(index);
                    }
                }
            }
        }

        this.cache = null;
    }

    /**
     * Drop the edit captured by {@link #cacheKeyframes()} without recording it, for a value gesture
     * the user rejected. The data and the selection from the snapshot go back silently, so a cancel
     * adds no edit and no history entry.
     */
    public void cancelCachedKeyframes()
    {
        this.restoreKeyframes();
    }

    private void restoreSheetKeyframes(UIKeyframeSheet sheet, BaseType data)
    {
        if (data != null && data.isMap())
        {
            ListType cached = data.asMap().getList("keyframes");
            List<?> current = sheet.channel.getKeyframes();

            if (cached.size() == current.size())
            {
                /* Keep the mounted property editor bound to the same keyframe. */
                for (int i = 0; i < current.size(); i++)
                {
                    Keyframe target = (Keyframe) current.get(i);
                    Keyframe restored = new Keyframe(target.getId(), target.getFactory());

                    restored.fromData(cached.get(i));
                    target.lx_m = null;
                    target.ly_m = null;
                    target.rx_m = null;
                    target.ry_m = null;
                    target.copy(restored);
                }

                return;
            }
        }

        sheet.channel.fromData(data);
    }

    public void submitKeyframes()
    {
        this.submitKeyframes(false);
    }

    /**
     * Submit an edited timeline. {@code overwrite} is used when the edit was a move: a key dropped
     * onto an occupied tick replaces the key already there instead of the two sharing the tick.
     */
    private void submitKeyframes(boolean overwrite)
    {
        if (this.cache == null)
        {
            return;
        }

        /* Cache selection indices */
        Map<UIKeyframeSheet, Pair<List<Integer>, List<Integer>>> selection = new HashMap<>();

        for (UIKeyframeSheet sheet : this.currentGraph.getSheets())
        {
            List<Integer> last = sheet.sort(overwrite);

            selection.put(sheet, new Pair<>(last, new ArrayList<>(sheet.selection.getIndices())));
        }

        /* Apply the data in order and submit to pre-/post-handlers */
        SheetCache cache = new SheetCache(this.currentGraph.getSheets());

        for (Pair<BaseType, UIKeyframeSheet> pair : this.cache.data)
        {
            pair.b.channel.fromData(pair.a);
            pair.b.selection.clear();
            pair.b.selection.addAll(selection.get(pair.b).a);
            pair.b.channel.preNotify(IValueListener.FLAG_UNMERGEABLE);
        }

        for (Pair<BaseType, UIKeyframeSheet> pair : cache.data)
        {
            pair.b.channel.fromData(pair.a);
            pair.b.selection.clear();
            pair.b.selection.addAll(selection.get(pair.b).b);
            pair.b.channel.postNotify(IValueListener.FLAG_UNMERGEABLE);
        }

        this.cache = null;
    }

    /* Copy-pasting */

    /**
     * Parses keyframe data from the given map structure into a map of keyframes corresponding to their keys.
     *
     * @param data the map data containing keyframe information. Each key in the map represents
     *             a collection of keyframe data, where the associated value contains type and keyframe details.
     *             If null, the method returns an empty map.
     * @return a map where each key corresponds to a collection of parsed {@link PastedKeyframes}.
     *         If no keyframe data is provided or the input is null, an empty map is returned.
     */
    public static Map<String, PastedKeyframes> parseKeyframes(MapType data)
    {
        if (data == null)
        {
            return Collections.emptyMap();
        }

        Map<String, PastedKeyframes> temp = new HashMap<>();

        for (String key : data.keys())
        {
            MapType map = data.getMap(key);
            ListType list = map.getList("keyframes");
            IKeyframeFactory serializer = KeyframeFactories.FACTORIES.get(map.getString("type"));

            for (int i = 0, c = list.size(); i < c; i++)
            {
                PastedKeyframes pastedKeyframes = temp.computeIfAbsent(key, k -> new PastedKeyframes(serializer));
                Keyframe keyframe = new Keyframe("", serializer);

                keyframe.fromData(list.getMap(i));
                pastedKeyframes.keyframes.add(keyframe);
            }
        }

        return temp;
    }

    private MapType serializeKeyframes()
    {
        MapType keyframes = new MapType();

        for (UIKeyframeSheet property : this.currentGraph.getSheets())
        {
            List<Keyframe> selected = property.selection.getSelected();

            if (selected.isEmpty())
            {
                continue;
            }

            MapType data = new MapType();
            ListType list = new ListType();

            data.putString("type", CollectionUtils.getKey(KeyframeFactories.FACTORIES, property.channel.getFactory()));
            data.put("keyframes", list);

            for (Keyframe keyframe : selected)
            {
                list.add(keyframe.toData());
            }

            if (!list.isEmpty())
            {
                keyframes.put(property.id, data);
            }
        }

        return keyframes;
    }

    /**
     * Paste copied keyframes to clipboard
     */
    protected void pasteKeyframes(Map<String, PastedKeyframes> keyframes, float offset, int mouseY)
    {
        this.pasteKeyframes(keyframes, offset, mouseY, false);
    }

    protected void pasteKeyframes(Map<String, PastedKeyframes> keyframes, float offset, int mouseY, boolean keepTracks)
    {
        List<UIKeyframeSheet> sheets = this.currentGraph.getSheets();

        this.currentGraph.clearSelection();

        if (keyframes.size() == 1 && !keepTracks)
        {
            UIKeyframeSheet current = this.currentGraph.getSheet(mouseY);

            if (current == null)
            {
                current = this.currentGraph.getFirstTrackSheet();
            }

            if (current == null)
            {
                return;
            }

            this.pasteKeyframesTo(current, keyframes.get(keyframes.keySet().iterator().next()), offset);
        }
        else
        {
            float min = Float.MAX_VALUE;

            for (Map.Entry<String, PastedKeyframes> entry : keyframes.entrySet())
            {
                if (entry.getValue().keyframes.isEmpty())
                {
                    continue;
                }

                entry.getValue().keyframes.sort((a, b) -> Float.compare(a.getTick(), b.getTick()));

                min = Math.min(min, entry.getValue().keyframes.get(0).getTick());
            }

            for (Map.Entry<String, PastedKeyframes> entry : keyframes.entrySet())
            {
                float entryMin = entry.getValue().keyframes.get(0).getTick();

                for (UIKeyframeSheet property : sheets)
                {
                    if (!property.id.equals(entry.getKey()))
                    {
                        continue;
                    }

                    float d = min == Float.MAX_VALUE ? 0F : entryMin - min;

                    this.pasteKeyframesTo(property, entry.getValue(), offset + d);
                }
            }
        }

        this.currentGraph.pickSelected();
    }

    private void pasteKeyframesTo(UIKeyframeSheet sheet, PastedKeyframes pastedKeyframes, float offset)
    {
        if (sheet.channel.getFactory() != pastedKeyframes.factory)
        {
            return;
        }

        float firstX = pastedKeyframes.keyframes.get(0).getTick();
        List<Keyframe> toSelect = new ArrayList<>();

        for (Keyframe keyframe : pastedKeyframes.keyframes)
        {
            keyframe.setTick(sheet.channel.getSourceTick(keyframe.getTick() - firstX + offset));

            int index = sheet.channel.insert(keyframe.getTick(), keyframe.getValue());
            Keyframe inserted = sheet.channel.get(index);

            inserted.copy(keyframe);
            toSelect.add(inserted);
        }

        for (Keyframe select : toSelect)
        {
            sheet.selection.add(sheet.channel.getKeyframes().indexOf(select));
        }
    }

    /* Getters & setters */

    public UIKeyframes backgroundRenderer(Consumer<UIContext> backgroundRender)
    {
        this.backgroundRender = backgroundRender;

        return this;
    }

    public UIKeyframes rulerRenderer(Consumer<UIContext> rulerRender)
    {
        this.rulerRender = rulerRender;

        return this;
    }

    public UIKeyframes duration(Supplier<Integer> duration)
    {
        this.duration = duration;

        return this;
    }

    public IUIKeyframeGraph getGraph()
    {
        return this.currentGraph;
    }



    public int getDuration()
    {
        return this.duration == null ? 0 : this.duration.get();
    }

    public float getTick()
    {
        return (float) this.fromGraphX(this.getContext().mouseX);
    }

    /** Exact visible playhead time, including fractions entered with Shift while snapping. */
    public float getPlayheadTick(UIContext context)
    {
        return this.getTick();
    }

    /** Whether this timeline shows a shared playhead that keyframes can be authored against. */
    protected boolean hasCursor()
    {
        return false;
    }



    /** Mouse authoring uses the shared tick grid, with Shift temporarily bypassing it. */


    /** Zoom the time axis one step in the wheel's direction, anchored under the cursor. */




    /** Timelines without a playhead retain ordinary selection editing. */
    public Float getAutoKeyframeTick()
    {
        return null;
    }

    public boolean isSelecting()
    {
        return this.marquee != null && this.marquee.isPressed();
    }



    /** Whether the user is in the middle of any mouse interaction (dragging, selecting, navigating, scaling or stacking). */
    public boolean isInteracting()
    {
        return this.scrubbing || this.dragging >= 0 || this.isSelecting() || this.navigating || this.scaling || this.stacking
            || this.loops.isDragging() || this.motionShift.isDragging();
    }

    /* Sheet management */

    public void removeAllSheets()
    {
        this.releaseScrubbing(0, this.editingGeneration);
        this.motionShift.release(true);
        this.loops.reset();
        this.dopeSheet.removeAllSheets();
    }

    public void addSheet(UIKeyframeSheet sheet)
    {
        this.dopeSheet.addSheet(sheet);
    }

    public void refreshTrackStyles()
    {
        for (UIKeyframeSheet sheet : this.dopeSheet.getSheets())
        {
            sheet.applyStyle();
        }
    }

    /** Legacy tree entry point; the dope sheet normalizes it into section and track rows. */
    public void addElement(UIKeyframeElement element)
    {
        this.dopeSheet.addElement(element);
    }

    public void pickKeyframe(Keyframe keyframe)
    {
        this.getGraph().onCallback(keyframe);

        if (this.deferPickCallback)
        {
            this.hasDeferredPick = true;
            this.deferredPick = keyframe;
        }
        else
        {
            this.notifyKeyframePicked(keyframe);
        }
    }

    private void notifyKeyframePicked(Keyframe keyframe)
    {
        if (this.callback != null)
        {
            this.callback.accept(keyframe);
        }
    }

    private void flushDeferredPick()
    {
        boolean notify = this.hasDeferredPick;
        Keyframe keyframe = this.deferredPick;

        this.discardDeferredPick();

        if (notify)
        {
            this.notifyKeyframePicked(keyframe);
        }
    }

    private void discardDeferredPick()
    {
        this.deferPickCallback = false;
        this.hasDeferredPick = false;
        this.deferredPick = null;
    }

    /* Graphing */





    public void resetView()
    {
        this.currentGraph.resetView();
    }

    public void resetViewX()
    {
        int c = 0;
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;

        /* Find minimum and maximum */
        for (UIKeyframeSheet property : this.currentGraph.getSheets())
        {
            List keyframes = property.channel.getKeyframes();

            for (Object object : keyframes)
            {
                Keyframe frame = (Keyframe) object;

                min = Integer.min((int) frame.getTick(), min);
                max = Integer.max((int) frame.getTick(), max);
            }

            c = Math.max(c, keyframes.size());
            if (!property.channel.getLoops().isEmpty())
            {
                max = Math.max(max, (int) Math.ceil(property.channel.getLength()));
                c = Math.max(c, 2);
            }
        }

        if (c <= 1)
        {
            min = 0;
            max = this.getDuration();
        }

        if (Math.abs(max - min) > 0.01F)
        {
            this.xAxis.viewOffset(min, max, this.area.w, 30);
        }
        else
        {
            this.xAxis.set(0, 2);
        }
    }

    public Area getGrabbingArea(UIContext context)
    {
        Area area = new Area();

        area.copy(this.marquee.getArea());
        area.offset(3);

        return area;
    }

    /* User input */

    @Override
    public void resize()
    {
        /* Save horizontal view range, and restore it after resize */
        double minValue = this.xAxis.getMinValue();
        double maxValue = this.xAxis.getMaxValue();

        int labelWidth = this.getLabelWidth();
        boolean showLabelResizer = this.currentGraph == this.dopeSheet;
        this.labelResizer.setVisible(showLabelResizer);
        if (showLabelResizer)
        {
            this.labelResizer.relative(this).x(labelWidth - 3).y(0.35F).w(6).h(0.3F);
        }

        super.resize();

        if (showLabelResizer)
        {
            this.graphArea.copy(this.area);
            this.graphArea.x += labelWidth;
            this.graphArea.w -= labelWidth;
        }
        else
        {
            this.graphArea.copy(this.area);
        }

        this.currentGraph.resize();

        if (!Operation.equals(minValue, maxValue))
        {
            this.xAxis.view(minValue, maxValue);
        }
    }

    @Override
    protected boolean subMouseClicked(UIContext context)
    {
        if (this.scrubbing) return true;

        this.updateModifierOrder();

        if (!this.scaling && !this.stacking && this.motionShift.mouseClicked(context)) return true;
        if (!this.scaling && !this.stacking && this.loops.mouseClicked(context)) return true;

        if (this.area.isInside(context))
        {
            this.xAxis.stopZoom();
            this.currentGraph.stopZoom();
        }

        if (this.hasCursor() && !this.scaling && !this.stacking
            && !this.loops.isDragging() && !this.motionShift.isDragging() && context.mouseButton == 0
            && !Window.isAltPressed() && !Window.isCtrlPressed()
            && this.graphArea.isInside(context)
            && context.mouseY < TimelineRulerRenderer.getRulerBottom(this.area))
        {
            if (this.beginEditingGesture(context.mouseButton))
            {
                this.scrubbing = true;
                this.discardDeferredPick();
                this.sampleScrubbing(context, this.editingGeneration);
            }

            return true;
        }

        if (!this.scaling && !this.stacking && context.mouseButton == 0
            && this.graphArea.isInside(context) && (this.isDuplicatingAtPlayhead() || this.isCreatingAtPlayhead()))
        {
            if (this.isCreatingAtPlayhead())
            {
                this.removeOrCreateKeyframe(context);
            }
            else
            {
                this.duplicateOrSelectColumn(context);
            }

            return true;
        }

        if (this.currentGraph.mouseClicked(context))
        {
            return true;
        }

        if (this.scaling)
        {
            this.scaling = false;

            return true;
        }

        if (this.stacking)
        {
            this.stackKeyframes(context.mouseButton == 1);

            return true;
        }

        if (this.graphArea.isInside(context))
        {
            if (this.editingOwnership.isActive())
            {
                this.cancelEditingGesture(context);
            }

            this.lastX = this.initialX = context.mouseX;
            this.lastY = this.initialY = context.mouseY;

            if (Window.isCtrlPressed() && context.mouseButton == 0)
            {
                this.removeOrCreateKeyframe(context);
            }
            else if (Window.isAltPressed() && context.mouseButton == 0)
            {
                this.duplicateOrSelectColumn(context);
            }
            else if (context.mouseButton == 0)
            {
                if (this.beginEditingGesture(context.mouseButton))
                {
                    long generation = this.editingGeneration;

                    try
                    {
                        this.pickOrStartSelectingKeyframes(context);
                    }
                    catch (RuntimeException | Error exception)
                    {
                        this.rollbackEditingGesture(context.mouseButton, generation);

                        throw exception;
                    }
                }
            }
            else if (context.mouseButton == 2)
            {
                if (this.beginEditingGesture(context.mouseButton))
                {
                    this.navigating = true;
                }
            }

            return context.mouseButton != 1;
        }

        return super.subMouseClicked(context);
    }

    private boolean beginEditingGesture(int button)
    {
        long generation = this.editingOwnership.acquireToken(button);

        if (generation == 0L)
        {
            return false;
        }

        this.editingGeneration = generation;
        this.gestureSelection = null;
        this.gestureSelected = null;
        this.deferPickCallback = button == 0;
        this.hasDeferredPick = false;
        this.deferredPick = null;

        return true;
    }

    /** Sample the shared playhead without changing the graph's keyframe selection. */
    private void sampleScrubbing(UIContext context, long generation)
    {
        try
        {
            this.moveNoKeyframes(context);
        }
        catch (RuntimeException | Error exception)
        {
            this.releaseScrubbing(0, generation);
            throw exception;
        }
    }

    /** Retire only this scrub generation; a callback's replacement gesture stays owned. */
    private boolean releaseScrubbing(int button, long generation)
    {
        if (!this.scrubbing || !this.editingOwnership.release(button, generation))
        {
            return false;
        }

        this.scrubbing = false;
        this.editingGeneration = 0L;
        this.discardDeferredPick();

        return true;
    }

    private void rollbackEditingGesture(int button, long generation)
    {
        if (!this.editingOwnership.release(button, generation))
        {
            return;
        }

        this.editingGeneration = 0L;
        this.navigating = false;
        if (this.isSelecting())
        {
            this.marquee.reset();
        }
        this.dragging = -1;
        this.draggingData = null;
        this.cache = null;
        this.discardDeferredPick();
        this.restoreGestureSelection();
    }

    private void removeOrCreateKeyframe(UIContext context)
    {
        if (this.isCreatingAtPlayhead())
        {
            this.currentGraph.addKeyframeAt(this.getCreationTick(context), context.mouseY);

            return;
        }

        Pair<Keyframe, KeyframeType> keyframe = this.currentGraph.findKeyframe(context.mouseX, context.mouseY);

        if (keyframe != null)
        {
            this.currentGraph.removeKeyframe(keyframe.a);
        }
        else
        {
            this.currentGraph.addKeyframe(context.mouseX, context.mouseY);
        }
    }

    private void duplicateOrSelectColumn(UIContext context)
    {
        if (this.isDuplicatingKeyframes(context))
        {
            /* Duplicate */
            this.pasteKeyframes(this.parseKeyframes(this.serializeKeyframes()), this.getDuplicationTick(context),
                context.mouseY, this.isDuplicatingAtPlayhead());

            return;
        }

        /* Select a column */
        this.currentGraph.selectByX(context.mouseX);
    }

    /**
     * Whether the pointer context asks for a duplication rather than a column selection. Alt-click
     * used to duplicate whenever anything was selected, so a click on an existing key cloned the
     * selection instead of selecting that key's column; duplication now also needs the playhead
     * mode or empty graph space under the pointer. The hover preview asks the same question, so the
     * preview and the click cannot advertise different actions.
     */
    public boolean isDuplicatingKeyframes(UIContext context)
    {
        return this.currentGraph.getSelected() != null && !Window.isShiftPressed()
            && (this.isDuplicatingAtPlayhead() || this.currentGraph.findKeyframe(context.mouseX, context.mouseY) == null);
    }

    public boolean isDuplicatingAtPlayhead()
    {
        this.updateModifierOrder();

        return !this.controlFirst && Window.isAltPressed() && Window.isCtrlPressed() && !Window.isShiftPressed()
            && this.currentGraph.getSelected() != null;
    }

    private void updateModifierOrder()
    {
        /* Keep the first modifier's mode while both are held, even after creating a
         * key selects it. Releasing one modifier lets the remaining one choose again. */
        if (!Window.isAltPressed() || !Window.isCtrlPressed())
        {
            this.controlFirst = Window.isCtrlPressed();
        }
    }

    public boolean isCreatingAtPlayhead()
    {
        return this.hasCursor() && Window.isCtrlPressed() && Window.isAltPressed() && !this.isDuplicatingAtPlayhead();
    }

    public boolean isRemovingKeyframe()
    {
        return Window.isCtrlPressed() && !this.isDuplicatingAtPlayhead() && !this.isCreatingAtPlayhead();
    }

    public float getCreationTick(UIContext context)
    {
        return this.isCreatingAtPlayhead() ? this.getPlayheadTick(context) : this.fromGraphCursor(context.mouseX);
    }

    public float getDuplicationTick(UIContext context)
    {
        return this.isDuplicatingAtPlayhead() ? this.getPlayheadTick(context) : this.fromGraphCursor(context.mouseX);
    }

    private void pickOrStartSelectingKeyframes(UIContext context)
    {
        this.gestureSelected = this.currentGraph.getSelected();
        this.gestureSelection = this.captureGestureSelection();

        /* Picking keyframe or initiating selection */
        Pair<Keyframe, KeyframeType> pair = this.currentGraph.findKeyframe(context.mouseX, context.mouseY);
        Keyframe found = pair == null ? null : pair.a;
        Keyframe picked = found;
        boolean shift = Window.isShiftPressed();

        if (shift && found == null)
        {
            this.marquee.press(context.mouseX, context.mouseY);
        }

        if (found != null)
        {
            UIKeyframeSheet sheet = this.currentGraph.getSheet(found);

            if (!shift && !sheet.selection.has(found))
            {
                this.currentGraph.clearSelection();
            }

            sheet.selection.add(found);

            found = this.currentGraph.getSelected();

            this.pickKeyframe(found);
            this.onKeyframePicked(picked);
        }
        else if (!this.isSelecting())
        {
            this.currentGraph.clearSelection();
            this.pickKeyframe(null);
            this.moveNoKeyframes(context);
        }

        if (!this.isSelecting())
        {
            this.dragging = 0;
            this.draggingData = pair;

            if (pair != null && pair.b != KeyframeType.REGULAR)
            {
                found = pair.a;
            }

            this.cacheKeyframes();

            if (found != null)
            {
                this.originalT = found.getTick();
                this.originalV = found.getFactory().copy(found.getValue());
            }
        }
    }

    @Override
    protected boolean subMouseReleased(UIContext context)
    {
        if (this.scrubbing)
        {
            if (this.releaseScrubbing(context.mouseButton, this.editingGeneration))
            {
                this.moveNoKeyframes(context);
            }

            return true;
        }

        if (this.loops.mouseReleased(context)) return true;
        if (context.mouseButton == 0 && this.motionShift.isDragging())
        {
            this.motionShift.handleMouse(context);
            return this.motionShift.release(false);
        }

        long generation = this.editingGeneration;

        if (!this.editingOwnership.release(context.mouseButton, generation))
        {
            this.currentGraph.mouseReleased(context);

            return super.subMouseReleased(context);
        }

        boolean wasSelecting = this.isSelecting();

        if (wasSelecting)
        {
            this.marquee.update(context.mouseX, context.mouseY);
        }

        Area grabbingArea = wasSelecting ? this.getGrabbingArea(context) : null;
        boolean wasDragging = this.dragging > 0;
        Throwable failure = null;

        this.editingGeneration = 0L;
        this.navigating = false;
        if (wasSelecting)
        {
            this.marquee.reset();
        }
        this.dragging = -1;
        this.draggingData = null;
        this.gestureSelection = null;
        this.gestureSelected = null;

        failure = runEditingReleaseStep(failure, () -> this.currentGraph.mouseReleased(context));

        if (wasSelecting)
        {
            failure = runEditingReleaseStep(
                failure,
                () -> this.currentGraph.selectInArea(grabbingArea)
            );
        }

        if (wasDragging)
        {
            failure = runEditingReleaseStep(failure, () -> this.submitKeyframes(true));
            failure = runEditingReleaseStep(failure, this.currentGraph::pickSelected);
        }

        boolean handled = false;

        try
        {
            handled = super.subMouseReleased(context);
        }
        catch (RuntimeException | Error exception)
        {
            failure = appendEditingReleaseFailure(failure, exception);
        }

        failure = runEditingReleaseStep(failure, this::flushDeferredPick);

        rethrowEditingReleaseFailure(failure);

        return handled;
    }

    @Override
    protected void subMouseCanceled(UIContext context)
    {
        if (this.scrubbing)
        {
            this.releaseScrubbing(context.mouseButton, this.editingGeneration);
            super.subMouseCanceled(context);

            return;
        }

        this.loops.cancel(context);
        if (context.mouseButton == 0) this.motionShift.release(true);
        if (this.editingOwnership.isOwnedBy(context.mouseButton, this.editingGeneration))
        {
            this.cancelEditingGesture(context);
        }

        super.subMouseCanceled(context);
    }

    private void cancelEditingGesture(UIContext context)
    {
        boolean wasDragging = this.dragging > 0;

        this.editingOwnership.cancel();
        this.editingGeneration = 0L;
        this.navigating = false;
        if (this.isSelecting())
        {
            this.marquee.reset();
        }
        this.dragging = -1;
        this.draggingData = null;

        Throwable failure = null;

        if (wasDragging)
        {
            failure = runEditingReleaseStep(failure, this::restoreKeyframes);
        }
        else
        {
            this.cache = null;
        }

        failure = runEditingReleaseStep(failure, this::restoreGestureSelection);
        failure = runEditingReleaseStep(failure, () -> this.currentGraph.mouseReleased(context));
        this.discardDeferredPick();

        rethrowEditingReleaseFailure(failure);
    }

    private Map<UIKeyframeSheet, List<Integer>> captureGestureSelection()
    {
        Map<UIKeyframeSheet, List<Integer>> selection = new HashMap<>();

        for (UIKeyframeSheet sheet : this.currentGraph.getSheets())
        {
            selection.put(sheet, new ArrayList<>(sheet.selection.getIndices()));
        }

        return selection;
    }

    private void restoreGestureSelection()
    {
        Map<UIKeyframeSheet, List<Integer>> selection = this.gestureSelection;
        Keyframe selected = this.gestureSelected;

        this.gestureSelection = null;
        this.gestureSelected = null;

        if (selection == null)
        {
            return;
        }

        for (Map.Entry<UIKeyframeSheet, List<Integer>> entry : selection.entrySet())
        {
            UIKeyframeSheet sheet = entry.getKey();

            sheet.selection.clear();

            for (Integer index : entry.getValue())
            {
                if (index != null && index >= 0 && index < sheet.channel.getKeyframes().size())
                {
                    sheet.selection.add(index);
                }
            }
        }

        this.currentGraph.onCallback(selected);
    }

    private static Throwable runEditingReleaseStep(Throwable failure, Runnable step)
    {
        try
        {
            step.run();
        }
        catch (RuntimeException | Error exception)
        {
            return appendEditingReleaseFailure(failure, exception);
        }

        return failure;
    }

    private static Throwable appendEditingReleaseFailure(Throwable failure, Throwable exception)
    {
        if (failure == null)
        {
            return exception;
        }
        if (failure != exception)
        {
            failure.addSuppressed(exception);
        }

        return failure;
    }

    private static void rethrowEditingReleaseFailure(Throwable failure)
    {
        if (failure instanceof RuntimeException exception)
        {
            throw exception;
        }
        if (failure instanceof Error error)
        {
            throw error;
        }
    }

    @Override
    protected boolean subMouseScrolled(UIContext context)
    {
        if (this.scrubbing || this.motionShift.isDragging()) return true;
        if (this.area.isInside(context) && this.stacking)
        {
            this.stackOffset = (float) Math.max(0.05F, this.stackOffset + Math.copySign(Window.isShiftPressed() ? 0.05F : 1, context.mouseWheel));

            return true;
        }

        if (this.area.isInside(context) && !this.navigating && !this.scaling)
        {
            this.currentGraph.mouseScrolled(context);

            return true;
        }

        return super.subMouseScrolled(context);
    }

    @Override
    protected boolean subKeyPressed(UIContext context)
    {
        this.updateModifierOrder();
        if (this.motionShift.keyPressed(context)) return true;

        if (Window.isCtrlPressed() && (context.isPressed(GLFW.GLFW_KEY_LEFT_ALT) || context.isPressed(GLFW.GLFW_KEY_RIGHT_ALT)))
        {
            this.controlFirst = true;
        }
        else if (Window.isAltPressed() && (context.isPressed(GLFW.GLFW_KEY_LEFT_CONTROL) || context.isPressed(GLFW.GLFW_KEY_RIGHT_CONTROL)))
        {
            this.controlFirst = false;
        }

        this.xAxis.stopZoom();
        this.currentGraph.stopZoom();
        if (this.loops.keyPressed(context)) return true;

        if (this.currentGraph != this.dopeSheet && context.isPressed(GLFW.GLFW_KEY_ESCAPE) && !this.single)
        {
            this.editSheet(null);

            return true;
        }

        if ((this.scaling || this.stacking) && context.isPressed(GLFW.GLFW_KEY_ESCAPE))
        {
            /* Reset scaling */
            this.scaling = false;

            if (this.stacking)
            {
                this.stackKeyframes(true);
            }

            for (Map.Entry<Keyframe, Float> entry : this.scaleTicks.entrySet())
            {
                entry.getKey().setTick(entry.getValue(), true);
            }

            return true;
        }

        return super.subKeyPressed(context);
    }

    /* Rendering */

    @Override
    public void render(UIContext context)
    {
        this.updateModifierOrder();

        if (this.isInteracting())
        {
            this.xAxis.stopZoom();
            this.currentGraph.stopZoom();
        }
        else
        {
            this.xAxis.updateZoom();
            this.currentGraph.updateZoom();
        }

        super.render(context);

        BBSProfiler.begin(BBSProfiler.Timer.UI_TIMELINE);
        try
        {
            this.loops.update(context);
            if (!this.loops.isDragging()) this.handleMouse(context);

            context.batcher.clip(this.area, context);

            this.renderBackground(context);
            this.currentGraph.render(context);
            this.loops.render(context);
            this.motionShift.render(context);

            this.renderMarquee(context);

            this.currentGraph.postRender(context);
            this.renderOverlay(context);
            this.loops.renderStatus(context);

            context.batcher.unclip(context);

            /* Draw label resizer on top so it is not covered by the semi-transparent background */
            if (this.labelResizer.isVisible() && (this.labelResizer.area.isInside(context) || this.labelResizer.isDragging()))
            {
                Area a = this.labelResizer.area;
                Scroll.bar(context.batcher, a.x, a.y, a.ex(), a.ey());
            }
        }
        finally
        {
            BBSProfiler.end(BBSProfiler.Timer.UI_TIMELINE);
        }
    }

    protected void renderOverlay(UIContext context)
    {
        this.currentGraph.renderTopmostKeyframes(context);
    }

    public void renderRuler(UIContext context)
    {
        if (this.rulerRender != null)
        {
            this.rulerRender.accept(context);
        }
    }

    /**
     * Handle any related mouse logic during rendering
     */
    protected void handleMouse(UIContext context)
    {
        if (this.motionShift.isDragging())
        {
            this.motionShift.handleMouse(context);
            return;
        }
        if (this.scrubbing)
        {
            this.sampleScrubbing(context, this.editingGeneration);
            return;
        }

        this.currentGraph.handleMouse(context, this.lastX, this.lastY);

        int mouseX = context.mouseX;
        int mouseY = context.mouseY;
        boolean mouseHasMoved = Math.abs(mouseX - this.initialX) > 2 || Math.abs(mouseY - this.initialY) > 2;

        if (this.scaling)
        {
            float tick = (float) this.fromGraphX(context.mouseX);
            float originalTick = (float) this.fromGraphX(this.initialX);
            float ratio = (tick - this.scalingAnchor) / (originalTick - this.scalingAnchor);

            for (Map.Entry<Keyframe, Float> entry : this.scaleTicks.entrySet())
            {
                Keyframe keyframe = entry.getKey();
                float oldTick = entry.getValue();
                float newTick = this.scalingAnchor + (oldTick - this.scalingAnchor) * ratio;

                if (Window.isCtrlPressed())
                {
                    newTick = Math.round(newTick);
                }

                keyframe.setTick(((KeyframeChannel) keyframe.getParent()).constrainKeyframeTick(keyframe, newTick), true);
            }
        }
        else if (this.dragging == 0 && mouseHasMoved)
        {
            this.dragging = 1;
        }

        if (this.dragging == 1)
        {
            if (this.currentGraph.getSelected() != null)
            {
                this.currentGraph.dragKeyframes(context, this.draggingData, this.initialX, this.initialY, this.originalT, this.originalV);
            }
            else
            {
                this.moveNoKeyframes(context);
            }
        }

        this.lastX = mouseX;
        this.lastY = mouseY;
    }

    protected void moveNoKeyframes(UIContext context)
    {}

    /**
     * Called after a regular left-click picks a keyframe.  Timeline-specific
     * editors can use this to seek their shared playhead while the base editor
     * keeps its property-selection behavior unchanged.
     */
    protected void onKeyframePicked(Keyframe keyframe)
    {}

    /**
     * Render background, specifically backdrop and borders if the duration is present
     */
    protected void renderBackground(UIContext context)
    {
        this.area.render(context.batcher, BBSSettings.baseSurface());
        this.graphArea.render(context.batcher, BBSSettings.deepSurface());

        int duration = this.getDuration();

        if (duration > 0)
        {
            int leftBorder = this.toGraphX(0);

            if (leftBorder > this.graphArea.x)
            {
                int leftEx = Math.min(this.graphArea.ex(), leftBorder);

                context.batcher.box(this.graphArea.x, this.graphArea.y, leftEx, this.graphArea.y + this.graphArea.h, BBSSettings.sunkenSurface());
            }
        }

        if (this.backgroundRender != null)
        {
            if (this.currentGraph == this.dopeSheet)
            {
                context.batcher.clip(this.graphArea, context);
                this.backgroundRender.accept(context);
                context.batcher.unclip(context);
            }
            else
            {
                this.backgroundRender.accept(context);
            }
        }
    }

    /* Caching state */

    public KeyframeState cacheState()
    {
        KeyframeState state = new KeyframeState();

        state.extra.putDouble("x_min", this.xAxis.getMinValue());
        state.extra.putDouble("x_max", this.xAxis.getMaxValue());
        this.currentGraph.saveState(state.extra);

        for (UIKeyframeSheet property : this.currentGraph.getSheets())
        {
            state.selected.add(new ArrayList<>(property.selection.getIndices()));
        }

        return state;
    }

    public void applyState(KeyframeState state)
    {
        this.xAxis.view(state.extra.getDouble("x_min"), state.extra.getDouble("x_max"));
        this.currentGraph.restoreState(state.extra);

        List<UIKeyframeSheet> properties = this.currentGraph.getSheets();

        for (int i = 0; i < properties.size(); i++)
        {
            if (CollectionUtils.inRange(state.selected, i))
            {
                properties.get(i).selection.clear();
                properties.get(i).selection.addAll(state.selected.get(i));
            }
        }

        this.currentGraph.pickSelected();
    }

    public void copyViewport(UIKeyframes lastEditor)
    {
        this.getDopeSheet().setTrackHeight(lastEditor.getDopeSheet().getTrackHeight());
        this.getXAxis().copy(lastEditor.getXAxis());
        this.getDopeSheet().getYAxis().copy(lastEditor.getDopeSheet().getYAxis());
    }

    public static class PastedKeyframes
    {
        public IKeyframeFactory factory;
        public List<Keyframe> keyframes = new ArrayList<>();

        public PastedKeyframes(IKeyframeFactory factory)
        {
            this.factory = factory;
        }
    }

    private static class SheetCache
    {
        public List<Pair<BaseType, UIKeyframeSheet>> data = new ArrayList<>();
        public Map<UIKeyframeSheet, List<Integer>> selection = new HashMap<>();

        public SheetCache(Collection<UIKeyframeSheet> sheets)
        {
            for (UIKeyframeSheet sheet : sheets)
            {
                if (sheet.selection.hasAny())
                {
                    this.data.add(new Pair<>(sheet.channel.toData(), sheet));
                    this.selection.put(sheet, new ArrayList<>(sheet.selection.getIndices()));
                }
            }
        }
    }
}
