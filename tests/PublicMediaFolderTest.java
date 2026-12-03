package com.stickerpocket.app;

import java.util.List;
import java.util.Map;

public final class PublicMediaFolderTest {
    public static void main(String[] args) {
        Map<String, List<String>> expected = Map.of(
                "public-downloads", List.of("Download"),
                "public-pictures", List.of("Pictures"),
                "public-wechat", List.of("Android/media/com.tencent.mm", "Pictures/WeiXin"),
                "public-wechat-originals", List.of("Android/media/com.tencent.mm", "Pictures/WeiXin", "Download/WeiXin",
                        "tencent/MicroMsg/WeiXin", "Movies/WeiXin"),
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
                "public-wechat/../../Android/data", "wechat-animations", "Tencent/MicroMsg", "public-pictures\u0000"}) {
            try {
                PublicMediaFolder.directoriesFor(invalid);
                throw new AssertionError("Accepted an unlisted source");
            } catch (IllegalArgumentException unknown) { }
        }
        List<String> aliases = PublicMediaFolder.albumSpellings("tencent/MicroMsg/WeiXin");
        if (!aliases.contains("Tencent/MicroMsg/WeiXin") || !aliases.contains("tencent/MicroMsg/Weixin")
                || aliases.stream().anyMatch(p -> !p.toLowerCase(java.util.Locale.ROOT).equals("tencent/micromsg/weixin"))) {
            throw new AssertionError("Only exact album aliases may be tried");
        }
        for (String root : expected.get("public-wechat-originals")) {
            List<String> lookups = new java.util.ArrayList<>();
            String opened = PublicMediaFolder.openAlbum(root, true, spelling -> {
                lookups.add(spelling);
                return spelling;
            });
            if (!root.equals(opened) || !lookups.equals(List.of(root))) {
                throw new AssertionError("A later alias lookup can rename the opened FUSE descriptor target");
            }
        }
        List<String> lookups = new java.util.ArrayList<>();
        String fallback = PublicMediaFolder.openAlbum("Pictures/WeiXin", true, spelling -> {
            lookups.add(spelling);
            if ("Pictures/Weixin".equals(spelling)) return spelling;
            throw new java.io.IOException();
        });
        if (!"Pictures/Weixin".equals(fallback) || !lookups.equals(List.of("Pictures/WeiXin", fallback))) {
            throw new AssertionError("Stop after the first available exact album spelling");
        }
        if (PublicMediaFolder.openAlbum("Pictures/WeiXin", true, spelling -> { throw new SecurityException(); }) != null) {
            throw new AssertionError("A wholly inaccessible album must be reported as unavailable");
        }
        System.out.println("PASS: embedded service accepts only its public media source identifiers");
    }
}
