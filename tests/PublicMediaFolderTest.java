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
                "public-douyin", List.of("Android/media/com.ss.android.ugc.aweme", "DCIM/Douyin"),
                "public-qq-originals", List.of("Android/media/com.tencent.mobileqq", "Pictures/QQ", "Download/QQ"),
                "public-douyin-originals", List.of("Android/media/com.ss.android.ugc.aweme", "DCIM/Douyin", "Pictures/Douyin"));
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
        java.util.Set<String> histories = new java.util.HashSet<>();
        if (!ChatMediaSource.douyinImageFolders().equals(List.of("Android/data/com.ss.android.ugc.aweme",
                "Android/media/com.ss.android.ugc.aweme", "DCIM/Douyin", "Pictures/Douyin"))
                || ChatMediaSource.forCache(ChatMediaSource.DOUYIN_ALL) != null
                || ChatMediaSource.DOUYIN.historyKey(false).equals("douyin_cached_animations"))
            throw new AssertionError("Combined Douyin scan must have fixed roots and a fresh reference");
        for (ChatMediaSource app : ChatMediaSource.values()) {
            if (ChatMediaSource.forId(app.id) != app || ChatMediaSource.forCache(app.cacheId) != app
                    || ChatMediaSource.forOriginals(app.originals.id) != app
                    || !app.cacheDirectory.equals("Android/data/" + app.packageName)
                    || !histories.add(app.historyKey(true)) || !histories.add(app.historyKey(false))) {
                throw new AssertionError("Source scopes and history must stay distinct: " + app.id);
            }
        }
        if (!ChatMediaSource.WECHAT.historyKey(true).equals("public_images")
                || !ChatMediaSource.WECHAT.historyKey(false).equals("cached_animations"))
            throw new AssertionError("Existing WeChat history must survive upgrades");
        for (String invalid : new String[]{null, "", "qq", "wechat-animations/..", "douyin-animations/sub",
                "Android/data/com.tencent.mm", "public-wechat-originals", "/data/user/0/com.tencent.mm"}) {
            if (ChatMediaSource.forCache(invalid) != null) throw new AssertionError("Unlisted cache source");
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
        System.out.println("PASS: public album and external cache identifiers, app-specific history and legacy migration");
    }
}
