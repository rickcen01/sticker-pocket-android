package com.stickerpocket.app;

import android.Manifest;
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
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import rikka.shizuku.Shizuku;
import static com.stickerpocket.app.PocketUi.*;

public final class ShizukuImportActivity extends Activity {
    static final String SCAN_WECHAT = "com.stickerpocket.app.SCAN_WECHAT";
    static final String LEGACY_WECHAT = "com.stickerpocket.app.LEGACY_WECHAT";
    private static final String PUBLIC_IMAGES = "com.stickerpocket.app.PUBLIC_IMAGES";
    private static final String CACHE_ANIMATIONS = "com.stickerpocket.app.CACHE_ANIMATIONS";
    private static final String EXTRA_SOURCE = "chat_media_source";
    private static final String MANAGER = "moe.shizuku.privileged.api";
    private static final String[] SOURCES = {"wechat", "qq", "douyin", "downloads", "pictures", "media", "tree"};
    private static final String[] LABELS = {"微信", "QQ", "抖音", "下载目录", "图片目录", "本机共享图片", "已授权文件夹"};
    private static final int FIRST_PUBLIC = SOURCES.length;
    private static final PublicMediaFolder[] PUBLIC = PublicMediaFolder.values();
    private static final int MEDIA = 5, TREE = 6, IMAGE_PERMISSION = 783, PICK_TREE = 784, IMAGE_SETTINGS = 785;
    private static final String FOLDER_PREF = "original_folder";
    private static final String[] TIMES = {"时间不限", "最近10分钟", "最近24小时", "最近7天"};
    private static final long[] WINDOWS_MS = {0, 600_000, 86_400_000, 604_800_000};
    private static final int PAGE_SIZE = 20;
    private static final int AUTH = 782;
    private static final int EMBEDDED_SETUP = 786;
    private static final int CONNECT_MANAGER = 787;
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
    private LinearLayout advanced, folderActions;
    private Button media, folder, accessOptions, showAdvanced;
    private Button embeddedSetup, embeddedSources;
    private boolean hasExternalManager;
    private TextView localState;
    private boolean leftMediaView;
    private boolean publicMode, cacheMode;
    private boolean resumed;
    private ChatMediaSource chatApp;
    private Button scanAction, hitDirectories, switchSource, shareCollected;
    private LinearLayout collectedActions;
    private TextView readerStatus;
    private TextView comparison;
    private CheckBox changesOnly;
    private Button recordPoint, tagBatch;

    static Intent forApp(Context context, ChatMediaSource source, boolean publicImages) {
        return new Intent(context, ShizukuImportActivity.class)
                .setAction(publicImages ? PUBLIC_IMAGES : CACHE_ANIMATIONS).putExtra(EXTRA_SOURCE, source.id);
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        String action = getIntent().getAction();
        publicMode = SCAN_WECHAT.equals(action) || PUBLIC_IMAGES.equals(action);
        cacheMode = LEGACY_WECHAT.equals(action) || CACHE_ANIMATIONS.equals(action);
        chatApp = ChatMediaSource.forId(getIntent().getStringExtra(EXTRA_SOURCE));
        if (chatApp == null) chatApp = ChatMediaSource.WECHAT;
        hasExternalManager = getPackageManager().getLaunchIntentForPackage(MANAGER) != null;
        session = (Session) getLastNonConfigurationInstance();
        boolean newSession = session == null;
        if (newSession) session = new Session(getApplicationContext(), chatApp, publicMode, cacheMode);
        if (newSession && (publicMode || cacheMode) && saved != null) {
            session.animatedOnly = saved.getBoolean("moving");
            int range = saved.getInt("range");
            if (range >= 0 && range < TIMES.length) session.timeRange = range;
            session.changesOnly = saved.getBoolean("changesOnly");
            session.returnFromApp = saved.getBoolean("returnFromApp", saved.getBoolean("returnFromWechat"));
            session.chatSource = saved.getString("chatSource", "");
        }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(PAPER);
        insets(this, root);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        pad(bar, 16, 4, 10, 4);
        String title = session.allDouyinImages ? "扫描抖音全部表情" : cacheMode || publicMode
                ? "扫描" + chatApp.label + (cacheMode ? "缓存动图" : "公开图片") : "查找 GIF 原件";
        bar.addView(text(this, title, 23, INK, true),
                new LinearLayout.LayoutParams(0, -2, 1));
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
        if (newSession && (cacheMode || publicMode)) session.scanOnConnect = true;
        session.refresh();
        if (newSession && !cacheMode && !publicMode && LocalStickerFiles.hasMediaRead(this)) session.select(MEDIA);
        if (saved != null) list.setSelectionFromTop(saved.getInt("row"), saved.getInt("offset"));
    }

    private LinearLayout buildHeader() {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        pad(header, 16, 4, 16, 6);
        if (cacheMode || publicMode) {
            String description = session.allDouyinImages ? "同时查抖音外部缓存和公开相册。默认显示静态图和动图，其中也可能有封面、头像和普通图片。"
                    : session.douyinImages ? "查找抖音公开目录里的静态图和动图，包括本机可解码的 HEIF、AVIF 原件。" : cacheMode
                    ? "查找" + chatApp.label + "外部缓存里的 GIF、动态 WebP 和 APNG。可以按时间筛选，核对后批量收藏。"
                    : "查找" + chatApp.label + "公开目录里的 GIF、JPEG、PNG 和 WebP。普通照片也会显示。";
            header.addView(text(this, description, 14, MUTED, false));
            readerStatus = text(this, "", 15, INK, true);
            header.addView(readerStatus, gap(this, -1, -2, 8));
            scanAction = button(this, "重新扫描", PURPLE, WHITE, v -> {
                session.scanOnConnect = true;
                session.askedGrant = false;
                if (session.readerAvailable() || session.needsGrant) scanWhenConnected();
                else if (hasExternalManager && Build.VERSION.SDK_INT >= 30)
                    startActivityForResult(new Intent(this, QuickConnectActivity.class), CONNECT_MANAGER);
                else if (hasExternalManager) openManager();
                else if (Build.VERSION.SDK_INT >= 30) openEmbeddedSetup();
            });
            header.addView(scanAction, gap(this, -1, -2, 8));
            String switchLabel = publicMode ? (chatApp == ChatMediaSource.DOUYIN ? "查看全部抖音表情" : "查看缓存动图") : "查看公开图片";
            switchSource = button(this, switchLabel, LILAC, PURPLE, v -> {
                startActivity(forApp(this, chatApp, !publicMode));
                finish();
            });
            header.addView(switchSource, gap(this, -1, -2, 4));
            hitDirectories = button(this, "查看命中目录", LILAC, PURPLE, v -> showHitDirectories());
            header.addView(hitDirectories, gap(this, -1, -2, 4));
        } else addSourceControls(header);
        addFilters(header);
        if (session.history != null) {
            comparison = text(this, "", 14, INK, false);
            header.addView(comparison, gap(this, -1, -2, 8));
            changesOnly = new CheckBox(this);
            changesOnly.setText("只看起点后新增或变动");
            changesOnly.setOnClickListener(v -> session.showChanges(changesOnly.isChecked()));
            header.addView(changesOnly);
            recordPoint = button(this, "设置对比起点", LILAC, PURPLE, v -> chooseReference());
            header.addView(recordPoint, gap(this, -1, -2, 4));
            tagBatch = button(this, "标注所选表情的聊天来源", WHITE, PURPLE, v -> editBatchSource());
            header.addView(tagBatch, gap(this, -1, -2, 4));
        }
        return header;
    }

    private void showHitDirectories() {
        if (session.scanResults.isEmpty()) return;
        List<String> lines = directoryRows(session.scanResults);
        if (lines == null) {
            tell("当前读取服务未提供完整目录。可查看候选项的路径，或重新连接新版服务后扫描。");
            return;
        }
        ListView folders = new ListView(this);
        String root = publicMode || session.allDouyinImages ? "/sdcard/" : "/sdcard/" + chatApp.cacheDirectory + "/";
        String detail = "扫描根目录\n" + root + "\n\n" + session.scanResults.size() + " 项，分布在 "
                + lines.size() + " 个目录。下列路径相对于根目录。";
        if (chatApp == ChatMediaSource.WECHAT && cacheMode)
            detail += "\n\n这些目录能定位本机副本。扫描结果中没有可核实的原始网址、发送人或聊天名称。";
        TextView heading = text(this, detail, 14, INK, false);
        pad(heading, 20, 8, 20, 12);
        folders.addHeaderView(heading, null, false);
        folders.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, lines) {
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                TextView row = recycled == null ? text(getContext(), "", 15, INK, false) : (TextView) recycled;
                pad(row, 20, 10, 20, 10);
                row.setText(getItem(position));
                return row;
            }
            @Override public boolean isEnabled(int position) { return false; }
            @Override public boolean areAllItemsEnabled() { return false; }
        });
        new AlertDialog.Builder(this).setTitle("命中目录").setView(folders).setPositiveButton("关闭", null).show();
    }

    private static List<String> directoryRows(List<Candidate> results) {
        Map<String, Integer> counts = new HashMap<>();
        for (Candidate item : results) {
            if (item.parentPath == null) return null;
            counts.merge(item.parentPath, 1, Integer::sum);
        }
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(counts.entrySet());
        sorted.sort(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()));
        List<String> rows = new ArrayList<>(sorted.size());
        for (Map.Entry<String, Integer> folder : sorted) {
            rows.add(folder.getValue() + " 项\n" + displayDirectory(folder.getKey()));
        }
        return rows;
    }

    private static String displayDirectory(String path) {
        if (path.isEmpty()) return ".（根目录）";
        StringBuilder display = new StringBuilder("./");
        for (int i = 0; i < path.length();) {
            int cp = path.codePointAt(i);
            i += Character.charCount(cp);
            int type = Character.getType(cp);
            if (cp == '\\') display.append("\\\\");
            else if (Character.isISOControl(cp) || type == Character.FORMAT || type == Character.LINE_SEPARATOR
                    || type == Character.PARAGRAPH_SEPARATOR) display.append("\\u{").append(Integer.toHexString(cp)).append('}');
            else display.appendCodePoint(cp);
        }
        return display.toString();
    }

    private void chooseReference() {
        new AlertDialog.Builder(this).setTitle("以当前可读结果为起点")
                .setMessage("记录后，去一个聊天播放动图，再回来比较有哪些文件新增或变动。已缓存的原件再次播放时可能没有变化。")
                .setPositiveButton("记录并打开" + chatApp.label, (d, w) -> session.recordReference(true))
                .setNeutralButton("只记录起点", (d, w) -> session.recordReference(false))
                .setNegativeButton("取消", null).show();
    }

    private void visitSourceApp() {
        Intent open = getPackageManager().getLaunchIntentForPackage(chatApp.packageName);
        if (open == null) { tell("已记录起点。请打开" + chatApp.label + "后返回并重新扫描。"); return; }
        try {
            session.returnFromApp = true;
            startActivity(open);
        } catch (RuntimeException unavailable) {
            session.returnFromApp = false;
            tell("已记录起点。请打开" + chatApp.label + "，再回来重新扫描。");
        }
    }

    private void editBatchSource() {
        EditText edit = new EditText(this);
        edit.setSingleLine();
        edit.setHint("联系人或群聊名称（选填）");
        edit.setText(session.chatSource);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("给本批收藏标注来源")
                .setMessage("填写你确认的聊天名称，点「收藏所选」时写入。")
                .setView(edit).setPositiveButton("确定", null).setNegativeButton("取消", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try { session.chatSource = ChatSources.clean(edit.getText().toString()); }
            catch (IOException invalid) { edit.setError(invalid.getMessage()); return; }
            render();
            dialog.dismiss();
        }));
        dialog.show();
    }

    private void addSourceControls(LinearLayout header) {
        localState = text(this, "", 14, MUTED, false);
        header.addView(localState);
        LinearLayout local = new LinearLayout(this);
        media = button(this, "本机共享图片", PURPLE, WHITE, v -> {
            if (LocalStickerFiles.hasMediaRead(this)) session.select(MEDIA);
            else requestImages();
        });
        folder = button(this, "选择文件夹", LILAC, PURPLE, v -> {
            if (session.tree != null && LocalStickerFiles.hasTreeRead(this, session.tree)) session.select(TREE);
            else pickFolder();
        });
        local.addView(media, new LinearLayout.LayoutParams(0, -2, 1));
        local.addView(folder, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(local, gap(this, -1, -2, 8));
        accessOptions = button(this, "", PAPER, PURPLE, v -> {
            if (partialImages()) requestImages();
            else startActivityForResult(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)), IMAGE_SETTINGS);
        });
        header.addView(accessOptions);
        folderActions = new LinearLayout(this);
        folderActions.addView(button(this, "更换文件夹", PAPER, PURPLE, v -> pickFolder()));
        folderActions.addView(button(this, "撤回授权", PAPER, PURPLE, v -> forgetFolder()));
        header.addView(folderActions);
        embeddedSetup = button(this, "启动内置 Shizuku 服务", LILAC, PURPLE,
                v -> startActivityForResult(new Intent(this, EmbeddedSetupActivity.class), EMBEDDED_SETUP));
        header.addView(embeddedSetup, gap(this, -1, -2, 6));
        embeddedSources = button(this, "选择公开媒体目录", PURPLE, WHITE, v -> choosePublicSource());
        header.addView(embeddedSources, -1, -2);
        showAdvanced = button(this, "已安装的外部 Shizuku", PAPER, PURPLE, v -> {
            session.expanded = !session.expanded;
            render();
        });
        header.addView(showAdvanced, -1, -2);
        advanced = new LinearLayout(this);
        advanced.setOrientation(LinearLayout.VERTICAL);
        header.addView(advanced);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(shape(this, LILAC, 16));
        pad(box, 14, 12, 14, 12);
        state = text(this, "", 15, INK, true);
        box.addView(state);
        TextView scope = text(this, "已配置 Shizuku 的设备可以查找以下来源。", 14, MUTED, false);
        box.addView(scope, gap(this, -1, -2, 6));
        LinearLayout controls = new LinearLayout(this);
        allow = button(this, "授权", PURPLE, WHITE, v -> session.authorize());
        manager = button(this, "打开已安装的管理器", WHITE, PURPLE, v -> openManager());
        controls.addView(allow);
        controls.addView(manager);
        box.addView(controls, gap(this, -1, -2, 8));
        advanced.addView(box, -1, -2);
        LinearLayout line = null;
        for (int i = 0; i < MEDIA; i++) {
            if (i == 0 || i == 3) {
                line = new LinearLayout(this);
                advanced.addView(line, gap(this, -1, -2, 5));
            }
            final int index = i;
            Button source = button(this, LABELS[i], WHITE, PURPLE, v -> {
                ChatMediaSource app = ChatMediaSource.forId(SOURCES[index]);
                if (app == null) session.select(index);
                else startActivity(forApp(this, app, false));
            });
            LinearLayout.LayoutParams chip = new LinearLayout.LayoutParams(0, -2, 1);
            if (i != 0 && i != 3) chip.leftMargin = dp(this, 5);
            line.addView(source, chip);
            choices.add(source);
        }
    }

    private void addFilters(LinearLayout header) {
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
    }

    private LinearLayout buildFooter() {
        footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setBackgroundColor(WHITE);
        pad(footer, 8, 2, 8, 4);
        outcome = text(this, "", 14, INK, true);
        outcome.setGravity(Gravity.CENTER);
        footer.addView(outcome);
        shareCollected = button(this, "分享刚收藏的原件", LILAC, PURPLE, v -> QuickSend.shareOriginals(this, session.lastCollected));
        collectedActions = new LinearLayout(this);
        collectedActions.addView(button(this, "转为 GIF", LILAC, PURPLE,
                v -> GifConvertActivity.open(this, session.lastCollected)), new LinearLayout.LayoutParams(0, -2, 1));
        collectedActions.addView(shareCollected, new LinearLayout.LayoutParams(0, -2, 2));
        footer.addView(collectedActions, -1, -2);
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
        if (cacheMode || publicMode) {
            boolean connected = session.readerAvailable();
            String status = session.connectionText;
            if (!session.ready && EmbeddedPublicProvider.isReady()) status = "已连接内置媒体服务";
            else if (!session.ready && !session.needsGrant && !hasExternalManager) status = "媒体服务未连接";
            readerStatus.setText(status);
            scanAction.setText(connected ? "重新扫描" : session.needsGrant ? "授权 Shizuku"
                    : hasExternalManager ? "启动 Shizuku" : "连接内置媒体服务");
            scanAction.setVisibility(connected || session.needsGrant || hasExternalManager || Build.VERSION.SDK_INT >= 30
                    ? View.VISIBLE : View.GONE);
            enable(scanAction, !session.collecting && !session.busy);
            enable(switchSource, !session.collecting && !session.recording);
            hitDirectories.setVisibility(session.scanResults.isEmpty() ? View.GONE : View.VISIBLE);
            if (session.scanOnConnect && hasWindowFocus() && (connected || session.needsGrant && !session.askedGrant)) {
                session.main.post(this::scanWhenConnected);
            }
        } else renderSourceControls();
        String label = session.source >= FIRST_PUBLIC ? PUBLIC[session.source - FIRST_PUBLIC].label
                : session.source >= 0 ? LABELS[session.source] : "";
        if ((publicMode || cacheMode) && session.source < 0 && "选择要查找的来源。".equals(session.note)) {
            result.setText(!session.readerAvailable() && !hasExternalManager && Build.VERSION.SDK_INT < 30
                    ? "可使用已授权的 Shizuku，或从手机相册导入原件。" : "");
        } else result.setText(publicMode || session.allDouyinImages || label.isEmpty() ? session.note : label + "  ·  " + session.note);
        if (comparison != null) {
            boolean hasReference = session.reference != null && session.reference.time > 0;
            String description = "首次不加筛选地扫完后，会在本机记下对比起点。";
            if (hasReference) {
                String when = DateUtils.formatDateTime(this, session.reference.time,
                        DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_TIME);
                description = "对比起点 " + when;
                if (!session.busy && session.token != null) description += " · 当前结果中新增或变动 " + session.changedCount + " 项";
            }
            if (!session.busy && session.token != null && !session.canRecord)
                description += "。要更新起点，请关闭筛选并完成一次未截断的扫描。";
            comparison.setText(description);
            changesOnly.setChecked(session.changesOnly);
            enable(changesOnly, hasReference && session.token != null && !session.busy && !session.collecting && !session.recording);
            enable(recordPoint, session.canRecord && !session.collecting && !session.recording && !session.busy);
            enable(tagBatch, !session.collecting);
            tagBatch.setText(session.chatSource.isEmpty() ? "标注所选表情的聊天来源" : "本批聊天来源 · " + session.chatSource);
        }
        renderSelection();
    }

    private void renderSourceControls() {
        String help = partialImages() ? "当前仅可查找系统允许查看的部分图片。"
                : "从手机相册或一个文件夹查找 GIF 原件。";
        if (session.tree != null) {
            String name = DocumentsContract.getTreeDocumentId(session.tree);
            int split = Math.max(name.lastIndexOf('/'), name.lastIndexOf(':'));
            if (split + 1 < name.length()) name = name.substring(split + 1);
            help += " 已授权文件夹：" + name + "。";
        }
        localState.setText(help + " 结果按文件更新时间排序，换页会保留选择。");
        folder.setText(session.tree == null ? "选择文件夹" : "已授权文件夹");
        folderActions.setVisibility(session.tree == null ? View.GONE : View.VISIBLE);
        for (int i = 0; i < folderActions.getChildCount(); i++) enable(folderActions.getChildAt(i), !session.collecting);
        enable(media, !session.collecting);
        enable(folder, !session.collecting);
        accessOptions.setText(partialImages() ? "调整可见图片" : "打开图片权限设置");
        accessOptions.setVisibility(partialImages() || session.mediaDenied && !LocalStickerFiles.hasMediaRead(this)
                ? View.VISIBLE : View.GONE);
        enable(accessOptions, !session.collecting);
        boolean publicReady = session.readerAvailable();
        embeddedSetup.setVisibility(Build.VERSION.SDK_INT >= 30 && !session.ready && !session.needsGrant
                ? View.VISIBLE : View.GONE);
        embeddedSetup.setText(EmbeddedPublicProvider.isReady() ? "管理内置媒体服务" : "启动内置媒体服务");
        enable(embeddedSetup, !session.collecting);
        embeddedSources.setVisibility(publicReady ? View.VISIBLE : View.GONE);
        enable(embeddedSources, !session.collecting);
        boolean external = hasExternalManager || session.ready || session.needsGrant;
        showAdvanced.setVisibility(external ? View.VISIBLE : View.GONE);
        advanced.setVisibility(external && (session.expanded || session.needsGrant) ? View.VISIBLE : View.GONE);
        showAdvanced.setText(session.expanded ? "收起外部来源" : "已安装的外部 Shizuku");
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
    }

    private void renderSelection() {
        animated.setChecked(session.animatedOnly);
        time.setText(TIMES[session.timeRange]);
        enable(animated, !session.collecting);
        enable(time, !session.collecting);
        footer.setVisibility(session.candidates.isEmpty() && session.batchNote.isEmpty() ? View.GONE : View.VISIBLE);
        outcome.setText(session.batchNote);
        int shareCount = session.lastCollected.size();
        shareCollected.setText(shareCount > 1 ? "分享这批原件（" + shareCount + "）" : "分享刚收藏的原件");
        collectedActions.setVisibility(shareCount > 0 && !session.collecting ? View.VISIBLE : View.GONE);
        outcome.setVisibility(session.batchNote.isEmpty() ? View.GONE : View.VISIBLE);
        int pageCount = session.pageCount();
        position.setText("第 " + (pageCount == 0 ? 0 : session.page + 1) + " / " + pageCount
                + " 页 · 已选 " + session.selected.size() + " 项");
        enable(previous, !session.collecting && session.page > 0);
        enable(next, !session.collecting && session.page + 1 < pageCount);
        boolean canSelect = session.canUseSource() && !session.collecting && !session.busy && session.token != null;
        enable(selectPage, canSelect && session.pageHasUnselected());
        enable(clear, !session.collecting && !session.selected.isEmpty());
        enable(collect, canSelect && !session.selected.isEmpty());
        rows.notifyDataSetChanged();
    }

    private void openManager() {
        Intent intent = getPackageManager().getLaunchIntentForPackage(MANAGER);
        if (intent == null) {
            tell("当前设备没有可打开的外部管理器。");
            return;
        }
        try { startActivity(intent); }
        catch (android.content.ActivityNotFoundException e) { tell("请打开 Shizuku 管理器并启动服务，再返回这里。"); }
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && (cacheMode || publicMode)) scanWhenConnected();
    }

    private void scanWhenConnected() {
        if (session == null || session.owner != this || !hasWindowFocus() || !session.scanOnConnect
                || session.collecting || session.busy || isFinishing() || isDestroyed()) return;
        if (session.readerAvailable()) {
            session.scanOnConnect = false;
            session.askedGrant = false;
            session.select(publicMode ? FIRST_PUBLIC + chatApp.originals.ordinal()
                    : java.util.Arrays.asList(SOURCES).indexOf(chatApp.id));
        } else if (session.needsGrant && !session.askedGrant) {
            session.askedGrant = true;
            session.authorize();
        }
    }

    private void choosePublicSource() {
        if (session.collecting || !session.readerAvailable()) return;
        String[] labels = new String[PUBLIC.length];
        for (int i = 0; i < PUBLIC.length; i++) labels[i] = PUBLIC[i].label;
        new AlertDialog.Builder(this).setTitle("选择公开媒体目录")
                .setItems(labels, (dialog, which) -> {
                    ChatMediaSource app = ChatMediaSource.forOriginals(PUBLIC[which].id);
                    if (app == null) session.select(FIRST_PUBLIC + which);
                    else startActivity(forApp(this, app, true));
                })
                .setNegativeButton("取消", null).show();
    }

    private void openEmbeddedSetup() {
        startActivityForResult(new Intent(this, EmbeddedSetupActivity.class)
                .putExtra(EmbeddedSetupActivity.RETURN_ON_CONNECT, true), EMBEDDED_SETUP);
    }

    private void tell(String value) { Toast.makeText(this, value, Toast.LENGTH_LONG).show(); }

    private boolean partialImages() {
        return Build.VERSION.SDK_INT >= 34 && checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)
                != PackageManager.PERMISSION_GRANTED && checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestImages() {
        if (session.collecting) return;
        String[] permissions;
        if (Build.VERSION.SDK_INT >= 34) permissions = new String[]{Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED};
        else if (Build.VERSION.SDK_INT >= 33) permissions = new String[]{Manifest.permission.READ_MEDIA_IMAGES};
        else permissions = new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
        requestPermissions(permissions, IMAGE_PERMISSION);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code != IMAGE_PERMISSION) return;
        session.mediaDenied = !LocalStickerFiles.hasMediaRead(this);
        if (!session.mediaDenied) session.select(MEDIA);
        else {
            tell("未获得图片读取授权。也可以选择一个保存了 GIF 的文件夹。");
            session.refresh();
        }
    }

    private void pickFolder() {
        if (session.collecting) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        if (session.tree != null) intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, session.tree);
        try { startActivityForResult(intent, PICK_TREE); }
        catch (android.content.ActivityNotFoundException e) { tell("系统未提供文件夹选择器。"); }
    }

    @Override protected void onActivityResult(int request, int code, Intent data) {
        super.onActivityResult(request, code, data);
        if (request == CONNECT_MANAGER) {
            session.scanOnConnect = code == RESULT_OK;
            session.refresh();
            return;
        }
        if (request == EMBEDDED_SETUP) {
            leftMediaView = false;
            if (cacheMode || publicMode) {
                session.scanOnConnect = code == RESULT_OK;
                session.refresh();
            } else if (code == RESULT_OK) choosePublicSource();
            return;
        }
        if (request == IMAGE_SETTINGS) {
            leftMediaView = false;
            if (!session.collecting && LocalStickerFiles.hasMediaRead(this)) session.select(MEDIA);
            return;
        }
        if (request == PICK_TREE) leftMediaView = false;
        if (request != PICK_TREE || code != RESULT_OK || data == null || session.collecting) return;
        Uri nextFolder = data.getData();
        if (nextFolder == null || !DocumentsContract.isTreeUri(nextFolder)) return;
        try {
            getContentResolver().takePersistableUriPermission(nextFolder, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException e) {
            tell("该提供方未授予持久读取权限。请重新选择保存 GIF 的文件夹。");
            return;
        }
        if (!LocalStickerFiles.hasTreeRead(this, nextFolder)) {
            release(nextFolder);
            tell("请选择可共享的图片文件夹，例如 Pictures 或下载目录中的子文件夹。");
            return;
        }
        Uri old = session.tree;
        session.storeTree(nextFolder);
        if (old != null && !old.equals(nextFolder)) release(old);
        session.select(TREE);
    }

    private void release(Uri folderUri) {
        try { getContentResolver().releasePersistableUriPermission(folderUri, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
        catch (SecurityException ignored) { /* The system may already have revoked it. */ }
    }

    private void forgetFolder() {
        if (session.collecting || session.tree == null) return;
        Uri old = session.tree;
        release(old);
        session.storeTree(null);
        session.refresh();
        tell("已撤回文件夹的读取授权。");
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        hasExternalManager = getPackageManager().getLaunchIntentForPackage(MANAGER) != null;
        if (session.returnFromApp) {
            session.returnFromApp = false;
            session.scanOnConnect = true;
        }
        session.refresh();
        if (leftMediaView && session.source == MEDIA && !session.collecting) session.select(MEDIA);
        leftMediaView = false;
    }

    @Override protected void onPause() { resumed = false; super.onPause(); }

    @Override protected void onStop() {
        super.onStop();
        // Settings can change a partial photo grant while this screen is in the background.
        leftMediaView = session.source == MEDIA && !isChangingConfigurations();
    }

    @Override public Object onRetainNonConfigurationInstance() { return session; }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("row", list.getFirstVisiblePosition());
        out.putBoolean("moving", session.animatedOnly);
        out.putBoolean("returnFromApp", session.returnFromApp);
        out.putBoolean("changesOnly", session.changesOnly);
        out.putString("chatSource", session.chatSource);
        out.putInt("range", session.timeRange);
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
        final String id, name, path, originalMime;
        final long size, nativeLength, modified;
        String revision, parentPath, annotated = "";
        boolean changed, animated;
        boolean saved;
        String failure;
        Candidate(String id, String name, String path, long size, long modified, String originalMime, long nativeLength) {
            this.id = id; this.name = name; this.path = path; this.size = size; this.modified = modified;
            this.originalMime = originalMime;
            this.nativeLength = nativeLength;
        }

        ParcelFileDescriptor open(Context context, IStickerFiles remote, String token) throws android.os.RemoteException, IOException {
            if (nativeLength == size) return originalMime == null ? remote.openGif(token, id) : remote.openOriginal(token, id);

            File temp = File.createTempFile("native-apng-", ".tmp", context.getCacheDir());
            ParcelFileDescriptor reader = null;
            boolean linked = true;
            try {
                try (ParcelFileDescriptor writer = ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_WRITE)) {
                    reader = ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY);
                    Files.delete(temp.toPath());
                    linked = false;
                    if (!remote.copyOriginalTo(token, id, writer) || reader.getStatSize() != nativeLength) {
                        throw new IOException("未能完整读取 PNG 原件，请重新扫描。");
                    }
                }
                if (Os.lseek(reader.getFileDescriptor(), 0, OsConstants.SEEK_SET) != 0) throw new IOException("无法定位 APNG 原件。");
                ParcelFileDescriptor result = reader;
                reader = null;
                return result;
            } catch (ErrnoException e) {
                throw new IOException("无法定位 APNG 原件。", e);
            } finally {
                try {
                    if (reader != null) reader.close();
                } finally {
                    if (linked) Files.deleteIfExists(temp.toPath());
                }
            }
        }

        static long originalLength(long size, String mime, long[] nativeLengths, int i) throws IOException {
            if (nativeLengths == null) return size;
            long length = nativeLengths[i];
            if (length <= 0 || length > size || size > LocalGifInput.MAX_BYTES || length < size && !"image/png".equals(mime)) {
                throw new IOException("读取服务返回了无效的原图大小，请重新扫描。");
            }
            return length;
        }
    }

    // The Binder and its opaque candidate IDs survive rotation together.
    private static final class Session {
        final ChatMediaSource chatApp;
        final Context context;
        final boolean publicMode;
        final boolean cacheMode;
        final boolean allDouyinImages;
        final boolean douyinImages;
        final ChatScanHistory history;
        ChatScanHistory.Reference reference;
        final List<Candidate> scanResults = new ArrayList<>();
        boolean changesOnly, recording, canRecord, returnFromApp;
        int changedCount;
        String chatSource = "";
        final Handler main = new Handler(Looper.getMainLooper());
        final ExecutorService io = Executors.newSingleThreadExecutor();
        final ExecutorService cancellations = Executors.newSingleThreadExecutor();
        final List<Candidate> candidates = new ArrayList<>();
        final LinkedHashSet<Candidate> selected = new LinkedHashSet<>();
        final Shizuku.UserServiceArgs args;
        final Shizuku.OnBinderReceivedListener received = this::refresh;
        final Runnable embeddedChanged = this::refresh;
        final Shizuku.OnBinderDeadListener died = this::binderDied;
        final Shizuku.OnRequestPermissionResultListener permission = (code, grant) -> {
            if (code != AUTH) return;
            askedGrant = false;
            if (grant != PackageManager.PERMISSION_GRANTED) {
                scanOnConnect = false;
                note = "授权未开启。可再次授权，或在 Shizuku 的应用管理中开启「表情口袋」。";
            }
            refresh();
        };
        ShizukuImportActivity owner;
        IStickerFiles files;
        final List<StickerStore.Item> lastCollected = new ArrayList<>();
        ServiceConnection connection;
        String token;
        String connectionText = "", note = "选择要查找的来源。";
        String batchNote = "";
        boolean ready, needsGrant, busy, disposed;
        boolean animatedOnly, collecting, expanded, mediaDenied;
        boolean scanOnConnect, askedGrant;
        Uri tree;
        int source = -1, page, timeRange;
        volatile int generation;

        Session(Context context, ChatMediaSource chatApp, boolean publicMode, boolean cacheMode) {
            this.context = context;
            this.chatApp = chatApp;
            this.publicMode = publicMode;
            this.cacheMode = cacheMode;
            allDouyinImages = cacheMode && chatApp == ChatMediaSource.DOUYIN;
            douyinImages = (cacheMode || publicMode) && chatApp == ChatMediaSource.DOUYIN;
            history = publicMode || cacheMode ? new ChatScanHistory(context, chatApp, publicMode) : null;
            String savedTree = history != null ? null
                    : context.getSharedPreferences(FOLDER_PREF, MODE_PRIVATE).getString("uri", null);
            if (savedTree != null) {
                Uri restored = Uri.parse(savedTree);
                if (DocumentsContract.isTreeUri(restored) && LocalStickerFiles.hasTreeRead(context, restored)) tree = restored;
            }
            args = new Shizuku.UserServiceArgs(new ComponentName(context, StickerFilesService.class))
                    .daemon(false).tag("gif-" + java.util.UUID.randomUUID()).processNameSuffix("gif_reader").version(7);
            Shizuku.addBinderDeadListener(died);
            Shizuku.addRequestPermissionResultListener(permission);
            Shizuku.addBinderReceivedListenerSticky(received);
            EmbeddedPublicProvider.addListener(embeddedChanged);
        }

        void paint() { if (!disposed && owner != null) owner.render(); }

        private void binderDied() {
            if (disposed) return;
            if (connection != null) resetConnection();
            refresh();
        }

        void storeTree(Uri uri) {
            tree = uri;
            context.getSharedPreferences(FOLDER_PREF, MODE_PRIVATE).edit()
                    .putString("uri", uri == null ? null : uri.toString()).apply();
        }

        boolean readerAvailable() { return ready || EmbeddedPublicProvider.isReady(); }

        boolean canUseSource() { return source >= 0 && files != null && files.asBinder().isBinderAlive(); }

        private void refreshExternal() {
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
            if (previous && !ready && connection != null) resetConnection();
        }

        void refresh() {
            if (disposed) return;
            refreshExternal();
            if (source >= 0 && connection == null && (cacheMode || source >= FIRST_PUBLIC) && (!EmbeddedPublicProvider.isReady()
                    || files == null || !files.asBinder().isBinderAlive())) {
                resetConnection();
                note = "内置服务已停止，可重新启动后再查找。";
            }
            if (tree != null && !LocalStickerFiles.hasTreeRead(context, tree)) storeTree(null);
            if ((source == MEDIA && !LocalStickerFiles.hasMediaRead(context)) || (source == TREE && tree == null)) {
                expireScan();
                files = null;
                source = -1;
                note = "读取授权已撤回，请重新选择来源。";
            }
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
            boolean local = index == MEDIA || index == TREE;
            if (local || !ready && (cacheMode || index >= FIRST_PUBLIC)) {
                IStickerFiles next;
                if (index == MEDIA && !LocalStickerFiles.hasMediaRead(context) || index == TREE && tree == null) return;
                if (!local) {
                    next = EmbeddedPublicProvider.getService();
                    if (next == null) { refresh(); return; }
                } else {
                    next = new LocalStickerFiles(context, index == TREE ? tree : null);
                }
                if (connection != null) resetConnection();
                else expireScan();
                files = next;
                source = index;
                scan();
                return;
            }
            if (!ready) return;
            expireScan();
            if (connection == null) files = null;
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
            if (source >= 0 && canUseSource()) select(source);
            else paint();
        }

        void showChanges(boolean checked) {
            if (collecting || busy || recording) return;
            changesOnly = checked;
            selected.clear();
            if (checked && timeRange != 0 && source >= 0) {
                timeRange = 0;
                select(source);
                return;
            }
            applyComparison();
            paint();
        }

        private void applyComparison() {
            changedCount = 0;
            candidates.clear();
            for (Candidate c : scanResults) {
                c.changed = reference != null && reference.time > 0 && c.revision != null && !reference.revisions.contains(c.revision);
                if (c.changed) changedCount++;
                if (!changesOnly || c.changed) candidates.add(c);
            }
            candidates.sort(Comparator.comparing((Candidate c) -> !c.changed)
                    .thenComparing(Comparator.comparingLong((Candidate c) -> c.modified).reversed())
                    .thenComparing(c -> c.path));
            page = 0;
        }

        private static Set<String> revisions(List<Candidate> results) {
            Set<String> keys = new HashSet<>();
            for (Candidate c : results) if (c.revision != null) keys.add(c.revision);
            return keys;
        }

        void recordReference(boolean openSourceApp) {
            if (history == null || !canRecord || busy || collecting || recording) return;
            recording = true;
            Set<String> keys = revisions(scanResults);
            int version = generation;
            paint();
            io.execute(() -> {
                try {
                    ChatScanHistory.Reference saved = history.record(keys, false);
                    main.post(() -> {
                        recording = false;
                        if (version != generation || disposed) return;
                        reference = saved;
                        changesOnly = openSourceApp;
                        selected.clear();
                        applyComparison();
                        paint();
                        if (openSourceApp && owner != null && owner.resumed && !owner.isFinishing()) owner.visitSourceApp();
                        else if (owner != null) owner.tell("已记录当前可读结果。");
                    });
                } catch (RuntimeException failed) {
                    main.post(() -> { recording = false; if (version == generation && owner != null) owner.tell("无法保存对比起点。"); paint(); });
                }
            });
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
            if (collecting || !canUseSource() || item == null || item.saved || !candidates.contains(item)) return;
            if (!selected.remove(item)) selected.add(item);
            paint();
        }

        void selectPage() {
            if (collecting || !canUseSource()) return;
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
            String scope = allDouyinImages ? ChatMediaSource.DOUYIN_ALL : cacheMode ? chatApp.cacheId
                    : source >= FIRST_PUBLIC ? PUBLIC[source - FIRST_PUBLIC].id : SOURCES[source];
            boolean appResults = history != null;
            boolean moving = animatedOnly;
            long cutoff = timeRange == 0 ? 0 : System.currentTimeMillis() - WINDOWS_MS[timeRange];
            busy = true;
            note = allDouyinImages ? "正在扫描抖音缓存和公开图片…" : publicMode ? "正在扫描" + chatApp.label + "的公开图片…" : cacheMode
                    ? "正在查找" + chatApp.label + "缓存中的 GIF、动态 WebP 和 APNG…" : "正在查找原生 GIF…";
            paint();
            io.execute(() -> {
                if (version != generation) return;
                String key = null;
                try {
                    key = remote.startFilteredScan(scope, moving, cutoff);
                    if (key == null || key.isEmpty()) throw new IOException("这个来源暂时无法读取。");
                    final String active = key;
                    if (version != generation) {
                        closeKey(remote, active);
                        return;
                    }
                    main.post(() -> {
                        if (version == generation) token = active;
                        else if (!disposed) cancellations.execute(() -> closeKey(remote, active));
                    });
                    List<Candidate> found = new ArrayList<>();
                    Map<String, Integer> formatCounts = new HashMap<>();
                    long lastUpdate = 0;
                    while (version == generation) {
                        Bundle page = remote.nextPage(active);
                        if (page == null) throw new IOException("读取服务没有返回结果。");
                        List<String> ids = page.getStringArrayList("ids"), names = page.getStringArrayList("names");
                        List<String> paths = page.getStringArrayList("relativePaths");
                        List<String> parents = appResults ? page.getStringArrayList("parentPaths") : null;
                        List<String> mimes = appResults ? page.getStringArrayList("mimeTypes") : null;
                        List<String> keys = appResults ? page.getStringArrayList("pathKeys") : null;
                        long[] sizes = page.getLongArray("sizes"), modified = page.getLongArray("modified");
                        long[] nativeLengths = cacheMode || douyinImages ? page.getLongArray("nativeLengths") : null;
                        boolean[] animations = douyinImages ? page.getBooleanArray("animated") : null;
                        if (ids == null || names == null || paths == null || sizes == null || modified == null
                                || ids.size() != names.size() || ids.size() != paths.size()
                                || ids.size() != sizes.length || ids.size() != modified.length
                                || parents != null && parents.size() != ids.size()
                                || nativeLengths != null && nativeLengths.length != ids.size()
                                || douyinImages && (animations == null || animations.length != ids.size())
                                || appResults && (mimes == null || mimes.size() != ids.size()
                                || keys == null || keys.size() != ids.size())) {
                            throw new IOException("读取服务返回的数据不完整，请返回后重新查找。");
                        }
                        for (int i = 0; i < ids.size(); i++) {
                            String mime = appResults ? mimes.get(i) : null;
                            OriginalImage.Search mode = douyinImages ? OriginalImage.Search.ALL_DOUYIN_IMAGES
                                    : publicMode ? OriginalImage.Search.PUBLIC_ORIGINALS : OriginalImage.Search.CACHED_ANIMATIONS;
                            if (appResults && !mode.accepts(mime, false)) {
                                throw new IOException("读取服务返回了无法识别的原图格式。");
                            }
                            long length = Candidate.originalLength(sizes[i], mime, nativeLengths, i);
                            Candidate candidate = new Candidate(ids.get(i), names.get(i), paths.get(i), sizes[i], modified[i], mime, length);
                            if (parents != null) candidate.parentPath = parents.get(i);
                            if (animations != null) candidate.animated = animations[i];
                            if (appResults) {
                                String fingerprint = keys.get(i);
                                if (fingerprint == null || !fingerprint.matches("[0-9a-f]{64}"))
                                    throw new IOException("读取服务返回了无效的文件标识，请重新连接。");
                                candidate.revision = fingerprint;
                                formatCounts.merge(mime, 1, Integer::sum);
                            }
                            found.add(candidate);
                        }
                        boolean done = page.getBoolean("done");
                        String status = page.getString("status", "");
                        int examined = page.getInt("examined");
                        if (done) {
                            found.sort(Comparator.comparingLong((Candidate c) -> c.modified).reversed().thenComparing(c -> c.path));
                            boolean complete = appResults && !moving && cutoff == 0 && page.getBoolean("snapshotComplete", false);
                            ChatScanHistory.Reference base = appResults ? history.read() : null;
                            boolean referenceWriteFailed = false;
                            if (appResults && complete && base.time == 0 && version == generation) {
                                try { base = history.record(revisions(found), true); }
                                catch (IllegalStateException full) { referenceWriteFailed = true; }
                            }
                            final boolean saveFailed = referenceWriteFailed;
                            final ChatScanHistory.Reference used = base;
                            if (appResults) {
                                Map<String, ?> links = history.links();
                                for (Candidate c : found) {
                                    Object id = links.get(c.revision);
                                    if (id instanceof String) {
                                        StickerStore.Item saved = StickerStore.findById(context, (String) id);
                                        if (saved != null) c.annotated = TextUtils.join("、", saved.chatSources);
                                    }
                                }
                            }
                            String formats = appResults ? formatSummary(formatCounts, cacheMode && !allDouyinImages) : "";
                            main.post(() -> {
                                if (version != generation) return;
                                if (appResults) {
                                    reference = used;
                                    canRecord = complete;
                                    scanResults.addAll(found);
                                    if (reference.time == 0) changesOnly = false;
                                    applyComparison();
                                } else candidates.addAll(found);
                                busy = false;
                                if (douyinImages) {
                                    int motions = 0;
                                    for (Candidate item : found) if (item.animated) motions++;
                                    int containers = formatCounts.getOrDefault(OriginalImage.HEIF, 0)
                                            + formatCounts.getOrDefault(OriginalImage.AVIF, 0);
                                    note = "找到 " + found.size() + " 张 · 静态 " + (found.size() - motions - containers)
                                            + " · 动图 " + motions + (containers == 0 ? "" : " · HEIF/AVIF 原图 " + containers)
                                            + "\n" + formats + "。已检查 " + examined + " 项。 " + status;
                                } else if (publicMode) {
                                    String count = found.isEmpty() ? "没有找到符合条件的" + chatApp.label + "公开图片。"
                                            : "找到 " + found.size() + " 张候选图片。";
                                    note = count + (found.isEmpty() ? "" : "\n" + formats + "\n") + "已检查 " + examined + " 项。 " + status;
                                    if (found.isEmpty()) note += moving || cutoff > 0
                                            ? " 可关闭筛选或选择时间不限后再查。"
                                            : " 可从" + chatApp.label + "将原件保存到公开相册后重扫，或通过系统分享给表情口袋。";
                                } else if (cacheMode) {
                                    note = formats + "。已检查 " + examined + " 项。 " + status;
                                } else {
                                    String count = candidates.isEmpty() ? "当前条件下没有找到 GIF，" : "已找到 " + candidates.size() + " 个，";
                                    note = count + "已检查 " + examined + " 个文件。 " + status;
                                }
                                if (saveFailed) note += " 本机未能保存对比起点，可稍后点「设置对比起点」重试。";
                                paint();
                            });
                            return;
                        }
                        long now = SystemClock.elapsedRealtime();
                        if (now - lastUpdate >= 250) {
                            lastUpdate = now;
                            int count = found.size();
                            String progress = cacheMode && !allDouyinImages ? "已检查 " + examined + " 项，" + (count == 0
                                    ? "正在核对 GIF、动态 WebP 和 APNG…" : "正在整理结果…\n" + formatSummary(formatCounts, true))
                                    : "正在查找，已找到 " + count + (appResults ? " 张候选图片" : " 个 GIF") + "，已检查 " + examined + " 项…";
                            main.post(() -> {
                                if (version != generation) return;
                                note = progress;
                                paint();
                            });
                        }
                    }
                    closeKey(remote, active);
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

        private static String formatSummary(Map<String, Integer> counts, boolean cacheMode) {
            int gif = counts.getOrDefault("image/gif", 0), webp = counts.getOrDefault("image/webp", 0);
            int png = counts.getOrDefault("image/png", 0);
            if (cacheMode) return "GIF " + gif + " · 动态 WebP " + webp + " · APNG " + png;
            String summary = "JPEG " + counts.getOrDefault("image/jpeg", 0) + " · PNG " + png + " · WebP " + webp + " · GIF " + gif;
            for (String type : new String[]{OriginalImage.HEIF, OriginalImage.AVIF, OriginalImage.BMP}) {
                if (counts.containsKey(type)) summary += " · " + StickerStore.formatName(type) + " " + counts.get(type);
            }
            return summary;
        }

        void collectSelected() {
            if (collecting || selected.isEmpty()) return;
            refresh();
            if (!canUseSource() || busy || token == null || files == null || selected.isEmpty()) return;
            List<Candidate> batch = new ArrayList<>(selected);
            String key = token;
            String label = chatSource;
            int version = generation;
            IStickerFiles remote = files;
            collecting = true;
            lastCollected.clear();
            batchNote = "正在收藏 0 / " + batch.size();
            paint();
            io.execute(() -> {
                int added = 0, duplicates = 0, processed = 0;
                long lastUpdate = SystemClock.elapsedRealtime();
                Map<Candidate, String> errors = new HashMap<>();
                Map<String, String> links = new HashMap<>();
                Map<Candidate, String> annotations = new HashMap<>();
                Map<String, StickerStore.Item> shareable = new java.util.LinkedHashMap<>();
                for (Candidate item : batch) {
                    try {
                        if (!remote.asBinder().isBinderAlive()) throw new IOException("读取服务已断开。");
                        ParcelFileDescriptor fd = item.open(context, remote, key);
                        if (fd == null) throw new IOException("原件已移动或读取被拒绝。");
                        StickerStore.Item stored;
                        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(fd)) {
                            stored = item.originalMime == null || "image/gif".equals(item.originalMime)
                                    ? StickerStore.addGif(context, input, item.name, label) : StickerStore.add(context, input, item.name, label);
                        }
                        if (item.revision != null) links.put(item.revision, stored.id);
                        shareable.put(stored.id, stored);
                        annotations.put(item, TextUtils.join("、", stored.chatSources));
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
                if (history != null && !links.isEmpty()) history.link(links);
                main.post(() -> {
                    collecting = false;
                    if (disposed) return;
                    if (version == generation) {
                        lastCollected.addAll(shareable.values());
                        for (Candidate item : batch) {
                            item.failure = errors.get(item);
                            item.saved = item.failure == null;
                            if (item.saved) { selected.remove(item); item.annotated = annotations.get(item); }
                        }
                        if (errors.isEmpty()) chatSource = "";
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
            if (old != null && previous != null) {
                // A document provider may block inside nextPage. Let closeScan signal cancellation
                // independently, but finish an already confirmed import before closing its session.
                ExecutorService closer = busy && previous instanceof LocalStickerFiles ? cancellations : io;
                closer.execute(() -> closeKey(previous, old));
            }
            token = null;
            candidates.clear();
            scanResults.clear();
            canRecord = false;
            changedCount = 0;
            selected.clear();
            page = 0;
            batchNote = "";
            lastCollected.clear();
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
            EmbeddedPublicProvider.removeListener(embeddedChanged);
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
            cancellations.shutdown();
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
            final TextView title, details, previewState;
            final CheckBox choose;
            Candidate item;
            Future<?> pending;
            int binding;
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
                previewState = text(c, "", 12, MUTED, false);
                title.setMaxLines(2); title.setEllipsize(TextUtils.TruncateAt.END);
                details.setMaxLines(4); details.setEllipsize(TextUtils.TruncateAt.END);
                info.addView(title);
                info.addView(previewState);
                info.addView(details, gap(c, -1, -2, 3));
                addView(info, new LayoutParams(0, -2, 1));
            }
            void bind(Candidate candidate) {
                title.setText((candidate.changed ? "新增或变动 · " : "") + candidate.name);
                String updated = candidate.modified > 0
                        ? "文件更新 " + DateUtils.formatDateTime(getContext(), candidate.modified,
                                DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_ABBREV_MONTH) + "  ·  "
                        : "";
                String status = candidate.saved ? "已收藏 · " : candidate.failure == null ? "" : "失败 · " + candidate.failure + "\n";
                String size = candidate.nativeLength < 0 ? "大小未知" : Formatter.formatShortFileSize(getContext(), candidate.nativeLength);
                String format = "";
                if (candidate.originalMime != null) {
                    boolean animatedPng = session.douyinImages ? candidate.animated : session.cacheMode;
                    String label = animatedPng && "image/png".equals(candidate.originalMime)
                            ? "APNG" : StickerStore.formatName(candidate.originalMime);
                    if (session.douyinImages && !OriginalImage.isHeifFamily(candidate.originalMime))
                        label += candidate.animated ? " 动图" : " 静态";
                    format = label + " · ";
                }
                String source = session.history == null ? "" : candidate.annotated.isEmpty() ? "聊天来源未提供\n" : "手动标注 · " + candidate.annotated + "\n";
                details.setText(status + format + updated + size + "\n" + source + candidate.path);
                choose.setChecked(session.selected.contains(candidate));
                choose.setEnabled(session.canUseSource() && !session.collecting && !candidate.saved);
                setClickable(choose.isEnabled());
                if (candidate == item) {
                    setPreviewState(candidate, previewState.getText().toString());
                    return;
                }
                item = candidate;
                int currentBinding = ++binding;
                if (pending != null) pending.cancel(true);
                String token = session.token;
                IStickerFiles remote = session.files;
                String key = token + "/" + candidate.id;
                Bitmap cached = cache.get(key);
                cover.setImageBitmap(cached);
                boolean bounded = candidate.nativeLength < candidate.size;
                setPreviewState(candidate, bounded && cached != null ? "原图可读取" : "");
                if (cached != null) return;
                if (token == null || remote == null) {
                    if (bounded) setPreviewState(candidate, "原图读取失败，可重新扫描");
                    return;
                }
                pending = thumbnails.submit(() -> {
                    Bitmap decoded = null;
                    try (ParcelFileDescriptor fd = candidate.open(session.context, remote, token)) {
                        if (fd != null) {
                            BitmapFactory.Options opts = new BitmapFactory.Options();
                            opts.inJustDecodeBounds = true;
                            BitmapFactory.decodeFileDescriptor(fd.getFileDescriptor(), null, opts);
                            opts.inJustDecodeBounds = false;
                            opts.inSampleSize = 1;
                            while (Math.max(opts.outWidth, opts.outHeight) / opts.inSampleSize > 180) opts.inSampleSize *= 2;
                            if (bounded) Os.lseek(fd.getFileDescriptor(), 0, OsConstants.SEEK_SET);
                            decoded = BitmapFactory.decodeFileDescriptor(fd.getFileDescriptor(), null, opts);
                        }
                    } catch (Exception | OutOfMemoryError ignored) { }
                    if (Thread.currentThread().isInterrupted()) return;
                    final Bitmap result = decoded;
                    runOnUiThread(() -> {
                        if (closed || !token.equals(session.token) || item != candidate || currentBinding != binding) return;
                        if (result != null) cache.put(key, result);
                        cover.setImageBitmap(result);
                        if (bounded) setPreviewState(candidate, result == null ? "原图读取失败，可重新扫描" : "原图可读取");
                    });
                });
            }

            private void setPreviewState(Candidate candidate, String state) {
                previewState.setText(state);
                previewState.setVisibility(state.isEmpty() ? View.GONE : View.VISIBLE);
                String description = (candidate.saved ? "已收藏 " : "选择 ") + candidate.name;
                choose.setContentDescription(state.isEmpty() ? description : description + "，" + state);
            }
        }
    }
}
