package org.fingerprintphone.mvp;

import android.content.Context;
import android.content.pm.LauncherApps;
import android.content.pm.LauncherUserInfo;
import android.os.Build;
import android.os.Process;
import android.os.UserManager;

/** Recognizes this process's own Android 15 Private Space; it never enumerates hidden profiles. */
final class PrivateProfileAccess {
    private PrivateProfileAccess() {}

    static boolean isEnabled(Context context) {
        if (Build.VERSION.SDK_INT < 35) return false;
        UserManager users = context.getSystemService(UserManager.class);
        LauncherApps launcher = context.getSystemService(LauncherApps.class);
        if (users == null || launcher == null || !users.isProfile() || users.isManagedProfile()
                || !users.isUserUnlocked()) return false;
        try {
            LauncherUserInfo ownUser = launcher.getLauncherUserInfo(Process.myUserHandle());
            return ownUser != null && UserManager.USER_TYPE_PROFILE_PRIVATE.equals(ownUser.getUserType());
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}
