package org.fingerprintphone.mvp;

import android.content.Context;
import android.content.pm.PackageManager;

/** An explicit login-session grant for the current Google Play services installation. */
final class PersonalGoogleLogin {
    static final String PACKAGE = "com.google.android.gms";
    private static volatile int approvedUid = -1;

    private PersonalGoogleLogin() {}

    static boolean isEnabled() { return approvedUid >= 0; }

    static void approve(int uid) { approvedUid = uid; }

    static void clear() { approvedUid = -1; }

    static boolean stillApproved(int uid) { return uid >= 0 && approvedUid == uid; }

    static int trustedUid(Context context) {
        if (!PersonalRouteAccess.isAvailable(context)) return -1;
        try {
            PackageManager packages = context.getPackageManager();
            if (!WorkNetworkApps.trustedGooglePlayServices(packages)) return -1;
            int uid = packages.getApplicationInfo(PACKAGE, 0).uid;
            return PersonalRouteAccess.hasDedicatedCurrentUserUid(packages, PACKAGE, uid) ? uid : -1;
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return -1;
        }
    }

    static int selectedUid(Context context) {
        int uid = approvedUid;
        return uid >= 0 && trustedUid(context) == uid && stillApproved(uid) ? uid : -1;
    }
}
