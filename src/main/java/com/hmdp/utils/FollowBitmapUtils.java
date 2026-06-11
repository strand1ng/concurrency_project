package com.hmdp.utils;

import org.roaringbitmap.RoaringBitmap;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Roaring Bitmap 工具类 —— 关注关系的压缩位图存储。
 * 序列化为 byte[] 存入 Redis，反序列化后在 Java 内存中做 AND 运算。
 */
public class FollowBitmapUtils {

    private FollowBitmapUtils() {}

    public static byte[] serialize(RoaringBitmap bitmap) {
        if (bitmap == null || bitmap.isEmpty()) {
            return new byte[0];
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (DataOutputStream dos = new DataOutputStream(bos)) {
            bitmap.serialize(dos);
        } catch (IOException e) {
            throw new RuntimeException("Failed to serialize RoaringBitmap", e);
        }
        return bos.toByteArray();
    }

    public static RoaringBitmap deserialize(byte[] data) {
        if (data == null || data.length == 0) {
            return new RoaringBitmap();
        }
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(data))) {
            RoaringBitmap bitmap = new RoaringBitmap();
            bitmap.deserialize(dis);
            return bitmap;
        } catch (IOException e) {
            throw new RuntimeException("Failed to deserialize RoaringBitmap", e);
        }
    }

    /**
     * 向位图中添加用户，返回序列化后的字节数组。
     */
    public static byte[] addUser(byte[] existing, long userId) {
        RoaringBitmap bitmap = deserialize(existing);
        bitmap.add((int) userId);
        return serialize(bitmap);
    }

    /**
     * 从位图中移除用户，返回序列化后的字节数组。
     */
    public static byte[] removeUser(byte[] existing, long userId) {
        RoaringBitmap bitmap = deserialize(existing);
        bitmap.remove((int) userId);
        return serialize(bitmap);
    }

    /**
     * 判断位图中是否包含指定用户。
     */
    public static boolean contains(byte[] data, long userId) {
        RoaringBitmap bitmap = deserialize(data);
        return bitmap.contains((int) userId);
    }

    /**
     * 计算两个位图的交集数量（共同关注数）。
     */
    public static int mutualCount(RoaringBitmap a, RoaringBitmap b) {
        return RoaringBitmap.and(a, b).getCardinality();
    }

    /**
     * 计算两个位图的交集数量。
     */
    public static int mutualCount(byte[] a, byte[] b) {
        return mutualCount(deserialize(a), deserialize(b));
    }

    /**
     * 获取共同关注的用户 ID 列表（全量）。
     */
    public static long[] mutualUserIds(RoaringBitmap a, RoaringBitmap b) {
        RoaringBitmap result = RoaringBitmap.and(a, b);
        int[] ints = result.toArray();
        long[] ids = new long[ints.length];
        for (int i = 0; i < ints.length; i++) {
            ids[i] = ints[i];
        }
        return ids;
    }

    /**
     * 获取共同关注的用户 ID 列表（全量）。
     */
    public static long[] mutualUserIds(byte[] a, byte[] b) {
        return mutualUserIds(deserialize(a), deserialize(b));
    }
}
