package org.fingerprintphone.mvp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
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
import java.net.URI;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/** The package's privately started TUN backend. The registered always-on service dispatches
 * into VpnController, which chooses the saved backend before opening a network. */
public final class ClashVpnService extends VpnService {
    private static final Object SERVICE_LOCK = new Object();
    private static final Object SETUP_LOCK = new Object();
    private static final String CHANNEL = "work_vpn";
    private static final int NOTIFICATION_ID = 42;
    private static final int MTU = 1400;
    private static final int RELAY_SOCKET_BUFFER_BYTES = 512 * 1024;
    private static final String ADDRESS = "172.19.0.1";
    private static final String ADDRESS6 = "fdfe:dcba:9876::1";
    private static final String DNS = "172.19.0.2";

    private static ClashVpnService foregroundService;
    private static CompletableFuture<String> pendingSetup;
    private volatile boolean routeActive;
    private final AtomicLong failedProtectGeneration = new AtomicLong();
    private volatile long tunGeneration;
    private volatile boolean privateRoute;
    private volatile boolean personalRoute;
    private volatile ParcelFileDescriptor personalFence;
    private volatile WorkNetworkApps.PersonalScope personalScope;
    private volatile boolean retainPrivateForeground;
    private volatile boolean revoked;
    private boolean coreStarted;
    private boolean restrictedToProbe;
    private volatile boolean ipv4OnlyExit;
    private volatile VerifiedTunRelay promotionRelay;

    static ClashVpnService startRoute(Context context, ClashRoute route, boolean keepForRecovery,
                                     boolean requirePersonalAlwaysOn) throws Exception {
        ProfileGate profile = new ProfileGate(context);
        boolean personal = profile.isPersonalRouteProfile() && PersonalRouteAccess.isEnabled(context);
        if (personal) profile.requireNoPersonalVpnConflict();
        else if (!PrivateProfileAccess.isEnabled(context) && !profile.isOwnAlwaysOnLockdownEnabled()) {
            throw new VpnController.Failure("请先启用工作资料的 VPN 断线阻断。");
        }
        ClashVpnService service;
        synchronized (SERVICE_LOCK) {
            if (foregroundService == null) {
                context.startForegroundService(new Intent(context, ClashVpnService.class));
            }
            long deadline = SystemClock.elapsedRealtime() + 5_000;
            while (foregroundService == null) {
                long remaining = deadline - SystemClock.elapsedRealtime();
                if (remaining <= 0) throw new VpnController.Failure(personal
                        ? "当前 VPN 代理服务未能启动。" : "工作资料的代理服务未能启动。");
                SERVICE_LOCK.wait(remaining);
            }
            service = foregroundService;
        }
        service.establishRoute(route, keepForRecovery, personal, requirePersonalAlwaysOn, null);
        return service;
    }

    static boolean hasPrivateLockdown() {
        ClashVpnService service;
        synchronized (SERVICE_LOCK) {
            service = foregroundService;
        }
        return service != null && service.isPrivateLockdown();
    }

    static void stopIdlePrivateForeground() {
        ClashVpnService service;
        synchronized (SERVICE_LOCK) {
            service = foregroundService;
        }
        if (service != null && service.privateRoute) service.releasePrivateForeground();
    }

    static boolean hasPersonalFence() {
        synchronized (SERVICE_LOCK) {
            return foregroundService != null && foregroundService.personalRoute && !foregroundService.revoked
                    && foregroundService.personalFence != null;
        }
    }

    static boolean personalFenceHasTarget(int uid) {
        synchronized (SERVICE_LOCK) {
            WorkNetworkApps.PersonalScope scope = foregroundService == null ? null : foregroundService.personalScope;
            return uid >= 0 && foregroundService != null && foregroundService.personalRoute
                    && !foregroundService.revoked && foregroundService.personalFence != null
                    && scope != null && scope.targetUid() == uid;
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
            return personalRoute && !revoked && personalFence != null && isAlwaysOn();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    static void stopPersonalForeground() {
        ClashVpnService service;
        synchronized (SERVICE_LOCK) {
            service = foregroundService;
        }
        if (service != null && (service.personalRoute || service.personalFence != null)) {
            try {
                service.stopRoute();
            } finally {
                service.stopSelf();
            }
        }
    }

    void retainPrivateForegroundForRecovery() {
        if (privateRoute && !revoked) retainPrivateForeground = true;
    }

    private synchronized void releasePrivateForeground() {
        retainPrivateForeground = false;
        if (!routeActive) stopSelf();
    }

    private void stopUnlessRecovering() {
        if (personalRoute && !revoked && personalFence != null && PersonalRouteAccess.isEnabled(this)) return;
        if (!privateRoute || revoked || !retainPrivateForeground) stopSelf();
    }

    private boolean isPrivateLockdown() {
        try {
            return privateRoute && !revoked && isAlwaysOn() && isLockdownEnabled();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        privateRoute = PrivateProfileAccess.isEnabled(this);
        personalRoute = !privateRoute && new ProfileGate(this).isPersonalRouteProfile()
                && PersonalRouteAccess.isEnabled(this);
        int title = privateRoute ? R.string.route_clash_private_notification : R.string.route_clash_notification;
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL,
                getText(title), NotificationManager.IMPORTANCE_LOW));
        startForeground(NOTIFICATION_ID, new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_fingerprint_phone)
                .setContentTitle(personalRoute ? "斗之气三段 · 个人应用 VPN" : getText(title))
                .setOngoing(true)
                .build());
        if (!personalRoute && !privateRoute && !new ProfileGate(this).isOwnAlwaysOnLockdownEnabled()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        synchronized (SERVICE_LOCK) {
            foregroundService = this;
            SERVICE_LOCK.notifyAll();
        }
        return START_NOT_STICKY;
    }

    private synchronized void establishRoute(ClashRoute route, boolean keepForRecovery, boolean personal,
                                             boolean requirePersonalAlwaysOn, java.net.Inet4Address sessionAddress) throws Exception {
        if (revoked) throw new VpnController.Failure("Android 已撤销当前 VPN 授权。");
        if (personal != personalRoute) throw new VpnController.Failure("当前资料的 VPN 类型已变化。");
        if (keepForRecovery) retainPrivateForegroundForRecovery();
        if (routeActive) return;
        synchronized (SETUP_LOCK) {
            if (setupInProgress()) {
                throw new VpnController.Failure("上次代理配置仍在处理，请稍后重试。");
            }
        }
        Clash core = Clash.INSTANCE;
        Set<String> candidateApps = Set.of(getPackageName());
        ParcelFileDescriptor candidate = null;
        try {
            if (personalRoute) {
                ensurePersonalFence();
                if (requirePersonalAlwaysOn && !isPersonalAlwaysOn()) {
                    closePersonalFence();
                    throw new VpnController.Failure("Android 未确认本应用是当前个人资料的始终开启 VPN，需要手动启动。");
                }
            } else if (privateRoute) {
                if (!keepForRecovery && prepare(this) != null) {
                    throw new VpnController.Failure("请先授予私密空间 VPN 权限。");
                }
                // Android may only report these flags when the VPN agent exists. Keep the
                // manager-only TUN inert until the platform confirms lockdown.
                candidate = openTun(candidateApps);
                awaitPrivateLockdown();
            }
            core.load();
            if (!core.isLoaded()) {
                throw new VpnController.Failure("此设备的处理器架构不支持 Clash 线路引擎。");
            }
            // Attach forwarding only after the exact configuration has loaded.
            coreStarted = true;
            ipv4OnlyExit = !route.supportsIpv6Egress();
            applyRuntimeProfile(core, route.runtimeProfile(sessionAddress));
            if (personalRoute) {
                attachTun(core, personalFence, true, () -> !revoked && PersonalRouteAccess.isEnabled(this)
                                && (!requirePersonalAlwaysOn || isPersonalAlwaysOn()),
                        Map.of("api.ipify.org", new InetAddress[0], "api6.ipify.org", new InetAddress[0],
                                "checkip.amazonaws.com", new InetAddress[0]));
            } else if (candidate != null) {
                attachTun(core, candidate, true, () -> true, null);
            } else {
                establishTun(core, candidateApps, true, () -> true, null);
            }
        } catch (Exception | LinkageError failure) {
            try {
                closeCore();
            } finally {
                stopUnlessRecovering();
            }
            throw failure;
        } finally {
            if (candidate != null) candidate.close();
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
        // Builder checks Android's prepared owner without changing it. Keep the original
        // fd over core failures so this UID stays in the split VPN while it is paused.
        ParcelFileDescriptor next = openTun(scope.packages());
        ParcelFileDescriptor previous = personalFence;
        personalFence = next;
        personalScope = scope;
        if (previous != null) previous.close();
    }

    synchronized boolean personalFenceMatches(WorkNetworkApps.PersonalScope scope) {
        return personalRoute && !revoked && personalFence != null && scope.equals(personalScope);
    }

    synchronized void pausePersonalForwarding() {
        closeCore();
    }

    synchronized boolean isGatedPersonalCandidate() {
        return personalRoute && isRouteActive() && restrictedToProbe && personalFence != null;
    }

    /** Replace the candidate engine on the same inert split TUN; do not issue a traffic grant. */
    synchronized void retryPersonalAddress(ClashRoute route, java.net.Inet4Address address, boolean systemAlwaysOn)
            throws Exception {
        if (!isGatedPersonalCandidate() || !PersonalRouteAccess.isEnabled(this) || route.retryableEntryHostname() == null)
            throw new VpnController.Failure("线路已变化，请重新连接。");
        closeCore();
        establishRoute(route, false, true, systemAlwaysOn, address);
    }

    synchronized void promoteVerifiedRoute(Set<String> allowedApps, BooleanSupplier authorizationCurrent,
                                           Map<String, InetAddress[]> probeAddresses) throws Exception {
        if (!isRouteActive() || !restrictedToProbe || !authorizationCurrent.getAsBoolean()
                || (privateRoute && !isPrivateLockdown())) {
            throw new VpnController.Failure("验收线路已变化，工作应用保持断网。");
        }
        Clash core = Clash.INSTANCE;
        routeActive = false;
        try {
            // Android enforces the same package's lockdown while the restricted interface
            // closes. The second interface uses the unchanged, already-verified core config.
            core.stopTun();
            trace(VpnTrace.Event.PROMOTION_TUN_CLOSED);
            establishTun(core, allowedApps, false, authorizationCurrent, probeAddresses);
        } catch (Exception | LinkageError blocked) {
            try {
                closeCore();
            } finally {
                stopUnlessRecovering();
            }
            throw blocked;
        }
    }

    private void establishTun(Clash core, Set<String> allowedApps, boolean probeOnly, BooleanSupplier authorizationCurrent,
                              Map<String, InetAddress[]> probeAddresses)
            throws Exception {
        if ((!privateRoute && (!new ProfileGate(this).isOwnAlwaysOnLockdownEnabled() || prepare(this) != null))
                || !authorizationCurrent.getAsBoolean()) {
            throw new VpnController.Failure("工作资料的 VPN 授权或断线阻断已改变。");
        }
        try (ParcelFileDescriptor tunnel = openTun(allowedApps)) {
            if (privateRoute) awaitPrivateLockdown();
            attachTun(core, tunnel, probeOnly, authorizationCurrent, probeAddresses);
        }
    }

    private ParcelFileDescriptor openTun(Set<String> allowedApps) throws Exception {
        int title = privateRoute ? R.string.route_clash_private_notification : R.string.route_clash_notification;
        Builder builder = new Builder().setSession(personalRoute ? "斗之气三段 · 个人应用 VPN" : getString(title))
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
            if (personalRoute) throw new VpnController.Failure("Android 未授权当前个人 VPN。请确认授权及现有 VPN 状态。");
            throw new IOException("TUN establish failed");
        }
        trace(VpnTrace.Event.SYSTEM_TUN_OPENED);
        return tunnel;
    }

    private void awaitPrivateLockdown() throws VpnController.Failure {
        long deadline = SystemClock.elapsedRealtime() + 1_200;
        do {
            if (isPrivateLockdown()) {
                trace(VpnTrace.Event.PRIVATE_LOCKDOWN_READ_BACK);
                return;
            }
            SystemClock.sleep(60);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new VpnController.Failure("请在私密空间的 Android VPN 设置开启始终连接和断线阻断。");
    }

    private void attachTun(Clash core, ParcelFileDescriptor tunnel, boolean probeOnly,
                           BooleanSupplier authorizationCurrent, Map<String, InetAddress[]> probeAddresses) throws Exception {
        if ((privateRoute && !isPrivateLockdown()) || !authorizationCurrent.getAsBoolean()) {
            throw new VpnController.Failure("Android VPN 授权或断线阻断已改变。");
        }
        long generation = ++tunGeneration;
        boolean useRelay = !probeOnly || personalRoute;
        int nativeFd = useRelay ? startPromotionRelay(tunnel, probeAddresses, generation) : tunnel.detachFd();
        core.startTUN(nativeFd, new TunInterface() {
                @Override
                public void protect(int fd) {
                    if ((privateRoute && !isPrivateLockdown()) || (personalRoute && !PersonalRouteAccess.isEnabled(ClashVpnService.this))
                            || !ClashVpnService.this.protect(fd)) {
                        if (failedProtectGeneration.getAndAccumulate(generation, Math::max) < generation) {
                            // Stop admitting packets on this exact TUN before queuing native teardown.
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
            }, "fingerprint-clash", useRelay ? "gvisor" : "system", ADDRESS + "/30," + ADDRESS6 + "/126", DNS, MTU);
        if (failedProtectGeneration.get() == generation) {
            throw new VpnController.Failure("Android 代理套接字保护失败，转发已停止。");
        }
        if (privateRoute && !isPrivateLockdown()) {
            throw new VpnController.Failure("Android 未确认私密空间的断线阻断，转发已停止。");
        }
        if (!authorizationCurrent.getAsBoolean()) {
            throw new VpnController.Failure("线路或应用放行条件已改变，转发已停止。");
        }
        restrictedToProbe = probeOnly;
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
                promotionRelay = VerifiedTunRelay.start(tunnel, pump, getSystemService(ConnectivityManager.class), addresses,
                        generation, personalRoute, ipv4OnlyExit, () -> {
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
        // Native holds its TUN lock during this callback; resolve or close only on a worker.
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

    private void notifyPrivateInterruption(PrivateInterruption reason) {
        if (getApplication() instanceof FingerprintApplication app && app.vpnController() != null) {
            app.vpnController().onPrivateClashInterrupted(this, reason);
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
        // Android's JSON writer escapes every slash. The pinned Go YAML reader
        // accepts JSON-shaped YAML but does not accept JSON's optional solidus escape.
        byte[] data = profile.toString().replace("\\/", "/").getBytes(StandardCharsets.UTF_8);
        boolean handedOff = false;
        try {
            // The engine expects a path. The FIFO carries decrypted bytes through kernel memory.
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
        restrictedToProbe = false;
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
        retainPrivateForeground = false;
        trace(VpnTrace.Event.SYSTEM_VPN_REVOKED);
        if (privateRoute) notifyPrivateInterruption(PrivateInterruption.REVOKED);
        if (personalRoute) notifyPersonalInterruption();
        stopSelf();
    }

    @Override
    public void onDestroy() {
        boolean unexpectedPrivateStop;
        synchronized (SERVICE_LOCK) {
            unexpectedPrivateStop = privateRoute && !revoked && routeActive && foregroundService == this;
            if (foregroundService == this) foregroundService = null;
        }
        stopRoute();
        if (unexpectedPrivateStop) notifyPrivateInterruption(PrivateInterruption.SERVICE_STOPPED);
        if (personalRoute) notifyPersonalInterruption();
        super.onDestroy();
    }

    private void notifyPersonalInterruption() {
        if (getApplication() instanceof FingerprintApplication app && app.vpnController() != null) {
            app.vpnController().onPersonalClashEnded(this);
        }
    }

    enum PrivateInterruption {
        REVOKED,
        SERVICE_STOPPED
    }

    record Traffic(long rx, long tx) {}
}
