package org.fingerprintphone.mvp;

import android.os.SystemClock;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** A process-local, bounded trace containing only stages and counters. */
final class VpnTrace {
    private static final int MAX_EVENTS = 48;
    private final long began = SystemClock.elapsedRealtime();
    private final ArrayDeque<String> entries = new ArrayDeque<>(MAX_EVENTS);

    enum Event {
        VERIFY_STARTED, CANDIDATE_STARTING, CANDIDATE_READY, STARTUP_EPOCH_CHANGED,
        PROBE_TRAFFIC_VERIFIED, LATE_DEFAULT_RETRY, ENTRY_UNDERLAY_UNAVAILABLE,
        ENTRY_IPV4_UNAVAILABLE, ENTRY_IPV4_RETRY, REVIEW_CONFIRMED,
        PROMOTION_STARTED, PROMOTION_FINISHED, LEASE_PUBLISHED, VERIFY_BLOCKED,
        DEFAULT_VPN_CHANGED, PROOF_EPOCH_CHANGED, UNDERLAY_EPOCH_CHANGED,
        PROMOTION_GUARD_REJECTED, RENEWAL_GUARD_REJECTED, LEASE_GUARD_REJECTED,
        ACTIVE_VPN_NOT_FOUND, APPROVED_PACKAGES_CHANGED, LEASE_EXPIRED, FORWARDING_STOPPED,
        SYSTEM_TUN_OPENED, PRIVATE_LOCKDOWN_READ_BACK, TUN_ATTACHED,
        PROMOTION_TUN_CLOSED, SOCKET_PROTECTION_FAILED, SYSTEM_VPN_REVOKED,
        CALLBACK_AVAILABLE, CALLBACK_LOST, CALLBACK_CAPABILITIES,
        CALLBACK_LINK, CALLBACK_REACHABILITY
    }

    enum Scope { ROUTE, DEFAULT, UNDERLAY, BEST_UNDERLAY }

    synchronized void add(Event event, Scope scope, long networkEpoch, long underlayEpoch) {
        if (entries.size() == MAX_EVENTS) entries.removeFirst();
        long offset = SystemClock.elapsedRealtime() - began;
        entries.addLast(offset + " " + scope.name() + " " + event.name()
                + " n=" + networkEpoch + " p=" + underlayEpoch);
    }

    synchronized List<String> snapshot() {
        return new ArrayList<>(entries);
    }
}
