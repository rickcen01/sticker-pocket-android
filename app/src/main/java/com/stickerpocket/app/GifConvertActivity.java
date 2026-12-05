package com.stickerpocket.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.stickerpocket.app.PocketUi.*;

public final class GifConvertActivity extends Activity {
    private Job job;
    private CheckBox move;
    private Button start, save, openWechat, previous, next, batchShare;
    private TextView status, current, galleryStatus;
    private LinearLayout results, navigation;

    static boolean open(Context context, List<StickerStore.Item> items) {
        ArrayList<String> ids = new ArrayList<>();
        for (StickerStore.Item item : items) if (item != null) ids.add(item.id);
        if (ids.isEmpty()) return false;
        Intent intent = new Intent(context, GifConvertActivity.class).putStringArrayListExtra("sources", ids);
        if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { context.startActivity(intent); return true; }
        catch (RuntimeException failure) {
            Toast.makeText(context, "无法打开转换页，请减少所选数量再试。", Toast.LENGTH_LONG).show();
            return false;
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ArrayList<String> sources = getIntent().getStringArrayListExtra("sources");
        if (sources == null || sources.isEmpty()) { finish(); return; }
        job = (Job) getLastNonConfigurationInstance();
        boolean fresh = job == null;
        if (fresh) job = new Job(getApplicationContext(), sources, state);
        job.owner = this;
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(PAPER);
        insets(this, scroll);
        LinearLayout body = column();
        pad(body, 18, 12, 18, 22);
        scroll.addView(body);
        setContentView(scroll);
        LinearLayout head = new LinearLayout(this);
        head.addView(text(this, "转为 GIF", 24, INK, true), weight());
        head.addView(button(this, "返回", PAPER, PURPLE, v -> finish()));
        body.addView(head);
        body.addView(text(this, "已选 " + sources.size() + " 张。每张各存一份 GIF。已有动态 GIF 直接使用原件，新转换的 GIF 最长边为 480 像素。", 15, INK, false), gap(this,-1,-2,12));
        move = new CheckBox(this);
        move.setText("给静态图加轻微缩放，让画面循环动起来");
        move.setChecked(job.motion);
        move.setOnCheckedChangeListener((b, checked) -> job.motion = checked);
        body.addView(move, gap(this,-1,-2,8));
        start = button(this, "开始转换", PURPLE, WHITE, v -> job.begin());
        body.addView(start, gap(this,-1,-2,6));
        status = text(this, "", 15, INK, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(status, gap(this,-1,-2,12));
        results = column();
        body.addView(results, gap(this,-1,-2,12));
        results.addView(text(this, "添加到微信表情", 19, INK, true));
        boolean album = Build.VERSION.SDK_INT >= 29;
        String guide = album ? "保存后，在微信聊天的表情面板打开「爱心／我添加的表情 → ＋」，从「表情口袋」相册选 GIF。"
                : "导出时选择 Pictures 下的文件夹。在微信聊天的表情面板打开「爱心／我添加的表情 → ＋」，从刚才的文件夹选 GIF。";
        results.addView(text(this, guide, 15, MUTED, false), gap(this,-1,-2,6));
        save = button(this, album ? "保存 GIF 到相册" : "导出当前 GIF", PURPLE, WHITE, v -> job.save());
        results.addView(save, gap(this,-1,-2,8));
        galleryStatus = text(this, "", 14, INK, false);
        results.addView(galleryStatus, gap(this,-1,-2,5));
        openWechat = button(this, "打开微信去添加", LILAC, PURPLE, v -> launchWechat());
        results.addView(openWechat, gap(this,-1,-2,6));
        results.addView(text(this, "逐张分享给微信", 19, INK, true), gap(this,-1,-2,18));
        results.addView(text(this, "微信决定分享消息的显示方式。想从表情面板重复使用，请先按上面的步骤添加。", 14, MUTED, false), gap(this,-1,-2,5));
        current = text(this, "", 15, INK, true);
        results.addView(current, gap(this,-1,-2,8));
        results.addView(button(this, "分享当前 GIF 给微信", LILAC, PURPLE, v -> share()), gap(this,-1,-2,5));
        navigation = new LinearLayout(this);
        previous = button(this, "上一张", PAPER, PURPLE, v -> { job.index--; render(); });
        next = button(this, "下一张", PAPER, PURPLE, v -> { job.index++; render(); });
        navigation.addView(previous, weight()); navigation.addView(next, weight());
        results.addView(navigation);
        batchShare = button(this, "批量分享这批 GIF", LILAC, PURPLE,
                v -> QuickSend.shareOriginals(this, new ArrayList<>(job.results.values())));
        results.addView(batchShare, gap(this,-1,-2,12));
        render();
        if (fresh && job.started) job.restoreAndContinue(state);
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }
    private static LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, -2, 1); }

    private void render() {
        move.setEnabled(!job.started);
        start.setVisibility(job.started ? View.GONE : View.VISIBLE);
        String summary = "";
        if (job.started) {
            summary = job.finished ? "转换完成，可用 GIF 共 " + job.results.size() + " 张。"
                    : "正在准备 GIF · " + job.processed + " / " + job.sources.size();
            if (job.failed > 0) summary += "\n失败 " + job.failed + " 张。 " + job.failure;
        }
        status.setText(summary);
        status.setVisibility(summary.isEmpty() ? View.GONE : View.VISIBLE);
        if (!job.finished || job.results.isEmpty()) { results.setVisibility(View.GONE); return; }
        results.setVisibility(View.VISIBLE);
        int count = job.results.size();
        job.index = Math.max(0, Math.min(count - 1, job.index));
        current.setText("第 " + (job.index + 1) + " / " + count + " 张 · " + job.current().name);
        navigation.setVisibility(count > 1 ? View.VISIBLE : View.GONE);
        batchShare.setVisibility(count > 1 ? View.VISIBLE : View.GONE);
        previous.setEnabled(job.index > 0); next.setEnabled(job.index + 1 < count);
        save.setEnabled(!job.saving);
        galleryStatus.setText(job.gallery);
        galleryStatus.setVisibility(job.gallery.isEmpty() ? View.GONE : View.VISIBLE);
        openWechat.setVisibility(job.exported ? View.VISIBLE : View.GONE);
    }

    private void launchWechat() {
        Intent launch = getPackageManager().getLaunchIntentForPackage("com.tencent.mm");
        if (launch != null) {
            try { startActivity(launch); return; }
            catch (android.content.ActivityNotFoundException | SecurityException ignored) { }
        }
        Toast.makeText(this, "当前安卓用户中没有可打开的微信。", Toast.LENGTH_LONG).show();
    }

    private void share() {
        try { startActivity(QuickSend.shareIntent(this, job.current()).setPackage("com.tencent.mm")); }
        catch (android.content.ActivityNotFoundException | SecurityException failure) {
            Toast.makeText(this, "当前安卓用户中没有可接收 GIF 的微信。", Toast.LENGTH_LONG).show();
        }
    }

    @Override public Object onRetainNonConfigurationInstance() { return job; }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (job != null) job.saveState(state);
    }
    @Override protected void onDestroy() {
        if (job != null) {
            job.owner = null;
            if (!isChangingConfigurations()) job.worker.shutdownNow();
        }
        super.onDestroy();
    }

    private static final class Job {
        final Context app;
        final ArrayList<String> sources;
        final LinkedHashMap<String, StickerStore.Item> results = new LinkedHashMap<>();
        final Handler ui = new Handler(Looper.getMainLooper());
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        GifConvertActivity owner;
        int processed, failed, index;
        String failure = "", gallery = "";
        boolean motion = true, started, finished, saving, exported;

        Job(Context app, ArrayList<String> sources, Bundle state) {
            this.app = app;
            this.sources = sources;
            if (state == null) return;
            motion = state.getBoolean("motion", true); started = state.getBoolean("started");
            index = state.getInt("index"); failed = state.getInt("failed");
            processed = state.getInt("processed"); failure = state.getString("failure", "");
            exported = state.getBoolean("exported");
        }
        void saveState(Bundle state) {
            state.putBoolean("motion", motion); state.putBoolean("started", started);
            state.putInt("processed", processed); state.putInt("index", index);
            state.putInt("failed", failed); state.putString("failure", failure);
            state.putBoolean("exported", exported);
            // A second recreation may happen before the worker restores the original keys.
            state.putStringArrayList("outputs", restoring == null ? new ArrayList<>(results.keySet()) : restoring);
        }
        ArrayList<String> restoring;
        void restoreAndContinue(Bundle state) {
            restoring = state.getStringArrayList("outputs");
            ArrayList<String> ids = restoring;
            worker.execute(() -> {
                LinkedHashMap<String, StickerStore.Item> restored = new LinkedHashMap<>();
                if (ids != null) for (String id : ids) {
                    StickerStore.Item item = StickerStore.findById(app, id);
                    if (item != null) restored.put(id, item);
                }
                ui.post(() -> { results.putAll(restored); restoring = null; changed(); });
            });
            runFrom(processed);
        }
        void begin() {
            if (started) return;
            started = true;
            changed();
            runFrom(0);
        }
        void runFrom(int offset) {
            final boolean animate = motion;
            worker.execute(() -> {
                for (int i = offset; i < sources.size(); i++) {
                    if (Thread.currentThread().isInterrupted()) return;
                    String name = "第 " + (i + 1) + " 张";
                    try {
                        StickerStore.Item item = StickerStore.findById(app, sources.get(i));
                        if (item == null) throw new IOException("这张已从收藏中移除。");
                        name = item.name;
                        StickerStore.Item gif = GifConversion.convert(app, item, animate);
                        ui.post(() -> { results.put(gif.id, gif); processed++; changed(); });
                    } catch (IOException | RuntimeException e) {
                        if (Thread.currentThread().isInterrupted()) return;
                        String message = name + " · " + (e.getMessage() == null ? "无法读取图像。" : e.getMessage());
                        ui.post(() -> { failed++; failure = message; processed++; changed(); });
                    }
                }
                ui.post(() -> { finished = true; changed(); });
            });
        }
        void changed() { if (owner != null) owner.render(); }
        StickerStore.Item current() { return new ArrayList<>(results.values()).get(index); }
        void save() {
            if (saving || results.isEmpty()) return;
            saving = true;
            if (Build.VERSION.SDK_INT < 29) {
                changed();
                GalleryOriginals.save(app, current(), ok -> {
                    saving = false; exported |= ok; gallery = ok ? "已导出当前 GIF。" : "未完成导出。"; changed();
                });
                return;
            }
            saveNext(new ArrayList<>(results.values()), 0, 0);
        }
        void saveNext(ArrayList<StickerStore.Item> items, int at, int saved) {
            if (at == items.size()) {
                saving = false;
                exported |= saved > 0;
                gallery = "「表情口袋」相册已就绪 " + saved + " 张。";
                if (saved < at) gallery += " 保存失败 " + (at - saved) + " 张，可重试。";
                changed(); return;
            }
            gallery = "正在保存到相册 · " + at + " / " + items.size();
            changed();
            GalleryOriginals.save(app, items.get(at), ok -> saveNext(items, at + 1, saved + (ok ? 1 : 0)));
        }
    }
}
