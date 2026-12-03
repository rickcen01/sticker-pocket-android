package com.stickerpocket.app;

/** Legacy UserService created only through the separately authorized official Shizuku manager. */
public final class StickerFilesService extends ScopedGifFiles {
    public StickerFilesService() { super(-1); }

    @Override String sourceFolder(String source) {
        switch (source == null ? "" : source) {
            case "wechat":
            case "wechat-animations": return "Android/data/com.tencent.mm";
            case "qq": return "Android/data/com.tencent.mobileqq";
            case "douyin": return "Android/data/com.ss.android.ugc.aweme";
            case "downloads": return "Download";
            case "pictures": return "Pictures";
            default: throw new IllegalArgumentException("请选择列表中的来源目录。");
        }
    }

    @Override boolean includesWechatAnimations(String source) { return "wechat-animations".equals(source); }
}
