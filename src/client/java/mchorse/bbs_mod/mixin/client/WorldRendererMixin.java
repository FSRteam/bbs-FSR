package mchorse.bbs_mod.mixin.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import mchorse.bbs_mod.BBSSettings;
import mchorse.bbs_mod.client.BBSRendering;
import mchorse.bbs_mod.forms.FormTranslucentQueue;
import mchorse.bbs_mod.forms.structure.BakedStructure;
import mchorse.bbs_mod.utils.colors.Color;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public abstract class WorldRendererMixin
{
    @Shadow
    public abstract RenderTarget entityTarget();

    @ModifyConstant(method = "renderSky(Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FLnet/minecraft/client/Camera;ZLjava/lang/Runnable;)V", constant = @Constant(floatValue = -90F))
    private float rotateSunHorizontally(float rotation)
    {
        return rotation + BBSRendering.getSunHorizontalRotation();
    }

    @Inject(method = "renderSky(Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FLnet/minecraft/client/Camera;ZLjava/lang/Runnable;)V", at = @At("HEAD"), cancellable = true)
    public void onRenderSky(CallbackInfo info)
    {
        if (BBSSettings.chromaSkyEnabled.get())
        {
            Integer fromCurve = BBSRendering.getChromaSkyColorArgb();
            int argb = fromCurve != null ? fromCurve : BBSSettings.chromaSkyColor.get();
            Color color = Color.rgba(argb);

            GL11.glClearColor(color.r, color.g, color.b, 1F);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
            RenderSystem.setShaderFogColor(color.r, color.g, color.b, 1F);

            info.cancel();
        }
    }

    @Inject(method = "renderSectionLayer", at = @At("HEAD"), cancellable = true)
    public void onRenderSectionLayer(RenderType renderType, double cameraX, double cameraY, double cameraZ, Matrix4f frustumMatrix, Matrix4f projectionMatrix, CallbackInfo info)
    {
        if (renderType == RenderType.translucent() && !BBSRendering.isIrisShadowPass())
        {
            FormTranslucentQueue.flush();
        }

        if (BBSSettings.chromaSkyEnabled.get() && !BBSSettings.chromaSkyTerrain.get())
        {
            /* Hidden terrain still needs the BBS world composite, but
             * renderSectionLayer is invoked once for every chunk layer. Keep
             * the composite at the same solid-layer boundary as the normal
             * path so each Iris frame/pass receives it exactly once. */
            if (renderType == RenderType.solid())
            {
                BBSRendering.onRenderChunkLayer(frustumMatrix, projectionMatrix);
            }

            info.cancel();
        }
    }

    @Inject(method = "renderSectionLayer", at = @At("TAIL"))
    public void onRenderChunkLayer(RenderType layer, double x, double y, double z, Matrix4f frustumMatrix, Matrix4f projectionMatrix, CallbackInfo info)
    {
        if (layer == RenderType.solid())
        {
            /* renderSectionLayer receives the layer's active world matrix as an
             * argument. Do not replace it with RenderSystem.getModelViewMatrix():
             * under Iris that global value can be from a different render scope,
             * making non-actor replay forms drift as the camera moves.
             */
            BBSRendering.onRenderChunkLayer(frustumMatrix, projectionMatrix);
        }
    }

    @Inject(at = @At("HEAD"), method = "allChanged")
    private void onInvalidateRenderState(CallbackInfo info)
    {
        BakedStructure.invalidateAll();
    }

    @Inject(at = @At("RETURN"), method = "allChanged")
    private void onAllChanged(CallbackInfo info)
    {
        BBSRendering.resizeExtraFramebuffers();
    }

    @Inject(at = @At("RETURN"), method = "resize")
    private void onResize(CallbackInfo info)
    {
        if (this.entityTarget() == null)
        {
            return;
        }

        BBSRendering.resizeExtraFramebuffers();
    }
}
