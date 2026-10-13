package com.noisefit.offline;

/** Host-side tests for watch-text sanitisation (the watch font renders emoji as tofu boxes). */
public class WatchTextTest {

    private static int failures = 0;
    private static int checks = 0;

    public static void main(String[] args) {
        // emoji are astral-plane (surrogate pairs) and must be removed entirely, not half-kept
        assertEquals("trailing emoji leaves no residue", "Time for some water",
                WatchText.sanitizeText("Time for some water \uD83D\uDCA7"));
        // the real Meesho notification that showed tofu boxes on the watch
        assertEquals("emoji mid-string dropped", "Next Stop: BLOCKBUSTER SALE",
                WatchText.sanitizeText("\uD83D\uDCE2Next Stop: \uD83D\uDED1BLOCKBUSTER SALE"));
        // The exact case reported on hardware: U+1F525 rendered as "??" because the watch draws
        // one "?" per surrogate half. Both halves must go.
        assertEquals("fire emoji -> separator, not deletion", "Sale Now",
                WatchText.sanitizeText("Sale\uD83D\uDD25Now"));
        assertEquals("emoji between words keeps them apart", "Ravi are you free",
                WatchText.sanitizeText("Ravi\uD83D\uDD25are you free"));
        assertEquals("water emoji -> no ??", "water now",
                WatchText.sanitizeText("water \uD83D\uDCA7 now"));
        assertTrue("no ? introduced by sanitising",
                !WatchText.sanitizeText("Sale\uD83D\uDD25Now").contains("?"));

        assertEquals("lone high surrogate -> separator",
                WatchText.sanitizeText("a\uD83Db"), "a b");

        // Latin-1 and ASCII survive
        assertEquals("ascii kept", "Steps: 150", WatchText.sanitizeText("Steps: 150"));
        assertEquals("latin-1 kept", "café", WatchText.sanitizeText("café"));

        // Typographic punctuation is TRANSLITERATED, not trusted. The em dash rendered as a box
        // on hardware, in our own "Time to move — no steps this hour".
        assertEquals("em dash -> hyphen", "Time to move - no steps this hour",
                WatchText.sanitizeText("Time to move — no steps this hour"));
        assertEquals("en dash -> hyphen", "a-b", WatchText.sanitizeText("a–b"));
        assertEquals("bullet -> hyphen", "a-b", WatchText.sanitizeText("a•b"));
        assertEquals("curly quotes -> straight", "\"hi\"", WatchText.sanitizeText("\u201Chi\u201D"));
        assertEquals("ellipsis -> three dots", "wait...", WatchText.sanitizeText("wait…"));
        assertEquals("arrow -> ascii", "next->here", WatchText.sanitizeText("next→here"));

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

        // Line breaks must become spaces. The watch does not render them and inserts nothing,
        // so passing one through glued words together on hardware ("Ravi\nare" -> "Raviare").
        assertEquals("newline becomes a space", "Ravi are you free",
                WatchText.sanitizeText("Ravi\nare you free"));
        assertEquals("crlf becomes one space", "a b", WatchText.sanitizeText("a\r\nb"));
        assertEquals("tab becomes a space", "a b", WatchText.sanitizeText("a\tb"));
        assertEquals("blank line collapses", "a b", WatchText.sanitizeText("a\n\nb"));
        assertTrue("no newline survives",
                WatchText.sanitizeText("a\nb").indexOf('\n') < 0);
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
