package com.stickerpocket.app;

import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.TreeSet;

/** Bounded selection in final display order, independent of directory traversal order. */
final class RecentImageFiles<T> {
    private final TreeSet<T> entries;
    private final int capacity;
    boolean trimmed;

    RecentImageFiles(int capacity, Comparator<T> newestFirst) {
        this.capacity = capacity;
        entries = new TreeSet<>(newestFirst);
    }

    void offer(T entry) {
        if (entries.add(entry) && entries.size() > capacity) {
            entries.pollLast();
            trimmed = true;
        }
    }

    int size() { return entries.size(); }
    T take() { return entries.pollFirst(); }

    static String revisionKey(String relative, long device, long inode, long size, long modifiedSeconds,
                              long modifiedNanos, long changedSeconds, long changedNanos) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(relative.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0); // Relative filesystem paths cannot contain NUL.
            byte[] stat = ByteBuffer.allocate(7 * Long.BYTES).putLong(device).putLong(inode).putLong(size)
                    .putLong(modifiedSeconds).putLong(modifiedNanos).putLong(changedSeconds).putLong(changedNanos).array();
            byte[] sum = digest.digest(stat);
            char[] out = new char[sum.length * 2];
            String hex = "0123456789abcdef";
            for (int i = 0; i < sum.length; i++) {
                out[i * 2] = hex.charAt((sum[i] & 255) >>> 4);
                out[i * 2 + 1] = hex.charAt(sum[i] & 15);
            }
            return new String(out);
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
}
