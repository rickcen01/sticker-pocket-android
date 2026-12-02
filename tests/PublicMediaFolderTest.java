package com.stickerpocket.app;

import java.util.Set;

public final class PublicMediaFolderTest {
    public static void main(String[] args) {
        Set<String> publicRoots = Set.of("Download", "Pictures", "Android/media/com.tencent.mm",
                "Android/media/com.tencent.mobileqq", "Android/media/com.ss.android.ugc.aweme");
        for (PublicMediaFolder folder : PublicMediaFolder.values()) {
            if (!publicRoots.contains(PublicMediaFolder.directoryFor(folder.id))) {
                throw new AssertionError("Unexpected embedded service directory: " + folder.id);
            }
        }
        for (String invalid : new String[]{null, "", "wechat", "qq", "douyin", "downloads",
                "public-pictures/..", "../", "/sdcard/Pictures", "Android/data/com.tencent.mm",
                "Android/obb", "Pictures", "public-pictures\u0000"}) {
            try {
                PublicMediaFolder.directoryFor(invalid);
                throw new AssertionError("Accepted an unlisted source");
            } catch (IllegalArgumentException expected) { }
        }
        System.out.println("PASS: embedded service accepts only its public media source identifiers");
    }
}
