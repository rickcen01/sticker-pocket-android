package com.stickerpocket.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.media.ExifInterface;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.util.ArrayList;

/** Produces a separate collection item. Existing animated GIFs already carry the desired stream. */
final class GifConversion {
    static final int MAX_SIDE = 480;
    private static File preparedCache;

    private static synchronized File workspace(Context app) throws IOException {
        File cache = new File(app.getCacheDir(), "gif-conversions");
        Files.createDirectories(cache.toPath());
        if (!cache.equals(preparedCache)) {
            File[] abandoned = cache.listFiles(f -> f.isDirectory() && f.getName().startsWith("job-"));
            if (abandoned != null) for (File dir : abandoned) {
                // A terminated process may leave just the encoded result and the current input frame.
                new File(dir, "result.gif").delete();
                new File(dir, "frame").delete();
                dir.delete();
            }
            preparedCache = cache;
        }
        return Files.createTempDirectory(cache.toPath(), "job-").toFile();
    }

    static StickerStore.Item convert(Context app, StickerStore.Item original, boolean moveStills) throws IOException {
        if (OriginalImage.GIF.equals(original.mimeType) && (original.gifFrames > 1 || !moveStills)) return original;
        File work = workspace(app);
        File output = new File(work, "result.gif"), part = new File(work, "frame");
        try {
            boolean animated = isAnimation(original);
            boolean sequence = OriginalImage.isHeifFamily(original.mimeType) && MotionFrames.isTimedImage(original.file);
            int orientation = animated || sequence ? 1 : orientation(original);
            boolean swap = orientation >= 5 && orientation <= 8;
            try (FileOutputStream file = new FileOutputStream(output);
                 BufferedOutputStream out = new BufferedOutputStream(file)) {
                Surface surface = new Surface(swap ? original.height : original.width,
                        swap ? original.width : original.height, out, file);
                try {
                    if (animated) {
                        MotionFrames.write(original, surface, part);
                    } else if (sequence) {
                        MotionFrames.writeTimedImage(original, surface);
                    } else {
                        surface.still(original.file, moveStills, orientation);
                    }
                    surface.finish();
                } finally { surface.close(); }
            }
            checkRunning();
            try (FileInputStream gif = new FileInputStream(output)) {
                StickerStore.Item converted = StickerStore.addGif(app, gif, original.name);
                if (converted.chatSources.containsAll(original.chatSources)) return converted;
                ArrayList<String> labels = new ArrayList<>(converted.chatSources);
                labels.addAll(original.chatSources);
                return StickerStore.updateChatSources(app, converted, labels);
            }
        } finally {
            Files.deleteIfExists(part.toPath());
            Files.deleteIfExists(output.toPath());
            Files.deleteIfExists(work.toPath());
        }
    }

    private static int orientation(StickerStore.Item item) {
        if (OriginalImage.GIF.equals(item.mimeType) || OriginalImage.BMP.equals(item.mimeType)) return 1;
        try { return new ExifInterface(item.file.getPath()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1); }
        catch (IOException ignored) { return 1; }
    }

    private static boolean isAnimation(StickerStore.Item item) throws IOException {
        boolean png = OriginalImage.PNG.equals(item.mimeType);
        if (!png && !OriginalImage.WEBP.equals(item.mimeType)) return false;
        try (FileInputStream input = new FileInputStream(item.file);
             FrameProbe probe = png ? new PngFrameProbe(input, item.size) : new WebpFrameProbe(input, item.size)) {
            while (!probe.complete()) { checkRunning(); probe.step(); }
            return probe.animated();
        }
    }

    static void checkRunning() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("转换已停止。");
    }

    static final class Surface {
        final int sourceWidth, sourceHeight, width, height, sample;
        final Bitmap display;
        final Canvas canvas;
        private final BufferedOutputStream out;
        private final FileOutputStream file;
        private final int[] pixels;
        private final Paint over = new Paint(Paint.FILTER_BITMAP_FLAG), replace = new Paint(Paint.FILTER_BITMAP_FLAG);
        private GifWriter writer;
        private double elapsedCentis;
        private long writtenCentis;
        private int background;

        Surface(int w, int h, BufferedOutputStream out, FileOutputStream file) {
            sourceWidth = w; sourceHeight = h;
            double scale = Math.min(1.0, (double) MAX_SIDE / Math.max(w, h));
            width = Math.max(1, (int) Math.round(w * scale));
            height = Math.max(1, (int) Math.round(h * scale));
            int step = 1;
            while (step * 2 <= 1.0 / scale) step *= 2;
            sample = step;
            display = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            canvas = new Canvas(display);
            replace.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC));
            pixels = new int[width * height];
            this.out = out; this.file = file;
        }

        void start(long plays, int bg) throws IOException {
            background = bg;
            canvas.drawColor(bg, PorterDuff.Mode.SRC);
            writer = new GifWriter(out, width, height, plays);
        }

        Bitmap decode(File frame) throws IOException {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inScaled = false;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap image = BitmapFactory.decodeFile(frame.getPath(), opts);
            if (image == null) throw new IOException("系统无法解码这张原图的一帧。");
            return image;
        }

        void still(File original, boolean move, int orientation) throws IOException {
            Bitmap image = decode(original);
            try {
                if (orientation >= 2 && orientation <= 8) {
                    Matrix transform = new Matrix();
                    switch (orientation) {
                        case 2: transform.setScale(-1, 1); break;
                        case 3: transform.setRotate(180); break;
                        case 4: transform.setScale(1, -1); break;
                        case 5: transform.setRotate(90); transform.postScale(-1, 1); break;
                        case 6: transform.setRotate(90); break;
                        case 7: transform.setRotate(-90); transform.postScale(-1, 1); break;
                        case 8: transform.setRotate(-90); break;
                    }
                    Bitmap oriented = Bitmap.createBitmap(image, 0, 0, image.getWidth(), image.getHeight(), transform, false);
                    if (oriented != image) image.recycle();
                    image = oriented;
                }
                start(move ? 0 : 1, 0);
                int[] percentages = move ? new int[]{100, 98, 96, 94, 96, 98} : new int[]{100};
                for (int percent : percentages) {
                    int w = Math.max(1, Math.round(width * percent / 100f));
                    int h = Math.max(1, Math.round(height * percent / 100f));
                    if (percent == 94 && w == width && h == height) {
                        w = Math.max(1, w - 1); h = Math.max(1, h - 1);
                    }
                    int x = (width - w) / 2, y = (height - h) / 2;
                    display.eraseColor(0);
                    canvas.drawBitmap(image, null, new Rect(x, y, x + w, y + h), replace);
                    write(percent == 100 ? 350 : 100);
                }
            } finally { image.recycle(); }
        }

        void frame(Bitmap image, int x, int y, int w, int h, boolean blend, int disposal, double millis) throws IOException {
            if (x < 0 || y < 0 || w <= 0 || h <= 0 || (long) x + w > sourceWidth || (long) y + h > sourceHeight)
                throw new IOException("动画帧超出原图边界。");
            Rect dest = new Rect(scale(x,width,sourceWidth), scale(y,height,sourceHeight),
                    scale(x+w,width,sourceWidth), scale(y+h,height,sourceHeight));
            Bitmap previous = disposal == 2 ? display.copy(Bitmap.Config.ARGB_8888, false) : null;
            try {
                canvas.drawBitmap(image, null, dest, blend ? over : replace);
                write(millis);
                if (previous != null) canvas.drawBitmap(previous, null, new Rect(0,0,width,height), replace);
                else if (disposal == 1) {
                    int state = canvas.save();
                    canvas.clipRect(dest);
                    canvas.drawColor(background, PorterDuff.Mode.SRC);
                    canvas.restoreToCount(state);
                }
            } finally { if (previous != null) previous.recycle(); }
        }

        private static int scale(int x, int target, int source) { return (int) Math.round((double) target * x / source); }

        private void write(double millis) throws IOException {
            checkRunning();
            elapsedCentis += Math.max(10.0, millis) / 10.0;
            int delay = (int) Math.max(1, Math.round(elapsedCentis) - writtenCentis);
            writtenCentis += delay;
            display.getPixels(pixels, 0, width, 0, 0, width, height);
            writer.frame(pixels, delay);
            if (file.getChannel().position() > LocalGifInput.MAX_BYTES)
                throw new IOException("转换后的 GIF 超过收藏库的 40 MiB 上限。");
        }

        void finish() throws IOException {
            if (writer == null || writtenCentis == 0) throw new IOException("没有读取到可转换的画面。");
            writer.finish();
        }
        void close() { display.recycle(); }
    }
}
