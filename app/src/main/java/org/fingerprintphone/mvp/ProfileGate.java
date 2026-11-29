package org.fingerprintphone.mvp;

import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.CrossProfileApps;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.PersistableBundle;
import android.os.Process;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Work-owner policy stays work-only; route launching may also use an explicitly enabled private copy. */
public final class ProfileGate {
    public static final String TARGET_PACKAGE = "com.openai.chatgpt";

    private static final String PLAY_PACKAGE = "com.android.vending";
    private static final String CHROME_PACKAGE = WorkPrivacyPolicy.CHROME_PACKAGE;
    private static final String PROFILE_NAME = "斗之气三段";
    private static final byte[] TARGET_SIGNING_CERT = certificatePin(
            "b24f4bfbb3cf293f938703b9d87027c1102cc36dc4fa206910e08927db40473c");
    private static final String PROVISION_ACTION = DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE;
    private static final int SYSTEM_ACTIVITIES = PackageManager.MATCH_DEFAULT_ONLY | PackageManager.MATCH_SYSTEM_ONLY;
    private static final String PROVISION_MARKER = "org.fingerprintphone.mvp.explicit_provisioning";
    private static final String PREFERENCES = "profile_binding";
    private static final String BOUND_SERIAL = "bound_serial";
    private static final String PENDING_SERIAL = "pending_serial";
    private static final long NO_SERIAL = -1L;
    private static final Object PROVISIONING_RUN = new Object();
    private static final Object BINDING_WRITES = new Object();

    private final Context context;
    private final UserManager users;
    private final DevicePolicyManager policy;
    private final PackageManager packages;
    private final ComponentName admin;

    public ProfileGate(Context context) {
        this.context = context.getApplicationContext();
        users = this.context.getSystemService(UserManager.class);
        policy = this.context.getSystemService(DevicePolicyManager.class);
        packages = this.context.getPackageManager();
        admin = new ComponentName(this.context, ProfileAdminReceiver.class);
    }

    public ComponentName adminComponent() {
        return admin;
    }

    public boolean isBoundWorkProfile() {
        try {
            return isVerifiedProfileOwner() && users.isUserUnlocked()
                    && !users.isQuietModeEnabled(Process.myUserHandle());
        } catch (SecurityException | IllegalStateException | ClassCastException e) {
            return false;
        }
    }

    public boolean isRouteProfile() {
        return isBoundWorkProfile() || isPrivateRouteProfile();
    }

    public boolean isPersonalRouteProfile() {
        return PersonalRouteAccess.isEnabled(context);
    }

    public boolean canUseConfiguredRoute() {
        return isRouteProfile() || isPersonalRouteProfile();
    }

    boolean isPrivateRouteProfile() {
        return PrivateProfileAccess.isEnabled(context);
    }

    boolean isVerifiedProfileOwner() {
        try {
            if (!isOwnManagedProfile()) return false;
            long serial = currentUserSerial();
            synchronized (BINDING_WRITES) {
                SharedPreferences preferences = binding();
                return serial != NO_SERIAL && preferences.getLong(BOUND_SERIAL, NO_SERIAL) == serial
                        && !preferences.contains(PENDING_SERIAL);
            }
        } catch (SecurityException | IllegalStateException | ClassCastException unavailable) {
            return false;
        }
    }

    boolean isPendingWorkProfileActivation() {
        return pendingWorkProfileSerial() != NO_SERIAL;
    }

    private long pendingWorkProfileSerial() {
        try {
            if (!isOwnManagedProfile()) return NO_SERIAL;
            long serial = currentUserSerial();
            synchronized (BINDING_WRITES) {
                SharedPreferences preferences = binding();
                return serial != NO_SERIAL && !preferences.contains(BOUND_SERIAL)
                        && preferences.getLong(PENDING_SERIAL, NO_SERIAL) == serial ? serial : NO_SERIAL;
            }
        } catch (SecurityException | IllegalStateException | ClassCastException unavailable) {
            return NO_SERIAL;
        }
    }

    enum WorkProfileSetup {
        BOUND(R.string.work_setup_bound),
        ACTIVATION_PENDING(R.string.work_setup_activation_pending),
        ENTRY_CANDIDATE(R.string.work_setup_entry_candidate),
        QUIET(R.string.environment_work_quiet_description),
        CREATE(R.string.environment_create_description),
        WRONG_PROFILE(R.string.work_setup_wrong_profile),
        ALREADY_MANAGED(R.string.work_setup_existing_profile),
        PROFILE_TYPE_UNKNOWN(R.string.work_setup_profile_type_unknown),
        UNSUPPORTED(R.string.work_setup_unsupported),
        SYSTEM_SETUP_UNAVAILABLE(R.string.work_setup_system_setup_unavailable),
        SYSTEM_LOCKED(R.string.work_setup_system_locked),
        ORGANIZATION_MANAGED(R.string.work_setup_organization_managed),
        SYSTEM_RESTRICTED(R.string.work_setup_system_restricted),
        SYSTEM_PROVISIONING_DENIED(R.string.work_setup_system_provisioning_denied),
        SYSTEM_STATUS_UNAVAILABLE(R.string.work_setup_system_status_unavailable);

        final int description;

        WorkProfileSetup(int description) {
            this.description = description;
        }
    }

    WorkProfileSetup workProfileSetup() {
        if (isBoundWorkProfile()) return WorkProfileSetup.BOUND;
        try {
            if (policy == null || users == null) return WorkProfileSetup.SYSTEM_STATUS_UNAVAILABLE;
            if (!users.isUserUnlocked()) return WorkProfileSetup.SYSTEM_LOCKED;
            if (users.isManagedProfile() || (Build.VERSION.SDK_INT >= 33 && users.isProfile())) {
                if (isPendingWorkProfileActivation()) return WorkProfileSetup.ACTIVATION_PENDING;
                return WorkProfileSetup.WRONG_PROFILE;
            }
            if (policy.isOrganizationOwnedDeviceWithManagedProfile()) return WorkProfileSetup.ORGANIZATION_MANAGED;
            Map<UserHandle, WorkProfileType> targets;
            try {
                targets = crossProfileTypes(context.getSystemService(CrossProfileApps.class));
            } catch (RuntimeException unavailable) {
                // The independent launcher view can still confirm an existing work profile.
                return existingProfiles(Map.of()) == WorkProfileType.MANAGED
                        ? WorkProfileSetup.ALREADY_MANAGED : WorkProfileSetup.SYSTEM_STATUS_UNAVAILABLE;
            }
            UserHandle target = relatedWorkProfile(targets);
            if (target != null) {
                return users.isQuietModeEnabled(target) ? WorkProfileSetup.QUIET : WorkProfileSetup.ENTRY_CANDIDATE;
            }
            if (!packages.hasSystemFeature(PackageManager.FEATURE_MANAGED_USERS)) {
                return WorkProfileSetup.UNSUPPORTED;
            }
            WorkProfileType existing = existingProfiles(targets);
            if (existing == WorkProfileType.MANAGED) return WorkProfileSetup.ALREADY_MANAGED;
            if (existing == WorkProfileType.UNKNOWN) return WorkProfileSetup.PROFILE_TYPE_UNKNOWN;
            if (users.hasUserRestriction(UserManager.DISALLOW_ADD_MANAGED_PROFILE)) {
                return WorkProfileSetup.SYSTEM_RESTRICTED;
            }
            if (!policy.isProvisioningAllowed(PROVISION_ACTION)) return WorkProfileSetup.SYSTEM_PROVISIONING_DENIED;
            return findProvisioningHandler() == null ? WorkProfileSetup.SYSTEM_SETUP_UNAVAILABLE : WorkProfileSetup.CREATE;
        } catch (RuntimeException unavailable) {
            return WorkProfileSetup.SYSTEM_STATUS_UNAVAILABLE;
        }
    }

    String workProfileChecks(WorkProfileSetup setup) {
        String checks = context.getString(R.string.work_setup_checks,
                describeCheck(() -> packages.hasSystemFeature(PackageManager.FEATURE_MANAGED_USERS)),
                describeCheck(() -> policy.isProvisioningAllowed(PROVISION_ACTION)),
                describeCheck(() -> findProvisioningHandler() != null),
                describeCheck(() -> users.hasUserRestriction(UserManager.DISALLOW_ADD_MANAGED_PROFILE)));
        if (setup != WorkProfileSetup.SYSTEM_PROVISIONING_DENIED) return checks;
        String adminUser = Build.VERSION.SDK_INT >= 34 ? describeCheck(() -> users.isAdminUser())
                : context.getString(R.string.work_setup_check_unsupported_api);
        String headless = Build.VERSION.SDK_INT >= 31 ? describeCheck(UserManager::isHeadlessSystemUserMode)
                : context.getString(R.string.work_setup_check_unsupported_api);
        return checks + "\n\n" + context.getString(R.string.work_setup_denied_checks,
                describeCheck(() -> packages.hasSystemFeature(PackageManager.FEATURE_DEVICE_ADMIN)),
                describeCheck(() -> users.isSystemUser()), adminUser, headless);
    }

    private String describeCheck(BooleanSupplier read) {
        try {
            return context.getString(read.getAsBoolean() ? R.string.work_setup_check_yes : R.string.work_setup_check_no);
        } catch (RuntimeException unavailable) {
            return context.getString(R.string.work_setup_check_unknown);
        }
    }

    public boolean canEnterWorkProfile() {
        return workProfileSetup() == WorkProfileSetup.ENTRY_CANDIDATE;
    }

    public void enterWorkProfile() {
        try {
            CrossProfileApps profiles = context.getSystemService(CrossProfileApps.class);
            UserHandle target = workProfileTarget(profiles);
            if (target != null) {
                profiles.startMainActivity(new ComponentName(context, MainActivity.class), target);
                return;
            }
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            throw new IllegalStateException(context.getString(R.string.work_setup_manual_entry), unavailable);
        }
        throw new IllegalStateException(context.getString(R.string.work_setup_manual_entry));
    }

    private UserHandle workProfileTarget(CrossProfileApps profiles) {
        UserHandle target = relatedWorkProfile(crossProfileTypes(profiles));
        return target != null && !users.isQuietModeEnabled(target) ? target : null;
    }

    private Map<UserHandle, WorkProfileType> crossProfileTypes(CrossProfileApps profiles) {
        if (profiles == null || users == null || users.isManagedProfile()
                || (Build.VERSION.SDK_INT >= 33 && users.isProfile())) {
            return Map.of();
        }
        Map<UserHandle, WorkProfileType> targets = new HashMap<>();
        // This API identifies a copy of our package, not the administrator or local binding.
        for (UserHandle target : profiles.getTargetUserProfiles()) {
            if (target == null || Process.myUserHandle().equals(target)) continue;
            targets.put(target, classifyProfile(target, profiles));
        }
        return targets;
    }

    private UserHandle relatedWorkProfile(Map<UserHandle, WorkProfileType> targets) {
        UserHandle work = null;
        for (Map.Entry<UserHandle, WorkProfileType> target : targets.entrySet()) {
            if (Build.VERSION.SDK_INT >= 35 && target.getValue() != WorkProfileType.MANAGED) continue;
            if (work != null) return null;
            work = target.getKey();
        }
        return work;
    }

    public Intent createProvisioningIntent() {
        WorkProfileSetup setup = workProfileSetup();
        if (setup != WorkProfileSetup.CREATE) throw new IllegalStateException(context.getString(setup.description));
        ComponentName activity = findProvisioningHandler();
        if (activity == null) {
            throw new IllegalStateException(context.getString(R.string.work_setup_system_setup_unavailable));
        }
        PersistableBundle extras = new PersistableBundle();
        extras.putBoolean(PROVISION_MARKER, true);
        new EnvironmentStore(context).appendProvisioningMetadata(extras);
        return new Intent(PROVISION_ACTION)
                .setComponent(activity)
                .putExtra(DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME, admin)
                .putExtra(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE, extras);
    }

    /** Invoked only from the protected system provisioning-complete receiver. */
    @SuppressWarnings("deprecation")
    void completeProvisioning(Intent intent) {
        PersistableBundle extras = intent.getParcelableExtra(
                DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE);
        if (extras == null || !extras.getBoolean(PROVISION_MARKER)) return;
        synchronized (PROVISIONING_RUN) {
            if (!isOwnManagedProfile()) return;
            long serial = currentUserSerial();
            if (serial == NO_SERIAL) return;
            SharedPreferences preferences = binding();
            synchronized (BINDING_WRITES) {
                if (preferences.contains(BOUND_SERIAL)) return;
                long pending = preferences.getLong(PENDING_SERIAL, NO_SERIAL);
                if (pending != NO_SERIAL && pending != serial) return;
                if (pending == NO_SERIAL) stageWorkProfileActivation(preferences, serial, extras);
            }
            finishWorkProfileActivation(preferences, serial);
        }
    }

    private void stageWorkProfileActivation(SharedPreferences preferences, long serial, PersistableBundle extras) {
        SharedPreferences.Editor staged = preferences.edit().putLong(PENDING_SERIAL, serial);
        EnvironmentStore.stageProvisionedIdentity(staged, extras);
        if (!staged.commit()) {
            SharedPreferences.Editor cleanup = preferences.edit().remove(PENDING_SERIAL);
            EnvironmentStore.clearStagedProvisionedIdentity(cleanup);
            cleanup.apply();
            throw new IllegalStateException("无法保存工作资料激活记录。请重试。");
        }
    }

    /** May replay only the activation approved by Android for this verified local profile owner. */
    void retryPendingWorkProfileActivation() {
        synchronized (PROVISIONING_RUN) {
            if (isBoundWorkProfile()) return;
            long serial = pendingWorkProfileSerial();
            if (serial == NO_SERIAL) {
                throw new IllegalStateException("当前工作资料没有可继续的激活流程。请重新检查。");
            }
            try {
                if (!users.isUserUnlocked()) throw new IllegalStateException("当前工作资料未解锁。");
                finishWorkProfileActivation(binding(), serial);
            } catch (RuntimeException unavailable) {
                throw new IllegalStateException("Android 尚未完成工作资料激活。可以再次重试。", unavailable);
            }
        }
    }

    private void finishWorkProfileActivation(SharedPreferences preferences, long serial) {
        EnvironmentStore.recordProvisionedIdentity(context, preferences);
        policy.setProfileName(admin, PROFILE_NAME);
        new WorkPrivacyPolicy(context).applyDuringProvisioning();
        policy.setProfileEnabled(admin);
        synchronized (BINDING_WRITES) {
            if (!preferences.edit().putLong(BOUND_SERIAL, serial).remove(PENDING_SERIAL).commit()) {
                // commit() updates process memory even when its durable write fails.
                preferences.edit().remove(BOUND_SERIAL).putLong(PENDING_SERIAL, serial).apply();
                throw new IllegalStateException("无法保存工作资料绑定。请重试激活。");
            }
            SharedPreferences.Editor cleanup = preferences.edit();
            EnvironmentStore.clearStagedProvisionedIdentity(cleanup);
            cleanup.apply();
        }
    }

    public boolean isTargetLaunchable() {
        return targetStatus() == TargetStatus.VERIFIED;
    }

    enum TargetStatus {
        PROFILE_SETUP(R.string.work_target_setup, R.string.work_target_state_profile),
        OUTSIDE_ROUTE(R.string.work_target_personal_only, R.string.work_target_state_profile),
        MISSING(R.string.work_target_missing, R.string.work_target_state_missing),
        PAUSED(R.string.work_target_paused, R.string.work_target_state_paused),
        DISABLED(R.string.work_target_disabled, R.string.work_target_state_disabled),
        INSTALLER_MISMATCH(R.string.work_target_installer_mismatch, R.string.work_target_state_installer),
        SIGNER_MISMATCH(R.string.work_target_signer_mismatch, R.string.work_target_state_signer),
        UNAVAILABLE(R.string.work_target_unavailable, R.string.work_target_state_unavailable),
        NO_LAUNCHER(R.string.work_target_no_launcher, R.string.work_target_state_launcher),
        VERIFIED(R.string.work_target_verified, R.string.work_target_state_verified);

        final int description;
        final int label;

        TargetStatus(int description, int label) {
            this.description = description;
            this.label = label;
        }

        boolean canRepairInPlay() {
            return this == MISSING || this == INSTALLER_MISMATCH || this == SIGNER_MISMATCH || this == NO_LAUNCHER;
        }
    }

    private record TargetCheck(TargetStatus status, int verifiedUid, Intent launchIntent) {
        TargetCheck(TargetStatus status) {
            this(status, -1, null);
        }
    }

    TargetStatus targetStatus() {
        return inspectTarget(true).status;
    }

    TargetStatus personalTargetStatus() {
        return inspectPersonalTarget().status;
    }

    int targetSetupDescription() {
        return targetStatus().description;
    }

    private TargetCheck inspectTarget(boolean resolveLauncher) {
        boolean routeProfile = isRouteProfile();
        if (!routeProfile && !resolveLauncher) return new TargetCheck(TargetStatus.PROFILE_SETUP);
        try {
            ApplicationInfo target;
            try {
                target = packages.getApplicationInfo(TARGET_PACKAGE, PackageManager.MATCH_DISABLED_COMPONENTS);
            } catch (PackageManager.NameNotFoundException missing) {
                return new TargetCheck(routeProfile ? TargetStatus.MISSING : TargetStatus.PROFILE_SETUP);
            }
            if (!UserHandle.getUserHandleForUid(target.uid).equals(Process.myUserHandle())) {
                return new TargetCheck(TargetStatus.UNAVAILABLE);
            }
            if (!routeProfile) return new TargetCheck(TargetStatus.OUTSIDE_ROUTE);
            if (!PLAY_PACKAGE.equals(packages.getInstallSourceInfo(TARGET_PACKAGE).getInstallingPackageName())) {
                return new TargetCheck(TargetStatus.INSTALLER_MISMATCH);
            }
            if (!packages.hasSigningCertificate(TARGET_PACKAGE, TARGET_SIGNING_CERT, PackageManager.CERT_INPUT_SHA256)) {
                return new TargetCheck(TargetStatus.SIGNER_MISMATCH);
            }
            if ((target.flags & ApplicationInfo.FLAG_SUSPENDED) != 0) return new TargetCheck(TargetStatus.PAUSED);
            if (!target.enabled) return new TargetCheck(TargetStatus.DISABLED);
            if (!resolveLauncher) return new TargetCheck(TargetStatus.VERIFIED, target.uid, null);
            Intent launcher = resolveTargetLauncher(target.uid);
            return new TargetCheck(launcher == null ? TargetStatus.NO_LAUNCHER : TargetStatus.VERIFIED,
                    target.uid, launcher);
        } catch (PackageManager.NameNotFoundException | SecurityException | IllegalStateException unavailable) {
            return new TargetCheck(TargetStatus.UNAVAILABLE);
        }
    }

    private TargetCheck inspectPersonalTarget() {
        if (!PersonalRouteAccess.isAvailable(context)) return new TargetCheck(TargetStatus.PROFILE_SETUP);
        try {
            ApplicationInfo target;
            try {
                target = packages.getApplicationInfo(TARGET_PACKAGE, PackageManager.MATCH_DISABLED_COMPONENTS);
            } catch (PackageManager.NameNotFoundException missing) {
                return new TargetCheck(TargetStatus.MISSING);
            }
            if (!PersonalRouteAccess.hasDedicatedCurrentUserUid(packages, TARGET_PACKAGE, target.uid)) {
                return new TargetCheck(TargetStatus.UNAVAILABLE);
            }
            if (!packages.hasSigningCertificate(TARGET_PACKAGE, TARGET_SIGNING_CERT, PackageManager.CERT_INPUT_SHA256)) {
                return new TargetCheck(TargetStatus.SIGNER_MISMATCH);
            }
            if ((target.flags & ApplicationInfo.FLAG_SUSPENDED) != 0) return new TargetCheck(TargetStatus.PAUSED);
            if (!target.enabled) return new TargetCheck(TargetStatus.DISABLED);
            Intent launcher = resolveTargetLauncher(target.uid);
            return launcher == null ? new TargetCheck(TargetStatus.NO_LAUNCHER)
                    : new TargetCheck(TargetStatus.VERIFIED, target.uid, launcher);
        } catch (SecurityException | IllegalStateException unavailable) {
            return new TargetCheck(TargetStatus.UNAVAILABLE);
        }
    }

    TargetStatus workTargetPolicyStatus() {
        return isBoundWorkProfile() ? inspectTarget(false).status : TargetStatus.PROFILE_SETUP;
    }

    boolean resumePausedTarget() {
        if (!isBoundWorkProfile() || targetStatus() != TargetStatus.PAUSED) return false;
        try {
            return new EnvironmentActions(context).pauseTarget(false);
        } catch (IllegalStateException unavailable) {
            return false;
        }
    }

    void openTargetAppSettings(Activity activity) {
        if (isPrivateRouteProfile()) {
            openPrivateTargetSettings(activity);
            return;
        }
        if (!isBoundWorkProfile() || !tryOpenSystemSettings(activity,
                new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", TARGET_PACKAGE, null)))) {
            throw new IllegalStateException("请从当前工作资料的 Android 应用设置打开 ChatGPT 详情。");
        }
    }

    public boolean canOpenWorkPlayStore() {
        return canOpenWorkPlayStore(TARGET_PACKAGE);
    }

    public boolean canOpenWorkChromeInPlayStore() {
        return canOpenWorkPlayStore(CHROME_PACKAGE);
    }

    public boolean hasWorkChrome() {
        return isRouteProfile() && WorkNetworkApps.hasTrustedChrome(packages);
    }

    public boolean hasPlayStack() {
        return isRouteProfile() && WorkNetworkApps.hasTrustedPlayStack(packages);
    }

    public boolean isDefaultBrowserChrome() {
        return isRouteProfile() && hasSupportedWorkDefaultBrowser();
    }

    private boolean canOpenWorkPlayStore(String packageName) {
        try {
            return workPlayStoreIntent(packageName) != null;
        } catch (SecurityException unavailable) {
            return false;
        }
    }

    public void openTargetInWorkPlayStore(Activity activity) {
        openAppInWorkPlayStore(activity, TARGET_PACKAGE);
    }

    public void openWorkChromeInPlayStore(Activity activity) {
        openAppInWorkPlayStore(activity, CHROME_PACKAGE);
    }

    private void openAppInWorkPlayStore(Activity activity, String packageName) {
        requireLaunchPolicy(true);
        Intent listing = workPlayStoreIntent(packageName);
        if (listing == null) {
            throw new IllegalStateException("当前资料中的 Google Play 无法打开。");
        }
        try {
            activity.startActivity(listing);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            throw new IllegalStateException("当前资料中的 Google Play 无法打开。", unavailable);
        }
    }

    private Intent workPlayStoreIntent(String packageName) {
        if (!isRouteProfile() || !WorkNetworkApps.hasTrustedPlayStack(packages)) {
            return null;
        }
        Intent listing = new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + packageName))
                .setPackage(PLAY_PACKAGE);
        ResolveInfo handler = packages.resolveActivity(listing, PackageManager.MATCH_DEFAULT_ONLY);
        if (handler == null || handler.activityInfo == null || !canStart(handler.activityInfo)
                || !PLAY_PACKAGE.equals(handler.activityInfo.packageName)
                || !isAvailableToWorkUser(handler.activityInfo.applicationInfo)) {
            return null;
        }
        return listing.setComponent(new ComponentName(PLAY_PACKAGE, handler.activityInfo.name));
    }

    /** Returns -1 unless the approved target is available in the active route scope. */
    public int getTargetUid() {
        if (isPersonalRouteProfile()) return inspectPersonalTarget().verifiedUid;
        return inspectTarget(false).verifiedUid;
    }

    /** Checks that the work profile contains the supported dependencies for normal sign-in. */
    public boolean isWorkSignInReady() {
        return isBoundWorkProfile() && isRouteSignInReady();
    }

    public boolean isRouteSignInReady() {
        return isRouteProfile() && WorkNetworkApps.hasTrustedPlayStack(packages)
                && WorkNetworkApps.hasTrustedChrome(packages)
                && hasSupportedWorkDefaultBrowser();
    }

    /** Call after the one-use proof for the current isolated profile has been consumed. */
    public void launchTarget(Activity activity) {
        requireLaunchPolicy(false);
        if (!isRouteSignInReady()) {
            throw new IllegalStateException("请在当前资料内启用 Google Play 商店和服务，并将 Chrome 设为默认浏览器。");
        }
        TargetCheck target = inspectTarget(true);
        if (target.status != TargetStatus.VERIFIED) {
            throw new IllegalStateException(context.getString(target.status.description));
        }
        try {
            activity.startActivity(target.launchIntent);
        } catch (ActivityNotFoundException | SecurityException e) {
            throw new IllegalStateException("当前资料中的 ChatGPT 无法启动。", e);
        }
    }

    /** Launches the approved app only after a fresh one-use personal VPN proof. */
    public void launchPersonalTarget(Activity activity) {
        if (!isPersonalRouteProfile()) throw new IllegalStateException("请先开启个人模式。");
        TargetCheck target = inspectPersonalTarget();
        if (target.status != TargetStatus.VERIFIED) throw new IllegalStateException(context.getString(target.status.description));
        if (!(activity.getApplication() instanceof FingerprintApplication app)
                || app.vpnController() == null || !app.vpnController().readyForLaunch()) {
            throw new IllegalStateException("当前个人线路尚未完成本次启动核验。");
        }
        try {
            activity.startActivity(target.launchIntent);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            throw new IllegalStateException("无法打开当前个人资料中的 ChatGPT。", unavailable);
        }
    }

    private void requireLaunchPolicy(boolean allowTargetAbsent) {
        if (isBoundWorkProfile()) {
            if (!isOwnAlwaysOnLockdownEnabled()) {
                throw new IllegalStateException("专用工作资料的 VPN 阻断未启用。");
            }
            new WorkPrivacyPolicy(context).requireReady();
            return;
        }
        if (!isPrivateRouteProfile() || !(context instanceof FingerprintApplication application)
                || !application.vpnController().isEnvironmentLockdownEnabled()) {
            throw new IllegalStateException("Android 未确认当前私密空间的始终开启 VPN 与断线阻断。");
        }
        if (!privateLocationAllowsLaunch(allowTargetAbsent)) {
            throw new IllegalStateException("请在私密空间的应用详情中确认 ChatGPT 的定位权限未获授权。");
        }
    }

    enum PrivateLocationStatus { DENIED, NOT_INSTALLED, GRANTED, UNVERIFIED }

    PrivateLocationStatus privateLocationStatus() {
        if (!isPrivateRouteProfile()) return PrivateLocationStatus.UNVERIFIED;
        try {
            ApplicationInfo info = packages.getApplicationInfo(TARGET_PACKAGE, 0);
            if (!UserHandle.getUserHandleForUid(info.uid).equals(Process.myUserHandle())) {
                return PrivateLocationStatus.UNVERIFIED;
            }
            for (String permission : List.of(android.Manifest.permission.ACCESS_COARSE_LOCATION,
                    android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)) {
                if (packages.checkPermission(permission, TARGET_PACKAGE) == PackageManager.PERMISSION_GRANTED) {
                    return PrivateLocationStatus.GRANTED;
                }
            }
            return PrivateLocationStatus.DENIED;
        } catch (PackageManager.NameNotFoundException missing) {
            return PrivateLocationStatus.NOT_INSTALLED;
        } catch (RuntimeException unavailable) {
            return PrivateLocationStatus.UNVERIFIED;
        }
    }

    boolean privateLocationAllowsLaunch(boolean allowTargetAbsent) {
        PrivateLocationStatus status = privateLocationStatus();
        return status == PrivateLocationStatus.DENIED
                || (allowTargetAbsent && status == PrivateLocationStatus.NOT_INSTALLED);
    }

    void openPrivateTargetSettings(Activity activity) {
        openPrivateSettings(activity, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", TARGET_PACKAGE, null)));
    }

    void openPrivateVpnSettings(Activity activity) {
        openPrivateSettings(activity, new Intent(Settings.ACTION_VPN_SETTINGS));
    }

    void openPrivateDefaultAppsSettings(Activity activity) {
        openPrivateSettings(activity, new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
    }

    private void openPrivateSettings(Activity activity, Intent intent) {
        if (!isPrivateRouteProfile()) throw new IllegalStateException("请在已核验的私密空间内打开 Android 设置。");
        if (!tryOpenSystemSettings(activity, intent)) {
            throw new IllegalStateException("此设备未提供同一私密空间的设置入口。请从 Android 系统设置手动操作。");
        }
    }

    void openWorkProfileSettings(Activity activity) {
        if (!tryOpenSystemSettings(activity, new Intent(Settings.ACTION_SYNC_SETTINGS))
                && !tryOpenSystemSettings(activity, new Intent(Settings.ACTION_SETTINGS))) {
            throw new IllegalStateException(context.getString(R.string.work_setup_settings_unavailable));
        }
    }

    private boolean tryOpenSystemSettings(Activity activity, Intent intent) {
        try {
            ComponentName settings = ownSystemActivity(packages.resolveActivity(intent, SYSTEM_ACTIVITIES));
            if (settings == null) return false;
            activity.startActivity(intent.setComponent(settings));
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static byte[] certificatePin(String hex) {
        byte[] result = new byte[hex.length() / 2];
        for (int index = 0; index < result.length; index++) {
            result[index] = (byte) Integer.parseInt(hex.substring(index * 2, index * 2 + 2), 16);
        }
        return result;
    }

    /**
     * Returns the Android consent activity, or null when the VPN is already authorized.
     * Use only from the work profile in response to the user's VPN authorization action.
     */
    public Intent createVpnConsentIntent() {
        requireNoVpnConflict();
        return VpnService.prepare(context);
    }

    /** Call only in response to the user's explicit personal VPN authorization action. */
    public Intent personalConsentIntent() {
        requireNoPersonalVpnConflict();
        return VpnService.prepare(context);
    }

    void requireNoPersonalVpnConflict() {
        if (!isPersonalRouteProfile()) throw new IllegalStateException("请先开启个人模式。");
        checkPersonalVpnOwner();
    }

    /** Foreground only, after the user chooses to apply or connect a personal route. */
    Intent preparePersonalVpnForConnection() {
        if (!PersonalRouteAccess.isAvailable(context)) throw new IllegalStateException("请在个人区配置网络。");
        checkPersonalVpnOwner();
        return VpnService.prepare(context);
    }

    private void checkPersonalVpnOwner() {
        try {
            ConnectivityManager connectivity = context.getSystemService(ConnectivityManager.class);
            if (connectivity == null) throw new IllegalStateException("无法核对当前个人资料的 VPN 状态。");
            Network active = connectivity.getActiveNetwork();
            NetworkCapabilities capabilities = active == null ? null : connectivity.getNetworkCapabilities(active);
            if (active != null && capabilities == null) {
                throw new IllegalStateException("当前网络已变化，请重新核对个人 VPN 状态。");
            }
            if (capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    && capabilities.getOwnerUid() != Process.myUid()) {
                throw new IllegalStateException("个人资料已有其他 VPN 或无法核对 VPN 所有者。");
            }
        } catch (SecurityException unavailable) {
            throw new IllegalStateException("无法核对当前个人资料的 VPN 状态。", unavailable);
        }
    }

    public boolean isOwnAlwaysOnLockdownEnabled() {
        if (!isBoundWorkProfile()) {
            return false;
        }
        try {
            if (!context.getPackageName().equals(policy.getAlwaysOnVpnPackage(admin))
                    || !policy.isAlwaysOnVpnLockdownEnabled(admin)) {
                return false;
            }
            Set<String> exceptions = policy.getAlwaysOnVpnLockdownWhitelist(admin);
            return exceptions != null && exceptions.isEmpty();
        } catch (SecurityException | UnsupportedOperationException e) {
            return false;
        }
    }

    /** Use only from the explicit lockdown button, after the Android VPN consent flow. */
    public void enableOwnAlwaysOnLockdown() {
        requireNoVpnConflict();
        if (isOwnAlwaysOnLockdownEnabled()) {
            return;
        }
        if (VpnService.prepare(context) != null) {
            throw new IllegalStateException("请先在 Android 系统窗口授权专用 VPN。");
        }

        try {
            policy.setAlwaysOnVpnPackage(admin, context.getPackageName(), true, Collections.emptySet());
        } catch (PackageManager.NameNotFoundException | SecurityException
                | UnsupportedOperationException e) {
            throw new IllegalStateException("此工作资料无法启用 VPN 断线阻断。", e);
        }
        if (!isOwnAlwaysOnLockdownEnabled()) {
            throw new IllegalStateException("Android 未确认专用 VPN 断线阻断已启用。");
        }
    }

    private boolean isOwnManagedProfile() {
        return users != null && policy != null
                && users.isManagedProfile()
                && !policy.isOrganizationOwnedDeviceWithManagedProfile()
                && policy.isProfileOwnerApp(context.getPackageName())
                && policy.isAdminActive(admin);
    }

    private SharedPreferences binding() {
        return context.createDeviceProtectedStorageContext()
                .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    private long currentUserSerial() {
        return users.getSerialNumberForUser(Process.myUserHandle());
    }

    private enum WorkProfileType { NON_WORK, MANAGED, UNKNOWN }

    private WorkProfileType existingProfiles(Map<UserHandle, WorkProfileType> targets) {
        if (targets.containsValue(WorkProfileType.MANAGED)) return WorkProfileType.MANAGED;
        boolean unknown = targets.containsValue(WorkProfileType.UNKNOWN);
        for (UserHandle user : users.getUserProfiles()) {
            if (Process.myUserHandle().equals(user) || targets.containsKey(user)) continue;
            WorkProfileType type = classifyProfile(user, null);
            if (type == WorkProfileType.MANAGED) return WorkProfileType.MANAGED;
            if (type == WorkProfileType.UNKNOWN) unknown = true;
        }
        return unknown ? WorkProfileType.UNKNOWN : WorkProfileType.NON_WORK;
    }

    private WorkProfileType classifyProfile(UserHandle user, CrossProfileApps listedBy) {
        if (Build.VERSION.SDK_INT < 35) return WorkProfileType.UNKNOWN;
        String type = profileType(user);
        if (UserManager.USER_TYPE_PROFILE_MANAGED.equals(type)) return WorkProfileType.MANAGED;
        if (listedBy != null) {
            try {
                // Only use this query for a current getTargetUserProfiles() member.
                return listedBy.isManagedProfile(user) ? WorkProfileType.MANAGED : WorkProfileType.NON_WORK;
            } catch (RuntimeException | NoSuchMethodError unavailable) {
                // Keep examining the other profiles. This handle still has its launcher evidence.
            }
        }
        return UserManager.USER_TYPE_PROFILE_PRIVATE.equals(type) || UserManager.USER_TYPE_PROFILE_CLONE.equals(type)
                ? WorkProfileType.NON_WORK : WorkProfileType.UNKNOWN;
    }

    private String profileType(UserHandle user) {
        if (Build.VERSION.SDK_INT < 35) return null;
        try {
            LauncherApps launcher = context.getSystemService(LauncherApps.class);
            var info = launcher == null ? null : launcher.getLauncherUserInfo(user);
            return info == null ? null : info.getUserType();
        } catch (RuntimeException | NoSuchMethodError unavailable) {
            return null;
        }
    }

    private ComponentName findProvisioningHandler() {
        Intent request = new Intent(PROVISION_ACTION);
        ComponentName fallback = null;
        boolean multiple = false;
        ComponentName preferred = ownSystemActivity(packages.resolveActivity(request, SYSTEM_ACTIVITIES));
        for (ResolveInfo handler : packages.queryIntentActivities(request, SYSTEM_ACTIVITIES)) {
            ComponentName component = ownSystemActivity(handler);
            if (component == null) continue;
            if (component.equals(preferred)) return component;
            if (fallback == null) fallback = component;
            else if (!fallback.equals(component)) multiple = true;
        }
        return multiple ? null : fallback;
    }

    private ComponentName ownSystemActivity(ResolveInfo resolved) {
        if (resolved == null || resolved.activityInfo == null) return null;
        var activity = resolved.activityInfo;
        if (!canStart(activity) || "android".equals(activity.packageName)
                || !isAvailableToWorkUser(activity.applicationInfo)
                || (activity.applicationInfo.flags
                & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0) return null;
        return new ComponentName(activity.packageName, activity.name);
    }

    private boolean canStart(ActivityInfo activity) {
        return activity.enabled && activity.exported
                && (activity.permission == null || activity.permission.isEmpty()
                || context.checkSelfPermission(activity.permission) == PackageManager.PERMISSION_GRANTED);
    }

    private boolean isAvailableToWorkUser(ApplicationInfo info) {
        return info != null && info.enabled && (info.flags & ApplicationInfo.FLAG_SUSPENDED) == 0
                && UserHandle.getUserHandleForUid(info.uid).equals(Process.myUserHandle());
    }

    private boolean hasSupportedWorkDefaultBrowser() {
        // Resolve only; no browser is opened and no request is sent.
        Intent webLink = new Intent(Intent.ACTION_VIEW, Uri.parse("https://work-profile-check.invalid/"))
                .addCategory(Intent.CATEGORY_BROWSABLE);
        ResolveInfo resolved;
        try {
            resolved = packages.resolveActivity(webLink, PackageManager.MATCH_DEFAULT_ONLY);
        } catch (SecurityException e) {
            return false;
        }
        if (resolved == null || resolved.activityInfo == null) {
            return false;
        }
        var browser = resolved.activityInfo;
        return browser.enabled && browser.exported && isAvailableToWorkUser(browser.applicationInfo)
                && CHROME_PACKAGE.equals(browser.packageName);
    }

    private Intent resolveTargetLauncher(int verifiedUid) {
        Intent intent = packages.getLaunchIntentForPackage(TARGET_PACKAGE);
        ComponentName component = intent == null ? null : intent.getComponent();
        if (component == null || !TARGET_PACKAGE.equals(component.getPackageName())) return null;
        try {
            var activity = packages.getActivityInfo(component, 0);
            return canStart(activity) && TARGET_PACKAGE.equals(activity.packageName) && activity.applicationInfo != null
                    && activity.applicationInfo.uid == verifiedUid ? intent : null;
        } catch (PackageManager.NameNotFoundException missing) {
            return null;
        }
    }

    private void requireNoVpnConflict() {
        if (!isBoundWorkProfile()) {
            throw new IllegalStateException("请在已绑定且已启用的专用工作资料内操作。");
        }
        try {
            String configured = policy.getAlwaysOnVpnPackage(admin);
            if (configured != null && !context.getPackageName().equals(configured)) {
                throw new IllegalStateException("工作资料已有其他始终开启的 VPN。");
            }

            ConnectivityManager connectivity = context.getSystemService(ConnectivityManager.class);
            if (connectivity == null) {
                throw new IllegalStateException("无法核对工作资料的 VPN 状态。");
            }
            // The default network is resolved for our UID. Enumerating networks
            // can also show a VPN belonging to the personal profile.
            Network active = connectivity.getActiveNetwork();
            NetworkCapabilities capabilities =
                    active == null ? null : connectivity.getNetworkCapabilities(active);
            if (capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    && capabilities.getOwnerUid() != Process.myUid()) {
                throw new IllegalStateException("工作资料已有其他 VPN 或无法核对 VPN 所有者。");
            }
        } catch (SecurityException e) {
            throw new IllegalStateException("无法核对工作资料的 VPN 状态。", e);
        }
    }
}
