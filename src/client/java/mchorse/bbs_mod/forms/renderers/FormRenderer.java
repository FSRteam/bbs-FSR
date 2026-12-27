package mchorse.bbs_mod.forms.renderers;

import mchorse.bbs_mod.utils.profiler.BBSProfiler;
import com.mojang.blaze3d.systems.RenderSystem;
import mchorse.bbs_mod.BBSSettings;
import mchorse.bbs_mod.api.client.events.FormPoseEvents;
import mchorse.bbs_mod.client.BBSRendering;
import mchorse.bbs_mod.client.render.surface.BBSFormPreviewCapture;
import mchorse.bbs_mod.forms.FormUtilsClient;
import mchorse.bbs_mod.forms.FormTranslucentQueue;
import mchorse.bbs_mod.forms.entities.IEntity;
import mchorse.bbs_mod.forms.entities.StubEntity;
import mchorse.bbs_mod.forms.forms.BodyPart;
import mchorse.bbs_mod.forms.forms.Form;
import mchorse.bbs_mod.forms.renderers.utils.FormOverlay;
import mchorse.bbs_mod.forms.renderers.utils.MatrixCache;
import mchorse.bbs_mod.settings.values.core.ValueTransform;
import mchorse.bbs_mod.ui.framework.UIContext;
import mchorse.bbs_mod.ui.framework.elements.utils.FontRenderer;
import mchorse.bbs_mod.ui.utils.keys.KeyCodes;
import mchorse.bbs_mod.utils.MathUtils;
import mchorse.bbs_mod.utils.MatrixStackUtils;
import mchorse.bbs_mod.utils.StringUtils;
import mchorse.bbs_mod.utils.colors.Colors;
import mchorse.bbs_mod.utils.colors.Color;
import net.minecraft.client.renderer.texture.OverlayTexture;
import mchorse.bbs_mod.utils.interps.Lerps;
import mchorse.bbs_mod.utils.pose.Transform;
import com.mojang.blaze3d.shaders.Uniform;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.LightTexture;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.world.InteractionHand;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.List;
import java.util.Map;
import java.util.IdentityHashMap;
import java.util.function.Supplier;

public abstract class FormRenderer <T extends Form>
{
    private static final Vector3f UI_LIGHT_A = new Vector3f(0F, 1F, -0.2F).normalize();
    private static final Vector3f UI_LIGHT_B = new Vector3f(-0.85F, 0.85F, 1F).normalize();

    /** Partial tick a list thumbnail holds while its animation clock is frozen. */
    protected static final float UI_FROZEN_TRANSITION = 1F;

    protected T form;
    private final Transform combinedTransform = new Transform();
    private boolean matrixCaptureDeathPoseApplied;

    /* Public legacy capture extensions keep their old policy unless the renderer
     * explicitly implements the new boolean overload's body-frame contract. */
    private static final ClassValue<Boolean> BODY_MATRIX_CAPTURE_CAPABILITIES = new ClassValue<>()
    {
        @Override
        protected Boolean computeValue(Class<?> type)
        {
            try
            {
                boolean explicitBodyCapture = type.getMethod("collectMatrices", IEntity.class, Object.class,
                    Matrix4f.class, boolean.class, boolean.class, float.class, boolean.class)
                    .getDeclaringClass() != FormRenderer.class;
                boolean defaultLegacyCapture = type.getMethod("collectMatrices", IEntity.class, Object.class,
                    Matrix4f.class, boolean.class, boolean.class, float.class)
                    .getDeclaringClass() == FormRenderer.class;

                return explicitBodyCapture || defaultLegacyCapture;
            }
            catch (NoSuchMethodException | SecurityException exception)
            {
                /* Unavailable metadata keeps the existing legacy extension route. */
                return false;
            }
        }
    };
    private final Matrix4f transformMatrix = new Matrix4f();
    private boolean uiSelected;
    private StubEntity uiTickEntity;
    private long lastUITick = Long.MIN_VALUE;
    private boolean uiAnimationFrozen;
    private long lastSelectedTick = Long.MIN_VALUE;
    private long currentUITick;
    private long externalTickCount;
    private long lastExternalTickCount;
    private boolean drivingUIAnimation;
    private final Map<Object, Object> attachments = new IdentityHashMap<>();

    public FormRenderer(T form)
    {
        this.form = form;
    }

    public T getForm()
    {
        return this.form;
    }

    /** Client-thread transient state keyed by a typed {@code RenderAttachment}. */
    @SuppressWarnings("unchecked")
    public <V> V getAttachment(Object key)
    {
        return (V) this.attachments.get(key);
    }

    public void setAttachment(Object key, Object value)
    {
        if (key == null) return;
        if (value == null) this.attachments.remove(key);
        else this.attachments.put(key, value);
    }

    /** Release renderer-owned runtime resources before this form is discarded. */
    public void release()
    {}

    public List<String> getBones()
    {
        return this.getBoneHierarchy().getBoneIds();
    }

    public BoneHierarchy getBoneHierarchy()
    {
        return BoneHierarchy.EMPTY;
    }

    public final void renderUI(UIContext context, int x1, int y1, int x2, int y2)
    {
        this.renderUI(context, x1, y1, x2, y2, false);
    }

    /**
     * Render this form's list thumbnail, telling the renderer whether the form is
     * the one currently selected in that list. Only the freeze-animation exemption
     * reads the flag; every other preview passes {@code false}.
     */
    public final void renderUI(UIContext context, int x1, int y1, int x2, int y2, boolean selected)
    {
        this.renderUI(context, x1, y1, x2, y2, selected, true);
    }

    public final void renderPreview(UIContext context, int x1, int y1, int x2, int y2)
    {
        BBSProfiler.begin(BBSProfiler.Timer.UI_PREVIEWS);

        try
        {
            BBSProfiler.count(BBSProfiler.Section.UI_PREVIEW_RENDERS);

            this.renderUI(context, x1, y1, x2, y2, false, false);
        }
        finally
        {
            BBSProfiler.end(BBSProfiler.Timer.UI_PREVIEWS);
        }
    }

    private void renderUI(UIContext context, int x1, int y1, int x2, int y2, boolean selected, boolean captions)
    {
        long tick = context.getTick();

        if (selected && this.lastSelectedTick != tick)
        {
            /* This form was just selected in a list during this UI tick. Mark it so the freeze
             * check sees a consistent answer across all draw paths this tick - the preview, any
             * list thumbnails, and the parts-list thumbnail all share one renderer. */
            this.lastSelectedTick = tick;
        }

        this.uiSelected = selected;

        try
        {
            this.beginRenderUI();
            Color previousOverlay = FormOverlay.setActive(this.form.overlayColor.get());
            int previousOverlayTexture = RenderSystem.getShaderTexture(1);
            try
            {
                this.renderInUI(context, x1, y1, x2, y2);
            }
            finally
            {
                FormOverlay.restoreActive(previousOverlay);
                FormOverlay.unbind(previousOverlayTexture);
            }
            if (captions)
            {
                this.finishRenderUI(context, x1, y1, x2, y2);
            }
            else
            {
                BBSFormPreviewCapture.include(context, x1, y1, x2, y2);
            }
        }
        finally
        {
            this.uiSelected = false;
        }
    }

    /** Whether the list currently being rendered has this form selected. */
    protected final boolean isUISelected()
    {
        return this.uiSelected;
    }

    /**
     * How many animation ticks the list thumbnail owes since it was last drawn, and the
     * throwaway entity to drive them with.
     *
     * <p>List thumbnails never reach {@link Form#update(IEntity)}, so nothing advances the
     * state that ticking produces - vanilla {@code AnimationState}s never start, per-tick
     * fields (a parrot's {@code flap}, a dragon's {@code flapTime}, a guardian's tail) keep
     * their spawn values, and a model form's animator stays on one keyframe pair. Rendering
     * then re-samples that frozen state across the partial tick's 0..1 sweep every frame,
     * which is the twitch this pacing fixes.</p>
     *
     * <p>Paced by {@link UIContext#getTick()}, never by the render call: a thumbnail redraws
     * at 3-12x the tick rate, so per-frame stepping would run animations that much too fast
     * and tie their speed to the framerate. Mirrors {@code UIModelRenderer#updateLogic},
     * down to its ten-tick catch-up ceiling for when the screen falls behind.</p>
     *
     * <p>Renderers are cached on the form and therefore shared, so one form can be drawn
     * several times in a frame - a picker cell, the editor's parts list, the 3D preview - and
     * each of those draws calls this. The clock is therefore resolved once per UI tick: the
     * first caller of a tick decides how far to advance and whether the form is frozen, and
     * every later caller in that same tick gets {@code 0} and reads the same frozen flag.
     * Without that, whichever draw happened to run first would consume the tick and the others
     * would stutter, and a thumbnail drawn as unselected could freeze a form that another list
     * is drawing as selected.</p>
     *
     * <p>Ticks already spent by {@link Form#update(IEntity)} (the 3D preview, a world entity)
     * are subtracted, so the two paths cannot compound into a double-speed animation.</p>
     *
     * @return ticks to advance, {@code 0} when the clock is frozen, already resolved this
     *         tick, or fully accounted for by another path
     */
    protected final int pollUIAnimationTicks(UIContext context)
    {
        long tick = context.getTick();

        if (this.lastUITick == tick)
        {
            /* Already resolved for this tick by an earlier draw of the same form. */
            return 0;
        }

        long externallyTicked = Math.max(0L, this.externalTickCount - this.lastExternalTickCount);

        /* Settle the external count on every resolved tick, not only on the ones that advance:
         * a form that skipped a tick (frozen, offscreen, first draw) would otherwise bank the
         * preview's ticks and sit still for that many ticks once it resumes. */
        this.lastExternalTickCount = this.externalTickCount;
        this.currentUITick = tick;
        this.uiAnimationFrozen = !this.shouldAdvanceUIAnimation();

        if (this.lastUITick == Long.MIN_VALUE)
        {
            /* First draw only aligns the clock - catching up from Long.MIN_VALUE would
             * otherwise burn the whole ten-tick ceiling on a form nobody has seen yet. */
            this.lastUITick = tick;

            return 0;
        }

        long elapsed = Math.min(tick - this.lastUITick, 10L);

        this.lastUITick = tick;

        if (elapsed <= 0L || this.uiAnimationFrozen)
        {
            return 0;
        }

        return (int) Math.max(0L, elapsed - externallyTicked);
    }

    /**
     * Record that something outside the thumbnail path advanced this renderer, so
     * {@link #pollUIAnimationTicks(UIContext)} does not spend that tick a second time.
     * Subclasses implementing {@code ITickable} call this from their {@code tick} method.
     */
    protected final void recordExternalTick()
    {
        if (!this.drivingUIAnimation)
        {
            this.externalTickCount += 1;
        }
    }

    /**
     * Run {@code ticks} animation ticks that this thumbnail owes, without counting them as
     * external ticks - they are the budget {@link #pollUIAnimationTicks(UIContext)} just
     * handed out.
     */
    protected final void driveUIAnimation(int ticks, Runnable step)
    {
        if (ticks <= 0)
        {
            return;
        }

        this.drivingUIAnimation = true;

        try
        {
            for (int i = 0; i < ticks; i++)
            {
                step.run();
            }
        }
        finally
        {
            this.drivingUIAnimation = false;
        }
    }

    /**
     * Source entity for the ticks {@link #pollUIAnimationTicks(UIContext)} hands out.
     *
     * <p>Built on first use rather than with the renderer: {@link StubEntity}'s no-argument
     * constructor reads {@code ItemStack.EMPTY}, which pulls in the vanilla registries, and
     * renderers are constructed in headless tests that never bootstrap them.</p>
     */
    protected final StubEntity getUITickEntity()
    {
        if (this.uiTickEntity == null)
        {
            this.uiTickEntity = new StubEntity();
        }

        return this.uiTickEntity;
    }

    /**
     * Whether the freeze setting is currently holding this thumbnail still. Callers must
     * also pin the partial tick they render with: a stopped clock is not a still pose while
     * {@code ageInTicks} keeps sweeping {@code tickCount..tickCount + 1} each frame.
     */
    protected final boolean isUIAnimationFrozen()
    {
        return this.uiAnimationFrozen;
    }

    /**
     * Whether any list drew this form as its selection recently.
     *
     * <p>Reads one tick back as well as the current one: the clock is resolved by the first
     * draw of a tick, which may well be a list that does not own the selection (the entity
     * selector's row list draws before the picker's grid). Accepting the previous tick lets
     * that ordering settle without the form flickering between frozen and running.</p>
     */
    protected final boolean isRecentlySelected()
    {
        if (this.lastSelectedTick == Long.MIN_VALUE)
        {
            /* Never selected. Subtracting the sentinel here would overflow into a negative
             * difference and read as "just selected". */
            return false;
        }

        return this.currentUITick - this.lastSelectedTick <= 1L;
    }

    /**
     * Whether this form's thumbnail clock may run. Frozen lists exempt the form the user
     * selected; subclasses extend this with their own pause state.
     */
    protected boolean shouldAdvanceUIAnimation()
    {
        if (!BBSSettings.freezeFormAnimations.get())
        {
            return true;
        }

        return this.isRecentlySelected();
    }

    protected final void beginRenderUI()
    {
        /* Match BBSFS' form-list lighting instead of inheriting whichever
         * diffuse-light state the previously rendered UI element left behind. */
        RenderSystem.setupLevelDiffuseLighting(UI_LIGHT_A, UI_LIGHT_B);
    }

    protected final void finishRenderUI(UIContext context, int x1, int y1, int x2, int y2)
    {
        BBSFormPreviewCapture.include(context, x1, y1, x2, y2);

        FontRenderer font = context.batcher.getFont();
        String name = this.form.name.get();

        if (!name.isEmpty())
        {
            name = font.limitToWidth(name, x2 - x1 - 3);

            int w = font.getWidth(name);

            context.batcher.textCard(name, (x2 + x1 - w) / 2, y1 + 6, BBSSettings.textColor(), (BBSSettings.activeColor() & Colors.RGB) | Colors.A50);
        }

        int keybind = this.form.hotkey.get();

        if (keybind > 0)
        {
            name = KeyCodes.getName(keybind);
            name = font.limitToWidth(name, x2 - x1 - 3);

            int w = font.getWidth(name);

            context.batcher.textCard(name, (x2 + x1 - w) / 2, y2 - 6 - font.getHeight(), BBSSettings.textColor(), Colors.A50);
        }
    }

    protected abstract void renderInUI(UIContext context, int x1, int y1, int x2, int y2);

    public boolean renderArm(PoseStack matrices, int light, AbstractClientPlayer player, InteractionHand hand)
    {
        return false;
    }

    public final void render(FormRenderingContext context)
    {
        BBSProfiler.count(BBSProfiler.Section.FORM_RENDER);

        /* World draws may start the frame queue lazily. An isolated form-editor
         * preview opens and flushes its own queue while its camera is active. */
        if (context.canDeferWorldTranslucency() && !FormTranslucentQueue.isPreviewActive())
        {
            FormTranslucentQueue.ensureStarted();
        }

        if (!this.form.shaderShadow.get() && BBSRendering.isIrisShadowPass())
        {
            return;
        }

        int light = context.light;
        PoseStack world = context.world;
        boolean queueWasActive = false;
        boolean queueSuspended = false;
        boolean stackPushed = false;
        boolean worldPushed = false;
        boolean statesApplied = false;

        try
        {
            /* Unscoped previews and picking never capture a pending queue.
             * Explicit form-editor previews use only their isolated queue. */
            if (!context.canDeferWorldTranslucency())
            {
                queueWasActive = FormTranslucentQueue.suspend();
                queueSuspended = true;
            }

            statesApplied = true;
            this.form.applyStates(context.transition);

            if (!this.form.visible.get() || (context.isPicking() && !this.form.pickable.get()))
            {
                return;
            }

            boolean isPicking = context.stencilMap != null;

            context.stack.pushPose();
            stackPushed = true;

            if (world != null)
            {
                world.pushPose();
                worldPushed = true;
            }

            this.applyTransforms(context.stack, false, context.getTransition());

            if (world != null)
            {
                this.applyTransforms(world, false, context.getTransition());
            }

            float lf = 1F - MathUtils.clamp(this.form.lighting.get(), 0F, 1F);
            int u = context.light & '\uffff';
            int v = context.light >> 16 & '\uffff';

            u = (int) Lerps.lerp(u, LightTexture.FULL_BRIGHT, lf);
            context.light = u | v << 16;

            Color previousOverlay = FormOverlay.setActive(!isPicking && context.overlay == OverlayTexture.NO_OVERLAY
                ? this.form.overlayColor.get() : null);
            int previousOverlayTexture = RenderSystem.getShaderTexture(1);
            try
            {
                this.render3D(context);
            }
            finally
            {
                FormOverlay.restoreActive(previousOverlay);
                FormOverlay.unbind(previousOverlayTexture);
            }

            if (isPicking)
            {
                this.updateStencilMap(context);
            }

            this.renderBodyParts(context);
        }
        finally
        {
            try
            {
                if (stackPushed)
                {
                    context.stack.popPose();
                }
            }
            finally
            {
                try
                {
                    if (worldPushed)
                    {
                        world.popPose();
                    }
                }
                finally
                {
                    context.light = light;
                    if (queueSuspended)
                    {
                        FormTranslucentQueue.restore(queueWasActive);
                    }

                    if (statesApplied)
                    {
                        this.form.unapplyStates();
                    }
                }
            }
        }
    }

    protected void applyTransforms(PoseStack stack, boolean origin, float transition)
    {
        Transform transform = this.createEvaluatedTransform(this.combinedTransform, transition);

        if (origin)
        {
            stack.translate(transform.translate.x, transform.translate.y, transform.translate.z);
        }
        else
        {
            MatrixStackUtils.applyTransform(stack, transform);
        }
    }

    protected void applyTransforms(Matrix4f matrix, float transition)
    {
        matrix.mul(this.createEvaluatedTransform(this.combinedTransform, transition).setupMatrix(this.transformMatrix.identity()));
    }

    public Transform createTransform()
    {
        return this.setupTransform(new Transform());
    }

    /**
     * Saved animation plus overlays and external pose contributions, written into a caller-owned
     * transform: the render and matrix-walk paths pass their own scratch ({@link #combinedTransform})
     * rather than allocating one per call. The evaluation itself is the same one the form is drawn
     * with, so a listener that edits it moves what the eye sees and whatever attaches to it.
     *
     * <p>Deliberately not folded into {@link #createTransform()}: callers that only need the saved
     * animation (the particle form's quad placement) must not pick up external contributions.</p>
     */
    public Transform createEvaluatedTransform(float transition)
    {
        return this.createEvaluatedTransform(new Transform(), transition);
    }

    protected Transform createEvaluatedTransform(Transform transform, float transition)
    {
        this.setupTransform(transform);
        FormPoseEvents.TRANSFORM.invoker().apply(this.form, transform, transition);

        return transform;
    }

    protected Transform setupTransform(Transform transform)
    {
        this.form.syncOverlayTracks();
        transform.copy(this.form.transform.get());
        this.applyTransform(transform, this.form.transformOverlay.get());

        for (ValueTransform t : this.form.additionalTransforms)
        {
            this.applyTransform(transform, t.get());
        }

        return transform;
    }

    private void applyTransform(Transform transform, Transform overlay)
    {
        transform.translate.add(overlay.translate);
        transform.scale.add(overlay.scale).sub(1, 1, 1);
        transform.addRotation(overlay);
    }

    /**
     * Form-local displacement of the form's origin from its rest pose this frame, used to drag the
     * entity's shadow under the form's perceived position. The base form simply reports its own
     * transform's translation (so transform keyframes shift the shadow); subclasses can override to
     * add their own motion (e.g. {@link ModelFormRenderer} folds in anchor-bone root motion). The
     * caller maps the result to world axes with the render target.
     */
    public Vector3f getShadowDisplacement(IEntity entity, float transition)
    {
        PoseStack stack = new PoseStack();

        stack.pushPose();
        this.applyTransforms(stack, false, transition);

        Vector3f displacement = stack.last().pose().getTranslation(new Vector3f());

        stack.popPose();

        return displacement;
    }

    public Vector3f getShadowDisplacement(IEntity entity, Object simulationOwner, Matrix4f semanticBase, boolean allowWorldTargetOverrides, boolean allowWorldCollisions, float transition)
    {
        return this.getShadowDisplacement(entity, transition);
    }

    protected Supplier<ShaderInstance> getShader(FormRenderingContext context, Supplier<ShaderInstance> normal, Supplier<ShaderInstance> picking)
    {
        if (context.isPicking())
        {
            this.setupTarget(context, picking.get());

            return picking;
        }

        return normal;
    }

    protected void setupTarget(FormRenderingContext context, ShaderInstance program)
    {
        Uniform target = program.getUniform("Target");

        if (target != null)
        {
            int pickingIndex = context.getPickingIndex();

            target.set(pickingIndex);
        }
    }

    protected void updateStencilMap(FormRenderingContext context)
    {
        context.stencilMap.addPicking(this.form);
    }

    protected void render3D(FormRenderingContext context)
    {}

    public void renderBodyParts(FormRenderingContext context)
    {
        for (BodyPart part : this.form.parts.getAllTyped())
        {
            this.renderBodyPart(part, context);
        }
    }

    protected void renderBodyPart(BodyPart part, FormRenderingContext context)
    {
        IEntity oldEntity = context.entity;
        Object oldSimulationOwner = context.simulationOwner;
        PoseStack world = context.world;
        boolean stackPushed = false;
        boolean worldPushed = false;

        try
        {
            context.entity = part.getRenderEntity(oldEntity);

            /* Entity selection controls animation/world inputs, not history ownership.
             * Keep the caller's placement owner so rendering this same nested form in
             * a world entity and in an editor preview cannot share Verlet/IK history.
             * The nested form has its own renderer, so it remains isolated from the
             * parent even when both deliberately use the same placement owner. */

            if (part.getForm() != null)
            {
                context.stack.pushPose();
                stackPushed = true;

                if (world != null)
                {
                    world.pushPose();
                    worldPushed = true;
                }

                MatrixStackUtils.applyTransform(context.stack, part.transform.get());

                if (world != null)
                {
                    MatrixStackUtils.applyTransform(world, part.transform.get());
                }

                FormUtilsClient.render(part.getForm(), context);
            }
        }
        finally
        {
            try
            {
                if (stackPushed)
                {
                    context.stack.popPose();
                }
            }
            finally
            {
                try
                {
                    if (worldPushed)
                    {
                        world.popPose();
                    }
                }
                finally
                {
                    context.entity = oldEntity;
                    context.simulationOwner = oldSimulationOwner;
                }
            }
        }
    }

    public MatrixCache collectMatrices(IEntity entity, float transition)
    {
        BBSProfiler.count(BBSProfiler.Section.COLLECT_MATRICES);
        MatrixCache map = new MatrixCache();
        PoseStack stack = new PoseStack();

        this.collectMatrices(entity, stack, map, "", transition);

        return map;
    }

    /**
     * Collect matrices for a concrete simulation placement. Film anchors use
     * this path so procedural bones are sampled with the same owner, absolute
     * semantic base and world-input policy as the form that is rendered.
     */
    public MatrixCache collectMatrices(IEntity entity, Object simulationOwner, Matrix4f semanticBase, boolean allowWorldTargetOverrides, boolean allowWorldCollisions, float transition)
    {
        BBSProfiler.count(BBSProfiler.Section.COLLECT_MATRICES);

        MatrixCache map = new MatrixCache();
        PoseStack stack = new PoseStack();

        this.collectMatrices(entity, simulationOwner, semanticBase, allowWorldTargetOverrides, allowWorldCollisions, stack, map, "", transition);

        return map;
    }

    /**
     * Whether this renderer implements body-normalized matrix capture. Built-in captures do;
     * a renderer overriding only the legacy public overload keeps its existing policy.
     * Overriding the boolean overload explicitly opts in: true must return matrices without
     * the host's death roll, including suppression of a native Mob death driver, while false
     * must preserve legacy capture. This does not certify arbitrary addon implementations.
     */
    public final boolean supportsBodyMatrixCapture()
    {
        return BODY_MATRIX_CAPTURE_CAPABILITIES.get(this.getClass());
    }

    /** Collect in the declared body frame without changing the semantic solver base. */
    public MatrixCache collectMatrices(IEntity entity, Object simulationOwner, Matrix4f semanticBase, boolean allowWorldTargetOverrides, boolean allowWorldCollisions, float transition, boolean deathPoseApplied)
    {
        if (!deathPoseApplied || !this.supportsBodyMatrixCapture())
        {
            /* Existing public overrides keep their legacy policy; an explicit nested
             * legacy request must not inherit its caller's hosted presentation flag. */
            boolean previousDeathPoseApplied = this.matrixCaptureDeathPoseApplied;
            this.matrixCaptureDeathPoseApplied = false;

            try
            {
                return this.collectMatrices(entity, simulationOwner, semanticBase, allowWorldTargetOverrides,
                    allowWorldCollisions, transition);
            }
            finally
            {
                this.matrixCaptureDeathPoseApplied = previousDeathPoseApplied;
            }
        }

        BBSProfiler.count(BBSProfiler.Section.COLLECT_MATRICES);

        MatrixCache map = new MatrixCache();
        PoseStack stack = new PoseStack();

        this.collectMatrices(entity, simulationOwner, semanticBase, allowWorldTargetOverrides, allowWorldCollisions, stack, map, "", transition, deathPoseApplied);

        return map;
    }

    public void collectMatrices(IEntity entity, PoseStack stack, MatrixCache matrices, String prefix, float transition)
    {
        this.collectMatrices(entity, null, null, false, false, stack, matrices, prefix, transition);
    }

    public final void collectMatrices(IEntity entity, Object simulationOwner, Matrix4f semanticBase, boolean allowWorldTargetOverrides, boolean allowWorldCollisions, PoseStack stack, MatrixCache matrices, String prefix, float transition)
    {
        this.collectMatrices(entity, simulationOwner, semanticBase, allowWorldTargetOverrides,
            allowWorldCollisions, stack, matrices, prefix, transition, false);
    }

    /** Recursive capture preserves the existing protected virtual hook and restores on reentry. */
    public final void collectMatrices(IEntity entity, Object simulationOwner, Matrix4f semanticBase, boolean allowWorldTargetOverrides, boolean allowWorldCollisions, PoseStack stack, MatrixCache matrices, String prefix, float transition, boolean deathPoseApplied)
    {
        boolean previousDeathPoseApplied = this.matrixCaptureDeathPoseApplied;
        this.matrixCaptureDeathPoseApplied = deathPoseApplied;

        try
        {
            /* Every matrix walk funnels through here, and the stack is still the untouched parent frame
             * at this point - the form's own transform goes on inside. One capture per renderer per
             * prefix, which is what a listener keying on the path expects. */
            FormPoseEvents.PARENT_FRAME.invoker().capture(this.form, entity, stack.last().pose(), prefix, transition);

            boolean statesApplied = false;

            try
            {
                statesApplied = true;
                this.form.applyStates(transition);
                this.collectMatricesWithAppliedStates(entity, simulationOwner, semanticBase, allowWorldTargetOverrides, allowWorldCollisions, stack, matrices, prefix, transition);
            }
            finally
            {
                if (statesApplied)
                {
                    this.form.unapplyStates();
                }
            }
        }
        finally
        {
            this.matrixCaptureDeathPoseApplied = previousDeathPoseApplied;
        }
    }

    /** Only matrix capture reads this scoped presentation flag; simulation inputs stay logical. */
    protected final boolean isMatrixCaptureDeathPoseApplied()
    {
        return this.matrixCaptureDeathPoseApplied;
    }

    protected void collectMatricesWithAppliedStates(IEntity entity, Object simulationOwner, Matrix4f semanticBase, boolean allowWorldTargetOverrides, boolean allowWorldCollisions, PoseStack stack, MatrixCache matrices, String prefix, float transition)
    {
        Matrix4f mm = new Matrix4f();
        Matrix4f oo = new Matrix4f();

        stack.pushPose();
        try
        {
            this.applyTransforms(stack, true, transition);
            oo.set(stack.last().pose());
        }
        finally
        {
            stack.popPose();
        }

        stack.pushPose();
        try
        {
            this.applyTransforms(stack, false, transition);
            mm.set(stack.last().pose());

            matrices.put(prefix, mm, oo);

            Matrix4f formSemanticBase = null;

            if (semanticBase != null)
            {
                formSemanticBase = new Matrix4f(semanticBase);
                this.applyTransforms(formSemanticBase, transition);
            }

            for (BodyPart part : this.form.parts.getAllTyped())
            {
                Form form = part.getForm();

                if (form != null)
                {
                    stack.pushPose();
                    try
                    {
                        MatrixStackUtils.applyTransform(stack, part.transform.get());

                        Matrix4f childSemanticBase = formSemanticBase == null
                            ? null
                            : new Matrix4f(formSemanticBase).mul(part.transform.get().setupMatrix(new Matrix4f()));
                        IEntity childEntity = part.useTarget.get() ? entity : part.getEntity();

                        FormUtilsClient.getRenderer(form).collectMatrices(
                            childEntity,
                            simulationOwner,
                            childSemanticBase,
                            allowWorldTargetOverrides,
                            allowWorldCollisions,
                            stack,
                            matrices,
                            StringUtils.combinePaths(prefix, part.getId()),
                            transition,
                            this.isMatrixCaptureDeathPoseApplied()
                        );
                    }
                    finally
                    {
                        stack.popPose();
                    }
                }
            }
        }
        finally
        {
            stack.popPose();
        }
    }
}
