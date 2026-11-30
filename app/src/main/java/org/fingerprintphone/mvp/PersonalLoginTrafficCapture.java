package org.fingerprintphone.mvp;

import android.net.ConnectivityManager;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.system.OsConstants;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Temporary, header-only counters for a user-initiated personal login diagnostic. */
final class PersonalLoginTrafficCapture {
    static final long CUE_MILLIS = 15_000;
    static final int BEFORE_SECONDS = 3;
    static final int AFTER_SECONDS = 18;
    static final long CAPTURE_MILLIS = CUE_MILLIS + AFTER_SECONDS * 1_000L;

    private static final long MAX_CUE_DRIFT_MILLIS = 500;
    private static final int SECOND_COUNT = BEFORE_SECONDS + AFTER_SECONDS;
    private static final long NO_CUE = -1;
    private static final int MAX_PENDING_PACKETS = 1_536;
    private static final int MAX_FLOWS = 256;
    private static final int MAX_LOOKUPS = 600;
    private static final int LOOKUPS_PER_SECOND = 40;
    private static final long RETRY_DELAY_MILLIS = 50;
    private static final int MAX_LIFECYCLE_STAGES = 10;
    private static final int UNRESOLVED = -1;
    private static final int STORE = 3;
    private static final int MANAGER = 4;
    private static final int OTHER = 5;
    private static final long FAKE_IPV6_PREFIX_HIGH = 0xfdfedcba98750000L;

    private static final byte KIND_HTTPS = 0;
    private static final byte KIND_DNS = 1;
    private static final byte KIND_DOT = 2;
    private static final byte KIND_OTHER_PORT = 3;
    private static final byte KIND_RELAY_ONLY = 4;
    private static final byte KIND_HTTP80 = 5;

    private static final int FLAG_FIN = 0x01;
    private static final int FLAG_SYN = 0x02;
    private static final int FLAG_RST = 0x04;
    private static final int FLAG_ACK = 0x10;
    private static final int FLAG_CONTROL = FLAG_FIN | FLAG_SYN | FLAG_RST;

    private static final Object LOCK = new Object();
    private static final ThreadPoolExecutor OWNERS = createOwnerExecutor();

    private static ThreadPoolExecutor createOwnerExecutor() {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                1, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(64), job -> {
                    Thread thread = new Thread(job, "login-capture-uid");
                    thread.setDaemon(true);
                    return thread;
                });
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }
    private static volatile Capture active;
    private static Snapshot completed;

    private PersonalLoginTrafficCapture() { }

    record Counts(long tcpUpBytes, long tcpDownBytes, long udp443Sent, long blockedPackets,
                  int bidirectionalTcpFlows, long tcpSynSent, long tcpSynAckRecv,
                  long tcpRstSent, long tcpRstRecv, long tcpFinPackets, long ipv6TcpPackets,
                  long postCueSynSent, long postCueSynAckRecv, long postCueRst, long postCueFin) { }

    record TunnelMeta(long dnsQueries, long dnsReplies, long dnsBlocked,
                      long dot853Packets, long http80TcpPackets, long otherPortTcpPackets,
                      long otherPortUdpPackets, long otherPortBlocked,
                      long manager443Packets, long otherUid443Packets,
                      long relayWriteRetries, long relayWriteDrops,
                      long ipv6FastRejects, long fakeIpv6TcpPackets, long otherIpv6TcpPackets) {
        static final TunnelMeta EMPTY = new TunnelMeta(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    record LifecycleState(long routeGeneration, long transportEpoch, long networkEpoch,
                          List<VpnTrace.Entry> traceEntries) { }

    record LifecycleSummary(boolean available, boolean routeGenerationChanged,
                            boolean transportEpochChanged, long networkEpochDelta,
                            int leaseRenewals, int verifyBlocks, int forwardingStops,
                            int tunAttaches, int underlayCallbacks, int packageChanges,
                            List<String> recentStages) {
        static final LifecycleSummary UNAVAILABLE = new LifecycleSummary(
                false, false, false, 0, 0, 0, 0, 0, 0, 0, List.of());
    }

    record Snapshot(boolean running, long elapsedMillis, Counts chatGpt, Counts google, Counts browser,
                    Counts store, boolean googleIncluded, boolean browserIncluded, boolean storeIncluded,
                    long unattributedPackets, Counts unattributed443,
                    boolean observedTunnel, boolean cuePlayed, long cueInMillis, List<Second> timeline,
                    int chatGptReplyFlows, int googleReplyFlows, int browserReplyFlows, int storeReplyFlows,
                    TunnelMeta tunnelMeta, LifecycleSummary lifecycle, String targetLabel) { }

    record Second(int relativeSecond, boolean covered, Counts chatGpt, Counts google, Counts browser, Counts store) { }

    static boolean start(int chatGptUid, int googleUid, int browserUid, BooleanSupplier playCue) {
        return start(chatGptUid, -1, "ChatGPT", googleUid, browserUid, -1, Process.myUid(), playCue, null);
    }

    static boolean start(int chatGptUid, int googleUid, int browserUid, int managerUid,
                         BooleanSupplier playCue, Supplier<LifecycleState> lifecycleReader) {
        return start(chatGptUid, -1, "ChatGPT", googleUid, browserUid, -1, managerUid, playCue, lifecycleReader);
    }

    static boolean start(int chatGptUid, int googleUid, int browserUid, int storeUid, int managerUid,
                         BooleanSupplier playCue, Supplier<LifecycleState> lifecycleReader) {
        return start(chatGptUid, -1, "ChatGPT", googleUid, browserUid, storeUid, managerUid, playCue, lifecycleReader);
    }

    static boolean start(int targetUid, int targetHostUid, String targetLabel, int googleUid, int browserUid,
                         int storeUid, int managerUid, BooleanSupplier playCue,
                         Supplier<LifecycleState> lifecycleReader) {
        if (targetUid < 0 || playCue == null) return false;
        String safeLabel = targetLabel == null || targetLabel.isBlank() ? "ChatGPT" : targetLabel;
        LifecycleState initialLifecycle = readLifecycle(lifecycleReader);
        synchronized (LOCK) {
            long now = SystemClock.elapsedRealtime();
            expireLocked(now);
            if (active != null) return false;
            Capture capture = new Capture(now, targetUid, targetHostUid, safeLabel, googleUid, browserUid, storeUid,
                    managerUid, lifecycleReader, initialLifecycle);
            if (!capture.handler.postDelayed(() -> cue(capture, playCue), CUE_MILLIS)
                    || !capture.handler.postDelayed(() -> endWhenDue(capture), CAPTURE_MILLIS)) {
                return false;
            }
            completed = null;
            active = capture;
            OWNERS.prestartCoreThread();
            return true;
        }
    }

    static Snapshot snapshot() {
        synchronized (LOCK) {
            long now = SystemClock.elapsedRealtime();
            expireLocked(now);
            return active == null ? completed : summarize(active, now, true);
        }
    }

    static Snapshot finish() {
        synchronized (LOCK) {
            if (active != null) finishLocked(SystemClock.elapsedRealtime());
            return completed;
        }
    }

    static void observe(ConnectivityManager connectivity, byte[] packet, int count, boolean outbound,
                        boolean verified, boolean forwarded) {
        observe(connectivity, packet, count, outbound, verified, forwarded, 0, false, false);
    }

    static void observe(ConnectivityManager connectivity, byte[] packet, int count, boolean outbound,
                        boolean verified, boolean forwarded, int writeRetries, boolean writeDropped) {
        observe(connectivity, packet, count, outbound, verified, forwarded, writeRetries, writeDropped, false);
    }

    static void observe(ConnectivityManager connectivity, byte[] packet, int count, boolean outbound,
                        boolean verified, boolean forwarded, int writeRetries, boolean writeDropped,
                        boolean ipv6FastRejected) {
        Capture capture = active;
        if (capture == null) return;
        try {
            if (SystemClock.elapsedRealtime() < capture.earliestObservation) return;
            Packet parsed = parse(packet, count, outbound);
            synchronized (LOCK) {
                if (active != capture) return;
                long now = SystemClock.elapsedRealtime();
                expireLocked(now);
                if (active != capture) return;
                if (capture.marker == NO_CUE) capture.pendingTunnelObservation = now;
                else capture.observedTunnel = true;

                boolean hasRelayEvent = writeRetries > 0 || writeDropped || ipv6FastRejected;
                if (parsed == null) {
                    if (!hasRelayEvent) return;
                    enqueueOrRecord(capture, null, now, KIND_RELAY_ONLY, 0, (byte) 0, false, false,
                            outbound, false, verified && forwarded, writeRetries, writeDropped, ipv6FastRejected);
                    return;
                }

                boolean allowed = verified && (forwarded || ipv6FastRejected);
                if (parsed.kind == KIND_HTTPS) {
                    boolean udp = parsed.flow.protocol == OsConstants.IPPROTO_UDP;
                    boolean tcpControl = !udp && (parsed.tcpFlags & FLAG_CONTROL) != 0;
                    boolean ignoredHttps = (udp && !outbound)
                            || (!udp && allowed && !ipv6FastRejected && parsed.tcpPayload == 0 && !tcpControl);
                    if (ignoredHttps) {
                        if (hasRelayEvent) {
                            enqueueOrRecord(capture, null, now, KIND_RELAY_ONLY, 0, (byte) 0, parsed.ipv6,
                                    parsed.fakeIpv6, outbound, udp, allowed, writeRetries, writeDropped,
                                    ipv6FastRejected);
                        }
                        return;
                    }
                    if (capture.marker == NO_CUE && capture.pending.size() >= MAX_PENDING_PACKETS) {
                        capture.notePendingDrop(now);
                        return;
                    }
                    Tally tally = capture.flows.get(parsed.flow);
                    if (tally == null && capture.flows.size() < MAX_FLOWS) {
                        tally = new Tally();
                        capture.flows.put(parsed.flow, tally);
                    }
                    enqueueOrRecord(capture, tally, now, KIND_HTTPS, parsed.tcpPayload, parsed.tcpFlags,
                            parsed.ipv6, parsed.fakeIpv6, outbound, udp, allowed, writeRetries, writeDropped,
                            ipv6FastRejected);
                    if (tally != null) scheduleLookup(connectivity, capture, parsed.flow, tally, now);
                } else {
                    boolean udp = parsed.protocol == OsConstants.IPPROTO_UDP;
                    if ((parsed.kind == KIND_OTHER_PORT || parsed.kind == KIND_HTTP80)
                            && udp && !outbound && !hasRelayEvent) return;
                    if (capture.marker == NO_CUE && capture.pending.size() >= MAX_PENDING_PACKETS) {
                        capture.notePendingDrop(now);
                        return;
                    }
                    enqueueOrRecord(capture, null, now, parsed.kind, parsed.tcpPayload, parsed.tcpFlags,
                            parsed.ipv6, parsed.fakeIpv6, outbound, udp, allowed, writeRetries, writeDropped,
                            ipv6FastRejected);
                }
            }
        } catch (RuntimeException | LinkageError unavailable) {
            // The recorder cannot decide whether packets are relayed.
        }
    }

    private static void enqueueOrRecord(Capture capture, Tally tally, long now, byte kind, int tcpPayload,
                                        byte tcpFlags, boolean ipv6, boolean fakeIpv6, boolean outbound, boolean udp,
                                        boolean allowed, int writeRetries, boolean writeDropped,
                                        boolean ipv6FastRejected) {
        if (capture.marker == NO_CUE) {
            if (capture.pending.size() >= MAX_PENDING_PACKETS) {
                capture.notePendingDrop(now);
                return;
            }
            capture.pending.add(new Observation(tally, now, kind, tcpPayload, tcpFlags, ipv6, fakeIpv6,
                    outbound, udp, allowed, writeRetries, writeDropped, ipv6FastRejected));
        } else {
            recordPacket(capture, tally, now, kind, tcpPayload, tcpFlags, ipv6, fakeIpv6,
                    outbound, udp, allowed, writeRetries, writeDropped, ipv6FastRejected);
        }
    }

    private static void recordPacket(Capture capture, Tally tally, long now, byte kind, int tcpPayload,
                                     byte tcpFlags, boolean ipv6, boolean fakeIpv6, boolean outbound, boolean udp,
                                     boolean allowed, int writeRetries, boolean writeDropped,
                                     boolean ipv6FastRejected) {
        long elapsed = now - capture.marker;
        if (elapsed < -BEFORE_SECONDS * 1_000L || elapsed >= AFTER_SECONDS * 1_000L) return;
        if (writeRetries > 0) capture.relayWriteRetries += writeRetries;
        if (writeDropped) capture.relayWriteDrops++;
        if (ipv6FastRejected) capture.ipv6FastRejects++;
        if (kind == KIND_RELAY_ONLY) return;
        if (kind == KIND_DNS) {
            if (outbound) capture.dnsQueries++;
            else capture.dnsReplies++;
            if (!allowed) capture.dnsBlocked++;
            return;
        }
        if (kind == KIND_DOT) {
            capture.dot853Packets++;
            if (!allowed) capture.otherPortBlocked++;
            return;
        }
        if (kind == KIND_HTTP80) {
            capture.http80TcpPackets++;
            if (!allowed) capture.otherPortBlocked++;
            return;
        }
        if (kind == KIND_OTHER_PORT) {
            if (udp) capture.otherPortUdpPackets++;
            else capture.otherPortTcpPackets++;
            if (!allowed) capture.otherPortBlocked++;
            return;
        }
        if (tally == null) {
            capture.untracked++;
            return;
        }
        int index = (int) Math.floorDiv(elapsed, 1_000L) + BEFORE_SECONDS;
        Bucket bucket = tally.seconds[index];
        if (bucket == null) {
            bucket = new Bucket();
            tally.seconds[index] = bucket;
        }
        bucket.packets++;
        if (udp) {
            if (outbound) bucket.udpSent++;
            if (!allowed) bucket.blocked++;
            return;
        }
        if (ipv6) {
            bucket.ipv6TcpPackets++;
            if (fakeIpv6) capture.fakeIpv6TcpPackets++;
            else capture.otherIpv6TcpPackets++;
        }
        boolean syn = (tcpFlags & FLAG_SYN) != 0;
        boolean ack = (tcpFlags & FLAG_ACK) != 0;
        boolean rst = (tcpFlags & FLAG_RST) != 0;
        boolean fin = (tcpFlags & FLAG_FIN) != 0;
        if (syn && !ack && outbound) {
            bucket.tcpSynSent++;
            if (elapsed >= 0) bucket.postCueSynSent++;
        } else if (syn && ack && !outbound) {
            bucket.tcpSynAckRecv++;
            if (elapsed >= 0) bucket.postCueSynAckRecv++;
        }
        if (rst) {
            if (outbound) bucket.tcpRstSent++;
            else bucket.tcpRstRecv++;
            if (elapsed >= 0) bucket.postCueRst++;
        }
        if (fin) {
            bucket.tcpFinPackets++;
            if (elapsed >= 0) bucket.postCueFin++;
        }
        if (!allowed) {
            bucket.blocked++;
        } else if (!ipv6FastRejected && outbound && tcpPayload > 0) {
            bucket.up += tcpPayload;
            if (elapsed >= 0) tally.sentAfterCue = true;
        } else if (!ipv6FastRejected && !outbound && tcpPayload > 0) {
            bucket.down += tcpPayload;
            if (elapsed >= 0 && tally.sentAfterCue) tally.replyAfterSend = true;
        }
    }

    private static void scheduleLookup(ConnectivityManager connectivity, Capture capture, Flow flow,
                                       Tally tally, long now) {
        if (connectivity == null || tally.owner != UNRESOLVED || tally.lookupPending
                || tally.attempts >= 2 || now < tally.retryAfter || capture.lookups >= MAX_LOOKUPS) return;
        long second = now / 1_000;
        if (capture.lookupSecond != second) {
            capture.lookupSecond = second;
            capture.lookupsThisSecond = 0;
        }
        if (capture.lookupsThisSecond >= LOOKUPS_PER_SECOND) return;
        capture.lookups++;
        capture.lookupsThisSecond++;
        tally.attempts++;
        tally.lookupPending = true;
        try {
            // Android's UID Binder lookup is outside the relay thread and the capture lock.
            OWNERS.execute(() -> resolveOwner(connectivity, capture, flow, tally));
        } catch (RejectedExecutionException busy) {
            tally.lookupPending = false;
            tally.retryAfter = now + RETRY_DELAY_MILLIS;
        }
    }

    private static void resolveOwner(ConnectivityManager connectivity, Capture capture, Flow flow, Tally tally) {
        if (active != capture) return;
        int uid = -1;
        try {
            uid = connectivity.getConnectionOwnerUid(flow.protocol,
                    socketAddress(flow.localHigh, flow.localLow, flow.addressLength, flow.localPort),
                    socketAddress(flow.remoteHigh, flow.remoteLow, flow.addressLength, flow.remotePort));
        } catch (UnknownHostException | RuntimeException | LinkageError unavailable) {
            // An unresolved owner is recorded separately from the selected apps.
        }
        synchronized (LOCK) {
            if (active != capture) return;
            long now = SystemClock.elapsedRealtime();
            expireLocked(now);
            if (active != capture) return;
            tally.lookupPending = false;
            tally.retryAfter = now + RETRY_DELAY_MILLIS;
            if (uid < 0) return;
            if (uid == capture.chatGptUid || (capture.targetHostUid >= 0 && uid == capture.targetHostUid)) tally.owner = 0;
            else if (uid == capture.googleUid) tally.owner = 1;
            else if (uid == capture.browserUid) tally.owner = 2;
            else if (uid == capture.storeUid) tally.owner = STORE;
            else if (uid == capture.managerUid) tally.owner = MANAGER;
            else tally.owner = OTHER;
        }
    }

    private static void cue(Capture capture, BooleanSupplier playCue) {
        long marker;
        synchronized (LOCK) {
            if (active != capture) return;
            marker = SystemClock.elapsedRealtime();
            if (marker < capture.plannedCue || marker > capture.latestCue) {
                finishLocked(marker);
                return;
            }
        }
        boolean sounded = false;
        try {
            if (active == capture) sounded = playCue.getAsBoolean();
        } catch (RuntimeException | LinkageError unavailable) {
            // A failed cue cannot establish a usable submit window.
        }
        synchronized (LOCK) {
            if (active != capture) return;
            long now = SystemClock.elapsedRealtime();
            if (!sounded || now > capture.latestCue) {
                finishLocked(now);
                return;
            }
            capture.marker = marker;
            long windowStart = marker - BEFORE_SECONDS * 1_000L;
            capture.observedTunnel = capture.pendingTunnelObservation >= windowStart;
            for (Observation sample : capture.pending) {
                recordPacket(capture, sample.tally, sample.time, sample.kind, sample.tcpPayload,
                        sample.tcpFlags, sample.ipv6, sample.fakeIpv6, sample.outbound, sample.udp, sample.allowed,
                        sample.writeRetries, sample.writeDropped, sample.ipv6FastRejected);
            }
            capture.pending.clear();
            if (capture.pendingDrops != null) {
                int first = (int) (windowStart - capture.earliestObservation);
                for (int i = first; i < capture.pendingDrops.length; i++) {
                    capture.untracked += capture.pendingDrops[i];
                }
                capture.pendingDrops = null;
            }
        }
    }

    private static void endWhenDue(Capture capture) {
        synchronized (LOCK) {
            if (active != capture) return;
            long now = SystemClock.elapsedRealtime();
            long remaining = capture.deadline() - now;
            if (remaining <= 0 || !capture.handler.postDelayed(() -> endWhenDue(capture), remaining)) {
                finishLocked(now);
            }
        }
    }

    private static void expireLocked(long now) {
        if (active != null && now >= active.deadline()) finishLocked(now);
    }

    private static void finishLocked(long now) {
        Capture capture = active;
        active = null;
        completed = summarize(capture, now, false);
        capture.flows.clear();
        capture.pending.clear();
        capture.pendingDrops = null;
        OWNERS.getQueue().clear();
    }

    private static Snapshot summarize(Capture capture, long now, boolean running) {
        long end = Math.min(capture.deadline(), now);
        if (capture.marker == NO_CUE) {
            long cueIn = running ? Math.max(0, capture.plannedCue - now) : 0;
            Counts empty = new Counts(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
            return new Snapshot(running, end - capture.started, empty, empty, empty, empty,
                    capture.googleUid >= 0, capture.browserUid >= 0, capture.storeUid >= 0,
                    0, empty, false, false, cueIn, List.of(), 0, 0, 0, 0,
                    TunnelMeta.EMPTY, LifecycleSummary.UNAVAILABLE, capture.targetLabel);
        }
        Totals[] totals = emptyTotals();
        Totals unresolvedTotals = new Totals();
        Totals[][] seconds = new Totals[SECOND_COUNT][];
        for (int i = 0; i < seconds.length; i++) seconds[i] = emptyTotals();
        long unattributed = capture.untracked;
        long manager443Packets = 0;
        long otherUid443Packets = 0;
        for (Tally tally : capture.flows.values()) {
            long up = 0;
            long down = 0;
            for (int i = 0; i < tally.seconds.length; i++) {
                Bucket bucket = tally.seconds[i];
                if (bucket == null) continue;
                if (tally.owner == UNRESOLVED) {
                    unattributed += bucket.packets;
                    unresolvedTotals.append(bucket);
                    up += bucket.up;
                    down += bucket.down;
                    continue;
                }
                if (tally.owner == MANAGER) {
                    manager443Packets += bucket.packets;
                    continue;
                }
                if (tally.owner == OTHER) {
                    otherUid443Packets += bucket.packets;
                    continue;
                }
                totals[tally.owner].append(bucket);
                seconds[i][tally.owner].append(bucket);
                if (bucket.up > 0 && bucket.down > 0) seconds[i][tally.owner].bidirectional++;
                up += bucket.up;
                down += bucket.down;
            }
            if (tally.owner == UNRESOLVED) {
                if (up > 0 && down > 0) unresolvedTotals.bidirectional++;
                continue;
            }
            if (tally.owner < 0 || tally.owner > STORE) continue;
            if (up > 0 && down > 0) totals[tally.owner].bidirectional++;
            if (tally.replyAfterSend) totals[tally.owner].replies++;
        }
        List<Second> timeline = new ArrayList<>(SECOND_COUNT);
        for (int i = 0; i < seconds.length; i++) {
            int relative = i - BEFORE_SECONDS;
            boolean covered = end >= capture.marker + (relative + 1) * 1_000L;
            timeline.add(new Second(relative, covered, seconds[i][0].counts(),
                    seconds[i][1].counts(), seconds[i][2].counts(), seconds[i][STORE].counts()));
        }
        TunnelMeta tunnelMeta = new TunnelMeta(
                capture.dnsQueries, capture.dnsReplies, capture.dnsBlocked,
                capture.dot853Packets, capture.http80TcpPackets, capture.otherPortTcpPackets,
                capture.otherPortUdpPackets, capture.otherPortBlocked,
                manager443Packets, otherUid443Packets,
                capture.relayWriteRetries, capture.relayWriteDrops,
                capture.ipv6FastRejects, capture.fakeIpv6TcpPackets, capture.otherIpv6TcpPackets);
        LifecycleSummary lifecycle = summarizeLifecycle(capture, end);
        return new Snapshot(running, end - capture.started,
                totals[0].counts(), totals[1].counts(), totals[2].counts(), totals[STORE].counts(),
                capture.googleUid >= 0, capture.browserUid >= 0, capture.storeUid >= 0,
                unattributed, unresolvedTotals.counts(),
                capture.observedTunnel, true, 0, List.copyOf(timeline),
                totals[0].replies, totals[1].replies, totals[2].replies, totals[STORE].replies,
                tunnelMeta, lifecycle, capture.targetLabel);
    }

    private static LifecycleState readLifecycle(Supplier<LifecycleState> reader) {
        if (reader == null) return null;
        try {
            return reader.get();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static LifecycleSummary summarizeLifecycle(Capture capture, long end) {
        LifecycleState start = capture.startLifecycle;
        LifecycleState finish = readLifecycle(capture.lifecycleReader);
        if (start == null || finish == null) return LifecycleSummary.UNAVAILABLE;
        long windowStart = capture.started;
        int leaseRenewals = 0;
        int verifyBlocks = 0;
        int forwardingStops = 0;
        int tunAttaches = 0;
        int underlayCallbacks = 0;
        int packageChanges = 0;
        List<String> stages = new ArrayList<>();
        List<VpnTrace.Entry> entries = finish.traceEntries();
        if (entries != null) {
            for (VpnTrace.Entry entry : entries) {
                if (entry.elapsedMillis() < windowStart || entry.elapsedMillis() > end) continue;
                switch (entry.event()) {
                    case LEASE_PUBLISHED -> leaseRenewals++;
                    case VERIFY_BLOCKED -> verifyBlocks++;
                    case FORWARDING_STOPPED -> forwardingStops++;
                    case TUN_ATTACHED -> tunAttaches++;
                    case APPROVED_PACKAGES_CHANGED -> packageChanges++;
                    case UNDERLAY_EPOCH_CHANGED, CALLBACK_AVAILABLE, CALLBACK_LOST,
                            CALLBACK_CAPABILITIES, CALLBACK_LINK -> {
                        if (entry.scope() != VpnTrace.Scope.DEFAULT || entry.event() == VpnTrace.Event.CALLBACK_LOST) {
                            underlayCallbacks++;
                        }
                    }
                    default -> { }
                }
                if (isHighlightEvent(entry.event())) {
                    double relSeconds = (entry.elapsedMillis() - capture.marker) / 1000.0;
                    stages.add(String.format(Locale.US, "%+.1fs %s %s",
                            relSeconds, entry.scope().name(), entry.event().name()));
                }
            }
        }
        if (stages.size() > MAX_LIFECYCLE_STAGES) {
            stages = stages.subList(stages.size() - MAX_LIFECYCLE_STAGES, stages.size());
        }
        return new LifecycleSummary(
                true,
                finish.routeGeneration() != start.routeGeneration(),
                finish.transportEpoch() != start.transportEpoch(),
                Math.max(0, finish.networkEpoch() - start.networkEpoch()),
                leaseRenewals, verifyBlocks, forwardingStops, tunAttaches,
                underlayCallbacks, packageChanges, List.copyOf(stages));
    }

    private static boolean isHighlightEvent(VpnTrace.Event event) {
        return switch (event) {
            case LEASE_PUBLISHED, VERIFY_BLOCKED, FORWARDING_STOPPED, TUN_ATTACHED,
                    UNDERLAY_EPOCH_CHANGED, APPROVED_PACKAGES_CHANGED, LEASE_EXPIRED,
                    SOCKET_PROTECTION_FAILED, SYSTEM_VPN_REVOKED, CALLBACK_LOST,
                    CALLBACK_CAPABILITIES, CALLBACK_LINK, DEFAULT_VPN_CHANGED -> true;
            default -> false;
        };
    }

    private static Totals[] emptyTotals() {
        return new Totals[] { new Totals(), new Totals(), new Totals(), new Totals() };
    }

    private static Packet parse(byte[] packet, int count, boolean outbound) {
        if (count < 20 || count > packet.length) return null;
        int version = (packet[0] & 255) >>> 4;
        int offset;
        int protocol;
        int addressLength;
        int addressOffset;
        boolean ipv6 = version == 6;
        if (version == 4) {
            offset = (packet[0] & 15) * 4;
            if (offset < 20 || offset > count || unsignedShort(packet, 2) != count
                    || (unsignedShort(packet, 6) & 0x3fff) != 0) return null;
            protocol = packet[9] & 255;
            addressLength = 4;
            addressOffset = 12;
        } else if (version == 6) {
            if (count < 40 || unsignedShort(packet, 4) + 40 != count) return null;
            offset = 40;
            protocol = packet[6] & 255;
            for (int extensions = 0; protocol == 0 || protocol == 43 || protocol == 60; extensions++) {
                if (extensions == 8 || count - offset < 8) return null;
                protocol = packet[offset] & 255;
                offset += 8 * (1 + (packet[offset + 1] & 255));
                if (offset > count) return null;
            }
            addressLength = 16;
            addressOffset = 8;
        } else return null;

        int tcpPayload = 0;
        byte tcpFlags = 0;
        if (protocol == OsConstants.IPPROTO_TCP) {
            if (count - offset < 20) return null;
            int tcpHeader = ((packet[offset + 12] & 255) >>> 4) * 4;
            if (tcpHeader < 20 || tcpHeader > count - offset) return null;
            tcpFlags = packet[offset + 13];
            // SYN and reset are control traffic. Ordinary TCP segments with data can also carry ACK/FIN.
            if ((tcpFlags & (FLAG_SYN | FLAG_RST)) == 0) tcpPayload = count - offset - tcpHeader;
        } else if (protocol == OsConstants.IPPROTO_UDP) {
            if (count - offset < 8 || unsignedShort(packet, offset + 4) != count - offset) return null;
        } else return null;

        int localPort = unsignedShort(packet, offset + (outbound ? 0 : 2));
        int remotePort = unsignedShort(packet, offset + (outbound ? 2 : 0));
        if (localPort == 0 || remotePort == 0) return null;
        if (remotePort == 53) {
            return new Packet(KIND_DNS, protocol, ipv6, false, null, tcpPayload, tcpFlags);
        }
        if (remotePort == 853 && protocol == OsConstants.IPPROTO_TCP) {
            return new Packet(KIND_DOT, protocol, ipv6, false, null, tcpPayload, tcpFlags);
        }
        if (remotePort == 80 && protocol == OsConstants.IPPROTO_TCP) {
            return new Packet(KIND_HTTP80, protocol, ipv6, false, null, tcpPayload, tcpFlags);
        }
        if (remotePort != 443) {
            return new Packet(KIND_OTHER_PORT, protocol, ipv6, false, null, tcpPayload, tcpFlags);
        }
        int local = addressOffset + (outbound ? 0 : addressLength);
        int remote = addressOffset + (outbound ? addressLength : 0);
        int lowLength = Math.min(8, addressLength);
        int highLength = addressLength - lowLength;
        long remoteHigh = addressWord(packet, remote, highLength);
        boolean fakeIpv6 = ipv6 && remoteHigh == FAKE_IPV6_PREFIX_HIGH;
        Flow flow = new Flow(protocol, addressLength, localPort, remotePort,
                addressWord(packet, local, highLength), addressWord(packet, local + highLength, lowLength),
                remoteHigh, addressWord(packet, remote + highLength, lowLength));
        return new Packet(KIND_HTTPS, protocol, ipv6, fakeIpv6, flow, tcpPayload, tcpFlags);
    }

    private static int unsignedShort(byte[] packet, int offset) {
        return ((packet[offset] & 255) << 8) | (packet[offset + 1] & 255);
    }

    private static long addressWord(byte[] packet, int offset, int length) {
        long word = 0;
        for (int i = 0; i < length; i++) word = (word << 8) | (packet[offset + i] & 255L);
        return word;
    }

    private static InetSocketAddress socketAddress(long high, long low, int length, int port)
            throws UnknownHostException {
        byte[] address = new byte[length];
        for (int i = length - 1; i >= 0; i--) {
            address[i] = (byte) (i >= length - 8 ? low : high);
            if (i >= length - 8) low >>>= 8;
            else high >>>= 8;
        }
        return new InetSocketAddress(InetAddress.getByAddress(address), port);
    }

    private record Flow(int protocol, int addressLength, int localPort, int remotePort,
                        long localHigh, long localLow, long remoteHigh, long remoteLow) { }

    private record Packet(byte kind, int protocol, boolean ipv6, boolean fakeIpv6, Flow flow,
                          int tcpPayload, byte tcpFlags) { }

    private record Observation(Tally tally, long time, byte kind, int tcpPayload, byte tcpFlags,
                               boolean ipv6, boolean fakeIpv6, boolean outbound, boolean udp, boolean allowed,
                               int writeRetries, boolean writeDropped, boolean ipv6FastRejected) { }

    private static final class Tally {
        final Bucket[] seconds = new Bucket[SECOND_COUNT];
        int owner = UNRESOLVED;
        int attempts;
        boolean lookupPending;
        long retryAfter;
        boolean sentAfterCue;
        boolean replyAfterSend;
    }

    private static final class Bucket {
        long packets;
        long up;
        long down;
        long udpSent;
        long blocked;
        long tcpSynSent;
        long tcpSynAckRecv;
        long tcpRstSent;
        long tcpRstRecv;
        long tcpFinPackets;
        long ipv6TcpPackets;
        long postCueSynSent;
        long postCueSynAckRecv;
        long postCueRst;
        long postCueFin;
    }

    private static final class Totals {
        long up;
        long down;
        long udpSent;
        long blocked;
        int bidirectional;
        int replies;
        long tcpSynSent;
        long tcpSynAckRecv;
        long tcpRstSent;
        long tcpRstRecv;
        long tcpFinPackets;
        long ipv6TcpPackets;
        long postCueSynSent;
        long postCueSynAckRecv;
        long postCueRst;
        long postCueFin;

        void append(Bucket bucket) {
            up += bucket.up;
            down += bucket.down;
            udpSent += bucket.udpSent;
            blocked += bucket.blocked;
            tcpSynSent += bucket.tcpSynSent;
            tcpSynAckRecv += bucket.tcpSynAckRecv;
            tcpRstSent += bucket.tcpRstSent;
            tcpRstRecv += bucket.tcpRstRecv;
            tcpFinPackets += bucket.tcpFinPackets;
            ipv6TcpPackets += bucket.ipv6TcpPackets;
            postCueSynSent += bucket.postCueSynSent;
            postCueSynAckRecv += bucket.postCueSynAckRecv;
            postCueRst += bucket.postCueRst;
            postCueFin += bucket.postCueFin;
        }

        Counts counts() {
            return new Counts(up, down, udpSent, blocked, bidirectional,
                    tcpSynSent, tcpSynAckRecv, tcpRstSent, tcpRstRecv, tcpFinPackets, ipv6TcpPackets,
                    postCueSynSent, postCueSynAckRecv, postCueRst, postCueFin);
        }
    }

    private static final class Capture {
        final Handler handler = new Handler(Looper.getMainLooper());
        final long started;
        final long plannedCue;
        final long latestCue;
        final long earliestObservation;
        final int chatGptUid;
        final int targetHostUid;
        final String targetLabel;
        final int googleUid;
        final int browserUid;
        final int storeUid;
        final int managerUid;
        final Supplier<LifecycleState> lifecycleReader;
        final LifecycleState startLifecycle;
        final Map<Flow, Tally> flows = new HashMap<>();
        final List<Observation> pending = new ArrayList<>();
        long marker = NO_CUE;
        long pendingTunnelObservation = NO_CUE;
        int[] pendingDrops;
        long lookupSecond;
        int lookups;
        int lookupsThisSecond;
        long untracked;
        boolean observedTunnel;
        long dnsQueries;
        long dnsReplies;
        long dnsBlocked;
        long dot853Packets;
        long http80TcpPackets;
        long otherPortTcpPackets;
        long otherPortUdpPackets;
        long otherPortBlocked;
        long relayWriteRetries;
        long relayWriteDrops;
        long ipv6FastRejects;
        long fakeIpv6TcpPackets;
        long otherIpv6TcpPackets;

        Capture(long started, int chatGptUid, int targetHostUid, String targetLabel, int googleUid, int browserUid,
                int storeUid, int managerUid, Supplier<LifecycleState> lifecycleReader,
                LifecycleState startLifecycle) {
            this.started = started;
            this.plannedCue = started + CUE_MILLIS;
            this.latestCue = plannedCue + MAX_CUE_DRIFT_MILLIS;
            this.earliestObservation = plannedCue - BEFORE_SECONDS * 1_000L;
            this.chatGptUid = chatGptUid;
            this.targetHostUid = targetHostUid;
            this.targetLabel = targetLabel;
            this.googleUid = googleUid;
            this.browserUid = browserUid;
            this.storeUid = storeUid;
            this.managerUid = managerUid;
            this.lifecycleReader = lifecycleReader;
            this.startLifecycle = startLifecycle;
        }

        long deadline() {
            return marker == NO_CUE ? latestCue + 1 : marker + AFTER_SECONDS * 1_000L;
        }

        void notePendingDrop(long now) {
            if (pendingDrops == null) pendingDrops = new int[(int) (latestCue - earliestObservation + 1)];
            pendingDrops[(int) (now - earliestObservation)]++;
        }
    }
}
