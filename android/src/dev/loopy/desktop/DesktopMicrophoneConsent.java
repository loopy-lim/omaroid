package dev.loopy.desktop;

import android.app.Activity;
import android.content.Intent;

/** A native menu click opens consent; an Intent never enables microphone capture. */
final class DesktopMicrophoneConsent {
    static void open(Activity activity) {
        activity.startActivity(new Intent(activity, DesktopMicrophoneConsentActivity.class));
    }
    private DesktopMicrophoneConsent() { }
}
