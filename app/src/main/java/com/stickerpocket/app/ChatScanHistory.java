package com.stickerpocket.app;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Per-app, per-collection reference points. Contains no media paths or message contents. */
final class ChatScanHistory {
    static final class Reference {
        final long time;
        final Set<String> revisions;
        Reference(long time, Set<String> revisions) {
            this.time = time;
            this.revisions = revisions;
        }
    }

    private final SharedPreferences reference, savedFiles;

    ChatScanHistory(Context app, ChatMediaSource mediaSource, boolean publicImages) {
        String source = mediaSource.historyKey(publicImages);
        reference = app.getSharedPreferences("scan_reference_" + source, Context.MODE_PRIVATE);
        savedFiles = app.getSharedPreferences("scan_collections_" + source, Context.MODE_PRIVATE);
    }

    Reference read() {
        synchronized (ChatScanHistory.class) {
            return new Reference(reference.getLong("time", 0), reference.getStringSet("revisions", Collections.emptySet()));
        }
    }

    Reference record(Set<String> revisions, boolean onlyIfMissing) {
        synchronized (ChatScanHistory.class) {
            if (onlyIfMissing && reference.contains("time")) return read();
            long now = System.currentTimeMillis();
            Set<String> copy = new HashSet<>(revisions);
            if (!reference.edit().putStringSet("revisions", copy).putLong("time", now).commit())
                throw new IllegalStateException("无法在本机保存对比起点，请重试。");
            return new Reference(now, copy);
        }
    }

    Map<String, ?> links() { return savedFiles.getAll(); }

    void link(Map<String, String> selected) {
        SharedPreferences.Editor editor = savedFiles.edit();
        for (Map.Entry<String, String> file : selected.entrySet()) editor.putString(file.getKey(), file.getValue());
        editor.apply();
    }
}
