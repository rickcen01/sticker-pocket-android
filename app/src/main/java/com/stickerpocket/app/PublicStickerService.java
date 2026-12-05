package com.stickerpocket.app;

import android.os.Process;

import java.util.Collections;
import java.util.List;

/** Owner-bound reader for the fixed public albums and the three external media caches. */
public final class PublicStickerService extends ScopedGifFiles {
    public PublicStickerService(int ownerUid) {
        super(ownerUid);
        if (ownerUid < Process.FIRST_APPLICATION_UID) throw new IllegalArgumentException("应用身份无效。");
    }

    @Override String sourceFolder(String source) {
        ChatMediaSource app = ChatMediaSource.forCache(source);
        if (app != null) return app.cacheDirectory;
        return PublicMediaFolder.directoryFor(source);
    }

    @Override List<String> publicFolders(String source) {
        return ChatMediaSource.forCache(source) == null
                ? PublicMediaFolder.directoriesFor(source) : Collections.emptyList();
    }
}
