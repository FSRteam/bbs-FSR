package mchorse.bbs_mod.cubic;
import mchorse.bbs_mod.utils.profiler.BBSProfiler;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.LightTexture;
import mchorse.bbs_mod.utils.interps.Lerps;
import org.lwjgl.opengl.GL11;
import mchorse.bbs_mod.forms.renderers.utils.FormPbr;
import mchorse.bbs_mod.forms.renderers.utils.FormOverlay;
import mchorse.bbs_mod.forms.renderers.utils.FormMaterialLevels;
import mchorse.bbs_mod.forms.renderers.utils.RenderFrame;
import mchorse.bbs_mod.forms.forms.utils.FormMaterial;
import mchorse.bbs_mod.cubic.render.CubicMaterialRenderer;
import com.mojang.blaze3d.systems.RenderSystem;
import mchorse.bbs_mod.BBSModClient;
import mchorse.bbs_mod.bobj.BOBJBone;
import mchorse.bbs_mod.client.BBSRendering;
import mchorse.bbs_mod.client.BBSShaders;
import mchorse.bbs_mod.cubic.data.animation.Animations;
import mchorse.bbs_mod.cubic.data.model.Model;
import mchorse.bbs_mod.cubic.data.model.ModelGroup;
import mchorse.bbs_mod.cubic.data.model.ModelMesh;
import mchorse.bbs_mod.cubic.jem.CemAnimation;
import mchorse.bbs_mod.cubic.model.ArmorSlot;
import mchorse.bbs_mod.cubic.model.ArmorType;
import mchorse.bbs_mod.cubic.model.View;
import mchorse.bbs_mod.cubic.model.ModelSetupQueue;
import mchorse.bbs_mod.cubic.model.bobj.BOBJModel;
import mchorse.bbs_mod.cubic.model.config.ModelConfig;
import mchorse.bbs_mod.cubic.render.CubicCubeRenderer;
import mchorse.bbs_mod.cubic.render.CubicGlintCubeRenderer;
import mchorse.bbs_mod.cubic.render.CubicMatrixRenderer;
import mchorse.bbs_mod.cubic.render.CubicRenderer;
import mchorse.bbs_mod.cubic.render.CubicVAOBuilderRenderer;
import mchorse.bbs_mod.cubic.render.CubicVAORenderer;
import mchorse.bbs_mod.cubic.render.GlintRenderState;
import mchorse.bbs_mod.cubic.render.WeldGeometryCache;
import mchorse.bbs_mod.cubic.render.vao.BOBJModelVAO;
import mchorse.bbs_mod.cubic.render.vao.ModelVAO;
import mchorse.bbs_mod.cubic.render.vao.ModelVAORenderer;
import mchorse.bbs_mod.cubic.physics.ModelPhysicsRuntime;
import mchorse.bbs_mod.cubic.weld.ModelWeld;
import mchorse.bbs_mod.cubic.weld.WeldBinding;
import mchorse.bbs_mod.data.types.MapType;
import mchorse.bbs_mod.forms.forms.ModelForm;
import mchorse.bbs_mod.forms.FormTranslucentQueue;
import mchorse.bbs_mod.graphics.texture.Texture;
import mchorse.bbs_mod.forms.renderers.utils.MatrixCache;
import mchorse.bbs_mod.obj.shapes.ShapeKeys;
import mchorse.bbs_mod.resources.Link;
import mchorse.bbs_mod.ui.framework.elements.utils.StencilMap;
import mchorse.bbs_mod.utils.MathUtils;
import mchorse.bbs_mod.utils.colors.Color;
import mchorse.bbs_mod.utils.joml.Matrices;
import mchorse.bbs_mod.utils.pose.Pose;
import mchorse.bbs_mod.utils.pose.Transform;
import net.minecraft.client.renderer.ShaderInstance;
import com.mojang.blaze3d.shaders.Uniform;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.math.Axis;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

public class ModelInstance implements IModelInstance
{
    private Link modelFile;

    private static final Quaternionf ROTATE_Y_180 = Axis.YP.rotationDegrees(180F);

    /** The frame the seams and the CPU bake are computed in: the model's root, camera-independent. */
    private static final PoseStack ROOT = new PoseStack();

    public final String id;
    public IModel model;
    public Animations animations;

    /** The live OptiFine CEM program of a .jem model, or null for every other kind. */
    public CemAnimation cemAnimation;

    /** The quirks the loader worked around while reading this model, printed against its name. */
    public final List<String> warnings = new ArrayList<>();

    /** The model's intrinsic texture from its loader; {@link ModelConfig#texture} overrides it when set. */
    public Link baseTexture;

    /**
     * Per-material default textures, loaded from the model's {@code textures/<material>/}
     * folders (or synthesized as a 1x1 swatch for flat-color materials). Keyed by material
     * name; the empty key is the model's default texture. Used as the static fallback for a
     * material when no animation track overrides it - see {@link #getMaterialTexture}.
     */
    public Map<String, Link> materialTextures = new HashMap<>();

    /** Ordered, distinct list of material names present on the model (for the editor and resolution). */
    public List<String> materials = new ArrayList<>();

    /** The model's {@code config.json} as an editable value tree; the instance reads every setting from here. */
    public final ModelConfig config;

    /** Welds resolved against the model (groups/cubes/corners). Built lazily on first render, kept across frames. */
    private List<WeldBinding> weldBindings;

    /** Every group that takes part in a weld, derived from the bindings once. */
    private Set<ModelGroup> weldedGroups;

    /** The baked CPU half of a welded model, keyed by pose — see {@link WeldGeometryCache}. */
    private final WeldGeometryCache weldCache = new WeldGeometryCache();

    /** Whether the VAO bake skipped some groups (shape-keyed meshes) — those render immediate via the hybrid path. */
    private boolean partialVaos;

    public transient ModelForm form;

    /* The channels token: which (form, entity, transition, frame, pose version) the asset's
     * pose currently holds. The instance is one globally cached asset per model id, so the
     * token must live HERE — two forms sharing a model overwrite each other's pose, and each
     * write re-stamps it. See ModelFormRenderer#evaluateChannels. */
    private Object channelsForm;
    private Object channelsEntity;
    private float channelsTransition;
    private long channelsEpoch;
    private int channelsPoseVersion;
    private boolean channelsValid;

    public boolean matchesChannels(Object form, Object entity, float transition, long epoch, int poseVersion)
    {
        return this.channelsValid
            && this.channelsForm == form
            && this.channelsEntity == entity
            && Float.compare(this.channelsTransition, transition) == 0
            && this.channelsEpoch == epoch
            && this.channelsPoseVersion == poseVersion;
    }

    public void stampChannels(Object form, Object entity, float transition, long epoch, int poseVersion)
    {
        this.channelsForm = form;
        this.channelsEntity = entity;
        this.channelsTransition = transition;
        this.channelsEpoch = epoch;
        this.channelsPoseVersion = poseVersion;
        this.channelsValid = true;
    }

    public void clearChannels()
    {
        this.channelsValid = false;
        this.channelsForm = null;
        this.channelsEntity = null;
    }


    /** Per group, the geometry split into one VAO per material name (empty key = default texture). */
    private Map<ModelGroup, Map<String, ModelVAO>> vaos = new HashMap<>();
    private CubicMatrixRenderer matrixRenderer;
    private PoseStack matrixStack = new PoseStack();

    public ModelInstance(String id, IModel model, Animations animations, Link texture)
    {
        this.id = id;
        this.model = model;
        this.animations = animations;
        this.baseTexture = texture;
        this.config = new ModelConfig(id);
    }

    @Override
    public IModel getModel()
    {
        return this.model;
    }

    @Override
    public Pose getSneakingPose()
    {
        return this.config.getSneakingPose();
    }

    @Override
    public Map<String, String> getProceduralBones()
    {
        return this.config.proceduralBones.get();
    }

    @Override
    public Pose getDefaultPose()
    {
        return this.config.getDefaultPose();
    }

    @Override
    public Animations getAnimations()
    {
        return this.animations;
    }

    public Map<ModelGroup, Map<String, ModelVAO>> getVaos()
    {
        return this.vaos;
    }

    /** Welds resolved against this model, built once. Empty when the model declares none or isn't cubic. */
    public List<WeldBinding> getWeldBindings()
    {
        if (this.weldBindings == null)
        {
            this.weldBindings = new ArrayList<>();
            this.weldedGroups = new HashSet<>();

            if (this.model instanceof Model model)
            {
                for (ModelWeld weld : this.config.getWelds())
                {
                    WeldBinding binding = WeldBinding.resolve(model, weld);

                    if (binding != null)
                    {
                        this.weldBindings.add(binding);
                        this.weldedGroups.add(binding.sourceGroup);
                        this.weldedGroups.add(binding.targetGroup);
                    }
                }
            }
        }

        return this.weldBindings;
    }

    /**
     * Re-resolve welds after the config's weld list was edited: drop the cached bindings (rebuilt on the
     * next render) and refresh the config's derived caches so the new welds take effect.
     */
    public void invalidateWelds()
    {
        this.weldBindings = null;
        this.weldedGroups = null;
        this.weldCache.invalidate();
        this.config.rebuild();
    }

    /**
     * Resolve a material's static default texture: the per-material texture loaded
     * from {@code textures/<material>/} if present, otherwise the supplied fallback
     * (the form/model default texture). Animation tracks layer on top of this at
     * render time (handled by the caller), so this only covers the non-animated default.
     */
    public Link getMaterialTexture(String material, Link fallback)
    {
        Link link = this.materialTextures.get(material);

        return link != null ? link : fallback;
    }

    public String getAnchor()
    {
        String anchor = this.model.getAnchor();
        String anchorGroup = this.config.anchor.get();

        if (anchorGroup.isEmpty() && !anchor.isEmpty())
        {
            return anchor;
        }

        return anchorGroup;
    }

    public void applyConfig(MapType data)
    {
        if (data == null)
        {
            return;
        }

        this.config.fromData(data);
    }

    /* Config accessors — the instance reads all of these from {@link #config}. */

    public Link getTexture()
    {
        Link texture = this.config.getTexture();

        return texture != null ? texture : this.baseTexture;
    }

    public Vector3f getScale()
    {
        return this.config.scale.get();
    }

    public float getUiScale()
    {
        return this.config.uiScale.get();
    }

    public boolean isProcedural()
    {
        return this.config.procedural.get();
    }

    public boolean isCulling()
    {
        return this.config.culling.get();
    }

    public String getPoseGroup()
    {
        String group = this.config.poseGroup.get();

        return group.isEmpty() ? this.id : group;
    }

    public View getView()
    {
        return this.config.getView();
    }

    public Set<String> getDisabledBones()
    {
        return this.config.disabledBones.get();
    }

    public Map<String, String> getFlippedParts()
    {
        return this.config.getFlippedParts();
    }

    public Map<ArmorType, ArmorSlot> getArmorSlots()
    {
        return this.config.getArmorSlots();
    }

    public List<ArmorSlot> getItemsMain()
    {
        return this.config.getItemsMain();
    }

    public List<ArmorSlot> getItemsOff()
    {
        return this.config.getItemsOff();
    }

    public ArmorSlot getFpMain()
    {
        return this.config.getFpMain();
    }

    public ArmorSlot getFpOffhand()
    {
        return this.config.getFpOffhand();
    }

    public void setup()
    {
        /* Setup also runs on the asset loader; mutable physics caches belong to the render thread. */
        if (RenderSystem.isOnRenderThread())
        {
            ModelPhysicsRuntime.invalidate(this.id);
        }
        else
        {
            ModelSetupQueue.add(() -> ModelPhysicsRuntime.invalidate(this.id));
        }

        if (this.model instanceof BOBJModel model)
        {
            ModelSetupQueue.add(model::setup);
        }

        /* A welded or shape-keyed model still builds VAOs: only its welded bones and shape-keyed groups render
         * on the immediate (CPU) path, the rest ride their VAOs on the GPU (see {@link #renderHybrid}). */
        if (this.model instanceof Model model)
        {
            boolean bake = !this.config.onCpu.get();

            this.partialVaos = bake && this.hasShapeKeyedGroups(model);

            if (bake)
            {
                ModelSetupQueue.add(() ->
                {
                    CubicRenderer.processRenderModel(new CubicVAOBuilderRenderer(this.vaos), null, new PoseStack(), model);
                });
            }
        }
    }

    /** Whether some group carries shape-keyed meshes — the VAO builder skips those, so the render is hybrid. */
    private boolean hasShapeKeyedGroups(Model model)
    {
        for (ModelGroup group : model.getAllGroups())
        {
            for (ModelMesh mesh : group.meshes)
            {
                if (!mesh.data.isEmpty())
                {
                    return true;
                }
            }
        }

        return false;
    }

    public boolean isVAORendered()
    {
        /* A welded or shape-keyed model builds VAOs too, but renders through the hybrid path — external
         * callers (shader choice, etc.) must still treat it as non-VAO, so report false for those. */
        if (!this.getWeldBindings().isEmpty() || this.partialVaos)
        {
            return false;
        }

        return !this.vaos.isEmpty() || this.model instanceof BOBJModel;
    }

    public void delete()
    {
        for (Map<String, ModelVAO> groupVaos : this.vaos.values())
        {
            for (ModelVAO value : groupVaos.values())
            {
                value.delete();
            }
        }

        this.vaos.clear();
        this.weldCache.delete();
    }

    /* Rendering */

    public void fillStencilMap(StencilMap stencilMap, ModelForm form)
    {
        for (RigBone bone : this.model.getRigBones())
        {
            stencilMap.addPicking(form, this.getPickingBone(form, bone.getBoneName()));
        }
    }

    private String getPickingBone(ModelForm form, String bone)
    {
        if (form != null && form.pickingOverrides.get() instanceof MapType map)
        {
            String string = map.getString(bone);

            if (!string.trim().isEmpty())
            {
                return string;
            }
        }

        return this.config.getPickingOverrides().getOrDefault(bone, bone);
    }

    public void captureMatrices(MatrixCache bones)
    {
        BBSProfiler.count(BBSProfiler.Section.CAPTURE_MATRICES);

        if (this.model instanceof Model model)
        {
            if (this.matrixRenderer == null || this.matrixRenderer.matrices.size() != model.getAllGroupKeys().size())
            {
                this.matrixRenderer = new CubicMatrixRenderer(model);
            }

            CubicMatrixRenderer renderer = this.matrixRenderer;
            PoseStack stack = this.getMatrixStack();

            renderer.reset();
            CubicRenderer.processRenderModel(renderer, null, stack, model);

            for (ModelGroup group : model.getAllGroups())
            {
                Matrix4f matrix = new Matrix4f(renderer.matrices.get(group.index));
                Matrix4f origin = new Matrix4f(renderer.origins.get(group.index));

                matrix.translate(
                    group.initial.translate.x / 16,
                    group.initial.translate.y / 16,
                    group.initial.translate.z / 16
                );
                matrix.rotateY(MathUtils.PI);
                origin.translate(
                    group.initial.translate.x / 16,
                    group.initial.translate.y / 16,
                    group.initial.translate.z / 16
                );
                origin.rotateY(MathUtils.PI);
                bones.putEvaluated(group.id, matrix, origin, evaluatedChannelRotation(group.current, group.orient, true));
            }
        }
        else if (this.model instanceof BOBJModel model)
        {
            model.getArmature().setupMatrices();

            for (BOBJBone orderedBone : model.getArmature().orderedBones)
            {
                Matrix4f matrix = new Matrix4f();
                Matrix4f origin = new Matrix4f();

                matrix.rotateY(MathUtils.PI).mul(orderedBone.mat);
                origin.rotateY(MathUtils.PI).mul(orderedBone.originMat);
                bones.putEvaluated(orderedBone.name, matrix, origin, evaluatedChannelRotation(orderedBone.transform, orderedBone.orient, false));
            }
        }
    }

    private static Vector3f evaluatedChannelRotation(Transform current, Quaternionf orient, boolean degrees)
    {
        if (current.rotationMode == Transform.RotationMode.QUATERNION)
        {
            return null;
        }

        Vector3f radians = degrees
            ? new Vector3f(
                MathUtils.toRad(current.rotate.x),
                MathUtils.toRad(current.rotate.y),
                MathUtils.toRad(current.rotate.z)
            )
            : new Vector3f(current.rotate);

        if (orient != null)
        {
            Quaternionf channels = Matrices.toQuaternionZYXRadians(radians.x, radians.y, radians.z);

            if (Math.abs(channels.dot(orient)) < 0.9999F)
            {
                return null;
            }
        }

        return radians;
    }

    private PoseStack getMatrixStack()
    {
        if (!this.matrixStack.clear())
        {
            this.matrixStack = new PoseStack();
        }
        else
        {
            this.matrixStack.setIdentity();
        }

        return this.matrixStack;
    }

    public void render(PoseStack stack, Supplier<ShaderInstance> program, Color color, int light, int overlay, StencilMap stencilMap, ShapeKeys keys, Function<String, Link> textureResolver)
    {
        ShaderInstance shader = program.get();

        if (this.model instanceof Model model)
        {
            List<WeldBinding> bindings = this.getWeldBindings();

            /* Welds and partially-baked (shape-keyed) models mix VAO and immediate rendering; a partial
             * model whose VAOs aren't baked yet falls through to the plain CPU path below. */
            if (!bindings.isEmpty() || (this.partialVaos && !this.vaos.isEmpty()))
            {
                this.renderHybrid(stack, shader, color, light, overlay, stencilMap, keys, textureResolver, model, bindings);
            }
            else if (this.isVAORendered())
            {
                CubicVAORenderer renderProcessor = new CubicVAORenderer(shader, this, light, overlay, stencilMap, keys, textureResolver);

                renderProcessor.setColor(color.r, color.g, color.b, color.a);
                CubicRenderer.processRenderModel(renderProcessor, null, stack, model);
                renderProcessor.renderGlint();
            }
            else
            {
                this.renderHybrid(stack, shader, color, light, overlay, stencilMap, keys, textureResolver, model, bindings);
            }
        }
        else if (this.model instanceof BOBJModel model)
        {
            List<BOBJModelVAO> vaos = model.getVaos();

            if (!vaos.isEmpty())
            {
                stack.pushPose();
                stack.mulPose(ROTATE_Y_180);

                model.getArmature().setupMatrices();

                /* All meshes of one BOBJ share a single armature, so judge the pose change once per
                 * draw instead of re-walking every bone for every material mesh. */
                Matrix4f[] armatureMatrices = model.getArmature().matrices;
                boolean armatureChanged = this.hasBOBJArmatureChanged(vaos, armatureMatrices);
                /* Lazy shared snapshot: copied once when the first deferred command needs it, then
                 * reused by every other command of this draw — the live matrices array keeps moving
                 * with the next animation frame. */
                Matrix4f[] deferredArmature = null;
                boolean deferredSnapshotTaken = false;
                /* Material -> resolved texture, resolved once per draw (a mesh name is its material). */
                Map<String, Texture> textures = new HashMap<>();
                List<BOBJModelVAO.BatchDraw> batch = new ArrayList<>();
                Texture batchTexture = null;
                Color batchOverlay = null;
                boolean batchCull = this.isCulling();
                ModelForm modelForm = this.form instanceof ModelForm form ? form : null;

                for (BOBJModelVAO vao : vaos)
                {
                    String material = vao.data.mesh.name;
                    if (!FormMaterialLevels.materialVisible(modelForm, material)) continue;
                    Texture texture = this.resolveBOBJTexture(textures, textureResolver, material);
                    Color tint = stencilMap == null && modelForm != null ? FormMaterialLevels.materialColor(modelForm, material) : null;
                    float r = color.r * (tint == null ? 1F : tint.r);
                    float g = color.g * (tint == null ? 1F : tint.g);
                    float b = color.b * (tint == null ? 1F : tint.b);
                    float alpha = color.a * (tint == null ? 1F : tint.a);
                    int materialLight = light;
                    if (stencilMap == null && modelForm != null)
                    {
                        int u = (int) Lerps.lerp(light & 0xffff,
                            LightTexture.FULL_BLOCK, FormMaterialLevels.materialGlow(modelForm, material));
                        materialLight = u | (light & 0xffff0000);
                    }
                    Color materialOverlay = stencilMap == null && overlay == OverlayTexture.NO_OVERLAY
                        ? FormOverlay.combine(modelForm, material, null) : null;
                    int materialOverlayUv = materialOverlay == null ? overlay : 0;
                    boolean materialCull = this.isCulling();
                    int culling = FormMaterialLevels.materialCulling(modelForm, material);
                    if (culling != FormMaterial.CULLING_MODEL) materialCull = culling == FormMaterial.CULLING_ON;

                    vao.updateMesh(stencilMap, armatureMatrices, armatureChanged);
                    Matrix4f modelView = ModelVAORenderer.captureModelView(stack);
                    Matrix3f normalMat = new Matrix3f(stack.last().normal());

                    if (FormTranslucentQueue.needsSplit(shader, stencilMap, texture, alpha))
                    {
                        this.renderBOBJBatch(shader, batchTexture, batch, stencilMap, batchOverlay, batchCull);

                        int previousOverlay = materialOverlay == null ? -1 : FormOverlay.bind(materialOverlay);
                        boolean previousCull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
                        try
                        {
                            if (materialCull) RenderSystem.enableCull(); else RenderSystem.disableCull();
                            if (texture != null) BBSModClient.getTextures().bindTexture(texture);
                            FormTranslucentQueue.setPassMode(shader, FormTranslucentQueue.PASS_OPAQUE);
                            vao.render(shader, modelView, normalMat, r, g, b, alpha, stencilMap, materialLight, materialOverlayUv);
                        }
                        finally
                        {
                            FormTranslucentQueue.setPassMode(shader, FormTranslucentQueue.PASS_SINGLE);
                            if (previousCull) RenderSystem.enableCull(); else RenderSystem.disableCull();
                            if (previousOverlay != -1) FormOverlay.unbind(previousOverlay);
                        }

                        if (!deferredSnapshotTaken)
                        {
                            deferredArmature = vao.snapshotArmature();
                            deferredSnapshotTaken = true;
                        }

                        FormTranslucentQueue.add(new FormTranslucentQueue.BOBJCommand(vao,
                            deferredArmature, vao.getUploadCount(), texture, modelView, normalMat,
                            r, g, b, alpha, materialLight, materialOverlayUv, materialCull).overlayColor(materialOverlay));
                    }
                    else if (FormTranslucentQueue.needsWholeDefer(shader, stencilMap, texture, alpha))
                    {
                        this.renderBOBJBatch(shader, batchTexture, batch, stencilMap, batchOverlay, batchCull);

                        ShaderInstance capturedShader = shader;

                        if (!deferredSnapshotTaken)
                        {
                            deferredArmature = vao.snapshotArmature();
                            deferredSnapshotTaken = true;
                        }

                        int uploadCount = vao.getUploadCount();

                        if (texture != null && texture.hasTranslucency())
                        {
                            FormTranslucentQueue.add(new FormTranslucentQueue.BOBJCommand(vao,
                                () -> capturedShader, FormTranslucentQueue.PASS_TEX_OPAQUE, true,
                                deferredArmature, uploadCount, texture, modelView, normalMat,
                                r, g, b, alpha, materialLight, materialOverlayUv, materialCull).overlayColor(materialOverlay));
                            FormTranslucentQueue.add(new FormTranslucentQueue.BOBJCommand(vao,
                                () -> capturedShader, FormTranslucentQueue.PASS_TEX_TRANSLUCENT, true,
                                deferredArmature, uploadCount, texture, modelView, normalMat,
                                r, g, b, alpha, materialLight, materialOverlayUv, materialCull).overlayColor(materialOverlay));
                        }
                        else
                        {
                            FormTranslucentQueue.add(new FormTranslucentQueue.BOBJCommand(vao,
                                () -> capturedShader, FormTranslucentQueue.PASS_SINGLE, true,
                                deferredArmature, uploadCount, texture, modelView, normalMat,
                                r, g, b, alpha, materialLight, materialOverlayUv, materialCull).overlayColor(materialOverlay));
                        }
                    }
                    else
                    {
                        /* Same-texture continuation only: an immediate mesh keeps the traversal
                         * order of translucent mixes, while opaque runs could regroup freely. */
                        if (!batch.isEmpty() && (texture != batchTexture || batchCull != materialCull
                            || (batchOverlay == null ? 0 : batchOverlay.getARGBColor()) != (materialOverlay == null ? 0 : materialOverlay.getARGBColor())))
                        {
                            this.renderBOBJBatch(shader, batchTexture, batch, stencilMap, batchOverlay, batchCull);
                        }

                        batchTexture = texture;
                        batchOverlay = materialOverlay == null ? null : materialOverlay.copy();
                        batchCull = materialCull;
                        batch.add(new BOBJModelVAO.BatchDraw(vao, modelView, normalMat,
                            r, g, b, alpha, materialLight, materialOverlayUv));
                    }
                }

                this.renderBOBJBatch(shader, batchTexture, batch, stencilMap, batchOverlay, batchCull);

                stack.popPose();
            }
        }
    }

    /**
     * Model-level armature change decision for BOBJ rendering. Every mesh of the model was last
     * uploaded from the same shared armature, so the first mesh whose remembered snapshot differs
     * marks the pose changed for all of them — no mesh then skips the skinning its neighbours do.
     */
    private boolean hasBOBJArmatureChanged(List<BOBJModelVAO> vaos, Matrix4f[] armatureMatrices)
    {
        for (BOBJModelVAO vao : vaos)
        {
            if (vao.hasBOBJArmatureChanged(armatureMatrices))
            {
                return true;
            }
        }

        return false;
    }

    private Texture resolveBOBJTexture(Map<String, Texture> textures, Function<String, Link> textureResolver, String material)
    {
        if (textureResolver == null)
        {
            return null;
        }

        if (textures.containsKey(material))
        {
            return textures.get(material);
        }

        Link link = textureResolver.apply(material);
        Texture texture = link == null ? null : BBSModClient.getTextures().getTexture(link);

        texture = FormPbr.resolveAlbedo(this.form instanceof ModelForm modelForm ? modelForm : null, material, link, texture);
        textures.put(material, texture);

        return texture;
    }

    /**
     * Flush the pending immediate meshes under one shared shader lifetime. A null texture keeps
     * whatever is bound — matching the old path, which fell back to the last bound texture.
     */
    private void renderBOBJBatch(ShaderInstance shader, Texture texture, List<BOBJModelVAO.BatchDraw> batch, StencilMap stencilMap, Color overlay, boolean cull)
    {
        if (batch.isEmpty())
        {
            return;
        }

        if (texture != null)
        {
            BBSModClient.getTextures().bindTexture(texture);
        }

        int previousOverlay = overlay == null ? -1 : FormOverlay.bind(overlay);
        boolean previousCull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        try
        {
            if (cull) RenderSystem.enableCull(); else RenderSystem.disableCull();
            BOBJModelVAO.renderBatch(shader, stencilMap, batch);
        }
        finally
        {
            if (previousCull) RenderSystem.enableCull(); else RenderSystem.disableCull();
            if (previousOverlay != -1) FormOverlay.unbind(previousOverlay);
            batch.clear();
        }
    }

    /**
     * Draws the glint of every bone that has one, as a pass over the model following the
     * model's own render.
     *
     * <p>Runs once per glint mode: this path packs the whole model into one buffer and one
     * draw, so a mode can only be communicated to the shader for the batch as a whole.
     * Modes with no bones cost nothing. Skipped entirely while picking, where an extra
     * draw would corrupt the bone the stencil buffer reports.</p>
     *
     * <p>Scroll speed is likewise per batch rather than per bone here — the first bone of
     * each mode sets it. The VAO path, which is what nearly every model takes, keeps speed
     * per bone; this fallback only runs for models that can't be baked into VAOs.</p>
     *
     * @param restrictTo bones to consider, or {@code null} for the whole model. The hybrid
     *                   path passes the bones that rendered on the CPU, since the rest
     *                   already drew their glint with their VAO.
     */
    private void renderGlintImmediate(PoseStack stack, Model model, int light, int overlay, StencilMap stencilMap, ShapeKeys keys, Set<ModelGroup> restrictTo)
    {
        if (stencilMap != null)
        {
            return;
        }

        this.renderGlintPasses(stack, model, light, overlay, keys, restrictTo);
    }

    private void renderGlintPasses(PoseStack stack, Model model, int light, int overlay, ShapeKeys keys, Set<ModelGroup> restrictTo)
    {
        List<WeldBinding> bindings = this.getWeldBindings();
        boolean welded = !bindings.isEmpty();
        boolean captured = false;
        Matrix4f callerPosition = new Matrix4f(stack.last().pose());
        Matrix3f callerNormal = new Matrix3f(stack.last().normal());

        for (int mode = 1; mode <= 3; mode++)
        {
            for (int transformMode = 0; transformMode < 2; transformMode++)
            {
                boolean transformed = transformMode == 1;
                Set<ModelGroup> batchGroups = new HashSet<>();
                float speed = 0F;
                Color color = null;

                for (ModelGroup group : model.getAllGroups())
                {
                    if (group.isVisible() && group.glintMode == mode
                        && (restrictTo == null || restrictTo.contains(group))
                        && group.glintTransform.isDefault() != transformed)
                    {
                        if (batchGroups.isEmpty())
                        {
                            speed = group.glintSpeed;
                            color = group.glintColor;
                        }

                        batchGroups.add(group);
                    }
                }

                if (batchGroups.isEmpty())
                {
                    continue;
                }

                Matrix4f modelView = new Matrix4f(RenderSystem.getModelViewMatrix());
                Vector3f viewOrigin = GlintRenderState.getViewOrigin(modelView);
                CubicGlintCubeRenderer processor;

                if (welded)
                {
                    /* The base cache can hit a pose whose live seams were last captured for
                     * another view. Refresh that pose in the same ROOT frame as its bake. */
                    if (!captured)
                    {
                        this.captureWelds(bindings, ROOT, model, light, overlay, null, keys);
                        captured = true;
                    }

                    processor = new CubicGlintCubeRenderer(light, overlay, keys, mode, batchGroups, viewOrigin)
                    {
                        private final Vector3f presentedPosition = new Vector3f();
                        private final Vector3f presentedNormal = new Vector3f();

                        @Override
                        protected float getVertexAlpha(float x, float y, float z, Vector3f normal)
                        {
                            /* Preserve the existing caller-baked Fresnel frame, including
                             * nonuniform scale, without changing shared ROOT patch normals. */
                            callerPosition.transformPosition(this.presentedPosition.set(x, y, z));
                            callerNormal.transform(this.presentedNormal.set(normal));
                            return super.getVertexAlpha(this.presentedPosition.x, this.presentedPosition.y,
                                this.presentedPosition.z, this.presentedNormal);
                        }
                    };
                    processor.setWelds(bindings);
                    modelView.mul(callerPosition);
                }
                else
                {
                    processor = new CubicGlintCubeRenderer(light, overlay, keys, mode, batchGroups, viewOrigin);
                }

                processor.setMaterialForm(this.form instanceof ModelForm form ? form : null);

                BufferBuilder builder = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.NEW_ENTITY);

                CubicRenderer.processRenderModel(processor, builder, welded ? ROOT : stack, model);

                MeshData mesh = builder.build();

                if (mesh != null)
                {
                    Vector3f origin = welded ? modelView.getTranslation(new Vector3f())
                        : modelView.transformPosition(stack.last().pose().getTranslation(new Vector3f()));

                    FormTranslucentQueue.add(new FormTranslucentQueue.GlintMeshCommand(
                        mode, speed, color, transformed, mesh, modelView, origin));
                }
            }
        }
    }

    /**
     * Draw the CPU bake. Two-pass translucency when needed: the opaque texels draw now and write
     * depth, the semi-transparent ones replay from a retained vertex buffer when the frame's
     * translucent queue flushes.
     *
     * <p>{@code cached} is the welded-geometry cache entry holding the bake, or null for the owned
     * path. The distinction is the buffer's lifetime: a cached buffer is only BORROWED by the queue —
     * it must stay untouched until the flush, which its owner guarantees by never rebuilding a lent
     * entry within the frame (see {@link WeldGeometryCache}) and by not closing it here. An owned
     * buffer (a throwaway upload of {@code mesh}) is handed over and freed by the flush.</p>
     *
     * <p>{@code mesh} is only read when {@code cached} is null. {@code rootFrame} says which frame
     * that mesh is in: the hybrid bake is in {@link #ROOT}, so an owned fallback buffer must be drawn
     * with the explicit model-view passed in, while the plain CPU path baked straight into the caller's
     * frame — which is exactly what the global model-view already describes — and keeps drawing the
     * mesh directly, as it did before this cache existed.</p>
     */
    private void drawMaterialGeometry(WeldGeometryCache.Entry geometry, boolean owned,
        ShaderInstance shader, Matrix4f modelView, Matrix3f normalMat, StencilMap stencilMap,
        Texture texture, float alpha, Color overlay, boolean cull)
    {
        if (texture != null) BBSModClient.getTextures().bindTexture(texture);
        int previousOverlay = overlay == null ? -1 : FormOverlay.bind(overlay);
        boolean previousCull = GL11.glIsEnabled(GL11.GL_CULL_FACE);

        try
        {
            if (cull) RenderSystem.enableCull(); else RenderSystem.disableCull();
            Uniform normal = shader.getUniform("NormalMat");
            if (normal != null) normal.set(normalMat);
            this.drawImmediate(null, geometry, shader, modelView, normalMat,
                modelView.transformPosition(new Vector3f()), stencilMap, texture, alpha, true, owned, overlay, cull);
        }
        finally
        {
            if (previousCull) RenderSystem.enableCull(); else RenderSystem.disableCull();
            if (previousOverlay != -1) FormOverlay.unbind(previousOverlay);
        }
    }

    private void drawImmediate(MeshData mesh, WeldGeometryCache.Entry cached, ShaderInstance shader,
        Matrix4f modelView, Matrix3f normalMat, Vector3f origin, StencilMap stencilMap, Texture texture,
        float alpha, boolean rootFrame, boolean ownsCachedBuffer, Color colorOverlay, boolean cull)
    {
        boolean bbsModelShader = shader != null && shader.getUniform("PassMode") != null;
        boolean split = FormTranslucentQueue.needsSplit(shader, stencilMap, texture, alpha);
        boolean whole = !split && FormTranslucentQueue.needsWholeDefer(shader, stencilMap, texture, alpha);
        boolean owned = cached == null || ownsCachedBuffer;

        /* The plain CPU path baked straight into the caller's frame, which is exactly what the global
         * model-view already describes — so a single direct draw stays exactly as it was, with no GL
         * buffer to create and free. Only the ROOT-frame hybrid bake needs one. */
        if (cached == null && owned && !rootFrame && !split && !whole)
        {
            drawWithStableModelColor(mesh, shader, bbsModelShader);

            return;
        }

        VertexBuffer buffer;

        if (cached == null)
        {
            buffer = new VertexBuffer(VertexBuffer.Usage.STATIC);
            buffer.bind();
            buffer.upload(mesh);
        }
        else
        {
            buffer = cached.buffer();
            buffer.bind();
        }

        if (!split && !whole)
        {
            /* The ring was full, so this ROOT-frame bake is a throwaway: drawn here, freed here. */
            drawWithStableModelColor(buffer, shader, modelView, bbsModelShader);
            VertexBuffer.unbind();
            if (owned) buffer.close();

            return;
        }

        if (split)
        {
            if (normalMat != null && shader.getUniform("NormalMat") != null)
            {
                shader.getUniform("NormalMat").set(normalMat);
            }

            FormTranslucentQueue.setPassMode(shader, FormTranslucentQueue.PASS_OPAQUE);
            drawWithStableModelColor(buffer, shader, modelView, bbsModelShader);
            FormTranslucentQueue.setPassMode(shader, FormTranslucentQueue.PASS_SINGLE);
        }

        VertexBuffer.unbind();

        if (!owned)
        {
            /* Handed to the queue: the cache must not rebuild this entry again this frame. */
            cached.lentEpoch = BBSRendering.getSceneFrameId();
        }

        if (split)
        {
            /* Depth stays on: this is solid geometry, so its semi-transparent texels must occlude
             * the ones behind them inside the same model. */
            FormTranslucentQueue.add(new FormTranslucentQueue.VertexBufferCommand(buffer, () -> shader,
                FormTranslucentQueue.PASS_TRANSLUCENT, true, texture, modelView, normalMat,
                origin, cull, null, null, owned).overlayColor(colorOverlay));
        }
        else if (texture != null && texture.hasTranslucency())
        {
            /* Keep texture-opaque texels as the depth/blend base for faded overlays. Both commands
             * share one buffer, so only the second may free it at the flush. */
            FormTranslucentQueue.add(new FormTranslucentQueue.VertexBufferCommand(buffer, () -> shader,
                FormTranslucentQueue.PASS_TEX_OPAQUE, true, texture, modelView, normalMat,
                origin, cull, null, null, false).overlayColor(colorOverlay));
            FormTranslucentQueue.add(new FormTranslucentQueue.VertexBufferCommand(buffer, () -> shader,
                FormTranslucentQueue.PASS_TEX_TRANSLUCENT, true, texture, modelView, normalMat,
                origin, cull, null, null, owned).overlayColor(colorOverlay));
        }
        else
        {
            FormTranslucentQueue.add(new FormTranslucentQueue.VertexBufferCommand(buffer, () -> shader,
                FormTranslucentQueue.PASS_SINGLE, true, texture, modelView, normalMat,
                origin, cull, null, null, owned).overlayColor(colorOverlay));
        }
    }

    /**
     * BBS model vertices already contain the complete form/bone tint. Keep the global shader colour
     * neutral while vanilla's buffer helpers copy it into {@code ColorModulator}; otherwise a UI or
     * glint draw that left a zero channel behind darkens the whole model when its alpha changes.
     */
    private static void drawWithStableModelColor(MeshData mesh, ShaderInstance shader, boolean bbsModelShader)
    {
        float[] previous = bbsModelShader ? RenderSystem.getShaderColor().clone() : null;

        if (bbsModelShader)
        {
            RenderSystem.setShaderColor(1F, 1F, 1F, 1F);
        }

        try
        {
            BufferUploader.drawWithShader(mesh);
        }
        finally
        {
            if (previous != null)
            {
                RenderSystem.setShaderColor(previous[0], previous[1], previous[2], previous[3]);
            }
        }
    }

    private static void drawWithStableModelColor(VertexBuffer buffer, ShaderInstance shader,
        Matrix4f modelView, boolean bbsModelShader)
    {
        float[] previous = bbsModelShader ? RenderSystem.getShaderColor().clone() : null;

        if (bbsModelShader)
        {
            RenderSystem.setShaderColor(1F, 1F, 1F, 1F);
        }

        try
        {
            buffer.drawWithShader(modelView, RenderSystem.getProjectionMatrix(), shader);
        }
        finally
        {
            if (previous != null)
            {
                RenderSystem.setShaderColor(previous[0], previous[1], previous[2], previous[3]);
            }
        }
    }

    /**
     * First weld pass: capture the rigid world corners of every welded face with no drawing, then build the seams.
     * Runs a dedicated capture-only renderer that only touches welded cubes (and only their welded face's corners),
     * so it's a light matrix walk over the tree rather than a full per-vertex pass.
     */
    private void captureWelds(List<WeldBinding> bindings, PoseStack stack, Model model, int light, int overlay, StencilMap stencilMap, ShapeKeys keys)
    {
        for (WeldBinding binding : bindings)
        {
            for (WeldBinding.Layer layer : binding.layers)
            {
                layer.resetCapture();
            }
        }

        CubicCubeRenderer capture = new CubicCubeRenderer(light, overlay, stencilMap, keys);

        capture.setWelds(bindings);
        capture.setCaptureOnly(true);
        CubicRenderer.processRenderModel(capture, null, stack, model);

        for (WeldBinding binding : bindings)
        {
            for (WeldBinding.Layer layer : binding.layers)
            {
                layer.computeSeam();
            }
        }
    }

    /**
     * Hybrid render: bones with baked VAOs ride the GPU; only actively-bending welded bones and groups
     * with no VAO (shape-keyed meshes, or none baked yet) go through the immediate CPU path, where their
     * cubes deform against the seam or morph. A light capture pass fills the seams first — for picking
     * too, so the stencil matches the deformed geometry.
     *
     * <p>The CPU half is BAKED ONCE and kept on the GPU keyed by everything it depends on ({@link
     * #weldKey}): a hit skips both the capture and the tessellation, so the same buffer serves every
     * pass of the frame and every frame in which nothing moved. The bake is computed in {@link #ROOT}
     * — the model's own frame, camera- and caller-independent — so the caller's stack is folded into
     * the model-view at draw time instead of being baked into the vertices.</p>
     */
    private void renderHybrid(PoseStack stack, ShaderInstance shader, Color color, int light, int overlay, StencilMap stencilMap, ShapeKeys keys, Function<String, Link> textureResolver, Model model, List<WeldBinding> bindings)
    {
        Set<ModelGroup> weldedGroups = this.weldedGroups;

        /* The welded cubes draw from a CPU bake, so — outside picking and the Iris pipeline, which run their own
         * shader state — they go through the BBS model shader; the VAO bones use the same shader so both halves of
         * the model match. */
        boolean explicitWeld = stencilMap == null && !(BBSRendering.isIrisShadersEnabled() && BBSRendering.isRenderingWorld());
        ShaderInstance drawShader = explicitWeld ? BBSShaders.getModel() : shader;

        /* The bake is a function of the pose and the draw's own inputs: a miss redoes what used to happen every
         * pass — capture the seams, decide which bones bend, tessellate them. */
        long epoch = BBSRendering.getSceneFrameId();
        boolean cacheable = RenderFrame.isEnabled();
        long key = cacheable ? this.weldKey(model, keys, light, overlay, color, stencilMap) : 0L;
        WeldGeometryCache.Entry entry = cacheable ? this.weldCache.find(key) : null;
        Set<ModelGroup> cpuGroups;
        List<CubicMaterialRenderer.Batch> cpuBatches;

        if (entry == null)
        {
            BBSProfiler.begin(BBSProfiler.Timer.WELDS);

            try
            {
                if (!bindings.isEmpty()) this.captureWelds(bindings, ROOT, model, light, overlay, stencilMap, keys);
                cpuGroups = this.collectCpuGroups(model, bindings, weldedGroups);
                ModelForm modelForm = this.form instanceof ModelForm form ? form : null;

                try (CubicMaterialRenderer bake = new CubicMaterialRenderer(modelForm, cpuGroups, color, light, overlay, stencilMap, keys))
                {
                    bake.setWelds(bindings);
                    CubicRenderer.processRenderModel(bake, null, ROOT, model);
                    cpuBatches = bake.upload();
                }

                entry = cacheable ? this.weldCache.acquire(epoch) : null;

                if (entry != null)
                {
                    entry.close();
                    entry.key = key;
                    entry.cpuGroups = cpuGroups;
                    entry.materialBatches = cpuBatches;
                    entry.hasGeometry = !cpuBatches.isEmpty();
                    entry.valid = true;
                }
            }
            finally
            {
                BBSProfiler.end(BBSProfiler.Timer.WELDS);
            }
        }
        else
        {
            cpuGroups = entry.cpuGroups;
            cpuBatches = entry.materialBatches;
        }

        boolean cpuGeometry = !cpuBatches.isEmpty();

        /* The VAO bones ride the GPU every pass, in the caller's frame; the CPU set is the bake's, so the two
         * halves always agree on which bones are which — even when the cache serves a bake whose seams have
         * since been re-captured for another pose. */
        CubicVAORenderer renderProcessor = new CubicVAORenderer(drawShader, this, light, overlay, stencilMap, keys, textureResolver);

        renderProcessor.setColor(color.r, color.g, color.b, color.a);
        renderProcessor.setWelds(bindings);
        renderProcessor.setWeldedGroups(weldedGroups);
        renderProcessor.setCpuGroups(cpuGroups);
        renderProcessor.setHybridPasses(true, false);

        RenderSystem.setShader(() -> drawShader);

        Texture defaultTexture = BBSModClient.getTextures().getLastBound();
        CubicRenderer.processRenderModel(renderProcessor, null, stack, model);

        Matrix4f modelView = new Matrix4f(RenderSystem.getModelViewMatrix()).mul(stack.last().pose());
        Matrix3f normalMat = new Matrix3f(stack.last().normal());
        ModelForm modelForm = this.form instanceof ModelForm form ? form : null;
        Map<String, Texture> textures = new HashMap<>();

        for (CubicMaterialRenderer.Batch batch : cpuBatches)
        {
            String material = batch.key().material();
            Texture texture = this.resolveBOBJTexture(textures, textureResolver, material);
            if (texture == null) texture = defaultTexture;
            Color colorOverlay = stencilMap == null && overlay == OverlayTexture.NO_OVERLAY
                ? FormOverlay.combine(modelForm, material, batch.key().group()) : null;
            boolean cull = this.isCulling();
            int culling = FormMaterialLevels.materialCulling(modelForm, material);
            if (culling != FormMaterial.CULLING_MODEL) cull = culling == FormMaterial.CULLING_ON;

            this.drawMaterialGeometry(batch.geometry(), entry == null, drawShader, modelView, normalMat,
                stencilMap, texture, batch.alpha(), colorOverlay, cull);
            if (entry != null && batch.geometry().lentEpoch == epoch) entry.lentEpoch = epoch;
        }

        /* Both base paths must finish before either glint path changes RenderType state.
         * In the world, these commands are appended after any deferred base geometry. */
        renderProcessor.renderGlint();

        if (cpuGeometry)
        {
            this.renderGlintImmediate(stack, model, light, overlay, stencilMap, keys, cpuGroups);
        }
    }

    /**
     * What the CPU bake depends on: which bones ride a VAO (the rest of them are what the bake emits),
     * every bone's evaluated transform, colour and lighting (the pose the seams and the deformation come
     * from), the draw's light/overlay/colour, the shape keys, and the picking mode (which bakes stencil ids
     * into the light attribute). Anything here that a pass varies must be in the key, or a pass would be
     * served a bake made for another one.
     */
    private static int colorOverridesHash(Map<String, Color> colors)
    {
        int hash = 0;
        for (Map.Entry<String, Color> entry : colors.entrySet())
        {
            hash += entry.getKey().hashCode() ^ entry.getValue().getARGBColor();
        }
        return hash;
    }

    private long weldKey(Model model, ShapeKeys keys, int light, int overlay, Color color, StencilMap stencilMap)
    {
        long hash = weldPoseKey(this.vaos.size(), model.getAllGroups());

        if (this.form instanceof ModelForm form)
        {
            hash = hash * 31 + form.materials.appearanceHash();
            hash = hash * 31 + colorOverridesHash(form.materialColorOverrides);
            hash = hash * 31 + form.materialLightingOverrides.hashCode();
            hash = hash * 31 + form.materialVisibilityOverrides.hashCode();
            hash = hash * 31 + colorOverridesHash(form.materialOverlayOverrides);
            hash = hash * 31 + form.overlayColor.get().getARGBColor();
        }

        return weldDrawKey(hash, light, overlay, color.r, color.g, color.b, color.a,
            stencilMap == null ? 0 : (stencilMap.increment ? 2 : 1),
            keys == null ? 0 : keys.shapeKeys.hashCode());
    }

    /**
     * The pose half of the weld key: everything about the bones that the bake's vertices, seams and
     * normals are computed from. Kept apart from {@link #weldKey} — and free of any {@link ModelInstance}
     * state beyond the VAO count — so the weld-cache regression can build its own bones and prove that
     * dropping any single component changes the key. A key that lost one would keep serving geometry
     * baked for the previous pose, which is this cache's most dangerous silent failure.
     *
     * @param vaoCount how many bones ride a VAO. Which bones ride one decides which bones the CPU bake
     *                 must emit, and the VAO bake lands on a later tick than the first frames of a
     *                 spawn — so it is an input of the bake like any other. The map only ever grows, in
     *                 one atomic setup task, so its size is an exact generation counter.
     */
    static long weldPoseKey(int vaoCount, Collection<ModelGroup> groups)
    {
        long hash = 1125899906842597L;

        hash = hash * 31 + vaoCount;

        for (ModelGroup group : groups)
        {
            hash = hash * 31 + (group.isVisible() ? 1 : 0);
            hash = hash * 31 + poseHash(group.current);
            hash = hash * 31 + poseHash(group.initial);
            hash = hash * 31 + (group.orient == null ? 0 : group.orient.hashCode());
            hash = hash * 31 + (group.offset == null ? 0 : group.offset.hashCode());
            hash = hash * 31 + group.color.getARGBColor();
            hash = hash * 31 + group.overlay.getARGBColor();
            hash = hash * 31 + Float.floatToIntBits(group.lighting);
        }

        return hash;
    }

    /**
     * The draw-input half of the weld key, kept apart so the weld-cache regression can prove that
     * changing any single input changes the key — a key that dropped one component would silently
     * serve one pass the buffer baked for another.
     */
    static long weldDrawKey(long hash, int light, int overlay, float r, float g, float b, float a, int stencilMode, int shapeKeysHash)
    {
        hash = hash * 31 + light;
        hash = hash * 31 + overlay;
        hash = hash * 31 + Float.floatToIntBits(r);
        hash = hash * 31 + Float.floatToIntBits(g);
        hash = hash * 31 + Float.floatToIntBits(b);
        hash = hash * 31 + Float.floatToIntBits(a);
        hash = hash * 31 + stencilMode;
        hash = hash * 31 + shapeKeysHash;

        return hash;
    }

    /**
     * Pose hash of one bone: changes whenever any stored component changes, with no allocation. Upstream
     * calls {@code Transform.contentHash()} (added by an unrelated upstream commit, {@code 1826f4431});
     * FSR's {@link Transform} has no such method and the file lies outside this batch's write scope, so
     * the same field mixing is inlined here. {@code initial} is included on top of upstream's set: it is
     * the group's pivot and it enters the transform, and an included field can only cost a cache miss,
     * never serve a stale bake.
     */
    private static int poseHash(Transform transform)
    {
        int hash = transform.translate.hashCode();

        hash = 31 * hash + transform.scale.hashCode();
        hash = 31 * hash + transform.rotate.hashCode();
        hash = 31 * hash + transform.quat.hashCode();
        hash = 31 * hash + transform.rotationMode.ordinal();

        return hash;
    }

    /** Bones the immediate path will emit: visible bending welded bones, and visible bones with geometry but no VAO. */
    private Set<ModelGroup> collectCpuGroups(Model model, List<WeldBinding> bindings, Set<ModelGroup> weldedGroups)
    {
        Set<ModelGroup> groups = new HashSet<>();

        for (ModelGroup group : model.getAllGroups())
        {
            if (!group.isVisible() || (group.cubes.isEmpty() && group.meshes.isEmpty()))
            {
                continue;
            }

            Map<String, ModelVAO> groupVaos = this.vaos.get(group);

            if ((weldedGroups.contains(group) && WeldBinding.hasActiveSeam(bindings, group)) || groupVaos == null || groupVaos.isEmpty())
            {
                groups.add(group);
            }
        }

        return groups;
    }

    public Link getModelFile()
    {
        return this.modelFile;
    }

    public void setModelFile(Link modelFile)
    {
        this.modelFile = modelFile;
    }

    public boolean isEditable()
    {
        return this.modelFile != null;
    }

    public void rebakeGroups(Collection<ModelGroup> groups)
    {
        if (this.vaos.isEmpty() || !(this.model instanceof Model cubicModel))
        {
            return;
        }

        List<ModelGroup> rebaked = new ArrayList<>(groups);

        ModelSetupQueue.add(() ->
        {
            CubicVAOBuilderRenderer builder = new CubicVAOBuilderRenderer(this.vaos);
            PoseStack stack = new PoseStack();

            for (ModelGroup group : rebaked)
            {
                Map<String, ModelVAO> groupVaos = this.vaos.remove(group);

                if (groupVaos != null)
                {
                    for (ModelVAO vao : groupVaos.values())
                    {
                        vao.delete();
                    }
                }

                builder.renderGroup(null, stack, group, cubicModel);
            }
        });
    }
}
