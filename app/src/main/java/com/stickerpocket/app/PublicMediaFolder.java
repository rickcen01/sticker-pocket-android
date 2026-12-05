package com.stickerpocket.app;

import java.io.IOException;
import java.util.Arrays;
import java.util.ArrayList;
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
            "Android/media/com.tencent.mm", "Pictures/WeiXin", "Download/WeiXin",
            "tencent/MicroMsg/WeiXin", "Movies/WeiXin"),
    QQ_ORIGINALS("public-qq-originals", "QQ 公开图片", "Android/media/com.tencent.mobileqq",
            "Pictures/QQ", "Download/QQ"),
    DOUYIN_ORIGINALS("public-douyin-originals", "抖音公开图片", "Android/media/com.ss.android.ugc.aweme",
            "DCIM/Douyin", "Pictures/Douyin");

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

    // Try exact names only. Never enumerate the storage root or account folders to find a spelling.
    static List<String> albumSpellings(String directory) {
        if (!WECHAT_ORIGINALS.directories.contains(directory) || !directory.endsWith("/WeiXin")) {
            return Collections.singletonList(directory);
        }
        String prefix = directory.substring(0, directory.lastIndexOf('/') + 1);
        List<String> paths = new ArrayList<>();
        for (String album : Arrays.asList("WeiXin", "Weixin", "weixin", "WEIXIN")) {
            paths.add(prefix + album);
            if (prefix.startsWith("tencent/")) paths.add("Tencent/" + prefix.substring("tencent/".length()) + album);
        }
        return paths;
    }

    interface DirectoryOpener<T> {
        T open(String path) throws IOException;
    }

    static <T> T openAlbum(String directory, boolean tryAliases, DirectoryOpener<T> opener) {
        for (String spelling : tryAliases ? albumSpellings(directory) : Collections.singletonList(directory)) {
            try {
                // A subsequent case-folded lookup can change even a live FD's /proc/self/fd spelling on FUSE.
                return opener.open(spelling);
            } catch (IOException | SecurityException unavailable) { }
        }
        return null;
    }
}
