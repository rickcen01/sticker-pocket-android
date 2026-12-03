package com.stickerpocket.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/** Confirms an Android share, imports on a worker, then lets the user return to the source app. */
public final class ReceiveActivity extends Activity {
    public static final String EXTRA_GIF_ONLY = "com.stickerpocket.app.GIF_ONLY";
    private static final int MAX_SHARED = 50;
    private ImportJob job;
    private TextView title;
    private TextView detail;
    private Button primary;
    private Button secondary;
    private CheckBox gifChoice, heartChoice;
    private EditText chatSource;
    private ProgressBar progress;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        job = (ImportJob) getLastNonConfigurationInstance();
        if (job == null) {
            List<Uri> uris = new ArrayList<>();
            String problem = null;
            boolean gifOnly = true;
            boolean lockedGif = false;
            try {
                gifOnly = getIntent().getBooleanExtra(EXTRA_GIF_ONLY, true);
                lockedGif = getIntent().hasExtra(EXTRA_GIF_ONLY) && gifOnly;
                if (!lockedGif && state != null) gifOnly = state.getBoolean("gifChoice", gifOnly);
                uris.addAll(sharedUris(getIntent()));
                if (uris.isEmpty()) problem = "没有收到图片文件。请在原应用选择分享图片，或先保存到相册再导入。";
            } catch (IllegalArgumentException e) {
                problem = "每次最多接收 50 张图片，请分批分享。";
            } catch (RuntimeException e) {
                problem = "无法读取本次分享，请回到原应用重试。";
            }
            job = new ImportJob(getApplicationContext(), uris, problem, gifOnly, lockedGif);
            // Only our non-exported heart picker preselects this category. External senders
            // cannot opt a user into it through intent extras, MIME type or package name.
            boolean internalHearts = new ComponentName(this, WechatHeartsActivity.class).equals(getCallingActivity());
            job.heart = state == null ? internalHearts : state.getBoolean("heart", internalHearts);
            job.choseGifFilter = state != null && state.getBoolean("choseGifFilter");
            job.source = state == null ? "" : state.getString("chatSource", "");
        }
        buildView();
        job.host = this;
        render();
    }

    @Override public Object onRetainNonConfigurationInstance() {
        if (!job.started) job.source = chatSource.getText().toString();
        return job;
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("gifChoice", job.gifOnly);
        state.putBoolean("heart", job.heart);
        state.putBoolean("choseGifFilter", job.choseGifFilter);
        state.putString("chatSource", job.started ? job.source : chatSource.getText().toString());
    }

    @Override protected void onDestroy() {
        if (job.host == this) job.host = null;
        if (isFinishing()) job.cancelled = true;
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    private static LinkedHashSet<Uri> sharedUris(Intent intent) {
        LinkedHashSet<Uri> result = new LinkedHashSet<>();
        String action = intent.getAction();
        if (Intent.ACTION_VIEW.equals(action)) {
            Uri file = intent.getData();
            if (file != null && "content".equals(file.getScheme())) result.add(file);
            return result;
        }
        if (Intent.ACTION_SEND.equals(action)) {
            Object single = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (single instanceof Uri) result.add((Uri) single);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<?> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) {
                for (Object value : list) if (value instanceof Uri) add(result, (Uri) value);
            }
        } else {
            return result;
        }
        ClipData clip = intent.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri uri = clip.getItemAt(i).getUri();
                if (uri != null) add(result, uri);
            }
        }
        if (result.isEmpty() && intent.getData() != null) result.add(intent.getData());
        return result;
    }

    private static void add(LinkedHashSet<Uri> set, Uri uri) {
        set.add(uri);
        if (set.size() > MAX_SHARED) throw new IllegalArgumentException();
    }

    private void buildView() {
        setTitle("收藏到表情口袋");
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(PocketUi.PAPER);
        PocketUi.insets(this, scroll);
        FrameLayout frame = new FrameLayout(this);
        PocketUi.pad(frame, 20, 28, 20, 28);
        scroll.addView(frame, new ScrollView.LayoutParams(-1, -2));
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setFocusableInTouchMode(true);
        PocketUi.pad(card, 24, 28, 24, 20);
        card.setBackground(PocketUi.shape(this, PocketUi.WHITE, 24));
        int width = getResources().getConfiguration().screenWidthDp > 540 ? PocketUi.dp(this, 480) : -1;
        frame.addView(card, new FrameLayout.LayoutParams(width, -2, Gravity.CENTER));
        TextView brand = PocketUi.text(this, "表情口袋", 14, PocketUi.PURPLE, true);
        card.addView(brand);
        title = PocketUi.text(this, "", 26, PocketUi.INK, true);
        title.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        card.addView(title, spaced(12));
        detail = PocketUi.text(this, "", 16, PocketUi.INK, false);
        detail.setLineSpacing(PocketUi.dp(this, 3), 1f);
        card.addView(detail, spaced(12));
        gifChoice = new CheckBox(this);
        gifChoice.setText("只收藏 GIF 原件");
        gifChoice.setTextColor(PocketUi.INK);
        gifChoice.setTextSize(16);
        gifChoice.setMinHeight(PocketUi.dp(this, 48));
        gifChoice.setChecked(job.gifOnly);
        gifChoice.setOnCheckedChangeListener((button, checked) -> {
            if (job.started || job.lockedGif) return;
            job.gifOnly = checked;
            render();
        });
        gifChoice.setOnClickListener(v -> job.choseGifFilter = true);
        card.addView(gifChoice, spaced(10));
        heartChoice = new CheckBox(this);
        heartChoice.setText("归入微信爱心");
        heartChoice.setTextColor(PocketUi.INK);
        heartChoice.setTextSize(16);
        heartChoice.setMinHeight(PocketUi.dp(this, 48));
        heartChoice.setChecked(job.heart);
        heartChoice.setOnCheckedChangeListener((button, checked) -> {
            if (job.started) return;
            job.heart = checked;
            if (checked && !job.lockedGif && !job.choseGifFilter) gifChoice.setChecked(false);
            render();
        });
        card.addView(heartChoice, spaced(2));
        chatSource = new EditText(this);
        chatSource.setSingleLine(true);
        chatSource.setHint("聊天来源（选填联系人或群名）");
        chatSource.setText(job.source);
        card.addView(chatSource, spaced(6));
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(false);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(PocketUi.PURPLE));
        card.addView(progress, spaced(20));
        primary = PocketUi.button(this, "", PocketUi.PURPLE, PocketUi.WHITE, null);
        card.addView(primary, spaced(26));
        secondary = PocketUi.button(this, "", PocketUi.LILAC, PocketUi.PURPLE, null);
        card.addView(secondary, spaced(8));
        setContentView(scroll);
    }

    private void render() {
        int total = job.uris.size();
        progress.setVisibility(job.started && !job.finished ? View.VISIBLE : View.GONE);
        gifChoice.setVisibility(job.problem == null && !job.started && !job.lockedGif
                ? View.VISIBLE : View.GONE);
        heartChoice.setVisibility(job.problem == null && !job.started ? View.VISIBLE : View.GONE);
        chatSource.setVisibility(job.problem == null && !job.started ? View.VISIBLE : View.GONE);
        if (job.problem != null) {
            title.setText("这次分享无法收藏");
            detail.setText(job.problem);
            primary.setText("返回原应用");
            primary.setOnClickListener(v -> finish());
            secondary.setVisibility(View.GONE);
        } else if (job.finished) {
            String heading = "收藏结果";
            if (job.failed == total) heading = "未能收藏";
            else if (job.added > 0) heading = "已收藏到口袋";
            else if (job.failed == 0) heading = "表情已在口袋里";
            title.setText(heading);
            String counts = "新增 " + job.added + " 张，已收藏过 " + job.duplicates + " 张";
            if (job.failed > 0) counts += "，失败 " + job.failed + " 张";
            List<String> lines = new ArrayList<>();
            if (total == 1 && job.singleItem != null) {
                StickerStore.Item item = job.singleItem;
                if (item.gifFrames > 1) lines.add("GIF 动图原文件，共 " + item.gifFrames + " 帧。");
                else if (item.gifFrames == 1) lines.add("GIF 原文件只有 1 帧，画面静止。");
                else lines.add("来源提供的是 " + StickerStore.formatName(item.mimeType)
                        + " 图片，这次分享没有 GIF 原文件。");
            } else if (total > 1 && job.added + job.duplicates > 0) {
                lines.add("收到 GIF 原文件 " + job.gifs + " 张，其他格式图片 "
                        + (job.added + job.duplicates - job.gifs) + " 张。");
            }
            if (total > 1) lines.add(counts);
            if (job.heart && job.added + job.duplicates > 0) lines.add("已归入「我导入的爱心原件」。");
            if (!job.source.isEmpty() && job.added + job.duplicates > 0) lines.add("聊天来源 · " + job.source);
            if (job.firstError != null) lines.add(job.firstError);
            detail.setText(android.text.TextUtils.join("\n", lines));
            primary.setText("返回原应用");
            primary.setOnClickListener(v -> finish());
            secondary.setVisibility(View.VISIBLE);
            secondary.setText(job.heart ? "查看爱心原件" : "打开表情库");
            secondary.setOnClickListener(v -> {
                startActivity(new Intent(this, job.heart ? WechatHeartsActivity.class : MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                finish();
            });
        } else if (job.started) {
            title.setText("正在收藏");
            int completed = job.added + job.duplicates + job.failed;
            detail.setText("已处理 " + completed + " / " + total + " 张");
            progress.setMax(total);
            progress.setProgress(completed);
            primary.setVisibility(View.GONE);
            secondary.setVisibility(View.GONE);
        } else {
            title.setText(job.gifOnly ? "导入 GIF 原文件？"
                    : "收藏这" + (total == 1 ? "张" : " " + total + " 张") + "图片？");
            String selection = "已选 " + total + " 个文件。";
            detail.setText(selection + (job.gifOnly ? "本次只收藏实际格式为 GIF 的原文件。"
                    : "本次将收藏 GIF 和其他图片，均保留来源提供的原文件。"));
            primary.setText("收藏");
            primary.setOnClickListener(v -> {
                try { job.source = ChatSources.clean(chatSource.getText().toString()); }
                catch (IOException invalid) { chatSource.setError(invalid.getMessage()); return; }
                job.start();
            });
            secondary.setVisibility(View.VISIBLE);
            secondary.setText("取消");
            secondary.setOnClickListener(v -> finish());
        }
        if (!job.started || job.finished) primary.setVisibility(View.VISIBLE);
    }

    private LinearLayout.LayoutParams spaced(int margin) {
        return PocketUi.gap(this, -1, -2, margin);
    }

    private static final class ImportJob {
        final Context app;
        final List<Uri> uris;
        final String problem;
        boolean gifOnly, heart, choseGifFilter;
        String source = "";
        final boolean lockedGif;
        final Handler main = new Handler(Looper.getMainLooper());
        ReceiveActivity host;
        boolean started, finished;
        int added, duplicates, failed, gifs;
        StickerStore.Item singleItem;
        String firstError;
        volatile boolean cancelled;

        ImportJob(Context app, List<Uri> uris, String problem, boolean gifOnly, boolean lockedGif) {
            this.app = app;
            this.uris = uris;
            this.problem = problem;
            this.gifOnly = gifOnly;
            this.lockedGif = lockedGif;
        }

        void start() {
            if (started) return;
            started = true;
            if (host != null) host.render();
            new Thread(() -> {
                for (Uri uri : uris) {
                    if (cancelled) break;
                    try {
                        StickerStore.Item item = StickerStore.addUri(app, uri, gifOnly, heart, source);
                        main.post(() -> {
                            if (item.duplicate) duplicates++; else added++;
                            if (item.gifFrames > 0) gifs++;
                            if (uris.size() == 1) singleItem = item;
                            if (host != null) host.render();
                        });
                    } catch (IOException | RuntimeException e) {
                        String reason = e instanceof IOException ? e.getMessage() : null;
                        main.post(() -> {
                            failed++;
                            if (firstError == null) firstError = reason == null ? "无法读取图片。" : reason;
                            if (host != null) host.render();
                        });
                    }
                }
                main.post(() -> {
                    finished = true;
                    if (host != null) host.render();
                });
            }, "receive-stickers").start();
        }
    }
}
