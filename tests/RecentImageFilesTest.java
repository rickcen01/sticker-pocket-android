package com.stickerpocket.app;

import java.util.Comparator;

public final class RecentImageFilesTest {
    public static void main(String[] args) {
        RecentImageFiles<Integer> found = new RecentImageFiles<>(1000, Comparator.<Integer>reverseOrder());
        for (int page = 0; page < 40; page++) {
            for (int i = 0; i < 32; i++) found.offer(page * 32 + i);
        }
        found.offer(99_999); // A newer entry discovered after 1,280 previous matches.
        found.offer(99_999);
        if (!found.trimmed || found.size() != 1000 || found.take() != 99_999) throw new AssertionError();
        for (int value = 1279; value >= 281; value--) if (found.take() != value) throw new AssertionError();
        if (found.size() != 0) throw new AssertionError();
        String key = RecentImageFiles.revisionKey("folder/a",1,2,3,4,5,6,7);
        if (!key.matches("[0-9a-f]{64}") || !key.equals(RecentImageFiles.revisionKey("folder/a",1,2,3,4,5,6,7))
                || key.equals(RecentImageFiles.revisionKey("Folder/a",1,2,3,4,5,6,7))
                || key.equals(RecentImageFiles.revisionKey("folder/a",1,8,3,4,5,6,7))
                || key.equals(RecentImageFiles.revisionKey("folder/a",1,2,3,4,5,6,8))
                || key.equals(RecentImageFiles.revisionKey("folder/a",1,2,3,4,6,6,7))) throw new AssertionError();
        System.out.println("PASS: latest 1000 retained across scan pages; file identity and nanosecond revision keys");
    }
}
