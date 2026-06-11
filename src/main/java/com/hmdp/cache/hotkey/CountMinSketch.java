package com.hmdp.cache.hotkey;

import java.util.Arrays;
import java.util.Random;

/**
 * Count-Min Sketch: probabilistic frequency counter with conservative update.
 * Space: width × depth counters. Error: ε × N with probability 1 - δ.
 */
public class CountMinSketch {

    private final long[][] table;
    private final int width;
    private final int depth;
    private final long[] hashA;
    private final long[] hashB;
    private static final long PRIME = 2147483647L;

    public CountMinSketch(int width, int depth) {
        this.width = width;
        this.depth = depth;
        this.table = new long[depth][width];
        this.hashA = new long[depth];
        this.hashB = new long[depth];
        Random rng = new Random(42);
        for (int i = 0; i < depth; i++) {
            hashA[i] = Math.abs(rng.nextLong()) % PRIME;
            hashB[i] = Math.abs(rng.nextLong()) % PRIME;
        }
    }

    private int hash(long a, long b, String key) {
        long h = a * (long) key.hashCode() + b;
        h = ((h % PRIME) + PRIME) % PRIME;
        return (int) (h % width);
    }

    /** Conservative update: increment the minimum estimated cell by 1. */
    public void add(String key) {
        long min = Long.MAX_VALUE;
        int[] indices = new int[depth];
        for (int i = 0; i < depth; i++) {
            indices[i] = hash(hashA[i], hashB[i], key);
            min = Math.min(min, table[i][indices[i]]);
        }
        long newVal = min + 1;
        for (int i = 0; i < depth; i++) {
            if (table[i][indices[i]] < newVal) {
                table[i][indices[i]] = newVal;
            }
        }
    }

    /** Estimate frequency: minimum across all rows. */
    public long estimate(String key) {
        long min = Long.MAX_VALUE;
        for (int i = 0; i < depth; i++) {
            int idx = hash(hashA[i], hashB[i], key);
            min = Math.min(min, table[i][idx]);
        }
        return min;
    }

    public void reset() {
        for (int i = 0; i < depth; i++) {
            Arrays.fill(table[i], 0);
        }
    }

    public int getWidth() { return width; }
    public int getDepth() { return depth; }
}
