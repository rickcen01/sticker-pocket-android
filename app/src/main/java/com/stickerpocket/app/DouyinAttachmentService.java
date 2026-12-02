package com.stickerpocket.app;

import android.accessibilityservice.AccessibilityService;
import android.app.KeyguardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.Toast;

/** Drives one user-selected attachment through the native picker opened by the current chat. */
public final class DouyinAttachmentService extends AccessibilityService {
    static final String PACKAGE = "com.ss.android.ugc.aweme";
    private static final String PICKER = PACKAGE + ".im.business.mediaselectpage.choose.MediaChooseActivity";
    private static final long STEP_TIMEOUT = 8000;
    private static final String TAG = "PocketAttachment";
    private static DouyinAttachmentService connected;
    private static long lastBindTrace = -2000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::advance;
    private long navigation;
    private Session session;

    static final class ChatBinding {
        final AccessibilityNodeInfo editor;
        final long navigation;

        ChatBinding(AccessibilityNodeInfo editor, long navigation) {
            this.editor = editor;
            this.navigation = navigation;
        }
    }

    private enum Step { PREPARING, CHAT, MORE, PICKER, FOLDERS, ALBUM, SELECTION }

    private static final class Session {
        final ChatBinding chat;
        final boolean gif;
        Step step = Step.PREPARING;
        long deadline = SystemClock.uptimeMillis() + 30000;
        int pickerWindow = -1;
        long nextScroll;
        int scrolls;
        String album;

        Session(ChatBinding chat, boolean gif) {
            this.chat = chat;
            this.gif = gif;
        }
    }

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        connected = this;
    }

    static boolean available() { return connected != null && Build.VERSION.SDK_INT >= 33; }

    private String installedVersion() {
        try { return getPackageManager().getPackageInfo(PACKAGE, 0).versionName; }
        catch (PackageManager.NameNotFoundException ignored) { return "missing"; }
        catch (SecurityException ignored) { return "denied"; }
    }

    private boolean locked() {
        KeyguardManager lock = getSystemService(KeyguardManager.class);
        return lock != null && lock.isDeviceLocked();
    }

    private static boolean belongs(AccessibilityNodeInfo node) {
        return node != null && TextUtils.equals(node.getPackageName(), PACKAGE);
    }

    /** A non-focusable sticker overlay may be active while the focused application remains Douyin. */
    private AccessibilityNodeInfo foreground() {
        return foreground(null);
    }

    private AccessibilityNodeInfo foreground(StringBuilder trace) {
        boolean locked = locked();
        if (trace != null) trace.append(" locked=").append(locked);
        if (locked) return null;
        AccessibilityWindowInfo focused = null;
        boolean ime = false, overlay = false;
        for (AccessibilityWindowInfo window : getWindows()) {
            int type = window.getType();
            if (type == AccessibilityWindowInfo.TYPE_APPLICATION && window.isFocused() && focused == null) {
                focused = window;
                if (trace == null) break;
            }
            ime |= type == AccessibilityWindowInfo.TYPE_INPUT_METHOD;
            overlay |= type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY;
        }
        AccessibilityNodeInfo root = focused != null ? focused.getRoot() : getRootInActiveWindow();
        if (trace != null) {
            trace.append(" focusedApp=").append(focused != null).append(" ime=").append(ime)
                    .append(" overlay=").append(overlay).append(" windowRoot=").append(root != null)
                    .append(" foreground=").append(belongs(root));
        }
        return belongs(root) ? root : null;
    }

    private static AccessibilityNodeInfo editor(AccessibilityNodeInfo root) {
        DouyinAttachmentControls.ChatControls chat = DouyinAttachmentControls.chatControls(root, false);
        return chat.recognized() ? chat.editor : null;
    }

    static ChatBinding bindChat() {
        DouyinAttachmentService svc = connected;
        long now = SystemClock.uptimeMillis();
        boolean trace = now - lastBindTrace >= 1200;
        if (trace) lastBindTrace = now;
        if (!available()) {
            if (trace) Log.d(TAG, "bindChat available=false");
            return null;
        }
        String version = svc.installedVersion();
        boolean supported = "38.6.0".equals(version);
        boolean queried = !"missing".equals(version) && !"denied".equals(version);
        StringBuilder details = trace ? new StringBuilder("bindChat query=").append(queried)
                .append(" version=").append(version).append(" supported=").append(supported)
                .append(" busy=").append(svc.session != null) : null;
        AccessibilityNodeInfo root = svc.foreground(details);
        boolean allowed = supported && svc.session == null && root != null;
        DouyinAttachmentControls.ChatControls chat = allowed
                ? DouyinAttachmentControls.chatControls(root, trace) : null;
        boolean bound = chat != null && chat.recognized();
        if (trace) {
            if (chat != null) {
                details.append(chat.diagnostics);
                if (!bound) details.append(DouyinAttachmentControls.sampledIds(root));
            }
            Log.d(TAG, details.append(" bound=").append(bound).toString());
        }
        return bound ? new ChatBinding(chat.editor, svc.navigation) : null;
    }

    static boolean chatReady() { return bindChat() != null; }

    static boolean matches(ChatBinding bound) {
        DouyinAttachmentService svc = connected;
        return available() && bound != null && svc.navigation == bound.navigation
                && bound.editor.equals(editor(svc.foreground()));
    }

    static void start(StickerStore.Item item, ChatBinding bound) {
        DouyinAttachmentService svc = connected;
        if (svc == null) return;
        if (svc.session != null) {
            svc.toast("正在处理上一张表情，请查看抖音。");
            return;
        }
        if (item == null || !matches(bound)) {
            svc.toast("请在抖音 38.6.0 的目标聊天里重新打开悬浮球。");
            return;
        }
        Session run = new Session(bound, "image/gif".equals(item.mimeType));
        svc.session = run;
        svc.main.postDelayed(svc.tick, 250);
        DouyinAlbum.prepare(svc, item, album -> {
            if (svc.session != run) return;
            if (album == null) { svc.stop("原件专辑准备失败。"); return; }
            if (!matches(bound)) { svc.stop("对话已经改变，已停止快发。"); return; }
            run.album = album;
            svc.enter(run, Step.CHAT);
        });
    }

    private void enter(Session run, Step step) {
        run.step = step;
        Log.d(TAG, "Native picker step " + step);
        run.deadline = SystemClock.uptimeMillis() + STEP_TIMEOUT;
        main.removeCallbacks(tick);
        main.postDelayed(tick, 220);
    }

    private void stop(String message) {
        if (session != null) Log.d(TAG, "Ended at " + session.step + (message == null ? "" : " " + message));
        session = null;
        main.removeCallbacks(tick);
        if (message != null) toast(message);
    }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }

    /** The folder list is in a separate non-focusable PopupWindow on the observed Xiaomi device. */
    private AccessibilityNodeInfo folderPopup(int pickerWindow) {
        for (AccessibilityWindowInfo window : getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            AccessibilityWindowInfo parent = window.getParent();
            if (parent != null && parent.getId() != pickerWindow) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (belongs(root) && DouyinAttachmentControls.foldersVisible(root)) return root;
        }
        return null;
    }

    private void advance() {
        Session run = session;
        if (run == null) return;
        if (SystemClock.uptimeMillis() >= run.deadline) {
            stop("已停在当前步骤，请在抖音核对画面后操作。");
            return;
        }
        AccessibilityNodeInfo root = foreground();
        if (root == null) { stop("已离开抖音，快发已停止。"); return; }
        switch (run.step) {
            case PREPARING:
                if (!matches(run.chat)) { stop("聊天输入框已改变，快发已停止。"); return; }
                break;
            case CHAT:
            case MORE:
                if (!run.chat.editor.equals(editor(root)) || (run.step == Step.CHAT && !matches(run.chat))) {
                    stop("目标对话已改变。"); return;
                }
                if (DouyinAttachmentControls.albumVisible(root)) {
                    if (!DouyinAttachmentControls.openAlbum(root)) { stop("请在抖音打开相册。"); return; }
                    enter(run, Step.PICKER); return;
                }
                if (run.step == Step.CHAT && DouyinAttachmentControls.openMore(root)) {
                    enter(run, Step.MORE); return;
                }
                break;
            case PICKER:
                if (DouyinAttachmentControls.isPicker(root)) {
                    run.pickerWindow = root.getWindowId();
                    if (DouyinAttachmentControls.openFolders(root)) { enter(run, Step.FOLDERS); return; }
                } else if (root.getWindowId() != run.chat.editor.getWindowId()) {
                    stop("抖音未打开可识别的附件相册。"); return;
                }
                break;
            case FOLDERS:
                AccessibilityNodeInfo popup = folderPopup(run.pickerWindow);
                if (root.getWindowId() != run.pickerWindow
                        && (popup == null || root.getWindowId() != popup.getWindowId())) {
                    stop("相册页面已切换。"); return;
                }
                if (popup != null && SystemClock.uptimeMillis() >= run.nextScroll) {
                    if (DouyinAttachmentControls.pickFolder(popup, run.album)) { enter(run, Step.ALBUM); return; }
                    if (run.scrolls < 12 && DouyinAttachmentControls.scrollFoldersForward(popup)) {
                        run.scrolls++;
                        run.nextScroll = SystemClock.uptimeMillis() + 420;
                    }
                }
                break;
            case ALBUM:
                if (root.getWindowId() != run.pickerWindow) { stop("相册页面已切换。"); return; }
                if (DouyinAttachmentControls.selectOnlyGifOrImage(root, run.album, run.gif)) {
                    enter(run, Step.SELECTION); return;
                }
                break;
            case SELECTION:
                if (root.getWindowId() != run.pickerWindow) { stop("相册页面已切换。"); return; }
                if (DouyinAttachmentControls.selectedExactlyOne(root, run.album)) {
                    // Consume before the irreversible action. No timeout or event can repeat it.
                    stop(null);
                    boolean clicked = DouyinAttachmentControls.sendIfExactlyOne(root, run.album);
                    Log.d(TAG, "Native picker send action accepted=" + clicked);
                    toast(clicked ? "已点抖音的发送，请查看当前对话。" : "请在抖音核对选图后发送。");
                    return;
                }
                break;
        }
        main.postDelayed(tick, 180);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || !TextUtils.equals(event.getPackageName(), PACKAGE)) return;
        int type = event.getEventType();
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            CharSequence name = event.getClassName();
            if (name == null || !name.toString().endsWith("Activity")) return;
            navigation++;
            if (session != null && !((session.step == Step.PICKER || session.pickerWindow != -1)
                    && PICKER.contentEquals(name))) {
                stop("对话或相册已切换，快发已停止。");
            }
        } else if (type == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            navigation++;
            if (session != null && !expectedClick(session.step, event.getSource())) {
                stop("检测到其他操作，快发已停止。");
            }
        }
    }

    private static boolean expectedClick(Step step, AccessibilityNodeInfo source) {
        if (!belongs(source)) return false;
        String id = source.getViewIdResourceName();
        switch (step) {
            case MORE: return (PACKAGE + ":id/mlc").equals(id);
            case PICKER:
                AccessibilityNodeInfo parent = source.getParent();
                return id == null && parent != null && TextUtils.equals("android.widget.GridView", parent.getClassName());
            case FOLDERS: return (PACKAGE + ":id/2=0").equals(id);
            case ALBUM: return (PACKAGE + ":id/m0b").equals(id);
            case SELECTION: return (PACKAGE + ":id/pcz").equals(id);
            default: return false;
        }
    }

    @Override public void onInterrupt() { stop(null); }

    @Override public boolean onUnbind(Intent intent) {
        if (connected == this) connected = null;
        stop(null);
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() {
        if (connected == this) connected = null;
        stop(null);
        super.onDestroy();
    }
}
