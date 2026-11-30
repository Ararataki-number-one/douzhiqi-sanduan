package org.fingerprintphone.mvp;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.VpnService;
import android.os.Process;
import android.os.UserHandle;

/** Personal-profile target verification, launch gate, and VPN conflict guard. */
public final class ProfileGate {
    public static final String TARGET_PACKAGE = PersonalTargetApp.CHATGPT.primaryPackage;
    static final String GEMINI_PACKAGE = PersonalTargetApp.GEMINI.primaryPackage;
    static final String GOOGLE_APP_PACKAGE = PersonalTargetApp.GEMINI.hostPackage;
    private static final String PLAY_PACKAGE = PersonalGoogleLogin.STORE_PACKAGE;

    private static final byte[] CHATGPT_SIGNING_CERT = certificatePin(
            "b24f4bfbb3cf293f938703b9d87027c1102cc36dc4fa206910e08927db40473c");
    private static final byte[] GOOGLE_OFFICIAL_CERT = certificatePin(
            "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83");

    private final Context context;
    private final PackageManager packages;

    public ProfileGate(Context context) {
        this.context = context.getApplicationContext();
        this.packages = this.context.getPackageManager();
    }

    public boolean isPersonalRouteProfile() {
        return PersonalRouteAccess.isEnabled(context);
    }

    public boolean canUseConfiguredRoute() {
        return isPersonalRouteProfile();
    }

    enum TargetStatus {
        PROFILE_SETUP,
        MISSING,
        HOST_MISSING,
        GMS_MISSING,
        PAUSED,
        DISABLED,
        SIGNER_MISMATCH,
        UNAVAILABLE,
        NO_LAUNCHER,
        VERIFIED;

        boolean canRepairInPlay() {
            return this == MISSING || this == HOST_MISSING || this == SIGNER_MISMATCH || this == NO_LAUNCHER;
        }
    }

    record TargetCheck(TargetStatus status, int primaryUid, int hostUid, int gmsUid, Intent launchIntent) {
        TargetCheck(TargetStatus status) {
            this(status, -1, -1, -1, null);
        }
    }

    TargetStatus personalTargetStatus() {
        return inspectPersonalTarget(PersonalTargetApp.selected(context)).status();
    }

    TargetStatus personalTargetStatus(PersonalTargetApp target) {
        return inspectPersonalTarget(target).status();
    }

    TargetCheck inspectPersonalTarget(PersonalTargetApp target) {
        if (!PersonalRouteAccess.isAvailable(context)) return new TargetCheck(TargetStatus.PROFILE_SETUP);
        return target == PersonalTargetApp.GEMINI ? inspectGemini() : inspectChatGpt();
    }

    /** Returns the verified UID of the active target app, or -1 if unverified. */
    public int getTargetUid() {
        return inspectPersonalTarget(PersonalTargetApp.selected(context)).primaryUid();
    }

    /** Launches the active target app only after a fresh one-use personal VPN proof. */
    public void launchPersonalTarget(Activity activity, PersonalTargetApp target) {
        if (!isPersonalRouteProfile()) throw new IllegalStateException("请先连接个人区双跳线路。");
        TargetCheck check = inspectPersonalTarget(target);
        if (check.status() != TargetStatus.VERIFIED || check.launchIntent() == null) {
            throw new IllegalStateException(describeStatus(target, check.status()));
        }
        if (!(activity.getApplication() instanceof FingerprintApplication app)
                || app.vpnController() == null || !app.vpnController().readyForLaunch()) {
            throw new IllegalStateException("当前个人线路尚未完成本次启动核验。");
        }
        try {
            activity.startActivity(check.launchIntent());
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            throw new IllegalStateException("无法打开当前个人资料中的 " + target.label + "。", unavailable);
        }
    }

    static String describeStatus(PersonalTargetApp target, TargetStatus status) {
        if (target == PersonalTargetApp.GEMINI) {
            return switch (status) {
                case MISSING -> "请从此手机的 Google Play 安装官方 Google Gemini 应用。";
                case HOST_MISSING -> "Gemini 需要本机官方 Google 应用（Google App）协同运行。请在 Google Play 安装或启用官方 Google 应用。";
                case GMS_MISSING -> "Gemini 需要本机可用的 Google Play 服务以完成账号授权。请检查 Google Play 服务是否已启用。";
                case SIGNER_MISMATCH -> "当前 Gemini 或 Google 应用的安装来源/签名未通过核验。请使用系统自带或 Google Play 官方版本。";
                case PAUSED -> "Gemini 或 Google 应用已被系统暂停，请先在应用设置中恢复。";
                case DISABLED -> "Gemini 或 Google 应用已停用，请先在应用设置中启用。";
                case NO_LAUNCHER -> "未找到官方 Gemini 的启动入口，请检查应用状态。";
                case VERIFIED -> "已核验本机官方 Gemini、Google 应用与 Google Play 服务。";
                case PROFILE_SETUP, UNAVAILABLE -> "当前个人资料暂时无法核验官方 Gemini。";
            };
        }
        return switch (status) {
            case MISSING -> "请从此手机的 Google Play 安装 OpenAI 官方 ChatGPT。";
            case SIGNER_MISMATCH -> "当前 ChatGPT 的签名未通过官方核验。请在 Google Play 核对 OpenAI 的官方版本。";
            case PAUSED -> "ChatGPT 已被系统暂停，请先在应用设置中恢复。";
            case DISABLED -> "ChatGPT 已停用，请先在应用设置中启用。";
            case NO_LAUNCHER -> "未找到官方 ChatGPT 的启动入口，请检查应用状态。";
            case VERIFIED -> "已核验本机官方 ChatGPT 的签名和启动入口。";
            case HOST_MISSING, GMS_MISSING, PROFILE_SETUP, UNAVAILABLE -> "当前个人资料暂时无法核验官方 ChatGPT。";
        };
    }

    private TargetCheck inspectChatGpt() {
        try {
            ApplicationInfo info;
            try {
                info = packages.getApplicationInfo(TARGET_PACKAGE, PackageManager.MATCH_DISABLED_COMPONENTS);
            } catch (PackageManager.NameNotFoundException missing) {
                return new TargetCheck(TargetStatus.MISSING);
            }
            if (!PersonalRouteAccess.hasDedicatedCurrentUserUid(packages, TARGET_PACKAGE, info.uid)) {
                return new TargetCheck(TargetStatus.UNAVAILABLE);
            }
            if (!packages.hasSigningCertificate(TARGET_PACKAGE, CHATGPT_SIGNING_CERT, PackageManager.CERT_INPUT_SHA256)) {
                return new TargetCheck(TargetStatus.SIGNER_MISMATCH);
            }
            if ((info.flags & ApplicationInfo.FLAG_SUSPENDED) != 0) return new TargetCheck(TargetStatus.PAUSED);
            if (!info.enabled) return new TargetCheck(TargetStatus.DISABLED);
            Intent launcher = resolveLauncher(TARGET_PACKAGE, info.uid);
            return launcher == null ? new TargetCheck(TargetStatus.NO_LAUNCHER)
                    : new TargetCheck(TargetStatus.VERIFIED, info.uid, -1, -1, launcher);
        } catch (SecurityException | IllegalStateException unavailable) {
            return new TargetCheck(TargetStatus.UNAVAILABLE);
        }
    }

    private TargetCheck inspectGemini() {
        try {
            ApplicationInfo bard;
            try {
                bard = packages.getApplicationInfo(GEMINI_PACKAGE, PackageManager.MATCH_DISABLED_COMPONENTS);
            } catch (PackageManager.NameNotFoundException missing) {
                return new TargetCheck(TargetStatus.MISSING);
            }
            if (!PersonalRouteAccess.hasDedicatedCurrentUserUid(packages, GEMINI_PACKAGE, bard.uid)) {
                return new TargetCheck(TargetStatus.UNAVAILABLE);
            }
            if (!isTrustedGoogleApp(bard, GEMINI_PACKAGE)) {
                return new TargetCheck(TargetStatus.SIGNER_MISMATCH);
            }
            if ((bard.flags & ApplicationInfo.FLAG_SUSPENDED) != 0) return new TargetCheck(TargetStatus.PAUSED);
            if (!bard.enabled) return new TargetCheck(TargetStatus.DISABLED);

            ApplicationInfo host;
            try {
                host = packages.getApplicationInfo(GOOGLE_APP_PACKAGE, PackageManager.MATCH_DISABLED_COMPONENTS);
            } catch (PackageManager.NameNotFoundException missing) {
                return new TargetCheck(TargetStatus.HOST_MISSING);
            }
            if (!PersonalRouteAccess.hasDedicatedCurrentUserUid(packages, GOOGLE_APP_PACKAGE, host.uid)
                    || host.uid == bard.uid) {
                return new TargetCheck(TargetStatus.HOST_MISSING);
            }
            if (!isTrustedGoogleApp(host, GOOGLE_APP_PACKAGE)) {
                return new TargetCheck(TargetStatus.SIGNER_MISMATCH);
            }
            if ((host.flags & ApplicationInfo.FLAG_SUSPENDED) != 0) return new TargetCheck(TargetStatus.PAUSED);
            if (!host.enabled) return new TargetCheck(TargetStatus.DISABLED);

            int gmsUid = PersonalGoogleLogin.trustedUid(context);
            if (gmsUid < 0 || gmsUid == bard.uid || gmsUid == host.uid) {
                return new TargetCheck(TargetStatus.GMS_MISSING);
            }

            Intent launcher = resolveLauncher(GEMINI_PACKAGE, bard.uid);
            return launcher == null ? new TargetCheck(TargetStatus.NO_LAUNCHER)
                    : new TargetCheck(TargetStatus.VERIFIED, bard.uid, host.uid, gmsUid, launcher);
        } catch (SecurityException | IllegalStateException unavailable) {
            return new TargetCheck(TargetStatus.UNAVAILABLE);
        }
    }

    private boolean isTrustedGoogleApp(ApplicationInfo info, String packageName) {
        if (!Process.myUserHandle().equals(UserHandle.getUserHandleForUid(info.uid))) return false;
        if ((info.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0) return true;
        try {
            if (PLAY_PACKAGE.equals(packages.getInstallSourceInfo(packageName).getInstallingPackageName())) return true;
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            // Fall through to official Google signing certificate check.
        }
        return packages.hasSigningCertificate(packageName, GOOGLE_OFFICIAL_CERT, PackageManager.CERT_INPUT_SHA256);
    }

    private Intent resolveLauncher(String packageName, int verifiedUid) {
        Intent intent = packages.getLaunchIntentForPackage(packageName);
        ComponentName component = intent == null ? null : intent.getComponent();
        if (component == null || !packageName.equals(component.getPackageName())) return null;
        try {
            ActivityInfo activity = packages.getActivityInfo(component, 0);
            boolean canStart = activity.enabled && activity.exported
                    && (activity.permission == null || activity.permission.isEmpty()
                    || context.checkSelfPermission(activity.permission) == PackageManager.PERMISSION_GRANTED);
            return canStart && packageName.equals(activity.packageName) && activity.applicationInfo != null
                    && activity.applicationInfo.uid == verifiedUid ? intent : null;
        } catch (PackageManager.NameNotFoundException missing) {
            return null;
        }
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

    private static byte[] certificatePin(String hex) {
        byte[] result = new byte[hex.length() / 2];
        for (int index = 0; index < result.length; index++) {
            result[index] = (byte) Integer.parseInt(hex.substring(index * 2, index * 2 + 2), 16);
        }
        return result;
    }
}
