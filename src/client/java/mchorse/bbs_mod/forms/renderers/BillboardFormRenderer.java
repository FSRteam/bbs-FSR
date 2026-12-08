package mchorse.bbs_mod.forms.renderers;

import com.mojang.blaze3d.systems.RenderSystem;
import mchorse.bbs_mod.BBSModClient;
import mchorse.bbs_mod.client.BBSRendering;
import mchorse.bbs_mod.client.BBSShaders;
import mchorse.bbs_mod.forms.forms.Form;
import mchorse.bbs_mod.forms.FormTranslucentQueue;
import mchorse.bbs_mod.forms.forms.BillboardForm;
import mchorse.bbs_mod.forms.renderers.utils.FormColorBlend;
import mchorse.bbs_mod.graphics.texture.Texture;
import mchorse.bbs_mod.forms.renderers.utils.FormOverlay;
import mchorse.bbs_mod.forms.renderers.utils.FramebufferDebug;
import mchorse.bbs_mod.resources.Link;
import mchorse.bbs_mod.ui.framework.UIContext;
import mchorse.bbs_mod.utils.MathUtils;
import mchorse.bbs_mod.utils.MatrixStackUtils;
import mchorse.bbs_mod.utils.Quad;
import mchorse.bbs_mod.utils.colors.Color;
import mchorse.bbs_mod.utils.colors.Colors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexBuffer;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.opengl.GL13;

import java.util.function.Supplier;

public class BillboardFormRenderer<T extends BillboardForm> extends FormRenderer<T>
{
    private static final Quad quad = new Quad();
    private static final Quad uvQuad = new Quad();

    private static final Matrix4f matrix = new Matrix4f();

    private final Color renderColor = new Color();
    private final PoseStack glintStack = new PoseStack();

    public BillboardFormRenderer(T form)
    {
        super(form);
    }

    @Override
    public void renderInUI(UIContext context, int x1, int y1, int x2, int y2)
    {
        PoseStack stack = context.batcher.getContext().pose();

        stack.pushPose();

        Matrix4f uiMatrix = ModelFormRenderer.getUIMatrix(context, x1, y1, x2, y2);

        this.applyTransforms(uiMatrix, context.getTransition());
        MatrixStackUtils.multiply(stack, uiMatrix);
        stack.translate(0F, 1F, 0F);
        stack.scale(1.5F, 1.5F, 1.5F);
        stack.scale(this.form.uiScale.get(), this.form.uiScale.get(), this.form.uiScale.get());

        VertexFormat format = DefaultVertexFormat.NEW_ENTITY;

        this.renderModel(format, GameRenderer::getRendertypeEntityTranslucentShader,
            stack,
            OverlayTexture.NO_OVERLAY, LightTexture.FULL_BRIGHT, Colors.WHITE,
            context.getTransition(), false, true
        );

        stack.popPose();
    }

    @Override
    public void render3D(FormRenderingContext context)
    {
        boolean shading = this.form.shading.get();

        if (BBSRendering.isIrisShadersEnabled())
        {
            shading = true;
        }

        VertexFormat format = shading ? DefaultVertexFormat.NEW_ENTITY : DefaultVertexFormat.POSITION_TEX_COLOR;
        Supplier<ShaderInstance> shader = this.getShader(context,
            shading ? GameRenderer::getRendertypeEntityTranslucentShader : GameRenderer::getPositionTexColorShader,
            shading ? BBSShaders::getPickerBillboardProgram : BBSShaders::getPickerBillboardNoShadingProgram
        );

        this.renderModel(format, shader, context.stack, context.overlay, context.light, context.color,
            context.getTransition(), !context.isPicking(), !context.isPicking());
    }

    protected Texture getTexture()
    {
        Link link = this.form.texture.get();

        return link == null ? null : BBSModClient.getTextures().getTexture(link);
    }

    private void renderModel(VertexFormat format, Supplier<ShaderInstance> shader, PoseStack matrices, int overlay,
        int light, int overlayColor, float transition, boolean defer, boolean renderGlint)
    {
        Texture texture = this.getTexture();

        if (texture == null)
        {
            return;
        }

        float w = texture.width;
        float h = texture.height;
        float ow = w;
        float oh = h;

        /* TL = top left, BR = bottom right*/
        Vector4f crop = this.form.crop.get();
        float uvTLx = crop.x / w;
        float uvTLy = crop.y / h;
        float uvBRx = 1 - crop.z / w;
        float uvBRy = 1 - crop.w / h;

        uvQuad.p1.set(uvTLx, uvTLy, 0);
        uvQuad.p2.set(uvBRx, uvTLy, 0);
        uvQuad.p3.set(uvTLx, uvBRy, 0);
        uvQuad.p4.set(uvBRx, uvBRy, 0);

        float uvFinalTLx = uvTLx;
        float uvFinalTLy = uvTLy;
        float uvFinalBRx = uvBRx;
        float uvFinalBRy = uvBRy;

        if (this.form.resizeCrop.get())
        {
            uvFinalTLx = uvFinalTLy = 0F;
            uvFinalBRx = uvFinalBRy = 1F;

            w = w - crop.x - crop.z;
            h = h - crop.y - crop.w;
        }

        /* Calculate quad's size (vertices, not UV) */
        float ratioX = w > h ? h / w : 1F;
        float ratioY = h > w ? w / h : 1F;
        float TLx = (uvFinalTLx - 0.5F) * ratioY;
        float TLy = -(uvFinalTLy - 0.5F) * ratioX;
        float BRx = (uvFinalBRx - 0.5F) * ratioY;
        float BRy = -(uvFinalBRy - 0.5F) * ratioX;

        quad.p1.set(TLx, TLy, 0);
        quad.p2.set(BRx, TLy, 0);
        quad.p3.set(TLx, BRy, 0);
        quad.p4.set(BRx, BRy, 0);

        float offsetX = this.form.offsetX.get();
        float offsetY = this.form.offsetY.get();
        float rotation = this.form.rotation.get();

        if (offsetX != 0F || offsetY != 0F || rotation != 0F)
        {
            float centerX = (crop.x + (ow - crop.z)) / 2F / ow;
            float centerY = (crop.y + (oh - crop.w)) / 2F / ow;

            matrix.identity()
                .translate(centerX, centerY, 0)
                .rotateZ(MathUtils.toRad(rotation))
                .translate(offsetX / ow, offsetY / oh, 0)
                .translate(-centerX, -centerY, 0);

            uvQuad.transform(matrix);
        }

        this.renderQuad(format, texture, shader, matrices, overlay, light, overlayColor, transition, defer, renderGlint);
    }

    private void renderQuad(VertexFormat format, Texture texture, Supplier<ShaderInstance> shader, PoseStack matrices,
        int overlay, int light, int overlayColor, float transition, boolean defer, boolean renderGlint)
    {
        BufferBuilder builder;
        Color color = this.renderColor.set(overlayColor, true);
        Matrix4f matrix = matrices.last().pose();
        PoseStack.Pose normal = matrices.last();

        FormColorBlend.blend(color, this.form.color.get(), this.form.additiveColor.get());

        if (this.form.billboard.get())
        {
            MatrixStackUtils.billboard(matrices);
        }

        GameRenderer gameRenderer = Minecraft.getInstance().gameRenderer;

        gameRenderer.lightTexture().turnOnLightLayer();
        gameRenderer.overlayTexture().setupOverlayColor();
        Color formOverlay = format == DefaultVertexFormat.NEW_ENTITY && overlay == OverlayTexture.NO_OVERLAY
            ? this.form.overlayColor.get() : null;
        if (formOverlay != null && formOverlay.a <= 0F) formOverlay = null;
        Color previousActiveOverlay = FormOverlay.setActive(formOverlay);
        int previousOverlayTexture = formOverlay == null ? -1 : FormOverlay.bind(formOverlay);
        if (formOverlay != null) overlay = 0;
        try
        {


            BBSModClient.getTextures().bindTexture(texture);
            RenderSystem.setShader(shader);

            if (FramebufferDebug.inside())
            {
                FramebufferDebug.log("billboard", "shader=" + FramebufferDebug.shader(RenderSystem.getShader())
                    + " shaded=" + (format == DefaultVertexFormat.NEW_ENTITY)
                    + " texture=" + texture.id + "/translucent=" + texture.hasTranslucency() + " alpha=" + color.a
                    + " light=" + light + " overlayActive=" + (formOverlay != null) + " defer=" + defer
                    + " | " + FramebufferDebug.bindings());
            }

            RenderSystem.activeTexture(GL13.GL_TEXTURE0);
            RenderSystem.bindTexture(texture.id);
            texture.setFilterMipmap(this.form.linear.get(), this.form.mipmap.get());
            builder = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, format);

            this.fillQuad(format, builder, matrix, color, overlay, light, normal);

            RenderSystem.defaultBlendFunc();
            RenderSystem.enableBlend();
            boolean linear = this.form.linear.get();
            boolean mipmap = this.form.mipmap.get();
            boolean translucent = texture.hasTranslucency() || color.a < 1F || linear || mipmap;

            if (defer && translucent && FormTranslucentQueue.isActive())
            {
                VertexBuffer buffer = new VertexBuffer(VertexBuffer.Usage.STATIC);
                buffer.bind();
                buffer.upload(builder.buildOrThrow());
                VertexBuffer.unbind();

                ShaderInstance capturedShader = RenderSystem.getShader();
                Matrix4f modelView = new Matrix4f(RenderSystem.getModelViewMatrix());
                Vector3f origin = modelView.transformPosition(matrix.getTranslation(new Vector3f()));
                Vector3f planeNormal = FormTranslucentQueue.quadPlaneNormal(modelView, matrix);

                FormTranslucentQueue.add(new FormTranslucentQueue.VertexBufferCommand(buffer,
                    () -> capturedShader, texture, modelView, null, origin, planeNormal, true,
                    () ->
                    {
                        RenderSystem.activeTexture(GL13.GL_TEXTURE0);
                        RenderSystem.bindTexture(texture.id);
                        texture.setFilterMipmap(linear, mipmap);
                    },
                    () ->
                    {
                        RenderSystem.activeTexture(GL13.GL_TEXTURE0);
                        RenderSystem.bindTexture(texture.id);
                        texture.setFilterMipmap(false, false);
                    }));
            }
            else
            {
                BufferUploader.drawWithShader(builder.buildOrThrow());
            }

            if (FramebufferDebug.inside())
            {
                FramebufferDebug.log("billboard", "after draw | " + FramebufferDebug.bindings());
                FramebufferDebug.log("billboard", "after draw | " + FramebufferDebug.glState());
                FramebufferDebug.log("billboard", "after draw | " + FramebufferDebug.samplers());
            }

            if (renderGlint)
            {
                this.renderGlint(format, matrix, overlay, light, normal);
            }

            RenderSystem.activeTexture(GL13.GL_TEXTURE0);
            RenderSystem.bindTexture(texture.id);
            texture.setFilterMipmap(false, false);

        }
        finally
        {
            FormOverlay.restoreActive(previousActiveOverlay);
            if (previousOverlayTexture != -1) FormOverlay.unbind(previousOverlayTexture);
            gameRenderer.lightTexture().turnOffLightLayer();
            gameRenderer.overlayTexture().teardownOverlayColor();
        }
    }

    /**
     * Draws the form's glint over the quad, reusing the same geometry with the glint's own
     * color and shader.
     *
     * <p>Only possible while shading is on: the glint shader reads normals, which the
     * unshaded vertex format doesn't carry.</p>
     */
    private void renderGlint(VertexFormat format, Matrix4f matrix, int overlay, int light, PoseStack.Pose normal)
    {
        int mode = this.form.glintMode.get();

        if (mode == Form.GLINT_OFF || format != DefaultVertexFormat.NEW_ENTITY)
        {
            return;
        }

        /* Billboard vertices are transformed on the CPU as they enter the buffer. Compose
         * the layer transform into that local matrix before emission; applying it in the
         * shader would rotate camera-relative coordinates around the camera/world origin. */
        this.glintStack.setIdentity();
        this.glintStack.last().pose().set(matrix);
        this.glintStack.last().normal().set(normal.normal());
        MatrixStackUtils.applyTransform(this.glintStack, this.form.glintTransform.get());

        BufferBuilder glintBuilder = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.NEW_ENTITY);
        Color color = this.form.glintColor.get();

        this.fillQuad(DefaultVertexFormat.NEW_ENTITY, glintBuilder, this.glintStack.last().pose(), color, overlay, light, this.glintStack.last());

        Matrix4f modelView = new Matrix4f(RenderSystem.getModelViewMatrix());
        Vector3f origin = modelView.transformPosition(this.glintStack.last().pose().getTranslation(new Vector3f()));

        FormGlintRenderer.renderMesh(this.form, glintBuilder.buildOrThrow(), origin);
    }

    /** Both faces of the billboard, wound so each is visible from its own side. */
    private void fillQuad(VertexFormat format, VertexConsumer builder, Matrix4f matrix, Color color, int overlay, int light, PoseStack.Pose normal)
    {
        /* Front */
        this.fill(format, builder, matrix, quad.p3.x, quad.p3.y, color, uvQuad.p3.x, uvQuad.p3.y, overlay, light, normal, 1F);
        this.fill(format, builder, matrix, quad.p2.x, quad.p2.y, color, uvQuad.p2.x, uvQuad.p2.y, overlay, light, normal, 1F);
        this.fill(format, builder, matrix, quad.p1.x, quad.p1.y, color, uvQuad.p1.x, uvQuad.p1.y, overlay, light, normal, 1F);

        this.fill(format, builder, matrix, quad.p3.x, quad.p3.y, color, uvQuad.p3.x, uvQuad.p3.y, overlay, light, normal, 1F);
        this.fill(format, builder, matrix, quad.p4.x, quad.p4.y, color, uvQuad.p4.x, uvQuad.p4.y, overlay, light, normal, 1F);
        this.fill(format, builder, matrix, quad.p2.x, quad.p2.y, color, uvQuad.p2.x, uvQuad.p2.y, overlay, light, normal, 1F);

        /* Back */
        this.fill(format, builder, matrix, quad.p1.x, quad.p1.y, color, uvQuad.p1.x, uvQuad.p1.y, overlay, light, normal, -1F);
        this.fill(format, builder, matrix, quad.p2.x, quad.p2.y, color, uvQuad.p2.x, uvQuad.p2.y, overlay, light, normal, -1F);
        this.fill(format, builder, matrix, quad.p3.x, quad.p3.y, color, uvQuad.p3.x, uvQuad.p3.y, overlay, light, normal, -1F);

        this.fill(format, builder, matrix, quad.p2.x, quad.p2.y, color, uvQuad.p2.x, uvQuad.p2.y, overlay, light, normal, -1F);
        this.fill(format, builder, matrix, quad.p4.x, quad.p4.y, color, uvQuad.p4.x, uvQuad.p4.y, overlay, light, normal, -1F);
        this.fill(format, builder, matrix, quad.p3.x, quad.p3.y, color, uvQuad.p3.x, uvQuad.p3.y, overlay, light, normal, -1F);
    }

    private void fill(VertexFormat format, VertexConsumer consumer, Matrix4f matrix, float x, float y, Color color, float u, float v, int overlay, int light, PoseStack.Pose normal, float nz)
    {
        if (format == DefaultVertexFormat.POSITION_TEX_COLOR)
        {
            consumer.addVertex(matrix, x, y, 0F).setUv(u, v).setColor(color.r, color.g, color.b, color.a);
            return;
        }

        consumer.addVertex(matrix, x, y, 0F).setColor(color.r, color.g, color.b, color.a).setUv(u, v).setOverlay(overlay).setLight(light).setNormal(normal, 0F, 0F, nz);
    }
}
