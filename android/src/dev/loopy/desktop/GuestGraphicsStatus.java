package dev.loopy.desktop;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.json.JSONArray;
import org.json.JSONObject;

/** Read only the current session's app-UID graphics proof; no probe on UI refresh. */
final class GuestGraphicsStatus {
    static JSONObject read(Context context, String token) {
        if (token == null || !token.matches("[A-Za-z0-9-]{1,64}")) return new JSONObject();
        File path = new File(new File(context.getFilesDir(), "wayland"), "graphics-" + token + ".json");
        try {
            if (Files.isSymbolicLink(path.toPath()) || !path.isFile() || path.length() > 32768)
                return new JSONObject();
            byte[] data = new byte[32769];
            int size = 0;
            try (FileInputStream input = new FileInputStream(path)) {
                int count;
                while (size < data.length && (count = input.read(data, size, data.length - size)) > 0)
                    size += count;
            }
            if (size > 32768) return new JSONObject();
            JSONObject report = new JSONObject(new String(data, 0, size, StandardCharsets.UTF_8));
            if (!Integer.valueOf(1).equals(report.opt("schema"))
                || !Integer.valueOf(android.os.Process.myUid()).equals(report.opt("uid"))
                || !token.equals(report.optString("token"))) return new JSONObject();
            return report;
        } catch (Exception unavailable) { return new JSONObject(); }
    }

    static String describe(Context context, String token) {
        JSONObject report = read(context, token);
        if (!report.has("selected")) return "Linux GL: 현재 세션 검사 대기 · 기본 pixman/Cairo 출력";
        String selected = report.optString("selected");
        JSONArray providers = report.optJSONArray("providers");
        String proxy = "\nVirGL: 연결/렌더 검사 실패 시 CPU 경로 유지";
        if (providers != null) for (int i = 0; i < providers.length(); i++) {
            JSONObject provider = providers.optJSONObject(i);
            if (provider != null && "virpipe".equals(provider.optString("id"))
                && "ready".equals(provider.optString("status")) && Boolean.TRUE.equals(provider.opt("pixelVerified"))
                && provider.optString("renderer").toLowerCase(java.util.Locale.ROOT).startsWith("virgl"))
                proxy = "\nVirGL: 게스트 픽셀 검사 통과 · GUI/물리 GPU 확인 필요";
        }
        if (providers != null && ("llvmpipe".equals(selected) || "softpipe".equals(selected))) {
            for (int i = 0; i < providers.length(); i++) {
                JSONObject provider = providers.optJSONObject(i);
                if (provider != null && selected.equals(provider.optString("id"))
                    && "ready".equals(provider.optString("status")) && Boolean.TRUE.equals(provider.opt("pixelVerified"))
                    && provider.optString("renderer").toLowerCase(java.util.Locale.ROOT).startsWith(selected))
                    return "Linux GL: " + selected + " CPU 픽셀 검사 통과 · GUI 전달은 창 검사 필요" + proxy;
            }
        }
        return "Linux GL: 기본 pixman/Cairo · OpenGL 검사 실패, 대체 방법에서 조건 확인" + proxy;
    }
    private GuestGraphicsStatus() { }
}
