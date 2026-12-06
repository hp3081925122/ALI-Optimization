package com.hp.aliopt.opt;

import com.hp.aliopt.mixin.accessor.CoreClientRegistryAccessor;
import com.yanny.ali.manager.AliClientRegistry;
import com.yanny.ali.manager.PluginManager;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.loading.FMLEnvironment;

import java.util.concurrent.CompletableFuture;

/**
 * 单人内置服务端到本地客户端的零网络直传桥接（按运行端隔离，避免专用服务端触碰客户端类）。
 */
public final class LocalSyncBridge {
    private LocalSyncBridge() {
    }

    /**
     * 尝试将本地未压缩数据直接交付给同 JVM 内的 AliClientRegistry。
     *
     * @return 成功直传返回 true；若当前为专用服务端或客户端未就绪则返回 false（回退标准发包）。
     */
    public static boolean tryDeliverToLocalClient(byte[] taggedLocalRaw) {
        if (FMLEnvironment.dist != Dist.CLIENT || taggedLocalRaw == null) {
            return false;
        }
        return ClientDelivery.deliver(taggedLocalRaw);
    }

    /**
     * 延迟加载的客户端侧投递器。
     */
    private static final class ClientDelivery {
        private static boolean deliver(byte[] taggedLocalRaw) {
            AliClientRegistry clientRegistry = PluginManager.getInstance().clientRegistry;
            if (clientRegistry == null) {
                return false;
            }
            CompletableFuture<byte[]> promise = ((CoreClientRegistryAccessor) (Object) clientRegistry)
                    .aliopt$getActiveDataPromise()
                    .get();
            if (promise == null) {
                return false;
            }
            if (!promise.isDone()) {
                promise.complete(taggedLocalRaw);
                return true;
            }
            return false;
        }
    }
}
