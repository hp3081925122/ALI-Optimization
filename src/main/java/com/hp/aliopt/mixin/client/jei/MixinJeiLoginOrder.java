package com.hp.aliopt.mixin.client.jei;

import com.hp.aliopt.opt.JeiLoginOrder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import java.util.function.Consumer;

/** 只包装已核对过的登录订阅，其他版本的观察器保留原注册过程。 */
@Pseudo
@Mixin(targets = "mezz.jei.forge.startup.StartEventObserver", remap = false)
public abstract class MixinJeiLoginOrder {
    @ModifyArg(
            method = "register(Lmezz/jei/forge/events/PermanentEventSubscriptions;)V",
            at = @At(value = "INVOKE", ordinal = 0,
                    target = "Lmezz/jei/forge/events/PermanentEventSubscriptions;register(Lnet/minecraftforge/eventbus/api/EventPriority;Ljava/lang/Class;Ljava/util/function/Consumer;)V"),
            index = 2, require = 0, expect = 0
    )
    private Consumer<Object> aliopt$afterLoginTags(Consumer<Object> listener) {
        return new JeiLoginOrder(listener);
    }
}
