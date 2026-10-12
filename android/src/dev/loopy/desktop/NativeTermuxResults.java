package dev.loopy.desktop;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import org.json.JSONObject;
import org.json.JSONTokener;
import java.util.HashMap;
import java.util.Map;

/** Receives only explicitly addressed PendingIntent responses for the current request. */
public final class NativeTermuxResults extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        NativeTermuxProtocol.Request request = NativeTermuxBridge.current(context);
        if (request == null || intent == null || !request.id.equals(intent.getStringExtra("request"))
            || intent.getData() == null || !intent.getData().toString().equals("loopy-termux://result/" + request.id)
            || !"pending".equals(NativeTermuxBridge.state(context).getString("status", ""))) return;
        NativeTermuxProtocol.Outcome outcome;
        String stdout = "";
        try {
            Bundle result = intent.getBundleExtra("result");
            if (result == null || !(result.get("err") instanceof Integer) || !(result.get("exitCode") instanceof Integer))
                throw new IllegalArgumentException("Missing execution result");
            stdout = result.getString("stdout", "");
            if (stdout.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 16384)
                throw new IllegalArgumentException("Oversized result");
            long original = Long.parseLong(result.getString("stdout_original_length", "-1"));
            JSONTokener parser = new JSONTokener(stdout);
            Object value = parser.nextValue();
            if (!(value instanceof JSONObject) || parser.nextClean() != 0) throw new IllegalArgumentException("Malformed result");
            JSONObject json = (JSONObject) value;
            Map<String, Object> body = new HashMap<>();
            for (String key : new String[]{"schema", "action", "request", "status", "uid", "display", "xReady", "wmReady", "reason"})
                body.put(key, json.opt(key));
            outcome = NativeTermuxProtocol.accept(request, intent.getStringExtra("request"), result.getInt("err"),
                result.getInt("exitCode"), original, stdout, body, System.currentTimeMillis());
        } catch (Exception malformed) { outcome = NativeTermuxProtocol.failed("Termux 응답이 없거나 올바르지 않습니다. 준비 상태를 확인하세요."); }
        NativeTermuxBridge.state(context).edit().putString("status", outcome.status).putString("message", outcome.message)
            .putString("display", outcome.display).putString("report", outcome.ok ? stdout : "")
            .putLong("verifiedAt", outcome.ok && "ready".equals(outcome.status) ? System.currentTimeMillis() : -1).apply();
        if (outcome.ok && "stopped".equals(outcome.status)) NativeTermuxBridge.nativeInputOwner(context, false);
    }
}
