package mchorse.bbs_mod.ui.framework.elements.input.keyframes;

import mchorse.bbs_mod.ui.framework.UIContext;
import mchorse.bbs_mod.ui.framework.elements.UIElement;
import mchorse.bbs_mod.BBSSettings;
import mchorse.bbs_mod.data.types.BaseType;
import mchorse.bbs_mod.graphics.window.Window;
import mchorse.bbs_mod.l10n.L10n;
import mchorse.bbs_mod.l10n.keys.IKey;
import mchorse.bbs_mod.settings.values.IValueListener;
import mchorse.bbs_mod.ui.framework.elements.input.keyframes.graphs.IUIKeyframeGraph;
import mchorse.bbs_mod.ui.framework.elements.input.keyframes.graphs.UIKeyframeGraph;
import mchorse.bbs_mod.ui.framework.elements.input.keyframes.graphs.UIKeyframeDopeSheet;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;
import mchorse.bbs_mod.ui.framework.elements.utils.MouseGestureOwnership;
import mchorse.bbs_mod.ui.utils.DoubleClick;
import mchorse.bbs_mod.utils.colors.Colors;
import mchorse.bbs_mod.ui.utils.context.ContextMenuManager;
import mchorse.bbs_mod.ui.utils.icons.Icons;
import mchorse.bbs_mod.ui.utils.renderers.TimelineRulerRenderer;
import mchorse.bbs_mod.ui.framework.elements.input.keyframes.overlays.UIKeyframeLoopOverlay;
import mchorse.bbs_mod.ui.framework.elements.overlay.UIOverlay;
import mchorse.bbs_mod.utils.keyframes.Keyframe;
import mchorse.bbs_mod.utils.keyframes.KeyframeChannel;
import mchorse.bbs_mod.utils.keyframes.KeyframeLoop;
import mchorse.bbs_mod.utils.keyframes.KeyframeLoops;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.Map;

/** Timeline loop actions shared by all keyframe editors. */
public final class UIKeyframeLoops
{
    private final UIKeyframes view;
    private final MouseGestureOwnership ownership = new MouseGestureOwnership();
    private final DoubleClick<String> doubleClick = new DoubleClick<>(false);
    private final Map<KeyframeChannel<?>, BaseType> before = new LinkedHashMap<>();
    private KeyframeChannel<?> selectedChannel;
    private String selectedId;
    private long selectionGeneration;
    private float pressTick;
    private float originalEnd;
    private boolean resizing;

    public UIKeyframeLoops(UIKeyframes view)
    {
        this.view = view;
    }

    /** Adds loop create/remove actions to the timeline context menu. */
    public void menu(ContextMenuManager menu, UIContext context)
    {
        List<KeyframeChannel<?>> channels = new ArrayList<>();
        float start = Float.POSITIVE_INFINITY;
        float end = Float.NEGATIVE_INFINITY;

        for (UIKeyframeSheet sheet : this.view.getGraph().getSheets())
        {
            if (!sheet.selection.hasAny()) continue;
            channels.add(sheet.channel);
            for (Keyframe<?> keyframe : sheet.selection.getSelected())
            {
                start = Math.min(start, keyframe.getTick());
                end = Math.max(end, keyframe.getTick());
            }
        }

        boolean complete = true;
        for (UIKeyframeSheet sheet : this.view.getGraph().getSheets())
        {
            if (!sheet.selection.hasAny()) continue;
            for (Object entry : sheet.channel.getKeyframes())
            {
                Keyframe<?> keyframe = (Keyframe<?>) entry;
                if (keyframe.getTick() >= start && keyframe.getTick() <= end && !sheet.selection.has(keyframe)) complete = false;
            }
        }

        boolean canCreate = complete && KeyframeLoops.canCreate(channels, start, end);
        String problem = end <= start ? "selection_duration" : !complete ? "selection_range" : "selection_overlap";
        if (!channels.isEmpty())
        {
            float sourceStart = start;
            float sourceEnd = end;
            IUIKeyframeGraph graph = this.view.getGraph();
            UIElement root = this.view.getRoot();
            long generation = this.selectionGeneration;
            menu.action(Icons.REFRESH, L10n.lang("bbs.ui.keyframes.loop.create"), () ->
            {
                if (!this.ownsCreate(graph, root, generation, channels)) return;
                if (!canCreate)
                {
                    context.notify(L10n.lang("bbs.ui.keyframes.loop." + problem), Colors.BLUE);
                    return;
                }
                Map<UIKeyframeSheet, List<Keyframe>> selection = this.captureSelection(graph);
                KeyframeLoop[] created = new KeyframeLoop[1];
                long[] createdGeneration = new long[1];
                this.edit(channels, () ->
                {
                    if (!this.ownsCreate(graph, root, generation, channels)) return;
                    KeyframeLoop loop = KeyframeLoops.create(channels, sourceStart, sourceEnd);
                    if (loop == null || !this.ownsCreate(graph, root, generation, channels)) return;
                    this.selectLoop(channels.get(0), loop.id());
                    created[0] = loop;
                    createdGeneration[0] = this.selectionGeneration;
                }, true);
                KeyframeLoop loop = created[0];
                if (loop != null && this.ownsCreate(graph, root, createdGeneration[0], channels)
                    && channels.stream().allMatch(channel -> channel.getLoop(loop.id()) != null)
                    && this.hasSameSelection(graph, selection)) graph.clearSelection();
            });
        }

        IUIKeyframeGraph graph = this.view.getGraph();
        UIKeyframeSheet hovered = graph.getSheet(context.mouseY);
        if (hovered != null)
        {
            UIElement root = this.view.getRoot();
            long generation = this.selectionGeneration;
            KeyframeLoop hit = this.loopAt(context, hovered);
            if (hit != null) this.addLoopMenu(menu, graph, root, generation, hovered.channel, hit, "");

            int ordinal = 0;
            for (Object entry : hovered.channel.getLoops())
            {
                KeyframeLoop loop = (KeyframeLoop) entry;
                ordinal++;
                if (hit != null && loop.id().equals(hit.id())) continue;
                String suffix = " #" + ordinal + " [" + Float.toString(loop.start()) + ", "
                    + Float.toString(loop.sourceEnd()) + "] → " + Float.toString(loop.end());
                this.addLoopMenu(menu, graph, root, generation, hovered.channel, loop, suffix);
            }
        }
    }

    private KeyframeLoop loopAt(UIContext context, UIKeyframeSheet sheet)
    {
        if (!this.view.graphArea.isInside(context)
            || context.mouseY < this.view.area.y + IUIKeyframeGraph.TOP_MARGIN) return null;
        for (Object entry : sheet.channel.getLoops())
        {
            KeyframeLoop loop = (KeyframeLoop) entry;
            int start = this.view.toGraphX(loop.start());
            int end = this.view.toGraphX(sheet.channel.getLoopEnd(loop));
            if (context.mouseX >= start - 3 && context.mouseX <= end + 4) return loop;
        }
        return null;
    }

    private void addLoopMenu(ContextMenuManager menu, IUIKeyframeGraph graph, UIElement root,
        long generation, KeyframeChannel<?> channel, KeyframeLoop loop, String suffix)
    {
        String id = loop.id();
        IKey editLabel = L10n.lang("bbs.ui.keyframes.loop.edit");
        IKey removeLabel = L10n.lang("bbs.ui.keyframes.loop.remove");
        if (!suffix.isEmpty())
        {
            editLabel = IKey.comp(List.of(editLabel, IKey.constant(suffix)));
            removeLabel = IKey.comp(List.of(removeLabel, IKey.constant(suffix)));
        }
        menu.action(Icons.EDIT, editLabel, () ->
        {
            if (!this.ownsCreate(graph, root, generation, List.of(channel)) || channel.getLoop(id) == null) return;
            this.open(channel, id);
        });
        menu.action(Icons.REMOVE, removeLabel, () ->
        {
            if (!this.ownsCreate(graph, root, generation, List.of(channel)) || channel.getLoop(id) == null) return;
            List<KeyframeChannel<?>> members = this.members(channel, id);
            if (id.equals(this.selectedId) && members.stream().anyMatch(member -> member == this.selectedChannel))
            {
                this.selectLoop(this.selectedChannel, null);
            }
            long removalGeneration = this.selectionGeneration;
            this.edit(members, () ->
            {
                if (!this.ownsCreate(graph, root, removalGeneration, List.of(channel)) || channel.getLoop(id) == null) return;
                KeyframeLoops.remove(members, id);
            }, true);
        });
    }

    /** Keep stale menu work from replacing a later loop selection or gesture. */
    private void selectLoop(KeyframeChannel<?> channel, String id)
    {
        this.selectionGeneration = this.selectionGeneration == Long.MAX_VALUE ? 1L : this.selectionGeneration + 1L;
        this.selectedChannel = channel;
        this.selectedId = id;
    }

    private boolean ownsCreate(IUIKeyframeGraph graph, UIElement root, long generation, List<KeyframeChannel<?>> channels)
    {
        if (this.selectionGeneration != generation || this.view.getGraph() != graph || this.view.getRoot() != root
            || this.ownership.isActive() || this.view.isInteracting()) return false;
        for (KeyframeChannel<?> channel : channels)
        {
            if (graph.getSheets().stream().noneMatch(sheet -> sheet.channel == channel)) return false;
        }
        return true;
    }

    private Map<UIKeyframeSheet, List<Keyframe>> captureSelection(IUIKeyframeGraph graph)
    {
        Map<UIKeyframeSheet, List<Keyframe>> selection = new LinkedHashMap<>();
        for (UIKeyframeSheet sheet : graph.getSheets())
        {
            selection.put(sheet, new ArrayList<>(sheet.selection.getSelected()));
        }
        return selection;
    }

    private boolean hasSameSelection(IUIKeyframeGraph graph, Map<UIKeyframeSheet, List<Keyframe>> selection)
    {
        if (graph.getSheets().size() != selection.size()) return false;
        for (UIKeyframeSheet sheet : graph.getSheets())
        {
            List<Keyframe> before = selection.get(sheet);
            List<Keyframe> current = sheet.selection.getSelected();
            if (before == null || before.size() != current.size()) return false;
            for (int i = 0; i < before.size(); i++)
            {
                if (before.get(i) != current.get(i)) return false;
            }
        }
        return true;
    }

    public void open(KeyframeChannel<?> channel, String id)
    {
        if (channel == null || channel.getLoop(id) == null) return;
        this.selectLoop(channel, id);
        UIOverlay.addOverlay(this.view.getContext(), new UIKeyframeLoopOverlay(this, channel, id), 240, 164);
    }

    public void setEnd(KeyframeChannel<?> channel, String id, float end)
    {
        List<KeyframeChannel<?>> members = this.members(channel, id);
        this.edit(members, () -> KeyframeLoops.resize(members, id, end), false);
    }

    private List<KeyframeChannel<?>> members(KeyframeChannel<?> channel, String id)
    {
        List<KeyframeChannel<?>> members = KeyframeLoops.members(channel, id);

        /* Bound channels already have an owner scope; identical IDs in copied owners stay independent. */
        for (UIKeyframeSheet sheet : this.view.getGraph().getSheets())
        {
            if (channel != null && channel.getParent() == null && sheet.channel.getParent() == null
                && sheet.channel.getLoop(id) != null && members.stream().noneMatch(member -> member == sheet.channel))
            {
                members.add(sheet.channel);
            }
        }

        if (members.isEmpty() && channel != null && channel.getLoop(id) != null)
        {
            members.add(channel);
        }

        return members;
    }

    private void edit(List<KeyframeChannel<?>> channels, Runnable action, boolean discrete)
    {
        for (KeyframeChannel<?> channel : channels) channel.preNotify(discrete ? IValueListener.FLAG_UNMERGEABLE : 0);
        action.run();
        for (KeyframeChannel<?> channel : channels) channel.postNotify();
        this.view.triggerChange();
    }

    public boolean isDragging()
    {
        return !this.before.isEmpty();
    }

    private int rowY(UIKeyframeSheet sheet)
    {
        return this.view.getGraph() == this.view.getDopeSheet()
            ? this.view.getDopeSheet().getDopeSheetY(sheet) : this.view.area.y + IUIKeyframeGraph.TOP_MARGIN;
    }

    private int rowHeight(UIKeyframeSheet sheet)
    {
        return this.view.getGraph() == this.view.getDopeSheet() ? this.view.getDopeSheet().getTrackHeight(sheet) : 16;
    }

    private boolean connectsTo(UIKeyframeSheet sheet, KeyframeLoop loop, int neighborY)
    {
        if (this.view.getGraph() != this.view.getDopeSheet()) return false;
        UIKeyframeSheet neighbor = this.view.getDopeSheet().getSheet(neighborY);
        if (neighbor == null || neighbor == sheet) return false;
        KeyframeLoop other = neighbor.channel.getLoop(loop.id());

        return other != null && loop.start() == other.start() && loop.sourceEnd() == other.sourceEnd()
            && sheet.channel.getLoopEnd(loop) == neighbor.channel.getLoopEnd(other)
            && this.members(sheet.channel, loop.id()).stream().anyMatch(member -> member == neighbor.channel);
    }

    private boolean onResizeHandle(UIContext context, UIKeyframeSheet sheet, KeyframeLoop loop, int y, int height)
    {
        return context.mouseY >= y && context.mouseY < y + height
            && Math.abs(context.mouseX - this.view.toGraphX(sheet.channel.getLoopEnd(loop))) <= 5;
    }

    public boolean mouseClicked(UIContext context)
    {
        if (context.mouseButton != 0 || !this.view.graphArea.isInside(context)
            || context.mouseY < this.view.area.y + IUIKeyframeGraph.TOP_MARGIN) return false;
        IUIKeyframeGraph graph = this.view.getGraph();
        UIKeyframeSheet sheet = graph.getSheet(context.mouseY);
        if (sheet == null) return false;
        KeyframeLoop loop = this.loopAt(context, sheet);
        if (loop == null)
        {
            this.selectLoop(this.selectedChannel, null);
            return false;
        }
        int y = this.rowY(sheet);
        int height = this.rowHeight(sheet);
        boolean handle = this.onResizeHandle(context, sheet, loop, y, height);
        if (!handle && (Window.isCtrlPressed() || Window.isAltPressed() || Window.isShiftPressed())) return false;

        boolean border = context.mouseY >= y && context.mouseY < y + height
            && ((context.mouseY < y + 4 && !this.connectsTo(sheet, loop, y - 1))
                || (context.mouseY >= y + height - 3 && !this.connectsTo(sheet, loop, y + height)));
        if (!handle && !border)
        {
            if (graph.findKeyframe(context.mouseX, context.mouseY) != null)
            {
                this.selectLoop(this.selectedChannel, null);
                return false;
            }
            if (this.pickGhost(context, sheet, loop, y + height / 2)) return true;
        }

        graph.clearSelection();
        this.selectLoop(sheet.channel, loop.id());
        if (this.doubleClick.hit(loop.id()))
        {
            this.open(sheet.channel, loop.id());
            return true;
        }
        if (this.ownership.acquireToken(0) == 0L) return false;
        this.pressTick = (float) this.view.fromGraphX(context.mouseX);
        this.originalEnd = sheet.channel.getLoopEnd(loop);
        this.resizing = handle;
        try
        {
            for (KeyframeChannel<?> member : this.members(sheet.channel, loop.id()))
            {
                this.before.put(member, member.toData());
                member.preNotify(IValueListener.FLAG_UNMERGEABLE);
            }
        }
        catch (RuntimeException | Error exception)
        {
            this.ownership.cancel();
            this.before.clear();
            throw exception;
        }
        return true;
    }

    private boolean pickGhost(UIContext context, UIKeyframeSheet sheet, KeyframeLoop loop, int centerY)
    {
        float tick = (float) this.view.fromGraphX(context.mouseX);
        if (tick <= loop.sourceEnd() || tick > sheet.channel.getLoopEnd(loop)) return false;
        float local = loop.sourceTick(tick);
        for (Object entry : sheet.channel.getKeyframes())
        {
            Keyframe<?> key = (Keyframe<?>) entry;
            int y = this.view.getGraph() instanceof UIKeyframeGraph graph ? graph.toGraphY(key.getY(0)) : centerY;
            if (loop.containsSource(key.getTick()) && Math.abs(this.view.toGraphX(local) - this.view.toGraphX(key.getTick())) <= 5
                && Math.abs(context.mouseY - y) <= 5)
            {
                this.view.getGraph().clearSelection();
                sheet.selection.add(key);
                this.selectLoop(this.selectedChannel, null);
                this.view.pickKeyframe(key);
                return true;
            }
        }
        return false;
    }

    public void update(UIContext context)
    {
        if (!this.isDragging()) return;
        float delta = (float) this.view.fromGraphX(context.mouseX) - this.pressTick;
        if (this.view.isSnappingToTicks() && !Window.isAltPressed()) delta = Math.round(delta);
        List<KeyframeChannel<?>> channels = new ArrayList<>(this.before.keySet());
        final float amount = delta;
        this.edit(channels, () ->
        {
            for (Map.Entry<KeyframeChannel<?>, BaseType> entry : this.before.entrySet()) entry.getKey().fromData(entry.getValue());
            if (this.resizing)
            {
                float end = this.originalEnd + amount;
                KeyframeLoop loop = this.selectedChannel.getLoop(this.selectedId);
                if (loop != null && Window.isCtrlPressed()) end = loop.start() + Math.max(1, Math.round((end - loop.start()) / loop.period())) * loop.period();
                KeyframeLoops.resize(channels, this.selectedId, end);
            }
            else KeyframeLoops.move(channels, this.selectedId, amount);
        }, false);
    }

    public boolean mouseReleased(UIContext context)
    {
        if (!this.isDragging() || context.mouseButton != 0) return false;
        this.selectLoop(this.selectedChannel, this.selectedId);
        this.ownership.cancel();
        List<KeyframeChannel<?>> channels = new ArrayList<>(this.before.keySet());
        this.before.clear();
        for (KeyframeChannel<?> channel : channels) channel.preNotify(IValueListener.FLAG_UNMERGEABLE);
        return true;
    }

    public void cancel(UIContext context)
    {
        if (!this.isDragging() || context.mouseButton != 0) return;
        this.cancelGesture();
    }

    private void cancelGesture()
    {
        this.selectLoop(this.selectedChannel, this.selectedId);
        this.ownership.cancel();
        Map<KeyframeChannel<?>, BaseType> saved = new LinkedHashMap<>(this.before);
        this.before.clear();
        Throwable failure = null;
        for (KeyframeChannel<?> channel : saved.keySet())
        {
            failure = runCancelStep(failure, channel::preNotify);
        }
        for (Map.Entry<KeyframeChannel<?>, BaseType> entry : saved.entrySet())
        {
            failure = runCancelStep(failure, () -> entry.getKey().fromData(entry.getValue()));
        }
        for (KeyframeChannel<?> channel : saved.keySet())
        {
            failure = runCancelStep(failure, channel::postNotify);
        }
        failure = runCancelStep(failure, this.view::triggerChange);
        for (KeyframeChannel<?> channel : saved.keySet())
        {
            failure = runCancelStep(failure, () -> channel.preNotify(IValueListener.FLAG_UNMERGEABLE));
        }
        if (failure instanceof RuntimeException exception) throw exception;
        if (failure instanceof Error error) throw error;
    }

    private static Throwable runCancelStep(Throwable failure, Runnable action)
    {
        try
        {
            action.run();
        }
        catch (RuntimeException | Error exception)
        {
            if (failure == null) return exception;
            if (failure != exception) failure.addSuppressed(exception);
        }
        return failure;
    }

    /** Retire the displayed loop owners before replacing timeline sheets. */
    public void reset()
    {
        this.ownership.cancel();
        List<KeyframeChannel<?>> channels = new ArrayList<>(this.before.keySet());
        this.before.clear();
        this.selectLoop(null, null);

        /* Drag samples already post their edits; end their history scope once. */
        Throwable failure = null;
        for (KeyframeChannel<?> channel : channels)
        {
            failure = runCancelStep(failure, () -> channel.preNotify(IValueListener.FLAG_UNMERGEABLE));
        }
        if (failure instanceof RuntimeException exception) throw exception;
        if (failure instanceof Error error) throw error;
    }

    public boolean keyPressed(UIContext context)
    {
        if (this.isDragging())
        {
            if (context.isPressed(GLFW.GLFW_KEY_ESCAPE)) this.cancelGesture();
            return true;
        }
        if (this.selectedId != null && this.selectedChannel != null && this.view.area.isInside(context)
            && this.view.getGraph().getSelected() == null && context.isPressed(GLFW.GLFW_KEY_DELETE))
        {
            KeyframeChannel<?> channel = this.selectedChannel;
            String id = this.selectedId;
            List<KeyframeChannel<?>> members = this.members(channel, id);
            this.selectLoop(channel, null);
            this.edit(members, () -> KeyframeLoops.remove(members, id), true);
            return true;
        }
        return false;
    }

    public void render(UIContext context)
    {
        IUIKeyframeGraph graph = this.view.getGraph();
        UIKeyframeSheet hoveredSheet = graph.getSheet(context.mouseY);
        KeyframeLoop hoveredLoop = hoveredSheet == null ? null : this.loopAt(context, hoveredSheet);
        List<KeyframeChannel<?>> hoveredMembers = List.of();
        if (hoveredLoop != null)
        {
            int y = this.rowY(hoveredSheet);
            int height = this.rowHeight(hoveredSheet);
            if (context.mouseY >= y && context.mouseY < y + height)
            {
                hoveredMembers = this.members(hoveredSheet.channel, hoveredLoop.id());
                if (!this.isDragging() && this.onResizeHandle(context, hoveredSheet, hoveredLoop, y, height))
                {
                    context.requestCursor(GLFW.GLFW_HRESIZE_CURSOR);
                }
            }
        }
        List<KeyframeChannel<?>> selectedMembers = this.selectedId == null
            ? List.of() : this.members(this.selectedChannel, this.selectedId);
        int rulerBottom = TimelineRulerRenderer.getRulerBottom(this.view.area);
        context.batcher.clip(this.view.graphArea.x, rulerBottom, this.view.graphArea.w, this.view.graphArea.ey() - rulerBottom, context);
        for (UIKeyframeSheet sheet : graph.getSheets())
        {
            int y = this.rowY(sheet);
            int height = this.rowHeight(sheet);
            if (graph == this.view.getDopeSheet() && graph.getSheet(y + height / 2) != sheet) continue;
            if (y + height <= rulerBottom || y >= this.view.graphArea.ey()) continue;
            for (Object entry : sheet.channel.getLoops())
            {
                KeyframeLoop loop = (KeyframeLoop) entry;
                int x = this.view.toGraphX(loop.start());
                int sourceEnd = this.view.toGraphX(loop.sourceEnd());
                int end = this.view.toGraphX(sheet.channel.getLoopEnd(loop));
                if (end < this.view.graphArea.x || x > this.view.graphArea.ex()) continue;
                boolean selected = loop.id().equals(this.selectedId)
                    && selectedMembers.stream().anyMatch(member -> member == sheet.channel);
                boolean hovered = hoveredLoop != null && loop.id().equals(hoveredLoop.id())
                    && hoveredMembers.stream().anyMatch(member -> member == sheet.channel);
                int color = selected ? BBSSettings.highlightColor() : BBSSettings.primaryColor(Colors.A100);
                int outline = selected || hovered ? BBSSettings.textColor() : color;
                boolean joinsAbove = this.connectsTo(sheet, loop, y - 1);
                boolean joinsBelow = this.connectsTo(sheet, loop, y + height);
                int top = joinsAbove ? y : y + 1;
                int bottom = joinsBelow ? y + height : y + height - 1;
                context.batcher.box(x, top, end, bottom, Colors.setA(color, 0.12F));
                if (!joinsAbove) context.batcher.box(x, top, end, top + 1, outline);
                if (!joinsBelow) context.batcher.box(x, bottom - 1, end, bottom, outline);
                context.batcher.box(x, top, x + 1, bottom, outline);
                context.batcher.box(sourceEnd, joinsAbove ? top : y + 3,
                    sourceEnd + 1, joinsBelow ? bottom : y + height - 2, Colors.setA(color, 0.5F));
                context.batcher.box(end - 2, top, end + 2, bottom, outline);
                this.renderGhosts(context, sheet, loop, y + height / 2);
            }
        }
        context.batcher.unclip(context);
    }

    private void renderGhosts(UIContext context, UIKeyframeSheet sheet, KeyframeLoop loop, int rowY)
    {
        double period = loop.period();
        double firstTick = this.view.fromGraphX(this.view.graphArea.x - 6);
        double lastTick = Math.min(sheet.channel.getLoopEnd(loop), this.view.fromGraphX(this.view.graphArea.ex() + 6));
        double pixelPeriod = Math.abs(this.view.toGraphX(loop.sourceEnd()) - this.view.toGraphX(loop.start()));
        double stride = Math.max(1D, Math.ceil(8D / Math.max(0.001D, pixelPeriod)));
        context.batcher.flush();
        Matrix4f matrix = context.batcher.getContext().pose().last().pose();
        BufferBuilder builder = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        int drawn = 0;
        for (Object entry : sheet.channel.getKeyframes())
        {
            Keyframe<?> key = (Keyframe<?>) entry;
            if (!loop.containsSource(key.getTick())) continue;
            double firstPass = Math.max(1D, Math.ceil((firstTick - key.getTick()) / period));
            int y = this.view.getGraph() instanceof UIKeyframeGraph graph ? graph.toGraphY(key.getY(0)) : rowY;
            for (double pass = firstPass; drawn < 3000; pass += stride)
            {
                double tick = key.getTick() + pass * period;
                if (tick > lastTick) break;
                if (tick <= loop.sourceEnd()) continue;
                UIKeyframeDopeSheet.renderShape(key, context, builder, matrix, this.view.toGraphX(tick), y, 3, Colors.setA(sheet.color, 0.35F));
                drawn++;
            }
        }
        RenderSystem.enableBlend();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        MeshData mesh = builder.build();
        if (mesh != null) BufferUploader.drawWithShader(mesh);
    }

    public void renderStatus(UIContext context)
    {
        if (!this.isDragging()) return;
        KeyframeLoop loop = this.selectedChannel.getLoop(this.selectedId);
        if (loop == null) return;
        context.requestCursor(this.resizing ? GLFW.GLFW_HRESIZE_CURSOR : GLFW.GLFW_HAND_CURSOR);
        String label = L10n.lang("bbs.ui.keyframes.loop.status").format(
            String.format(Locale.ROOT, "%.2f", loop.end()),
            String.format(Locale.ROOT, "%.2f", loop.passes())).get();
        int width = context.batcher.getFont().getWidth(label);
        int height = context.batcher.getFont().getHeight();
        int x = Math.max(this.view.area.x + 4, Math.min(context.mouseX + 12, this.view.area.ex() - width - 4));
        int y = context.mouseY + 12;
        if (y + height + 4 > this.view.area.ey()) y = context.mouseY - height - 12;
        context.batcher.textCard(label, x, Math.max(this.view.area.y + 4, y), BBSSettings.textColor(), BBSSettings.raisedSurface());
    }
}
