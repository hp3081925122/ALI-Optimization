package com.hp.aliopt.opt;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.Identifier;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 线协议编解码辅助：
 * 1. 为高频 Identifier 预编码 VarInt 长度前缀 + UTF-8 字节数组，与 FriendlyByteBuf.writeIdentifier 逐字节一致。
 * 2. 为解码侧高频节点 ID 与函数 ID 提供有界 String -> Identifier 缓存，避免重复字符串解析与校验。
 */
public final class WireCodecOptHelper {
    private static final int MAX_CACHE_SIZE = 32768;
    private static final ConcurrentHashMap<Identifier, byte[]> ENCODE_ID_CACHE = new ConcurrentHashMap<>(512);
    private static final ConcurrentHashMap<String, Identifier> DECODE_ID_CACHE = new ConcurrentHashMap<>(512);

    private WireCodecOptHelper() {
    }

    /**
     * 以与原版 FriendlyByteBuf.writeIdentifier 完全等价的字节布局写入 Identifier。
     */
    public static void writeIdentifier(FriendlyByteBuf buf, Identifier location) {
        byte[] encoded = ENCODE_ID_CACHE.get(location);
        if (encoded == null) {
            encoded = encodeUtfPrefixed(location.toString());
            if (ENCODE_ID_CACHE.size() < MAX_CACHE_SIZE) {
                ENCODE_ID_CACHE.putIfAbsent(location, encoded);
            }
        }
        buf.writeBytes(encoded);
    }

    /**
     * 以与原版 FriendlyByteBuf.readIdentifier 完全等价的语义读取 Identifier。
     */
    public static Identifier readIdentifier(FriendlyByteBuf buf) {
        String raw = buf.readUtf(32767);
        Identifier cached = DECODE_ID_CACHE.get(raw);
        if (cached != null) {
            return cached;
        }
        Identifier parsed = Identifier.parse(raw);
        if (DECODE_ID_CACHE.size() < MAX_CACHE_SIZE) {
            DECODE_ID_CACHE.putIfAbsent(raw, parsed);
        }
        return parsed;
    }

    private static byte[] encodeUtfPrefixed(String text) {
        byte[] utf = text.getBytes(StandardCharsets.UTF_8);
        int len = utf.length;
        int varIntSize = varIntLength(len);
        byte[] out = new byte[varIntSize + len];
        int idx = 0;
        int v = len;
        while ((v & ~0x7F) != 0) {
            out[idx++] = (byte) ((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out[idx++] = (byte) v;
        System.arraycopy(utf, 0, out, idx, len);
        return out;
    }

    private static int varIntLength(int value) {
        for (int i = 1; i < 5; ++i) {
            if ((value & (-1 << (i * 7))) == 0) {
                return i;
            }
        }
        return 5;
    }
}
