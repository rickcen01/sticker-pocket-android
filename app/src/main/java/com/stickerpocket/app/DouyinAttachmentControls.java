package com.stickerpocket.app;

import android.graphics.Rect;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayDeque;
import java.util.List;

/** Accessibility controls observed in the Douyin 38.6 chat attachment picker. */
final class DouyinAttachmentControls {
    private static final String PACKAGE = "com.ss.android.ugc.aweme";
    private static final String PREFIX = PACKAGE + ":id/";
    private static final String ALL_PHOTOS = "所有照片";

    private DouyinAttachmentControls() {}

    private static boolean owned(AccessibilityNodeInfo node) {
        return node != null && TextUtils.equals(PACKAGE, node.getPackageName());
    }

    private static boolean visible(AccessibilityNodeInfo node) {
        return owned(node) && node.isVisibleToUser();
    }

    private static boolean idIs(AccessibilityNodeInfo node, String id) {
        return owned(node) && (PREFIX + id).equals(node.getViewIdResourceName());
    }

    private static boolean role(AccessibilityNodeInfo node, String simpleClass) {
        if (!owned(node) || node.getClassName() == null) return false;
        String name = node.getClassName().toString();
        return name.equals(simpleClass) || name.endsWith("." + simpleClass);
    }

    private static List<AccessibilityNodeInfo> byId(AccessibilityNodeInfo root, String id) {
        return root.findAccessibilityNodeInfosByViewId(PREFIX + id);
    }

    /** Only one visible, package-owned node with the given resource ID may satisfy the selector. */
    private static AccessibilityNodeInfo one(AccessibilityNodeInfo root, String id) {
        if (!owned(root)) return null;
        AccessibilityNodeInfo match = null;
        for (AccessibilityNodeInfo n : byId(root, id)) {
            if (!visible(n) || !idIs(n, id)) continue;
            if (match != null) return null;
            match = n;
        }
        return match;
    }

    private static boolean click(AccessibilityNodeInfo node) {
        return visible(node) && node.isEnabled() && node.isClickable()
                && node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    private static String panelLabel(AccessibilityNodeInfo node) {
        CharSequence description = node.getContentDescription();
        if (TextUtils.equals("更多面板", description)) return "更多面板";
        if (TextUtils.equals("关闭面板", description)) return "关闭面板";
        return null;
    }

    /** Bounds verify the semantic button belongs to the composer row; actions target the node. */
    private static boolean sameRow(AccessibilityNodeInfo field, AccessibilityNodeInfo button) {
        if (field == null || field.getWindowId() != button.getWindowId()) return false;
        Rect edit = new Rect(), toggle = new Rect();
        field.getBoundsInScreen(edit);
        button.getBoundsInScreen(toggle);
        if (edit.isEmpty() || toggle.isEmpty()) return false;
        int overlap = Math.min(edit.bottom, toggle.bottom) - Math.max(edit.top, toggle.top);
        return 2 * overlap >= Math.min(edit.height(), toggle.height());
    }

    static final class ChatControls {
        AccessibilityNodeInfo editor, button;
        private String label;
        private boolean ambiguous;
        String diagnostics;

        private void record(AccessibilityNodeInfo candidate, String meaning) {
            if (meaning == null) return;
            if (button != null && (!button.equals(candidate) || !meaning.equals(label))) ambiguous = true;
            button = candidate;
            label = meaning;
        }

        boolean recognized() { return editor != null && button != null && !ambiguous; }
    }

    static ChatControls chatControls(AccessibilityNodeInfo root, boolean diagnostic) {
        ChatControls chat = new ChatControls();
        if (!owned(root)) return chat;
        List<AccessibilityNodeInfo> edits = byId(root, "msg_et");
        List<AccessibilityNodeInfo> icons = byId(root, "dr-");
        List<AccessibilityNodeInfo> buttons = byId(root, "mlc");
        int visibleEdits = 0, imageRoles = 0, visibleIcons = 0, parentIds = 0, parentRoles = 0;
        int buttonRoles = 0, visibleButtons = 0, clickableButtons = 0;
        boolean iconLabel = false, parentLabel = false, buttonLabel = false, aligned = false;
        boolean iconMatched = false;
        for (AccessibilityNodeInfo edit : edits) {
            if (idIs(edit, "msg_et") && visible(edit)) {
                visibleEdits++;
                if (edits.size() == 1) chat.editor = edit;
            }
        }
        for (AccessibilityNodeInfo icon : icons) {
            if (!idIs(icon, "dr-") || !role(icon, "ImageView")) continue;
            imageRoles++;
            if (visible(icon)) visibleIcons++;
            AccessibilityNodeInfo parent = icon.getParent();
            if (!idIs(parent, "mlc")) continue;
            parentIds++;
            if (!role(parent, "Button")) continue;
            parentRoles++;
            String childMeaning = panelLabel(icon);
            String parentMeaning = panelLabel(parent);
            iconLabel |= childMeaning != null;
            parentLabel |= parentMeaning != null;
            if (!visible(icon) || !visible(parent) || !parent.isClickable() || !parent.isEnabled()) continue;
            iconMatched |= childMeaning != null || parentMeaning != null;
            chat.record(parent, childMeaning);
            chat.record(parent, parentMeaning);
        }
        for (AccessibilityNodeInfo button : buttons) {
            if (!idIs(button, "mlc") || !role(button, "Button")) continue;
            buttonRoles++;
            if (!visible(button)) continue;
            visibleButtons++;
            if (!button.isClickable() || !button.isEnabled()) continue;
            clickableButtons++;
            String meaning = panelLabel(button);
            if (meaning == null) continue;
            buttonLabel = true;
            if (!sameRow(chat.editor, button)) continue;
            aligned = true;
            chat.record(button, meaning);
        }
        if (diagnostic) {
            chat.diagnostics = " edit=" + edits.size() + "/" + visibleEdits
                    + " icon=" + icons.size() + "/" + imageRoles + "/" + visibleIcons
                    + " parentMlc=" + parentIds + "/" + parentRoles
                    + " mlc=" + buttons.size() + "/" + buttonRoles + "/" + visibleButtons + "/" + clickableButtons
                    + " iconLabel=" + iconLabel + " parentLabel=" + parentLabel
                    + " buttonLabel=" + buttonLabel + " iconMatched=" + iconMatched
                    + " aligned=" + aligned + " ambiguous=" + chat.ambiguous
                    + " toggle=" + (chat.button != null) + " chat=" + chat.recognized();
        }
        return chat;
    }

    /** Compare resource-name queries with a bounded tree sample. This probe never enables a match. */
    static String sampledIds(AccessibilityNodeInfo root) {
        if (!owned(root)) return " sampleNodes=0 sampleIds=0/0/0";
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        long until = SystemClock.uptimeMillis() + 60;
        int visited = 0, enqueued = 1, edits = 0, icons = 0, buttons = 0;
        while (!queue.isEmpty() && SystemClock.uptimeMillis() < until) {
            AccessibilityNodeInfo n = queue.removeFirst();
            if (!owned(n)) continue;
            visited++;
            if (idIs(n, "msg_et")) edits++;
            if (idIs(n, "dr-")) icons++;
            if (idIs(n, "mlc")) buttons++;
            if (role(n, "RecyclerView") || role(n, "ListView")) continue;
            for (int i = n.getChildCount() - 1; i >= 0 && enqueued < 96 && SystemClock.uptimeMillis() < until; i--) {
                AccessibilityNodeInfo child = n.getChild(i);
                enqueued++;
                if (child != null) queue.addLast(child);
            }
        }
        return " sampleNodes=" + visited + " sampleIds=" + edits + "/" + icons + "/" + buttons;
    }

    static boolean isChat(AccessibilityNodeInfo root) {
        return chatControls(root, false).recognized();
    }

    static boolean openMore(AccessibilityNodeInfo root) {
        ChatControls chat = chatControls(root, false);
        return chat.recognized() && "更多面板".equals(chat.label) && click(chat.button);
    }

    private static AccessibilityNodeInfo albumButton(AccessibilityNodeInfo root) {
        ChatControls chat = chatControls(root, false);
        if (!chat.recognized() || !"关闭面板".equals(chat.label)) return null;
        AccessibilityNodeInfo pager = one(root, "z61");
        if (!role(pager, "ViewPager")) return null;
        AccessibilityNodeInfo match = null;
        // Limit reads of menu text to the confirmed attachment pager.
        for (AccessibilityNodeInfo label : byId(pager, "244")) {
            if (!visible(label) || !idIs(label, "244") || !role(label, "TextView")
                    || !TextUtils.equals("相册", label.getText())) continue;
            AccessibilityNodeInfo entry = label.getParent();
            if (!visible(entry) || !role(entry, "ViewGroup") || !entry.isClickable()) continue;
            AccessibilityNodeInfo grid = entry.getParent();
            if (!role(grid, "GridView") || !pager.equals(grid.getParent())) continue;
            if (match != null) return null;
            match = entry;
        }
        return match;
    }

    static boolean albumVisible(AccessibilityNodeInfo root) {
        return albumButton(root) != null;
    }

    static boolean openAlbum(AccessibilityNodeInfo root) {
        return click(albumButton(root));
    }

    private static AccessibilityNodeInfo pickerTitle(AccessibilityNodeInfo root) {
        if (!role(one(root, "rln"), "RecyclerView")) return null;
        AccessibilityNodeInfo title = one(root, "2=0");
        if (title == null || TextUtils.isEmpty(title.getText())) return null;
        return title;
    }

    static boolean isPicker(AccessibilityNodeInfo root) {
        return pickerTitle(root) != null;
    }

    static boolean inAlbum(AccessibilityNodeInfo root, String name) {
        AccessibilityNodeInfo title = pickerTitle(root);
        return title != null && !TextUtils.isEmpty(name) && TextUtils.equals(name, title.getText());
    }

    static boolean openFolders(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo title = pickerTitle(root);
        if (title == null || !absent(root, "bke")) return false;
        String current = title.getText().toString();
        return (ALL_PHOTOS.equals(current) || isPocketAlbum(current)) && click(title);
    }

    private static AccessibilityNodeInfo direct(AccessibilityNodeInfo parent, String id) {
        if (!owned(parent)) return null;
        AccessibilityNodeInfo found = null;
        for (int i = 0; i < parent.getChildCount(); i++) {
            AccessibilityNodeInfo n = parent.getChild(i);
            if (!visible(n) || !idIs(n, id)) continue;
            if (found != null) return null;
            found = n;
        }
        return found;
    }

    private static AccessibilityNodeInfo folderList(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo list = one(root, "ce");
        return role(list, "RecyclerView") ? list : null;
    }

    static boolean foldersVisible(AccessibilityNodeInfo root) {
        return folderList(root) != null;
    }

    static boolean pickFolder(AccessibilityNodeInfo root, String name) {
        if (!isPocketAlbum(name)) return false;
        AccessibilityNodeInfo list = folderList(root);
        if (list == null) return false;
        AccessibilityNodeInfo match = null;
        for (AccessibilityNodeInfo label : byId(list, "m=h")) {
            if (!visible(label) || !idIs(label, "m=h") || !role(label, "TextView")
                    || !TextUtils.equals(name, label.getText())) continue;
            AccessibilityNodeInfo row = label.getParent();
            if (!idIs(row, "m0b") || !role(row, "ViewGroup") || !list.equals(row.getParent())
                    || !label.equals(direct(row, "m=h")) || !role(direct(row, "m3y"), "ImageView")) {
                return false;
            }
            AccessibilityNodeInfo count = direct(row, "37r");
            if (!role(count, "TextView") || !TextUtils.equals("1", count.getText()) || match != null) {
                return false;
            }
            match = row;
        }
        return click(match);
    }

    static boolean scrollFoldersForward(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo list = folderList(root);
        return list != null && list.isScrollable()
                && list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
    }

    private static boolean absent(AccessibilityNodeInfo root, String id) {
        if (!owned(root)) return false;
        for (AccessibilityNodeInfo node : byId(root, id)) {
            if (visible(node) && idIs(node, id)) return false;
        }
        return true;
    }

    private static boolean isPocketAlbum(String name) {
        return name != null && name.matches("SP-[A-Z2-9]{12}");
    }

    /** A single adapter child in the verified dedicated album. A partial viewport is insufficient. */
    private static AccessibilityNodeInfo onlyTile(AccessibilityNodeInfo root, String name) {
        if (!isPocketAlbum(name) || !inAlbum(root, name)) return null;
        AccessibilityNodeInfo grid = one(root, "rln");
        if (!role(grid, "RecyclerView") || grid.getChildCount() != 1) return null;
        if (grid.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
                || grid.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)) {
            return null;
        }
        AccessibilityNodeInfo frame = grid.getChild(0);
        if (!visible(frame) || !role(frame, "FrameLayout")) return null;
        AccessibilityNodeInfo thumb = one(frame, "bz");
        AccessibilityNodeInfo check = one(frame, "pcz");
        AccessibilityNodeInfo order = one(frame, "4vm");
        return role(thumb, "ImageView") && thumb.isClickable()
                && role(check, "DmtTextView") && check.isClickable()
                && role(order, "TextView") ? frame : null;
    }

    private static boolean matchesFormat(AccessibilityNodeInfo tile, boolean gif) {
        if (!gif) return absent(tile, "l=3");
        AccessibilityNodeInfo badge = one(tile, "l=3");
        return role(badge, "TextView") && TextUtils.equals("GIF", badge.getText());
    }

    static boolean selectOnlyGifOrImage(AccessibilityNodeInfo root, String name, boolean isGif) {
        AccessibilityNodeInfo tile = onlyTile(root, name);
        if (tile == null || !matchesFormat(tile, isGif)
                || !absent(root, "bke") || !absent(tile, "k=n")) return false;
        AccessibilityNodeInfo order = one(tile, "4vm");
        AccessibilityNodeInfo check = one(tile, "pcz");
        return order != null && TextUtils.isEmpty(order.getText()) && check != null
                && TextUtils.equals("未选中/复选框", check.getContentDescription()) && click(check);
    }

    private static AccessibilityNodeInfo verifiedSend(AccessibilityNodeInfo root, String name) {
        AccessibilityNodeInfo tile = onlyTile(root, name);
        if (tile == null || one(tile, "k=n") == null) return null;
        // The checkbox description stays "未选中/复选框" after selection on 38.6.
        AccessibilityNodeInfo order = one(tile, "4vm");
        if (order == null || !TextUtils.equals("1", order.getText())) return null;
        AccessibilityNodeInfo send = one(root, "bke");
        if (!role(send, "Button") || !send.isEnabled() || !send.isClickable()
                || !TextUtils.equals("发送(1)", send.getText())) return null;
        AccessibilityNodeInfo bar = one(root, "o82");
        return role(bar, "ViewGroup") && bar.equals(send.getParent()) ? send : null;
    }

    static boolean selectedExactlyOne(AccessibilityNodeInfo root, String name) {
        return verifiedSend(root, name) != null;
    }

    static boolean sendIfExactlyOne(AccessibilityNodeInfo root, String name) {
        return click(verifiedSend(root, name));
    }
}
