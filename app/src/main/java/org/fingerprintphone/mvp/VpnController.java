package org.fingerprintphone.mvp;

import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.InetAddresses;
import android.net.IpPrefix;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.RouteInfo;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.ProtocolException;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;

final class VpnController {
    private static final long LAUNCH_PROOF_AGE_MILLIS = 5_000;
    private static final long HEALTH_INTERVAL_MILLIS = 15_000;
    private static final long PERSONAL_OUTAGE_RETRY_MILLIS = 60_000;
    private static final long VERIFIED_ROUTE_LEASE_MILLIS = 40_000;
    private static final int PERSONAL_BOOTSTRAP_RETRIES = 3;
    private static final int IO_TIMEOUT_MILLIS = 5_000;
    private static final int MAX_PROBE_RESPONSE_BYTES = 2_048;
    private static final URI CLASH_IPV4_PROBE_FALLBACK = URI.create("https://checkip.amazonaws.com/");

    private final Context context;
    private final ProfileGate profile;
    private final RouteStore routes;
    private final ConnectivityManager connectivity;
    private final ScheduledExecutorService healthWorker = Executors.newSingleThreadScheduledExecutor();
    private final ScheduledExecutorService gateWorker = Executors.newSingleThreadScheduledExecutor();
    private final Object tunnelLock = new Object();
    private final Object healthLock = new Object();
    private final AtomicLong networkEpoch = new AtomicLong();
    private final AtomicLong transportEpoch = new AtomicLong();
    private final AtomicLong packageScopeVersion = new AtomicLong();
    private volatile Network bestObservedUnderlay;
    private final Set<Network> blockedPhysicalNetworks = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final AtomicReference<ProbeProof> launchProof = new AtomicReference<>();
    private final AtomicBoolean personalSystemRestore = new AtomicBoolean();
    private final VpnTrace trace = new VpnTrace();

    private volatile ClashVpnService clashBackend;
    private volatile RouteConfiguration runningRoute;
    private volatile long runningTransportEpoch;
    private volatile DefaultArrival lastDefaultArrival;
    private volatile RouteLease routeLease;
    private volatile String routeFailure;
    private volatile boolean reviewCommitFailed;
    private volatile ProbeDiagnostics lastProbeDiagnostics;
    private volatile PersonalEvidenceSnapshot lastPersonalNetworkEvidence;
    private volatile long runningRouteGeneration;
    private ScheduledFuture<?> nextHealthCheck;
    private ScheduledFuture<?> leaseExpiry;
    private PromotionAttempt pendingPromotion;
    private ScheduledFuture<?> promotionExpiry;
    private int retryCount;
    private volatile boolean personalSessionArmed;
    private volatile boolean personalSystemSession;
    private volatile boolean personalAutoRestoreSuppressed;
    private int personalRetries;
    private boolean networkObserverRegistered;
    private HandlerThread networkObserverThread;

    VpnController(FingerprintApplication context) {
        this.context = context;
        profile = new ProfileGate(context);
        routes = new RouteStore(context);
        connectivity = context.getSystemService(ConnectivityManager.class);
    }

    boolean hasConfiguration() {
        return profile.canUseConfiguredRoute() && routes.exists();
    }

    synchronized RouteMode routeMode() {
        if (!profile.canUseConfiguredRoute()) {
            return RouteMode.MISSING;
        }
        try {
            RouteConfiguration route = readSavedConfiguration();
            return route == null ? RouteMode.MISSING : RouteMode.APP;
        } catch (Failure unavailable) {
            return RouteMode.UNREADABLE;
        }
    }

    synchronized ClashRoute savedClashConfiguration() throws Failure {
        requireConfiguredRouteProfile();
        RouteConfiguration saved = readSavedConfiguration();
        return saved == null ? null : saved.clash;
    }

    private RouteConfiguration readSavedConfiguration() throws Failure {
        try {
            return routes.load();
        } catch (Exception failed) {
            throw new Failure("无法读取设备上的加密线路。请重新保存。");
        }
    }

    synchronized void saveClashConfiguration(ClashRoute configuration) throws Failure {
        requireConfiguredRouteProfile();
        replaceConfiguration(RouteConfiguration.fromClash(configuration));
    }

    synchronized PersonalRouteEdit personalRouteForEdit() throws Failure {
        if (!PersonalRouteAccess.isAvailable(context)) throw new Failure("请在已解锁的个人资料打开线路设置。");
        return new PersonalRouteEdit(readRouteSnapshot());
    }

    synchronized PersonalRouteApplyResult saveAndConnectPersonalRoute(PersonalRouteEdit expected, ClashRoute route,
                                                                      RouteConfiguration.Binding binding) throws Failure {
        if (!profile.isPersonalRouteProfile()) throw new Failure("请先启用个人区专用线路。");
        if (expected == null || !expected.matches(readRouteSnapshot())) {
            throw new Failure("线路已在别处更新。请重新打开设置后再保存。");
        }
        if (binding == null || route == null) throw new Failure("请选择订阅入口和固定出口后再保存。");
        if (route.expectedEgress == null) throw new Failure("请填写固定出口对应的预期公网 IP。");
        try {
            profile.requireNoPersonalVpnConflict();
        } catch (IllegalStateException blocked) {
            throw new Failure(blocked.getMessage());
        }

        // Target scope and VPN proof do not change until the draft has matched the saved record.
        replaceConfiguration(RouteConfiguration.fromClash(route, binding));
        armPersonalSession();
        try {
            verifyWithPersonalEvidence(false, true, false);
            boolean connected = isVerifiedRouteReady();
            return new PersonalRouteApplyResult(true, connected, personalNetworkEvidence(),
                    connected ? null : "已保存线路，尚未确认当前连接。请重新检测。");
        } catch (Failure blocked) {
            return new PersonalRouteApplyResult(true, false, personalNetworkEvidence(), blocked.getMessage());
        } catch (RuntimeException | LinkageError unavailable) {
            String detail = "已保存线路，当前连接无法核验。请重新检测。";
            recordBlocked(detail);
            return new PersonalRouteApplyResult(true, false, personalNetworkEvidence(), detail);
        }
    }

    private RouteStore.Snapshot readRouteSnapshot() throws Failure {
        try {
            return routes.snapshot();
        } catch (Exception unavailable) {
            throw new Failure("无法读取本机线路。请重新打开设置。");
        }
    }

    synchronized void invalidateRuntimeVerification() throws Failure {
        requireConfiguredRouteProfile();
        lastPersonalNetworkEvidence = null;
        if (!ReverificationState.require(context)) {
            throw new Failure("无法记录重验状态。线路配置未更改。");
        }
        synchronized (tunnelLock) {
            stopForwardingLocked(profile.isPersonalRouteProfile() && hasRequiredRouteProtection()
                    && ClashVpnService.personalFenceHasTarget(profile.getTargetUid()));
        }
        clearHealthWarning();
    }

    synchronized void stopPersonalRoute() throws Failure {
        if (!PersonalRouteAccess.isAvailable(context)) throw new Failure("请在当前个人资料中停止应用 VPN。");
        lastPersonalNetworkEvidence = null;
        boolean stoppedPersistently = false;
        synchronized (tunnelLock) {
            PersonalGoogleLogin.clear();
            personalSessionArmed = false;
            personalSystemSession = false;
            personalAutoRestoreSuppressed = true;
            personalSystemRestore.set(false);
            personalRetries = 0;
            routeLease = null;
            invalidateProof();
            cancelHealthCheck();
            try {
                stoppedPersistently = PersonalRouteAccess.setEnabled(context, false);
            } catch (RuntimeException unavailable) {
                // Withdraw forwarding even if the opt-out cannot be written.
            } finally {
                try {
                    stopForwardingLocked();
                } finally {
                    try {
                        ClashVpnService.stopPersonalForeground();
                    } catch (RuntimeException | LinkageError unavailable) {
                        throw new Failure("无法确认个人 VPN 已停止。请检查 Android VPN 状态。");
                    }
                }
            }
        }
        clearHealthWarning();
        if (!stoppedPersistently) throw new Failure("个人 VPN 已停止，但未能保存关闭状态。");
    }

    synchronized void applyPersonalLoginBrowser(String packageName) throws Failure {
        if (packageName == null && !ClashVpnService.hasPersonalFence()) {
            if (!PersonalLoginBrowser.clear(context)) throw new Failure("未能关闭登录浏览器分流，请重试。");
            return;
        }
        if (!profile.isPersonalRouteProfile()) throw new Failure("请先连接个人区 VPN。");
        var browser = PersonalLoginBrowser.defaultBrowser(context);
        if (packageName != null && (browser == null || !packageName.equals(browser.packageName())))
            throw new Failure("请先将已安装的官方 Chrome 或 Brave 设为 Android 默认浏览器。");
        synchronized (tunnelLock) {
            boolean saved = packageName == null ? PersonalLoginBrowser.clear(context)
                    : PersonalLoginBrowser.setSelectedPackage(context, packageName);
            if (!saved)
                throw new Failure("未能保存登录浏览器设置，请重试。");
            stopForwardingLocked(ClashVpnService.personalFenceHasTarget(profile.getTargetUid()));
            lastPersonalNetworkEvidence = null;
        }
        confirmRouteAfterReview();
    }

    synchronized void applyPersonalGoogleLogin(boolean enabled) throws Failure {
        if (!PersonalRouteAccess.isAvailable(context)) throw new Failure("请在当前个人资料中配置 Google 登录分流。");
        int googleUid = -1;
        int storeUid = -1;
        if (enabled) {
            if (!profile.isPersonalRouteProfile() || routeMode() != RouteMode.APP)
                throw new Failure("请先保存个人区双跳线路。");
            googleUid = PersonalGoogleLogin.trustedUid(context);
            if (googleUid < 0)
                throw new Failure("当前个人资料中的 Google Play 服务不可用，或没有独立的应用身份。");
            storeUid = PersonalGoogleLogin.trustedStoreUid(context);
        }

        boolean keepFence;
        synchronized (tunnelLock) {
            if (!enabled && !PersonalGoogleLogin.isEnabled()) return;
            if (enabled && isPersonalGoogleLoginReady()) return;
            keepFence = canRecoverPersonalRoute();
            if (enabled) PersonalGoogleLogin.approve(googleUid, storeUid);
            else PersonalGoogleLogin.clear();
            lastPersonalNetworkEvidence = null;
            if (enabled || keepFence) stopForwardingLocked(keepFence);
        }

        if (enabled) {
            confirmRouteAfterReview();
            if (!isPersonalGoogleLoginReady())
                throw new Failure("Google Play 服务身份或线路已变化，请重新核对登录分流。");
        } else if (keepFence) {
            // Removing an app from Android's allowlist requires rebuilding the interface.
            if (reviewRequired()) startCandidate();
            else verifyWithPersonalEvidence(false, false, false);
        }
    }

    synchronized void applyPersonalTargetApp(PersonalTargetApp nextTarget) throws Failure {
        if (!PersonalRouteAccess.isAvailable(context)) throw new Failure("请在已解锁的个人资料中切换目标应用。");
        if (nextTarget == null) throw new Failure("请选择有效的目标应用。");
        PersonalTargetApp previous = PersonalTargetApp.selected(context);
        if (previous == nextTarget) return;
        boolean wasActive;
        synchronized (tunnelLock) {
            wasActive = personalSessionArmed || ClashVpnService.hasPersonalFence() || runningRoute != null;
            if (!PersonalTargetApp.select(context, nextTarget)) {
                throw new Failure("无法保存目标应用切换，请重试。");
            }
            packageScopeVersion.incrementAndGet();
            lastPersonalNetworkEvidence = null;
            if (wasActive) {
                cancelHealthCheck();
                stopForwardingLocked(false);
                ClashVpnService.stopPersonalForeground();
            }
        }
        clearHealthWarning();
        if (!wasActive || !profile.isPersonalRouteProfile() || routeMode() != RouteMode.APP) return;
        ProfileGate.TargetStatus status = profile.personalTargetStatus(nextTarget);
        if (status != ProfileGate.TargetStatus.VERIFIED) {
            synchronized (tunnelLock) {
                personalSessionArmed = false;
                personalSystemSession = false;
                personalRetries = 0;
            }
            throw new Failure(ProfileGate.describeStatus(nextTarget, status));
        }
        confirmRouteAfterReview();
    }

    private void replaceConfiguration(RouteConfiguration configuration) throws Failure {
        invalidateRuntimeVerification();
        try {
            routes.save(configuration);
        } catch (Exception | LinkageError failed) {
            throw new Failure(personalRouteText("未能保存线路。当前 VPN 放行已撤回。",
                    "未能保存线路。工作资料保持断网。"));
        }
    }

    private void startCandidate() throws Failure {
        requireCandidateAccess();
        observeNetworkChanges();
        synchronized (tunnelLock) {
            boolean personal = profile.isPersonalRouteProfile();
            if (personal) try {
                profile.requireNoPersonalVpnConflict();
            } catch (IllegalStateException blocked) {
                throw new Failure(blocked.getMessage());
            }
            RouteLease lease = routeLease;
            boolean leaseSuitable = lease == null
                    || (!reviewRequired() && SystemClock.elapsedRealtime() < lease.expiresAt
                    && approvedScopeStillCurrent(lease.approvedPackages));
            if (isRouteActive() && runningTransportEpoch == transportEpoch.get() && leaseSuitable
                    && hasRequiredRouteProtection()) return;
            if (runningRoute != null) stopForwardingLocked(personal);
            invalidateProof();

            RouteConfiguration configured = readSavedConfiguration();
            if (configured == null) throw new Failure("请先保存个人区双跳线路。");
            if (configured.clash == null) throw new Failure("当前仅支持 Clash 入口与 SOCKS5 出口。");

            for (int attempt = 0; attempt < 2; attempt++) {
                runningTransportEpoch = transportEpoch.get();
                traceRoute(VpnTrace.Event.CANDIDATE_STARTING);
                establishCandidateLocked(configured);
                if (runningTransportEpoch == transportEpoch.get()) return;

                // A callback can arrive before runningRoute exists, so its background
                // shutdown cannot cover startup. Discard this candidate before probing.
                traceRoute(VpnTrace.Event.STARTUP_EPOCH_CHANGED);
                stopForwardingLocked(true);
            }
            throw networkChanged(VpnTrace.Event.UNDERLAY_EPOCH_CHANGED);
        }
    }

    private void establishCandidateLocked(RouteConfiguration configured) throws Failure {
        try {
            clashBackend = ClashVpnService.startRoute(context, configured.clash, personalSystemSession);
            runningRoute = configured;
            runningRouteGeneration++;
            clashBackend.updateNotificationStatus(
                    PersonalNotificationState.Phase.CONNECTING,
                    PersonalTargetApp.selected(context).label, null, false);
        } catch (Failure blocked) {
            throw blocked;
        } catch (Exception | LinkageError failed) {
            throw new Failure("个人区 VPN 未能启动。");
        }
    }

    synchronized void probe(boolean forChatGpt) throws Failure {
        armPersonalSession();
        verifyWithPersonalEvidence(forChatGpt, false, false);
    }

    synchronized void confirmRouteAfterReview() throws Failure {
        armPersonalSession();
        verifyWithPersonalEvidence(false, true, false);
    }

    /** Connects/verifies the personal route and issues a one-use launch proof in a single pass. */
    synchronized void confirmRouteAndAuthorizeLaunch() throws Failure {
        armPersonalSession();
        verifyWithPersonalEvidence(true, true, false);
    }

    private void verifyWithPersonalEvidence(boolean forChatGpt, boolean confirmReview, boolean background) throws Failure {
        ProbeObservation observation = profile.isPersonalRouteProfile() ? new ProbeObservation() : null;
        PersonalEvidenceSnapshot previous = lastPersonalNetworkEvidence;
        boolean renewing = background && observation != null && previous != null
                && previous.evidence.leasePublished() && isCurrentRouteLease(routeLease);
        try {
            verifyRoute(forChatGpt, confirmReview, observation);
        } finally {
            if (observation != null && (!renewing || !observation.leasePublished
                    || previous.routeGeneration != runningRouteGeneration)) retainPersonalEvidence(observation);
        }
    }

    synchronized EnvironmentCheck checkEnvironment() {
        armPersonalSession();
        RouteMode saved = routeMode();
        boolean personal = profile.isPersonalRouteProfile();
        if (personal) lastPersonalNetworkEvidence = null;
        ProbeObservation observation = new ProbeObservation();
        String detail = null;
        try {
            verifyRoute(false, false, observation);
        } catch (Failure blocked) {
            detail = blocked.getMessage();
        } catch (RuntimeException | LinkageError unavailable) {
            detail = personalRouteText("无法完成个人资料的网络检测。请重试。", "无法完成工作资料的网络检测。请重试。");
        }
        boolean lockdown = false;
        EnvironmentCheck result = new EnvironmentCheck(saved, lockdown || observation.lockdownObserved,
                observation.vpnConnected, observation.dnsRequired,
                observation.dnsResolved, observation.endpoint, observation.primaryFailure,
                observation.httpsStatus, observation.observedEgress,
                observation.expectedMatch, observation.dnsMillis, observation.httpsMillis,
                observation.coverage, detail, observation.primaryIssue, observation.fallbackIssue,
                observation.fallbackAttempted);
        lastProbeDiagnostics = ProbeDiagnostics.capture(result);
        if (personal) retainPersonalEvidence(observation);
        return result;
    }

    PersonalNetworkEvidence personalNetworkEvidence() {
        PersonalEvidenceSnapshot snapshot = lastPersonalNetworkEvidence;
        if (snapshot == null || !profile.isPersonalRouteProfile()) return null;
        if (snapshot.evidence.leasePublished() && (snapshot.routeGeneration != runningRouteGeneration
                || !isVerifiedRouteReady())) return null;
        return snapshot.evidence;
    }

    private void retainPersonalEvidence(ProbeObservation observation) {
        if (!profile.isPersonalRouteProfile()) return;
        InetAddress expected = observation.expectedEgress;
        if (expected == null) {
            try {
                RouteConfiguration saved = readSavedConfiguration();
                if (saved != null) expected = saved.expectedEgress;
            } catch (Failure unreadable) {
                // No expected value can be attributed to an unreadable configuration.
            }
        }
        lastPersonalNetworkEvidence = new PersonalEvidenceSnapshot(observation.personalEvidence(expected), runningRouteGeneration);
    }

    ProbeDiagnostics lastProbeDiagnostics() {
        return lastProbeDiagnostics;
    }

    List<String> recentNetworkEvents() {
        return trace.snapshot();
    }

    PersonalLoginTrafficCapture.LifecycleState diagnosticLifecycleSnapshot() {
        return new PersonalLoginTrafficCapture.LifecycleState(
                runningRouteGeneration, transportEpoch.get(), networkEpoch.get(), trace.entriesSnapshot());
    }

    void traceRoute(VpnTrace.Event event) {
        trace.add(event, VpnTrace.Scope.ROUTE, networkEpoch.get(), transportEpoch.get());
    }

    private ProbeNetworkChanged networkChanged(VpnTrace.Event event) {
        traceRoute(event);
        return new ProbeNetworkChanged();
    }

    private void verifyRoute(boolean forChatGpt, boolean confirmReview, ProbeObservation observation)
            throws Failure {
        traceRoute(VpnTrace.Event.VERIFY_STARTED);
        launchProof.set(null);
        try {
            requireCandidateAccess();
            if (forChatGpt && reviewRequired()) throw new Failure("请先重新确认环境与线路。");
            if (observation != null) observation.stage = PersonalNetworkEvidence.Stage.VPN;
            startCandidate();
            RouteConfiguration route = runningRoute;
            if (route == null || !isRouteActive()) {
                throw new Failure("当前 VPN 尚未就绪。");
            }
            if (observation != null) observation.expectedEgress = route.expectedEgress;

            Network network = awaitVpnNetwork(null);
            long epoch = networkEpoch.get();
            long physicalNetwork = runningTransportEpoch;
            if (physicalNetwork != transportEpoch.get()) throw networkChanged(VpnTrace.Event.UNDERLAY_EPOCH_CHANGED);
            traceRoute(VpnTrace.Event.CANDIDATE_READY);
            VerifiedNetwork candidate = verifyCandidateTransport(route, network, epoch,
                    physicalNetwork, observation);

            boolean confirmOnSuccess = reviewRequired();
            if (confirmOnSuccess && !confirmReview) {
                if (observation != null) observation.stage = PersonalNetworkEvidence.Stage.REVIEW;
                throw new Failure("线路探针已通过。请确认重验后再放行目标应用。");
            }

            if (observation != null) observation.stage = PersonalNetworkEvidence.Stage.RELEASE;
            ReleasedRoute released = allowVerifiedRoute(route, candidate, physicalNetwork, confirmOnSuccess, observation);
            publishLease(route, released, physicalNetwork, confirmOnSuccess, forChatGpt);
            if (observation != null) {
                observation.leasePublished = true;
                observation.stage = null;
            }
        } catch (PromotionTimedOut stopped) {
            throw stopped;
        } catch (Failure blocked) {
            if (observation != null && blocked instanceof ProbeNetworkChanged) {
                observation.stage = PersonalNetworkEvidence.Stage.NETWORK_CHANGED;
            }
            recordBlocked(blocked.getMessage());
            throw blocked;
        } catch (Exception | LinkageError failed) {
            String detail = describeProbeFailure(failed);
            recordBlocked(detail);
            throw new Failure(detail);
        }
    }

    private VerifiedNetwork verifyCandidateTransport(RouteConfiguration route, Network network, long epoch,
                                                      long physicalEpoch, ProbeObservation observation) throws Exception {
        try {
            return verifyCandidateOnce(route, network, epoch, physicalEpoch, observation);
        } catch (Failure initialFailure) {
            if (initialFailure instanceof ProbeNetworkChanged || route.clash == null
                    || observation == null || !retryableTransport(observation)) throw initialFailure;
            // A verified late arrival on the same VPN can have advanced the epoch inside the first attempt.
            epoch = observation.attemptEpoch;
            if (!isUnreleasedPersonalCandidate(route, network, epoch, physicalEpoch)) throw initialFailure;
            String hostname = route.clash.retryableEntryHostname();
            if (hostname == null) throw initialFailure;
            Network physical = PersonalEntryUnderlay.choose(context, bestObservedUnderlay);
            if (physical == null || blockedPhysicalNetworks.contains(physical)) {
                traceRoute(VpnTrace.Event.ENTRY_UNDERLAY_UNAVAILABLE);
                throw initialFailure;
            }
            List<InetAddress> answers = EntryIpv4Resolver.resolve(physical, hostname);
            if (answers.isEmpty()) {
                traceRoute(VpnTrace.Event.ENTRY_IPV4_UNAVAILABLE);
                throw initialFailure;
            }
            Failure last = initialFailure;
            // Bound retries even for a large DNS round robin; a different node or exit is never substituted.
            for (int i = 0; i < Math.min(2, answers.size()); i++) {
                if (!(answers.get(i) instanceof Inet4Address ip)) continue;
                synchronized (tunnelLock) {
                    if (!isUnreleasedPersonalCandidate(route, network, epoch, physicalEpoch)
                            || blockedPhysicalNetworks.contains(physical)
                            || !physical.equals(PersonalEntryUnderlay.choose(context, bestObservedUnderlay)))
                        throw networkChanged(VpnTrace.Event.UNDERLAY_EPOCH_CHANGED);
                    traceRoute(VpnTrace.Event.ENTRY_IPV4_RETRY);
                    epoch = invalidateProof();
                    runningRouteGeneration++;
                    clashBackend.retryPersonalAddress(route.clash, ip, personalSystemSession);
                }
                if (transportEpoch.get() != physicalEpoch) throw networkChanged(VpnTrace.Event.UNDERLAY_EPOCH_CHANGED);
                try {
                    return verifyCandidateOnce(route, network, epoch, physicalEpoch, observation);
                } catch (Failure retryFailed) {
                    if (retryFailed instanceof ProbeNetworkChanged || !retryableTransport(observation)) throw retryFailed;
                    epoch = observation.attemptEpoch;
                    last = retryFailed;
                }
            }
            throw last;
        }
    }

    private static boolean retryableTransport(ProbeObservation observation) {
        return observation.primaryIssue != null && observation.primaryIssue.canRetryEntryAddress()
                && (!observation.fallbackAttempted || (observation.fallbackIssue != null
                    && observation.fallbackIssue.canRetryEntryAddress()));
    }

    private boolean isUnreleasedPersonalCandidate(RouteConfiguration route, Network network, long epoch, long physicalEpoch) {
        ClashVpnService backend = clashBackend;
        return backend != null && routeLease == null && runningRoute == route && personalSessionArmed
                && profile.isPersonalRouteProfile() && hasRequiredRouteProtection() && backend.isGatedPersonalCandidate()
                && runningTransportEpoch == physicalEpoch && transportEpoch.get() == physicalEpoch
                && networkEpoch.get() == epoch && network.equals(activeVpnNetwork())
                && ClashVpnService.personalFenceHasTarget(profile.getTargetUid());
    }

    private VerifiedNetwork verifyCandidateOnce(RouteConfiguration route, Network network, long epoch,
                                                      long physicalEpoch, ProbeObservation observation) throws Exception {
        if (observation != null) {
            observation.resetAttempt();
            observation.attemptEpoch = epoch;
            observation.vpnConnected = true;
            observation.lockdownObserved = false;
            observation.coverage = routeCoverage(network);
        }
        try {
            requireUnchangedVpn(network, epoch);
            verifyTransport(route, network, epoch, observation);
            requireUnchangedVpn(network, epoch);
            traceRoute(VpnTrace.Event.PROBE_TRAFFIC_VERIFIED);
        } catch (ProbeNetworkChanged changed) {
            // ConnectivityService can deliver multiple default-network callbacks (previous TUN
            // lost, new owned VPN available, reachability updated) while the first probe runs.
            // Wait briefly for callbacks on the same owned VPN to settle, then re-verify once.
            long currentEpoch = awaitSettledDefaultVpn(network);
            DefaultArrival arrival = lastDefaultArrival;
            boolean sameOwnedDefault = arrival == null || arrival.epoch <= epoch || network.equals(arrival.network);
            if (currentEpoch <= epoch || !sameOwnedDefault
                    || runningRoute != route || physicalEpoch != transportEpoch.get()
                    || !network.equals(activeVpnNetwork())) throw changed;
            if (observation != null) {
                observation.resetAttempt();
                observation.attemptEpoch = currentEpoch;
                observation.coverage = routeCoverage(network);
            }
            traceRoute(VpnTrace.Event.LATE_DEFAULT_RETRY);
            verifyTransport(route, network, currentEpoch, observation);
            requireUnchangedVpn(network, currentEpoch);
            traceRoute(VpnTrace.Event.PROBE_TRAFFIC_VERIFIED);
            epoch = currentEpoch;
        }
        if (physicalEpoch != transportEpoch.get()) throw networkChanged(VpnTrace.Event.UNDERLAY_EPOCH_CHANGED);
        if (observation != null) observation.endToEndVerified = true;
        return new VerifiedNetwork(network, epoch);
    }

    private long awaitSettledDefaultVpn(Network network) {
        long deadline = SystemClock.elapsedRealtime() + 180;
        long observed = networkEpoch.get();
        while (SystemClock.elapsedRealtime() < deadline) {
            if (!network.equals(activeVpnNetwork())) break;
            SystemClock.sleep(30);
            long latest = networkEpoch.get();
            DefaultArrival arrival = lastDefaultArrival;
            if (latest == observed && (arrival == null || network.equals(arrival.network))) {
                return latest;
            }
            observed = latest;
        }
        return networkEpoch.get();
    }

    private void verifyTransport(RouteConfiguration route, Network network, long epoch,
                                 ProbeObservation observation) throws Exception {
        boolean personal = profile.isPersonalRouteProfile();
        if (observation != null) observation.stage = PersonalNetworkEvidence.Stage.TRAFFIC;
        var before = routeTraffic(route);
        try {
            verifyEndpoint(network, epoch, route, route.probeUri, false, observation);
        } catch (IOException primaryUnavailable) {
            ProbeIssue primaryIssue = personal ? ProbeIssue.classify(primaryUnavailable) : null;
            if (observation != null) observation.primaryIssue = primaryIssue;
            requireUnchangedVpn(network, epoch);
            if (!ProbeIssue.canUseBackup(route.clash != null, route.expectedEgress instanceof Inet4Address, primaryUnavailable)) {
                if (primaryIssue != null) throw new Failure(ProbeIssue.describeFailure(primaryIssue, null));
                throw primaryUnavailable;
            }
            if (observation != null) observation.useFallback(primaryUnavailable);
            before = routeTraffic(route);
            requireUnchangedVpn(network, epoch);
            if (observation != null) observation.fallbackAttempted = true;
            try {
                verifyEndpoint(network, epoch, route, CLASH_IPV4_PROBE_FALLBACK, true, observation);
            } catch (IOException | EndpointFailure fallbackUnavailable) {
                if (!personal) throw fallbackUnavailable;
                ProbeIssue fallbackIssue = fallbackUnavailable instanceof EndpointFailure rejected ? rejected.issue
                        : ProbeIssue.classify((IOException) fallbackUnavailable);
                if (observation != null) observation.fallbackIssue = fallbackIssue;
                throw new Failure(ProbeIssue.describeFailure(primaryIssue, fallbackIssue));
            }
        } catch (EndpointFailure rejected) {
            if (!personal) throw rejected;
            if (observation != null) observation.primaryIssue = rejected.issue;
            throw new Failure(ProbeIssue.describeFailure(rejected.issue, null));
        }
        if (observation != null) observation.stage = PersonalNetworkEvidence.Stage.TRAFFIC;
        var after = routeTraffic(route);
        if (after.rx() <= before.rx() || after.tx() <= before.tx()) {
            throw new Failure(personalRouteText("当前 VPN 未记录双向探针流量。", "工作资料 VPN 未记录双向探针流量。"));
        }
    }

    private ReleasedRoute allowVerifiedRoute(RouteConfiguration route, VerifiedNetwork candidate, long physicalNetwork,
                                             boolean confirmOnSuccess, ProbeObservation observation) throws Exception {
        synchronized (tunnelLock) {
            if (!promotionCurrent(route, physicalNetwork, confirmOnSuccess) || !hasRequiredRouteProtection()) {
                throw networkChanged(VpnTrace.Event.PROMOTION_GUARD_REJECTED);
            }
            RouteLease current = routeLease;
            if (current != null) {
                if (!current.network.equals(candidate.network) || current.transportEpoch != physicalNetwork
                        || SystemClock.elapsedRealtime() >= current.expiresAt) {
                    throw networkChanged(VpnTrace.Event.RENEWAL_GUARD_REJECTED);
                }
                requireApprovedScope(current.approvedPackages);
                return new ReleasedRoute(candidate, current.approvedPackages, null);
            }
            Set<String> allowed = WorkNetworkApps.personalScope(context, profile).packages();
            requireUnchangedVpn(candidate.network, candidate.epoch);
            if (!approvedScopeStillCurrent(allowed)) throw networkChanged(VpnTrace.Event.PROMOTION_GUARD_REJECTED);
            // Both proof and released traffic share the same split TUN and relay.
            return new ReleasedRoute(candidate, allowed, null);
        }
    }

    private boolean approvedScopeStillCurrent(Set<String> approvedPackages) {
        if (!profile.canUseConfiguredRoute()) return false;
        try {
            var scope = WorkNetworkApps.personalScope(context, profile);
            ClashVpnService clash = clashBackend;
            return scope.packages().equals(approvedPackages) && clash != null && clash.personalFenceMatches(scope);
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    private void requireApprovedScope(Set<String> approvedPackages) throws Failure {
        if (!approvedScopeStillCurrent(approvedPackages)) {
            throw new Failure("当前应用身份或 VPN 许可范围已变化。请重新验证线路。");
        }
    }

    private boolean promotionCurrent(RouteConfiguration route, long physicalNetwork, boolean confirmOnSuccess) {
        return runningRoute == route && runningTransportEpoch == physicalNetwork
                && transportEpoch.get() == physicalNetwork
                && profile.canUseConfiguredRoute() && (confirmOnSuccess || !reviewRequired())
                && personalSessionArmed;
    }

    private void requireUnchangedVpn(Network network, long epoch) throws ProbeNetworkChanged {
        if (!network.equals(activeVpnNetwork())) throw networkChanged(VpnTrace.Event.DEFAULT_VPN_CHANGED);
        if (epoch != networkEpoch.get()) throw networkChanged(VpnTrace.Event.PROOF_EPOCH_CHANGED);
    }

    private String describeProbeFailure(Throwable failure) {
        if (failure instanceof UnknownHostException) return "当前 VPN 的 DNS 查询失败。";
        if (failure instanceof SocketTimeoutException) return "当前 VPN 的探针连接超时。";
        if (failure instanceof SSLException) return "当前 VPN 的探针 TLS 连接失败。";
        return "双跳探针未通过。请检查两跳、DNS 和 HTTPS 端点。";
    }

    private String personalRouteText(String personal, String isolated) {
        return personal;
    }

    boolean isVerifiedRouteReady() {
        RouteLease lease = routeLease;
        return isCurrentRouteLease(lease);
    }

    boolean isPersonalLoginBrowserReady(String packageName) {
        if (!PersonalLoginBrowser.isSupportedPackage(packageName) || !profile.isPersonalRouteProfile()) return false;
        RouteLease lease = routeLease;
        return lease != null && lease.approvedPackages.contains(packageName) && isCurrentRouteLease(lease);
    }

    boolean isPersonalGoogleLoginEnabled() {
        return PersonalGoogleLogin.isEnabled() && PersonalRouteAccess.isAvailable(context);
    }

    boolean hasPersonalGoogleLoginService() {
        return PersonalGoogleLogin.trustedUid(context) >= 0;
    }

    boolean isPersonalGoogleLoginReady() {
        RouteLease lease = routeLease;
        if (!isPersonalGoogleLoginEnabled() || !profile.isPersonalRouteProfile() || lease == null
                || !PersonalGoogleLogin.matchesCurrentGrant(context)
                || !lease.approvedPackages.contains(PersonalGoogleLogin.PACKAGE)
                || !isCurrentRouteLease(lease)) {
            return false;
        }
        return PersonalGoogleLogin.selectedStoreUid(context) < 0
                || lease.approvedPackages.contains(PersonalGoogleLogin.STORE_PACKAGE);
    }

    private boolean isCurrentRouteLease(RouteLease lease) {
        return lease != null && lease.transportEpoch == transportEpoch.get()
                && SystemClock.elapsedRealtime() < lease.expiresAt
                && !reviewRequired() && lease.network.equals(activeVpnNetwork())
                && approvedScopeStillCurrent(lease.approvedPackages) && routeLease == lease;
    }

    List<ChatGptServiceProbe.Result> checkTargetServices(PersonalTargetApp target) throws Failure {
        RouteLease lease = routeLease;
        if (!profile.isPersonalRouteProfile() || !isCurrentRouteLease(lease))
            throw new Failure("请先连接并核验个人区双跳线路。");
        long generation = runningRouteGeneration;
        long epoch = networkEpoch.get();
        BooleanSupplier routeStillPresent = () -> {
            RouteLease current = routeLease;
            return generation == runningRouteGeneration && epoch == networkEpoch.get()
                    && current != null && lease.network.equals(current.network)
                    && current.transportEpoch == transportEpoch.get() && SystemClock.elapsedRealtime() < current.expiresAt;
        };
        return ChatGptServiceProbe.run(lease.network, target,
                () -> routeStillPresent.getAsBoolean() && isCurrentRouteLease(routeLease), routeStillPresent);
    }

    String runtimeFailure() {
        return routeFailure;
    }

    boolean readyForLaunch() {
        ProbeProof proof = launchProof.getAndSet(null);
        return proof != null && isVerifiedRouteReady()
                && SystemClock.elapsedRealtime() - proof.timeMillis < LAUNCH_PROOF_AGE_MILLIS
                && proof.epoch == networkEpoch.get()
                && proof.network.equals(activeVpnNetwork())
                && proof.epoch == networkEpoch.get();
    }

    private void requireCandidateAccess() throws Failure {
        requireConfiguredRouteProfile();
        if (!personalSessionArmed) {
            throw new Failure("请在个人资料中手动启动应用 VPN。");
        }
    }

    private void requireConfiguredRouteProfile() throws Failure {
        if (!profile.canUseConfiguredRoute()) throw new Failure("请先在个人区启用双跳线路。");
    }

    private void armPersonalSession() {
        if (profile.isPersonalRouteProfile()) synchronized (tunnelLock) {
            personalSessionArmed = true;
            personalSystemSession = false;
            personalAutoRestoreSuppressed = false;
            personalRetries = PERSONAL_BOOTSTRAP_RETRIES;
        }
    }

    private boolean hasRequiredRouteProtection() {
        return personalSessionArmed && ClashVpnService.hasPersonalFence()
                && (!personalSystemSession || ClashVpnService.hasPersonalAlwaysOn());
    }

    boolean isPersonalTrafficFenced() {
        try {
            return profile.isPersonalRouteProfile() && ClashVpnService.personalFenceHasTarget(profile.getTargetUid())
                    && ownedDefaultVpnNetwork() != null;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    void onClashSocketProtectionFailed(ClashVpnService service, long generation) {
        gateWorker.execute(() -> {
            synchronized (tunnelLock) {
                if (clashBackend != service || !service.protectionFailedFor(generation)) return;
                recordBlocked("Android 代理套接字保护失败，转发已停止。");
            }
        });
    }

    void onPersonalClashEnded(ClashVpnService service) {
        gateWorker.execute(() -> {
            synchronized (tunnelLock) {
                if (!personalSessionArmed || (clashBackend != null && clashBackend != service)
                        || (clashBackend == null && ClashVpnService.hasPersonalFence())) return;
                PersonalGoogleLogin.clear();
                personalSessionArmed = false;
                personalSystemSession = false;
                personalRetries = 0;
                cancelHealthCheck();
                recordBlocked("个人 VPN 已中断。");
            }
        });
    }

    void onApprovedPackagesChanged() {
        onApprovedPackagesChanged(null, null);
    }

    void onApprovedPackagesChanged(String action, String packageName) {
        if (!profile.canUseConfiguredRoute()) return;
        PersonalTargetApp activeTarget = PersonalTargetApp.selected(context);
        boolean googleChanged = PersonalGoogleLogin.PACKAGE.equals(packageName)
                || PersonalGoogleLogin.STORE_PACKAGE.equals(packageName);
        if (packageName != null) {
            if (!activeTarget.matchesPackage(packageName)
                    && !packageName.equals(PersonalLoginBrowser.selectedPackage(context))
                    && !(googleChanged && PersonalGoogleLogin.isEnabled())) return;
        }
        packageScopeVersion.incrementAndGet();
        if (ClashVpnService.hasPersonalFence()
                && !ClashVpnService.personalFenceHasTarget(profile.getTargetUid())) {
            // Withdraw the grant before waiting on the worker or tearing down the old UID range.
            transportEpoch.incrementAndGet();
            invalidateProof();
        }
        gateWorker.execute(() -> {
            if (!profile.canUseConfiguredRoute()) return;
            synchronized (tunnelLock) {
                if (ClashVpnService.hasPersonalFence()
                        && !ClashVpnService.personalFenceHasTarget(profile.getTargetUid())) {
                    PersonalGoogleLogin.clear();
                    personalSessionArmed = false;
                    personalSystemSession = false;
                    personalSystemRestore.set(false);
                    personalRetries = 0;
                    cancelHealthCheck();
                    recordBlocked(activeTarget.label + " 的应用身份或 UID 已变化，已撤回原个人 VPN 的放行。");
                    try {
                        ClashVpnService.stopPersonalForeground();
                    } catch (RuntimeException | LinkageError unavailable) {
                        routeFailure = "应用身份已变化，旧 VPN 放行已撤回。请在 Android 设置检查旧接口是否已关闭。";
                    }
                    return;
                }
                if (googleChanged && PersonalGoogleLogin.isEnabled()
                        && !PersonalGoogleLogin.matchesCurrentGrant(context)) {
                    PersonalGoogleLogin.clear();
                }
                RouteLease current = routeLease;
                if (Intent.ACTION_PACKAGE_CHANGED.equals(action)) {
                    if (current == null) return;
                    if (!reviewRequired() && isRouteActive()
                            && approvedScopeStillCurrent(current.approvedPackages)) {
                        return;
                    }
                }
                transportEpoch.incrementAndGet();
                invalidateProof();
                traceRoute(VpnTrace.Event.APPROVED_PACKAGES_CHANGED);
                boolean keepPersonalFence = personalSessionArmed && ClashVpnService.hasPersonalFence();
                try {
                    stopForwardingLocked(keepPersonalFence);
                } catch (Failure failed) {
                    recordBlocked(failed.getMessage());
                    return;
                }
                if (reviewRequired()) {
                    if (keepPersonalFence) cancelHealthCheck();
                } else if (keepPersonalFence) scheduleHealthCheck(0);
            }
        });
    }

    private void scheduleHealthCheck(long delayMillis) {
        synchronized (healthLock) {
            if (nextHealthCheck != null) nextHealthCheck.cancel(false);
            nextHealthCheck = healthWorker.schedule(this::maintainVerifiedRoute, delayMillis, TimeUnit.MILLISECONDS);
        }
    }

    private void cancelHealthCheck() {
        synchronized (healthLock) {
            if (nextHealthCheck != null) nextHealthCheck.cancel(false);
            nextHealthCheck = null;
        }
    }

    private synchronized void maintainVerifiedRoute() {
        boolean personalRestore = personalSystemRestore.getAndSet(false);
        if (!personalRestore && (!personalSessionArmed || !ClashVpnService.hasPersonalFence())) return;
        boolean allowed = !reviewRequired() && profile.canUseConfiguredRoute();
        if (!allowed || (runningRoute != null && !hasRequiredRouteProtection())) {
            if (runningRoute != null) recordBlocked("当前 VPN 授权或重验状态已改变。");
            return;
        }
        if (routeMode() != RouteMode.APP) return;
        if (personalRestore) synchronized (tunnelLock) {
            if (!personalSessionArmed) {
                personalSessionArmed = true;
                personalSystemSession = true;
                personalRetries = PERSONAL_BOOTSTRAP_RETRIES;
            }
        }
        try {
            verifyWithPersonalEvidence(false, false, true);
        } catch (Failure blocked) {
            // verifyRoute closes forwarding before scheduling a bounded retry.
        }
    }

    private boolean reviewRequired() {
        try {
            return reviewCommitFailed || ReverificationState.isRequired(context);
        } catch (RuntimeException unreadable) {
            return true;
        }
    }

    private void confirmCompletedReview() throws Failure {
        reviewCommitFailed = true;
        try {
            if (ReverificationState.confirm(context)) {
                reviewCommitFailed = false;
                traceRoute(VpnTrace.Event.REVIEW_CONFIRMED);
                return;
            }
        } catch (RuntimeException unavailable) {
            // Continue to invalidate any in-memory preference update from a failed commit.
        }
        try {
            ReverificationState.require(context);
        } catch (RuntimeException unavailable) {
            // The process-local failure latch still prevents background release.
        }
        throw new Failure("无法记录环境重验结果。");
    }

    private void requireReleaseProof(RouteConfiguration route, ReleasedRoute released, long physicalEpoch,
                                     boolean confirmOnSuccess) throws Failure {
        if (released.promotion != null && released.promotion.expired) throw new PromotionTimedOut();
        requireApprovedScope(released.approvedPackages);
        if (!promotionCurrent(route, physicalEpoch, confirmOnSuccess)) {
            throw networkChanged(VpnTrace.Event.LEASE_GUARD_REJECTED);
        }
        requireUnchangedVpn(released.proof.network, released.proof.epoch);
        if (released.promotion != null && !promotionWithinDeadline(released.promotion)) {
            throw new Failure(PromotionTimedOut.MESSAGE);
        }
    }

    private void publishLease(RouteConfiguration route, ReleasedRoute released, long physicalEpoch,
                              boolean confirmOnSuccess, boolean forChatGpt) throws Failure {
        synchronized (tunnelLock) {
            requireReleaseProof(route, released, physicalEpoch, confirmOnSuccess);
            if (confirmOnSuccess) {
                confirmCompletedReview();
                requireReleaseProof(route, released, physicalEpoch, false);
            }
            if (released.promotion != null) clearPromotionLocked();
            VerifiedNetwork proof = released.proof;
            long now = SystemClock.elapsedRealtime();
            RouteLease lease = RouteLease.create(proof.network, physicalEpoch, runningRouteGeneration,
                    released.approvedPackages, now + VERIFIED_ROUTE_LEASE_MILLIS);
            WorkNetworkApps.PersonalScope scope = WorkNetworkApps.personalScope(context, profile);
            if (!hasRequiredRouteProtection() || clashBackend == null
                    || !scope.packages().equals(released.approvedPackages) || !clashBackend.personalFenceMatches(scope)) {
                throw networkChanged(VpnTrace.Event.LEASE_GUARD_REJECTED);
            }
            var browser = scope.browser();
            int googleUid = scope.googleUid();
            int storeUid = scope.storeUid();
            boolean requireLoginGrant = scope.googleFromLoginToggle() || storeUid >= 0;
            PersonalTargetApp grantedTarget = scope.targetApp();
            BooleanSupplier googleStillApproved = () -> {
                if (PersonalTargetApp.selected(context) != grantedTarget) return false;
                if (requireLoginGrant) return PersonalGoogleLogin.stillApproved(googleUid, storeUid);
                return grantedTarget.requiresGooglePlayServices;
            };
            PersonalLeaseGuard.ScopeCheck scopeCheck = new PersonalLeaseGuard.ScopeCheck(
                    scope.targetUid(), scope.targetPackage(),
                    scope.hostUid(), scope.hostPackage(),
                    browser == null ? -1 : browser.uid(), browser == null ? null : browser.packageName(),
                    googleUid, PersonalGoogleLogin.PACKAGE,
                    storeUid, PersonalGoogleLogin.STORE_PACKAGE,
                    googleStillApproved);
            PersonalLeaseGuard guard = new PersonalLeaseGuard(
                    lease.identity,
                    () -> {
                        RouteLease active = routeLease;
                        return active == null ? null : active.identity;
                    },
                    transportEpoch::get,
                    () -> personalSessionArmed,
                    scopeCheck,
                    packageScopeVersion,
                    uid -> context.getPackageManager().getPackagesForUid(uid));
            routeLease = lease;
            clashBackend.allowVerifiedTrafficUntil(lease.expiresAt, guard::isStillCurrent);
            String egressIp = route.expectedEgress == null ? null : route.expectedEgress.getHostAddress();
            boolean loginAux = browser != null || scope.googleFromLoginToggle() || storeUid >= 0;
            clashBackend.updateNotificationStatus(
                    PersonalNotificationState.Phase.VERIFIED,
                    grantedTarget.label, egressIp, loginAux);
            if (forChatGpt) launchProof.set(new ProbeProof(proof.network, proof.epoch, now));
            personalRetries = PERSONAL_BOOTSTRAP_RETRIES;
            traceRoute(VpnTrace.Event.LEASE_PUBLISHED);
            if (leaseExpiry != null) leaseExpiry.cancel(false);
            leaseExpiry = gateWorker.schedule(() -> expireLease(lease), VERIFIED_ROUTE_LEASE_MILLIS,
                    TimeUnit.MILLISECONDS);
            clearHealthWarning();
            scheduleHealthCheck(HEALTH_INTERVAL_MILLIS);
        }
    }

    private void expireLease(RouteLease lease) {
        synchronized (tunnelLock) {
            if (routeLease != lease) return;
            traceRoute(VpnTrace.Event.LEASE_EXPIRED);
            // This worker is independent of a stalled DNS/HTTPS probe.
            recordBlocked(profile.isPersonalRouteProfile() ? "个人应用 VPN 复验超时。" : "线路复验未在时限内完成。工作资料已阻断。");
        }
    }

    private boolean promotionWithinDeadline(PromotionAttempt promotion) {
        return pendingPromotion == promotion && SystemClock.elapsedRealtime() < promotion.expiresAt;
    }

    private void expirePromotion(PromotionAttempt promotion) {
        synchronized (tunnelLock) {
            if (pendingPromotion != promotion) return;
            promotion.expired = true;
            recordBlocked(PromotionTimedOut.MESSAGE);
        }
    }

    private void clearPromotionLocked() {
        pendingPromotion = null;
        if (promotionExpiry != null) {
            promotionExpiry.cancel(false);
            promotionExpiry = null;
        }
    }

    private void stopForwarding() throws Failure {
        synchronized (tunnelLock) {
            stopForwardingLocked();
        }
    }

    private void stopForwardingLocked() throws Failure {
        stopForwardingLocked(false);
    }

    private void stopForwardingLocked(boolean keepPersonalFence) throws Failure {
        packageScopeVersion.incrementAndGet();
        invalidateProof();
        clearPromotionLocked();
        traceRoute(VpnTrace.Event.FORWARDING_STOPPED);
        routeLease = null;
        if (leaseExpiry != null) {
            leaseExpiry.cancel(false);
            leaseExpiry = null;
        }
        ClashVpnService clash = clashBackend;
        if (!keepPersonalFence) clashBackend = null;
        runningRoute = null;
        runningRouteGeneration++;
        boolean failed = false;
        if (clash != null) {
            try {
                if (keepPersonalFence) clash.pausePersonalForwarding();
                else clash.stopRoute();
            } catch (RuntimeException | LinkageError error) {
                failed = true;
                if (!keepPersonalFence) stopVpnService(ClashVpnService.class);
            }
        }
        if (failed) throw new Failure("无法确认个人应用 VPN 已正常停止。请检查 Android VPN 状态。");
    }

    private void stopVpnService(Class<? extends VpnService> service) {
        try {
            context.stopService(new Intent(context, service));
        } catch (RuntimeException ignored) {
            // Never restore forwarding on a stop failure.
        }
    }

    private void recordBlocked(String detail) {
        synchronized (tunnelLock) {
            traceRoute(VpnTrace.Event.VERIFY_BLOCKED);
            boolean keepPersonalFence = canRecoverPersonalRoute();
            try {
                stopForwardingLocked(keepPersonalFence);
            } catch (Failure blocked) {
                detail = blocked.getMessage();
            }
            if (keepPersonalFence) {
                ClashVpnService.updateNotificationIfRunning(
                        PersonalNotificationState.Phase.PAUSED,
                        PersonalTargetApp.selected(context).label, null, false);
            }
            routeFailure = detail + (isPersonalTrafficFenced()
                    ? " 当前 VPN 接口保留，目标应用暂停联网。"
                    : " 当前无个人 VPN 捕获。若未启用系统断线阻断，Android 可能恢复直连。");
            boolean canRetry = keepPersonalFence && personalRetries > 0;
            if (!reviewRequired() && canRetry) {
                personalRetries--;
                long retryDelay = Math.min(HEALTH_INTERVAL_MILLIS, 3_000L << Math.min(retryCount, 3));
                retryCount = Math.min(retryCount + 1, 3);
                scheduleHealthCheck(retryDelay);
            } else {
                if (keepPersonalFence && !reviewRequired()) scheduleHealthCheck(PERSONAL_OUTAGE_RETRY_MILLIS);
                else cancelHealthCheck();
            }
        }
    }

    private boolean canRecoverPersonalRoute() {
        return profile.isPersonalRouteProfile() && hasRequiredRouteProtection()
                && ClashVpnService.personalFenceHasTarget(profile.getTargetUid());
    }

    private void clearHealthWarning() {
        synchronized (tunnelLock) {
            routeFailure = null;
            retryCount = 0;
        }
    }

    private Network awaitVpnNetwork(Network previous) throws Failure {
        long deadline = SystemClock.elapsedRealtime() + 3_000;
        do {
            Network network = activeVpnNetwork();
            if (network != null && !network.equals(previous)) {
                return network;
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        traceRoute(VpnTrace.Event.ACTIVE_VPN_NOT_FOUND);
        throw new Failure("未发现当前个人资料的 VPN 网络。");
    }

    private Network activeVpnNetwork() {
        if (!isRouteActive() || !hasRequiredRouteProtection()) {
            return null;
        }
        return ownedDefaultVpnNetwork();
    }

    private Network ownedDefaultVpnNetwork() {
        if (connectivity == null) return null;
        Network network = connectivity.getActiveNetwork();
        NetworkCapabilities capabilities = network == null
                ? null : connectivity.getNetworkCapabilities(network);
        return capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                && capabilities.getOwnerUid() == Process.myUid()
                ? network : null;
    }

    private boolean isRouteActive() {
        return runningRoute != null && clashBackend != null && clashBackend.isRouteActive();
    }

    private ClashVpnService.Traffic routeTraffic(RouteConfiguration route) throws Exception {
        synchronized (tunnelLock) {
            if (runningRoute != route || !isRouteActive()) throw new ProbeNetworkChanged();
            return clashBackend.traffic();
        }
    }

    private synchronized void observeNetworkChanges() throws Failure {
        if (networkObserverRegistered) {
            return;
        }
        if (connectivity == null) {
            throw new Failure("无法获取 Android 网络状态。");
        }
        if (networkObserverThread == null) {
            HandlerThread thread = new HandlerThread("vpn-network-observer");
            thread.start();
            networkObserverThread = thread;
        }
        Handler handler = new Handler(networkObserverThread.getLooper());
        NetworkChanges activeObserver = new NetworkChanges(true, false);
        NetworkChanges physicalObserver = new NetworkChanges(Build.VERSION.SDK_INT >= 31, true);
        boolean activeRegistered = false;
        boolean underlyingRegistered = false;
        try {
            connectivity.registerDefaultNetworkCallback(activeObserver, handler);
            activeRegistered = true;
            NetworkRequest underlying = new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build();
            if (Build.VERSION.SDK_INT >= 31) {
                connectivity.registerBestMatchingNetworkCallback(underlying, physicalObserver, handler);
            } else {
                connectivity.registerNetworkCallback(underlying, physicalObserver, handler);
            }
            underlyingRegistered = true;
            networkObserverRegistered = true;
        } catch (RuntimeException unavailable) {
            if (underlyingRegistered) {
                connectivity.unregisterNetworkCallback(physicalObserver);
            }
            if (activeRegistered) {
                connectivity.unregisterNetworkCallback(activeObserver);
            }
            throw new Failure("无法监测网络变化。");
        }
    }

    private long invalidateProof() {
        long epoch = networkEpoch.incrementAndGet();
        launchProof.set(null);
        return epoch;
    }

    private void underlyingNetworkChanged() {
        long epoch = transportEpoch.incrementAndGet();
        invalidateProof();
        gateWorker.execute(() -> {
            synchronized (tunnelLock) {
                if (runningRoute != null && runningTransportEpoch < epoch) {
                    recordBlocked("底层网络已切换，需重新验证个人线路。");
                } else if (runningRoute == null && !reviewRequired()) {
                    if (!canRecoverPersonalRoute()) return;
                    personalRetries = PERSONAL_BOOTSTRAP_RETRIES;
                    retryCount = 0;
                    scheduleHealthCheck(250);
                }
            }
        });
    }

    private static void checkProbeDns(Network network, URI probeUri, ProbeObservation observation)
            throws UnknownHostException {
        String host = probeUri.getHost();
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        observation.dnsRequired = !InetAddresses.isNumericAddress(host);
        if (observation.dnsRequired) {
            long started = SystemClock.elapsedRealtime();
            try {
                if (network.getAllByName(host).length == 0) throw new UnknownHostException();
                observation.dnsResolved = true;
            } finally {
                observation.dnsMillis = SystemClock.elapsedRealtime() - started;
            }
        }
    }

    private RouteCoverage routeCoverage(Network network) {
        LinkProperties properties = connectivity.getLinkProperties(network);
        if (properties == null) return null;
        boolean ipv4 = false;
        boolean ipv6 = false;
        for (RouteInfo route : properties.getRoutes()) {
            ipv4 |= route.isDefaultRoute() && route.getDestination().getAddress() instanceof Inet4Address;
            ipv6 |= route.isDefaultRoute() && route.getDestination().getAddress() instanceof Inet6Address;
        }
        return new RouteCoverage(ipv4, ipv6, !properties.getDnsServers().isEmpty());
    }

    private void verifyEndpoint(Network network, long epoch, RouteConfiguration route, URI endpoint,
                                boolean plaintextIp, ProbeObservation observation) throws Exception {
        if (observation != null) {
            observation.endpoint = route.clash == null ? ProbeEndpoint.CONTROLLED
                    : plaintextIp ? ProbeEndpoint.AWS_CHECK_IP : ProbeEndpoint.IPIFY;
            observation.stage = PersonalNetworkEvidence.Stage.DNS;
            observation.dnsAttempted = true;
            checkProbeDns(network, endpoint, observation);
            observation.stage = PersonalNetworkEvidence.Stage.HTTPS;
            observation.httpsAttempted = true;
        }
        if (plaintextIp) requireUnchangedVpn(network, epoch);
        String nonce = UUID.randomUUID().toString();
        String querySuffix = route.clash == null ? "?nonce=" : "&request=";
        URL url = (plaintextIp ? endpoint : URI.create(endpoint + querySuffix + nonce)).toURL();
        HttpsURLConnection connection = (HttpsURLConnection)
                network.openConnection(url, Proxy.NO_PROXY);
        connection.setConnectTimeout(IO_TIMEOUT_MILLIS);
        connection.setReadTimeout(IO_TIMEOUT_MILLIS);
        connection.setUseCaches(false);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", plaintextIp ? "text/plain" : "application/json");
        connection.setRequestProperty("Cache-Control", "no-store");
        connection.setRequestProperty("Connection", "close");

        try {
            long started = SystemClock.elapsedRealtime();
            int status;
            try {
                status = connection.getResponseCode();
            } finally {
                if (observation != null) observation.httpsMillis = SystemClock.elapsedRealtime() - started;
            }
            if (observation != null) observation.httpsStatus = Math.max(0, status);
            if (status != HttpsURLConnection.HTTP_OK) {
                throw endpointFailure(ProbeIssue.HTTP_RESPONSE, "受控 HTTPS 端点未返回成功响应。");
            }
            try (InputStream input = connection.getInputStream()) {
                String response = readProbeResponse(input);
                String address;
                if (plaintextIp) {
                    address = response.trim();
                } else {
                    JSONObject result = new JSONObject(response);
                    if (route.clash == null && !nonce.equals(result.getString("nonce"))) {
                        throw endpointFailure(ProbeIssue.INVALID_RESPONSE, "受控端点返回的随机值或出口 IP 不一致。");
                    }
                    address = result.getString(route.clash == null ? "sourceIp" : "ip");
                }
                if (observation != null) observation.stage = PersonalNetworkEvidence.Stage.EXIT;
                InetAddress observedEgress = RouteConfiguration.parseAddress(address);
                boolean expectedMatch = route.expectedEgress.equals(observedEgress);
                if (observation != null) {
                    observation.observedEgress = observedEgress;
                    observation.expectedMatch = expectedMatch;
                }
                if (!expectedMatch) {
                    throw endpointFailure(ProbeIssue.EXIT_MISMATCH, "探针观察到的公网地址与预期出口 IP 不一致。");
                }
            } catch (org.json.JSONException | IllegalArgumentException malformed) {
                if (!profile.isPersonalRouteProfile()) throw malformed;
                throw new EndpointFailure(ProbeIssue.INVALID_RESPONSE, "HTTPS 响应格式异常。");
            }
        } finally {
            connection.disconnect();
        }
    }

    private Failure endpointFailure(ProbeIssue issue, String message) {
        return profile.isPersonalRouteProfile() ? new EndpointFailure(issue, message) : new Failure(message);
    }

    private static String readProbeResponse(InputStream input) throws IOException {
        long deadline = SystemClock.elapsedRealtime() + IO_TIMEOUT_MILLIS;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[512];
        int bytes;
        while ((bytes = input.read(buffer)) != -1) {
            if (output.size() + bytes > MAX_PROBE_RESPONSE_BYTES) {
                throw new ProtocolException("Probe response exceeds limit");
            }
            if (SystemClock.elapsedRealtime() > deadline) {
                throw new SocketTimeoutException("Probe response timeout");
            }
            output.write(buffer, 0, bytes);
        }
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }

    private record ProbeProof(Network network, long epoch, long timeMillis) {}

    private record DefaultArrival(Network network, long epoch) {}

    private record VerifiedNetwork(Network network, long epoch) {}

    private record ReleasedRoute(VerifiedNetwork proof, Set<String> approvedPackages, PromotionAttempt promotion) {}

    private static final class PromotionAttempt {
        final long expiresAt;
        boolean expired;

        PromotionAttempt(long expiresAt) {
            this.expiresAt = expiresAt;
        }
    }

    private record RouteLease(Network network, long transportEpoch, long routeGeneration,
                              Set<String> approvedPackages, long expiresAt,
                              PersonalLeaseGuard.LeaseIdentity identity) {
        static RouteLease create(Network network, long transportEpoch, long routeGeneration,
                                 Set<String> approvedPackages, long expiresAt) {
            return new RouteLease(network, transportEpoch, routeGeneration, approvedPackages, expiresAt,
                    new PersonalLeaseGuard.LeaseIdentity(network, transportEpoch, routeGeneration, approvedPackages));
        }
    }

    record EnvironmentCheck(RouteMode routeMode, boolean lockdown, boolean vpnConnected,
                            boolean dnsRequired, boolean dnsResolved, ProbeEndpoint endpoint,
                            ProbeFailure primaryFailure, int httpsStatus,
                            InetAddress observedEgress, boolean expectedMatch, long dnsMillis,
                            long httpsMillis, RouteCoverage coverage, String detail,
                            ProbeIssue primaryIssue, ProbeIssue fallbackIssue, boolean fallbackAttempted) {
        boolean passed() {
            return detail == null;
        }
    }

    record RouteCoverage(boolean ipv4Default, boolean ipv6Default, boolean dnsConfigured) {}

    static final class PersonalRouteEdit {
        private final RouteConfiguration route;
        private final byte[] ciphertextDigest;

        private PersonalRouteEdit(RouteStore.Snapshot snapshot) {
            route = snapshot.route();
            ciphertextDigest = snapshot.ciphertextDigest() == null ? null : snapshot.ciphertextDigest().clone();
        }

        ClashRoute route() { return route == null ? null : route.clash; }
        RouteConfiguration.Binding binding() { return route == null ? null : route.binding; }

        private boolean matches(RouteStore.Snapshot snapshot) {
            byte[] current = snapshot.ciphertextDigest();
            return ciphertextDigest == null ? current == null : current != null && MessageDigest.isEqual(ciphertextDigest, current);
        }
    }

    record PersonalRouteApplyResult(boolean saved, boolean connected, PersonalNetworkEvidence evidence, String detail) {}

    private record PersonalEvidenceSnapshot(PersonalNetworkEvidence evidence, long routeGeneration) {}

    /** Fixed fields for export. The report contains no addresses, URLs, raw failures or credentials. */
    record ProbeDiagnostics(long time, RouteMode routeMode, ProbeEndpoint endpoint,
                            ProbeFailure primaryFailure, int httpsStatus, Boolean expectedMatch,
                             long dnsMillis, long httpsMillis, RouteCoverage coverage, boolean passed,
                             ProbeIssue primaryIssue, ProbeIssue fallbackIssue, boolean fallbackAttempted) {
        static ProbeDiagnostics capture(EnvironmentCheck result) {
            Boolean match = result.observedEgress() == null ? null : result.expectedMatch();
            return new ProbeDiagnostics(System.currentTimeMillis(), result.routeMode(), result.endpoint(),
                    result.primaryFailure(), result.httpsStatus(), match, result.dnsMillis(),
                    result.httpsMillis(), result.coverage(), result.passed(),
                    result.primaryIssue(), result.fallbackIssue(), result.fallbackAttempted());
        }
    }

    private static final class ProbeObservation {
        long attemptEpoch;
        boolean vpnConnected;
        boolean lockdownObserved;
        boolean dnsRequired;
        boolean dnsResolved;
        boolean dnsAttempted;
        boolean httpsAttempted;
        boolean endToEndVerified;
        boolean leasePublished;
        PersonalNetworkEvidence.Stage stage = PersonalNetworkEvidence.Stage.PRECHECK;
        ProbeEndpoint endpoint;
        ProbeFailure primaryFailure;
        ProbeIssue primaryIssue;
        ProbeIssue fallbackIssue;
        boolean fallbackAttempted;
        int httpsStatus;
        InetAddress observedEgress;
        InetAddress expectedEgress;
        boolean expectedMatch;
        long dnsMillis = -1;
        long httpsMillis = -1;
        RouteCoverage coverage;

        void useFallback(IOException error) {
            primaryFailure = ProbeFailure.from(error);
            resetEndpoint();
        }

        void resetAttempt() {
            primaryFailure = null;
            primaryIssue = null;
            fallbackIssue = null;
            fallbackAttempted = false;
            endpoint = null;
            resetEndpoint();
        }

        private void resetEndpoint() {
            dnsRequired = false;
            dnsResolved = false;
            dnsAttempted = false;
            httpsAttempted = false;
            endToEndVerified = false;
            httpsStatus = 0;
            observedEgress = null;
            expectedMatch = false;
            dnsMillis = -1;
            httpsMillis = -1;
        }

        PersonalNetworkEvidence personalEvidence(InetAddress expected) {
            PersonalNetworkEvidence.Check vpn = vpnConnected ? PersonalNetworkEvidence.Check.PASSED
                    : stage == PersonalNetworkEvidence.Stage.VPN ? PersonalNetworkEvidence.Check.FAILED
                    : PersonalNetworkEvidence.Check.NOT_TESTED;
            PersonalNetworkEvidence.Check dns = !dnsAttempted ? PersonalNetworkEvidence.Check.NOT_TESTED
                    : !dnsRequired ? PersonalNetworkEvidence.Check.NOT_REQUIRED
                    : dnsResolved ? PersonalNetworkEvidence.Check.PASSED : PersonalNetworkEvidence.Check.FAILED;
            PersonalNetworkEvidence.Check https = !httpsAttempted ? PersonalNetworkEvidence.Check.NOT_TESTED
                    : httpsStatus == HttpsURLConnection.HTTP_OK ? PersonalNetworkEvidence.Check.PASSED
                    : PersonalNetworkEvidence.Check.FAILED;
            Boolean match = observedEgress == null ? null : Boolean.valueOf(expectedMatch);
            return new PersonalNetworkEvidence(System.currentTimeMillis(), vpn, dns, https, httpsStatus, dnsMillis,
                    httpsMillis, observedEgress, expected, match, endToEndVerified, leasePublished, stage,
                    endpoint, primaryIssue, fallbackIssue, fallbackAttempted);
        }
    }

    enum ProbeEndpoint {
        CONTROLLED,
        IPIFY,
        AWS_CHECK_IP
    }

    enum ProbeFailure {
        DNS,
        TIMEOUT,
        TLS,
        CONNECTION;

        static ProbeFailure from(IOException error) {
            if (error instanceof UnknownHostException) return DNS;
            if (error instanceof SocketTimeoutException) return TIMEOUT;
            if (error instanceof SSLException) return TLS;
            return CONNECTION;
        }
    }

    enum RouteMode {
        MISSING,
        PROBE_ONLY,
        APP,
        UNREADABLE
    }

    static class Failure extends Exception {
        Failure(String message) {
            super(message);
        }
    }

    private static final class EndpointFailure extends Failure {
        final ProbeIssue issue;

        EndpointFailure(ProbeIssue issue, String message) {
            super(message);
            this.issue = issue;
        }
    }

    private static final class ProbeNetworkChanged extends Failure {
        ProbeNetworkChanged() {
            super("验证期间网络已变化。请重试。");
        }
    }

    private static final class PromotionTimedOut extends Failure {
        private static final String MESSAGE = "放行接口未在时限内完成验证，已停止转发。";

        PromotionTimedOut() {
            super(MESSAGE);
        }
    }

    private record RoutingCapabilities(int transports, int ownerUid, boolean internet,
                                       boolean restricted, boolean suspended) {
        static RoutingCapabilities capture(NetworkCapabilities capabilities) {
            int transports = 0;
            // All Android 11 public transports are contiguous from CELLULAR to LOWPAN.
            for (int type = NetworkCapabilities.TRANSPORT_CELLULAR;
                 type <= NetworkCapabilities.TRANSPORT_LOWPAN; type++) {
                if (capabilities.hasTransport(type)) transports |= 1 << type;
            }
            if (Build.VERSION.SDK_INT >= 31 && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_USB)) {
                transports |= 1 << NetworkCapabilities.TRANSPORT_USB;
            }
            if (Build.VERSION.SDK_INT >= 34 && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_THREAD)) {
                transports |= 1 << NetworkCapabilities.TRANSPORT_THREAD;
            }
            if (Build.VERSION.SDK_INT >= 35 && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_SATELLITE)) {
                transports |= 1 << NetworkCapabilities.TRANSPORT_SATELLITE;
            }
            return new RoutingCapabilities(transports, capabilities.getOwnerUid(),
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                    !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED),
                    !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED));
        }
    }

    private record RoutingLink(String interfaceName, Set<LinkAddress> addresses, Set<RouteInfo> routes,
                               List<InetAddress> dnsServers, String searchDomains, boolean privateDns,
                               String privateDnsName, IpPrefix nat64Prefix, int mtu) {
        static RoutingLink capture(LinkProperties properties) {
            return new RoutingLink(properties.getInterfaceName(), Set.copyOf(properties.getLinkAddresses()),
                    Set.copyOf(properties.getRoutes()), List.copyOf(properties.getDnsServers()),
                    properties.getDomains(), properties.isPrivateDnsActive(),
                    properties.getPrivateDnsServerName(), properties.getNat64Prefix(), properties.getMtu());
        }
    }

    private static final class ObservedNetwork {
        RoutingCapabilities capabilities;
        RoutingLink link;
        Boolean blocked;
    }

    private final class NetworkChanges extends ConnectivityManager.NetworkCallback {
        // Each callback's events are delivered on a single Handler, independently of the probe worker.
        private final Map<Network, ObservedNetwork> observed = new HashMap<>();
        private final boolean singleNetwork;
        private final boolean physicalNetwork;
        private final VpnTrace.Scope scope;

        NetworkChanges(boolean singleNetwork, boolean physicalNetwork) {
            this.singleNetwork = singleNetwork;
            this.physicalNetwork = physicalNetwork;
            scope = !physicalNetwork ? VpnTrace.Scope.DEFAULT
                    : singleNetwork ? VpnTrace.Scope.BEST_UNDERLAY : VpnTrace.Scope.UNDERLAY;
        }

        private void observe(VpnTrace.Event event) {
            trace.add(event, scope, networkEpoch.get(), transportEpoch.get());
        }

        private void onRoutingChanged(VpnTrace.Event event) {
            observe(event);
            if (physicalNetwork) {
                underlyingNetworkChanged();
            } else {
                invalidateProof();
            }
        }

        @Override
        public void onAvailable(Network network) {
            if (observed.containsKey(network)) return;
            // Default/best callbacks can select a new network while the old one stays online.
            if (singleNetwork) {
                if (physicalNetwork) blockedPhysicalNetworks.removeAll(observed.keySet());
                observed.clear();
            }
            observed.put(network, new ObservedNetwork());
            if (physicalNetwork) {
                if (singleNetwork) bestObservedUnderlay = network;
                onRoutingChanged(VpnTrace.Event.CALLBACK_AVAILABLE);
            } else {
                observe(VpnTrace.Event.CALLBACK_AVAILABLE);
                lastDefaultArrival = new DefaultArrival(network, invalidateProof());
            }
        }

        @Override
        public void onLost(Network network) {
            if (physicalNetwork) blockedPhysicalNetworks.remove(network);
            if (observed.remove(network) == null) return;
            if (physicalNetwork && singleNetwork && network.equals(bestObservedUnderlay)) bestObservedUnderlay = null;
            onRoutingChanged(VpnTrace.Event.CALLBACK_LOST);
            RouteLease lost = routeLease;
            if (!physicalNetwork && lost != null && lost.network.equals(network)) {
                gateWorker.execute(() -> {
                    synchronized (tunnelLock) {
                        if (routeLease == lost) recordBlocked(personalRouteText("个人区 VPN 已断开，等待线路复验。",
                                "工作资料 VPN 已断开，等待线路复验。"));
                    }
                });
            }
        }

        @Override
        public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) {
            ObservedNetwork state = observed.get(network);
            if (state == null) return;
            RoutingCapabilities previous = state.capabilities;
            state.capabilities = RoutingCapabilities.capture(capabilities);
            // Ignore the initial snapshot, validation, and link bandwidth estimates.
            if (previous != null && !previous.equals(state.capabilities)) {
                onRoutingChanged(VpnTrace.Event.CALLBACK_CAPABILITIES);
            }
        }

        @Override
        public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
            ObservedNetwork state = observed.get(network);
            if (state == null) return;
            RoutingLink previous = state.link;
            state.link = RoutingLink.capture(properties);
            if (previous != null && !previous.equals(state.link)) {
                onRoutingChanged(VpnTrace.Event.CALLBACK_LINK);
            }
        }

        @Override
        public void onBlockedStatusChanged(Network network, boolean blocked) {
            ObservedNetwork state = observed.get(network);
            if (state == null) return;
            Boolean previous = state.blocked;
            state.blocked = blocked;
            if (physicalNetwork) {
                if (blocked) blockedPhysicalNetworks.add(network);
                else blockedPhysicalNetworks.remove(network);
            }
            // Android can change a caller's blocked-state when our own per-app
            // VPN switches scopes. It is not evidence of a changed physical path.
            if (previous != null && previous != blocked) {
                observe(VpnTrace.Event.CALLBACK_REACHABILITY);
                invalidateProof();
            }
        }
    }
}
