package com.noisefit.offline;

/**
 * Maps an Android package to the app token the watch's firmware icon table expects.
 *
 * <p><b>Why this exists and why it cannot be "just send the icon":</b> a notification can only
 * carry five strings — {@code SEAppNotification{app_name, page_name, title, text, ticker_text}}.
 * There is no image field, and no way to add one: the message is fixed by firmware. The watch
 * therefore picks the icon from a table baked into it ({@code SEIOSAppTag}, ~48 tokens), and the
 * only thing we control is the token string we put in {@code app_name}.
 *
 * <p>Tokens below come from the official app's package -> {@code ApplicationType} switch
 * ({@code AppStaticData.N}, 34 packages) plus {@code ApplicationType}'s own value list
 * ({@code com.noisefit_commans.enums.ApplicationType}). Entries marked "extra" are tokens that
 * exist in the enum but which the official app never maps, so we cover more apps than it does.
 *
 * <p><b>UNVERIFIED:</b> that the firmware matches on these exact strings. The official app sends
 * them, which is strong evidence, but the watch's matching rule (case? underscores? the enum name
 * instead?) can only be confirmed by looking at the watch. Use the {@code notif} debug command to
 * A/B alternative spellings without rebuilding.
 */
public final class AppIcons {

    private AppIcons() {
    }

    /** Token used when nothing matches — the firmware's generic app icon. */
    public static final String OTHER = "other";

    /**
     * package name -> token. From the official app's {@code AppStaticData.N} switch, which is the
     * authoritative list of what the vendor's own firmware expects.
     */
    private static final String[][] BY_PACKAGE = {
            {"com.whatsapp", "whats_app"},
            {"com.whatsapp.w4b", "whatsapp_business"},
            {"org.telegram.messenger", "telegram"},
            {"com.instagram.android", "instagram"},
            {"com.facebook.katana", "facebook"},
            {"com.facebook.orca", "fb_messenger"},
            {"com.google.android.gm", "gmail"},
            {"com.google.android.youtube", "youtube"},
            {"com.google.android.apps.classroom", "google_classroom"},
            {"com.google.android.apps.nbu.paisa.user", "google_pay"},
            {"com.google.android.talk", "hangouts"},
            {"com.twitter.android", "twitter"},
            {"com.snapchat.android", "snapchat"},
            {"com.linkedin.android", "linked_in"},
            {"com.pinterest", "pintrest"},              // token typo is verbatim upstream
            {"com.skype.raider", "skype"},
            {"com.viber.voip", "viber"},
            {"com.viber", "rakuten_viber_messenger"},
            {"jp.naver.line.android", "line"},
            {"com.tencent.mm", "we_chat"},
            {"com.tencent.mobileqq", "qq"},
            {"com.sina.weibo", "sina_weibo"},
            {"com.eg.android.AlipayGphone", "alipay"},
            {"ru.ok.android", "ok"},
            {"com.kakao.talk", "kaokao"},
            {"com.microsoft.office.outlook", "outlook"},
            {"net.one97.paytm", "paytm"},
            {"com.phonepe.app", "phone_pe"},
            {"com.olacabs.customer", "ola"},
            {"com.ubercab", "uber"},
            {"com.myairtelapp", "airtel"},
            {"com.nis.app", "inshorts"},
            {"naukriApp.appModules.login", "naukri"},
            {"com.tvsm.connect", "tvs_connect"},

            // --- extras: tokens that exist but which the official app never maps ---
            {"com.flipkart.android", "flipkart"},
            {"in.amazon.mShop.android.shopping", "amazon"},
            {"com.amazon.mShop.android.shopping", "amazon"},
            {"com.application.zomato", "zomato"},
            {"in.swiggy.android", "swiggy"},
            {"com.google.android.calendar", "calendar"},
            {"com.google.android.apps.maps", "google_maps"},
            {"com.Slack", "slack"},
            {"com.noisefit", "noisefit"},
    };

    /** Label fallback for apps we have no package entry for, normalised to token shape. */
    private static final String[] KNOWN_TOKENS = {
            "call", "sms", "missedcall", "email", "calendar", "other",
            "whats_app", "whatsapp_business", "wechat", "telegram", "instagram", "facebook",
            "fb_messenger", "gmail", "youtube", "twitter", "snapchat", "linked_in", "pintrest",
            "skype", "viber", "line", "qq", "ok", "kaokao", "outlook", "paytm", "phone_pe",
            "ola", "uber", "airtel", "inshorts", "naukri", "flipkart", "amazon", "zomato",
            "swiggy", "google_maps", "slack", "google_pay", "google_news", "google_classroom",
            "hangouts", "rakuten_viber_messenger", "sina_weibo", "alipay", "tvs_connect",
            "noisefit", "sport_event", "google_play", "mail",
    };

    /**
     * Tokens that represent a *conversational* app — one you can reply to.
     *
     * <p>Used to decide whether a notification goes out on the system path, which is the only path
     * that offers the watch's quick-reply affordance. Reminders and one-way apps (shops, news,
     * banks) deliberately do not get it: a reply button with nothing to reply to is a dead end.
     */
    private static final String[] MESSAGING_TOKENS = {
            "whats_app", "whatsapp_business", "telegram", "we_chat", "line", "fb_messenger",
            "skype", "viber", "rakuten_viber_messenger", "kaokao", "qq", "ok", "sms",
            "sina_weibo", "instagram", "discord",
    };

    /** True if this app is one you can hold a conversation in. */
    public static boolean isMessaging(String token) {
        if (token == null) return false;
        for (String t : MESSAGING_TOKENS) {
            if (t.equals(token)) return true;
        }
        return false;
    }

    /** The token to put in {@code app_name} for this package. Never null. */
    public static String tokenFor(String packageName) {
        if (packageName != null) {
            for (String[] e : BY_PACKAGE) {
                if (e[0].equals(packageName)) return e[1];
            }
        }
        return OTHER;
    }

    /**
     * Token for a package, falling back to the app's label if the label normalises onto a known
     * token (catches apps shipped under a package we do not list, e.g. regional variants).
     */
    public static String tokenFor(String packageName, String label) {
        String exact = tokenFor(packageName);
        if (!OTHER.equals(exact)) return exact;
        String guess = normalise(label);
        for (String t : KNOWN_TOKENS) {
            if (t.equals(guess)) return t;
        }
        return OTHER;
    }

    /** "WhatsApp Business!" -> "whatsapp_business". */
    static String normalise(String label) {
        if (label == null) return "";
        StringBuilder sb = new StringBuilder();
        for (char c : label.toLowerCase().toCharArray()) {
            if (c >= 'a' && c <= 'z' || c >= '0' && c <= '9') sb.append(c);
            else if (c == ' ' || c == '_' || c == '-') sb.append('_');
        }
        String s = sb.toString();
        while (s.contains("__")) s = s.replace("__", "_");
        while (s.startsWith("_")) s = s.substring(1);
        while (s.endsWith("_")) s = s.substring(0, s.length() - 1);
        // "whatsapp" is spelled "whats_app" in the firmware table
        if (s.equals("whatsapp")) return "whats_app";
        return s;
    }
}
