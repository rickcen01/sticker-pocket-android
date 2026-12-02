package com.stickerpocket.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class UpdateActivity extends Activity {
    private static final String PREVIOUS_DEFAULT =
            "https://raw.githubusercontent.com/rickcen01/sticker-pocket-android/main/dist/android-update.json";
    private EditText address;
    private Button save, check, next;
    private TextView status;
    private Session session;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        session = (Session) getLastNonConfigurationInstance();
        if (session == null) {
            session = new Session(getApplicationContext());
            session.source = restoreSource(state);
        }
        session.host = this;
        setTitle("软件更新");
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(PocketUi.PAPER);
        PocketUi.insets(this, scroll);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFocusableInTouchMode(true);
        PocketUi.pad(page, 24, 24, 24, 28);
        scroll.addView(page, -1, -2);
        page.addView(PocketUi.text(this, "软件更新", 26, PocketUi.INK, true));
        page.addView(PocketUi.text(this, "当前版本 " + session.installed.versionName + "（"
                + PocketUpdates.version(session.installed) + "）", 16, PocketUi.MUTED, false), gap(8));
        TextView label = PocketUi.text(this, "HTTPS 更新清单地址", 15, PocketUi.INK, true);
        page.addView(label, gap(28));
        address = new EditText(this);
        address.setId(View.generateViewId());
        label.setLabelFor(address.getId());
        address.setSingleLine();
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setHint("https://…/update.json");
        address.setText(session.source);
        page.addView(address, gap(4));
        save = PocketUi.button(this, "保存更新源", PocketUi.LILAC, PocketUi.PURPLE, v -> saveSource());
        page.addView(save, gap(8));
        check = PocketUi.button(this, "检查更新", PocketUi.PURPLE, PocketUi.WHITE, v -> session.check());
        page.addView(check, gap(12));
        status = PocketUi.text(this, "", 16, PocketUi.INK, false);
        status.setTextIsSelectable(true);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        page.addView(status, gap(18));
        next = PocketUi.button(this, "下载并验证", PocketUi.PURPLE, PocketUi.WHITE, v -> proceed());
        page.addView(next, gap(12));
        page.addView(PocketUi.button(this, "返回", PocketUi.PAPER, PocketUi.PURPLE, v -> finish()), gap(12));
        setContentView(scroll);
        address.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                String value = s.toString().trim();
                if (value.equals(session.source)) return;
                session.source = value;
                session.release = null;
                session.file = null;
                session.message = "";
                render();
            }
            @Override public void afterTextChanged(Editable editable) { }
        });
        render();
    }

    private LinearLayout.LayoutParams gap(int size) { return PocketUi.gap(this, -1, -2, size); }

    private String restoreSource(Bundle state) {
        SharedPreferences prefs = getSharedPreferences("software-update", MODE_PRIVATE);
        String defaultSource = getString(R.string.default_update_source);
        String saved = prefs.getString("source", defaultSource);
        String displayed = state == null ? saved : state.getString("source", saved);
        if (prefs.getBoolean("gitlabDefaultMigrated", false)) return displayed;

        SharedPreferences.Editor migration = prefs.edit().putBoolean("gitlabDefaultMigrated", true);
        if (PREVIOUS_DEFAULT.equals(saved)) migration.remove("source");
        migration.apply();
        return PREVIOUS_DEFAULT.equals(displayed) ? defaultSource : displayed;
    }

    private void saveSource() {
        try {
            if (!session.source.isEmpty()) PocketUpdates.address(session.source);
            getSharedPreferences("software-update", MODE_PRIVATE).edit().putString("source", session.source).apply();
            android.widget.Toast.makeText(this, "已保存更新源。", android.widget.Toast.LENGTH_SHORT).show();
        } catch (IOException e) { session.message = e.getMessage(); render(); }
    }

    private void render() {
        boolean idle = !session.busy;
        address.setEnabled(idle);
        save.setEnabled(idle);
        check.setEnabled(idle && !session.source.isEmpty());
        next.setEnabled(idle);
        next.setVisibility(session.release == null ? View.GONE : View.VISIBLE);
        next.setText(session.file == null ? "下载并验证" : "打开系统安装确认");
        status.setText(session.message);
    }

    @SuppressWarnings("deprecation")
    private void proceed() {
        if (session.release == null || session.busy) return;
        if (session.file == null) {
            new AlertDialog.Builder(this).setTitle("下载表情口袋 " + session.release.version + "？")
                    .setMessage("下载来源  " + session.release.apk.getHost())
                    .setNegativeButton("取消", null)
                    .setPositiveButton("下载并验证", (dialog, which) -> session.download()).show();
            return;
        }
        try {
            if (!session.file.isFile()) {
                session.file = null;
                throw new IOException("更新缓存已清理，请重新下载。");
            }
            if (!getPackageManager().canRequestPackageInstalls()) {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
                session.message = "请在系统中允许表情口袋安装应用，返回后点「打开系统安装确认」。";
            } else {
                Uri apk = UpdateProvider.uri(this, session.file);
                Intent install = new Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(apk, UpdateProvider.MIME);
                install.setClipData(ClipData.newRawUri("表情口袋 APK", apk));
                install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(install);
                session.message = "已打开系统安装确认。";
            }
        } catch (Exception e) {
            session.message = e instanceof IOException ? e.getMessage() : "无法打开系统安装设置或安装器。";
        }
        render();
    }

    @Override public Object onRetainNonConfigurationInstance() { return session; }
    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("source", session.source);
    }
    @Override protected void onDestroy() {
        session.host = null;
        if (!isChangingConfigurations()) {
            session.disposed = true;
            session.io.shutdownNow();
        }
        super.onDestroy();
    }

    /** A configuration change reattaches the same in-flight check or download. */
    private static final class Session {
        final Context context;
        final PackageInfo installed;
        final ExecutorService io = Executors.newSingleThreadExecutor();
        final Handler main = new Handler(Looper.getMainLooper());
        UpdateActivity host;
        String source = "", message = "";
        boolean busy, disposed;
        PocketUpdates.Release release;
        File file;

        Session(Context context) {
            this.context = context;
            try { installed = context.getPackageManager().getPackageInfo(context.getPackageName(), 0); }
            catch (PackageManager.NameNotFoundException e) { throw new IllegalStateException(e); }
        }

        void check() {
            if (busy) return;
            String selected = source;
            release = null;
            file = null;
            begin("正在检查更新清单…");
            io.execute(() -> {
                try {
                    URI uri = PocketUpdates.address(selected);
                    PocketUpdates.Release result = PocketUpdates.check(uri);
                    boolean available = PocketUpdates.newer(result, installed);
                    finish(() -> {
                        if (available) {
                            release = result;
                            message = "可更新至 " + result.version + "。\n下载来源  " + result.apk.getHost()
                                    + "\nSHA-256  " + result.sha + (result.notes.isEmpty() ? "" : "\n\n" + result.notes);
                        } else {
                            message = "当前已是此更新源提供的最新版本或更新版本。\n清单版本  " + result.version;
                        }
                    });
                } catch (Exception e) { failure(e); }
            });
        }

        void download() {
            if (busy || release == null) return;
            PocketUpdates.Release selected = release;
            begin("正在下载并核对 APK 的 SHA-256、包名、签名与版本…");
            io.execute(() -> {
                try {
                    File verified = PocketUpdates.download(context, selected);
                    finish(() -> {
                        file = verified;
                        message = "表情口袋 " + selected.version + " 已校验，可交给系统安装器。";
                    });
                } catch (Exception e) { failure(e); }
            });
        }

        void begin(String text) {
            busy = true;
            message = text;
            if (host != null) host.render();
        }

        void finish(Runnable result) {
            main.post(() -> {
                if (disposed) return;
                busy = false;
                result.run();
                if (host != null) host.render();
            });
        }

        void failure(Exception e) {
            finish(() -> message = e instanceof org.json.JSONException ? "更新清单格式无效，请核对清单地址。"
                    : e.getLocalizedMessage() == null ? "更新失败，请检查网络与更新源。" : e.getLocalizedMessage());
        }
    }
}
