package com.stickerpocket.app;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A selection stays in tap order as the collection reloads or its visible filter changes. */
final class StickerSelection {
    private final LinkedHashMap<String, StickerStore.Item> selected = new LinkedHashMap<>();

    boolean contains(String id) { return selected.containsKey(id); }
    int size() { return selected.size(); }
    void clear() { selected.clear(); }
    ArrayList<String> ids() { return new ArrayList<>(selected.keySet()); }

    void toggle(StickerStore.Item item) {
        if (contains(item.id)) selected.remove(item.id);
        else selected.put(item.id, item);
    }

    void restore(List<String> ids) {
        if (ids != null) for (String id : ids) selected.put(id, null);
    }

    void refresh(List<StickerStore.Item> originals) {
        if (selected.isEmpty()) return;
        Map<String, StickerStore.Item> present = new HashMap<>();
        for (StickerStore.Item item : originals) if (contains(item.id)) present.put(item.id, item);
        selected.keySet().retainAll(present.keySet());
        selected.putAll(present);
    }

    ArrayList<StickerStore.Item> items() {
        ArrayList<StickerStore.Item> ready = new ArrayList<>(selected.size());
        for (StickerStore.Item item : selected.values()) if (item != null) ready.add(item);
        return ready;
    }
}
