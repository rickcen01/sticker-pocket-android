package com.stickerpocket.app;

import java.util.Collections;
import java.util.List;

/** Reader bound through the authorized Shizuku manager. */
public final class StickerFilesService extends ScopedGifFiles {
    public StickerFilesService() { super(-1); }

    @Override String sourceFolder(String source) {
        ChatMediaSource app = ChatMediaSource.forCache(source);
        if (app == null) app = ChatMediaSource.forId(source);
        if (app != null) return app.cacheDirectory;
        switch (source == null ? "" : source) {
            case "downloads": return "Download";
            case "pictures": return "Pictures";
            default: throw new IllegalArgumentException("请选择列表中的来源目录。");
        }
    }

    @Override List<String> publicFolders(String source) {
        return source != null && source.startsWith("public-")
                ? PublicMediaFolder.directoriesFor(source) : Collections.emptyList();
    }
}
