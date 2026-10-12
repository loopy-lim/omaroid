package dev.loopy.desktop;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.view.accessibility.AccessibilityManager;

/** Policy and declared-capability checks; injected keys do not prove physical priority. */
final class InputPriorityTests {
    private final Context context;
    InputPriorityTests(Context context) { this.context = context; }

    void serviceDeclaresPreDispatchKeyCapability() {
        AccessibilityManager manager = (AccessibilityManager) context.getSystemService(Context.ACCESSIBILITY_SERVICE);
        require(manager != null, "AccessibilityManager unavailable");
        AccessibilityServiceInfo own = null;
        for (AccessibilityServiceInfo info : manager.getInstalledAccessibilityServiceList()) {
            if (info.getResolveInfo() != null && info.getResolveInfo().serviceInfo != null
                    && InputPriorityService.class.getName().equals(info.getResolveInfo().serviceInfo.name)) {
                own = info; break;
            }
        }
        require(own != null, "input accessibility service not registered");
        require((own.getCapabilities() & AccessibilityServiceInfo.CAPABILITY_CAN_REQUEST_FILTER_KEY_EVENTS) != 0,
            "manifest lacks key filtering capability");
        require((own.flags & AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS) != 0,
            "service does not request key filtering");
    }

    void capturedChordRemainsBalancedAcrossFocusLoss() {
        KeyCapturePolicy policy = new KeyCapturePolicy();
        require(policy.capture(3, 117, true, true, true), "Meta down was not captured");
        require(policy.held(3, 117), "Meta hold identity lost");
        require(policy.capture(3, 117, true, false, false), "repeat leaked after focus loss");
        require(policy.capture(3, 117, false, false, false), "Meta up leaked after focus loss");
        require(!policy.held(3, 117), "Meta release left stale hold");
        require(!policy.capture(3, 117, false, false, false), "late up consumed twice");
    }

    void unhandledAndOtherDeviceKeysPassThrough() {
        KeyCapturePolicy policy = new KeyCapturePolicy();
        require(!policy.capture(3, 4, true, true, false), "unhandled Back down captured");
        require(!policy.capture(3, 4, false, true, false), "unhandled Back up captured");
        require(policy.capture(3, 29, true, true, true), "device 3 key not captured");
        require(!policy.capture(4, 29, false, true, false), "other device up captured");
        require(policy.held(3, 29), "other device release cleared first device");
        policy.clear();
        require(!policy.held(3, 29), "policy clear retained key");
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
