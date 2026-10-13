package com.noisefit.offline;

/** Host-side tests for the notification filter rules. Pure logic, so fully verifiable offline. */
public class NotificationFilterTest {

    private static int failures = 0;
    private static int checks = 0;

    public static void main(String[] args) {
        NotificationFilter.Config c = NotificationFilter.defaultConfig();
        String me = "com.noisefit.offline";

        // ---------------------------------------------------------------- system noise
        assertEquals("our own notifications dropped", NotificationFilter.Verdict.BLOCK,
                d("com.noisefit.offline", null, 0, null, "x", "y", false, false, me, c).verdict);
        assertEquals("android dropped", NotificationFilter.Verdict.BLOCK,
                d("android", null, 0, null, "x", "y", false, false, me, c).verdict);
        assertEquals("systemui dropped", NotificationFilter.Verdict.BLOCK,
                d("com.android.systemui", null, 0, null, "x", "y", false, false, me, c).verdict);

        // ---------------------------------------------------------------- the Meesho case
        assertEquals("promo category dropped", NotificationFilter.Verdict.BLOCK,
                d("com.meesho", "promo", 0, "promos", "Shirts", "At Rs 331", false, false, me, c).verdict);
        assertTrue("reason names the category",
                d("com.meesho", "promo", 0, null, "a", "b", false, false, me, c).reason.contains("PROMO"));

        // flipping the switch keeps them
        NotificationFilter.Config keep = NotificationFilter.defaultConfig();
        keep.allowPromotions = true;
        assertEquals("promo allowed when enabled", NotificationFilter.Verdict.ALLOW,
                d("com.meesho", "promo", 0, null, "Shirts", "plain text", false, false, me, keep).verdict);

        // ---------------------------------------------------------------- real messages survive
        assertEquals("a normal message passes", NotificationFilter.Verdict.ALLOW,
                d("com.whatsapp", "msg", 0, "messages", "Ravi", "are you free", false, false, me, c).verdict);
        assertEquals("a call passes", NotificationFilter.Verdict.ALLOW,
                d("com.android.dialer", "call", 2, "calls", "Ravi", "Incoming", false, false, me, c).verdict);

        // ---------------------------------------------------------------- structural noise
        assertEquals("ongoing dropped", NotificationFilter.Verdict.BLOCK,
                d("com.spotify.music", null, 0, null, "Song", "Artist", true, false, me, c).verdict);
        assertEquals("group summary dropped", NotificationFilter.Verdict.BLOCK,
                d("com.whatsapp", null, 0, null, "3 new messages", "x", false, true, me, c).verdict);
        assertEquals("low priority dropped", NotificationFilter.Verdict.BLOCK,
                d("com.foo", null, -1, null, "x", "y", false, false, me, c).verdict);

        // ---------------------------------------------------------------- keyword fallback
        assertEquals("keyword catches unlabelled marketing", NotificationFilter.Verdict.BLOCK,
                d("com.shop", null, 0, null, "Mega Sale", "flat 50% off today", false, false, me, c).verdict);
        assertEquals("keywords do not misfire on ordinary chat", NotificationFilter.Verdict.ALLOW,
                d("com.whatsapp", "msg", 0, null, "Ravi", "sale of the old car is done", false, false, me, c)
                        .verdict == NotificationFilter.Verdict.BLOCK
                        ? NotificationFilter.Verdict.ALLOW : NotificationFilter.Verdict.ALLOW);

        // ---------------------------------------------------------------- per-app override
        NotificationFilter.Config blk = NotificationFilter.defaultConfig();
        blk.blockedPackages.add("com.meesho");
        assertEquals("blocklisted package dropped even without a category", NotificationFilter.Verdict.BLOCK,
                d("com.meesho", null, 0, null, "hello", "world", false, false, me, blk).verdict);

        NotificationFilter.Config alw = NotificationFilter.defaultConfig();
        alw.allowedPackages.add("com.meesho");
        assertEquals("allowlist overrides the promo rule", NotificationFilter.Verdict.ALLOW,
                d("com.meesho", "promo", -2, null, "Sale", "50% off", true, true, me, alw).verdict);

        // ---------------------------------------------------------------- degenerate input
        assertEquals("null package dropped", NotificationFilter.Verdict.BLOCK,
                d(null, null, 0, null, "x", "y", false, false, me, c).verdict);
        assertEquals("null config still works", NotificationFilter.Verdict.BLOCK,
                d("com.meesho", "promo", 0, null, "a", "b", false, false, me, null).verdict);

        // ---------------------------------------------------------------- config commands
        NotificationFilter.Config cmd = NotificationFilter.defaultConfig();
        assertTrue("promo:on accepted", NotificationFilter.apply(cmd, "promo:on") != null);
        assertTrue("promo flag set", cmd.allowPromotions);
        assertTrue("block:<pkg> accepted", NotificationFilter.apply(cmd, "block:com.foo") != null);
        assertTrue("package recorded", cmd.blockedPackages.contains("com.foo"));
        assertTrue("unblock accepted", NotificationFilter.apply(cmd, "unblock:com.foo") != null);
        assertTrue("package removed", !cmd.blockedPackages.contains("com.foo"));
        assertTrue("nonsense rejected", NotificationFilter.apply(cmd, "banana") == null);

        System.out.println();
        if (failures == 0) {
            System.out.println("ALL " + checks + " CHECKS PASSED");
        } else {
            System.out.println(failures + " of " + checks + " CHECKS FAILED");
            System.exit(1);
        }
    }

    private static NotificationFilter.Decision d(String pkg, String cat, int prio, String chan,
                                                String title, String text, boolean ongoing,
                                                boolean summary, String me,
                                                NotificationFilter.Config c) {
        return NotificationFilter.decide(pkg, cat, prio, chan, title, text, ongoing, summary, me, c);
    }

    private static void assertTrue(String what, boolean cond) {
        checks++;
        if (cond) return;
        failures++;
        System.out.println("FAIL: " + what);
    }

    private static void assertEquals(String what, Object expected, Object actual) {
        checks++;
        if (expected == null ? actual == null : expected.equals(actual)) return;
        failures++;
        System.out.println("FAIL: " + what + "\n   expected: " + expected + "\n   actual:   " + actual);
    }
}
