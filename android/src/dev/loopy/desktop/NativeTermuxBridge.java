package dev.loopy.desktop;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import java.util.UUID;

/** Explicit command handoff; preparation and verified execution are distinct states. */
final class NativeTermuxBridge {
    static SharedPreferences state(Context context) { return context.getSharedPreferences("native-termux", 0); }
    static boolean nativeInputOwner(Context context) { return state(context).getBoolean("nativeInputOwner", false); }
    static void nativeInputOwner(Context context, boolean value) {
        state(context).edit().putBoolean("nativeInputOwner", value).apply();
        InputPriorityService.refreshSources();
    }
    static boolean installed(Context context, String packageName) {
        try { context.getPackageManager().getApplicationInfo(packageName, 0); return true; }
        catch (PackageManager.NameNotFoundException unavailable) { return false; }
    }
    static boolean permitted(Context context) {
        return context.checkSelfPermission(NativeTermuxProtocol.PERMISSION) == PackageManager.PERMISSION_GRANTED;
    }
    static void release(Activity activity) {
        if (activity instanceof MainActivity) ((MainActivity) activity).terminalSurface().releaseInput();
    }
    static void panel(Activity activity) {
        release(activity);
        activity.startActivity(new Intent(activity, NativeDesktopActivity.class));
    }
    static NativeTermuxProtocol.Request current(Context context) {
        SharedPreferences p = state(context);
        try {
            return new NativeTermuxProtocol.Request(p.getString("action", ""), p.getString("request", ""),
                p.getInt("uid", -1), p.getLong("started", -1));
        } catch (IllegalArgumentException | ClassCastException invalid) { return null; }
    }
    static String run(Activity activity, String action) {
        release(activity);
        if (!installed(activity, NativeTermuxProtocol.PACKAGE) || !installed(activity, NativeTermuxProtocol.X11_PACKAGE))
            return "Termux와 Termux:X11을 먼저 설치하세요. 내장 데스크톱은 계속 사용할 수 있습니다.";
        if (!permitted(activity)) return "Loopy 앱 정보에서 Termux 명령 실행 권한을 허용하세요.";
        try {
            int uid = activity.getPackageManager().getApplicationInfo(NativeTermuxProtocol.PACKAGE, 0).uid;
            NativeTermuxProtocol.Request request = new NativeTermuxProtocol.Request(action, UUID.randomUUID().toString(),
                uid, System.currentTimeMillis());
            Intent response = new Intent(activity, NativeTermuxResults.class)
                .setAction("dev.loopy.desktop.TERMUX_RESULT")
                .setData(Uri.parse("loopy-termux://result/" + request.id)).putExtra("request", request.id);
            int flags = PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_CANCEL_CURRENT;
            if (android.os.Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
            PendingIntent callback = PendingIntent.getBroadcast(activity, request.id.hashCode(), response, flags);
            SharedPreferences p = state(activity);
            p.edit().putString("request", request.id).putString("action", action).putInt("uid", uid)
                .putLong("started", request.startedAt).putString("status", "pending")
                .putString("message", "Termux 명령을 요청했습니다. 실제 준비 결과를 기다립니다.")
                .remove("report").remove("display").apply();
            ComponentName component = activity.startService(command(request, callback));
            if (component == null) throw new IllegalStateException("Termux command service unavailable");
            return "";
        } catch (Exception failure) {
            state(activity).edit().putString("status", "failed").putString("message",
                "Termux 실행 요청이 실패했습니다. 설치·권한·외부 앱 연결을 확인하세요.").apply();
            return "Termux 실행 요청을 전달할 수 없습니다. 준비 항목을 확인하세요.";
        }
    }
    static Intent command(NativeTermuxProtocol.Request request, PendingIntent callback) {
        return new Intent("com.termux.RUN_COMMAND").setClassName("com.termux", "com.termux.app.RunCommandService")
            .putExtra("com.termux.RUN_COMMAND_PATH", NativeTermuxProtocol.PYTHON)
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", request.arguments())
            .putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            .putExtra("com.termux.RUN_COMMAND_COMMAND_LABEL", "Loopy native desktop")
            .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", callback);
    }
    static String openDisplay(Activity activity) {
        SharedPreferences p = state(activity);
        long verified = p.getLong("verifiedAt", -1), now = System.currentTimeMillis();
        if (!"ready".equals(p.getString("status", "")) || verified < 0 || now < verified || now - verified > 10000)
            return "상태 검사로 현재 실행 중인 세션을 확인한 뒤 화면을 여세요.";
        release(activity);
        boolean previous = nativeInputOwner(activity);
        try {
            nativeInputOwner(activity, true);
            activity.startActivity(new Intent(Intent.ACTION_MAIN)
                .setClassName("com.termux.x11", "com.termux.x11.MainActivity")
                .setData(Uri.parse("termux-x11-window://loopy-native"))
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            return "";
        } catch (Exception unavailable) {
            nativeInputOwner(activity, previous);
            return "Termux:X11 화면을 열 수 없습니다. 설치 상태를 확인하세요.";
        }
    }
    static void expire(Context context) {
        NativeTermuxProtocol.Request request = current(context);
        if (request != null && "pending".equals(state(context).getString("status", ""))
            && NativeTermuxProtocol.expired(request, System.currentTimeMillis()))
            state(context).edit().putString("status", "failed").putString("message",
                "응답 시간이 초과됐습니다. Termux의 외부 앱 연결 설정을 확인하고 상태 검사를 실행하세요.").apply();
    }
}
