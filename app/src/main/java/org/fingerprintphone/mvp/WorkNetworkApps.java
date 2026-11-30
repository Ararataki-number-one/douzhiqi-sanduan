package org.fingerprintphone.mvp;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Process;
import android.os.UserHandle;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** The verified tunnel admits only the manager, Google components it needs, and the approved target. */
final class WorkNetworkApps {
    private static final String STORE = "com.android.vending";
    private static final String PLAY_SERVICES = PersonalGoogleLogin.PACKAGE;
    private static final String CHROME = "com.android.chrome";
    private static final List<String> SYSTEM_COMPONENTS = List.of(STORE, PLAY_SERVICES,
            "com.android.webview", "com.google.android.webview");

    private WorkNetworkApps() {}

    static List<String> watchedPackages() {
        return List.of(ProfileGate.TARGET_PACKAGE, STORE, PLAY_SERVICES, CHROME,
                PersonalLoginBrowser.BRAVE, "com.android.webview", "com.google.android.webview");
    }

    static boolean hasTrustedPlayStack(PackageManager packages) {
        return trustedPlayStore(packages) && trustedGooglePlayServices(packages);
    }

    static boolean trustedPlayStore(PackageManager packages) {
        return trustedComponent(packages, STORE, false);
    }

    static boolean trustedGooglePlayServices(PackageManager packages) {
        return trustedComponent(packages, PLAY_SERVICES, false);
    }

    static boolean hasTrustedChrome(PackageManager packages) {
        return trustedComponent(packages, CHROME, true);
    }

    static boolean hasTrustedLoginBrowser(PackageManager packages, String name) {
        return PersonalLoginBrowser.isSupportedPackage(name) && trustedComponent(packages, name, true);
    }

    record PersonalScope(Set<String> packages, int targetUid, PersonalLoginBrowser.Browser browser,
                         int googleUid, int storeUid) {}

    static PersonalScope personalScope(Context context, ProfileGate profile) {
        String manager = context.getPackageName();
        int targetUid = profile.getTargetUid();
        if (!profile.isPersonalRouteProfile() || targetUid < 0
                || !PersonalRouteAccess.hasDedicatedCurrentUserUid(context.getPackageManager(), manager, Process.myUid())) {
            throw new IllegalStateException("无法确认个人模式有独立 UID 的管理器与官方 ChatGPT。");
        }
        var browser = PersonalLoginBrowser.selected(context);
        int googleUid = PersonalGoogleLogin.selectedUid(context);
        int storeUid = googleUid >= 0 ? PersonalGoogleLogin.selectedStoreUid(context) : -1;
        Set<String> allowed = new LinkedHashSet<>(Set.of(manager, ProfileGate.TARGET_PACKAGE));
        if (browser != null) allowed.add(browser.packageName());
        if (googleUid >= 0) allowed.add(PLAY_SERVICES);
        if (storeUid >= 0) allowed.add(STORE);
        return new PersonalScope(Set.copyOf(allowed), targetUid, browser, googleUid, storeUid);
    }

    static Set<String> verifiedAllowlist(Context context, ProfileGate profile) {
        if (profile.isPersonalRouteProfile()) return personalScope(context, profile).packages();
        boolean workOwner = profile.isVerifiedProfileOwner();
        if (!workOwner && !profile.isPrivateRouteProfile()) {
            throw new IllegalStateException("未通过当前隔离资料的身份核验。");
        }
        PackageManager packages = context.getPackageManager();
        Set<String> allowed = new LinkedHashSet<>();
        allowed.add(context.getPackageName());
        for (String component : SYSTEM_COMPONENTS) {
            if (trustedComponent(packages, component, false)) allowed.add(component);
        }
        if (hasTrustedChrome(packages)) allowed.add(CHROME);
        if (profile.getTargetUid() >= 0 && (workOwner || profile.privateLocationAllowsLaunch(false))) {
            allowed.add(ProfileGate.TARGET_PACKAGE);
        }
        return Set.copyOf(allowed);
    }

    private static boolean trustedComponent(PackageManager packages, String name, boolean allowPlayInstall) {
        try {
            ApplicationInfo info = packages.getApplicationInfo(name, 0);
            if (!info.enabled || (info.flags & ApplicationInfo.FLAG_SUSPENDED) != 0
                    || !Process.myUserHandle().equals(UserHandle.getUserHandleForUid(info.uid))) return false;
            return (info.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
                    || (allowPlayInstall && STORE.equals(packages.getInstallSourceInfo(name).getInstallingPackageName()));
        } catch (PackageManager.NameNotFoundException | SecurityException unavailable) {
            return false;
        }
    }
}
