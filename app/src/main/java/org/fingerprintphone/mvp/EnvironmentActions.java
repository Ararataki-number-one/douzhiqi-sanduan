package org.fingerprintphone.mvp;

import android.app.admin.DevicePolicyManager;
import android.content.Context;
import android.content.pm.PackageManager;

/** User-initiated operations on the approved target in the work copy only. */
final class EnvironmentActions {
    private final ProfileGate profile;
    private final DevicePolicyManager policy;

    EnvironmentActions(Context context) {
        profile = new ProfileGate(context);
        policy = context.getSystemService(DevicePolicyManager.class);
    }

    boolean isTargetPaused() {
        return profile.workTargetPolicyStatus() == ProfileGate.TargetStatus.PAUSED;
    }

    boolean pauseTarget(boolean pause) {
        requireOwnedWorkProfile();
        if (!canManage(profile.workTargetPolicyStatus())) return false;
        try {
            var failed = policy.setPackagesSuspended(profile.adminComponent(),
                    new String[]{ProfileGate.TARGET_PACKAGE}, pause);
            if (failed == null || failed.length != 0) return false;
            ProfileGate.TargetStatus status = profile.workTargetPolicyStatus();
            // DPM may return false when its package-state query fails. Also confirm the package flag.
            return canManage(status) && (status == ProfileGate.TargetStatus.PAUSED) == pause
                    && policy.isPackageSuspended(profile.adminComponent(), ProfileGate.TARGET_PACKAGE) == pause;
        } catch (PackageManager.NameNotFoundException | IllegalArgumentException | SecurityException unavailable) {
            return false;
        }
    }

    private static boolean canManage(ProfileGate.TargetStatus status) {
        return status == ProfileGate.TargetStatus.VERIFIED || status == ProfileGate.TargetStatus.PAUSED
                || status == ProfileGate.TargetStatus.DISABLED;
    }

    void destroyWorkProfile() {
        requireOwnedWorkProfile();
        policy.wipeData(0, "移除斗之气三段管理的工作资料");
    }

    private void requireOwnedWorkProfile() {
        if (!profile.isBoundWorkProfile() || policy == null) {
            throw new IllegalStateException("此操作仅适用于本应用管理的已开启工作资料。");
        }
    }
}
