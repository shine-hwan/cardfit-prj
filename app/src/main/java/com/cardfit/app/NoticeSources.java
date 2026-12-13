package com.cardfit.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import java.util.Locale;

/**
 * Which notifications are read for automatic registration, and which route ("채널") a notification came by.
 * The switches hold no personal data, so they live in plain preferences.
 */
public final class NoticeSources {
    public static final String SMS = "sms", KAKAO = "kakao", CARD_APP = "cardapp", OTHER = "other";
    public static final String KAKAO_PACKAGE = "com.kakao.talk";

    private static final String PREFS = "cardfit_sources_v1";
    private static final String KEY_SAVE_UNREGISTERED = "save_unregistered";

    private static final String[] KNOWN_MESSAGE_APPS = {
            "com.samsung.android.messaging", "com.google.android.apps.messaging", "com.android.mms",
            "com.android.messaging", "com.lge.message", "com.skt.prod.messaging", "com.kt.mms",
            "com.lguplus.message", "com.lguplus.mms", "com.sec.mms"};

    private NoticeSources() {}

    public static boolean enabled(Context context, String channel) {
        return prefs(context).getBoolean(channel, defaultOn(channel));
    }

    public static void setEnabled(Context context, String channel, boolean on) {
        prefs(context).edit().putBoolean(channel, on).apply();
    }

    /** Store approvals of cards that are not registered (shown as "미등록" in 내역). */
    public static boolean saveUnregistered(Context context) { return prefs(context).getBoolean(KEY_SAVE_UNREGISTERED, true); }
    public static void setSaveUnregistered(Context context, boolean on) { prefs(context).edit().putBoolean(KEY_SAVE_UNREGISTERED, on).apply(); }

    /** Add a card automatically for approvals of an unregistered card (카드사 + 끝 4자리 from the notice). */
    public static boolean autoAddCards(Context context) { return prefs(context).getBoolean("auto_add_cards", true); }
    public static void setAutoAddCards(Context context, boolean on) { prefs(context).edit().putBoolean("auto_add_cards", on).apply(); }

    private static boolean defaultOn(String channel) { return !OTHER.equals(channel); }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Route of a notification, or null when it must never be read (this app itself, system UI). */
    public static String channelOf(Context context, String packageName) {
        if (packageName == null || packageName.isEmpty()) return null;
        String p = packageName.toLowerCase(Locale.ROOT);
        if (p.equals(context.getPackageName()) || p.equals("android") || p.startsWith("com.android.systemui")) return null;
        if (isMessagingPackage(p)) return SMS;
        if (p.equals(KAKAO_PACKAGE)) return KAKAO;
        if (p.contains("card")) return CARD_APP;
        String label = appLabel(context, packageName);
        if (label.contains("카드")) return CARD_APP;
        return OTHER;
    }

    public static String sourceLabel(String channel) {
        if (SMS.equals(channel)) return LedgerTransaction.SOURCE_SMS_AUTO;
        if (KAKAO.equals(channel)) return LedgerTransaction.SOURCE_KAKAO_AUTO;
        return LedgerTransaction.SOURCE_APP_AUTO;
    }

    static boolean isMessagingPackage(String p) {
        for (String known : KNOWN_MESSAGE_APPS) if (p.equals(known)) return true;
        return p.contains("messaging") || p.contains("message") || p.contains("sms") || p.contains("mms");
    }

    private static String appLabel(Context context, String packageName) {
        try {
            PackageManager pm = context.getPackageManager();
            ApplicationInfo info = pm.getApplicationInfo(packageName, 0);
            CharSequence label = pm.getApplicationLabel(info);
            return label == null ? "" : label.toString();
        } catch (Exception e) { return ""; } // Not visible (package visibility) — treated as 기타 앱.
    }
}
