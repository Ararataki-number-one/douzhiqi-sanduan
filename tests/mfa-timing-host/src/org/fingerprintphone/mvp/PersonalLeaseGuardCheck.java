package org.fingerprintphone.mvp;

import android.os.SystemClock;

import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Verifies seamless lease renewal, fail-closed revocation, and bounded hot-path UID caching. */
public final class PersonalLeaseGuardCheck {
    private static final int CHATGPT_UID = 10123;
    private static final int HOST_UID = 10127;
    private static final int BROWSER_UID = 10125;
    private static final int GOOGLE_UID = 10124;
    private static final int STORE_UID = 10126;

    private PersonalLeaseGuardCheck() { }

    public static void main(String[] args) {
        Object net1 = new Object();
        Object net2 = new Object();
        Set<String> scopePackages = Set.of("org.fingerprintphone.mvp", "com.google.android.apps.bard",
                "com.google.android.googlequicksearchbox", "com.android.chrome",
                "com.google.android.gms", "com.android.vending");

        AtomicLong transportEpoch = new AtomicLong(7);
        AtomicLong packageVersion = new AtomicLong(1);
        AtomicBoolean armed = new AtomicBoolean(true);
        AtomicBoolean googleApproved = new AtomicBoolean(true);
        AtomicBoolean targetValid = new AtomicBoolean(true);
        AtomicBoolean hostValid = new AtomicBoolean(true);
        AtomicBoolean storeValid = new AtomicBoolean(true);
        AtomicInteger uidLookups = new AtomicInteger();

        var initialLease = new PersonalLeaseGuard.LeaseIdentity(net1, 7, 10, scopePackages);
        AtomicReference<PersonalLeaseGuard.LeaseIdentity> activeLease = new AtomicReference<>(initialLease);

        var scope = new PersonalLeaseGuard.ScopeCheck(
                CHATGPT_UID, "com.google.android.apps.bard",
                HOST_UID, "com.google.android.googlequicksearchbox",
                BROWSER_UID, "com.android.chrome",
                GOOGLE_UID, "com.google.android.gms",
                STORE_UID, "com.android.vending",
                googleApproved::get);

        PersonalLeaseGuard guard = new PersonalLeaseGuard(
                initialLease,
                activeLease::get,
                transportEpoch::get,
                armed::get,
                scope,
                packageVersion,
                uid -> {
                    uidLookups.incrementAndGet();
                    if (uid == CHATGPT_UID) return targetValid.get() ? new String[] { "com.google.android.apps.bard" } : new String[] { "com.other" };
                    if (uid == HOST_UID) return hostValid.get() ? new String[] { "com.google.android.googlequicksearchbox" } : new String[] { "com.other.host" };
                    if (uid == BROWSER_UID) return new String[] { "com.android.chrome" };
                    if (uid == GOOGLE_UID) return new String[] { "com.google.android.gms" };
                    if (uid == STORE_UID) return storeValid.get() ? new String[] { "com.android.vending" } : new String[] { "com.other.store" };
                    return null;
                });

        // 1. Hot-path caching: 1,000 packets inside 499 ms perform only 1 lookup per UID (5 total).
        long start = SystemClock.elapsedRealtime();
        for (int i = 0; i < 1_000; i++) {
            require(guard.isStillCurrent(), "valid lease rejected on packet " + i);
            if (i == 500) SystemClock.moveTo(start + PersonalLeaseGuard.UID_RECHECK_MILLIS - 1);
        }
        require(uidLookups.get() == 5, "expected 5 UID lookups across 1000 packets, got " + uidLookups.get());

        // 2. Seamless 15s renewal: swapping activeLease to a NEW LeaseIdentity with the same
        //    (network, transportEpoch, routeGeneration, approvedPackages) BEFORE replacing the
        //    relay's grant must NOT drop a single packet.
        var renewedLease = new PersonalLeaseGuard.LeaseIdentity(net1, 7, 10, Set.copyOf(scopePackages));
        require(renewedLease != initialLease, "expected distinct lease instance");
        activeLease.set(renewedLease);
        require(guard.isStillCurrent(), "healthy same-generation lease renewal caused a drop window");

        // 3. TTL expiry at +500 ms triggers a fresh UID recheck automatically.
        SystemClock.moveTo(start + PersonalLeaseGuard.UID_RECHECK_MILLIS);
        require(guard.isStillCurrent(), "valid lease failed after TTL recheck");
        require(uidLookups.get() == 10, "expected fresh UID recheck at TTL boundary, got " + uidLookups.get());

        // 4. Package change invalidation (0 ms delay): bumping packageVersion forces immediate recheck.
        targetValid.set(false);
        packageVersion.incrementAndGet();
        require(!guard.isStillCurrent(), "packageVersion invalidation did not block immediately");
        require(uidLookups.get() == 11, "expected immediate recheck on packageVersion bump");
        targetValid.set(true);
        require(guard.isStillCurrent(), "restored UID should pass recheck");

        // 4a. Gemini Google App host UID mismatch invalidates immediately on packageVersion bump.
        hostValid.set(false);
        packageVersion.incrementAndGet();
        require(!guard.isStillCurrent(), "Google App host packageVersion invalidation did not block immediately");
        hostValid.set(true);
        require(guard.isStillCurrent(), "restored Google App host UID should pass recheck");

        // 4b. Play Store UID mismatch invalidates immediately on packageVersion bump.
        storeValid.set(false);
        packageVersion.incrementAndGet();
        require(!guard.isStillCurrent(), "Play Store packageVersion invalidation did not block immediately");
        storeValid.set(true);
        require(guard.isStillCurrent(), "restored Play Store UID should pass recheck");

        // 5. Instant fail-closed revocation on Google login toggle off (no IPC wait).
        int lookupsBeforeToggle = uidLookups.get();
        googleApproved.set(false);
        require(!guard.isStillCurrent(), "clearing Google login approval did not block immediately");
        require(uidLookups.get() == lookupsBeforeToggle, "Google toggle-off should fail fast without IPC");
        googleApproved.set(true);
        require(guard.isStillCurrent(), "re-approving Google login should restore check");

        // 6. Instant fail-closed revocation on session disarm.
        armed.set(false);
        require(!guard.isStillCurrent(), "disarmed personal session did not block immediately");
        armed.set(true);

        // 7. Instant fail-closed revocation on routeGeneration bump (closeCore / rebuild).
        activeLease.set(new PersonalLeaseGuard.LeaseIdentity(net1, 7, 11, scopePackages));
        require(!guard.isStillCurrent(), "routeGeneration change did not block immediately");

        // 8. Instant fail-closed revocation on different VPN Network.
        activeLease.set(new PersonalLeaseGuard.LeaseIdentity(net2, 7, 10, scopePackages));
        require(!guard.isStillCurrent(), "VPN network swap did not block immediately");

        // 9. Instant fail-closed revocation on approvedPackages change.
        activeLease.set(new PersonalLeaseGuard.LeaseIdentity(net1, 7, 10, Set.of("org.fingerprintphone.mvp", "com.openai.chatgpt")));
        require(!guard.isStillCurrent(), "approvedPackages change did not block immediately");

        // 10. Instant fail-closed revocation on routeLease = null (stopForwardingLocked).
        activeLease.set(null);
        require(!guard.isStillCurrent(), "null lease did not block immediately");

        // 11. Instant fail-closed revocation on transportEpoch change (underlay callback).
        activeLease.set(renewedLease);
        transportEpoch.incrementAndGet();
        require(!guard.isStillCurrent(), "transportEpoch increment did not block immediately");

        System.out.println("PASS: PersonalLeaseGuard renewal seamlessness, hot-path UID caching, and fail-closed revocation.");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
