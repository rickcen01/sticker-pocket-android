package com.stickerpocket.app;

import java.io.Closeable;
import java.io.IOException;

/** Advances by one container block at a time, so a scan may pause or cancel between Binder pages. */
interface FrameProbe extends Closeable {
    boolean complete();
    boolean animated();
    void step() throws IOException;
}
