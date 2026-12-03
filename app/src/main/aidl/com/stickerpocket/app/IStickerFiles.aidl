package com.stickerpocket.app;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;

interface IStickerFiles {
    String startScan(String source) = 0;
    Bundle nextPage(String session) = 1;
    ParcelFileDescriptor openGif(String session, String id) = 2;
    void closeScan(String session) = 3;
    String startFilteredScan(String source, boolean animatedOnly, long modifiedSinceMillis) = 4;
    ParcelFileDescriptor openOriginal(String session, String id) = 5;
    boolean copyOriginalTo(String session, String id, in ParcelFileDescriptor destination) = 6;
    void destroy() = 16777114;
}
