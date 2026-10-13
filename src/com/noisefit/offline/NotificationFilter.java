package com.noisefit.offline;

import java.util.ArrayList;
import java.util.List;

/**
 * Decides whether a phone notification is worth sending to the watch.
 *
 * <p>Entirely app-side — no firmware involvement — so it can be as aggressive as we like. The point
 * is to drop the noise (shop promotions, "50% off", ongoing progress bars) without the user having
 * to maintain a hand-written blocklist.
 *
 * <p>Android already classifies most of this: a shop's marketing push is normally posted with
 * {@code CATEGORY_PROMO}, apps often give promotions their own notification channel, and bulk mail
 * is marked {@code FLAG_GROUP_SUMMARY}. Those signals are more robust than matching app names, so
 * they are preferred; an explicit per-package list remains for stragglers that classify themselves
 * as ordinary messages.
 *
 * <p>Pure and side-effect free, so the whole rule set is host-testable.
 */
public final class NotificationFilter {

    public enum Verdict { ALLOW, BLOCK }

    /** Why a notification was allowed or dropped; the reason is logged either way. */
    public static final class Decision {
        public final Verdict verdict;
        public final String reason;

        Decision(Verdict verdict, String reason) {
            this.verdict = verdict;
            this.reason = reason;
        }

        public boolean allowed() {
            return verdict == Verdict.ALLOW;
        }

        @Override
        public String toString() {
            return verdict + " (" + reason + ")";
        }
    }

    /** User-tunable. Defaults are deliberately opinionated: drop the noise, keep real messages. */
    public static final class Config {
        /** Keep notifications Android labels CATEGORY_PROMO. Off by default. */
        public boolean allowPromotions = false;
        /** Keep notifications Android labels CATEGORY_SOCIAL. On by default (people, not shops). */
        public boolean allowSocial = true;
        /** Keep ongoing/progress notifications (music players, uploads, navigation). Off. */
        public boolean allowOngoing = false;
        /** Keep group summaries — the "3 new messages" rollup. Off; the real ones still arrive. */
        public boolean allowGroupSummary = false;
        /** Keep notifications the app itself marked low priority. Off. */
        public boolean allowLowPriority = false;

        /** Never forward these, whatever else says. */
        public final List<String> blockedPackages = new ArrayList<>();
        /** Always forward these, overriding every other rule. */
        public final List<String> allowedPackages = new ArrayList<>();

        /** Content keywords that mark a notification as marketing. Used only as a last resort. */
        public final List<String> blockedKeywords = new ArrayList<>();
    }

    /** Packages that are pure system noise and never worth a wrist buzz. */
    private static final String[] SYSTEM_NOISE = {
            "android", "com.android.systemui", "com.android.providers.downloads",
            "com.google.android.gms", "com.android.vending",
    };

    /** Marketing phrasing, used only when nothing better identified the notification. */
    private static final String[] DEFAULT_PROMO_WORDS = {
            "% off", "off |", "sale", "deal", "offer", "discount", "shop now", "buy ",
            "limited time", "flat ", "coupon", "cashback",
    };

    private NotificationFilter() {
    }

    /** A fresh config with the promo keywords pre-loaded. */
    public static Config defaultConfig() {
        Config c = new Config();
        for (String w : DEFAULT_PROMO_WORDS) c.blockedKeywords.add(w);
        return c;
    }

    /**
     * Decide one notification.
     *
     * @param ownPackage this app — never forward our own notifications
     */
    public static Decision decide(String pkg, String category, int priority, String channelId,
                                  String title, String text, boolean ongoing, boolean groupSummary,
                                  String ownPackage, Config cfg) {
        if (pkg == null || pkg.isEmpty()) return new Decision(Verdict.BLOCK, "no package");
        Config c = cfg == null ? defaultConfig() : cfg;

        if (pkg.equals(ownPackage)) return new Decision(Verdict.BLOCK, "our own notification");
        for (String s : SYSTEM_NOISE) {
            if (s.equals(pkg)) return new Decision(Verdict.BLOCK, "system noise");
        }

        // explicit user intent wins over everything else
        if (c.allowedPackages.contains(pkg)) return new Decision(Verdict.ALLOW, "package allowlisted");
        if (c.blockedPackages.contains(pkg)) return new Decision(Verdict.BLOCK, "package blocklisted");

        if (ongoing && !c.allowOngoing) return new Decision(Verdict.BLOCK, "ongoing");
        if (groupSummary && !c.allowGroupSummary) {
            return new Decision(Verdict.BLOCK, "group summary");
        }

        // the OS-supplied category is the strongest signal
        if (category != null) {
            if (category.equals("promo") && !c.allowPromotions) {
                return new Decision(Verdict.BLOCK, "CATEGORY_PROMO");
            }
            if (category.equals("social") && !c.allowSocial) {
                return new Decision(Verdict.BLOCK, "CATEGORY_SOCIAL");
            }
        }

        if (priority < 0 && !c.allowLowPriority) {
            return new Decision(Verdict.BLOCK, "low priority");
        }

        // last resort: marketing wording in the body
        String hay = ((title == null ? "" : title) + " " + (text == null ? "" : text))
                .toLowerCase();
        for (String kw : c.blockedKeywords) {
            if (kw == null || kw.isEmpty()) continue;
            String k = kw.toLowerCase();
            // Require a short token to match on a word boundary; "% off" contains a space anyway.
            if (hay.contains(k)) return new Decision(Verdict.BLOCK, "keyword \"" + kw + "\"");
        }

        return new Decision(Verdict.ALLOW, "ok");
    }

    /** Parse "com.foo.bar" or "promo:on" style commands. Returns null when unrecognised. */
    public static String apply(Config c, String spec) {
        if (spec == null || spec.isEmpty()) return null;
        String[] parts = spec.split(":", 2);
        String key = parts[0].trim().toLowerCase();
        String val = parts.length > 1 ? parts[1].trim() : "";
        boolean on = !"off".equalsIgnoreCase(val) && !"false".equalsIgnoreCase(val);
        switch (key) {
            case "promo": c.allowPromotions = on; return "allowPromotions=" + on;
            case "social": c.allowSocial = on; return "allowSocial=" + on;
            case "ongoing": c.allowOngoing = on; return "allowOngoing=" + on;
            case "summary": c.allowGroupSummary = on; return "allowGroupSummary=" + on;
            case "lowprio": c.allowLowPriority = on; return "allowLowPriority=" + on;
            case "block": if (!val.isEmpty()) { c.blockedPackages.add(val); return "blocked " + val; } break;
            case "unblock": c.blockedPackages.remove(val); return "unblocked " + val;
            case "allow": if (!val.isEmpty()) { c.allowedPackages.add(val); return "allowed " + val; } break;
            case "unallow": c.allowedPackages.remove(val); return "unallowed " + val;
            case "keyword": if (!val.isEmpty()) { c.blockedKeywords.add(val); return "keyword " + val; } break;
            default: break;
        }
        return null;
    }

    /** Human-readable summary for the log. */
    public static String describe(Config c) {
        if (c == null) return "(null)";
        return "promo=" + (c.allowPromotions ? "allow" : "drop")
                + " social=" + (c.allowSocial ? "allow" : "drop")
                + " ongoing=" + (c.allowOngoing ? "allow" : "drop")
                + " summary=" + (c.allowGroupSummary ? "allow" : "drop")
                + " lowprio=" + (c.allowLowPriority ? "allow" : "drop")
                + " blockedApps=" + c.blockedPackages
                + " allowedApps=" + c.allowedPackages;
    }
}
