package com.stickerpocket.app;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

/** User-entered labels beside a private library record, never derived from an incoming intent. */
final class ChatSources {
    private static final String FILE = "chat-sources";

    private ChatSources() {}

    static String clean(String input) throws IOException {
        String value = input == null ? "" : input.trim();
        if (value.codePointCount(0, value.length()) > 80 || value.chars().anyMatch(Character::isISOControl)) {
            throw new IOException("每个聊天来源请填写一行，最多 80 个字符。");
        }
        return value;
    }

    static List<String> lines(Collection<String> values) throws IOException {
        LinkedHashSet<String> labels = new LinkedHashSet<>();
        for (String value : values) {
            String label = clean(value);
            if (!label.isEmpty()) labels.add(label);
        }
        return Collections.unmodifiableList(new ArrayList<>(labels));
    }

    static List<String> read(File dir) throws IOException {
        File file = new File(dir, FILE);
        if (!file.exists()) return Collections.emptyList();
        return lines(Files.readAllLines(file.toPath(), StandardCharsets.UTF_8));
    }

    /** Called under StickerStore's lock. Apply only changes made since the editor opened. */
    static List<String> edit(File dir, List<String> before, List<String> wanted) throws IOException {
        List<String> original = read(dir);
        LinkedHashSet<String> merged = new LinkedHashSet<>(original);
        List<String> edited = lines(wanted);
        for (String old : before) if (!edited.contains(old)) merged.remove(old);
        for (String label : edited) if (!before.contains(label)) merged.add(label);
        List<String> result = new ArrayList<>(merged);
        if (!original.equals(result)) {
            File target = new File(dir, FILE);
            if (result.isEmpty()) {
                Files.deleteIfExists(target.toPath());
            } else {
                File temp = File.createTempFile("sources-", ".tmp", dir);
                try {
                    try (FileOutputStream stream = new FileOutputStream(temp)) {
                        stream.write(String.join("\n", result).getBytes(StandardCharsets.UTF_8));
                        stream.getFD().sync();
                    }
                    Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } finally { temp.delete(); }
            }
        }
        return Collections.unmodifiableList(result);
    }
}
