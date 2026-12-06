package com.hp.aliopt.opt;

import org.jetbrains.annotations.Nullable;

/**
 * 挂接在 ACI ManagedRegistry 上的无 Optional 装箱直查访问接口（S3）。
 */
public interface ManagedRegistryAccess<K, V> {
    @Nullable
    V aliopt$findRaw(K key);

    @Nullable
    V aliopt$getRaw(K key);
}
