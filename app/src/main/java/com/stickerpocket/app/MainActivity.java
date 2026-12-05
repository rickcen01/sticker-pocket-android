package com.stickerpocket.app;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityManager;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import rikka.shizuku.Shizuku;
import static com.stickerpocket.app.PocketUi.*;

public class MainActivity extends Activity {
    private static final int PICK_GIF = 41, PICK_IMAGE = 42, EXPORT = 43, CONFIRM_HEARTS = 44;
    private static final ExecutorService FILES = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ContentObserver observer = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { refresh(); }
    };
    private final List<StickerStore.Item> all = new ArrayList<>();
    private String filter = "", exportId, sourceFilter;
    private int refreshVersion;
    private LibraryRows rows;
    private LinearLayout chips;
    TextView count;
    private Button serviceButton, connectReader;
    private TextView shizukuState;
    private final Shizuku.OnBinderReceivedListener shizukuConnected = this::showShizukuState;
    private final Shizuku.OnBinderDeadListener shizukuDisconnected = this::showShizukuState;
    private final Runnable embeddedChanged = this::showShizukuState;
    private ListView library;
    private final StickerSelection selection = new StickerSelection();
    private boolean selecting;
    private LinearLayout batchBar;
    private Button batchSend, batchConvert;
    private Runnable removeBatchBack;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null) {
            filter = saved.getString("filter", "");
            exportId = saved.getString("exportId");
            sourceFilter = saved.getString("sourceFilter");
            selecting = saved.getBoolean("selecting");
            selection.restore(saved.getStringArrayList("selectedOriginals"));
        }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(PAPER);
        insets(this, root);
        root.addView(toolbar());
        library = new ListView(this);
        library.setDivider(null);
        library.setSelector(android.R.color.transparent);
        library.setVerticalScrollBarEnabled(false);
        library.setItemsCanFocus(true);
        library.setClipToPadding(false);
        library.setPadding(0, 0, 0, dp(this, 16));
        library.addHeaderView(header(), null, false);
        rows = new LibraryRows(this);
        library.setAdapter(rows);
        root.addView(library, new LinearLayout.LayoutParams(-1, 0, 1));
        batchBar = new LinearLayout(this);
        pad(batchBar, 14, 4, 14, 6);
        batchBar.addView(button(this, "取消", PAPER, PURPLE, v -> endSelection()));
        batchConvert = button(this, "转为 GIF", LILAC, PURPLE, v -> GifConvertActivity.open(this, selection.items()));
        batchBar.addView(batchConvert, new LinearLayout.LayoutParams(0, -2, 1));
        batchSend = button(this, "", PURPLE, WHITE, v -> QuickSend.shareOriginals(this, selection.items()));
        batchBar.addView(batchSend, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(batchBar, -1, -2);
        renderSelection();
        setContentView(root);
        if (saved == null) consume(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        consume(intent);
    }

    private void consume(Intent intent) {
        if ("com.stickerpocket.app.IMPORT_GIF".equals(intent.getAction())) pick(true);
        else if ("com.stickerpocket.app.IMPORT".equals(intent.getAction())) pick(false);
    }

    @Override protected void onStart() {
        super.onStart();
        if (shizukuState != null) {
            Shizuku.addBinderReceivedListenerSticky(shizukuConnected);
            Shizuku.addBinderDeadListener(shizukuDisconnected);
            EmbeddedPublicProvider.addListener(embeddedChanged);
        }
        getContentResolver().registerContentObserver(Uri.parse("content://" + getPackageName() + ".stickers"),
                true, observer);
    }

    @Override protected void onResume() {
        super.onResume();
        if (serviceButton != null) serviceButton.setText(serviceEnabled() ? "管理悬浮球" : "开启悬浮球");
        showShizukuState();
        refresh();
    }

    @Override protected void onStop() {
        if (shizukuState != null) {
            Shizuku.removeBinderReceivedListener(shizukuConnected);
            Shizuku.removeBinderDeadListener(shizukuDisconnected);
            EmbeddedPublicProvider.removeListener(embeddedChanged);
        }
        getContentResolver().unregisterContentObserver(observer);
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (removeBatchBack != null) removeBatchBack.run();
        rows.close();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("filter", filter);
        state.putString("exportId", exportId);
        state.putString("sourceFilter", sourceFilter);
        state.putBoolean("selecting", selecting);
        state.putStringArrayList("selectedOriginals", selection.ids());
    }

    boolean heartLibrary() { return false; }

    LinearLayout toolbar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        pad(bar, 18, 10, 18, 8);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.pocket_icon);
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        bar.addView(logo, dp(this, 34), dp(this, 34));
        TextView brand = text(this, "表情口袋", 21, INK, true);
        pad(brand, 9, 0, 0, 0);
        bar.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
        serviceButton = button(this, "开启悬浮球", LILAC, PURPLE, v -> serviceSettings());
        bar.addView(serviceButton);
        bar.addView(button(this, "帮助", Color.TRANSPARENT, PURPLE, v -> guide()));
        return bar;
    }

    LinearLayout header() {
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        pad(head, 18, 6, 18, 5);
        LinearLayout hero = new LinearLayout(this);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.setBackground(shape(this, PURPLE, 24));
        pad(hero, 20, 20, 12, 20);
        LinearLayout copy = new LinearLayout(this);
        copy.setOrientation(LinearLayout.VERTICAL);
        hero.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        copy.addView(text(this, "微信保存的图片", 23, WHITE, true));
        TextView heroBody = text(this, "查找微信公开保存的动图和静态图片，挑选原件加入收藏。", 14, 0xffeeeafc, false);
        heroBody.setLineSpacing(dp(this, 2), 1);
        copy.addView(heroBody, gap(this, -1, -2, 6));
        copy.addView(button(this, "扫描微信公开图片", 0xfff6efdf, 0xff3d307c, v -> scanWechat()),
                gap(this, -2, -2, 13));
        ImageView art = new ImageView(this);
        art.setImageResource(R.drawable.pocket_art);
        art.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        hero.addView(art, dp(this, getResources().getConfiguration().screenWidthDp < 360 ? 70 : 100), dp(this, 110));
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            connectReader = button(this, "连接媒体服务", PURPLE, WHITE, v -> {
                boolean managerPresent = getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api") != null;
                startActivity(new Intent(this, managerPresent || Shizuku.pingBinder()
                        ? QuickConnectActivity.class : EmbeddedSetupActivity.class));
            });
            head.addView(connectReader);
            shizukuState = text(this, "", 14, MUTED, false);
            shizukuState.setGravity(Gravity.CENTER);
            head.addView(shizukuState, gap(this, -1, -2, 5));
        }
        head.addView(button(this, "扫描微信缓存动图", LILAC, PURPLE,
                v -> startActivity(ShizukuImportActivity.forApp(this, ChatMediaSource.WECHAT, false))), gap(this, -1, -2, 8));
        LinearLayout sources = new LinearLayout(this);
        for (ChatMediaSource app : new ChatMediaSource[]{ChatMediaSource.QQ, ChatMediaSource.DOUYIN}) {
            Button scan = button(this, "扫描" + app.label + "表情", LILAC, PURPLE,
                    v -> startActivity(ShizukuImportActivity.forApp(this, app, false)));
            LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(0, -2, 1);
            if (app == ChatMediaSource.DOUYIN) layout.leftMargin = dp(this, 6);
            sources.addView(scan, layout);
        }
        head.addView(sources, gap(this, -1, -2, 4));
        head.addView(hero, gap(this, -1, -2, 8));
        head.addView(button(this, "微信爱心表情", LILAC, PURPLE,
                v -> startActivity(new Intent(this, WechatHeartsActivity.class))), gap(this, -1, -2, 8));
        head.addView(button(this, "查找聊天 GIF", LILAC, PURPLE, v -> findChatGifs()), gap(this, -1, -2, 8));
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            head.addView(button(this, "抖音原生附件设置", LILAC, PURPLE,
                    v -> launch(KeyboardSetupActivity.douyinSettings(this))), gap(this, -1, -2, 8));
        }
        LinearLayout title = new LinearLayout(this);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.addView(text(this, "我的收藏", 23, INK, true));
        count = text(this, "", 13, MUTED, false);
        pad(count, 8, 3, 1, 0);
        title.addView(count, new LinearLayout.LayoutParams(0, -2, 1));
        title.addView(button(this, "多选", LILAC, PURPLE, v -> beginSelection(null)));
        title.addView(button(this, "＋ 导入", LILAC, PURPLE, v -> importMenu()));
        head.addView(title, gap(this, -1, -2, 20));
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        chips = new LinearLayout(this);
        scroll.addView(chips);
        head.addView(scroll, gap(this, -1, -2, 7));
        return head;
    }

    private void showShizukuState() {
        if (shizukuState == null) return;
        boolean connected = false, granted = false;
        try {
            connected = Shizuku.pingBinder() && !Shizuku.isPreV11() && Shizuku.getVersion() >= 12;
            granted = connected && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (RuntimeException disconnected) { /* Binder state may change during a service restart. */ }
        boolean embedded = EmbeddedPublicProvider.isReady();
        connectReader.setVisibility(granted || embedded ? View.GONE : View.VISIBLE);
        connectReader.setText(connected ? "授权 Shizuku" : "连接媒体服务");
        shizukuState.setText(granted ? "Shizuku 已连接并授权" : embedded ? "已连接内置媒体服务"
                : connected ? "Shizuku 已连接，等待授权" : "媒体服务未连接");
    }

    private void refresh() {
        int version = ++refreshVersion;
        FILES.execute(() -> {
            List<StickerStore.Item> items = StickerStore.list(getApplicationContext());
            main.post(() -> {
                if (isDestroyed() || version != refreshVersion) return;
                all.clear();
                all.addAll(items);
                selection.refresh(all);
                renderSelection();
                displayItems();
            });
        });
    }

    private void displayItems() {
        if (heartLibrary()) {
            ArrayList<StickerStore.Item> hearts = new ArrayList<>();
            for (StickerStore.Item item : all) if (item.wechatHeart) hearts.add(item);
            count.setText(hearts.size() + " 张");
            rows.show(hearts, false, false);
            return;
        }
        count.setText(all.size() + " 张");
        chips.removeAllViews();
        addFilter("全部", "");
        addFilter("GIF", "image/gif");
        addFilter("其他图片", "other");
        Button source = button(this, sourceFilter == null ? "聊天来源" : sourceFilter.isEmpty() ? "未标记来源" : sourceFilter,
                sourceFilter == null ? Color.TRANSPARENT : INK, sourceFilter == null ? MUTED : WHITE, v -> chooseSource());
        source.setSelected(sourceFilter != null);
        source.setMaxWidth(dp(this, 160));
        source.setSingleLine();
        source.setEllipsize(android.text.TextUtils.TruncateAt.END);
        source.setContentDescription("按聊天来源筛选，" + (sourceFilter == null ? "全部来源" : source.getText()));
        chips.addView(source);
        ArrayList<StickerStore.Item> shown = new ArrayList<>();
        for (StickerStore.Item item : all) {
            boolean gif = "image/gif".equals(item.mimeType);
            if (sourceFilter != null && !(sourceFilter.isEmpty() ? item.chatSources.isEmpty()
                    : item.chatSources.contains(sourceFilter))) continue;
            if (filter.isEmpty() || (filter.equals("image/gif") ? gif : !gif)) shown.add(item);
        }
        if (sourceFilter != null) count.setText(shown.size() + " / " + all.size() + " 张");
        rows.show(shown, !all.isEmpty() && !filter.isEmpty(), filter.equals("other"));
    }

    boolean filteringBySource() { return sourceFilter != null; }

    boolean selecting() { return selecting; }
    boolean selected(String id) { return selection.contains(id); }

    void beginSelection(StickerStore.Item first) {
        selecting = true;
        if (first != null && !selection.contains(first.id)) selection.toggle(first);
        renderSelection();
    }

    void openTile(StickerStore.Item item) {
        if (!selecting) { preview(item); return; }
        selection.toggle(item);
        renderSelection();
    }

    private void endSelection() {
        selection.clear();
        selecting = false;
        renderSelection();
    }

    private void renderSelection() {
        if (android.os.Build.VERSION.SDK_INT >= 33 && selecting && removeBatchBack == null) {
            android.window.OnBackInvokedCallback back = this::endSelection;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, back);
            removeBatchBack = () -> getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(back);
        } else if (!selecting && removeBatchBack != null) {
            removeBatchBack.run();
            removeBatchBack = null;
        }
        batchBar.setVisibility(selecting ? View.VISIBLE : View.GONE);
        batchSend.setText("发送所选（" + selection.size() + "）");
        batchSend.setEnabled(selection.size() > 0 && !all.isEmpty());
        batchConvert.setEnabled(batchSend.isEnabled());
        rows.notifyDataSetChanged();
    }

    @Override public void onBackPressed() {
        if (selecting) endSelection();
        else super.onBackPressed();
    }

    void chooseSource() {
        LinkedHashSet<String> known = new LinkedHashSet<>();
        for (StickerStore.Item item : all) known.addAll(item.chatSources);
        List<String> options = new ArrayList<>(known);
        options.sort(java.text.Collator.getInstance(java.util.Locale.CHINA));
        List<String> choices = new ArrayList<>();
        choices.add("全部来源");
        choices.add("未标记来源");
        for (String option : options) choices.add("来源 · " + option);
        int active = sourceFilter == null ? 0 : sourceFilter.isEmpty() ? 1
                : options.contains(sourceFilter) ? options.indexOf(sourceFilter) + 2 : -1;
        new AlertDialog.Builder(this).setTitle("按聊天来源筛选")
                .setSingleChoiceItems(choices.toArray(new String[0]), active, (d, index) -> {
                    sourceFilter = index == 0 ? null : index == 1 ? "" : options.get(index - 2);
                    displayItems();
                    d.dismiss();
                }).setNegativeButton("返回", null).show();
    }

    private void addFilter(String label, String value) {
        boolean selected = filter.equals(value);
        Button btn = button(this, label, selected ? INK : Color.TRANSPARENT,
                selected ? WHITE : MUTED, v -> {
            filter = value;
            displayItems();
        });
        btn.setSelected(selected);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.rightMargin = dp(this, 4);
        chips.addView(btn, p);
    }

    private boolean serviceEnabled() {
        AccessibilityManager manager = getSystemService(AccessibilityManager.class);
        if (manager == null) return false;
        ComponentName own = new ComponentName(this, CollectorService.class);
        for (AccessibilityServiceInfo info : manager.getEnabledAccessibilityServiceList(
                AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
            if (own.equals(ComponentName.unflattenFromString(info.getId()))) return true;
        }
        return false;
    }

    private void serviceSettings() {
        new AlertDialog.Builder(this).setTitle("聊天悬浮球")
            .setMessage("在系统无障碍设置中开启「表情口袋悬浮收藏」。聊天时先点输入框，再点「收」和表情。\n\n在 Android 13 及以上，普通键盘快发会将所选原件放进剪贴板，向支持图片的当前输入框请求粘贴。聊天应用决定直接发送或先显示预览。悬浮球也可用于查找 GIF。")
            .setPositiveButton("去系统设置", (d, w) -> launch(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)))
            .setNeutralButton("图片键盘", (d, w) -> launch(new Intent(this, KeyboardSetupActivity.class)))
            .setNegativeButton("返回", null).show();
    }

    private void guide() {
        new AlertDialog.Builder(this).setTitle("怎样收藏 GIF 原件")
            .setMessage("在首页选择微信、QQ 或抖音，可扫描缓存动图和公开图片。按更新时间筛选，跨页勾选后点「收藏所选」。收藏一张后可直接分享原件。\n\n已授权的 Shizuku 可直接扫描。Android 11 及以上也能在表情口袋里启动内置媒体服务。手机相册和已授权文件夹可从「查找聊天 GIF」进入。")
            .setNeutralButton("快发与图片键盘", (d, w) -> launch(new Intent(this, KeyboardSetupActivity.class)))
            .setNegativeButton("软件更新", (d, w) -> launch(new Intent(this, UpdateActivity.class)))
            .setPositiveButton("知道了", null).show();
    }

    void importMenu() {
        new AlertDialog.Builder(this).setTitle("导入原文件")
            .setItems(new String[]{"查找聊天 GIF", "只选 GIF 原件", "选择图片或 GIF"}, (d, i) -> {
                if (i == 0) findChatGifs();
                else pick(i == 1);
            }).show();
    }

    private void findChatGifs() { startActivity(new Intent(this, ShizukuImportActivity.class)); }

    private void scanWechat() {
        startActivity(ShizukuImportActivity.forApp(this, ChatMediaSource.WECHAT, true));
    }

    void pick(boolean gifOnly) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(gifOnly ? "image/gif" : "image/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { startActivityForResult(intent, gifOnly ? PICK_GIF : PICK_IMAGE); }
        catch (android.content.ActivityNotFoundException e) { toast("系统文件选择器不可用，请从相册分享原件。"); }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null) return;
        if (request == EXPORT) {
            if (data.getData() != null && exportId != null) exportTo(data.getData(), exportId);
            exportId = null;
            return;
        }
        if (request != PICK_GIF && request != PICK_IMAGE) return;
        LinkedHashSet<Uri> selected = new LinkedHashSet<>();
        if (data.getData() != null) selected.add(data.getData());
        ClipData clip = data.getClipData();
        if (clip != null) for (int i = 0; i < clip.getItemCount(); i++) {
            Uri uri = clip.getItemAt(i).getUri();
            if (uri != null) selected.add(uri);
        }
        if (selected.isEmpty()) return;
        if (selected.size() > 50) { toast("每次最多导入 50 张，请分批选择。"); return; }
        ArrayList<Uri> items = new ArrayList<>(selected);
        ClipData grants = ClipData.newRawUri("原文件", items.get(0));
        for (int i = 1; i < items.size(); i++) grants.addItem(new ClipData.Item(items.get(i)));
        Intent receive = new Intent(this, ReceiveActivity.class).setAction(Intent.ACTION_SEND_MULTIPLE);
        receive.setClipData(grants);
        receive.putParcelableArrayListExtra(Intent.EXTRA_STREAM, items);
        receive.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        receive.putExtra("com.stickerpocket.app.GIF_ONLY", request == PICK_GIF);
        if (heartLibrary()) startActivityForResult(receive, CONFIRM_HEARTS);
        else startActivity(receive);
    }

    void preview(StickerStore.Item item) { new StickerPreview(this, item).show(); }

    void share(StickerStore.Item item) {
        launch(QuickSend.chooser(this, item));
    }

    void export(StickerStore.Item item) {
        exportId = item.id;
        Intent create = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(item.mimeType).putExtra(Intent.EXTRA_TITLE, item.name);
        try { startActivityForResult(create, EXPORT); }
        catch (android.content.ActivityNotFoundException e) { toast("系统文件选择器不可用。"); }
    }

    private void exportTo(Uri destination, String id) {
        FILES.execute(() -> {
            try {
                if (!"content".equals(destination.getScheme())) throw new IOException();
                StickerStore.Item found = null;
                for (StickerStore.Item item : StickerStore.list(this)) if (item.id.equals(id)) { found = item; break; }
                if (found == null) throw new IOException();
                try (FileInputStream in = new FileInputStream(found.file);
                     OutputStream out = getContentResolver().openOutputStream(destination, "wt")) {
                    if (out == null) throw new IOException();
                    byte[] buffer = new byte[64 * 1024];
                    int read;
                    while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
                }
                main.post(() -> toast("原文件已导出"));
            } catch (IOException | RuntimeException e) { main.post(() -> toast("导出失败，请重新选择保存位置。")); }
        });
    }

    void delete(StickerStore.Item item, Runnable done) {
        if (heartLibrary()) {
            new AlertDialog.Builder(this).setTitle("从爱心分区移除？")
                    .setMessage(item.name + "\n原件仍会保留在「我的收藏」。")
                    .setNegativeButton("保留", null)
                    .setPositiveButton("移出分区", (d, w) -> FILES.execute(() -> {
                        boolean removed = StickerStore.removeHeart(this, item);
                        main.post(() -> { if (!isDestroyed()) { done.run(); toast(removed ? "已移出爱心分区" : "移出失败"); refresh(); } });
                    })).show();
            return;
        }
        new AlertDialog.Builder(this).setTitle("移除这个表情？").setMessage(item.name)
                .setNegativeButton("保留", null).setPositiveButton("移除", (d, w) -> FILES.execute(() -> {
                    boolean removed = StickerStore.delete(this, item);
                    main.post(() -> { if (!isDestroyed()) { done.run(); toast(removed ? "已从口袋移除" : "移除失败"); refresh(); } });
                })).show();
    }

    private void launch(Intent intent) {
        try { startActivity(intent); } catch (android.content.ActivityNotFoundException e) { toast("手机上没有可以处理此操作的应用。"); }
    }

    void toast(String message) { Toast.makeText(getApplicationContext(), message, Toast.LENGTH_LONG).show(); }
}
