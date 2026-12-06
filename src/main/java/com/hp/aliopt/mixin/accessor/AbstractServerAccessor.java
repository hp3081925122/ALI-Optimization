package com.hp.aliopt.mixin.accessor;

import com.yanny.ali.network.AbstractServer;
import com.yanny.ali.network.DoneMessage;
import com.yanny.ali.network.LootDataChunkMessage;
import com.yanny.ali.network.StartMessage;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.List;

/**
 * 访问 AbstractServer 的分片列表与发包方法。
 */
@Mixin(value = AbstractServer.class, remap = false)
public interface AbstractServerAccessor {
    @Accessor("chunks")
    List<LootDataChunkMessage> aliopt$getChunks();

    @Invoker("sendStartMessage")
    void aliopt$sendStartMessage(ServerPlayer player, StartMessage message);

    @Invoker("sendLootDataChunkMessage")
    void aliopt$sendLootDataChunkMessage(ServerPlayer player, LootDataChunkMessage message);

    @Invoker("sendDoneMessage")
    void aliopt$sendDoneMessage(ServerPlayer player, DoneMessage message);
}
