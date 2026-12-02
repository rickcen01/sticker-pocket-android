package com.stickerpocket.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import rikka.shizuku.Shizuku;
import static com.stickerpocket.app.PocketUi.*;

public final class ShizukuImportActivity extends Activity {
    private static final String MANAGER = "moe.shizuku.privileged.api";
    private static final String[] SOURCES = {"wechat", "qq", "douyin", "downloads", "pictures"};
    private static final String[] LABELS = {"微信", "QQ", "抖音", "下载目录", "图片目录"};
    private static final String[] TIMES = {"时间不限", "最近10分钟", "最近24小时", "最近7天"};
    private static final long[] WINDOWS_MS = {0, 600_000, 86_400_000, 604_800_000};
    private static final int PAGE_SIZE = 20;
    private static final int AUTH = 782;
    private Session session;
    private TextView state, result;
    private Button allow, manager;
    private final List<Button> choices = new ArrayList<>();
    private Rows rows;
    private ListView list;
    private CheckBox animated;
    private Button time, previous, next, selectPage, clear, collect;
    private TextView position, outcome;
    private LinearLayout footer;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        session = (Session) getLastNonConfigurationInstance();
        if (session == null) session = new Session(getApplicationContext());
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(PAPER);
        insets(this, root);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        pad(bar, 16, 4, 10, 4);
        bar.addView(text(this, "查找 GIF 原件", 23, INK, true), new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(button(this, "返回", PAPER, PURPLE, v -> finish()));
        root.addView(bar);
        list = new ListView(this);
        list.setItemsCanFocus(true);
        list.setDivider(null);
        list.addHeaderView(buildHeader(), null, false);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, dp(this, 14));
        rows = new Rows();
        list.setAdapter(rows);
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(buildFooter(), -1, -2);
        setContentView(root);
        session.owner = this;
        session.refresh();
        if (saved != null) list.setSelectionFromTop(saved.getInt("row"), saved.getInt("offset"));
    }

    private LinearLayout buildHeader() {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        pad(header, 16, 4, 16, 6);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(shape(this, LILAC, 16));
        pad(box, 14, 12, 14, 12);
        state = text(this, "", 15, INK, true);
        box.addView(state);
        TextView scope = text(this, "按文件更新时间从新到旧排列。勾选要保存的 GIF，再点「收藏所选」。换页会保留选择，重新查找或更改筛选会清空选择。", 14, MUTED, false);
        box.addView(scope, gap(this, -1, -2, 6));
        LinearLayout controls = new LinearLayout(this);
        allow = button(this, "授权", PURPLE, WHITE, v -> session.authorize());
        String managerLabel = getPackageManager().getLaunchIntentForPackage(MANAGER) == null ? "安装与启动说明" : "打开 Shizuku";
        manager = button(this, managerLabel, WHITE, PURPLE, v -> openManager());
        controls.addView(allow);
        controls.addView(manager);
        box.addView(controls, gap(this, -1, -2, 8));
        header.addView(box, -1, -2);
        header.addView(text(this, "选择来源", 17, INK, true), gap(this, -1, -2, 15));
        LinearLayout line = null;
        for (int i = 0; i < SOURCES.length; i++) {
            if (i == 0 || i == 3) {
                line = new LinearLayout(this);
                header.addView(line, gap(this, -1, -2, 5));
            }
            final int index = i;
            Button source = button(this, LABELS[i], WHITE, PURPLE, v -> session.select(index));
            LinearLayout.LayoutParams chip = new LinearLayout.LayoutParams(0, -2, 1);
            if (i != 0 && i != 3) chip.leftMargin = dp(this, 5);
            line.addView(source, chip);
            choices.add(source);
        }
        LinearLayout filters = new LinearLayout(this);
        filters.setGravity(Gravity.CENTER_VERTICAL);
        animated = new CheckBox(this);
        animated.setText("只看动图");
        animated.setTextColor(INK);
        animated.setMinHeight(dp(this, 48));
        animated.setOnClickListener(v -> session.filter(animated.isChecked(), session.timeRange));
        filters.addView(animated, new LinearLayout.LayoutParams(0, -2, 1));
        time = button(this, TIMES[0], LILAC, PURPLE, v -> new AlertDialog.Builder(this)
                .setTitle("按文件更新时间筛选")
                .setSingleChoiceItems(TIMES, session.timeRange, (dialog, which) -> {
                    dialog.dismiss();
                    session.filter(session.animatedOnly, which);
                }).setNegativeButton("取消", null).show());
        filters.addView(time);
        header.addView(filters, gap(this, -1, -2, 8));
        result = text(this, "", 14, MUTED, false);
        header.addView(result, gap(this, -1, -2, 12));
        return header;
    }

    private LinearLayout buildFooter() {
        footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setBackgroundColor(WHITE);
        pad(footer, 8, 2, 8, 4);
        outcome = text(this, "", 14, INK, true);
        outcome.setGravity(Gravity.CENTER);
        footer.addView(outcome);
        LinearLayout navigation = new LinearLayout(this);
        navigation.setGravity(Gravity.CENTER_VERTICAL);
        previous = button(this, "上一页", WHITE, PURPLE, v -> changePage(-1));
        next = button(this, "下一页", WHITE, PURPLE, v -> changePage(1));
        navigation.addView(previous);
        position = text(this, "", 14, INK, true);
        position.setGravity(Gravity.CENTER);
        navigation.addView(position, new LinearLayout.LayoutParams(0, -2, 1));
        navigation.addView(next);
        footer.addView(navigation, -1, -2);
        LinearLayout actions = new LinearLayout(this);
        selectPage = button(this, "全选本页", LILAC, PURPLE, v -> session.selectPage());
        clear = button(this, "清空选择", WHITE, PURPLE, v -> session.clearSelection());
        collect = button(this, "收藏所选", PURPLE, WHITE, v -> session.collectSelected());
        for (Button b : new Button[]{selectPage, clear, collect}) {
            pad(b, 4, 4, 4, 4);
            actions.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
        }
        footer.addView(actions, -1, -2);
        return footer;
    }

    private void changePage(int delta) {
        int target = session.page + delta;
        if (target < 0 || target >= session.pageCount() || session.collecting) return;
        session.page = target;
        render();
        list.setSelection(list.getHeaderViewsCount());
    }

    private static void enable(View view, boolean enabled) {
        view.setEnabled(enabled);
        view.setAlpha(enabled ? 1f : .48f);
    }

    private void render() {
        state.setText(session.connectionText);
        allow.setVisibility(session.needsGrant ? View.VISIBLE : View.GONE);
        manager.setVisibility(session.ready ? View.GONE : View.VISIBLE);
        for (int i = 0; i < choices.size(); i++) {
            Button b = choices.get(i);
            enable(b, session.ready && !session.collecting);
            b.setSelected(session.source == i);
            b.setTextColor(session.source == i ? WHITE : PURPLE);
            b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(session.source == i ? PURPLE : WHITE));
        }
        result.setText(session.source < 0 ? session.note : LABELS[session.source] + "  ·  " + session.note);
        animated.setChecked(session.animatedOnly);
        time.setText(TIMES[session.timeRange]);
        enable(animated, !session.collecting);
        enable(time, !session.collecting);
        footer.setVisibility(session.candidates.isEmpty() && session.batchNote.isEmpty() ? View.GONE : View.VISIBLE);
        outcome.setText(session.batchNote);
        outcome.setVisibility(session.batchNote.isEmpty() ? View.GONE : View.VISIBLE);
        int pageCount = session.pageCount();
        position.setText("第 " + (pageCount == 0 ? 0 : session.page + 1) + " / " + pageCount
                + " 页 · 已选 " + session.selected.size() + " 项");
        enable(previous, !session.collecting && session.page > 0);
        enable(next, !session.collecting && session.page + 1 < pageCount);
        boolean canSelect = session.ready && !session.collecting && !session.busy && session.token != null;
        enable(selectPage, canSelect && session.pageHasUnselected());
        enable(clear, !session.collecting && !session.selected.isEmpty());
        enable(collect, canSelect && !session.selected.isEmpty());
        rows.notifyDataSetChanged();
    }

    private void openManager() {
        Intent intent = getPackageManager().getLaunchIntentForPackage(MANAGER);
        if (intent == null) {
            intent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/zh-hans/guide/setup/"));
        }
        try { startActivity(intent); }
        catch (android.content.ActivityNotFoundException e) { tell("请打开 Shizuku 管理器并启动服务，再返回这里。"); }
    }

    private void tell(String value) { Toast.makeText(this, value, Toast.LENGTH_LONG).show(); }

    @Override protected void onResume() {
        super.onResume();
        session.refresh();
    }

    @Override public Object onRetainNonConfigurationInstance() { return session; }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("row", list.getFirstVisiblePosition());
        View first = list.getChildAt(0);
        if (first != null) out.putInt("offset", first.getTop());
    }

    @Override protected void onDestroy() {
        rows.close();
        if (session.owner == this) session.owner = null;
        if (!isChangingConfigurations()) session.dispose();
        super.onDestroy();
    }

    private static final class Candidate {
        final String id, name, path;
        final long size, modified;
        boolean saved;
        String failure;
        Candidate(String id, String name, String path, long size, long modified) {
            this.id = id; this.name = name; this.path = path; this.size = size; this.modified = modified;
        }
    }

    // The Binder and its opaque candidate IDs survive rotation together.
    private static final class Session {
        final Context context;
        final Handler main = new Handler(Looper.getMainLooper());
        final ExecutorService io = Executors.newSingleThreadExecutor();
        final List<Candidate> candidates = new ArrayList<>();
        final LinkedHashSet<Candidate> selected = new LinkedHashSet<>();
        final Shizuku.UserServiceArgs args;
        final Shizuku.OnBinderReceivedListener received = this::refresh;
        final Shizuku.OnBinderDeadListener died = this::binderDied;
        final Shizuku.OnRequestPermissionResultListener permission = (code, grant) -> {
            if (code != AUTH) return;
            if (grant != PackageManager.PERMISSION_GRANTED) note = "授权未开启。可再次授权，或在 Shizuku 的应用管理中开启「表情口袋」。";
            refresh();
        };
        ShizukuImportActivity owner;
        IStickerFiles files;
        ServiceConnection connection;
        String token;
        String connectionText = "", note = "选择要查找的来源。";
        String batchNote = "";
        boolean ready, needsGrant, busy, disposed;
        boolean animatedOnly, collecting;
        int source = -1, page, timeRange;
        volatile int generation;

        Session(Context context) {
            this.context = context;
            args = new Shizuku.UserServiceArgs(new ComponentName(context, StickerFilesService.class))
                    .daemon(false).tag("gif-" + java.util.UUID.randomUUID()).processNameSuffix("gif_reader").version(3);
            Shizuku.addBinderDeadListener(died);
            Shizuku.addRequestPermissionResultListener(permission);
            Shizuku.addBinderReceivedListenerSticky(received);
        }

        void paint() { if (!disposed && owner != null) owner.render(); }

        private void binderDied() {
            if (disposed) return;
            resetConnection();
            refresh();
        }

        void refresh() {
            if (disposed) return;
            boolean previous = ready;
            needsGrant = false;
            ready = false;
            try {
                if (!Shizuku.pingBinder()) connectionText = "Shizuku 未连接，请先在管理器启动服务。";
                else if (Shizuku.isPreV11() || Shizuku.getVersion() < 12) connectionText = "请更新到 Shizuku 12 或更高版本。";
                else if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                    needsGrant = true;
                    connectionText = "已连接 Shizuku，等待授权。";
                } else {
                    ready = true;
                    connectionText = "Shizuku 已连接并授权";
                }
            } catch (RuntimeException e) { connectionText = "Shizuku 连接中断，请打开管理器后重试。"; }
            if (previous && !ready) resetConnection();
            paint();
        }

        void authorize() {
            try {
                if (Shizuku.shouldShowRequestPermissionRationale()) {
                    note = "请在 Shizuku 的应用管理中允许「表情口袋」，然后返回。";
                    paint();
                    if (owner != null) owner.openManager();
                } else Shizuku.requestPermission(AUTH);
            } catch (RuntimeException e) { refresh(); }
        }

        void select(int index) {
            if (collecting) return;
            refresh();
            if (!ready) return;
            expireScan();
            source = index;
            note = "正在连接文件读取服务…";
            paint();
            if (files != null) { scan(); return; }
            if (connection != null) return;
            ServiceConnection request = new ServiceConnection() {
                @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                    if (connection != this || disposed) return;
                    if (binder == null || !binder.pingBinder()) { lost(this); return; }
                    files = IStickerFiles.Stub.asInterface(binder);
                    scan();
                }
                @Override public void onServiceDisconnected(ComponentName name) { lost(this); }
                @Override public void onBindingDied(ComponentName name) { lost(this); }
                @Override public void onNullBinding(ComponentName name) { lost(this); }
            };
            connection = request;
            try {
                Shizuku.bindUserService(args, request);
                main.postDelayed(() -> { if (connection == request && files == null) lost(request); }, 15000);
            } catch (RuntimeException failure) { lost(request); }
        }

        void filter(boolean onlyMoving, int range) {
            if (collecting || (animatedOnly == onlyMoving && timeRange == range)) return;
            animatedOnly = onlyMoving;
            timeRange = range;
            if (source >= 0 && ready) select(source);
            else paint();
        }

        int pageCount() { return (candidates.size() + PAGE_SIZE - 1) / PAGE_SIZE; }
        int pageStart() { return page * PAGE_SIZE; }
        int pageEnd() { return Math.min(pageStart() + PAGE_SIZE, candidates.size()); }

        boolean pageHasUnselected() {
            for (int i = pageStart(); i < pageEnd(); i++) {
                Candidate item = candidates.get(i);
                if (!item.saved && !selected.contains(item)) return true;
            }
            return false;
        }

        void toggle(Candidate item) {
            if (collecting || !ready || item == null || item.saved || !candidates.contains(item)) return;
            if (!selected.remove(item)) selected.add(item);
            paint();
        }

        void selectPage() {
            if (collecting || !ready) return;
            for (int i = pageStart(); i < pageEnd(); i++) {
                Candidate item = candidates.get(i);
                if (!item.saved) selected.add(item);
            }
            paint();
        }

        void clearSelection() {
            if (collecting) return;
            selected.clear();
            paint();
        }

        private void lost(ServiceConnection failed) {
            if (connection != failed || disposed) return;
            resetConnection();
            note = "文件读取服务未连接。确认 Shizuku 正在运行，再点一次来源重试。";
            refresh();
        }

        void scan() {
            if (disposed || files == null || busy || source < 0) return;
            int version = generation;
            IStickerFiles remote = files;
            String scope = SOURCES[source];
            boolean moving = animatedOnly;
            long cutoff = timeRange == 0 ? 0 : System.currentTimeMillis() - WINDOWS_MS[timeRange];
            busy = true;
            note = "正在查找原生 GIF…";
            paint();
            io.execute(() -> {
                if (version != generation) return;
                String key = null;
                try {
                    key = remote.startFilteredScan(scope, moving, cutoff);
                    if (key == null || key.isEmpty()) throw new IOException("这个来源暂时无法读取。");
                    final String active = key;
                    main.post(() -> {
                        if (version == generation) token = active;
                        else if (!disposed) io.execute(() -> closeKey(remote, active));
                    });
                    List<Candidate> found = new ArrayList<>();
                    long lastUpdate = 0;
                    while (version == generation) {
                        Bundle page = remote.nextPage(active);
                        if (page == null) throw new IOException("读取服务没有返回结果。");
                        List<String> ids = page.getStringArrayList("ids"), names = page.getStringArrayList("names");
                        List<String> paths = page.getStringArrayList("relativePaths");
                        long[] sizes = page.getLongArray("sizes"), modified = page.getLongArray("modified");
                        if (ids == null || names == null || paths == null || sizes == null || modified == null
                                || ids.size() != names.size() || ids.size() != paths.size()
                                || ids.size() != sizes.length || ids.size() != modified.length) {
                            throw new IOException("读取服务返回的数据不完整，请返回后重新查找。");
                        }
                        for (int i = 0; i < ids.size(); i++) {
                            found.add(new Candidate(ids.get(i), names.get(i), paths.get(i), sizes[i], modified[i]));
                        }
                        boolean done = page.getBoolean("done");
                        String status = page.getString("status", "");
                        int examined = page.getInt("examined");
                        if (done) {
                            found.sort(Comparator.comparingLong((Candidate c) -> c.modified).reversed().thenComparing(c -> c.path));
                            main.post(() -> {
                                if (version != generation) return;
                                candidates.addAll(found);
                                busy = false;
                                String count = candidates.isEmpty() ? "当前条件下没有找到 GIF，" : "已找到 " + candidates.size() + " 个，";
                                note = count + "已检查 " + examined + " 个文件。 " + status;
                                paint();
                            });
                            return;
                        }
                        long now = SystemClock.elapsedRealtime();
                        if (now - lastUpdate >= 250) {
                            lastUpdate = now;
                            int count = found.size();
                            main.post(() -> {
                                if (version != generation) return;
                                note = "正在查找，已找到 " + count + " 个 GIF，已检查 " + examined + " 个文件…";
                                paint();
                            });
                        }
                    }
                } catch (Exception e) {
                    final String failedKey = key;
                    if (failedKey != null) closeKey(remote, failedKey);
                    main.post(() -> {
                        if (version != generation) return;
                        busy = false;
                        note = "查找失败。 " + reason(e, "系统拒绝访问或文件读取服务已停止。") + " 可重新选择来源。";
                        refresh();
                    });
                }
            });
        }

        void collectSelected() {
            if (collecting || selected.isEmpty()) return;
            refresh();
            if (!ready || busy || token == null || files == null || selected.isEmpty()) return;
            List<Candidate> batch = new ArrayList<>(selected);
            String key = token;
            int version = generation;
            IStickerFiles remote = files;
            collecting = true;
            batchNote = "正在收藏 0 / " + batch.size();
            paint();
            io.execute(() -> {
                int added = 0, duplicates = 0, processed = 0;
                long lastUpdate = SystemClock.elapsedRealtime();
                Map<Candidate, String> errors = new HashMap<>();
                for (Candidate item : batch) {
                    try {
                        if (!remote.asBinder().isBinderAlive()) throw new IOException("读取服务已断开。");
                        ParcelFileDescriptor fd = remote.openGif(key, item.id);
                        if (fd == null) throw new IOException("原件已移动或读取被拒绝。");
                        StickerStore.Item stored;
                        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(fd)) {
                            stored = StickerStore.addGif(context, input, item.name);
                        }
                        if (stored.duplicate) duplicates++;
                        else added++;
                    } catch (Exception e) {
                        errors.put(item, reason(e, "文件读取失败。"));
                    }
                    processed++;
                    long now = SystemClock.elapsedRealtime();
                    if (processed < batch.size() && now - lastUpdate >= 200) {
                        lastUpdate = now;
                        String progress = "正在收藏 " + processed + " / " + batch.size();
                        main.post(() -> {
                            if (version != generation || disposed) return;
                            batchNote = progress;
                            paint();
                        });
                    }
                }
                String summary = "收藏完成：新增 " + added + " · 重复 " + duplicates + " · 失败 " + errors.size();
                main.post(() -> {
                    collecting = false;
                    if (disposed) return;
                    if (version == generation) {
                        for (Candidate item : batch) {
                            item.failure = errors.get(item);
                            item.saved = item.failure == null;
                            if (item.saved) selected.remove(item);
                        }
                    }
                    batchNote = summary;
                    paint();
                    if (owner != null) owner.tell(summary);
                });
            });
        }

        private static String reason(Exception e, String fallback) {
            if ((e instanceof IOException || e instanceof IllegalStateException) && e.getMessage() != null
                    && e.getMessage().length() < 160) return e.getMessage();
            return fallback;
        }

        private static void closeKey(IStickerFiles remote, String key) {
            try { remote.closeScan(key); } catch (Exception ignored) { }
        }

        private void expireScan() {
            generation++;
            String old = token;
            IStickerFiles previous = files;
            if (old != null && previous != null) io.execute(() -> closeKey(previous, old));
            token = null;
            candidates.clear();
            selected.clear();
            page = 0;
            batchNote = "";
            busy = false;
        }

        private void resetConnection() {
            expireScan();
            ServiceConnection old = connection;
            connection = null;
            files = null;
            if (old != null) {
                try { Shizuku.unbindUserService(args, old, true); } catch (RuntimeException ignored) { }
            }
            source = -1;
            note = "选择要查找的来源。";
        }

        void dispose() {
            disposed = true;
            Shizuku.removeBinderReceivedListener(received);
            Shizuku.removeBinderDeadListener(died);
            Shizuku.removeRequestPermissionResultListener(permission);
            main.removeCallbacksAndMessages(null);
            expireScan();
            ServiceConnection old = connection;
            connection = null;
            files = null;
            // Finish explicitly requested imports before releasing their read-only service.
            if (old != null) io.execute(() -> main.post(() -> {
                try { Shizuku.unbindUserService(args, old, true); } catch (RuntimeException ignored) { }
            }));
            io.shutdown();
        }
    }

    private final class Rows extends BaseAdapter {
        final ExecutorService thumbnails = Executors.newFixedThreadPool(2);
        final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(4 * 1024) {
            @Override protected int sizeOf(String key, Bitmap value) { return Math.max(1, value.getAllocationByteCount() / 1024); }
        };
        boolean closed;
        @Override public int getCount() { return session.pageEnd() - session.pageStart(); }
        @Override public Candidate getItem(int position) { return session.candidates.get(session.pageStart() + position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Tile tile = recycled == null ? new Tile() : (Tile) recycled;
            tile.bind(getItem(position));
            return tile;
        }
        void close() { closed = true; thumbnails.shutdownNow(); cache.evictAll(); }

        private final class Tile extends LinearLayout {
            final ImageView cover;
            final TextView title, details;
            final CheckBox choose;
            Candidate item;
            Future<?> pending;
            Tile() {
                super(ShizukuImportActivity.this);
                Context c = getContext();
                pad(this, 16, 6, 16, 6);
                setGravity(Gravity.CENTER_VERTICAL);
                choose = new CheckBox(c);
                choose.setMinimumWidth(dp(c, 48));
                choose.setMinimumHeight(dp(c, 48));
                choose.setOnClickListener(v -> session.toggle(item));
                addView(choose);
                setOnClickListener(v -> session.toggle(item));
                cover = new ImageView(c);
                cover.setBackground(shape(c, LILAC, 12));
                cover.setClipToOutline(true);
                cover.setScaleType(ImageView.ScaleType.FIT_CENTER);
                cover.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                int side = dp(c, 60);
                addView(cover, side, side);
                LinearLayout info = new LinearLayout(c);
                info.setOrientation(VERTICAL);
                pad(info, 10, 0, 6, 0);
                title = text(c, "", 15, INK, true);
                details = text(c, "", 12, MUTED, false);
                title.setMaxLines(2); title.setEllipsize(TextUtils.TruncateAt.END);
                details.setMaxLines(3); details.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                info.addView(title);
                info.addView(details, gap(c, -1, -2, 3));
                addView(info, new LayoutParams(0, -2, 1));
            }
            void bind(Candidate candidate) {
                title.setText(candidate.name);
                String updated = candidate.modified > 0
                        ? DateUtils.formatDateTime(getContext(), candidate.modified,
                                DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_ABBREV_MONTH) + "  ·  "
                        : "";
                String status = candidate.saved ? "已收藏 · " : candidate.failure == null ? "" : "失败 · " + candidate.failure + "\n";
                details.setText(status + updated + Formatter.formatShortFileSize(getContext(), candidate.size) + "\n" + candidate.path);
                choose.setChecked(session.selected.contains(candidate));
                choose.setEnabled(session.ready && !session.collecting && !candidate.saved);
                setClickable(choose.isEnabled());
                choose.setContentDescription((candidate.saved ? "已收藏 " : "选择 ") + candidate.name);
                if (candidate == item) return;
                item = candidate;
                if (pending != null) pending.cancel(true);
                String token = session.token;
                IStickerFiles remote = session.files;
                String key = token + "/" + candidate.id;
                Bitmap cached = cache.get(key);
                cover.setImageBitmap(cached);
                if (cached != null || token == null || remote == null) return;
                pending = thumbnails.submit(() -> {
                    try (ParcelFileDescriptor fd = remote.openGif(token, candidate.id)) {
                        if (fd == null) return;
                        BitmapFactory.Options opts = new BitmapFactory.Options();
                        opts.inJustDecodeBounds = true;
                        BitmapFactory.decodeFileDescriptor(fd.getFileDescriptor(), null, opts);
                        opts.inJustDecodeBounds = false;
                        opts.inSampleSize = 1;
                        while (Math.max(opts.outWidth, opts.outHeight) / opts.inSampleSize > 180) opts.inSampleSize *= 2;
                        Bitmap result = BitmapFactory.decodeFileDescriptor(fd.getFileDescriptor(), null, opts);
                        if (result == null) return;
                        runOnUiThread(() -> {
                            if (closed || !token.equals(session.token)) return;
                            cache.put(key, result);
                            if (item == candidate) cover.setImageBitmap(result);
                        });
                    } catch (Exception | OutOfMemoryError ignored) { }
                });
            }
        }
    }
}
