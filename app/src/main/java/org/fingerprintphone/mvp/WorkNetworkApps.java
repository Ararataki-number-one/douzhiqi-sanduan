package org.fingerprintphone.mvp;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Process;
import android.os.UserHandle;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** The verified personal split tunnel admits only the manager, one selected AI app, and opt-in helpers. */
final class WorkNetworkApps {
    private static final String STORE = PersonalGoogleLogin.STORE_PACKAGE;
    private static final String PLAY_SERVICES = PersonalGoogleLogin.PACKAGE;
    private static final String CHROME = PersonalLoginBrowser.CHROME;

    private WorkNetworkApps() {}

    static List<String> watchedPackages() {
        return List.of(
                PersonalTargetApp.CHATGPT.primaryPackage,
                PersonalTargetApp.GEMINI.primaryPackage,
                PersonalTargetApp.GEMINI.hostPackage,
                STORE,
                PLAY_SERVICES,
                CHROME,
                PersonalLoginBrowser.BRAVE);
    }

    static boolean trustedPlayStore(PackageManager packages) {
        return trustedComponent(packages, STORE, false);
    }

    static boolean trustedGooglePlayServices(PackageManager packages) {
        return trustedComponent(packages, PLAY_SERVICES, false);
    }

    static boolean hasTrustedLoginBrowser(PackageManager packages, String name) {
        return PersonalLoginBrowser.isSupportedPackage(name) && trustedComponent(packages, name, true);
    }

    record PersonalScope(Set<String> packages,
                         PersonalTargetApp targetApp,
                         int targetUid,
                         String targetPackage,
                         int hostUid,
                         String hostPackage,
                         PersonalLoginBrowser.Browser browser,
                         int googleUid,
                         int storeUid,
                         boolean googleFromLoginToggle) {}

    static PersonalScope personalScope(Context context, ProfileGate profile) {
        String manager = context.getPackageName();
        PersonalTargetApp targetApp = PersonalTargetApp.selected(context);
        ProfileGate.TargetCheck check = profile.inspectPersonalTarget(targetApp);
        if (!profile.isPersonalRouteProfile()
                || check.status() != ProfileGate.TargetStatus.VERIFIED
                || check.primaryUid() < 0
                || !PersonalRouteAccess.hasDedicatedCurrentUserUid(context.getPackageManager(), manager, Process.myUid())) {
            throw new IllegalStateException(check.status() == ProfileGate.TargetStatus.VERIFIED
                    ? "无法确认个人模式有独立 UID 的管理器与当前目标应用。"
                    : ProfileGate.describeStatus(targetApp, check.status()));
        }

        var browser = PersonalLoginBrowser.selected(context);
        int loginGmsUid = PersonalGoogleLogin.selectedUid(context);
        int loginStoreUid = loginGmsUid >= 0 ? PersonalGoogleLogin.selectedStoreUid(context) : -1;

        int googleUid;
        boolean googleFromLoginToggle;
        if (targetApp.requiresGooglePlayServices) {
            googleUid = check.gmsUid();
            googleFromLoginToggle = loginGmsUid >= 0;
        } else {
            googleUid = loginGmsUid;
            googleFromLoginToggle = loginGmsUid >= 0;
        }

        Set<String> allowed = new LinkedHashSet<>();
        allowed.add(manager);
        allowed.add(targetApp.primaryPackage);
        if (targetApp.hostPackage != null && check.hostUid() >= 0) {
            allowed.add(targetApp.hostPackage);
        }
        if (browser != null) allowed.add(browser.packageName());
        if (googleUid >= 0) allowed.add(PLAY_SERVICES);
        if (loginStoreUid >= 0) allowed.add(STORE);

        return new PersonalScope(
                Set.copyOf(allowed),
                targetApp,
                check.primaryUid(),
                targetApp.primaryPackage,
                check.hostUid(),
                targetApp.hostPackage,
                browser,
                googleUid,
                loginStoreUid,
                googleFromLoginToggle);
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
