package org.omaroid.surface;

import android.content.pm.PackageManager;

public final class MainActivity extends SurfaceActivity {
    private SurfaceBridge bridge;

    @Override boolean prepareDisplay() {
        try {
            bridge = new SurfaceBridge(this, getPackageManager().getApplicationInfo("com.termux", 0).uid);
            notice("Surface UID: " + android.os.Process.myUid() + " · 뒤로: 데스크톱 설정");
            return true;
        } catch (PackageManager.NameNotFoundException ex) {
            notice("Termux를 먼저 설치해 주세요");
            finish();
            return false;
        }
    }

    @Override public void onDestroy() {
        if (bridge != null) bridge.close();
        super.onDestroy();
    }
}
