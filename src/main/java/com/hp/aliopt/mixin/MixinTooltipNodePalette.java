package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.mixin.accessor.TooltipNodeInvoker;
import com.hp.aliopt.opt.TooltipNodeAccess;
import com.hp.aliopt.opt.TooltipPaletteAccess;
import com.yanny.aci.CommonLogUtils;
import com.yanny.aci.api.ICoreClientUtils;
import com.yanny.aci.api.NumberInterval;
import com.yanny.aci.language.CoreLang;
import com.yanny.aci.tooltip.CacheKey;
import com.yanny.aci.tooltip.TooltipNode;
import com.yanny.aci.tooltip.TooltipNodePalette;
import com.yanny.aci.tooltip.TooltipNumber;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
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
 * 优化 ACI TooltipNodePalette（S2 & H4）：
 * 1. 以每调色板局部 HashMap 字符串池取代全局 String.intern() 锁竞争与 Stream 分配。
 * 2. 客户端解码改为单遍流式直解（附乱序安全回退），彻底消除 RawTooltipNode 与百万级 Integer 装箱分配。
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
        this.idToNode.clear();
        this.pool.clear();
        this.nodeToId.clear();
        this.aliopt$stringPool.clear();
        this.aliopt$emptyNode = null;
        if (this.idToNode instanceof ArrayList<TooltipNode> arr) {
            arr.ensureCapacity(size);
        }

        TooltipNode sharedEmpty = null;
        ArrayList<Object[]> deferred = null;

        for (int i = 0; i < size; ++i) {
            short flags = buf.readShort();
            if ((flags & TooltipNode.FLAG_EMPTY) != 0) {
                if (sharedEmpty == null) {
                    sharedEmpty = TooltipNodeInvoker.aliopt$create(ALIOPT_EMPTY_KEY);
                }
                this.idToNode.add(sharedEmpty);
                continue;
            }

            String key = null;
            if ((flags & TooltipNode.FLAG_HAS_KEY) != 0) {
                if ((flags & TooltipNode.FLAG_INDEX_KEY) != 0) {
                    key = utils.getTranslationKey(buf.readVarInt());
                    if (key == null) {
                        CommonLogUtils.getLogger(utils.getModId()).warn("Unable to decode indexed key! Version mismatch!");
                        key = CoreLang.Utils.NOT_IMPLEMENTED.singular();
                    }
                } else {
                    key = aliopt$dedupString(buf.readUtf());
                }
            }

            Component component = (flags & TooltipNode.FLAG_COMPONENT) != 0
                    ? ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf)
                    : null;
            TooltipNumber number = (flags & TooltipNode.FLAG_NUMBER) != 0
                    ? TooltipNumber.decode(buf)
                    : null;
            List<NumberInterval> intervals = (flags & TooltipNode.FLAG_INTERVALS) != 0
                    ? aliopt$readIntervals(buf)
                    : null;

            List<String> valList = null;
            if ((flags & TooltipNode.FLAG_HAS_VALUE) != 0) {
                int valCount = buf.readVarInt();
                if (valCount == 0) {
                    valList = Collections.emptyList();
                } else if (valCount == 1) {
                    valList = Collections.singletonList(aliopt$dedupString(buf.readUtf()));
                } else {
                    String[] deduped = new String[valCount];
                    for (int v = 0; v < valCount; ++v) {
                        deduped[v] = aliopt$dedupString(buf.readUtf());
                    }
                    valList = Arrays.asList(deduped);
                }
            }

            int childCount = buf.readVarInt();
            if (childCount == 0) {
                CacheKey cacheKey = new CacheKey(key, valList, component, number, intervals, flags, Collections.emptyList());
                this.idToNode.add(TooltipNodeInvoker.aliopt$create(cacheKey));
            } else if (childCount == 1) {
                int cid = buf.readVarInt();
                if (cid >= 0 && cid < i && this.idToNode.get(cid) != null) {
                    CacheKey cacheKey = new CacheKey(key, valList, component, number, intervals, flags, Collections.singletonList(this.idToNode.get(cid)));
                    this.idToNode.add(TooltipNodeInvoker.aliopt$create(cacheKey));
                } else {
                    if (deferred == null) {
                        deferred = new ArrayList<>();
                    }
                    deferred.add(new Object[]{i, key, valList, component, number, intervals, flags, new int[]{cid}});
                    this.idToNode.add(null);
                }
            } else {
                TooltipNode[] childArr = new TooltipNode[childCount];
                int[] rawIds = null;
                boolean outOfOrder = false;
                for (int c = 0; c < childCount; ++c) {
                    int cid = buf.readVarInt();
                    if (!outOfOrder && cid >= 0 && cid < i) {
                        TooltipNode resolved = this.idToNode.get(cid);
                        if (resolved != null) {
                            childArr[c] = resolved;
                            continue;
                        }
                    }
                    if (!outOfOrder) {
                        outOfOrder = true;
                        rawIds = new int[childCount];
                        for (int prev = 0; prev < c; ++prev) {
                            rawIds[prev] = -1;
                        }
                    }
                    rawIds[c] = cid;
                }
                if (!outOfOrder) {
                    CacheKey cacheKey = new CacheKey(key, valList, component, number, intervals, flags, Arrays.asList(childArr));
                    this.idToNode.add(TooltipNodeInvoker.aliopt$create(cacheKey));
                } else {
                    if (deferred == null) {
                        deferred = new ArrayList<>();
                    }
                    deferred.add(new Object[]{i, key, valList, component, number, intervals, flags, rawIds, childArr});
                    this.idToNode.add(null);
                }
            }
        }

        // 乱序安全回退：仅当服务端流未按严格拓扑序编码时执行
        if (deferred != null) {
            boolean progress = true;
            while (progress && !deferred.isEmpty()) {
                progress = false;
                for (int idx = 0; idx < deferred.size(); ) {
                    Object[] item = deferred.get(idx);
                    int nodeIndex = (Integer) item[0];
                    int[] childIds = (int[]) item[7];
                    TooltipNode[] preResolved = item.length > 8 ? (TooltipNode[]) item[8] : new TooltipNode[childIds.length];
                    boolean ready = true;
                    for (int c = 0; c < childIds.length; ++c) {
                        if (preResolved[c] == null) {
                            TooltipNode child = this.idToNode.get(childIds[c]);
                            if (child == null) {
                                ready = false;
                                break;
                            }
                            preResolved[c] = child;
                        }
                    }
                    if (ready) {
                        List<TooltipNode> children = preResolved.length == 1
                                ? Collections.singletonList(preResolved[0])
                                : Arrays.asList(preResolved);
                        @SuppressWarnings("unchecked")
                        List<String> valList = (List<String>) item[2];
                        @SuppressWarnings("unchecked")
                        List<NumberInterval> intervals = (List<NumberInterval>) item[5];
                        CacheKey cacheKey = new CacheKey(
                                (String) item[1],
                                valList,
                                (Component) item[3],
                                (TooltipNumber) item[4],
                                intervals,
                                (Short) item[6],
                                children
                        );
                        this.idToNode.set(nodeIndex, TooltipNodeInvoker.aliopt$create(cacheKey));
                        deferred.remove(idx);
                        progress = true;
                    } else {
                        ++idx;
                    }
                }
            }
        }

        // 解码完成后立即释放临时字符串去重表，不常驻客户端内存
        this.aliopt$stringPool.clear();
        ci.cancel();
    }

    @Unique
    private static List<NumberInterval> aliopt$readIntervals(RegistryFriendlyByteBuf buf) {
        int count = buf.readVarInt();
        if (count == 0) {
            return Collections.emptyList();
        }
        ArrayList<NumberInterval> list = new ArrayList<>(count);
        for (int i = 0; i < count; ++i) {
            list.add(new NumberInterval(buf.readDouble(), buf.readDouble(), buf.readBoolean(), buf.readBoolean()));
        }
        return list;
    }

    @Inject(method = "clear", at = @At("TAIL"))
    private void aliopt$onClear(CallbackInfo ci) {
        this.aliopt$stringPool.clear();
        this.aliopt$emptyNode = null;
    }
}
