package dev.loopy.desktop;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;

/** Fixed commands and independently checked results across the companion UID boundary. */
final class NativeTermuxProtocol {
    static final String PACKAGE = "com.termux";
    static final String X11_PACKAGE = "com.termux.x11";
    static final String PERMISSION = "com.termux.permission.RUN_COMMAND";
    static final String PYTHON = "/data/data/com.termux/files/usr/bin/python3";
    static final String HELPER = "/data/data/com.termux/files/home/.local/share/loopy-native/runtime.py";
    static final long TIMEOUT_MS = 90000;

    static final class Request {
        final String action, id;
        final int uid;
        final long startedAt;
        Request(String action, String id, int uid, long startedAt) {
            if (!Arrays.asList("start", "stop", "doctor", "input", "restore").contains(action)
                || id == null || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                || uid < 10000 || startedAt < 0) throw new IllegalArgumentException("Invalid companion request");
            this.action = action; this.id = id; this.uid = uid; this.startedAt = startedAt;
        }
        String[] arguments() { return new String[]{HELPER, action, id}; }
    }
    static final class Outcome {
        final boolean ok;
        final String status, message, display;
        Outcome(boolean ok, String status, String message, String display) {
            this.ok = ok; this.status = status; this.message = message; this.display = display;
        }
    }
    static Outcome failed(String message) { return new Outcome(false, "failed", bounded(message), ""); }
    static boolean expired(Request request, long now) {
        return now < request.startedAt || now - request.startedAt > TIMEOUT_MS;
    }
    static Outcome accept(Request request, String callbackId, int error, int exitCode,
                          long originalLength, String stdout, Map<String, Object> body, long now) {
        if (request == null || !request.id.equals(callbackId) || expired(request, now))
            return failed("현재 요청과 일치하지 않거나 응답 시간이 초과됐습니다.");
        if (error != -1 || exitCode != 0) return failed("Termux 명령이 실패했습니다. 설치와 외부 앱 연결 설정을 확인하세요.");
        if (stdout == null || stdout.getBytes(StandardCharsets.UTF_8).length > 16384
            || originalLength != stdout.length()) return failed("Termux 응답이 잘렸거나 너무 큽니다.");
        if (body == null || !integer(body.get("schema"), 1) || !integer(body.get("uid"), request.uid)
            || !request.id.equals(body.get("request")) || !request.action.equals(body.get("action")))
            return failed("Termux 응답의 사용자·요청 식별자가 일치하지 않습니다.");
        String status = string(body.get("status"));
        if (status.equals("failed")) return failed("네이티브 실행 실패: " + string(body.get("reason")));
        String display = string(body.get("display"));
        if (status.equals("ready") && (request.action.equals("start") || request.action.equals("doctor"))) {
            if (!Boolean.TRUE.equals(body.get("xReady")) || !Boolean.TRUE.equals(body.get("wmReady"))
                || !display.matches(":(?:[2-9][0-9])")) return failed("X11 화면과 창 관리자 준비가 확인되지 않았습니다.");
            return new Outcome(true, status, "네이티브 X11·창 관리자 준비됨 · 화면과 입력 확인", display);
        }
        if (status.equals("stopped") && (request.action.equals("stop") || request.action.equals("doctor")))
            return new Outcome(true, status, "네이티브 세션이 실행 중이지 않습니다.", "");
        if (request.action.equals("input") && status.equals("applied"))
            return new Outcome(true, status, "X11 입력 설정 적용됨 · Esc로 포인터 반납", display);
        if (request.action.equals("restore") && status.equals("restored"))
            return new Outcome(true, status, "Loopy가 변경한 X11 입력 설정을 복원했습니다.", display);
        return failed("현재 명령에 맞는 응답 상태가 아닙니다.");
    }
    private static boolean integer(Object value, int expected) {
        return (value instanceof Integer || value instanceof Long) && ((Number) value).longValue() == expected;
    }
    private static String string(Object value) { return value instanceof String ? (String) value : ""; }
    private static String bounded(String text) {
        return text == null ? "" : text.substring(0, Math.min(256, text.length()));
    }
}
