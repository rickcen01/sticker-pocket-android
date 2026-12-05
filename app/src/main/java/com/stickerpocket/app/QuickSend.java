package com.stickerpocket.app;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.InputMethod;
import android.app.KeyguardManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.view.inputmethod.EditorInfo;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Consumer;

/** One user tap, one delivery attempt, bound to the input session present when the panel opened. */
final class QuickSend {
    enum Result { ACCEPTED, PASTE_REQUESTED, OPEN_DOUYIN_ATTACHMENT, UNSUPPORTED, CHANGED, UNCERTAIN }

    private final CollectorService service;
    private final SharedPreferences pastePreferences;
    private PocketIme.Focus keyboardTarget;
    private WeakReference<EditorInfo> accessibilityTarget;
    private String targetPackage;
    private DouyinAttachmentService.ChatBinding douyinChat;
    private boolean attempted;

    QuickSend(CollectorService service) {
        this.service = service;
        pastePreferences = service.getSharedPreferences("compatible_image_paste", Context.MODE_PRIVATE);
    }

    void begin() {
        attempted = false;
        keyboardTarget = null;
        accessibilityTarget = null;
        targetPackage = null;
        douyinChat = null;
        if (locked()) return;
        keyboardTarget = PocketIme.focus();
        if (keyboardTarget != null) {
            targetPackage = keyboardTarget.packageName;
        }
        if (Build.VERSION.SDK_INT >= 33) {
            EditorInfo editor = Android13.editor(service);
            if (editor != null && !PocketIme.sensitive(editor)
                    && (keyboardTarget == null || (editor.fieldId == keyboardTarget.fieldId
                        && TextUtils.equals(keyboardTarget.packageName, editor.packageName)))) {
                accessibilityTarget = new WeakReference<>(editor);
                targetPackage = editor.packageName;
            }
        }
        if (Build.VERSION.SDK_INT >= 33 && (targetPackage == null || DouyinAttachmentService.PACKAGE.equals(targetPackage))
                && DouyinAttachmentService.available()) {
            douyinChat = DouyinAttachmentService.bindChat();
            if (douyinChat != null) targetPackage = DouyinAttachmentService.PACKAGE;
        }
        if (service.getPackageName().equals(targetPackage)) targetPackage = null;
    }

    void send(StickerStore.Item item, Consumer<Result> done) {
        Result result = deliver(item);
        done.accept(result);
    }

    private Result deliver(StickerStore.Item item) {
        if (TextUtils.isEmpty(targetPackage)) return Result.UNSUPPORTED;
        if (attempted) return Result.UNCERTAIN;
        if (item == null || !item.file.isFile()) return Result.UNSUPPORTED;
        if (!sameTarget()) return Result.CHANGED;
        if (douyinChat != null) {
            attempted = true;
            return Result.OPEN_DOUYIN_ATTACHMENT;
        }
        if (keyboardTarget != null) {
            attempted = true;
            switch (PocketIme.send(keyboardTarget, item)) {
                case ACCEPTED: return Result.ACCEPTED;
                case UNSUPPORTED:
                    attempted = false;
                    if (compatEnabled() && canTryCompat(item)) return paste(item, capturedEditor());
                    return Result.UNSUPPORTED;
                case BUSY:
                    attempted = false;
                    return Result.UNSUPPORTED;
                case STALE:
                    attempted = false;
                    return Result.CHANGED;
                default: return Result.UNCERTAIN;
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            EditorInfo editor = capturedEditor();
            if (editor == null || (!PocketIme.supports(editor, item.mimeType) && !compatEnabled()))
                return Result.UNSUPPORTED;
            return paste(item, editor);
        }
        return Result.UNSUPPORTED;
    }

    private boolean locked() {
        KeyguardManager keyguard = service.getSystemService(KeyguardManager.class);
        return keyguard != null && keyguard.isDeviceLocked();
    }

    private boolean sameTarget() {
        if (locked() || TextUtils.isEmpty(targetPackage)) return false;
        if (douyinChat != null && !DouyinAttachmentService.matches(douyinChat)) return false;
        if (keyboardTarget != null) return PocketIme.focus() == keyboardTarget;
        // A chat may be opened with the keyboard closed. If an editor was captured, expiry is a change.
        if (accessibilityTarget == null) return douyinChat != null;
        EditorInfo expected = accessibilityTarget.get();
        return expected != null && Build.VERSION.SDK_INT >= 33 && Android13.editor(service) == expected;
    }

    boolean isDouyinTarget() { return DouyinAttachmentService.PACKAGE.equals(targetPackage); }

    DouyinAttachmentService.ChatBinding douyinBinding() { return douyinChat; }

    private EditorInfo capturedEditor() { return accessibilityTarget == null ? null : accessibilityTarget.get(); }

    boolean canShareCurrent() { return sameTarget(); }

    boolean compatEnabled() {
        return !TextUtils.isEmpty(targetPackage) && pastePreferences.getBoolean(targetPackage, false);
    }

    void disableCompat() {
        if (!TextUtils.isEmpty(targetPackage)) pastePreferences.edit().remove(targetPackage).apply();
    }

    String appLabel() {
        if (TextUtils.isEmpty(targetPackage)) return "当前应用";
        try {
            PackageManager pm = service.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(targetPackage, 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return targetPackage;
        }
    }

    boolean canTryCompat(StickerStore.Item item) {
        if (Build.VERSION.SDK_INT < 33 || attempted || item == null || !item.file.isFile() || !sameTarget()) return false;
        EditorInfo expected = capturedEditor();
        return expected != null && Android13.editor(service) == expected
                && !PocketIme.sensitive(expected) && !PocketIme.supports(expected, item.mimeType);
    }

    void tryCompat(StickerStore.Item item, Consumer<Result> done) {
        if (!sameTarget()) { done.accept(Result.CHANGED); return; }
        if (!canTryCompat(item)) { done.accept(attempted ? Result.UNCERTAIN : Result.UNSUPPORTED); return; }
        Result result = paste(item, capturedEditor());
        if (result == Result.PASTE_REQUESTED) pastePreferences.edit().putBoolean(targetPackage, true).apply();
        done.accept(result);
    }

    private Result paste(StickerStore.Item item, EditorInfo editor) {
        if (Build.VERSION.SDK_INT < 33 || editor == null) return Result.UNSUPPORTED;
        if (editor != Android13.editor(service) || !sameTarget()) return Result.CHANGED;
        attempted = true;
        return Android13.paste(service, editor, item);
    }

    String hint() {
        if (douyinChat != null) return "请确认当前抖音聊天对象。点表情会代点附件和发送，长按可选普通分享。";
        if (compatEnabled() && capturedEditor() != null)
            return "兼容粘贴已开启。点一次表情请求粘贴，长按可关闭。";
        if (keyboardTarget != null) return "点按将原件交给当前输入框，长按可选其他方式。";
        if (Build.VERSION.SDK_INT < 33) return "当前系统可用图片键盘快发。点表情可选其他发送方式。";
        EditorInfo editor = capturedEditor();
        if (editor == null) return "先点聊天输入框再开悬浮球，或点表情选择分享方式。";
        if (editor.contentMimeTypes == null || editor.contentMimeTypes.length == 0)
            return "此输入框未声明接收图片。点表情可选其他发送方式。";
        return "点按会替换剪贴板并请求粘贴原件。长按可选其他方式。";
    }

    void shareCurrent(StickerStore.Item item) {
        if (!canShareCurrent()) {
            toast("输入框已改变。请在要发送的对话里重新打开悬浮框。");
            return;
        }
        try {
            service.startActivity(shareIntent(service, item).setPackage(targetPackage)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException e) {
            toast("此应用没有接收原件的分享入口，请在系统面板选择。");
            share(item);
        }
    }

    static Intent shareIntent(Context context, StickerStore.Item item) {
        Uri uri = StickerStore.uri(context, item);
        Intent send = new Intent(Intent.ACTION_SEND).setType(item.mimeType)
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(fileClip(item, uri));
        return send;
    }

    static Intent chooser(Context context, StickerStore.Item item) {
        return chooser(context, Collections.singletonList(item));
    }

    static Intent shareIntent(Context context, List<StickerStore.Item> items) {
        if (items.isEmpty()) throw new IllegalArgumentException("请先选择表情。");
        if (items.size() == 1) return shareIntent(context, items.get(0));
        ArrayList<Uri> uris = new ArrayList<>(items.size());
        LinkedHashSet<String> types = new LinkedHashSet<>();
        for (StickerStore.Item item : items) {
            uris.add(StickerStore.uri(context, item));
            types.add(item.mimeType);
        }
        ClipData clip = new ClipData("表情原件", types.toArray(new String[0]), new ClipData.Item(uris.get(0)));
        for (int i = 1; i < uris.size(); i++) clip.addItem(new ClipData.Item(uris.get(i)));
        Intent send = new Intent(Intent.ACTION_SEND_MULTIPLE)
                .setType(types.size() == 1 ? items.get(0).mimeType : "image/*")
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(clip);
        return send;
    }

    static Intent chooser(Context context, List<StickerStore.Item> items) {
        String title = items.size() == 1 ? "分享表情原件" : "分享 " + items.size() + " 张表情原件";
        return Intent.createChooser(shareIntent(context, items), title).putExtra(
                Intent.EXTRA_EXCLUDE_COMPONENTS, new ComponentName[]{new ComponentName(context, ReceiveActivity.class)});
    }

    static boolean shareOriginals(Context context, List<StickerStore.Item> items) {
        if (items.isEmpty()) return false;
        try {
            Intent share = chooser(context, items);
            if (!(context instanceof android.app.Activity)) share.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(share);
            return true;
        } catch (RuntimeException failure) {
            String message = failure.getCause() instanceof android.os.TransactionTooLargeException
                    ? "这批表情超过系统分享容量，请减少所选数量。" : "无法打开系统分享面板。";
            Toast.makeText(context, message, Toast.LENGTH_LONG).show();
            return false;
        }
    }

    void share(StickerStore.Item item) {
        try { service.startActivity(chooser(service, item).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (ActivityNotFoundException | SecurityException e) { toast("系统分享面板不可用。"); }
    }

    void saveToGallery(StickerStore.Item item) {
        GalleryOriginals.save(service, item, saved -> toast(saved
                ? (Build.VERSION.SDK_INT >= 29 ? "已存到相册「表情口袋」，可在当前对话添加。" : "已将原件保存到你选择的位置。")
                : "未保存原件，可使用系统分享。"));
    }

    void keyboardSettings() {
        service.startActivity(new Intent(service, KeyboardSetupActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private static ClipData fileClip(StickerStore.Item item, Uri uri) {
        return new ClipData(item.name, new String[]{item.mimeType}, new ClipData.Item(uri));
    }

    private void toast(String message) { Toast.makeText(service, message, Toast.LENGTH_LONG).show(); }

    private static final class Android13 {
        static EditorInfo editor(AccessibilityService service) {
            InputMethod method = service.getInputMethod();
            return method != null && method.getCurrentInputStarted() && method.getCurrentInputConnection() != null
                    ? method.getCurrentInputEditorInfo() : null;
        }

        static Result paste(CollectorService service, EditorInfo expected, StickerStore.Item item) {
            InputMethod method = service.getInputMethod();
            if (method == null || method.getCurrentInputEditorInfo() != expected) return Result.CHANGED;
            InputMethod.AccessibilityInputConnection connection = method.getCurrentInputConnection();
            ClipboardManager clipboard = service.getSystemService(ClipboardManager.class);
            if (clipboard == null || connection == null) return Result.UNSUPPORTED;
            try {
                // The clipboard service manages the temporary read grant for this single content URI.
                clipboard.setPrimaryClip(fileClip(item, StickerStore.uri(service, item)));
                if (editor(service) != expected) return Result.CHANGED;
                connection.performContextMenuAction(android.R.id.paste);
                // This protocol has no acknowledgement of attachment acceptance or message delivery.
                return Result.PASTE_REQUESTED;
            } catch (RuntimeException e) {
                return Result.UNCERTAIN;
            }
        }
    }
}
