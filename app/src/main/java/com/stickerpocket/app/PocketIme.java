package com.stickerpocket.app;

import android.content.ClipDescription;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.inputmethodservice.InputMethodService;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputBinding;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputContentInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** An optional image IME. The same active editor session also serves the floating picker. */
public final class PocketIme extends InputMethodService {
    public enum Result { ACCEPTED, UNSUPPORTED, STALE, REJECTED, UNCERTAIN, BUSY }

    /** An opaque, identity-compared token. It never carries editor text or the InputConnection. */
    public static final class Focus {
        public final String packageName;
        public final int fieldId;
        private final String fieldName;
        private final int uid;

        private Focus(EditorInfo editor, InputBinding binding) {
            packageName = editor.packageName;
            fieldId = editor.fieldId;
            fieldName = editor.fieldName;
            uid = binding.getUid();
        }
    }

    private static PocketIme active;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService workers = Executors.newFixedThreadPool(2);
    private final LruCache<String, Bitmap> thumbs = new LruCache<String, Bitmap>(6 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) {
            return Math.max(1, bitmap.getAllocationByteCount() / 1024);
        }
    };
    private final ContentObserver observer = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { if (current != null) reload(); }
    };
    private Focus current;
    private InputConnection connection;
    private boolean composing;
    private boolean disposed;
    private String lastId;
    private long lastCommit;
    private int loadVersion;
    private TextView status;
    private Grid grid;

    /** Main thread only. Hiding the keyboard, restarting input or changing fields expires the token. */
    public static Focus focus() {
        if (Looper.myLooper() != Looper.getMainLooper() || active == null) return null;
        return active.matches(active.current) ? active.current : null;
    }

    /** Exactly one invocation per attempt. An editor can accept before loading or sending the file. */
    public static Result send(Focus expected, StickerStore.Item item) {
        if (expected == null || focus() != expected) return Result.STALE;
        return active.commit(expected, item);
    }

    private boolean matches(Focus expected) {
        if (expected == null || current != expected || !isInputViewShown()) return false;
        EditorInfo info = getCurrentInputEditorInfo();
        InputBinding binding = getCurrentInputBinding();
        return info != null && binding != null && binding.getUid() == expected.uid
                && connection != null && getCurrentInputConnection() == connection
                && expected.packageName.equals(info.packageName) && expected.fieldId == info.fieldId
                && TextUtils.equals(expected.fieldName, info.fieldName);
    }

    private Result commit(Focus expected, StickerStore.Item item) {
        EditorInfo info = getCurrentInputEditorInfo();
        if (item == null || !item.file.isFile()) return Result.REJECTED;
        if (sensitive(info) || !supports(info, item.mimeType)) return Result.UNSUPPORTED;
        long now = SystemClock.elapsedRealtime();
        if (composing || (item.id.equals(lastId) && now - lastCommit < 750)) return Result.BUSY;
        Uri uri = StickerStore.uri(this, item);
        ClipDescription description = new ClipDescription(item.name, new String[]{item.mimeType});
        InputContentInfo content = new InputContentInfo(uri, description, null);
        if (!matches(expected)) return Result.STALE;
        lastId = item.id;
        lastCommit = now;
        try {
            boolean accepted = connection.commitContent(content,
                    InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null);
            return accepted ? Result.ACCEPTED : Result.REJECTED;
        } catch (RuntimeException failure) {
            // IPC might have reached the editor. Leave the next action to the user.
            return Result.UNCERTAIN;
        }
    }

    static boolean supports(EditorInfo editor, String mime) {
        if (editor == null || editor.contentMimeTypes == null) return false;
        for (String offered : editor.contentMimeTypes) {
            if (offered != null && ClipDescription.compareMimeTypes(mime, offered)) return true;
        }
        return false;
    }

    static boolean sensitive(EditorInfo editor) {
        if (editor == null) return true;
        int kind = editor.inputType & InputType.TYPE_MASK_CLASS;
        int variation = editor.inputType & InputType.TYPE_MASK_VARIATION;
        if (kind == InputType.TYPE_CLASS_NUMBER) return variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
        return kind == InputType.TYPE_CLASS_TEXT && (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
    }

    @Override public void onCreate() {
        super.onCreate();
        active = this;
        getContentResolver().registerContentObserver(Uri.parse("content://" + getPackageName() + ".stickers"),
                true, observer);
    }

    @Override public boolean onEvaluateFullscreenMode() { return false; }

    @Override public View onCreateInputView() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(PocketUi.PAPER);
        PocketUi.pad(panel, 10, 3, 10, 5);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(PocketUi.text(this, "表情口袋", 18, PocketUi.INK, true),
                new LinearLayout.LayoutParams(0, -2, 1));
        Button keyboard = PocketUi.button(this, "切回打字键盘", PocketUi.LILAC, PocketUi.PURPLE,
                v -> switchBack());
        keyboard.setOnLongClickListener(v -> { chooseKeyboard(); return true; });
        bar.addView(keyboard);
        panel.addView(bar, -1, -2);
        status = PocketUi.text(this, "", 14, PocketUi.MUTED, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        PocketUi.pad(status, 3, 4, 3, 6);
        panel.addView(status, -1, -2);
        GridView tiles = new GridView(this);
        tiles.setNumColumns(GridView.AUTO_FIT);
        tiles.setColumnWidth(PocketUi.dp(this, 76));
        tiles.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        tiles.setVerticalSpacing(PocketUi.dp(this, 5));
        tiles.setHorizontalSpacing(PocketUi.dp(this, 5));
        grid = new Grid();
        tiles.setAdapter(grid);
        int screen = getResources().getConfiguration().screenHeightDp;
        panel.addView(tiles, -1, PocketUi.dp(this, Math.max(78, Math.min(198, screen / 4))));
        return panel;
    }

    @Override public void onStartInput(EditorInfo info, boolean restarting) {
        super.onStartInput(info, restarting);
        invalidateEditor();
        composing = false;
    }

    @Override public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        invalidateEditor();
        InputBinding binding = getCurrentInputBinding();
        connection = getCurrentInputConnection();
        if (info != null && !sensitive(info) && !TextUtils.isEmpty(info.packageName)
                && binding != null && connection != null) {
            current = new Focus(info, binding);
        }
        if (grid != null) grid.replace(Collections.emptyList(), current);
        hint();
        reload();
    }

    @Override public void onUpdateSelection(int oldStart, int oldEnd, int newStart, int newEnd,
                                            int candidatesStart, int candidatesEnd) {
        super.onUpdateSelection(oldStart, oldEnd, newStart, newEnd, candidatesStart, candidatesEnd);
        composing = candidatesStart >= 0 && candidatesEnd > candidatesStart;
    }

    @Override public void onFinishInputView(boolean finishingInput) {
        invalidateEditor();
        super.onFinishInputView(finishingInput);
    }

    @Override public void onFinishInput() {
        invalidateEditor();
        super.onFinishInput();
    }

    @Override public void onUnbindInput() {
        invalidateEditor();
        super.onUnbindInput();
    }

    @Override public void onDestroy() {
        disposed = true;
        if (active == this) active = null;
        invalidateEditor();
        getContentResolver().unregisterContentObserver(observer);
        workers.shutdownNow();
        thumbs.evictAll();
        super.onDestroy();
    }

    private void invalidateEditor() {
        current = null;
        connection = null;
        lastId = null;
        ++loadVersion;
    }

    private void reload() {
        if (disposed || current == null || grid == null) return;
        Focus target = current;
        int version = ++loadVersion;
        workers.execute(() -> {
            List<StickerStore.Item> items = StickerStore.list(this);
            main.post(() -> {
                if (disposed || current != target || loadVersion != version) return;
                grid.replace(items, target);
                hint();
                if (items.isEmpty()) status.setText("口袋里还没有收藏的表情。");
            });
        });
    }

    private void hint() {
        if (status == null) return;
        EditorInfo info = getCurrentInputEditorInfo();
        if (current == null || sensitive(info)) {
            status.setText("此输入框无法接收表情。");
        } else {
            boolean images = false;
            if (info.contentMimeTypes != null) for (String type : info.contentMimeTypes) {
                if (type != null && (type.startsWith("image/") || type.equals("*/*"))) images = true;
            }
            status.setText(images ? "点选表情，将原件交给当前输入框。" : "此输入框未声明支持图片输入。");
        }
    }

    private void selected(Focus target, StickerStore.Item item) {
        switch (send(target, item)) {
            case ACCEPTED: status.setText("输入框已接受原件，请查看当前聊天。"); break;
            case UNSUPPORTED: status.setText("此输入框不支持这种图片格式。"); break;
            case STALE: status.setText("输入框已切换，请重新选择表情。"); break;
            case REJECTED: status.setText("输入框未确认接收，请查看当前聊天。"); break;
            case UNCERTAIN: status.setText("提交结果未知，请先查看当前聊天。"); break;
            case BUSY: status.setText("请先确认当前输入，稍后再选择。"); break;
        }
    }

    @SuppressWarnings("deprecation")
    private void switchBack() {
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                if (switchToPreviousInputMethod()) return;
            } else {
                IBinder token = getWindow().getWindow().getAttributes().token;
                InputMethodManager manager = getSystemService(InputMethodManager.class);
                if (token != null && manager != null && manager.switchToLastInputMethod(token)) return;
            }
        } catch (RuntimeException ignored) { }
        chooseKeyboard();
    }

    private void chooseKeyboard() {
        InputMethodManager manager = getSystemService(InputMethodManager.class);
        if (manager != null) manager.showInputMethodPicker();
    }

    private final class Grid extends BaseAdapter {
        private List<StickerStore.Item> items = Collections.emptyList();
        private Focus target;

        void replace(List<StickerStore.Item> items, Focus target) {
            this.items = items;
            this.target = target;
            notifyDataSetChanged();
        }

        @Override public int getCount() { return items.size(); }
        @Override public StickerStore.Item getItem(int position) { return items.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Tile tile = recycled instanceof Tile ? (Tile) recycled : new Tile();
            tile.bind(getItem(position), target);
            return tile;
        }
    }

    private final class Tile extends ImageView {
        String id;
        Future<?> loading;

        Tile() {
            super(PocketIme.this);
            setLayoutParams(new AbsListView.LayoutParams(-1, PocketUi.dp(PocketIme.this, 71)));
            setScaleType(ScaleType.FIT_CENTER);
            PocketUi.pad(this, 3, 3, 3, 3);
            setBackground(PocketUi.shape(PocketIme.this, PocketUi.WHITE, 10));
            setClipToOutline(true);
            setFocusable(true);
        }

        void bind(StickerStore.Item item, Focus target) {
            boolean supported = supports(getCurrentInputEditorInfo(), item.mimeType);
            setAlpha(supported ? 1f : .5f);
            setContentDescription(item.name + "，" + StickerStore.formatName(item.mimeType)
                    + (supported ? "" : "，当前输入框不支持"));
            setOnClickListener(v -> selected(target, item));
            if (item.id.equals(id)) return;
            if (loading != null) loading.cancel(false);
            id = item.id;
            Bitmap cached = thumbs.get(id);
            setImageBitmap(cached);
            if (cached != null || disposed) return;
            loading = workers.submit(() -> {
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inSampleSize = 1;
                while (Math.max(item.width, item.height) / options.inSampleSize > 256) options.inSampleSize *= 2;
                Bitmap thumb = BitmapFactory.decodeFile(item.file.getPath(), options);
                if (thumb == null || workers.isShutdown()) return;
                thumbs.put(item.id, thumb);
                main.post(() -> { if (!disposed && item.id.equals(id)) setImageBitmap(thumb); });
            });
        }
    }
}
