package org.fingerprintphone.mvp;

import android.net.ConnectivityManager;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import java.io.FileDescriptor;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Mediates the actual Android TUN while the promoted Clash interface is being verified. */
final class VerifiedTunRelay implements AutoCloseable {
    private final ParcelFileDescriptor tun;
    private final ParcelFileDescriptor relay;
    private final ConnectivityManager connectivity;
    private final Map<String, InetAddress[]> probeAddresses;
    private final Runnable failed;
    private final long generation;
    private final boolean personal;
    private final Map<Integer, Long> pendingProbeDns = new HashMap<>();
    private volatile TrafficGrant grant;
    private volatile boolean stopped;

    private VerifiedTunRelay(ParcelFileDescriptor tun, ParcelFileDescriptor relay,
                             ConnectivityManager connectivity, Map<String, InetAddress[]> addresses,
                             long generation, Runnable failed) {
        this(tun, relay, connectivity, addresses, generation, false, failed);
    }

    private VerifiedTunRelay(ParcelFileDescriptor tun, ParcelFileDescriptor relay,
                             ConnectivityManager connectivity, Map<String, InetAddress[]> addresses,
                             long generation, boolean personal, Runnable failed) {
        this.tun = tun;
        this.relay = relay;
        this.connectivity = connectivity;
        this.probeAddresses = addresses;
        this.generation = generation;
        this.personal = personal;
        this.failed = failed;
    }

    static VerifiedTunRelay start(ParcelFileDescriptor tun, ParcelFileDescriptor relay,
                                  ConnectivityManager connectivity, Map<String, InetAddress[]> addresses,
                                  long generation, Runnable failed)
            throws IOException, ErrnoException {
        return start(tun, relay, connectivity, addresses, generation, false, failed);
    }

    static VerifiedTunRelay start(ParcelFileDescriptor tun, ParcelFileDescriptor relay,
                                  ConnectivityManager connectivity, Map<String, InetAddress[]> addresses,
                                  long generation, boolean personal, Runnable failed)
            throws IOException, ErrnoException {
        // Caller keeps the original descriptors until construction succeeds.
        ParcelFileDescriptor real = ParcelFileDescriptor.dup(tun.getFileDescriptor());
        try {
            Os.fcntlInt(relay.getFileDescriptor(), OsConstants.F_SETFL, OsConstants.O_NONBLOCK);
            VerifiedTunRelay result = new VerifiedTunRelay(real, relay, connectivity, addresses, generation, personal, failed);
            new Thread(result::pump, "verified-clash-tun").start();
            return result;
        } catch (ErrnoException | RuntimeException | Error error) {
            real.close();
            throw error;
        }
    }

    void allowUntil(long deadline, BooleanSupplier stillCurrent) {
        grant = new TrafficGrant(deadline, stillCurrent);
    }

    private boolean applicationTrafficAllowed() {
        TrafficGrant observed = grant;
        return !stopped && observed != null && SystemClock.elapsedRealtime() < observed.deadline
                && observed.stillCurrent.getAsBoolean();
    }

    void closeIfGeneration(long failedGeneration) {
        if (generation == failedGeneration) close();
    }

    @Override public void close() {
        stopped = true;
        grant = null;
    }

    private record TrafficGrant(long deadline, BooleanSupplier stillCurrent) { }

    private static StructPollfd reader(FileDescriptor descriptor) {
        StructPollfd fd = new StructPollfd();
        fd.fd = descriptor;
        fd.events = (short) OsConstants.POLLIN;
        return fd;
    }

    private void pump() {
        byte[] packet = new byte[65536];
        byte[] dnsReply = new byte[1400];
        try (ParcelFileDescriptor device = tun; ParcelFileDescriptor engine = relay) {
            StructPollfd[] fds = { reader(device.getFileDescriptor()), reader(engine.getFileDescriptor()) };
            while (!stopped) {
                try {
                    if (Os.poll(fds, 100) == 0) continue;
                } catch (ErrnoException interrupted) {
                    if (interrupted.errno == OsConstants.EINTR) continue;
                    throw interrupted;
                }
                for (int i = 0; i < fds.length && !stopped; i++) {
                    if ((fds[i].revents & (OsConstants.POLLERR | OsConstants.POLLHUP | OsConstants.POLLNVAL)) != 0) return;
                    if ((fds[i].revents & OsConstants.POLLIN) == 0) continue;
                    try {
                        int count = Os.read(fds[i].fd, packet, 0, packet.length);
                        if (count <= 0) return;
                        if (applicationTrafficAllowed() || managerProbe(packet, count, i == 0)
                                || (personal && personalProofDns(packet, count, dnsReply, i == 0))) {
                            if (!stopped) Os.write(fds[1-i].fd, packet, 0, count);
                        } else if (i == 0 && !personal) {
                            // System DNS sockets can be owned by netd. Answer only the candidate's
                            // known probe names locally, without forwarding these queries anywhere.
                            int bytes = ProbeDnsReply.write(packet, count, dnsReply, probeAddresses);
                            if (bytes > 0 && !stopped) Os.write(fds[0].fd, dnsReply, 0, bytes);
                        }
                    } catch (ErrnoException transientError) {
                        if (transientError.errno != OsConstants.EAGAIN && transientError.errno != OsConstants.EINTR) throw transientError;
                    }
                }
            }
        } catch (IOException | ErrnoException | RuntimeException failure) {
            // Closing the real interface here withdraws the OS forwarding path on any relay failure.
        } finally {
            boolean unexpected = !stopped;
            stopped = true;
            if (unexpected) failed.run();
        }
    }

    private boolean managerProbe(byte[] packet, int count, boolean outbound) {
        if (count < 40 || connectivity == null) return false;
        int version = (packet[0] & 255) >>> 4;
        int header, addressSize, addressOffset;
        if (version == 4) {
            header = (packet[0] & 15) * 4;
            if (header < 20 || count < header + 20 || packet[9] != OsConstants.IPPROTO_TCP
                    || (unsignedShort(packet, 6) & 0x3fff) != 0 || unsignedShort(packet, 2) != count) return false;
            addressSize = 4;
            addressOffset = 12;
        } else if (version == 6) {
            header = 40;
            if (count < 60 || packet[6] != OsConstants.IPPROTO_TCP || unsignedShort(packet, 4) + 40 != count) return false;
            addressSize = 16;
            addressOffset = 8;
        } else return false;
        int localPort = unsignedShort(packet, header + (outbound ? 0 : 2));
        int remotePort = unsignedShort(packet, header + (outbound ? 2 : 0));
        if (remotePort != 443) return false;
        int localOffset = addressOffset + (outbound ? 0 : addressSize);
        int remoteOffset = addressOffset + (outbound ? addressSize : 0);
        try {
            InetAddress peer = InetAddress.getByAddress(Arrays.copyOfRange(packet, remoteOffset, remoteOffset + addressSize));
            boolean known = false;
            for (InetAddress[] addresses : probeAddresses.values()) {
                for (InetAddress address : addresses) if (peer.equals(address)) known = true;
            }
            if (!known && !personal) return false;
            InetAddress local = InetAddress.getByAddress(Arrays.copyOfRange(packet, localOffset, localOffset + addressSize));
            return connectivity.getConnectionOwnerUid(OsConstants.IPPROTO_TCP, new InetSocketAddress(local, localPort),
                    new InetSocketAddress(peer, remotePort)) == Process.myUid();
        } catch (IOException | RuntimeException unavailable) {
            return false;
        }
    }

    private boolean personalProofDns(byte[] packet, int count, byte[] scratch, boolean outbound) {
        if (count < 40 || packet[0] != 0x45 || packet[9] != OsConstants.IPPROTO_UDP
                || unsignedShort(packet, 2) != count || unsignedShort(packet, 24) != count - 20
                || (unsignedShort(packet, 6) & 0x3fff) != 0) return false;
        int port = unsignedShort(packet, outbound ? 20 : 22);
        int key = (port << 16) | unsignedShort(packet, 28);
        long now = SystemClock.elapsedRealtime();
        pendingProbeDns.values().removeIf(deadline -> deadline <= now);
        if (!outbound) {
            if (unsignedShort(packet, 12) != 0xac13 || unsignedShort(packet, 14) != 2
                    || unsignedShort(packet, 16) != 0xac13 || unsignedShort(packet, 18) != 1
                    || unsignedShort(packet, 20) != 53 || (packet[30] & 128) == 0) return false;
            return pendingProbeDns.remove(key) != null;
        }
        if (unsignedShort(packet, 12) != 0xac13 || unsignedShort(packet, 14) != 1
                || ProbeDnsReply.write(packet, count, scratch, probeAddresses) == 0) return false;
        // Fixed lower-case questions only. A zero-data EDNS header is allowed for Android netd.
        int cursor = 40;
        while (packet[cursor] != 0) {
            int label = packet[cursor++] & 255;
            for (int end = cursor + label; cursor < end; cursor++) {
                if (packet[cursor] >= 'A' && packet[cursor] <= 'Z') return false;
            }
        }
        int tail = count - (cursor + 5);
        if (tail != 0 && (tail != 11 || unsignedShort(packet, count - 2) != 0)) return false;
        if (pendingProbeDns.size() >= 16 && !pendingProbeDns.containsKey(key)) return false;
        pendingProbeDns.put(key, now + 5_000);
        return true;
    }

    private static int unsignedShort(byte[] packet, int offset) {
        return (packet[offset] & 255) << 8 | (packet[offset + 1] & 255);
    }
}
