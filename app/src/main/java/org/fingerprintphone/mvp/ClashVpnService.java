package org.fingerprintphone.mvp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import org.json.JSONObject;

import io.github.oviron.libmihomo.Clash;
import io.github.oviron.libmihomo.TunInterface;

import java.io.FileDescriptor;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/** Personal-profile Clash split-TUN VPN backend for a single selected AI app. */
public final class ClashVpnService extends VpnService {
    private static final Object SERVICE_LOCK = new Object();
    private static final Object SETUP_LOCK = new Object();
    private static final String CHANNEL = "personal_vpn";
    private static final String ACTION_STOP_FROM_NOTIFICATION = "org.fingerprintphone.mvp.ACTION_STOP_VPN";
    private static final int NOTIFICATION_ID = 42;
    private static final int REQUEST_OPEN_HOME = 4201;
    private static final int REQUEST_STOP_VPN = 4202;
    private static final int MTU = 1400;
    private static final int RELAY_SOCKET_BUFFER_BYTES = 512 * 1024;
    private static final String ADDRESS = "172.19.0.1";
    private static final String ADDRESS6 = "fdfe:dcba:9876::1";
    private static final String DNS = "172.19.0.2";

    private static ClashVpnService foregroundService;
    private static CompletableFuture<String> pendingSetup;
    private volatile boolean routeActive;
    private final AtomicLong failedProtectGeneration = new AtomicLong();
    private final AtomicBoolean stopFromNotificationInFlight = new AtomicBoolean();
    private volatile long tunGeneration;
    private volatile ParcelFileDescriptor personalFence;
    private volatile WorkNetworkApps.PersonalScope personalScope;
    private volatile boolean revoked;
    private boolean coreStarted;
    private volatile boolean ipv4OnlyExit;
    private volatile VerifiedTunRelay promotionRelay;
    private volatile PersonalNotificationState.Snapshot lastNotification;

    static ClashVpnService startRoute(Context context, ClashRoute route, boolean requirePersonalAlwaysOn)
            throws Exception {
        ProfileGate profile = new ProfileGate(context);
        if (!profile.isPersonalRouteProfile() || !PersonalRouteAccess.isEnabled(context)) {
            throw new VpnController.Failure("请先开启个人模式双跳线路。");
        }
        profile.requireNoPersonalVpnConflict();
        ClashVpnService service;
        synchronized (SERVICE_LOCK) {
            if (foregroundService == null) {
                context.startForegroundService(new Intent(context, ClashVpnService.class));
            }
            long deadline = SystemClock.elapsedRealtime() + 5_000;
            while (foregroundService == null) {
                long remaining = deadline - SystemClock.elapsedRealtime();
                if (remaining <= 0) throw new VpnController.Failure("当前 VPN 代理服务未能启动。");
                SERVICE_LOCK.wait(remaining);
            }
            service = foregroundService;
        }
        service.establishRoute(route, requirePersonalAlwaysOn, null);
        return service;
    }

    static boolean hasPersonalFence() {
        synchronized (SERVICE_LOCK) {
            return foregroundService != null && !foregroundService.revoked
                    && foregroundService.personalFence != null;
        }
    }

    static boolean personalFenceHasTarget(int uid) {
        synchronized (SERVICE_LOCK) {
            WorkNetworkApps.PersonalScope scope = foregroundService == null ? null : foregroundService.personalScope;
            return uid >= 0 && foregroundService != null && !foregroundService.revoked
                    && foregroundService.personalFence != null && scope != null && scope.targetUid() == uid;
        }
    }

    static boolean hasPersonalAlwaysOn() {
        ClashVpnService service;
        synchronized (SERVICE_LOCK) {
            service = foregroundService;
        }
        return service != null && service.isPersonalAlwaysOn();
    }

    private boolean isPersonalAlwaysOn() {
        try {
            return !revoked && personalFence != null && isAlwaysOn();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    static void stopPersonalForeground() {
        ClashVpnService service;
        synchronized (SERVICE_LOCK) {
            service = foregroundService;
        }
        if (service != null) {
            try {
                service.stopRoute();
            } finally {
                try {
                    service.stopForeground(STOP_FOREGROUND_REMOVE);
                } catch (RuntimeException ignored) {
                    // Best-effort removal before stopping the service.
                }
                service.stopSelf();
            }
        }
    }

    static void updateNotificationIfRunning(PersonalNotificationState.Phase phase, String targetLabel,
                                            String egressIp, boolean loginAuxActive) {
        ClashVpnService service;
        synchronized (SERVICE_LOCK) {
            service = foregroundService;
        }
        if (service != null) {
            service.updateNotificationStatus(phase, targetLabel, egressIp, loginAuxActive);
        }
    }

    void updateNotificationStatus(PersonalNotificationState.Phase phase, String targetLabel,
                                  String egressIp, boolean loginAuxActive) {
        PersonalNotificationState.Snapshot next = new PersonalNotificationState.Snapshot(
                phase, targetLabel, egressIp, loginAuxActive);
        if (next.equals(lastNotification)) return;
        lastNotification = next;
        try {
            NotificationManager notifications = getSystemService(NotificationManager.class);
            if (notifications != null) {
                ensureNotificationChannel(notifications);
                notifications.notify(NOTIFICATION_ID, buildNotification(next));
            }
        } catch (RuntimeException ignored) {
            // Notification permission may be revoked on Android 13+; tunnel protection stays intact.
        }
    }

    private void ensureNotificationChannel(NotificationManager notifications) {
        NotificationChannel channel = new NotificationChannel(CHANNEL,
                "斗之气三段 · 个人应用 VPN", NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        notifications.createNotificationChannel(channel);
    }

    private Notification buildNotification(PersonalNotificationState.Snapshot snapshot) {
        Intent homeIntent = new Intent(this, PersonalRouteActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openHome = PendingIntent.getActivity(this, REQUEST_OPEN_HOME, homeIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification publicVersion = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_fingerprint_phone)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(snapshot.publicLockscreenText())
                .setCategory(Notification.CATEGORY_SERVICE)
                .build();
        Notification.Builder builder = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_fingerprint_phone)
                .setContentTitle(snapshot.title())
                .setContentText(snapshot.contentText())
                .setContentIntent(openHome)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion);
        if (snapshot.showDisconnectAction()) {
            Intent stopIntent = new Intent(this, ClashVpnService.class).setAction(ACTION_STOP_FROM_NOTIFICATION);
            PendingIntent stopPending = PendingIntent.getService(this, REQUEST_STOP_VPN, stopIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            builder.addAction(new Notification.Action.Builder(null, "断开", stopPending).build());
        }
        return builder.build();
    }

    private void handleStopFromNotification() {
        boolean isActive;
        synchronized (SERVICE_LOCK) {
            isActive = foregroundService == this;
        }
        if (!isActive) {
            NotificationManager notifications = getSystemService(NotificationManager.class);
            if (notifications != null) notifications.cancel(NOTIFICATION_ID);
            stopSelf();
            return;
        }
        if (!stopFromNotificationInFlight.compareAndSet(false, true)) return;
        updateNotificationStatus(PersonalNotificationState.Phase.STOPPING,
                PersonalTargetApp.selected(this).label, null, false);
        Thread worker = new Thread(() -> {
            try {
                if (getApplication() instanceof FingerprintApplication app && app.vpnController() != null) {
                    app.vpnController().stopPersonalRoute();
                } else {
                    stopPersonalForeground();
                }
            } catch (VpnController.Failure | RuntimeException ignored) {
                stopPersonalForeground();
            } finally {
                stopFromNotificationInFlight.set(false);
            }
        }, "vpn-notification-stop");
        worker.setDaemon(true);
        worker.start();
    }

    private void stopUnlessRecovering() {
        if (!revoked && personalFence != null && PersonalRouteAccess.isEnabled(this)) return;
        stopSelf();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP_FROM_NOTIFICATION.equals(intent.getAction())) {
            handleStopFromNotification();
            return START_NOT_STICKY;
        }
        NotificationManager notifications = getSystemService(NotificationManager.class);
        if (notifications != null) ensureNotificationChannel(notifications);
        PersonalNotificationState.Snapshot initial = lastNotification != null
                ? lastNotification
                : new PersonalNotificationState.Snapshot(PersonalNotificationState.Phase.CONNECTING,
                        PersonalTargetApp.selected(this).label, null, false);
        lastNotification = initial;
        startForeground(NOTIFICATION_ID, buildNotification(initial));
        if (!PersonalRouteAccess.isEnabled(this)) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        synchronized (SERVICE_LOCK) {
            foregroundService = this;
            SERVICE_LOCK.notifyAll();
        }
        return START_NOT_STICKY;
    }

    private synchronized void establishRoute(ClashRoute route, boolean requirePersonalAlwaysOn,
                                             java.net.Inet4Address sessionAddress) throws Exception {
        if (revoked) throw new VpnController.Failure("Android 已撤销当前 VPN 授权。");
        if (routeActive) return;
        synchronized (SETUP_LOCK) {
            if (setupInProgress()) {
                throw new VpnController.Failure("上次代理配置仍在处理，请稍后重试。");
            }
        }
        Clash core = Clash.INSTANCE;
        try {
            ensurePersonalFence();
            if (requirePersonalAlwaysOn && !isPersonalAlwaysOn()) {
                closePersonalFence();
                throw new VpnController.Failure("Android 未确认本应用是当前个人资料的始终开启 VPN，需要手动启动。");
            }
            core.load();
            if (!core.isLoaded()) {
                throw new VpnController.Failure("此设备的处理器架构不支持 Clash 线路引擎。");
            }
            coreStarted = true;
            ipv4OnlyExit = !route.supportsIpv6Egress();
            applyRuntimeProfile(core, route.runtimeProfile(sessionAddress));
            attachTun(core, personalFence, () -> !revoked && PersonalRouteAccess.isEnabled(this)
                            && (!requirePersonalAlwaysOn || isPersonalAlwaysOn()),
                    Map.of("api.ipify.org", new InetAddress[0], "api6.ipify.org", new InetAddress[0],
                            "checkip.amazonaws.com", new InetAddress[0]));
        } catch (Exception | LinkageError failure) {
            try {
                closeCore();
            } finally {
                stopUnlessRecovering();
            }
            throw failure;
        }
    }

    private void ensurePersonalFence() throws Exception {
        ProfileGate profile = new ProfileGate(this);
        profile.requireNoPersonalVpnConflict();
        var scope = WorkNetworkApps.personalScope(this, profile);
        var connectivity = getSystemService(ConnectivityManager.class);
        var network = connectivity == null ? null : connectivity.getActiveNetwork();
        var capabilities = network == null ? null : connectivity.getNetworkCapabilities(network);
        if (personalFenceMatches(scope) && capabilities != null
                && capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)
                && capabilities.getOwnerUid() == android.os.Process.myUid()) return;
        ParcelFileDescriptor next = openTun(scope.packages());
        ParcelFileDescriptor previous = personalFence;
        personalFence = next;
        personalScope = scope;
        if (previous != null) previous.close();
    }

    synchronized boolean personalFenceMatches(WorkNetworkApps.PersonalScope scope) {
        return !revoked && personalFence != null && scope.equals(personalScope);
    }

    synchronized void pausePersonalForwarding() {
        closeCore();
    }

    synchronized boolean isGatedPersonalCandidate() {
        return isRouteActive() && personalFence != null;
    }

    /** Replace the candidate engine on the same inert split TUN; do not issue a traffic grant. */
    synchronized void retryPersonalAddress(ClashRoute route, java.net.Inet4Address address, boolean systemAlwaysOn)
            throws Exception {
        if (!isGatedPersonalCandidate() || !PersonalRouteAccess.isEnabled(this) || route.retryableEntryHostname() == null)
            throw new VpnController.Failure("线路已变化，请重新连接。");
        closeCore();
        establishRoute(route, systemAlwaysOn, address);
    }

    private ParcelFileDescriptor openTun(Set<String> allowedApps) throws Exception {
        Builder builder = new Builder().setSession("斗之气三段 · 个人应用 VPN")
                .setMtu(MTU)
                .setBlocking(false)
                .addAddress(ADDRESS, 30)
                .addAddress(ADDRESS6, 126)
                .addRoute("0.0.0.0", 0)
                .addRoute("::", 0)
                .addDnsServer(DNS);
        for (String packageName : allowedApps) builder.addAllowedApplication(packageName);
        ParcelFileDescriptor tunnel = builder.establish();
        if (tunnel == null) {
            throw new VpnController.Failure("Android 未授权当前个人 VPN。请确认授权及现有 VPN 状态。");
        }
        trace(VpnTrace.Event.SYSTEM_TUN_OPENED);
        return tunnel;
    }

    private void attachTun(Clash core, ParcelFileDescriptor tunnel, BooleanSupplier authorizationCurrent,
                           Map<String, InetAddress[]> probeAddresses) throws Exception {
        if (!authorizationCurrent.getAsBoolean()) {
            throw new VpnController.Failure("Android VPN 授权已改变。");
        }
        long generation = ++tunGeneration;
        int nativeFd = startPromotionRelay(tunnel, probeAddresses, generation);
        core.startTUN(nativeFd, new TunInterface() {
            @Override
            public void protect(int fd) {
                if (!PersonalRouteAccess.isEnabled(ClashVpnService.this) || !ClashVpnService.this.protect(fd)) {
                    if (failedProtectGeneration.getAndAccumulate(generation, Math::max) < generation) {
                        VerifiedTunRelay activeRelay = promotionRelay;
                        if (activeRelay != null) activeRelay.closeIfGeneration(generation);
                        trace(VpnTrace.Event.SOCKET_PROTECTION_FAILED);
                        notifySocketProtectionFailure(generation);
                    }
                }
            }

            @Override
            public String resolverProcess(int protocol, String source, String target, int uid) {
                return "";
            }
        }, "fingerprint-clash", "gvisor", ADDRESS + "/30," + ADDRESS6 + "/126", DNS, MTU);
        if (failedProtectGeneration.get() == generation) {
            throw new VpnController.Failure("Android 代理套接字保护失败，转发已停止。");
        }
        if (!authorizationCurrent.getAsBoolean()) {
            throw new VpnController.Failure("线路或应用放行条件已改变，转发已停止。");
        }
        routeActive = true;
        trace(VpnTrace.Event.TUN_ATTACHED);
    }

    boolean protectionFailedFor(long generation) {
        return generation == tunGeneration && !revoked && failedProtectGeneration.get() == generation;
    }

    private int startPromotionRelay(ParcelFileDescriptor tunnel, Map<String, InetAddress[]> addresses, long generation)
            throws Exception {
        if (addresses == null || addresses.isEmpty()) throw new IOException("Missing probe destinations");
        FileDescriptor a = new FileDescriptor();
        FileDescriptor b = new FileDescriptor();
        Os.socketpair(OsConstants.AF_UNIX, OsConstants.SOCK_DGRAM, 0, a, b);
        tuneRelaySocket(a);
        tuneRelaySocket(b);
        try (ParcelFileDescriptor engine = ParcelFileDescriptor.dup(b)) {
            Os.fcntlInt(engine.getFileDescriptor(), OsConstants.F_SETFL, OsConstants.O_NONBLOCK);
            ParcelFileDescriptor pump = ParcelFileDescriptor.dup(a);
            try {
                promotionRelay = VerifiedTunRelay.start(tunnel, pump, getSystemService(ConnectivityManager.class),
                        addresses, generation, true, ipv4OnlyExit, () -> {
                    if (failedProtectGeneration.getAndAccumulate(generation, Math::max) < generation) {
                        notifySocketProtectionFailure(generation);
                    }
                });
            } catch (Exception | Error failure) {
                pump.close();
                throw failure;
            }
            return engine.detachFd();
        } finally {
            try { Os.close(a); } finally { Os.close(b); }
        }
    }

    private static void tuneRelaySocket(FileDescriptor fd) {
        try {
            Os.setsockoptInt(fd, OsConstants.SOL_SOCKET, OsConstants.SO_SNDBUF, RELAY_SOCKET_BUFFER_BYTES);
        } catch (ErrnoException | RuntimeException ignored) {
            // Keep platform defaults when kernel limits reject larger buffers.
        }
        try {
            Os.setsockoptInt(fd, OsConstants.SOL_SOCKET, OsConstants.SO_RCVBUF, RELAY_SOCKET_BUFFER_BYTES);
        } catch (ErrnoException | RuntimeException ignored) {
            // Keep platform defaults when kernel limits reject larger buffers.
        }
    }

    synchronized void allowVerifiedTrafficUntil(long deadline, BooleanSupplier stillCurrent) {
        if (promotionRelay != null) promotionRelay.allowUntil(deadline, stillCurrent);
    }

    private void notifySocketProtectionFailure(long generation) {
        if (getApplication() instanceof FingerprintApplication app && app.vpnController() != null) {
            app.vpnController().onClashSocketProtectionFailed(this, generation);
        } else {
            getMainExecutor().execute(() -> stopUnregisteredFailedTunnel(generation));
        }
    }

    private synchronized void stopUnregisteredFailedTunnel(long generation) {
        if (!protectionFailedFor(generation)) return;
        try {
            closeCore();
        } finally {
            stopSelf();
        }
    }

    private void trace(VpnTrace.Event event) {
        if (getApplication() instanceof FingerprintApplication application && application.vpnController() != null) {
            application.vpnController().traceRoute(event);
        }
    }

    private void applyRuntimeProfile(Clash core, JSONObject profile) throws Exception {
        Path home = Files.createTempDirectory(getCacheDir().toPath(), "clash-runtime-");
        Path file = home.resolve("config.yaml");
        byte[] data = profile.toString().replace("\\/", "/").getBytes(StandardCharsets.UTF_8);
        boolean handedOff = false;
        try {
            Os.mkfifo(file.toString(), 0600);
            String init = new JSONObject().put("home-dir", home.toString())
                    .put("version", Build.VERSION.SDK_INT).toString();
            CompletableFuture<String> result = new CompletableFuture<>();
            synchronized (SETUP_LOCK) {
                if (setupInProgress()) throw new IOException("Proxy engine configuration in progress");
                pendingSetup = result;
            }
            try {
                core.quickSetup(init, "{}", response -> {
                    releaseRuntimeProfile(file);
                    result.complete(response);
                });
                handedOff = true;
            } catch (RuntimeException | LinkageError failed) {
                result.completeExceptionally(failed);
                throw failed;
            }
            try {
                sendRuntimeProfile(file, data, result);
            } catch (IOException | ErrnoException failed) {
                cancelPendingRead(file, result);
                throw failed;
            }
            String error = result.get(8, TimeUnit.SECONDS);
            if (error == null || !error.isEmpty()) {
                throw new VpnController.Failure("代理引擎拒绝了该入口节点或双跳设置。");
            }
        } finally {
            Arrays.fill(data, (byte) 0);
            if (!handedOff) releaseRuntimeProfile(file);
        }
    }

    private static void sendRuntimeProfile(Path file, byte[] data, CompletableFuture<String> readiness)
            throws ErrnoException, IOException {
        long deadline = SystemClock.elapsedRealtime() + 5_000;
        FileDescriptor writer = null;
        try {
            while (writer == null && !readiness.isDone() && SystemClock.elapsedRealtime() < deadline) {
                try {
                    writer = Os.open(file.toString(), OsConstants.O_WRONLY | OsConstants.O_NONBLOCK
                            | OsConstants.O_CLOEXEC, 0);
                } catch (ErrnoException unavailable) {
                    if (unavailable.errno != OsConstants.ENXIO) throw unavailable;
                    SystemClock.sleep(25);
                }
            }
            if (writer == null) throw new IOException("Engine did not open its configuration pipe");
            int sent = 0;
            while (sent < data.length && SystemClock.elapsedRealtime() < deadline) {
                try {
                    sent += Os.write(writer, data, sent, data.length - sent);
                } catch (ErrnoException full) {
                    if (full.errno != OsConstants.EAGAIN) throw full;
                    SystemClock.sleep(25);
                }
            }
            if (sent != data.length) throw new IOException("Engine configuration pipe timed out");
        } finally {
            if (writer != null) Os.close(writer);
        }
    }

    private static void cancelPendingRead(Path file, CompletableFuture<String> readiness) {
        if (readiness.isDone()) return;
        FileDescriptor wake = null;
        try {
            wake = Os.open(file.toString(), OsConstants.O_RDWR | OsConstants.O_NONBLOCK
                    | OsConstants.O_CLOEXEC, 0);
        } catch (ErrnoException ignored) {
            // The reader has already removed the path or cannot open it.
        } finally {
            releaseRuntimeProfile(file);
            if (wake != null) {
                try {
                    Os.close(wake);
                } catch (ErrnoException ignored) {
                    // The result callback remains fenced until the native read finishes.
                }
            }
        }
    }

    private static void releaseRuntimeProfile(Path file) {
        try {
            Files.deleteIfExists(file);
            Files.deleteIfExists(file.getParent());
        } catch (IOException ignored) {
            // The cache directory contains no plaintext profile, even when it cannot be removed.
        }
    }

    private static boolean setupInProgress() {
        return pendingSetup != null && !pendingSetup.isDone();
    }

    boolean isRouteActive() {
        return routeActive && !revoked && failedProtectGeneration.get() != tunGeneration;
    }

    Traffic traffic() throws Exception {
        if (!isRouteActive()) throw new IOException("Proxy backend unavailable");
        JSONObject totals = new JSONObject(Clash.INSTANCE.getTotalTraffic());
        return new Traffic(totals.getLong("down"), totals.getLong("up"));
    }

    boolean canReachThroughExit(URI probe) {
        if (!isRouteActive()) return false;
        try {
            JSONObject request = new JSONObject().put("id", "exit-probe").put("method", "testDelay")
                    .put("data", new JSONObject().put("proxy-name", ClashRoute.EXIT)
                            .put("test-url", probe.toString()).put("timeout", 9_000).toString());
            CompletableFuture<String> result = new CompletableFuture<>();
            Clash.INSTANCE.invokeAction(request.toString(), result::complete);
            JSONObject response = new JSONObject(result.get(10, TimeUnit.SECONDS));
            return response.getInt("code") == 0 && response.getInt("data") > 0;
        } catch (Exception | LinkageError unavailable) {
            return false;
        }
    }

    synchronized void stopRoute() {
        try {
            closeCore();
        } finally {
            closePersonalFence();
        }
    }

    private void closePersonalFence() {
        ParcelFileDescriptor fence = personalFence;
        personalFence = null;
        personalScope = null;
        if (fence != null) try {
            fence.close();
        } catch (IOException unavailable) {
            throw new IllegalStateException("无法关闭个人应用 VPN。", unavailable);
        }
    }

    private void closeCore() {
        if (promotionRelay != null) {
            promotionRelay.close();
            promotionRelay = null;
        }
        routeActive = false;
        tunGeneration++;
        if (coreStarted) {
            coreStarted = false;
            synchronized (SETUP_LOCK) {
                if (!setupInProgress()) Clash.INSTANCE.stopTun();
            }
        }
    }

    @Override
    public void onRevoke() {
        routeActive = false;
        revoked = true;
        VerifiedTunRelay activeRelay = promotionRelay;
        if (activeRelay != null) activeRelay.close();
        trace(VpnTrace.Event.SYSTEM_VPN_REVOKED);
        notifyPersonalInterruption();
        stopSelf();
    }

    @Override
    public void onDestroy() {
        synchronized (SERVICE_LOCK) {
            if (foregroundService == this) foregroundService = null;
        }
        stopRoute();
        notifyPersonalInterruption();
        super.onDestroy();
    }

    private void notifyPersonalInterruption() {
        if (getApplication() instanceof FingerprintApplication app && app.vpnController() != null) {
            app.vpnController().onPersonalClashEnded(this);
        }
    }

    record Traffic(long rx, long tx) {}
}
