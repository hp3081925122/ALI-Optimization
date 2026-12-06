package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.mixin.accessor.TooltipNodeInvoker;
import com.hp.aliopt.opt.TooltipNodeAccess;
import com.hp.aliopt.opt.TooltipPaletteAccess;
import com.yanny.aci.api.ICoreClientUtils;
import com.yanny.aci.tooltip.CacheKey;
import com.yanny.aci.tooltip.RawTooltipNode;
import com.yanny.aci.tooltip.TooltipNode;
import com.yanny.aci.tooltip.TooltipNodePalette;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 优化 ACI TooltipNodePalette：
 * 1. 以每调色板局部 HashMap 字符串池取代全局 String.intern() 锁竞争与 Stream 分配。
 * 2. 客户端解码时直接按服务端已去重索引表顺序构造 TooltipNode 写入 idToNode，跳过冗余的 CacheKey 哈希查表与 nodeToId 填充。
 */
@Mixin(value = TooltipNodePalette.class, remap = false)
public abstract class MixinTooltipNodePalette implements TooltipPaletteAccess {
    @Unique
    private static final CacheKey ALIOPT_EMPTY_KEY = new CacheKey(null, null, null, null, null, TooltipNode.FLAG_EMPTY, Collections.emptyList());

    @Shadow
    @Final
    private Map<CacheKey, TooltipNode> pool;

    @Shadow
    @Final
    private List<TooltipNode> idToNode;

    @Shadow
    @Final
    private Map<TooltipNode, Integer> nodeToId;

    @Shadow
    private int hits;

    @Shadow
    private int misses;

    @Unique
    private final Map<String, String> aliopt$stringPool = new HashMap<>(4096);

    @Unique
    @Nullable
    private TooltipNode aliopt$emptyNode;

    @Unique
    @Nullable
    private String aliopt$dedupString(@Nullable String s) {
        if (s == null) {
            return null;
        }
        String existing = this.aliopt$stringPool.get(s);
        if (existing != null) {
            return existing;
        }
        this.aliopt$stringPool.put(s, s);
        return s;
    }

    @Unique
    @Nullable
    private List<String> aliopt$dedupValues(@Nullable List<String> values) {
        if (values == null) {
            return null;
        }
        int n = values.size();
        if (n == 0) {
            return Collections.emptyList();
        }
        if (n == 1) {
            return Collections.singletonList(aliopt$dedupString(values.get(0)));
        }
        String[] arr = new String[n];
        for (int i = 0; i < n; ++i) {
            arr[i] = aliopt$dedupString(values.get(i));
        }
        return Arrays.asList(arr);
    }

    @Override
    public TooltipNode aliopt$getOrCreateEmpty() {
        TooltipNode empty = this.aliopt$emptyNode;
        if (empty != null) {
            ++this.hits;
            return empty;
        }
        TooltipNode cached = this.pool.get(ALIOPT_EMPTY_KEY);
        if (cached != null) {
            this.aliopt$emptyNode = cached;
            ++this.hits;
            return cached;
        }
        TooltipNode newNode = TooltipNodeInvoker.aliopt$create(ALIOPT_EMPTY_KEY);
        int id = this.idToNode.size();
        ((TooltipNodeAccess) (Object) newNode).aliopt$setPaletteId((TooltipNodePalette) (Object) this, id);
        this.aliopt$emptyNode = newNode;
        ++this.misses;
        this.pool.put(ALIOPT_EMPTY_KEY, newNode);
        this.nodeToId.put(newNode, id);
        this.idToNode.add(newNode);
        return newNode;
    }

    @Inject(method = "getOrCreate", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetOrCreate(CacheKey key, CallbackInfoReturnable<TooltipNode> cir) {
        if (!AlioptConfig.enableFastTooltipPalette()) {
            return;
        }
        if ((key.flags() & TooltipNode.FLAG_EMPTY) != 0) {
            cir.setReturnValue(this.aliopt$getOrCreateEmpty());
            return;
        }
        TooltipNode cached = this.pool.get(key);
        if (cached != null) {
            ++this.hits;
            cir.setReturnValue(cached);
            return;
        }
        List<TooltipNode> children = key.children().isEmpty()
                ? Collections.emptyList()
                : List.copyOf(key.children());
        CacheKey storedKey = new CacheKey(
                aliopt$dedupString(key.key()),
                aliopt$dedupValues(key.values()),
                key.componentValue(),
                key.number(),
                key.intervals(),
                key.flags(),
                children
        );
        TooltipNode newNode = TooltipNodeInvoker.aliopt$create(storedKey);
        int id = this.idToNode.size();
        ((TooltipNodeAccess) (Object) newNode).aliopt$setPaletteId((TooltipNodePalette) (Object) this, id);
        ++this.misses;
        this.pool.put(storedKey, newNode);
        this.nodeToId.put(newNode, id);
        this.idToNode.add(newNode);
        cir.setReturnValue(newNode);
    }

    @Inject(method = "getNodeId", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetNodeId(TooltipNode node, CallbackInfoReturnable<Integer> cir) {
        if (!AlioptConfig.enableTooltipBuilderOpt() || node == null) {
            return;
        }
        int id = ((TooltipNodeAccess) (Object) node).aliopt$getPaletteId((TooltipNodePalette) (Object) this);
        if (id >= 0 && id < this.idToNode.size() && this.idToNode.get(id) == node) {
            cir.setReturnValue(id);
        }
    }

    @Inject(method = "decode", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastDecode(ICoreClientUtils<?, ?, ?> utils, RegistryFriendlyByteBuf buf, CallbackInfo ci) {
        if (!AlioptConfig.enableFastTooltipPalette()) {
            return;
        }
        int size = buf.readVarInt();
        ArrayList<RawTooltipNode> rawNodes = new ArrayList<>(size);
        this.idToNode.clear();
        this.pool.clear();
        this.nodeToId.clear();
        this.aliopt$stringPool.clear();
        this.aliopt$emptyNode = null;
        if (this.idToNode instanceof ArrayList<TooltipNode> arr) {
            arr.ensureCapacity(size);
        }

        for (int i = 0; i < size; ++i) {
            rawNodes.add(TooltipNode.decodeRaw(utils, buf));
        }

        TooltipNode sharedEmpty = null;
        for (int i = 0; i < size; ++i) {
            RawTooltipNode raw = rawNodes.get(i);
            short flags = raw.flags();
            if ((flags & TooltipNode.FLAG_EMPTY) != 0) {
                if (sharedEmpty == null) {
                    sharedEmpty = TooltipNodeInvoker.aliopt$create(
                            new CacheKey(null, null, null, null, null, TooltipNode.FLAG_EMPTY, Collections.emptyList())
                    );
                }
                this.idToNode.add(sharedEmpty);
                continue;
            }
            List<Integer> rawChildren = raw.children();
            List<TooltipNode> children;
            int childCount = rawChildren.size();
            if (childCount == 0) {
                children = Collections.emptyList();
            } else if (childCount == 1) {
                children = Collections.singletonList(this.idToNode.get(rawChildren.get(0)));
            } else {
                TooltipNode[] childArr = new TooltipNode[childCount];
                for (int c = 0; c < childCount; ++c) {
                    childArr[c] = this.idToNode.get(rawChildren.get(c));
                }
                children = Arrays.asList(childArr);
            }

            List<String> valList = null;
            if ((flags & TooltipNode.FLAG_HAS_VALUE) != 0 && raw.values() != null) {
                String[] rawVals = raw.values();
                String[] deduped = new String[rawVals.length];
                for (int v = 0; v < rawVals.length; ++v) {
                    deduped[v] = aliopt$dedupString(rawVals[v]);
                }
                valList = Arrays.asList(deduped);
            }

            CacheKey key = new CacheKey(
                    aliopt$dedupString(raw.key()),
                    valList,
                    raw.componentValue(),
                    raw.number(),
                    raw.intervals(),
                    flags,
                    children
            );
            this.idToNode.add(TooltipNodeInvoker.aliopt$create(key));
        }
        // 解码完成后立即释放临时字符串去重表，不常驻客户端内存
        this.aliopt$stringPool.clear();
        ci.cancel();
    }

    @Inject(method = "clear", at = @At("TAIL"))
    private void aliopt$onClear(CallbackInfo ci) {
        this.aliopt$stringPool.clear();
        this.aliopt$emptyNode = null;
    }
}
