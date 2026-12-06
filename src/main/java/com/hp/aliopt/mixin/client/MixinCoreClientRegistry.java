package com.hp.aliopt.mixin.client;

import com.google.common.collect.BiMap;
import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.ManagedRegistryAccess;
import com.yanny.aci.api.ICoreClientRegistry;
import com.yanny.aci.api.ICoreClientUtils;
import com.yanny.aci.api.ICoreDataNode;
import com.yanny.aci.api.ICoreWidgetUtils;
import com.yanny.aci.api.IWidget;
import com.yanny.aci.api.RelativeRect;
import com.yanny.aci.api.WidgetDirection;
import com.yanny.aci.manager.CoreClientRegistry;
import com.yanny.aci.manager.CoreCommonRegistry;
import com.yanny.aci.manager.ManagedRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * 优化 ACI CoreClientRegistry 客户端解码与控件创建热路径（M2）：
 * 1. 缓存 index -> translationKey 数组，消除 getTranslationKey 的 Integer 装箱与 HashBiMap.inverse() 查询。
 * 2. getDataNodeFactory 与 createWidgets 复用 ManagedRegistryAccess 无 Optional 直查，消除 Lambda 与 Optional 分配。
 */
@Mixin(value = CoreClientRegistry.class, remap = false)
public abstract class MixinCoreClientRegistry<TConfig, TCommonUtils extends CoreCommonRegistry<TConfig>, TDataNode extends ICoreDataNode<?>, TWidgetUtils extends ICoreWidgetUtils<?, ?, ?, ?>, TClientUtils extends ICoreClientUtils<?, ?, ?>> {
    @Shadow
    @Final
    private ManagedRegistry<ResourceLocation, ICoreClientRegistry.IWidgetFactory<TDataNode, TWidgetUtils>> widgetMap;

    @Shadow
    @Final
    private ManagedRegistry<ResourceLocation, BiFunction<TClientUtils, RegistryFriendlyByteBuf, TDataNode>> dataNodeFactoryMap;

    @Shadow
    @Final
    protected TCommonUtils commonUtils;

    @Shadow
    public abstract ICoreClientRegistry.IWidgetFactory<TDataNode, TWidgetUtils> getMissingWidgetFactory();

    @Unique
    @Nullable
    private String[] aliopt$keyByIndex;

    @Unique
    private int aliopt$cachedDictSize = -1;

    @Inject(method = "getTranslationKey", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetTranslationKey(int index, CallbackInfoReturnable<@Nullable String> cir) {
        if (!AlioptConfig.enableEncodeDecodeOpt()) {
            return;
        }
        BiMap<String, Integer> dict = this.commonUtils.getDictionary();
        int size = dict.size();
        String[] table = this.aliopt$keyByIndex;
        if (table == null || this.aliopt$cachedDictSize != size) {
            int maxIdx = size;
            for (Integer v : dict.values()) {
                if (v != null && v >= maxIdx) {
                    maxIdx = v + 1;
                }
            }
            String[] built = new String[maxIdx];
            for (Map.Entry<String, Integer> entry : dict.entrySet()) {
                Integer idx = entry.getValue();
                if (idx != null && idx >= 0 && idx < built.length) {
                    built[idx] = entry.getKey();
                }
            }
            this.aliopt$keyByIndex = built;
            this.aliopt$cachedDictSize = size;
            table = built;
        }
        cir.setReturnValue(index >= 0 && index < table.length ? table[index] : null);
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "getDataNodeFactory", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetDataNodeFactory(
            ResourceLocation id,
            CallbackInfoReturnable<BiFunction<TClientUtils, RegistryFriendlyByteBuf, TDataNode>> cir
    ) {
        if (!AlioptConfig.enableEncodeDecodeOpt()) {
            return;
        }
        BiFunction<TClientUtils, RegistryFriendlyByteBuf, TDataNode> factory =
                ((ManagedRegistryAccess<ResourceLocation, BiFunction<TClientUtils, RegistryFriendlyByteBuf, TDataNode>>) (Object) this.dataNodeFactoryMap)
                        .aliopt$getRaw(id);
        if (factory == null) {
            throw new IllegalStateException(String.format("Failed to construct data node - node {%s} was not registered!", id));
        }
        cir.setReturnValue(factory);
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "createWidgets", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastCreateWidgets(
            TWidgetUtils utils,
            List<TDataNode> entries,
            RelativeRect parent,
            int maxWidth,
            CallbackInfoReturnable<List<IWidget>> cir
    ) {
        if (!AlioptConfig.enableClientRenderOpt()) {
            return;
        }
        int entryCount = entries.size();
        ArrayList<IWidget> widgets = new ArrayList<>(entryCount);
        ManagedRegistryAccess<ResourceLocation, ICoreClientRegistry.IWidgetFactory<TDataNode, TWidgetUtils>> mapAccess =
                (ManagedRegistryAccess<ResourceLocation, ICoreClientRegistry.IWidgetFactory<TDataNode, TWidgetUtils>>) (Object) this.widgetMap;
        ICoreClientRegistry.IWidgetFactory<TDataNode, TWidgetUtils> missingFactory = null;
        for (int i = 0; i < entryCount; ++i) {
            TDataNode entry = entries.get(i);
            ICoreClientRegistry.IWidgetFactory<TDataNode, TWidgetUtils> factory = mapAccess.aliopt$getRaw(entry.getId());
            if (factory == null) {
                if (missingFactory == null) {
                    missingFactory = this.getMissingWidgetFactory();
                }
                factory = missingFactory;
            }
            widgets.add(factory.create(utils, entry, new RelativeRect(0, 0, maxWidth, 0, parent), maxWidth));
        }

        int posX = 0;
        int posY = 0;
        int w = 0;
        int h = 0;
        WidgetDirection lastDirection = null;
        for (int i = 0; i < entryCount; ++i) {
            IWidget widget = widgets.get(i);
            WidgetDirection direction = widget.getDirection();
            RelativeRect bounds = widget.getRect();
            if (lastDirection != null) {
                if (lastDirection == WidgetDirection.HORIZONTAL && direction == WidgetDirection.HORIZONTAL) {
                    if (parent.getX() + posX + bounds.getWidth() <= maxWidth) {
                        bounds.setOffset(posX, posY);
                        posX += bounds.getWidth();
                    } else {
                        posX = bounds.getWidth();
                        posY += widgets.get(i - 1).getRect().getHeight();
                        bounds.setOffset(0, posY);
                    }
                } else {
                    posX = 0;
                    if (direction != lastDirection) {
                        if (lastDirection == WidgetDirection.HORIZONTAL) {
                            posY += widgets.get(i - 1).getRect().getHeight() + 2;
                        }
                        bounds.setOffset(posX, posY);
                    } else {
                        bounds.setOffset(posX, posY);
                    }
                    if (direction != WidgetDirection.HORIZONTAL) {
                        posY += bounds.getHeight() + 2;
                    } else {
                        posX += bounds.getWidth();
                    }
                }
            } else {
                bounds.setOffset(posX, posY);
                if (direction == WidgetDirection.HORIZONTAL) {
                    posX += bounds.getWidth();
                } else {
                    posY += bounds.getHeight() + 2;
                }
            }
            w = Math.max(w, bounds.getOffsetX() + bounds.getWidth());
            h = Math.max(h, bounds.getOffsetY() + bounds.getHeight());
            lastDirection = direction;
        }
        parent.setDimensions(w, h);
        cir.setReturnValue(widgets);
    }
}
