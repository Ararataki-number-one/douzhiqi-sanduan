package org.fingerprintphone.mvp;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Process;
import android.os.UserHandle;
import android.provider.Settings;
import android.widget.Toast;

import java.util.function.Consumer;

/** Shared scoped system-intent launcher, notification permission helper, scope dialog, and 18s diagnostic UI. */
final class PersonalScopeDialogs {
    private static final String PREFS = "personal_ui_prefs";
    private static final String KEY_NOTIFICATION_PROMPTED = "notification_permission_prompted";

    private PersonalScopeDialogs() {}

    static boolean notificationsEnabled(Context context) {
        if (Build.VERSION.SDK_INT >= 33
                && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        return manager == null || manager.areNotificationsEnabled();
    }

    static void requestOrOpenNotificationSettings(Activity activity, int requestCode) {
        if (Build.VERSION.SDK_INT >= 33
                && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            SharedPreferences prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            boolean prompted = prefs.getBoolean(KEY_NOTIFICATION_PROMPTED, false);
            if (!prompted || activity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
                prefs.edit().putBoolean(KEY_NOTIFICATION_PROMPTED, true).apply();
                activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, requestCode);
                return;
            }
        }
        Intent settings = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName());
        openSystemSettings(activity, settings, null);
    }

    static void showScopeDialog(Activity activity, Consumer<String> onUnavailable) {
        PersonalTargetApp activeTarget = PersonalTargetApp.selected(activity);
        String traffic = activeTarget == PersonalTargetApp.GEMINI
                ? "当前仅放行 Gemini（含必需宿主 Google 应用与 Google Play 服务）以及斗之气三段走所选双跳，不会放行 ChatGPT。"
                : "当前仅放行官方 ChatGPT 与斗之气三段走所选双跳，不会放行 Gemini。";
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("分流范围与 VPN 设置")
                .setMessage(traffic + "\n\n"
                        + activity.getString(R.string.personal_route_scope_disconnect) + "\n\n"
                        + activity.getString(R.string.personal_route_scope_lockdown))
                .setPositiveButton("Android VPN 设置", (d, which) ->
                        openSystemSettings(activity, new Intent(Settings.ACTION_VPN_SETTINGS), onUnavailable))
                .setNegativeButton("关闭", null).create();
        dialog.setOnShowListener(ignored -> UiTheme.tintDialogButtons(dialog));
        dialog.show();
    }

    static void openSystemSettings(Activity activity, Intent request, Consumer<String> onUnavailable) {
        if (!openScopedSystemActivity(activity, request)) {
            String message = activity.getString(R.string.personal_route_action_unavailable);
            if (onUnavailable != null) onUnavailable.accept(message);
            else Toast.makeText(activity, message, Toast.LENGTH_SHORT).show();
        }
    }

    static boolean openScopedSystemActivity(Activity activity, Intent request) {
        try {
            ResolveInfo handler = activity.getPackageManager().resolveActivity(request,
                    PackageManager.MATCH_DEFAULT_ONLY | PackageManager.MATCH_SYSTEM_ONLY);
            if (handler == null || handler.activityInfo == null) return false;
            var info = handler.activityInfo;
            if (!info.enabled || !info.exported || info.applicationInfo == null
                    || "android".equals(info.packageName)
                    || (request.getPackage() != null && !request.getPackage().equals(info.packageName))
                    || !Process.myUserHandle().equals(UserHandle.getUserHandleForUid(info.applicationInfo.uid))) {
                return false;
            }
            activity.startActivity(request.setClassName(info.packageName, info.name));
            return true;
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            return false;
        }
    }

    static void showLoginTrafficDiagnostic(Activity activity, ProfileGate profile, VpnController vpn,
                                           boolean canStart) {
        PersonalTargetApp activeTarget = PersonalTargetApp.selected(activity);
        var snapshot = PersonalLoginTrafficCapture.snapshot();
        var builder = new AlertDialog.Builder(activity).setTitle("验证码提交诊断").setNegativeButton("关闭", null);
        boolean recording = snapshot != null && snapshot.running();
        boolean readyToStart = canStart && vpn.isVerifiedRouteReady();
        if (recording) {
            String state = snapshot.cuePlayed()
                    ? "提示音已发出，正在记录之后的流量。等记录结束后，再打开这里查看。"
                    : "正在倒计时。请切回 " + activeTarget.label + "，听到提示音时提交一次。";
            builder.setMessage(state)
                    .setPositiveButton(snapshot.cuePlayed() ? "提前结束" : "取消记录", (dialog, which) -> {
                        PersonalLoginTrafficCapture.finish();
                        showLoginTrafficDiagnostic(activity, profile, vpn, canStart);
                    });
        } else if (snapshot != null) {
            String report = loginTrafficReport(snapshot);
            builder.setMessage(report).setNeutralButton("复制结果",
                    (dialog, which) -> copyLoginTrafficReport(activity, report));
            if (readyToStart) {
                builder.setPositiveButton("再次倒计时",
                        (dialog, which) -> beginLoginTrafficDiagnostic(activity, profile, vpn, canStart));
            }
        } else {
            long switchSeconds = PersonalLoginTrafficCapture.CUE_MILLIS / 1000
                    - PersonalLoginTrafficCapture.BEFORE_SECONDS;
            String instructions = "先让 " + activeTarget.label + " 停在待提交页面，再从最近任务切回这里。请打开媒体音量。\n\n"
                    + "点「开始倒计时」后，在 " + switchSeconds + " 秒内切回 " + activeTarget.label + "。听到提示音时提交一次，"
                    + "等待 " + PersonalLoginTrafficCapture.AFTER_SECONDS + " 秒，再回这里查看结果。";
            builder.setMessage(readyToStart ? instructions : "请先连接并核验个人区双跳。\n\n" + instructions);
            if (readyToStart) {
                builder.setPositiveButton("开始倒计时",
                        (dialog, which) -> beginLoginTrafficDiagnostic(activity, profile, vpn, canStart));
            }
        }
        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(ignored -> UiTheme.tintDialogButtons(dialog));
        dialog.show();
    }

    private static void beginLoginTrafficDiagnostic(Activity activity, ProfileGate profile, VpnController vpn,
                                                    boolean canStart) {
        if (!canStart || !vpn.isVerifiedRouteReady()) {
            Toast.makeText(activity, "请先连接并核验个人区双跳。", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            if (!SubmitDiagnosticCue.isAudible(activity)) {
                Toast.makeText(activity, "请打开媒体音量，再开始倒计时。", Toast.LENGTH_LONG).show();
                return;
            }
            var scope = WorkNetworkApps.personalScope(activity, profile);
            if (vpn.isVerifiedRouteReady() && PersonalLoginTrafficCapture.start(
                    scope.targetUid(), scope.hostUid(), scope.targetApp().label,
                    scope.googleUid(), scope.browser() == null ? -1 : scope.browser().uid(),
                    scope.storeUid(), Process.myUid(),
                    SubmitDiagnosticCue::play, vpn::diagnosticLifecycleSnapshot)) {
                Toast.makeText(activity, "倒计时已开始。切回 " + scope.targetApp().label + "，听到提示音再提交。",
                        Toast.LENGTH_LONG).show();
                return;
            }
        } catch (RuntimeException unavailable) {
            // The package allowlist may change between showing and confirming the dialog.
        }
        Toast.makeText(activity, "无法开始记录。请检查线路状态或查看正在进行的记录。", Toast.LENGTH_LONG).show();
    }

    private static String loginTrafficReport(PersonalLoginTrafficCapture.Snapshot snapshot) {
        if (!snapshot.cuePlayed()) {
            return "本次没有有效提示音，无法生成逐秒结果。若没有取消记录，请检查媒体音量后重试。";
        }
        String targetName = snapshot.targetLabel() == null || snapshot.targetLabel().isBlank()
                ? "ChatGPT" : snapshot.targetLabel();
        boolean complete = !snapshot.timeline().isEmpty()
                && snapshot.timeline().stream().allMatch(PersonalLoginTrafficCapture.Second::covered);
        StringBuilder result = new StringBuilder(complete ? "记录窗口完整" : "记录窗口不完整");
        result.append("\n个人区 VPN · ")
                .append(snapshot.observedTunnel() ? "观测到数据包" : "未观测到数据包");
        appendTrafficCounts(result, targetName, snapshot.chatGpt(), snapshot.chatGptReplyFlows());
        if (snapshot.googleIncluded()) {
            appendTrafficCounts(result, "Google Play 服务", snapshot.google(), snapshot.googleReplyFlows());
        } else {
            result.append("\n\nGoogle Play 服务未纳入本次观察");
        }
        if (snapshot.storeIncluded()) {
            appendTrafficCounts(result, "Google Play 商店", snapshot.store(), snapshot.storeReplyFlows());
        } else {
            result.append("\n\nGoogle Play 商店未纳入本次观察");
        }
        if (snapshot.browserIncluded()) {
            appendTrafficCounts(result, "登录浏览器", snapshot.browser(), snapshot.browserReplyFlows());
        } else {
            result.append("\n\n登录浏览器未纳入本次观察");
        }
        result.append("\n\n非 443、DNS 与中继计数");
        var meta = snapshot.tunnelMeta();
        result.append("\nDNS(53) 查询 ").append(meta.dnsQueries())
                .append(" · 回复 ").append(meta.dnsReplies())
                .append(" · 未转发 ").append(meta.dnsBlocked())
                .append("\nDoT(853) 包数 ").append(meta.dot853Packets())
                .append(" · HTTP(80) ").append(meta.http80TcpPackets())
                .append(" · 其他端口 TCP ").append(meta.otherPortTcpPackets())
                .append(" / UDP ").append(meta.otherPortUdpPackets())
                .append(" · 非443未转发 ").append(meta.otherPortBlocked())
                .append("\n管理器443包 ").append(meta.manager443Packets())
                .append(" · 其他UID 443包 ").append(meta.otherUid443Packets())
                .append(" · 未归属包 ").append(snapshot.unattributedPackets())
                .append("\nIPv6 快拒 ").append(meta.ipv6FastRejects())
                .append(" · Fake-IPv6包 ").append(meta.fakeIpv6TcpPackets())
                .append(" · 非Fake-IPv6包 ").append(meta.otherIpv6TcpPackets())
                .append("\n中继 EAGAIN 重试 ").append(meta.relayWriteRetries())
                .append(" · 写丢弃 ").append(meta.relayWriteDrops());
        var unattr = snapshot.unattributed443();
        if (snapshot.unattributedPackets() > 0 && unattr != null) {
            result.append("\n未归属443 TCP 上行 ").append(unattr.tcpUpBytes())
                    .append(" B / 下行 ").append(unattr.tcpDownBytes())
                    .append(" B · SYN ").append(unattr.tcpSynSent())
                    .append("/").append(unattr.tcpSynAckRecv())
                    .append(" · RST ").append(unattr.tcpRstRecv() + unattr.tcpRstSent())
                    .append(" · FIN ").append(unattr.tcpFinPackets())
                    .append(" · IPv6 ").append(unattr.ipv6TcpPackets())
                    .append(" · UDP443 ").append(unattr.udp443Sent());
        }
        appendLifecycleSummary(result, snapshot.lifecycle());
        appendTrafficTimeline(result, snapshot, targetName);
        result.append("\n\n0 秒以提示音为准。仅记录包头/连接元数据与阶段计数，不含载荷、地址、域名或凭据。");
        return result.toString();
    }

    private static void appendLifecycleSummary(StringBuilder result,
                                               PersonalLoginTrafficCapture.LifecycleSummary lifecycle) {
        if (lifecycle == null || !lifecycle.available()) return;
        result.append("\n\n窗口内线路生命周期")
                .append("\n通道重建 ").append(lifecycle.routeGenerationChanged() ? "是" : "否")
                .append(" · 底层网络切换 ").append(lifecycle.transportEpochChanged() ? "是" : "否")
                .append(" · 默认网络epoch +").append(lifecycle.networkEpochDelta())
                .append("\n续期 ").append(lifecycle.leaseRenewals())
                .append(" · 阻断 ").append(lifecycle.verifyBlocks())
                .append(" · 停转发 ").append(lifecycle.forwardingStops())
                .append(" · TUN重挂 ").append(lifecycle.tunAttaches())
                .append(" · 底层回调 ").append(lifecycle.underlayCallbacks())
                .append(" · 应用变更 ").append(lifecycle.packageChanges());
        if (!lifecycle.recentStages().isEmpty()) {
            result.append("\n阶段记录");
            for (String stage : lifecycle.recentStages()) {
                result.append("\n  ").append(stage);
            }
        }
    }

    private static void copyLoginTrafficReport(Activity activity, String report) {
        var clipboard = activity.getSystemService(ClipboardManager.class);
        if (clipboard == null) {
            Toast.makeText(activity, "剪贴板暂不可用。", Toast.LENGTH_SHORT).show();
            return;
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("验证码提交诊断", report));
        Toast.makeText(activity, "已复制诊断计数。", Toast.LENGTH_SHORT).show();
    }

    private static void appendTrafficCounts(StringBuilder result, String app, PersonalLoginTrafficCapture.Counts counts,
                                            int replyFlows) {
        result.append("\n\n").append(app).append("\nTCP 数据上行 ").append(counts.tcpUpBytes())
                .append(" B · 下行 ").append(counts.tcpDownBytes()).append(" B")
                .append("\n提示音后，同一 TCP 连接先发后收 ").append(replyFlows).append(" 条")
                .append("\nUDP 443 尝试 ").append(counts.udp443Sent())
                .append(" · 未转发 ").append(counts.blockedPackets())
                .append("\n握手 SYN ").append(counts.tcpSynSent())
                .append(" / SYN-ACK ").append(counts.tcpSynAckRecv())
                .append(" · RST 收").append(counts.tcpRstRecv())
                .append("/发").append(counts.tcpRstSent())
                .append(" · FIN ").append(counts.tcpFinPackets())
                .append(" · IPv6包 ").append(counts.ipv6TcpPackets())
                .append("\n提示音后 新建SYN ").append(counts.postCueSynSent())
                .append(" / SYN-ACK ").append(counts.postCueSynAckRecv())
                .append(" · RST ").append(counts.postCueRst())
                .append(" · FIN ").append(counts.postCueFin());
    }

    private static void appendTrafficTimeline(StringBuilder result, PersonalLoginTrafficCapture.Snapshot snapshot,
                                              String targetName) {
        result.append("\n\n逐秒 TCP 上行/下行（字节）\n").append(targetName);
        if (snapshot.googleIncluded()) result.append(" · Google Play 服务");
        if (snapshot.storeIncluded()) result.append(" · Google Play 商店");
        if (snapshot.browserIncluded()) result.append(" · 登录浏览器");
        for (var second : snapshot.timeline()) {
            int from = second.relativeSecond();
            result.append('\n').append(relativeSecondLabel(from)).append('～').append(relativeSecondLabel(from + 1)).append(" 秒  ");
            if (!second.covered()) {
                result.append("未完整记录");
                continue;
            }
            appendSecondBytes(result, second.chatGpt());
            if (snapshot.googleIncluded()) appendSecondBytes(result.append(" · "), second.google());
            if (snapshot.storeIncluded()) appendSecondBytes(result.append(" · "), second.store());
            if (snapshot.browserIncluded()) appendSecondBytes(result.append(" · "), second.browser());
        }
    }

    private static String relativeSecondLabel(int second) {
        return second > 0 ? "+" + second : Integer.toString(second);
    }

    private static void appendSecondBytes(StringBuilder result, PersonalLoginTrafficCapture.Counts counts) {
        result.append(counts.tcpUpBytes()).append('/').append(counts.tcpDownBytes());
    }
}
