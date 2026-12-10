package mchorse.bbs_mod.mixin.client;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import mchorse.bbs_mod.BBSModClient;
import mchorse.bbs_mod.utils.VideoRecorder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderStateShard;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Keep vanilla item and armor glint on the export's scene clock. */
@Mixin(RenderStateShard.class)
public abstract class RenderStateShardMixin
{
    @ModifyExpressionValue(method = "setupGlintTexturing", at = @At(value = "INVOKE", target = "Lnet/minecraft/Util;getMillis()J"))
    private static long bbs$recordingGlintTime(long realtimeMillis)
    {
        VideoRecorder recorder = BBSModClient.getVideoRecorder();

        if (recorder == null || !recorder.isRecording())
        {
            return realtimeMillis;
        }

        return recorder.getGlintTimeMillis(realtimeMillis,
            Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false));
    }
}
