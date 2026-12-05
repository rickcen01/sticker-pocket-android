package com.stickerpocket.app;

import android.app.Dialog;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static com.stickerpocket.app.PocketUi.*;

final class StickerPreview {
    private static final ExecutorService DECODER = Executors.newSingleThreadExecutor();
    private final MainActivity activity;
    private StickerStore.Item item;
    private Dialog dialog;
    private FrameLayout picture;
    private TextView status;
    private TextView sources;
    private ImageView image;
    private WebView web;
    private Future<?> decoding;
    private boolean closed;

    StickerPreview(MainActivity activity, StickerStore.Item item) {
        this.activity = activity;
        this.item = item;
    }

    void show() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(true);
        ScrollView scroll = new ScrollView(activity);
        scroll.setBackground(shape(activity, PAPER, 22));
        scroll.setClipToOutline(true);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        pad(body, 16, 12, 16, 12);
        scroll.addView(body);
        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        body.addView(header, -1, -2);
        TextView name = text(activity, item.name, 19, INK, true);
        name.setMaxLines(3);
        name.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(button(activity, "关闭", PAPER, PURPLE, v -> dialog.dismiss()));

        String info = StickerStore.formatName(item.mimeType);
        if (item.gifFrames > 0) info += "  ·  " + item.gifFrames + " 帧";
        info += "  ·  " + item.width + " × " + item.height + " 像素  ·  " + Formatter.formatShortFileSize(activity, item.size);
        body.addView(text(activity, info, 14, MUTED, false), gap(activity, -1, -2, 5));

        int availableWidth = activity.getWindow().getDecorView().getWidth();
        int availableHeight = activity.getWindow().getDecorView().getHeight();
        if (availableWidth <= 0) availableWidth = activity.getResources().getDisplayMetrics().widthPixels;
        if (availableHeight <= 0) availableHeight = activity.getResources().getDisplayMetrics().heightPixels;
        int width = Math.min(dp(activity, 520), availableWidth - dp(activity, 24));
        int height = Math.min(dp(activity, 340), Math.max(dp(activity, 112), (int) (availableHeight * .42f)));
        picture = new FrameLayout(activity);
        picture.setBackground(shape(activity, WHITE, 16));
        picture.setClipToOutline(true);
        body.addView(picture, gap(activity, -1, height, 14));
        status = text(activity, "正在打开表情…", 14, MUTED, false);
        status.setGravity(Gravity.CENTER);
        picture.addView(status, -1, -1);

        sources = text(activity, sourceText(), 14, MUTED, false);
        body.addView(sources, gap(activity, -1, -2, 12));
        body.addView(button(activity, "编辑聊天来源", LILAC, PURPLE, v -> editSources()), gap(activity, -1, -2, 6));

        LinearLayout actions = new LinearLayout(activity);
        body.addView(actions, gap(activity, -1, -2, 14));
        Button share = button(activity, "分享原件", PURPLE, WHITE, v -> activity.share(item));
        actions.addView(share, new LinearLayout.LayoutParams(0, -2, 1));
        Button export = button(activity, "导出原文件", LILAC, PURPLE, v -> activity.export(item));
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, -2, 1);
        right.leftMargin = dp(activity, 8);
        actions.addView(export, right);
        body.addView(button(activity, "转为 GIF", LILAC, PURPLE, v -> {
            if (GifConvertActivity.open(activity, java.util.Collections.singletonList(item))) dialog.dismiss();
        }), gap(activity, -1, -2, 6));
        body.addView(button(activity, "移除收藏", PAPER, MUTED, v -> activity.delete(item, dialog::dismiss)),
                gap(activity, -1, -2, 2));
        dialog.setContentView(scroll);
        Window window = dialog.getWindow();
        if (window != null) window.setBackgroundDrawableResource(android.R.color.transparent);
        dialog.setOnDismissListener(d -> release());
        activity.getWindow().getDecorView().addOnAttachStateChangeListener(hostAttachment);
        dialog.show();
        if (window != null) window.setLayout(width, -2);
        if (Build.VERSION.SDK_INT < 28 && "image/gif".equals(item.mimeType) && item.gifFrames > 1) {
            loadLegacyGif();
        } else {
            loadDrawable(Math.max(width, height));
        }
    }

    private String sourceText() {
        return item.chatSources.isEmpty() ? "聊天来源 · 未标记" : "聊天来源 · " + TextUtils.join("、", item.chatSources);
    }

    private void editSources() {
        EditText input = new EditText(activity);
        input.setHint("每行一个联系人或群名");
        input.setMinLines(2);
        input.setMaxLines(6);
        input.setText(TextUtils.join("\n", item.chatSources));
        input.setSelection(input.length());
        FrameLayout wrap = new FrameLayout(activity);
        pad(wrap, 20, 4, 20, 0);
        wrap.addView(input, -1, -2);
        AlertDialog editor = new AlertDialog.Builder(activity).setTitle("编辑聊天来源")
                .setMessage("填写你记得的联系人或群名。删除某一行即可移除该来源。")
                .setView(wrap).setNegativeButton("取消", null).setPositiveButton("保存", null).show();
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            java.util.List<String> labels;
            try { labels = ChatSources.lines(Arrays.asList(input.getText().toString().split("\n"))); }
            catch (IOException invalid) { input.setError(invalid.getMessage()); return; }
            v.setEnabled(false);
            StickerStore.Item editing = item;
            DECODER.execute(() -> {
                try {
                    StickerStore.Item changed = StickerStore.updateChatSources(activity, editing, labels);
                    activity.runOnUiThread(() -> {
                        if (closed || activity.isDestroyed()) return;
                        item = changed;
                        sources.setText(sourceText());
                        editor.dismiss();
                    });
                } catch (IOException error) {
                    activity.runOnUiThread(() -> {
                        if (!closed && !activity.isDestroyed()) {
                            v.setEnabled(true);
                            input.setError("无法保存聊天来源，请重新打开收藏后再试。");
                        }
                    });
                }
            });
        });
    }

    private final View.OnAttachStateChangeListener hostAttachment = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View view) { }
        @Override public void onViewDetachedFromWindow(View view) {
            release();
            if (dialog.isShowing()) dialog.dismiss();
        }
    };

    private void loadDrawable(int target) {
        image = new ImageView(activity);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setContentDescription(item.name);
        picture.addView(image, 0, new FrameLayout.LayoutParams(-1, -1));
        decoding = DECODER.submit(() -> {
            Drawable result;
            try {
                if (Build.VERSION.SDK_INT >= 28) {
                    result = ImageDecoder.decodeDrawable(ImageDecoder.createSource(item.file), (decoder, info, source) -> {
                        int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                        float ratio = Math.min(1f, target / (float) Math.max(w, h));
                        if (ratio < 1f) decoder.setTargetSize(Math.max(1, Math.round(w * ratio)), Math.max(1, Math.round(h * ratio)));
                    });
                } else {
                    BitmapFactory.Options options = new BitmapFactory.Options();
                    options.inSampleSize = 1;
                    while (Math.max(item.width, item.height) / (options.inSampleSize * 2) >= target) options.inSampleSize *= 2;
                    Bitmap bitmap = BitmapFactory.decodeFile(item.file.getPath(), options);
                    if (bitmap == null) throw new IOException();
                    result = new BitmapDrawable(activity.getResources(), bitmap);
                }
            } catch (IOException | RuntimeException | OutOfMemoryError error) {
                activity.runOnUiThread(this::previewFailed);
                return;
            }
            activity.runOnUiThread(() -> {
                if (closed || activity.isDestroyed()) return;
                status.setVisibility(View.GONE);
                image.setImageDrawable(result);
                if (result instanceof Animatable) ((Animatable) result).start();
            });
        });
    }

    private void loadLegacyGif() {
        Uri local = StickerStore.uri(activity, item);
        try {
            web = new WebView(activity);
            WebSettings settings = web.getSettings();
            settings.setJavaScriptEnabled(false);
            settings.setAllowFileAccess(false);
            settings.setAllowContentAccess(true);
            settings.setBlockNetworkLoads(true);
            settings.setUseWideViewPort(true);
            settings.setLoadWithOverviewMode(true);
            web.setContentDescription(item.name);
            web.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    return !local.equals(request.getUrl());
                }
                @Override public void onPageFinished(WebView view, String url) {
                    if (!closed && view.getVisibility() == View.VISIBLE && local.toString().equals(url)) {
                        status.setVisibility(View.GONE);
                    }
                }
                @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                    if (request.isForMainFrame()) previewFailed();
                }
            });
            picture.addView(web, 0, new FrameLayout.LayoutParams(-1, -1));
            web.loadUrl(local.toString());
        } catch (RuntimeException error) {
            previewFailed();
        }
    }

    private void previewFailed() {
        if (closed || activity.isDestroyed()) return;
        if (web != null) web.setVisibility(View.GONE);
        status.setText("此设备无法预览该表情，可导出原文件查看。");
        status.setVisibility(View.VISIBLE);
    }

    private void release() {
        if (closed) return;
        closed = true;
        activity.getWindow().getDecorView().removeOnAttachStateChangeListener(hostAttachment);
        if (decoding != null) decoding.cancel(true);
        if (image != null) {
            Drawable drawable = image.getDrawable();
            if (drawable instanceof Animatable) ((Animatable) drawable).stop();
            image.setImageDrawable(null);
        }
        if (web != null) {
            web.stopLoading();
            picture.removeView(web);
            web.destroy();
            web = null;
        }
    }
}
