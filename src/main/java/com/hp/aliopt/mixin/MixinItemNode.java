package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.ParseOptHelper;
import com.mojang.datafixers.util.Either;
import com.yanny.ali.plugin.common.NodeUtils;
import com.yanny.ali.plugin.common.nodes.ItemNode;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ItemLike;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * 优化 ItemNode 物品列表存储（1.20.1 Forge / S5 & C5）：
 * 1. 构造时单物品直接持有 Collections.singletonList，标签直接复用共享不可变列表，消除服务端与客户端海量 ArrayList 分配。
 * 2. retainItems 采用写时复制（Copy-on-Write），绝大多数全可见槽位零分配跳过。
 */
@Mixin(value = ItemNode.class, remap = false)
public abstract class MixinItemNode {
    @Shadow
    @Final
    @Mutable
    private List<ItemStack> items;

    @Redirect(
            method = "<init>(FLcom/yanny/aci/api/NumberExpr;Lcom/mojang/datafixers/util/Either;Lcom/yanny/aci/tooltip/TooltipNode;Ljava/util/List;Ljava/util/List;)V",
            at = @At(value = "INVOKE", target = "Lcom/yanny/ali/plugin/common/NodeUtils;resolveItems(Lcom/mojang/datafixers/util/Either;)Ljava/util/List;")
    )
    private List<ItemStack> aliopt$fastServerResolveItems(Either<ItemStack, TagKey<? extends ItemLike>> item) {
        return aliopt$resolveSharedOrSingleton(item);
    }

    @Redirect(
            method = "<init>(Lcom/yanny/ali/api/IClientUtils;Lnet/minecraft/network/FriendlyByteBuf;)V",
            at = @At(value = "INVOKE", target = "Lcom/yanny/ali/plugin/common/NodeUtils;resolveItems(Lcom/mojang/datafixers/util/Either;)Ljava/util/List;")
    )
    private List<ItemStack> aliopt$fastClientResolveItems(Either<ItemStack, TagKey<? extends ItemLike>> item) {
        return aliopt$resolveSharedOrSingleton(item);
    }

    @Unique
    private static List<ItemStack> aliopt$resolveSharedOrSingleton(Either<ItemStack, TagKey<? extends ItemLike>> item) {
        if (!AlioptConfig.enableEncodeDecodeOpt()) {
            return NodeUtils.resolveItems(item);
        }
        Optional<ItemStack> left = item.left();
        if (left.isPresent()) {
            ItemStack stack = left.get();
            return stack.isEmpty() ? Collections.emptyList() : Collections.singletonList(stack);
        }
        Optional<TagKey<? extends ItemLike>> right = item.right();
        if (right.isPresent()) {
            return ParseOptHelper.resolveTagToSharedStacks(right.get());
        }
        return Collections.emptyList();
    }

    @Inject(method = "retainItems", at = @At("HEAD"), cancellable = true)
    private void aliopt$cowRetainItems(Predicate<ItemStack> isVisible, CallbackInfo ci) {
        if (!AlioptConfig.enableEncodeDecodeOpt()) {
            return;
        }
        List<ItemStack> current = this.items;
        int size = current.size();
        if (size == 0) {
            ci.cancel();
            return;
        }
        if (size == 1) {
            if (!isVisible.test(current.get(0))) {
                this.items = Collections.emptyList();
            }
            ci.cancel();
            return;
        }
        ArrayList<ItemStack> kept = null;
        for (int i = 0; i < size; ++i) {
            ItemStack stack = current.get(i);
            if (!isVisible.test(stack)) {
                if (kept == null) {
                    kept = new ArrayList<>(size - 1);
                    for (int j = 0; j < i; ++j) {
                        kept.add(current.get(j));
                    }
                }
            } else if (kept != null) {
                kept.add(stack);
            }
        }
        if (kept != null) {
            if (kept.isEmpty()) {
                this.items = Collections.emptyList();
            } else if (kept.size() == 1) {
                this.items = Collections.singletonList(kept.get(0));
            } else {
                this.items = kept;
            }
        }
        ci.cancel();
    }
}
