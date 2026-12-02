package com.stickerpocket.app;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Button;
import android.widget.Toast;

public final class CollectorService extends AccessibilityService {
    private static final int PURPLE = 0xff5743b4;
    private static final String IMPORT_GIF = "com.stickerpocket.app.IMPORT_GIF";
    private static final String IMPORT_IMAGE = "com.stickerpocket.app.IMPORT";
    private WindowManager manager;
    private View overlay;
    private FloatingStickerPanel.Library library;
    private QuickSend quickSend;
    private final Handler main = new Handler(Looper.getMainLooper());
    private float horizontal, vertical;

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        manager = getSystemService(WindowManager.class);
        if (library == null) library = new FloatingStickerPanel.Library(this);
        quickSend = new QuickSend(this);
        horizontal = getSharedPreferences("bubble", MODE_PRIVATE).getFloat("x", .96f);
        vertical = getSharedPreferences("bubble", MODE_PRIVATE).getFloat("y", .56f);
        showBubble();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }

    String sendHint() { return quickSend.hint(); }
    @Override public void onInterrupt() { }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (manager != null) showBubble();
    }

    @Override public void onDestroy() {
        removeOverlay();
        if (library != null) library.close();
        library = null;
        quickSend = null;
        manager = null;
        super.onDestroy();
    }

    private static GradientDrawable rounded(int fill, float radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(fill);
        background.setCornerRadius(radius);
        return background;
    }

    private int dp(float value) { return Math.round(getResources().getDisplayMetrics().density * value); }

    @SuppressWarnings("deprecation")
    private Point displaySize() {
        Point size = new Point();
        manager.getDefaultDisplay().getSize(size);
        return size;
    }

    private void removeOverlay() {
        if (overlay != null) {
            if (overlay.isAttachedToWindow()) manager.removeViewImmediate(overlay);
            overlay = null;
        }
    }

    private WindowManager.LayoutParams params(int width, int height, int flags) {
        WindowManager.LayoutParams layout = new WindowManager.LayoutParams(width, height,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT);
        layout.gravity = Gravity.TOP | Gravity.LEFT;
        Point size = displaySize();
        layout.x = Math.round(Math.max(0, size.x - width) * horizontal);
        layout.y = Math.round(Math.max(0, size.y - height) * vertical);
        layout.setTitle("表情口袋 · 悬浮收藏");
        return layout;
    }

    private void attach(View view, WindowManager.LayoutParams layout) {
        try {
            manager.addView(view, layout);
            overlay = view;
        } catch (WindowManager.BadTokenException | WindowManager.InvalidDisplayException ignored) {
            // The system may disconnect the service or display while a window is being attached.
        }
    }

    private void showBubble() {
        removeOverlay();
        if (manager == null) return;
        Button bubble = new Button(this);
        bubble.setPadding(0, 0, 0, 0);
        bubble.setMinWidth(0);
        bubble.setMinHeight(0);
        bubble.setText("收");
        bubble.setTextSize(19);
        bubble.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        bubble.setTextColor(0xffffffff);
        bubble.setContentDescription("表情口袋，打开收藏表情，可拖动位置");
        GradientDrawable shape = rounded(PURPLE, dp(17));
        shape.setStroke(dp(2), 0xffd8cef6);
        bubble.setStateListAnimator(null);
        bubble.setBackground(shape);
        bubble.setOnClickListener(v -> showPanel());
        WindowManager.LayoutParams layout = params(dp(48), dp(48), WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        bubble.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startX, startY;
            boolean dragged;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX(); downY = e.getRawY();
                        startX = layout.x; startY = layout.y;
                        dragged = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                        if (!dragged && Math.hypot(dx, dy) <= ViewConfiguration.get(v.getContext()).getScaledTouchSlop()) return true;
                        dragged = true;
                        Point size = displaySize();
                        int maxX = Math.max(0, size.x - layout.width), maxY = Math.max(0, size.y - layout.height);
                        layout.x = Math.min(maxX, Math.max(0, startX + Math.round(dx)));
                        layout.y = Math.min(maxY, Math.max(0, startY + Math.round(dy)));
                        if (maxX > 0) horizontal = layout.x / (float) maxX;
                        if (maxY > 0) vertical = layout.y / (float) maxY;
                        if (v.isAttachedToWindow()) manager.updateViewLayout(v, layout);
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (dragged) getSharedPreferences("bubble", MODE_PRIVATE).edit()
                                .putFloat("x", horizontal).putFloat("y", vertical).apply();
                        else v.performClick();
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        return true;
                    default:
                        return false;
                }
            }
        });
        attach(bubble, layout);
    }

    private void showPanel() {
        if (manager == null || quickSend == null) return;
        quickSend.begin();
        removeOverlay();
        Point size = displaySize();
        int width = Math.max(1, Math.min(dp(338), size.x - dp(12)));
        int height = Math.max(1, Math.min(dp(365), size.y - dp(26)));
        FloatingStickerPanel panel = new FloatingStickerPanel(this, library, width);
        WindowManager.LayoutParams layout = params(width, height, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH);
        layout.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED;
        attach(panel, layout);
    }

    void foldPanel() { showBubble(); }

    void sendSticker(FloatingStickerPanel panel, StickerStore.Item item) {
        if (overlay != panel || quickSend == null) return;
        quickSend.send(item, result -> showSendResult(panel, item, result));
    }

    void tryCompat(FloatingStickerPanel panel, StickerStore.Item item) {
        if (overlay != panel || quickSend == null) return;
        quickSend.tryCompat(item, result -> showSendResult(panel, item, result));
    }

    private void showSendResult(FloatingStickerPanel panel, StickerStore.Item item, QuickSend.Result result) {
        if (result == QuickSend.Result.OPEN_DOUYIN_ATTACHMENT) {
            if (manager != null && overlay == panel) {
                showBubble();
                DouyinAttachmentService.start(item, quickSend.douyinBinding());
            }
            return;
        }
        main.post(() -> {
            if (manager == null) return;
            if (result == QuickSend.Result.ACCEPTED || result == QuickSend.Result.PASTE_REQUESTED) {
                if (overlay == panel) showBubble();
                String message = result == QuickSend.Result.ACCEPTED ? "原件已交给编辑框" : "已请求粘贴原件，请查看聊天输入框";
                Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            } else if (overlay == panel) panel.showFallback(item, result);
        });
    }

    boolean canTryCompat(StickerStore.Item item) { return quickSend != null && quickSend.canTryCompat(item); }
    boolean isDouyinTarget() { return quickSend != null && quickSend.isDouyinTarget(); }
    void douyinSettings() {
        showBubble();
        startActivity(KeyboardSetupActivity.douyinSettings(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }
    boolean compatEnabled() { return quickSend != null && quickSend.compatEnabled(); }
    String compatAppLabel() { return quickSend.appLabel(); }
    void disableCompat() { quickSend.disableCompat(); }
    boolean canShareCurrent() { return quickSend.canShareCurrent(); }
    void shareCurrent(StickerStore.Item item) { showBubble(); quickSend.shareCurrent(item); }
    void shareSticker(StickerStore.Item item) { showBubble(); quickSend.share(item); }
    void saveSticker(StickerStore.Item item) { showBubble(); quickSend.saveToGallery(item); }
    void keyboardSettings() { showBubble(); quickSend.keyboardSettings(); }
    void showLibrary() { openLibrary(null); }
    void importFiles(boolean gifOnly) { openLibrary(gifOnly ? IMPORT_GIF : IMPORT_IMAGE); }

    void findFiles() {
        showBubble();
        startActivity(new Intent(this, ShizukuImportActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
    }

    private void openLibrary(String action) {
        showBubble();
        Intent intent = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (action != null) intent.setAction(action);
        startActivity(intent);
    }
}
