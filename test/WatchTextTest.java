package com.noisefit.offline;

/** Host-side tests for watch-text sanitisation (the watch font renders emoji as tofu boxes). */
public class WatchTextTest {

    private static int failures = 0;
    private static int checks = 0;

    public static void main(String[] args) {
        // emoji are astral-plane (surrogate pairs) and must be removed entirely, not half-kept
        assertEquals("astral emoji dropped", "Time for some water",
                WatchText.sanitizeText("Time for some water \uD83D\uDCA7"));
        // the real Meesho notification that showed tofu boxes on the watch
        assertEquals("emoji mid-string dropped", "Next Stop: BLOCKBUSTER SALE",
                WatchText.sanitizeText("\uD83D\uDCE2Next Stop: \uD83D\uDED1BLOCKBUSTER SALE"));
        // The exact case reported on hardware: U+1F525 rendered as "??" because the watch draws
        // one "?" per surrogate half. Both halves must go.
        assertEquals("fire emoji -> no ??", "SaleNow",
                WatchText.sanitizeText("Sale\uD83D\uDD25Now"));
        assertEquals("water emoji -> no ??", "water now",
                WatchText.sanitizeText("water \uD83D\uDCA7 now"));
        assertTrue("no ? introduced by sanitising",
                !WatchText.sanitizeText("Sale\uD83D\uDD25Now").contains("?"));

        assertEquals("no dangling surrogate halves",
                WatchText.sanitizeText("a\uD83Db"), "ab");

        // Latin-1 and ASCII survive
        assertEquals("ascii kept", "Steps: 150", WatchText.sanitizeText("Steps: 150"));
        assertEquals("latin-1 kept", "café", WatchText.sanitizeText("café"));

        // the few extras the font handles survive
        assertEquals("en dash kept", "a–b", WatchText.sanitizeText("a–b"));
        assertEquals("bullet kept", "a•b", WatchText.sanitizeText("a•b"));

        // whitespace left behind by stripping is collapsed
        assertEquals("space collapsed", "water now",
                WatchText.sanitizeText("water \uD83D\uDCA7 now"));
        assertEquals("leading/trailing trimmed", "hi", WatchText.sanitizeText("  \uD83D\uDCA7 hi  "));

        // limits
        StringBuilder longTitle = new StringBuilder();
        for (int i = 0; i < 80; i++) longTitle.append('x');
        assertEquals("title truncated to 50", 50, WatchText.sanitizeTitle(longTitle.toString()).length());
        assertEquals("text truncated to 200", 200, WatchText.sanitizeText(longTitle.toString()
                + longTitle + longTitle).length());

        // newline survives (the watch uses it)
        assertEquals("newline kept", "a\nb", WatchText.sanitizeText("a\nb"));
        assertEquals("null -> empty", "", WatchText.sanitizeText(null));

        System.out.println();
        if (failures == 0) {
            System.out.println("ALL " + checks + " CHECKS PASSED");
        } else {
            System.out.println(failures + " of " + checks + " CHECKS FAILED");
            System.exit(1);
        }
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
        System.out.println("FAIL: " + what + "\n   expected: [" + expected + "]\n   actual:   [" + actual + "]");
    }
}
