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
 *
 * <p>Line breaks are converted to spaces rather than dropped, because the watch ignores them
 * without inserting anything — passing one through glued adjacent words together on hardware.
 */
public final class WatchText {

    private WatchText() {
    }

    /**
     * Map typographic punctuation onto ASCII rather than trusting it.
     *
     * <p>An earlier version whitelisted these as "the font supports them" without testing — the em
     * dash then rendered as a box on hardware (it was in our own "Time to move — no steps this
     * hour"). Transliterating means nothing can become a box, whatever the font turns out to do.
     */
    private static String transliterate(char c) {
        switch (c) {
            case '\u2013': case '\u2014': case '\u2212': return "-";     // en/em dash, minus
            case '\u2018': case '\u2019': case '\u201B': return "'";     // curly singles
            case '\u201C': case '\u201D': case '\u201F': return "\"";   // curly doubles
            case '\u2026': return "...";                                  // ellipsis
            case '\u2022': case '\u00B7': return "-";                    // bullet, middot
            case '\u2192': return "->";                                   // right arrow
            case '\u2190': return "<-";                                   // left arrow
            case '\u00A0': return " ";                                    // nbsp
            case '\u201E': return "\"";                                   // low quote
            case '\u2023': return "-";
            case '\u2039': case '\u203A': return "'";                    // single guillemets
            case '\u00AB': case '\u00BB': return "\"";                   // guillemets
            default: return null;
        }
    }

    private static final int MAX_TITLE = 50;
    private static final int MAX_TEXT = 200;

    /**
     * True if the watch font can draw this character.
     *
     * <p>Note that {@code \n} is deliberately NOT supported: the watch does not render a line
     * break and does not substitute anything for it, so passing one through jams the neighbouring
     * words together ("Ravi\nare you free" arrived as "Raviare you free" on hardware). {@link
     * #sanitize} converts line breaks to a space instead.
     */
    public static boolean isSupported(char c) {
        if (c >= 0x20 && c <= 0x7E) return true;        // ASCII printable
        if (c >= 0xA0 && c <= 0xFF) return true;        // Latin-1 supplement (accented names)
        return false;                                   // everything else is transliterated or spaced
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
            // Surrogate pair = an astral-plane character (most emoji live here). Drop BOTH halves
            // and substitute a space: the watch would otherwise print one "?" per half, and simply
            // deleting them glues the neighbouring words together ("Ravi🔥are" -> "Raviare", seen
            // on hardware). A space is what an emoji usually stands in for anyway.
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < in.length() && Character.isLowSurrogate(in.charAt(i + 1))) i++;
                sb.append(' ');
                continue;
            }
            if (Character.isLowSurrogate(c)) {
                sb.append(' ');
                continue;
            }
            // line breaks become a space: the watch drops them silently, which would glue words
            if (c == '\n' || c == '\r' || c == '\t' || c == 0x0B || c == 0x0C) {
                sb.append(' ');
                continue;
            }
            String mapped = transliterate(c);
            if (mapped != null) sb.append(mapped);
            else if (isSupported(c)) sb.append(c);
            else sb.append(' ');          // unsupported -> separator, never a dropped character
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
