package dev.loopy.desktop;

import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;

/** Fixed launcher identity and new-task flags shared by blank and initial-URI launches. */
final class AndroidInsideLaunchIntent {
    static Intent create(AndroidInsideProtocol.Target target, String initialUrl) {
        Intent intent = initialUrl == null
            ? new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            : new Intent(Intent.ACTION_VIEW, Uri.parse(AndroidInsideUri.initial(target, initialUrl)))
                .addCategory(Intent.CATEGORY_BROWSABLE);
        return intent.setComponent(ComponentName.unflattenFromString(target.component))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
    }
    private AndroidInsideLaunchIntent() { }
}
