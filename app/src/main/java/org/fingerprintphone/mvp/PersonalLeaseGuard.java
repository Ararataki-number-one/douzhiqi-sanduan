package org.fingerprintphone.mvp;

import android.os.SystemClock;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.IntFunction;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Atomic lease-renewal guard and bounded UID ownership cache for the packet-forwarding hot path. */
final class PersonalLeaseGuard {
    static final long UID_RECHECK_MILLIS = 500;

    record LeaseIdentity(Object network, long transportEpoch, long routeGeneration, Set<String> approvedPackages) {
        boolean sameTunnelScope(LeaseIdentity other) {
            return other != null && transportEpoch == other.transportEpoch
                    && routeGeneration == other.routeGeneration
                    && Objects.equals(network, other.network)
                    && Objects.equals(approvedPackages, other.approvedPackages);
        }
    }

    record ScopeCheck(int targetUid, String targetPackage,
                      int hostUid, String hostPackage,
                      int browserUid, String browserPackage,
                      int googleUid, String googlePackage,
                      int storeUid, String storePackage,
                      BooleanSupplier googleStillApproved) { }

    private record CachedVerification(long packageVersion, long checkedAtMillis) { }

    private final LeaseIdentity granted;
    private final Supplier<LeaseIdentity> currentLease;
    private final LongSupplier currentTransportEpoch;
    private final BooleanSupplier sessionArmed;
    private final ScopeCheck scope;
    private final AtomicLong packageVersion;
    private final IntFunction<String[]> packagesForUid;
    private volatile CachedVerification cached;

    PersonalLeaseGuard(LeaseIdentity granted, Supplier<LeaseIdentity> currentLease,
                       LongSupplier currentTransportEpoch, BooleanSupplier sessionArmed,
                       ScopeCheck scope, AtomicLong packageVersion,
                       IntFunction<String[]> packagesForUid) {
        this.granted = Objects.requireNonNull(granted);
        this.currentLease = Objects.requireNonNull(currentLease);
        this.currentTransportEpoch = Objects.requireNonNull(currentTransportEpoch);
        this.sessionArmed = Objects.requireNonNull(sessionArmed);
        this.scope = scope;
        this.packageVersion = packageVersion;
        this.packagesForUid = packagesForUid;
    }

    boolean isStillCurrent() {
        LeaseIdentity active = currentLease.get();
        if (!granted.sameTunnelScope(active) || currentTransportEpoch.getAsLong() != granted.transportEpoch) {
            return false;
        }
        if (scope == null) return true;
        if (!sessionArmed.getAsBoolean()) return false;
        if ((scope.googleUid >= 0 || scope.storeUid >= 0) && !scope.googleStillApproved.getAsBoolean()) {
            return false;
        }

        long version = packageVersion.get();
        long now = SystemClock.elapsedRealtime();
        CachedVerification observed = cached;
        if (observed != null && observed.packageVersion == version
                && now >= observed.checkedAtMillis
                && now - observed.checkedAtMillis < UID_RECHECK_MILLIS) {
            return true;
        }
        boolean matches = uidMatches(scope.targetUid, scope.targetPackage)
                && (scope.hostPackage == null || uidMatches(scope.hostUid, scope.hostPackage))
                && (scope.browserPackage == null || uidMatches(scope.browserUid, scope.browserPackage))
                && (scope.googleUid < 0 || uidMatches(scope.googleUid, scope.googlePackage))
                && (scope.storeUid < 0 || uidMatches(scope.storeUid, scope.storePackage));
        cached = matches ? new CachedVerification(version, now) : null;
        return matches;
    }

    private boolean uidMatches(int uid, String packageName) {
        if (uid < 0 || packageName == null) return false;
        try {
            String[] names = packagesForUid.apply(uid);
            return names != null && names.length == 1 && packageName.equals(names[0]);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}
