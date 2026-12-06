package com.hp.aliopt.opt;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.aci.api.NumberExpr;
import com.yanny.aci.api.NumberFunction;
import com.yanny.aci.api.NumberFunctions;
import com.yanny.aci.api.NumberText;
import com.yanny.aci.tooltip.TooltipNode;
import com.yanny.ali.plugin.server.LootCount;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * NumberExpr 表达式树与 NodeUtils 权重/条件扫描的高性能辅助实现（S1 & S5/C5）：
 * 1. 常用整数常量池（-1 ~ 64），消除海量 NumberExpr.constant(0/1/...) 短生命周期对象分配。
 * 2. 零 Stream 算术求值与折叠，保留原版边界与 NaN/Infinity 语义。
 * 3. 写时复制（Copy-on-Write）transform 与 shiftConditions，仅在子节点实际变化时重建父节点。
 * 4. 零分配只读递归实现 vars / firstCondition / findWeight / liftCondition / withUsedConditions / dropConditions。
 * 5. 线协议 100% 字节兼容的 encode / decode 加速路径。
 */
public final class NumberExprOptHelper {
    private static final int CONST_MIN = -1;
    private static final int CONST_MAX = 64;
    private static final NumberExpr.Const[] CONST_POOL = new NumberExpr.Const[CONST_MAX - CONST_MIN + 1];
    private static final long[] CONST_BITS = new long[CONST_MAX - CONST_MIN + 1];

    static {
        for (int i = CONST_MIN; i <= CONST_MAX; ++i) {
            double v = i;
            int idx = i - CONST_MIN;
            CONST_POOL[idx] = new NumberExpr.Const(v);
            CONST_BITS[idx] = Double.doubleToRawLongBits(v);
        }
    }

    private NumberExprOptHelper() {
    }

    @NotNull
    public static NumberExpr constant(double value) {
        if (AlioptConfig.enableNumberExprOpt() && value >= CONST_MIN && value <= CONST_MAX) {
            int iv = (int) value;
            if ((double) iv == value) {
                int idx = iv - CONST_MIN;
                // 使用原始位模式精确比对，避免将 -0.0 误折叠为 +0.0
                if (Double.doubleToRawLongBits(value) == CONST_BITS[idx]) {
                    return CONST_POOL[idx];
                }
            }
        }
        return new NumberExpr.Const(value);
    }

    @NotNull
    public static NumberExpr fn(ResourceLocation id, NumberExpr... args) {
        if (!AlioptConfig.enableNumberExprOpt()) {
            return fnVanilla(id, List.of(args));
        }
        int len = args.length;
        if (len == 2) {
            NumberExpr a = args[0];
            NumberExpr b = args[1];
            if (a instanceof NumberExpr.Const ca && b instanceof NumberExpr.Const cb) {
                NumberExpr folded = tryFoldBinaryConst(id, ca.value(), cb.value());
                if (folded != null) {
                    return folded;
                }
            }
            if (id.equals(NumberFunctions.MUL)) {
                if (a instanceof NumberExpr.Const ca) {
                    if (ca.value() == 1.0) {
                        return b;
                    }
                    if (ca.value() == 0.0) {
                        return CONST_POOL[1];
                    }
                }
                if (b instanceof NumberExpr.Const cb) {
                    if (cb.value() == 1.0) {
                        return a;
                    }
                    if (cb.value() == 0.0) {
                        return CONST_POOL[1];
                    }
                }
            } else if (id.equals(NumberFunctions.ADD)) {
                if (a instanceof NumberExpr.Const ca && ca.value() == 0.0 && !(b instanceof NumberExpr.Fn bf && bf.id().equals(NumberFunctions.ADD))) {
                    return b;
                }
                if (b instanceof NumberExpr.Const cb && cb.value() == 0.0 && !(a instanceof NumberExpr.Fn af && af.id().equals(NumberFunctions.ADD))) {
                    return a;
                }
            } else if (id.equals(NumberFunctions.SUB)) {
                if (b instanceof NumberExpr.Const cb && cb.value() == 0.0) {
                    return a;
                }
            }
            return fnFast(id, List.of(a, b));
        }
        if (len == 1) {
            NumberExpr a = args[0];
            if (a instanceof NumberExpr.Const ca) {
                NumberExpr folded = tryFoldUnaryConst(id, ca.value());
                if (folded != null) {
                    return folded;
                }
            }
            return fnFast(id, List.of(a));
        }
        if (len == 0) {
            return fnFast(id, List.of());
        }
        return fnFast(id, List.of(args));
    }

    @NotNull
    public static NumberExpr fn(ResourceLocation id, List<NumberExpr> args) {
        if (!AlioptConfig.enableNumberExprOpt()) {
            return fnVanilla(id, args);
        }
        return fnFast(id, args);
    }

    @NotNull
    private static NumberExpr fnFast(ResourceLocation id, List<NumberExpr> args) {
        NumberFunction function = NumberFunctions.get(id);
        if (function == null) {
            return new NumberExpr.Fn(id, args);
        }
        int size = args.size();
        if (size < function.minArity() || size > function.maxArity()) {
            throw new IllegalArgumentException(id + " got " + size + " arguments");
        }
        boolean allConst = true;
        for (int i = 0; i < size; ++i) {
            if (!(args.get(i) instanceof NumberExpr.Const)) {
                allConst = false;
                break;
            }
        }
        if (allConst) {
            if (size == 2) {
                NumberExpr folded = tryFoldBinaryConst(id, ((NumberExpr.Const) args.get(0)).value(), ((NumberExpr.Const) args.get(1)).value());
                if (folded != null) {
                    return folded;
                }
            } else if (size == 1) {
                NumberExpr folded = tryFoldUnaryConst(id, ((NumberExpr.Const) args.get(0)).value());
                if (folded != null) {
                    return folded;
                }
            } else if (size > 2) {
                NumberExpr folded = tryFoldMultiConst(id, args);
                if (folded != null) {
                    return folded;
                }
            }
            double[] raw = new double[size];
            for (int i = 0; i < size; ++i) {
                raw[i] = ((NumberExpr.Const) args.get(i)).value();
            }
            OptionalDouble value = function.evaluate(raw);
            if (value.isPresent()) {
                return constant(value.getAsDouble());
            }
        }
        NumberExpr simplified = function.simplify(args);
        if (simplified != null) {
            return simplified;
        }
        NumberExpr expanded = function.expand(args);
        if (expanded instanceof NumberExpr.Const) {
            return expanded;
        }
        return new NumberExpr.Fn(id, args);
    }

    @NotNull
    private static NumberExpr fnVanilla(ResourceLocation id, List<NumberExpr> args) {
        NumberFunction function = NumberFunctions.get(id);
        if (function == null) {
            return new NumberExpr.Fn(id, args);
        }
        if (args.size() < function.minArity() || args.size() > function.maxArity()) {
            throw new IllegalArgumentException(id + " got " + args.size() + " arguments");
        }
        if (args.stream().allMatch(NumberExpr.Const.class::isInstance)) {
            OptionalDouble value = function.evaluate(args.stream().mapToDouble(a -> ((NumberExpr.Const) a).value()).toArray());
            if (value.isPresent()) {
                return new NumberExpr.Const(value.getAsDouble());
            }
        }
        NumberExpr simplified = function.simplify(args);
        if (simplified != null) {
            return simplified;
        }
        NumberExpr expanded = function.expand(args);
        if (expanded instanceof NumberExpr.Const) {
            return expanded;
        }
        return new NumberExpr.Fn(id, args);
    }

    @Nullable
    private static NumberExpr tryFoldBinaryConst(ResourceLocation id, double a, double b) {
        if (id.equals(NumberFunctions.ADD)) {
            return constant(a + b);
        }
        if (id.equals(NumberFunctions.SUB)) {
            return constant(a - b);
        }
        if (id.equals(NumberFunctions.MUL)) {
            return constant(a * b);
        }
        if (id.equals(NumberFunctions.DIV)) {
            return constant(a / b);
        }
        if (id.equals(NumberFunctions.MIN)) {
            return constant(Math.min(a, b));
        }
        if (id.equals(NumberFunctions.MAX)) {
            return constant(Math.max(a, b));
        }
        return null;
    }

    @Nullable
    private static NumberExpr tryFoldUnaryConst(ResourceLocation id, double a) {
        if (id.equals(NumberFunctions.ADD) || id.equals(NumberFunctions.MUL)
                || id.equals(NumberFunctions.MIN) || id.equals(NumberFunctions.MAX)) {
            return constant(a);
        }
        if (id.equals(NumberFunctions.NEG)) {
            return constant(-a);
        }
        if (id.equals(NumberFunctions.ABS)) {
            return constant(Math.abs(a));
        }
        if (id.equals(NumberFunctions.FLOOR)) {
            return constant(Math.floor(a));
        }
        if (id.equals(NumberFunctions.CEIL)) {
            return constant(Math.ceil(a));
        }
        if (id.equals(NumberFunctions.ROUND)) {
            return constant(Math.floor(a + 0.5));
        }
        if (id.equals(NumberFunctions.TRUNC)) {
            return constant(a < 0.0 ? Math.ceil(a) : Math.floor(a));
        }
        return null;
    }

    @Nullable
    private static NumberExpr tryFoldMultiConst(ResourceLocation id, List<NumberExpr> args) {
        int size = args.size();
        if (id.equals(NumberFunctions.ADD)) {
            double sum = 0.0;
            for (int i = 0; i < size; ++i) {
                sum += ((NumberExpr.Const) args.get(i)).value();
            }
            return constant(sum);
        }
        if (id.equals(NumberFunctions.MUL)) {
            double prod = 1.0;
            for (int i = 0; i < size; ++i) {
                prod *= ((NumberExpr.Const) args.get(i)).value();
            }
            return constant(prod);
        }
        if (id.equals(NumberFunctions.MIN)) {
            double m = ((NumberExpr.Const) args.get(0)).value();
            for (int i = 1; i < size; ++i) {
                m = Math.min(m, ((NumberExpr.Const) args.get(i)).value());
            }
            return constant(m);
        }
        if (id.equals(NumberFunctions.MAX)) {
            double m = ((NumberExpr.Const) args.get(0)).value();
            for (int i = 1; i < size; ++i) {
                m = Math.max(m, ((NumberExpr.Const) args.get(i)).value());
            }
            return constant(m);
        }
        if (size == 3 && id.equals(NumberFunctions.CLAMP)) {
            double v = ((NumberExpr.Const) args.get(0)).value();
            double lo = ((NumberExpr.Const) args.get(1)).value();
            double hi = ((NumberExpr.Const) args.get(2)).value();
            return constant(Math.min(Math.max(v, lo), hi));
        }
        return null;
    }

    @NotNull
    public static NumberExpr transform(NumberExpr self, UnaryOperator<NumberExpr> mapper) {
        if (!AlioptConfig.enableNumberExprOpt()) {
            return transformVanilla(self, mapper);
        }
        NumberExpr rebuilt = self;
        if (self instanceof NumberExpr.Range r) {
            NumberExpr min = r.min();
            NumberExpr max = r.max();
            NumberExpr newMin = min != null ? transform(min, mapper) : null;
            NumberExpr newMax = max != null ? transform(max, mapper) : null;
            if (newMin != min || newMax != max) {
                rebuilt = NumberExpr.range(newMin, newMax, r.minClosed(), r.maxClosed());
            }
        } else if (self instanceof NumberExpr.Lookup l) {
            NumberExpr index = l.index();
            NumberExpr newIndex = transform(index, mapper);
            List<NumberExpr> values = l.values();
            int size = values.size();
            ArrayList<NumberExpr> newValues = null;
            for (int i = 0; i < size; ++i) {
                NumberExpr oldV = values.get(i);
                NumberExpr newV = transform(oldV, mapper);
                if (newValues != null) {
                    newValues.add(newV);
                } else if (newV != oldV) {
                    newValues = new ArrayList<>(size);
                    for (int j = 0; j < i; ++j) {
                        newValues.add(values.get(j));
                    }
                    newValues.add(newV);
                }
            }
            NumberExpr fallback = l.fallback();
            NumberExpr newFallback = fallback != null ? transform(fallback, mapper) : null;
            if (newIndex != index || newValues != null || newFallback != fallback) {
                rebuilt = NumberExpr.lookup(newIndex, newValues != null ? newValues : values, newFallback);
            }
        } else if (self instanceof NumberExpr.Fn f) {
            List<NumberExpr> args = f.args();
            int size = args.size();
            ArrayList<NumberExpr> newArgs = null;
            for (int i = 0; i < size; ++i) {
                NumberExpr oldA = args.get(i);
                NumberExpr newA = transform(oldA, mapper);
                if (newArgs != null) {
                    newArgs.add(newA);
                } else if (newA != oldA) {
                    newArgs = new ArrayList<>(size);
                    for (int j = 0; j < i; ++j) {
                        newArgs.add(args.get(j));
                    }
                    newArgs.add(newA);
                }
            }
            if (newArgs != null) {
                rebuilt = fnFast(f.id(), newArgs);
            }
        } else if (self instanceof NumberExpr.Cond c) {
            List<NumberExpr.Branch> branches = c.branches();
            int size = branches.size();
            ArrayList<NumberExpr.Branch> newBranches = null;
            for (int i = 0; i < size; ++i) {
                NumberExpr.Branch b = branches.get(i);
                NumberExpr oldV = b.value();
                NumberExpr newV = transform(oldV, mapper);
                if (newBranches != null) {
                    newBranches.add(newV != oldV ? new NumberExpr.Branch(b.condition(), newV) : b);
                } else if (newV != oldV) {
                    newBranches = new ArrayList<>(size);
                    for (int j = 0; j < i; ++j) {
                        newBranches.add(branches.get(j));
                    }
                    newBranches.add(new NumberExpr.Branch(b.condition(), newV));
                }
            }
            NumberExpr otherwise = c.otherwise();
            NumberExpr newOtherwise = transform(otherwise, mapper);
            if (newBranches != null || newOtherwise != otherwise) {
                rebuilt = NumberExpr.cond(newBranches != null ? newBranches : branches, newOtherwise);
            }
        } else if (self instanceof NumberExpr.Weighted w) {
            List<NumberExpr.WeightedEntry> entries = w.entries();
            int size = entries.size();
            ArrayList<NumberExpr.WeightedEntry> newEntries = null;
            for (int i = 0; i < size; ++i) {
                NumberExpr.WeightedEntry e = entries.get(i);
                NumberExpr oldV = e.value();
                NumberExpr newV = transform(oldV, mapper);
                if (newEntries != null) {
                    newEntries.add(newV != oldV ? new NumberExpr.WeightedEntry(e.weight(), newV) : e);
                } else if (newV != oldV) {
                    newEntries = new ArrayList<>(size);
                    for (int j = 0; j < i; ++j) {
                        newEntries.add(entries.get(j));
                    }
                    newEntries.add(new NumberExpr.WeightedEntry(e.weight(), newV));
                }
            }
            if (newEntries != null) {
                rebuilt = NumberExpr.weighted(newEntries);
            }
        }
        return mapper.apply(rebuilt);
    }

    @NotNull
    private static NumberExpr transformVanilla(NumberExpr self, UnaryOperator<NumberExpr> mapper) {
        NumberExpr rebuilt;
        if (self instanceof NumberExpr.Range r) {
            rebuilt = NumberExpr.range(
                    r.min() != null ? transformVanilla(r.min(), mapper) : null,
                    r.max() != null ? transformVanilla(r.max(), mapper) : null,
                    r.minClosed(),
                    r.maxClosed()
            );
        } else if (self instanceof NumberExpr.Lookup l) {
            rebuilt = NumberExpr.lookup(
                    transformVanilla(l.index(), mapper),
                    l.values().stream().map(v -> transformVanilla(v, mapper)).toList(),
                    l.fallback() != null ? transformVanilla(l.fallback(), mapper) : null
            );
        } else if (self instanceof NumberExpr.Fn f) {
            rebuilt = fnVanilla(f.id(), f.args().stream().map(a -> transformVanilla(a, mapper)).toList());
        } else if (self instanceof NumberExpr.Cond c) {
            rebuilt = NumberExpr.cond(
                    c.branches().stream().map(b -> new NumberExpr.Branch(b.condition(), transformVanilla(b.value(), mapper))).toList(),
                    transformVanilla(c.otherwise(), mapper)
            );
        } else if (self instanceof NumberExpr.Weighted w) {
            rebuilt = NumberExpr.weighted(
                    w.entries().stream().map(e -> new NumberExpr.WeightedEntry(e.weight(), transformVanilla(e.value(), mapper))).toList()
            );
        } else {
            rebuilt = self;
        }
        return mapper.apply(rebuilt);
    }

    @NotNull
    public static Set<NumberExpr.Var> vars(NumberExpr self) {
        if (!AlioptConfig.enableNumberExprOpt()) {
            LinkedHashSet<NumberExpr.Var> vars = new LinkedHashSet<>();
            transformVanilla(self, e -> {
                if (e instanceof NumberExpr.Var v) {
                    vars.add(v);
                }
                return e;
            });
            return vars;
        }
        if (self instanceof NumberExpr.Const || self instanceof NumberExpr.Opaque) {
            return Collections.emptySet();
        }
        if (self instanceof NumberExpr.Var v) {
            return Collections.singleton(v);
        }
        LinkedHashSet<NumberExpr.Var> vars = new LinkedHashSet<>();
        collectVars(self, vars);
        return vars;
    }

    private static void collectVars(NumberExpr expr, Set<NumberExpr.Var> out) {
        if (expr instanceof NumberExpr.Var v) {
            out.add(v);
        } else if (expr instanceof NumberExpr.Range r) {
            if (r.min() != null) {
                collectVars(r.min(), out);
            }
            if (r.max() != null) {
                collectVars(r.max(), out);
            }
        } else if (expr instanceof NumberExpr.Lookup l) {
            collectVars(l.index(), out);
            List<NumberExpr> values = l.values();
            for (int i = 0; i < values.size(); ++i) {
                collectVars(values.get(i), out);
            }
            if (l.fallback() != null) {
                collectVars(l.fallback(), out);
            }
        } else if (expr instanceof NumberExpr.Fn f) {
            List<NumberExpr> args = f.args();
            for (int i = 0; i < args.size(); ++i) {
                collectVars(args.get(i), out);
            }
        } else if (expr instanceof NumberExpr.Cond c) {
            List<NumberExpr.Branch> branches = c.branches();
            for (int i = 0; i < branches.size(); ++i) {
                collectVars(branches.get(i).value(), out);
            }
            collectVars(c.otherwise(), out);
        } else if (expr instanceof NumberExpr.Weighted w) {
            List<NumberExpr.WeightedEntry> entries = w.entries();
            for (int i = 0; i < entries.size(); ++i) {
                collectVars(entries.get(i).value(), out);
            }
        }
    }

    @NotNull
    public static NumberExpr shiftConditions(NumberExpr self, int offset) {
        if (offset == 0) {
            return self;
        }
        if (!AlioptConfig.enableNumberExprOpt()) {
            return transformVanilla(self, e -> {
                if (e instanceof NumberExpr.Cond c) {
                    return NumberExpr.cond(
                            c.branches().stream().map(b -> new NumberExpr.Branch(b.condition() < 0 ? b.condition() : b.condition() + offset, b.value())).toList(),
                            c.otherwise()
                    );
                }
                return e;
            });
        }
        return shiftConditionsFast(self, offset);
    }

    private static NumberExpr shiftConditionsFast(NumberExpr expr, int offset) {
        if (expr instanceof NumberExpr.Const || expr instanceof NumberExpr.Var || expr instanceof NumberExpr.Opaque) {
            return expr;
        }
        if (expr instanceof NumberExpr.Range r) {
            NumberExpr min = r.min();
            NumberExpr max = r.max();
            NumberExpr newMin = min != null ? shiftConditionsFast(min, offset) : null;
            NumberExpr newMax = max != null ? shiftConditionsFast(max, offset) : null;
            return (newMin != min || newMax != max) ? NumberExpr.range(newMin, newMax, r.minClosed(), r.maxClosed()) : expr;
        }
        if (expr instanceof NumberExpr.Fn f) {
            List<NumberExpr> args = f.args();
            int size = args.size();
            ArrayList<NumberExpr> newArgs = null;
            for (int i = 0; i < size; ++i) {
                NumberExpr oldA = args.get(i);
                NumberExpr newA = shiftConditionsFast(oldA, offset);
                if (newArgs != null) {
                    newArgs.add(newA);
                } else if (newA != oldA) {
                    newArgs = new ArrayList<>(size);
                    for (int j = 0; j < i; ++j) {
                        newArgs.add(args.get(j));
                    }
                    newArgs.add(newA);
                }
            }
            return newArgs != null ? fnFast(f.id(), newArgs) : expr;
        }
        if (expr instanceof NumberExpr.Cond c) {
            List<NumberExpr.Branch> branches = c.branches();
            int size = branches.size();
            ArrayList<NumberExpr.Branch> newBranches = new ArrayList<>(size);
            boolean changed = false;
            for (int i = 0; i < size; ++i) {
                NumberExpr.Branch b = branches.get(i);
                int oldCond = b.condition();
                int newCond = oldCond < 0 ? oldCond : oldCond + offset;
                NumberExpr oldVal = b.value();
                NumberExpr newVal = shiftConditionsFast(oldVal, offset);
                if (newCond != oldCond || newVal != oldVal) {
                    changed = true;
                    newBranches.add(new NumberExpr.Branch(newCond, newVal));
                } else {
                    newBranches.add(b);
                }
            }
            NumberExpr otherwise = c.otherwise();
            NumberExpr newOtherwise = shiftConditionsFast(otherwise, offset);
            return (changed || newOtherwise != otherwise) ? NumberExpr.cond(newBranches, newOtherwise) : expr;
        }
        if (expr instanceof NumberExpr.Lookup l) {
            NumberExpr index = l.index();
            NumberExpr newIndex = shiftConditionsFast(index, offset);
            List<NumberExpr> values = l.values();
            int size = values.size();
            ArrayList<NumberExpr> newValues = null;
            for (int i = 0; i < size; ++i) {
                NumberExpr oldV = values.get(i);
                NumberExpr newV = shiftConditionsFast(oldV, offset);
                if (newValues != null) {
                    newValues.add(newV);
                } else if (newV != oldV) {
                    newValues = new ArrayList<>(size);
                    for (int j = 0; j < i; ++j) {
                        newValues.add(values.get(j));
                    }
                    newValues.add(newV);
                }
            }
            NumberExpr fallback = l.fallback();
            NumberExpr newFallback = fallback != null ? shiftConditionsFast(fallback, offset) : null;
            return (newIndex != index || newValues != null || newFallback != fallback)
                    ? NumberExpr.lookup(newIndex, newValues != null ? newValues : values, newFallback)
                    : expr;
        }
        if (expr instanceof NumberExpr.Weighted w) {
            List<NumberExpr.WeightedEntry> entries = w.entries();
            int size = entries.size();
            ArrayList<NumberExpr.WeightedEntry> newEntries = null;
            for (int i = 0; i < size; ++i) {
                NumberExpr.WeightedEntry e = entries.get(i);
                NumberExpr oldV = e.value();
                NumberExpr newV = shiftConditionsFast(oldV, offset);
                if (newEntries != null) {
                    newEntries.add(newV != oldV ? new NumberExpr.WeightedEntry(e.weight(), newV) : e);
                } else if (newV != oldV) {
                    newEntries = new ArrayList<>(size);
                    for (int j = 0; j < i; ++j) {
                        newEntries.add(entries.get(j));
                    }
                    newEntries.add(new NumberExpr.WeightedEntry(e.weight(), newV));
                }
            }
            return newEntries != null ? NumberExpr.weighted(newEntries) : expr;
        }
        return expr;
    }

    // ==================== NodeUtils 权重与条件扫描快速通道 ====================

    public static int firstCondition(NumberExpr expr) {
        if (expr instanceof NumberExpr.Const || expr instanceof NumberExpr.Var || expr instanceof NumberExpr.Opaque) {
            return -1;
        }
        if (expr instanceof NumberExpr.Range r) {
            if (r.min() != null) {
                int c = firstCondition(r.min());
                if (c >= 0) {
                    return c;
                }
            }
            return r.max() != null ? firstCondition(r.max()) : -1;
        }
        if (expr instanceof NumberExpr.Lookup l) {
            int c = firstCondition(l.index());
            if (c >= 0) {
                return c;
            }
            List<NumberExpr> values = l.values();
            for (int i = 0; i < values.size(); ++i) {
                c = firstCondition(values.get(i));
                if (c >= 0) {
                    return c;
                }
            }
            return l.fallback() != null ? firstCondition(l.fallback()) : -1;
        }
        if (expr instanceof NumberExpr.Fn f) {
            List<NumberExpr> args = f.args();
            for (int i = 0; i < args.size(); ++i) {
                int c = firstCondition(args.get(i));
                if (c >= 0) {
                    return c;
                }
            }
            return -1;
        }
        if (expr instanceof NumberExpr.Cond cond) {
            // 与原版后序 transform 顺序一致：先查分支值与 otherwise，再查当前 Cond 的分支条件索引
            List<NumberExpr.Branch> branches = cond.branches();
            for (int i = 0; i < branches.size(); ++i) {
                int c = firstCondition(branches.get(i).value());
                if (c >= 0) {
                    return c;
                }
            }
            int oc = firstCondition(cond.otherwise());
            if (oc >= 0) {
                return oc;
            }
            for (int i = 0; i < branches.size(); ++i) {
                int idx = branches.get(i).condition();
                if (idx >= 0) {
                    return idx;
                }
            }
            return -1;
        }
        if (expr instanceof NumberExpr.Weighted w) {
            List<NumberExpr.WeightedEntry> entries = w.entries();
            for (int i = 0; i < entries.size(); ++i) {
                int c = firstCondition(entries.get(i).value());
                if (c >= 0) {
                    return c;
                }
            }
        }
        return -1;
    }

    @Nullable
    public static NumberExpr findWeight(NumberExpr sumWeight, NumberExpr weight) {
        if (weight instanceof NumberExpr.Const) {
            return null;
        }
        int base = firstCondition(weight);
        return findWeightPostOrder(sumWeight, weight, weight.getClass(), base);
    }

    @Nullable
    private static NumberExpr findWeightPostOrder(NumberExpr expr, NumberExpr target, Class<?> targetClass, int base) {
        if (expr instanceof NumberExpr.Range r) {
            if (r.min() != null) {
                NumberExpr found = findWeightPostOrder(r.min(), target, targetClass, base);
                if (found != null) {
                    return found;
                }
            }
            if (r.max() != null) {
                NumberExpr found = findWeightPostOrder(r.max(), target, targetClass, base);
                if (found != null) {
                    return found;
                }
            }
        } else if (expr instanceof NumberExpr.Lookup l) {
            NumberExpr found = findWeightPostOrder(l.index(), target, targetClass, base);
            if (found != null) {
                return found;
            }
            List<NumberExpr> values = l.values();
            for (int i = 0; i < values.size(); ++i) {
                found = findWeightPostOrder(values.get(i), target, targetClass, base);
                if (found != null) {
                    return found;
                }
            }
            if (l.fallback() != null) {
                found = findWeightPostOrder(l.fallback(), target, targetClass, base);
                if (found != null) {
                    return found;
                }
            }
        } else if (expr instanceof NumberExpr.Fn f) {
            List<NumberExpr> args = f.args();
            for (int i = 0; i < args.size(); ++i) {
                NumberExpr found = findWeightPostOrder(args.get(i), target, targetClass, base);
                if (found != null) {
                    return found;
                }
            }
        } else if (expr instanceof NumberExpr.Cond c) {
            List<NumberExpr.Branch> branches = c.branches();
            for (int i = 0; i < branches.size(); ++i) {
                NumberExpr found = findWeightPostOrder(branches.get(i).value(), target, targetClass, base);
                if (found != null) {
                    return found;
                }
            }
            NumberExpr found = findWeightPostOrder(c.otherwise(), target, targetClass, base);
            if (found != null) {
                return found;
            }
        } else if (expr instanceof NumberExpr.Weighted w) {
            List<NumberExpr.WeightedEntry> entries = w.entries();
            for (int i = 0; i < entries.size(); ++i) {
                NumberExpr found = findWeightPostOrder(entries.get(i).value(), target, targetClass, base);
                if (found != null) {
                    return found;
                }
            }
        }
        if (expr.getClass() == targetClass) {
            int offset = firstCondition(expr) - base;
            NumberExpr shifted = offset == 0 ? target : shiftConditionsFast(target, offset);
            if (shifted.equals(expr)) {
                return expr;
            }
        }
        return null;
    }

    @Nullable
    private static NumberExpr.Cond findFirstCondPostOrder(NumberExpr expr) {
        if (expr instanceof NumberExpr.Const || expr instanceof NumberExpr.Var || expr instanceof NumberExpr.Opaque) {
            return null;
        }
        if (expr instanceof NumberExpr.Range r) {
            if (r.min() != null) {
                NumberExpr.Cond found = findFirstCondPostOrder(r.min());
                if (found != null) {
                    return found;
                }
            }
            return r.max() != null ? findFirstCondPostOrder(r.max()) : null;
        }
        if (expr instanceof NumberExpr.Lookup l) {
            NumberExpr.Cond found = findFirstCondPostOrder(l.index());
            if (found != null) {
                return found;
            }
            List<NumberExpr> values = l.values();
            for (int i = 0; i < values.size(); ++i) {
                found = findFirstCondPostOrder(values.get(i));
                if (found != null) {
                    return found;
                }
            }
            return l.fallback() != null ? findFirstCondPostOrder(l.fallback()) : null;
        }
        if (expr instanceof NumberExpr.Fn f) {
            List<NumberExpr> args = f.args();
            for (int i = 0; i < args.size(); ++i) {
                NumberExpr.Cond found = findFirstCondPostOrder(args.get(i));
                if (found != null) {
                    return found;
                }
            }
            return null;
        }
        if (expr instanceof NumberExpr.Cond c) {
            List<NumberExpr.Branch> branches = c.branches();
            for (int i = 0; i < branches.size(); ++i) {
                NumberExpr.Cond found = findFirstCondPostOrder(branches.get(i).value());
                if (found != null) {
                    return found;
                }
            }
            NumberExpr.Cond found = findFirstCondPostOrder(c.otherwise());
            return found != null ? found : c;
        }
        if (expr instanceof NumberExpr.Weighted w) {
            List<NumberExpr.WeightedEntry> entries = w.entries();
            for (int i = 0; i < entries.size(); ++i) {
                NumberExpr.Cond found = findFirstCondPostOrder(entries.get(i).value());
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    @NotNull
    public static NumberExpr liftCondition(NumberExpr expr) {
        if (expr instanceof NumberExpr.Cond) {
            return expr;
        }
        NumberExpr.Cond cond = findFirstCondPostOrder(expr);
        if (cond == null) {
            return expr;
        }
        List<NumberExpr.Branch> condBranches = cond.branches();
        ArrayList<NumberExpr.Branch> lifted = new ArrayList<>(condBranches.size());
        for (int i = 0; i < condBranches.size(); ++i) {
            NumberExpr.Branch b = condBranches.get(i);
            lifted.add(new NumberExpr.Branch(b.condition(), substituteFast(expr, cond, b.value())));
        }
        return NumberExpr.cond(lifted, substituteFast(expr, cond, cond.otherwise()));
    }

    @NotNull
    private static NumberExpr substituteFast(NumberExpr expr, NumberExpr target, NumberExpr replacement) {
        return transform(expr, e -> e.equals(target) ? replacement : e);
    }

    @NotNull
    public static LootCount withUsedConditions(NumberExpr value, List<TooltipNode> conditions) {
        if (value instanceof NumberExpr.Cond cond) {
            List<NumberExpr.Branch> origBranches = cond.branches();
            ArrayList<TooltipNode> used = new ArrayList<>(origBranches.size());
            ArrayList<NumberExpr.Branch> branches = new ArrayList<>(origBranches.size());
            for (int i = 0; i < origBranches.size(); ++i) {
                NumberExpr.Branch branch = origBranches.get(i);
                int index = -1;
                if (branch.condition() >= 0) {
                    index = used.size();
                    used.add(conditions.get(branch.condition()));
                }
                branches.add(new NumberExpr.Branch(index, dropConditionsFast(branch.value())));
            }
            return new LootCount(NumberExpr.cond(branches, dropConditionsFast(cond.otherwise())), used);
        }
        return new LootCount(dropConditionsFast(value), Collections.emptyList());
    }

    @NotNull
    public static NumberExpr dropConditionsFast(NumberExpr expr) {
        if (expr instanceof NumberExpr.Const || expr instanceof NumberExpr.Var || expr instanceof NumberExpr.Opaque) {
            return expr;
        }
        if (expr instanceof NumberExpr.Range r) {
            NumberExpr min = r.min();
            NumberExpr max = r.max();
            NumberExpr newMin = min != null ? dropConditionsFast(min) : null;
            NumberExpr newMax = max != null ? dropConditionsFast(max) : null;
            return (newMin != min || newMax != max) ? NumberExpr.range(newMin, newMax, r.minClosed(), r.maxClosed()) : expr;
        }
        if (expr instanceof NumberExpr.Fn f) {
            List<NumberExpr> args = f.args();
            int size = args.size();
            ArrayList<NumberExpr> newArgs = null;
            for (int i = 0; i < size; ++i) {
                NumberExpr oldA = args.get(i);
                NumberExpr newA = dropConditionsFast(oldA);
                if (newArgs != null) {
                    newArgs.add(newA);
                } else if (newA != oldA) {
                    newArgs = new ArrayList<>(size);
                    for (int j = 0; j < i; ++j) {
                        newArgs.add(args.get(j));
                    }
                    newArgs.add(newA);
                }
            }
            return newArgs != null ? fnFast(f.id(), newArgs) : expr;
        }
        if (expr instanceof NumberExpr.Cond c) {
            List<NumberExpr.Branch> branches = c.branches();
            int size = branches.size();
            ArrayList<NumberExpr.Branch> newBranches = new ArrayList<>(size);
            boolean changed = false;
            for (int i = 0; i < size; ++i) {
                NumberExpr.Branch b = branches.get(i);
                NumberExpr oldV = b.value();
                NumberExpr newV = dropConditionsFast(oldV);
                if (b.condition() != -1 || newV != oldV) {
                    changed = true;
                    newBranches.add(new NumberExpr.Branch(-1, newV));
                } else {
                    newBranches.add(b);
                }
            }
            NumberExpr otherwise = c.otherwise();
            NumberExpr newOtherwise = dropConditionsFast(otherwise);
            return (changed || newOtherwise != otherwise) ? NumberExpr.cond(newBranches, newOtherwise) : expr;
        }
        if (expr instanceof NumberExpr.Lookup l) {
            NumberExpr index = l.index();
            NumberExpr newIndex = dropConditionsFast(index);
            List<NumberExpr> values = l.values();
            int size = values.size();
            ArrayList<NumberExpr> newValues = null;
            for (int i = 0; i < size; ++i) {
                NumberExpr oldV = values.get(i);
                NumberExpr newV = dropConditionsFast(oldV);
                if (newValues != null) {
                    newValues.add(newV);
                } else if (newV != oldV) {
                    newValues = new ArrayList<>(size);
                    for (int j = 0; j < i; ++j) {
                        newValues.add(values.get(j));
                    }
                    newValues.add(newV);
                }
            }
            NumberExpr fallback = l.fallback();
            NumberExpr newFallback = fallback != null ? dropConditionsFast(fallback) : null;
            return (newIndex != index || newValues != null || newFallback != fallback)
                    ? NumberExpr.lookup(newIndex, newValues != null ? newValues : values, newFallback)
                    : expr;
        }
        if (expr instanceof NumberExpr.Weighted w) {
            List<NumberExpr.WeightedEntry> entries = w.entries();
            int size = entries.size();
            ArrayList<NumberExpr.WeightedEntry> newEntries = null;
            for (int i = 0; i < size; ++i) {
                NumberExpr.WeightedEntry e = entries.get(i);
                NumberExpr oldV = e.value();
                NumberExpr newV = dropConditionsFast(oldV);
                if (newEntries != null) {
                    newEntries.add(newV != oldV ? new NumberExpr.WeightedEntry(e.weight(), newV) : e);
                } else if (newV != oldV) {
                    newEntries = new ArrayList<>(size);
                    for (int j = 0; j < i; ++j) {
                        newEntries.add(entries.get(j));
                    }
                    newEntries.add(new NumberExpr.WeightedEntry(e.weight(), newV));
                }
            }
            return newEntries != null ? NumberExpr.weighted(newEntries) : expr;
        }
        return expr;
    }

    // ==================== 线协议 100% 兼容编解码 ====================

    public static void encode(NumberExpr self, FriendlyByteBuf buf) {
        boolean fastCodec = AlioptConfig.enableEncodeDecodeOpt();
        if (self instanceof NumberExpr.Const c) {
            buf.writeByte(0);
            buf.writeDouble(c.value());
        } else if (self instanceof NumberExpr.Range r) {
            buf.writeByte(1);
            if (r.min() != null) {
                buf.writeBoolean(true);
                encode(r.min(), buf);
            } else {
                buf.writeBoolean(false);
            }
            if (r.max() != null) {
                buf.writeBoolean(true);
                encode(r.max(), buf);
            } else {
                buf.writeBoolean(false);
            }
            buf.writeBoolean(r.minClosed());
            buf.writeBoolean(r.maxClosed());
        } else if (self instanceof NumberExpr.Var v) {
            buf.writeByte(2);
            if (fastCodec) {
                WireCodecOptHelper.writeResourceLocation(buf, v.type());
            } else {
                buf.writeResourceLocation(v.type());
            }
            NumberText.encodeList(buf, v.args());
            buf.writeDouble(v.min());
            buf.writeDouble(v.max());
        } else if (self instanceof NumberExpr.Lookup l) {
            buf.writeByte(3);
            encode(l.index(), buf);
            encodeList(buf, l.values());
            if (l.fallback() != null) {
                buf.writeBoolean(true);
                encode(l.fallback(), buf);
            } else {
                buf.writeBoolean(false);
            }
        } else if (self instanceof NumberExpr.Fn f) {
            buf.writeByte(4);
            if (fastCodec) {
                WireCodecOptHelper.writeResourceLocation(buf, f.id());
            } else {
                buf.writeResourceLocation(f.id());
            }
            encodeList(buf, f.args());
        } else if (self instanceof NumberExpr.Cond c) {
            buf.writeByte(5);
            List<NumberExpr.Branch> branches = c.branches();
            int size = branches.size();
            buf.writeVarInt(size);
            for (int i = 0; i < size; ++i) {
                NumberExpr.Branch b = branches.get(i);
                buf.writeVarInt(b.condition());
                encode(b.value(), buf);
            }
            encode(c.otherwise(), buf);
        } else if (self instanceof NumberExpr.Weighted w) {
            buf.writeByte(6);
            List<NumberExpr.WeightedEntry> entries = w.entries();
            int size = entries.size();
            buf.writeVarInt(size);
            for (int i = 0; i < size; ++i) {
                NumberExpr.WeightedEntry e = entries.get(i);
                buf.writeDouble(e.weight());
                encode(e.value(), buf);
            }
        } else if (self instanceof NumberExpr.Opaque o) {
            buf.writeByte(7);
            buf.writeUtf(o.typeId());
        }
    }

    private static void encodeList(FriendlyByteBuf buf, List<NumberExpr> list) {
        int size = list.size();
        buf.writeVarInt(size);
        for (int i = 0; i < size; ++i) {
            encode(list.get(i), buf);
        }
    }

    @NotNull
    public static NumberExpr decode(FriendlyByteBuf buf) {
        boolean fastCodec = AlioptConfig.enableEncodeDecodeOpt();
        byte tag = buf.readByte();
        return switch (tag) {
            case 0 -> fastCodec ? constant(buf.readDouble()) : new NumberExpr.Const(buf.readDouble());
            case 1 -> new NumberExpr.Range(
                    buf.readBoolean() ? decode(buf) : null,
                    buf.readBoolean() ? decode(buf) : null,
                    buf.readBoolean(),
                    buf.readBoolean()
            );
            case 2 -> new NumberExpr.Var(
                    fastCodec ? WireCodecOptHelper.readResourceLocation(buf) : buf.readResourceLocation(),
                    NumberText.decodeList(buf),
                    buf.readDouble(),
                    buf.readDouble()
            );
            case 3 -> new NumberExpr.Lookup(
                    decode(buf),
                    decodeList(buf, fastCodec),
                    buf.readBoolean() ? decode(buf) : null
            );
            case 4 -> new NumberExpr.Fn(
                    fastCodec ? WireCodecOptHelper.readResourceLocation(buf) : buf.readResourceLocation(),
                    decodeList(buf, fastCodec)
            );
            case 5 -> {
                int size = buf.readVarInt();
                List<NumberExpr.Branch> branches;
                if (fastCodec && size == 0) {
                    branches = List.of();
                } else if (fastCodec && size == 1) {
                    branches = List.of(new NumberExpr.Branch(buf.readVarInt(), decode(buf)));
                } else if (fastCodec && size == 2) {
                    NumberExpr.Branch b0 = new NumberExpr.Branch(buf.readVarInt(), decode(buf));
                    NumberExpr.Branch b1 = new NumberExpr.Branch(buf.readVarInt(), decode(buf));
                    branches = List.of(b0, b1);
                } else {
                    ArrayList<NumberExpr.Branch> arr = new ArrayList<>(size);
                    for (int i = 0; i < size; ++i) {
                        arr.add(new NumberExpr.Branch(buf.readVarInt(), decode(buf)));
                    }
                    branches = arr;
                }
                yield new NumberExpr.Cond(branches, decode(buf));
            }
            case 6 -> {
                int size = buf.readVarInt();
                List<NumberExpr.WeightedEntry> entries;
                if (fastCodec && size == 1) {
                    entries = List.of(new NumberExpr.WeightedEntry(buf.readDouble(), decode(buf)));
                } else if (fastCodec && size == 2) {
                    NumberExpr.WeightedEntry e0 = new NumberExpr.WeightedEntry(buf.readDouble(), decode(buf));
                    NumberExpr.WeightedEntry e1 = new NumberExpr.WeightedEntry(buf.readDouble(), decode(buf));
                    entries = List.of(e0, e1);
                } else {
                    ArrayList<NumberExpr.WeightedEntry> arr = new ArrayList<>(size);
                    for (int i = 0; i < size; ++i) {
                        arr.add(new NumberExpr.WeightedEntry(buf.readDouble(), decode(buf)));
                    }
                    entries = arr;
                }
                yield new NumberExpr.Weighted(entries);
            }
            case 7 -> new NumberExpr.Opaque(buf.readUtf());
            default -> throw new IllegalStateException("Unknown number expression tag " + tag);
        };
    }

    @NotNull
    private static List<NumberExpr> decodeList(FriendlyByteBuf buf, boolean fastCodec) {
        int size = buf.readVarInt();
        if (fastCodec) {
            if (size == 0) {
                return List.of();
            }
            if (size == 1) {
                return List.of(decode(buf));
            }
            if (size == 2) {
                NumberExpr e0 = decode(buf);
                NumberExpr e1 = decode(buf);
                return List.of(e0, e1);
            }
        }
        ArrayList<NumberExpr> list = new ArrayList<>(size);
        for (int i = 0; i < size; ++i) {
            list.add(decode(buf));
        }
        return list;
    }
}
