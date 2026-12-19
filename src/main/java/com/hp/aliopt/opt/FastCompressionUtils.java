package com.hp.aliopt.opt;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.aci.CommonLogUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.text.DecimalFormat;
import java.util.function.BiConsumer;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * 快速标准 GZIP 压缩/解压工具，以及单人本地直传无压缩帧编解码（兼容原版 ALI 联机协议）。
 */
public final class FastCompressionUtils {
    public static final int MAX_CHUNK_SIZE = 32768;
    private static final int STREAM_BUFFER_SIZE = 65536;
    private static final ThreadLocal<DecimalFormat> DOUBLE_FORMAT = ThreadLocal.withInitial(() -> new DecimalFormat("#0.00"));

    /** 单人本地未压缩直传帧魔数（"ALI\0"），与标准 GZIP 魔数 0x1F 0x8B 绝不冲突 */
    public static final byte[] LOCAL_RAW_MAGIC = new byte[]{0x41, 0x4C, 0x49, 0x00};

    private FastCompressionUtils() {
    }

    /**
     * 判断字节数组是否为本模组单人本地直传的未压缩帧。
     */
    public static boolean isLocalRawPayload(byte[] data) {
        return data != null
                && data.length >= LOCAL_RAW_MAGIC.length
                && data[0] == LOCAL_RAW_MAGIC[0]
                && data[1] == LOCAL_RAW_MAGIC[1]
                && data[2] == LOCAL_RAW_MAGIC[2]
                && data[3] == LOCAL_RAW_MAGIC[3];
    }

    /**
     * 将原始 ByteBuf 打包为带本地直传魔数头的 byte[]（零压缩开销），同时释放 rawBuf。
     */
    public static byte[] packLocalRawPayload(ByteBuf rawBuf) {
        try {
            int rawSize = rawBuf.readableBytes();
            byte[] tagged = new byte[LOCAL_RAW_MAGIC.length + rawSize];
            System.arraycopy(LOCAL_RAW_MAGIC, 0, tagged, 0, LOCAL_RAW_MAGIC.length);
            rawBuf.readBytes(tagged, LOCAL_RAW_MAGIC.length, rawSize);
            return tagged;
        } finally {
            rawBuf.release();
        }
    }

    /**
     * 使用大缓冲与可配置压缩等级执行标准 RFC 1952 GZIP 压缩并分片，同时释放 rawBuf。
     */
    public static void compressAndStoreData(String modId, ByteBuf rawBuf, BiConsumer<Integer, byte[]> chunkConsumer) {
        int rawSize = rawBuf.readableBytes();
        byte[] compressedData;
        try {
            compressedData = compressByteBuf(rawBuf, AlioptConfig.compressionLevel());
        } finally {
            rawBuf.release();
        }
        sliceToChunks(compressedData, chunkConsumer);
        CommonLogUtils.getLogger(modId).info(
                "Compressed data ({} MB -> {} MB) and stored in {} chunk(s)",
                DOUBLE_FORMAT.get().format((double) rawSize / 1024.0 / 1024.0),
                DOUBLE_FORMAT.get().format((double) compressedData.length / 1024.0 / 1024.0),
                (int) Math.ceil((double) compressedData.length / (double) MAX_CHUNK_SIZE)
        );
    }

    /**
     * 将已打包的本地未压缩帧（跳过 4 字节魔数头）按需惰性压缩为标准 GZIP 分片，供局域网/远程玩家同步。
     */
    public static void compressLocalRawToChunks(String modId, byte[] taggedLocalRaw, BiConsumer<Integer, byte[]> chunkConsumer) {
        int offset = LOCAL_RAW_MAGIC.length;
        int rawSize = taggedLocalRaw.length - offset;
        byte[] compressedData = compressBytes(taggedLocalRaw, offset, rawSize, AlioptConfig.compressionLevel());
        sliceToChunks(compressedData, chunkConsumer);
        CommonLogUtils.getLogger(modId).info(
                "Compressed data ({} MB -> {} MB) and stored in {} chunk(s)",
                DOUBLE_FORMAT.get().format((double) rawSize / 1024.0 / 1024.0),
                DOUBLE_FORMAT.get().format((double) compressedData.length / 1024.0 / 1024.0),
                (int) Math.ceil((double) compressedData.length / (double) MAX_CHUNK_SIZE)
        );
    }

    /**
     * 解压服务端传来的数据（自动识别本地未压缩直传帧或标准 GZIP 帧）。
     */
    public static ByteBuf decompressToByteBuf(byte[] payload) {
        if (isLocalRawPayload(payload)) {
            return Unpooled.wrappedBuffer(payload, LOCAL_RAW_MAGIC.length, payload.length - LOCAL_RAW_MAGIC.length);
        }
        int estimatedSize = Math.max(65536, Math.min((int) Math.min((long) payload.length * 6, Integer.MAX_VALUE), 32 * 1024 * 1024));
        ByteBuf out = Unpooled.buffer(estimatedSize);
        byte[] buffer = new byte[STREAM_BUFFER_SIZE];
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(payload), STREAM_BUFFER_SIZE)) {
            int read;
            while ((read = gzip.read(buffer)) != -1) {
                out.writeBytes(buffer, 0, read);
            }
        } catch (RuntimeException | Error e) {
            out.release();
            throw e;
        } catch (IOException e) {
            out.release();
            throw new RuntimeException(e);
        }
        return out;
    }

    private static byte[] compressByteBuf(ByteBuf rawBuf, int level) {
        int rawSize = rawBuf.readableBytes();
        if (rawBuf.hasArray()) {
            int arrayOffset = rawBuf.arrayOffset() + rawBuf.readerIndex();
            byte[] compressed = compressBytes(rawBuf.array(), arrayOffset, rawSize, level);
            rawBuf.readerIndex(rawBuf.readerIndex() + rawSize);
            return compressed;
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.max(4096, rawSize / 4));
        byte[] chunk = new byte[STREAM_BUFFER_SIZE];
        try (GZIPOutputStream gzip = new ConfigurableGzipOutputStream(bos, STREAM_BUFFER_SIZE, level)) {
            int remaining = rawSize;
            while (remaining > 0) {
                int toRead = Math.min(chunk.length, remaining);
                rawBuf.readBytes(chunk, 0, toRead);
                gzip.write(chunk, 0, toRead);
                remaining -= toRead;
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        return bos.toByteArray();
    }

    private static byte[] compressBytes(byte[] src, int offset, int length, int level) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.max(4096, length / 4));
        try (GZIPOutputStream gzip = new ConfigurableGzipOutputStream(bos, STREAM_BUFFER_SIZE, level)) {
            gzip.write(src, offset, length);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        return bos.toByteArray();
    }

    private static void sliceToChunks(byte[] compressedData, BiConsumer<Integer, byte[]> chunkConsumer) {
        int totalChunks = (int) Math.ceil((double) compressedData.length / (double) MAX_CHUNK_SIZE);
        for (int i = 0; i < totalChunks; ++i) {
            int offset = i * MAX_CHUNK_SIZE;
            int length = Math.min(MAX_CHUNK_SIZE, compressedData.length - offset);
            byte[] chunkData = new byte[length];
            System.arraycopy(compressedData, offset, chunkData, 0, length);
            chunkConsumer.accept(i, chunkData);
        }
    }

    /**
     * 支持显式设置 Deflater 压缩等级与 64KB 缓冲区的标准 GZIP 输出流。
     */
    private static final class ConfigurableGzipOutputStream extends GZIPOutputStream {
        private ConfigurableGzipOutputStream(ByteArrayOutputStream out, int size, int level) throws IOException {
            super(out, size);
            this.def.setLevel(Math.max(1, Math.min(9, level)));
        }
    }
}
