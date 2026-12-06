package com.hp.aliopt.opt;

import com.yanny.aci.api.NumberDistribution;
import com.yanny.aci.api.NumberExpr;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;

/**
 * 绑定在 NumberView.compute 单次计算作用域内的线程局部 NumberDistribution 缓存（M1）：
 * 消除 NumberFormatter.format 与 NumberView.chart 对同一表达式重复求解概率分布的开销。
 */
public final class NumberEvalCache {
    public static final Object NULL_SENTINEL = new Object();
    private static final int MAX_ENTRIES = 512;

    private static final ThreadLocal<Scope> ACTIVE = new ThreadLocal<>();

    private NumberEvalCache() {
    }

    public static void begin() {
        Scope scope = ACTIVE.get();
        if (scope == null) {
            scope = new Scope();
            ACTIVE.set(scope);
        }
        ++scope.depth;
    }

    public static void end() {
        Scope scope = ACTIVE.get();
        if (scope == null) {
            return;
        }
        if (--scope.depth <= 0) {
            ACTIVE.remove();
        }
    }

    @Nullable
    public static Object getCachedDistribution(NumberExpr expr) {
        Scope scope = ACTIVE.get();
        if (scope == null) {
            return null;
        }
        return scope.distributions.get(expr);
    }

    public static void putCachedDistribution(NumberExpr expr, @Nullable NumberDistribution distribution) {
        Scope scope = ACTIVE.get();
        if (scope != null && scope.distributions.size() < MAX_ENTRIES) {
            scope.distributions.put(expr, distribution != null ? distribution : NULL_SENTINEL);
        }
    }

    private static final class Scope {
        int depth = 0;
        final HashMap<NumberExpr, Object> distributions = new HashMap<>(16);
    }
}
