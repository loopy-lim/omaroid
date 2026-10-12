package dev.loopy.desktop;

import android.app.Instrumentation;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.function.BooleanSupplier;

/** Actual DocumentsUI keyboard activation; contains no fake document grant or shell identity. */
final class OmarchyFullPickerDriver {
    private final Instrumentation owner;
    OmarchyFullPickerDriver(Instrumentation owner) { this.owner = owner; }
    void select(String title, BooleanSupplier resumed) throws Exception {
        android.accessibilityservice.AccessibilityServiceInfo info = owner.getUiAutomation().getServiceInfo();
        info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            | android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        owner.getUiAutomation().setServiceInfo(info);
        long end = android.os.SystemClock.elapsedRealtime() + 15000;
        boolean selected = false;
        while (android.os.SystemClock.elapsedRealtime() < end) {
            AccessibilityNodeInfo root = root();
            if (clickProvider(root, title)) { selected = true; break; }
            clickLabel(root, "Show roots"); Thread.sleep(100);
        }
        require(selected, "actual complete image provider row selected");
        end = android.os.SystemClock.elapsedRealtime() + 15000;
        while (android.os.SystemClock.elapsedRealtime() < end) {
            if (resumed.getAsBoolean()) return;
            AccessibilityNodeInfo root = root();
            if (!hasText(root, "Open from")) {
                AccessibilityNodeInfo item = file(root);
                if (item != null && (item.isFocused() || item.performAction(AccessibilityNodeInfo.ACTION_FOCUS))) {
                    long now = android.os.SystemClock.uptimeMillis();
                    owner.getUiAutomation().injectInputEvent(new android.view.KeyEvent(now, now,
                        android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER, 0), true);
                    owner.getUiAutomation().injectInputEvent(new android.view.KeyEvent(now, now + 20,
                        android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER, 0), true);
                    Thread.sleep(300);
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("actual complete image DocumentsUI result");
    }
    private AccessibilityNodeInfo root() {
        owner.getUiAutomation().clearCache(); return owner.getUiAutomation().getRootInActiveWindow();
    }
    private boolean clickProvider(AccessibilityNodeInfo root, String title) {
        if (root == null) return false;
        for (AccessibilityNodeInfo text : root.findAccessibilityNodeInfosByText(title)) {
            if (!title.contentEquals(text.getText() == null ? "" : text.getText())) continue;
            for (AccessibilityNodeInfo node = text; node != null; node = node.getParent()) {
                if (node.isVisibleToUser() && node.isEnabled() && node.isClickable() && hasText(node, "0 B free")
                        && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
            }
        }
        return false;
    }
    private boolean clickLabel(AccessibilityNodeInfo root, String label) {
        if (root == null) return false;
        if (root.isVisibleToUser() && root.isClickable()
                && label.contentEquals(root.getContentDescription() == null ? "" : root.getContentDescription())
                && root.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
        for (int i = 0; i < root.getChildCount(); i++) if (clickLabel(root.getChild(i), label)) return true;
        return false;
    }
    private AccessibilityNodeInfo file(AccessibilityNodeInfo node) {
        if (node == null) return null;
        String id = node.getViewIdResourceName();
        if (id != null && id.endsWith(":id/item_root") && node.isVisibleToUser() && node.isEnabled()
                && hasText(node, OmarchyFullDocumentsProvider.FILE)) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo item = file(node.getChild(i)); if (item != null) return item;
        }
        return null;
    }
    private boolean hasText(AccessibilityNodeInfo node, String text) {
        if (node == null) return false;
        if (text.contentEquals(node.getText() == null ? "" : node.getText())) return true;
        for (int i = 0; i < node.getChildCount(); i++) if (hasText(node.getChild(i), text)) return true;
        return false;
    }
    static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
