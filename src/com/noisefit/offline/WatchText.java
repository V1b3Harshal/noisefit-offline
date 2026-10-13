package com.noisefit.offline;

/**
 * Sanitises text before it is sent to the watch.
 *
 * <p>The watch has a small built-in font: emoji and other characters outside it render as an
 * empty box or a question mark. Confirmed on hardware with "Time for some water 💧" and with
 * forwarded notifications such as Meesho's "📢Next Stop: 🛑BLOCKBUSTER SALE".
 *
 * <p>So we keep what the font can draw and drop the rest, rather than sending characters we know
 * will appear as tofu. Dropping them also frees room against the watch's length limits
 * (title 50, text 200).
 */
public final class WatchText {

    private WatchText() {
    }

    /** Characters outside Latin-1 that the watch font renders correctly, kept deliberately few. */
    private static final String ALLOWED_EXTRA = "–—‘’“”•…°±×÷→←↑↓✓✗°®©™€£¥¢§¶†‡";

    private static final int MAX_TITLE = 50;
    private static final int MAX_TEXT = 200;

    /** True if the watch font can draw this character. */
    public static boolean isSupported(char c) {
        if (c == '\n') return true;
        if (c >= 0x20 && c <= 0x7E) return true;        // ASCII printable
        if (c >= 0xA0 && c <= 0xFF) return true;        // Latin-1 supplement
        return ALLOWED_EXTRA.indexOf(c) >= 0;
    }

    /**
     * Drop characters the watch cannot draw, collapse the whitespace that leaves behind, and
     * truncate to the watch's limit.
     *
     * @param max the watch's limit for this field (50 for a title, 200 for body text)
     */
    public static String sanitize(String in, int max) {
        if (in == null) return "";
        StringBuilder sb = new StringBuilder(in.length());
        for (int i = 0; i < in.length(); i++) {
            char c = in.charAt(i);
            // surrogate pair = an astral-plane character (most emoji live here) -> drop both halves
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < in.length() && Character.isLowSurrogate(in.charAt(i + 1))) i++;
                continue;
            }
            if (Character.isLowSurrogate(c)) continue;
            if (isSupported(c)) sb.append(c);
        }
        String s = collapseSpaces(sb.toString());
        if (s.length() > max) s = s.substring(0, max).trim();
        return s;
    }

    public static String sanitizeTitle(String in) {
        return sanitize(in, MAX_TITLE);
    }

    public static String sanitizeText(String in) {
        return sanitize(in, MAX_TEXT);
    }

    /** "a  b ,  c" -> "a b , c"; also trims space left before punctuation. */
    static String collapseSpaces(String s) {
        StringBuilder out = new StringBuilder(s.length());
        boolean lastWasSpace = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t') {
                if (!lastWasSpace) out.append(' ');
                lastWasSpace = true;
            } else {
                out.append(c);
                lastWasSpace = false;
            }
        }
        return out.toString().trim();
    }
}
