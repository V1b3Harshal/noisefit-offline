package com.noisefit.offline;

/**
 * Host-side tests for the package -> firmware icon-token mapping.
 *
 * <p>The token strings asserted here are copied from {@code ApplicationType} in the official app,
 * where {@code AppStaticData.N(packageName)} returns exactly these values and they become
 * {@code SEAppNotification.app_name}.
 */
public class AppIconsTest {

    private static int failures = 0;
    private static int checks = 0;

    public static void main(String[] args) {
        // exact package matches, taken verbatim from the official switch
        assertEquals("whatsapp", "whats_app", AppIcons.tokenFor("com.whatsapp"));
        assertEquals("whatsapp business", "whatsapp_business", AppIcons.tokenFor("com.whatsapp.w4b"));
        assertEquals("telegram", "telegram", AppIcons.tokenFor("org.telegram.messenger"));
        assertEquals("instagram", "instagram", AppIcons.tokenFor("com.instagram.android"));
        assertEquals("gmail", "gmail", AppIcons.tokenFor("com.google.android.gm"));
        assertEquals("gpay", "google_pay",
                AppIcons.tokenFor("com.google.android.apps.nbu.paisa.user"));
        // the upstream token really is misspelled; do not "fix" it
        assertEquals("pinterest keeps the upstream typo", "pintrest",
                AppIcons.tokenFor("com.pinterest"));

        // extras we map that the official app does not
        assertEquals("flipkart", "flipkart", AppIcons.tokenFor("com.flipkart.android"));
        assertEquals("amazon", "amazon",
                AppIcons.tokenFor("in.amazon.mShop.android.shopping"));
        assertEquals("zomato", "zomato", AppIcons.tokenFor("com.application.zomato"));
        assertEquals("swiggy", "swiggy", AppIcons.tokenFor("in.swiggy.android"));
        assertEquals("noisefit", "noisefit", AppIcons.tokenFor("com.noisefit"));

        // unknown package falls back to the generic token, never a label
        assertEquals("unknown package", "other", AppIcons.tokenFor("com.example.nothing"));
        assertEquals("null package", "other", AppIcons.tokenFor((String) null));

        // label fallback: only succeeds when the label normalises onto a real token
        assertEquals("label fallback hits telegram", "telegram",
                AppIcons.tokenFor("com.unknown.variant", "Telegram"));
        assertEquals("label fallback misses noise", "other",
                AppIcons.tokenFor("com.example.nothing", "Some App 123"));

        // normalisation
        assertEquals("normalise spaces", "whatsapp_business",
                AppIcons.normalise("WhatsApp Business"));
        assertEquals("normalise punctuation", "line", AppIcons.normalise("LINE!!"));
        assertEquals("normalise collapse", "we_chat", AppIcons.normalise("We   Chat"));
        assertEquals("normalise trim", "sms", AppIcons.normalise("_SMS_"));
        assertEquals("normalise keeps digits", "app_360", AppIcons.normalise("App 360"));
        assertEquals("whatsapp special case", "whats_app", AppIcons.normalise("WhatsApp"));

        System.out.println();
        if (failures == 0) {
            System.out.println("ALL " + checks + " CHECKS PASSED");
        } else {
            System.out.println(failures + " of " + checks + " CHECKS FAILED");
            System.exit(1);
        }
    }

    private static void assertEquals(String what, Object expected, Object actual) {
        checks++;
        if (expected == null ? actual == null : expected.equals(actual)) return;
        failures++;
        System.out.println("FAIL: " + what + "\n   expected: " + expected + "\n   actual:   " + actual);
    }
}
