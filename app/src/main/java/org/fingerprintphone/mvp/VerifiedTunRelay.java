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
    private static final int MAX_BURST_PER_FD = 16;
    private static final int WRITE_RETRY_LIMIT = 4;
    private static final int WRITE_RETRY_POLL_MILLIS = 5;

    private final ParcelFileDescriptor tun;
    private final ParcelFileDescriptor relay;
    private final ConnectivityManager connectivity;
    private final Map<String, InetAddress[]> probeAddresses;
    private final Runnable failed;
    private final long generation;
    private final boolean personal;
    private final boolean rejectIpv6;
    private final Map<Integer, Long> pendingProbeDns = new HashMap<>();
    private volatile TrafficGrant grant;
    private volatile boolean stopped;

    private VerifiedTunRelay(ParcelFileDescriptor tun, ParcelFileDescriptor relay,
                             ConnectivityManager connectivity, Map<String, InetAddress[]> addresses,
                             long generation, Runnable failed) {
        this(tun, relay, connectivity, addresses, generation, false, false, failed);
    }

    private VerifiedTunRelay(ParcelFileDescriptor tun, ParcelFileDescriptor relay,
                             ConnectivityManager connectivity, Map<String, InetAddress[]> addresses,
                             long generation, boolean personal, boolean rejectIpv6, Runnable failed) {
        this.tun = tun;
        this.relay = relay;
        this.connectivity = connectivity;
        this.probeAddresses = addresses;
        this.generation = generation;
        this.personal = personal;
        this.rejectIpv6 = rejectIpv6;
        this.failed = failed;
    }

    static VerifiedTunRelay start(ParcelFileDescriptor tun, ParcelFileDescriptor relay,
                                  ConnectivityManager connectivity, Map<String, InetAddress[]> addresses,
                                  long generation, Runnable failed)
            throws IOException, ErrnoException {
        return start(tun, relay, connectivity, addresses, generation, false, false, failed);
    }

    static VerifiedTunRelay start(ParcelFileDescriptor tun, ParcelFileDescriptor relay,
                                  ConnectivityManager connectivity, Map<String, InetAddress[]> addresses,
                                  long generation, boolean personal, Runnable failed)
            throws IOException, ErrnoException {
        return start(tun, relay, connectivity, addresses, generation, personal, false, failed);
    }

    static VerifiedTunRelay start(ParcelFileDescriptor tun, ParcelFileDescriptor relay,
                                  ConnectivityManager connectivity, Map<String, InetAddress[]> addresses,
                                  long generation, boolean personal, boolean rejectIpv6, Runnable failed)
            throws IOException, ErrnoException {
        // Caller keeps the original descriptors until construction succeeds.
        ParcelFileDescriptor real = ParcelFileDescriptor.dup(tun.getFileDescriptor());
        try {
            Os.fcntlInt(relay.getFileDescriptor(), OsConstants.F_SETFL, OsConstants.O_NONBLOCK);
            VerifiedTunRelay result = new VerifiedTunRelay(real, relay, connectivity, addresses, generation,
                    personal, rejectIpv6, failed);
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
        byte[] ipv6Reply = rejectIpv6 ? new byte[Ipv6FastReject.MAX_REPLY_BYTES] : null;
        StructPollfd[] writePoll = { new StructPollfd() };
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
                    for (int burst = 0; burst < MAX_BURST_PER_FD && !stopped; burst++) {
                        int count;
                        try {
                            count = Os.read(fds[i].fd, packet, 0, packet.length);
                        } catch (ErrnoException transientError) {
                            if (transientError.errno == OsConstants.EINTR) continue;
                            if (transientError.errno == OsConstants.EAGAIN) break;
                            throw transientError;
                        }
                        if (count <= 0) return;
                        boolean outbound = i == 0;
                        boolean verified = applicationTrafficAllowed();
                        boolean forwarded = false;
                        int writeRetries = 0;
                        boolean writeDropped = false;
                        boolean ipv6FastRejected = false;
                        try {
                            if (outbound && rejectIpv6 && Ipv6FastReject.isIpv6(packet, count)) {
                                // On an IPv4-verified exit, never forward IPv6 into gVisor. While verified,
                                // emit an immediate TCP RST / ICMPv6 No Route so dual-stack clients fall back
                                // to IPv4 without gVisor's SYN-ACK -> ClientHello -> FIN blackhole.
                                if (verified && !stopped) {
                                    int replyBytes = Ipv6FastReject.buildReply(packet, count, ipv6Reply);
                                    if (replyBytes > 0) {
                                        int written = writePacket(fds[0].fd, ipv6Reply, replyBytes, writePoll);
                                        if (written >= 0) {
                                            ipv6FastRejected = true;
                                            writeRetries = written;
                                        } else if (!stopped) {
                                            writeDropped = true;
                                        }
                                    } else {
                                        ipv6FastRejected = true;
                                    }
                                }
                            } else if (verified || managerProbe(packet, count, outbound)
                                    || (personal && personalProofDns(packet, count, dnsReply, outbound))) {
                                if (!stopped) {
                                    int written = writePacket(fds[1 - i].fd, packet, count, writePoll);
                                    if (written >= 0) {
                                        forwarded = true;
                                        writeRetries = written;
                                    } else if (!stopped) {
                                        writeDropped = true;
                                    }
                                }
                            } else if (outbound && !personal) {
                                // System DNS sockets can be owned by netd. Answer only the candidate's
                                // known probe names locally, without forwarding these queries anywhere.
                                int bytes = ProbeDnsReply.write(packet, count, dnsReply, probeAddresses);
                                if (bytes > 0 && !stopped) writePacket(fds[0].fd, dnsReply, bytes, writePoll);
                            }
                        } finally {
                            if (personal) PersonalLoginTrafficCapture.observe(
                                    connectivity, packet, count, outbound, verified, forwarded,
                                    writeRetries, writeDropped, ipv6FastRejected);
                        }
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

    private int writePacket(FileDescriptor target, byte[] packet, int count, StructPollfd[] writePoll)
            throws IOException, ErrnoException {
        int retries = 0;
        while (!stopped) {
            try {
                return Os.write(target, packet, 0, count) == count ? retries : -1;
            } catch (ErrnoException transientError) {
                if (transientError.errno == OsConstants.EINTR) continue;
                if (transientError.errno != OsConstants.EAGAIN && transientError.errno != OsConstants.ENOBUFS) {
                    throw transientError;
                }
                if (retries >= WRITE_RETRY_LIMIT) return -1;
                retries++;
                StructPollfd fd = writePoll[0];
                fd.fd = target;
                fd.events = (short) OsConstants.POLLOUT;
                fd.revents = 0;
                try {
                    int ready = Os.poll(writePoll, WRITE_RETRY_POLL_MILLIS);
                    if (ready > 0 && (fd.revents
                            & (OsConstants.POLLERR | OsConstants.POLLHUP | OsConstants.POLLNVAL)) != 0) {
                        return -1;
                    }
                } catch (ErrnoException interrupted) {
                    if (interrupted.errno != OsConstants.EINTR) throw interrupted;
                }
            }
        }
        return -1;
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
