package dev.loopy.desktop;

import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;

/** Actual UID/PID and birth witnesses; never proc-directory ownership. */
final class AndroidInsideProc {
    private AndroidInsideProc() { }
    static long parseBirth(byte[] bytes, int pid) throws Exception {
        AndroidInsideDisplay.check(bytes.length > 0 && bytes.length <= 4096, "inside-peer-stat-size");
        String line = new String(bytes, StandardCharsets.US_ASCII).trim();
        int begin = line.indexOf(" ("), end = line.lastIndexOf(") ");
        AndroidInsideDisplay.check(begin > 0 && end > begin
            && Integer.parseInt(line.substring(0, begin)) == pid, "inside-peer-stat-pid");
        String[] fields = line.substring(end + 2).split(" +");
        AndroidInsideDisplay.check(fields.length >= 20 && fields[0].matches("[RSDTtWIP]")
            && fields[19].matches("[1-9][0-9]*"), "inside-peer-not-live");
        return Long.parseLong(fields[19]);
    }
    static long birth(int pid, int uid) throws Exception {
        AndroidInsideDisplay.check(pid > 0, "inside-peer-pid");
        String root = "/proc/" + pid + "/";
        parseIdentity(readProc(root + "status", 16384), pid, uid);
        long first = parseBirth(readProc(root + "stat", 4096), pid);
        parseIdentity(readProc(root + "status", 16384), pid, uid);
        long last = parseBirth(readProc(root + "stat", 4096), pid);
        AndroidInsideDisplay.check(first == last, "inside-peer-birth-changed"); return last;
    }
    /** proc directory ownership changes with dumpability; status Uid is the credential witness. */
    static void parseIdentity(byte[] bytes, int pid, int uid) throws Exception {
        AndroidInsideDisplay.check(bytes.length > 0 && bytes.length <= 16384 && pid > 0 && uid >= 0,
            "inside-peer-status-size");
        int pidRows = 0, tgidRows = 0, uidRows = 0;
        for (String line : new String(bytes, StandardCharsets.US_ASCII).split("\n")) {
            String[] values;
            if (line.startsWith("Uid:")) {
                uidRows++; values = line.substring(4).trim().split("\\s+");
                AndroidInsideDisplay.check(values.length == 4, "inside-peer-status-uid");
                for (String value : values) AndroidInsideDisplay.check(value.matches("[0-9]{1,10}")
                    && Long.parseLong(value) == uid, "inside-peer-status-uid");
            } else if (line.startsWith("Pid:") || line.startsWith("Tgid:")) {
                boolean isPid = line.startsWith("Pid:"); if (isPid) pidRows++; else tgidRows++;
                values = line.substring(isPid ? 4 : 5).trim().split("\\s+");
                AndroidInsideDisplay.check(values.length == 1 && values[0].matches("[1-9][0-9]{0,9}")
                    && Long.parseLong(values[0]) == pid, "inside-peer-status-pid");
            }
        }
        AndroidInsideDisplay.check(pidRows == 1 && tgidRows == 1 && uidRows == 1,
            "inside-peer-status-fields");
    }
    private static byte[] readProc(String path, int maximum) throws Exception {
        byte[] bytes = new byte[maximum + 1]; int count = 0;
        try (FileInputStream input = new FileInputStream(path)) {
            while (count < bytes.length) {
                int got = input.read(bytes, count, bytes.length - count);
                if (got == -1) break; count += got;
            }
        }
        AndroidInsideDisplay.check(count <= maximum, "inside-peer-proc-size");
        return java.util.Arrays.copyOf(bytes, count);
    }
}
