package com.hp.aliopt.opt;

import com.hp.aliopt.Aliopt;
import com.hp.aliopt.config.AlioptConfig;
import com.yanny.ali.forge.AliMod;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TagsUpdatedEvent;
import net.minecraftforge.event.TickEvent;

import java.util.function.Consumer;

/** 远程服的首批配方可能先于标签到达，此时建立索引会漏掉分类与标签物品。 */
public final class JeiLoginOrder implements Consumer<Object> {
    private static final int MAX_WAIT_TICKS = 40;
    private final Consumer<Object> listener;
    private ClientPlayerNetworkEvent.LoggingIn pending;
    private boolean tagsReady;
    private int ticksLeft;

    public JeiLoginOrder(Consumer<Object> listener) {
        this.listener = listener;
        MinecraftForge.EVENT_BUS.addListener(this::onTags);
        MinecraftForge.EVENT_BUS.addListener(this::onTick);
        MinecraftForge.EVENT_BUS.addListener(this::onLogout);
    }

    @Override
    public void accept(Object event) {
        if (!(event instanceof ClientPlayerNetworkEvent.LoggingIn login)) {
            this.listener.accept(event);
            return;
        }
        this.pending = null;
        if (!AlioptConfig.enableJeiIndexingOpt() || login.getConnection().isMemoryConnection()
                || !AliMod.CHANNEL.isRemotePresent(login.getConnection())) {
            this.listener.accept(login);
            return;
        }
        this.pending = login;
        this.tagsReady = false;
        this.ticksLeft = MAX_WAIT_TICKS;
        Aliopt.LOGGER.debug("[aliopt] Waiting for the first remote tag update before JEI indexing");
    }

    private void onTags(TagsUpdatedEvent event) {
        if (event.getUpdateCause() == TagsUpdatedEvent.UpdateCause.CLIENT_PACKET_RECEIVED && this.pending != null) {
            this.tagsReady = true;
        }
    }

    private void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        this.pending = null;
    }

    private void onTick(TickEvent.ClientTickEvent event) {
        if (this.pending == null || event.phase != TickEvent.Phase.END) {
            return;
        }
        var active = Minecraft.getInstance().getConnection();
        if (active == null || active.getConnection() != this.pending.getConnection() || !active.getConnection().isConnected()) {
            this.pending = null;
            return;
        }
        // 在标签包的尾部和前置清理旧缓存之后再启动，异常服务器不发标签时也能继续。
        if (!this.tagsReady && --this.ticksLeft > 0) {
            return;
        }
        var login = this.pending;
        this.pending = null;
        if (AlioptConfig.enableDiagnosticTimingLog()) {
            Aliopt.LOGGER.info("[aliopt] Starting JEI on the remote connection (tagsReady={}, waitedTicks={})",
                    this.tagsReady, MAX_WAIT_TICKS - this.ticksLeft);
        }
        this.listener.accept(login);
    }
}
