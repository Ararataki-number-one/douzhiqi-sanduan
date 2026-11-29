package org.fingerprintphone.mvp;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Process;
import android.os.UserHandle;
import android.os.UserManager;

/** Explicit local opt-in for the unlocked, regular Android primary user. */
final class PersonalRouteAccess {
    private static final String PREFERENCES = "personal_route_access_v1";
    private static final String ENABLED = "enabled";
    private static final Object PREFERENCE_LOCK = new Object();

    private PersonalRouteAccess() { }

    static boolean isAvailable(Context context) {
        try {
            UserManager users = context.getSystemService(UserManager.class);
            return users != null && users.isSystemUser() && users.isUserUnlocked()
                    && !users.isManagedProfile() && (Build.VERSION.SDK_INT < 33 || !users.isProfile())
                    && (Build.VERSION.SDK_INT < 31 || !UserManager.isHeadlessSystemUserMode());
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    static boolean isEnabled(Context context) {
        if (!isAvailable(context)) return false;
        synchronized (PREFERENCE_LOCK) {
            try {
                return preferences(context).getBoolean(ENABLED, false);
            } catch (RuntimeException unavailable) {
                return false;
            }
        }
    }

    static boolean setEnabled(Context context, boolean enabled) {
        if (!isAvailable(context)) return false;
        synchronized (PREFERENCE_LOCK) {
            try {
                SharedPreferences settings = preferences(context);
                if (settings.edit().putBoolean(ENABLED, enabled).commit()) return true;
                // commit() can change the cached value before a failed disk write.
                if (enabled) settings.edit().putBoolean(ENABLED, false).apply();
            } catch (RuntimeException unavailable) {
                return false;
            }
            return false;
        }
    }

    private static SharedPreferences preferences(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    static boolean hasDedicatedCurrentUserUid(PackageManager packages, String name, int uid) {
        if (uid < 0 || !Process.myUserHandle().equals(UserHandle.getUserHandleForUid(uid))) return false;
        try {
            var info = packages.getPackageInfo(name, PackageManager.MATCH_DISABLED_COMPONENTS);
            if (!name.equals(info.packageName) || info.sharedUserId != null
                    || info.applicationInfo == null || info.applicationInfo.uid != uid) return false;
            String[] names = packages.getPackagesForUid(uid);
            return names != null && names.length == 1 && name.equals(names[0]);
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return false;
        }
    }
}
