package com.hp.aliopt.opt;

import org.jetbrains.annotations.NotNull;

import java.util.AbstractSet;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/**
 * 保持原始有序集合遍历顺序、同时提供 O(1) contains 查询的只读包装集合（H3）。
 */
public final class FastLookupSortedSet<E> extends AbstractSet<E> {
    private final Set<E> ordered;
    private final HashSet<E> fastLookup;

    public FastLookupSortedSet(Set<E> ordered) {
        this.ordered = ordered;
        this.fastLookup = new HashSet<>(Math.max(16, ordered.size() * 2));
        this.fastLookup.addAll(ordered);
    }

    @Override
    public boolean contains(Object o) {
        return this.fastLookup.contains(o);
    }

    @Override
    @NotNull
    public Iterator<E> iterator() {
        return this.ordered.iterator();
    }

    @Override
    public int size() {
        return this.ordered.size();
    }

    @Override
    public boolean isEmpty() {
        return this.ordered.isEmpty();
    }
}
