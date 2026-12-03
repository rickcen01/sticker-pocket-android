package com.stickerpocket.app;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Public directory choices shared by the picker and the embedded service. */
enum PublicMediaFolder {
    DOWNLOADS("public-downloads", "下载目录", "Download"),
    PICTURES("public-pictures", "图片目录", "Pictures"),
    WECHAT("public-wechat", "微信公开媒体", "Android/media/com.tencent.mm", "Pictures/WeiXin"),
    QQ("public-qq", "QQ 公开媒体", "Android/media/com.tencent.mobileqq", "Pictures/QQ"),
    DOUYIN("public-douyin", "抖音公开媒体", "Android/media/com.ss.android.ugc.aweme", "DCIM/Douyin"),
    WECHAT_ORIGINALS("public-wechat-originals", "微信全部可读原图",
            "Android/media/com.tencent.mm", "Pictures/WeiXin", "Download/WeiXin");

    final String id, label;
    private final List<String> directories;

    PublicMediaFolder(String id, String label, String... directories) {
        this.id = id;
        this.label = label;
        this.directories = Collections.unmodifiableList(Arrays.asList(directories));
    }

    static String directoryFor(String id) {
        return directoriesFor(id).get(0);
    }

    static List<String> directoriesFor(String id) {
        for (PublicMediaFolder folder : values()) {
            if (folder.id.equals(id)) return folder.directories;
        }
        throw new IllegalArgumentException("请选择公开媒体目录。");
    }
}
