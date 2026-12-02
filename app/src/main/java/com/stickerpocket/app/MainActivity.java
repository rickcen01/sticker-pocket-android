package com.stickerpocket.app;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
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

import static com.stickerpocket.app.PocketUi.*;

public final class MainActivity extends Activity {
    private static final int PICK_GIF = 41, PICK_IMAGE = 42, EXPORT = 43;
    private static final ExecutorService FILES = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ContentObserver observer = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { refresh(); }
    };
    private final List<StickerStore.Item> all = new ArrayList<>();
    private String filter = "", exportId;
    private int refreshVersion;
    private LibraryRows rows;
    private LinearLayout chips;
    private TextView count;
    private Button serviceButton;
    private ListView library;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null) {
            filter = saved.getString("filter", "");
            exportId = saved.getString("exportId");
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
        getContentResolver().registerContentObserver(Uri.parse("content://" + getPackageName() + ".stickers"),
                true, observer);
    }

    @Override protected void onResume() {
        super.onResume();
        boolean enabled = serviceEnabled();
        serviceButton.setText(enabled ? "管理悬浮球" : "开启悬浮球");
        refresh();
    }

    @Override protected void onStop() {
        getContentResolver().unregisterContentObserver(observer);
        super.onStop();
    }

    @Override protected void onDestroy() {
        rows.close();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("filter", filter);
        state.putString("exportId", exportId);
    }

    private LinearLayout toolbar() {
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

    private LinearLayout header() {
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
        copy.addView(text(this, "聊天里的 GIF", 23, WHITE, true));
        TextView heroBody = text(this, "按时间筛选最近的动图，一次收藏多张 GIF 原件。", 14, 0xffeeeafc, false);
        heroBody.setLineSpacing(dp(this, 2), 1);
        copy.addView(heroBody, gap(this, -1, -2, 6));
        copy.addView(button(this, "查找聊天 GIF", 0xfff6efdf, 0xff3d307c, v -> findChatGifs()),
                gap(this, -2, -2, 13));
        ImageView art = new ImageView(this);
        art.setImageResource(R.drawable.pocket_art);
        art.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        hero.addView(art, dp(this, getResources().getConfiguration().screenWidthDp < 360 ? 70 : 100), dp(this, 110));
        head.addView(hero, -1, -2);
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
        title.addView(button(this, "＋ 导入", LILAC, PURPLE, v -> importMenu()));
        head.addView(title, gap(this, -1, -2, 20));
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        chips = new LinearLayout(this);
        scroll.addView(chips);
        head.addView(scroll, gap(this, -1, -2, 7));
        return head;
    }

    private void refresh() {
        int version = ++refreshVersion;
        FILES.execute(() -> {
            List<StickerStore.Item> items = StickerStore.list(getApplicationContext());
            main.post(() -> {
                if (isDestroyed() || version != refreshVersion) return;
                all.clear();
                all.addAll(items);
                displayItems();
            });
        });
    }

    private void displayItems() {
        count.setText(all.size() + " 张");
        chips.removeAllViews();
        addFilter("全部", "");
        addFilter("GIF", "image/gif");
        addFilter("其他图片", "other");
        ArrayList<StickerStore.Item> shown = new ArrayList<>();
        for (StickerStore.Item item : all) {
            boolean gif = "image/gif".equals(item.mimeType);
            if (filter.isEmpty() || (filter.equals("image/gif") ? gif : !gif)) shown.add(item);
        }
        rows.show(shown, !all.isEmpty() && !filter.isEmpty(), filter.equals("other"));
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
            .setMessage("先在聊天中打开表情，让动图加载。点「查找聊天 GIF」，授权 Shizuku 后选择来源。即使文件没有 .gif 后缀，也会按文件内容识别。找到后请核对预览，再收藏。\n\n若目录中没有原件，可以用聊天附件的「分享」或「用其他应用打开」选择「收藏到表情口袋」。已保存到手机的文件可直接导入。\n\n使用 MT 管理器或 ZArchiver 时，给文件管理器单独授权 Shizuku，找到文件后也可通过系统分享收藏。")
            .setNeutralButton("快发与图片键盘", (d, w) -> launch(new Intent(this, KeyboardSetupActivity.class)))
            .setNegativeButton("软件更新", (d, w) -> launch(new Intent(this, UpdateActivity.class)))
            .setPositiveButton("知道了", null).show();
    }

    void importMenu() {
        new AlertDialog.Builder(this).setTitle("导入原文件")
            .setItems(new String[]{"查找聊天 GIF（Shizuku）", "只选 GIF 原件", "选择图片或 GIF"}, (d, i) -> {
                if (i == 0) findChatGifs();
                else pick(i == 1);
            }).show();
    }

    private void findChatGifs() { startActivity(new Intent(this, ShizukuImportActivity.class)); }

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
        startActivity(receive);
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
