package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.aci.api.NumberExpr;
import com.yanny.aci.api.NumberText;
import com.yanny.aci.number.NumberFormatter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 优化 ACI NumberFormatter.labels（M1）：
 * 常量表达式 O(1) 返回空表，复杂表达式改为只读递归收集，避免触发 NumberExpr.transform。
 */
@Mixin(value = NumberFormatter.class, remap = false)
public abstract class MixinNumberFormatter {
    @Inject(method = "labels", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastLabels(NumberExpr expr, CallbackInfoReturnable<List<NumberText>> cir) {
        if (!AlioptConfig.enableNumberExprOpt()) {
            return;
        }
        if (expr instanceof NumberExpr.Const) {
            cir.setReturnValue(Collections.emptyList());
            return;
        }
        if (expr instanceof NumberExpr.Range r
                && (r.min() == null || r.min() instanceof NumberExpr.Const)
                && (r.max() == null || r.max() instanceof NumberExpr.Const)) {
            cir.setReturnValue(Collections.emptyList());
            return;
        }
        LinkedHashSet<NumberText> labels = null;
        labels = aliopt$collectLabels(expr, labels);
        cir.setReturnValue(labels == null || labels.isEmpty() ? Collections.emptyList() : new ArrayList<>(labels));
    }

    @Unique
    private static LinkedHashSet<NumberText> aliopt$collectLabels(NumberExpr expr, LinkedHashSet<NumberText> out) {
        if (expr instanceof NumberExpr.Const) {
            return out;
        }
        if (expr instanceof NumberExpr.Var v) {
            if (!v.type().equals(NumberExpr.LEVEL)) {
                if (out == null) {
                    out = new LinkedHashSet<>(4);
                }
                out.add(new NumberText.Key(NumberFormatter.varKey(v.type()) + ".desc", v.args()));
            }
            return out;
        }
        if (expr instanceof NumberExpr.Opaque o) {
            if (out == null) {
                out = new LinkedHashSet<>(4);
            }
            out.add(NumberText.str(o.typeId()));
            return out;
        }
        if (expr instanceof NumberExpr.Range r) {
            if (r.min() != null) {
                out = aliopt$collectLabels(r.min(), out);
            }
            if (r.max() != null) {
                out = aliopt$collectLabels(r.max(), out);
            }
            return out;
        }
        if (expr instanceof NumberExpr.Lookup l) {
            out = aliopt$collectLabels(l.index(), out);
            List<NumberExpr> values = l.values();
            for (int i = 0; i < values.size(); ++i) {
                out = aliopt$collectLabels(values.get(i), out);
            }
            if (l.fallback() != null) {
                out = aliopt$collectLabels(l.fallback(), out);
            }
            return out;
        }
        if (expr instanceof NumberExpr.Fn f) {
            List<NumberExpr> args = f.args();
            for (int i = 0; i < args.size(); ++i) {
                out = aliopt$collectLabels(args.get(i), out);
            }
            if (f.function() == null) {
                if (out == null) {
                    out = new LinkedHashSet<>(4);
                }
                out.add(NumberText.str(f.id().toString()));
            }
            return out;
        }
        if (expr instanceof NumberExpr.Cond c) {
            List<NumberExpr.Branch> branches = c.branches();
            for (int i = 0; i < branches.size(); ++i) {
                out = aliopt$collectLabels(branches.get(i).value(), out);
            }
            return aliopt$collectLabels(c.otherwise(), out);
        }
        if (expr instanceof NumberExpr.Weighted w) {
            List<NumberExpr.WeightedEntry> entries = w.entries();
            for (int i = 0; i < entries.size(); ++i) {
                out = aliopt$collectLabels(entries.get(i).value(), out);
            }
        }
        return out;
    }
}
