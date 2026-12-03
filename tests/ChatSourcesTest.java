package com.stickerpocket.app;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;

public final class ChatSourcesTest {
    public static void main(String[] args) throws Exception {
        File record = Files.createTempDirectory("chat-sources-").toFile();
        try {
            expect(ChatSources.read(record), List.of());  // Existing records have no labels.
            add(record, " 周末群 ");
            add(record, "周末群");
            List<String> opened = ChatSources.read(record);
            expect(opened, List.of("周末群"));
            add(record, "李同学");
            // Another import added 李同学 while the user was renaming 周末群.
            expect(ChatSources.edit(record, opened, List.of("周末摄影群", " 周末摄影群 ")),
                    List.of("李同学", "周末摄影群"));
            List<String> current = ChatSources.read(record);
            try {
                ChatSources.edit(record, current, List.of("a\nb"));
                throw new AssertionError("embedded newline accepted");
            } catch (IOException expected) { expect(ChatSources.read(record), current); }
            String emoji = "🌟".repeat(80);
            expect(ChatSources.clean(emoji), emoji);
            try {
                add(record, emoji + "🌟");
                throw new AssertionError("oversized label accepted");
            } catch (IOException expected) { expect(ChatSources.read(record), current); }
            expect(ChatSources.edit(record, current, List.of("  ")), List.of());
            expect(ChatSources.read(record), List.of());
            expect(record.list().length, 0);
        } finally {
            for (File child : record.listFiles()) Files.delete(child.toPath());
            Files.delete(record.toPath());
        }
        System.out.println("ChatSourcesTest passed");
    }

    private static void add(File record, String value) throws IOException {
        ChatSources.edit(record, Collections.emptyList(), List.of(value));
    }

    private static void expect(Object actual, Object expected) {
        if (!expected.equals(actual)) throw new AssertionError("expected " + expected + ", got " + actual);
    }
}
