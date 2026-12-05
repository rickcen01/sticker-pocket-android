package com.stickerpocket.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static com.stickerpocket.app.PocketUi.*;

/** Recycles rows and decodes a bounded first-frame preview only for visible stickers. */
final class LibraryRows extends BaseAdapter {
    private final MainActivity activity;
    private final int columns;
    private final ExecutorService thumbnails = Executors.newFixedThreadPool(2);
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(12 * 1024) {
        @Override protected int sizeOf(String id, Bitmap bitmap) {
            return Math.max(1, bitmap.getAllocationByteCount() / 1024);
        }
    };
    private List<StickerStore.Item> items = new ArrayList<>();
    private boolean filtered, other;

    LibraryRows(MainActivity activity) {
        this.activity = activity;
        int width = activity.getResources().getConfiguration().screenWidthDp;
        columns = Math.max(2, Math.min(6, width / 145));
    }

    void show(List<StickerStore.Item> next, boolean filtered, boolean other) {
        items = next;
        this.filtered = filtered;
        this.other = other;
        notifyDataSetChanged();
    }

    void close() {
        thumbnails.shutdownNow();
        cache.evictAll();
    }

    @Override public int getCount() { return Math.max(1, (items.size() + columns - 1) / columns); }
    @Override public Object getItem(int row) { return items.isEmpty() ? null : items.get(row * columns); }
    @Override public long getItemId(int row) { return row; }
    @Override public int getViewTypeCount() { return 2; }
    @Override public int getItemViewType(int row) { return items.isEmpty() ? 0 : 1; }

    @Override public View getView(int position, View recycled, ViewGroup parent) {
        if (items.isEmpty()) return empty();
        LinearLayout row = (LinearLayout) recycled;
        if (row == null) {
            row = new LinearLayout(activity);
            pad(row, 13, 4, 13, 8);
            for (int i = 0; i < columns; i++)
                row.addView(new Tile(), new LinearLayout.LayoutParams(0, -2, 1));
        }
        for (int i = 0; i < columns; i++) {
            int index = position * columns + i;
            Tile tile = (Tile) row.getChildAt(i);
            if (index < items.size()) tile.bind(items.get(index));
            else tile.setVisibility(View.INVISIBLE);
        }
        return row;
    }

    private View empty() {
        LinearLayout outer = new LinearLayout(activity);
        pad(outer, 18, 7, 18, 10);
        LinearLayout box = new LinearLayout(activity);
        box.setGravity(Gravity.CENTER);
        box.setOrientation(LinearLayout.VERTICAL);
        pad(box, 18, 24, 18, 20);
        GradientDrawable border = shape(activity, 0xfffffdf9, 20);
        border.setStroke(dp(activity, 1), LINE, dp(activity, 5), dp(activity, 4));
        box.setBackground(border);
        outer.addView(box, -1, -2);
        ImageView icon = new ImageView(activity);
        icon.setImageResource(R.drawable.empty_pocket);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        box.addView(icon, dp(activity, 48), dp(activity, 48));
        if (activity.filteringBySource()) {
            box.addView(text(activity, "当前筛选下没有收藏", 18, INK, true), gap(activity, -2, -2, 9));
            box.addView(button(activity, "更换聊天来源", LILAC, PURPLE, v -> activity.chooseSource()),
                    gap(activity, -2, -2, 10));
            return outer;
        }
        String title = activity.heartLibrary() ? "还没有导入爱心原件"
                : filtered ? (other ? "还没有其他图片" : "还没有 GIF 原件") : "口袋里还没有表情";
        box.addView(text(activity, title, 18, INK, true), gap(activity, -2, -2, 9));
        TextView copy = text(activity, activity.heartLibrary() ? "可以导入已保存的原件，或在收到分享时勾选「归入微信爱心」。"
                : "从手机导入，或通过系统分享收藏。", 14, MUTED, false);
        copy.setGravity(Gravity.CENTER);
        box.addView(copy, gap(activity, -2, -2, 7));
        if (activity.heartLibrary()) return outer;
        box.addView(button(activity, other ? "选择图片" : "选择 GIF 原件", LILAC, PURPLE,
                v -> activity.pick(!other)), gap(activity, -2, -2, 14));
        return outer;
    }

    private final class Tile extends LinearLayout {
        final ImageView image;
        final TextView badge, name, sources;
        String boundId;
        Future<?> loading;

        Tile() {
            super(activity);
            setOrientation(VERTICAL);
            setFocusable(true);
            pad(this, 5, 0, 5, 0);
            FrameLayout square = new FrameLayout(activity) {
                @Override protected void onMeasure(int widthSpec, int heightSpec) {
                    super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(widthSpec), MeasureSpec.EXACTLY));
                }
            };
            GradientDrawable bg = shape(activity, WHITE, 16);
            bg.setStroke(dp(activity, 1), LINE);
            square.setBackground(bg);
            square.setClipToOutline(true);
            addView(square, -1, -2);
            image = new ImageView(activity);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            square.addView(image, -1, -1);
            badge = text(activity, "", 11, WHITE, true);
            pad(badge, 7, 3, 7, 3);
            badge.setBackground(shape(activity, 0xe62e2942, 8));
            FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
            corner.setMargins(dp(activity, 7), 0, 0, dp(activity, 7));
            square.addView(badge, corner);
            name = text(activity, "", 14, INK, true);
            name.setSingleLine();
            name.setEllipsize(TextUtils.TruncateAt.END);
            addView(name, gap(activity, -1, -2, 7));
            sources = text(activity, "", 12, MUTED, false);
            sources.setSingleLine();
            sources.setEllipsize(TextUtils.TruncateAt.END);
            addView(sources, gap(activity, -1, -2, 2));
        }

        void bind(StickerStore.Item item) {
            setVisibility(VISIBLE);
            name.setText(item.name);
            String format = StickerStore.formatName(item.mimeType);
            boolean selecting = activity.selecting(), chosen = activity.selected(item.id);
            setSelected(selecting && chosen);
            badge.setText(selecting ? (chosen ? "✓ 已选" : "○ 选择") : format);
            badge.setBackground(shape(activity, selecting && chosen ? PURPLE : 0xe62e2942, 8));
            String labels = TextUtils.join("、", item.chatSources);
            sources.setVisibility(labels.isEmpty() ? GONE : VISIBLE);
            sources.setText(labels.isEmpty() ? "" : "来源 · " + labels);
            String action = selecting ? (chosen ? "，已选，再点取消" : "，未选，点按选择") : "，打开预览，长按多选";
            setContentDescription(item.name + "，" + format + (labels.isEmpty() ? "" : "，聊天来源：" + labels) + action);
            setOnClickListener(v -> activity.openTile(item));
            setOnLongClickListener(v -> { activity.beginSelection(item); return true; });
            if (item.id.equals(boundId)) return;
            if (loading != null) loading.cancel(false);
            boundId = item.id;
            Bitmap cached = cache.get(item.id);
            image.setImageBitmap(cached);
            if (cached != null || thumbnails.isShutdown()) return;
            int target = Math.min(512, activity.getResources().getDisplayMetrics().widthPixels / columns);
            loading = thumbnails.submit(() -> {
                BitmapFactory.Options options = new BitmapFactory.Options();
                int sample = 1;
                while (Math.max(item.width, item.height) / sample > 2 * target) sample *= 2;
                options.inSampleSize = sample;
                Bitmap bmp = BitmapFactory.decodeFile(item.file.getPath(), options);
                if (bmp == null || thumbnails.isShutdown()) return;
                cache.put(item.id, bmp);
                activity.runOnUiThread(() -> {
                    if (!activity.isDestroyed() && item.id.equals(boundId)) image.setImageBitmap(bmp);
                });
            });
        }
    }
}
