package dev.loopy.desktop;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** First fixed native failure only. No ordinary stderr, paths, input or exception messages survive. */
public final class AndroidInsideChildDiagnostic {
    private static final int MAX_LINE_BYTES = 192;
    private static final Set<String> STAGES = words(
        "BOOTSTRAP HELLO PEER_CHECK CLIENT_READ CLIENT_ADMISSION FRAME_RETIREMENT "
        + "TARGET_RESOLVE TASK_OBSERVE POLICY_ADMISSION OPEN_DISPLAY OPEN_LAUNCH OPEN_ACK "
        + "INPUT_RETIRE RESIZE FOCUS_ON FOCUS_OFF INPUT_APPLY COMMAND_COMMIT CAPTURE "
        + "FRAME_PREPARE FRAME_OBSERVE FRAME_WRITE SOCKET_POLL CLOSE CLOSE_FRAME "
        + "CLEANUP_INPUT CLEANUP_TASK CLEANUP_DISPLAY CLEANUP_FOCUS");
    private static final Set<String> REASONS = words(
        "inside-arguments inside-button-state inside-close-frame-timeout inside-connection-stopped "
        + "inside-default-display-denied inside-display-create inside-display-identity inside-display-not-empty "
        + "inside-display-owner inside-flag-unavailable inside-focus-timeout inside-foreign-task "
        + "inside-focus-scope inside-focus-shape inside-focus-foreign-window inside-focus-ambiguous "
        + "inside-focus-window-token inside-focus-window-owner inside-focus-window-type inside-focus-window-flags "
        + "inside-focus-shell inside-focus-api inside-focus-service inside-focus-method "
        + "inside-focus-lifecycle inside-focus-cleanup inside-focus-service-info "
        + "inside-focus-missing-display inside-focus-empty-list inside-focus-own-window-absent "
        + "inside-focus-own-window-unfocused inside-focus-observation-changed "
        + "inside-focus-result-scope-changed inside-focus-result-unavailable "
        + "inside-task-unclaimed inside-display-cleanup-unconfirmed "
        + "inside-foreign-top inside-frame-release inside-frame-release-timeout inside-frame-resized "
        + "inside-grant-fd inside-grant-shape inside-grant-token inside-host-package "
        + "inside-image-layout inside-image-stride inside-input-cleanup-pending inside-input-focus "
        + "inside-input-focus-changed inside-input-rejected inside-input-retirement-unconfirmed inside-input-target "
        + "inside-key-repeat-limit inside-key-state inside-launch-rejected inside-launch-timeout "
        + "inside-open-timeout inside-owned-fd inside-packet-size inside-packet-timeout "
        + "inside-peer-birth-changed inside-peer-credentials inside-peer-eof inside-peer-not-live "
        + "inside-peer-pid inside-peer-proc-size inside-peer-replaced inside-peer-socket "
        + "inside-peer-stat-pid inside-peer-stat-size inside-peer-status-fields inside-peer-status-pid "
        + "inside-peer-status-size inside-peer-status-uid inside-provider-method inside-provider-missing "
        + "inside-provider-unavailable inside-remove-rejected inside-remove-timeout inside-resize-epoch "
        + "inside-send-eof inside-send-timeout inside-shell-attribution inside-shell-birth "
        + "inside-socket-error inside-target-component inside-target-identity inside-target-launcher "
        + "inside-target-permission inside-target-user inside-task-gone inside-task-identity "
        + "inside-task-unavailable inside-window-already-open "
        + "target-TARGET_UNSUPPORTED target-TARGET_CHANGED target-SNAPSHOT_UNAVAILABLE target-TASK_CONFLICT "
        + "target-LAUNCH_UNCONFIRMED target-PRIOR_TASK target-TASK_CHANGED "
        + "policy-MALFORMED policy-UNAUTHENTICATED policy-SESSION_MISMATCH policy-STALE_SEQUENCE "
        + "policy-TARGET_UNAVAILABLE policy-TASK_MISMATCH policy-GEOMETRY_MISMATCH policy-FOCUS_REQUIRED "
        + "policy-INPUT_REJECTED policy-FRAME_PENDING policy-CLEANUP_PENDING policy-HOST_UNAVAILABLE "
        + "policy-OPERATION_PENDING platform-security-denied platform-reflection-unavailable "
        + "platform-illegal-state platform-argument platform-io platform-errno platform-exception platform-cause-depth");
    private static Set<String> words(String value) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(value.split(" "))));
    }
    public static final class Record {
        public final String stage, reason;
        public final long sequence;
        public Record(String stage, String reason, long sequence) {
            if (!STAGES.contains(stage) || !REASONS.contains(reason) || sequence < 0)
                throw new IllegalArgumentException("inside-child-diagnostic");
            this.stage = stage; this.reason = reason; this.sequence = sequence;
        }
    }
    /** Retained Process identity, not a new assertion that the process is alive. */
    public static final class Snapshot {
        public final boolean available;
        public final int pid;
        public final long birth, generation;
        public final Record failure;
        public Snapshot(boolean available, int pid, long birth, long generation, Record failure) {
            if (generation <= 0 || (available ? pid <= 0 || birth <= 0 : pid != 0 || birth != 0 || failure != null))
                throw new IllegalArgumentException("inside-child-diagnostic-scope");
            this.available = available; this.pid = pid; this.birth = birth;
            this.generation = generation; this.failure = failure;
        }
        public boolean matches(int expectedPid, long expectedBirth, long expectedGeneration) {
            return available && pid == expectedPid && birth == expectedBirth && generation == expectedGeneration;
        }
    }
    public static Snapshot unavailable(long generation) { return new Snapshot(false, 0, 0, generation, null); }
    public static final class Scanner {
        private final byte[] line = new byte[MAX_LINE_BYTES];
        private int size;
        private boolean dropping;
        private Record first;
        public synchronized Record first() { return first; }
        public synchronized void finish() {
            Arrays.fill(line, (byte) 0); size = 0; dropping = false;
        }
        public synchronized void accept(byte[] bytes, int offset, int length) {
            if (bytes == null || offset < 0 || length < 0 || offset > bytes.length - length)
                throw new IllegalArgumentException("inside-child-diagnostic-chunk");
            if (first != null) return;
            for (int end = offset + length; offset < end; offset++) {
                int value = bytes[offset] & 255;
                if (value == '\n') {
                    if (!dropping) first = parse(line, size);
                    Arrays.fill(line, (byte) 0); size = 0; dropping = false;
                    if (first != null) return;
                } else if (!dropping) {
                    if (value < 32 || value > 126 || size == MAX_LINE_BYTES - 1) {
                        Arrays.fill(line, (byte) 0); size = 0; dropping = true;
                    }
                    else line[size++] = (byte) value;
                }
            }
        }
        private static Record parse(byte[] bytes, int size) {
            String value = new String(bytes, 0, size, StandardCharsets.US_ASCII);
            String prefix = "LOOPY_INSIDE_FAILURE stage=";
            if (!value.startsWith(prefix)) return null;
            int reasonAt = value.indexOf(" reason=", prefix.length());
            int sequenceAt = value.indexOf(" sequence=", reasonAt + 8);
            if (reasonAt < 0 || sequenceAt < 0) return null;
            String number = value.substring(sequenceAt + 10);
            if (!number.matches("0|[1-9][0-9]{0,18}")) return null;
            try {
                return new Record(value.substring(prefix.length(), reasonAt),
                    value.substring(reasonAt + 8, sequenceAt), Long.parseLong(number));
            } catch (IllegalArgumentException invalid) { return null; }
        }
    }
    private AndroidInsideChildDiagnostic() { }
}
