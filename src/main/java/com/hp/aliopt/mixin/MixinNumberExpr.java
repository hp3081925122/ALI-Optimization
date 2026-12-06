package com.hp.aliopt.mixin;

import com.hp.aliopt.opt.NumberExprOptHelper;
import com.yanny.aci.api.NumberExpr;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * 优化 ACI NumberExpr 接口的静态与默认热路径方法（常量池、零流算术折叠、写时复制遍历、编解码加速）。
 * 所有实现委托给 NumberExprOptHelper，接口 Mixin 内不声明字段或 Lambda 以兼容各版本 Mixin 预处理器。
 */
@Mixin(value = NumberExpr.class, remap = false)
public interface MixinNumberExpr {
    /**
     * @author aliopt
     * @reason 复用常用整数常量池，减少 NumberExpr.Const 短生命周期对象分配
     */
    @Overwrite
    @NotNull
    static NumberExpr constant(double value) {
        return NumberExprOptHelper.constant(value);
    }

    /**
     * @author aliopt
     * @reason 对常见二元与一元常量函数直接折叠，避免 List.of 与 Stream 分配
     */
    @Overwrite
    @NotNull
    static NumberExpr fn(ResourceLocation id, NumberExpr... args) {
        return NumberExprOptHelper.fn(id, args);
    }

    /**
     * @author aliopt
     * @reason 消除全常量检测与求值中的 Stream 分配，保留原版边界校验与简化语义
     */
    @Overwrite
    @NotNull
    static NumberExpr fn(ResourceLocation id, List<NumberExpr> args) {
        return NumberExprOptHelper.fn(id, args);
    }

    /**
     * @author aliopt
     * @reason 只读递归收集变量，避免触发整棵表达式树重建
     */
    @Overwrite
    @NotNull
    default Set<NumberExpr.Var> vars() {
        return NumberExprOptHelper.vars((NumberExpr) (Object) this);
    }

    /**
     * @author aliopt
     * @reason 写时复制平移条件索引，无 Cond 节点时零分配返回自身
     */
    @Overwrite
    @NotNull
    default NumberExpr shiftConditions(int offset) {
        return NumberExprOptHelper.shiftConditions((NumberExpr) (Object) this, offset);
    }

    /**
     * @author aliopt
     * @reason 写时复制后序变换，仅当子节点发生变化时重建父节点
     */
    @Overwrite
    @NotNull
    default NumberExpr transform(UnaryOperator<NumberExpr> mapper) {
        return NumberExprOptHelper.transform((NumberExpr) (Object) this, mapper);
    }

    /**
     * @author aliopt
     * @reason 预编码 ResourceLocation 字节缓存并消除 Lambda 迭代，100% 保持原版线协议字节兼容
     */
    @Overwrite
    default void encode(FriendlyByteBuf buf) {
        NumberExprOptHelper.encode((NumberExpr) (Object) this, buf);
    }

    /**
     * @author aliopt
     * @reason 复用常量池、ResourceLocation 解码缓存与不可变小列表，减少客户端解码分配
     */
    @Overwrite
    @NotNull
    static NumberExpr decode(FriendlyByteBuf buf) {
        return NumberExprOptHelper.decode(buf);
    }
}
