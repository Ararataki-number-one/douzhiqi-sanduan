package org.fingerprintphone.mvp;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Process;

import java.util.Objects;

/** Chooses the Android network for a single personal VPN candidate. */
final class PersonalEntryUnderlay {
    private PersonalEntryUnderlay() {}

    /** The caller supplies only a current best-matching callback observation for its own epoch. */
    static Network choose(Context context, Network bestObserved) {
        ConnectivityManager connectivity = context.getSystemService(ConnectivityManager.class);
        if (connectivity == null) return null;

        Network active = connectivity.getActiveNetwork();
        Network selected = null;
        if (active != null) {
            NetworkCapabilities capabilities = connectivity.getNetworkCapabilities(active);
            if (capabilities == null) return null;
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                // The owner UID is redacted for a VPN that another app owns.
                if (capabilities.getOwnerUid() != Process.myUid()) return null;
            } else if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) {
                return null;
            } else if (usable(capabilities)) {
                selected = active;
            }
        }

        if (selected == null && bestObserved != null && usable(connectivity.getNetworkCapabilities(bestObserved))) {
            selected = bestObserved;
        }
        if (selected == null) selected = soleUsableNetwork(connectivity);

        // The VPN service and controller still have to verify ownership and fence the returned
        // network to the candidate generation. A changing default makes this snapshot inconclusive.
        if (selected == null || !Objects.equals(active, connectivity.getActiveNetwork())) return null;
        return usable(connectivity.getNetworkCapabilities(selected)) ? selected : null;
    }

    @SuppressWarnings("deprecation") // API 30 has no best-matching callback.
    private static Network soleUsableNetwork(ConnectivityManager connectivity) {
        Network sole = null;
        for (Network candidate : connectivity.getAllNetworks()) {
            if (!usable(connectivity.getNetworkCapabilities(candidate))) continue;
            if (sole != null && !sole.equals(candidate)) return null;
            sole = candidate;
        }
        return sole;
    }

    private static boolean usable(NetworkCapabilities capabilities) {
        return capabilities != null && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_TRUSTED)
                && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
                && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
                && (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
    }
}
