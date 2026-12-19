package com.hp.aliopt.mixin.v3;

import com.hp.aliopt.config.AlioptConfig;
import com.mojang.datafixers.util.Either;
import com.yanny.ali.configuration.RegistryEntryList;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/** 3.0 把类别的方块和实体列表合并到了同一套注册表筛选逻辑。 */
@Mixin(value = RegistryEntryList.class, remap = false)
public abstract class MixinRegistryEntryList<T> {
    @Shadow @Final private Registry<T> registry;
    @Shadow @Final private List<Either<TagKey<T>, ResourceLocation>> entries;
    @Shadow @Final private boolean matchesAll;
    @Shadow private boolean checked;

    @Inject(method = "test", at = @At("HEAD"), cancellable = true)
    private void aliopt$matches(T value, CallbackInfoReturnable<Boolean> cir) {
        if (!AlioptConfig.enablePageCollectionOpt()) {
            return;
        }
        if (this.matchesAll) {
            cir.setReturnValue(true);
            return;
        }
        // 第一次保留上游检查未知注册名的行为。无效项被过滤后得到的空表不能视为全匹配。
        if (!this.checked) {
            return;
        }
        ResourceLocation id = this.registry.getKey(value);
        Holder<T> holder = null;
        boolean resolved = false;
        for (int i = 0; i < this.entries.size(); ++i) {
            var entry = this.entries.get(i);
            var tag = entry.left();
            if (tag.isPresent()) {
                if (!resolved) {
                    var key = this.registry.getResourceKey(value);
                    if (key.isPresent()) {
                        holder = this.registry.getHolder(key.get()).orElse(null);
                    }
                    resolved = true;
                }
                if (holder != null && holder.is(tag.get())) {
                    cir.setReturnValue(true);
                    return;
                }
            } else if (entry.right().orElseThrow().equals(id)) {
                cir.setReturnValue(true);
                return;
            }
        }
        cir.setReturnValue(false);
    }
}
