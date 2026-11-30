package org.fingerprintphone.mvp;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Process;
import android.os.UserHandle;

/**
 * An explicit login-session grant for Google Play services and (when installed with a dedicated
 * system or officially signed UID) Google Play Store for Play Integrity verification during
 * personal sign-in.
 */
final class PersonalGoogleLogin {
    static final String PACKAGE = "com.google.android.gms";
    static final String STORE_PACKAGE = "com.android.vending";
    private static final byte[] PLAY_STORE_SIGNING_CERT = certificatePin(
            "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83");

    private record Grant(int gmsUid, int storeUid) { }

    private static volatile Grant approved;

    private PersonalGoogleLogin() {}

    static boolean isEnabled() { return approved != null; }

    static void approve(int gmsUid, int storeUid) {
        if (gmsUid < 0) {
            approved = null;
            return;
        }
        int distinctStore = storeUid >= 0 && storeUid != gmsUid ? storeUid : -1;
        approved = new Grant(gmsUid, distinctStore);
    }

    static void clear() { approved = null; }

    static boolean stillApproved(int gmsUid, int storeUid) {
        Grant current = approved;
        return current != null && gmsUid >= 0 && current.gmsUid == gmsUid && current.storeUid == storeUid;
    }

    static int trustedUid(Context context) {
        return trustedDedicatedUid(context, PACKAGE, false);
    }

    static int trustedStoreUid(Context context) {
        return trustedDedicatedUid(context, STORE_PACKAGE, true);
    }

    private static int trustedDedicatedUid(Context context, String packageName, boolean store) {
        if (!PersonalRouteAccess.isAvailable(context)) return -1;
        try {
            PackageManager packages = context.getPackageManager();
            ApplicationInfo info = packages.getApplicationInfo(packageName, 0);
            if (!info.enabled || (info.flags & ApplicationInfo.FLAG_SUSPENDED) != 0
                    || !Process.myUserHandle().equals(UserHandle.getUserHandleForUid(info.uid))) return -1;
            boolean trusted = store
                    ? (WorkNetworkApps.trustedPlayStore(packages)
                            || packages.hasSigningCertificate(STORE_PACKAGE, PLAY_STORE_SIGNING_CERT,
                                    PackageManager.CERT_INPUT_SHA256))
                    : WorkNetworkApps.trustedGooglePlayServices(packages);
            if (!trusted) return -1;
            return PersonalRouteAccess.hasDedicatedCurrentUserUid(packages, packageName, info.uid) ? info.uid : -1;
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return -1;
        }
    }

    private static byte[] certificatePin(String hex) {
        byte[] result = new byte[hex.length() / 2];
        for (int index = 0; index < result.length; index++) {
            result[index] = (byte) Integer.parseInt(hex.substring(index * 2, index * 2 + 2), 16);
        }
        return result;
    }

    static boolean matchesCurrentGrant(Context context) {
        Grant current = approved;
        if (current == null || current.gmsUid < 0) return false;
        if (trustedUid(context) != current.gmsUid) return false;
        return current.storeUid < 0 || trustedStoreUid(context) == current.storeUid;
    }

    static int selectedUid(Context context) {
        Grant current = approved;
        return current != null && current.gmsUid >= 0 && matchesCurrentGrant(context)
                && stillApproved(current.gmsUid, current.storeUid) ? current.gmsUid : -1;
    }

    static int selectedStoreUid(Context context) {
        Grant current = approved;
        return current != null && current.storeUid >= 0 && matchesCurrentGrant(context)
                && stillApproved(current.gmsUid, current.storeUid) ? current.storeUid : -1;
    }
}
