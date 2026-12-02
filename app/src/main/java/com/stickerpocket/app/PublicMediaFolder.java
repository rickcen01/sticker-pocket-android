package com.stickerpocket.app;

/** Public directory choices shared by the picker and the embedded service. */
enum PublicMediaFolder {
    DOWNLOADS("public-downloads", "下载目录", "Download"),
    PICTURES("public-pictures", "图片目录", "Pictures"),
    WECHAT("public-wechat", "微信公开媒体", "Android/media/com.tencent.mm"),
    QQ("public-qq", "QQ 公开媒体", "Android/media/com.tencent.mobileqq"),
    DOUYIN("public-douyin", "抖音公开媒体", "Android/media/com.ss.android.ugc.aweme");

    final String id, label, directory;

    PublicMediaFolder(String id, String label, String directory) {
        this.id = id;
        this.label = label;
        this.directory = directory;
    }

    static String directoryFor(String id) {
        for (PublicMediaFolder folder : values()) {
            if (folder.id.equals(id)) return folder.directory;
        }
        throw new IllegalArgumentException("请选择公开媒体目录。");
    }
}
