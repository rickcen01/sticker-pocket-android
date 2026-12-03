package com.stickerpocket.app;

import java.util.List;
import java.util.Map;

public final class PublicMediaFolderTest {
    public static void main(String[] args) {
        Map<String, List<String>> expected = Map.of(
                "public-downloads", List.of("Download"),
                "public-pictures", List.of("Pictures"),
                "public-wechat", List.of("Android/media/com.tencent.mm", "Pictures/WeiXin"),
                "public-wechat-originals", List.of("Android/media/com.tencent.mm", "Pictures/WeiXin", "Download/WeiXin"),
                "public-qq", List.of("Android/media/com.tencent.mobileqq", "Pictures/QQ"),
                "public-douyin", List.of("Android/media/com.ss.android.ugc.aweme", "DCIM/Douyin"));
        if (expected.size() != PublicMediaFolder.values().length) throw new AssertionError("Source count changed");
        for (PublicMediaFolder folder : PublicMediaFolder.values()) {
            List<String> actual = PublicMediaFolder.directoriesFor(folder.id);
            if (!actual.equals(expected.get(folder.id)) || !actual.get(0).equals(PublicMediaFolder.directoryFor(folder.id))) {
                throw new AssertionError("Unexpected embedded service directories: " + folder.id);
            }
            try {
                actual.set(0, "../");
                throw new AssertionError("Exposed mutable directory mapping");
            } catch (UnsupportedOperationException immutable) { }
        }
        for (String invalid : new String[]{null, "", "wechat", "qq", "douyin", "downloads",
                "public-pictures/..", "../", "/sdcard/Pictures", "Android/data/com.tencent.mm",
                "Android/obb", "Pictures", "Pictures/WeiXin", "Pictures/QQ", "DCIM/Douyin",
                "public-wechat/../../Android/data", "public-pictures\u0000"}) {
            try {
                PublicMediaFolder.directoriesFor(invalid);
                throw new AssertionError("Accepted an unlisted source");
            } catch (IllegalArgumentException unknown) { }
        }
        System.out.println("PASS: embedded service accepts only its public media source identifiers");
    }
}
