package com.stickerpocket.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static com.stickerpocket.app.PocketUi.*;

/** This window only displays entries already saved in the app's own collection. */
final class FloatingStickerPanel extends LinearLayout {
    private final CollectorService host;
    private final Library library;
    private final FrameLayout body;
    private final GridView grid;
    private final TextView title, hint, empty;
    private final Button back, multi, batchSend, batchConvert;
    private final LinearLayout shortcuts, batchActions;
    private final Tiles tiles;
    private final int tileSize;
    private ScrollView sheet;
    private boolean sending;
    private boolean selecting;
    private final StickerSelection selection = new StickerSelection();

    FloatingStickerPanel(CollectorService host, Library library, int panelWidth) {
        super(host);
        this.host = host;
        this.library = library;
        setOrientation(VERTICAL);
        GradientDrawable surface = shape(host, PAPER, 20);
        surface.setStroke(dp(host, 1), LINE);
        setBackground(surface);
        setClipToOutline(true);
        pad(this, 9, 3, 9, 7);
        LinearLayout header = new LinearLayout(host);
        header.setGravity(Gravity.CENTER_VERTICAL);
        back = compact("返回", PAPER, this::showCollection);
        header.addView(back);
        back.setVisibility(GONE);
        title = text(host, "我的表情", 19, INK, true);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        pad(title, 3, 0, 0, 0);
        header.addView(title, new LayoutParams(0, -2, 1));
        multi = compact("多选", PAPER, () -> {
            if (sending) return;
            selecting = !selecting;
            selection.clear();
            updateCollection();
        });
        header.addView(multi);
        header.addView(compact("收起", PAPER, host::foldPanel));
        addView(header, -1, -2);
        hint = text(host, host.sendHint(), 12, MUTED, false);
        pad(hint, 3, 0, 3, 6);
        addView(hint);

        body = new FrameLayout(host);
        addView(body, new LayoutParams(-1, 0, 1));
        int columns = panelWidth >= dp(host, 287) ? 4 : 3;
        tileSize = Math.max(dp(host, 48), (panelWidth - dp(host, 18 + 5 * (columns - 1))) / columns);
        grid = new GridView(host);
        grid.setNumColumns(columns);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(host, 5));
        grid.setVerticalSpacing(dp(host, 5));
        grid.setSelector(android.R.color.transparent);
        grid.setVerticalScrollBarEnabled(true);
        grid.setClipToPadding(false);
        tiles = new Tiles();
        grid.setAdapter(tiles);
        grid.setOnItemClickListener((parent, view, position, id) -> {
            StickerStore.Item item = tiles.getItem(position);
            if (selecting) { selection.toggle(item); updateCollection(); }
            else send(item);
        });
        grid.setOnItemLongClickListener((parent, view, position, id) -> {
            if (!sending && !selecting) showFallback(tiles.getItem(position), null);
            return true;
        });
        body.addView(grid, -1, -1);
        empty = text(host, "", 14, MUTED, false);
        empty.setGravity(Gravity.CENTER);
        body.addView(empty, -1, -1);

        shortcuts = new LinearLayout(host);
        shortcuts.setGravity(Gravity.CENTER_VERTICAL);
        addShortcut("查找 GIF", host::findFiles);
        addShortcut("导入", this::showTools);
        addShortcut("表情库", host::showLibrary);
        addView(shortcuts, gap(host, -1, -2, 5));
        batchSend = button(host, "", PURPLE, WHITE, v -> {
            if (QuickSend.shareOriginals(host, selection.items())) host.foldPanel();
        });
        batchActions = new LinearLayout(host);
        batchConvert = button(host, "转为 GIF", LILAC, PURPLE, v -> {
            if (GifConvertActivity.open(host, selection.items())) host.foldPanel();
        });
        batchActions.addView(batchConvert, new LayoutParams(0, -2, 1));
        batchActions.addView(batchSend, new LayoutParams(0, -2, 1));
        addView(batchActions, gap(host, -1, -2, 5));
        updateCollection();
    }

    private Button compact(String label, int color, Runnable action) {
        Button b = button(host, label, color, PURPLE, v -> action.run());
        b.setPadding(dp(host, 7), dp(host, 3), dp(host, 7), dp(host, 3));
        return b;
    }

    private void addShortcut(String label, Runnable action) {
        Button b = compact(label, LILAC, action);
        LayoutParams lp = new LayoutParams(0, -2, 1);
        if (shortcuts.getChildCount() > 0) lp.leftMargin = dp(host, 4);
        shortcuts.addView(b, lp);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        library.panel = this;
        updateCollection();
    }

    @Override protected void onDetachedFromWindow() {
        if (library.panel == this) library.panel = null;
        for (int i = 0; i < grid.getChildCount(); i++) {
            View child = grid.getChildAt(i);
            if (child instanceof Tile) ((Tile) child).cancel();
        }
        super.onDetachedFromWindow();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
            host.foldPanel();
            return true;
        }
        return super.dispatchTouchEvent(event);
    }

    private void updateCollection() {
        if (selecting && library.loaded) selection.refresh(library.items);
        tiles.notifyDataSetChanged();
        boolean noItems = library.items.isEmpty();
        empty.setText(!library.loaded ? "正在打开收藏…" : "还没有收藏。点下方「查找 GIF」或「导入」添加表情。");
        if (sheet == null) {
            title.setText(selecting ? "选择表情" : noItems ? "我的表情" : "我的表情 · " + library.items.size());
            multi.setText(selecting ? "取消" : "多选");
            multi.setVisibility(noItems && !selecting ? GONE : VISIBLE);
            if (!sending) hint.setText(selecting ? "按顺序点选，可转成 GIF 或分享原件。" : host.sendHint());
            batchSend.setText("发送所选（" + selection.size() + "）");
            batchSend.setEnabled(selection.size() > 0);
            batchConvert.setEnabled(selection.size() > 0);
            batchActions.setVisibility(selecting ? VISIBLE : GONE);
            shortcuts.setVisibility(selecting ? GONE : VISIBLE);
            empty.setVisibility(noItems ? VISIBLE : GONE);
            grid.setVisibility(noItems ? GONE : VISIBLE);
        }
    }

    private void send(StickerStore.Item item) {
        if (sending) return;
        sending = true;
        hint.setText("正在将原件交给当前输入框…");
        host.sendSticker(this, item);
    }

    private void showCollection() {
        if (sheet != null) body.removeView(sheet);
        sheet = null;
        sending = false;
        hint.setText(host.sendHint());
        hint.setVisibility(VISIBLE);
        back.setVisibility(GONE);
        shortcuts.setVisibility(VISIBLE);
        updateCollection();
    }

    private LinearLayout openSheet(String label) {
        if (sheet != null) body.removeView(sheet);
        sheet = new ScrollView(host);
        LinearLayout menu = new LinearLayout(host);
        menu.setOrientation(VERTICAL);
        sheet.addView(menu);
        body.addView(sheet, -1, -1);
        grid.setVisibility(GONE);
        empty.setVisibility(GONE);
        hint.setVisibility(GONE);
        shortcuts.setVisibility(GONE);
        multi.setVisibility(GONE);
        batchActions.setVisibility(GONE);
        back.setVisibility(VISIBLE);
        back.setEnabled(true);
        title.setText(label);
        return menu;
    }

    private void showTools() {
        LinearLayout menu = openSheet("导入表情");
        sheetButton(menu, "选择 GIF 原文件", () -> host.importFiles(true));
        sheetButton(menu, "导入其他图片", () -> host.importFiles(false));
        TextView guide = text(host, "也可在聊天里将原图分享到「收藏到表情口袋」。", 14, MUTED, false);
        pad(guide, 8, 12, 8, 8);
        menu.addView(guide);
        sheetButton(menu, "图片键盘设置", host::keyboardSettings);
        sheetButton(menu, "抖音附件设置", host::douyinSettings);
    }

    void showFallback(StickerStore.Item item, QuickSend.Result result) {
        sending = false;
        LinearLayout menu = openSheet("发送方式");
        String message = "选择这个表情的发送方式。";
        if (result == QuickSend.Result.UNSUPPORTED) message = "当前输入框暂不支持直接接收这个原件。";
        if (result == QuickSend.Result.CHANGED) message = "输入框已改变。请收起面板，在要发送的聊天中重新打开。";
        if (result == QuickSend.Result.UNCERTAIN) message = "已尝试交给编辑框，请先检查聊天，避免重复发送。";
        TextView status = text(host, message, 14, INK, true);
        pad(status, 6, 4, 6, 6);
        menu.addView(status);
        TextView filename = text(host, item.name, 12, MUTED, false);
        filename.setMaxLines(1);
        filename.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        pad(filename, 6, 0, 6, 6);
        menu.addView(filename);
        if (host.isDouyinTarget() && !DouyinAttachmentService.available()) {
            sheetButton(menu, "设置抖音原生附件", host::douyinSettings);
        }
        if ((result == null || result == QuickSend.Result.UNSUPPORTED)
                && host.canTryCompat(item) && !host.compatEnabled()) {
            sheetButton(menu, "试用兼容粘贴", () -> confirmCompat(item));
        }
        if (result == null && host.compatEnabled()) {
            sheetButton(menu, "关闭兼容粘贴", () -> {
                host.disableCompat();
                showCollection();
            });
        }
        if (result != QuickSend.Result.CHANGED && host.canShareCurrent()) {
            sheetButton(menu, "在当前应用选会话", () -> host.shareCurrent(item));
        }
        sheetButton(menu, "系统分享", () -> host.shareSticker(item));
        sheetButton(menu, "转为 GIF", () -> {
            if (GifConvertActivity.open(host, java.util.Collections.singletonList(item))) host.foldPanel();
        });
        sheetButton(menu, "保存原件到相册", () -> host.saveSticker(item));
        sheetButton(menu, "图片键盘设置", host::keyboardSettings);
    }

    private void confirmCompat(StickerStore.Item item) {
        LinearLayout menu = openSheet("兼容粘贴");
        TextView label = text(host, "在「" + host.compatAppLabel() + "」启用", 16, INK, true);
        pad(label, 7, 7, 7, 5);
        menu.addView(label);
        TextView explanation = text(host, "启用后，点按表情会用原件替换系统剪贴板，并请求当前输入框粘贴。聊天应用可能立即发送。长按表情可对这个应用关闭兼容粘贴。", 14, MUTED, false);
        pad(explanation, 7, 3, 7, 10);
        menu.addView(explanation);
        Button confirm = button(host, "启用并粘贴", PURPLE, WHITE, v -> {
            if (sending) return;
            sending = true;
            v.setEnabled(false);
            back.setEnabled(false);
            host.tryCompat(this, item);
        });
        menu.addView(confirm, gap(host, -1, -2, 3));
        sheetButton(menu, "取消", () -> { if (!sending) showCollection(); });
    }

    private void sheetButton(LinearLayout menu, String label, Runnable action) {
        menu.addView(compact(label, LILAC, action), gap(host, -1, -2, 3));
    }

    private final class Tiles extends BaseAdapter {
        @Override public int getCount() { return library.items.size(); }
        @Override public StickerStore.Item getItem(int position) { return library.items.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Tile tile = recycled == null ? new Tile() : (Tile) recycled;
            tile.bind(getItem(position));
            return tile;
        }
    }

    private final class Tile extends FrameLayout {
        final ImageView picture;
        final TextView badge;
        String id;
        Future<?> job;
        Tile() {
            super(host);
            setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, tileSize));
            setBackground(shape(host, WHITE, 10));
            setForeground(new RippleDrawable(ColorStateList.valueOf(0x305743b4), null, null));
            setClipToOutline(true);
            picture = new ImageView(host);
            picture.setScaleType(ImageView.ScaleType.FIT_CENTER);
            picture.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(picture, -1, -1);
            badge = text(host, "GIF", 10, WHITE, true);
            badge.setBackground(shape(host, 0xd247365f, 5));
            pad(badge, 4, 1, 4, 1);
            badge.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            FrameLayout.LayoutParams tag = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
            tag.setMargins(dp(host, 3), 0, 0, dp(host, 3));
            addView(badge, tag);
        }
        void cancel() {
            if (job != null) job.cancel(true);
        }
        void bind(StickerStore.Item item) {
            boolean gif = "image/gif".equals(item.mimeType);
            boolean chosen = selecting && selection.contains(item.id);
            setSelected(chosen);
            badge.setText(selecting ? (chosen ? "✓ 已选" : "○ 选择") : "GIF");
            badge.setBackground(shape(host, chosen ? PURPLE : 0xd247365f, 5));
            badge.setVisibility(selecting || gif ? VISIBLE : GONE);
            setContentDescription(selecting ? item.name + (chosen ? "，已选，再点取消" : "，未选，点按选择")
                    : "发送" + (gif ? " GIF " : "图片 ") + item.name + "，长按选择其它发送方式");
            if (item.id.equals(id)) return;
            cancel();
            id = item.id;
            Bitmap cached = library.cache.get(id);
            picture.setImageBitmap(cached);
            if (cached != null) return;
            job = library.images.submit(() -> {
                Bitmap bitmap = library.thumbnail(item);
                if (bitmap != null) library.main.post(() -> {
                    if (library.panel == FloatingStickerPanel.this && item.id.equals(id)) picture.setImageBitmap(bitmap);
                });
            });
        }
    }

    static final class Library {
        private final Context context;
        final Handler main = new Handler(Looper.getMainLooper());
        private final ExecutorService index = Executors.newSingleThreadExecutor();
        final ExecutorService images = Executors.newFixedThreadPool(2);
        final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(5 * 1024) {
            @Override protected int sizeOf(String id, Bitmap bitmap) { return Math.max(1, bitmap.getAllocationByteCount() / 1024); }
        };
        final ContentObserver observer = new ContentObserver(main) {
            @Override public void onChange(boolean selfChange) { refresh(); }
        };
        List<StickerStore.Item> items = Collections.emptyList();
        private FloatingStickerPanel panel;
        boolean loaded;
        volatile boolean closed;
        private int version;

        Library(Context context) {
            this.context = context.getApplicationContext();
            Uri collection = Uri.parse("content://" + context.getPackageName() + ".stickers");
            context.getContentResolver().registerContentObserver(collection, true, observer);
            refresh();
        }

        private void refresh() {
            if (closed) return;
            int request = ++version;
            index.execute(() -> {
                List<StickerStore.Item> snapshot = StickerStore.list(context);
                main.post(() -> {
                    if (closed || request != version) return;
                    items = snapshot;
                    loaded = true;
                    if (panel != null) panel.updateCollection();
                    // Prepare just the visible first row while the bubble is collapsed.
                    if (panel == null) {
                        for (int i = 0; i < Math.min(4, snapshot.size()); i++) {
                            StickerStore.Item item = snapshot.get(i);
                            if (cache.get(item.id) == null) images.execute(() -> thumbnail(item));
                        }
                    }
                });
            });
        }

        Bitmap thumbnail(StickerStore.Item item) {
            Bitmap cached = cache.get(item.id);
            if (cached != null || closed || Thread.currentThread().isInterrupted()) return cached;
            try {
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inSampleSize = 1;
                while (Math.max(item.width, item.height) / options.inSampleSize > 240) options.inSampleSize *= 2;
                Bitmap bmp = BitmapFactory.decodeFile(item.file.getPath(), options);
                if (bmp != null && !closed) cache.put(item.id, bmp);
                return bmp;
            } catch (RuntimeException | OutOfMemoryError e) { return null; }
        }

        void close() {
            closed = true;
            context.getContentResolver().unregisterContentObserver(observer);
            main.removeCallbacksAndMessages(null);
            index.shutdownNow();
            images.shutdownNow();
            cache.evictAll();
            panel = null;
        }
    }
}
