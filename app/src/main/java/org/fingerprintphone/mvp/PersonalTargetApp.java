package org.fingerprintphone.mvp;

import android.content.Context;
import android.content.SharedPreferences;

/** Single active target application routed through the personal double-hop VPN. */
enum PersonalTargetApp {
    CHATGPT("chatgpt", "ChatGPT", "com.openai.chatgpt", null, false),
    GEMINI("gemini", "Gemini", "com.google.android.apps.bard",
            "com.google.android.googlequicksearchbox", true);

    private static final String PREFERENCES = "personal_target_app_v1";
    private static final String KEY_SELECTED = "selected";
    private static final Object LOCK = new Object();

    final String id;
    final String label;
    final String primaryPackage;
    final String hostPackage;
    final boolean requiresGooglePlayServices;

    PersonalTargetApp(String id, String label, String primaryPackage, String hostPackage,
                      boolean requiresGooglePlayServices) {
        this.id = id;
        this.label = label;
        this.primaryPackage = primaryPackage;
        this.hostPackage = hostPackage;
        this.requiresGooglePlayServices = requiresGooglePlayServices;
    }

    static PersonalTargetApp selected(Context context) {
        if (context == null) return CHATGPT;
        synchronized (LOCK) {
            try {
                String stored = preferences(context).getString(KEY_SELECTED, CHATGPT.id);
                return fromId(stored);
            } catch (RuntimeException unavailable) {
                return CHATGPT;
            }
        }
    }

    static boolean select(Context context, PersonalTargetApp target) {
        if (context == null || target == null || !PersonalRouteAccess.isAvailable(context)) return false;
        synchronized (LOCK) {
            try {
                return preferences(context).edit().putString(KEY_SELECTED, target.id).commit();
            } catch (RuntimeException unavailable) {
                return false;
            }
        }
    }

    static PersonalTargetApp fromId(String id) {
        return GEMINI.id.equals(id) ? GEMINI : CHATGPT;
    }

    boolean matchesPackage(String packageName) {
        if (packageName == null) return false;
        if (primaryPackage.equals(packageName)) return true;
        if (hostPackage != null && hostPackage.equals(packageName)) return true;
        return requiresGooglePlayServices && PersonalGoogleLogin.PACKAGE.equals(packageName);
    }

    private static SharedPreferences preferences(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }
}
