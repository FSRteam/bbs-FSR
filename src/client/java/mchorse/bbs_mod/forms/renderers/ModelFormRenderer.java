package mchorse.bbs_mod.forms.renderers;

import mchorse.bbs_mod.utils.profiler.BBSProfiler;
import com.mojang.blaze3d.systems.RenderSystem;
import mchorse.bbs_mod.BBSModClient;
import mchorse.bbs_mod.BBSSettings;
import mchorse.bbs_mod.api.client.events.FormPoseEvents;
import mchorse.bbs_mod.bobj.BOBJBone;
import mchorse.bbs_mod.client.BBSRendering;
import mchorse.bbs_mod.client.BBSShaders;
import mchorse.bbs_mod.client.renderer.entity.ActorEntityRenderer;
import mchorse.bbs_mod.client.renderer.ItemPredicateDonor;
import mchorse.bbs_mod.client.renderer.ThirdPersonItemUse;
import mchorse.bbs_mod.cubic.animation.ItemUsePose;
import mchorse.bbs_mod.cubic.ModelInstance;
import mchorse.bbs_mod.cubic.animation.ActionsConfig;
import mchorse.bbs_mod.cubic.animation.Animator;
import mchorse.bbs_mod.cubic.animation.IAnimator;
import mchorse.bbs_mod.cubic.animation.ProceduralAnimator;
import mchorse.bbs_mod.cubic.constraints.ModelConstraintsRuntime;
import mchorse.bbs_mod.cubic.data.model.ModelGroup;
import mchorse.bbs_mod.cubic.ik.ModelIKDebug;
import mchorse.bbs_mod.cubic.ik.ModelIKRuntime;
import mchorse.bbs_mod.cubic.jem.CemAnimator;
import mchorse.bbs_mod.cubic.jem.CemVanillaStage;
import mchorse.bbs_mod.cubic.model.ArmorSlot;
import mchorse.bbs_mod.cubic.model.ArmorType;
import mchorse.bbs_mod.cubic.model.bobj.BOBJModel;
import mchorse.bbs_mod.cubic.physics.ModelPhysicsDebug;
import mchorse.bbs_mod.cubic.physics.ModelPhysicsRuntime;
import mchorse.bbs_mod.cubic.render.vanilla.GeoArmorSupport;
import mchorse.bbs_mod.data.types.MapType;
import mchorse.bbs_mod.forms.CustomVertexConsumerProvider;
import mchorse.bbs_mod.forms.FormTranslucentQueue;
import mchorse.bbs_mod.forms.FormUtilsClient;
import mchorse.bbs_mod.forms.ITickable;
import mchorse.bbs_mod.forms.entities.IEntity;
import mchorse.bbs_mod.forms.entities.StubEntity;
import mchorse.bbs_mod.forms.entities.MCEntity;
import mchorse.bbs_mod.forms.forms.BodyPart;
import mchorse.bbs_mod.forms.forms.Form;
import mchorse.bbs_mod.forms.forms.ModelForm;
import mchorse.bbs_mod.forms.renderers.utils.FormPbr;
import mchorse.bbs_mod.forms.renderers.utils.FormColorBlend;
import mchorse.bbs_mod.forms.renderers.utils.FramebufferDebug;
import mchorse.bbs_mod.forms.renderers.utils.MatrixCache;
import mchorse.bbs_mod.forms.renderers.utils.MatrixCacheEntry;
import mchorse.bbs_mod.forms.renderers.utils.RenderFrame;
import mchorse.bbs_mod.graphics.texture.Texture;
import mchorse.bbs_mod.math.Operation;
import mchorse.bbs_mod.resources.Link;
import mchorse.bbs_mod.settings.values.core.ValuePose;
import mchorse.bbs_mod.ui.framework.UIContext;
import mchorse.bbs_mod.ui.framework.elements.utils.StencilMap;
import mchorse.bbs_mod.ui.utils.pose.PoseBones;
import mchorse.bbs_mod.utils.MathUtils;
import mchorse.bbs_mod.utils.MatrixStackUtils;
import mchorse.bbs_mod.utils.StringUtils;
import mchorse.bbs_mod.utils.colors.Color;
import mchorse.bbs_mod.utils.joml.Vectors;
import mchorse.bbs_mod.utils.pose.Pose;
import mchorse.bbs_mod.utils.pose.PoseTransform;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.item.ItemDisplayContext;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

public class ModelFormRenderer extends FormRenderer<ModelForm> implements ITickable
{
    private static Matrix4f uiMatrix = new Matrix4f();
    private static final Quaternionf ROTATE_X_90 = Axis.XP.rotationDegrees(90F);
    private static final Quaternionf ROTATE_X_180 = Axis.XP.rotationDegrees(180F);
    private static final Quaternionf ROTATE_Y_180 = Axis.YP.rotation(MathUtils.PI);
    private static final ItemStack OAK_BUTTON_STACK = new ItemStack(Items.OAK_BUTTON);

    private MatrixCache bones = new MatrixCache();
    private PoseStack modelStack = new PoseStack();
    private final Pose renderPose = new Pose();
    private final Color renderColor = new Color();
    private final Matrix4f armorBendDelta = new Matrix4f();

    private ActionsConfig lastConfigs;
    private IAnimator animator;
    private boolean rest;
    private ModelInstance lastModel;
    private final ModelPhysicsRuntime physicsRuntime = new ModelPhysicsRuntime();
    private final Matrix4f ikInverseBase = new Matrix4f();
    private final Map<String, Vector3f> ikLocalTargets = new HashMap<>();
    private final Map<String, Vector3f> ikLocalPoles = new HashMap<>();
    private final Object uiSimulationOwner = new Object();
    private final Object mainArmSimulationOwner = new Object();
    private final Object offArmSimulationOwner = new Object();
    private final StubEntity armSimulationClock = new StubEntity();
    private PoseStack armSimulationWorld = new PoseStack();
    private boolean renderingArm;
    private final PreviewPoseSnapshot previewPoseSnapshot = new PreviewPoseSnapshot();

    private IEntity entity = new StubEntity();
    private boolean geoArmorRenderedThisPass;

    @Override
    protected void applyTransforms(PoseStack stack, boolean origin, float transition)
    {
        super.applyTransforms(stack, origin, transition);

        ModelInstance model = this.getModel();

        if (model != null)
        {
            stack.scale(model.getScale().x, model.getScale().y, model.getScale().z);
        }
    }

    @Override
    protected void applyTransforms(Matrix4f matrix, float transition)
    {
        super.applyTransforms(matrix, transition);

        ModelInstance model = this.getModel();

        if (model != null)
        {
            matrix.scale(model.getScale().x, model.getScale().y, model.getScale().z);
        }
    }

    public static Matrix4f getUIMatrix(UIContext context, int x1, int y1, int x2, int y2)
    {
        float scale = (y2 - y1) / 2.5F;
        int x = x1 + (x2 - x1) / 2;
        float y = y1 + (y2 - y1) * 0.85F;
        float angle = MathUtils.toRad(context.mouseX - (x1 + x2) / 2) + MathUtils.PI;

        if (BBSSettings.freezeModels.get())
        {
            angle = -MathUtils.PI + MathUtils.PI / 8;
        }

        uiMatrix.identity();
        uiMatrix.translate(x, y, 40);
        uiMatrix.scale(scale, -scale, scale);
        uiMatrix.rotateX(MathUtils.PI / 8);
        uiMatrix.rotateY(angle);

        return uiMatrix;
    }

    public static ModelInstance getModel(ModelForm form)
    {
        return BBSModClient.getModels().getModel(form.model.get());
    }

    public ModelFormRenderer(ModelForm form)
    {
        super(form);
    }

    public IAnimator getAnimator()
    {
        return this.animator;
    }

    public ModelInstance getModel()
    {
        return getModel(this.form);
    }

    public Pose getPose()
    {
        return this.getPose(new Pose());
    }

    /**
     * The channels phase for a reader outside the render: poses the model for the entity the way the
     * render does (rest &rarr; actions &rarr; pose) and leaves it there — the FK truth the constraint
     * and IK stages start from. {@code null} when the form has no model.
     *
     * <p>A reader's sample may change entity inputs outside the frame's pose version, so both
     * the channel stamp and solved preview snapshot are dropped before evaluating.</p>
     *
     * <p>The constraint stage is folded in here rather than left to the caller: this build clamps the
     * FK input <em>before</em> the solver runs (see {@code renderModel}'s solvePose branch), so a reader
     * that solved IK on the unclamped FK would bake poses the limits forbid while the render clamps
     * them — the two would differ exactly where a constraint is configured, and the difference would
     * not look wrong on screen. Mirrors the reader-facing phase in
     * {@link #collectMatricesWithAppliedStates}, which is the same stage order.</p>
     */
    public ModelInstance evaluateChannels(IEntity entity, float transition)
    {
        this.ensureAnimator(transition);

        ModelInstance model = this.getModel();

        if (this.animator == null || model == null || model.model == null)
        {
            return null;
        }

        this.previewPoseSnapshot.invalidate();
        model.clearChannels();
        this.evaluateChannels(entity, model, transition);
        if (!this.rest) ModelConstraintsRuntime.apply(model);

        return model;
    }

    /**
     * The IK stage on the model as it stands (see {@link #evaluateChannels(IEntity, float)}): the
     * form's chains solved onto the bones' orientations, exactly as the render does before drawing.
     * {@code entityWorld} is the frame the film stands the entity in — what
     * {@code FilmEntityRenderer} renders it under — so the film's world-space targets are brought
     * into the model the way the render brings them; {@code null} solves against the model alone.
     */
    public void solveIK(ModelInstance model, Matrix4f entityWorld, float transition)
    {
        if (this.rest) return;
        Matrix4f base = null;

        if (entityWorld != null)
        {
            /* The model's frame as the render establishes it: the entity's, then the form's own
             * transform and the model's scale, then the half turn every model renders under. */
            base = new Matrix4f(entityWorld);

            this.applyTransforms(base, transition);
            base.rotate(ROTATE_Y_180);
        }

        this.applyIK(model, base, true);
    }

    /**
     * Rest &rarr; actions &rarr; pose. The one body every place that establishes the FK truth runs:
     * the render, the matrix capture and {@link #evaluateChannels(IEntity, float)}. Extracted
     * unchanged — the constraint and IK stages stay at their own call sites, so no path that used to
     * run them at a particular point runs them anywhere else now.
     */
    private void evaluateChannels(IEntity entity, ModelInstance model, float transition)
    {
        if (this.rest)
        {
            model.model.resetPose();
            model.clearChannels();

            return;
        }

        boolean cacheable = this.form != null && model.model != null && RenderFrame.isEnabled();

        if (cacheable && model.matchesChannels(this.form, entity, transition, RenderFrame.getEpoch(), this.form.getPoseVersion()))
        {
            BBSProfiler.count(BBSProfiler.Section.CHANNELS_SKIPPED);
            model.model.restoreChannels();

            return;
        }

        BBSProfiler.count(BBSProfiler.Section.EVALUATE_CHANNELS);
        model.model.resetPose();

        this.readCemStatus();
        this.animator.applyActions(entity, model, transition);
        model.model.applyPose(model.getDefaultPose());
        model.model.applyPose(this.getPose(this.renderPose));

        if (cacheable)
        {
            model.model.snapshotChannels();
            model.stampChannels(this.form, entity, transition, RenderFrame.getEpoch(), this.form.getPoseVersion());
        }
        else
        {
            model.clearChannels();
        }
    }

    private Pose getPose(Pose pose)
    {
        this.form.syncOverlayTracks();
        BBSProfiler.count(BBSProfiler.Section.POSE_COPY);

        pose.copy(this.form.pose.get());
        Pose overlay = this.form.poseOverlay.get();

        this.applyPose(pose, overlay);

        for (ValuePose newPose : this.form.additionalOverlays)
        {
            this.applyPose(pose, newPose.get());
        }

        return pose;
    }

    private void applyPose(Pose targetPose, Pose pose)
    {
        for (Map.Entry<String, PoseTransform> entry : pose.transforms.entrySet())
        {
            PoseTransform poseTransform = targetPose.getOrCreate(entry.getKey());
            PoseTransform value = entry.getValue();
            poseTransform.visible &= value.visible;

            if (!Operation.equals(value.fix, 0))
            {
                poseTransform.translate.lerp(value.translate, value.fix);
                poseTransform.scale.lerp(value.scale, value.fix);
                poseTransform.lerpRotation(value, value.fix);
            }
            else
            {
                poseTransform.translate.add(value.translate);
                poseTransform.scale.add(value.scale).sub(1, 1, 1);
                poseTransform.addRotation(value);
            }
        }
    }

    public void resetAnimator()
    {
        this.animator = null;
        this.lastModel = null;
        this.invalidatePreviewPose();
    }

    public void ensureAnimator(float transition)
    {
        ModelInstance model = this.getModel();
        ActionsConfig actionsConfig = this.form.actions.get();

        if (model == null || this.lastModel == model)
        {
            /* Update the config */
            if (this.animator != null && !Objects.equals(actionsConfig, this.lastConfigs))
            {
                this.animator.setup(model, actionsConfig, true);

                this.lastConfigs = new ActionsConfig();
                this.lastConfigs.copy(actionsConfig);
            }

            return;
        }

        this.animator = createAnimator(model);
        this.animator.setup(model, actionsConfig, false);

        this.lastConfigs = new ActionsConfig();
        this.lastConfigs.copy(actionsConfig);
        this.lastModel = model;
    }

    /**
     * The animator stage for a model: a .jem's live CEM program drives it, otherwise the config's
     * choice between vanilla-like procedural and keyframe actions.
     */
    private static IAnimator createAnimator(ModelInstance model)
    {
        if (model.cemAnimation != null)
        {
            if (model.config.cemAnimation.get())
            {
                /* The vanilla stage under the program (upstream 6d7aa0fd1): the game's own model of
                 * the entity, posed by the game's own code, read back as the program's starting
                 * values. Without it a pack that reads the parts it leaves empty — the fox's flat
                 * body, the hoglin's bowed head — would evaluate against the rest pose. */
                return new CemAnimator(model.cemAnimation, new CemVanillaStage(model.cemAnimation.jem));
            }

            /* CEM drove the bones' visibility and nothing else resets it: switched off, every bone shows again. */
            for (ModelGroup group : model.model.getAllGroups())
            {
                group.visible = true;
            }
        }

        return model.isProcedural() ? new ProceduralAnimator() : new Animator();
    }

    /**
     * The states a CEM pack asks about that only the form can answer — sitting, tamed, angry. Read
     * here rather than kept in sync, so a keyframe on one of them lands the frame it changes.
     */
    private void readCemStatus()
    {
        if (this.animator instanceof CemAnimator cem)
        {
            cem.status.read(this.form);
        }
    }

    @Override
    public BoneHierarchy getBoneHierarchy()
    {
        ModelInstance model = this.getModel();

        if (model == null)
        {
            return BoneHierarchy.EMPTY;
        }

        List<BoneHierarchy.Bone> bones = new ArrayList<>();

        for (String bone : model.model.getGroupKeysInHierarchyOrder())
        {
            if (PoseBones.isHidden(model.getDisabledBones(), bone))
            {
                continue;
            }

            String parent = model.model.getParentGroupKey(bone);
            int depth = 0;
            String current = parent;

            while (current != null && !current.isEmpty())
            {
                depth++;
                current = model.model.getParentGroupKey(current);
            }

            bones.add(new BoneHierarchy.Bone(bone, bone, parent, depth, ""));
        }

        return new BoneHierarchy(bones);
    }

    @Override
    public void renderInUI(UIContext context, int x1, int y1, int x2, int y2)
    {
        this.renderInUI(context, x1, y1, x2, y2, null, null);
    }

    public void renderPreviewThumbnail(UIContext context, int x1, int y1, int x2, int y2, Object sourceOwner, IEntity sourceEntity)
    {
        this.beginRenderUI();
        this.renderInUI(context, x1, y1, x2, y2, sourceOwner, sourceEntity);
        this.finishRenderUI(context, x1, y1, x2, y2);
    }

    private void renderInUI(UIContext context, int x1, int y1, int x2, int y2, Object sourceOwner, IEntity sourceEntity)
    {
        context.batcher.flush();

        this.ensureAnimator(context.getTransition());

        ModelInstance model = this.getModel();

        if (this.animator != null && model != null)
        {
            /* A thumbnail that owns its pose must also own its animation clock: nothing calls
             * Form#update on this path, so without this the animator stays on one keyframe pair
             * and applyActions re-samples it across the partial tick's 0..1 sweep every frame.
             * Previews that reuse a caller's pose (film, model block) keep their own pacing. */
            if (sourceOwner == null)
            {
                this.advanceUIAnimation(context);
            }

            boolean reusePreviewPose = sourceOwner != null
                && this.previewPoseSnapshot.consume(sourceOwner, sourceEntity, model, context.getTransition());
            PoseStack stack = context.batcher.getContext().pose();

            stack.pushPose();
            try
            {

                Matrix4f uiMatrix = getUIMatrix(context, x1, y1, x2, y2);

                this.applyTransforms(uiMatrix, context.getTransition());

                Link link = this.form.texture.get();
                Link texture = link == null ? model.getTexture() : link;
                Color color = this.renderColor.set(1F, 1F, 1F, 1F);
                float scale = this.form.uiScale.get() * model.getUiScale();

                FormColorBlend.blend(color, this.form.color.get(), this.form.additiveColor.get());
                if (!reusePreviewPose)
                {
                    /* A stopped clock is not a still pose while the partial tick keeps sweeping
                     * the animator across its current keyframe pair - pin it so the pose holds. */
                    float poseTransition = this.isUIAnimationFrozen() ? UI_FROZEN_TRANSITION : context.getTransition();

                    model.model.resetPose();
                    model.clearChannels();

                    this.readCemStatus();
                    this.animator.applyActions(null, model, poseTransition);
                    model.model.applyPose(this.getPose(this.renderPose));
                }

                MatrixStackUtils.multiply(stack, uiMatrix);
                stack.scale(scale, scale, scale);

                BBSModClient.getTextures().bindTexture(texture);
                RenderSystem.depthFunc(GL11.GL_LEQUAL);

                Supplier<ShaderInstance> mainShader = BBSRendering.isIrisWorldShadersEnabled() || !model.isVAORendered()
                    ? GameRenderer::getRendertypeEntityTranslucentCullShader
                    : BBSShaders::getModel;

                this.renderModel(this.entity, this.uiSimulationOwner, mainShader, stack, model, LightTexture.pack(15, 15), OverlayTexture.NO_OVERLAY, color, true, null, context.getTransition(), null, false, false, !reusePreviewPose, true);

                /* Render body parts */
                stack.pushPose();
                try
                {
                    stack.last().normal().getScale(Vectors.EMPTY_3F);
                    stack.last().normal().scale(1F / Vectors.EMPTY_3F.x, -1F / Vectors.EMPTY_3F.y, 1F / Vectors.EMPTY_3F.z);

                    this.renderBodyParts(new FormRenderingContext()
                        .set(FormRenderType.ENTITY, this.entity, stack, LightTexture.pack(15, 15), OverlayTexture.NO_OVERLAY, context.getTransition())
                        .simulationOwner(this.uiSimulationOwner)
                        .inUI());
                }
                finally
                {
                    stack.popPose();
                }
            }
            finally
            {
                stack.popPose();
                RenderSystem.depthFunc(GL11.GL_ALWAYS);
            }
        }
    }

    private void renderModel(IEntity target, Object simulationOwner, Supplier<ShaderInstance> program, PoseStack stack, ModelInstance model, int light, int overlay, Color color, boolean ui, StencilMap stencilMap, float transition, PoseStack world, boolean allowWorldTargetOverrides, boolean allowWorldCollisions)
    {
        this.renderModel(target, simulationOwner, program, stack, model, light, overlay, color, ui, stencilMap, transition, world, allowWorldTargetOverrides, allowWorldCollisions, true, true);
    }

    private void renderModel(IEntity target, Object simulationOwner, Supplier<ShaderInstance> program, PoseStack stack, ModelInstance model, int light, int overlay, Color color, boolean ui, StencilMap stencilMap, float transition, PoseStack world, boolean allowWorldTargetOverrides, boolean allowWorldCollisions, boolean solvePose, boolean blend)
    {
        model.form = this.form;
        this.geoArmorRenderedThisPass = false;

        if (!model.isCulling())
        {
            RenderSystem.disableCull();
        }

        if (blend)
        {
            RenderSystem.enableBlend();
        }
        else
        {
            RenderSystem.disableBlend();
        }

        RenderSystem.defaultBlendFunc();
        GameRenderer gameRenderer = Minecraft.getInstance().gameRenderer;

        gameRenderer.lightTexture().turnOnLightLayer();
        try
        {
            gameRenderer.overlayTexture().setupOverlayColor();

            PoseStack newStack = this.getModelStack();

            MatrixStackUtils.multiply(newStack, stack.last().pose());
            newStack.last().normal().set(stack.last().normal());

            if (ui)
            {
                newStack.last().normal().getScale(Vectors.EMPTY_3F);
                newStack.last().normal().scale(1F / Vectors.EMPTY_3F.x, -1F / Vectors.EMPTY_3F.y, 1F / Vectors.EMPTY_3F.z);
            }

            /* Rendering may be camera-relative or already contain an editor view matrix. Physics and
             * world-space IK targets must only see the separately propagated semantic world transform. */
            /* A missing semantic world frame (for example first-person arm rendering) is not a
             * camera-space world. Keep simulation model-local instead of deriving gravity/collision
             * orientation from the render stack. */
            Matrix4f baseTransform = ui || world == null ? null : new Matrix4f(world.last().pose());

            /* Clamp the FK input first. IK and physics each enforce the same limits internally; applying
             * the generic Euler clamp afterward would clear their composed quaternion orientation. */
            if (solvePose && !this.rest)
            {
                this.applyConstraints(model);
                this.applyIK(model, baseTransform, allowWorldTargetOverrides);
                this.applyPhysics(target, simulationOwner, model, transition, baseTransform, allowWorldTargetOverrides, allowWorldCollisions);
            }
            else if (solvePose)
            {
                FormPoseEvents.MODEL_POSE.invoker().apply(this.form, target, model, transition, baseTransform, FormPoseEvents.Pass.RENDER);
            }

            /* Default texture for materials without their own: the form's texture override, else the
             * model's default. Per-material textures (folder defaults now, animation tracks later)
             * layer on top via the resolver. */
            Link defaultTexture = this.form.texture.get();

            if (defaultTexture == null)
            {
                defaultTexture = model.getTexture();
            }

            final Link resolvedDefault = defaultTexture;

            /* A model with at most one material ignores the material system entirely: a single texture
             * (form.texture, else the model's base texture) covers the whole model, regardless of any
             * per-material folder/Kd default, editor pick, or animation track. Only with multiple materials
             * is the Default ambiguous - it's hidden in the editor then and must not affect them here either,
             * so they fall back to the model base texture. */
            final boolean ignoreMaterials = model.materials.size() <= 1;
            final Link materialFallback = ignoreMaterials ? resolvedDefault : model.getTexture();

            model.render(newStack, program, color, light, overlay, stencilMap, this.form.shapeKeys.get(), (material) ->
            {
                if (ignoreMaterials)
                {
                    return resolvedDefault;
                }

                /* Resolution order: animated per-material track > editor-picked static per-material
                 * texture > the material's loaded default (folder/Kd) > the model base texture. */
                Link override = this.form.materialTextureOverrides.get(material);

                if (override != null)
                {
                    return override;
                }

                Link picked = this.form.materialTextures.getLink(material);

                if (picked != null)
                {
                    return picked;
                }

                return model.getMaterialTexture(material, materialFallback);
            });

            if (stencilMap == null && !this.renderingArm && this.form != null)
            {
                ModelIKDebug.render(newStack, model.model, this.form, "");
            }

            if (stencilMap == null && !this.renderingArm && this.form != null)
            {
                ModelPhysicsDebug.render(newStack, model.model, this.form, target.getAge(), "");
            }
        }
        finally
        {
            gameRenderer.lightTexture().turnOffLightLayer();
            gameRenderer.overlayTexture().teardownOverlayColor();
            RenderSystem.disableBlend();

            if (!model.isCulling())
            {
                RenderSystem.enableCull();
            }
        }

        boolean hasEquipment = !model.getItemsMain().isEmpty() || !model.getItemsOff().isEmpty() || !model.getArmorSlots().isEmpty();
        boolean hasBodyParts = this.form != null && !this.form.parts.getAllTyped().isEmpty();

        if (hasBodyParts || (stencilMap == null && hasEquipment))
        {
            this.captureMatrices(model);
        }

        if (stencilMap == null && hasEquipment)
        {
            this.renderItems(target, model, stack, EquipmentSlot.MAINHAND, ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, model.getItemsMain(), color, overlay, light);
            this.renderItems(target, model, stack, EquipmentSlot.OFFHAND, ItemDisplayContext.THIRD_PERSON_LEFT_HAND, model.getItemsOff(), color, overlay, light);

            for (Map.Entry<ArmorType, ArmorSlot> entry : model.getArmorSlots().entrySet())
            {
                ArmorType armorType = entry.getKey();

                /* GeckoLib geo armor renders at entity level, not bone level. A single
                 * entity-level call renders all four slots at once (like vanilla does
                 * through HumanoidArmorLayer), so skip the per-bone loop bodies for geo
                 * items and let the first detected geo item do the entire batch. */
                if (!this.geoArmorRenderedThisPass && armorType.slot != null)
                {
                    ItemStack slotStack = target.getEquipmentStack(armorType.slot);

                    if (GeoArmorSupport.isGeoArmor(slotStack))
                    {
                        this.renderGeoArmorAtEntityLevel(target, stack, light);
                        this.geoArmorRenderedThisPass = true;
                    }
                }

                this.renderArmor(target, stack, entry.getKey(), entry.getValue(), color, overlay, light);
            }
        }
    }

    private void applyIK(ModelInstance model, Matrix4f baseTransform, boolean allowWorldTargetOverrides)
    {
        model.form = this.form;

        boolean hasOverrides = allowWorldTargetOverrides && baseTransform != null && this.form != null
            && (!this.form.ikTargetOverrides.isEmpty() || !this.form.poleTargetOverrides.isEmpty());

        if (!hasOverrides)
        {
            ModelIKRuntime.apply(model, null, null);
            return;
        }

        Matrix4f inv = this.ikInverseBase.set(baseTransform).invert();

        toModelSpace(this.form.ikTargetOverrides, inv, this.ikLocalTargets);
        toModelSpace(this.form.poleTargetOverrides, inv, this.ikLocalPoles);

        if (this.ikLocalTargets.isEmpty() && this.ikLocalPoles.isEmpty())
        {
            ModelIKRuntime.apply(model, null, null);
            return;
        }

        ModelIKRuntime.apply(model, this.ikLocalTargets.isEmpty() ? null : this.ikLocalTargets, this.ikLocalPoles.isEmpty() ? null : this.ikLocalPoles);
    }

    /** World-space target overrides into the model's local space (the space the solver and pivot frames use). */
    private static void toModelSpace(Map<String, Vector3f> world, Matrix4f inv, Map<String, Vector3f> local)
    {
        local.keySet().retainAll(world.keySet());

        for (Map.Entry<String, Vector3f> entry : world.entrySet())
        {
            String key = entry.getKey();
            Vector3f worldPos = entry.getValue();

            if (key == null || key.isEmpty() || worldPos == null)
            {
                local.remove(key);
                continue;
            }

            Vector3f pos = local.computeIfAbsent(key, (ignored) -> new Vector3f());

            pos.set(worldPos);
            inv.transformPosition(pos);
        }
    }

    private void applyPhysics(IEntity target, Object simulationOwner, ModelInstance model, float transition, Matrix4f baseTransform, boolean allowWorldTargetOverrides, boolean allowWorldCollisions)
    {
        /* The pose is animated and IK-solved by now; an external contributor gets its turn before the
         * built-in chain physics, so what the listeners write is what the solver and the draw see. */
        FormPoseEvents.MODEL_POSE.invoker().apply(this.form, target, model, transition, baseTransform, FormPoseEvents.Pass.RENDER);
        model.form = this.form;
        this.physicsRuntime.apply(target, simulationOwner, model, transition, baseTransform, allowWorldTargetOverrides, allowWorldCollisions);
    }

    private void applyConstraints(ModelInstance model)
    {
        ModelConstraintsRuntime.apply(model);
    }

    private PoseStack getModelStack()
    {
        if (!this.modelStack.clear())
        {
            this.modelStack = new PoseStack();
        }
        else
        {
            this.modelStack.setIdentity();
        }

        return this.modelStack;
    }

    private void renderArmor(IEntity target, PoseStack stack, ArmorType type, ArmorSlot armorSlot, Color color, int overlay, int light)
    {
        Matrix4f matrix = this.bones.get(armorSlot.group).matrix();

        if (matrix != null)
        {
            /* GeckoLib geo armor renders at entity level, not bone level. GeoArmorRenderer
             * is a full-mesh model and must receive the entity-level pose stack without the
             * per-bone matrix transform, so that all slots (head/chest/legs/feet) align to
             * the same coordinate space. */
            ItemStack itemStack = target.getEquipmentStack(type.slot);

            if (GeoArmorSupport.isGeoArmor(itemStack))
            {
                return;
            }

            CustomVertexConsumerProvider consumers = FormUtilsClient.getProvider();
            Matrix4f bendDelta = this.getArmorBendDelta(type, armorSlot);
            PoseStack lowerStack = null;

            if (bendDelta != null)
            {
                lowerStack = this.getModelStack();
                MatrixStackUtils.multiply(lowerStack, stack.last().pose());
                MatrixStackUtils.multiply(lowerStack, bendDelta);
                this.applyArmorTransform(lowerStack, matrix, armorSlot);
            }

            stack.pushPose();
            try
            {
                this.applyArmorTransform(stack, matrix, armorSlot);

                CustomVertexConsumerProvider.hijackVertexFormat((l) -> RenderSystem.enableBlend());

                float bendStart = armorSlot.hasBendRange() ? armorSlot.bendStart : type.defaultBendStart;
                float bendEnd = armorSlot.hasBendRange() ? armorSlot.bendEnd : type.defaultBendEnd;
                /* Keep the model-local bend between the outer render transform and
                 * the armor attachment. Putting it before the completed render matrix
                 * rotates camera-relative translation around the joint. */
                Matrix4f lower = lowerStack == null ? null : lowerStack.last().pose();
                Vector3f armorOrigin = stack.last().pose().getTranslation(new Vector3f());

                FormTranslucentQueue.setSortOrigin(
                    new Matrix4f(RenderSystem.getModelViewMatrix()).transformPosition(armorOrigin)
                );

                ActorEntityRenderer.armorRenderer.renderArmorSlot(stack, lower, bendStart, bendEnd, consumers, target, type.slot, type, light);
                consumers.endBatch();
            }
            finally
            {
                FormTranslucentQueue.setSortOrigin(null);
                CustomVertexConsumerProvider.clearRunnables();
                stack.popPose();
                RenderSystem.enableBlend();
                RenderSystem.enableDepthTest();
            }
        }
    }

    private void applyArmorTransform(PoseStack stack, Matrix4f matrix, ArmorSlot armorSlot)
    {
        MatrixStackUtils.multiply(stack, matrix);
        MatrixStackUtils.applyTransform(stack, armorSlot.transform);
        stack.mulPose(ROTATE_X_180);
    }

    private void renderGeoArmorAtEntityLevel(IEntity target, PoseStack stack, int light)
    {
        LivingEntity livingEntity = this.resolveLivingEntity(target);

        if (livingEntity == null)
        {
            return;
        }

        /* GeoArmorRenderer expects a vanilla entity-level pose stack and renders all slots
         * (head/chest/legs/feet) itself, same as the GeckoLib HumanoidArmorLayer mixin does.
         * This call runs once per render pass, before the bone-level renderArmor loop. */
        for (EquipmentSlot slot : EquipmentSlot.values())
        {
            if (slot.getType() != EquipmentSlot.Type.HUMANOID_ARMOR)
            {
                continue;
            }

            ItemStack slotStack = target.getEquipmentStack(slot);

            if (!slotStack.isEmpty() && GeoArmorSupport.isGeoArmor(slotStack))
            {
                HumanoidModel<?> baseModel = ActorEntityRenderer.armorRenderer.getModel(slot);

                GeoArmorSupport.renderGeoArmor(stack, FormUtilsClient.getProvider(), livingEntity, slotStack, slot, baseModel, light);
            }
        }
    }

    private LivingEntity resolveLivingEntity(IEntity target)
    {
        if (target instanceof MCEntity mcEntity && mcEntity.getMcEntity() instanceof LivingEntity living)
        {
            return living;
        }

        if (target instanceof StubEntity stub && stub.getMcEntity() instanceof LivingEntity living)
        {
            return living;
        }

        return null;
    }

    /**
     * Rotation the bending joint contributes, in model-local space, or {@code null} when this
     * slot doesn't bend or the model has no such joint.
     *
     * <p>Bending joints (elbows, knees) sit as siblings of the armor attachment bones, not
     * as ancestors, so armor parented to the upper bone alone stays rigid while the limb
     * bends. Naming the joint lets the armor get skinned across it instead.</p>
     *
     * <p>The joint's matrix can't be used to place armor directly — it's anchored at the
     * joint, so it would drag the armor away from where it belongs. What's needed is only
     * the rotation the joint adds, which is what dividing out its origin yields:
     * {@code origin} is captured before the group's own pivot rotation and scale are
     * applied, so {@code matrix * origin⁻¹} is exactly that rotation about the joint's
     * pivot. It's the identity while the joint is straight, leaving the armor untouched.</p>
     */
    private Matrix4f getArmorBendDelta(ArmorType type, ArmorSlot armorSlot)
    {
        String lowerGroup = armorSlot.hasLowerGroup() ? armorSlot.lowerGroup : type.defaultLowerGroup;

        if (lowerGroup.isEmpty())
        {
            return null;
        }

        MatrixCacheEntry entry = this.bones.get(lowerGroup);
        Matrix4f matrix = entry.matrix();
        Matrix4f origin = entry.origin();

        if (matrix == null || origin == null)
        {
            /* Model has no such joint — plain rigid armor, like every non-bending model. */
            return null;
        }

        return this.armorBendDelta.set(origin).invert().mulLocal(matrix);
    }

    private void renderItems(IEntity target, ModelInstance model, PoseStack stack, EquipmentSlot slot, ItemDisplayContext mode, List<ArmorSlot> items, Color color, int overlay, int light)
    {
        ItemStack itemStack = target.getEquipmentStack(slot);

        if (itemStack != null && itemStack.isEmpty())
        {
            return;
        }

        for (ArmorSlot armorSlot : items)
        {
            Matrix4f matrix = this.bones.get(armorSlot.group).matrix();

            if (matrix != null)
            {
                CustomVertexConsumerProvider consumers = FormUtilsClient.getProvider();

                stack.pushPose();
                try
                {
                    MatrixStackUtils.multiply(stack, matrix);
                    stack.mulPose(ROTATE_X_90);
                    stack.mulPose(ROTATE_Y_180);
                    stack.translate(0F, 0.125F, 0F);
                    MatrixStackUtils.applyTransform(stack, armorSlot.transform);

                    CustomVertexConsumerProvider.hijackVertexFormat((l) -> RenderSystem.enableBlend());
                    Vector3f itemOrigin = stack.last().pose().getTranslation(new Vector3f());

                    FormTranslucentQueue.setSortOrigin(
                        new Matrix4f(RenderSystem.getModelViewMatrix()).transformPosition(itemOrigin)
                    );
                    consumers.setSubstitute(BBSRendering.getColorConsumer(color));

                    /* For some reason, due to Sodium and my color consumer, in some cases items like Trident,
                     * shield, etc. not get rendered, but if in another arm there is another item, it does render...
                     * So, I render a 0 size oak button to circumvent that bug! */
                    if (model.model instanceof BOBJModel)
                    {
                        stack.pushPose();
                        try
                        {
                            stack.scale(0F, 0F, 0F);
                            Minecraft.getInstance().getItemRenderer().renderStatic(null, OAK_BUTTON_STACK, mode, mode == ItemDisplayContext.THIRD_PERSON_LEFT_HAND, stack, consumers, target.level(), light, overlay, 0);
                            consumers.endBatch();
                        }
                        finally
                        {
                            stack.popPose();
                        }
                    }

                    boolean mainHand = slot == EquipmentSlot.MAINHAND;
                    ItemUsePose.Use use = ThirdPersonItemUse.get(target, mainHand);
                    LivingEntity holder = use == null ? this.resolveLivingEntity(target) : ItemPredicateDonor.get(itemStack, use);

                    Minecraft.getInstance().getItemRenderer().renderStatic(holder, itemStack, mode, mode == ItemDisplayContext.THIRD_PERSON_LEFT_HAND, stack, consumers, target.level(), light, overlay, 0);
                    consumers.endBatch();
                }
                finally
                {
                    FormTranslucentQueue.setSortOrigin(null);
                    consumers.setSubstitute(null);
                    CustomVertexConsumerProvider.clearRunnables();
                    stack.popPose();

                    RenderSystem.enableDepthTest();
                }
            }
        }
    }

    @Override
    public boolean renderArm(PoseStack matrices, int light, AbstractClientPlayer player, InteractionHand hand)
    {
        return this.renderFirstPersonHand(matrices, light, hand, player.tickCount)
            || super.renderArm(matrices, light, player, hand);
    }

    public boolean renderFirstPersonHand(PoseStack matrices, int light, InteractionHand hand)
    {
        return this.renderFirstPersonHand(matrices, light, hand, this.entity.getAge());
    }

    private boolean renderFirstPersonHand(PoseStack matrices, int light, InteractionHand hand, int age)
    {
        ModelInstance model = this.getModel();

        if (this.animator != null && model != null)
        {
            ArmorSlot slot = hand == InteractionHand.MAIN_HAND ? model.getFpMain() : model.getFpOffhand();

            if (slot == null)
            {
                return false;
            }

            Link link = this.form.texture.get();
            Link texture = link == null ? model.getTexture() : link;
            Color color = this.renderColor.set(1F, 1F, 1F, 1F);

            FormColorBlend.blend(color, this.form.color.get(), this.form.additiveColor.get());

            for (ModelGroup group : model.getModel().getAllGroups())
            {
                ModelGroup g = group;
                boolean visible = false;

                while (g != null)
                {
                    if (g.id.equals(slot.group))
                    {
                        visible = true;

                        break;
                    }

                    g = g.parent;
                }

                group.visible = visible;
            }

            boolean matricesPushed = false;
            boolean oldRenderingArm = this.renderingArm;

            try
            {
                model.model.resetPose();
                model.clearChannels();

                matrices.pushPose();
                matricesPushed = true;
                matrices.mulPose(ROTATE_Y_180);
                MatrixStackUtils.applyTransform(matrices, slot.transform);

                /* First-person matrices already contain the camera/hand view. Physics
                 * must instead see a stable hand-local semantic transform and clock;
                 * otherwise looking around becomes fake model acceleration. Main and
                 * off hands also need independent histories when they use the same
                 * model resource. */
                if (!this.armSimulationWorld.clear())
                {
                    this.armSimulationWorld = new PoseStack();
                }
                else
                {
                    this.armSimulationWorld.setIdentity();
                }

                this.armSimulationWorld.mulPose(ROTATE_Y_180);
                MatrixStackUtils.applyTransform(this.armSimulationWorld, slot.transform);
                this.armSimulationClock.setWorld(null);
                this.armSimulationClock.setAge(age);

                Object simulationOwner = hand == InteractionHand.MAIN_HAND
                    ? this.mainArmSimulationOwner
                    : this.offArmSimulationOwner;

                BBSModClient.getTextures().bindTexture(texture);

                Supplier<ShaderInstance> mainShader = BBSRendering.isIrisWorldShadersEnabled() || !model.isVAORendered()
                    ? GameRenderer::getRendertypeEntityTranslucentCullShader
                    : BBSShaders::getModel;

                RenderSystem.enableDepthTest();
                RenderSystem.enableBlend();

                if (FramebufferDebug.inside())
                {
                    FramebufferDebug.log("model", "shader=" + FramebufferDebug.shader(mainShader.get())
                        + " light=" + light + " overlay=" + OverlayTexture.NO_OVERLAY
                        + " | " + FramebufferDebug.bindings());
                }

                this.renderingArm = true;
                ItemUsePose.setSuppressed(true);

                try
                {
                    this.renderModel(this.armSimulationClock, simulationOwner, mainShader, matrices, model, light, OverlayTexture.NO_OVERLAY, color, false, null, 0F, this.armSimulationWorld, false, false);
                }
                finally
                {
                    ItemUsePose.setSuppressed(false);
                }

                if (FramebufferDebug.inside())
                {
                    FramebufferDebug.log("model", "after draw | " + FramebufferDebug.bindings());
                    FramebufferDebug.log("model", "after draw | " + FramebufferDebug.glState());
                    FramebufferDebug.log("model", "after draw | " + FramebufferDebug.samplers());
                }

                return true;
            }
            finally
            {
                this.renderingArm = oldRenderingArm;

                for (ModelGroup group : model.getModel().getAllGroups())
                {
                    group.visible = true;
                }

                if (matricesPushed)
                {
                    matrices.popPose();
                }
            }
        }

        return false;
    }

    @Override
    public void render3D(FormRenderingContext context)
    {
        this.ensureAnimator(context.getTransition());

        ModelInstance model = this.getModel();

        if (this.animator != null && model != null)
        {
            boolean reusePreviewPose = !this.rest && this.previewPoseSnapshot.consume(context, model);
            Link link = this.form.texture.get();
            Link texture = link == null ? model.getTexture() : link;
            Color color = this.renderColor.set(context.color, true);

            if (context.isPicking())
            {
                color.mul(this.form.color.get());
            }
            else
            {
                FormColorBlend.blend(color, this.form.color.get(), this.form.additiveColor.get());
            }

            if (!reusePreviewPose)
            {
                this.evaluateChannels(context.entity, model, context.getTransition());
            }

            context.stack.mulPose(ROTATE_Y_180);

            if (context.world != null)
            {
                context.world.mulPose(ROTATE_Y_180);
            }

            Texture textureObject = BBSModClient.getTextures().getTexture(texture);
            /* Deliberately the wider question - "is a pack loaded at all" - and not
             * isIrisWorldShadersEnabled() (fae8b715b). What hangs off this below is the alpha
             * handling, and that has to stay put where a pack can see the result. Inside a
             * framebuffer form the pack stops shading, but the pixels still end up in its world:
             * dropping the cutout degrade there turns blending back on, the parts land in the
             * buffer premultiplied with alpha squared, and the quad multiplies by alpha once more. */
            boolean irisWorld = BBSRendering.isIrisShadersEnabled() && BBSRendering.isRenderingWorld();
            int renderLayer = this.form.renderLayer.get();
            boolean cutout = renderLayer == Form.LAYER_AUTO
                ? irisWorld && textureObject != null && textureObject.hasTranslucency()
                    && color.a >= 1F && !this.form.additiveColor.get()
                : renderLayer == Form.LAYER_CUTOUT && irisWorld;
            boolean noBlend = cutout || renderLayer == Form.LAYER_SOLID || renderLayer == Form.LAYER_CUTOUT;
            boolean suspendQueue = irisWorld || renderLayer == Form.LAYER_SOLID || renderLayer == Form.LAYER_CUTOUT;

            /* Direct previews retain their replay death fallback. Actor, Morph and Film
             * body hosts have already supplied the roll before this model's facing transform. */
            if (context.entity != null && !context.deathPoseApplied)
            {
                float death = context.entity.getDeath();

                if (death > 0F)
                {
                    float deathAngle = (death + context.getTransition() - 1F) / 20F * 1.6F;
                    float angle = Math.min(Mth.sqrt(deathAngle), 1F) * 90F;

                    context.stack.mulPose(Axis.ZP.rotationDegrees(angle));
                }
            }

            BBSModClient.getTextures().bindTexture(textureObject);

            /* The program, unlike the alpha handling above, does follow whether the pack is
             * shading this very draw: off-screen it has stopped, and our own is the better one. */
            Supplier<ShaderInstance> mainShader = cutout
                ? GameRenderer::getRendertypeEntityCutoutShader
                : (BBSRendering.isIrisWorldShadersEnabled() || !model.isVAORendered())
                    ? GameRenderer::getRendertypeEntityTranslucentCullShader
                    : BBSShaders::getModel;
            Supplier<ShaderInstance> shader = this.getShader(context, mainShader, BBSShaders::getPickerModelsProgram);
            if (FramebufferDebug.inside())
            {
                FramebufferDebug.log("model", "shader=" + FramebufferDebug.shader(shader.get())
                    + " irisWorld=" + irisWorld + " shadingThisDraw=" + BBSRendering.isIrisWorldShadersEnabled()
                    + " vao=" + model.isVAORendered() + " cutout=" + cutout + " noBlend=" + noBlend + " suspendQueue=" + suspendQueue
                    + " picking=" + context.isPicking() + " renderLayer=" + renderLayer
                    + " texture=" + (textureObject == null ? "null" : textureObject.id + "/translucent=" + textureObject.hasTranslucency())
                    + " alpha=" + color.a + "/" + this.form.color.get().a
                    + " | " + FramebufferDebug.bindings());
            }

            boolean queueWasActive = false;

            if (suspendQueue)
            {
                queueWasActive = FormTranslucentQueue.suspend();
            }

            if (noBlend)
            {
                RenderSystem.disableBlend();
            }

            try
            {
                this.renderModel(context.entity, context.simulationOwner, shader, context.stack, model, context.light, context.overlay, color, false, context.stencilMap, context.getTransition(), context.world, context.allowWorldTargetOverrides, context.allowWorldCollisions, !reusePreviewPose, !noBlend);

                if (context.modelRenderer && !context.isPicking())
                {
                    this.previewPoseSnapshot.capture(context, model);
                }
            }
            finally
            {
                if (FramebufferDebug.inside())
                {
                    FramebufferDebug.log("model", "after draw | " + FramebufferDebug.bindings());
                    FramebufferDebug.log("model", "after draw | " + FramebufferDebug.glState());
                    FramebufferDebug.log("model", "after draw | " + FramebufferDebug.samplers());
                }

                if (noBlend)
                {
                    RenderSystem.enableBlend();
                }

                if (suspendQueue)
                {
                    FormTranslucentQueue.restore(queueWasActive);
                }
            }
        }
        else
        {
            this.previewPoseSnapshot.invalidate();
        }
    }

    private static class PreviewPoseSnapshot
    {
        private final List<ModelGroupPose> groups = new ArrayList<>();
        private final List<BOBJBonePose> bones = new ArrayList<>();
        private Object owner;
        private IEntity entity;
        private ModelInstance model;
        private FormRenderingContext context;
        private final Matrix4f semanticBase = new Matrix4f();
        private boolean hasSemanticBase;
        private boolean allowWorldTargetOverrides;
        private boolean allowWorldCollisions;
        private int age;
        private int transition;
        private boolean available;

        public boolean consume(FormRenderingContext context, ModelInstance model)
        {
            boolean matches = this.available
                && !FormPoseEvents.MODEL_POSE.hasListeners()
                && context.modelRenderer
                && context.isPicking()
                && this.context == context
                && this.owner == context.simulationOwner
                && this.entity == context.entity
                && this.model == model
                && this.age == getAge(context.entity)
                && this.transition == Float.floatToIntBits(context.getTransition());

            this.available = false;

            if (!matches)
            {
                return false;
            }

            this.model.clearChannels();

            for (ModelGroupPose pose : this.groups)
            {
                pose.restore();
            }

            for (BOBJBonePose pose : this.bones)
            {
                pose.restore();
            }

            return true;
        }

        public boolean consume(Object owner, IEntity entity, ModelInstance model, float transition)
        {
            boolean matches = this.matches(owner, entity, model, transition);

            this.available = false;

            if (matches)
            {
                this.restore();
            }

            return matches;
        }

        public boolean restoreForMatrices(Object owner, IEntity entity, ModelInstance model, Matrix4f semanticBase, boolean allowWorldTargetOverrides, boolean allowWorldCollisions, float transition)
        {
            boolean hasSemanticBase = semanticBase != null;
            boolean matches = this.matches(owner, entity, model, transition)
                && this.hasSemanticBase == hasSemanticBase
                && (!hasSemanticBase || this.semanticBase.equals(semanticBase))
                && this.allowWorldTargetOverrides == allowWorldTargetOverrides
                && this.allowWorldCollisions == allowWorldCollisions;

            if (matches)
            {
                this.restore();
            }

            return matches;
        }

        public void capture(FormRenderingContext context, ModelInstance model)
        {
            this.owner = context.simulationOwner;
            this.entity = context.entity;
            this.context = context;
            this.hasSemanticBase = context.world != null;

            if (this.hasSemanticBase)
            {
                this.semanticBase.set(context.world.last().pose());
            }

            this.allowWorldTargetOverrides = context.allowWorldTargetOverrides;
            this.allowWorldCollisions = context.allowWorldCollisions;
            this.age = getAge(context.entity);
            this.transition = Float.floatToIntBits(context.getTransition());

            if (this.model != model)
            {
                this.model = model;
                this.groups.clear();
                this.bones.clear();

                for (ModelGroup group : model.model.getAllGroups())
                {
                    this.groups.add(new ModelGroupPose(group));
                }

                for (BOBJBone bone : model.model.getAllBOBJBones())
                {
                    this.bones.add(new BOBJBonePose(bone));
                }
            }

            for (ModelGroupPose pose : this.groups)
            {
                pose.capture();
            }

            for (BOBJBonePose pose : this.bones)
            {
                pose.capture();
            }

            this.available = !FormPoseEvents.MODEL_POSE.hasListeners();
        }

        public void invalidate()
        {
            this.available = false;
        }

        private boolean matches(Object owner, IEntity entity, ModelInstance model, float transition)
        {
            this.available &= !FormPoseEvents.MODEL_POSE.hasListeners();

            return this.available
                && this.owner == owner
                && this.entity == entity
                && this.model == model
                && this.age == getAge(entity)
                && this.transition == Float.floatToIntBits(transition);
        }

        private void restore()
        {
            this.model.clearChannels();

            for (ModelGroupPose pose : this.groups)
            {
                pose.restore();
            }

            for (BOBJBonePose pose : this.bones)
            {
                pose.restore();
            }
        }

        private static int getAge(IEntity entity)
        {
            return entity == null ? Integer.MIN_VALUE : entity.getAge();
        }
    }

    private static class ModelGroupPose
    {
        private final ModelGroup group;
        private final mchorse.bbs_mod.utils.pose.Transform current = new mchorse.bbs_mod.utils.pose.Transform();
        private final Color color = new Color();
        private final Color overlay = new Color();
        private boolean visible;
        private boolean poseVisible;
        private int glintMode;
        private final Color glintColor = new Color();
        private float glintSpeed;
        private final mchorse.bbs_mod.utils.pose.Transform glintTransform = new mchorse.bbs_mod.utils.pose.Transform();
        private final Quaternionf orient = new Quaternionf();
        private final Vector3f offset = new Vector3f();
        private float lighting;
        private boolean hasOrient;
        private boolean hasOffset;

        public ModelGroupPose(ModelGroup group)
        {
            this.group = group;
        }

        public void capture()
        {
            this.current.copy(this.group.current);
            this.color.copy(this.group.color);
            this.overlay.copy(this.group.overlay);
            this.visible = this.group.visible;
            this.poseVisible = this.group.poseVisible;
            this.glintMode = this.group.glintMode;
            this.glintColor.copy(this.group.glintColor);
            this.glintSpeed = this.group.glintSpeed;
            this.glintTransform.copy(this.group.glintTransform);
            this.lighting = this.group.lighting;
            this.hasOrient = this.group.orient != null;
            this.hasOffset = this.group.offset != null;

            if (this.hasOrient) this.orient.set(this.group.orient);
            if (this.hasOffset) this.offset.set(this.group.offset);
        }

        public void restore()
        {
            this.group.current.copy(this.current);
            this.group.color.copy(this.color);
            this.group.overlay.copy(this.overlay);
            this.group.visible = this.visible;
            this.group.poseVisible = this.poseVisible;
            this.group.glintMode = this.glintMode;
            this.group.glintColor.copy(this.glintColor);
            this.group.glintSpeed = this.glintSpeed;
            this.group.glintTransform.copy(this.glintTransform);
            this.group.lighting = this.lighting;
            this.group.orient = this.hasOrient ? copy(this.group.orient, this.orient) : null;
            this.group.offset = this.hasOffset ? copy(this.group.offset, this.offset) : null;
        }
    }

    private static class BOBJBonePose
    {
        private final BOBJBone bone;
        private final mchorse.bbs_mod.utils.pose.Transform transform = new mchorse.bbs_mod.utils.pose.Transform();
        private final Quaternionf orient = new Quaternionf();
        private final Vector3f offset = new Vector3f();
        private boolean hasOrient;
        private boolean hasOffset;
        private boolean visible;

        public BOBJBonePose(BOBJBone bone)
        {
            this.bone = bone;
        }

        public void capture()
        {
            this.transform.copy(this.bone.transform);
            this.visible = this.bone.visible;
            this.hasOrient = this.bone.orient != null;
            this.hasOffset = this.bone.offset != null;

            if (this.hasOrient) this.orient.set(this.bone.orient);
            if (this.hasOffset) this.offset.set(this.bone.offset);
        }

        public void restore()
        {
            this.bone.transform.copy(this.transform);
            this.bone.visible = this.visible;
            this.bone.orient = this.hasOrient ? copy(this.bone.orient, this.orient) : null;
            this.bone.offset = this.hasOffset ? copy(this.bone.offset, this.offset) : null;
        }
    }

    private static Quaternionf copy(Quaternionf target, Quaternionf source)
    {
        return target == null ? new Quaternionf(source) : target.set(source);
    }

    private static Vector3f copy(Vector3f target, Vector3f source)
    {
        return target == null ? new Vector3f(source) : target.set(source);
    }

    @Override
    protected void updateStencilMap(FormRenderingContext context)
    {
        ModelInstance model = this.getModel();

        if (model == null || model.model == null || context.stencilMap == null)
        {
            return;
        }

        model.fillStencilMap(context.stencilMap, this.form);

        if (this.form != null)
        {
            ModelIKDebug.renderStencil(context.stack, model.model, this.form, context.stencilMap, this.form);
        }

        if (this.form != null)
        {
            ModelPhysicsDebug.renderStencil(context.stack, model.model, this.form, context.stencilMap, this.form);
        }
    }

    @Override
    public void release()
    {
        FormPbr.release(this.form);
        super.release();
    }

    private void captureMatrices(ModelInstance model)
    {
        /* A failed render can skip renderBodyParts(), so never let its captured
         * bones leak into the next placement or a model that removed a bone. */
        this.bones.clear();
        model.captureMatrices(this.bones);
    }

    @Override
    public void renderBodyParts(FormRenderingContext context)
    {
        PoseStack world = context.world;
        boolean stackPushed = false;
        boolean worldPushed = false;

        context.stack.pushPose();
        stackPushed = true;

        if (world != null)
        {
            world.pushPose();
            worldPushed = true;
        }

        try
        {
            for (BodyPart part : this.form.parts.getAllTyped())
            {
                Matrix4f matrix = part.filterBoneMatrix(this.bones.get(part.bone.get()).matrix());
                boolean childStackPushed = false;
                boolean childWorldPushed = false;

                context.stack.pushPose();
                childStackPushed = true;

                if (world != null)
                {
                    world.pushPose();
                    childWorldPushed = true;
                }

                try
                {
                    if (matrix != null)
                    {
                        MatrixStackUtils.multiply(context.stack, matrix);

                        if (world != null)
                        {
                            MatrixStackUtils.multiply(world, matrix);
                        }
                    }
                    else
                    {
                        context.stack.mulPose(ROTATE_Y_180);

                        if (world != null)
                        {
                            world.mulPose(ROTATE_Y_180);
                        }
                    }

                    this.renderBodyPart(part, context);
                }
                finally
                {
                    try
                    {
                        if (childStackPushed)
                        {
                            context.stack.popPose();
                        }
                    }
                    finally
                    {
                        if (childWorldPushed)
                        {
                            world.popPose();
                        }
                    }
                }
            }
        }
        finally
        {
            this.bones.clear();

            try
            {
                if (stackPushed)
                {
                    context.stack.popPose();
                }
            }
            finally
            {
                if (worldPushed)
                {
                    world.popPose();
                }
            }
        }
    }

    @Override
    public void collectMatrices(IEntity entity, PoseStack stack, MatrixCache matrices, String prefix, float transition)
    {
        this.collectMatrices(entity, null, null, false, false, stack, matrices, prefix, transition);
    }

    @Override
    protected void collectMatricesWithAppliedStates(IEntity entity, Object simulationOwner, Matrix4f semanticBase, boolean allowWorldTargetOverrides, boolean allowWorldCollisions, PoseStack stack, MatrixCache matrices, String prefix, float transition)
    {
        this.bones.clear();
        this.ensureAnimator(transition);

        ModelInstance model = this.getModel();
        Matrix4f mm = new Matrix4f();
        Matrix4f oo = new Matrix4f();
        Matrix4f modelSemanticBase = null;

        if (semanticBase != null)
        {
            modelSemanticBase = new Matrix4f(semanticBase);
            this.applyTransforms(modelSemanticBase, transition);
            modelSemanticBase.rotate(ROTATE_Y_180);
        }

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

            /* Collect bones and add them to matrix list */
            if (this.animator != null && model != null)
            {
                /* Film placement-aware collection receives the exact semantic base and owner,
                 * so absolute target overrides and physics produce the same attachment bone as
                 * render3D. Legacy/UI collection keeps its isolated local IK-only behavior. */
                Object owner = simulationOwner == null ? this.uiSimulationOwner : simulationOwner;
                boolean reusePreviewPose = !this.rest && this.previewPoseSnapshot.restoreForMatrices(
                    owner,
                    entity,
                    model,
                    modelSemanticBase,
                    allowWorldTargetOverrides,
                    allowWorldCollisions,
                    transition
                );

                if (!reusePreviewPose)
                {
                    this.evaluateChannels(entity, model, transition);

                    if (!this.rest)
                    {
                        ModelConstraintsRuntime.apply(model);

                        this.applyIK(model, modelSemanticBase, allowWorldTargetOverrides);
                    }

                    /* Every matrix walk, including rest, gives contributors a turn before capture. */
                    model.form = this.form;
                    FormPoseEvents.MODEL_POSE.invoker().apply(this.form, entity, model, transition, null, FormPoseEvents.Pass.MATRICES);

                    if (!this.rest && modelSemanticBase != null)
                    {
                        this.physicsRuntime.apply(entity, owner, model, transition, modelSemanticBase, allowWorldTargetOverrides, allowWorldCollisions);
                    }
                }

                stack.mulPose(ROTATE_Y_180);
                this.captureMatrices(model);
            }

            for (Map.Entry<String, MatrixCacheEntry> entry : this.bones.entrySet())
            {
                Matrix4f matrix = new Matrix4f();
                Matrix4f o = new Matrix4f();

                stack.pushPose();
                try
                {
                    MatrixStackUtils.multiply(stack, entry.getValue().matrix());
                    matrix.set(stack.last().pose());
                }
                finally
                {
                    stack.popPose();
                }

                stack.pushPose();
                try
                {
                    MatrixStackUtils.multiply(stack, entry.getValue().origin());
                    o.set(stack.last().pose());
                }
                finally
                {
                    stack.popPose();
                }

                matrices.put(
                    StringUtils.combinePaths(prefix, entry.getKey()),
                    matrix,
                    o,
                    entry.getValue().rotationOffset(),
                    entry.getValue().evaluatedRotation()
                );
            }

            /* Recursively do the same thing with body parts */
            for (BodyPart part : this.form.parts.getAllTyped())
            {
                Form form = part.getForm();

                if (form != null)
                {
                    Matrix4f matrix = part.filterBoneMatrix(this.bones.get(part.bone.get()).matrix());

                    stack.pushPose();
                    try
                    {
                        Matrix4f childSemanticBase = modelSemanticBase == null ? null : new Matrix4f(modelSemanticBase);

                        if (matrix != null)
                        {
                            MatrixStackUtils.multiply(stack, matrix);

                            if (childSemanticBase != null)
                            {
                                childSemanticBase.mul(matrix);
                            }
                        }
                        else
                        {
                            stack.mulPose(ROTATE_Y_180);

                            if (childSemanticBase != null)
                            {
                                childSemanticBase.rotate(ROTATE_Y_180);
                            }
                        }

                        MatrixStackUtils.applyTransform(stack, part.transform.get());

                        if (childSemanticBase != null)
                        {
                            childSemanticBase.mul(part.transform.get().setupMatrix(new Matrix4f()));
                        }

                        FormUtilsClient.getRenderer(form).collectMatrices(
                            part.getRenderEntity(entity),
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
            this.bones.clear();
            stack.popPose();
        }
    }

    /**
     * Form-local displacement that drags the shadow under the model's perceived position: how far the
     * model has moved from its bind pose, counting BOTH the form's own transform (its keyframes) and
     * the anchor bone's root motion. Falls back to the base form-transform displacement when there's
     * no model or no anchor bone, so every form still shifts its shadow by its transform.
     */
    @Override
    public Vector3f getShadowDisplacement(IEntity entity, float transition)
    {
        return this.getShadowDisplacement(entity, null, null, false, false, transition);
    }

    @Override
    public Vector3f getShadowDisplacement(IEntity entity, Object simulationOwner, Matrix4f semanticBase, boolean allowWorldTargetOverrides, boolean allowWorldCollisions, float transition)
    {
        ModelInstance model = this.getModel();

        if (model == null)
        {
            return super.getShadowDisplacement(entity, transition);
        }

        String anchor = model.getAnchor();

        if (anchor == null || anchor.isEmpty())
        {
            return super.getShadowDisplacement(entity, transition);
        }

        MatrixCache matrices = semanticBase == null
            ? this.collectMatrices(entity, transition)
            : this.collectMatrices(entity, simulationOwner, semanticBase, allowWorldTargetOverrides, allowWorldCollisions, transition);
        MatrixCacheEntry currentEntry = matrices.get(anchor);
        Vector3f current = currentEntry == null || currentEntry.origin() == null
            ? null
            : currentEntry.origin().getTranslation(new Vector3f());
        Vector3f rest = this.sampleRestBoneOrigin(anchor);

        if (current == null || rest == null)
        {
            return super.getShadowDisplacement(entity, transition);
        }

        return current.sub(rest);
    }

    /** Capture a bone's bind-pose origin in the same scaled/model-axis frame as collected matrices. */
    private Vector3f sampleRestBoneOrigin(String bone)
    {
        ModelInstance model = this.getModel();

        if (model == null)
        {
            return null;
        }

        PoseStack stack = new PoseStack();

        stack.pushPose();
        stack.scale(model.getScale().x, model.getScale().y, model.getScale().z);

        model.model.resetPose();
        model.clearChannels();

        stack.mulPose(ROTATE_Y_180);
        this.captureMatrices(model);

        Vector3f result = null;
        MatrixCacheEntry entry = this.bones.get(bone);

        if (entry != null)
        {
            stack.pushPose();
            MatrixStackUtils.multiply(stack, entry.origin());
            result = stack.last().pose().getTranslation(new Vector3f());
            stack.popPose();
        }

        this.bones.clear();
        stack.popPose();

        return result;
    }

    @Override
    public void tick(IEntity entity)
    {
        this.ensureAnimator(0F);

        if (this.animator != null)
        {
            this.recordExternalTick();
            this.animator.update(entity);
        }
    }

    /**
     * Run the list thumbnail's owed animation ticks through the animator, the same path the
     * editor's 3D preview uses via {@link #tick(IEntity)}.
     */
    private void advanceUIAnimation(UIContext context)
    {
        StubEntity source = this.getUITickEntity();

        this.driveUIAnimation(this.pollUIAnimationTicks(context), () ->
        {
            source.update();
            this.tick(source);
        });
    }

    public void setRest(boolean rest)
    {
        if (this.rest == rest) return;
        this.rest = rest;
        this.invalidatePreviewPose();
    }

    public void invalidatePreviewPose()
    {
        this.previewPoseSnapshot.invalidate();
    }

    public static void applyFirstPersonArm(PoseStack stack, boolean mainHand)
    {
        float side = mainHand ? 1F : -1F;
        stack.translate(side * 0.64F, -0.6F, -0.72F);
        stack.mulPose(Axis.YP.rotationDegrees(side * 45F));
        stack.translate(side * -1F, 3.6F, 3.5F);
        stack.mulPose(Axis.ZP.rotationDegrees(side * 120F));
        stack.mulPose(Axis.XP.rotationDegrees(200F));
        stack.mulPose(Axis.YP.rotationDegrees(side * -135F));
        stack.translate(side * 5.6F, 0F, 0F);
    }
}
