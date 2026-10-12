package dev.loopy.desktop;

/** Pure accepted-FD capability tests; root owns JVM/SDK/device execution. */
public final class AndroidInsideWindowRelayTests {
    private static int checks;
    private static final String TOKEN = "0123456789abcdef0123456789abcdef";
    private static final String OTHER = "ffffffffffffffffffffffffffffffff";
    private static AndroidInsideGrant grant() { return new AndroidInsideGrant("session-123", 10330, 91); }
    private static AndroidInsideGrant.Request request(AndroidInsideGrant grant) {
        return grant.authorize("session-123", 10330, 42, 999, 7, 2000, 42);
    }
    private static boolean allowed(AndroidInsideWindowRelay relay, String token, long now) {
        return relay.allowed("session-123", 10330, 42, 999, 7, token, 2000, 42, now);
    }
    private static void issue(AndroidInsideGrant grant, String token, long now) {
        grant.issue(request(grant), token, now);
    }
    private static void accept(AndroidInsideGrant grant, AndroidInsideWindowRelay relay, String token, long now) {
        issue(grant, token, now); check(relay.acknowledge(request(grant), token, now), "exact FD ACK rejected");
    }
    public static void main(String[] ignored) throws Exception {
        onlyAcknowledged(); exactActor(); lifetime(); capacity(); scopedRelease(); binderWire();
        System.out.println("PASS inside window relay: " + checks + " assertions");
    }
    private static void onlyAcknowledged() {
        AndroidInsideGrant grant = grant(); AndroidInsideWindowRelay relay = new AndroidInsideWindowRelay(grant);
        check(!allowed(relay, TOKEN, 1000), "authorize alone admitted focus");
        issue(grant, TOKEN, 1000);
        check(!allowed(relay, TOKEN, 1001), "unacknowledged FD admitted focus");
        check(!relay.acknowledge(request(grant), OTHER, 1001), "unknown ACK admitted");
        AndroidInsideGrant.Request wrong = grant.authorize("session-123", 10330, 43, 1000, 8, 2000, 43);
        check(!relay.acknowledge(wrong, TOKEN, 1001) && grant.pending() == 1, "wrong actor consumed ACK");
        check(relay.acknowledge(request(grant), TOKEN, 1002), "accepted FD did not bind actor");
        check(allowed(relay, TOKEN, 1003), "accepted actor denied");
        check(!relay.acknowledge(request(grant), TOKEN, 1003), "replayed ACK accepted");
        AndroidInsideGrant late = grant(); AndroidInsideWindowRelay retired = new AndroidInsideWindowRelay(late);
        issue(late, TOKEN, 1000);
        check(!retired.acknowledge(request(late), TOKEN, 6000) && !allowed(retired, TOKEN, 6000), "expired transfer admitted");
    }
    private static void exactActor() {
        AndroidInsideGrant grant = grant(); AndroidInsideWindowRelay relay = new AndroidInsideWindowRelay(grant);
        accept(grant, relay, TOKEN, 1000);
        denied(() -> relay.allowed("session-123", 10330, 42, 999, 7, TOKEN, 10330, 42, 1001));
        denied(() -> relay.allowed("session-123", 10330, 42, 999, 7, TOKEN, 2000, 43, 1001));
        denied(() -> relay.allowed("session-124", 10330, 42, 999, 7, TOKEN, 2000, 42, 1001));
        denied(() -> relay.allowed("session-123", 10331, 42, 999, 7, TOKEN, 2000, 42, 1001));
        check(!relay.allowed("session-123", 10330, 43, 999, 7, TOKEN, 2000, 43, 1001), "another shell PID admitted");
        check(!relay.allowed("session-123", 10330, 42, 1000, 7, TOKEN, 2000, 42, 1001), "another birth admitted");
        check(!relay.allowed("session-123", 10330, 42, 999, 8, TOKEN, 2000, 42, 1001), "another generation admitted");
        check(!allowed(relay, OTHER, 1001), "another connection admitted");
        check(allowed(relay, TOKEN, 1002), "foreign query damaged owner capability");
    }
    private static void lifetime() {
        AndroidInsideGrant grant = grant(); AndroidInsideWindowRelay relay = new AndroidInsideWindowRelay(grant);
        accept(grant, relay, TOKEN, 1000);
        long ttl = AndroidInsideWindowRelay.IDLE_TTL_MS;
        check(allowed(relay, TOKEN, 1000 + ttl - 1), "premature expiry");
        check(allowed(relay, TOKEN, 1000 + 2 * ttl - 2), "authenticated query did not renew");
        check(!allowed(relay, TOKEN, 1000 + 3 * ttl - 2), "idle deadline admitted");
        check(relay.size(1000 + 3 * ttl) == 0, "expired capability retained");
        accept(grant, relay, TOKEN, 1000 + 4 * ttl); relay.clear();
        check(!allowed(relay, TOKEN, 1001 + 4 * ttl), "session close retained capability");
        invalid(() -> allowed(relay, TOKEN, -1));
        invalid(() -> allowed(relay, TOKEN, Long.MAX_VALUE));
    }
    private static void capacity() {
        AndroidInsideGrant grant = grant(); AndroidInsideWindowRelay relay = new AndroidInsideWindowRelay(grant);
        for (int i = 0; i < 8; i++) accept(grant, relay, String.format("%032x", i), 1000);
        check(relay.size(1001) == 8, "active bound differs");
        issue(grant, OTHER, 1001);
        check(!relay.acknowledge(request(grant), OTHER, 1001) && grant.pending() == 1, "capacity consumed transfer");
        relay.clear(); check(relay.acknowledge(request(grant), OTHER, 1002), "capacity retirement prevented ACK");
    }
    private static void scopedRelease() {
        AndroidInsideGrant grant = grant(); AndroidInsideWindowRelay relay = new AndroidInsideWindowRelay(grant);
        accept(grant, relay, TOKEN, 1000); accept(grant, relay, OTHER, 1000);
        check(!relay.release("session-123", 10330, 42, 999, 8, TOKEN, 2000, 42, 1001), "foreign generation removed owner");
        check(relay.release("session-123", 10330, 42, 999, 7, TOKEN, 2000, 42, 1002), "exact actor release failed");
        check(!allowed(relay, TOKEN, 1003) && allowed(relay, OTHER, 1003), "release removed another connection");
        check(!relay.release("session-123", 10330, 42, 999, 7, TOKEN, 2000, 42, 1004), "released token replay admitted");
    }
    private static void binderWire() {
        check(AndroidInsideWindowRelay.transactionsAllowed(24, 3), "actual primary transaction pair rejected");
        check(!AndroidInsideWindowRelay.transactionsAllowed(26, 3), "startMovingTask admitted as getWindowId");
        check(!AndroidInsideWindowRelay.transactionsAllowed(24, 1), "focus registration admitted as query");
        check(!AndroidInsideWindowRelay.transactionsAllowed(0, 3), "invalid transaction admitted");
        check(AndroidInsideWindowRelay.focusReply(1, 0), "true reply rejected");
        check(!AndroidInsideWindowRelay.focusReply(0, 0), "false reply promoted");
        invalid(() -> AndroidInsideWindowRelay.focusReply(2, 0));
        invalid(() -> AndroidInsideWindowRelay.focusReply(-1, 0));
        invalid(() -> AndroidInsideWindowRelay.focusReply(1, 1));
        invalid(() -> AndroidInsideWindowRelay.focusReply(0, -1));
    }
    private static void check(boolean value, String reason) { checks++; if (!value) throw new AssertionError(reason); }
    private static void denied(Runnable task) {
        try { task.run(); throw new AssertionError("foreign Binder authority admitted"); }
        catch (SecurityException expected) { checks++; }
    }
    private static void invalid(Runnable task) {
        try { task.run(); throw new AssertionError("invalid monotonic clock admitted"); }
        catch (IllegalArgumentException expected) { checks++; }
    }
}
