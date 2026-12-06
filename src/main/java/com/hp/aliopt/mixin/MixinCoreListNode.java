package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.WireCodecOptHelper;
import com.yanny.aci.api.CoreListNode;
import com.yanny.aci.api.ICoreClientUtils;
import com.yanny.aci.api.ICoreDataNode;
import com.yanny.aci.api.ICoreServerUtils;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

/**
 * 优化 ACI CoreListNode（S5 & C5）：
 * 1. 服务端 encode 与客户端解码构造复用 ResourceLocation 线协议编解码缓存。
 * 2. 客户端 prune 使用写时复制（Copy-on-Write），全部子节点保留时零列表分配。
 */
@Mixin(value = CoreListNode.class, remap = false)
public abstract class MixinCoreListNode<TServerUtils extends ICoreServerUtils<?>, TDataNode extends ICoreDataNode<TServerUtils>, TClientUtils extends ICoreClientUtils<TDataNode, ?, TClientUtils>> {
    @Shadow
    @Nullable
    private List<TDataNode> nodes;

    @Shadow
    protected abstract boolean requiresAllChildren();

    @Redirect(
            method = "encode",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/network/RegistryFriendlyByteBuf;writeResourceLocation(Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/network/FriendlyByteBuf;", remap = true)
    )
    private FriendlyByteBuf aliopt$fastWriteChildId(RegistryFriendlyByteBuf buf, ResourceLocation location) {
        if (AlioptConfig.enableEncodeDecodeOpt()) {
            WireCodecOptHelper.writeResourceLocation(buf, location);
            return buf;
        }
        return buf.writeResourceLocation(location);
    }

    @Redirect(
            method = "<init>(Lcom/yanny/aci/api/ICoreClientUtils;Lnet/minecraft/network/RegistryFriendlyByteBuf;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/network/RegistryFriendlyByteBuf;readResourceLocation()Lnet/minecraft/resources/ResourceLocation;", remap = true)
    )
    private ResourceLocation aliopt$fastReadChildId(RegistryFriendlyByteBuf buf) {
        if (AlioptConfig.enableEncodeDecodeOpt()) {
            return WireCodecOptHelper.readResourceLocation(buf);
        }
        return buf.readResourceLocation();
    }

    @Inject(method = "prune", at = @At("HEAD"), cancellable = true)
    private void aliopt$cowPrune(Predicate<ICoreDataNode<?>> keep, CallbackInfoReturnable<Boolean> cir) {
        if (!AlioptConfig.enableEncodeDecodeOpt()) {
            return;
        }
        List<TDataNode> current = this.nodes;
        if (current == null || current.isEmpty()) {
            this.nodes = null;
            cir.setReturnValue(true);
            return;
        }
        int size = current.size();
        boolean reqAll = this.requiresAllChildren();
        ArrayList<TDataNode> kept = null;
        for (int i = 0; i < size; ++i) {
            TDataNode node = current.get(i);
            boolean removed;
            if (node instanceof CoreListNode<?, ?, ?> listNode) {
                removed = listNode.prune(keep);
            } else {
                removed = !keep.test(node);
            }
            if (removed) {
                if (reqAll) {
                    this.nodes = null;
                    cir.setReturnValue(true);
                    return;
                }
                if (kept == null) {
                    kept = new ArrayList<>(size - 1);
                    for (int j = 0; j < i; ++j) {
                        kept.add(current.get(j));
                    }
                }
            } else if (kept != null) {
                kept.add(node);
            }
        }
        if (kept == null) {
            cir.setReturnValue(false);
            return;
        }
        if (kept.isEmpty()) {
            this.nodes = null;
            cir.setReturnValue(true);
            return;
        }
        this.nodes = kept.size() == 1 ? Collections.singletonList(kept.get(0)) : Collections.unmodifiableList(kept);
        cir.setReturnValue(false);
    }
}
