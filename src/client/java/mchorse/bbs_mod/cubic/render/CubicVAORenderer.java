package mchorse.bbs_mod.cubic.render;

import mchorse.bbs_mod.BBSModClient;
import mchorse.bbs_mod.cubic.ModelInstance;
import mchorse.bbs_mod.cubic.data.model.Model;
import mchorse.bbs_mod.cubic.data.model.ModelGroup;
import mchorse.bbs_mod.cubic.render.vao.ModelVAO;
import mchorse.bbs_mod.cubic.render.vao.ModelVAORenderer;
import mchorse.bbs_mod.cubic.weld.WeldBinding;
import mchorse.bbs_mod.forms.FormTranslucentQueue;
import mchorse.bbs_mod.forms.forms.ModelForm;
import mchorse.bbs_mod.forms.forms.utils.FormMaterial;
import mchorse.bbs_mod.forms.renderers.utils.FormMaterialLevels;
import mchorse.bbs_mod.forms.renderers.utils.FormOverlay;
import mchorse.bbs_mod.forms.renderers.utils.FormPbr;
import mchorse.bbs_mod.utils.colors.Color;
import net.minecraft.client.renderer.texture.OverlayTexture;
import com.mojang.blaze3d.systems.RenderSystem;
import mchorse.bbs_mod.graphics.texture.Texture;
import mchorse.bbs_mod.obj.shapes.ShapeKeys;
import mchorse.bbs_mod.resources.Link;
import mchorse.bbs_mod.ui.framework.elements.utils.StencilMap;
import mchorse.bbs_mod.utils.MathUtils;
import mchorse.bbs_mod.utils.interps.Lerps;
import net.minecraft.client.renderer.ShaderInstance;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.LightTexture;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

public class CubicVAORenderer extends CubicCubeRenderer
{
    private ShaderInstance program;
    private ModelInstance model;
    private Function<String, Link> textureResolver;
    private final List<FormTranslucentQueue.DrawCommand> glintCommands = new ArrayList<>();
    private final List<ImmediateDraw> immediateDraws = new ArrayList<>();
    private final Map<String, Texture> textureCache = new HashMap<>();

    /** Whether any base geometry of this model went into the deferred queue (see renderGlint). */
    private boolean deferredBase;

    /**
     * Non-null puts the renderer in hybrid mode (a welded model): these groups — and any group with no baked VAO —
     * fall through to the CPU immediate path so their welded cubes can deform against a live neighbour, while every
     * other group still rides its VAO on the GPU. Null keeps the plain all-VAO behaviour for unwelded models.
     */
    private Set<ModelGroup> weldedGroups;

    public CubicVAORenderer(ShaderInstance program, ModelInstance model, int light, int overlay, StencilMap stencilMap, ShapeKeys shapeKeys, Function<String, Link> textureResolver)
    {
        super(light, overlay, stencilMap, shapeKeys);

        this.program = program;
        this.model = model;
        this.textureResolver = textureResolver;
        this.setMaterialVisibility((material) -> FormMaterialLevels.materialVisible(model.form instanceof ModelForm form ? form : null, material));
    }

    public void setWeldedGroups(Set<ModelGroup> weldedGroups)
    {
        this.weldedGroups = weldedGroups;
    }

    /* Hybrid mode's two halves can run as separate walks: the VAO groups every pass (they ride the GPU),
     * the CPU groups only when the welded-geometry cache misses. The CPU set is decided once per rebuild
     * and handed in, so both walks agree on which bones are which even when the seams' live state has
     * since moved on to another pose (the cache serving an older pose than the last capture). */
    private Set<ModelGroup> cpuGroups;
    private boolean drawVaoGroups = true;
    private boolean emitCpuGroups = true;

    public void setCpuGroups(Set<ModelGroup> cpuGroups)
    {
        this.cpuGroups = cpuGroups;
    }

    public void setHybridPasses(boolean drawVaoGroups, boolean emitCpuGroups)
    {
        this.drawVaoGroups = drawVaoGroups;
        this.emitCpuGroups = emitCpuGroups;
    }

    /** Whether the group tessellates on the CPU in hybrid mode: a welded bone whose seam bends, or a bone with no VAO. */
    public boolean isCpuGroup(ModelGroup group)
    {
        if (this.cpuGroups != null)
        {
            return this.cpuGroups.contains(group);
        }

        Map<String, ModelVAO> groupVaos = this.model.getVaos().get(group);

        /* A welded bone tessellates on the CPU only while its seam actually bends — at rest it rides
         * its VAO like everything else. Groups with no VAO (shape-keyed meshes) always render immediate. */
        boolean welded = this.weldedGroups.contains(group) && WeldBinding.hasActiveSeam(this.welds, group);

        return welded || groupVaos == null || groupVaos.isEmpty();
    }

    @Override
    public boolean renderGroup(BufferBuilder builder, PoseStack stack, ModelGroup group, Model model)
    {
        Map<String, ModelVAO> groupVaos = this.model.getVaos().get(group);

        if (this.weldedGroups != null)
        {
            if (this.isCpuGroup(group))
            {
                return this.emitCpuGroups && super.renderGroup(builder, stack, group, model);
            }

            if (!this.drawVaoGroups)
            {
                return false;
            }
        }

        if (groupVaos == null || groupVaos.isEmpty() || !group.isVisible())
        {
            return false;
        }

        float groupR = this.r * group.color.r;
        float groupG = this.g * group.color.g;
        float groupB = this.b * group.color.b;
        float groupA = this.a * group.color.a;
        int groupLight = this.light;

        if (this.stencilMap != null)
        {
            groupLight = this.stencilMap.increment ? group.index : 0;
        }
        else
        {
            int u = (int) Lerps.lerp(groupLight & '\uffff', LightTexture.FULL_BLOCK, MathUtils.clamp(group.lighting, 0F, 1F));
            int v = groupLight >> 16 & '\uffff';

            groupLight = u | v << 16;
        }

        ModelForm form = this.model.form instanceof ModelForm modelForm ? modelForm : null;

        /* Resolve each material once per model draw. The render pass may visit the same material
         * from many groups, especially in high-face-count multi-texture models. */
        for (Map.Entry<String, ModelVAO> entry : groupVaos.entrySet())
        {
            String material = entry.getKey();

            if (!this.materialVisibility.test(material) || !FormMaterialLevels.materialVisible(form, material))
            {
                continue;
            }

            float r = groupR;
            float g = groupG;
            float b = groupB;
            float a = groupA;
            int light = groupLight;
            Color overlayColor = null;
            boolean cull = this.model.isCulling();
            int culling = FormMaterialLevels.materialCulling(form, material);

            if (culling != FormMaterial.CULLING_MODEL)
            {
                cull = culling == FormMaterial.CULLING_ON;
            }

            if (this.stencilMap == null && form != null)
            {
                Color tint = FormMaterialLevels.materialColor(form, material);

                if (tint != null)
                {
                    r *= tint.r;
                    g *= tint.g;
                    b *= tint.b;
                    a *= tint.a;
                }

                float glow = FormMaterialLevels.materialGlow(form, material);
                int u = (int) Lerps.lerp(light & '\uffff', LightTexture.FULL_BLOCK, glow);
                light = u | (light >> 16 & '\uffff') << 16;
                if (this.overlay == OverlayTexture.NO_OVERLAY)
                {
                    overlayColor = FormOverlay.combine(form, material, group);
                }
            }

            int overlay = overlayColor == null ? this.overlay : 0;
            int overlayArgb = overlayColor == null ? 0 : overlayColor.getARGBColor();
            Texture texture = this.resolveTexture(material);

            if (texture == null)
            {
                texture = BBSModClient.getTextures().getLastBound();
            }

            Matrix4f modelView = ModelVAORenderer.captureModelView(stack);
            Matrix3f normalMat = new Matrix3f(stack.last().normal());

            if (FormTranslucentQueue.needsSplit(this.program, this.stencilMap, texture, a))
            {
                this.deferredBase = true;

                if (texture != null)
                {
                    BBSModClient.getTextures().bindTexture(texture);
                }

                int previousOverlay = overlayColor == null ? -1 : FormOverlay.bind(overlayColor);
                try
                {
                    this.setCulling(cull);
                    FormTranslucentQueue.setPassMode(this.program, FormTranslucentQueue.PASS_OPAQUE);
                    ModelVAORenderer.render(this.program, entry.getValue(), modelView, normalMat, r, g, b, a, light, overlay);
                }
                finally
                {
                    FormTranslucentQueue.setPassMode(this.program, FormTranslucentQueue.PASS_SINGLE);
                    this.setCulling(this.model.isCulling());
                    if (previousOverlay != -1) FormOverlay.unbind(previousOverlay);
                }
                FormTranslucentQueue.add(new FormTranslucentQueue.ModelVAOCommand(entry.getValue(), texture,
                    modelView, normalMat, r, g, b, a, light, overlay, cull).overlayColor(overlayColor));
            }
            else if (FormTranslucentQueue.needsWholeDefer(this.program, this.stencilMap, texture, a))
            {
                ShaderInstance program = this.program;

                this.deferredBase = true;

                if (texture != null && texture.hasTranslucency())
                {
                    FormTranslucentQueue.add(new FormTranslucentQueue.ModelVAOCommand(entry.getValue(),
                        () -> program, FormTranslucentQueue.PASS_TEX_OPAQUE, true, texture, modelView,
                        normalMat, r, g, b, a, light, overlay, cull).overlayColor(overlayColor));
                    FormTranslucentQueue.add(new FormTranslucentQueue.ModelVAOCommand(entry.getValue(),
                        () -> program, FormTranslucentQueue.PASS_TEX_TRANSLUCENT, true, texture, modelView,
                        normalMat, r, g, b, a, light, overlay, cull).overlayColor(overlayColor));
                }
                else
                {
                    FormTranslucentQueue.add(new FormTranslucentQueue.ModelVAOCommand(entry.getValue(),
                        () -> program, FormTranslucentQueue.PASS_SINGLE, true, texture, modelView,
                        normalMat, r, g, b, a, light, overlay, cull).overlayColor(overlayColor));
                }
            }
            else
            {
                this.immediateDraws.add(new ImmediateDraw(new Appearance(texture, cull, overlayArgb),
                    new ModelVAORenderer.BatchDraw(entry.getValue(), modelView, normalMat, r, g, b, a, light, overlay),
                    a >= 1F && (texture == null || !texture.hasTranslucency())));
            }
        }

        this.collectGlint(stack, group, model, groupVaos, groupLight);

        return false;
    }

    /**
     * Submit every collected glint only after the model's complete base pass. This keeps
     * RenderType state changes from affecting later bones and places world glint after any
     * deferred translucent base commands.
     *
     * <p>When the base pass drew immediately, the glint must draw immediately too. The queue is
     * only flushed again once the world pass has returned, and the overlay's {@code GL_EQUAL}
     * depth test rejects every fragment as soon as the projection differs from the one the base
     * geometry was drawn with — which reads as the glint vanishing entirely outside the editor
     * preview, where the queue is suspended and everything already draws immediately.</p>
     */
    public void renderGlint()
    {
        this.renderImmediateBatches();

        for (FormTranslucentQueue.DrawCommand command : this.glintCommands)
        {
            if (this.deferredBase)
            {
                FormTranslucentQueue.add(command);
            }
            else
            {
                command.draw();
                command.release();
            }
        }

        this.glintCommands.clear();
        this.deferredBase = false;
    }

    private Texture resolveTexture(String material)
    {
        if (this.textureResolver == null)
        {
            return null;
        }

        if (this.textureCache.containsKey(material))
        {
            return this.textureCache.get(material);
        }

        Link link = this.textureResolver.apply(material);
        Texture texture = link == null ? null : BBSModClient.getTextures().getTexture(link);
        ModelForm form = this.model.form instanceof ModelForm modelForm ? modelForm : null;
        texture = FormPbr.resolveAlbedo(form, material, link, texture);

        this.textureCache.put(material, texture);

        return texture;
    }

    /**
     * Opaque model geometry can be reordered by texture without changing the visible result. If
     * a UI/immediate path contains translucent entries, retain traversal order and only merge
     * adjacent entries so alpha compositing keeps its historical order.
     */
    private void renderImmediateBatches()
    {
        if (this.immediateDraws.isEmpty())
        {
            return;
        }

        boolean opaque = true;

        for (ImmediateDraw draw : this.immediateDraws)
        {
            if (!draw.opaque())
            {
                opaque = false;
                break;
            }
        }

        if (opaque)
        {
            Map<Appearance, List<ModelVAORenderer.BatchDraw>> batches = new LinkedHashMap<>();

            for (ImmediateDraw draw : this.immediateDraws)
            {
                batches.computeIfAbsent(draw.appearance(), (key) -> new ArrayList<>()).add(draw.draw());
            }

            for (Map.Entry<Appearance, List<ModelVAORenderer.BatchDraw>> entry : batches.entrySet())
            {
                this.renderImmediateBatch(entry.getKey(), entry.getValue());
            }
        }
        else
        {
            Appearance currentAppearance = null;
            List<ModelVAORenderer.BatchDraw> batch = new ArrayList<>();

            for (ImmediateDraw draw : this.immediateDraws)
            {
                if (!batch.isEmpty() && !draw.appearance().equals(currentAppearance))
                {
                    this.renderImmediateBatch(currentAppearance, batch);
                    batch = new ArrayList<>();
                }

                currentAppearance = draw.appearance();
                batch.add(draw.draw());
            }

            this.renderImmediateBatch(currentAppearance, batch);
        }

        this.immediateDraws.clear();
    }

    private void setCulling(boolean cull)
    {
        if (cull) RenderSystem.enableCull();
        else RenderSystem.disableCull();
    }

    private void renderImmediateBatch(Appearance appearance, List<ModelVAORenderer.BatchDraw> batch)
    {
        if (appearance == null || batch.isEmpty())
        {
            return;
        }

        if (appearance.texture() != null)
        {
            BBSModClient.getTextures().bindTexture(appearance.texture());
        }

        int previous = appearance.overlayArgb() == 0 ? -1 : FormOverlay.bind(Color.rgba(appearance.overlayArgb()));
        this.setCulling(appearance.cull());

        try
        {
            ModelVAORenderer.renderBatch(this.program, batch);
        }
        finally
        {
            this.setCulling(this.model.isCulling());
            if (previous != -1) FormOverlay.unbind(previous);
        }
    }

    private record Appearance(Texture texture, boolean cull, int overlayArgb)
    {}

    private record ImmediateDraw(Appearance appearance, ModelVAORenderer.BatchDraw draw, boolean opaque)
    {}

    /**
     * Captures the bone's second pass without changing render state during base rendering.
     *
     * <p>Skipped while picking — the stencil pass encodes bone indices into the buffer,
     * and an extra draw would corrupt which bone a click resolves to.</p>
     */
    private void collectGlint(PoseStack stack, ModelGroup group, Model model, Map<String, ModelVAO> groupVaos, int light)
    {
        if (group.glintMode == 0 || this.stencilMap != null)
        {
            return;
        }

        if (group.glintMode == mchorse.bbs_mod.forms.forms.Form.GLINT_EDGE)
        {
            this.collectEdgeGlint(stack, group, model, light);

            return;
        }

        Matrix4f modelView = ModelVAORenderer.captureModelView(stack);
        Matrix3f normalMat = new Matrix3f(stack.last().normal());

        for (Map.Entry<String, ModelVAO> entry : groupVaos.entrySet())
        {
            ModelForm form = this.model.form instanceof ModelForm modelForm ? modelForm : null;
            if (!this.materialVisibility.test(entry.getKey()) || !FormMaterialLevels.materialVisible(form, entry.getKey())) continue;
            ModelVAO vao = entry.getValue();
            this.glintCommands.add(new FormTranslucentQueue.GlintVAOCommand(
                group.glintMode, group.glintSpeed, group.glintColor, group.glintTransform,
                vao, modelView, normalMat, light, this.overlay));
        }
    }

    /** Edge intensity is view-dependent, so bake that one cheap CPU pass per enabled bone. */
    private void collectEdgeGlint(PoseStack stack, ModelGroup group, Model model, int light)
    {
        Matrix4f modelView = ModelVAORenderer.captureModelView(stack);
        BufferBuilder builder = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.NEW_ENTITY);
        CubicGlintCubeRenderer renderer = new CubicGlintCubeRenderer(light, this.overlay, this.shapeKeys,
            group.glintMode, null, GlintRenderState.getViewOrigin(modelView));
        PoseStack localStack = new PoseStack();

        /* GPU edge geometry stays in the VAO group frame. Model-root weld deformation
         * belongs to the CPU bake and must not be applied to this local helper. */
        renderer.setMaterialForm(this.model.form instanceof ModelForm form ? form : null);
        renderer.setMaterialVisibility(this.materialVisibility);
        /* The base VAO stores cube/mesh vertices in group-local space and applies the bone
         * matrix in the shader. Generate the edge pass in that same space and draw it with
         * the captured base matrix. Baking the bone matrix on the CPU produced slightly
         * different depth bits, so GL_EQUAL passed only over a direction-dependent arc. */
        renderer.renderGroup(builder, localStack, group, model);
        renderer.finish(builder);

        MeshData mesh = builder.build();

        if (mesh != null)
        {
            Vector3f origin = modelView.getTranslation(new Vector3f());

            this.glintCommands.add(new FormTranslucentQueue.GlintMeshCommand(
                group.glintMode, group.glintSpeed, group.glintColor,
                !group.glintTransform.isDefault(), mesh, modelView, origin));
        }
    }

}
