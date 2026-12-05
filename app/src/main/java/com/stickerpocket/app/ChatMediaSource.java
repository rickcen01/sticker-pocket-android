package com.stickerpocket.app;

/** Fixed external media sources. Callers choose an identifier, never a filesystem path. */
enum ChatMediaSource {
    WECHAT("wechat", "微信", "com.tencent.mm", PublicMediaFolder.WECHAT_ORIGINALS),
    QQ("qq", "QQ", "com.tencent.mobileqq", PublicMediaFolder.QQ_ORIGINALS),
    DOUYIN("douyin", "抖音", "com.ss.android.ugc.aweme", PublicMediaFolder.DOUYIN_ORIGINALS);

    final String id, label, packageName, cacheId, cacheDirectory;
    final PublicMediaFolder originals;

    ChatMediaSource(String id, String label, String packageName, PublicMediaFolder originals) {
        this.id = id;
        this.label = label;
        this.packageName = packageName;
        this.originals = originals;
        cacheId = id + "-animations";
        cacheDirectory = "Android/data/" + packageName;
    }

    static ChatMediaSource forId(String id) {
        for (ChatMediaSource app : values()) if (app.id.equals(id)) return app;
        return null;
    }

    static ChatMediaSource forCache(String id) {
        for (ChatMediaSource app : values()) if (app.cacheId.equals(id)) return app;
        return null;
    }

    static ChatMediaSource forOriginals(String id) {
        for (ChatMediaSource app : values()) if (app.originals.id.equals(id)) return app;
        return null;
    }

    String historyKey(boolean publicImages) {
        String kind = publicImages ? "public_images" : "cached_animations";
        return this == WECHAT ? kind : id + "_" + kind;
    }
}
