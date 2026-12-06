package com.hp.aliopt.mixin.client;

import com.hp.aliopt.config.AlioptConfig;
import com.mojang.blaze3d.vertex.PoseStack;
import com.yanny.ali.pip.BlockPictureInPictureRenderer;
import com.yanny.ali.pip.BlockRenderState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.BlockModelRenderState;
import net.minecraft.client.renderer.block.model.BlockDisplayContext;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.cuboid.ItemTransform;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Quaternionfc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 优化 26.1.2 BlockPictureInPictureRenderer.renderToTexture（M4）：
 * 复用无状态 BlockDisplayContext 与可重置 BlockModelRenderState，消除每帧重复分配模型状态容器与列表。
 */
@Mixin(value = BlockPictureInPictureRenderer.class, remap = false)
public abstract class MixinBlockPictureInPictureRenderer {
    @Shadow
    @Final
    private static ItemTransform DEFAULT_TRANSFORM;

    @Shadow
    @Final
    private static Quaternionfc LIGHT_FIX_ROT;

    @Shadow
    private FeatureRenderDispatcher featureRenderDispatcher;

    @Shadow
    private SubmitNodeCollector collector;

    @Unique
    private final BlockDisplayContext aliopt$displayContext = BlockDisplayContext.create();

    @Unique
    private final BlockModelRenderState aliopt$modelRenderState = new BlockModelRenderState();

    @Inject(method = "renderToTexture(Lcom/yanny/ali/pip/BlockRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;)V", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastRenderToTexture(BlockRenderState renderState, PoseStack poseStack, CallbackInfo ci) {
        if (!AlioptConfig.enableClientRenderOpt()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (this.featureRenderDispatcher == null) {
            this.featureRenderDispatcher = mc.gameRenderer.getFeatureRenderDispatcher();
            this.collector = this.featureRenderDispatcher.getSubmitNodeStorage();
        }
        BlockState state = renderState.state();
        poseStack.scale(24.0f, -24.0f, -24.0f);
        DEFAULT_TRANSFORM.apply(false, poseStack.last());
        poseStack.translate(0.5, 0.5, 0.5);
        poseStack.last().normal().rotate(LIGHT_FIX_ROT);
        poseStack.translate(-0.5, -0.5, -0.5);
        this.aliopt$modelRenderState.clear();
        try {
            mc.getBlockModelResolver().update(this.aliopt$modelRenderState, state, this.aliopt$displayContext);
            this.aliopt$modelRenderState.submit(poseStack, this.collector, 0xF000F0, OverlayTexture.NO_OVERLAY, 0);
            this.featureRenderDispatcher.renderAllFeatures();
        } finally {
            this.aliopt$modelRenderState.clear();
        }
        ci.cancel();
    }
}
