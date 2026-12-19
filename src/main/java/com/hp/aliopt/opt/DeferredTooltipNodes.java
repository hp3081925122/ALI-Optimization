package com.hp.aliopt.opt;

import com.hp.aliopt.mixin.accessor.TooltipNodeInvoker;
import com.yanny.aci.tooltip.CacheKey;
import com.yanny.aci.tooltip.TooltipNode;
import com.yanny.aci.tooltip.TooltipNodePalette;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 只在遇到前向引用时建立依赖关系。每条边仅登记和通知一次。 */
public final class DeferredTooltipNodes {
    private final Map<Integer, List<Pending>> parents = new HashMap<>();
    private final ArrayDeque<Pending> ready = new ArrayDeque<>();
    private final List<Pending> nodes = new ArrayList<>();

    public void add(int id, CacheKey key, int[] childIds, TooltipNode[] children) {
        this.nodes.add(new Pending(id, key, childIds, children));
    }

    public void resolve(TooltipNodePalette owner, List<TooltipNode> entries) {
        for (Pending node : this.nodes) {
            for (int i = 0; i < node.children.length; ++i) {
                if (node.children[i] != null) {
                    continue;
                }
                int childId = node.childIds[i];
                if (childId < 0 || childId >= entries.size()) {
                    throw new IllegalArgumentException("Invalid tooltip child id " + childId);
                }
                if (entries.get(childId) == null) {
                    this.parents.computeIfAbsent(childId, unused -> new ArrayList<>(1)).add(node);
                    ++node.missing;
                }
            }
            if (node.missing == 0) {
                this.ready.add(node);
            }
        }
        int completed = 0;
        while (!this.ready.isEmpty()) {
            Pending node = this.ready.removeFirst();
            for (int i = 0; i < node.children.length; ++i) {
                if (node.children[i] == null) {
                    node.children[i] = entries.get(node.childIds[i]);
                }
            }
            CacheKey key = node.key;
            TooltipNode value = TooltipNodeInvoker.aliopt$create(new CacheKey(key.key(), key.values(),
                    key.componentValue(), key.number(), key.intervals(), key.flags(), Arrays.asList(node.children)));
            ((TooltipNodeAccess) (Object) value).aliopt$setPaletteId(owner, node.id);
            entries.set(node.id, value);
            ++completed;
            List<Pending> waiting = this.parents.remove(node.id);
            if (waiting != null) {
                for (Pending parent : waiting) {
                    if (--parent.missing == 0) {
                        this.ready.add(parent);
                    }
                }
            }
        }
        if (completed != this.nodes.size()) {
            throw new IllegalArgumentException("Cyclic tooltip references in decoded palette");
        }
    }

    private static final class Pending {
        final int id;
        final CacheKey key;
        final int[] childIds;
        final TooltipNode[] children;
        int missing;

        Pending(int id, CacheKey key, int[] childIds, TooltipNode[] children) {
            this.id = id;
            this.key = key;
            this.childIds = childIds;
            this.children = children;
        }
    }
}
