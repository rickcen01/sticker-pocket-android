package com.stickerpocket.app;

import android.os.Process;

import java.util.List;

/** The built-in UserService exposes only these public media locations. */
public final class PublicStickerService extends ScopedGifFiles {
    public PublicStickerService(int ownerUid) {
        super(ownerUid);
        if (ownerUid < Process.FIRST_APPLICATION_UID) throw new IllegalArgumentException("应用身份无效。");
    }

    @Override String sourceFolder(String source) {
        return PublicMediaFolder.directoryFor(source);
    }

    @Override List<String> publicFolders(String source) {
        return PublicMediaFolder.directoriesFor(source);
    }

    @Override boolean includesOriginalImages(String source) {
        return PublicMediaFolder.WECHAT_ORIGINALS.id.equals(source);
    }
}
