package com.stickerpocket.app;

import android.os.Process;

/** The built-in UserService exposes only these public media locations. */
public final class PublicStickerService extends ScopedGifFiles {
    public PublicStickerService(int ownerUid) {
        super(ownerUid);
        if (ownerUid < Process.FIRST_APPLICATION_UID) throw new IllegalArgumentException("应用身份无效。");
    }

    @Override String sourceFolder(String source) {
        return PublicMediaFolder.directoryFor(source);
    }
}
